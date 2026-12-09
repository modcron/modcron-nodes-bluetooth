// SPDX-License-Identifier: Apache-2.0
package com.modcron.nodes.bluetooth.presence;

import com.modcron.node.TriggerDisabled;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Consumer;
import tools.jackson.databind.node.ObjectNode;

/**
 * Presence changes on their way to the flow. One the flow refuses (backed up, or the node
 * disabled) is kept and sent again at every tick until it goes, with an alarm meanwhile, so the
 * flow always learns the current state; a newer change of the same device replaces a kept one.
 */
public final class Unsent {
  /** Emits a change; throws TriggerDisabled (or Overloaded) when the flow refuses it. */
  public interface Emitter {
    void emit(ObjectNode change);
  }

  private final Emitter emitter;
  private final Consumer<String> alarm;
  private final Runnable clearAlarm;
  private final Map<String, ObjectNode> kept = new LinkedHashMap<>();

  public Unsent(Emitter emitter, Consumer<String> alarm, Runnable clearAlarm) {
    this.emitter = emitter;
    this.alarm = alarm;
    this.clearAlarm = clearAlarm;
  }

  public synchronized int size() {
    return kept.size();
  }

  /** Sends a device's change now, or keeps it. */
  public synchronized void send(String device, ObjectNode change) {
    boolean hadKept = !kept.isEmpty();
    kept.remove(device);
    try {
      emitter.emit(change);
      if (hadKept && kept.isEmpty()) clearAlarm.run();
    } catch (TriggerDisabled e) {
      kept.put(device, change);
      alarm.accept(
          "BLE Presence: "
              + device
              + " is "
              + change.get("state").asString()
              + ", but the flow refused the message ("
              + e.getMessage()
              + "). It is sent again every few seconds until it goes.");
    }
  }

  /** Sends the kept changes again, in order, until one is refused. */
  public synchronized void resend() {
    if (kept.isEmpty()) return;
    for (Map.Entry<String, ObjectNode> e : new ArrayList<>(kept.entrySet())) {
      try {
        emitter.emit(e.getValue());
        kept.remove(e.getKey());
      } catch (TriggerDisabled x) {
        return;
      }
    }
    clearAlarm.run();
  }

  /** For tests: the kept changes' devices. */
  synchronized List<String> devices() {
    return new ArrayList<>(kept.keySet());
  }
}
