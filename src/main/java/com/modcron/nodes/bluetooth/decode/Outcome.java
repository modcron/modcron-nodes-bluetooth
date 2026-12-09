// SPDX-License-Identifier: Apache-2.0
package com.modcron.nodes.bluetooth.decode;

import java.util.LinkedHashMap;
import java.util.Map;

/** What decoding an advert gave: a reading, an advert left undecoded (and why), or a failure. */
public sealed interface Outcome {

  /**
   * A reading: named values (numbers, booleans or text) and their units.
   *
   * @param decoder the decoder's id
   * @param kind what the device is, when the advert says (a Victron record type such as "solar
   *     charger"), or null
   * @param encrypted whether the advert was encrypted
   * @param counter the advert's packet id or counter, or null
   */
  record Reading(
      String decoder,
      String kind,
      Map<String, Object> values,
      Map<String, String> units,
      boolean encrypted,
      Long counter)
      implements Outcome {
    public Reading {
      values = java.util.Collections.unmodifiableMap(new LinkedHashMap<>(values));
      units = java.util.Collections.unmodifiableMap(new LinkedHashMap<>(units));
    }
  }

  /**
   * Not decoded, as expected on a busy street: no decoder claims it, it is encrypted and the node
   * has no key for the device, or it repeats one already decoded.
   */
  record Undecoded(String reason) implements Outcome {}

  /**
   * A device the node has a key for sent an advert that does not decode with it: a wrong key, a
   * changed advert, a replayed counter, or a layout the decoder doesn't know. In words, never
   * naming the key.
   */
  record Failed(String decoder, String words) implements Outcome {}
}
