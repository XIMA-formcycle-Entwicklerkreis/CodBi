package com.github.xima_formcycle_entwicklerkreis.fc.plugin.codbi.logic.guard

import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

/**
 * Tests the per-mandant [GuardianSettings] value object that replaces the global alert options
 * previously stored on the `CodeGuardian` workflow node.
 *
 * Covers the default state (alert disabled) and the `alertConfigured` predicate that decides whether
 * `GuardianAlertPolicy.onBlocked` may actually send a failure-alert e-mail. The mapping from a
 * `codbi_guardian_settings` row to this value object (via [GuardianSettingsResolver]) is a thin,
 * JPA-backed translation that is covered indirectly by `GuardianFormValidationTest`; the pure value
 * semantics live here.
 *
 * @since 1.2.0
 */
class GuardianSettingsTest {

  @Test
  fun `default settings are disabled and not configured`() {
    val settings = GuardianSettings()
    assertFalse(settings.alertEnabled)
    assertTrue(settings.alertThreshold == 0)
    assertTrue(settings.alertWindowMinutes == 60)
    assertTrue(settings.alertTo.isEmpty())
    assertFalse(settings.alertConfigured)
  }

  @Test
  fun `alert requires enabled flag, positive threshold and recipients`() {
    assertFalse(GuardianSettings(alertEnabled = true).alertConfigured)
    assertFalse(GuardianSettings(alertThreshold = 5).alertConfigured)
    assertFalse(GuardianSettings(alertTo = "admin@example.org").alertConfigured)
    assertFalse(GuardianSettings(alertEnabled = true, alertThreshold = 5).alertConfigured)
    // Recipients present but flag off or threshold zero.
    assertFalse(
        GuardianSettings(alertEnabled = false, alertThreshold = 5, alertTo = "admin@example.org")
            .alertConfigured)
    assertFalse(
        GuardianSettings(alertEnabled = true, alertThreshold = 0, alertTo = "admin@example.org")
            .alertConfigured)
  }

  @Test
  fun `a fully filled alert is configured`() {
    val settings =
        GuardianSettings(
            alertEnabled = true,
            alertThreshold = 5,
            alertWindowMinutes = 15,
            alertTo = "admin@example.org",
            alertFrom = "noreply@example.org",
            alertSubject = "Too many blocked submissions",
            alertBody = "<p>{formKey}: {count}</p>")
    assertTrue(settings.alertConfigured)
  }

  @Test
  fun `blank recipients do not count as configured even when enabled`() {
    assertFalse(
        GuardianSettings(alertEnabled = true, alertThreshold = 5, alertTo = "   ").alertConfigured)
  }
}