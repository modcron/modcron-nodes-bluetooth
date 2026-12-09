// SPDX-License-Identifier: Apache-2.0
package com.modcron.nodes.bluetooth.bluez;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;

import com.modcron.nodes.bluetooth.Advert;
import com.modcron.nodes.bluetooth.Hex;
import java.time.Clock;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CopyOnWriteArrayList;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

/** The shared discovery against a stand-in D-Bus daemon and bluetoothd. */
class DiscoveryTest {
  StandInBluez host;

  static final class Heard implements Discovery.Listener {
    final List<Advert> adverts = new CopyOnWriteArrayList<>();
    final List<String> statuses = new CopyOnWriteArrayList<>();
    final List<String> notes = new CopyOnWriteArrayList<>();
    volatile String trouble = "unset";

    @Override
    public void advert(Advert advert) {
      adverts.add(advert);
    }

    @Override
    public void status(String troubleWords) {
      trouble = troubleWords;
      statuses.add(String.valueOf(troubleWords));
    }

    @Override
    public void note(String line) {
      notes.add(line);
    }
  }

  @BeforeEach
  void up() throws Exception {
    host = new StandInBluez();
  }

  @AfterEach
  void down() throws Exception {
    host.close();
    await().atMost(Duration.ofSeconds(10)).until(() -> Discoveries.running() == 0);
  }

  Discoveries.Membership join(Heard h) {
    return Discoveries.join(
        new Discovery.Key(host.address, "hci0"), true, Duration.ofMinutes(5), Duration.ofMillis(100), Clock.systemUTC(), h);
  }

  @Test
  void advertsFlowWithTheFilterTimSpecified() throws Exception {
    host.startBluez();
    Heard h = new Heard();
    try (var m = join(h)) {
      await().atMost(Duration.ofSeconds(10)).until(() -> h.trouble == null);
      assertThat(host.starts.get()).isEqualTo(1);
      assertThat(host.lastFilter.get().get("Transport").getValue()).isEqualTo("le");
      assertThat(host.lastFilter.get().get("DuplicateData").getValue()).isEqualTo(true);

      host.deviceAdded("D0:11:22:33:44:55", -60, Map.of(0x004C, Hex.parse("0215")));
      host.deviceChanged("D0:11:22:33:44:55", -58, null, null);
      host.deviceChanged("D0:11:22:33:44:55", null, null, Map.of("0000fcd2-0000-1000-8000-00805f9b34fb", Hex.parse("4002c409")));
      await().atMost(Duration.ofSeconds(10)).until(() -> h.adverts.size() == 3);
      Advert last = h.adverts.get(2);
      assertThat(last.address()).isEqualTo("D0:11:22:33:44:55");
      assertThat(last.rssi()).as("kept from the change before").isEqualTo(-58);
      assertThat(Hex.of(last.manufacturerData(0x004C))).isEqualTo("0215");
      assertThat(Hex.of(last.serviceData("fcd2"))).isEqualTo("4002c409");
      assertThat(last.adapter()).isEqualTo("hci0");
    }
    await().atMost(Duration.ofSeconds(10)).until(() -> host.stops.get() >= 1);
  }

  @Test
  void bluetoothdNotRunningIsSaidAndTheDiscoveryStartsWhenItComes() throws Exception {
    Heard h = new Heard();
    try (var m = join(h)) {
      await().atMost(Duration.ofSeconds(10)).until(() -> h.trouble != null && h.trouble.startsWith("BlueZ (bluetoothd) isn't running"));
      host.startBluez();
      await().atMost(Duration.ofSeconds(15)).until(() -> h.trouble == null);
      assertThat(host.starts.get()).isEqualTo(1);
    }
  }

  @Test
  void aBluetoothdRestartStartsTheDiscoveryAgain() throws Exception {
    host.startBluez();
    Heard h = new Heard();
    try (var m = join(h)) {
      await().atMost(Duration.ofSeconds(10)).until(() -> host.starts.get() == 1 && h.trouble == null);
      host.stopBluez();
      try {
        await().atMost(Duration.ofSeconds(10)).until(() -> h.trouble != null);
      } catch (RuntimeException e) {
        throw new AssertionError("notes " + h.notes + " statuses " + h.statuses, e);
      }
      host.startBluez();
      await().atMost(Duration.ofSeconds(15)).until(() -> host.starts.get() == 2 && h.trouble == null);
      host.deviceAdded("D0:11:22:33:44:56", -70, null);
      await().atMost(Duration.ofSeconds(10)).until(() -> h.adverts.size() == 1);
    }
  }

  @Test
  void theDaemonGoingAwayIsSaidAndItReconnectsWhenItIsBack() throws Exception {
    host.startBluez();
    Heard h = new Heard();
    try (var m = join(h)) {
      await().atMost(Duration.ofSeconds(10)).until(() -> h.trouble == null);
      host.stopDaemon();
      try {
        await().atMost(Duration.ofSeconds(10)).until(() -> h.trouble != null && h.trouble.startsWith("The D-Bus socket"));
      } catch (RuntimeException e) {
        throw new AssertionError("statuses " + h.statuses + " notes " + h.notes, e);
      }
      assertThat(h.trouble).contains("isn't there").contains("/run/dbus:/run/dbus:ro");
      host.startDaemon();
      host.startBluez();
      await().atMost(Duration.ofSeconds(20)).until(() -> h.trouble == null);
    }
  }

  @Test
  void accessDeniedNamesTheHostUserToCreate() throws Exception {
    host.deny = true;
    host.startBluez();
    Heard h = new Heard();
    try (var m = join(h)) {
      await().atMost(Duration.ofSeconds(10)).until(() -> h.trouble != null && h.trouble.contains("bluetooth group"));
      assertThat(h.trouble)
          .startsWith("The host's D-Bus doesn't let this container's user (uid ")
          .contains("needs a host user with the same number in the bluetooth group")
          .contains("useradd -r -M -s /usr/sbin/nologin -u ");
    }
  }

  @Test
  void aBlockedAdapterIsSaid() throws Exception {
    host.blocked = true;
    host.startBluez();
    Heard h = new Heard();
    try (var m = join(h)) {
      await().atMost(Duration.ofSeconds(10)).until(() -> h.trouble != null && h.trouble.contains("rfkill"));
      assertThat(h.trouble).isEqualTo("The adapter hci0 is blocked (rfkill), so it can't be switched on. On the host: sudo rfkill unblock bluetooth.");
    }
  }

  @Test
  void anRfkillBlockWhileRunningIsSaidAndAnUnblockIsNoticedWithoutTheWatchdog() throws Exception {
    host.startBluez();
    Heard h = new Heard();
    try (var m = join(h)) {
      await().atMost(Duration.ofSeconds(10)).until(() -> h.trouble == null);
      host.block();
      await().atMost(Duration.ofSeconds(10)).until(() -> h.trouble != null && h.trouble.contains("rfkill"));
      host.unblock();
      await().atMost(Duration.ofSeconds(10)).until(() -> h.trouble == null);
      assertThat(host.powered).as("switched on again").isTrue();
      assertThat(host.starts.get()).isEqualTo(2);
      assertThat(m.discovery().watchdogRestarts()).isZero();
    }
  }

  @Test
  void aDiscoveryThatStopsByItselfIsStartedAgainAtOnce() throws Exception {
    host.startBluez();
    Heard h = new Heard();
    try (var m = join(h)) {
      await().atMost(Duration.ofSeconds(10)).until(() -> h.trouble == null && host.starts.get() == 1);
      host.adapterChanged(java.util.Map.of("Discovering", false));
      await().atMost(Duration.ofSeconds(10)).until(() -> host.starts.get() == 2);
      assertThat(h.notes).anyMatch(n -> n.contains("The discovery on hci0 stopped; starting it again."));
      await().atMost(Duration.ofSeconds(10)).until(() -> h.notes.stream().anyMatch(n -> n.contains("discovery running on hci0 again")));
    }
  }

  @Test
  void anAdapterThatIsOffIsSwitchedOn() throws Exception {
    host.powered = false;
    host.startBluez();
    Heard h = new Heard();
    try (var m = join(h)) {
      await().atMost(Duration.ofSeconds(10)).until(() -> h.trouble == null);
      assertThat(host.powered).isTrue();
      assertThat(h.notes).anyMatch(n -> n.contains("switched the adapter hci0 on"));
    }
  }

  @Test
  void aMissingAdapterNamesTheOnesThereAre() throws Exception {
    host.adapterName = "hci1";
    host.startBluez();
    Heard h = new Heard();
    try (var m = join(h)) {
      await().atMost(Duration.ofSeconds(10)).until(() -> h.trouble != null && h.trouble.contains("no Bluetooth adapter"));
      assertThat(h.trouble).isEqualTo("The host has no Bluetooth adapter hci0; it has hci1. Pick one in the service.");
    }
  }

  @Test
  void twoNodesShareOneDiscoveryAndTheLastToLeaveStopsIt() throws Exception {
    host.startBluez();
    Heard a = new Heard();
    Heard b = new Heard();
    var ma = join(a);
    var mb = join(b);
    assertThat(ma.discovery()).isSameAs(mb.discovery());
    await().atMost(Duration.ofSeconds(10)).until(() -> a.trouble == null && b.trouble == null);
    assertThat(host.starts.get()).isEqualTo(1);
    host.deviceAdded("D0:11:22:33:44:57", -50, null);
    await().atMost(Duration.ofSeconds(10)).until(() -> a.adverts.size() == 1 && b.adverts.size() == 1);
    ma.close();
    assertThat(Discoveries.running()).isEqualTo(1);
    mb.close();
    assertThat(Discoveries.running()).isZero();
  }

  @Test
  void theWatchdogRestartsADiscoveryThatHearsNothing() throws Exception {
    host.startBluez();
    Heard h = new Heard();
    try (var m =
        Discoveries.join(new Discovery.Key(host.address, "hci0"), true, Duration.ofMillis(400), Duration.ofMillis(100), Clock.systemUTC(), h)) {
      await().atMost(Duration.ofSeconds(10)).until(() -> host.starts.get() >= 3);
      assertThat(m.discovery().watchdogRestarts()).isGreaterThanOrEqualTo(2);
      assertThat(h.notes).anyMatch(n -> n.contains("no advert at all for"));
      assertThat(h.trouble).isNull();
    }
  }

  @Test
  void devicesOfAnotherAdapterAreNotHeard() throws Exception {
    host.startBluez();
    Heard h = new Heard();
    try (var m = join(h)) {
      await().atMost(Duration.ofSeconds(10)).until(() -> h.trouble == null);
      host.adapterName = "hci1";
      host.deviceAdded("D0:11:22:33:44:58", -50, null);
      host.adapterName = "hci0";
      host.deviceAdded("D0:11:22:33:44:59", -50, null);
      await().atMost(Duration.ofSeconds(10)).until(() -> h.adverts.size() >= 1);
      Thread.sleep(200);
      assertThat(h.adverts).extracting(Advert::address).containsExactly("D0:11:22:33:44:59");
    }
  }
}
