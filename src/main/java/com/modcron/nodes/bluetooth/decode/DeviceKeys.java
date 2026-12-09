// SPDX-License-Identifier: Apache-2.0
package com.modcron.nodes.bluetooth.decode;

import com.modcron.nodes.bluetooth.Address;
import java.util.Map;
import java.util.TreeMap;

/** The encryption keys a node holds, per device address (16 bytes each). Never logged or shown. */
public final class DeviceKeys {
  public static final DeviceKeys NONE = new DeviceKeys(Map.of());

  private final Map<String, byte[]> byAddress;

  /** @param byAddress keys by device address, in any address form */
  public DeviceKeys(Map<String, byte[]> byAddress) {
    TreeMap<String, byte[]> m = new TreeMap<>();
    byAddress.forEach((a, k) -> m.put(Address.canonical(a), k.clone()));
    this.byAddress = m;
  }

  /** The key for the device, or null. */
  public byte[] forDevice(String address) {
    byte[] k = byAddress.get(Address.canonical(address));
    return k == null ? null : k.clone();
  }

  public boolean has(String address) {
    return byAddress.containsKey(Address.canonical(address));
  }

  @Override
  public String toString() {
    return "DeviceKeys[" + byAddress.size() + " devices]";
  }
}
