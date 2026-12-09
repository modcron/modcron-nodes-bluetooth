// SPDX-License-Identifier: Apache-2.0
package com.modcron.nodes.bluetooth;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.TreeSet;

/**
 * Which adverts a node wants: any of a list of addresses, a company id in the manufacturer data, a
 * service UUID (in the service data or the advertised services), and a weakest RSSI. Every filter
 * given must match; none given passes all.
 */
public record AdvertFilter(Set<String> addresses, Integer companyId, String serviceUuid, Integer minRssi) {

  public static final AdvertFilter ALL = new AdvertFilter(Set.of(), null, null, null);

  /**
   * A filter from a node's settings.
   *
   * @throws IllegalArgumentException in words naming the setting that is wrong
   */
  public static AdvertFilter of(List<String> addresses, String companyId, String serviceUuid, Integer minRssi) {
    Set<String> a = new TreeSet<>();
    if (addresses != null) {
      for (String s : addresses) {
        if (s == null || s.isBlank()) continue;
        if (!Address.valid(s))
          throw new IllegalArgumentException(
              "Addresses: '" + s.strip() + "' is not a Bluetooth address such as AA:BB:CC:DD:EE:FF.");
        a.add(Address.canonical(s));
      }
    }
    Integer company = null;
    if (companyId != null && !companyId.isBlank()) company = companyId(companyId);
    String uuid = null;
    if (serviceUuid != null && !serviceUuid.isBlank()) {
      if (!Uuids.valid(serviceUuid))
        throw new IllegalArgumentException(
            "Service UUID: '" + serviceUuid.strip() + "' is not a UUID such as fcd2 or 0000fcd2-0000-1000-8000-00805f9b34fb.");
      uuid = Uuids.full(serviceUuid);
    }
    if (minRssi != null && (minRssi > 20 || minRssi < -127))
      throw new IllegalArgumentException("Weakest RSSI: " + minRssi + " dBm is outside -127 to 20.");
    return new AdvertFilter(a, company, uuid, minRssi);
  }

  /**
   * A company id written as 0x004c, 004C or 76.
   *
   * @throws IllegalArgumentException in words
   */
  public static int companyId(String text) {
    String t = text.strip().toLowerCase(Locale.ROOT);
    try {
      int v = t.startsWith("0x") ? Integer.parseInt(t.substring(2), 16)
          : t.matches("[0-9]+") && !t.matches("0[0-9a-f]{3}") ? Integer.parseInt(t)
          : Integer.parseInt(t, 16);
      if (v < 0 || v > 0xFFFF) throw new NumberFormatException();
      return v;
    } catch (NumberFormatException e) {
      throw new IllegalArgumentException(
          "Company id: '" + text.strip() + "' is not a company id such as 0x004c (Apple) or 0x02e1 (Victron).");
    }
  }

  public boolean matches(Advert a) {
    if (!addresses.isEmpty() && !addresses.contains(a.address())) return false;
    if (companyId != null && a.manufacturerData(companyId) == null) return false;
    if (serviceUuid != null && a.serviceData(serviceUuid) == null && !a.serviceUuids().contains(serviceUuid)) return false;
    if (minRssi != null && (a.rssi() == null || a.rssi() < minRssi)) return false;
    return true;
  }

  /** The filters in words, for the node log. */
  public String words() {
    List<String> w = new ArrayList<>();
    if (!addresses.isEmpty()) w.add(addresses.size() == 1 ? "address " + addresses.iterator().next() : addresses.size() + " addresses");
    if (companyId != null) w.add("company " + Advert.companyKey(companyId));
    if (serviceUuid != null) w.add("service " + serviceUuid);
    if (minRssi != null) w.add("RSSI at least " + minRssi + " dBm");
    return w.isEmpty() ? "every advert" : String.join(", ", w);
  }
}
