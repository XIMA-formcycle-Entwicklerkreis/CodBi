package com.github.xima_formcycle_entwicklerkreis.fc.plugin.codbi.logic.guard

import com.github.xima_formcycle_entwicklerkreis.fc.plugin.codbi.logic.mirror.MirrorFormAccess
import de.xima.fc.api.APIProvider
import de.xima.fc.interfaces.plugin.param.servlet.IPluginServletActionParams
import de.xima.fc.user.UserContext

/**
 * Shared authentication for the **master-side** Guardian transport endpoints
 * ([GuardianSettingsServletAction], [GuardianVerifyServletAction]) that a frontend server calls over
 * the existing TLS link.
 *
 * **No configuration is required:** the caller may authenticate with
 *  - a configured shared token (`Guardian_SyncToken` plugin property, `sync.token` in the bundled
 *    `guardian-transport.properties`, the FORMCYCLE system property
 *    `codbi.guardian.sync.token`, or `-Dde.xima.fc.plugin.codbi.guardian.sync_token`), **or**
 *  - **FORMCYCLE's own frontend-server token** (`FrontendServer.getFstoken()`) of any *active*
 *    registered frontend server. The frontend already knows its own `fstoken`
 *    (`APISettings.getFServer()`), so nothing has to be configured on either side.
 *
 * Extracted so both endpoints enforce exactly the same rule — a weaker check on one of them would
 * be a hole (the verify endpoint is handed a proof token, the settings endpoint a secret).
 *
 * @since 1.2.0
 */
internal object GuardianTransportAuth {

  /** `true` when the request presents a valid shared token or a registered frontend's `fstoken`. */
  fun isAuthorized(params: IPluginServletActionParams?): Boolean {
    val presented = params?.requestParameters?.get("token")?.firstOrNull()?.trim().orEmpty()
    if (presented.isEmpty()) {
      return false
    }
    if (presented in configuredSharedTokens()) {
      return true
    }
    return isRegisteredFrontendToken(presented)
  }

  /** All configured shared tokens (plugin property / FORMCYCLE system property / resource / `-D`). */
  private fun configuredSharedTokens(): Set<String> =
      buildSet {
        GuardianConfigProvider.current.syncToken.trim().takeIf { it.isNotEmpty() }?.let(::add)
        GuardianRemoteSettings.systemPropertyValue(GuardianRemoteSettings.MS_KEY_SYNC_TOKEN)
            .takeIf { it.isNotEmpty() }
            ?.let(::add)
        GuardianRemoteSettings.classpathValue("sync.token").takeIf { it.isNotEmpty() }?.let(::add)
        System.getProperty(GuardianCredentialResolver.PROP_SYNC_TOKEN, "").trim()
            .takeIf { it.isNotEmpty() }
            ?.let(::add)
      }

  /** `true` when [token] equals the `fstoken` of any active registered frontend server. */
  private fun isRegisteredFrontendToken(token: String): Boolean =
      runCatching {
            val context = MirrorFormAccess.systemContext() as? UserContext ?: return@runCatching false
            APIProvider.FRONTEND_SERVER.getAll(context).any { server ->
              server.isAktiv && server.fstoken == token
            }
          }
          .getOrDefault(false)
}
