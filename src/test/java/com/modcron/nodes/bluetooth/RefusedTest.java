// SPDX-License-Identifier: Apache-2.0
package com.modcron.nodes.bluetooth;

import static org.assertj.core.api.Assertions.assertThat;

import com.modcron.node.Logger;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicLong;
import org.junit.jupiter.api.Test;

/** Adverts a backed-up flow refuses (Overloaded): said at once, then once a minute with the count. */
class RefusedTest {
  final List<String> warnings = new ArrayList<>();
  final Logger log =
      new Logger() {
        public void debug(String m) {}

        public void info(String m) {}

        public void warn(String m) {
          warnings.add(m);
        }

        public void error(String m, Throwable t) {}
      };
  final List<String> alarms = new ArrayList<>();
  int clears;
  final AtomicLong nanos = new AtomicLong(1_000_000_000_000L);

  @Test
  void theFirstIsSaidAtOnceTheRestOnceAMinuteWithTheCount() {
    Refused r = new Refused(log, alarms::add, () -> clears++, nanos::get);
    String why = "The inbox of 'Decode' is closed: the server holds as many message bytes as its memory allows";
    r.one(why);
    assertThat(warnings).containsExactly(
        "BLE In: 1 advert was not sent: the flow refused it (" + why + "). Adverts are dropped, never queued,"
            + " while the flow is backed up or the node is disabled; narrow the filters or speed up the flow.");
    for (int i = 0; i < 500; i++) r.one(why);
    assertThat(warnings).hasSize(1);
    nanos.addAndGet(Refused.EVERY_NANOS);
    r.one(why);
    assertThat(warnings).hasSize(2);
    assertThat(warnings.get(1)).startsWith("BLE In: 501 adverts were not sent: the flow refused them (");
  }

  @Test
  void theAlarmIsRaisedWhileRefusalsLastAndAFirstAdvertTakenEndsIt() {
    Refused r = new Refused(log, alarms::add, () -> clears++, nanos::get);
    r.sent();
    assertThat(clears).as("no alarm to end").isZero();
    r.one("the flow is full");
    r.one("the flow is full");
    assertThat(alarms).containsExactly(
        "BLE In: the flow is refusing adverts (the flow is full); they are dropped, never queued, until it takes messages again.");
    r.sent();
    assertThat(clears).isEqualTo(1);
    assertThat(warnings.get(warnings.size() - 1)).startsWith("BLE In: 1 advert was not sent");
    r.sent();
    assertThat(clears).isEqualTo(1);
  }

  @Test
  void aStopSaysWhatIsLeftAtOnce() {
    Refused r = new Refused(log, alarms::add, () -> clears++, nanos::get);
    r.one("x");
    r.one("x");
    r.one("x");
    r.report(true);
    assertThat(warnings).hasSize(2);
    assertThat(warnings.get(1)).startsWith("BLE In: 2 adverts were not sent");
    r.report(true);
    assertThat(warnings).as("nothing left to say").hasSize(2);
  }
}
