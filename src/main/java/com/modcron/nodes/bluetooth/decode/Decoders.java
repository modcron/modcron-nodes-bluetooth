// SPDX-License-Identifier: Apache-2.0
package com.modcron.nodes.bluetooth.decode;

import com.modcron.nodes.bluetooth.Advert;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/**
 * The plugin's decoder registry: every decoder it knows, in the order they are asked. A new
 * decoder (Ruuvi, SwitchBot, Govee) is one class added here.
 */
public final class Decoders {
  /** Every decoder, in order. */
  public static final List<Decoder> ALL = List.of(new BtHome(), new Victron());

  private final List<Decoder> chosen;

  /** The decoders with these ids, in the registry's order; all of them for null or empty. */
  public Decoders(List<String> ids) {
    List<Decoder> c = new ArrayList<>();
    for (Decoder d : ALL) if (ids == null || ids.isEmpty() || ids.contains(d.id())) c.add(d);
    this.chosen = List.copyOf(c);
  }

  /** The ids the registry knows. */
  public static List<String> ids() {
    return ALL.stream().map(Decoder::id).toList();
  }

  /** The first chosen decoder's outcome that claims the advert, or Undecoded when none does. */
  public Outcome decode(Advert advert, DeviceKeys keys, Counters counters) {
    for (Decoder d : chosen) {
      if (d.claims(advert)) return d.decode(advert, keys, counters);
    }
    return new Outcome.Undecoded("no decoder for this advert");
  }

  /** For tests and help: the registry as id → kind of advert it reads. */
  public static Map<String, String> described() {
    return Map.of(
        "bthome", "BTHome v2 service data (UUID fcd2), plain or encrypted",
        "victron", "Victron Instant Readout manufacturer data (company 0x02e1), encrypted");
  }
}
