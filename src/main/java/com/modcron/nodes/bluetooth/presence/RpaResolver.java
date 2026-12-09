// SPDX-License-Identifier: Apache-2.0
package com.modcron.nodes.bluetooth.presence;

import com.modcron.nodes.bluetooth.Address;
import com.modcron.nodes.bluetooth.Hex;
import java.security.GeneralSecurityException;
import java.security.MessageDigest;
import java.util.Arrays;
import javax.crypto.Cipher;
import javax.crypto.spec.SecretKeySpec;

/**
 * Tells whether a resolvable private address (RPA) belongs to the device with an identity
 * resolving key (IRK), as the Bluetooth Core Specification describes (Vol 3, Part H, 2.2.2): the
 * address's low 24 bits (hash) must equal {@code ah(IRK, prand)}, the low 24 bits of {@code
 * AES-128(IRK, 0x00 x 13 || prand)}, with prand its high 24 bits.
 *
 * <p><b>Key byte order.</b> The specification writes the key most significant byte first; BlueZ
 * stores it ({@code [IdentityResolvingKey] Key=} in {@code /var/lib/bluetooth/.../info}) least
 * significant byte first, the reverse. {@link KeyOrder#AUTO} tries both: a wrong match needs a
 * 24-bit hash to agree by chance (1 in 16.7 million per address and key) and is reported as the
 * order that matched, so a user can pin it.
 */
public final class RpaResolver {

  /** How the key's hex was written. */
  public enum KeyOrder {
    /** As BlueZ stores it: least significant byte first. */
    BLUEZ,
    /** As the specification writes it: most significant byte first. */
    SPEC,
    /** Either: tried as BlueZ stores it first, then as the specification writes it. */
    AUTO
  }

  /** Which order matched, or null for no match. */
  public record Match(KeyOrder order) {}

  private final Cipher[] ciphers;
  private final KeyOrder[] orders;

  /**
   * @param keyHex the IRK, 16 bytes as 32 hex digits (colons or spaces allowed)
   * @throws IllegalArgumentException with words when the key isn't 16 bytes of hex
   */
  public RpaResolver(String keyHex, KeyOrder order) {
    byte[] key;
    try {
      key = Hex.parse(keyHex);
    } catch (IllegalArgumentException e) {
      throw new IllegalArgumentException("The identity resolving key is " + e.getMessage() + ".");
    }
    if (key.length != 16)
      throw new IllegalArgumentException(
          "The identity resolving key has " + key.length + " bytes; it needs 16 (32 hex digits).");
    byte[] spec = order == KeyOrder.SPEC ? key : Hex.reversed(key);
    try {
      if (order == KeyOrder.AUTO) {
        ciphers = new Cipher[] {cipher(Hex.reversed(key)), cipher(key)};
        orders = new KeyOrder[] {KeyOrder.BLUEZ, KeyOrder.SPEC};
      } else {
        ciphers = new Cipher[] {cipher(spec)};
        orders = new KeyOrder[] {order};
      }
    } catch (GeneralSecurityException e) {
      throw new IllegalStateException("AES is not available in this Java runtime", e);
    } finally {
      Arrays.fill(key, (byte) 0);
    }
  }

  private static Cipher cipher(byte[] specOrderKey) throws GeneralSecurityException {
    Cipher c = Cipher.getInstance("AES/ECB/NoPadding");
    c.init(Cipher.ENCRYPT_MODE, new SecretKeySpec(specOrderKey, "AES"));
    return c;
  }

  /** True when the address is resolvable private: its top two bits are 01. */
  public static boolean isResolvable(String address) {
    if (!Address.valid(address)) return false;
    int top = Address.bytes(address)[0] & 0xC0;
    return top == 0x40;
  }

  /** The order that resolved {@code address} with this key, or null when it is not this device's. */
  public synchronized Match resolve(String address) {
    if (!isResolvable(address)) return null;
    byte[] a = Address.bytes(address);
    byte[] block = new byte[16];
    System.arraycopy(a, 0, block, 13, 3);
    byte[] hash = Arrays.copyOfRange(a, 3, 6);
    for (int i = 0; i < ciphers.length; i++) {
      byte[] out;
      try {
        out = ciphers[i].doFinal(block);
      } catch (GeneralSecurityException e) {
        throw new IllegalStateException(e);
      }
      if (MessageDigest.isEqual(Arrays.copyOfRange(out, 13, 16), hash)) return new Match(orders[i]);
    }
    return null;
  }

  /** {@code ah(IRK, prand)} for a key in the specification's order: for tests and tools. */
  static byte[] ah(byte[] specOrderKey, byte[] prand) throws GeneralSecurityException {
    byte[] block = new byte[16];
    System.arraycopy(prand, 0, block, 13, 3);
    byte[] out = cipher(specOrderKey).doFinal(block);
    return Arrays.copyOfRange(out, 13, 16);
  }
}
