// SPDX-License-Identifier: Apache-2.0
package com.modcron.nodes.bluetooth.presence;

import static org.assertj.core.api.Assertions.assertThat;

import com.modcron.node.Overloaded;
import java.util.ArrayList;
import java.util.List;
import tools.jackson.databind.node.JsonNodeFactory;
import tools.jackson.databind.node.ObjectNode;
import org.junit.jupiter.api.Test;

/** Presence changes a backed-up flow refuses (Overloaded) are kept and sent when there is room. */
class UnsentTest {
  final List<String> sent = new ArrayList<>();
  final List<String> alarms = new ArrayList<>();
  int clears;
  boolean full;

  final Unsent unsent =
      new Unsent(
          change -> {
            if (full) throw new Overloaded("The inbox of 'Notify' is closed: the server is full");
            sent.add(change.get("device").asString() + " " + change.get("state").asString());
          },
          alarms::add,
          () -> clears++);

  static ObjectNode change(String device, String state) {
    ObjectNode o = JsonNodeFactory.instance.objectNode();
    o.put("device", device);
    o.put("state", state);
    return o;
  }

  @Test
  void aRefusedChangeRaisesTheAlarmAndGoesAtTheNextTickWithRoom() {
    full = true;
    unsent.send("Keys", change("Keys", "present"));
    assertThat(sent).isEmpty();
    assertThat(alarms).containsExactly(
        "BLE Presence: Keys is present, but the flow refused the message (The inbox of 'Notify' is closed: the"
            + " server is full). It is sent again every few seconds until it goes.");
    unsent.resend();
    assertThat(sent).isEmpty();
    assertThat(unsent.size()).isEqualTo(1);
    full = false;
    unsent.resend();
    assertThat(sent).containsExactly("Keys present");
    assertThat(clears).isEqualTo(1);
    unsent.resend();
    assertThat(sent).as("sent once").hasSize(1);
  }

  @Test
  void aNewerChangeOfTheSameDeviceReplacesTheKeptOne() {
    full = true;
    unsent.send("Keys", change("Keys", "present"));
    unsent.send("Phone", change("Phone", "present"));
    unsent.send("Keys", change("Keys", "away"));
    assertThat(unsent.devices()).containsExactly("Phone", "Keys");
    full = false;
    unsent.resend();
    assertThat(sent).containsExactly("Phone present", "Keys away");
  }

  @Test
  void aChangeSentDirectlyAfterRoomReturnsClearsTheAlarm() {
    full = true;
    unsent.send("Keys", change("Keys", "present"));
    full = false;
    unsent.send("Keys", change("Keys", "away"));
    assertThat(sent).containsExactly("Keys away");
    assertThat(unsent.size()).isZero();
    assertThat(clears).isEqualTo(1);
  }
}
