package com.github.xima_formcycle_entwicklerkreis.fc.plugin.codbi.logic.guard

import com.github.xima_formcycle_entwicklerkreis.fc.plugin.codbi.logic.CodbiEntities
import com.github.xima_formcycle_entwicklerkreis.fc.plugin.codbi.logic.FormRenderProcessor
import com.github.xima_formcycle_entwicklerkreis.fc.plugin.codbi.logic.mirror.MirrorFormAccess
import org.slf4j.LoggerFactory

/**
 * Server-side render injector for the client-side Guardian protection.
 *
 * Two independent modules are injected per form render, both driven by the per-mandant
 * [GuardianSettings] row (edited on *CodBi → Guardian → Friendly Captcha* and *CodBi → Guardian →
 * Honeypot*). The deployment-wide plugin property is only the fallback for deployments without a
 * settings row:
 *
 * - **Friendly Captcha** — the black-box challenge widget plus `cbGuardInit.js`
 *   ([FormRenderProcessor.insertGuardianWidget]).
 * - **Honeypot** — off-screen decoy fields ([FormRenderProcessor.insertHoneypotFields]).
 *
 * Protection resolution follows the layer model (see [GuardianScopeResolver]): a form is covered iff
 * the per-form [GuardianScopeResolver.GuardSwitch], the module scope and the form's published state
 * agree. The published state is resolved through [GuardianPublication] because the render config only
 * exposes the numeric project id.
 *
 * If a form is *protected but the captcha is not configured* the widget is deliberately NOT injected:
 * the server side stays fail-closed (missing proof is rejected), so an administrator who enables the
 * module without a sitekey/secret gets a visible "doesn't work" instead of silently unprotecting
 * forms.
 *
 * @since 1.1.0
 */
object GuardianClientSupport {

  /** Render-time diagnostic: names exactly why the captcha widget was (not) injected. */
  private val log = LoggerFactory.getLogger(GuardianClientSupport::class.java)

  /**
   * Injects the protection markup into the given rendered form, if and only if the form is covered
   * by at least one enabled module.
   *
   * @param renderProcessor The render processor for the current form (owns the DOM injection).
   * @param guardSwitch The per-form 3-way switch ([GuardianScopeResolver.GuardSwitch.AUTO] when not
   *   configured).
   * @param widgetCss Form-level override of the light-mode CSS (blank = keep the plugin default).
   * @param widgetAnimation Form-level override of the light-mode animation (blank = keep the plugin
   *   default).
   * @param widgetDarkCss Form-level override of the dark-mode CSS (blank = keep the plugin default).
   * @param widgetDarkAnimation Form-level override of the dark-mode animation (blank = keep the
   *   plugin default).
   * @param corner Form-level override of the widget corner (blank = keep the plugin default).
   * @param siteKey Form-level sitekey from the form's CodBi panel (blank = use the configured one).
   * @param secret Form-level secret from the form's CodBi panel (blank = use the configured one).
   * @param honeypotSwitch Form-level honeypot switch (`AUTO` = inherit the configured scope,
   *   `ON` = always inject decoys, `OFF` = never inject them for this form).
   * @param honeypotCount Form-level decoy-count override (`null` = inherit).
   * @param honeypotRandom Whether the count is randomised between [honeypotMin] and [honeypotMax].
   * @param honeypotMin Form-level lower bound of the random range (`null` = inherit).
   * @param honeypotMax Form-level upper bound of the random range (`null` = inherit).
   *
   * The widget-presentation overrides come from the CodBi panel's foldable "Schutzfunktion" section;
   * they WIN over the plugin-level defaults resolved in [GuardianCredentials].
   */
  internal fun apply(
      renderProcessor: FormRenderProcessor,
      guardSwitch: GuardianScopeResolver.GuardSwitch = GuardianScopeResolver.GuardSwitch.AUTO,
      widgetCss: String = "",
      widgetAnimation: String = "",
      widgetDarkCss: String = "",
      widgetDarkAnimation: String = "",
      corner: String = "",
      siteKey: String = "",
      secret: String = "",
      honeypotSwitch: GuardianScopeResolver.GuardSwitch = GuardianScopeResolver.GuardSwitch.AUTO,
      honeypotCount: Int? = null,
      honeypotRandom: Boolean = false,
      honeypotMin: Int? = null,
      honeypotMax: Int? = null,
  ) {
    val projectId = longOf(runCatching { renderProcessor.renderConfig.projektID }.getOrNull())
    val clientId = longOf(runCatching { renderProcessor.renderConfig.clientId }.getOrNull())
    // Always-on (INFO) proof that the render callback reached the Guardian injector on THIS server,
    // with the ids it resolved. Absence of this line means `onAfterRenderForm` is not running on this
    // server. INFO (not DEBUG) so it is visible with a default appender config.
    log.info("[Guardian][diag] render callback reached (projectId={}, clientId={})", projectId, clientId)
    val settings =
        runCatching {
              GuardianSettingsResolver.resolve(MirrorFormAccess.systemContext(), projectId, clientId)
            }
            .getOrNull()
    // Credentials precedence per field: mandant row > system row > deployment plugin property. The
    // resolver already folded the system row into `settings`, so the plugin property is only the last
    // fallback (carried by `GuardianConfigProvider.current`).
    val credentials =
        GuardianConfigProvider.current
            .withSettingsCredentials(
                settingsSiteKey = settings?.captchaSitekey.orEmpty(),
                settingsSecret = settings?.captchaSecret.orEmpty())
            // Form-level credentials win over every configuration layer.
            .withFormCredentials(siteKey = siteKey, secret = secret)

    // "Do not secure forms on master server" (default on): on the master the module scopes resolve
    // to OFF, so a form opened there is never secured - whatever its scope/publication state says.
    val onMaster = GuardianServerRole.isMaster
    val captchaScope = settings?.captchaProtectionScopeOnServer(onMaster) ?: credentials.scope
    val honeypotScope = settings?.honeypotProtectionScopeOnServer(onMaster) ?: CodbiFormProtectionScope.OFF
    // Known BEFORE the delegation decision on purpose: a module removed on this server must never ask
    // the servlet for permission (see `delegateToServlet`).
    val captchaSkipped = settings?.captchaSkippedOnMaster(onMaster) ?: onMaster
    // A scope that depends on the publication state CANNOT be decided here:
    //  - the render callback has no usable user context, so the `PROJEKT`/`FORMVERSION` API returns
    //    nothing (hence the previous fail-safe "published"),
    //  - `IXFormRenderConfig.isPublish()`/`isPreview()` only describe how THIS page was requested, not
    //    whether the form was released and published to a frontend server.
    // So the whole decision is delegated to the DB-backed servlet (`CodBi_GuardianPublicConfig`): the
    // container is emitted without a sitekey and `cbGuardInit.js` only mounts the widget when the
    // servlet answers "applies". Decoys are injected anyway (invisible and inert) so the submit path
    // can enforce them once the DB has confirmed the form is public.
    val needsPublished =
        listOf(captchaScope, honeypotScope).any {
          it == CodbiFormProtectionScope.PUBLISHED_ONLY || it == CodbiFormProtectionScope.INTERNAL_ONLY
        }
    // Deliberately requested through the value object: it also refuses to delegate when the captcha
    // module is REMOVED on this server. The servlet answers from the **configured** scope (it runs next
    // to the database and cannot know which page asked), so a master-side page whose honeypot keeps a
    // publication-dependent scope would otherwise receive "protect this form" and mount a challenge -
    // although "do not secure forms on master server" is switched on for the captcha. See
    // `GuardianSettings.needsPublishedDecision`.
    val delegateToServlet =
        if (settings != null) {
          settings.needsPublishedDecision(guardSwitch, onMaster)
        } else {
          needsPublished && guardSwitch != GuardianScopeResolver.GuardSwitch.OFF && !captchaSkipped
        }
    // Unknown on this server by definition; only used on the non-delegating path below.
    val published = false

    // Honeypot module (independent of the captcha credentials). The form's own switch can force the
    // module on or off; `AUTO` keeps the previous behaviour (decided by the module scope). The decoy
    // count is either fixed or drawn from the random range per render; form-level values win.
    //
    // Resolved BEFORE the captcha block on purpose: when the honeypot is active on this form we inject
    // the captcha widget in LAZY mode, so a challenge is only solved once the visitor actually submits
    // the form. A page view that never submits - and a bot that only renders the page or fills the
    // decoys - therefore consumes no Friendly-Captcha quota. See cbGuardInit.js.
    // "Do not secure forms on master server": on the master the module is removed entirely, including
    // a per-form `ON` (the administrator asked for master-side forms to stay untouched).
    val honeypotSkipped = settings?.honeypotSkippedOnMaster(onMaster) ?: onMaster
    val honeypotActive =
        if (honeypotSkipped) {
          false
        } else {
          when (honeypotSwitch) {
            GuardianScopeResolver.GuardSwitch.ON -> true
            GuardianScopeResolver.GuardSwitch.OFF -> false
            GuardianScopeResolver.GuardSwitch.AUTO ->
                if (needsPublished) {
                  // Publication state unknown here: render the decoys, let the submit check enforce
                  // them only when the DB confirms the form is public.
                  true
                } else {
                  GuardianScopeResolver().isProtected(guardSwitch, honeypotScope, published)
                }
          }
        }

    // Friendly Captcha module. The per-mandant module switch is an absolute kill switch (see
    // `GuardianSettings.captchaProtectedByModule`): a switched-off module never protects, even when
    // the form forces `ON`. Only when no settings row is resolvable (plugin-property fallback) does
    // the legacy scope decision apply.
    val captchaProtected =
        !delegateToServlet &&
            !captchaSkipped &&
            (settings?.captchaProtectedByModule(guardSwitch, published, onMaster)
                ?: GuardianScopeResolver().isProtected(guardSwitch, captchaScope, published)) &&
            credentials.isConfigured
    val isFrontend = !onMaster
    // Always-on (INFO) decision summary: shows every input that can suppress the widget, on BOTH
    // servers. Compare the master (widget shows) with the frontend (it does not) - the difference is
    // in one of these values (e.g. `settingsFound=false`, `captchaEnabled=false`,
    // `credentialsConfigured=false`, `published=false`).
    log.info(
        "[Guardian][diag] decision (guardSwitch={}, settingsFound={}, captchaEnabled={}, " +
            "captchaScope={}, published={}, credentialsConfigured={}, captchaProtected={}, " +
            "honeypotActive={}, emfPresent={}, pluginCredsConfigured={}, isFrontend={}, " +
            "skipMasterCaptcha={}, skipMasterHoneypot={}, needsPublished={}, delegateToServlet={})",
        guardSwitch,
        settings != null,
        settings?.captchaEnabled,
        captchaScope,
        published,
        credentials.isConfigured,
        captchaProtected,
        honeypotActive,
        CodbiEntities.entityManagerFactory != null,
        GuardianConfigProvider.current.isConfigured,
        isFrontend,
        settings?.captchaSkipMaster,
        settings?.honeypotSkipMaster,
        needsPublished,
        delegateToServlet)
    if (delegateToServlet) {
      // The DB-backed servlet decides: emit the container with the config URL (no sitekey yet). This
      // happens on the master as well now — see [GuardianPublicConfigServletAction].
      val configUrl =
          publicConfigUrl(renderProcessor, clientId, projectId, honeypotSwitch, guardSwitch)
      if (configUrl.isNotEmpty()) {
        val captchaFormKey =
            runCatching { projectId?.let { MirrorFormAccess.formKey(it) } }.getOrNull().orEmpty()
        // IMPORTANT: no sitekey here. `cbGuardInit.js` only takes the remote-config branch when the
        // container has NO sitekey; with one, it mounts the widget immediately and never asks the
        // servlet — which is exactly how an internal form kept showing the challenge right away while
        // the honeypot was supposed to make it lazy.
        // `lazy = true` marks the container as "pending": it stays hidden (guardian-widget.css)
        // until the challenge is actually mounted, so an untouched page never paints an empty widget
        // frame. The servlet's answer decides whether it is mounted now (eager) or on the first
        // submit (honeypot active) - `cbGuardInit.js` clears the flag when the answer is "eager".
        renderProcessor.insertGuardianWidget(
            credentials.copy(siteKey = ""),
            lazy = true,
            configUrl = configUrl,
            captchaHitReportUrl = captchaHitReportUrl(renderProcessor),
            projectId = projectId,
            formKey = captchaFormKey)
        log.info(
            "[Guardian][diag] widget emitted in DB-decision mode (pending/hidden until mounted; " +
                "configUrl={}, sitekey + showWidget + honeypotActive + lazy come from the servlet)",
            configUrl)
      } else {
        log.warn("[Guardian] could not determine the public config URL for the DB decision")
      }
    } else if (captchaProtected) {
      // Presentation precedence: per-form designer value > per-mandant page value > deployment
      // property default (already carried by `credentials`).
      val resolved =
          credentials.withWidgetOverrides(
              widgetCss = widgetCss.ifBlank { settings?.captchaWidgetCss.orEmpty() },
              widgetAnimation = widgetAnimation.ifBlank { settings?.captchaWidgetAnimation.orEmpty() },
              widgetDarkCss = widgetDarkCss.ifBlank { settings?.captchaWidgetDarkCss.orEmpty() },
              widgetDarkAnimation =
                  widgetDarkAnimation.ifBlank { settings?.captchaWidgetDarkAnimation.orEmpty() },
              corner = corner.ifBlank { settings?.captchaCorner.orEmpty() })
     // Lazy only when the honeypot also covers this form: captcha-only forms keep the eager solve.
     val captchaFormKey =
         runCatching { projectId?.let { MirrorFormAccess.formKey(it) } }.getOrNull().orEmpty()
     renderProcessor.insertGuardianWidget(
         resolved,
         lazy = honeypotActive,
         captchaHitReportUrl = captchaHitReportUrl(renderProcessor),
         projectId = projectId,
         formKey = captchaFormKey)
      // Prove the injected container/scripts are actually part of the serialized form on THIS server.
      // If these are `true` here but the widget still does not appear, the failure is client-side
      // (the script/SDK not executing: CSP/SRI/404), not the render decision.
      val injectedMarkup = runCatching { renderProcessor.renderedFormMarkup() }.getOrDefault("")
      log.info(
          "[Guardian][diag] widget injected (sitekeyPresent={}, lazy={}, containerInMarkup={}, " +
              "scriptInMarkup={}, sdkInMarkup={})",
          resolved.siteKey.isNotBlank(),
          honeypotActive,
          injectedMarkup.contains("data-cb-guard"),
          injectedMarkup.contains("cbGuardInit"),
          injectedMarkup.contains("@friendlycaptcha/sdk") || injectedMarkup.contains("frcapi"))
    } else if (isFrontend && settings == null && needsPublished) {
      // Reached only when the form itself forces the module OFF (`guardSwitch == OFF`): a
      // `PUBLISHED_ONLY`/`INTERNAL_ONLY` scope cannot apply, so no container is emitted at all.
      log.info(
          "[Guardian][diag] remote-config widget suppressed: protection disabled for this form " +
              "(guardSwitch=OFF, scope needs published)")
    } else if (isFrontend && settings == null) {
      // A frontend has no JPA/DB layer and could NOT resolve the settings at all, so it cannot decide
      // anything itself. Emit the container with a config URL: the browser asks the plugin servlet —
      // which executes where the database lives — for the sitekey and widget presentation, exactly
      // like the Local API Doc servlet delivers element sources to a form rendered on the frontend.
      //
      // IMPORTANT: this branch must only run when the decision is genuinely UNKNOWN (`settings ==
      // null`). When a frontend DID resolve the settings (pushed/pulled/DB fallback) and the module
      // switch is off — or the per-form switch/scope denies protection — a `false` decision here is
      // authoritative and no container may be emitted. Otherwise unchecking "Friendly Captcha aktiv"
      // on the config page would still mount (and solve) the widget on frontend servers.
      val configUrl =
          publicConfigUrl(renderProcessor, clientId, projectId, honeypotSwitch, guardSwitch)
     if (configUrl.isNotEmpty()) {
       val captchaFormKey =
           runCatching { projectId?.let { MirrorFormAccess.formKey(it) } }.getOrNull().orEmpty()
       renderProcessor.insertGuardianWidget(
           credentials,
           lazy = honeypotActive,
           configUrl = configUrl,
           captchaHitReportUrl = captchaHitReportUrl(renderProcessor),
           projectId = projectId,
           formKey = captchaFormKey)
        val injectedMarkup = runCatching { renderProcessor.renderedFormMarkup() }.getOrDefault("")
        log.info(
            "[Guardian][diag] widget injected in remote-config mode (configUrl={}, lazy={}, " +
                "containerInMarkup={}, scriptInMarkup={})",
            configUrl,
            honeypotActive,
            injectedMarkup.contains("data-cb-guard"),
            injectedMarkup.contains("cbGuardInit"))
      } else {
        log.warn("[Guardian] could not determine the public config URL on this frontend")
      }
    } else if (settings?.captchaEnabled == true) {
      // Explicitly enabled (module switch or per-form ON) but deliberately NOT injected. This is the
      // split master/frontend diagnostic: it names the exact input that suppressed the widget
      // (typically `credentialsConfigured=false` when this instance has no sitekey/secret).
      log.warn(
          "[Guardian] Friendly Captcha enabled but widget NOT injected " +
              "(form={}, clientId={}, guardSwitch={}, scope={}, published={}, " +
              "credentialsConfigured={}, settingsFound={})",
          runCatching { projectId }.getOrNull(),
          clientId,
          guardSwitch,
          captchaScope,
          published,
          credentials.isConfigured,
          settings != null)
    }

    if (honeypotActive) {
      // The bridge also reports client-side blocks so they appear in the honeypot dashboard: it needs
      // the endpoint URL plus the identifiers the audit row is attributed to.
      val formKey =
          runCatching { projectId?.let { MirrorFormAccess.formKey(it) } }.getOrNull().orEmpty()
      renderProcessor.insertHoneypotFields(
          count = resolveHoneypotCount(settings, honeypotCount, honeypotRandom, honeypotMin, honeypotMax),
          reportUrl = honeypotReportUrl(renderProcessor),
          projectId = projectId,
          formKey = formKey)
    }
  }

  /**
   * Absolute URL of [GuardianHoneypotHitServletAction], or `""` when it cannot be determined.
   *
   * The plugin servlet lives at the **context root** (`<context>/plugin?name=…`), NOT below
   * `renderConfig.baseIncludeUrl`: that base points at the form-include route
   * (`…/form/includes`), where `/plugin` is answered with a `302`. A `sendBeacon` POST that is
   * redirected turns into a GET without its body, so the report would be lost — exactly the
   * `302 Found` that showed up when the URL was built from the include base.
   *
   * The context path is therefore read from the active Faces request. Outside a Faces lifecycle the
   * render base is used with its well-known include suffix removed, so a renderer that is driven
   * without JSF still reports to a usable endpoint.
   */
  private fun honeypotReportUrl(renderProcessor: FormRenderProcessor): String {
    val base = pluginBase(renderProcessor)
    return if (base.isEmpty()) {
      ""
    } else {
      "$base/plugin?name=${GuardianHoneypotHitServletAction.SERVLET_ACTION_NAME}"
    }
  }

  /**
   * Absolute URL of [GuardianCaptchaHitServletAction], or `""` when it cannot be determined.
   *
   * Built exactly like [honeypotReportUrl]: the plugin servlet lives at the context root
   * (`<context>/plugin?name=…`), NOT below `renderConfig.baseIncludeUrl`, so a `sendBeacon` POST is
   * not turned into a `302`-redirected GET and lost. The browser calls this on every submit-gate
   * interception (see the captcha gate in `cbGuardInit.js`) so a wave of browser-side blocks is both
   * counted in the captcha dashboard and able to trigger the captcha alert mail.
   */
  private fun captchaHitReportUrl(renderProcessor: FormRenderProcessor): String {
    val base = pluginBase(renderProcessor)
    return if (base.isEmpty()) {
      ""
    } else {
      "$base/plugin?name=${GuardianCaptchaHitServletAction.SERVLET_ACTION_NAME}"
    }
  }

  /**
   * URL the **browser** calls to obtain the public Friendly-Captcha configuration (sitekey and widget
   * presentation) when this server cannot resolve it itself (a frontend without DB access).
   *
   * The plugin servlet executes on the instance that owns the database, so this works without any
   * master URL and without master→frontend reachability — the same way a form on the frontend loads
   * element sources from the Local API Doc servlet.
   */
  private fun publicConfigUrl(
      renderProcessor: FormRenderProcessor,
      clientId: Long?,
      projectId: Long?,
      honeypotSwitch: GuardianScopeResolver.GuardSwitch,
      guardSwitch: GuardianScopeResolver.GuardSwitch,
  ): String {
    val base = pluginBase(renderProcessor)
    if (base.isEmpty()) {
      return ""
    }
    val client = clientId?.takeIf { it > 0L } ?: return ""
    val project = projectId?.takeIf { it > 0L }
    val projectPart = if (project == null) "" else "&project=$project"
    // The per-form honeypot switch travels in the query so the public config servlet (which runs
    // where the database lives) can resolve the lazy-vs-eager decision exactly like the master.
    // Both per-form switches travel along: the servlet applies them when it makes the decision the
    // render cannot make (it runs where the database lives).
    return "$base/plugin?name=${GuardianPublicConfigServletAction.SERVLET_ACTION_NAME}" +
        "&client=$client$projectPart&honeypot=${honeypotSwitch.wireValue}" +
        "&guard=${guardSwitch.wireValue}"
  }

  /** Context root of the plugin servlet (`/plugin?name=…` lives directly below it), or `""`. */
  private fun pluginBase(renderProcessor: FormRenderProcessor): String {
    val contextPath = facesContextPath()
    return if (contextPath.isNotBlank()) {
      contextPath.trimEnd('/')
    } else {
      // Known shape of `baseIncludeUrl`: `<context>/form/includes`. Only that exact suffix is
      // stripped, so a context path that merely ends in `/form` is never shortened.
      runCatching { renderProcessor.renderConfig.baseIncludeUrl?.toString().orEmpty() }
          .getOrDefault("")
          .trimEnd('/')
          .removeSuffix("/form/includes")
    }
  }

  /** Context path of the current Faces request (e.g. `/xima-formcycle`), or `""` outside JSF. */
  private fun facesContextPath(): String =
      runCatching {
            val facesContextClass = Class.forName("javax.faces.context.FacesContext")
            val current =
                facesContextClass.getMethod("getCurrentInstance").invoke(null)
                    ?: return@runCatching ""
            val externalContext =
                facesContextClass.getMethod("getExternalContext").invoke(current)
                    ?: return@runCatching ""
            Class.forName("javax.faces.context.ExternalContext")
                .getMethod("getRequestContextPath")
                .invoke(externalContext) as? String ?: ""
          }
          .getOrDefault("")

  /**
   * Effective number of decoys for this render.
   *
   * Precedence: form-level random range > form-level fixed count > configured random range > configured
   * fixed count > [GuardianFormValidation.DEFAULT_HONEYPOT_FIELDS]. Bounds are clamped to
   * `1..MAX_HONEYPOT_FIELDS` so a misconfigured form can never render zero (or absurdly many) decoys.
   */
  private fun resolveHoneypotCount(
      settings: GuardianSettings?,
      count: Int?,
      random: Boolean,
      min: Int?,
      max: Int?,
  ): Int {
    if (random) {
      val low =
          (min ?: settings?.honeypotMin ?: 1).coerceIn(1, GuardianSettings.MAX_HONEYPOT_FIELDS)
      val high =
          (max ?: settings?.honeypotMax ?: low).coerceIn(low, GuardianSettings.MAX_HONEYPOT_FIELDS)
      return if (low == high) low else kotlin.random.Random.Default.nextInt(low, high + 1)
    }
    return count
        ?: settings?.honeypotFieldCountToInject()
        ?: GuardianFormValidation.DEFAULT_HONEYPOT_FIELDS
  }

  /** Normalises the loosely typed render-config ids (`Long`, `Int`, `String`) to a mandant id. */
  private fun longOf(value: Any?): Long? =
      when (value) {
        is Number -> value.toLong().takeIf { it > 0L }
        is String -> value.trim().toLongOrNull()?.takeIf { it > 0L }
        else -> null
      }
}
