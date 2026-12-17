// SPDX-License-Identifier: Apache-2.0
package com.modcron.nodes.bluetooth.bluez;

import com.modcron.nodes.bluetooth.Advert;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.TreeSet;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicLong;
import org.freedesktop.dbus.DBusPath;
import org.freedesktop.dbus.connections.IDisconnectCallback;
import org.freedesktop.dbus.connections.impl.DBusConnection;
import org.freedesktop.dbus.connections.impl.DBusConnectionBuilder;
import org.freedesktop.dbus.exceptions.DBusException;
import org.freedesktop.dbus.exceptions.DBusExecutionException;
import org.freedesktop.dbus.interfaces.DBus;
import org.freedesktop.dbus.interfaces.ObjectManager;
import org.freedesktop.dbus.interfaces.Properties;
import org.freedesktop.dbus.matchrules.DBusMatchRuleBuilder;
import org.freedesktop.dbus.types.Variant;

/**
 * One adapter's discovery, shared by every node that uses it: its own D-Bus connection to the
 * host's system bus, BlueZ's discovery started with {@code Transport=le, DuplicateData=true}, and
 * every advert handed to the listeners. It keeps itself going:
 *
 * <ul>
 *   <li>connects again with a growing wait (1 s doubling to a minute) when the bus goes away or a
 *       step fails, telling the listeners why in words meanwhile;
 *   <li>starts over when bluetoothd restarts ({@code NameOwnerChanged} for org.bluez), since a
 *       discovery belongs to the client that started it;
 *   <li>stops and starts the discovery when no advert at all arrives for the watchdog time, as some
 *       controllers stall silently.
 * </ul>
 *
 * Listeners are called on dbus-java's one signal thread and must not block: each node hands
 * adverts over to itself through a bounded queue.
 */
public final class Discovery {

  /** What a discovery is: the bus and the adapter. */
  public record Key(String busAddress, String adapter) {}

  /** What a node hears from a discovery. Must return at once. */
  public interface Listener {
    void advert(Advert advert);

    /** The discovery runs (words null), or cannot, and why. Called on every change. */
    void status(String troubleWords);

    /**
     * As {@link #status(String)}, with the words for the node's alarm: short (an alarm is cut at
     * 200 characters), the point first; the whole text is {@code troubleWords}, for the log.
     */
    default void status(String troubleWords, String alarmWords) {
      status(troubleWords);
    }

    /** A line for the node's log: a reconnect, a watchdog restart. */
    default void note(String line) {}
  }

  /** How long to wait between tries, at first and at most. */
  static final Duration FIRST_WAIT = Duration.ofSeconds(1);

  static final Duration LONGEST_WAIT = Duration.ofMinutes(1);

  private final Key key;
  private final boolean powerOn;
  private final Duration watchdog;
  private final Duration firstWait;
  private final Clock clock;
  private final DeviceCache cache;
  private final CopyOnWriteArrayList<Listener> listeners = new CopyOnWriteArrayList<>();
  private final Object lock = new Object();
  private final AtomicLong adverts = new AtomicLong();
  private final AtomicLong watchdogRestarts = new AtomicLong();

  private volatile boolean closed;
  private volatile Instant lastAdvert;
  private volatile String trouble = "starting";
  private boolean restart;
  private boolean ownerCheck;
  private volatile String bluezOwner;
  private String restartWhy;
  private DBusConnection connection;
  private Thread supervisor;

  Discovery(Key key, boolean powerOn, Duration watchdog, Duration firstWait, Clock clock) {
    this.key = key;
    this.powerOn = powerOn;
    this.watchdog = watchdog;
    this.firstWait = firstWait;
    this.clock = clock;
    this.cache = new DeviceCache(key.adapter());
  }

  public Key key() {
    return key;
  }

  /** The words for why it is not running, or null while it runs. */
  public String trouble() {
    return trouble;
  }

  public long advertsSeen() {
    return adverts.get();
  }

  public long watchdogRestarts() {
    return watchdogRestarts.get();
  }

  void add(Listener l) {
    listeners.add(l);
    l.status(trouble, trouble == null ? null : Refusal.forAlarm(trouble));
  }

  void remove(Listener l) {
    listeners.remove(l);
  }

  boolean hasListeners() {
    return !listeners.isEmpty();
  }

  void start() {
    supervisor = Thread.ofVirtual().name("bluetooth-discovery-" + key.adapter()).start(this::supervise);
  }

  /** Stops the discovery and closes the connection; waits briefly for the supervisor to end. */
  void close() {
    closed = true;
    synchronized (lock) {
      lock.notifyAll();
    }
    Thread t = supervisor;
    if (t != null) {
      // no interrupt: it would abort a D-Bus call half-way; the waits all end on 'closed'
      try {
        t.join(Duration.ofSeconds(5));
      } catch (InterruptedException e) {
        Thread.currentThread().interrupt();
      }
    }
    closeConnection();
  }

  private void supervise() {
    Duration wait = firstWait;
    boolean ranBefore = false;
    while (!closed) {
      try {
        setUp();
        wait = firstWait;
        if (ranBefore && trouble == null) note("Bluetooth: discovery running on " + key.adapter() + " again.");
        ranBefore = true;
        setTrouble(null);
        runUntilRestart();
      } catch (Refusal r) {
        if (closed) break;
        setTrouble(r.getMessage(), r.alarmWords());
      } catch (RuntimeException | DBusException e) {
        if (closed) break;
        setTrouble(words(e));
      } catch (InterruptedException e) {
        break;
      } catch (VirtualMachineError e) {
        throw e; // out of memory and the like: the server's own handling
      } catch (Throwable e) {
        // anything else (a library failing to load, a bug of ours) must reach the node as an alarm,
        // never end the discovery's thread in silence
        if (closed) break;
        setTrouble("Bluetooth cannot start: " + Refusal.plain(e) + ".");
      }
      closeConnection();
      if (closed) break;
      if (trouble == null) {
        // it ran and was told to start over (bluetoothd restarted, the bus went away): go again now
        // (no alarm for that: if starting again fails, the failure raises it)
        note("Bluetooth: " + (restartWhy != null ? restartWhy : "starting the discovery again."));
        sleep(Duration.ofMillis(Math.min(firstWait.toMillis(), 200)));
        continue;
      }
      note("Bluetooth: " + trouble + " Trying again in " + seconds(wait) + ".");
      sleep(wait);
      wait = wait.multipliedBy(2).compareTo(LONGEST_WAIT) > 0 ? LONGEST_WAIT : wait.multipliedBy(2);
    }
    closeConnection();
  }

  private static String seconds(Duration d) {
    long s = Math.max(1, d.toSeconds());
    return s == 1 ? "1 second" : s + " seconds";
  }

  private void sleep(Duration d) {
    synchronized (lock) {
      long until = System.nanoTime() + d.toNanos();
      while (!closed) {
        long left = until - System.nanoTime();
        if (left <= 0) break;
        try {
          lock.wait(Math.max(1, left / 1_000_000));
        } catch (InterruptedException e) {
          return;
        }
      }
    }
  }

  private void setTrouble(String words) {
    setTrouble(words, words == null ? null : Refusal.forAlarm(words));
  }

  /** {@code alarmWords}: the point alone, short enough for an alarm; {@code words} go to the log. */
  private void setTrouble(String words, String alarmWords) {
    String before = trouble;
    trouble = words;
    if (java.util.Objects.equals(before, words)) return;
    for (Listener l : listeners) {
      try {
        l.status(words, alarmWords);
      } catch (RuntimeException e) {
        // a listener's failure never stops the discovery
      }
    }
  }

  private void note(String line) {
    for (Listener l : listeners) {
      try {
        l.note(line);
      } catch (RuntimeException e) {
        // as above
      }
    }
  }

  private void requestRestart(String why) {
    synchronized (lock) {
      if (!restart) {
        restart = true;
        restartWhy = why;
      }
      lock.notifyAll();
    }
  }

  private void setUp() throws Refusal, DBusException, InterruptedException {
    synchronized (lock) {
      restart = false;
      restartWhy = null;
    }
    cache.clear();
    String socket = Refusal.socketPath(key.busAddress());
    if (socket != null && !java.nio.file.Files.exists(java.nio.file.Path.of(socket)))
      throw Refusal.cannotConnect(key.busAddress(), null); // at once, not after a connect timeout
    DBusConnection c;
    try {
      c =
          Connections.forAddress(key.busAddress())
              .withShared(false)
              .withDisconnectCallback(
                  new IDisconnectCallback() {
                    @Override
                    public void disconnectOnError(java.io.IOException e) {
                      requestRestart("The connection to the host's D-Bus was lost.");
                    }

                    @Override
                    public void exceptionOnTerminate(java.io.IOException e) {
                      requestRestart("The connection to the host's D-Bus was lost.");
                    }
                  })
              .receivingThreadConfig()
              .withSignalThreadCount(1)
              .withMethodCallThreadCount(1)
              .withMethodReturnThreadCount(1)
              .withErrorHandlerThreadCount(1)
              .connectionConfig()
              .transportConfig()
              .withServiceLoaderClassLoader(Discovery.class.getClassLoader())
              .withTimeout(10_000)
              .back()
              .build();
    } catch (DBusException | RuntimeException e) {
      throw Refusal.cannotConnect(key.busAddress(), e);
    }
    synchronized (lock) {
      connection = c;
    }
    if (closed) return;
    // Generic, not typed: a signal whose body does not parse (some daemons send NameOwnerChanged
    // with an empty body when a client goes) still makes us check who owns org.bluez now.
    c.addGenericSigHandler(
        DBusMatchRuleBuilder.create()
            .withInterface("org.freedesktop.DBus")
            .withMember("NameOwnerChanged")
            .build(),
        s -> {
          Object[] p;
          try {
            p = s.getParameters();
          } catch (DBusException | RuntimeException e) {
            p = null;
          }
          if (p != null && p.length >= 1 && Bluez.BUS_NAME.equals(p[0])) {
            Object newOwner = p.length >= 3 ? p[2] : null;
            if (newOwner == null || "".equals(newOwner))
              requestRestart(Refusal.bluezNotRunning().getMessage());
            else requestRestart("bluetoothd restarted; starting the discovery again.");
          } else if (p == null || p.length == 0) {
            checkOwner();
          }
        });
    String owner;
    try {
      DBus bus = c.getRemoteObject("org.freedesktop.DBus", "/org/freedesktop/DBus", DBus.class);
      owner = bus.NameHasOwner(Bluez.BUS_NAME) ? bus.GetNameOwner(Bluez.BUS_NAME) : null;
    } catch (DBusExecutionException e) {
      throw failure(e);
    }
    if (owner == null) throw Refusal.bluezNotRunning();
    bluezOwner = owner;

    String adapterPath = Bluez.adapterPath(key.adapter());
    Map<DBusPath, Map<String, Map<String, Variant<?>>>> objects;
    try {
      ObjectManager om = c.getRemoteObject(Bluez.BUS_NAME, Bluez.ROOT, ObjectManager.class);
      objects = om.GetManagedObjects();
    } catch (DBusExecutionException e) {
      throw failure(e);
    }
    Map<String, Variant<?>> adapterProps = null;
    TreeSet<String> adapters = new TreeSet<>();
    for (Map.Entry<DBusPath, Map<String, Map<String, Variant<?>>>> e : objects.entrySet()) {
      Map<String, Variant<?>> a = e.getValue().get(Bluez.ADAPTER);
      if (a != null) {
        String p = e.getKey().getPath();
        adapters.add(p.substring(p.lastIndexOf('/') + 1));
        if (p.equals(adapterPath)) adapterProps = a;
      }
    }
    if (adapterProps == null) throw Refusal.noAdapter(key.adapter(), adapters);

    Properties props = c.getRemoteObject(Bluez.BUS_NAME, adapterPath, Properties.class);
    Object powered = value(adapterProps.get("Powered"));
    Object powerState = value(adapterProps.get("PowerState"));
    if ("off-blocked".equals(powerState)) throw Refusal.blocked(key.adapter());
    if (!Boolean.TRUE.equals(powered)) {
      if (!powerOn) throw Refusal.off(key.adapter());
      try {
        props.Set(Bluez.ADAPTER, "Powered", new Variant<>(Boolean.TRUE));
        note("Bluetooth: switched the adapter " + key.adapter() + " on.");
      } catch (DBusExecutionException e) {
        if (Refusal.mentions(e, "rfkill") || Refusal.mentions(e, "Blocked")) throw Refusal.blocked(key.adapter());
        throw failure(e);
      }
    }

    // the signals before the discovery starts, so no advert falls between the two
    c.addSigHandler(
        DBusMatchRuleBuilder.create()
            .withType(Properties.PropertiesChanged.class)
            .withPathNamespace(adapterPath)
            .build(),
        (Properties.PropertiesChanged s) -> {
          if (Bluez.ADAPTER.equals(s.getInterfaceName()) && adapterPath.equals(s.getPath())) {
            adapterChanged(s.getPropertiesChanged());
            return;
          }
          if (!Bluez.DEVICE.equals(s.getInterfaceName())) return;
          deliver(cache.update(s.getPath(), s.getPropertiesChanged(), s.getPropertiesRemoved(), clock.instant()));
        });
    c.addSigHandler(
        DBusMatchRuleBuilder.create().withType(ObjectManager.InterfacesAdded.class).build(),
        (ObjectManager.InterfacesAdded s) -> {
          Map<String, Variant<?>> d = s.getInterfaces().get(Bluez.DEVICE);
          if (d == null) return;
          deliver(cache.update(s.getSignalSource().getPath(), d, List.of(), clock.instant()));
        });
    c.addSigHandler(
        DBusMatchRuleBuilder.create().withType(ObjectManager.InterfacesRemoved.class).build(),
        (ObjectManager.InterfacesRemoved s) -> {
          String path = s.getSignalSource().getPath();
          if (s.getInterfaces().contains(Bluez.DEVICE)) cache.remove(path);
          if (path.equals(adapterPath) && s.getInterfaces().contains(Bluez.ADAPTER))
            requestRestart(
                "The adapter "
                    + key.adapter()
                    + " went away (bluetoothd stopped, or the adapter was unplugged); starting again.");
        });
    // the devices BlueZ already knows, so later changes add to what they had
    for (Map.Entry<DBusPath, Map<String, Map<String, Variant<?>>>> e : objects.entrySet()) {
      Map<String, Variant<?>> d = e.getValue().get(Bluez.DEVICE);
      if (d != null) cache.update(e.getKey().getPath(), d, List.of(), clock.instant());
    }

    Adapter1 adapter = c.getRemoteObject(Bluez.BUS_NAME, adapterPath, Adapter1.class);
    try {
      adapter.SetDiscoveryFilter(
          Map.of("Transport", new Variant<>("le"), "DuplicateData", new Variant<>(Boolean.TRUE)));
      adapter.StartDiscovery();
    } catch (DBusExecutionException e) {
      if (Refusal.mentions(e, "InProgress")) {
        // another client's discovery runs; ours joins it (BlueZ merges the filters)
      } else if (Refusal.mentions(e, "NotReady")) {
        throw new Refusal("The adapter " + key.adapter() + " is not ready (still switching on?).");
      } else {
        throw failure(e);
      }
    }
    lastAdvert = clock.instant();
  }

  private void checkOwner() {
    synchronized (lock) {
      ownerCheck = true;
      lock.notifyAll();
    }
  }

  /** Whether org.bluez still has the owner it had when the discovery started; asks the bus. */
  private boolean sameOwner() {
    DBusConnection c;
    synchronized (lock) {
      c = connection;
    }
    if (c == null) return false;
    try {
      DBus bus = c.getRemoteObject("org.freedesktop.DBus", "/org/freedesktop/DBus", DBus.class);
      return bus.NameHasOwner(Bluez.BUS_NAME) && bus.GetNameOwner(Bluez.BUS_NAME).equals(bluezOwner);
    } catch (DBusException | RuntimeException e) {
      return false;
    }
  }

  private void runUntilRestart() throws InterruptedException {
    long checkEvery = 30_000;
    long lastCheck = System.nanoTime();
    while (!closed) {
      boolean check;
      synchronized (lock) {
        if (restart) return;
        if (!ownerCheck) lock.wait(Math.max(10, Math.min(watchdog.toMillis() / 4, 5_000)));
        if (restart || closed) return;
        check = ownerCheck || System.nanoTime() - lastCheck > checkEvery * 1_000_000;
        ownerCheck = false;
      }
      if (check) {
        lastCheck = System.nanoTime();
        if (!sameOwner()) {
          requestRestart("bluetoothd stopped or restarted; starting the discovery again.");
          return;
        }
      }
      Instant last = lastAdvert;
      if (last != null && Duration.between(last, clock.instant()).compareTo(watchdog) >= 0) {
        watchdogRestarts.incrementAndGet();
        note(
            "Bluetooth: no advert at all for "
                + seconds(watchdog)
                + " on "
                + key.adapter()
                + "; stopping and starting the discovery (some controllers stall silently).");
        restartScan();
        lastAdvert = clock.instant();
      }
    }
  }

  /** Until when a 'Discovering: false' is our own watchdog's stop, not a stall (nanoTime). */
  private volatile long ownStopUntil;

  /**
   * The adapter changed: switched off or blocked (rfkill) ends the discovery, so start over, which
   * says why in words (blocked) or switches it on again; a discovery that stopped by itself (not by
   * our watchdog) is started again at once rather than at the watchdog's next look.
   */
  private void adapterChanged(Map<String, Variant<?>> changed) {
    Object powered = value(changed.get("Powered"));
    Object powerState = value(changed.get("PowerState"));
    Object discovering = value(changed.get("Discovering"));
    if ("off-blocked".equals(powerState) || Boolean.FALSE.equals(powered)) {
      requestRestart(
          "The adapter "
              + key.adapter()
              + " was switched off (bluetoothd stopping, rfkill, or bluetoothctl power off); starting again.");
    } else if (Boolean.FALSE.equals(discovering) && System.nanoTime() > ownStopUntil) {
      requestRestart("The discovery on " + key.adapter() + " stopped; starting it again.");
    }
  }

  private void restartScan() {
    DBusConnection c;
    synchronized (lock) {
      c = connection;
    }
    if (c == null) return;
    try {
      Adapter1 adapter = c.getRemoteObject(Bluez.BUS_NAME, Bluez.adapterPath(key.adapter()), Adapter1.class);
      ownStopUntil = System.nanoTime() + 3_000_000_000L;
      try {
        adapter.StopDiscovery();
      } catch (DBusExecutionException e) {
        // not running any more: start it below
      }
      adapter.SetDiscoveryFilter(
          Map.of("Transport", new Variant<>("le"), "DuplicateData", new Variant<>(Boolean.TRUE)));
      adapter.StartDiscovery();
    } catch (DBusException | DBusExecutionException e) {
      requestRestart("The watchdog could not restart the discovery: " + words(e));
    }
  }

  private void deliver(Advert a) {
    if (a == null) return;
    lastAdvert = a.seenAt();
    adverts.incrementAndGet();
    for (Listener l : listeners) {
      try {
        l.advert(a);
      } catch (RuntimeException e) {
        // a listener's failure never stops the others
      }
    }
  }

  private void closeConnection() {
    DBusConnection c;
    synchronized (lock) {
      c = connection;
      connection = null;
    }
    if (c == null) return;
    try {
      Adapter1 adapter = c.getRemoteObject(Bluez.BUS_NAME, Bluez.adapterPath(key.adapter()), Adapter1.class);
      adapter.StopDiscovery();
    } catch (DBusException | RuntimeException e) {
      // gone already, or another client's discovery: closing the connection ends ours anyway
    }
    try {
      c.disconnect();
    } catch (RuntimeException e) {
      // closing anyway
    }
  }

  private static Object value(Variant<?> v) {
    return v == null ? null : v.getValue();
  }

  private Refusal failure(Throwable e) {
    if (Refusal.mentions(e, "AccessDenied")) return Refusal.bluezAccessDenied();
    if (Refusal.mentions(e, "ServiceUnknown") || Refusal.mentions(e, "NameHasNoOwner")) return Refusal.bluezNotRunning();
    return new Refusal("BlueZ refused: " + words(e));
  }

  private String words(Throwable e) {
    if (e instanceof DBusExecutionException x && x.getType() != null) {
      if (Refusal.mentions(e, "AccessDenied")) return Refusal.bluezAccessDenied().getMessage();
      return x.getType() + (x.getMessage() != null ? ": " + x.getMessage() : "");
    }
    return Refusal.plain(e);
  }

  /** For tests. */
  List<Listener> listeners() {
    return new ArrayList<>(listeners);
  }
}
