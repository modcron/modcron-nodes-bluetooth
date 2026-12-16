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

/**
 * BLE In and BLE Presence when the engine refuses their messages for real: the inboxes' byte
 * budget is full (Overloaded). BLE In tells the refusal (alarm, log) and drops the advert; BLE
 * Presence keeps the change and sends it once there is room.
 */
class RefusedByFullBudgetTest {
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

  void awaitRunning(NodeHarness h) {
    await().atMost(CEILING).until(() -> h.log().stream().anyMatch(l -> l.contains("discovery running on hci0")));
  }

  @Test
  void bleInTellsARefusedAdvertAndSendsAgainOnceThereIsRoom() throws Exception {
    host.startBluez();
    try (NodeHarness h =
        NodeHarness.of(BleIn.class)
            .service("radio", new AdapterService("hci0", host.address, true, 5))
            .config(Map.of("adapter", "radio", "perDeviceSeconds", 0))
            .inboxBytes(1 << 20)
            .nodeTypes(FullBudget.TYPES)
            .start()) {
      awaitRunning(h);
      FullBudget.fill(h);
      host.deviceAdded("D0:11:22:33:44:55", -60, Map.of(0x004C, Hex.parse("01")));
      await().atMost(CEILING).until(() -> h.alarm() != null);
      assertThat(h.alarm().text()).contains("the flow is refusing adverts");
      await().atMost(CEILING).until(() -> h.log().stream().anyMatch(l -> l.contains("not sent: the flow refused")));
      assertThat(h.poll("out", Duration.ofMillis(300))).isNull();
      FullBudget.release(h);
      while (h.poll("out", Duration.ofMillis(300)) != null) {} // the filler's
      FullBudget.awaitOpen(h);
      host.deviceChanged("D0:11:22:33:44:55", -60, Map.of(0x004C, Hex.parse("02")), null);
      Message m = h.next("out", CEILING);
      assertThat(m.payload().get("address").asString()).isEqualTo("D0:11:22:33:44:55");
      await().atMost(CEILING).until(() -> h.alarm() == null);
    }
  }

  @Test
  void blePresenceKeepsARefusedChangeAndSendsItOnceThereIsRoom() throws Exception {
    host.startBluez();
    try (NodeHarness h =
        NodeHarness.of(BlePresence.class)
            .service("radio", new AdapterService("hci0", host.address, true, 5))
            .config(
                Map.of(
                    "adapter", "radio",
                    "devices", List.of(Map.of("name", "Keys", "address", "c0:00:00:00:00:01")),
                    "smoothing", "none",
                    "awayMinutes", 3))
            .inboxBytes(1 << 20)
            .nodeTypes(FullBudget.TYPES)
            .start()) {
      awaitRunning(h);
      FullBudget.fill(h);
      host.deviceAdded("C0:00:00:00:00:01", -60, null);
      await().atMost(CEILING).until(() -> h.alarm() != null);
      assertThat(h.alarm().text()).contains("Keys is present, but the flow refused");
      assertThat(h.poll("out", Duration.ofMillis(300))).isNull();
      FullBudget.release(h);
      FullBudget.awaitOpen(h); // the filler's messages are taken
      Message m = null;
      for (int i = 0; i < 20 && m == null; i++) {
        h.advance(Duration.ofSeconds(5));
        m = h.poll("out", Duration.ofMillis(500));
        while (m != null && m.payload().has("s")) m = h.poll("out", Duration.ofMillis(100)); // the filler's
      }
      assertThat(m).as("the kept change, once there is room").isNotNull();
      assertThat(m.payload().get("state").asString()).isEqualTo("present");
      for (int i = 0; i < 3; i++) h.advance(Duration.ofSeconds(5));
      Message again = h.poll("out", Duration.ofMillis(500));
      while (again != null && again.payload().has("s")) again = h.poll("out", Duration.ofMillis(100));
      assertThat(again).as("not twice").isNull();
      await().atMost(CEILING).until(() -> h.alarm() == null);
    }
  }
}
