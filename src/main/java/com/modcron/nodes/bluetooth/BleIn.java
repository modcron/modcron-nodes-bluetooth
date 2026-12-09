// SPDX-License-Identifier: Apache-2.0
package com.modcron.nodes.bluetooth;

import com.modcron.node.ConnectionNeed;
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
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;

@NodeType(
    id = "ble-in",
    name = "BLE In",
    category = "bluetooth",
    icon = "bluetooth",
    takesOutsideInput = true,
    description =
        "One message per Bluetooth Low Energy advert seen by the host's adapter: the device's"
            + " address, name, RSSI, manufacturer data (by company id) and service data (by"
            + " service UUID), as hex. Filter by address, company id, service UUID and signal"
            + " strength. A device sends many adverts a second, so by default a device gives at"
            + " most one message every 10 seconds unless its data changes, and the node passes at"
            + " most 20 messages a second in all. Send the messages to BLE Decode for sensor"
            + " readings.")
public class BleIn implements TriggerNode<BleIn.Config> {

  public record Config(
      @Field(
              label = "Adapter",
              kind = FieldKind.SERVICE,
              serviceType = "bluetooth-adapter",
              required = true,
              help = "The host's Bluetooth adapter to listen with.")
          String adapter,
      @Field(
              label = "Addresses",
              kind = FieldKind.LIST,
              help =
                  "Only these devices, one address per line, such as AA:BB:CC:DD:EE:FF. Empty:"
                      + " every device. Phones change their address every 15 minutes or so:"
                      + " for them use BLE Presence.")
          List<String> addresses,
      @Field(
              label = "Company id",
              help =
                  "Only adverts with manufacturer data of this company: 0x004c (Apple), 0x02e1"
                      + " (Victron), 0x0499 (Ruuvi). Write it with 0x for hex, or as a decimal"
                      + " number. Empty: any.")
          String companyId,
      @Field(
              label = "Service UUID",
              help =
                  "Only adverts with service data or an advertised service of this UUID, such as"
                      + " fcd2 (BTHome) or a full 128-bit UUID. Empty: any.")
          String serviceUuid,
      @Field(
              label = "Weakest RSSI (dBm)",
              kind = FieldKind.NUMBER,
              help =
                  "Only adverts at least this strong, such as -80 (nearer 0 is stronger). Empty:"
                      + " any strength.")
          Integer minRssi,
      @Field(
              label = "Per device (seconds)",
              kind = FieldKind.NUMBER,
              defaultValue = "10",
              help =
                  "At most one message per device in this many seconds, unless its data (name,"
                      + " manufacturer or service data) changed. 0: every advert, which on a busy"
                      + " street is a flood.")
          Integer perDeviceSeconds,
      @Field(
              label = "At most per second",
              kind = FieldKind.NUMBER,
              defaultValue = "20",
              help =
                  "At most this many messages a second from this node in all; the rest are"
                      + " dropped and counted in the node log. 1 to 1000.")
          Integer maxPerSecond) {

    int perDeviceSecondsOrDefault() {
      return perDeviceSeconds == null ? 10 : perDeviceSeconds;
    }

    int maxPerSecondOrDefault() {
      return maxPerSecond == null ? 20 : maxPerSecond;
    }
  }

  private Listening listening;
  private volatile Refused refused;

  @Override
  public void start(TriggerHost<Config> host) throws Exception {
    Config c = host.config();
    AdapterService service = host.service(c.adapter(), AdapterService.class);
    String bad = service.problem();
    if (bad != null) throw new NodeError("The Bluetooth adapter service '" + c.adapter() + "': " + bad);
    AdvertFilter filter;
    try {
      filter = AdvertFilter.of(c.addresses(), c.companyId(), c.serviceUuid(), c.minRssi());
    } catch (IllegalArgumentException e) {
      throw new NodeError(e.getMessage());
    }
    RateLimit limit =
        new RateLimit(Duration.ofSeconds(Math.max(0, c.perDeviceSecondsOrDefault())), Math.max(1, c.maxPerSecondOrDefault()));
    host.log().info("BLE In: listening on " + service.adapterName() + " for " + filter.words() + ".");
    Refused refusedHere = new Refused(host.log(), host::alarm, () -> endOtherAlarm(host), System::nanoTime);
    refused = refusedHere;
    listening =
        new Listening(
            host,
            service,
            advert -> {
              if (!filter.matches(advert) || !limit.pass(advert)) return;
              try {
                host.emit("out", host.newMessage(advert.toJson(host.json())));
                refusedHere.sent();
              } catch (TriggerDisabled e) {
                // disabled, or the flow is backed up: dropped, never queued; said below
                refusedHere.one(e.getMessage());
              }
              refusedHere.report(false);
            });
    listening.start();
  }

  private void endOtherAlarm(TriggerHost<Config> host) {
    Listening l = listening;
    if (l != null) l.endOtherAlarm();
    else host.clearAlarm();
  }

  @Override
  public void stop(TriggerHost<Config> host) {
    if (listening != null) listening.close();
    listening = null;
    if (refused != null) refused.report(true);
  }

  @Override
  public List<ConnectionNeed> connections(Config config, ServiceView services) {
    AdapterService s = config.adapter() == null ? null : services.service(config.adapter(), AdapterService.class);
    return s == null ? List.of() : List.of(Listening.need(s));
  }

  @Override
  public List<Problem> validate(Config config, DraftView draft) {
    List<Problem> p = new ArrayList<>();
    if (config.adapter() == null || config.adapter().isBlank())
      p.add(Problem.error("adapter", "Choose the Bluetooth adapter service to listen with."));
    try {
      AdvertFilter.of(config.addresses(), config.companyId(), config.serviceUuid(), config.minRssi());
    } catch (IllegalArgumentException e) {
      String field = e.getMessage().startsWith("Addresses") ? "addresses"
          : e.getMessage().startsWith("Company") ? "companyId"
          : e.getMessage().startsWith("Service") ? "serviceUuid" : "minRssi";
      p.add(Problem.error(field, e.getMessage()));
    }
    if (config.perDeviceSeconds() != null && (config.perDeviceSeconds() < 0 || config.perDeviceSeconds() > 86_400))
      p.add(Problem.error("perDeviceSeconds", "Per device is 0 to 86400 seconds."));
    if (config.maxPerSecond() != null && (config.maxPerSecond() < 1 || config.maxPerSecond() > 1000))
      p.add(Problem.error("maxPerSecond", "At most per second is 1 to 1000."));
    return p;
  }
}
