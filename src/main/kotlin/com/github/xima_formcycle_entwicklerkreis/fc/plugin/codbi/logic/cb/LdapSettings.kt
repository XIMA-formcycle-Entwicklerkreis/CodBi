package com.github.xima_formcycle_entwicklerkreis.fc.plugin.codbi.logic.cb

import com.github.xima_formcycle_entwicklerkreis.fc.plugin.codbi.plugin.CodbiFormResourcesPlugin

/**
 * Resolves the LDAP query URLs for **CodBi → Verzeichnisse → LDAP**.
 *
 * Since 1.4.0 the URLs are tenant-specific. Resolution order per key (first non-blank value wins):
 * 1. the mandant's own `codbi_setting` row (`mandant_id = <tenant>`),
 * 2. the system-wide row (`mandant_id = 0`) written from the system scope of the config page,
 * 3. the deployment plugin property (`LDAP_URL` / `LDAP_URL_BACKEND`) captured at plugin start-up.
 *
 * The form runtime cannot pass a mandant into [CodbiFormResourcesPlugin.getResources] (the
 * `IPluginFormResourcesParams` interface only exposes the base URL and an inline flag), so the
 * system/plugin values are served as the base `LDAPSettings.js` and the render callback injects a
 * per-mandant override script for tenants that configured their own values
 * (see `FormRenderCallback` + `FormRenderProcessor.insertLdapOverrideScript`).
 *
 * @since 1.4.0
 */
object LdapSettings {

  /** Setting / plugin-property key of the frontend-domain LDAP query URL. */
  const val KEY_URL: String = "LDAP_URL"

  /** Setting / plugin-property key of the backend-domain LDAP query URL. */
  const val KEY_URL_BACKEND: String = "LDAP_URL_BACKEND"

  /** The effective frontend-domain URL for [mandantId] (tenant → system → plugin property). */
  fun effectiveUrl(mandantId: Long): String {
    val tenant = if (mandantId > 0L) CodbiSettingsStore.get(mandantId, KEY_URL) else null
    return tenant?.takeIf { it.isNotBlank() }
        ?: CodbiSettingsStore.get(CodbiSettingsStore.SYSTEM_MANDANT_ID, KEY_URL)
            ?.takeIf { it.isNotBlank() }
        ?: CodbiFormResourcesPlugin.propertyLdapUrl
  }

  /** The effective backend-domain URL for [mandantId] (tenant → system → plugin property). */
  fun effectiveUrlBackend(mandantId: Long): String {
    val tenant = if (mandantId > 0L) CodbiSettingsStore.get(mandantId, KEY_URL_BACKEND) else null
    return tenant?.takeIf { it.isNotBlank() }
        ?: CodbiSettingsStore.get(CodbiSettingsStore.SYSTEM_MANDANT_ID, KEY_URL_BACKEND)
            ?.takeIf { it.isNotBlank() }
        ?: CodbiFormResourcesPlugin.propertyLdapUrlBackend
  }

  /** The tenant's own row for [key], or `null` when the tenant does not override it. */
  fun tenantValue(mandantId: Long, key: String): String? =
      if (mandantId > 0L) CodbiSettingsStore.get(mandantId, key) else null

  /** Whether [mandantId] configured at least one of the two LDAP URLs on the tenant scope. */
  fun hasTenantOverride(mandantId: Long): Boolean =
      mandantId > 0L &&
          (tenantValue(mandantId, KEY_URL) != null || tenantValue(mandantId, KEY_URL_BACKEND) != null)

  /** Whether at least one LDAP URL is effectively configured for [mandantId]. */
  fun isConfiguredFor(mandantId: Long): Boolean =
      effectiveUrl(mandantId).isNotBlank() || effectiveUrlBackend(mandantId).isNotBlank()
}
