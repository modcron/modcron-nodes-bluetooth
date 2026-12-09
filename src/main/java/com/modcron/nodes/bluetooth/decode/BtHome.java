// SPDX-License-Identifier: Apache-2.0
package com.modcron.nodes.bluetooth.decode;

import com.modcron.nodes.bluetooth.Address;
import com.modcron.nodes.bluetooth.Advert;
import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.util.Arrays;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * BTHome version 2 (bthome.io): service data under UUID {@code fcd2}, a device information byte
 * (bit 0 encrypted, bit 2 sends on events only, bits 5–7 the version), then objects of an id byte
 * and a little-endian value. Encrypted adverts are AES-CCM with a 16-byte key per device, the
 * device address, UUID, device information byte and a 4-byte counter as nonce, and a 4-byte MIC.
 *
 * <p>Objects come in ascending id order; parsing stops at the first id this decoder doesn't know
 * (as the format asks of receivers), keeping what came before it. A second value of the same name
 * is named {@code temperature_2}, and so on.
 */
public final class BtHome implements Decoder {
  public static final String UUID = "0000fcd2-0000-1000-8000-00805f9b34fb";

  private enum Kind {
    U8(1, false),
    S8(1, true),
    U16(2, false),
    S16(2, true),
    U24(3, false),
    S24(3, true),
    U32(4, false),
    S32(4, true),
    BOOL(1, false),
    EVENT(1, false),
    DIMMER(2, false),
    TEXT(-1, false),
    RAW(-1, false),
    TIMESTAMP(4, false),
    FIRMWARE4(4, false),
    FIRMWARE3(3, false),
    COMMAND(-1, false);

    final int length;
    final boolean signed;

    Kind(int length, boolean signed) {
      this.length = length;
      this.signed = signed;
    }
  }

  private record Obj(String name, Kind kind, String factor, String unit) {}

  private static final Map<Integer, Obj> OBJECTS = new HashMap<>();

  private static void o(int id, String name, Kind kind, String factor, String unit) {
    OBJECTS.put(id, new Obj(name, kind, factor, unit));
  }

  private static void b(int id, String name) {
    OBJECTS.put(id, new Obj(name, Kind.BOOL, "1", null));
  }

  static {
    o(0x00, "packet_id", Kind.U8, "1", null);
    o(0x01, "battery", Kind.U8, "1", "%");
    o(0x02, "temperature", Kind.S16, "0.01", "°C");
    o(0x03, "humidity", Kind.U16, "0.01", "%");
    o(0x04, "pressure", Kind.U24, "0.01", "hPa");
    o(0x05, "illuminance", Kind.U24, "0.01", "lx");
    o(0x06, "mass_kg", Kind.U16, "0.01", "kg");
    o(0x07, "mass_lb", Kind.U16, "0.01", "lb");
    o(0x08, "dewpoint", Kind.S16, "0.01", "°C");
    o(0x09, "count", Kind.U8, "1", null);
    o(0x0A, "energy", Kind.U24, "0.001", "kWh");
    o(0x0B, "power", Kind.U24, "0.01", "W");
    o(0x0C, "voltage", Kind.U16, "0.001", "V");
    o(0x0D, "pm2_5", Kind.U16, "1", "µg/m³");
    o(0x0E, "pm10", Kind.U16, "1", "µg/m³");
    b(0x0F, "generic_boolean");
    b(0x10, "power_on");
    b(0x11, "opening");
    o(0x12, "co2", Kind.U16, "1", "ppm");
    o(0x13, "tvoc", Kind.U16, "1", "µg/m³");
    o(0x14, "moisture", Kind.U16, "0.01", "%");
    b(0x15, "battery_low");
    b(0x16, "battery_charging");
    b(0x17, "carbon_monoxide");
    b(0x18, "cold");
    b(0x19, "connectivity");
    b(0x1A, "door");
    b(0x1B, "garage_door");
    b(0x1C, "gas_detected");
    b(0x1D, "heat");
    b(0x1E, "light");
    b(0x1F, "lock");
    b(0x20, "moisture_detected");
    b(0x21, "motion");
    b(0x22, "moving");
    b(0x23, "occupancy");
    b(0x24, "plug");
    b(0x25, "presence");
    b(0x26, "problem");
    b(0x27, "running");
    b(0x28, "safety");
    b(0x29, "smoke");
    b(0x2A, "sound");
    b(0x2B, "tamper");
    b(0x2C, "vibration");
    b(0x2D, "window");
    o(0x2E, "humidity", Kind.U8, "1", "%");
    o(0x2F, "moisture", Kind.U8, "1", "%");
    o(0x3A, "button", Kind.EVENT, "1", null);
    o(0x3B, "command", Kind.COMMAND, "1", null);
    o(0x3C, "dimmer", Kind.DIMMER, "1", null);
    o(0x3D, "count", Kind.U16, "1", null);
    o(0x3E, "count", Kind.U32, "1", null);
    o(0x3F, "rotation", Kind.S16, "0.1", "°");
    o(0x40, "distance", Kind.U16, "1", "mm");
    o(0x41, "distance", Kind.U16, "0.1", "m");
    o(0x42, "duration", Kind.U24, "0.001", "s");
    o(0x43, "current", Kind.U16, "0.001", "A");
    o(0x44, "speed", Kind.U16, "0.01", "m/s");
    o(0x45, "temperature", Kind.S16, "0.1", "°C");
    o(0x46, "uv_index", Kind.U8, "0.1", null);
    o(0x47, "volume", Kind.U16, "0.1", "L");
    o(0x48, "volume", Kind.U16, "1", "mL");
    o(0x49, "volume_flow_rate", Kind.U16, "0.001", "m³/h");
    o(0x4A, "voltage", Kind.U16, "0.1", "V");
    o(0x4B, "gas", Kind.U24, "0.001", "m³");
    o(0x4C, "gas", Kind.U32, "0.001", "m³");
    o(0x4D, "energy", Kind.U32, "0.001", "kWh");
    o(0x4E, "volume", Kind.U32, "0.001", "L");
    o(0x4F, "water", Kind.U32, "0.001", "L");
    o(0x50, "timestamp", Kind.TIMESTAMP, "1", null);
    o(0x51, "acceleration", Kind.U16, "0.001", "m/s²");
    o(0x52, "gyroscope", Kind.U16, "0.001", "°/s");
    o(0x53, "text", Kind.TEXT, "1", null);
    o(0x54, "raw", Kind.RAW, "1", null);
    o(0x55, "volume_storage", Kind.U32, "0.001", "L");
    o(0x56, "conductivity", Kind.U16, "1", "µS/cm");
    o(0x57, "temperature", Kind.S8, "1", "°C");
    o(0x58, "temperature", Kind.S8, "0.35", "°C");
    o(0x59, "count", Kind.S8, "1", null);
    o(0x5A, "count", Kind.S16, "1", null);
    o(0x5B, "count", Kind.S32, "1", null);
    o(0x5C, "power", Kind.S32, "0.01", "W");
    o(0x5D, "current", Kind.S16, "0.001", "A");
    o(0x5E, "direction", Kind.U16, "0.01", "°");
    o(0x5F, "precipitation", Kind.U16, "0.1", "mm");
    o(0x60, "channel", Kind.U8, "1", null);
    o(0x61, "rotational_speed", Kind.U16, "1", "rpm");
    o(0x62, "speed", Kind.S32, "0.000001", "m/s");
    o(0x63, "acceleration", Kind.S32, "0.000001", "m/s²");
    o(0x64, "light_level", Kind.U8, "1", null);
    o(0x65, "settings_revision", Kind.U8, "1", null);
    o(0x66, "frequency", Kind.U16, "0.01", "Hz");
    o(0x67, "progress", Kind.U8, "1", "%");
    o(0xF0, "device_type_id", Kind.U16, "1", null);
    o(0xF1, "firmware_version", Kind.FIRMWARE4, "1", null);
    o(0xF2, "firmware_version", Kind.FIRMWARE3, "1", null);
  }

  private static final String[] BUTTON = {
    "none", "press", "double_press", "triple_press", "long_press", "long_double_press",
    "long_triple_press"
  };

  @Override
  public String id() {
    return "bthome";
  }

  @Override
  public boolean claims(Advert advert) {
    return advert.serviceData(UUID) != null;
  }

  @Override
  public Outcome decode(Advert advert, DeviceKeys keys, Counters counters) {
    byte[] data = advert.serviceData(UUID);
    if (data == null || data.length < 1) return new Outcome.Undecoded("BTHome advert with no data");
    int info = data[0] & 0xFF;
    int version = info >>> 5;
    if (version != 2)
      return new Outcome.Undecoded("BTHome version " + version + " (only version 2 is read)");
    boolean encrypted = (info & 0x01) != 0;
    byte[] objects;
    Long counter = null;
    if (encrypted) {
      byte[] key = keys.forDevice(advert.address());
      if (key == null) return new Outcome.Undecoded("encrypted BTHome advert; no key for this device");
      try {
        if (data.length < 1 + 4 + 4)
          return new Outcome.Failed(id(), "The encrypted BTHome advert is too short to hold a counter and a check.");
        byte[] cipherText = Arrays.copyOfRange(data, 1, data.length - 8);
        byte[] ctr = Arrays.copyOfRange(data, data.length - 8, data.length - 4);
        byte[] mic = Arrays.copyOfRange(data, data.length - 4, data.length);
        byte[] nonce = new byte[13];
        System.arraycopy(Address.bytes(advert.address()), 0, nonce, 0, 6);
        nonce[6] = (byte) 0xD2;
        nonce[7] = (byte) 0xFC;
        nonce[8] = (byte) info;
        System.arraycopy(ctr, 0, nonce, 9, 4);
        objects = Aes.ccmDecrypt(key, nonce, cipherText, mic);
        if (objects == null)
          return new Outcome.Failed(
              id(),
              "The encrypted BTHome advert does not decrypt with the key given for "
                  + advert.address()
                  + ": the key is wrong, or the advert was changed on the way.");
        counter = (ctr[0] & 0xFFL) | (ctr[1] & 0xFFL) << 8 | (ctr[2] & 0xFFL) << 16 | (ctr[3] & 0xFFL) << 24;
        Long last = counters.last(id(), advert.address());
        if (last != null && counter.longValue() == last) return new Outcome.Undecoded("repeat of the last advert");
        if (last != null && counter < last)
          return new Outcome.Failed(
              id(),
              "The encrypted BTHome advert from "
                  + advert.address()
                  + " has counter "
                  + counter
                  + ", lower than the "
                  + last
                  + " seen before: a replayed advert, or the device restarted its counter (then"
                  + " restart this node).");
      } catch (GeneralSecurityException e) {
        return new Outcome.Failed(id(), "AES is not available in this Java runtime.");
      } finally {
        Arrays.fill(key, (byte) 0);
      }
    } else {
      objects = Arrays.copyOfRange(data, 1, data.length);
    }
    Map<String, Object> values = new LinkedHashMap<>();
    Map<String, String> units = new LinkedHashMap<>();
    Map<String, Integer> seen = new HashMap<>();
    Long packetId = null;
    int i = 0;
    while (i < objects.length) {
      int id = objects[i] & 0xFF;
      Obj obj = OBJECTS.get(id);
      if (obj == null) break;
      i++;
      int len = obj.kind.length;
      if (obj.kind == Kind.TEXT || obj.kind == Kind.RAW) {
        if (i >= objects.length) break;
        len = objects[i] & 0xFF;
        i++;
      } else if (obj.kind == Kind.COMMAND) {
        if (i >= objects.length) break;
        len = (objects[i] & 0x1F) + 1;
        i++;
      }
      if (i + len > objects.length) break;
      byte[] v = Arrays.copyOfRange(objects, i, i + len);
      i += len;
      if (id == 0x00) {
        packetId = (long) (v[0] & 0xFF);
        continue;
      }
      int n = seen.merge(obj.name, 1, Integer::sum);
      String name = n == 1 ? obj.name : obj.name + "_" + n;
      Object value = value(obj, v);
      values.put(name, value);
      if (obj.unit != null) units.put(name, obj.unit);
    }
    if (!encrypted && packetId != null) {
      Long last = counters.last(id(), advert.address());
      if (last != null && last.longValue() == packetId) return new Outcome.Undecoded("repeat of the last advert");
      counters.remember(id(), advert.address(), packetId);
    }
    if (encrypted) counters.remember(id(), advert.address(), counter);
    return new Outcome.Reading(id(), null, values, units, encrypted, encrypted ? counter : packetId);
  }

  private static Object value(Obj obj, byte[] v) {
    switch (obj.kind) {
      case BOOL:
        return v[0] != 0;
      case EVENT:
        {
          int e = v[0] & 0xFF;
          if (e < BUTTON.length) return BUTTON[e];
          if (e == 0x80) return "hold_press";
          if (e == 0x81) return "hold_release";
          return "event_" + e;
        }
      case DIMMER:
        {
          int e = v[0] & 0xFF;
          int steps = v[1] & 0xFF;
          if (e == 1) return "rotate_left " + steps;
          if (e == 2) return "rotate_right " + steps;
          return "none";
        }
      case TEXT:
        return new String(v, StandardCharsets.UTF_8);
      case RAW:
      case COMMAND:
        return com.modcron.nodes.bluetooth.Hex.of(v);
      case TIMESTAMP:
        return java.time.Instant.ofEpochSecond(unsigned(v)).toString();
      case FIRMWARE4:
        return (v[3] & 0xFF) + "." + (v[2] & 0xFF) + "." + (v[1] & 0xFF) + "." + (v[0] & 0xFF);
      case FIRMWARE3:
        return (v[2] & 0xFF) + "." + (v[1] & 0xFF) + "." + (v[0] & 0xFF);
      default:
        {
          long raw = obj.kind.signed ? signed(v) : unsigned(v);
          if (obj.factor.equals("1")) return raw;
          return new BigDecimal(raw).multiply(new BigDecimal(obj.factor)).stripTrailingZeros().doubleValue();
        }
    }
  }

  private static long unsigned(byte[] v) {
    long r = 0;
    for (int i = v.length - 1; i >= 0; i--) r = (r << 8) | (v[i] & 0xFF);
    return r;
  }

  private static long signed(byte[] v) {
    long r = unsigned(v);
    int bits = v.length * 8;
    if ((r & (1L << (bits - 1))) != 0) r -= 1L << bits;
    return r;
  }
}
