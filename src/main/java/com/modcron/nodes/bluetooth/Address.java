// SPDX-License-Identifier: Apache-2.0
package com.modcron.nodes.bluetooth;

import java.util.Locale;
import java.util.regex.Pattern;

/**
 * A Bluetooth device address as people and BlueZ write it: six bytes, most significant first,
 * upper-case hex with colons ({@code AA:BB:CC:DD:EE:FF}).
 */
public final class Address {
  private static final Pattern SHAPE = Pattern.compile("(?i)[0-9a-f]{2}([:-]?[0-9a-f]{2}){5}");

  private Address() {}

  /** True when {@code text} is six hex bytes, with or without colons or dashes. */
  public static boolean valid(String text) {
    return text != null && SHAPE.matcher(text.strip()).matches();
  }

  /**
   * {@code text} in the canonical form.
   *
   * @throws IllegalArgumentException with words when it isn't an address
   */
  public static String canonical(String text) {
    if (!valid(text))
      throw new IllegalArgumentException(
          "'" + text + "' is not a Bluetooth address such as AA:BB:CC:DD:EE:FF");
    String hex = text.strip().replace(":", "").replace("-", "").toUpperCase(Locale.ROOT);
    StringBuilder b = new StringBuilder(17);
    for (int i = 0; i < 12; i += 2) {
      if (i > 0) b.append(':');
      b.append(hex, i, i + 2);
    }
    return b.toString();
  }

  /** The six bytes, most significant first. */
  public static byte[] bytes(String address) {
    return Hex.parse(canonical(address));
  }

  /**
   * The address of a BlueZ device object path such as {@code /org/bluez/hci0/dev_AA_BB_CC_DD_EE_FF},
   * or null when the path names no device.
   */
  public static String ofDevicePath(String path) {
    int i = path.lastIndexOf("/dev_");
    if (i < 0) return null;
    String a = path.substring(i + 5).replace('_', ':');
    return valid(a) ? canonical(a) : null;
  }
}
