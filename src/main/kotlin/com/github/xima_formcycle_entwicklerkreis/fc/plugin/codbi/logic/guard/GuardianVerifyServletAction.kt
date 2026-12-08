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
 * **Master-side** endpoint that verifies a submitted Guardian proof on behalf of a frontend server.
 *
 * Why it exists: a FORMCYCLE frontend that handles a submission itself must call the proof vendor's
 * siteverify endpoint — and a frontend is often the server WITHOUT internet egress (DMZ). When that
 * call fails, the frontend's pre-process check has no verdict and used to reject the submission,
 * which surfaced as a long white page on EVERY submission through the frontend while the same form
 * worked perfectly on the master (reported exactly that way). The master has the database with the
 * secret and (normally) egress, so the frontend asks it instead:
 *
 * `plugin?name=CodBi_GuardianVerify&client=<mandantId>&proof=<token>&token=<fstoken|sharedToken>`
 *
 * Security:
 *  - only a configured shared token or the `fstoken` of an **active registered frontend server** is
 *    accepted ([GuardianTransportAuth]) — a public caller cannot use the endpoint as a proof oracle;
 *  - the credentials are taken from the **database** ([GuardianSettingsStore]), never from the
 *    request, so the secret is never accepted from (or returned to) the caller;
 *  - the proof is a single-use vendor token: a successful relay replaces the failed local attempt,
 *    it does not add a second verification.
 *
 * Response: `{"ok":true}` / `{"ok":false,"error":"GUA-6"}` (neutral codes, no vendor names).
 *
 * @since 1.2.0
 */
class GuardianVerifyServletAction : IPluginServletAction {

  override fun getName(): String = SERVLET_ACTION_NAME

  override fun execute(params: IPluginServletActionParams): IPluginServletActionRetVal {
    if (!GuardianTransportAuth.isAuthorized(params)) {
      log.warn("[Guardian] verify relay rejected: caller not a registered frontend / bad token")
      return reject("forbidden")
    }
    val clientId =
        params.requestParameters["client"]?.firstOrNull()?.trim()?.toLongOrNull()?.takeIf { it > 0L }
            ?: return reject("bad request")
    val proof = params.requestParameters["proof"]?.firstOrNull()?.trim().orEmpty()
    if (proof.isEmpty()) {
      return reject("bad request")
    }

    val row = runCatching { GuardianSettingsStore.load(clientId).settings }.getOrNull()
    // Credentials precedence per field: mandant row > deployment plugin property. Identical to the
    // render/submission resolution, so a relayed verdict is the same verdict this server would have
    // reached for its own submission.
    val credentials =
        GuardianConfigProvider.current.withSettingsCredentials(
            settingsSiteKey = row?.captchaSitekey.orEmpty(),
            settingsSecret = row?.captchaSecret.orEmpty())
    if (!credentials.isConfigured) {
      // Deliberately NOT a GUA-x rejection: without credentials this instance simply cannot produce
      // a verdict (it may be a server that executed the request without the database). The caller
      // must treat this as "no verdict" and fall back - a GUA-x code would block a real visitor.
      log.warn(
          "[Guardian] verify relay for client {} cannot run: no sitekey/secret configured", clientId)
      return verdict(false, null)
    }

    val verdict = runCatching {
          GuardianVerifyService().verify(credentials, GuardianProof(response = proof))
        }
        .getOrElse { GuardianVerdict.rejected(EGuardianErrorCode.GUA_6) }
    log.info(
        "[Guardian][diag] verify relay for client {} -> ok={} error={}",
        clientId,
        verdict.ok,
        verdict.error?.wireCode ?: "none")
    if (verdict.ok) {
      // Remember the accepted (single-use) proof: when this server also runs the submission through
      // its own pre-process phase, a second siteverify would report a duplicate and bounce a
      // legitimate visitor.
      runCatching { GuardianFormValidation.default.rememberRelayedAcceptance(proof) }
    }
    return verdict(verdict.ok, verdict.error)
  }

  private fun verdict(ok: Boolean, error: EGuardianErrorCode?): IPluginServletActionRetVal {
    val body =
        JsonObject().apply {
          addProperty("ok", ok)
          addProperty("error", error?.wireCode.orEmpty())
        }
    return PluginServletActionRetVal(ServletResponse(EResponseType.JSON, body.toString()))
  }

  private fun reject(reason: String): IPluginServletActionRetVal {
    val body =
        JsonObject().apply {
          addProperty("ok", false)
          addProperty("error", reason)
        }
    return PluginServletActionRetVal(ServletResponse(EResponseType.JSON, body.toString()))
  }

  companion object {
    /** Action name used to reach this endpoint (`plugin?name=CodBi_GuardianVerify`). */
    const val SERVLET_ACTION_NAME: String = "CodBi_GuardianVerify"

    private val log = LoggerFactory.getLogger(GuardianVerifyServletAction::class.java)
  }
}
