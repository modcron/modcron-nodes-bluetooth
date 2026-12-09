// SPDX-License-Identifier: Apache-2.0
package com.modcron.nodes.bluetooth.presence;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.modcron.nodes.bluetooth.Hex;
import com.modcron.nodes.bluetooth.presence.RpaResolver.KeyOrder;
import org.junit.jupiter.api.Test;

/**
 * The resolver against the Bluetooth Core Specification's own sample data (Vol 3, Part H, Appendix
 * D.7, the ah function): IRK ec0234a357c8ad05341010a60a397d9b (most significant byte first),
 * prand 708194, giving ah = 0dfbaa. So the address 70:81:94:0D:FB:AA resolves with that key.
 */
class RpaResolverTest {
  static final String SPEC_KEY = "ec0234a357c8ad05341010a60a397d9b";
  /** The same key as BlueZ stores it in its info file: least significant byte first. */
  static final String BLUEZ_KEY = "9B7D390AA610103405ADC857A33402EC";

  static final String RPA = "70:81:94:0D:FB:AA";

  @Test
  void theSpecificationsSampleGivesItsHash() throws Exception {
    assertThat(Hex.of(RpaResolver.ah(Hex.parse(SPEC_KEY), Hex.parse("708194")))).isEqualTo("0dfbaa");
  }

  @Test
  void aKeyWrittenAsTheSpecificationWritesItResolvesWithSpecOrder() {
    assertThat(new RpaResolver(SPEC_KEY, KeyOrder.SPEC).resolve(RPA)).isEqualTo(new RpaResolver.Match(KeyOrder.SPEC));
    assertThat(new RpaResolver(SPEC_KEY, KeyOrder.BLUEZ).resolve(RPA)).isNull();
  }

  @Test
  void aKeyAsBlueZStoresItResolvesWithBlueZOrder() {
    assertThat(new RpaResolver(BLUEZ_KEY, KeyOrder.BLUEZ).resolve(RPA)).isEqualTo(new RpaResolver.Match(KeyOrder.BLUEZ));
    assertThat(new RpaResolver(BLUEZ_KEY, KeyOrder.SPEC).resolve(RPA)).isNull();
  }

  @Test
  void autoFindsEitherOrderAndSaysWhich() {
    assertThat(new RpaResolver(BLUEZ_KEY, KeyOrder.AUTO).resolve(RPA).order()).isEqualTo(KeyOrder.BLUEZ);
    assertThat(new RpaResolver(SPEC_KEY, KeyOrder.AUTO).resolve(RPA).order()).isEqualTo(KeyOrder.SPEC);
  }

  @Test
  void anotherDevicesAddressDoesNotResolve() {
    RpaResolver r = new RpaResolver(SPEC_KEY, KeyOrder.AUTO);
    assertThat(r.resolve("70:81:94:0D:FB:AB")).isNull();
    assertThat(r.resolve("71:81:94:0D:FB:AA")).isNull();
  }

  @Test
  void onlyAddressesWhoseTopBitsAre01AreResolvable() {
    assertThat(RpaResolver.isResolvable("40:00:00:00:00:00")).isTrue();
    assertThat(RpaResolver.isResolvable("7F:FF:FF:FF:FF:FF")).isTrue();
    assertThat(RpaResolver.isResolvable("C0:00:00:00:00:00")).isFalse(); // static random
    assertThat(RpaResolver.isResolvable("00:11:22:33:44:55")).isFalse(); // non-resolvable private
    assertThat(RpaResolver.isResolvable("not an address")).isFalse();
    // a public address with the same top bits is not told apart here: the resolver only matches it
    // when the hash agrees, which a stranger's address does by chance 1 in 16.7 million
  }

  @Test
  void aKeyOfTheWrongLengthOrNotHexIsRefusedInWords() {
    assertThatThrownBy(() -> new RpaResolver("ec0234", KeyOrder.AUTO))
        .hasMessage("The identity resolving key has 3 bytes; it needs 16 (32 hex digits).");
    assertThatThrownBy(() -> new RpaResolver("zz0234a357c8ad05341010a60a397d9b", KeyOrder.AUTO))
        .hasMessage("The identity resolving key is not hex digits.");
  }

  @Test
  void colonsAndSpacesInTheKeyAreAllowed() {
    String spaced = "EC:02:34:A3:57:C8:AD:05:34:10:10:A6:0A:39:7D:9B";
    assertThat(new RpaResolver(spaced, KeyOrder.SPEC).resolve(RPA)).isNotNull();
  }
}
