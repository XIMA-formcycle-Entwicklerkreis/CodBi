package com.github.xima_formcycle_entwicklerkreis.fc.plugin.codbi.logic.cb

import com.github.xima_formcycle_entwicklerkreis.fc.plugin.codbi.logic.cb.ai.llama.Standard
import de.xima.fc.interfaces.plugin.param.servlet.IPluginServletActionParams
import java.util.Properties

/**
 * Holds the deployment-wide CodBi **AI / System** configuration snapshot for the running server.
 *
 * The plugin reads its configuration once per plugin (re-)initialization — a request-time config page
 * servlet has no access to the plugin-level `configData.properties`. CodBi therefore caches the
 * relevant facts here (mirroring [`GuardianConfigProvider`] in the `guard` package) and re-reads them
 * on every plugin start/hot deploy, so configuration changes take effect with the next request.
 *
 * Facts exposed to the config page ([AiSystemConfigServletAction]):
 * - [activeAi] — the raw `Active_AI` plugin property (the `external` / `llama_std` / `llama_engine`
 *   keywords decide local vs. external-only operation).
 * - [localStackConfigured] — whether the local AI stack is configured in the plugin options (a local
 *   standard model URL `AI_LLAMA_STD_ModelUrl` is set, or `Active_AI` enables the local standard model
 *   via the `llama_std` keyword). When the local stack is configured, the `external` keyword is
 *   unnecessary, so the config page disables the external switch and explains why.
 *
 * @since 1.2.0
 */
object AiSystemConfigProvider {

  /** The local standard-model plugin property name (`AI_LLAMA_STD_ModelUrl`). */
  const val PROP_LOCAL_MODEL_URL: String = "AI_LLAMA_STD_ModelUrl"

  /** Plugin property prefix shared with [Standard] (`AI_LLAMA_STD_*`). */
  private const val PROP_PREFIX: String = "AI_LLAMA_STD"

  /** Prefix of the per-specialist reasoning-budget property (`AI_Assistant_ReasoningEffort_<name>`). */
  private const val REASONING_EFFORT_PREFIX: String = "AI_Assistant_ReasoningEffort_"

  /**
   * A specialist configured through the deployment plugin properties, as surfaced to the
   * *CodBi → AI → Specialists* page. Plugin-property specialists are shown read-only there (their
   * properties live in the plugin options); only their enabled switch is persisted by the page.
   *
   * @param name Case-preserving specialist name (the `data-cb-Specialist` value).
   * @param external Whether this is an external OpenAI-compatible specialist.
   * @param model Display model name (external model name, or the GGUF file name for a local model).
   * @param url Base URL for an external specialist, or the GGUF download URL for a local one.
   * @param mmprojUrl Optional mmproj download URL for a local vision-capable specialist.
   * @param maxTokens Optional per-specialist output-token limit (external only).
   * @param currency ISO 4217 currency code of the configured prices, or `null`.
   * @param pricePerMInput Price per 1,000,000 input tokens, or `null`.
   * @param pricePerMOutput Price per 1,000,000 output tokens, or `null`.
   * @param pricePerMCachedInput Discounted price per 1,000,000 cache-hit input tokens, or `null`.
   */
  data class PropertySpecialist(
      val name: String,
      val external: Boolean,
      val model: String?,
      val url: String?,
      val mmprojUrl: String? = null,
      val maxTokens: Int? = null,
      val apiKey: String? = null,
      val extraParams: String? = null,
      /** Plugin-property reasoning budget for this specialist, or `null` when unset. */
      val reasoningEffort: String? = null,
      val currency: String? = null,
      val pricePerMInput: Double? = null,
      val pricePerMOutput: Double? = null,
      val pricePerMCachedInput: Double? = null,
  )

  /** The raw `Active_AI` plugin property, or `""` when unset. */
  @Volatile
  var activeAi: String = ""
    private set

  /**
   * Specialists configured through the deployment plugin properties, parsed from
   * `AI_LLAMA_STD_SPECIALIST_XXX` (local) and `AI_LLAMA_STD_EXT_SPECIALIST_XXX` (external). Sorted by
   * name. Empty when none are configured.
   */
  @Volatile
  var configuredSpecialists: List<PropertySpecialist> = emptyList()
    private set

  /**
   * Whether the local AI stack is configured. `true` when a local standard model URL is set or the
   * `Active_AI` property contains the `llama_std` (local standard model) keyword. Defaults to `false`.
   */
  @Volatile
  var localStackConfigured: Boolean = false
    private set

  private val lock = Any()

  /**
   * Deployment-wide plugin-property defaults for the per-mandant AI settings, parsed from the plugin
   * properties at init. Survives only as the lowest-precedence fallback in the runtime resolution
   * `mandant row > system-wide row > this snapshot > hardcoded default`.
   */
  private data class PropertyDefaults(
      val queueBadgeEnabled: Boolean = false,
      val matomoUrl: String? = null,
      val matomoApiKey: String? = null,
      val matomoSiteId: String? = null,
      val matomoThresholdsUsage: String? = null,
      val matomoThresholdsDwell: String? = null,
      val matomoThresholdsCorrections: String? = null,
      val webAccessEnabled: Boolean = false,
      val maxFormReruns: Int = 2,
      val reasoningEffort: String? = null,
      val auxModel: String? = null,
      val auxModelClassify: String? = null,
      val auxModelClarify: String? = null,
      val auxModelRepair: String? = null,
      val auxModelTranslate: String? = null,
      val promptCaching: String = "false",
      val workflowExistingStructureCap: Int = 4096,
      val workflowExistingStructurePreview: Int = 128,
      val workflowDefaultFromEmail: String? = null,
      val logSensitiveElements: Set<String> = emptySet(),
      val mailEnabled: Boolean = true,
      val mailAllowedRecipients: String? = null,
      val mailMaxPerHour: Int = 10,
      val mailMaxPerSession: Int = 3,
      val mailDisclaimer: String = "AI-Generated",
      val braveSearchApiKey: String? = null,
      val braveSearchMaxResults: Int = 5,
      val braveSearchFilterResults: Boolean = false,
  )

  /** Effective Mail Bridge configuration (all values resolved; never null). */
  data class MailConfig(
      val enabled: Boolean,
      val allowedRecipients: String?,
      val maxPerHour: Int,
      val maxPerSession: Int,
      val disclaimer: String,
  )

  /** Cached deployment plugin-property defaults (lowest-precedence fallback). */
  @Volatile
  private var defaults: PropertyDefaults = PropertyDefaults()

  /** Whether the current deployment `Active_AI` value enables **external** (external-only) AI. */
  fun externalEnabledByProperty(): Boolean = activeAi.lowercase().contains("external")

  /**
   * Effective **external**-AI activation for the running server: `true` when the deployment
   * `Active_AI` property contains `external`, OR the per-mandant CodBi → AI → System switch is
   * enabled (default ON) while the local AI stack is not configured.
   *
   * This is what the `Standard` / `LLAMA` components use instead of reading `external` from `Active_AI`
   * alone, so that turning the switch on in the CodBi → AI → System page behaves exactly as if the
   * `external` keyword were set in the `Active_AI` plugin property.
   */
  fun externalActive(): Boolean {
    val settingsExternal =
        runCatching {
              AiSystemSettingsStore.load(AiSystemSettingsStore.SYSTEM_ROW_ID).settings.externalEnabled
            }
            .getOrDefault(true)
    return externalEnabledByProperty() || (settingsExternal && !localStackConfigured)
  }

  /** Per-tenant external-AI allowance: whether [mandantId] may use the external AI service. */
  fun externalActiveFor(mandantId: Long): Boolean {
    // The tenant's own switch is authoritative: per-tenant external is decided by the saved
    // external_enabled row (default ON), gated by the local-stack rule. The `external` keyword in the
    // Active_AI property is only the init-time/system fallback (see externalActive()), never a
    // per-tenant override — otherwise turning the switch off on a tenant would have no effect.
    val settingsExternal =
        runCatching { AiSystemSettingsStore.load(mandantId).settings.externalEnabled }
            .getOrDefault(true)
    return settingsExternal && !localStackConfigured
  }

  /**
   * Whether [mandantId] may use AI at all: true when external AI is enabled for it, or when a local
   * AI stack is configured (external then is unnecessary). This is the per-tenant availability gate
   * that the AI assistants honour on every request.
   */
  fun aiAvailableFor(mandantId: Long): Boolean = externalActiveFor(mandantId) || localStackConfigured

  /** Request-scoped convenience: resolves the request mandant id and delegates to [aiAvailableFor]. */
  fun aiAvailableFor(params: IPluginServletActionParams): Boolean =
      aiAvailableFor(resolveMandantId(params))

  /** Resolves the request mandant id (`clientId` first, then the backend plugin client), or `0`. */
  fun resolveMandantId(params: IPluginServletActionParams): Long {
    val viaClient = runCatching { params.clientId }.getOrNull()
    val viaPlugin =
        runCatching { params.pluginClient }
            ?.getOrNull()
            ?.let {
              runCatching { it.javaClass.getMethod("getId").invoke(it) as? Number }
                  .getOrNull()
                  ?.toLong()
            }
    return sequenceOf(viaClient, viaPlugin).filter { it != null && it > 0L }.firstOrNull() ?: 0L
  }

  // region Per-mandant effective getters (mandant row > system row > plugin property > default)

  /** The request mandant from [Standard]'s thread-local, or `0` (system-wide) when unset. */
  fun currentMandantId(): Long = Standard.instance?.currentMandantId() ?: 0L

  /** Effective queue-position badge flag for [mandantId]. */
  fun queueBadgeEnabledFor(mandantId: Long): Boolean =
      effective(
          mandantId,
          { AiFrontendSettingsStore.find(mandantId) },
          { AiFrontendSettingsStore.find(AiFrontendSettingsStore.SYSTEM_ROW_ID) },
          { it.queueBadgeEnabled },
          defaults.queueBadgeEnabled)
          ?: false

  /** Effective Matomo server URL for [mandantId]. */
  fun matomoUrlFor(mandantId: Long): String? =
      effective(
          mandantId,
          { AiMatomoSettingsStore.find(mandantId) },
          { AiMatomoSettingsStore.find(AiMatomoSettingsStore.SYSTEM_ROW_ID) },
          { it.matomoUrl },
          defaults.matomoUrl)

  /** Effective Matomo API key for [mandantId]. */
  fun matomoApiKeyFor(mandantId: Long): String? =
      effective(
          mandantId,
          { AiMatomoSettingsStore.find(mandantId) },
          { AiMatomoSettingsStore.find(AiMatomoSettingsStore.SYSTEM_ROW_ID) },
          { it.matomoApiKey },
          defaults.matomoApiKey)

  /** Effective Matomo site id for [mandantId]. */
  fun matomoSiteIdFor(mandantId: Long): String? =
      effective(
          mandantId,
          { AiMatomoSettingsStore.find(mandantId) },
          { AiMatomoSettingsStore.find(AiMatomoSettingsStore.SYSTEM_ROW_ID) },
          { it.matomoSiteId },
          defaults.matomoSiteId)

  /** Effective Matomo usage-thresholds CSV for [mandantId]. */
  fun matomoThresholdsUsageFor(mandantId: Long): String? =
      effective(
          mandantId,
          { AiMatomoSettingsStore.find(mandantId) },
          { AiMatomoSettingsStore.find(AiMatomoSettingsStore.SYSTEM_ROW_ID) },
          { it.matomoThresholdsUsage },
          defaults.matomoThresholdsUsage)

  /** Effective Matomo dwell-time-thresholds CSV for [mandantId]. */
  fun matomoThresholdsDwellFor(mandantId: Long): String? =
      effective(
          mandantId,
          { AiMatomoSettingsStore.find(mandantId) },
          { AiMatomoSettingsStore.find(AiMatomoSettingsStore.SYSTEM_ROW_ID) },
          { it.matomoThresholdsDwell },
          defaults.matomoThresholdsDwell)

  /** Effective Matomo corrections-thresholds CSV for [mandantId]. */
  fun matomoThresholdsCorrectionsFor(mandantId: Long): String? =
      effective(
          mandantId,
          { AiMatomoSettingsStore.find(mandantId) },
          { AiMatomoSettingsStore.find(AiMatomoSettingsStore.SYSTEM_ROW_ID) },
          { it.matomoThresholdsCorrections },
          defaults.matomoThresholdsCorrections)

  /** Effective design-time web-access flag for [mandantId]. */
  fun webAccessEnabledFor(mandantId: Long): Boolean =
      effective(
          mandantId,
          { AiFormAssistantSettingsStore.find(mandantId) },
          { AiFormAssistantSettingsStore.find(AiFormAssistantSettingsStore.SYSTEM_ROW_ID) },
          { it.webAccessEnabled },
          defaults.webAccessEnabled)
          ?: false

  /** Effective maximum detail-rerun count for [mandantId]. */
  fun maxFormRerunsFor(mandantId: Long): Int =
      effective(
          mandantId,
          { AiFormAssistantSettingsStore.find(mandantId) },
          { AiFormAssistantSettingsStore.find(AiFormAssistantSettingsStore.SYSTEM_ROW_ID) },
          { it.maxFormReruns },
          defaults.maxFormReruns)
          ?: 2

  /** Effective global reasoning budget for [mandantId]. */
  fun reasoningEffortFor(mandantId: Long): String? =
      effective(
          mandantId,
          { AiFormAssistantSettingsStore.find(mandantId) },
          { AiFormAssistantSettingsStore.find(AiFormAssistantSettingsStore.SYSTEM_ROW_ID) },
          { it.reasoningEffort },
          defaults.reasoningEffort)

  /** Effective auxiliary-model id for [mandantId]. */
  fun auxModelFor(mandantId: Long): String? =
      effective(
          mandantId,
          { AiFormAssistantSettingsStore.find(mandantId) },
          { AiFormAssistantSettingsStore.find(AiFormAssistantSettingsStore.SYSTEM_ROW_ID) },
          { it.auxModel },
          defaults.auxModel)

  /**
   * Effective per-role auxiliary-model id for [mandantId]. [role] is one of `classify`, `clarify`,
   * `repair`, `translate`; any other value yields `null`.
   */
  fun auxModelForRole(mandantId: Long, role: String): String? =
      when (role.trim().lowercase()) {
        "classify" ->
            effective(
                mandantId,
                { AiFormAssistantSettingsStore.find(mandantId) },
                { AiFormAssistantSettingsStore.find(AiFormAssistantSettingsStore.SYSTEM_ROW_ID) },
                { it.auxModelClassify },
                defaults.auxModelClassify)
        "clarify" ->
            effective(
                mandantId,
                { AiFormAssistantSettingsStore.find(mandantId) },
                { AiFormAssistantSettingsStore.find(AiFormAssistantSettingsStore.SYSTEM_ROW_ID) },
                { it.auxModelClarify },
                defaults.auxModelClarify)
        "repair" ->
            effective(
                mandantId,
                { AiFormAssistantSettingsStore.find(mandantId) },
                { AiFormAssistantSettingsStore.find(AiFormAssistantSettingsStore.SYSTEM_ROW_ID) },
                { it.auxModelRepair },
                defaults.auxModelRepair)
        "translate" ->
            effective(
                mandantId,
                { AiFormAssistantSettingsStore.find(mandantId) },
                { AiFormAssistantSettingsStore.find(AiFormAssistantSettingsStore.SYSTEM_ROW_ID) },
                { it.auxModelTranslate },
                defaults.auxModelTranslate)
        else -> null
      }

  /**
   * Effective reasoning budget for one specialist: the config-page row (mandant > system) wins,
   * then the plugin property `AI_Assistant_ReasoningEffort_<name>`. `null` means inherit the global
   * value (see [reasoningEffortFor]).
   */
  fun specialistReasoningEffortFor(mandantId: Long, specialistName: String): String? =
      AiSpecialistsStore.reasoningEffortFor(mandantId, specialistName)
          ?: configuredSpecialists.firstOrNull {
            it.name.equals(specialistName, ignoreCase = true)
          }?.reasoningEffort

  /** Effective cache-friendly prompt-assembly mode for [mandantId]. */
  fun promptCachingFor(mandantId: Long): String =
      effective(
          mandantId,
          { AiFormAssistantSettingsStore.find(mandantId) },
          { AiFormAssistantSettingsStore.find(AiFormAssistantSettingsStore.SYSTEM_ROW_ID) },
          { it.promptCaching },
          defaults.promptCaching)
          ?: "false"

  /** Effective workflow existing-structure character cap for [mandantId]. */
  fun workflowExistingStructureCapFor(mandantId: Long): Int =
      effective(
          mandantId,
          { AiFormAssistantSettingsStore.find(mandantId) },
          { AiFormAssistantSettingsStore.find(AiFormAssistantSettingsStore.SYSTEM_ROW_ID) },
          { it.workflowExistingStructureCap },
          defaults.workflowExistingStructureCap)
          ?: 4096

  /** Effective workflow existing-structure per-node preview cap for [mandantId]. */
  fun workflowExistingStructurePreviewFor(mandantId: Long): Int =
      effective(
          mandantId,
          { AiFormAssistantSettingsStore.find(mandantId) },
          { AiFormAssistantSettingsStore.find(AiFormAssistantSettingsStore.SYSTEM_ROW_ID) },
          { it.workflowExistingStructurePreview },
          defaults.workflowExistingStructurePreview)
          ?: 128

  /** Effective workflow default sender address for [mandantId]. */
  fun workflowDefaultFromEmailFor(mandantId: Long): String? =
      effective(
          mandantId,
          { AiFormAssistantSettingsStore.find(mandantId) },
          { AiFormAssistantSettingsStore.find(AiFormAssistantSettingsStore.SYSTEM_ROW_ID) },
          { it.workflowDefaultFromEmail },
          defaults.workflowDefaultFromEmail)

  /**
   * Effective lowercased sensitive-element names for [mandantId]. A scope can explicitly override
   * with an EMPTY list (`log_sensitive_elements_empty = true`) even if a superior scope (system or
   * plugin property) defines elements.
   */
  fun logSensitiveElementsFor(mandantId: Long): Set<String> {
    val tenant = runCatching { AiFormAssistantSettingsStore.find(mandantId) }.getOrNull()
    val system =
        if (mandantId > 0L) {
          runCatching { AiFormAssistantSettingsStore.find(AiFormAssistantSettingsStore.SYSTEM_ROW_ID) }
              .getOrNull()
        } else {
          null
        }
    fun parse(csv: String?): Set<String> =
        csv
            ?.split(",")
            ?.map { it.trim().lowercase() }
            ?.filter { it.isNotEmpty() }
            ?.toSet()
            .orEmpty()
    // The tenant's explicit override wins over the system/plugin defaults.
    if (tenant != null) {
      if (tenant.logSensitiveElementsEmpty == true) return emptySet()
      if (!tenant.logSensitiveElements.isNullOrBlank()) return parse(tenant.logSensitiveElements)
    }
    // System-wide explicit override.
    if (system != null) {
      if (system.logSensitiveElementsEmpty == true) return emptySet()
      if (!system.logSensitiveElements.isNullOrBlank()) return parse(system.logSensitiveElements)
    }
    return defaults.logSensitiveElements
  }

  /** Effective Mail Bridge configuration for [mandantId]. */
  fun mailConfigFor(mandantId: Long): MailConfig {
    val mandant = runCatching { AiSystemSettingsStore.find(mandantId) }.getOrNull()
    val system =
        if (mandantId > 0L) {
          runCatching { AiSystemSettingsStore.find(AiSystemSettingsStore.SYSTEM_ROW_ID) }.getOrNull()
        } else {
          null
        }
    fun <V : Any> pick(mandantVal: V?, systemVal: V?, prop: V?): V? = mandantVal ?: systemVal ?: prop
    return MailConfig(
        enabled = pick(mandant?.mailEnabled, system?.mailEnabled, defaults.mailEnabled) ?: true,
        allowedRecipients =
            pick(mandant?.mailAllowedRecipients, system?.mailAllowedRecipients, defaults.mailAllowedRecipients),
        maxPerHour = pick(mandant?.mailMaxPerHour, system?.mailMaxPerHour, defaults.mailMaxPerHour) ?: 10,
        maxPerSession =
            pick(mandant?.mailMaxPerSession, system?.mailMaxPerSession, defaults.mailMaxPerSession) ?: 3,
        // The disclaimer must have at least `MailBridge.MIN_DISCLAIMER_LENGTH` characters; otherwise
        // the standard disclaimer (`AI-Generated`) is used.
        disclaimer =
            MailBridge.normalizeDisclaimer(
                pick(mandant?.mailDisclaimer, system?.mailDisclaimer, defaults.mailDisclaimer)))
  }

  /**
   * Effective Brave Search API key for [mandantId]. Reads the per-tenant override
   * (codbi_ai_frontend_settings), then the system-wide default (codbi_ai_system_settings),
   * then the `AI_BraveSearch_ApiKey` plugin property. The returned value is a secret and must never
   * be echoed back to a config page — callers use it only to test presence/activation.
   */
  fun braveSearchApiKeyFor(mandantId: Long): String? {
    val tenant = runCatching { AiFrontendSettingsStore.find(mandantId) }.getOrNull()?.braveSearchApiKey
    val system =
        runCatching { AiSystemSettingsStore.find(AiSystemSettingsStore.SYSTEM_ROW_ID) }
            .getOrNull()
            ?.braveSearchApiKey
    return tenant ?: system ?: defaults.braveSearchApiKey
  }

  /** Effective max Brave Search results (1..20) for [mandantId]. */
  fun braveSearchMaxResultsFor(mandantId: Long): Int {
    val tenant = runCatching { AiFrontendSettingsStore.find(mandantId) }.getOrNull()?.braveSearchMaxResults
    val system =
        runCatching { AiSystemSettingsStore.find(AiSystemSettingsStore.SYSTEM_ROW_ID) }
            .getOrNull()
            ?.braveSearchMaxResults
    return tenant ?: system ?: defaults.braveSearchMaxResults
  }

  /** Whether the `AI_BraveSearch_FilterResults` plugin property forces filtering on. */
  fun braveSearchPluginFilterEnabled(): Boolean = defaults.braveSearchFilterResults

  /**
   * Effective sensitive-data filter flag for the SYSTEM scope: on when the plugin property
   * `AI_BraveSearch_FilterResults` or the system `brave_search_filter_results` is enabled. Once on at
   * this level (plugin or system) it cannot be turned off by a tenant.
   */
  fun braveSearchSystemFilterResults(): Boolean =
      braveSearchPluginFilterEnabled() ||
          runCatching { AiSystemSettingsStore.find(AiSystemSettingsStore.SYSTEM_ROW_ID) }
              .getOrNull()
              ?.braveSearchFilterResults == true

  /**
   * Effective sensitive-data filter flag for [mandantId]: on when the plugin property, the system or
   * the tenant enables it (monotonic — a superior level that enables it cannot be overridden off).
   */
  fun braveSearchFilterResultsFor(mandantId: Long): Boolean =
      braveSearchSystemFilterResults() ||
          runCatching { AiFrontendSettingsStore.find(mandantId) }
              .getOrNull()
              ?.braveSearchFilterResults == true

  /**
   * Effective API key at the SYSTEM level (the mandant-0 system row override, else the
   * `AI_BraveSearch_ApiKey` plugin property). A secret — used only to test presence, never echoed.
   */
  fun braveSearchSystemApiKey(): String? {
    val system =
        runCatching { AiSystemSettingsStore.find(AiSystemSettingsStore.SYSTEM_ROW_ID) }
            .getOrNull()
            ?.braveSearchApiKey
    return system ?: defaults.braveSearchApiKey
  }

  /**
   * Effective Brave Search / web-access activation for the SYSTEM scope (mandant 0): an explicit
   * system `brave_search_enabled` wins; otherwise it is on when a system/plugin API key is present.
   */
  fun braveSearchSystemEnabledFor(): Boolean {
    val system =
        runCatching { AiSystemSettingsStore.find(AiSystemSettingsStore.SYSTEM_ROW_ID) }
            .getOrNull()
            ?.braveSearchEnabled
    return system ?: !braveSearchSystemApiKey().isNullOrBlank()
  }

  /**
   * Effective Brave Search / web-access activation for [mandantId]. The SYSTEM scope gates
   * everything: a tenant is only active while the system checkbox/key (or plugin key) is active.
   * Within that, an explicit tenant `brave_search_enabled` wins; otherwise the tenant is on by
   * default (an active system level implies a key exists somewhere). This replaces the design-time
   * `AI_FormAssistant_WebAccess` gate as the authoritative web-search switch.
   */
  fun braveSearchEnabledFor(mandantId: Long): Boolean {
    if (!braveSearchSystemEnabledFor()) return false
    if (mandantId <= 0L) return true
    val tenant = runCatching { AiFrontendSettingsStore.find(mandantId) }.getOrNull()?.braveSearchEnabled
    return tenant ?: true
  }

  /** Whether an API key is effectively available for [mandantId] (override, system or plugin). */
  fun hasBraveSearchApiKey(mandantId: Long): Boolean =
      !braveSearchApiKeyFor(mandantId).isNullOrBlank()

  /**
   * Field-level inheritance helper: the first non-null value among the mandant row, the system-wide
   * row and the cached plugin-property default. Every store lookup is defensive (a missing database
   * simply yields `null`).
   */
  private fun <E : Any, V : Any> effective(
      mandantId: Long,
      findMandant: () -> E?,
      findSystem: () -> E?,
      select: (E) -> V?,
      propertyDefault: V?
  ): V? {
    val mandant = runCatching { findMandant() }.getOrNull()
    val system = if (mandantId > 0L) runCatching { findSystem() }.getOrNull() else null
    return (mandant?.let(select)) ?: (system?.let(select)) ?: propertyDefault
  }

  // endregion Per-mandant effective getters

  /**
   * Human-readable snapshot of the per-request availability gate, for diagnostics: the resolved
   * mandant, the deployment `Active_AI`, whether a local stack is configured, and the persisted
   * external switch (effective/inherited and system-wide).
   */
  fun availabilityDiagnostics(params: IPluginServletActionParams): String {
    val mandantId = resolveMandantId(params)
    val effective =
        runCatching { AiSystemSettingsStore.load(mandantId) }
            .getOrNull()
            ?.let {
              "externalEnabled=${it.settings.externalEnabled}, inheritedFromSystem=${it.inheritedFromSystem}"
            } ?: "load error"
    val system =
        runCatching { AiSystemSettingsStore.load(AiSystemSettingsStore.SYSTEM_ROW_ID) }
            .getOrNull()
            ?.let { "systemExternalEnabled=${it.settings.externalEnabled}" } ?: "load error"
    return "mandant=$mandantId, activeAi='$activeAi', localStackConfigured=$localStackConfigured, " +
        "$effective, $system"
  }

  /** Re-reads the AI / System config from [properties] and caches it. Thread-safe and idempotent. */
  fun apply(properties: Properties) {
    val activeAiRaw = properties.getProperty("Active_AI")?.trim() ?: ""
    val activeAiLower = activeAiRaw.lowercase()
    val localModelUrl = properties.getProperty(PROP_LOCAL_MODEL_URL)?.trim().orEmpty()
    val localConfigured = localModelUrl.isNotEmpty() || activeAiLower.contains("llama_std")
    val specialists = parsePropertySpecialists(properties)
    val parsedDefaults = parseDefaults(properties)
    synchronized(lock) {
      activeAi = activeAiRaw
      localStackConfigured = localConfigured
      configuredSpecialists = specialists
      defaults = parsedDefaults
    }
  }

  /** Resets the snapshot back to unconfigured state (used by tests / diagnostics). */
  fun reset() {
    synchronized(lock) {
      activeAi = ""
      localStackConfigured = false
      configuredSpecialists = emptyList()
      defaults = PropertyDefaults()
    }
  }

  /** Parses the deployment plugin-property defaults for every per-mandant AI setting. */
  private fun parseDefaults(properties: Properties): PropertyDefaults {
    fun bool(name: String, default: Boolean): Boolean =
        properties.getProperty(name)?.trim()?.lowercase()?.let {
          it == "true" || it == "1" || it == "yes" || it == "on" || it == "enabled"
        } ?: default
    fun int(name: String, default: Int): Int =
        properties.getProperty(name)?.trim()?.toIntOrNull() ?: default
    fun str(name: String): String? =
        properties.getProperty(name)?.trim()?.takeIf { it.isNotBlank() }
    return PropertyDefaults(
        queueBadgeEnabled = bool("AI_QueueBadge", false),
        matomoUrl = str("AI_FormAssistant_Matomo_URL"),
        matomoApiKey = str("AI_FormAssistant_Matomo_APIKey"),
        matomoSiteId = str("AI_FormAssistant_Matomo_SiteID"),
        matomoThresholdsUsage = str("AI_FormAssistant_Matomo_FieldThresholds_Usage"),
        matomoThresholdsDwell = str("AI_FormAssistant_Matomo_FieldThresholds_Dwell"),
        matomoThresholdsCorrections = str("AI_FormAssistant_Matomo_FieldThresholds_Corrections"),
        webAccessEnabled = bool("AI_FormAssistant_WebAccess", false),
        maxFormReruns = int("AI_FormAssistant_MaxFormReruns", 2),
        reasoningEffort = str("AI_Assistant_ReasoningEffort"),
        auxModel = str("AI_Assistant_AuxModel"),
        auxModelClassify = str("AI_Assistant_AuxModel_classify"),
        auxModelClarify = str("AI_Assistant_AuxModel_clarify"),
        auxModelRepair = str("AI_Assistant_AuxModel_repair"),
        auxModelTranslate = str("AI_Assistant_AuxModel_translate"),
        promptCaching = str("AI_Assistant_PromptCaching")?.lowercase() ?: "false",
        workflowExistingStructureCap = int("AI_Workflow_ExistingStructureCap", 4096),
        workflowExistingStructurePreview = int("AI_Workflow_ExistingStructurePreview", 128),
        workflowDefaultFromEmail = str("AI_Workflow_DefaultFromEmail"),
        logSensitiveElements =
            properties
                .getProperty("AI_Log_SensitiveElements")
                ?.split(",")
                ?.map { it.trim().lowercase() }
                ?.filter { it.isNotEmpty() }
                ?.toSet()
                ?: emptySet(),
        mailEnabled = bool("AI_Mail_Enabled", true),
        mailAllowedRecipients = str("AI_Mail_AllowedRecipients"),
        mailMaxPerHour = int("AI_Mail_MaxPerHour", 10),
        mailMaxPerSession = int("AI_Mail_MaxPerSession", 3),
        mailDisclaimer = str("AI_Mail_Disclaimer") ?: "AI-Generated",
        braveSearchApiKey = str("AI_BraveSearch_ApiKey"),
        braveSearchMaxResults = int("AI_BraveSearch_MaxResults", 5),
        braveSearchFilterResults = bool("AI_BraveSearch_FilterResults", false))
  }

  /**
   * Parses the local (`AI_LLAMA_STD_SPECIALIST_XXX`) and external
   * (`AI_LLAMA_STD_EXT_SPECIALIST_XXX`) specialists from the plugin [properties]. Mirrors the
   * parsing in [Standard], but exposes a display-oriented structure for the config page.
   */
  private fun parsePropertySpecialists(properties: Properties): List<PropertySpecialist> {
    val result = mutableListOf<PropertySpecialist>()

    /** The optional per-specialist reasoning budget (only low/medium/high are valid). */
    fun reasoningFor(name: String): String? =
        properties
            .getProperty("$REASONING_EFFORT_PREFIX$name")
            ?.trim()
            ?.lowercase()
            ?.takeIf { it in setOf("low", "medium", "high") }

    // region Local GGUF specialists
    val localPrefix = "${PROP_PREFIX}_SPECIALIST_"
    val localMmprojPrefix = "${PROP_PREFIX}_SPECIALIST_MMProj_"
    val localCurrencyPrefix = "${PROP_PREFIX}_SPECIALIST_PriceCurrency_"
    val localInPrefix = "${PROP_PREFIX}_SPECIALIST_PricePerMInput_"
    val localOutPrefix = "${PROP_PREFIX}_SPECIALIST_PricePerMOutput_"
    val localCachedInPrefix = "${PROP_PREFIX}_SPECIALIST_PricePerMCachedInput_"
    for (key in properties.stringPropertyNames()) {
      if (!key.startsWith(localPrefix)) continue
      if (key.startsWith(localMmprojPrefix) ||
          key.startsWith(localCurrencyPrefix) ||
          key.startsWith(localInPrefix) ||
          key.startsWith(localOutPrefix) ||
          key.startsWith(localCachedInPrefix) ||
          key.endsWith("_SHA256"))
          continue
      val name = key.removePrefix(localPrefix).trim()
      if (name.isEmpty()) continue
      val url = properties.getProperty(key)?.trim()?.takeIf { it.isNotEmpty() } ?: continue
      result +=
          PropertySpecialist(
              name = name,
              external = false,
              model = url.substringAfterLast('/').ifBlank { url },
              url = url,
              mmprojUrl =
                  properties
                      .getProperty("$localMmprojPrefix$name")
                      ?.trim()
                      ?.takeIf { it.isNotEmpty() },
              reasoningEffort = reasoningFor(name),
              currency =
                  properties
                      .getProperty("$localCurrencyPrefix$name")
                      ?.trim()
                      ?.takeIf { it.isNotEmpty() },
              pricePerMInput =
                  properties
                      .getProperty("$localInPrefix$name")
                      ?.trim()
                      ?.toDoubleOrNull()
                      ?.takeIf { it >= 0.0 },
              pricePerMOutput =
                  properties
                      .getProperty("$localOutPrefix$name")
                      ?.trim()
                      ?.toDoubleOrNull()
                      ?.takeIf { it >= 0.0 },
              pricePerMCachedInput =
                  properties
                      .getProperty("$localCachedInPrefix$name")
                      ?.trim()
                      ?.toDoubleOrNull()
                      ?.takeIf { it >= 0.0 })
    }
    // endregion

    // region External OpenAI-compatible specialists
    val extPrefix = "${PROP_PREFIX}_EXT_SPECIALIST_"
    val extKeyPrefix = "${PROP_PREFIX}_EXT_SPECIALIST_Key_"
    val extModelPrefix = "${PROP_PREFIX}_EXT_SPECIALIST_Model_"
    val extMaxTokensPrefix = "${PROP_PREFIX}_EXT_SPECIALIST_MaxTokens_"
    val extExtraParamsPrefix = "${PROP_PREFIX}_EXT_SPECIALIST_ExtraParams_"
    val extCurrencyPrefix = "${PROP_PREFIX}_EXT_SPECIALIST_PriceCurrency_"
    val extInPrefix = "${PROP_PREFIX}_EXT_SPECIALIST_PricePerMInput_"
    val extOutPrefix = "${PROP_PREFIX}_EXT_SPECIALIST_PricePerMOutput_"
    val extCachedInPrefix = "${PROP_PREFIX}_EXT_SPECIALIST_PricePerMCachedInput_"
    for (key in properties.stringPropertyNames()) {
      if (!key.startsWith(extPrefix)) continue
      if (key.startsWith(extKeyPrefix) ||
          key.startsWith(extModelPrefix) ||
          key.startsWith(extMaxTokensPrefix) ||
          key.startsWith(extExtraParamsPrefix) ||
          key.startsWith(extCurrencyPrefix) ||
          key.startsWith(extInPrefix) ||
          key.startsWith(extOutPrefix) ||
          key.startsWith(extCachedInPrefix))
          continue
      val name = key.removePrefix(extPrefix).trim()
      if (name.isEmpty()) continue
      val url =
          properties.getProperty(key)?.trim()?.trimEnd('/')?.takeIf { it.isNotEmpty() } ?: continue
      result +=
          PropertySpecialist(
              name = name,
              external = true,
              model =
                  properties
                      .getProperty("$extModelPrefix$name")
                      ?.trim()
                      ?.takeIf { it.isNotEmpty() },
              url = url,
              maxTokens =
                  properties
                      .getProperty("$extMaxTokensPrefix$name")
                      ?.trim()
                      ?.toIntOrNull()
                      ?.takeIf { it > 0 },
              apiKey =
                  properties
                      .getProperty("$extKeyPrefix$name")
                      ?.trim()
                      ?.takeIf { it.isNotEmpty() },
              extraParams =
                  properties
                      .getProperty("$extExtraParamsPrefix$name")
                      ?.trim()
                      ?.takeIf { it.isNotEmpty() },
              reasoningEffort = reasoningFor(name),
              currency =
                  properties
                      .getProperty("$extCurrencyPrefix$name")
                      ?.trim()
                      ?.takeIf { it.isNotEmpty() },
              pricePerMInput =
                  properties
                      .getProperty("$extInPrefix$name")
                      ?.trim()
                      ?.toDoubleOrNull()
                      ?.takeIf { it >= 0.0 },
              pricePerMOutput =
                  properties
                      .getProperty("$extOutPrefix$name")
                      ?.trim()
                      ?.toDoubleOrNull()
                      ?.takeIf { it >= 0.0 },
              pricePerMCachedInput =
                  properties
                      .getProperty("$extCachedInPrefix$name")
                      ?.trim()
                      ?.toDoubleOrNull()
                      ?.takeIf { it >= 0.0 })
    }
    // endregion

    return result.sortedBy { it.name.lowercase() }
  }
}