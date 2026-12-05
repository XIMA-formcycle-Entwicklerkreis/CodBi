package com.github.xima_formcycle_entwicklerkreis.fc.plugin.codbi.logic.guard

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

/** Tests the per-form widget-presentation override semantics of [GuardianCredentials]. */
class GuardianCredentialsTest {

  private fun configured() =
      GuardianCredentials(
          siteKey = "site-1",
          secret = "secret-1",
          endpoint = GuardianEndpoint.EU,
          version = GuardianVersion.V2,
          scope = CodbiFormProtectionScope.ALL_FORMS,
          corner = GuardianCorner.BOTTOM_RIGHT,
          widgetCss = "default-css",
          widgetAnimation = "default-animation",
          widgetDarkCss = "default-dark-css",
          widgetDarkAnimation = "default-dark-animation")

  @Test
  fun `hasWidgetOverrides is true when any presentation value is set`() {
    assertFalse(configured().let { it.copy(widgetCss = "", widgetAnimation = "", widgetDarkCss = "", widgetDarkAnimation = "") }.hasWidgetOverrides)
    assertTrue(configured().hasWidgetOverrides)

    val onlyCss = configured().copy(widgetCss = "x", widgetAnimation = "", widgetDarkCss = "", widgetDarkAnimation = "")
    assertTrue(onlyCss.hasWidgetOverrides)

    val onlyDarkAnimation = configured().copy(widgetCss = "", widgetAnimation = "", widgetDarkCss = "", widgetDarkAnimation = "y")
    assertTrue(onlyDarkAnimation.hasWidgetOverrides)
  }

  @Test
  fun `blank form-level overrides keep the plugin defaults`() {
    val resolved = configured().withWidgetOverrides()

    assertEquals("default-css", resolved.widgetCss)
    assertEquals("default-animation", resolved.widgetAnimation)
    assertEquals("default-dark-css", resolved.widgetDarkCss)
    assertEquals("default-dark-animation", resolved.widgetDarkAnimation)
    assertEquals(GuardianCorner.BOTTOM_RIGHT, resolved.corner)
  }

  @Test
  fun `non-blank form-level overrides win over the plugin defaults`() {
    val resolved =
        configured().withWidgetOverrides(
            widgetCss = "form-css",
            widgetAnimation = "form-animation",
            widgetDarkCss = "form-dark-css",
            widgetDarkAnimation = "form-dark-animation")

    assertEquals("form-css", resolved.widgetCss)
    assertEquals("form-animation", resolved.widgetAnimation)
    assertEquals("form-dark-css", resolved.widgetDarkCss)
    assertEquals("form-dark-animation", resolved.widgetDarkAnimation)
  }

  @Test
  fun `partially filled overrides fall back to the plugin default for the remaining ones`() {
    // A designer filled in ONLY the light-mode CSS; every other slot stays on the plugin default.
    val resolved =
        configured().withWidgetOverrides(
            widgetCss = "^.codbi-guardian{color:red}")

    assertEquals("^.codbi-guardian{color:red}", resolved.widgetCss)
    assertEquals("default-animation", resolved.widgetAnimation)
    assertEquals("default-dark-css", resolved.widgetDarkCss)
    assertEquals("default-dark-animation", resolved.widgetDarkAnimation)
  }

  @Test
  fun `empty overrides behave the same as blank`() {
    val resolved = configured().withWidgetOverrides(widgetCss = "", widgetDarkCss = "", corner = "")

    assertEquals("default-css", resolved.widgetCss)
    assertEquals("default-dark-css", resolved.widgetDarkCss)
    assertEquals(GuardianCorner.BOTTOM_RIGHT, resolved.corner)
  }

  @Test
  fun `a non-blank corner override wins over the plugin corner`() {
    val resolved = configured().withWidgetOverrides(corner = "TOP_LEFT")

    assertEquals(GuardianCorner.TOP_LEFT, resolved.corner)
    // The presentation overrides stay untouched by a corner override.
    assertEquals("default-css", resolved.widgetCss)
    assertEquals("default-dark-animation", resolved.widgetDarkAnimation)
  }

  @Test
  fun `an unknown corner value falls back leniently to the plugin default`() {
    val resolved = configured().withWidgetOverrides(corner = "NOWHERE")

    assertEquals(GuardianCorner.BOTTOM_RIGHT, resolved.corner)
  }
}