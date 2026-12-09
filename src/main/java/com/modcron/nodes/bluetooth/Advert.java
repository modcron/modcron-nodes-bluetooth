// SPDX-License-Identifier: Apache-2.0
package com.modcron.nodes.bluetooth;

import java.time.Instant;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.SortedMap;
import java.util.TreeMap;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.node.JsonNodeFactory;
import tools.jackson.databind.node.ObjectNode;

/**
 * One advert seen from a device: what BlueZ reports for it at that moment. Manufacturer data is
 * keyed by the 16-bit company id, service data by the full 128-bit service UUID in lower case.
 *
 * @param address the device address as BlueZ reports it (for a bonded phone, its identity address)
 * @param addressType "public" or "random", null when unknown
 * @param name the device's name, null when it sends none
 * @param rssi the received signal strength in dBm, null when BlueZ gave none with this update
 * @param txPower the transmit power the device advertises in dBm, or null
 */
public record Advert(
    String adapter,
    String address,
    String addressType,
    String name,
    Integer rssi,
    Integer txPower,
    SortedMap<Integer, byte[]> manufacturerData,
    SortedMap<String, byte[]> serviceData,
    List<String> serviceUuids,
    Instant seenAt) {

  public Advert {
    manufacturerData =
        manufacturerData == null
            ? Collections.emptySortedMap()
            : Collections.unmodifiableSortedMap(new TreeMap<>(manufacturerData));
    TreeMap<String, byte[]> sd = new TreeMap<>();
    if (serviceData != null)
      serviceData.forEach((k, v) -> sd.put(Uuids.full(k), v));
    serviceData = Collections.unmodifiableSortedMap(sd);
    serviceUuids =
        serviceUuids == null ? List.of() : serviceUuids.stream().map(Uuids::full).toList();
  }

  /** The service data for a service UUID (16-bit or full), or null. */
  public byte[] serviceData(String uuid) {
    return serviceData.get(Uuids.full(uuid));
  }

  /** The manufacturer data for a company id, or null. */
  public byte[] manufacturerData(int companyId) {
    return manufacturerData.get(companyId);
  }

  /**
   * True when this advert carries the same data as {@code other}: the same name, manufacturer data,
   * service data and service UUIDs (RSSI and time aside).
   */
  public boolean sameDataAs(Advert other) {
    if (other == null) return false;
    return java.util.Objects.equals(name, other.name)
        && sameBytes(manufacturerData, other.manufacturerData)
        && sameBytes(serviceData, other.serviceData)
        && serviceUuids.equals(other.serviceUuids);
  }

  private static <K> boolean sameBytes(Map<K, byte[]> a, Map<K, byte[]> b) {
    if (a.size() != b.size()) return false;
    for (Map.Entry<K, byte[]> e : a.entrySet()) {
      if (!Arrays.equals(e.getValue(), b.get(e.getKey()))) return false;
    }
    return true;
  }

  /** The bytes this advert holds, roughly, for memory accounting. */
  public long sizeEstimate() {
    long n = 200;
    for (byte[] v : manufacturerData.values()) n += 48 + v.length;
    for (byte[] v : serviceData.values()) n += 120 + v.length;
    n += 80L * serviceUuids.size();
    if (name != null) n += 40 + name.length();
    return n;
  }

  /** The company id as written in payloads: {@code 0x004c}. */
  public static String companyKey(int companyId) {
    return String.format(Locale.ROOT, "0x%04x", companyId);
  }

  /** The advert as a message payload. */
  public ObjectNode toJson(JsonNodeFactory f) {
    ObjectNode o = f.objectNode();
    o.put("address", address);
    if (addressType != null) o.put("addressType", addressType);
    if (name != null) o.put("name", name);
    if (rssi != null) o.put("rssi", rssi);
    if (txPower != null) o.put("txPower", txPower);
    ObjectNode md = o.putObject("manufacturerData");
    manufacturerData.forEach((k, v) -> md.put(companyKey(k), Hex.of(v)));
    ObjectNode sd = o.putObject("serviceData");
    serviceData.forEach((k, v) -> sd.put(k, Hex.of(v)));
    var su = o.putArray("serviceUuids");
    serviceUuids.forEach(su::add);
    if (adapter != null) o.put("adapter", adapter);
    if (seenAt != null) o.put("seenAt", seenAt.toString());
    return o;
  }

  /**
   * An advert from a payload in the shape {@link #toJson} writes (BLE In's output), so BLE Decode
   * can read what BLE In sent, or an advert built by hand.
   *
   * @throws IllegalArgumentException with words naming the field that is wrong
   */
  public static Advert fromJson(JsonNode o) {
    if (o == null || !o.isObject())
      throw new IllegalArgumentException("The advert is not an object (as BLE In sends it).");
    JsonNode a = o.get("address");
    if (a == null || !a.isString() || !Address.valid(a.asString()))
      throw new IllegalArgumentException(
          "The advert has no address such as AA:BB:CC:DD:EE:FF (field 'address').");
    TreeMap<Integer, byte[]> md = new TreeMap<>();
    JsonNode mdj = o.get("manufacturerData");
    if (mdj != null && !mdj.isNull()) {
      if (!mdj.isObject())
        throw new IllegalArgumentException(
            "'manufacturerData' is not an object of company id to hex bytes.");
      for (Map.Entry<String, JsonNode> e : mdj.properties()) {
        int id;
        try {
          String k = e.getKey().strip().toLowerCase(Locale.ROOT);
          id = k.startsWith("0x") ? Integer.parseInt(k.substring(2), 16) : Integer.parseInt(k);
        } catch (NumberFormatException ex) {
          throw new IllegalArgumentException(
              "'manufacturerData' has the key '" + e.getKey() + "', not a company id such as 0x004c.");
        }
        if (id < 0 || id > 0xFFFF)
          throw new IllegalArgumentException(
              "'manufacturerData' has the company id " + e.getKey() + ", above 0xffff.");
        md.put(id, bytes(e.getValue(), "manufacturerData." + e.getKey()));
      }
    }
    TreeMap<String, byte[]> sd = new TreeMap<>();
    JsonNode sdj = o.get("serviceData");
    if (sdj != null && !sdj.isNull()) {
      if (!sdj.isObject())
        throw new IllegalArgumentException("'serviceData' is not an object of UUID to hex bytes.");
      for (Map.Entry<String, JsonNode> e : sdj.properties()) {
        if (!Uuids.valid(e.getKey()))
          throw new IllegalArgumentException(
              "'serviceData' has the key '" + e.getKey() + "', not a service UUID.");
        sd.put(e.getKey(), bytes(e.getValue(), "serviceData." + e.getKey()));
      }
    }
    java.util.ArrayList<String> su = new java.util.ArrayList<>();
    JsonNode suj = o.get("serviceUuids");
    if (suj != null && suj.isArray()) {
      for (JsonNode u : suj) {
        if (u.isString() && Uuids.valid(u.asString())) su.add(u.asString());
      }
    }
    Instant seen = null;
    JsonNode s = o.get("seenAt");
    if (s != null && s.isString()) {
      try {
        seen = Instant.parse(s.asString());
      } catch (java.time.format.DateTimeParseException e) {
        seen = null;
      }
    }
    return new Advert(
        text(o, "adapter"),
        Address.canonical(a.asString()),
        text(o, "addressType"),
        text(o, "name"),
        integer(o, "rssi"),
        integer(o, "txPower"),
        md,
        sd,
        su,
        seen);
  }

  private static String text(JsonNode o, String field) {
    JsonNode v = o.get(field);
    return v != null && v.isString() ? v.asString() : null;
  }

  private static Integer integer(JsonNode o, String field) {
    JsonNode v = o.get(field);
    return v != null && v.isIntegralNumber() && v.canConvertToInt() ? v.asInt() : null;
  }

  private static byte[] bytes(JsonNode v, String where) {
    if (v == null || !v.isString())
      throw new IllegalArgumentException("'" + where + "' is not a hex string.");
    try {
      return Hex.parse(v.asString());
    } catch (IllegalArgumentException e) {
      throw new IllegalArgumentException("'" + where + "' is " + e.getMessage() + ".");
    }
  }
}
