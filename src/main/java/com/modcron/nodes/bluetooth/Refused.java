// SPDX-License-Identifier: Apache-2.0
package com.modcron.nodes.bluetooth;

import com.modcron.node.Logger;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.LongSupplier;

/**
 * Adverts the flow refused (backed up, or the node disabled): dropped, never queued, and said in
 * the node log: the first at once, then at most once a minute with the count.
 */
final class Refused {
  static final long EVERY_NANOS = 60_000_000_000L;

  private final Logger log;
  private final java.util.function.Consumer<String> alarm;
  private final Runnable clearAlarm;
  private boolean alarmed;
  private final LongSupplier nanos;
  private final AtomicLong count = new AtomicLong();
  private volatile long lastReport;
  private volatile String lastWhy;

  Refused(Logger log, java.util.function.Consumer<String> alarm, Runnable clearAlarm, LongSupplier nanos) {
    this.log = log;
    this.alarm = alarm;
    this.clearAlarm = clearAlarm;
    this.nanos = nanos;
    this.lastReport = nanos.getAsLong() - EVERY_NANOS;
  }

  /** An advert the flow refused: counted, and the alarm raised while refusals last. */
  void one(String why) {
    count.incrementAndGet();
    lastWhy = why;
    synchronized (this) {
      if (!alarmed) {
        alarmed = true;
        alarm.accept(
            "BLE In: the flow is refusing adverts ("
                + why
                + "); they are dropped, never queued, until it takes messages again.");
      }
    }
    report(false);
  }

  /** An advert the flow took: ends the alarm, and says what was dropped meanwhile. */
  void sent() {
    synchronized (this) {
      if (!alarmed) return;
      alarmed = false;
      clearAlarm.run();
    }
    report(true);
  }

  /** Says what is counted and not yet said: when a minute has passed, or now. */
  synchronized void report(boolean now) {
    if (count.get() == 0) return;
    if (!now && nanos.getAsLong() - lastReport < EVERY_NANOS) return;
    long n = count.getAndSet(0);
    if (n == 0) return;
    lastReport = nanos.getAsLong();
    log.warn(
        "BLE In: "
            + n
            + (n == 1 ? " advert was" : " adverts were")
            + " not sent: the flow refused "
            + (n == 1 ? "it" : "them")
            + (lastWhy != null ? " (" + lastWhy + ")" : "")
            + ". Adverts are dropped, never queued, while the flow is backed up or the node is"
            + " disabled; narrow the filters or speed up the flow.");
  }
}
