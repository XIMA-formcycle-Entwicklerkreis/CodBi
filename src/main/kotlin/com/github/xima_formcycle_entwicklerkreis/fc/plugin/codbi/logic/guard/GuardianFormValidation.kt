package com.github.xima_formcycle_entwicklerkreis.fc.plugin.codbi.logic.guard

import com.github.xima_formcycle_entwicklerkreis.fc.plugin.codbi.logic.CodbiFormProperties
import com.github.xima_formcycle_entwicklerkreis.fc.plugin.codbi.logic.mirror.MirrorFormAccess
import de.xima.fc.interfaces.form.IFormRequestContext
import de.xima.fc.interfaces.plugin.param.form.IPluginFormPreProcessParams
import java.util.concurrent.ConcurrentHashMap
import org.slf4j.LoggerFactory

/**
 * **Always-on server-side validation** of the Guardian protection modules on every submission of a
 * protected form.
 *
 * Two modules are enforced here, both resolved from the per-mandant
 * [CodbiGuardianSettings][GuardianSettingsResolver] row (the deployment-wide plugin property is only
 * the fallback for deployments that have no settings row yet):
 *
 * 1. **Honeypot** — a filled decoy field is a hard block (`source = HONEYPOT`). The decoys are
 *    injected at render time by [com.github.xima_formcycle_entwicklerkreis.fc.plugin.codbi.logic
 *    .FormRenderProcessor.insertHoneypotFields] and are deliberately *not* FORMCYCLE form elements.
 * 2. **Friendly Captcha** — the submitted `codbi-guard-token` is verified against the vendor when the
 *    form is protected, no local Guardian workflow node exists and the deployment is configured.
 *
 * Both checks are server-side and never trust the client. A preview/draft/save request is ignored so
 * it can never consume a single-use proof.
 *
 * The verifier is injectable so the decision logic can be unit tested without any network access.
 *
 * @param relay Master verification relay used on a **frontend** server — it asks the master, which
 *   owns the database secret and (normally) has internet egress. See [decideWithRelay].
 * @param verifier Performs the direct vendor verification (default: [GuardianVerifyService]). Kept
 *   LAST so the existing trailing-lambda construction (`GuardianFormValidation { _, _ -> … }`)
 *   keeps overriding the verifier, as every existing test does.
 */
class GuardianFormValidation(
    private val relay: (Long?, String) -> GuardianVerdict? =
        { clientId, proof -> GuardianRemoteVerify.verify(clientId, proof) },
    private val verifier: (GuardianCredentials, GuardianProof) -> GuardianVerdict =
        { credentials, proof -> GuardianVerifyService().verify(credentials, proof) },
) {

  /**
   * Returns `false` when the current submission must be aborted (filled honeypot or missing/invalid
   * proof).
   *
   * Never throws: any unexpected introspection failure falls back to `true` so a plugin bug can
   * never lock users out of an otherwise valid form. Verification decisions themselves are made by
   * [GuardianVerifyService] and are never trusted from the client.
   */
  fun shouldContinue(params: IPluginFormPreProcessParams?): Boolean = check(params).continueProcessing

  /**
   * Like [shouldContinue], but also reports the outcome so the caller can remember it in the session
   * for the next render.
   */
  fun check(params: IPluginFormPreProcessParams?): SubmissionCheck {
    val context = params?.formRequestContext ?: return SubmissionCheck(continueProcessing = true)
    if (isNonSubmittingRequest(context)) {
      return SubmissionCheck(continueProcessing = true)
    }

    val properties =
        runCatching { context.formVersion?.formProperties?.let { CodbiFormProperties(it) } }.getOrNull()
    val guardSwitch = properties?.guardSwitch ?: GuardianScopeResolver.GuardSwitch.AUTO

    // Identifiers shared by both modules (audit trail + settings lookup).
    val projectId = runCatching { context.projekt?.id }.getOrNull()
    val formKey = runCatching { projectId?.let { MirrorFormAccess.formKey(it) } }.getOrNull()
    val tenantId = runCatching { context.projekt?.mandant?.id }.getOrNull()
    val settings =
        runCatching {
              GuardianSettingsResolver.resolve(MirrorFormAccess.systemContext(), projectId, tenantId)
            }
            .getOrNull()
    // Credentials precedence per field, highest first: form's CodBi panel > mandant row > system row
    // > deployment plugin property (the base instance). Verification below therefore uses the very
    // same credentials the widget was rendered with.
    val credentials =
        GuardianConfigProvider.current
            .withSettingsCredentials(
                settingsSiteKey = settings?.captchaSitekey.orEmpty(),
                settingsSecret = settings?.captchaSecret.orEmpty())
            .withFormCredentials(
                siteKey = properties?.guardSitekey.orEmpty(),
                secret = properties?.guardSecret.orEmpty())
    // PUBLIC state — from FORMCYCLE's own data for the project of THIS request. The pre-process phase
    // has the initialized `Projekt` entity (`context.projekt`), so no API round-trip is needed:
    // active version + release status + online decide it (`GuardianPublicationService`). Render
    // flags are deliberately NOT used here (`isPublish()` only describes the page request, and an
    // active version exists for drafts too). Order: entity → id lookup → request type → fail-safe.
    val requestType = runCatching { context.requestType?.name }.getOrNull()
    val entityPublication =
        GuardianPublicationService.resolve(
            runCatching { context.projekt }.getOrNull(), projectId)
    val idPublication =
        if (entityPublication == null) GuardianPublicationService.resolve(projectId) else null
    val publishedSource =
        when {
          entityPublication != null -> "request.projekt"
          idPublication != null -> "projekt/EM"
          else -> "unavailable(fail-safe)"
        }
    val published =
        entityPublication?.published
            ?: idPublication?.published
            ?: when (requestType) {
              "PREVIEW" -> false
              else -> true
            }

    // Diagnostic for CodBi-managed forms only. It answers the one question that decides whether a
    // decoy CAN be enforced at all: did the posted request contain the decoy fields, and which
    // protection scope/switch was resolved for this submission? Aggregates and our OWN field names
    // only — never visitor data.
    if (properties?.enabled == true) {
      logSubmissionDiagnostics(params, context, guardSwitch, settings, published, publishedSource)
    }

    // (1) Honeypot module — independent of the captcha configuration.
    if (honeypotTriggered(params, context, guardSwitch, settings, published, formKey, properties)) {
      block(
          context = context,
          projectId = projectId,
          formKey = formKey,
          tenantId = tenantId,
          settings = settings,
          outcome = OUTCOME_HONEYPOT,
          errorCode = null,
          tokenLength = 0,
          source = CodbiGuardianFailure.SOURCE_HONEYPOT)
      return SubmissionCheck(continueProcessing = false)
    }

    // (2) Friendly Captcha module. The per-mandant module switch is an absolute kill switch (see
    // `GuardianSettings.captchaProtectedByModule`): a switched-off module must not block submissions
    // either, even when the form forces `ON`. Only when no settings row is resolvable does the
    // deployment-wide plugin-property scope apply.
    // "Do not secure forms on master server" (default on) resolves the scope to OFF on the master, so
    // an editor's submission there is never blocked - matching the widget decision at render time.
    val onMaster = GuardianServerRole.isMaster
    val captchaScope = settings?.captchaProtectionScopeOnServer(onMaster) ?: credentials.scope
    val captchaSkipped = settings?.captchaSkippedOnMaster(onMaster) ?: onMaster
    val protected =
        !captchaSkipped &&
            (settings?.captchaProtectedByModule(guardSwitch, published, onMaster)
                ?: GuardianScopeResolver().isProtected(guardSwitch, captchaScope, published))

    val localNodePresent =
        if (protected && credentials.isConfigured) {
          hasLocalGuardianNode(context)
        } else {
          false
        }

    val token = readToken(params, context)
    val decision = decideWithRelay(protected, credentials, localNodePresent, token, tenantId)
    // Diagnostic for EVERY protected or held submission - deliberately NOT gated on the form's CodBi
    // switch (the Guardian also protects CodBi-disabled forms, and a rejected submission is exactly
    // the case an administrator must be able to diagnose from the log). Aggregates only: no payload,
    // no visitor identifier. A block is logged at WARN so it cannot be missed.
    if (protected || !decision.continueProcessing) {
      runCatching {
            val message =
                "[Guardian] guard-decision: protected={} tokenLength={} continue={} " +
                    "outcome={} error={}"
            if (decision.continueProcessing) {
              log.info(
                  message, protected, token.length, true, decision.outcome.orEmpty(), "none")
            } else {
              log.warn(
                  message,
                  protected,
                  token.length,
                  false,
                  decision.outcome.orEmpty(),
                  decision.errorCode ?: "none")
            }
          }
          .getOrNull()
    }
    if (decision.continueProcessing) {
      return SubmissionCheck(continueProcessing = true)
    }

    block(
        context = context,
        projectId = projectId,
        formKey = formKey,
        tenantId = tenantId,
        settings = settings,
        outcome = decision.outcome.orEmpty(),
        errorCode = decision.errorCode,
        tokenLength = token.length,
        source = CodbiGuardianFailure.SOURCE_CAPTCHA)

    return SubmissionCheck(continueProcessing = false)
  }

  /**
   * Result of [check].
   *
   * [Serializable] as a safety net: this object once reached the `FormProcessData` that the master
   * sends to a frontend server over Simon (inside a pre-process plugin's anonymous return value) and
   * broke every frontend submission with `NotSerializableException`. The plugin now returns
   * FORMCYCLE's own `PluginGenericFormProcessingRetVal` instead — plugin classes are not even
   * loadable by the frontend's webapp classloader — but the value object stays serializable so no
   * future transport can trip over it.
   */
  data class SubmissionCheck(val continueProcessing: Boolean) : java.io.Serializable {
    companion object {
      private const val serialVersionUID: Long = 1L
    }
  }

  /**
   * Pure decision used by [shouldContinue] and the unit tests.
   *
   * @return `true` when processing may continue; `false` when the submission must be aborted.
   */
  internal fun evaluate(
      protected: Boolean,
      credentials: GuardianCredentials,
      localNodePresent: Boolean,
      token: String,
      clientId: Long? = null,
  ): Boolean =
      decideWithRelay(protected, credentials, localNodePresent, token, clientId).continueProcessing

  /**
   * [decide] plus the **master verification relay** for frontend servers.
   *
   * A FORMCYCLE frontend usually sits in a DMZ without internet egress, so its direct siteverify can
   * only fail with [EGuardianErrorCode.GUA_6] (transport). Rejecting on that verdict blocks every
   * legitimate submission through the frontend — the reported "the form loads very long, then a white
   * page" while the same form worked from the master. Two rules apply:
   *
   * 1. **On a frontend the relay is tried FIRST** ([GuardianVerifyServletAction] on the master, which
   *    owns the database secret and normally has egress). The direct vendor call then only runs when
   *    the relay produced no verdict at all, so the visitor does not wait through the frontend's
   *    10 s + 10 s timeouts before anything happens.
   * 2. **A transport error is never the final word**: the proof is handed to the relay once and its
   *    verdict — accept OR reject — replaces [EGuardianErrorCode.GUA_6]. Only a verification that
   *    actually ran and rejected (GUA_1…GUA_5) blocks; such a proof is never laundered through the
   *    master.
   *
   * @param clientId the mandant id the settings row is keyed by; `null` disables the relay.
   */
  private fun decideWithRelay(
      protected: Boolean,
      credentials: GuardianCredentials,
      localNodePresent: Boolean,
      token: String,
      clientId: Long?,
  ): Decision {
    // On a FRONTEND the master is the better FIRST responder: it owns the database secret and
    // (normally) has internet egress, while the frontend's own call would first burn 10 s + 10 s of
    // connect/read timeouts before failing - that is the "the form loads very long, then a white
    // page" report. `decide` keeps every early-out (module switch, local node, cached acceptance),
    // so only a real verification runs here.
    if (isFrontendServer()) {
      val relayed =
          decide(protected, credentials, localNodePresent, token) { _, proof ->
            relay(clientId, proof.response)
                ?: GuardianVerdict.rejected(EGuardianErrorCode.GUA_6)
          }
      if (relayed.errorCode != EGuardianErrorCode.GUA_6.wireCode) {
        return relayed
      }
      log.warn(
          "[Guardian] verification via the master relay produced no verdict - trying the vendor " +
              "directly from this frontend")
    }

    val decision = decide(protected, credentials, localNodePresent, token)
    if (decision.continueProcessing || decision.errorCode != EGuardianErrorCode.GUA_6.wireCode) {
      return decision
    }
    // The direct call could not reach the vendor. Ask the master once; its verdict (accept OR
    // reject) replaces the transport error. A genuine rejection never reaches this point.
    val relayed = runCatching { relay(clientId, token) }.getOrNull() ?: return decision
    log.info(
        "[Guardian] local verification could not reach the vendor; relayed verdict ok={} error={}",
        relayed.ok,
        relayed.error?.wireCode ?: "none")
    if (relayed.ok) {
      rememberAccepted(token)
      return Decision(continueProcessing = true, outcome = OUTCOME_OK)
    }
    return Decision(
        continueProcessing = false,
        outcome = decision.outcome,
        errorCode = relayed.error?.wireCode ?: decision.errorCode)
  }

  /** `true` on a FORMCYCLE frontend (REMOTE) server; `false` for the master and in unit tests. */
  private fun isFrontendServer(): Boolean = !GuardianServerRole.isMaster

  /**
   * The single decision point of the captcha check.
   *
   * Returns whether processing may continue **and**, when it may not, the classification used for
   * the audit trail (`MISSING` = no token at all, `FAULTY` = token present but rejected) plus the
   * mapped vendor error code.
   */
  private fun decide(
      protected: Boolean,
      credentials: GuardianCredentials,
      localNodePresent: Boolean,
      token: String,
      verify: (GuardianCredentials, GuardianProof) -> GuardianVerdict = verifier,
  ): Decision {
    if (!protected || !credentials.isConfigured) {
      return Decision(continueProcessing = true)
    }
    if (localNodePresent) {
      // The local Guardian workflow node verifies and routes the token itself. Verifying here too
      // would consume the single-use proof before the node sees it.
      return Decision(continueProcessing = true)
    }
    if (isRecentlyAccepted(token)) {
      // A previous pass (validation + final submit) already accepted this exact proof. Friendly
      // Captcha tokens are single-use, so a second siteverify would report a duplicate.
      return Decision(continueProcessing = true, outcome = OUTCOME_OK)
    }

    // Time the round-trip: a slow verification is what makes a form feel like it hangs and, on a
    // master that serves a frontend over Simon, what starves concurrent remote calls. WARN makes the
    // measurement visible without a profiler.
    val startedAt = System.currentTimeMillis()
    val verdict = verify(credentials, GuardianProof(response = token))
    val elapsedMs = System.currentTimeMillis() - startedAt
    if (elapsedMs > SLOW_VERIFICATION_MS) {
      log.warn(
          "[Guardian] proof verification took {} ms (budget {} ms inside a form request) - check " +
              "the egress latency to the verification endpoint / the relay",
          elapsedMs,
          SLOW_VERIFICATION_MS)
    }
    if (verdict.ok) {
      rememberAccepted(token)
      return Decision(continueProcessing = true, outcome = OUTCOME_OK)
    }

    // NOTE: a verdict that is merely "already redeemed / stale" (GUA_4/GUA_5) must NOT auto-accept the
    // submission. Friendly CAPTCHA V1 reports unknown/malformed `solution` values themselves as
    // `timeout_or_duplicate`, so a tampered (never-valid) token would otherwise sail through as if it
    // were a legitimate re-presentation. A genuine multi-stage/AJAX workflow that re-presents the SAME
    // single-use proof is already handled above by `isRecentlyAccepted`/`rememberAccepted` (the earlier
    // stage accepted and cached the proof, so this second post passes at that point) - it never reaches
    // this branch. Therefore any failure here, including GUA_4/GUA_5 for a token we have not accepted
    // in this session, is a block.

    val outcome = if (token.isBlank()) OUTCOME_MISSING else OUTCOME_FAULTY
    return Decision(continueProcessing = false, outcome = outcome, errorCode = verdict.error?.wireCode)
  }

  /** Outcome of one form-level decision, also used for the audit trail. */
  private data class Decision(
      val continueProcessing: Boolean,
      val outcome: String? = null,
      val errorCode: String? = null,
  )

  /**
   * Records the block, runs the alert policy and cancels processing.
   *
   * FORMCYCLE answers a cancelled pre-process plugin with its own page: `processSubmit` calls
   * `FormResponder.commonError(ctx)` when the process is cancelled. No custom page is produced.
   */
  private fun block(
      context: IFormRequestContext,
      projectId: Long?,
      formKey: String?,
      tenantId: Long?,
      settings: GuardianSettings?,
      outcome: String,
      errorCode: String?,
      tokenLength: Int,
      source: String,
  ) {
    // Audit trail: one row per blocked submission (no token, no IP, no user agent).
    GuardianFailureLog.record(
        projectId = projectId,
        formKey = formKey,
        outcome = outcome,
        errorCode = errorCode,
        tokenLength = tokenLength,
        source = source)

    // `source` selects the alert channel: HONEYPOT blocks use the honeypot's own mail settings,
    // everything else the Friendly Captcha alert settings.
    GuardianAlertPolicy.onBlocked(
        projectId = projectId,
        tenantId = tenantId,
        formKey = formKey,
        outcome = outcome,
        errorCode = errorCode,
        settings = settings,
        source = source)

    runCatching { context.setContinueProcessing(false) }
  }

  /**
   * Whether the honeypot module applies to this submission **and** a decoy field arrived filled.
   *
   * The module is only consulted when the resolved scope covers the form; a switched-off module (or
   * "do not secure forms on master server" on the master) resolves to
   * [CodbiFormProtectionScope.OFF] and therefore never triggers.
   */
  private fun honeypotTriggered(
      params: IPluginFormPreProcessParams,
      context: IFormRequestContext,
      guardSwitch: GuardianScopeResolver.GuardSwitch,
      settings: GuardianSettings?,
      published: Boolean,
      formKey: String?,
      properties: CodbiFormProperties?,
  ): Boolean {
    // The form's OWN honeypot switch wins: OFF disables the module for this form, ON forces it.
    val honeypotSwitch =
        properties?.guardHoneypotSwitch ?: GuardianScopeResolver.GuardSwitch.AUTO
    if (honeypotSwitch == GuardianScopeResolver.GuardSwitch.OFF) {
      // The form explicitly opted out; the decoys can only be leftovers of an older render.
      return false
    }
    // "Do not secure forms on master server": no enforcement on the master, even for a form that
    // forces the honeypot ON there.
    if (settings?.honeypotSkippedOnMaster(GuardianServerRole.isMaster) ?: GuardianServerRole.isMaster) {
      return false
    }
    val filled = honeypotFieldsFilled(params, context)
    if (filled.isEmpty()) {
      return false
    }
    if (guardSwitch == GuardianScopeResolver.GuardSwitch.OFF &&
        honeypotSwitch != GuardianScopeResolver.GuardSwitch.ON) {
      return false
    }
    // A decoy is ONLY injected when the module covered the form at render time, so a filled decoy is
    // proof that the module was active. The settings row therefore must not be able to switch the
    // check off at submit time: if it cannot be resolved here (no row, a lazy mandant proxy, a
    // transient database problem) the filled decoy alone blocks the submission. Only a *resolved*
    // settings row may narrow the decision (e.g. the admin switched the module off in between),
    // and the form's ON switch overrides even that.
    val resolvedScope = settings?.honeypotProtectionScopeOnServer(GuardianServerRole.isMaster)
    if (honeypotSwitch != GuardianScopeResolver.GuardSwitch.ON &&
        resolvedScope != null &&
        !GuardianScopeResolver().isProtected(guardSwitch, resolvedScope, published)) {
      return false
    }
    log.info(
        "[Guardian] honeypot decoy filled -> submission blocked (form={}, fields={})",
        formKey,
        filled.joinToString(","))
    return true
  }

  /**
   * Names of the decoy fields that arrived **filled** (empty when the submission looks clean).
   *
   * Decoy names are random per render ([HoneypotDecoys]), so the names are taken from the **signed
   * manifest** that the render injected alongside them. Its field name is random too, which is why the
   * manifest is located by scanning the posted *values* for one whose signature validates — there is
   * no prefix or field name left to match against.
   *
   * Renders from older plugin versions used `codbi-hp-<index>`; those are still detected through
   * [HONEYPOT_PREFIX] when no valid manifest arrives (cache/CDN serving an old page, or a client that
   * strips hidden inputs).
   *
   * The raw request parameter map is consulted first: FORMCYCLE only exposes modelled form elements
   * through `formData`, while the injected decoys are plain inputs that exist solely in the POST body.
   */
  private fun honeypotFieldsFilled(
      params: IPluginFormPreProcessParams,
      context: IFormRequestContext,
  ): List<String> {
    val formData = runCatching { context.formData }.getOrNull()
    val valueParameters = runCatching { context.valueParameters }.getOrNull()
    val wrapperValueParameters = runCatching { context.parameterWrapper?.valueParameters }.getOrNull()
    val maps: List<Map<*, *>?> =
        listOf(
            rawRequestParameters(),
            runCatching { valueParameters?.valuesMap }.getOrNull(),
            runCatching { formData?.requestDataMap }.getOrNull(),
            runCatching { formData?.fieldValuesMap }.getOrNull(),
            runCatching { wrapperValueParameters?.valuesMap }.getOrNull(),
            runCatching { valueParameters?.prozessParameterMap }.getOrNull(),
            runCatching { valueParameters?.renderParameterMap }.getOrNull(),
        )
    val userData = runCatching { params.userData }.getOrNull()
    val filled = LinkedHashSet<String>()
    val manifestNames = findManifestNames(maps)
    if (manifestNames != null) {
      for (map in maps) {
        if (map == null) continue
        for ((key, value) in map) {
          val name = key?.toString().orEmpty()
          if (name in manifestNames && firstNonBlank(value).isNotBlank()) {
            filled.add(name)
          }
        }
      }
      // Fallback for a value that only reaches the user-data JSON.
      for (name in manifestNames) {
        if (!runCatching { userData?.getString(name) }.getOrNull().isNullOrBlank()) {
          filled.add(name)
        }
      }
      return filled.toList()
    }
    // Legacy renders (`codbi-hp-1..N`, matched by prefix).
    for (map in maps) {
      if (map == null) continue
      for ((key, value) in map) {
        val name = key?.toString().orEmpty()
        if (name.startsWith(HONEYPOT_PREFIX) && firstNonBlank(value).isNotBlank()) {
          filled.add(name)
        }
      }
    }
    for (index in 1..GuardianSettings.MAX_HONEYPOT_FIELDS) {
      val name = HONEYPOT_PREFIX + index
      if (!runCatching { userData?.getString(name) }.getOrNull().isNullOrBlank()) {
        filled.add(name)
      }
    }
    return filled.toList()
  }

  /**
   * Finds the decoy manifest among the posted values and returns the names it declares.
   *
   * The manifest field name is random, so every value is probed: a value is a manifest iff it parses
   * (version marker, name list and a valid signature). Returns `null` when none is present, in which
   * case the legacy prefix matching applies.
   */
  private fun findManifestNames(maps: List<Map<*, *>?>): Set<String>? {
    for (map in maps) {
      if (map == null) continue
      for ((_, value) in map) {
        val text = firstNonBlank(value)
        if (!text.startsWith(HoneypotDecoys.VERSION + ".")) {
          continue
        }
        val names = HoneypotDecoys.parseManifest(text)
        if (names != null) {
          return names.toSet()
        }
      }
    }
    return null
  }

  /**
   * The **raw** POST parameters of the current request, read through the Faces context.
   *
   * Deliberately reflection-based (no compile dependency on the Faces API) and fail-quiet: the
   * honeypot decoys are not FORMCYCLE form elements, so `formData` may not contain them even though
   * the browser posted them.
   */
  private fun rawRequestParameters(): Map<*, *> =
      runCatching {
            val facesContextClass =
                FACES_CONTEXT_CLASSES.asSequence()
                    .mapNotNull { runCatching { Class.forName(it) }.getOrNull() }
                    .firstOrNull() ?: return@runCatching EMPTY_PARAMETERS
            val current = facesContextClass.getMethod("getCurrentInstance").invoke(null)
            if (current == null) return@runCatching EMPTY_PARAMETERS
            val external =
                facesContextClass.getMethod("getExternalContext").invoke(current)
                    ?: return@runCatching EMPTY_PARAMETERS
            external.javaClass.getMethod("getRequestParameterMap").invoke(external) as? Map<*, *>
                ?: EMPTY_PARAMETERS
          }
          .getOrDefault(EMPTY_PARAMETERS)

  /**
   * Logs one informational line per submission of a CodBi-managed form: how many raw parameters
   * arrived, which of CodBi's own fields were among them, which decoys were filled, and how the
   * honeypot scope resolved. This makes a "the honeypot does not block" report diagnosable without
   * attaching a debugger — either the decoy never reached the server, or the module did not apply.
   */
  private fun logSubmissionDiagnostics(
      params: IPluginFormPreProcessParams,
      context: IFormRequestContext,
      guardSwitch: GuardianScopeResolver.GuardSwitch,
      settings: GuardianSettings?,
      published: Boolean,
      publishedSource: String,
  ) {
    runCatching {
      val raw = rawRequestParameters()
      val formData = runCatching { context.formData }.getOrNull()
      val valueParameters = runCatching { context.valueParameters }.getOrNull()
      val wrapperValueParameters =
          runCatching { context.parameterWrapper?.valueParameters }.getOrNull()
      // `userData` is a fastjson JSONObject (not a Kotlin Map), so its key set is read reflectively.
      val userJson = runCatching { params.userData }.getOrNull()
      val userKeys: List<String> =
          runCatching {
                val keys = userJson?.javaClass?.getMethod("keySet")?.invoke(userJson) as? Collection<*>
                keys?.mapNotNull { it?.toString() }.orEmpty()
              }
              .getOrDefault(emptyList())
      fun codbiKeys(keys: Collection<String>?): List<String> =
          keys.orEmpty().filter { it.startsWith("codbi") }.sorted()
      // `-1` = no signed decoy manifest arrived (legacy render or the hidden field was stripped), in
      // which case the prefix fallback applies. Any other value is the number of decoy names the
      // manifest declared, i.e. proof that this page was rendered by the current plugin version.
      val manifestDecoys =
          findManifestNames(
                  listOf(
                      raw,
                      valueParameters?.valuesMap,
                      formData?.requestDataMap,
                      formData?.fieldValuesMap,
                      wrapperValueParameters?.valuesMap))
              ?.size
              ?: -1
      log.info(
          "[Guardian] submit: requestType={} publication={} published={} faces={}{} vp={}{} " +
              "pwVp={}{} reqData={}{} fieldValues={}{} userData={} manifestDecoys={} filled={} " +
              "scope={} switch={} settingsResolved={}",
          runCatching { context.requestType?.name }.getOrNull(),
          publishedSource,
          published,
          raw.size,
          codbiKeys(raw.keys.mapNotNull { it?.toString() }),
          valueParameters?.valuesMap?.size ?: -1,
          codbiKeys(valueParameters?.valuesMap?.keys),
          wrapperValueParameters?.valuesMap?.size ?: -1,
          codbiKeys(wrapperValueParameters?.valuesMap?.keys),
          formData?.requestDataMap?.size ?: -1,
          codbiKeys(formData?.requestDataMap?.keys),
          formData?.fieldValuesMap?.size ?: -1,
          codbiKeys(formData?.fieldValuesMap?.keys),
          codbiKeys(userKeys),
          manifestDecoys,
          honeypotFieldsFilled(params, context),
          settings?.honeypotProtectionScopeOnServer(GuardianServerRole.isMaster),
          guardSwitch,
          settings != null)
    }
  }

  /** Unwraps the differently shaped posted values (`String`, `List<String>`, `Array<String>`) to text. */
  private fun firstNonBlank(value: Any?): String =
      when (value) {
        null -> ""
        is String -> value.trim()
        is Collection<*> -> value.asSequence().map { firstNonBlank(it) }.firstOrNull { it.isNotBlank() }.orEmpty()
        is Array<*> -> value.asSequence().map { firstNonBlank(it) }.firstOrNull { it.isNotBlank() }.orEmpty()
        else -> value.toString().trim()
      }

  /** A preview/draft/save request must never consume a proof token. */
  private fun isNonSubmittingRequest(context: IFormRequestContext): Boolean =
      runCatching { context.isPreview || context.isPreviewWithoutSave || context.isSaveOnly }
          .getOrDefault(false)

  /**
   * Reads the anti-bot token the client widget wrote into the hidden form field.
   *
   * The container/hidden input is injected into the rendered markup and is **not** a FORMCYCLE form
   * element, so `formData.getStringValue(...)` (which only reads `fieldValuesMap`) does not
   * necessarily expose it. The raw `requestDataMap` of the form data adapter does contain every
   * posted field; the value parameters / user-data JSON are additional fallbacks.
   */
  private fun readToken(params: IPluginFormPreProcessParams, context: IFormRequestContext): String =
      readField(params, context, TOKEN_FIELD)

  /**
   * Reads one posted field with the same layered lookup used for the token. Honeypot decoys live in
   * the raw request data only, which is why the field helper is shared.
   */
  private fun readField(
      params: IPluginFormPreProcessParams,
      context: IFormRequestContext,
      field: String,
  ): String {
    val formData = runCatching { context.formData }.getOrNull()
    val parameterWrapper = runCatching { context.parameterWrapper }.getOrNull()
    val valueParameters = runCatching { parameterWrapper?.valueParameters }.getOrNull()
    val userData = runCatching { params.userData }.getOrNull()

    val candidates: List<String?> =
        listOf(
            // Canonical lookup (works when the field is modelled as a form element).
            runCatching { formData?.getStringValue(field) }.getOrNull(),
            // Raw posted fields (the injected hidden input lives here).
            runCatching { formData?.requestDataMap?.get(field)?.firstOrNull() }.getOrNull(),
            runCatching {
                  // fieldValuesMap stores `List<String[]>` per field; unwrap the first value.
                  formData?.fieldValuesMap?.get(field)?.firstOrNull()?.firstOrNull()
                }
                .getOrNull(),
            // Request value parameters (posted values map / process / render parameters).
            runCatching { valueParameters?.getSingleValue(field) }.getOrNull(),
            runCatching { valueParameters?.valuesMap?.get(field)?.firstOrNull() }.getOrNull(),
            runCatching { valueParameters?.prozessParameterMap?.get(field)?.firstOrNull() }.getOrNull(),
            runCatching { valueParameters?.renderParameterMap?.get(field)?.firstOrNull() }.getOrNull(),
            // Last resort: the user-data JSON built for this request.
            runCatching { userData?.getString(field) }.getOrNull(),
        )

    return candidates.firstOrNull { !it.isNullOrBlank() }?.trim().orEmpty()
  }

  /**
   * Whether the form's active workflow contains a **local** `CodeGuardian` node.
   *
   * Forms with a node delegate verification and routing to it (otherwise the single-use proof would
   * be consumed twice); forms without one are verified here and blocked on failure.
   */
  private fun hasLocalGuardianNode(context: IFormRequestContext): Boolean =
      runCatching {
            val projectId = context.projekt?.id ?: return@runCatching false
            val formKey = MirrorFormAccess.formKey(projectId)
            GuardianLocalNodeDetector().hasLocalNode(MirrorFormAccess.systemContext(), formKey)
          }
          .getOrDefault(false)

  private fun isRecentlyAccepted(token: String): Boolean {
    if (token.isBlank()) return false
    val acceptedAt = acceptedTokens[token] ?: return false
    if (System.currentTimeMillis() - acceptedAt > ACCEPTED_TTL_MS) {
      acceptedTokens.remove(token)
      return false
    }
    return true
  }

  /**
   * Records a proof that the **relay** ([GuardianVerifyServletAction]) accepted.
   *
   * Friendly Captcha proofs are single-use. If the same submission is later also run through this
   * server's pre-process phase (a frontend relays the submission to the master, which processes it),
   * a second siteverify would report a duplicate and bounce a legitimate visitor. The acceptance
   * cache is JVM-wide, so sharing it here closes that window.
   */
  internal fun rememberRelayedAcceptance(token: String) {
    rememberAccepted(token)
  }

  private fun rememberAccepted(token: String) {
    if (token.isBlank()) return
    val now = System.currentTimeMillis()
    acceptedTokens[token] = now
    if (acceptedTokens.size > MAX_CACHED_TOKENS) {
      // Prune expired entries; a proof's acceptance is only reusable for its own short lifetime.
      val iterator = acceptedTokens.entries.iterator()
      while (iterator.hasNext()) {
        if (now - iterator.next().value > ACCEPTED_TTL_MS) {
          iterator.remove()
        }
      }
    }
  }

  companion object {
    /** Name of the hidden form field that carries the anti-bot token (mirrors the node/script). */
    const val TOKEN_FIELD: String = "codbi-guard-token"

    /**
     * **Legacy** decoy name prefix (`codbi-hp-1`, `codbi-hp-2`, …).
     *
     * Current renders name the decoys randomly ([HoneypotDecoys]) and declare them in a signed
     * manifest, so no pattern exists in the markup. This prefix is only kept so pages rendered by an
     * older plugin version (or served from a cache/CDN) are still detected.
     */
    const val HONEYPOT_PREFIX: String = "codbi-hp-"

    /** Default number of decoys when no settings are available. */
    const val DEFAULT_HONEYPOT_FIELDS: Int = 2

    /** Classification written to the audit trail for a verified submission. */
    const val OUTCOME_OK: String = "OK"

    /** Classification written to the audit trail when no token arrived at all. */
    const val OUTCOME_MISSING: String = "MISSING"

    /** Classification written to the audit trail when a token was present but rejected. */
    const val OUTCOME_FAULTY: String = "FAULTY"

    /** Classification written to the audit trail when a honeypot decoy field was filled. */
    const val OUTCOME_HONEYPOT: String = "HONEYPOT"

    /** How long an accepted proof may be reused for a follow-up validation pass. */
    private const val ACCEPTED_TTL_MS: Long = 10 * 60 * 1000L

    /** A verification slower than this is logged as a WARN (it runs inside the form request). */
    private const val SLOW_VERIFICATION_MS: Long = 2_000L

    /** Upper bound for the acceptance cache; entries also expire by [ACCEPTED_TTL_MS]. */
    private const val MAX_CACHED_TOKENS: Int = 4096

    /**
     * Faces-context implementations to probe for the raw request parameter map. FORMCYCLE runs on
     * `javax.faces`; the `jakarta` name is only a forward-compatible fallback.
     */
    private val FACES_CONTEXT_CLASSES: List<String> =
        listOf("javax.faces.context.FacesContext", "jakarta.faces.context.FacesContext")

    /** Shared empty fallback for the reflective request-parameter lookup. */
    private val EMPTY_PARAMETERS: Map<*, *> = emptyMap<Any?, Any?>()

    /** Logger: one informational line per honeypot hit, no payloads and no visitor identifiers. */
    private val log = LoggerFactory.getLogger(GuardianFormValidation::class.java)

    /** Shared instance used by the pre-process plugin. */
    val default: GuardianFormValidation = GuardianFormValidation()

    /** Token -> acceptance timestamp (single-use proofs must not be re-verified). */
    private val acceptedTokens = ConcurrentHashMap<String, Long>()
  }
}
