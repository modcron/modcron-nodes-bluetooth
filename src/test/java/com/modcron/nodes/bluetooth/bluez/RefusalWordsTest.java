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
        .contains("Can't reach the host's Bluetooth service")
        .contains("useradd")
        .contains("-g bluetooth")
        .contains("restart Modcron");
  }
}
