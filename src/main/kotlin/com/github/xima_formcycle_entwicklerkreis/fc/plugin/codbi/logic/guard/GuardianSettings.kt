package com.github.xima_formcycle_entwicklerkreis.fc.plugin.codbi.logic.guard

import com.github.xima_formcycle_entwicklerkreis.fc.plugin.codbi.logic.CodbiEntities

/**
 * Per-mandant Guardian (anti-bot / Friendly Captcha) configuration.
 *
 * The values are the **global** options that were previously stored on a `CodeGuardian` workflow
 * node; they now live in the per-mandant `codbi_guardian_settings` row (edited on the backend page
 * *Mandant → CodBi → Guardian → Friendly Captcha*). At request time the row for the active mandant
 * is read and mapped to this immutable value object.
 */
data class GuardianSettings(
    val alertEnabled: Boolean = false,
    val alertThreshold: Int = 0,
    val alertWindowMinutes: Int = 60,
    val alertTo: String = "",
    val alertFrom: String = "",
    val alertSubject: String = "",
    val alertBody: String = "",
    /** Whether the Friendly Captcha module is active for the mandant. */
    val captchaEnabled: Boolean = true,
    /** Which forms Friendly Captcha applies to (`ALL`, `PUBLISHED_ONLY`, `INTERNAL_ONLY`). */
    val captchaScope: String = "ALL",
    /** Whether the honeypot module is active for the mandant. */
    val honeypotEnabled: Boolean = false,
    /** Which forms the honeypot module applies to (`ALL`, `PUBLISHED_ONLY`, `INTERNAL_ONLY`). */
    val honeypotScope: String = "ALL",
    /** Number of decoy fields injected per form when [honeypotRandom] is off. */
    val honeypotFieldCount: Int = 2,
    /** When true a random count between [honeypotMin] and [honeypotMax] is injected. */
    val honeypotRandom: Boolean = false,
    /** Lower bound of the random decoy count. */
    val honeypotMin: Int = 1,
    /** Upper bound of the random decoy count. */
    val honeypotMax: Int = 4,
) {

  /** Whether a usable alert configuration is present. */
  val alertConfigured: Boolean
    get() = alertEnabled && alertThreshold > 0 && alertTo.isNotBlank()

  /**
   * Effective protection scope of the Friendly Captcha module. A switched-off module yields
   * [CodbiFormProtectionScope.OFF], so no form is protected even when the stored scope says `ALL`.
   */
  val captchaProtectionScope: CodbiFormProtectionScope
    get() =
        if (captchaEnabled) CodbiFormProtectionScope.fromWire(captchaScope)
        else CodbiFormProtectionScope.OFF

  /**
   * Effective protection scope of the honeypot module. A switched-off module yields
   * [CodbiFormProtectionScope.OFF].
   */
  val honeypotProtectionScope: CodbiFormProtectionScope
    get() =
        if (honeypotEnabled) CodbiFormProtectionScope.fromWire(honeypotScope)
        else CodbiFormProtectionScope.OFF

  /**
   * Number of decoy fields to inject for the current render: the fixed count, or a random value in
   * `[honeypotMin, honeypotMax]` when [honeypotRandom] is enabled. Bounds are normalised so a
   * misconfigured range can never render zero fields or an absurd amount.
   */
  fun honeypotFieldCountToInject(random: kotlin.random.Random = kotlin.random.Random.Default): Int {
    if (!honeypotRandom) {
      return honeypotFieldCount.coerceIn(1, MAX_HONEYPOT_FIELDS)
    }
    val low = honeypotMin.coerceIn(1, MAX_HONEYPOT_FIELDS)
    val high = honeypotMax.coerceIn(low, MAX_HONEYPOT_FIELDS)
    return if (low == high) low else random.nextInt(low, high + 1)
  }

  companion object {
    /** Upper bound for the decoy count, so a typo cannot flood the form with inputs. */
    const val MAX_HONEYPOT_FIELDS: Int = 20
  }
}

/**
 * Reads [GuardianSettings] from the per-mandant `codbi_guardian_settings` table.
 *
 * The row is keyed by the formcycle **mandant id**, i.e. `clientId == mandant.id`. When no row exists
 * yet the default [GuardianSettings] (alert disabled) is returned — the caller may then still decide
 * to do something based on the boxed state.
 *
 * Never throws — any database problem yields `null` and the caller falls back to "not configured"
 * (which means: abort only, no mail, no page).
 */
object GuardianSettingsResolver {

  /** `mandant_id` of the system-wide default row (no mandant). */
  const val SYSTEM_ROW_ID: Long = 0L

  /**
   * Resolves the per-mandant Guardian settings.
   *
   * @param userContext retained for call-site compatibility; no longer used.
   * @param projectId   retained for call-site compatibility; no longer used.
   * @param clientId    the formcycle mandant id (the `mandant_id` key of the settings row). Must be
   *   present and positive or `null` is returned.
   */
  fun resolve(
      userContext: Any?,
      projectId: Long?,
      clientId: Long? = null,
  ): GuardianSettings? {
    if (clientId == null || clientId <= 0L) {
      return null
    }
    val emf = CodbiEntities.entityManagerFactory
    if (emf == null) {
      // No database yet: nothing is configured.
      return null
    }
    val em = emf.createEntityManager()
    try {
      // Mandant row first; when the mandant has no explicit row, fall back to the system-wide
      // default row (mandant_id = 0). Saving the mandant page creates an explicit override.
      val ownRow = em.find(CodbiGuardianSettings::class.java, clientId)
      val row =
          ownRow
              ?: if (clientId > 0L) em.find(CodbiGuardianSettings::class.java, SYSTEM_ROW_ID) else null
      if (row == null) {
        return GuardianSettings()
      }
      return row.toGuardianSettings()
    } catch (_: Exception) {
      return null
    } finally {
      em.close()
    }
  }

  /** Maps a [CodbiGuardianSettings] entity row to the immutable value object. */
  private fun CodbiGuardianSettings.toGuardianSettings(): GuardianSettings =
      GuardianSettings(
          alertEnabled = alertEnabled,
          alertThreshold = alertThreshold,
          alertWindowMinutes = alertWindowMinutes.takeIf { it > 0 } ?: 60,
          alertTo = alertTo.orEmpty().trim(),
          alertFrom = alertFrom.orEmpty().trim(),
          alertSubject = alertSubject.orEmpty().trim(),
          alertBody = alertBody.orEmpty(),
          captchaEnabled = captchaEnabled,
          captchaScope = captchaScope.orEmpty().ifBlank { "ALL" },
          honeypotEnabled = honeypotEnabled,
          honeypotScope = honeypotScope.orEmpty().ifBlank { "ALL" },
          honeypotFieldCount = honeypotFieldCount,
          honeypotRandom = honeypotRandom,
          honeypotMin = honeypotMin,
          honeypotMax = honeypotMax,
      )
}