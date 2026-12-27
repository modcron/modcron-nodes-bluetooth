// SPDX-License-Identifier: Apache-2.0
package com.modcron.nodes.bluetooth.decode;

import java.security.GeneralSecurityException;
import java.security.MessageDigest;
import java.util.Arrays;
import javax.crypto.Cipher;
import javax.crypto.spec.SecretKeySpec;

/**
 * The two AES modes sensor adverts use, on the JDK's AES block cipher: CCM (RFC 3610; the JDK has
 * no CCM mode), as BTHome uses it, and CTR with a little-endian counter, as Victron uses it.
 */
final class Aes {
  private Aes() {}

  private static Cipher ecb(byte[] key) throws GeneralSecurityException {
    Cipher c = Cipher.getInstance("AES/ECB/NoPadding");
    c.init(Cipher.ENCRYPT_MODE, new SecretKeySpec(key, "AES"));
    return c;
  }

  /**
   * Decrypts and checks AES-CCM without associated data.
   *
   * @param nonce 7 to 13 bytes
   * @param mic the message integrity check, of 4, 6, 8, 10, 12, 14 or 16 bytes
   * @return the plain text, or null when the message integrity check fails (a wrong key, or the
   *     advert was changed)
   */
  static byte[] ccmDecrypt(byte[] key, byte[] nonce, byte[] cipherText, byte[] mic)
      throws GeneralSecurityException {
    int l = 15 - nonce.length;
    int m = mic.length;
    Cipher aes = ecb(key);
    byte[] plain = new byte[cipherText.length];
    byte[] a = new byte[16];
    a[0] = (byte) (l - 1);
    System.arraycopy(nonce, 0, a, 1, nonce.length);
    for (int i = 0; i * 16 < cipherText.length; i++) {
      setCounter(a, l, i + 1);
      byte[] s = aes.doFinal(a);
      for (int j = 0; j < 16 && i * 16 + j < cipherText.length; j++)
        plain[i * 16 + j] = (byte) (cipherText[i * 16 + j] ^ s[j]);
    }
    setCounter(a, l, 0);
    byte[] s0 = aes.doFinal(a);
    byte[] b = new byte[16];
    b[0] = (byte) (8 * ((m - 2) / 2) + (l - 1));
    System.arraycopy(nonce, 0, b, 1, nonce.length);
    setCounter(b, l, plain.length);
    byte[] x = aes.doFinal(b);
    for (int i = 0; i < plain.length; i += 16) {
      for (int j = 0; j < 16 && i + j < plain.length; j++) x[j] ^= plain[i + j];
      x = aes.doFinal(x);
    }
    byte[] expected = new byte[m];
    for (int j = 0; j < m; j++) expected[j] = (byte) (x[j] ^ s0[j]);
    if (!MessageDigest.isEqual(expected, mic)) {
      Arrays.fill(plain, (byte) 0);
      return null;
    }
    return plain;
  }

  /** Encrypts with AES-CCM: for tests, which build adverts as a device would. */
  static byte[][] ccmEncrypt(byte[] key, byte[] nonce, byte[] plain, int micLength)
      throws GeneralSecurityException {
    int l = 15 - nonce.length;
    Cipher aes = ecb(key);
    byte[] b = new byte[16];
    b[0] = (byte) (8 * ((micLength - 2) / 2) + (l - 1));
    System.arraycopy(nonce, 0, b, 1, nonce.length);
    setCounter(b, l, plain.length);
    byte[] x = aes.doFinal(b);
    for (int i = 0; i < plain.length; i += 16) {
      for (int j = 0; j < 16 && i + j < plain.length; j++) x[j] ^= plain[i + j];
      x = aes.doFinal(x);
    }
    byte[] a = new byte[16];
    a[0] = (byte) (l - 1);
    System.arraycopy(nonce, 0, a, 1, nonce.length);
    byte[] out = new byte[plain.length];
    for (int i = 0; i * 16 < plain.length; i++) {
      setCounter(a, l, i + 1);
      byte[] s = aes.doFinal(a);
      for (int j = 0; j < 16 && i * 16 + j < plain.length; j++)
        out[i * 16 + j] = (byte) (plain[i * 16 + j] ^ s[j]);
    }
    setCounter(a, l, 0);
    byte[] s0 = aes.doFinal(a);
    byte[] mic = new byte[micLength];
    for (int j = 0; j < micLength; j++) mic[j] = (byte) (x[j] ^ s0[j]);
    return new byte[][] {out, mic};
  }

  /** The last {@code l} bytes of the block: {@code value}, big-endian. */
  private static void setCounter(byte[] block, int l, int value) {
    for (int i = 0; i < l; i++) block[15 - i] = (byte) (value >>> (8 * i));
  }

  /**
   * AES-CTR whose 128-bit counter block starts at {@code initial} (little-endian, the rest zero)
   * and counts up little-endian, as Victron Instant Readout uses it.
   */
  static byte[] ctrLittleEndian(byte[] key, int initial, byte[] data)
      throws GeneralSecurityException {
    Cipher aes = ecb(key);
    byte[] counter = new byte[16];
    counter[0] = (byte) initial;
    counter[1] = (byte) (initial >>> 8);
    byte[] out = new byte[data.length];
    for (int i = 0; i < data.length; i += 16) {
      byte[] s = aes.doFinal(counter);
      for (int j = 0; j < 16 && i + j < data.length; j++) out[i + j] = (byte) (data[i + j] ^ s[j]);
      for (int k = 0; k < 16 && ++counter[k] == 0; k++) {}
    }
    return out;
  }
}
