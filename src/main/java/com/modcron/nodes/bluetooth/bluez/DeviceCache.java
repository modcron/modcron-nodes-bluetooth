// SPDX-License-Identifier: Apache-2.0
package com.modcron.nodes.bluetooth.bluez;

import com.modcron.nodes.bluetooth.Address;
import com.modcron.nodes.bluetooth.Advert;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import org.freedesktop.dbus.types.UInt16;
import org.freedesktop.dbus.types.Variant;

/**
 * What BlueZ has said about each device of one adapter, since BlueZ sends only what changed. A
 * device goes when BlueZ removes it (unseen devices go after its TemporaryTimeout, 30 s by
 * default); the cache keeps at most {@link #MAX_DEVICES}, forgetting the longest unseen first, so a
 * busy street can't grow it without end.
 */
final class DeviceCache {
  static final int MAX_DEVICES = 2048;

  /** The properties of one device that make an advert. */
  private static final class Props {
    String address;
    String addressType;
    String name;
    Integer rssi;
    Integer txPower;
    TreeMap<Integer, byte[]> manufacturerData = new TreeMap<>();
    TreeMap<String, byte[]> serviceData = new TreeMap<>();
    List<String> uuids = List.of();
  }

  private final String adapter;
  private final String prefix;
  private final Map<String, Props> devices =
      new LinkedHashMap<>(64, 0.75f, true) {
        @Override
        protected boolean removeEldestEntry(Map.Entry<String, Props> eldest) {
          return size() > MAX_DEVICES;
        }
      };

  DeviceCache(String adapter) {
    this.adapter = adapter;
    this.prefix = Bluez.adapterPath(adapter) + "/dev_";
  }

  /** True when the object path is a device of this adapter. */
  boolean mine(String path) {
    return path != null && path.startsWith(prefix) && path.indexOf('/', prefix.length()) < 0;
  }

  synchronized int size() {
    return devices.size();
  }

  synchronized void clear() {
    devices.clear();
  }

  synchronized void remove(String path) {
    devices.remove(path);
  }

  /**
   * Merges changed properties of a device and returns the advert it now makes, or null when the
   * change is not an advert (no RSSI or advert data among the changes, or no address known).
   */
  synchronized Advert update(String path, Map<String, Variant<?>> changed, List<String> removed, Instant at) {
    if (!mine(path)) return null;
    Props p = devices.computeIfAbsent(path, k -> new Props());
    boolean advert = false;
    for (Map.Entry<String, Variant<?>> e : changed.entrySet()) {
      Object v = e.getValue() == null ? null : e.getValue().getValue();
      switch (e.getKey()) {
        case "Address" -> p.address = v instanceof String s && Address.valid(s) ? Address.canonical(s) : p.address;
        case "AddressType" -> p.addressType = v instanceof String s ? s : null;
        case "Name" -> {
          p.name = v instanceof String s ? s : null;
          advert = true;
        }
        case "RSSI" -> {
          p.rssi = v instanceof Number n ? n.intValue() : null;
          advert = true;
        }
        case "TxPower" -> {
          p.txPower = v instanceof Number n ? n.intValue() : null;
          advert = true;
        }
        case "ManufacturerData" -> {
          p.manufacturerData = manufacturer(v);
          advert = true;
        }
        case "ServiceData" -> {
          p.serviceData = service(v);
          advert = true;
        }
        case "UUIDs" -> p.uuids = uuids(v);
        default -> {}
      }
    }
    if (removed != null) {
      for (String r : removed) {
        switch (r) {
          case "RSSI" -> p.rssi = null;
          case "TxPower" -> p.txPower = null;
          case "ManufacturerData" -> p.manufacturerData = new TreeMap<>();
          case "ServiceData" -> p.serviceData = new TreeMap<>();
          default -> {}
        }
      }
    }
    if (p.address == null) p.address = Address.ofDevicePath(path);
    if (!advert || p.address == null) return null;
    return new Advert(
        adapter, p.address, p.addressType, p.name, p.rssi, p.txPower, p.manufacturerData, p.serviceData, p.uuids, at);
  }

  private static TreeMap<Integer, byte[]> manufacturer(Object v) {
    TreeMap<Integer, byte[]> m = new TreeMap<>();
    if (v instanceof Map<?, ?> map) {
      for (Map.Entry<?, ?> e : map.entrySet()) {
        Integer id =
            e.getKey() instanceof UInt16 u ? Integer.valueOf(u.intValue())
                : e.getKey() instanceof Number n ? Integer.valueOf(n.intValue()) : null;
        byte[] b = bytes(e.getValue());
        if (id != null && b != null) m.put(id, b);
      }
    }
    return m;
  }

  private static TreeMap<String, byte[]> service(Object v) {
    TreeMap<String, byte[]> m = new TreeMap<>();
    if (v instanceof Map<?, ?> map) {
      for (Map.Entry<?, ?> e : map.entrySet()) {
        byte[] b = bytes(e.getValue());
        if (e.getKey() instanceof String k && com.modcron.nodes.bluetooth.Uuids.valid(k) && b != null) m.put(k, b);
      }
    }
    return m;
  }

  private static byte[] bytes(Object v) {
    Object x = v instanceof Variant<?> var ? var.getValue() : v;
    if (x instanceof byte[] b) return b.clone();
    if (x instanceof List<?> list) {
      byte[] b = new byte[list.size()];
      for (int i = 0; i < b.length; i++) {
        if (!(list.get(i) instanceof Number n)) return null;
        b[i] = n.byteValue();
      }
      return b;
    }
    return null;
  }

  private static List<String> uuids(Object v) {
    List<String> out = new ArrayList<>();
    if (v instanceof Object[] arr) {
      for (Object o : arr) if (o instanceof String s && com.modcron.nodes.bluetooth.Uuids.valid(s)) out.add(s);
    } else if (v instanceof List<?> list) {
      for (Object o : list) if (o instanceof String s && com.modcron.nodes.bluetooth.Uuids.valid(s)) out.add(s);
    }
    return out;
  }

  /** For tests: what the cache holds for a device. */
  synchronized Map<String, Object> snapshot(String path) {
    Props p = devices.get(path);
    if (p == null) return null;
    Map<String, Object> m = new HashMap<>();
    m.put("address", p.address);
    m.put("rssi", p.rssi);
    return m;
  }
}
