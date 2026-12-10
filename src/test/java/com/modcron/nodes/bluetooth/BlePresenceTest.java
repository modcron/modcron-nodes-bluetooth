// SPDX-License-Identifier: Apache-2.0
package com.modcron.nodes.bluetooth;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;

import com.modcron.node.Message;
import com.modcron.nodes.bluetooth.bluez.StandInBluez;
import com.modcron.testing.NodeHarness;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

/** BLE Presence in a real engine, against a stand-in D-Bus daemon and bluetoothd. */
class BlePresenceTest {
  /**
   * How long a failing test waits before it says so: every wait here ends the moment its condition
   * is met, so this is a ceiling for a starved machine, never a delay.
   */
  static final Duration CEILING = Duration.ofSeconds(60);

  StandInBluez host;

  @BeforeEach
  void up() throws Exception {
    host = new StandInBluez();
    host.startBluez();
  }

  @AfterEach
  void down() throws Exception {
    host.close();
  }

  NodeHarness.Builder harness(List<Map<String, Object>> devices) {
    return NodeHarness.of(BlePresence.class)
        .service("radio", new AdapterService("hci0", host.address, true, 5))
        .config(Map.of("adapter", "radio", "devices", devices, "smoothing", "none", "awayMinutes", 3));
  }

  void awaitRunning(NodeHarness h) {
    await().atMost(CEILING).until(() -> h.log().stream().anyMatch(l -> l.contains("discovery running on hci0")));
  }

  @Test
  void aBeaconArrivesAndLeavesWithOneMessageEach() throws Exception {
    try (NodeHarness h = harness(List.of(Map.of("name", "Keys", "address", "c0:00:00:00:00:01"))).start()) {
      awaitRunning(h);
      host.deviceAdded("C0:00:00:00:00:01", -60, null);
      Message arrived = h.next("out", CEILING);
      assertThat(arrived.payload().get("device").asString()).isEqualTo("Keys");
      assertThat(arrived.payload().get("state").asString()).isEqualTo("present");
      assertThat(arrived.payload().get("previous").asString()).isEqualTo("unknown");
      assertThat(arrived.payload().get("address").asString()).isEqualTo("C0:00:00:00:00:01");
      for (int i = 0; i < 10; i++) host.deviceChanged("C0:00:00:00:00:01", -61, null, null);
      h.expectNothing(Duration.ofMillis(300));
      h.advance(Duration.ofMinutes(3).plusSeconds(5));
      Message away = h.next("out", CEILING);
      assertThat(away.payload().get("state").asString()).isEqualTo("away");
      assertThat(away.payload().get("previous").asString()).isEqualTo("present");
      assertThat(away.payload().get("lastSeen").isString()).isTrue();
      assertThat(h.context(com.modcron.node.Context.Level.NODE).get("presence").get("Keys").asString()).isEqualTo("away");
    }
  }

  @Test
  void aPhoneIsRecognisedByItsIdentityResolvingKeyUnderAPrivateAddress() throws Exception {
    // the key and address are the Bluetooth Core Specification's sample (Vol 3, Part H, D.7), the key
    // written as BlueZ stores it
    try (NodeHarness h =
        harness(List.of(Map.of("name", "Phone", "irk", "phone-irk")))
            .secret("phone-irk", "9B7D390AA610103405ADC857A33402EC")
            .start()) {
      awaitRunning(h);
      host.deviceAdded("70:81:94:0D:FB:AB", -50, null); // not this phone
      host.deviceAdded("70:81:94:0D:FB:AA", -50, null);
      Message m = h.next("out", CEILING);
      assertThat(m.payload().get("device").asString()).isEqualTo("Phone");
      assertThat(m.payload().get("address").asString()).isEqualTo("70:81:94:0D:FB:AA");
      assertThat(h.log()).anyMatch(l -> l.contains("Phone's key matched in bluez byte order"));
      h.expectNothing(Duration.ofMillis(200));
    }
  }

  @Test
  void anIBeaconIsRecognisedByItsUuidMajorAndMinor() throws Exception {
    byte[] ibeacon = Hex.parse("0215" + "fda50693a4e24fb1afcfc6eb07647825" + "0001" + "0002" + "c5");
    try (NodeHarness h =
        harness(List.of(Map.of("name", "Fob", "beaconUuid", "FDA50693-A4E2-4FB1-AFCF-C6EB07647825", "beaconMajor", 1, "beaconMinor", 2)))
            .start()) {
      awaitRunning(h);
      byte[] other = Hex.parse("0215" + "fda50693a4e24fb1afcfc6eb07647825" + "0001" + "0003" + "c5");
      host.deviceAdded("C1:00:00:00:00:01", -60, Map.of(0x004C, other));
      host.deviceAdded("C1:00:00:00:00:02", -60, Map.of(0x004C, ibeacon));
      Message m = h.next("out", CEILING);
      assertThat(m.payload().get("device").asString()).isEqualTo("Fob");
      assertThat(m.payload().get("address").asString()).isEqualTo("C1:00:00:00:00:02");
    }
  }

  @Test
  void aRestartReportsOnlyRealChanges() throws Exception {
    try (NodeHarness h = harness(List.of(Map.of("name", "Keys", "address", "C0:00:00:00:00:01"))).start()) {
      awaitRunning(h);
      host.deviceAdded("C0:00:00:00:00:01", -60, null);
      h.next("out", CEILING);
      h.restart();
      awaitRunning(h);
      host.deviceChanged("C0:00:00:00:00:01", -60, null, null);
      h.expectNothing(Duration.ofMillis(500));
    }
  }

  @Test
  void aDeviceNeverSeenIsAwayAfterTheAwayTime() throws Exception {
    try (NodeHarness h = harness(List.of(Map.of("name", "Keys", "address", "C0:00:00:00:00:01"))).start()) {
      awaitRunning(h);
      h.advance(Duration.ofMinutes(3).plusSeconds(5));
      Message m = h.next("out", CEILING);
      assertThat(m.payload().get("state").asString()).isEqualTo("away");
      assertThat(m.payload().get("previous").asString()).isEqualTo("unknown");
      assertThat(m.payload().get("lastSeen").isNull()).isTrue();
    }
  }

  @Test
  void aMissingSecretIsRefusedAtStartInWords() {
    org.assertj.core.api.Assertions.assertThatThrownBy(() -> harness(List.of(Map.of("name", "Phone", "irk", "nope"))).start().close())
        .hasMessageContaining("Devices, Phone: there is no secret named 'nope'.");
  }
}
