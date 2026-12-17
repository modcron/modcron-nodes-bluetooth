// SPDX-License-Identifier: Apache-2.0
package com.modcron.nodes.bluetooth;

import static org.assertj.core.api.Assertions.assertThat;

import com.modcron.node.Message;
import com.modcron.testing.NodeHarness;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

/** BLE Decode in a real engine: adverts as BLE In sends them in, readings out. */
class BleDecodeTest {
  static final String BTHOME_PLAIN =
      "{\"address\":\"A4:C1:38:00:00:01\",\"rssi\":-61,\"serviceData\":{\"0000fcd2-0000-1000-8000-00805f9b34fb\":\"4002c40903bf13\"},\"seenAt\":\"2026-12-09T10:00:00Z\"}";
  static final String BTHOME_ENCRYPTED =
      "{\"address\":\"54:48:E6:8F:80:A5\",\"serviceData\":{\"fcd2\":\"41e445f3c9962b332211006c7c4519\"}}";
  static final String VICTRON =
      "{\"address\":\"C0:FF:EE:00:00:01\",\"manufacturerData\":{\"0x02e1\":\"100242a0016207adceb37b605d7e0ee21b24df5c\"}}";

  @Test
  void aPlainBtHomeAdvertGivesAReadingWithItsUnits() {
    try (NodeHarness h =
        NodeHarness.of(BleDecode.class)
            .config(Map.of("devices", List.of(Map.of("address", "a4:c1:38:00:00:01", "name", "Greenhouse"))))
            .start()) {
      h.send(BTHOME_PLAIN);
      Message m = h.next("out", Duration.ofSeconds(5));
      assertThat(m.payload().get("name").asString()).isEqualTo("Greenhouse");
      assertThat(m.payload().get("decoder").asString()).isEqualTo("bthome");
      assertThat(m.payload().get("values").get("temperature").asDouble()).isEqualTo(25.0);
      assertThat(m.payload().get("values").get("humidity").asDouble()).isEqualTo(50.55);
      assertThat(m.payload().get("units").get("temperature").asString()).isEqualTo("°C");
      assertThat(m.payload().get("rssi").asInt()).isEqualTo(-61);
      assertThat(m.payload().get("encrypted").asBoolean()).isFalse();
    }
  }

  @Test
  void anEncryptedBtHomeAdvertDecryptsWithTheKeyFromASecret() {
    try (NodeHarness h =
        NodeHarness.of(BleDecode.class)
            .secret("door-key", "231d39c1d7cc1ab1aee224cd096db932")
            .config(Map.of("devices", List.of(Map.of("address", "54:48:E6:8F:80:A5", "key", "door-key"))))
            .start()) {
      h.send(BTHOME_ENCRYPTED);
      Message m = h.next("out", Duration.ofSeconds(5));
      assertThat(m.payload().get("values").get("temperature").asDouble()).isEqualTo(25.06);
      assertThat(m.payload().get("encrypted").asBoolean()).isTrue();
      assertThat(m.payload().get("counter").asLong()).isEqualTo(1122867L);
    }
  }

  @Test
  void aVictronAdvertDecrypts() {
    try (NodeHarness h =
        NodeHarness.of(BleDecode.class)
            .secret("mppt", "adeccb947395801a4dd45a2eaa44bf17")
            .config(Map.of("devices", List.of(Map.of("address", "C0:FF:EE:00:00:01", "name", "Roof", "key", "mppt"))))
            .start()) {
      h.send(VICTRON);
      Message m = h.next("out", Duration.ofSeconds(5));
      assertThat(m.payload().get("kind").asString()).isEqualTo("solar charger");
      assertThat(m.payload().get("values").get("battery_voltage").asDouble()).isEqualTo(13.88);
      assertThat(m.payload().get("values").get("charge_state").asString()).isEqualTo("absorption");
    }
  }

  @Test
  void otherAdvertsAndEncryptedOnesWithoutAKeyGoToUndecodedWithTheReason() {
    try (NodeHarness h = NodeHarness.of(BleDecode.class).start()) {
      h.send("{\"address\":\"11:22:33:44:55:66\",\"manufacturerData\":{\"0x004c\":\"0215\"}}");
      Message m = h.next("undecoded", Duration.ofSeconds(5));
      assertThat(m.payload().get("undecoded").asString()).isEqualTo("no decoder for this advert");
      assertThat(m.payload().get("address").asString()).isEqualTo("11:22:33:44:55:66");
      h.send(BTHOME_ENCRYPTED);
      assertThat(h.next("undecoded", Duration.ofSeconds(5)).payload().get("undecoded").asString())
          .isEqualTo("encrypted BTHome advert; no key for this device");
    }
  }

  @Test
  void aWrongKeyGoesToTheErrorOutputInWordsWithoutTheKey() {
    try (NodeHarness h =
        NodeHarness.of(BleDecode.class)
            .secret("door-key", "00000000000000000000000000000001")
            .config(Map.of("devices", List.of(Map.of("address", "54:48:E6:8F:80:A5", "key", "door-key"))))
            .start()) {
      h.send(BTHOME_ENCRYPTED);
      Message e = h.nextError();
      assertThat(e.error().what())
          .contains("does not decrypt with the key given for 54:48:E6:8F:80:A5")
          .doesNotContain("00000000000000000000000000000001");
    }
  }

  @Test
  void somethingThatIsNotAnAdvertIsRefusedInWords() {
    try (NodeHarness h = NodeHarness.of(BleDecode.class).start()) {
      h.send("{\"temperature\": 20}");
      assertThat(h.nextError().error().what())
          .isEqualTo("BLE Decode: payload is not an advert: The advert has no address such as AA:BB:CC:DD:EE:FF (field 'address').");
      h.send("{\"address\":\"11:22:33:44:55:66\",\"serviceData\":{\"fcd2\":\"zz\"}}");
      assertThat(h.nextError().error().what()).contains("'serviceData.fcd2' is not hex digits.");
    }
  }

  @Test
  void aRepeatGoesToUndecodedUnlessRepeatsArePassed() {
    try (NodeHarness h = NodeHarness.of(BleDecode.class).start()) {
      String advert = "{\"address\":\"A4:C1:38:00:00:01\",\"serviceData\":{\"fcd2\":\"40000902ca09\"}}";
      h.send(advert);
      h.next("out", Duration.ofSeconds(5));
      h.send(advert);
      assertThat(h.next("undecoded", Duration.ofSeconds(5)).payload().get("undecoded").asString()).isEqualTo("repeat of the last advert");
    }
    try (NodeHarness h = NodeHarness.of(BleDecode.class).config(Map.of("passRepeats", true)).start()) {
      String advert = "{\"address\":\"A4:C1:38:00:00:01\",\"serviceData\":{\"fcd2\":\"40000902ca09\"}}";
      h.send(advert);
      h.send(advert);
      h.next("out", Duration.ofSeconds(5));
      h.next("out", Duration.ofSeconds(5));
    }
  }

  @Test
  void aNodeWithNoAdapterServiceGetsOneLineAboutItFromTheDraftCheck() {
    for (Class<?> type : java.util.List.of(BleIn.class, BlePresence.class)) {
      Throwable refused =
          org.assertj.core.api.Assertions.catchThrowable(
              () -> NodeHarness.of(type.asSubclass(com.modcron.node.TriggerNode.class)).config(java.util.Map.of("adapter", "")).start());
      String said = String.valueOf(refused == null ? null : refused.getMessage());
      // the server's own line only: the node adds no second "Choose … service" of its own
      assertThat(said.split("Choose an? ", -1)).as(type.getSimpleName() + ": " + said).hasSize(2);
    }
  }
}
