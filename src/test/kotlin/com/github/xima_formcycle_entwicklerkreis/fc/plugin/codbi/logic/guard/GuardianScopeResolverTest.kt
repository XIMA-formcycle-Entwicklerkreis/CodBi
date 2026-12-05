package com.github.xima_formcycle_entwicklerkreis.fc.plugin.codbi.logic.guard

import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

/**
 * Tests the guardian's form-level 3-way switch flip table (§3 / §5 of the anti-bot plan).
 *
 * The layer model, highest wins:
 *  - `guard_switch = ON`  → protected, regardless of the global scope.
 *  - `guard_switch = OFF` → never protected, regardless of the global scope.
 *  - `guard_switch = AUTO` → defer to the plugin-level [CodbiFormProtectionScope].
 *
 * @since 1.1.0
 */
class GuardianScopeResolverTest {
  private val resolver = GuardianScopeResolver()

  // --- FORCE OFF (highest win, always off) ---
  @Test
  fun `force off never protects even when all forms are protected`() {
    assertFalse(
        resolver.isProtected(GuardianScopeResolver.GuardSwitch.OFF, CodbiFormProtectionScope.ALL_FORMS, published = true))
    assertFalse(
        resolver.isProtected(GuardianScopeResolver.GuardSwitch.OFF, CodbiFormProtectionScope.ALL_FORMS, published = false))
  }

  @Test
  fun `force off protects nothing regardless of scope`() {
    for (scope in CodbiFormProtectionScope.entries) {
      assertFalse(resolver.isProtected(GuardianScopeResolver.GuardSwitch.OFF, scope, published = true))
      assertFalse(resolver.isProtected(GuardianScopeResolver.GuardSwitch.OFF, scope, published = false))
    }
  }

  // --- FORCE ON (highest win, always on) ---
  @Test
  fun `force on always protects even when the global scope is off`() {
    assertTrue(
        resolver.isProtected(GuardianScopeResolver.GuardSwitch.ON, CodbiFormProtectionScope.OFF, published = true))
    assertTrue(
        resolver.isProtected(GuardianScopeResolver.GuardSwitch.ON, CodbiFormProtectionScope.OFF, published = false))
  }

  @Test
  fun `force on protects every form regardless of scope and publish state`() {
    for (scope in CodbiFormProtectionScope.entries) {
      assertTrue(resolver.isProtected(GuardianScopeResolver.GuardSwitch.ON, scope, published = true))
      assertTrue(resolver.isProtected(GuardianScopeResolver.GuardSwitch.ON, scope, published = false))
    }
  }

  // --- AUTO + scope OFF ---
  @Test
  fun `auto with scope off protects nothing`() {
    assertFalse(
        resolver.isProtected(GuardianScopeResolver.GuardSwitch.AUTO, CodbiFormProtectionScope.OFF, published = true))
    assertFalse(
        resolver.isProtected(GuardianScopeResolver.GuardSwitch.AUTO, CodbiFormProtectionScope.OFF, published = false))
  }

  // --- AUTO + scope ALL ---
  @Test
  fun `auto with scope all protects everything`() {
    assertTrue(
        resolver.isProtected(GuardianScopeResolver.GuardSwitch.AUTO, CodbiFormProtectionScope.ALL_FORMS, published = true))
    assertTrue(
        resolver.isProtected(GuardianScopeResolver.GuardSwitch.AUTO, CodbiFormProtectionScope.ALL_FORMS, published = false))
  }

  // --- AUTO + scope PUBLISHED_ONLY ---
  @Test
  fun `auto with scope published-only protects published forms only`() {
    assertTrue(
        resolver.isProtected(GuardianScopeResolver.GuardSwitch.AUTO, CodbiFormProtectionScope.PUBLISHED_ONLY, published = true))
    assertFalse(
        resolver.isProtected(GuardianScopeResolver.GuardSwitch.AUTO, CodbiFormProtectionScope.PUBLISHED_ONLY, published = false))
  }

  // ---  AUTO + scope INTERNAL_ONLY ---
  @Test
  fun `auto with scope internal-only protects non-published forms only`() {
    assertFalse(
        resolver.isProtected(GuardianScopeResolver.GuardSwitch.AUTO, CodbiFormProtectionScope.INTERNAL_ONLY, published = true))
    assertTrue(
        resolver.isProtected(GuardianScopeResolver.GuardSwitch.AUTO, CodbiFormProtectionScope.INTERNAL_ONLY, published = false))
  }

  // --- GuardSwitch wire decoding ---
  @Test
  fun `guard switch from wire is case-insensitive`() {
    org.junit.jupiter.api.Assertions.assertEquals(
        GuardianScopeResolver.GuardSwitch.ON, GuardianScopeResolver.GuardSwitch.fromWire("on"))
    org.junit.jupiter.api.Assertions.assertEquals(
        GuardianScopeResolver.GuardSwitch.ON, GuardianScopeResolver.GuardSwitch.fromWire("ON"))
    org.junit.jupiter.api.Assertions.assertEquals(
        GuardianScopeResolver.GuardSwitch.OFF, GuardianScopeResolver.GuardSwitch.fromWire("Off"))
    org.junit.jupiter.api.Assertions.assertEquals(
        GuardianScopeResolver.GuardSwitch.AUTO, GuardianScopeResolver.GuardSwitch.fromWire("auto"))
  }

  @Test
  fun `guard switch from wire defaults to auto for unknown and blank values`() {
    org.junit.jupiter.api.Assertions.assertEquals(
        GuardianScopeResolver.GuardSwitch.AUTO, GuardianScopeResolver.GuardSwitch.fromWire("???"))
    org.junit.jupiter.api.Assertions.assertEquals(
        GuardianScopeResolver.GuardSwitch.AUTO, GuardianScopeResolver.GuardSwitch.fromWire(""))
    org.junit.jupiter.api.Assertions.assertEquals(
        GuardianScopeResolver.GuardSwitch.AUTO, GuardianScopeResolver.GuardSwitch.fromWire(null))
  }

  @Test
  fun `default wire value is auto`() {
    org.junit.jupiter.api.Assertions.assertEquals(
        "AUTO", GuardianScopeResolver.GuardSwitch.DEFAULT_WIRE_VALUE)
  }
}