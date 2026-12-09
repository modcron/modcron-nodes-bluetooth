// SPDX-License-Identifier: Apache-2.0
package com.modcron.nodes.bluetooth;

import java.time.Duration;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * How many adverts a node passes on: at most one per device per interval unless the device's data
 * changed, and at most a number per second in all. With DuplicateData on, a busy street is a steady
 * flood of valid adverts; this keeps it to results, never a backed-up server. Not thread-safe: one
 * node's thread calls it.
 */
public final class RateLimit {
  /** The most devices remembered; the longest unseen are forgotten first. */
  static final int MAX_DEVICES = 2048;

  private record Last(Instant at, Advert advert) {}

  private final Duration perDevice;
  private final int perSecond;
  private final Map<String, Last> last =
      new LinkedHashMap<>(64, 0.75f, true) {
        @Override
        protected boolean removeEldestEntry(Map.Entry<String, Last> eldest) {
          return size() > MAX_DEVICES;
        }
      };
  private long secondStart = Long.MIN_VALUE;
  private int inSecond;
  private long overCap;

  /**
   * @param perDevice at most one advert per device per this time unless its data changed; zero
   *     passes every advert
   * @param perSecond at most this many adverts a second in all; 0 for no cap
   */
  public RateLimit(Duration perDevice, int perSecond) {
    this.perDevice = perDevice;
    this.perSecond = perSecond;
  }

  /** How many adverts the cap per second held back. */
  public long overCap() {
    return overCap;
  }

  /** True when this advert is passed on (and remembered as the device's last). */
  public boolean pass(Advert a) {
    Instant at = a.seenAt() == null ? Instant.now() : a.seenAt();
    Last l = last.get(a.address());
    if (l != null && !perDevice.isZero()) {
      boolean changed = !a.sameDataAs(l.advert());
      if (!changed && Duration.between(l.at(), at).compareTo(perDevice) < 0) return false;
    }
    if (perSecond > 0) {
      long sec = at.getEpochSecond();
      if (sec != secondStart) {
        secondStart = sec;
        inSecond = 0;
      }
      if (inSecond >= perSecond) {
        overCap++;
        return false;
      }
      inSecond++;
    }
    last.put(a.address(), new Last(at, a));
    return true;
  }
}
