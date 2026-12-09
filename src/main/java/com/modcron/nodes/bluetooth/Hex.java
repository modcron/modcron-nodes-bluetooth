// SPDX-License-Identifier: Apache-2.0
package com.modcron.nodes.bluetooth;

import java.util.HexFormat;

/** Bytes as lowercase hex, and back, accepting colons, spaces and dashes between the digits. */
public final class Hex {
  private static final HexFormat HEX = HexFormat.of();

  private Hex() {}

  public static String of(byte[] bytes) {
    return HEX.formatHex(bytes);
  }

  /**
   * The bytes written in {@code text}; separators (colon, space, dash) and a leading 0x are
   * allowed.
   *
   * @throws IllegalArgumentException with words when it isn't hex
   */
  public static byte[] parse(String text) {
    if (text == null) throw new IllegalArgumentException("no hex given");
    String t = text.strip();
    if (t.startsWith("0x") || t.startsWith("0X")) t = t.substring(2);
    t = t.replace(":", "").replace(" ", "").replace("-", "");
    if (t.length() % 2 != 0) throw new IllegalArgumentException("an odd number of hex digits");
    try {
      return HEX.parseHex(t);
    } catch (IllegalArgumentException e) {
      throw new IllegalArgumentException("not hex digits");
    }
  }

  /** The reverse of {@code bytes}, as a new array. */
  public static byte[] reversed(byte[] bytes) {
    byte[] r = new byte[bytes.length];
    for (int i = 0; i < bytes.length; i++) r[i] = bytes[bytes.length - 1 - i];
    return r;
  }
}
