// SPDX-License-Identifier: Apache-2.0
package com.modcron.nodes.bluetooth.bluez;

import java.time.Clock;
import java.time.Duration;
import java.util.HashMap;
import java.util.Map;

/**
 * The plugin's discoveries: one per bus and adapter, however many nodes use it. The first node to
 * join starts it; the last to leave stops it, closing its connection and thread, so a replaced
 * plugin leaves nothing running.
 */
public final class Discoveries {
  private static final Map<Discovery.Key, Discovery> RUNNING = new HashMap<>();

  private Discoveries() {}

  /** A node's place in a discovery: close it when the node stops. Closing twice does nothing. */
  public static final class Membership implements AutoCloseable {
    private final Discovery discovery;
    private final Discovery.Listener listener;
    private boolean closed;

    private Membership(Discovery discovery, Discovery.Listener listener) {
      this.discovery = discovery;
      this.listener = listener;
    }

    public Discovery discovery() {
      return discovery;
    }

    @Override
    public void close() {
      Discovery stop = null;
      synchronized (RUNNING) {
        if (closed) return;
        closed = true;
        discovery.remove(listener);
        if (!discovery.hasListeners() && RUNNING.get(discovery.key()) == discovery) {
          RUNNING.remove(discovery.key());
          stop = discovery;
        }
      }
      if (stop != null) stop.close();
    }
  }

  /**
   * Joins the discovery for this bus and adapter, starting it if none runs. Settings (switching
   * the adapter on, the watchdog time) are the first joiner's while it runs.
   */
  public static Membership join(
      Discovery.Key key, boolean powerOn, Duration watchdog, Discovery.Listener listener) {
    return join(key, powerOn, watchdog, Discovery.FIRST_WAIT, Clock.systemUTC(), listener);
  }

  static Membership join(
      Discovery.Key key,
      boolean powerOn,
      Duration watchdog,
      Duration firstWait,
      Clock clock,
      Discovery.Listener listener) {
    synchronized (RUNNING) {
      Discovery d = RUNNING.get(key);
      boolean fresh = d == null;
      if (fresh) {
        d = new Discovery(key, powerOn, watchdog, firstWait, clock);
        RUNNING.put(key, d);
      }
      d.add(listener);
      if (fresh) d.start();
      return new Membership(d, listener);
    }
  }

  /** How many discoveries run: for tests. */
  public static int running() {
    synchronized (RUNNING) {
      return RUNNING.size();
    }
  }
}
