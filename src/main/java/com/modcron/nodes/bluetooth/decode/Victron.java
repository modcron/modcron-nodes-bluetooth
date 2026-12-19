// SPDX-License-Identifier: Apache-2.0
package com.modcron.nodes.bluetooth.decode;

import com.modcron.nodes.bluetooth.Advert;
import java.security.GeneralSecurityException;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Victron Instant Readout, following Victron's "extra manufacturer data" document: manufacturer
 * data of company 0x02e1 starting 0x10, then the product id (2 bytes, little-endian), the record
 * type (1 byte), a 16-bit IV (little-endian), the first byte of the device's key (a check), and the
 * record, AES-CTR encrypted with the device's 16-byte key (VictronConnect: Product info, Instant
 * readout details). The record's fields are packed from the least significant bit; all-ones in a
 * field means not available, given as null.
 */
public final class Victron implements Decoder {
  public static final int COMPANY = 0x02E1;

  /** A field of a record: its name, bits, signedness, scale and unit. */
  private record F(String name, int bits, boolean signed, double scale, String unit, int kind) {}

  private static final int NUM = 0;
  private static final int STATE = 1;
  private static final int SKIP = 2;
  private static final int CELSIUS_MINUS_40 = 3;

  private static F n(String name, int bits, boolean signed, double scale, String unit) {
    return new F(name, bits, signed, scale, unit, NUM);
  }

  private static F state(String name) {
    return new F(name, 8, false, 1, null, STATE);
  }

  private record Layout(String kind, List<F> fields) {}

  private static final Map<Integer, Layout> LAYOUTS = new LinkedHashMap<>();

  static {
    LAYOUTS.put(
        0x01,
        new Layout(
            "solar charger",
            List.of(
                state("charge_state"),
                n("charger_error", 8, false, 1, null),
                n("battery_voltage", 16, true, 0.01, "V"),
                n("battery_current", 16, true, 0.1, "A"),
                n("yield_today", 16, false, 10, "Wh"),
                n("solar_power", 16, false, 1, "W"),
                n("load_current", 9, false, 0.1, "A"))));
    LAYOUTS.put(
        0x02,
        new Layout(
            "battery monitor",
            List.of(
                n("remaining_minutes", 16, false, 1, "min"),
                n("voltage", 16, true, 0.01, "V"),
                n("alarm", 16, false, 1, null),
                new F("aux", 16, false, 1, null, SKIP),
                new F("aux_mode", 2, false, 1, null, SKIP),
                n("current", 22, true, 0.001, "A"),
                n("consumed_ah", 20, false, -0.1, "Ah"),
                n("state_of_charge", 10, false, 0.1, "%"))));
    LAYOUTS.put(
        0x03,
        new Layout(
            "inverter",
            List.of(
                state("device_state"),
                n("alarm", 16, false, 1, null),
                n("battery_voltage", 16, true, 0.01, "V"),
                n("ac_apparent_power", 16, false, 1, "VA"),
                n("ac_voltage", 15, false, 0.01, "V"),
                n("ac_current", 11, false, 0.1, "A"))));
    LAYOUTS.put(
        0x04,
        new Layout(
            "DC/DC converter",
            List.of(
                state("device_state"),
                n("charger_error", 8, false, 1, null),
                n("input_voltage", 16, false, 0.01, "V"),
                n("output_voltage", 16, true, 0.01, "V"),
                n("off_reason", 32, false, 1, null))));
    LAYOUTS.put(
        0x08,
        new Layout(
            "AC charger",
            List.of(
                state("charge_state"),
                n("charger_error", 8, false, 1, null),
                n("output_voltage_1", 13, false, 0.01, "V"),
                n("output_current_1", 11, false, 0.1, "A"),
                n("output_voltage_2", 13, false, 0.01, "V"),
                n("output_current_2", 11, false, 0.1, "A"),
                n("output_voltage_3", 13, false, 0.01, "V"),
                n("output_current_3", 11, false, 0.1, "A"),
                new F("temperature", 7, false, 1, "°C", CELSIUS_MINUS_40),
                n("ac_current", 9, false, 0.1, "A"))));
    LAYOUTS.put(
        0x09,
        new Layout(
            "smart battery protect",
            List.of(
                state("device_state"),
                n("output_state", 8, false, 1, null),
                n("error_code", 8, false, 1, null),
                n("alarm", 16, false, 1, null),
                n("warning", 16, false, 1, null),
                n("input_voltage", 16, true, 0.01, "V"),
                n("output_voltage", 16, false, 0.01, "V"),
                n("off_reason", 32, false, 1, null))));
    LAYOUTS.put(
        0x0D,
        new Layout(
            "DC energy meter",
            List.of(
                n("meter_type", 16, true, 1, null),
                n("voltage", 16, true, 0.01, "V"),
                n("alarm", 16, false, 1, null),
                new F("aux", 16, false, 1, null, SKIP),
                new F("aux_mode", 2, false, 1, null, SKIP),
                n("current", 22, true, 0.001, "A"))));
    LAYOUTS.put(
        0x0F,
        new Layout(
            "Orion XS",
            List.of(
                state("device_state"),
                n("charger_error", 8, false, 1, null),
                n("output_voltage", 16, false, 0.01, "V"),
                n("output_current", 16, false, 0.1, "A"),
                n("input_voltage", 16, false, 0.01, "V"),
                n("input_current", 16, false, 0.1, "A"),
                n("off_reason", 32, false, 1, null))));
  }

  /** VE.Direct operation states, as words. */
  private static String stateWord(int v) {
    return switch (v) {
      case 0 -> "off";
      case 1 -> "low power";
      case 2 -> "fault";
      case 3 -> "bulk";
      case 4 -> "absorption";
      case 5 -> "float";
      case 6 -> "storage";
      case 7 -> "equalize";
      case 9 -> "inverting";
      case 11 -> "power supply";
      case 245 -> "starting up";
      case 246 -> "repeated absorption";
      case 247 -> "recondition";
      case 248 -> "battery safe";
      case 249 -> "active";
      case 252 -> "external control";
      default -> "state " + v;
    };
  }

  @Override
  public String id() {
    return "victron";
  }

  @Override
  public boolean claims(Advert advert) {
    byte[] d = advert.manufacturerData(COMPANY);
    return d != null && d.length >= 1 && d[0] == 0x10;
  }

  @Override
  public Outcome decode(Advert advert, DeviceKeys keys, Counters counters) {
    byte[] d = advert.manufacturerData(COMPANY);
    if (d == null || d.length < 9) return new Outcome.Undecoded("Victron advert too short for a record");
    int recordType = d[4] & 0xFF;
    int iv = (d[5] & 0xFF) | (d[6] & 0xFF) << 8;
    byte[] key = keys.forDevice(advert.address());
    if (key == null) return new Outcome.Undecoded("Victron advert; no key for this device");
    try {
      if (key[0] != d[7])
        return new Outcome.Failed(
            id(),
            "The Victron advert from "
                + advert.address()
                + " does not match the key given for it (its key check byte differs): copy the"
                + " key again from VictronConnect, Product info, Instant readout details.");
      Layout layout = LAYOUTS.get(recordType);
      if (layout == null)
        return new Outcome.Undecoded(String.format(java.util.Locale.ROOT, "Victron record type 0x%02x is not read yet", recordType));
      Long last = counters.last(id(), advert.address());
      if (last != null && last == iv) return new Outcome.Undecoded("repeat of the last advert");
      byte[] plain = Aes.ctrLittleEndian(key, iv, Arrays.copyOfRange(d, 8, d.length));
      counters.remember(id(), advert.address(), iv);
      Map<String, Object> values = new LinkedHashMap<>();
      Map<String, String> units = new LinkedHashMap<>();
      Bits bits = new Bits(plain);
      long aux = 0;
      long auxMode = 3;
      for (F f : layout.fields()) {
        if (!bits.has(f.bits())) break;
        long raw = bits.read(f.bits());
        long allOnes = (1L << f.bits()) - 1;
        boolean na = f.signed() ? raw == (allOnes >>> 1) : raw == allOnes;
        if (f.kind() == SKIP) {
          if (f.name().equals("aux")) aux = raw;
          else auxMode = raw;
          continue;
        }
        Object value;
        if (na) value = null;
        else if (f.kind() == STATE) value = stateWord((int) raw);
        else if (f.kind() == CELSIUS_MINUS_40) value = raw - 40;
        else {
          long v = f.signed() && (raw & (1L << (f.bits() - 1))) != 0 ? raw - (1L << f.bits()) : raw;
          value = scaled(v, f.scale());
        }
        values.put(f.name(), value);
        if (f.unit() != null) units.put(f.name(), f.unit());
      }
      if (recordType == 0x02 || recordType == 0x0D) {
        switch ((int) auxMode) {
          case 0 -> {
            values.put("starter_voltage", scaled((short) aux, 0.01));
            units.put("starter_voltage", "V");
          }
          case 1 -> {
            if (recordType == 0x02) {
              values.put("midpoint_voltage", scaled(aux, 0.01));
              units.put("midpoint_voltage", "V");
            }
          }
          case 2 -> {
            values.put("temperature", aux == 0xFFFF ? null : scaled(aux - 27315, 0.01));
            units.put("temperature", "°C");
          }
          default -> {}
        }
      }
      return new Outcome.Reading(id(), layout.kind(), values, units, true, (long) iv);
    } catch (GeneralSecurityException e) {
      return new Outcome.Failed(id(), "AES is not available in this Java runtime.");
    } finally {
      Arrays.fill(key, (byte) 0);
    }
  }

  private static Object scaled(long v, double scale) {
    if (scale == Math.rint(scale) && scale >= 1) return v * (long) scale;
    return new java.math.BigDecimal(v).multiply(java.math.BigDecimal.valueOf(scale)).stripTrailingZeros().doubleValue();
  }

  /** Reads fields packed from the least significant bit of the first byte on. */
  private static final class Bits {
    private final byte[] data;
    private int index;

    Bits(byte[] data) {
      this.data = data;
    }

    boolean has(int n) {
      return index + n <= data.length * 8;
    }

    long read(int n) {
      long v = 0;
      for (int i = 0; i < n; i++, index++) {
        long bit = (data[index >> 3] >> (index & 7)) & 1;
        v |= bit << i;
      }
      return v;
    }
  }
}
