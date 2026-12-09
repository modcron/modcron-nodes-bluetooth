// SPDX-License-Identifier: Apache-2.0
package com.modcron.nodes.bluetooth.bluez;

/** BlueZ's names on D-Bus. */
public final class Bluez {
  public static final String BUS_NAME = "org.bluez";
  public static final String ADAPTER = "org.bluez.Adapter1";
  public static final String DEVICE = "org.bluez.Device1";
  public static final String ROOT = "/";

  private Bluez() {}

  /** The object path of an adapter: {@code /org/bluez/hci0}. */
  public static String adapterPath(String adapter) {
    return "/org/bluez/" + adapter;
  }
}
