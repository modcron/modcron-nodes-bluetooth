// SPDX-License-Identifier: Apache-2.0
package com.modcron.nodes.bluetooth;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;

import com.modcron.node.Message;
import com.modcron.nodes.bluetooth.bluez.StandInBluez;
import com.modcron.testing.NodeHarness;
import java.time.Duration;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

/** BLE In in a real engine, against a stand-in D-Bus daemon and bluetoothd. */
class BleInTest {
  /**
   * How long a failing test waits before it says so: every wait here ends the moment its condition
   * is met, so this is a ceiling for a starved machine, never a delay.
   */
  static final Duration CEILING = Duration.ofSeconds(60);

  StandInBluez host;

  @BeforeEach
  void up() throws Exception {
    host = new StandInBluez();
  }

  @AfterEach
  void down() throws Exception {
    host.close();
  }

  NodeHarness start(Map<String, Object> extra) {
    Map<String, Object> config = new HashMap<>(Map.of("adapter", "radio"));
    config.putAll(extra);
    return NodeHarness.of(BleIn.class)
        .service("radio", new AdapterService("hci0", host.address, true, 5))
        .config(config)
        .start();
  }

  void awaitRunning(NodeHarness h) {
    await().atMost(CEILING).until(() -> h.log().stream().anyMatch(l -> l.contains("discovery running on hci0")));
  }

  @Test
  void anAdvertBecomesAMessage() throws Exception {
    host.startBluez();
    try (NodeHarness h = start(Map.of())) {
      awaitRunning(h);
      host.deviceAdded("D0:11:22:33:44:55", -60, Map.of(0x004C, Hex.parse("02150102")));
      Message m = h.next("out", CEILING);
      assertThat(m.payload().get("address").asString()).isEqualTo("D0:11:22:33:44:55");
      assertThat(m.payload().get("rssi").asInt()).isEqualTo(-60);
      assertThat(m.payload().get("manufacturerData").get("0x004c").asString()).isEqualTo("02150102");
      assertThat(m.payload().get("addressType").asString()).isEqualTo("random");
      assertThat(m.payload().get("adapter").asString()).isEqualTo("hci0");
    }
  }

  @Test
  void theFiltersPassOnlyWhatMatches() throws Exception {
    host.startBluez();
    try (NodeHarness h = start(Map.of("companyId", "0x02e1", "minRssi", -80))) {
      awaitRunning(h);
      host.deviceAdded("D0:11:22:33:44:01", -60, Map.of(0x004C, Hex.parse("0215"))); // other company
      host.deviceAdded("D0:11:22:33:44:02", -90, Map.of(0x02E1, Hex.parse("10"))); // too weak
      host.deviceAdded("D0:11:22:33:44:03", -70, Map.of(0x02E1, Hex.parse("10")));
      Message m = h.next("out", CEILING);
      assertThat(m.payload().get("address").asString()).isEqualTo("D0:11:22:33:44:03");
      h.expectNothing(Duration.ofMillis(300));
    }
  }

  @Test
  void aDeviceGivesOneMessagePerIntervalUnlessItsDataChanges() throws Exception {
    host.startBluez();
    try (NodeHarness h = start(Map.of("perDeviceSeconds", 60))) {
      awaitRunning(h);
      host.deviceAdded("D0:11:22:33:44:55", -60, Map.of(0x004C, Hex.parse("01")));
      h.next("out", CEILING);
      for (int i = 0; i < 20; i++) host.deviceChanged("D0:11:22:33:44:55", -60 - (i % 3), Map.of(0x004C, Hex.parse("01")), null);
      h.expectNothing(Duration.ofMillis(500));
      host.deviceChanged("D0:11:22:33:44:55", -60, Map.of(0x004C, Hex.parse("02")), null);
      Message changed = h.next("out", CEILING);
      assertThat(changed.payload().get("manufacturerData").get("0x004c").asString()).isEqualTo("02");
    }
  }

  @Test
  void aFloodIsCappedPerSecond() throws Exception {
    host.startBluez();
    try (NodeHarness h = start(Map.of("perDeviceSeconds", 0, "maxPerSecond", 5))) {
      awaitRunning(h);
      for (int i = 0; i < 200; i++) host.deviceAdded(String.format("D0:11:22:33:%02X:%02X", i / 256, i % 256), -60, null);
      Thread.sleep(1500);
      // at most 5 a second: the 200 arrived within about a second, so 5 to 10 got through
      assertThat(h.received("out").size()).isBetween(1, 15);
    }
  }

  @Test
  void bluetoothdNotRunningRaisesTheAlarmInWordsAndItClearsWhenItRuns() throws Exception {
    try (NodeHarness h = start(Map.of())) {
      await().atMost(CEILING).until(() -> h.alarm() != null);
      assertThat(h.alarm().text())
          .isEqualTo("BlueZ (bluetoothd) is not running on the host (see the node log for the command).");
      assertThat(h.log()).anyMatch(l -> l.contains("sudo systemctl enable --now bluetooth"));
      host.startBluez();
      await().atMost(CEILING).until(() -> h.alarm() == null);
      host.deviceAdded("D0:11:22:33:44:55", -60, null);
      h.next("out", CEILING);
    }
  }

  @Test
  void accessDeniedRaisesTheAlarmNamingTheHostUser() throws Exception {
    host.deny = true;
    host.startBluez();
    try (NodeHarness h = start(Map.of())) {
      await().atMost(CEILING).until(() -> h.alarm() != null);
      assertThat(h.alarm().text())
          .isEqualTo("The host's D-Bus does not let this container's user talk to BlueZ (see the node log for the group to set up).");
      assertThat(h.alarm().text()).hasSizeLessThan(200);
      assertThat(h.log()).anyMatch(l -> l.contains("needs a host user with the same number in the bluetooth group"));
    }
  }

  @Test
  void aWrongFilterIsRefusedAtStartInWords() {
    org.assertj.core.api.Assertions.assertThatThrownBy(() -> start(Map.of("addresses", List.of("nonsense"))).close())
        .hasMessageContaining("Addresses: 'nonsense' is not a Bluetooth address such as AA:BB:CC:DD:EE:FF.");
  }
}
