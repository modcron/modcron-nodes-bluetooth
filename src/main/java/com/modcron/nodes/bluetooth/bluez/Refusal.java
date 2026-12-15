// SPDX-License-Identifier: Apache-2.0
package com.modcron.nodes.bluetooth.bluez;

import java.io.IOException;
import java.net.ConnectException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Locale;

/**
 * Why the plugin can't use Bluetooth now, in words a stranger can act on: what is wrong and the
 * line that mends it. Never a stack trace.
 */
public final class Refusal extends Exception {
  private static final long serialVersionUID = 1L;

  public Refusal(String words) {
    super(words, null, false, false);
  }

  /** The D-Bus socket's path in a {@code unix:path=...} address, or null. */
  static String socketPath(String busAddress) {
    if (busAddress == null) return null;
    for (String part : busAddress.substring(busAddress.indexOf(':') + 1).split(",")) {
      if (part.startsWith("path=")) return part.substring(5);
    }
    return null;
  }

  /** The words for a failure to connect to the bus at {@code busAddress}. */
  static Refusal cannotConnect(String busAddress, Throwable cause) {
    String path = socketPath(busAddress);
    if (path != null && !Files.exists(Path.of(path)))
      return new Refusal(
          "The D-Bus socket "
              + path
              + " isn't there: mount the host's D-Bus folder into the container (compose:"
              + " volumes: - /run/dbus:/run/dbus:ro) and set DBUS_SYSTEM_BUS_ADDRESS to"
              + " unix:path=/run/dbus/system_bus_socket, or correct the service's D-Bus address.");
    if (accessDenied(cause))
      return new Refusal(
          "The host's D-Bus refused to let this container's user connect to "
              + path
              + ": the socket's permissions don't allow user "
              + uidWords()
              + ".");
    if (mentions(cause, "disconnected"))
      return new Refusal(
          "Can't reach the host's Bluetooth service: the host's D-Bus at "
              + busAddress
              + " closed the connection. On the host, run once: "
              + hostUserLine()
              + " (the user the container runs as, uid "
              + uid()
              + ", needs a host user in the group bluetooth), then restart Modcron.");
    if (has(cause, ConnectException.class) || mentions(cause, "connection refused"))
      return new Refusal(
          "Nothing answers on the D-Bus socket "
              + (path != null ? path : busAddress)
              + ": the host's D-Bus isn't running, or it was restarted after the container"
              + " started with only the socket file mounted (mount the folder /run/dbus instead,"
              + " then recreate the container).");
    return new Refusal(
        "Can't connect to the host's D-Bus at "
            + busAddress
            + ": "
            + plain(cause)
            + ".");
  }

  /** The words for D-Bus refusing a call to BlueZ (org.freedesktop.DBus.Error.AccessDenied). */
  static Refusal bluezAccessDenied() {
    return new Refusal(
        "The host's D-Bus doesn't let this container's user ("
            + uidWords()
            + ") talk to BlueZ: the container's user needs a host user with the same number in the"
            + " bluetooth group (on the host, run once: "
            + hostUserLine()
            + "), and the host's D-Bus policy for BlueZ (bluetooth.conf in"
            + " /etc/dbus-1/system.d or /usr/share/dbus-1/system.d) must allow that group.");
  }

  /** The host command that creates the user D-Bus needs to see in the group bluetooth. */
  static String hostUserLine() {
    return "sudo useradd -r -u " + uid() + " -g bluetooth -M -s /usr/sbin/nologin modcron-bt";
  }

  static Refusal bluezNotRunning() {
    return new Refusal(
        "BlueZ (bluetoothd) isn't running on the host: org.bluez is not on its D-Bus. On the host:"
            + " sudo systemctl enable --now bluetooth.");
  }

  static Refusal blocked(String adapter) {
    return new Refusal(
        "The adapter "
            + adapter
            + " is blocked (rfkill), so it can't be switched on. On the host: sudo rfkill unblock"
            + " bluetooth (or, where rfkill isn't installed: bluetoothctl power on).");
  }

  static Refusal off(String adapter) {
    return new Refusal(
        "The adapter "
            + adapter
            + " is switched off, and the service is set not to switch it on. On the host:"
            + " bluetoothctl power on, or tick the service's 'Switch the adapter on'.");
  }

  static Refusal noAdapter(String adapter, java.util.Collection<String> present) {
    return new Refusal(
        "The host has no Bluetooth adapter "
            + adapter
            + (present.isEmpty()
                ? ": BlueZ reports no adapters at all (is the radio switched off in the host's"
                    + " firmware settings, or the USB dongle unplugged?)."
                : "; it has " + String.join(", ", present) + ". Pick one in the service."));
  }

  static boolean accessDenied(Throwable t) {
    return mentions(t, "AccessDenied") || mentions(t, "permission denied") || has(t, java.nio.file.AccessDeniedException.class);
  }

  static boolean mentions(Throwable t, String text) {
    for (Throwable c = t; c != null; c = c.getCause()) {
      String m = c.getMessage();
      if (m != null && m.toLowerCase(Locale.ROOT).contains(text.toLowerCase(Locale.ROOT))) return true;
      if (c instanceof org.freedesktop.dbus.exceptions.DBusExecutionException e
          && e.getType() != null
          && e.getType().toLowerCase(Locale.ROOT).contains(text.toLowerCase(Locale.ROOT))) return true;
      if (c.getClass().getName().toLowerCase(Locale.ROOT).contains(text.toLowerCase(Locale.ROOT).replace(" ", "")))
        return true;
    }
    return false;
  }

  static boolean has(Throwable t, Class<? extends Throwable> type) {
    for (Throwable c = t; c != null; c = c.getCause()) if (type.isInstance(c)) return true;
    return false;
  }

  static String plain(Throwable t) {
    Throwable root = t;
    while (root.getCause() != null && root.getCause() != root) root = root.getCause();
    String m = root.getMessage();
    return m == null || m.isBlank() ? root.getClass().getSimpleName() : m;
  }

  /** This process's user number, read from /proc (the container user needs no passwd entry). */
  static String uid() {
    try {
      for (String line : Files.readAllLines(Path.of("/proc/self/status"))) {
        if (line.startsWith("Uid:")) return line.substring(4).strip().split("\\s+")[0];
      }
    } catch (IOException | RuntimeException e) {
      // fall through
    }
    return "<this container's user number>";
  }

  private static String uidWords() {
    return "uid " + uid();
  }
}
