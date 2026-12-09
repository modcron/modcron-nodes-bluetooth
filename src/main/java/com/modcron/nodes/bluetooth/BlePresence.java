// SPDX-License-Identifier: Apache-2.0
package com.modcron.nodes.bluetooth;

import com.modcron.node.ConnectionNeed;
import com.modcron.node.Context;
import com.modcron.node.DraftView;
import com.modcron.node.Field;
import com.modcron.node.FieldKind;
import com.modcron.node.NodeError;
import com.modcron.node.NodeType;
import com.modcron.node.Problem;
import com.modcron.node.ServiceView;
import com.modcron.node.TriggerDisabled;
import com.modcron.node.TriggerHost;
import com.modcron.node.TriggerNode;
import com.modcron.nodes.bluetooth.presence.IBeacon;
import com.modcron.nodes.bluetooth.presence.Presence;
import com.modcron.nodes.bluetooth.presence.RpaResolver;
import com.modcron.nodes.bluetooth.presence.Unsent;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.node.ObjectNode;

@NodeType(
    id = "ble-presence",
    name = "BLE Presence",
    category = "bluetooth",
    icon = "user-check",
    takesOutsideInput = true,
    description =
        "Says when a tracked phone or beacon arrives and when it leaves: one message per change"
            + " (present or away), never a stream. A device is present once its smoothed signal"
            + " reaches the arrive threshold, and away once it hasn't been seen (at the leave"
            + " threshold or stronger) for the away time: never for a weak signal alone, as idle"
            + " phones advertise less often. Track a phone paired with the host by its identity"
            + " address (BlueZ then reports it under that address), a beacon by its fixed address"
            + " or its iBeacon UUID, major and minor, or a phone by its identity resolving key"
            + " (kept in a secret). The last state is remembered, so a restart reports only real"
            + " changes.")
public class BlePresence implements TriggerNode<BlePresence.Config> {

  /** One tracked device. Give an address, an identity resolving key, or an iBeacon UUID. */
  public record Tracked(
      @Field(label = "Name", required = true, help = "The device's name in the messages, such as Alex's phone.")
          String name,
      @Field(
              label = "Address",
              help =
                  "The device's fixed address: a paired phone's identity address (bluetoothctl"
                      + " devices on the host shows it), or a beacon's address.")
          String address,
      @Field(
              label = "Identity resolving key",
              kind = FieldKind.SECRET,
              help =
                  "For a phone not paired with this host: the secret holding its identity"
                      + " resolving key (32 hex digits), as found on a host it is paired with in"
                      + " /var/lib/bluetooth/<adapter>/<device>/info under [IdentityResolvingKey]."
                      + " Its changing private addresses are then recognised.")
          String irk,
      @Field(label = "iBeacon UUID", help = "For an iBeacon: its proximity UUID.") String beaconUuid,
      @Field(label = "iBeacon major", kind = FieldKind.NUMBER, help = "Optional, with the iBeacon UUID: 0 to 65535.")
          Integer beaconMajor,
      @Field(label = "iBeacon minor", kind = FieldKind.NUMBER, help = "Optional, with the iBeacon UUID: 0 to 65535.")
          Integer beaconMinor) {}

  public record Config(
      @Field(
              label = "Adapter",
              kind = FieldKind.SERVICE,
              serviceType = "bluetooth-adapter",
              required = true,
              help = "The host's Bluetooth adapter to listen with.")
          String adapter,
      @Field(label = "Devices", kind = FieldKind.ROWS, required = true, help = "The phones and beacons to track.")
          List<Tracked> devices,
      @Field(
              label = "Arrive at (dBm)",
              kind = FieldKind.NUMBER,
              defaultValue = "-75",
              help = "An away device is present once its smoothed RSSI reaches this (nearer 0 is stronger).")
          Integer arriveRssi,
      @Field(
              label = "Leave below (dBm)",
              kind = FieldKind.NUMBER,
              defaultValue = "-90",
              help =
                  "While present, sightings weaker than this don't count as seen. At or below"
                      + " Arrive at, so a device at the edge of range doesn't flicker.")
          Integer leaveRssi,
      @Field(
              label = "Away after (minutes)",
              kind = FieldKind.NUMBER,
              defaultValue = "4",
              help = "A present device not seen for this long is away. 1 to 240; 3 to 5 suits phones.")
          Integer awayMinutes,
      @Field(
              label = "Smoothing",
              kind = FieldKind.SELECT,
              options = {"none", "light", "medium", "strong"},
              defaultValue = "\"medium\"",
              help = "How much the RSSI is smoothed before the thresholds: stronger rides out more noise, but reacts later.")
          String smoothing,
      @Field(
              label = "Key byte order",
              kind = FieldKind.SELECT,
              options = {"auto", "bluez", "spec"},
              defaultValue = "\"auto\"",
              help =
                  "How identity resolving keys are written: bluez (as BlueZ stores them, least"
                      + " significant byte first), spec (as the Bluetooth specification writes"
                      + " them), or auto (either; the node log says which matched).")
          String keyOrder) {

    Presence.Rules rules() {
      double s =
          switch (smoothing == null ? "medium" : smoothing) {
            case "none" -> 1.0;
            case "light" -> 0.5;
            case "strong" -> 0.15;
            default -> 0.3;
          };
      return new Presence.Rules(
          arriveRssi == null ? -75 : arriveRssi,
          leaveRssi == null ? -90 : leaveRssi,
          Duration.ofMinutes(awayMinutes == null ? 4 : awayMinutes),
          s);
    }

    RpaResolver.KeyOrder order() {
      return switch (keyOrder == null ? "auto" : keyOrder) {
        case "bluez" -> RpaResolver.KeyOrder.BLUEZ;
        case "spec" -> RpaResolver.KeyOrder.SPEC;
        default -> RpaResolver.KeyOrder.AUTO;
      };
    }
  }

  static final String CONTEXT_KEY = "presence";

  /** A tracked device, ready to match adverts. */
  static final class Watched {
    final Tracked spec;
    final String address;
    final RpaResolver resolver;
    final Presence presence;
    boolean orderNoted;
    String lastAddress;

    Watched(Tracked spec, String address, RpaResolver resolver, Presence presence) {
      this.spec = spec;
      this.address = address;
      this.resolver = resolver;
      this.presence = presence;
    }

    boolean matches(Advert a, Map<String, Boolean> resolved) {
      if (address != null && address.equals(a.address())) return true;
      if (spec.beaconUuid() != null && !spec.beaconUuid().isBlank()) {
        IBeacon b = IBeacon.of(a);
        if (b != null && b.is(spec.beaconUuid(), spec.beaconMajor(), spec.beaconMinor())) return true;
      }
      if (resolver != null && RpaResolver.isResolvable(a.address())) {
        String k = spec.name() + "|" + a.address();
        Boolean r = resolved.get(k);
        if (r == null) {
          RpaResolver.Match m = resolver.resolve(a.address());
          r = m != null;
          resolved.put(k, r);
          if (m != null && !orderNoted) {
            orderNoted = true;
            lastOrder = m.order();
          }
        }
        return r;
      }
      return false;
    }

    RpaResolver.KeyOrder lastOrder;
  }

  private final Object lock = new Object();
  private final List<Watched> watched = new ArrayList<>();
  private final Map<String, Boolean> resolved =
      new LinkedHashMap<>(64, 0.75f, true) {
        @Override
        protected boolean removeEldestEntry(Map.Entry<String, Boolean> eldest) {
          return size() > 4096;
        }
      };
  private Unsent unsent;
  private Listening listening;
  private com.modcron.node.Registration ticker;
  private volatile boolean stopped;

  @Override
  public void start(TriggerHost<Config> host) throws Exception {
    Config c = host.config();
    AdapterService service = host.service(c.adapter(), AdapterService.class);
    String bad = service.problem();
    if (bad != null) throw new NodeError("The Bluetooth adapter service '" + c.adapter() + "': " + bad);
    List<Problem> problems = validate(c, null);
    if (!problems.isEmpty()) throw new NodeError(problems.get(0).message());
    Presence.Rules rules = c.rules();
    JsonNode known = host.context(Context.Level.NODE).get(CONTEXT_KEY);
    Instant now = host.now();
    synchronized (lock) {
      watched.clear();
      for (Tracked t : c.devices()) {
        RpaResolver resolver = null;
        if (t.irk() != null && !t.irk().isBlank()) {
          String key = host.secret(t.irk());
          if (key == null)
            throw new NodeError("Devices, " + t.name() + ": there is no secret named '" + t.irk() + "'.");
          try {
            resolver = new RpaResolver(key, c.order());
          } catch (IllegalArgumentException e) {
            throw new NodeError("Devices, " + t.name() + ": " + e.getMessage());
          }
        }
        Presence.State was = Presence.State.UNKNOWN;
        if (known != null && known.get(t.name()) != null) {
          String s = known.get(t.name()).asString("");
          if (s.equals("present")) was = Presence.State.PRESENT;
          if (s.equals("away")) was = Presence.State.AWAY;
        }
        String address = t.address() == null || t.address().isBlank() ? null : Address.canonical(t.address());
        watched.add(new Watched(t, address, resolver, new Presence(rules, was, now)));
      }
    }
    stopped = false;
    unsent = new Unsent(change -> host.emit("out", host.newMessage(change)), host::alarm, () -> endOtherAlarm(host));
    listening = new Listening(host, service, a -> sighting(host, a));
    listening.start();
    // the passing of time on the server's clock: every 5 seconds, so away is said within 5 s of due
    ticker = host.schedule().every(Duration.ofSeconds(5), run -> tick(host, host.now()));
    host.log().info("BLE Presence: tracking " + c.devices().size() + " device(s) on " + service.adapterName() + ".");
  }

  void sighting(TriggerHost<Config> host, Advert a) {
    List<Object[]> out = new ArrayList<>();
    synchronized (lock) {
      for (Watched w : watched) {
        if (!w.matches(a, resolved)) continue;
        w.lastAddress = a.address();
        if (w.lastOrder != null) {
          host.log().info("BLE Presence: " + w.spec.name() + "'s key matched in " + w.lastOrder.name().toLowerCase(Locale.ROOT) + " byte order.");
          w.lastOrder = null;
        }
        Presence.Change ch = w.presence.seen(a.rssi(), host.now());
        if (ch != null) out.add(new Object[] {w, ch});
      }
    }
    for (Object[] o : out) report(host, (Watched) o[0], (Presence.Change) o[1]);
  }

  void tick(TriggerHost<Config> host, Instant now) {
    if (unsent != null) unsent.resend();
    List<Object[]> out = new ArrayList<>();
    synchronized (lock) {
      for (Watched w : watched) {
        Presence.Change ch = w.presence.tick(now);
        if (ch != null) out.add(new Object[] {w, ch});
      }
    }
    for (Object[] o : out) report(host, (Watched) o[0], (Presence.Change) o[1]);
  }

  private void report(TriggerHost<Config> host, Watched w, Presence.Change ch) {
    host.context(Context.Level.NODE)
        .update(
            CONTEXT_KEY,
            old -> {
              ObjectNode n = old != null && old.isObject() ? ((ObjectNode) old).deepCopy() : host.json().objectNode();
              n.put(w.spec.name(), ch.state().word());
              return n;
            });
    ObjectNode p = host.json().objectNode();
    p.put("device", w.spec.name());
    p.put("state", ch.state().word());
    p.put("previous", ch.previous().word());
    p.put("at", ch.at().toString());
    if (ch.lastSeen() != null) p.put("lastSeen", ch.lastSeen().toString());
    else p.putNull("lastSeen");
    if (ch.rssi() != null) p.put("rssi", ch.rssi());
    if (w.lastAddress != null) p.put("address", w.lastAddress);
    unsent.send(w.spec.name(), p);
  }

  private void endOtherAlarm(TriggerHost<Config> host) {
    Listening l = listening;
    if (l != null) l.endOtherAlarm();
    else host.clearAlarm();
  }

  @Override
  public void stop(TriggerHost<Config> host) {
    stopped = true;
    if (ticker != null) ticker.close();
    ticker = null;
    if (listening != null) listening.close();
    listening = null;
  }

  @Override
  public List<ConnectionNeed> connections(Config config, ServiceView services) {
    AdapterService s = config.adapter() == null ? null : services.service(config.adapter(), AdapterService.class);
    return s == null ? List.of() : List.of(Listening.need(s));
  }

  @Override
  public List<Problem> validate(Config c, DraftView draft) {
    List<Problem> p = new ArrayList<>();
    if (c.adapter() == null || c.adapter().isBlank())
      p.add(Problem.error("adapter", "Choose the Bluetooth adapter service to listen with."));
    if (c.devices() == null || c.devices().isEmpty()) {
      p.add(Problem.error("devices", "Add at least one device to track."));
    } else {
      Set<String> names = new HashSet<>();
      for (Tracked t : c.devices()) {
        String n = t.name() == null ? "" : t.name().strip();
        if (n.isEmpty()) {
          p.add(Problem.error("devices", "Every device needs a name."));
          continue;
        }
        if (!names.add(n)) p.add(Problem.error("devices", "Two devices are named '" + n + "'; names must differ."));
        boolean hasAddress = t.address() != null && !t.address().isBlank();
        boolean hasIrk = t.irk() != null && !t.irk().isBlank();
        boolean hasBeacon = t.beaconUuid() != null && !t.beaconUuid().isBlank();
        if (!hasAddress && !hasIrk && !hasBeacon)
          p.add(Problem.error("devices", n + ": give an address, an identity resolving key or an iBeacon UUID."));
        if (hasAddress && !Address.valid(t.address()))
          p.add(Problem.error("devices", n + ": '" + t.address().strip() + "' is not a Bluetooth address such as AA:BB:CC:DD:EE:FF."));
        if (hasBeacon && !t.beaconUuid().strip().matches("(?i)[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}"))
          p.add(Problem.error("devices", n + ": '" + t.beaconUuid().strip() + "' is not a UUID such as fda50693-a4e2-4fb1-afcf-c6eb07647825."));
        for (Integer v : new Integer[] {t.beaconMajor(), t.beaconMinor()})
          if (v != null && (v < 0 || v > 65535)) p.add(Problem.error("devices", n + ": iBeacon major and minor are 0 to 65535."));
      }
    }
    try {
      c.rules();
    } catch (IllegalArgumentException e) {
      p.add(Problem.error("leaveRssi", e.getMessage()));
    }
    if (c.awayMinutes() != null && (c.awayMinutes() < 1 || c.awayMinutes() > 240))
      p.add(Problem.error("awayMinutes", "Away after is 1 to 240 minutes."));
    return p;
  }
}
