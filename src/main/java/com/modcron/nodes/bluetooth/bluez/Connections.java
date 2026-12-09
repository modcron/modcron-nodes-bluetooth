// SPDX-License-Identifier: Apache-2.0
package com.modcron.nodes.bluetooth.bluez;

import java.lang.reflect.Constructor;
import java.nio.file.Files;
import java.nio.file.Path;
import org.freedesktop.dbus.connections.BusAddress;
import org.freedesktop.dbus.connections.impl.DBusConnectionBuilder;
import org.freedesktop.dbus.exceptions.DBusException;

/**
 * Builders for connections to a bus at an address, in a container too.
 *
 * <p>dbus-java's public builders insist on a D-Bus machine id file ({@code /etc/machine-id} or
 * {@code /var/lib/dbus/machine-id}), which container images usually lack, and fail without one,
 * though a client of the system bus never needs it (it only answers {@code Peer.GetMachineId}).
 * When there is no such file, the builder is made through its own constructor with a fixed
 * machine id instead.
 */
final class Connections {
  /** Answered to Peer.GetMachineId when the container has no machine id: any 32 hex digits do. */
  static final String STAND_IN_MACHINE_ID = "b1e7007bb1e7007bb1e7007bb1e7007b";

  private Connections() {}

  static DBusConnectionBuilder forAddress(String address) throws DBusException {
    if (hasMachineId()) return DBusConnectionBuilder.forAddress(address);
    try {
      Constructor<DBusConnectionBuilder> c =
          DBusConnectionBuilder.class.getDeclaredConstructor(BusAddress.class, String.class);
      c.setAccessible(true);
      return c.newInstance(BusAddress.of(address), STAND_IN_MACHINE_ID);
    } catch (ReflectiveOperationException | RuntimeException e) {
      // a dbus-java without that constructor: its own builder then says what is missing
      return DBusConnectionBuilder.forAddress(address);
    }
  }

  private static boolean hasMachineId() {
    String env = System.getenv("DBUS_MACHINE_ID_LOCATION");
    for (String p :
        new String[] {env, "/var/lib/dbus/machine-id", "/usr/local/var/lib/dbus/machine-id", "/etc/machine-id"}) {
      try {
        if (p != null && Files.size(Path.of(p)) > 0) return true;
      } catch (java.io.IOException | RuntimeException e) {
        // not this one
      }
    }
    return false;
  }
}
