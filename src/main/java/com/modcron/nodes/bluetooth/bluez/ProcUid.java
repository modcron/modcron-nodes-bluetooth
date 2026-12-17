// SPDX-License-Identifier: Apache-2.0
package com.modcron.nodes.bluetooth.bluez;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;

/**
 * This process's user number for D-Bus's EXTERNAL sign-in, read from {@code /proc/self/status}.
 *
 * <p>dbus-java asks the JDK's {@code com.sun.security.auth.module.UnixSystem} for it, which also
 * looks the user up in {@code /etc/passwd} and fails when there is no entry, as for a container's
 * numeric user (Modcron's image runs as 10001 with none). The plugin jar's build points dbus-java's
 * use of that class at this one instead (a shade relocation), which needs no passwd entry and no
 * native call. Only {@link #getUid()} is used.
 */
public final class ProcUid {
  private final long uid;

  public ProcUid() {
    this.uid = read();
  }

  public long getUid() {
    return uid;
  }

  static long read() {
    try {
      for (String line : Files.readAllLines(Path.of("/proc/self/status"))) {
        if (line.startsWith("Uid:")) return Long.parseLong(line.substring(4).strip().split("\\s+")[1]);
      }
    } catch (IOException | RuntimeException e) {
      throw new IllegalStateException("Cannot read this process's user number from /proc/self/status: " + e.getMessage(), e);
    }
    throw new IllegalStateException("/proc/self/status has no Uid line.");
  }
}
