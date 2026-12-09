// SPDX-License-Identifier: Apache-2.0
package com.modcron.nodes.bluetooth.bluez;

import java.util.Map;
import org.freedesktop.dbus.DBusPath;
import org.freedesktop.dbus.annotations.DBusInterfaceName;
import org.freedesktop.dbus.interfaces.DBusInterface;
import org.freedesktop.dbus.types.Variant;

/**
 * BlueZ's adapter interface (the part this plugin calls), from BlueZ's {@code org.bluez.Adapter1}
 * D-Bus API documentation. Named by annotation, so the relocated plugin still calls the real name.
 */
@DBusInterfaceName("org.bluez.Adapter1")
@SuppressWarnings("checkstyle:MethodName")
public interface Adapter1 extends DBusInterface {
  void StartDiscovery();

  void StopDiscovery();

  void SetDiscoveryFilter(Map<String, Variant<?>> filter);

  void RemoveDevice(DBusPath device);
}
