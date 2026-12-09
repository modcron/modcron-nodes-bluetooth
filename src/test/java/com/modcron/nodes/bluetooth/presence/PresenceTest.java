// SPDX-License-Identifier: Apache-2.0
package com.modcron.nodes.bluetooth.presence;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.modcron.nodes.bluetooth.presence.Presence.Change;
import com.modcron.nodes.bluetooth.presence.Presence.Rules;
import com.modcron.nodes.bluetooth.presence.Presence.State;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;

/** The presence state machine on synthetic RSSI and time sequences, at the edges of its rules. */
class PresenceTest {
  static final Instant T0 = Instant.parse("2026-12-09T10:00:00Z");
  static final Rules NO_SMOOTHING = new Rules(-75, -85, Duration.ofMinutes(3), 1.0);

  static Instant at(int seconds) {
    return T0.plusSeconds(seconds);
  }

  /** Runs sightings ("s:rssi") and ticks ("t") at the given seconds; returns the changes. */
  static List<Change> run(Presence p, Object... steps) {
    List<Change> out = new ArrayList<>();
    for (int i = 0; i < steps.length; i += 2) {
      int s = (Integer) steps[i];
      Object what = steps[i + 1];
      Change c = what == null ? p.tick(at(s)) : p.seen((Integer) what, at(s));
      if (c != null) out.add(c);
    }
    return out;
  }

  @Test
  void arrivesAtTheArriveThresholdExactly() {
    Presence p = new Presence(NO_SMOOTHING, State.UNKNOWN, T0);
    assertThat(run(p, 1, -76)).isEmpty();
    List<Change> c = run(p, 2, -75);
    assertThat(c).singleElement().satisfies(ch -> {
      assertThat(ch.previous()).isEqualTo(State.UNKNOWN);
      assertThat(ch.state()).isEqualTo(State.PRESENT);
      assertThat(ch.at()).isEqualTo(at(2));
      assertThat(ch.rssi()).isEqualTo(-75.0);
    });
  }

  @Test
  void awayExactlyAtTheAwayTimeAfterTheLastCountedSighting() {
    Presence p = new Presence(NO_SMOOTHING, State.UNKNOWN, T0);
    run(p, 0, -60);
    assertThat(run(p, 179, null)).isEmpty();
    List<Change> c = run(p, 180, null);
    assertThat(c).singleElement().satisfies(ch -> {
      assertThat(ch.previous()).isEqualTo(State.PRESENT);
      assertThat(ch.state()).isEqualTo(State.AWAY);
      assertThat(ch.lastSeen()).isEqualTo(at(0));
    });
    assertThat(run(p, 400, null)).as("reported once").isEmpty();
  }

  @Test
  void betweenTheThresholdsAPresentDeviceStaysPresentAndAnAwayOneStaysAway() {
    Presence present = new Presence(NO_SMOOTHING, State.UNKNOWN, T0);
    run(present, 0, -60);
    // -80 is between leave (-85) and arrive (-75): counts as seen while present
    assertThat(run(present, 120, -80, 240, -80, 360, -80, 361, null)).isEmpty();
    assertThat(present.state()).isEqualTo(State.PRESENT);

    Presence away = new Presence(NO_SMOOTHING, State.AWAY, T0);
    assertThat(run(away, 10, -80, 20, -80, 30, -80, 400, null)).isEmpty();
    assertThat(away.state()).isEqualTo(State.AWAY);
  }

  @Test
  void weakSightingsBelowTheLeaveThresholdDoNotKeepAPresentDevicePresent() {
    Presence p = new Presence(NO_SMOOTHING, State.UNKNOWN, T0);
    run(p, 0, -60);
    // still seen, but at -86: below leave, so not counted
    List<Change> c = run(p, 60, -86, 120, -86, 179, -86, 180, null);
    assertThat(c).singleElement().extracting(Change::state).isEqualTo(State.AWAY);
    assertThat(c.get(0).lastSeen()).as("the last sighting, even a weak one").isEqualTo(at(179));
  }

  @Test
  void aSightingAtTheLeaveThresholdExactlyStillCounts() {
    Presence p = new Presence(NO_SMOOTHING, State.UNKNOWN, T0);
    run(p, 0, -60, 100, -85);
    assertThat(run(p, 279, null)).isEmpty();
    assertThat(run(p, 280, null)).hasSize(1);
  }

  @Test
  void weakSignalAloneNeverMakesItAwayBeforeTheTimeout() {
    Presence p = new Presence(NO_SMOOTHING, State.UNKNOWN, T0);
    run(p, 0, -60);
    assertThat(run(p, 1, -99, 2, -99, 3, -99, 179, null)).isEmpty();
  }

  @Test
  void smoothingRidesOutOneStrongSpike() {
    Presence p = new Presence(new Rules(-75, -85, Duration.ofMinutes(3), 0.3), State.AWAY, T0);
    // far away at -90, one spike to -60: average 0.3*-60 + 0.7*-90 = -81, below -75
    assertThat(run(p, 0, -90, 1, -60, 2, -90)).isEmpty();
    // walking closer: -65 a few times lifts the average over -75
    List<Change> c = run(p, 3, -65, 4, -65, 5, -65, 6, -65);
    assertThat(c).singleElement().extracting(Change::state).isEqualTo(State.PRESENT);
  }

  @Test
  void afterALongGapTheAverageStartsAfresh() {
    Presence p = new Presence(new Rules(-75, -85, Duration.ofMinutes(3), 0.3), State.UNKNOWN, T0);
    run(p, 0, -95, 1, -95); // average deep below
    run(p, 200, null); // away
    // seen again after more than the away time: the old -95s are forgotten
    List<Change> c = run(p, 400, -70);
    assertThat(c).singleElement().extracting(Change::state).isEqualTo(State.PRESENT);
  }

  @Test
  void neverSeenSinceStartIsAwayAfterTheAwayTime() {
    Presence p = new Presence(NO_SMOOTHING, State.UNKNOWN, T0);
    assertThat(run(p, 179, null)).isEmpty();
    assertThat(run(p, 180, null)).singleElement().satisfies(ch -> {
      assertThat(ch.previous()).isEqualTo(State.UNKNOWN);
      assertThat(ch.state()).isEqualTo(State.AWAY);
      assertThat(ch.lastSeen()).isNull();
    });
  }

  @Test
  void aStateRememberedFromBeforeARestartIsNotReportedAgain() {
    Presence wasAway = new Presence(NO_SMOOTHING, State.AWAY, T0);
    assertThat(run(wasAway, 500, null)).isEmpty();
    Presence wasPresent = new Presence(NO_SMOOTHING, State.PRESENT, T0);
    assertThat(run(wasPresent, 10, -60, 100, null)).isEmpty();
  }

  @Test
  void aRememberedPresentDeviceNotSeenAfterTheRestartGoesAway() {
    Presence p = new Presence(NO_SMOOTHING, State.PRESENT, T0);
    assertThat(run(p, 180, null)).singleElement().extracting(Change::previous).isEqualTo(State.PRESENT);
  }

  @Test
  void anUpdateWithoutRssiCountsOnlyWhenTheAverageIsGoodEnough() {
    Presence p = new Presence(NO_SMOOTHING, State.UNKNOWN, T0);
    assertThat(p.seen(null, at(0))).as("nothing known yet").isNull();
    assertThat(p.state()).isEqualTo(State.UNKNOWN);
    run(p, 1, -60);
    run(p, 170, null); // a tick: still present
    // a data-only update at 170 s counts, as the average (-60) is above leave
    assertThat(p.seen(null, at(170))).isNull();
    assertThat(run(p, 300, null)).isEmpty();
    assertThat(run(p, 350, null)).hasSize(1);
  }

  @Test
  void flappingAroundTheArriveThresholdGivesOneArrival() {
    Presence p = new Presence(NO_SMOOTHING, State.AWAY, T0);
    List<Change> c = run(p, 0, -74, 1, -76, 2, -74, 3, -80, 4, -74, 5, -84);
    assertThat(c).hasSize(1);
  }

  @Test
  void rulesThatContradictThemselvesAreRefusedInWords() {
    assertThatThrownBy(() -> new Rules(-85, -75, Duration.ofMinutes(3), 0.3))
        .hasMessage("The leave threshold (-75 dBm) must be at or below the arrive threshold (-85 dBm).");
    assertThatThrownBy(() -> new Rules(-75, -85, Duration.ZERO, 0.3)).hasMessage("The away time must be more than zero.");
    assertThatThrownBy(() -> new Rules(-75, -85, Duration.ofMinutes(1), 0)).hasMessage("The smoothing must be above 0 and at most 1.");
  }
}
