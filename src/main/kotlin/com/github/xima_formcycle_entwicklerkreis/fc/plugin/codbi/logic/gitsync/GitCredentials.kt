package com.github.xima_formcycle_entwicklerkreis.fc.plugin.codbi.logic.gitsync

import com.github.xima_formcycle_entwicklerkreis.fc.plugin.codbi.logic.cb.CodbiSettingsStore
import de.xima.fc.interfaces.plugin.param.servlet.IPluginServletActionParams

/**
 * General (server-wide / mandant-scoped) git credentials for **CodBi → Code → Git**.
 *
 * These act as a **fallback** for the per-form `codbi-prop-git-username` /
 * `codbi-prop-git-password` form properties: when a form's own username and password are both
 * blank, the credentials configured here are used to authenticate against the repository.
 *
 * Persisted as `codbi_setting` rows via [CodbiSettingsStore]. The value is looked up first for the
 * specific mandant (`mandant_id = <tenant>`), then for the whole server (`mandant_id = 0`).
 *
 * The password is stored server-side only and is never returned to the UI (the dashboard shows only
 * whether a password has been set).
 *
 * @since 1.4.0
 */
object GitCredentials {

  /** Setting key of the general username. */
  const val KEY_USERNAME: String = "CodBi_Git_Username"

  /** Setting key of the general password. **Never sent back to the UI.** */
  const val KEY_PASSWORD: String = "CodBi_Git_Password"

  /** The effective general username for [mandantId] (tenant row → system row), or `""`. */
  fun effectiveUsername(mandantId: Long): String =
      valueFor(mandantId, KEY_USERNAME).orEmpty().trim()

  /** The effective general password for [mandantId] (tenant row → system row), or `""`. */
  fun effectivePassword(mandantId: Long): String =
      valueFor(mandantId, KEY_PASSWORD).orEmpty().trim()

  /** Whether a general password is present (used by the UI to show a set/not-set indicator). */
  fun hasPassword(mandantId: Long): Boolean = valueFor(mandantId, KEY_PASSWORD)?.isNotBlank() == true

  /**
   * The effective general basic-auth for [mandantId], or [GitSync.Auth.NONE] when no general
   * username/password are configured.
   */
  fun effectiveAuth(mandantId: Long): GitSync.Auth {
    val username = effectiveUsername(mandantId)
    val password = effectivePassword(mandantId)
    if (username.isEmpty() || password.isEmpty()) return GitSync.Auth.NONE
    return GitSync.Auth(username, password)
  }

  /** Best-effort resolution of the request mandant id (mirrors the other CodBi setting pages). */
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

  /** The tenant's own stored value for [key], or `null` when the tenant does not override it. */
  fun tenantValue(mandantId: Long, key: String): String? =
      if (mandantId > 0L) CodbiSettingsStore.get(mandantId, key) else null

  /** Tenant row → system row fallback for [key], or `null` when nothing is stored. */
  private fun valueFor(mandantId: Long, key: String): String? =
      tenantValue(mandantId, key)?.takeIf { it.isNotBlank() }
          ?: CodbiSettingsStore.get(CodbiSettingsStore.SYSTEM_MANDANT_ID, key)
              ?.takeIf { it.isNotBlank() }
}