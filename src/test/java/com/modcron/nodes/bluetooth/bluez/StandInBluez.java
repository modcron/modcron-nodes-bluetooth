// SPDX-License-Identifier: Apache-2.0
package com.modcron.nodes.bluetooth.bluez;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import org.freedesktop.dbus.DBusPath;
import org.freedesktop.dbus.bin.EmbeddedDBusDaemon;
import org.freedesktop.dbus.connections.impl.DBusConnection;
import org.freedesktop.dbus.connections.impl.DBusConnectionBuilder;
import org.freedesktop.dbus.errors.AccessDenied;
import org.freedesktop.dbus.exceptions.DBusException;
import org.freedesktop.dbus.exceptions.DBusExecutionException;
import org.freedesktop.dbus.interfaces.ObjectManager;
import org.freedesktop.dbus.interfaces.Properties;
import org.freedesktop.dbus.types.UInt16;
import org.freedesktop.dbus.types.Variant;

/**
 * A stand-in for the host: a D-Bus daemon on a Unix socket in a temporary folder, and a stand-in
 * bluetoothd on it that owns org.bluez, exports an adapter and the object manager, and sends
 * device signals as BlueZ does. It can be stopped and started (a bluetoothd restart), refuse calls
 * as D-Bus does for a user outside the bluetooth group, report the adapter blocked, and the whole
 * daemon can go away.
 */
public final class StandInBluez implements AutoCloseable {
  final Path dir;
  public final String address;
  private EmbeddedDBusDaemon daemon;
  private DBusConnection bluez;

  public volatile boolean deny;
  public volatile boolean blocked;
  volatile boolean powered = true;
  volatile String adapterName = "hci0";
  final AtomicInteger starts = new AtomicInteger();
  final AtomicInteger stops = new AtomicInteger();
  final AtomicReference<Map<String, Variant<?>>> lastFilter = new AtomicReference<>();
  final Map<String, Map<String, Variant<?>>> knownDevices = new LinkedHashMap<>();

  public StandInBluez() throws Exception {
    dir = Files.createTempDirectory("standin-dbus");
    address = "unix:path=" + dir.resolve("system_bus_socket");
    startDaemon();
  }

  public void startDaemon() throws Exception {
    daemon = new EmbeddedDBusDaemon(address + ",listen=true");
    daemon.setServiceLoaderClassLoader(getClass().getClassLoader());
    daemon.startInBackgroundAndWait(10_000);
    // that returns when the socket is bound, which is before the daemon's own thread runs: wait
    // for the thread, so a first client does not meet a daemon that is not yet serving
    long end = System.nanoTime() + java.util.concurrent.TimeUnit.SECONDS.toNanos(10);
    while (!daemon.isRunning()) {
      if (System.nanoTime() > end) throw new IllegalStateException("the stand-in D-Bus daemon did not start serving within 10 s");
      Thread.sleep(10);
    }
  }

  public void stopDaemon() throws IOException {
    stopBluez();
    if (daemon != null) daemon.close();
    daemon = null;
    Files.deleteIfExists(dir.resolve("system_bus_socket"));
  }

  final class AdapterObject implements StandInAdapter1, Properties {
    final String path;

    AdapterObject(String path) {
      this.path = path;
    }

    void check() {
      if (deny) throw new AccessDenied("Rejected send message, 1 matched rules; type=\"method_call\"");
    }

    @Override
    public void StartDiscovery() {
      check();
      starts.incrementAndGet();
    }

    @Override
    public void StopDiscovery() {
      check();
      stops.incrementAndGet();
    }

    @Override
    public void SetDiscoveryFilter(Map<String, Variant<?>> filter) {
      check();
      lastFilter.set(filter);
    }

    @Override
    public void RemoveDevice(DBusPath device) {}

    @Override
    @SuppressWarnings("unchecked")
    public <A> A Get(String iface, String name) {
      check();
      return (A) props().get(name).getValue();
    }

    @Override
    public <A> void Set(String iface, String name, A value) {
      check();
      if ("Powered".equals(name)) {
        Object v = value instanceof Variant<?> var ? var.getValue() : value;
        if (blocked) {
          DBusExecutionException e = new DBusExecutionException("Blocked through rfkill");
          e.setType("org.bluez.Error.Blocked");
          throw e;
        }
        powered = Boolean.TRUE.equals(v);
      }
    }

    @Override
    public Map<String, Variant<?>> GetAll(String iface) {
      check();
      return props();
    }

    Map<String, Variant<?>> props() {
      Map<String, Variant<?>> m = new HashMap<>();
      m.put("Powered", new Variant<>(powered && !blocked));
      m.put("PowerState", new Variant<>(blocked ? "off-blocked" : powered ? "on" : "off"));
      m.put("Address", new Variant<>("00:1A:7D:DA:71:13"));
      return m;
    }

    @Override
    public String getObjectPath() {
      return path;
    }
  }

  final class Root implements ObjectManager {
    @Override
    public Map<DBusPath, Map<String, Map<String, Variant<?>>>> GetManagedObjects() {
      if (deny) throw new AccessDenied("Rejected send message, 1 matched rules; type=\"method_call\"");
      Map<DBusPath, Map<String, Map<String, Variant<?>>>> m = new HashMap<>();
      if (adapterName != null)
        m.put(
            new DBusPath("/org/bluez/" + adapterName),
            Map.of("org.bluez.Adapter1", new AdapterObject("/org/bluez/" + adapterName).props()));
      for (Map.Entry<String, Map<String, Variant<?>>> d : knownDevices.entrySet())
        m.put(new DBusPath(d.getKey()), Map.of("org.bluez.Device1", d.getValue()));
      return m;
    }

    @Override
    public String getObjectPath() {
      return "/";
    }
  }

  /** Starts bluetoothd: takes org.bluez and exports its objects. */
  public void startBluez() throws DBusException {
    bluez = connect();
    bluez.exportObject("/", new Root());
    if (adapterName != null) bluez.exportObject("/org/bluez/" + adapterName, new AdapterObject("/org/bluez/" + adapterName));
    bluez.requestBusName("org.bluez");
  }

  /** How often the stand-in tries to sign in to its daemon before it says it cannot. */
  static final int SIGN_IN_TRIES = 10;

  /**
   * Signs in to the daemon. The embedded daemon, just started and busy (a loaded machine), now and
   * then answers the very first Hello of a connection with "Broken pipe" and drops it (its start
   * call returns once the socket is bound, before its thread and accept loop run, and it offers no
   * signal for the accept loop being ready); the connection is made again, as a real client of a
   * bus does. Only that answer is tried again, a bounded number of times; any other failure, and
   * the last one, is thrown as it is.
   */
  private DBusConnection connect() throws DBusException {
    DBusException last = null;
    for (int i = 1; i <= SIGN_IN_TRIES; i++) {
      try {
        return builder(address).withShared(false).build();
      } catch (DBusException e) {
        if (!String.valueOf(e.getMessage()).contains("Broken pipe")) throw e;
        last = e;
        try {
          Thread.sleep(100L * i);
        } catch (InterruptedException ie) {
          Thread.currentThread().interrupt();
          throw e;
        }
      }
    }
    throw new DBusException("the stand-in daemon dropped its sign-in " + SIGN_IN_TRIES + " times: " + last.getMessage());
  }

  /**
   * A connection builder for the stand-in's own side, which runs the library unrelocated (so it
   * can't use the plugin's helper, which in the jar is relocated); like it, without a machine id.
   */
  static DBusConnectionBuilder builder(String address) {
    try {
      var c = DBusConnectionBuilder.class.getDeclaredConstructor(org.freedesktop.dbus.connections.BusAddress.class, String.class);
      c.setAccessible(true);
      return c.newInstance(org.freedesktop.dbus.connections.BusAddress.of(address), "b1e7007bb1e7007bb1e7007bb1e7007b");
    } catch (ReflectiveOperationException e) {
      throw new IllegalStateException(e);
    }
  }

  /** Stops bluetoothd: its connection goes, so org.bluez loses its owner. */
  public void stopBluez() {
    if (bluez != null) {
      try {
        bluez.releaseBusName("org.bluez");
      } catch (DBusException | RuntimeException e) {
        // disconnecting below releases it anyway
      }
      bluez.disconnect();
    }
    bluez = null;
  }

  static String devicePath(String adapter, String address) {
    return "/org/bluez/" + adapter + "/dev_" + address.replace(':', '_');
  }

  /** A new device, as InterfacesAdded. */
  public void deviceAdded(String address, Integer rssi, Map<Integer, byte[]> manufacturer) throws DBusException {
    String path = devicePath(adapterName, address);
    Map<String, Variant<?>> props = new HashMap<>();
    props.put("Address", new Variant<>(address));
    props.put("AddressType", new Variant<>("random"));
    if (rssi != null) props.put("RSSI", new Variant<>((short) (int) rssi));
    if (manufacturer != null) props.put("ManufacturerData", manufacturerVariant(manufacturer));
    bluez.sendMessage(
        new ObjectManager.InterfacesAdded("/", new DBusPath(path), Map.of("org.bluez.Device1", props)));
  }

  /** A device's properties changed, as PropertiesChanged. */
  public void deviceChanged(String address, Integer rssi, Map<Integer, byte[]> manufacturer, Map<String, byte[]> service)
      throws DBusException {
    Map<String, Variant<?>> props = new HashMap<>();
    if (rssi != null) props.put("RSSI", new Variant<>((short) (int) rssi));
    if (manufacturer != null) props.put("ManufacturerData", manufacturerVariant(manufacturer));
    if (service != null) {
      Map<String, Variant<?>> sd = new HashMap<>();
      service.forEach((k, v) -> sd.put(k, new Variant<>(v)));
      props.put("ServiceData", new Variant<>(sd, "a{sv}"));
    }
    bluez.sendMessage(
        new Properties.PropertiesChanged(devicePath(adapterName, address), "org.bluez.Device1", props, List.of()));
  }

  /** The adapter's properties changed, as BlueZ says it: Powered, PowerState, Discovering. */
  public void adapterChanged(Map<String, Object> changed) throws DBusException {
    Map<String, Variant<?>> props = new HashMap<>();
    changed.forEach((k, v) -> props.put(k, new Variant<>(v)));
    bluez.sendMessage(new Properties.PropertiesChanged("/org/bluez/" + adapterName, "org.bluez.Adapter1", props, List.of()));
  }

  /** rfkill block: the adapter goes off-blocked, as BlueZ reports it. */
  public void block() throws DBusException {
    blocked = true;
    adapterChanged(Map.of("Powered", false, "PowerState", "off-blocked", "Discovering", false));
  }

  /** rfkill unblock: the adapter comes back off (BlueZ powers it on when asked). */
  public void unblock() throws DBusException {
    blocked = false;
    powered = false;
    adapterChanged(Map.of("PowerState", "off"));
  }

  public void deviceRemoved(String address) throws DBusException {
    bluez.sendMessage(
        new ObjectManager.InterfacesRemoved("/", new DBusPath(devicePath(adapterName, address)), List.of("org.bluez.Device1")));
  }

  private static Variant<?> manufacturerVariant(Map<Integer, byte[]> m) {
    Map<UInt16, Variant<?>> md = new HashMap<>();
    m.forEach((k, v) -> md.put(new UInt16(k), new Variant<>(v)));
    return new Variant<>(md, "a{qv}");
  }

  @Override
  public void close() throws IOException {
    stopDaemon();
    try (var s = Files.list(dir)) {
      s.forEach(p -> p.toFile().delete());
    }
    Files.deleteIfExists(dir);
  }
}
