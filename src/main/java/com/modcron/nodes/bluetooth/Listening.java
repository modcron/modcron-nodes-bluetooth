// SPDX-License-Identifier: Apache-2.0
package com.modcron.nodes.bluetooth;

import com.modcron.node.ConnectionLease;
import com.modcron.node.ConnectionNeed;
import com.modcron.node.ConnectionsFull;
import com.modcron.node.TriggerHost;
import com.modcron.nodes.bluetooth.bluez.Discoveries;
import com.modcron.nodes.bluetooth.bluez.Discovery;
import java.time.Duration;
import java.util.HexFormat;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.Consumer;

/**
 * A trigger's place in its adapter's shared discovery: the connection lease, the alarm while the
 * discovery can't run, and a bounded hand-off so the trigger's work never holds the discovery or
 * the other nodes. Adverts that don't fit in the hand-off are dropped and counted.
 */
final class Listening implements AutoCloseable {
  /** Adverts waiting for one node at most. */
  static final int HAND_OFF = 256;

  /**
   * What a shared discovery holds, charged once however many nodes use it: dbus-java's connection
   * and buffers, and the device cache at its fullest (2048 devices).
   */
  static final long DISCOVERY_BYTES = 3L * 1024 * 1024;

  /** dbus-java's threads per connection: the reader and one each for signals, calls, returns, errors. */
  static final int DISCOVERY_THREADS = 5;

  /** The connection a node of this service declares: one per bus and adapter. */
  static ConnectionNeed need(AdapterService s) {
    String k = s.busAddressOrDefault() + "|" + s.adapterName();
    byte[] h;
    try {
      h = java.security.MessageDigest.getInstance("SHA-256").digest(k.getBytes(java.nio.charset.StandardCharsets.UTF_8));
    } catch (java.security.NoSuchAlgorithmException e) {
      throw new IllegalStateException(e);
    }
    return new ConnectionNeed(
        "bluez:" + HexFormat.of().formatHex(h, 0, 8), "bluez", DISCOVERY_BYTES, DISCOVERY_THREADS);
  }

  private final TriggerHost<?> host;
  private final AdapterService service;
  private final Consumer<Advert> work;
  private final ArrayBlockingQueue<Advert> queue = new ArrayBlockingQueue<>(HAND_OFF);
  private final AtomicLong dropped = new AtomicLong();
  private final Object stateLock = new Object();
  private volatile boolean closed;
  private ConnectionLease lease;
  private Discoveries.Membership membership;
  private Thread worker;
  private Thread waiter;

  /**
   * @param work what the node does with each advert, on its own thread
   */
  Listening(TriggerHost<?> host, AdapterService service, Consumer<Advert> work) {
    this.host = host;
    this.service = service;
    this.work = work;
  }

  private volatile String discoveryTrouble;

  /**
   * Ends an alarm the node raised for something else (a refusing flow): the node has one alarm, so
   * the discovery's own trouble, if there is any now, takes its place instead of being cleared.
   */
  void endOtherAlarm() {
    String t = discoveryTrouble;
    if (t != null && !"starting".equals(t)) host.alarm(t);
    else host.clearAlarm();
  }

  long dropped() {
    return dropped.get();
  }

  /** Takes the connection's place and joins the discovery; if the server has no room, waits for it. */
  void start() {
    worker = Thread.ofVirtual().name("bluetooth-node-" + host.node().id()).start(this::drain);
    if (!tryJoin()) {
      waiter =
          Thread.ofVirtual()
              .start(
                  () -> {
                    while (!closed && !tryJoin()) {
                      try {
                        Thread.sleep(Duration.ofSeconds(30));
                      } catch (InterruptedException e) {
                        return;
                      }
                    }
                  });
    }
  }

  private boolean tryJoin() {
    synchronized (stateLock) {
      if (closed) return true;
      try {
        lease = host.connections().open(need(service));
      } catch (ConnectionsFull e) {
        host.alarm(
            "Bluetooth: the server has no room for another connection now ("
                + e.getMessage()
                + "); trying again every 30 seconds.");
        return false;
      } catch (UnsupportedOperationException e) {
        lease = null; // a host without connection leases (some test hosts)
      }
      membership =
          Discoveries.join(
              new Discovery.Key(service.busAddressOrDefault(), service.adapterName()),
              service.switchOnOrDefault(),
              service.watchdog(),
              new Discovery.Listener() {
                @Override
                public void advert(Advert advert) {
                  if (!queue.offer(advert)) dropped.incrementAndGet();
                }

                @Override
                public void status(String trouble) {
                  status(trouble, trouble);
                }

                @Override
                public void status(String trouble, String alarmWords) {
                  discoveryTrouble = alarmWords;
                  if (closed) return;
                  if (trouble == null) {
                    host.clearAlarm();
                    host.log().info("Bluetooth: discovery running on " + service.adapterName() + ".");
                  } else if (!"starting".equals(trouble)) {
                    host.alarm(alarmWords);
                  }
                }

                @Override
                public void note(String line) {
                  if (!closed) host.log().info(line);
                }
              });
      return true;
    }
  }

  private void drain() {
    long lastDropReport = System.nanoTime();
    long droppedReported = 0;
    while (!closed) {
      Advert a;
      try {
        a = queue.poll(1, TimeUnit.SECONDS);
      } catch (InterruptedException e) {
        if (closed) return;
        continue; // only close() ends the hand-off: an interrupt from elsewhere must not stop it
      }
      if (a != null) {
        try {
          work.accept(a);
        } catch (RuntimeException e) {
          host.log().warn("Bluetooth: an advert could not be handled: " + e.getMessage());
        }
      }
      long d = dropped.get();
      if (d > droppedReported && System.nanoTime() - lastDropReport > 60_000_000_000L) {
        host.log()
            .warn(
                "Bluetooth: "
                    + (d - droppedReported)
                    + " adverts dropped in the last minute: they came faster than this node"
                    + " handles them. Narrow the node's filters to fewer devices.");
        droppedReported = d;
        lastDropReport = System.nanoTime();
      }
    }
  }

  @Override
  public void close() {
    synchronized (stateLock) {
      closed = true;
      if (membership != null) membership.close();
      membership = null;
      if (lease != null) lease.close();
      lease = null;
    }
    if (waiter != null) waiter.interrupt();
    if (worker != null) worker.interrupt();
    queue.clear();
  }
}
