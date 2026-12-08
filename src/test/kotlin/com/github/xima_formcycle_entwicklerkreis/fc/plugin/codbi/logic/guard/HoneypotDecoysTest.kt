package com.github.xima_formcycle_entwicklerkreis.fc.plugin.codbi.logic.guard

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNotEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

/**
 * Tests the randomised decoy names and the signed manifest that lets the server recognise them.
 *
 * These are pure unit tests: no request context, no database. They lock down the two properties the
 * server-side honeypot depends on — no recognisable name pattern, and a manifest that cannot be
 * tampered with to declare other fields as decoys.
 */
class HoneypotDecoysTest {

  private val namePattern = Regex("^f_[0-9a-f]{12}$")
  private val fieldNamePattern = Regex("^h[0-9a-f]{10}$")

  @Test
  fun `names are unique, random and carry no recognisable prefix`() {
    val names = HoneypotDecoys.generateNames(4)

    assertEquals(4, names.size)
    assertEquals(4, names.toSet().size)
    assertTrue(names.all { namePattern.matches(it) }, "unexpected names: $names")
    // Two renders must not repeat the same names, otherwise the trap would be predictable.
    assertNotEquals(names, HoneypotDecoys.generateNames(4))
  }

  @Test
  fun `manifest round-trips the generated names`() {
    val names = HoneypotDecoys.generateNames(3)

    assertEquals(names, HoneypotDecoys.parseManifest(HoneypotDecoys.manifestFor(names)))
  }

  @Test
  fun `manifest with a broken signature is rejected`() {
    val names = HoneypotDecoys.generateNames(2)
    val manifest = HoneypotDecoys.manifestFor(names)
    val tampered = manifest.replace(names.first(), "f_000000000000")

    assertNotEquals(manifest, tampered)
    assertNull(HoneypotDecoys.parseManifest(tampered))
    assertNull(HoneypotDecoys.parseManifest("v1.f_000000000000.0123456789abcdef"))
    assertNull(HoneypotDecoys.parseManifest("not-a-manifest"))
    assertNull(HoneypotDecoys.parseManifest(""))
  }

  @Test
  fun `manifest field name is random and harmless`() {
    val first = HoneypotDecoys.manifestFieldName()
    val second = HoneypotDecoys.manifestFieldName()

    assertTrue(fieldNamePattern.matches(first), "unexpected field name: $first")
    assertNotEquals(first, second)
  }
}
