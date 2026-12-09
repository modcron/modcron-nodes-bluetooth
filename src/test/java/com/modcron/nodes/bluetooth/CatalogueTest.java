// SPDX-License-Identifier: Apache-2.0
package com.modcron.nodes.bluetooth;

import static org.assertj.core.api.Assertions.assertThat;

import com.modcron.engine.Engine;
import com.modcron.engine.FieldInfo;
import com.modcron.engine.NodeTypeInfo;
import com.modcron.engine.ServiceTypeInfo;
import java.time.Duration;
import java.util.List;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

/** What the configuration window and bots see of this plugin's types. */
class CatalogueTest {
  static Engine engine;

  @BeforeAll
  static void load() {
    engine =
        Engine.builder()
            .classPathNodeTypes(false)
            .nodeTypes(BleIn.class, BlePresence.class, BleDecode.class, AdapterService.class)
            .build();
    engine.start();
  }

  @AfterAll
  static void close() {
    engine.shutdown(Duration.ZERO);
  }

  static void everyFieldHasLabelAndHelp(String owner, List<FieldInfo> fields) {
    for (FieldInfo f : fields) {
      assertThat(f.label()).as(owner + "." + f.name()).isNotBlank();
      assertThat(f.help()).as(owner + "." + f.name()).isNotBlank();
      if (f.fields() != null) everyFieldHasLabelAndHelp(owner + "." + f.name(), f.fields());
    }
  }

  @Test
  void theNodeTypes() {
    List<NodeTypeInfo> types = engine.monitor().nodeTypes();
    assertThat(types).extracting(NodeTypeInfo::id).containsExactlyInAnyOrder("ble-in", "ble-presence", "ble-decode");
    for (NodeTypeInfo t : types) {
      assertThat(t.category()).isEqualTo("bluetooth");
      assertThat(t.description()).isNotBlank();
      everyFieldHasLabelAndHelp(t.id(), t.fields());
    }
    NodeTypeInfo decode = types.stream().filter(t -> t.id().equals("ble-decode")).findFirst().orElseThrow();
    assertThat(decode.simulateSafe()).isTrue();
    NodeTypeInfo in = types.stream().filter(t -> t.id().equals("ble-in")).findFirst().orElseThrow();
    FieldInfo adapter = in.fields().stream().filter(f -> f.name().equals("adapter")).findFirst().orElseThrow();
    assertThat(adapter.kind()).isEqualTo("service");
    assertThat(adapter.serviceType()).isEqualTo("bluetooth-adapter");
  }

  @Test
  void theServiceType() {
    List<ServiceTypeInfo> services = engine.monitor().serviceTypes();
    ServiceTypeInfo s = services.stream().filter(t -> t.id().equals("bluetooth-adapter")).findFirst().orElseThrow();
    assertThat(s.name()).isEqualTo("Bluetooth adapter");
    everyFieldHasLabelAndHelp("bluetooth-adapter", s.fields());
  }
}
