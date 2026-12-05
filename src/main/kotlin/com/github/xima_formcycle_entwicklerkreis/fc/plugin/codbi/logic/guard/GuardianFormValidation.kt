package com.github.xima_formcycle_entwicklerkreis.fc.plugin.codbi.logic.guard

import com.github.xima_formcycle_entwicklerkreis.fc.plugin.codbi.logic.CodbiFormProperties
import com.github.xima_formcycle_entwicklerkreis.fc.plugin.codbi.logic.mirror.MirrorFormAccess
import de.xima.fc.interfaces.form.IFormRequestContext
import de.xima.fc.interfaces.plugin.param.form.IPluginFormPreProcessParams
import java.util.concurrent.ConcurrentHashMap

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
 */
class GuardianFormValidation(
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
    val credentials = GuardianConfigProvider.current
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
    val published = GuardianPublication.isPublished(runCatching { context.formVersion }.getOrNull())

    // (1) Honeypot module — independent of the captcha configuration.
    if (honeypotTriggered(params, context, guardSwitch, settings, published)) {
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

    // (2) Friendly Captcha module. The scope now comes from the per-mandant settings page; the
    // deployment-wide plugin property remains the fallback for deployments without a row.
    val captchaScope = settings?.captchaProtectionScope ?: credentials.scope
    val protected = GuardianScopeResolver().isProtected(guardSwitch, captchaScope, published)

    val localNodePresent =
        if (protected && credentials.isConfigured) {
          hasLocalGuardianNode(context)
        } else {
          false
        }

    val token = readToken(params, context)
    val decision = decide(protected, credentials, localNodePresent, token)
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

  /** Result of [check]. */
  data class SubmissionCheck(val continueProcessing: Boolean)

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
  ): Boolean = decide(protected, credentials, localNodePresent, token).continueProcessing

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

    val verdict = verifier(credentials, GuardianProof(response = token))
    if (verdict.ok) {
      rememberAccepted(token)
      return Decision(continueProcessing = true, outcome = OUTCOME_OK)
    }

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

    GuardianAlertPolicy.onBlocked(
        projectId = projectId,
        tenantId = tenantId,
        formKey = formKey,
        outcome = outcome,
        errorCode = errorCode,
        settings = settings)

    runCatching { context.setContinueProcessing(false) }
  }

  /**
   * Whether the honeypot module applies to this submission **and** a decoy field arrived filled.
   *
   * The module is only consulted when the resolved scope covers the form; a switched-off module
   * resolves to [CodbiFormProtectionScope.OFF] and therefore never triggers.
   */
  private fun honeypotTriggered(
      params: IPluginFormPreProcessParams,
      context: IFormRequestContext,
      guardSwitch: GuardianScopeResolver.GuardSwitch,
      settings: GuardianSettings?,
      published: Boolean,
  ): Boolean {
    val scope = settings?.honeypotProtectionScope ?: CodbiFormProtectionScope.OFF
    if (!GuardianScopeResolver().isProtected(guardSwitch, scope, published)) {
      return false
    }
    return honeypotFieldsFilled(params, context)
  }

  /**
   * Whether any decoy field arrived filled.
   *
   * The number of decoys is configurable, so their names are matched by the shared prefix
   * [HONEYPOT_PREFIX] across all posted-value maps instead of a fixed name list.
   */
  private fun honeypotFieldsFilled(
      params: IPluginFormPreProcessParams,
      context: IFormRequestContext,
  ): Boolean {
    val formData = runCatching { context.formData }.getOrNull()
    val valueParameters = runCatching { context.parameterWrapper?.valueParameters }.getOrNull()
    val maps: List<Map<String, *>?> =
        listOf(
            runCatching { formData?.requestDataMap }.getOrNull(),
            runCatching { formData?.fieldValuesMap }.getOrNull(),
            runCatching { valueParameters?.valuesMap }.getOrNull(),
            runCatching { valueParameters?.prozessParameterMap }.getOrNull(),
            runCatching { valueParameters?.renderParameterMap }.getOrNull(),
        )
    for (map in maps) {
      if (map == null) continue
      for ((key, value) in map) {
        if (key.startsWith(HONEYPOT_PREFIX) && firstNonBlank(value).isNotBlank()) {
          return true
        }
      }
    }
    // Fallback for a value that only reaches the user-data JSON.
    val userData = runCatching { params.userData }.getOrNull()
    return runCatching {
          (1..GuardianSettings.MAX_HONEYPOT_FIELDS).any {
            !userData?.getString(HONEYPOT_PREFIX + it).isNullOrBlank()
          }
        }
        .getOrDefault(false)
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
     * Prefix of every injected decoy input name (`codbi-hp-1`, `codbi-hp-2`, …). The server matches
     * posted fields by this prefix, so the configurable/random decoy count needs no name registry.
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

    /** Upper bound for the acceptance cache; entries also expire by [ACCEPTED_TTL_MS]. */
    private const val MAX_CACHED_TOKENS: Int = 4096

    /** Shared instance used by the pre-process plugin. */
    val default: GuardianFormValidation = GuardianFormValidation()

    /** Token -> acceptance timestamp (single-use proofs must not be re-verified). */
    private val acceptedTokens = ConcurrentHashMap<String, Long>()
  }
}
