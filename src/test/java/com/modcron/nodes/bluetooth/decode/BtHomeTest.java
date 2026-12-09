// SPDX-License-Identifier: Apache-2.0
package com.modcron.nodes.bluetooth.decode;

import static org.assertj.core.api.Assertions.assertThat;

import com.modcron.nodes.bluetooth.Advert;
import com.modcron.nodes.bluetooth.Hex;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import org.junit.jupiter.api.Test;

/** BTHome v2 against the examples published at bthome.io (format and encryption pages). */
class BtHomeTest {
  static final String ADDRESS = "54:48:E6:8F:80:A5";
  static final byte[] KEY = Hex.parse("231d39c1d7cc1ab1aee224cd096db932");

  final BtHome bthome = new BtHome();

  static Advert advert(String address, String serviceDataHex) {
    TreeMap<String, byte[]> sd = new TreeMap<>();
    sd.put("fcd2", Hex.parse(serviceDataHex));
    return new Advert("hci0", address, "public", null, -60, null, null, sd, List.of(), null);
  }

  Outcome.Reading read(String hex) {
    Outcome o = bthome.decode(advert(ADDRESS, hex), DeviceKeys.NONE, new Counters());
    assertThat(o).isInstanceOf(Outcome.Reading.class);
    return (Outcome.Reading) o;
  }

  @Test
  void theFormatPagesExampleTemperatureAndHumidity() {
    Outcome.Reading r = read("4002c40903bf13");
    assertThat(r.values()).containsExactly(Map.entry("temperature", 25.0), Map.entry("humidity", 50.55));
    assertThat(r.units()).containsEntry("temperature", "°C").containsEntry("humidity", "%");
    assertThat(r.encrypted()).isFalse();
    assertThat(r.decoder()).isEqualTo("bthome");
  }

  @Test
  void theTablesExamples() {
    assertThat(read("400161").values()).containsEntry("battery", 97L);
    assertThat(read("4002ca09").values()).containsEntry("temperature", 25.06);
    assertThat(read("4004138a01").values()).containsEntry("pressure", 1008.83);
    assertThat(read("40451101").values()).containsEntry("temperature", 27.3);
    assertThat(read("4057ea").values()).containsEntry("temperature", -22L);
    assertThat(read("4058ea").values()).containsEntry("temperature", -7.7);
    assertThat(read("400c020c").values()).containsEntry("voltage", 3.074);
    assertThat(read("405c02fbffff").values()).containsEntry("power", -12.78);
    assertThat(read("405bea0234ea").values()).containsEntry("count", -365690134L);
    assertThat(read("40630057d0ff").values()).containsEntry("acceleration", -3.123456);
    assertThat(read("404d12138a14").values()).containsEntry("energy", 344593.17);
    assertThat(read("401a01").values()).containsEntry("door", true);
    assertThat(read("402100").values()).containsEntry("motion", false);
    assertThat(read("40530c48656c6c6f20576f726c6421").values()).containsEntry("text", "Hello World!");
    assertThat(read("40540c48656c6c6f20576f726c6421").values()).containsEntry("raw", "48656c6c6f20576f726c6421");
    assertThat(read("40505d396164").values()).containsEntry("timestamp", "2023-05-14T19:41:17Z");
    assertThat(read("40f100010204").values()).containsEntry("firmware_version", "4.2.1.0");
    assertThat(read("40f2000106").values()).containsEntry("firmware_version", "6.1.0");
    assertThat(read("403c0103").values()).containsEntry("dimmer", "rotate_left 3");
    assertThat(read("403b010305").values()).containsEntry("command", "0305");
  }

  @Test
  void buttonEventsOfTwoButtonsAreNumbered() {
    assertThat(read("443a003a01").values()).containsExactly(Map.entry("button", "none"), Map.entry("button_2", "press"));
  }

  @Test
  void parsingStopsAtAnUnknownObjectKeepingWhatCameBefore() {
    assertThat(read("4002ca09fe0102").values()).containsExactly(Map.entry("temperature", 25.06));
  }

  @Test
  void aTruncatedObjectEndsTheReading() {
    assertThat(read("4002ca0903bf").values()).containsExactly(Map.entry("temperature", 25.06));
  }

  @Test
  void thePacketIdIsTheCounterAndARepeatIsLeftUndecoded() {
    Counters counters = new Counters();
    Outcome first = bthome.decode(advert(ADDRESS, "40000902ca09"), DeviceKeys.NONE, counters);
    assertThat(((Outcome.Reading) first).counter()).isEqualTo(9L);
    assertThat(((Outcome.Reading) first).values()).doesNotContainKey("packet_id");
    assertThat(bthome.decode(advert(ADDRESS, "40000902ca09"), DeviceKeys.NONE, counters))
        .isEqualTo(new Outcome.Undecoded("repeat of the last advert"));
    assertThat(bthome.decode(advert(ADDRESS, "40000a02ca09"), DeviceKeys.NONE, counters))
        .isInstanceOf(Outcome.Reading.class);
  }

  @Test
  void otherVersionsAreLeftUndecoded() {
    Outcome o = bthome.decode(advert(ADDRESS, "2002ca09"), DeviceKeys.NONE, new Counters());
    assertThat(o).isEqualTo(new Outcome.Undecoded("BTHome version 1 (only version 2 is read)"));
  }

  @Test
  void theEncryptionPagesExampleDecrypts() {
    DeviceKeys keys = new DeviceKeys(Map.of(ADDRESS, KEY));
    Outcome o = bthome.decode(advert(ADDRESS, "41e445f3c9962b332211006c7c4519"), keys, new Counters());
    assertThat(o).isInstanceOf(Outcome.Reading.class);
    Outcome.Reading r = (Outcome.Reading) o;
    assertThat(r.values()).containsExactly(Map.entry("temperature", 25.06), Map.entry("humidity", 50.55));
    assertThat(r.encrypted()).isTrue();
    assertThat(r.counter()).isEqualTo(1122867L);
  }

  @Test
  void anEncryptedAdvertWithoutAKeyIsLeftUndecoded() {
    Outcome o = bthome.decode(advert(ADDRESS, "41e445f3c9962b332211006c7c4519"), DeviceKeys.NONE, new Counters());
    assertThat(o).isEqualTo(new Outcome.Undecoded("encrypted BTHome advert; no key for this device"));
  }

  @Test
  void aWrongKeyFailsInWordsNamingTheDeviceNotTheKey() {
    byte[] wrong = Hex.parse("00000000000000000000000000000000");
    DeviceKeys keys = new DeviceKeys(Map.of(ADDRESS, wrong));
    Outcome o = bthome.decode(advert(ADDRESS, "41e445f3c9962b332211006c7c4519"), keys, new Counters());
    assertThat(o).isInstanceOf(Outcome.Failed.class);
    assertThat(((Outcome.Failed) o).words())
        .isEqualTo(
            "The encrypted BTHome advert does not decrypt with the key given for 54:48:E6:8F:80:A5: the"
                + " key is wrong, or the advert was changed on the way.")
        .doesNotContain("231d39");
  }

  @Test
  void aChangedByteFailsTheCheck() {
    DeviceKeys keys = new DeviceKeys(Map.of(ADDRESS, KEY));
    Outcome o = bthome.decode(advert(ADDRESS, "41e445f3c9962c332211006c7c4519"), keys, new Counters());
    assertThat(o).isInstanceOf(Outcome.Failed.class);
  }

  @Test
  void anotherAddressWithTheSameBytesFailsTheCheck() {
    // the address is part of the nonce: an advert copied to another address does not decrypt
    DeviceKeys keys = new DeviceKeys(Map.of("54:48:E6:8F:80:A6", KEY));
    Outcome o = bthome.decode(advert("54:48:E6:8F:80:A6", "41e445f3c9962b332211006c7c4519"), keys, new Counters());
    assertThat(o).isInstanceOf(Outcome.Failed.class);
  }

  @Test
  void aRepeatedCounterIsUndecodedAndALowerOneIsRefused() throws Exception {
    DeviceKeys keys = new DeviceKeys(Map.of(ADDRESS, KEY));
    Counters counters = new Counters();
    assertThat(bthome.decode(advert(ADDRESS, encrypted(1122867, "02ca09")), keys, counters)).isInstanceOf(Outcome.Reading.class);
    assertThat(bthome.decode(advert(ADDRESS, encrypted(1122867, "02ca09")), keys, counters))
        .isEqualTo(new Outcome.Undecoded("repeat of the last advert"));
    Outcome lower = bthome.decode(advert(ADDRESS, encrypted(5, "02ca09")), keys, counters);
    assertThat(lower).isInstanceOf(Outcome.Failed.class);
    assertThat(((Outcome.Failed) lower).words()).contains("has counter 5, lower than the 1122867 seen before");
    assertThat(bthome.decode(advert(ADDRESS, encrypted(1122868, "02cb09")), keys, counters))
        .isInstanceOf(Outcome.Reading.class);
  }

  @Test
  void theEncryptionPagesCipherTextIsWhatWeEncrypt() throws Exception {
    assertThat(encrypted(1122867, "02ca0903bf13")).isEqualTo("41e445f3c9962b332211006c7c4519");
  }

  /** Service data as a device with KEY at ADDRESS would send it. */
  static String encrypted(long counter, String plainHex) throws Exception {
    byte[] ctr = {(byte) counter, (byte) (counter >> 8), (byte) (counter >> 16), (byte) (counter >> 24)};
    byte[] nonce = Hex.parse("5448e68f80a5" + "d2fc" + "41" + Hex.of(ctr));
    byte[][] out = Aes.ccmEncrypt(KEY, nonce, Hex.parse(plainHex), 4);
    return "41" + Hex.of(out[0]) + Hex.of(ctr) + Hex.of(out[1]);
  }
}
