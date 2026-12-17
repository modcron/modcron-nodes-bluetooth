// SPDX-License-Identifier: Apache-2.0
package com.modcron.nodes.bluetooth.bluez;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** The words for a D-Bus that closes the connection, as Raspberry Pi OS Lite does. */
class RefusalWordsTest {
  @Test
  void aDisconnectedBusNamesTheHostUserToCreate(@TempDir Path folder) throws IOException {
    Path socket = Files.createFile(folder.resolve("system_bus_socket"));
    Refusal r = Refusal.cannotConnect("unix:path=" + socket, new IOException("Disconnected"));
    assertThat(r.getMessage())
        .contains("Cannot reach the host's Bluetooth service")
        .contains("useradd")
        .contains("-g bluetooth")
        .contains("restart Modcron");
  }

  @Test
  void theAlarmSaysThePointWithinTheEnginesLimitAndTheLogKeepsTheWholeText() {
    Refusal r = Refusal.cannotConnect("unix:path=/run/dbus/system_bus_socket", null);
    assertThat(r.getMessage()).hasSizeGreaterThan(200).contains("compose:", "DBUS_SYSTEM_BUS_ADDRESS");
    assertThat(r.alarmWords())
        .isEqualTo(
            "Bluetooth is not reachable from this container yet: the host's D-Bus socket"
                + " /run/dbus/system_bus_socket is not mounted (see the node log for the two steps).")
        .hasSizeLessThan(200);
  }

  @Test
  void everyRefusalsAlarmFitsAndStartsWithItsPoint() {
    java.util.List<Refusal> all =
        java.util.List.of(
            Refusal.bluezAccessDenied(),
            Refusal.bluezNotRunning(),
            Refusal.blocked("hci0"),
            Refusal.off("hci0"),
            Refusal.noAdapter("hci1", java.util.List.of("hci0")),
            Refusal.noAdapter("hci1", java.util.List.of()),
            Refusal.cannotConnect("unix:path=/nonexistent/a/very/long/path/that/goes/on/and/on/system_bus_socket", null));
    for (Refusal r : all) {
      assertThat(r.alarmWords()).hasSizeLessThan(200).doesNotContain("sudo", "useradd").isNotBlank();
    }
  }

  @Test
  void aTextTooLongForAnAlarmIsCutAtASentenceOrAWordNeverInTheMiddleOfOne() {
    String text = "The first sentence is the point and is long enough to stand alone. " + "word ".repeat(80) + "unix:path=/run/dbus/very_long_name_system_bus_socket";
    String cut = Refusal.forAlarm(text);
    assertThat(cut).isEqualTo("The first sentence is the point and is long enough to stand alone.");
    String noSentence = "word ".repeat(80) + "unix:path=/run/dbus/very_long_name_system_bus_socket";
    assertThat(Refusal.forAlarm(noSentence)).hasSizeLessThan(200).endsWith("word…");
  }
}
