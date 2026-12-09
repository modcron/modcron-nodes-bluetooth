// SPDX-License-Identifier: Apache-2.0
package com.modcron.nodes.bluetooth;

import com.modcron.node.DraftView;
import com.modcron.node.Field;
import com.modcron.node.FieldKind;
import com.modcron.node.Message;
import com.modcron.node.NodeError;
import com.modcron.node.NodeHost;
import com.modcron.node.NodeType;
import com.modcron.node.Outputs;
import com.modcron.node.ProcessNode;
import com.modcron.node.Problem;
import com.modcron.nodes.bluetooth.decode.Counters;
import com.modcron.nodes.bluetooth.decode.Decoders;
import com.modcron.nodes.bluetooth.decode.DeviceKeys;
import com.modcron.nodes.bluetooth.decode.Outcome;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.node.ObjectNode;

@NodeType(
    id = "ble-decode",
    name = "BLE Decode",
    category = "bluetooth",
    icon = "binary",
    simulateSafe = true,
    outputs = {"out", "undecoded"},
    outputsNote =
        "out: readings. undecoded: adverts no decoder reads (other devices, encrypted ones without"
            + " a key, repeats), with the reason in payload.undecoded.",
    description =
        "Turns a sensor's advert (as BLE In sends it) into a reading: BTHome v2 (Shelly BLU,"
            + " thermometers on pvvx firmware and more), plain or encrypted, and Victron Instant"
            + " Readout (solar chargers, battery monitors, DC/DC converters and more). A reading is"
            + " {address, name, decoder, kind, values, units, encrypted, counter, rssi, seenAt}."
            + " Give each encrypted device's key in a secret. A device with a key whose advert"
            + " does not decrypt goes to the error output in words; other devices' adverts go to"
            + " 'undecoded'.")
public class BleDecode implements ProcessNode<BleDecode.Config> {

  /** A device with a friendly name and, for an encrypted one, its key. */
  public record Device(
      @Field(label = "Address", required = true, help = "The device's address, such as A4:C1:38:12:34:56.") String address,
      @Field(label = "Name", help = "A name for its readings, such as Greenhouse.") String name,
      @Field(
              label = "Key",
              kind = FieldKind.SECRET,
              help =
                  "For an encrypted device: the secret holding its 16-byte key as 32 hex digits"
                      + " (BTHome: the bind key; Victron: VictronConnect, Product info, Instant"
                      + " readout details, Encryption key).")
          String key) {}

  public record Config(
      @Field(
              label = "Advert",
              kind = FieldKind.PATH,
              defaultValue = "\"payload\"",
              help = "Where the advert is in the message, as BLE In sends it: payload by default.")
          String advert,
      @Field(label = "Devices", kind = FieldKind.ROWS, help = "Names and keys per device. Plain BTHome devices need no entry.")
          List<Device> devices,
      @Field(
              label = "Decoders",
              kind = FieldKind.MULTISELECT,
              options = {"bthome", "victron"},
              help = "The decoders to try, in this order. None ticked: all of them.")
          List<String> decoders,
      @Field(
              label = "Pass repeats",
              kind = FieldKind.BOOLEAN,
              defaultValue = "false",
              help =
                  "Off: an advert repeating the last one of its device (same packet id or counter)"
                      + " goes to 'undecoded'. On: it is decoded again.")
          Boolean passRepeats) {}

  private DeviceKeys keys = DeviceKeys.NONE;
  private final Map<String, String> names = new HashMap<>();
  private Decoders decoders;
  private final Counters counters = new Counters();

  @Override
  public void start(NodeHost<Config> host) throws Exception {
    Config c = host.config();
    List<Problem> problems = validate(c, null);
    if (!problems.isEmpty()) throw new NodeError(problems.get(0).message());
    Map<String, byte[]> k = new HashMap<>();
    names.clear();
    if (c.devices() != null) {
      for (Device d : c.devices()) {
        String a = Address.canonical(d.address());
        if (d.name() != null && !d.name().isBlank()) names.put(a, d.name().strip());
        if (d.key() != null && !d.key().isBlank()) {
          String hex = host.secret(d.key());
          if (hex == null) throw new NodeError("Devices, " + a + ": there is no secret named '" + d.key() + "'.");
          byte[] key;
          try {
            key = Hex.parse(hex);
          } catch (IllegalArgumentException e) {
            throw new NodeError("Devices, " + a + ": the key in secret '" + d.key() + "' is " + e.getMessage() + ".");
          }
          if (key.length != 16)
            throw new NodeError(
                "Devices, " + a + ": the key in secret '" + d.key() + "' has " + key.length + " bytes; it needs 16 (32 hex digits).");
          k.put(a, key);
        }
      }
    }
    keys = new DeviceKeys(k);
    decoders = new Decoders(c.decoders());
  }

  @Override
  public Outputs onMessage(Message in, NodeHost<Config> host) throws Exception {
    Config c = host.config();
    String path = c.advert() == null || c.advert().isBlank() ? "payload" : c.advert();
    JsonNode a = in.valueAt(path);
    Advert advert;
    try {
      advert = Advert.fromJson(a);
    } catch (IllegalArgumentException e) {
      return Outputs.none().andError(in, "BLE Decode: " + path + " is not an advert: " + e.getMessage());
    }
    Outcome o = decoders.decode(advert, keys, Boolean.TRUE.equals(c.passRepeats()) ? new Counters() : counters);
    return switch (o) {
      case Outcome.Reading r -> Outputs.to("out", in.withPayload(reading(host, advert, r)));
      case Outcome.Undecoded u -> {
        ObjectNode p = advert.toJson(host.json());
        p.put("undecoded", u.reason());
        yield Outputs.to("undecoded", in.withPayload(p));
      }
      case Outcome.Failed f -> Outputs.none().andError(in, "BLE Decode (" + f.decoder() + "): " + f.words());
    };
  }

  private ObjectNode reading(NodeHost<Config> host, Advert advert, Outcome.Reading r) {
    ObjectNode p = host.json().objectNode();
    p.put("address", advert.address());
    String name = names.get(advert.address());
    if (name != null) p.put("name", name);
    else if (advert.name() != null) p.put("name", advert.name());
    p.put("decoder", r.decoder());
    if (r.kind() != null) p.put("kind", r.kind());
    ObjectNode values = p.putObject("values");
    r.values().forEach((k, v) -> {
      switch (v) {
        case null -> values.putNull(k);
        case Long l -> values.put(k, l);
        case Double d -> values.put(k, d);
        case Boolean b -> values.put(k, b);
        default -> values.put(k, v.toString());
      }
    });
    ObjectNode units = p.putObject("units");
    r.units().forEach(units::put);
    p.put("encrypted", r.encrypted());
    if (r.counter() != null) p.put("counter", r.counter());
    if (advert.rssi() != null) p.put("rssi", advert.rssi());
    if (advert.seenAt() != null) p.put("seenAt", advert.seenAt().toString());
    return p;
  }

  @Override
  public List<Problem> validate(Config c, DraftView draft) {
    List<Problem> p = new ArrayList<>();
    if (c.devices() != null) {
      Set<String> seen = new HashSet<>();
      for (Device d : c.devices()) {
        if (d.address() == null || !Address.valid(d.address())) {
          p.add(Problem.error("devices", "'" + (d.address() == null ? "" : d.address().strip()) + "' is not a Bluetooth address such as AA:BB:CC:DD:EE:FF."));
          continue;
        }
        if (!seen.add(Address.canonical(d.address())))
          p.add(Problem.error("devices", Address.canonical(d.address()) + " is listed twice."));
      }
    }
    if (c.decoders() != null) {
      for (String d : c.decoders())
        if (!Decoders.ids().contains(d))
          p.add(Problem.error("decoders", "'" + d + "' is not a decoder; there are " + String.join(", ", Decoders.ids()) + "."));
    }
    return p;
  }
}
