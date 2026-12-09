// SPDX-License-Identifier: Apache-2.0
package com.modcron.nodes.bluetooth.decode;

import com.modcron.nodes.bluetooth.Advert;

/**
 * Turns one kind of sensor advert into a reading. A decoder claims an advert by its company id or
 * service UUID ({@link #claims}); the registry asks the decoders in order and the first that claims
 * an advert decodes it.
 */
public interface Decoder {
  /** The decoder's id in payloads and settings: {@code bthome}, {@code victron}. Permanent. */
  String id();

  /** True when the advert is of this decoder's kind (cheap: a key lookup, no decryption). */
  boolean claims(Advert advert);

  /**
   * Decodes an advert this decoder claims.
   *
   * @param keys the per-device keys the node was given
   * @param counters the last counters seen per device, for replay checks; the decoder updates it
   */
  Outcome decode(Advert advert, DeviceKeys keys, Counters counters);
}
