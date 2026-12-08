package com.github.xima_formcycle_entwicklerkreis.fc.plugin.codbi.logic.guard

import com.google.gson.JsonObject
import de.xima.fc.interfaces.plugin.param.servlet.IPluginServletActionParams
import de.xima.fc.interfaces.plugin.retval.servlet.IPluginServletActionRetVal
import de.xima.fc.mdl.fdv.EResponseType
import de.xima.fc.mdl.response.ServletResponse
import de.xima.fc.plugin.interfaces.servlet.IPluginServletAction
import de.xima.fc.plugin.models.retval.servlet.PluginServletActionRetVal
import org.slf4j.LoggerFactory

/**
 * **Master-side** endpoint that returns the resolved Guardian settings of one mandant as JSON.
 *
 * It exists because a FORMCYCLE **frontend (REMOTE) server** may not run the CodBi `IPluginEntities`
 * migration and therefore has no `EntityManagerFactory` — so [`GuardianSettingsResolver`] cannot read
 * the shared `codbi_guardian_settings` row there (it logs `settingsFound=false`). The frontend then
 * calls this endpoint on the master (see [`GuardianRemoteSettings`]) and receives the same settings,
 * including the Friendly Captcha secret needed for server-side verification of submissions handled by
 * the frontend.
 *
 * Returns the **whole** row, so both modules are covered: the Friendly Captcha module and the
 * **honeypot** module.
 *
 * **Authentication (no configuration required):** the caller may authenticate with
 *   - a configured shared token (`Guardian_SyncToken` plugin property, `sync.token` in the bundled
 *     `guardian-transport.properties`, or `-Dde.xima.fc.plugin.codbi.guardian.sync_token`), **or**
 *   - **FORMCYCLE's own frontend-server token** (`FrontendServer.getFstoken()`) of any *active*
 *     registered frontend server. The frontend already knows its own `fstoken`
 *     (`APISettings.getFServer()`), so nothing has to be configured on either side.
 *
 * Endpoint: `plugin?name=CodBi_GuardianSettings&client=<mandantId>&token=<fstoken|sharedToken>`.
 *
 * @since 1.2.0
 */
class GuardianSettingsServletAction : IPluginServletAction {

  override fun getName(): String = SERVLET_ACTION_NAME

  override fun execute(params: IPluginServletActionParams): IPluginServletActionRetVal {
    if (!GuardianTransportAuth.isAuthorized(params)) {
      log.warn("[Guardian] settings endpoint rejected: caller not a registered frontend / bad token")
      return reject("forbidden")
    }
    val clientId =
        params.requestParameters["client"]?.firstOrNull()?.trim()?.toLongOrNull()?.takeIf { it > 0L }
            ?: return reject("bad request")

    val row = runCatching { GuardianSettingsStore.load(clientId).settings }.getOrNull()
    val body = JsonObject()
    if (row == null) {
      body.addProperty("found", false)
    } else {
      body.addProperty("found", true)
      body.add(
          "settings",
          JsonObject().apply {
            // Friendly Captcha module.
            addProperty("captchaEnabled", row.captchaEnabled)
            addProperty("captchaScope", row.captchaScope)
            addProperty("captchaSkipMaster", row.captchaSkipMaster ?: true)
            addProperty("captchaSitekey", row.captchaSitekey)
            addProperty("captchaSecret", row.captchaSecret)
            addProperty("captchaCorner", row.captchaCorner)
            addProperty("captchaWidgetAnimation", row.captchaWidgetAnimation)
            addProperty("captchaWidgetDarkAnimation", row.captchaWidgetDarkAnimation)
            addProperty("captchaWidgetCss", row.captchaWidgetCss)
            addProperty("captchaWidgetDarkCss", row.captchaWidgetDarkCss)
            // Honeypot module.
            addProperty("honeypotEnabled", row.honeypotEnabled)
            addProperty("honeypotScope", row.honeypotScope)
            addProperty("honeypotSkipMaster", row.honeypotSkipMaster ?: true)
            addProperty("honeypotFieldCount", row.honeypotFieldCount)
            addProperty("honeypotRandom", row.honeypotRandom)
            addProperty("honeypotMin", row.honeypotMin)
            addProperty("honeypotMax", row.honeypotMax)
            // Honeypot's own failure alert (independent of the Friendly Captcha alert). The entity
            // fields are nullable (old rows may carry NULL after the migration) — emit the column
            // defaults instead of failing the JSON.
            addProperty("honeypotAlertEnabled", row.honeypotAlertEnabled ?: false)
            addProperty("honeypotAlertThreshold", row.honeypotAlertThreshold ?: 0)
            addProperty("honeypotAlertWindowMinutes", row.honeypotAlertWindowMinutes ?: 60)
            addProperty("honeypotAlertTo", row.honeypotAlertTo.orEmpty())
            addProperty("honeypotAlertFrom", row.honeypotAlertFrom.orEmpty())
            addProperty("honeypotAlertSubject", row.honeypotAlertSubject.orEmpty())
            addProperty("honeypotAlertBody", row.honeypotAlertBody.orEmpty())
          })
    }
    return PluginServletActionRetVal(ServletResponse(EResponseType.JSON, body.toString()))
  }

  private fun reject(reason: String): IPluginServletActionRetVal {
    val body =
        JsonObject().apply {
          addProperty("found", false)
          addProperty("error", reason)
        }
    return PluginServletActionRetVal(ServletResponse(EResponseType.JSON, body.toString()))
  }

  companion object {
    /** Action name used to reach this endpoint (`plugin?name=CodBi_GuardianSettings`). */
    const val SERVLET_ACTION_NAME: String = "CodBi_GuardianSettings"

    private val log = LoggerFactory.getLogger(GuardianSettingsServletAction::class.java)
  }
}
