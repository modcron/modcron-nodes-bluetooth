// SPDX-License-Identifier: Apache-2.0
package com.modcron.nodes.bluetooth;

import com.modcron.node.Field;
import com.modcron.node.FieldKind;
import com.modcron.node.ServiceType;
import java.time.Duration;
import java.util.Locale;
import java.util.regex.Pattern;

/**
 * A Bluetooth adapter of the host, reached through the host's BlueZ over its system D-Bus: the
 * settings BLE In and BLE Presence share. Nodes on the same adapter share one discovery.
 */
@ServiceType(
    id = "bluetooth-adapter",
    name = "Bluetooth adapter",
    description =
        "A Bluetooth adapter of the host (hci0, hci1, ...), used through the host's BlueZ"
            + " (bluetoothd) over the host's D-Bus, which is mounted into the container. Nodes"
            + " using the same adapter share one discovery. The host needs a one-off setup: a"
            + " host user with the container's user number (10001) in the group bluetooth"
            + " (sudo useradd -r -u 10001 -g bluetooth -M -s /usr/sbin/nologin modcron-bt), and"
            + " the adapter unblocked (sudo rfkill unblock bluetooth, or bluetoothctl power on"
            + " where rfkill is not installed). See the plugin's README (Host setup).",
    icon = "bluetooth")
public record AdapterService(
    @Field(
            label = "Adapter",
            defaultValue = "\"hci0\"",
            help =
                "The adapter's name on the host, such as hci0 (the first; a USB dongle is often"
                    + " hci1). On the host, bluetoothctl list or ls /sys/class/bluetooth shows"
                    + " them.")
        String adapter,
    @Field(
            label = "D-Bus address",
            help =
                "Where the host's system D-Bus is. Empty: the DBUS_SYSTEM_BUS_ADDRESS environment"
                    + " variable, else unix:path=/run/dbus/system_bus_socket (the host's folder"
                    + " /run/dbus mounted at the same place in the container).")
        String busAddress,
    @Field(
            label = "Switch the adapter on",
            kind = FieldKind.BOOLEAN,
            defaultValue = "true",
            help =
                "Switch the adapter on when it is off (as bluetoothctl power on does). Off: an"
                    + " adapter that is off is reported, not switched on. An adapter blocked by"
                    + " rfkill cannot be switched on from here either way.")
        Boolean switchOn,
    @Field(
            label = "Watchdog (minutes)",
            kind = FieldKind.NUMBER,
            defaultValue = "5",
            help =
                "When no advert at all arrives for this long, the discovery is stopped and"
                    + " started again: some controllers stall without saying so. 1 to 1440.")
        Integer watchdogMinutes) {

  public static final String DEFAULT_BUS = "unix:path=/run/dbus/system_bus_socket";
  static final Pattern ADAPTER = Pattern.compile("hci[0-9]{1,3}");

  /** The adapter's name, hci0 when none is given. */
  public String adapterName() {
    return adapter == null || adapter.isBlank() ? "hci0" : adapter.strip().toLowerCase(Locale.ROOT);
  }

  /** The bus address to use: the setting, else the environment's, else the standard socket. */
  public String busAddressOrDefault() {
    if (busAddress != null && !busAddress.isBlank()) return busAddress.strip();
    String env = System.getenv("DBUS_SYSTEM_BUS_ADDRESS");
    return env != null && !env.isBlank() ? env.strip() : DEFAULT_BUS;
  }

  public boolean switchOnOrDefault() {
    return switchOn == null || switchOn;
  }

  public Duration watchdog() {
    int m = watchdogMinutes == null ? 5 : Math.max(1, Math.min(1440, watchdogMinutes));
    return Duration.ofMinutes(m);
  }

  /** What is wrong with these settings, in words, or null. */
  public String problem() {
    if (!ADAPTER.matcher(adapterName()).matches())
      return "The adapter '" + adapter + "' is not an adapter name such as hci0.";
    String bus = busAddressOrDefault();
    if (!bus.startsWith("unix:"))
      return "The D-Bus address '"
          + bus
          + "' is not a Unix socket address such as unix:path=/run/dbus/system_bus_socket"
          + " (only Unix sockets are supported).";
    if (watchdogMinutes != null && (watchdogMinutes < 1 || watchdogMinutes > 1440))
      return "The watchdog is " + watchdogMinutes + " minutes; it must be 1 to 1440.";
    return null;
  }
}
