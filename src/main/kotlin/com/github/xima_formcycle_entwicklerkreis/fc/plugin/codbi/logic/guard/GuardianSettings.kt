package com.github.xima_formcycle_entwicklerkreis.fc.plugin.codbi.logic.guard

import com.github.xima_formcycle_entwicklerkreis.fc.plugin.codbi.logic.CodbiEntities
import org.slf4j.LoggerFactory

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
    /**
     * Independent honeypot failure-alert configuration. It mirrors the Friendly Captcha alert fields
     * ([alertEnabled] … [alertBody]) but is evaluated only for `HONEYPOT` blocks and is switched,
     * measured and throttled separately.
     */
    val honeypotAlertEnabled: Boolean = false,
    val honeypotAlertThreshold: Int = 0,
    val honeypotAlertWindowMinutes: Int = 60,
    val honeypotAlertTo: String = "",
    val honeypotAlertFrom: String = "",
    val honeypotAlertSubject: String = "",
    val honeypotAlertBody: String = "",
    /**
     * Friendly Captcha sitekey configured on this layer (empty = inherit the next layer: system row,
     * then the deployment plugin property).
     */
    val captchaSitekey: String = "",
    /**
     * Friendly Captcha secret configured on this layer (empty = inherit the next layer: system row,
     * then the deployment plugin property). Never rendered to a visitor.
     */
    val captchaSecret: String = "",
    /** Corner the widget is pinned to (`TOP_LEFT`, `TOP_RIGHT`, `BOTTOM_LEFT`, `BOTTOM_RIGHT`). */
    val captchaCorner: String = "BOTTOM_RIGHT",
    /** Widget entrance animation (CSS keyframe list) in light mode. */
    val captchaWidgetAnimation: String = "",
    /** Widget entrance animation (CSS keyframe list) in dark mode. */
    val captchaWidgetDarkAnimation: String = "",
    /** Custom widget stylesheet in light mode (CodBi CSS dialect, decoded client-side). */
    val captchaWidgetCss: String = "",
    /** Custom widget stylesheet in dark mode (CodBi CSS dialect, decoded client-side). */
    val captchaWidgetDarkCss: String = "",
) {

  /** Whether a usable alert configuration is present. */
  val alertConfigured: Boolean
    get() = alertEnabled && alertThreshold > 0 && alertTo.isNotBlank()

  /**
   * Whether a usable **honeypot** alert configuration is present. Deliberately independent of
   * [alertConfigured], so the honeypot can alert even when the Friendly Captcha alert is off (and
   * vice versa).
   */
  val honeypotAlertConfigured: Boolean
    get() = honeypotAlertEnabled && honeypotAlertThreshold > 0 && honeypotAlertTo.isNotBlank()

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
   * Whether the Friendly Captcha module protects this form, evaluated from this settings layer.
   *
   * The module switch is an **absolute kill switch** — the config page promises "if the option is
   * off, no form is checked and the widget is not embedded". It therefore wins over a per-form
   * `ON` switch and over any scope that would otherwise protect: [`captchaEnabled`] is checked
   * before [GuardianScopeResolver.isProtected]. Only a per-form `OFF`/scope decision can further
   * narrow the result, never widen it past the module switch.
   */
  fun captchaProtectedByModule(
      guardSwitch: GuardianScopeResolver.GuardSwitch,
      published: Boolean,
  ): Boolean =
      captchaEnabled &&
          GuardianScopeResolver().isProtected(guardSwitch, captchaProtectionScope, published)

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

  private val log = LoggerFactory.getLogger(GuardianSettingsResolver::class.java)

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
      // The render config on a frontend does not reliably expose the mandant id. The pushed settings
      // are the only source there, so still consult the shared source (a single-mandant frontend is
      // matched unambiguously); with an EMF present (master) this resolves to `null` as before.
      return fallbackFromSharedSource(clientId)
    }
    val emf = CodbiEntities.entityManagerFactory
    if (emf == null || !emf.isOpen) {
      // No CodBi EMF (a frontend never gets `onDatabaseReady`) or a factory closed by a previous
      // plugin instance (hot redeploy). Preferred source then is the shared database itself, read
      // through FORMCYCLE's own EntityManager — no transport, no master URL, no token.
      val fromDb = GuardianSettingsDbFallback.load(clientId)
      if (fromDb != null) {
        return fromDb
      }
      if (emf != null) {
        log.info("[Guardian][diag] CodBi EMF is closed — using the shared settings source instead")
      }
      return fallbackFromSharedSource(clientId)
    }
    val em = emf.createEntityManager()
    try {
      // Mandant row first; when the mandant has no explicit row, fall back to the system-wide
      // default row (mandant_id = 0). Saving the mandant page creates an explicit override.
      val ownRow = em.find(CodbiGuardianSettings::class.java, clientId)
      // The system-wide row is read as well (not only as a fallback row) so the CREDENTIALS can be
      // inherited FIELD BY FIELD: mandant value > system value > deployment plugin property. A
      // mandant row that exists but leaves the sitekey/secret empty therefore still uses the
      // system-wide credentials instead of falling back to the plugin property.
      val systemRow =
          if (clientId > 0L && clientId != SYSTEM_ROW_ID) {
            em.find(CodbiGuardianSettings::class.java, SYSTEM_ROW_ID)
          } else {
            null
          }
      val row = ownRow ?: systemRow
      if (row == null) {
        return GuardianSettings()
      }
      val effective = row.toGuardianSettings()
      val system = systemRow?.toGuardianSettings()
      if (ownRow == null || system == null) {
        return effective
      }
      return effective.copy(
          captchaSitekey = effective.captchaSitekey.ifBlank { system.captchaSitekey },
          captchaSecret = effective.captchaSecret.ifBlank { system.captchaSecret },
      )
    } catch (_: Exception) {
      // A read failure on the plugin EMF: try the same row through FORMCYCLE's EntityManager, then the
      // master-pushed settings, then the pull transport.
      GuardianSettingsDbFallback.load(clientId)?.let {
        return it
      }
      return fallbackFromSharedSource(clientId)
    } finally {
      em.close()
    }
  }

  /**
   * On a **frontend** server (no CodBi EMF), returns the settings pushed/pulled from the master. On a
   * master this returns `null` — a master with no EMF yet must not fetch from itself.
   */
  private fun fallbackFromSharedSource(clientId: Long?): GuardianSettings? {
    // The pull transport is the only shared-source channel (a no-op unless a master URL is
    // configured). Deliberately NOT gated on isFrontendServer(): on a frontend the EMF is null and
    // this is the only source.
    val fetched = GuardianRemoteSettings.fetch(clientId)
    if (fetched != null) {
      log.info(
          "[Guardian][diag] settings served from pull transport (client={}, captchaEnabled={})",
          clientId,
          fetched.captchaEnabled)
    }
    return fetched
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
          // The entity fields are nullable because a pre-existing row can carry NULL after the
          // column migration; apply the column defaults here, so the value object stays non-null.
          honeypotAlertEnabled = honeypotAlertEnabled ?: false,
          honeypotAlertThreshold = honeypotAlertThreshold ?: 0,
          honeypotAlertWindowMinutes =
              (honeypotAlertWindowMinutes ?: 60).takeIf { it > 0 } ?: 60,
          honeypotAlertTo = honeypotAlertTo.orEmpty().trim(),
          honeypotAlertFrom = honeypotAlertFrom.orEmpty().trim(),
          honeypotAlertSubject = honeypotAlertSubject.orEmpty().trim(),
          honeypotAlertBody = honeypotAlertBody.orEmpty(),
          captchaSitekey = captchaSitekey.orEmpty().trim(),
          captchaSecret = captchaSecret.orEmpty().trim(),
          captchaCorner = captchaCorner.orEmpty().ifBlank { "BOTTOM_RIGHT" },
          captchaWidgetAnimation = captchaWidgetAnimation.orEmpty(),
          captchaWidgetDarkAnimation = captchaWidgetDarkAnimation.orEmpty(),
          captchaWidgetCss = captchaWidgetCss.orEmpty(),
          captchaWidgetDarkCss = captchaWidgetDarkCss.orEmpty(),
      )
}