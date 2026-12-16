// SPDX-License-Identifier: Apache-2.0
package com.modcron.nodes.bluetooth;

import com.modcron.engine.configuration.Connection;
import com.modcron.engine.configuration.Flow;
import com.modcron.engine.configuration.Node;
import com.modcron.node.Message;
import com.modcron.node.NoConfig;
import com.modcron.node.NodeHost;
import com.modcron.node.NodeType;
import com.modcron.node.Outputs;
import com.modcron.node.ProcessNode;
import com.modcron.node.TriggerDisabled;
import com.modcron.node.TriggerHost;
import com.modcron.node.TriggerNode;
import com.modcron.testing.NodeHarness;
import java.time.Duration;
import java.util.List;
import java.util.concurrent.atomic.AtomicReference;
import tools.jackson.databind.json.JsonMapper;

/**
 * Fills the inboxes' byte budget of a harness's engine (built with {@code inboxBytes(1 << 20)}
 * and {@link #TYPES}) from a flow of its own: a trigger sends big messages to a node that holds
 * them, so every other delivery is refused (Overloaded) until {@link #release}.
 */
final class FullBudget {
  static final JsonMapper JSON = JsonMapper.builder().build();
  static final Class<?>[] TYPES = {Filler.class};

  @NodeType(id = "full-budget-filler", name = "Filler", category = "triggers")
  public static class Filler implements TriggerNode<NoConfig> {
    static final AtomicReference<TriggerHost<NoConfig>> HOST = new AtomicReference<>();

    @Override
    public void start(TriggerHost<NoConfig> host) {
      HOST.set(host);
    }

    @Override
    public void stop(TriggerHost<NoConfig> host) {
      HOST.compareAndSet(host, null);
    }
  }

  /**
   * Puts the filler into the harness's flow, wired to the node's output collector, pauses that
   * collector and fills its inbox until the engine closes it: every emit to it is then refused.
   */
  static void fill(NodeHarness h) throws Exception {
    var e = h.engine();
    Flow flow = null;
    for (var ns : e.configure().draft().configuration().namespaces())
      for (Flow f : ns.flows()) if (f.id().equals("harness")) flow = f;
    List<Node> nodes = new java.util.ArrayList<>(flow.nodes());
    nodes.add(new Node("fill", null, "fill", "full-budget-filler", null, null, null));
    List<Connection> conns = new java.util.ArrayList<>(flow.connections());
    conns.add(
        new Connection("fb", new Connection.From("fill", "out"), new Connection.To(COLLECTOR)));
    e.configure()
        .putFlow(
            new Flow(
                flow.id(),
                flow.namespaceId(),
                flow.name(),
                flow.description(),
                nodes,
                conns,
                flow.inboxPieces()));
    e.configure().deploy("test");
    long end = System.nanoTime() + Duration.ofSeconds(10).toNanos();
    while (Filler.HOST.get() == null) {
      if (System.nanoTime() > end) throw new AssertionError("the filler did not start");
      Thread.sleep(10);
    }
    e.operate().perform("harness", COLLECTOR, "pause", null);
    TriggerHost<NoConfig> f = Filler.HOST.get();
    String big = "x".repeat(60_000);
    for (int i = 0; i < 100; i++) {
      try {
        f.emit("out", f.newMessage(JSON.readTree("{\"i\": " + i + ", \"s\": \"" + big + "\"}")));
      } catch (TriggerDisabled refused) { // Overloaded: the collector's inbox is closed
        return;
      }
    }
    throw new AssertionError("the inbox did not close");
  }

  static final String COLLECTOR = "harness-output-out";

  /** The collector takes its messages again: room, once it has worked through them. */
  static void release(NodeHarness h) {
    h.engine().operate().perform("harness", COLLECTOR, "resume", null);
  }

  /**
   * Waits until the collector's inbox is open again: the engine looks every second on the
   * harness's clock, which is moved on here.
   */
  static void awaitOpen(NodeHarness h) throws Exception {
    long end = System.nanoTime() + Duration.ofSeconds(30).toNanos();
    while (h.engine().monitor().alarms().stream().anyMatch(a -> "memory".equals(a.kind()))) {
      if (System.nanoTime() > end) throw new AssertionError("the inbox did not open again");
      h.advance(Duration.ofSeconds(1));
      Thread.sleep(50);
    }
  }

  private FullBudget() {}
}
