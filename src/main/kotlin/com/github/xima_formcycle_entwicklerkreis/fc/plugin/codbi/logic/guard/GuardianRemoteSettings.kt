package com.github.xima_formcycle_entwicklerkreis.fc.plugin.codbi.logic.guard

import com.google.gson.JsonObject
import com.google.gson.JsonParser
import de.xima.fc.api.APIProvider
import java.net.HttpURLConnection
import java.net.URI
import java.net.URLEncoder
import java.nio.charset.StandardCharsets.UTF_8
import java.util.concurrent.ConcurrentHashMap
import org.slf4j.LoggerFactory

/**
 * Frontend-side fetcher for the Guardian settings served by the **master** ([GuardianSettingsServletAction]).
 *
 * A FORMCYCLE frontend (REMOTE) server may not run the CodBi `IPluginEntities` migration, so it has no
 * `EntityManagerFactory` and cannot read the shared `codbi_guardian_settings` row
 * ([GuardianSettingsResolver] returns `null` there, which is the `settingsFound=false` case). This
 * object fetches the resolved settings from the master over the existing TLS link and caches them
 * briefly (one HTTP call per client per [CACHE_TTL_MS]), so the render and submission paths work on
 * the frontend exactly as on the master — for both the Friendly Captcha and the honeypot module.
 *
 * **Transport configuration (no per-server token needed):**
 * - The **master URL** cannot be derived from any FORMCYCLE API, so it is resolved in this order:
 *   plugin property `Guardian_MasterUrl` → bundled classpath resource `guardian-transport.properties`
 *   (`master.url=…`) → JVM system property `de.xima.fc.plugin.codbi.guardian.master_url`. The bundled
 *   resource is part of the plugin jar, so deploying the same artifact to master and frontend carries
 *   the value automatically.
 * - The **token** is FORMCYCLE's own **frontend-server token** (`FrontendServer.getFstoken()`), which the
 *   frontend already knows via `APIProvider.SETTINGS.getFServer()` and the master knows for every
 *   registered frontend server — a built-in shared secret, so nothing has to be configured. A
 *   `Guardian_SyncToken` / `sync.token` / `-D…sync_token` may still be supplied and takes precedence.
 *
 * The cache stores the fully parsed [GuardianSettings] (including the secret) in memory only. A failed
 * fetch is cached as `null` for the same short interval to avoid hammering the master.
 *
 * @since 1.2.0
 */
object GuardianRemoteSettings {

  private const val CACHE_TTL_MS: Long = 60_000L
  private const val CONNECT_TIMEOUT_MS: Int = 5_000
  private const val READ_TIMEOUT_MS: Int = 5_000

  private const val TRANSPORT_RESOURCE =
      "/com/github/xima_formcycle_entwicklerkreis/fc/plugin/codbi/guardian-transport.properties"
  private const val KEY_MASTER_URL = "master.url"
  private const val KEY_SYNC_TOKEN = "sync.token"

  /** FORMCYCLE `MsProperties` scope key for system-wide (not per-mandant) properties. */
  private const val MS_SCOPE_SYSTEM = "system"

  /** FORMCYCLE system-property key holding the master base URL (one value per installation). */
  const val MS_KEY_MASTER_URL: String = "codbi.guardian.master.url"

  /** Optional FORMCYCLE system-property key holding an explicit shared token. */
  const val MS_KEY_SYNC_TOKEN: String = "codbi.guardian.sync.token"

  private data class Cached(val checkedAt: Long, val settings: GuardianSettings?)

  private val cache = ConcurrentHashMap<Long, Cached>()
  private val log = LoggerFactory.getLogger(GuardianRemoteSettings::class.java)
  private val skipLogged = java.util.concurrent.atomic.AtomicBoolean(false)

  /**
   * Returns the Guardian settings for [clientId], fetching them from the master when this server has
   * no local database. Returns `null` when no master URL can be resolved, when the fetch fails, or
   * when the master has no row for the client.
   */
  fun fetch(clientId: Long?): GuardianSettings? {
    if (clientId == null || clientId <= 0L) {
      return null
    }
    val credentials = GuardianConfigProvider.current
    val base = resolveBase(credentials)
    val token = resolveToken(credentials)
    if (base.isEmpty() || token.isEmpty()) {
      if (skipLogged.compareAndSet(false, true)) {
        // DEBUG: the pull transport is only a fallback now — the master pushes the settings, so this
        // is the normal case and must not clutter the log at INFO.
        log.debug(
            "[Guardian][diag] remote settings fetch skipped (masterUrlConfigured={}, " +
                "tokenConfigured={}) — set the FORMCYCLE system property {} on the master (or plugin " +
                "property Guardian_MasterUrl), or -D{} on this frontend server",
            base.isNotEmpty(),
            token.isNotEmpty(),
            MS_KEY_MASTER_URL,
            GuardianCredentialResolver.PROP_MASTER_URL)
      }
      return null
    }
    val now = System.currentTimeMillis()
    cache[clientId]?.let { cached ->
      if (now - cached.checkedAt <= CACHE_TTL_MS) {
        return cached.settings
      }
    }
    log.info("[Guardian][diag] fetching remote settings from {} for client {}", base, clientId)
    val settings =
        runCatching { request(base, token, clientId) }
            .getOrElse {
              log.warn(
                  "[Guardian] remote settings fetch failed for client {}: {}", clientId, it.message)
              null
            }
    log.info(
        "[Guardian][diag] remote settings {} for client {}",
        if (settings != null) "resolved" else "not found/unreachable",
        clientId)
    cache[clientId] = Cached(now, settings)
    return settings
  }

  /**
   * Master base URL. Resolution order (highest first):
   * 1. plugin property `Guardian_MasterUrl` (per-server override),
   * 2. the **FORMCYCLE system property** `codbi.guardian.master.url` (from `MsProperties`, stored in
   *    the shared DB — set once per installation, readable by master and frontend, not hardcoded in
   *    the distributed jar),
   * 3. the bundled `guardian-transport.properties` (backup, normally empty),
   * 4. JVM system property `-D…master_url`.
   */
  internal fun resolveBase(credentials: GuardianCredentials): String =
      credentials.masterUrl
          .trim()
          .trimEnd('/')
          .ifBlank { systemPropertyValue(MS_KEY_MASTER_URL) }
          .ifBlank { classpathValue(KEY_MASTER_URL) }
          .ifBlank { System.getProperty(GuardianCredentialResolver.PROP_MASTER_URL, "").trim() }
          .trimEnd('/')

  /**
   * Authentication token. Because the frontend already knows its own FORMCYCLE frontend-server token
   * (`fstoken`) and no configuration is required, that is the default. An explicit token (plugin
   * property / system property / classpath / `-D`) may still be supplied and wins.
   */
  internal fun resolveToken(credentials: GuardianCredentials): String =
      credentials.syncToken
          .trim()
          .ifBlank { systemPropertyValue(MS_KEY_SYNC_TOKEN) }
          .ifBlank { classpathValue(KEY_SYNC_TOKEN) }
          .ifBlank { System.getProperty(GuardianCredentialResolver.PROP_SYNC_TOKEN, "").trim() }
          .ifBlank { frontendFstoken() }

  /**
   * Reads a FORMCYCLE system property (`MsProperties`, scope `system`) from the shared DB. Works on a
   * frontend server too because it goes through FORMCYCLE's own handler/DB layer, not CodBi's EMF.
   */
  internal fun systemPropertyValue(key: String): String =
      runCatching {
            APIProvider.MS_PROPERTIES.getByKey(MS_SCOPE_SYSTEM, key).orElse(null)?.toString()?.trim()
                .orEmpty()
          }
          .getOrDefault("")

  /** This server's own `FrontendServer.fstoken`, or `""` on a master / when unavailable. */
  internal fun frontendFstoken(): String =
      runCatching { APIProvider.SETTINGS.getFServer()?.fstoken.orEmpty().trim() }.getOrDefault("")

  /** Reads a value from the bundled `guardian-transport.properties` classpath resource. */
  internal fun classpathValue(key: String): String =
      runCatching {
            GuardianRemoteSettings::class.java
                .getResourceAsStream(TRANSPORT_RESOURCE)
                ?.use { stream ->
                  java.util.Properties()
                      .apply { load(stream) }
                      .getProperty(key)
                      ?.trim()
                }
          }
          .getOrNull()
          .orEmpty()

  /** Performs the HTTP GET against the master endpoint and parses the JSON response. */
  private fun request(base: String, token: String, clientId: Long): GuardianSettings? {
    val url =
        "$base/plugin?name=${GuardianSettingsServletAction.SERVLET_ACTION_NAME}" +
            "&client=$clientId&token=${URLEncoder.encode(token, UTF_8.name())}"
    val connection = URI(url).toURL().openConnection() as HttpURLConnection
    try {
      connection.requestMethod = "GET"
      connection.connectTimeout = CONNECT_TIMEOUT_MS
      connection.readTimeout = READ_TIMEOUT_MS
      connection.setRequestProperty("Accept", "application/json")
      val status = connection.responseCode
      val stream = if (status in 200..299) connection.inputStream else connection.errorStream
      val body = stream?.bufferedReader(UTF_8)?.use { it.readText() }
      if (status !in 200..299 || body.isNullOrBlank()) {
        log.warn("[Guardian] master settings endpoint returned HTTP {} for client {}", status, clientId)
        return null
      }
      val root = JsonParser.parseString(body).asJsonObject
      if (root.get("found")?.takeUnless { it.isJsonNull }?.asBoolean != true) {
        return null
      }
      val json = root.getAsJsonObject("settings") ?: return null
      return parse(json)
    } finally {
      connection.disconnect()
    }
  }

  /** Maps the master JSON back to the immutable [GuardianSettings] value object. */
  private fun parse(json: JsonObject): GuardianSettings =
      GuardianSettings(
          captchaEnabled = json.bool("captchaEnabled", true),
          captchaScope = json.str("captchaScope", "ALL"),
          captchaSkipMaster = json.bool("captchaSkipMaster", true),
          captchaSitekey = json.str("captchaSitekey"),
          captchaSecret = json.str("captchaSecret"),
          captchaCorner = json.str("captchaCorner", "BOTTOM_RIGHT"),
          captchaWidgetAnimation = json.str("captchaWidgetAnimation"),
          captchaWidgetDarkAnimation = json.str("captchaWidgetDarkAnimation"),
          captchaWidgetCss = json.str("captchaWidgetCss"),
          captchaWidgetDarkCss = json.str("captchaWidgetDarkCss"),
          honeypotEnabled = json.bool("honeypotEnabled", false),
          honeypotScope = json.str("honeypotScope", "ALL"),
          honeypotSkipMaster = json.bool("honeypotSkipMaster", true),
          honeypotFieldCount = json.int("honeypotFieldCount", 2),
          honeypotRandom = json.bool("honeypotRandom", false),
          honeypotMin = json.int("honeypotMin", 1),
          honeypotMax = json.int("honeypotMax", 4),
          honeypotAlertEnabled = json.bool("honeypotAlertEnabled", false),
          honeypotAlertThreshold = json.int("honeypotAlertThreshold", 0),
          honeypotAlertWindowMinutes = json.int("honeypotAlertWindowMinutes", 60),
          honeypotAlertTo = json.str("honeypotAlertTo"),
          honeypotAlertFrom = json.str("honeypotAlertFrom"),
          honeypotAlertSubject = json.str("honeypotAlertSubject"),
          honeypotAlertBody = json.str("honeypotAlertBody"))

  private fun JsonObject.str(name: String, default: String = ""): String =
      get(name)?.takeUnless { it.isJsonNull }?.asString ?: default

  private fun JsonObject.bool(name: String, default: Boolean = false): Boolean =
      get(name)?.takeUnless { it.isJsonNull }?.asBoolean ?: default

  private fun JsonObject.int(name: String, default: Int = 0): Int =
      get(name)?.takeUnless { it.isJsonNull }?.asInt ?: default
}
