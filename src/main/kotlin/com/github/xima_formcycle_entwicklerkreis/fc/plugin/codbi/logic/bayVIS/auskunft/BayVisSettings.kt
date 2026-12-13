package com.github.xima_formcycle_entwicklerkreis.fc.plugin.codbi.logic.bayVIS.auskunft

import com.github.xima_formcycle_entwicklerkreis.fc.plugin.codbi.logic.cb.CodbiSettingsStore
import de.xima.fc.interfaces.plugin.param.servlet.IPluginServletActionParams
import java.util.Properties

/**
 * Resolves the BayVIS configuration for **CodBi → Verzeichnisse → BayVIS**.
 *
 * The values are tenant-specific since 1.4.0. Resolution order per key (first non-blank value wins):
 * 1. the mandant's own `codbi_setting` row (`mandant_id = <tenant>`),
 * 2. the system-wide row (`mandant_id = 0`) written from the system scope of the config page,
 * 3. the deployment plugin property remembered from `initialize(...)` ([remember]),
 * 4. the hard-coded default passed in by the servlet (see `DEFAULT_*` below).
 *
 * Every servlet re-resolves its settings at the start of `execute(...)` via [resolve], so a saved
 * configuration applies without a restart. When no mandant can be determined for a request
 * ([resolveMandantId] returns `0`), the effective values are the system/plugin defaults — the same
 * behaviour as before the tenant-specific feature existed.
 *
 * @since 1.4.0
 */
internal object BayVisSettings {

  /** Plugin property / setting key: BayVIS API username. */
  const val USERNAME_KEY: String = "BayVIS_Benutzername"

  /** Plugin property / setting key: BayVIS API password. */
  const val PASSWORD_KEY: String = "BayVIS_Passwort"

  /** Plugin property / setting key: hours between fresh upstream requests. */
  const val UPDATE_CYCLE_KEY: String = "BayVIS_UpdateCycle"

  /** Plugin property / setting key: maximum number of cached resource responses. */
  const val CACHE_SIZE_KEY: String = "BayVIS_CacheSize"

  /** Plugin property / setting key: endpoint override for the contact-details servlet. */
  const val ENDPOINT_ANSPRECHPARTNERDETAILS: String = "BayVIS_EP_Ansprechpartnerdetails"

  /** Plugin property / setting key: endpoint override for the contact-directory servlet. */
  const val ENDPOINT_ANSPRECHPARTNERVERZEICHNIS: String = "BayVIS_EP_Ansprechpartnerverzeichnis"

  /** Plugin property / setting key: endpoint override for the authority-details servlet. */
  const val ENDPOINT_BEHOERDENDETAILS: String = "BayVIS_EP_Behoerdendetails"

  /** Plugin property / setting key: endpoint override for the authority-directory servlet. */
  const val ENDPOINT_BEHOERDENVERZEICHNIS: String = "BayVIS_EP_Behoerdenverzeichnis"

  /** Plugin property / setting key: endpoint override for the building-details servlet. */
  const val ENDPOINT_GEBAEUDEDETAILS: String = "BayVIS_EP_Gebaeudedetails"

  /** Plugin property / setting key: base URL override for the generic resource servlet. */
  const val ENDPOINT_RESSOURCEN: String = "BayVIS_EP_Ressourcen"

  /** Default hours between fresh upstream requests when nothing is configured. */
  const val DEFAULT_UPDATE_CYCLE_HOURS: Int = 18

  /** Default cache ceiling of the resource servlet when nothing is configured. */
  const val DEFAULT_CACHE_SIZE: Int = 256

  /** Default endpoint of the contact-details servlet. */
  const val DEFAULT_URL_ANSPRECHPARTNERDETAILS: String =
      "https://www.bayernportal-webservices.bayern.de/rest/allgemein/v3/ansprechpartner/"

  /** Default endpoint of the contact-directory servlet. */
  const val DEFAULT_URL_ANSPRECHPARTNERVERZEICHNIS: String =
      "https://www.bayernportal-webservices.bayern.de/rest/allgemein/v3/ansprechpartner"

  /** Default endpoint of the authority-details servlet. */
  const val DEFAULT_URL_BEHOERDENDETAILS: String =
      "https://www.bayernportal-webservices.bayern.de/rest/allgemein/v3/behoerden/"

  /** Default endpoint of the authority-directory servlet. */
  const val DEFAULT_URL_BEHOERDENVERZEICHNIS: String =
      "https://www.bayernportal-webservices.bayern.de/rest/allgemein/v3/behoerden"

  /** Default endpoint of the building-details servlet. */
  const val DEFAULT_URL_GEBAEUDEDETAILS: String =
      "https://www.bayernportal-webservices.bayern.de/rest/allgemein/v3/behoerden/"

  /** Default base URL of the generic resource servlet. */
  const val DEFAULT_URL_RESSOURCEN: String =
      "https://www.bayernportal-webservices.bayern.de/rest/allgemein/v3"

  /** Prefix shared by every BayVIS setting key. */
  private const val SETTING_PREFIX: String = "BayVIS_"

  /** The system-wide owner id, mirroring [CodbiSettingsStore.SYSTEM_MANDANT_ID]. */
  private const val SYSTEM_MANDANT_ID: Long = CodbiSettingsStore.SYSTEM_MANDANT_ID

  /** Deployment plugin properties, captured once in `initialize(...)` of any BayVIS servlet. */
  @Volatile private var pluginProperties: Properties? = null

  /**
   * Remembers the deployment plugin properties as the fallback layer below the database rows.
   * Called from every BayVIS servlet's `initialize(...)`; all of them pass the same property set.
   */
  fun remember(properties: Properties?) {
    if (properties != null) {
      pluginProperties = properties
    }
  }

  /** All stored `BayVIS_*` rows of [mandantId] (one database round-trip). */
  fun storedRows(mandantId: Long): Map<String, String?> =
      CodbiSettingsStore.withPrefix(mandantId, SETTING_PREFIX)

  /** The stored value of one key of [mandantId], or `null` when no row exists. */
  fun storedValue(mandantId: Long, key: String): String? =
      CodbiSettingsStore.get(mandantId, key)

  /** The deployment plugin property of one key, or `null` when it is unset/blank. */
  fun pluginValue(key: String): String? = pluginProperties?.getProperty(key)?.takeIf { it.isNotBlank() }

  /**
   * Resolves the request mandant id, best effort: the backend plugin client, then `clientId`, then
   * the user's mandant, then a `getMandant()` accessor on the params — or `0` when none is known.
   */
  fun resolveMandantId(params: IPluginServletActionParams): Long {
    val direct = runCatching { params.pluginClient }.getOrNull()
    val directId =
        direct?.let { m ->
          runCatching { m.javaClass.getMethod("getId").invoke(m) as? Number }?.getOrNull()?.toLong()
        }
    if (directId != null && directId > 0L) return directId
    val clientId = runCatching { params.clientId }.getOrNull()
    if (clientId != null && clientId > 0L) return clientId
    val benutzerMandant = runCatching {
      val benutzer = params.benutzer
      val m = benutzer.javaClass.getMethod("getMandant").invoke(benutzer)
      m.javaClass.getMethod("getId").invoke(m) as? Number
    }.getOrNull()?.toLong()
    if (benutzerMandant != null && benutzerMandant > 0L) return benutzerMandant
    val paramsMandant = runCatching {
      params.javaClass.getMethod("getMandant")
          .let { it.invoke(params) }
          ?.let { m -> m.javaClass.getMethod("getId").invoke(m) as? Number }
    }.getOrNull()?.toLong()
    if (paramsMandant != null && paramsMandant > 0L) return paramsMandant
    return 0L
  }

  /** Tenant row → system row → plugin property → `null`. */
  private fun effectiveIn(
      key: String,
      tenantRows: Map<String, String?>,
      systemRows: Map<String, String?>
  ): String? =
      tenantRows[key]?.takeIf { it.isNotBlank() }
          ?: systemRows[key]?.takeIf { it.isNotBlank() }
          ?: pluginValue(key)

  /** Effective value of [key] for [mandantId] (tenant → system → plugin property). */
  fun effectiveValue(key: String, mandantId: Long): String? {
    val systemRows = storedRows(SYSTEM_MANDANT_ID)
    val tenantRows = if (mandantId > 0L) storedRows(mandantId) else emptyMap()
    return effectiveIn(key, tenantRows, systemRows)
  }

  /**
   * Effective update cycle in hours. Also used by the holidays endpoint
   * (`CodBi_Holidays_FeiertageDE`), which shares the `BayVIS_UpdateCycle` key.
   */
  fun updateCycleHours(mandantId: Long = SYSTEM_MANDANT_ID): Int =
      effectiveValue(UPDATE_CYCLE_KEY, mandantId)?.trim()?.toIntOrNull()?.takeIf { it > 0 }
          ?: DEFAULT_UPDATE_CYCLE_HOURS

  /**
   * A fully resolved BayVIS configuration for [mandantId].
   *
   * [fingerprint] changes whenever the mandant or any effective value changes, so a servlet can
   * detect a configuration change with a single string comparison and drop its cache only then.
   * The mandant id is part of the fingerprint because the servlets are singletons whose cache is
   * shared across mandants: switching mandants invalidates the cache so no other tenant's data is
   * ever served.
   */
  data class Resolved(
      val username: String?,
      val password: String?,
      val updateCycleHours: Int,
      val cacheSize: Int,
      val endpoint: String,
      val fingerprint: String
  )

  /**
   * Resolves every BayVIS setting for a servlet whose endpoint override is [endpointProperty] and
   * whose built-in endpoint is [defaultEndpoint].
   */
  fun resolve(
      endpointProperty: String,
      defaultEndpoint: String,
      mandantId: Long = SYSTEM_MANDANT_ID
  ): Resolved {
    val systemRows = storedRows(SYSTEM_MANDANT_ID)
    val tenantRows = if (mandantId > 0L) storedRows(mandantId) else emptyMap()

    val username =
        effectiveIn(USERNAME_KEY, tenantRows, systemRows)?.trim()?.takeIf { it.isNotEmpty() }
    // Credentials are not trimmed: a password may legitimately contain spaces.
    val password = effectiveIn(PASSWORD_KEY, tenantRows, systemRows)?.takeIf { it.isNotEmpty() }
    val updateCycle =
        effectiveIn(UPDATE_CYCLE_KEY, tenantRows, systemRows)?.trim()?.toIntOrNull()
                ?.takeIf { it > 0 }
            ?: DEFAULT_UPDATE_CYCLE_HOURS
    val cacheSize =
        effectiveIn(CACHE_SIZE_KEY, tenantRows, systemRows)?.trim()?.toIntOrNull()
                ?.takeIf { it > 0 }
            ?: DEFAULT_CACHE_SIZE
    val endpoint =
        effectiveIn(endpointProperty, tenantRows, systemRows)?.trim()?.takeIf { it.isNotEmpty() }
            ?: defaultEndpoint

    val fingerprint =
        listOf(
                mandantId.toString(),
                username.orEmpty(),
                password.orEmpty(),
                updateCycle.toString(),
                cacheSize.toString(),
                endpoint)
            .joinToString(separator = "\u0000")

    return Resolved(
        username = username,
        password = password,
        updateCycleHours = updateCycle,
        cacheSize = cacheSize,
        endpoint = endpoint,
        fingerprint = fingerprint)
  }
}
