// SPDX-License-Identifier: Apache-2.0
package com.modcron.nodes.bluetooth.bluez;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;

class ProcUidTest {
  @Test
  void itIsThisProcesssUserNumber() {
    assertThat(new ProcUid().getUid()).isEqualTo(new com.sun.security.auth.module.UnixSystem().getUid());
  }
}
