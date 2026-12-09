// SPDX-License-Identifier: Apache-2.0
package com.modcron.nodes.bluetooth.decode;

import java.util.LinkedHashMap;
import java.util.Map;

/**
 * The last counter (encrypted adverts) or packet id (plain adverts) seen per device and decoder, so
 * a repeated advert is left undecoded and a replayed encrypted one is refused. Bounded: the devices
 * seen longest ago are forgotten first.
 */
public final class Counters {
  /** The most devices remembered per node. */
  public static final int MAX_DEVICES = 1024;

  private final Map<String, Long> last =
      new LinkedHashMap<>(64, 0.75f, true) {
        @Override
        protected boolean removeEldestEntry(Map.Entry<String, Long> eldest) {
          return size() > MAX_DEVICES;
        }
      };

  /** The last value for this device and decoder, or null. */
  public synchronized Long last(String decoder, String address) {
    return last.get(decoder + "/" + address);
  }

  public synchronized void remember(String decoder, String address, long value) {
    last.put(decoder + "/" + address, value);
  }

  public synchronized int size() {
    return last.size();
  }
}
