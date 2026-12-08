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
 * Records a **client-side** honeypot block in the audit trail.
 *
 * The honeypot's first line of defence runs in the browser: `codbi-hp-bridge` (injected with the
 * decoys by [com.github.xima_formcycle_entwicklerkreis.fc.plugin.codbi.logic.FormRenderProcessor])
 * cancels the submission before any request is sent as soon as a decoy carries a value. Because the
 * request never reaches the server, such a block would otherwise be invisible in the dashboard — this
 * endpoint lets the bridge report it, so the honeypot counters include client-side blocks as well.
 *
 * Endpoint: `plugin?name=CodBi_GuardianHoneypotHit` (POST, `application/x-www-form-urlencoded`),
 * parameters `action=hit`, `project=<numeric project id>`, `form=<form key>`, `fields=<filled count>`.
 * Answers `{"status":"ok"|"throttled"|"ignored"}`.
 *
 * Hardening: the endpoint is reachable by any visitor of a protected form, so it only writes when a
 * project id **and** a form key are present and at most once per `THROTTLE_MS` per form. That keeps a
 * page that blocks twice (e.g. two clicks) from double-counting and makes trivial counter flooding
 * impractical without adding a dependency.
 *
 * The row is written with `outcome = HONEYPOT`, `source = HONEYPOT` and `errorCode = CLIENT`, so the
 * dashboard counts it exactly like a server-side honeypot block.
 *
 * @since 1.1.0
 */
class GuardianHoneypotHitServletAction : IPluginServletAction {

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
          outcome = GuardianFormValidation.OUTCOME_HONEYPOT,
          errorCode = ERROR_CODE_CLIENT,
          tokenLength = 0,
          source = CodbiGuardianFailure.SOURCE_HONEYPOT)
      log.info("[Guardian] client-side honeypot block recorded (form={})", formKey)
      // A browser-side block never reaches the server-side `check()` (the bridge cancels the real
      // submission), so the honeypot alert mail must also be evaluated here — otherwise a wave of
      // client-side blocks would fill the dashboard but never sound the alert. `onBlocked` applies
      // the same configured/within-window/threshold/dedup gates the server-side path uses, reading
      // the already-recorded HONEYPOT rows to decide whether to mail.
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
                outcome = GuardianFormValidation.OUTCOME_HONEYPOT,
                errorCode = ERROR_CODE_CLIENT,
                settings = settings,
                source = CodbiGuardianFailure.SOURCE_HONEYPOT)
          }
          .onFailure {
            log.warn("[Guardian] client-side honeypot alert evaluation failed: {}", it.toString())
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
     * Action name used to reach this servlet from the injected honeypot bridge.
     *
     * Referenced by [GuardianClientSupport] when it builds the absolute report URL, so the name is
     * defined exactly once.
     */
    const val SERVLET_ACTION_NAME: String = "CodBi_GuardianHoneypotHit"

    /** Neutral marker in the `error_code` column: blocked by the client-side guard, not by the server. */
    const val ERROR_CODE_CLIENT: String = "CLIENT"

    /** At most one recorded client block per form within this window. */
    const val THROTTLE_MS: Long = 3_000L

    /** Upper bound for the throttle map (entries expire by [THROTTLE_MS]). */
    const val MAX_TRACKED_FORMS: Int = 2_000

    /** form key -> timestamp of the last recorded client-side block. */
    val lastHit = ConcurrentHashMap<String, Long>()

    val log = LoggerFactory.getLogger(GuardianHoneypotHitServletAction::class.java)
  }
}
