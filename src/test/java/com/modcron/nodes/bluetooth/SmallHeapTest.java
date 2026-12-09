// SPDX-License-Identifier: Apache-2.0
package com.modcron.nodes.bluetooth;

import static org.assertj.core.api.Assertions.assertThat;

import com.modcron.kit.testing.SmallHeap;
import com.modcron.nodes.bluetooth.bluez.StandInBluez;
import java.util.Map;
import java.util.concurrent.atomic.AtomicBoolean;
import org.junit.jupiter.api.Test;

/** A busy street at the smallest heap: results, never an out-of-memory. */
class SmallHeapTest {
  @Test
  void aFloodOfAdvertsFromThousandsOfDevicesFitsIn128MegabytesWithTwoNodes() throws Exception {
    try (StandInBluez host = new StandInBluez()) {
      host.startBluez();
      AtomicBoolean flooding = new AtomicBoolean(true);
      Thread flood =
          Thread.ofPlatform()
              .start(
                  () -> {
                    int n = 0;
                    while (flooding.get()) {
                      int device = n % 5000;
                      String address = String.format("A4:C1:38:%02X:%02X:%02X", device >> 16, (device >> 8) & 0xFF, device & 0xFF);
                      byte[] data = Hex.parse("40" + "00" + String.format("%02x", n & 0xFF) + "02c409" + "03bf13");
                      try {
                        host.deviceChanged(address, -40 - (n % 50), null, Map.of("0000fcd2-0000-1000-8000-00805f9b34fb", data));
                      } catch (Exception e) {
                        // the bus is gone at the end
                      }
                      n++;
                      if (n % 200 == 0) {
                        try {
                          Thread.sleep(10); // about 20 000 adverts a second
                        } catch (InterruptedException e) {
                          return;
                        }
                      }
                    }
                  });
      try {
        SmallHeap.Result r = SmallHeap.run(SmallHeapMain.class, host.address);
        assertThat(r.outOfMemory()).as(r.output()).isFalse();
        assertThat(r.exitCode()).as(r.output()).isZero();
        System.out.println(r.output().lines().filter(l -> l.startsWith("readings")).findFirst().orElse(""));
      } finally {
        flooding.set(false);
        flood.join(5000);
      }
    }
  }
}
