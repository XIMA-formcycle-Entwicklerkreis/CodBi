package com.github.xima_formcycle_entwicklerkreis.fc.plugin.codbi.logic.guard

import org.junit.jupiter.api.Assertions.assertEquals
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
    // The honeypot has its own alert configuration, disabled by default as well.
    assertFalse(settings.honeypotAlertEnabled)
    assertEquals(0, settings.honeypotAlertThreshold)
    assertEquals(60, settings.honeypotAlertWindowMinutes)
    assertTrue(settings.honeypotAlertTo.isEmpty())
    assertFalse(settings.honeypotAlertConfigured)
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

  @Test
  fun `honeypot alert requires its own switch threshold and recipients`() {
    assertFalse(GuardianSettings(honeypotAlertEnabled = true).honeypotAlertConfigured)
    assertFalse(
        GuardianSettings(honeypotAlertThreshold = 5, honeypotAlertTo = "h@example.org")
            .honeypotAlertConfigured)
    assertFalse(
        GuardianSettings(honeypotAlertEnabled = true, honeypotAlertTo = "   ")
            .honeypotAlertConfigured)
    assertTrue(
        GuardianSettings(
                honeypotAlertEnabled = true,
                honeypotAlertThreshold = 5,
                honeypotAlertTo = "h@example.org")
            .honeypotAlertConfigured)
  }

  @Test
  fun `switched-off captcha module never protects, not even with the form forced on`() {
    val disabled = GuardianSettings(captchaEnabled = false, captchaScope = "ALL")

    assertFalse(
        disabled.captchaProtectedByModule(GuardianScopeResolver.GuardSwitch.AUTO, published = true))
    // The module switch is a kill switch: a per-form ON must not re-enable it.
    assertFalse(
        disabled.captchaProtectedByModule(GuardianScopeResolver.GuardSwitch.ON, published = true))
  }

  @Test
  fun `enabled captcha module keeps the per-form switch and scope semantics`() {
    val enabled = GuardianSettings(captchaEnabled = true, captchaScope = "ALL")
    assertTrue(
        enabled.captchaProtectedByModule(GuardianScopeResolver.GuardSwitch.AUTO, published = false))
    assertTrue(
        enabled.captchaProtectedByModule(GuardianScopeResolver.GuardSwitch.ON, published = false))
    assertFalse(
        enabled.captchaProtectedByModule(GuardianScopeResolver.GuardSwitch.OFF, published = true))

    val publishedOnly = GuardianSettings(captchaEnabled = true, captchaScope = "PUBLISHED_ONLY")
    assertTrue(
        publishedOnly.captchaProtectedByModule(
            GuardianScopeResolver.GuardSwitch.AUTO, published = true))
    assertFalse(
        publishedOnly.captchaProtectedByModule(
            GuardianScopeResolver.GuardSwitch.AUTO, published = false))
  }

  @Test
  fun `captcha and honeypot alert configuration are independent`() {
    val captchaOnly =
        GuardianSettings(alertEnabled = true, alertThreshold = 5, alertTo = "c@example.org")
    assertTrue(captchaOnly.alertConfigured)
    assertFalse(captchaOnly.honeypotAlertConfigured)

    val honeypotOnly =
        GuardianSettings(
            honeypotAlertEnabled = true,
            honeypotAlertThreshold = 3,
            honeypotAlertTo = "h@example.org")
    assertFalse(honeypotOnly.alertConfigured)
    assertTrue(honeypotOnly.honeypotAlertConfigured)

    // Both channels configured at once stay fully independent.
    val both =
        GuardianSettings(
            alertEnabled = true,
            alertThreshold = 5,
            alertTo = "c@example.org",
            honeypotAlertEnabled = true,
            honeypotAlertThreshold = 3,
            honeypotAlertTo = "h@example.org")
    assertTrue(both.alertConfigured)
    assertTrue(both.honeypotAlertConfigured)
  }

  @Test
  fun `do not secure forms on master server is on by default`() {
    val settings = GuardianSettings()
    assertTrue(settings.captchaSkipMaster)
    assertTrue(settings.honeypotSkipMaster)
  }

  @Test
  fun `the master switch removes both modules on the master only`() {
    val settings =
        GuardianSettings(
            captchaEnabled = true,
            captchaScope = "PUBLISHED_ONLY",
            honeypotEnabled = true,
            honeypotScope = "PUBLISHED_ONLY")

    // On the master: scope resolves to OFF and the module never protects, even when the form forces
    // it ON and the form is published.
    assertEquals(
        CodbiFormProtectionScope.OFF, settings.captchaProtectionScopeOnServer(onMaster = true))
    assertEquals(
        CodbiFormProtectionScope.OFF, settings.honeypotProtectionScopeOnServer(onMaster = true))
    assertFalse(
        settings.captchaProtectedByModule(
            GuardianScopeResolver.GuardSwitch.ON, published = true, onMaster = true))
    assertTrue(settings.captchaSkippedOnMaster(onMaster = true))
    assertTrue(settings.honeypotSkippedOnMaster(onMaster = true))

    // On a frontend the configured scope and the per-form switch apply unchanged.
    assertEquals(
        CodbiFormProtectionScope.PUBLISHED_ONLY,
        settings.captchaProtectionScopeOnServer(onMaster = false))
    assertTrue(
        settings.captchaProtectedByModule(
            GuardianScopeResolver.GuardSwitch.AUTO, published = true, onMaster = false))
    assertFalse(settings.captchaSkippedOnMaster(onMaster = false))
    assertFalse(settings.honeypotSkippedOnMaster(onMaster = false))
  }

  @Test
  fun `the master switch also stops the delegation to the public config servlet`() {
    // Reported live: Friendly Captcha "do not secure forms on master server" ON, honeypot ON with its
    // own master switch OFF and a PUBLISHED_ONLY scope. The honeypot's publication-dependent scope
    // alone used to trigger the delegation, and the servlet (which answers from the CONFIGURED captcha
    // scope) replied "protect" - so a published form opened on the master still mounted a challenge.
    val settings =
        GuardianSettings(
            captchaEnabled = true,
            captchaScope = "PUBLISHED_ONLY",
            captchaSkipMaster = true,
            honeypotEnabled = true,
            honeypotScope = "PUBLISHED_ONLY",
            honeypotSkipMaster = false)

    assertFalse(
        settings.needsPublishedDecision(GuardianScopeResolver.GuardSwitch.AUTO, onMaster = true),
        "a captcha module skipped on the master must never ask the servlet for permission")
    // The frontend has no skip: the publication-dependent scope still needs the servlet's answer.
    assertTrue(
        settings.needsPublishedDecision(GuardianScopeResolver.GuardSwitch.AUTO, onMaster = false))
    // A per-form OFF needs no decision either.
    assertFalse(
        settings.needsPublishedDecision(GuardianScopeResolver.GuardSwitch.OFF, onMaster = false))
    // No publication-dependent scope at all: nothing to delegate, on either server.
    assertFalse(
        GuardianSettings(captchaScope = "ALL", honeypotScope = "ALL")
            .needsPublishedDecision(GuardianScopeResolver.GuardSwitch.AUTO, onMaster = false))
    // With the captcha master switch turned OFF the delegation returns on the master as well.
    assertTrue(
        settings
            .copy(captchaSkipMaster = false)
            .needsPublishedDecision(GuardianScopeResolver.GuardSwitch.AUTO, onMaster = true))
  }

  @Test
  fun `switching the master option off restores the old behaviour on the master`() {
    val settings =
        GuardianSettings(
            captchaEnabled = true,
            captchaScope = "ALL",
            captchaSkipMaster = false,
            honeypotEnabled = true,
            honeypotScope = "ALL",
            honeypotSkipMaster = false)

    assertTrue(settings.captchaProtectedByModule(GuardianScopeResolver.GuardSwitch.AUTO, true, true))
    assertEquals(
        CodbiFormProtectionScope.ALL_FORMS,
        settings.honeypotProtectionScopeOnServer(onMaster = true))
    assertFalse(settings.captchaSkippedOnMaster(onMaster = true))
    assertFalse(settings.honeypotSkippedOnMaster(onMaster = true))
  }
}