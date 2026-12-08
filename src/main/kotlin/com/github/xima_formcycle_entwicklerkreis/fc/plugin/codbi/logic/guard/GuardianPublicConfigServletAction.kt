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
 * **Browser-facing** endpoint that returns the *public* part of the Friendly-Captcha configuration
 * (sitekey and widget presentation) for one mandant/project.
 *
 * ## Why the browser asks instead of the frontend server
 *
 * A FORMCYCLE frontend has no JPA/DB layer for plugins (`de.xima.fc.jpa.context.EntityContextFactory`
 * is not even on its plugin classpath — verified by `ClassNotFoundException`), so the render callback
 * on the frontend cannot read `codbi_guardian_settings`. Plugin servlet actions, however, are executed
 * by the instance that has the database (the same mechanism the Local API Doc servlet uses to return
 * element source code to a form running on the frontend). The browser therefore fetches this endpoint
 * and hands the result to `cbGuardInit.js`, which then mounts the widget.
 *
 * This window is **read-only and public by design**: it returns the sitekey (which the browser needs
 * anyway and which is visible in every protected page) plus presentation values. The **secret** never
 * leaves the server; the server-side `siteverify` keeps reading the full row from the database.
 *
 * Endpoint: `plugin?name=CodBi_GuardianPublicConfig&client=<mandantId>&project=<projectId>`
 *
 * @since 1.2.0
 */
class GuardianPublicConfigServletAction : IPluginServletAction {

  override fun getName(): String = SERVLET_ACTION_NAME

  override fun execute(params: IPluginServletActionParams): IPluginServletActionRetVal {
    val clientId =
        params.requestParameters["client"]?.firstOrNull()?.trim()?.toLongOrNull()?.takeIf { it > 0L }
    val projectId = params.requestParameters["project"]?.firstOrNull()?.trim()?.toLongOrNull()
    // The per-form switches (AUTO/ON/OFF) carried from the render. The render cannot decide them
    // itself for a `PUBLISHED_ONLY`/`INTERNAL_ONLY` scope (it would need the publication state), so
    // the whole decision is made HERE, where the database lives.
    val honeypotSwitch = GuardianScopeResolver.GuardSwitch.fromWire(
        params.requestParameters["honeypot"]?.firstOrNull())
    val guardSwitch = GuardianScopeResolver.GuardSwitch.fromWire(
        params.requestParameters["guard"]?.firstOrNull())

    val body = JsonObject()
    val settings =
        runCatching { GuardianSettingsResolver.resolve(null, projectId, clientId) }
            .onFailure {
              log.info("[Guardian][diag] public config: settings lookup failed: {}", it.toString())
            }
            .getOrNull()

    if (settings == null) {
      body.addProperty("showWidget", false)
      body.addProperty("reason", "no-settings")
      log.info("[Guardian][diag] public config requested but no settings found (client={})", clientId)
      return json(body)
    }

    val scope = settings.captchaProtectionScope
    val needsPublished =
        scope == CodbiFormProtectionScope.PUBLISHED_ONLY ||
            settings.honeypotProtectionScope == CodbiFormProtectionScope.PUBLISHED_ONLY ||
            scope == CodbiFormProtectionScope.INTERNAL_ONLY ||
            settings.honeypotProtectionScope == CodbiFormProtectionScope.INTERNAL_ONLY
    // THE published decision: read from FORMCYCLE's data on this (database) instance — active
    // version + release status + online. Fail-safe *published* when it cannot be determined.
    val published = if (needsPublished) GuardianPublication.isPublished(projectId) else false
    // The module switch, the scope AND the "do not secure forms on master server" flag are applied by
    // the value object, so this servlet can never disagree with the render about what the module may
    // do. `onMaster = false` is deliberate: this endpoint runs on the instance that owns the database
    // (usually the master) but answers for the page that asked, and a page rendered by the master with
    // the skip switched ON never asks at all — `GuardianSettings.needsPublishedDecision` refuses to
    // delegate there. Applying the skip to the servlet's own server role would instead switch the
    // protection off for the real frontend visitors.
    val active =
        settings.captchaProtectedByModule(guardSwitch, published, onMaster = false) &&
            settings.captchaSitekey.isNotBlank() &&
            settings.captchaSecret.isNotBlank()

    // The honeypot module's own protection decision for this form, resolved with the per-form switch
    // and the DB-resolved honeypot scope (`honeypotProtectionScope` is already OFF when the module
    // switch is off). The browser needs it to mirror the master's lazy-vs-eager widget mounting on
    // frontend servers (where settings are null at render and only reachable via this servlet's DB
    // access): honeypot active → the challenge is only solved on first submit. Same reasoning as
    // above: the asking page is a frontend (a skipped master never delegates).
    val honeypotActive =
        GuardianScopeResolver().isProtected(honeypotSwitch, settings.honeypotProtectionScope, published)

    body.addProperty("showWidget", active)
    body.addProperty("honeypotActive", honeypotActive)
    body.addProperty("sitekey", if (active) settings.captchaSitekey else "")
    if (active) {
      if (honeypotActive) {
        // Mirror the lazy/delayed solve decision so the challenge is not mounted at page load.
        body.addProperty("lazy", true)
      }
      body.addProperty("corner", settings.captchaCorner)
      body.addProperty("css", settings.captchaWidgetCss)
      body.addProperty("animation", settings.captchaWidgetAnimation)
      body.addProperty("darkCss", settings.captchaWidgetDarkCss)
      body.addProperty("darkAnimation", settings.captchaWidgetDarkAnimation)
    } else {
      body.addProperty("reason", "not-protected")
    }
    // Diagnostics only (no secret): lets an administrator verify from the browser/console and the
    // log that the DB-derived publication state is what suppressed — or kept — the widget.
    val publication = if (needsPublished) GuardianPublicationService.resolve(projectId) else null
    body.addProperty("published", published)
    if (publication != null) {
      body.addProperty("activeVersion", publication.hasActiveVersion)
      body.addProperty("freigabeStatus", publication.freigabeStatus)
      body.addProperty("online", publication.online)
      body.addProperty("assignedToActiveFrontend", publication.assignedToActiveFrontendServer)
    }
    log.info(
        "[Guardian][diag] public config served (client={}, project={}, showWidget={}, " +
            "honeypotActive={}, scope={}, published={}, publication={})",
        clientId,
        projectId,
        active,
        honeypotActive,
        scope,
        published,
        publication?.let {
          "activeVersion=${it.hasActiveVersion}, freigabeStatus=${it.freigabeStatus.ifBlank { "-" }}, " +
              "online=${it.online}, assignedToActiveFrontend=${it.assignedToActiveFrontendServer}"
        }
            ?: "unavailable")
    return json(body)
  }

  private fun json(body: JsonObject): IPluginServletActionRetVal =
      PluginServletActionRetVal(ServletResponse(EResponseType.JSON, body.toString()))

  companion object {
    const val SERVLET_ACTION_NAME: String = "CodBi_GuardianPublicConfig"

    private val log = LoggerFactory.getLogger(GuardianPublicConfigServletAction::class.java)
  }
}
