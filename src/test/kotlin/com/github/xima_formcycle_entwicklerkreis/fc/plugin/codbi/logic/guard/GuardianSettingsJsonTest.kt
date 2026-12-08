package com.github.xima_formcycle_entwicklerkreis.fc.plugin.codbi.logic.guard

import com.google.gson.JsonObject
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

/**
 * Tests the master → frontend settings transport format ([GuardianSettingsJson]) for the
 * **independent honeypot alert** fields.
 *
 * A frontend that has no database receives the settings as this JSON (push and pull). If the
 * honeypot alert fields were missing from the payload, the honeypot alert would silently never fire
 * on a frontend even though it is configured on the master.
 */
class GuardianSettingsJsonTest {

  @Test
  fun `honeypot alert settings survive a JSON round trip`() {
    val settings =
        GuardianSettings(
            honeypotEnabled = true,
            honeypotAlertEnabled = true,
            honeypotAlertThreshold = 7,
            honeypotAlertWindowMinutes = 30,
            honeypotAlertTo = "honeypot@example.org",
            honeypotAlertFrom = "noreply@example.org",
            honeypotAlertSubject = "Honeypot blocks",
            honeypotAlertBody = "<p>{formKey}: {count}</p>")

    val parsed = GuardianSettingsJson.parse(GuardianSettingsJson.toJson(settings))

    assertTrue(parsed.honeypotAlertEnabled)
    assertEquals(7, parsed.honeypotAlertThreshold)
    assertEquals(30, parsed.honeypotAlertWindowMinutes)
    assertEquals("honeypot@example.org", parsed.honeypotAlertTo)
    assertEquals("noreply@example.org", parsed.honeypotAlertFrom)
    assertEquals("Honeypot blocks", parsed.honeypotAlertSubject)
    assertEquals("<p>{formKey}: {count}</p>", parsed.honeypotAlertBody)
    assertTrue(parsed.honeypotAlertConfigured)
  }

  @Test
  fun `missing honeypot alert fields default to off`() {
    val parsed = GuardianSettingsJson.parse(JsonObject())

    assertFalse(parsed.honeypotAlertEnabled)
    assertEquals(0, parsed.honeypotAlertThreshold)
    assertEquals(60, parsed.honeypotAlertWindowMinutes)
    assertEquals("", parsed.honeypotAlertTo)
    assertEquals("", parsed.honeypotAlertFrom)
    assertEquals("", parsed.honeypotAlertSubject)
    assertEquals("", parsed.honeypotAlertBody)
    assertFalse(parsed.honeypotAlertConfigured)
  }

  @Test
  fun `honeypot and captcha alerts serialize independently`() {
    val captchaOnly =
        GuardianSettings(alertEnabled = true, alertThreshold = 5, alertTo = "c@example.org")

    val parsed = GuardianSettingsJson.parse(GuardianSettingsJson.toJson(captchaOnly))

    // The captcha alert fields are not part of the frontend transport (they are only evaluated on
    // the master, where the audit table lives) — but the honeypot alert must stay off.
    assertFalse(parsed.honeypotAlertEnabled)
    assertFalse(parsed.honeypotAlertConfigured)
  }

  @Test
  fun `the do not secure forms on master switch survives the transport`() {
    val settings = GuardianSettings(captchaSkipMaster = false, honeypotSkipMaster = false)

    val parsed = GuardianSettingsJson.parse(GuardianSettingsJson.toJson(settings))

    assertFalse(parsed.captchaSkipMaster)
    assertFalse(parsed.honeypotSkipMaster)

    // A payload that predates the field keeps the default: ON.
    val legacy = GuardianSettingsJson.parse(JsonObject())
    assertTrue(legacy.captchaSkipMaster)
    assertTrue(legacy.honeypotSkipMaster)
  }
}
