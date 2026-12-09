// SPDX-License-Identifier: Apache-2.0
package com.modcron.nodes.bluetooth;

import java.util.Locale;
import java.util.regex.Pattern;

/** Bluetooth UUIDs: 16- and 32-bit short forms widened onto the Bluetooth base UUID. */
public final class Uuids {
  private static final String BASE_TAIL = "-0000-1000-8000-00805f9b34fb";
  private static final Pattern FULL =
      Pattern.compile("(?i)[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}");
  private static final Pattern SHORT = Pattern.compile("(?i)(0x)?([0-9a-f]{4}|[0-9a-f]{8})");

  private Uuids() {}

  public static boolean valid(String text) {
    if (text == null) return false;
    String t = text.strip();
    return FULL.matcher(t).matches() || SHORT.matcher(t).matches();
  }

  /**
   * The full lower-case UUID: {@code fcd2} and {@code 0xFCD2} become {@code
   * 0000fcd2-0000-1000-8000-00805f9b34fb}.
   *
   * @throws IllegalArgumentException with words when it isn't a UUID
   */
  public static String full(String text) {
    if (!valid(text))
      throw new IllegalArgumentException(
          "'" + text + "' is not a service UUID such as fcd2 or 0000fcd2-0000-1000-8000-00805f9b34fb");
    String t = text.strip().toLowerCase(Locale.ROOT);
    if (FULL.matcher(t).matches()) return t;
    if (t.startsWith("0x")) t = t.substring(2);
    return (t.length() == 4 ? "0000" + t : t) + BASE_TAIL;
  }
}
