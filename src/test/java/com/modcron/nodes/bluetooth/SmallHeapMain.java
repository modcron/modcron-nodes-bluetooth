// SPDX-License-Identifier: Apache-2.0
package com.modcron.nodes.bluetooth;

import com.modcron.kit.testing.SmallServer;
import java.time.Duration;
import java.util.Map;

/**
 * Run by {@link SmallHeapTest} in a JVM of its own at -Xmx128m: two BLE In nodes on one adapter
 * (one at the defaults, one passing every advert up to 1000 a second) feeding BLE Decode, while the
 * test floods the stand-in bluetoothd with adverts from thousands of devices. Exits 0 when readings
 * keep arriving and the heap holds; out of memory exits 3.
 *
 * <p>Arguments: the stand-in's D-Bus address.
 */
public final class SmallHeapMain {
  public static void main(String[] args) throws Exception {
    try (SmallServer server = SmallServer.start(BleIn.class, BleDecode.class, AdapterService.class)) {
      server.service("radio", new AdapterService("hci0", args[0], true, 5));
      server.node("a", "ble-in", Map.of("adapter", "radio"));
      server.node("b", "ble-in", Map.of("adapter", "radio", "perDeviceSeconds", 0, "maxPerSecond", 1000));
      server.node("d", "ble-decode", Map.of("passRepeats", true));
      server.wire("a", "out", "d");
      server.wire("b", "out", "d");
      server.toSink("d", "out");
      server.deploy();
      if (!server.awaitArrived(2000, Duration.ofSeconds(90))) {
        System.out.println("only " + server.arrived().size() + " readings arrived");
        System.exit(1);
      }
      int before = server.arrived().size();
      Thread.sleep(10_000); // ten more seconds of flood
      Runtime r = Runtime.getRuntime();
      System.gc();
      System.out.println(
          "readings " + server.arrived().size() + " (+" + (server.arrived().size() - before) + " in 10 s), heap used "
              + (r.totalMemory() - r.freeMemory()) / (1024 * 1024) + " MiB");
      System.exit(server.arrived().size() > before ? 0 : 1);
    }
  }
}
