package com.github.xima_formcycle_entwicklerkreis.fc.plugin.codbi.logic.guard

import com.alibaba.fastjson.JSONObject
import com.github.xima_formcycle_entwicklerkreis.fc.plugin.codbi.logic.mirror.MirrorFormAccess
import de.xima.fc.interfaces.plugin.param.servlet.IPluginServletActionParams
import de.xima.fc.interfaces.plugin.retval.servlet.IPluginServletActionRetVal
import de.xima.fc.mdl.fdv.EResponseType
import de.xima.fc.mdl.response.ServletResponse
import de.xima.fc.plugin.interfaces.servlet.IPluginServletAction
import de.xima.fc.plugin.models.retval.servlet.PluginServletActionRetVal
import java.util.concurrent.ConcurrentHashMap
import org.slf4j.LoggerFactory

/**
 * Records a **client-side** Friendly-Captcha gate interception in the audit trail and evaluates the
 * captcha alert mail.
 *
 * The captcha submit gate in `cbGuardInit.js` holds a submission back (and calls
 * `preventDefault`) whenever the visitor submits before a valid proof is present. For a bot this is a
 * genuine non-compliant block (the submission is not let through without solving); a human being held
 * is simply asked to solve the challenge and the form then proceeds normally. The endpoint exists so a
 * wave of intercepted submissions does not stay invisible: it records a `source = CAPTCHA` audit row
 * and runs the same `onBlocked` alert decision (configured/within-window/threshold/dedup) the
 * server-side rejection uses.
 *
 * Because a gate interception is not a confirmed server-side rejection, **only the alert path that the
 * administrator enabled for the Friendly Captcha module is used** — the row is written with the same
 * `CLIENT` error code the honeypot's browser-block reporting uses, so it is clearly distinguishable
 * from a real verification failure in the dashboard.
 *
 * Endpoint: `plugin?name=CodBi_GuardianCaptchaHit` (POST, `application/x-www-form-urlencoded`),
 * parameters `action=hit`, `project=<numeric project id>`, `form=<form key>`.
 * Answers `{"status":"ok"|"throttled"|"ignored"}`.
 *
 * Hardening mirrors the honeypot hit endpoint: a project id and a form key are required and the write
 * is throttled to at most one per `THROTTLE_MS` per form, so a page that intercepts twice (e.g. two
 * clicks) is not double-counted and trivial flooding is impractical.
 *
 * @since 1.3.0
 */
class GuardianCaptchaHitServletAction : IPluginServletAction {

  override fun getName(): String = SERVLET_ACTION_NAME

  override fun execute(params: IPluginServletActionParams): IPluginServletActionRetVal {
    val body = JSONObject()
    return try {
      val action = params.requestParameters["action"]?.firstOrNull()?.trim()?.lowercase().orEmpty()
      if (action.isNotEmpty() && action != "hit") {
        body["status"] = "ignored"
        return jsonResponse(body)
      }
      val projectId = projectId(params)
      val formKey =
          params.requestParameters["form"]?.firstOrNull()?.trim()?.takeIf { it.isNotBlank() }
      if (projectId == null || formKey == null) {
        // Without both identifiers the row could not be attributed to a form in the dashboard.
        body["status"] = "ignored"
        return jsonResponse(body)
      }
      if (!throttleAllows(projectId, formKey)) {
        body["status"] = "throttled"
        return jsonResponse(body)
      }
      GuardianFailureLog.record(
          projectId = projectId,
          formKey = formKey,
          outcome = GuardianFormValidation.OUTCOME_MISSING,
          errorCode = ERROR_CODE_CLIENT,
          tokenLength = 0,
          source = CodbiGuardianFailure.SOURCE_CAPTCHA)
      log.info("[Guardian] client-side captcha block recorded (form={})", formKey)
      // A browser-side gate interception never reaches the server-side `check()`, so the captcha alert
      // mail must also be evaluated here — otherwise a wave of intercepted submissions would fill the
      // dashboard but never sound the alert. `onBlocked` applies the same configured/within-window/
      // threshold/dedup gates the server-side path uses, reading the already-recorded CAPTCHA rows to
      // decide whether to mail.
      runCatching {
            val tenantId = resolveMandantId(params)
            val tenant = tenantId?.takeIf { it > 0L }
            val settings =
                GuardianSettingsResolver.resolve(
                    MirrorFormAccess.systemContext(),
                    projectId,
                    tenant)
            GuardianAlertPolicy.onBlocked(
                projectId = projectId,
                tenantId = tenant,
                formKey = formKey,
                outcome = GuardianFormValidation.OUTCOME_MISSING,
                errorCode = ERROR_CODE_CLIENT,
                settings = settings,
                source = CodbiGuardianFailure.SOURCE_CAPTCHA)
          }
          .onFailure {
            log.warn("[Guardian] client-side captcha alert evaluation failed: {}", it.toString())
          }
      body["status"] = "ok"
      jsonResponse(body)
    } catch (x: Exception) {
      body["status"] = "error"
      body["note"] = x.message ?: x.javaClass.simpleName
      jsonResponse(body)
    }
  }

  /** Accepts `project-<id>`, `project_<id>` and a bare numeric id. */
  private fun projectId(params: IPluginServletActionParams): Long? =
      params.requestParameters["project"]?.firstOrNull()?.trim()?.let { raw ->
        raw.removePrefix("project-").removePrefix("project_").toLongOrNull()?.takeIf { it > 0L }
      }

  /** `true` when this (project, form) pair was not recorded within the last [THROTTLE_MS]. */
  private fun throttleAllows(projectId: Long, formKey: String): Boolean {
    val now = System.currentTimeMillis()
    val key = "$projectId|$formKey"
    val previous = lastHit.put(key, now)
    if (lastHit.size > MAX_TRACKED_FORMS) {
      // Bound the map: drop everything that is past its throttle window.
      lastHit.entries.removeIf { now - it.value > THROTTLE_MS }
    }
    return previous == null || now - previous > THROTTLE_MS
  }

  private fun jsonResponse(body: JSONObject): IPluginServletActionRetVal =
      PluginServletActionRetVal(ServletResponse(EResponseType.JSON, body.toJSONString()))

  /**
   * Resolves the request's mandant (tenant) id. `getPluginClient()` is often null on the beacon POST,
   * so it is additionally resolved by `getClientId()`, the authenticated `benutzer`, and a reflective
   * `getMandant` fallback — the same proven order the honeypot settings page uses. `0`/`null` means
   * "not resolvable" and falls back to the system mail server / resolved settings.
   */
  private fun resolveMandantId(params: IPluginServletActionParams): Long? {
    val direct = runCatching { params.pluginClient }.getOrNull()
    val directId =
        direct?.let { m ->
          runCatching { m.javaClass.getMethod("getId").invoke(m) as? Number }.getOrNull()?.toLong()
        }
    if (directId != null && directId > 0L) return directId
    val clientId = runCatching { params.clientId }.getOrNull()
    if (clientId != null && clientId > 0L) return clientId
    val benutzerMandant =
        runCatching {
              val benutzer = params.benutzer
              val m = benutzer.javaClass.getMethod("getMandant").invoke(benutzer)
              m.javaClass.getMethod("getId").invoke(m) as? Number
            }
            .getOrNull()
            ?.toLong()
    if (benutzerMandant != null && benutzerMandant > 0L) return benutzerMandant
    val paramsMandant =
        runCatching {
              params.javaClass
                  .getMethod("getMandant")
                  .let { it.invoke(params) }
                  ?.let { m -> m.javaClass.getMethod("getId").invoke(m) as? Number }
            }
            .getOrNull()
            ?.toLong()
    if (paramsMandant != null && paramsMandant > 0L) return paramsMandant
    return null
  }

  internal companion object {
    /**
     * Action name used to reach this servlet from the injected captcha gate in `cbGuardInit.js`.
     *
     * Referenced by [GuardianClientSupport] when it builds the absolute report URL, so the name is
     * defined exactly once.
     */
    const val SERVLET_ACTION_NAME: String = "CodBi_GuardianCaptchaHit"

    /** Neutral marker in the `error_code` column: blocked by the client-side gate, not by the server. */
    const val ERROR_CODE_CLIENT: String = "CLIENT"

    /** At most one recorded client block per form within this window. */
    const val THROTTLE_MS: Long = 3_000L

    /** Upper bound for the throttle map (entries expire by [THROTTLE_MS]). */
    const val MAX_TRACKED_FORMS: Int = 2_000

    /** form key -> timestamp of the last recorded client-side block. */
    val lastHit = ConcurrentHashMap<String, Long>()

    val log = LoggerFactory.getLogger(GuardianCaptchaHitServletAction::class.java)
  }
}