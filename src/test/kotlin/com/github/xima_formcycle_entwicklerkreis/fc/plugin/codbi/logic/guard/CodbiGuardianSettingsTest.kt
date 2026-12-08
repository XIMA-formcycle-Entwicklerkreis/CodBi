package com.github.xima_formcycle_entwicklerkreis.fc.plugin.codbi.logic.guard

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Test

/**
 * Regression test for the config-page crash
 * `Parameter specified as non-null is null: … CodbiGuardianSettings.<init>, parameter honeypotAlertTo`.
 *
 * A pre-existing `codbi_guardian_settings` row can carry `NULL` in the honeypot-alert columns added
 * by a later migration (Liquibase's `defaultValue=""` backfill is stored as `NULL` on Oracle, and a
 * schema-update-created column is nullable). JPA hydrates such a row through field access, so the
 * values reach [CodbiGuardianSettings.copyForMandant] as `null`. The entity fields must be nullable
 * so the copy no longer throws.
 */
class CodbiGuardianSettingsTest {

  @Test
  fun `copyForMandant tolerates null honeypot alert columns from legacy rows`() {
    val legacyRow =
        CodbiGuardianSettings(
            mandantId = 7L,
            honeypotAlertEnabled = null,
            honeypotAlertThreshold = null,
            honeypotAlertWindowMinutes = null,
            honeypotAlertTo = null,
            honeypotAlertFrom = null,
            honeypotAlertSubject = null,
            honeypotAlertBody = null)

    val copy = legacyRow.copyForMandant(8L)

    assertEquals(8L, copy.mandantId)
    assertNull(copy.honeypotAlertEnabled)
    assertNull(copy.honeypotAlertTo)
  }

  @Test
  fun `new rows default the honeypot alert fields to the column defaults`() {
    val row = CodbiGuardianSettings(mandantId = 1L)

    assertFalse(row.honeypotAlertEnabled == true)
    assertEquals(0, row.honeypotAlertThreshold ?: 0)
    assertEquals(60, row.honeypotAlertWindowMinutes ?: 60)
    assertEquals("", row.honeypotAlertTo.orEmpty())
    assertEquals("", row.honeypotAlertFrom.orEmpty())
    assertEquals("", row.honeypotAlertSubject.orEmpty())
    assertEquals("", row.honeypotAlertBody.orEmpty())
  }

  @Test
  fun `copyForMandant keeps the configured values`() {
    val row =
        CodbiGuardianSettings(
            mandantId = 3L,
            honeypotAlertEnabled = true,
            honeypotAlertThreshold = 9,
            honeypotAlertWindowMinutes = 30,
            honeypotAlertTo = "hp@example.org",
            honeypotAlertFrom = "noreply@example.org",
            honeypotAlertSubject = "Subject",
            honeypotAlertBody = "<p>{count}</p>")

    val copy = row.copyForMandant(4L)

    assertEquals(true, copy.honeypotAlertEnabled)
    assertEquals(9, copy.honeypotAlertThreshold)
    assertEquals(30, copy.honeypotAlertWindowMinutes)
    assertEquals("hp@example.org", copy.honeypotAlertTo)
    assertEquals("noreply@example.org", copy.honeypotAlertFrom)
    assertEquals("Subject", copy.honeypotAlertSubject)
    assertEquals("<p>{count}</p>", copy.honeypotAlertBody)
  }
}
