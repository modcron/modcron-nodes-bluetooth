// SPDX-License-Identifier: Apache-2.0
package com.modcron.nodes.bluetooth.bluez;

import java.util.Map;
import org.freedesktop.dbus.DBusPath;
import org.freedesktop.dbus.annotations.DBusInterfaceName;
import org.freedesktop.dbus.interfaces.DBusInterface;
import org.freedesktop.dbus.types.Variant;

/**
 * The stand-in bluetoothd's own copy of BlueZ's adapter interface: the stand-in runs the library
 * unrelocated, so it can't export the plugin's interface, which in the jar is relocated.
 */
@DBusInterfaceName("org.bluez.Adapter1")
public interface StandInAdapter1 extends DBusInterface {
  void StartDiscovery();

  void StopDiscovery();

  void SetDiscoveryFilter(Map<String, Variant<?>> filter);

  void RemoveDevice(DBusPath device);
}
