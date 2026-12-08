package com.github.xima_formcycle_entwicklerkreis.fc.plugin.codbi.logic.guard

import com.github.xima_formcycle_entwicklerkreis.fc.plugin.codbi.logic.mirror.MirrorFormAccess
import java.util.concurrent.ConcurrentHashMap
import org.slf4j.LoggerFactory

/**
 * Reads the Guardian settings **directly from the database** through FORMCYCLE's own
 * `EntityManager` ([de.xima.fc.jpa.context.EntityContextFactory]) instead of through the CodBi
 * plugin `EntityManagerFactory`.
 *
 * Why this exists: `CodBiEntities.entityManagerFactory` is only handed to the plugin in
 * `IPluginEntities.onDatabaseReady`, which a frontend server never calls — so on a frontend the
 * plugin has no EMF even though the `codbi_guardian_settings` table is right there in the shared
 * FORMCYCLE database. A plain native `SELECT` through the FORMCYCLE EntityManager works on **both**
 * servers and needs no transport at all (no pushed settings, no master URL, no token).
 *
 * This is the same access path the Local API Doc / BayVIS servlets use. The values are read with
 * native SQL (the plugin entity is not registered in FORMCYCLE's persistence unit), so the column
 * names mirror [`CodbiGuardianSettings`]; nothing is encrypted at rest, the secret is stored as text.
 *
 * A short cache (15 s) keeps the cost off the form-render hot path while still reacting quickly to
 * configuration changes.
 *
 * @since 1.2.0
 */
object GuardianSettingsDbFallback {

  /** How long a resolved row is reused before the database is asked again. */
  private const val CACHE_TTL_MS: Long = 15_000L

  private val log = LoggerFactory.getLogger(GuardianSettingsDbFallback::class.java)

  private data class Entry(val at: Long, val settings: GuardianSettings?)

  private val cache = ConcurrentHashMap<Long, Entry>()

  /**
   * Column list in the exact order [rowToSettings] expects. Kept explicit (no `SELECT *`) so a future
   * column addition cannot silently shift the mapping.
   */
  private const val COLUMNS =
      "captcha_enabled, captcha_scope, captcha_skip_master, honeypot_enabled, honeypot_scope, " +
          "honeypot_skip_master, honeypot_field_count, " +
          "honeypot_random, honeypot_min, honeypot_max, captcha_sitekey, captcha_secret, " +
          "captcha_corner, captcha_widget_animation, captcha_widget_dark_animation, " +
          "captcha_widget_css, captcha_widget_dark_css, honeypot_alert_enabled, " +
          "honeypot_alert_threshold, honeypot_alert_window_minutes, honeypot_alert_to, " +
          "honeypot_alert_from, honeypot_alert_subject, honeypot_alert_body"

  /**
   * Resolves the settings for [clientId] from the database. Returns `null` when the database cannot be
   * reached or has no row for the client — callers then continue with their other sources.
   */
  fun load(clientId: Long?): GuardianSettings? {
    if (clientId == null || clientId <= 0L) {
      return null
    }
    val now = System.currentTimeMillis()
    cache[clientId]?.let { cached ->
      if (now - cached.at <= CACHE_TTL_MS) {
        return cached.settings
      }
    }
    val settings =
        runCatching { read(clientId) }
            .onFailure {
              log.info("[Guardian][diag] database read of the settings failed: {}", it.toString())
            }
            .getOrNull()
    cache[clientId] = Entry(now, settings)
    if (settings != null) {
      log.info(
          "[Guardian][diag] settings served from the database (client={}, captchaEnabled={}, " +
              "captchaScope={}, honeypotEnabled={})",
          clientId,
          settings.captchaEnabled,
          settings.captchaScope,
          settings.honeypotEnabled)
    }
    return settings
  }

  /** Drops the cached row (e.g. right after the settings page was saved). */
  fun invalidate(clientId: Long? = null) {
    if (clientId == null) {
      cache.clear()
    } else {
      cache.remove(clientId)
    }
  }

  private fun read(clientId: Long): GuardianSettings? {
    val userContext = MirrorFormAccess.systemContext() ?: return null
    val factoryClass = Class.forName("de.xima.fc.jpa.context.EntityContextFactory")
    val ucClass = Class.forName("de.xima.fc.user.UserContext")
    val entityContext =
        factoryClass.getMethod("newEntityContext", ucClass).invoke(null, userContext) ?: return null
    try {
      val em = entityContext.javaClass.getMethod("getEm").invoke(entityContext) ?: return null
      val ownRow = queryRow(em, clientId)
      // The system-wide row (mandant_id = 0) supplies sitekey/secret when the mandant leaves them empty
      // — the same inheritance the plugin EMF path applies.
      val systemRow = if (clientId != GuardianSettingsResolver.SYSTEM_ROW_ID) {
        queryRow(em, GuardianSettingsResolver.SYSTEM_ROW_ID)
      } else {
        null
      }
      val row = ownRow ?: systemRow ?: return null
      if (ownRow == null || systemRow == null) {
        return row
      }
      return row.copy(
          captchaSitekey = row.captchaSitekey.ifBlank { systemRow.captchaSitekey },
          captchaSecret = row.captchaSecret.ifBlank { systemRow.captchaSecret })
    } finally {
      runCatching { entityContext.javaClass.getMethod("close").invoke(entityContext) }
    }
  }

  /** Runs the native query for one mandant id and maps the single row, or `null` when absent. */
  private fun queryRow(em: Any, mandantId: Long): GuardianSettings? {
    // `mandantId` is a Long from our own code — interpolating it is safe and avoids reflective
    // parameter binding differences between JPA providers.
    val sql = "SELECT $COLUMNS FROM codbi_guardian_settings WHERE mandant_id = $mandantId"
    val query = em.javaClass.getMethod("createNativeQuery", String::class.java).invoke(em, sql)
    @Suppress("UNCHECKED_CAST")
    val rows = query.javaClass.getMethod("getResultList").invoke(query) as? List<*> ?: return null
    val first = rows.firstOrNull() ?: return null
    val values: List<Any?> =
        when (first) {
          is Array<*> -> first.toList()
          is List<*> -> first
          else -> listOf(first)
        }
    if (values.size < 24) {
      return null
    }
    return rowToSettings(values)
  }

  /** Maps the 24 selected columns to the immutable value object. */
  private fun rowToSettings(values: List<Any?>): GuardianSettings =
      GuardianSettings(
          captchaEnabled = boolOf(values[0], default = true),
          captchaScope = stringOf(values[1], "ALL"),
          captchaSkipMaster = boolOf(values[2], default = true),
          honeypotEnabled = boolOf(values[3], default = false),
          honeypotScope = stringOf(values[4], "ALL"),
          honeypotSkipMaster = boolOf(values[5], default = true),
          honeypotFieldCount = intOf(values[6], 2),
          honeypotRandom = boolOf(values[7], default = false),
          honeypotMin = intOf(values[8], 1),
          honeypotMax = intOf(values[9], 4),
          captchaSitekey = stringOf(values[10], ""),
          captchaSecret = stringOf(values[11], ""),
          captchaCorner = stringOf(values[12], "BOTTOM_RIGHT"),
          captchaWidgetAnimation = stringOf(values[13], ""),
          captchaWidgetDarkAnimation = stringOf(values[14], ""),
          captchaWidgetCss = stringOf(values[15], ""),
          captchaWidgetDarkCss = stringOf(values[16], ""),
          honeypotAlertEnabled = boolOf(values[17], default = false),
          honeypotAlertThreshold = intOf(values[18], 0),
          honeypotAlertWindowMinutes = intOf(values[19], 60),
          honeypotAlertTo = stringOf(values[20], ""),
          honeypotAlertFrom = stringOf(values[21], ""),
          honeypotAlertSubject = stringOf(values[22], ""),
          honeypotAlertBody = stringOf(values[23], ""))

  private fun stringOf(value: Any?, default: String): String =
      (value as? String)?.trim()?.ifBlank { default } ?: default

  private fun intOf(value: Any?, default: Int): Int =
      when (value) {
        is Number -> value.toInt()
        is String -> value.trim().toIntOrNull() ?: default
        else -> default
      }

  /** Tolerates every Boolean representation the supported databases return (bit, int, varchar). */
  private fun boolOf(value: Any?, default: Boolean): Boolean =
      when (value) {
        is Boolean -> value
        is Number -> value.toInt() != 0
        is String ->
            when (value.trim().lowercase()) {
              "1",
              "true",
              "t",
              "y",
              "yes" -> true
              "0",
              "false",
              "f",
              "n",
              "no" -> false
              else -> default
            }
        else -> default
      }
}
