// SPDX-License-Identifier: Apache-2.0
package com.modcron.nodes.bluetooth.presence;

import com.modcron.nodes.bluetooth.Advert;
import java.util.Locale;

/**
 * An iBeacon advert: Apple manufacturer data (company 0x004c) of type 0x02, length 0x15, then a
 * 16-byte proximity UUID, a 2-byte major and minor (big-endian) and the measured power at 1 m.
 */
public record IBeacon(String uuid, int major, int minor, int measuredPower) {
  public static final int APPLE = 0x004C;

  /** The iBeacon in this advert, or null. */
  public static IBeacon of(Advert a) {
    byte[] d = a.manufacturerData(APPLE);
    if (d == null || d.length < 23 || d[0] != 0x02 || d[1] != 0x15) return null;
    StringBuilder u = new StringBuilder(36);
    for (int i = 0; i < 16; i++) {
      if (i == 4 || i == 6 || i == 8 || i == 10) u.append('-');
      u.append(String.format(Locale.ROOT, "%02x", d[2 + i] & 0xFF));
    }
    int major = (d[18] & 0xFF) << 8 | (d[19] & 0xFF);
    int minor = (d[20] & 0xFF) << 8 | (d[21] & 0xFF);
    return new IBeacon(u.toString(), major, minor, d[22]);
  }

  /** True when this beacon is the one given: the UUID, and the major and minor when given. */
  public boolean is(String wantUuid, Integer wantMajor, Integer wantMinor) {
    return uuid.equalsIgnoreCase(wantUuid.strip())
        && (wantMajor == null || wantMajor == major)
        && (wantMinor == null || wantMinor == minor);
  }
}
