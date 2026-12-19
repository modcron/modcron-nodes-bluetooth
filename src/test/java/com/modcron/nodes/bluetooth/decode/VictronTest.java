// SPDX-License-Identifier: Apache-2.0
package com.modcron.nodes.bluetooth.decode;

import static org.assertj.core.api.Assertions.assertThat;

import com.modcron.nodes.bluetooth.Advert;
import com.modcron.nodes.bluetooth.Hex;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import org.junit.jupiter.api.Test;

/**
 * Victron Instant Readout against adverts captured from real devices with their keys, as published
 * with the open-source victron-ble project's tests (public domain, the Unlicense).
 */
class VictronTest {
  static final String ADDRESS = "C0:FF:EE:00:00:01";
  final Victron victron = new Victron();

  static Advert advert(String manufacturerHex) {
    TreeMap<Integer, byte[]> md = new TreeMap<>();
    md.put(0x02E1, Hex.parse(manufacturerHex));
    return new Advert("hci0", ADDRESS, "public", null, -70, null, md, null, List.of(), null);
  }

  Outcome.Reading read(String data, String key) {
    Outcome o = victron.decode(advert(data), new DeviceKeys(Map.of(ADDRESS, Hex.parse(key))), new Counters());
    assertThat(o).isInstanceOf(Outcome.Reading.class);
    return (Outcome.Reading) o;
  }

  @Test
  void aSolarCharger() {
    Outcome.Reading r = read("100242a0016207adceb37b605d7e0ee21b24df5c", "adeccb947395801a4dd45a2eaa44bf17");
    assertThat(r.kind()).isEqualTo("solar charger");
    assertThat(r.values())
        .containsEntry("charge_state", "absorption")
        .containsEntry("charger_error", 0L)
        .containsEntry("battery_voltage", 13.88)
        .containsEntry("battery_current", 1.4)
        .containsEntry("yield_today", 30L)
        .containsEntry("solar_power", 19L)
        .containsEntry("load_current", 0.0);
    assertThat(r.units()).containsEntry("battery_voltage", "V").containsEntry("solar_power", "W");
    assertThat(r.encrypted()).isTrue();
  }

  @Test
  void aBatteryMonitor() {
    Outcome.Reading r = read("100289a302b040af925d09a4d89aa0128bdef48c6298a9", "aff4d0995b7d1e176c0c33ecb9e70dcd");
    assertThat(r.kind()).isEqualTo("battery monitor");
    assertThat(r.values())
        .containsEntry("remaining_minutes", null)
        .containsEntry("voltage", 12.53)
        .containsEntry("alarm", 0L)
        .containsEntry("current", 0.0)
        .containsEntry("consumed_ah", -50.0)
        .containsEntry("state_of_charge", 50.0)
        .doesNotContainKeys("starter_voltage", "midpoint_voltage", "temperature");
  }

  @Test
  void aDcEnergyMeterWithItsStarterVoltage() {
    Outcome.Reading r = read("100289a30d787fafde83ccec982199fd815286", "aff4d0995b7d1e176c0c33ecb9e70dcd");
    assertThat(r.kind()).isEqualTo("DC energy meter");
    assertThat(r.values())
        .containsEntry("voltage", 12.52)
        .containsEntry("current", 0.0)
        .containsEntry("starter_voltage", -0.01);
  }

  @Test
  void aDcDcConverter() {
    Outcome.Reading r = read("1000c0a304121d64ca8d442b90bbdf6a8cba", "64ba49f1a8562e45197a8e1fe50d7658");
    assertThat(r.kind()).isEqualTo("DC/DC converter");
    assertThat(r.values())
        .containsEntry("device_state", "off")
        .containsEntry("charger_error", 0L)
        .containsEntry("input_voltage", 13.15)
        .containsEntry("output_voltage", null);
  }

  @Test
  void aWrongKeyIsSaidByItsCheckByteWithoutNamingTheKey() {
    Outcome o =
        victron.decode(
            advert("100242a0016207adceb37b605d7e0ee21b24df5c"),
            new DeviceKeys(Map.of(ADDRESS, Hex.parse("ffffffffffffffffffffffffffffffff"))),
            new Counters());
    assertThat(o).isInstanceOf(Outcome.Failed.class);
    assertThat(((Outcome.Failed) o).words()).contains("does not match the key given for it").doesNotContain("ffff");
  }

  @Test
  void noKeyLeavesItUndecodedAndARepeatToo() {
    assertThat(victron.decode(advert("100242a0016207adceb37b605d7e0ee21b24df5c"), DeviceKeys.NONE, new Counters()))
        .isEqualTo(new Outcome.Undecoded("Victron advert; no key for this device"));
    Counters c = new Counters();
    DeviceKeys k = new DeviceKeys(Map.of(ADDRESS, Hex.parse("adeccb947395801a4dd45a2eaa44bf17")));
    assertThat(victron.decode(advert("100242a0016207adceb37b605d7e0ee21b24df5c"), k, c)).isInstanceOf(Outcome.Reading.class);
    assertThat(victron.decode(advert("100242a0016207adceb37b605d7e0ee21b24df5c"), k, c))
        .isEqualTo(new Outcome.Undecoded("repeat of the last advert"));
  }

  @Test
  void theRegistryAsksBtHomeThenVictronAndPassesTheRest() {
    Decoders all = new Decoders(null);
    DeviceKeys k = new DeviceKeys(Map.of(ADDRESS, Hex.parse("adeccb947395801a4dd45a2eaa44bf17")));
    assertThat(all.decode(advert("100242a0016207adceb37b605d7e0ee21b24df5c"), k, new Counters())).isInstanceOf(Outcome.Reading.class);
    Advert apple = new Advert("hci0", ADDRESS, null, null, -50, null, new TreeMap<>(Map.of(0x004C, Hex.parse("0215"))), null, List.of(), null);
    assertThat(all.decode(apple, k, new Counters())).isEqualTo(new Outcome.Undecoded("no decoder for this advert"));
    Decoders onlyBtHome = new Decoders(List.of("bthome"));
    assertThat(onlyBtHome.decode(advert("100242a0016207adceb37b605d7e0ee21b24df5c"), k, new Counters()))
        .isEqualTo(new Outcome.Undecoded("no decoder for this advert"));
    assertThat(Decoders.ids()).containsExactly("bthome", "victron");
  }
}
