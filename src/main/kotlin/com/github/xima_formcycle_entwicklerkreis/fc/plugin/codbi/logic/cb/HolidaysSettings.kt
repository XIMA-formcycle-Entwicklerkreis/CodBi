package com.github.xima_formcycle_entwicklerkreis.fc.plugin.codbi.logic.cb

import com.github.xima_formcycle_entwicklerkreis.fc.plugin.codbi.plugin.CodbiFormResourcesPlugin
import de.xima.fc.interfaces.plugin.param.servlet.IPluginServletActionParams

/**
 * Resolves the German holiday-API endpoint for **CodBi → Verzeichnisse → Feiertage**.
 *
 * Resolution order (first non-blank value wins):
 * 1. the mandant's own `codbi_setting` row (`mandant_id = <tenant>`),
 * 2. the system-wide row (`mandant_id = 0`) written from the system scope of the config page,
 * 3. the deployment plugin property `CodBi_EP_FeiertageDEAction`,
 * 4. the built-in default [DEFAULT_URL].
 *
 * The property is read once at plugin start-up into
 * [CodbiFormResourcesPlugin.propertyHolidaysUrl], so the config page can show the inherited value
 * even though only the holidays servlet receives the plugin properties.
 *
 * @since 1.4.0
 */
object HolidaysSettings {

  /** Setting / plugin-property key of the holiday-API endpoint. */
  const val KEY_URL: String = "CodBi_EP_FeiertageDEAction"

  /** Built-in endpoint used when nothing is configured anywhere. */
  const val DEFAULT_URL: String = "https://get.api-feiertage.de"

  /** The effective holiday-API endpoint for [mandantId] (tenant → system → plugin → default). */
  fun effectiveUrl(mandantId: Long): String {
    val tenant = if (mandantId > 0L) CodbiSettingsStore.get(mandantId, KEY_URL) else null
    return tenant?.takeIf { it.isNotBlank() }
        ?: CodbiSettingsStore.get(CodbiSettingsStore.SYSTEM_MANDANT_ID, KEY_URL)
            ?.takeIf { it.isNotBlank() }
        ?: CodbiFormResourcesPlugin.propertyHolidaysUrl.takeIf { it.isNotBlank() }
        ?: DEFAULT_URL
  }

  /** The tenant's own row for [key], or `null` when the tenant does not override it. */
  fun tenantValue(mandantId: Long, key: String = KEY_URL): String? =
      if (mandantId > 0L) CodbiSettingsStore.get(mandantId, key) else null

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
}
