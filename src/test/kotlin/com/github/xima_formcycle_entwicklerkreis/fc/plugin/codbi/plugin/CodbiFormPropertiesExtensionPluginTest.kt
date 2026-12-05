package com.github.xima_formcycle_entwicklerkreis.fc.plugin.codbi.plugin

import java.util.Locale.ENGLISH
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test

/** Tests for [CodbiFormPropertiesExtensionPlugin]. */
class CodbiFormPropertiesExtensionPluginTest {
  private val plugin = CodbiFormPropertiesExtensionPlugin()

  @Test
  fun getName() {
    assertEquals(
        "com.github.xima_formcycle_entwicklerkreis.fc.plugin.codbi.CodbiFormPropertiesExtension",
        plugin.name)
  }

  @Test
  fun getDisplayName() {
    assertTrue(plugin.getDisplayName(ENGLISH).length > 10)
  }

  @Test
  fun getDescription() {
    assertTrue(plugin.getDescription(ENGLISH).length > 10)
  }

  @Test
  fun extendFormProperties() {
    val result = plugin.extendFormProperties(null)
    assertEquals(15, result.additionalProperties.size)

    assertEquals("codbi-prop-enable", result.additionalProperties.get(0).name)
    assertEquals("0", result.additionalProperties.get(0).defaultValue)

    assertEquals("codbi-prop-mark-elements", result.additionalProperties.get(1).name)
    assertEquals("0", result.additionalProperties.get(1).defaultValue)

    assertEquals("codbi-prop-mark-labels", result.additionalProperties.get(2).name)
    assertEquals("0", result.additionalProperties.get(2).defaultValue)

    assertEquals("codbi-prop-preview-elements", result.additionalProperties.get(3).name)
    assertEquals("0", result.additionalProperties.get(3).defaultValue)

    assertEquals("codbi-prop-disable-loader", result.additionalProperties.get(4).name)
    assertEquals("0", result.additionalProperties.get(4).defaultValue)

    // "Show Matomo field stats" switch (per-element badges on the design canvas).
    assertEquals("codbi-prop-show-matomo-field-stats", result.additionalProperties.get(5).name)
    assertEquals("0", result.additionalProperties.get(5).defaultValue)

    assertEquals("codbi-prop-standards", result.additionalProperties.get(6).name)
    assertEquals("Holistic.CSS.Standard", result.additionalProperties.get(6).defaultValue)

    assertEquals("codbi-prop-config-template", result.additionalProperties.get(7).name)
    assertEquals("default", result.additionalProperties.get(7).defaultValue)

    // Anti-bot "Guardian" 3-way switch (AUTO/ON/OFF), enforced per form.
    assertEquals("codbi-prop-guard-switch", result.additionalProperties.get(8).name)
    assertEquals("AUTO", result.additionalProperties.get(8).defaultValue)

    // Per-form overrides of the guardian widget presentation (CSS / animation / dark variants).
    // Each defaults to empty, meaning "inherit the plugin-level Guardian_* default".
    assertEquals("codbi-prop-guard-widget-css", result.additionalProperties.get(9).name)
    assertEquals("", result.additionalProperties.get(9).defaultValue)

    assertEquals("codbi-prop-guard-widget-animation", result.additionalProperties.get(10).name)
    assertEquals("", result.additionalProperties.get(10).defaultValue)

    assertEquals("codbi-prop-guard-widget-dark-css", result.additionalProperties.get(11).name)
    assertEquals("", result.additionalProperties.get(11).defaultValue)

    assertEquals("codbi-prop-guard-widget-dark-animation", result.additionalProperties.get(12).name)
    assertEquals("", result.additionalProperties.get(12).defaultValue)

    assertEquals("LDAP_URL", result.additionalProperties.get(13).name)
    assertEquals("", result.additionalProperties.get(13).defaultValue)

    assertEquals("LDAP_URL_BACKEND", result.additionalProperties.get(14).name)
    assertEquals("", result.additionalProperties.get(14).defaultValue)
  }

  @BeforeEach
  fun setUp() {
    plugin.testInit()
  }

  @AfterEach
  fun tearDown() {
    plugin.testDestroy()
  }
}
