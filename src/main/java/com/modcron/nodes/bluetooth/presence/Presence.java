// SPDX-License-Identifier: Apache-2.0
package com.modcron.nodes.bluetooth.presence;

import java.time.Duration;
import java.time.Instant;

/**
 * Whether one tracked device is present or away, from its sightings: RSSI smoothed (an exponential
 * moving average), two thresholds, and a timeout.
 *
 * <ul>
 *   <li><b>Arrives</b> when the smoothed RSSI reaches the arrive threshold.
 *   <li>While present, a sighting at or above the <b>leave threshold</b> (lower than the arrive
 *       one) counts as seen; weaker sightings don't, so a device at the edge of range neither
 *       flickers nor keeps itself present.
 *   <li><b>Away</b> once it hasn't been seen (as counted above) for the away time: never for a weak
 *       signal alone, since phones advertise less often when idle.
 * </ul>
 *
 * Only changes are reported. Not thread-safe: one node's thread calls it.
 */
public final class Presence {

  /** What a tracked device is. UNKNOWN until the first decision. */
  public enum State {
    UNKNOWN,
    PRESENT,
    AWAY;

    public String word() {
      return name().toLowerCase(java.util.Locale.ROOT);
    }
  }

  /**
   * The rules.
   *
   * @param arriveRssi smoothed RSSI (dBm) at which an away device becomes present
   * @param leaveRssi RSSI (dBm) below which a sighting of a present device doesn't count
   * @param awayAfter how long a present device may go unseen before it is away
   * @param smoothing the weight of a new sighting in the average, 0 &lt; s ≤ 1 (1: no smoothing)
   */
  public record Rules(int arriveRssi, int leaveRssi, Duration awayAfter, double smoothing) {
    public Rules {
      if (leaveRssi > arriveRssi)
        throw new IllegalArgumentException(
            "The leave threshold ("
                + leaveRssi
                + " dBm) must be at or below the arrive threshold ("
                + arriveRssi
                + " dBm).");
      if (awayAfter == null || awayAfter.isNegative() || awayAfter.isZero())
        throw new IllegalArgumentException("The away time must be more than zero.");
      if (!(smoothing > 0 && smoothing <= 1))
        throw new IllegalArgumentException("The smoothing must be above 0 and at most 1.");
    }
  }

  /** A change: from {@code previous} to {@code state} at {@code at}. */
  public record Change(State previous, State state, Instant at, Instant lastSeen, Double rssi) {}

  private final Rules rules;
  private State state;
  private Double smoothed;
  private Instant lastSeen;
  private Instant lastCounted;
  private final Instant since;

  /**
   * @param known the state remembered from before a restart (UNKNOWN if none): a decision equal to
   *     it is not reported again
   * @param now when tracking starts: a device not seen within the away time from now is away
   */
  public Presence(Rules rules, State known, Instant now) {
    this.rules = rules;
    this.state = known == null ? State.UNKNOWN : known;
    this.since = now;
  }

  public State state() {
    return state;
  }

  public Double smoothedRssi() {
    return smoothed;
  }

  public Instant lastSeen() {
    return lastSeen;
  }

  /**
   * A sighting.
   *
   * @param rssi the RSSI in dBm, or null when the update carried none (counts as seen only for a
   *     present device whose average is at or above the leave threshold)
   * @return the change it caused, or null
   */
  public Change seen(Integer rssi, Instant at) {
    if (lastSeen != null && Duration.between(lastSeen, at).compareTo(rules.awayAfter()) > 0)
      smoothed = null; // a fresh start after a long gap: old readings say nothing now
    lastSeen = at;
    if (rssi != null)
      smoothed = smoothed == null ? rssi : rules.smoothing() * rssi + (1 - rules.smoothing()) * smoothed;
    if (smoothed == null) return null;
    if (state == State.PRESENT) {
      if (smoothed >= rules.leaveRssi()) lastCounted = at;
      return null;
    }
    if (smoothed >= rules.arriveRssi()) {
      lastCounted = at;
      return change(State.PRESENT, at);
    }
    return null;
  }

  /**
   * The passing of time.
   *
   * @return the change to away, or null
   */
  public Change tick(Instant now) {
    if (state == State.PRESENT) {
      Instant ref = lastCounted != null ? lastCounted : since;
      if (Duration.between(ref, now).compareTo(rules.awayAfter()) >= 0) return change(State.AWAY, now);
      return null;
    }
    if (state == State.UNKNOWN && Duration.between(since, now).compareTo(rules.awayAfter()) >= 0)
      return change(State.AWAY, now);
    return null;
  }

  private Change change(State to, Instant at) {
    State from = state;
    state = to;
    return new Change(from, to, at, lastSeen, smoothed == null ? null : Math.round(smoothed * 10) / 10.0);
  }
}
