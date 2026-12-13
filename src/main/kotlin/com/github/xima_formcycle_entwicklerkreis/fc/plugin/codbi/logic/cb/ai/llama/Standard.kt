package com.github.xima_formcycle_entwicklerkreis.fc.plugin.codbi.logic.cb.ai.llama

// region Imports
import com.github.xima_formcycle_entwicklerkreis.fc.plugin.codbi.logic.CodBi.LogLevel
import com.github.xima_formcycle_entwicklerkreis.fc.plugin.codbi.logic.CodbiEntities
import com.github.xima_formcycle_entwicklerkreis.fc.plugin.codbi.logic.cb.AI
import com.github.xima_formcycle_entwicklerkreis.fc.plugin.codbi.logic.cb.AiSpecialistsStore
import com.github.xima_formcycle_entwicklerkreis.fc.plugin.codbi.logic.cb.AiSystemConfigProvider
import com.github.xima_formcycle_entwicklerkreis.fc.plugin.codbi.logic.cb.BraveSearch
import com.github.xima_formcycle_entwicklerkreis.fc.plugin.codbi.logic.cb.MailBridge
import com.github.xima_formcycle_entwicklerkreis.fc.plugin.codbi.logic.cb.UrlFetcher
import com.github.xima_formcycle_entwicklerkreis.fc.plugin.codbi.logic.cb.ai.LLAMA
import com.github.xima_formcycle_entwicklerkreis.fc.plugin.codbi.logic.cb.ai.llama.commons.*
import com.google.gson.JsonArray
import com.google.gson.JsonObject
import com.google.gson.JsonParser
import de.xima.fc.interfaces.plugin.lifecycle.IPluginInitializeData
import de.xima.fc.interfaces.plugin.lifecycle.IPluginShutdownData
import de.xima.fc.interfaces.plugin.param.servlet.IPluginServletActionParams
import de.xima.fc.interfaces.plugin.retval.servlet.IPluginServletActionRetVal
import de.xima.fc.plugin.exception.FCPluginException
import java.io.File
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import org.slf4j.MDC

// endregion Imports
/**
 * Standard — Generic GGUF model runner via local LLAMA-Server process. All AI computation happens
 * in the external LLAMA-Server process. If it OOMs the Tomcat JVM stays alive — only the
 * LLAMA-Server dies.
 *
 * ## Plugin Properties
 * |Property                                              |Type   |Default                                      |Description                                                                                                                                                                                                                                               |
 * |------------------------------------------------------|-------|---------------------------------------------|----------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------|
 * |`Active_AI`                                           |String |—                                            |Must contain `llama_std` (local) or `external` (external-only) to activate this component                                                                                                                                                                 |
 * |`AI_LLAMA_STD_ModelUrl`                               |URL    |Qwen3-VL-2B Q4_K_M HuggingFace               |Download URL for the GGUF model file                                                                                                                                                                                                                      |
 * |`AI_LLAMA_STD_MmprojUrl`                              |URL    |Qwen3-VL-2B mmproj (when using default model)|Download URL for the vision projector (mmproj) file. Omit for text-only models (vision features disabled). Auto-set when using the default VL model                                                                                                       |
 * |`AI_LLAMA_STD_MaxPixels`                              |Long   |`3211264`                                    |Max pixel budget for image downscaling (min 3136)                                                                                                                                                                                                         |
 * |`AI_LLAMA_STD_MaxUploadBytes`                         |Long   |`52428800`                                   |Max raw image size in bytes before decoding (default 50 MB, min 1 MB)                                                                                                                                                                                     |
 * |`AI_LLAMA_STD_MaxTokens`                              |Int    |`2048`                                       |Maximum tokens to generate per response                                                                                                                                                                                                                   |
 * |`AI_LLAMA_STD_MaxRAMPercent`                          |Double |`101.0`                                      |RAM usage threshold (%) — blocks requests when exceeded                                                                                                                                                                                                   |
 * |`AI_LLAMA_STD_MaxComputePercent`                      |Double |`101.0`                                      |Compute usage threshold (%) — gates on GPU% (CUDA) or CPU% (fallback). Blocks requests when exceeded                                                                                                                                                      |
 * |`AI_LLAMA_STD_MaxCPUPercent`                          |Double |—                                            |Legacy alias for MaxComputePercent (accepted as fallback)                                                                                                                                                                                                 |
 * |`AI_LLAMA_STD_LlamaRelease`                           |String |`b8175`                                      |llama.cpp release tag for server binary download                                                                                                                                                                                                          |
 * |`AI_LLAMA_STD_ServerUrl_<platform>`                   |URL    |(auto from release tag)                      |Per-platform override for the LLAMA-Server binary URL                                                                                                                                                                                                     |
 * |`AI_LLAMA_STD_UpdateCheckHours`                       |Long   |`24`                                         |Hours between GitHub release checks (0 = disabled)                                                                                                                                                                                                        |
 * |`AI_LLAMA_STD_NotifyEmail`                            |String |—                                            |Email address for update notifications                                                                                                                                                                                                                    |
 * |`AI_LLAMA_STD_ThinkingModelUrl`                       |URL    |—                                            |Download URL for a dedicated thinking model GGUF (optional)                                                                                                                                                                                               |
 * |`AI_LLAMA_STD_ThinkingMmprojUrl`                      |URL    |—                                            |Download URL for the thinking model's mmproj file (optional)                                                                                                                                                                                              |
 * |`AI_LLAMA_STD_ExternalUrl`                            |URL    |—                                            |Base URL of an external OpenAI-compatible API; overrides local model                                                                                                                                                                                      |
 * |`AI_LLAMA_STD_ExternalApiKey`                         |String |—                                            |API key for the external AI (sent as Bearer token)                                                                                                                                                                                                        |
 * |`AI_LLAMA_STD_ExternalModel`                          |String |—                                            |Model name for the external API (e.g. gpt-4o, claude-3-opus)                                                                                                                                                                                              |
 * |`AI_LLAMA_STD_ExternalNoPrompt`                       |Boolean|`false`                                      |When `true`, skips all built-in system-prompt sections (§1–§6) for the external AI — sends only the user message and chat history.                                                                                                                        |
 * |`AI_LLAMA_STD_PromptIdentity`                         |String |(built-in)                                   |Override the identity/role sentence ("You are a helpful assistant..."). Use `{date}` for today's date, `{time}` for current time.                                                                                                                         |
 * |`AI_LLAMA_STD_PromptLocation`                         |String |(built-in)                                   |Override the location-context instruction. Use `{location}` as placeholder.                                                                                                                                                                               |
 * |`AI_LLAMA_STD_PromptSearch`                           |String |(built-in)                                   |Override the CALL:search instruction block (before examples).                                                                                                                                                                                             |
 * |`AI_LLAMA_STD_PromptThinking`                         |String |(built-in)                                   |Override the thinking-mode instruction. Use `{language}` as placeholder.                                                                                                                                                                                  |
 * |`AI_LLAMA_STD_PromptNoInternet`                       |String |(built-in)                                   |Override the no-internet-access warning.                                                                                                                                                                                                                  |
 * |`AI_LLAMA_STD_PromptRules`                            |String |(built-in)                                   |Override the general rules (language, measurements, independence).                                                                                                                                                                                        |
 * |`AI_LLAMA_STD_FallbackLocation`                       |String |—                                            |Fallback location string used when geolocation fails (e.g. `Ansbach, Nürnberger Straße 32, Bayern, Deutschland`)                                                                                                                                          |
 * |`AI_LLAMA_STD_NominatimDomain`                        |String |`nominatim.openstreetmap.org`                |Domain for reverse geocoding requests (without path).                                                                                                                                                                                                     |
 * |`AI_LLAMA_STD_IpGeolocationDomain`                    |String |`ipwho.is`                                   |Domain for IP geolocation requests (without path).                                                                                                                                                                                                        |
 * |`AI_BraveSearch_ApiKey`                               |String |—                                            |Brave Search API key — enables web search tool for the model                                                                                                                                                                                              |
 * |`AI_BraveSearch_MaxResults`                           |Int    |`5`                                          |Maximum number of Brave Search results per query (1–20).                                                                                                                                                                                                  |
 * |`AI_LLAMA_STD_Language`                               |String |—                                            |Two-letter ISO 639-1 code (e.g. `de`, `fr`) — forces the AI to respond in this language, skipping auto-detection. Overridden by per-functionality `responselanguage` toLoad.                                                                              |
 * |`AI_LLAMA_STD_SPECIALIST_XXX`                         |URL    |—                                            |Download URL for a specialist GGUF model named `XXX`. The name is chosen by the administrator and matched case-insensitively by the `specialist` toLoad property.                                                                                         |
 * |`AI_LLAMA_STD_SPECIALIST_MMProj_XXX`                  |URL    |—                                            |Download URL for the specialist `XXX`'s multimodal projector (mmproj). Optional — omit if the specialist model has no vision capability.                                                                                                                  |
 * |`AI_LLAMA_STD_EXT_SPECIALIST_XXX`                     |URL    |—                                            |Base URL of an external OpenAI-compatible API for a specialist named `XXX`. Matched case-insensitively by the `specialist` toLoad property.                                                                                                               |
 * |`AI_LLAMA_STD_EXT_SPECIALIST_Key_XXX`                 |String |—                                            |API key for the external specialist `XXX` (sent as Bearer token). Optional.                                                                                                                                                                               |
 * |`AI_LLAMA_STD_EXT_SPECIALIST_Model_XXX`               |String |—                                            |Model name for the external specialist `XXX` (e.g. `gpt-4o`). Optional — omit to use the API default.                                                                                                                                                     |
 * |`AI_LLAMA_STD_EXT_SPECIALIST_MaxTokens_XXX`           |Int    |—                                            |Maximum output tokens for specialist `XXX`. Overrides `AI_LLAMA_STD_MaxTokens` for this specialist only. Optional.                                                                                                                                        |
 * |`AI_LLAMA_STD_ExtraParams`                            |JSON   |—                                            |Extra parameters appended to every completion request body (e.g. `{"top_p":0.9,"seed":42}`). Keys `messages`, `stream`, `model`, `id_slot`, `logprobs` are silently ignored.                                                                              |
 * |`AI_LLAMA_STD_PriceCurrency`                          |String |—                                            |ISO 4217 currency code (e.g. `EUR`, `USD`) of the **standard** model's prices. When unset, no cost is shown for the standard model.                                                                                                                       |
 * |`AI_LLAMA_STD_PricePerMInput`                         |Double |—                                            |Price per 1,000,000 **input** tokens for the standard model (e.g. `3.00`).                                                                                                                                                                                |
 * |`AI_LLAMA_STD_PricePerMOutput`                        |Double |—                                            |Price per 1,000,000 **output** tokens for the standard model (e.g. `15.00`).                                                                                                                                                                              |
 * |`AI_LLAMA_STD_PricePerMCachedInput`                   |Double |—                                            |Discounted price per 1,000,000 **cache-hit input** tokens for the standard model (e.g. `0.30`). Set it for a provider that charges less for the part of the prompt it served from its prompt cache; when unset, cache hits are billed at `PricePerMInput`.|
 * |`AI_LLAMA_STD_ThinkingPriceCurrency`                  |String |—                                            |ISO 4217 currency code (e.g. `EUR`, `USD`) of the **thinking** model's prices.                                                                                                                                                                            |
 * |`AI_LLAMA_STD_ThinkingPricePerMInput`                 |Double |—                                            |Price per 1,000,000 **input** tokens for the thinking model.                                                                                                                                                                                              |
 * |`AI_LLAMA_STD_ThinkingPricePerMOutput`                |Double |—                                            |Price per 1,000,000 **output** tokens for the thinking model.                                                                                                                                                                                             |
 * |`AI_LLAMA_STD_ThinkingPricePerMCachedInput`           |Double |—                                            |Discounted price per 1,000,000 **cache-hit input** tokens for the thinking model.                                                                                                                                                                         |
 * |`AI_LLAMA_STD_SPECIALIST_PriceCurrency_XXX`           |String |—                                            |ISO 4217 currency code (e.g. `EUR`, `USD`) of the local specialist `XXX`'s prices.                                                                                                                                                                        |
 * |`AI_LLAMA_STD_SPECIALIST_PricePerMInput_XXX`          |Double |—                                            |Price per 1,000,000 **input** tokens for the local specialist `XXX`.                                                                                                                                                                                      |
 * |`AI_LLAMA_STD_SPECIALIST_PricePerMOutput_XXX`         |Double |—                                            |Price per 1,000,000 **output** tokens for the local specialist `XXX`.                                                                                                                                                                                     |
 * |`AI_LLAMA_STD_SPECIALIST_PricePerMCachedInput_XXX`    |Double |—                                            |Discounted price per 1,000,000 **cache-hit input** tokens for the local specialist `XXX`.                                                                                                                                                                 |
 * |`AI_LLAMA_STD_EXT_SPECIALIST_PriceCurrency_XXX`       |String |—                                            |ISO 4217 currency code (e.g. `EUR`, `USD`) of the external specialist `XXX`'s prices.                                                                                                                                                                     |
 * |`AI_LLAMA_STD_EXT_SPECIALIST_PricePerMInput_XXX`      |Double |—                                            |Price per 1,000,000 **input** tokens for the external specialist `XXX`.                                                                                                                                                                                   |
 * |`AI_LLAMA_STD_EXT_SPECIALIST_PricePerMOutput_XXX`     |Double |—                                            |Price per 1,000,000 **output** tokens for the external specialist `XXX`.                                                                                                                                                                                  |
 * |`AI_LLAMA_STD_EXT_SPECIALIST_PricePerMCachedInput_XXX`|Double |—                                            |Discounted price per 1,000,000 **cache-hit input** tokens for the external specialist `XXX`.                                                                                                                                                              |
 *
 * ## Domains to whitelist
 * - **github.com** — LLAMA-Server binary releases & release-check API
 * - **api.github.com** — latest-release version checks
 * - **objects.githubusercontent.com** — GitHub release asset CDN
 * - **huggingface.co** — GGUF model & mmproj downloads
 * - **nominatim.openstreetmap.org** — reverse geocoding for location context
 * - **ipwho.is** — IP-based geolocation fallback
 * - **api.search.brave.com** — Brave web search (only when `AI_BraveSearch_ApiKey` is configured)
 */
class Standard : LLAMA() {
  // region Constants
  /** Companion for static members. */
  companion object {
    /** Plugin property name prefix for this model. */
    private const val PROP_PREFIX = "AI_LLAMA_STD"
    /** Default GGUF model URL: Qwen3-VL-2B-Instruct Q4_K_M quantization (~1.1 GB). */
    private const val DEFAULT_MODEL_URL =
        "https://huggingface.co/Qwen/Qwen3-VL-2B-Instruct-GGUF/resolve/main/Qwen3VL-2B-Instruct-Q4_K_M.gguf"
    /** Default mmproj paired with the default VL model (~819 MB). */
    private const val DEFAULT_MMPROJ_URL =
        "https://huggingface.co/Qwen/Qwen3-VL-2B-Instruct-GGUF/resolve/main/mmproj-Qwen3VL-2B-Instruct-F16.gguf"
    /** GitHub API endpoint for the latest llama.cpp release. */
    private const val GITHUB_RELEASES_API =
        "https://api.github.com/repos/ggml-org/llama.cpp/releases/latest"
    /** Default interval (hours) between update checks. 0 = disabled. */
    private const val DEFAULT_CHECK_INTERVAL_HOURS = 24L
    /** Default domain for OpenStreetMap Nominatim reverse geocoding. */
    private const val DEFAULT_NOMINATIM_DOMAIN = "nominatim.openstreetmap.org"
    /** Default domain for IP geolocation fallback requests. */
    private const val DEFAULT_IP_GEOLOCATION_DOMAIN = "ipwho.is"

    /**
     * Plugin property toggling Brave Search web access for the **design-time** AI assistant passes
     * (form and workflow building). It does NOT affect the runtime chat/QA, which keeps web access.
     * Enabled unless the value is `false`/`0`/`no`/`off`/`disabled` (case-insensitive).
     */
    const val WEB_ACCESS_PROPERTY = "AI_FormAssistant_WebAccess"

    /**
     * Global plugin property for the reasoning budget of EXTERNAL, reasoning-capable providers.
     * `low`/`medium`/`high` lower or raise the budget, `off` asks the provider to skip its
     * reasoning phase; absent = the provider's own default. Overridable per specialist via
     * `AI_Assistant_ReasoningEffort_<specialistName>` and per run via the assistant's
     * `reasoningEffort` request parameter (precedence: request > specialist > global > provider
     * default).
     */
    const val REASONING_EFFORT_PROPERTY = "AI_Assistant_ReasoningEffort"

    /**
     * The selectable reasoning-effort values offered by the assistant dialog. `default` means "use
     * the configured property" (i.e. no per-request override); the rest map to the provider request
     * body.
     */
    val REASONING_EFFORT_OPTIONS: List<String> = listOf("default", "low", "medium", "high", "off")

    /**
     * Represents a model available for AI Form Assistance, with a routing [id] and a user-facing
     * [label].
     */
    data class ModelEntry(val id: String, val label: String)

    /** The active [Standard] instance, set during [initialize] and cleared during [shutdown]. */
    @Volatile
    @JvmStatic
    var instance: Standard? = null
      private set

    /** The list of available AI models for form assistance, populated during [initialize]. */
    @Volatile
    @JvmStatic
    var availableModels: List<ModelEntry> = emptyList()
      private set

    /**
     * Re-applies the persisted config-page specialists to the RUNNING instance (see
     * [refreshSpecialistsInternal]). Called by the *CodBi → AI → Specialists* page after a save,
     * toggle or delete so a new/re-enabled specialist is selectable in the assistant without
     * restarting the plugin.
     */
    @JvmStatic
    fun refreshSpecialists() {
      instance?.refreshSpecialistsInternal()
    }

    private val currentMandant = ThreadLocal.withInitial { 0L }

    /** Sets the request mandant for prompt-building helpers that have no direct request context. */
    @JvmStatic
    fun withMandantId(mandantId: Long) {
      currentMandant.set(mandantId)
    }

    /** Clears the request mandant (called after the request completes). */
    @JvmStatic
    fun clearMandantId() {
      currentMandant.remove()
    }
  }

  // endregion Constants
  // region Fields
  /** Immutable configuration parsed from plugin properties (volatile: replaced on refresh). */
  @Volatile private lateinit var config: StandardConfig
  /**
   * Whether this component runs in external-only mode (the `external` keyword in `Active_AI`). In
   * this mode no local engine/server is started — only external standard models and external
   * specialists are usable. Set during [initialize].
   */
  @Volatile private var externalOnly = false
  // region Thinking model state
  private var thinkingModelFile: File? = null
  /** The multimodal vision projector file for the thinking model. */
  private var thinkingMmprojFile: File? = null
  /** The server manager for the thinking model. */
  private var thinkingServer: ThinkingServerManager? = null
  /** Whether the thinking server is ready to accept requests. */
  private val thinkingServerReady: Boolean
    get() = thinkingServer?.isReady == true

  /** The port on which the thinking server is listening. */
  private val thinkingServerPort: Int
    get() = thinkingServer?.port ?: 0

  // endregion Thinking model state
  // region Specialist model state
  /** Active specialist server managers, keyed by lowercase specialist name. */
  private val specialistServers = ConcurrentHashMap<String, SpecialistServerManager>()
  /** External AI clients for external specialists, keyed by lowercase specialist name. */
  private val externalSpecialistClients = ConcurrentHashMap<String, ExternalAiClient>()
  /**
   * Specialist maps parsed from the plugin properties ONLY (without config-page rows). Retained so
   * [refreshSpecialistsInternal] can re-merge persisted page changes without re-reading the plugin
   * options.
   */
  private var propertyLocalSpecialists: Map<String, StandardConfig.SpecialistEntry> = emptyMap()
  private var propertyExternalSpecialists: Map<String, StandardConfig.ExternalSpecialistEntry> =
      emptyMap()
  /** Whether all specialist servers have been processed (started or failed). */
  @Volatile private var specialistsReady = false
  // endregion Specialist model state
  // region Model state
  /** The resource monitor for the standard model. */
  private var resourceMonitor: ResourceMonitor? = null
  /** The file for the standard model. */
  private var modelFile: File? = null
  /** The multimodal vision projector file for the standard model. */
  private var mmprojFile: File? = null
  /** The error encountered during model loading, if any. */
  @Volatile private var loadError: Throwable? = null
  /** Whether the standard model server is ready to accept requests. */
  @Volatile private var serverReady = false

  /**
   * Whether the design-time AI assistant passes (form/workflow building) may use Brave Search. Set
   * from the plugin property [WEB_ACCESS_PROPERTY] (`AI_FormAssistant_WebAccess`); the runtime
   * chat/QA keeps web access regardless of this switch.
   */
  @Volatile
  var webAccessEnabled: Boolean = true
    private set

  // endregion Model state
  // region Reasoning budget
  /**
   * The GLOBAL reasoning budget parsed from [REASONING_EFFORT_PROPERTY]
   * (`AI_Assistant_ReasoningEffort`); the lowest-precedence configured source, used when neither a
   * per-request selection nor a per-specialist property applies. `null` leaves the provider
   * default.
   */
  @Volatile private var globalReasoningEffort: String? = null

  /**
   * Per-specialist reasoning budgets parsed from `AI_Assistant_ReasoningEffort_<specialistName>`,
   * keyed by the LOWERCASE specialist name (the model id after stripping `specialist:` /
   * `ext-specialist:`). A hit here wins over [globalReasoningEffort] for that specialist.
   */
  private val specialistReasoningEffort = ConcurrentHashMap<String, String>()

  /**
   * Per-REQUEST reasoning-budget override (the assistant dialog's dropdown), scoped to the run
   * executing on the current thread. `AICodBiAssistant.handleRun` sets it (null included) once at
   * the start of every run so a pooled thread can never leak the previous run's value. `null`,
   * blank or `default` means "no per-request override" — fall through to the specialist/global
   * property.
   */
  private val requestReasoningEffort = ThreadLocal<String?>()
  // endregion Reasoning budget
  // region Thread pool
  /** Counter for active threads in the executor service. */
  private val threadCounter = AtomicInteger(0)
  /** The executor service for managing background tasks. */
  private var executor: ExecutorService? = null
  // endregion Thread pool
  // region Service instances
  /** The image processing service instance. */
  private var imageService: ImageProcessingService? = null
  /** The geolocation service instance. */
  private var geoService: GeoLocationService? = null
  /** The language detection service instance. */
  private var langService: LanguageDetectionService? = null
  /** The notification service instance. */
  private var notificationService: NotificationService? = null
  /** The external AI client instance. */
  private var externalClient: ExternalAiClient? = null
  /** The message builder instance. */
  private var messageBuilder: MessageBuilder? = null
  /** The chat completion service instance. */
  private var chatCompletionService: ChatCompletionService? = null
  /** The web search handler instance. */
  private var webSearchHandler: WebSearchHandler? = null
  // endregion Service instances
  // endregion Fields

  // region Token Streaming Infrastructure
  // StreamingSession is now a standalone class -- see StreamingSession.kt

  /**
   * Active streaming sessions, keyed by UUID. Cleaned up on completion or after TTL (5 min normal,
   * 10 min thinking).
   */
  private val streamingSessions = ConcurrentHashMap<String, StreamingSession>()

  /** Slots currently occupied by an active streaming request (slot → count). */
  private val activeStreamingSlots = ConcurrentHashMap<Int, Int>()

  /** Removes streaming sessions past their TTL (measured from last poll, not creation). */
  private fun cleanupStaleSessions() {
    streamingSessions.entries.removeIf {
      val ttl = if (it.value.enableThinking) 10 * 60 * 1000L else 5 * 60 * 1000L
      it.value.lastActivityTime + ttl < System.currentTimeMillis()
    }
  }

  // endregion Token Streaming Infrastructure

  // region Resource Monitoring
  // Extracted to standalone ResourceMonitor class -- see ResourceMonitor.kt
  // endregion Resource Monitoring
  // region Lifecycle
  /** @return The unique plugin name used for servlet registration. */
  override fun getName(): String = "CodBi_AI_LLAMA_STD"

  /**
   * Reads all `$PROP_PREFIX`-prefixed plugin properties and returns an immutable [StandardConfig].
   *
   * @param configData The plugin initialization payload containing all configured properties.
   * @return The parsed and validated immutable runtime configuration.
   */
  private fun readPluginProperties(configData: IPluginInitializeData): StandardConfig {
    val props = configData.properties
    fun str(key: String): String? =
        props.getProperty("${PROP_PREFIX}_$key")?.trim()?.takeIf { it.isNotEmpty() }
    fun int(key: String): Int? = props.getProperty("${PROP_PREFIX}_$key")?.trim()?.toIntOrNull()
    fun dbl(key: String): Double? =
        props.getProperty("${PROP_PREFIX}_$key")?.trim()?.toDoubleOrNull()
    fun lng(key: String): Long? = props.getProperty("${PROP_PREFIX}_$key")?.trim()?.toLongOrNull()

    // Side effects on LLAMA base class
    str("LlamaRelease")?.let { customRelease ->
      llamaRelease = customRelease
      serverUrls.clear()
      serverUrls.putAll(buildServerUrls(customRelease))
      log(LogLevel.INFO, "Llama release overridden to: $customRelease")
    }
    serverUrls.keys.toList().forEach { platform ->
      str("ServerUrl_$platform")?.let { serverUrls[platform] = it }
      str("ServerUrl_${platform}_SHA256")?.let {
        serverUrlSha256s[platform] = it.trim().lowercase()
      }
    }
    str("CudaDllUrl_windows_x86_64")?.let { cudaDllUrls["windows_x86_64"] = it }
    str("CudaDllUrl_windows_x86_64_SHA256")?.let {
      cudaDllSha256s["windows_x86_64"] = it.trim().lowercase()
    }
    props
        .getProperty("AI_BraveSearch_ApiKey")
        ?.trim()
        ?.takeIf { it.isNotEmpty() }
        ?.let { BraveSearch.apiKey = it }

    // Set BraveSearch.maxResults from plugin property (default: 5, range 1–20)
    props
        .getProperty("AI_BraveSearch_MaxResults")
        ?.trim()
        ?.toIntOrNull()
        ?.takeIf { it in 1..20 }
        ?.let { BraveSearch.maxResults = it }

    // Set BraveSearch.filterResults from plugin property (default: false)
    BraveSearch.filterResults =
        props.getProperty("AI_BraveSearch_FilterResults")?.trim()?.lowercase() in
            listOf("true", "1", "yes")

    // Web access for the DESIGN-TIME assistant passes (Brave Search round-trips). Enabled by
    // default; only an explicit false/0/no/off/disabled turns it off. The runtime chat/QA is not
    // affected by this switch.
    webAccessEnabled =
        props.getProperty(WEB_ACCESS_PROPERTY)?.trim()?.lowercase() !in
            listOf("false", "0", "no", "off", "disabled")

    // Reasoning budget sent to an EXTERNAL, reasoning-capable provider (e.g. Cerebras GPT-OSS): the
    // reasoning tokens are part of the billed completion tokens while the visible answer is only a
    // fraction of them, so this is the output-side lever. Resolved with this precedence (highest
    // first): the per-request UI selection → the per-specialist property
    // `AI_Assistant_ReasoningEffort_<specialistName>` → the global
    // `AI_Assistant_ReasoningEffort` → the provider default (send nothing). The GLOBAL value is
    // kept
    // here as the fallback and ALSO forwarded to [ChatCompletionService.reasoningEffort] so every
    // other caller (runtime chat, workflow) keeps today's behaviour; the per-specialist map and the
    // per-request ThreadLocal only affect the design-time assistant passes.
    // IMPORTANT: the provider only accepts `low`/`medium`/`high` — Cerebras rejects anything else
    // with
    // `HTTP 400 … Unsupported reasoning effort` and aborts the run, so `off`/`none` and every other
    // unsupported value are coerced to the lowest level `low` at the request builder (see
    // ChatCompletionService.reasoningEffortJson). A true "no reasoning" switch must be configured
    // through the provider's own extra-parameters property.
    globalReasoningEffort = normalizeReasoningEffort(props.getProperty(REASONING_EFFORT_PROPERTY))
    ChatCompletionService.reasoningEffort = globalReasoningEffort
    specialistReasoningEffort.clear()
    val reasoningSpecialistPrefix = "${REASONING_EFFORT_PROPERTY}_"
    for (key in props.stringPropertyNames()) {
      if (!key.startsWith(reasoningSpecialistPrefix)) continue
      val specialistName = key.removePrefix(reasoningSpecialistPrefix).trim().lowercase()
      if (specialistName.isEmpty()) continue
      normalizeReasoningEffort(props.getProperty(key))?.let {
        specialistReasoningEffort[specialistName] = it
      }
    }
    log(
        LogLevel.INFO,
        "External-provider reasoning budget ($REASONING_EFFORT_PROPERTY): " +
            (globalReasoningEffort ?: "provider default") +
            (if (specialistReasoningEffort.isEmpty()) ""
            else
                ", specialist overrides: ${specialistReasoningEffort.entries.joinToString { "${it.key}=${it.value}" }}"))
    log(
        LogLevel.INFO,
        "Design-time assistant web access ($WEB_ACCESS_PROPERTY): " +
            (if (webAccessEnabled) "enabled" else "disabled"))

    // Configure MailBridge from plugin properties (enabled by default unless explicitly disabled)
    val aiMailEnabled = props.getProperty("AI_Mail_Enabled")?.trim()?.lowercase()
    // default-ENABLED: when the property is absent or empty, keep the mail bridge ENABLED;
    // it is disabled ONLY when the property is explicitly set to a false-y value.
    MailBridge.enabled =
        !(aiMailEnabled != null &&
            aiMailEnabled.isNotEmpty() &&
            aiMailEnabled !in listOf("true", "1", "yes"))
    props
        .getProperty("AI_Mail_AllowedRecipients")
        ?.trim()
        ?.takeIf { it.isNotEmpty() }
        ?.let { MailBridge.allowedRecipientPattern = Regex(it, RegexOption.IGNORE_CASE) }
    props
        .getProperty("AI_Mail_MaxPerHour")
        ?.trim()
        ?.toIntOrNull()
        ?.takeIf { it > 0 }
        ?.let { MailBridge.maxMailsPerHour = it }
    props
        .getProperty("AI_Mail_MaxPerSession")
        ?.trim()
        ?.toIntOrNull()
        ?.takeIf { it > 0 }
        ?.let { MailBridge.maxMailsPerSession = it }
    MailBridge.aiDisclaimer = MailBridge.normalizeDisclaimer(props.getProperty("AI_Mail_Disclaimer"))
    // MailBridge reads CodbiEntities.entityManagerFactory lazily at send time
    log(
        LogLevel.INFO,
        "MailBridge configured: enabled=${MailBridge.enabled}, " +
            "allowedRecipients=${MailBridge.allowedRecipientPattern?.pattern ?: "(any)"}, " +
            "maxPerHour=${MailBridge.maxMailsPerHour}")

    val noPromptRaw = props.getProperty("${PROP_PREFIX}_ExternalNoPrompt")?.trim()?.lowercase()
    val customModelUrl = str("ModelUrl")
    val modelUrl = customModelUrl ?: DEFAULT_MODEL_URL
    // Merge the specialists defined on the CodBi → AI → Specialists page into the plugin-property
    // specialists: config-page specialists are added and disabled specialists are removed, so the
    // on/off switches take effect. Defensive: a missing database leaves the parsed maps unchanged.
    // Keep the pristine property maps so a later page save/toggle can re-merge them (see
    // refreshSpecialistsInternal).
    propertyLocalSpecialists = parseSpecialists(props)
    propertyExternalSpecialists = parseExternalSpecialists(props)
    log(
        LogLevel.INFO,
        "Specialist sources: configData local=${propertyLocalSpecialists.keys} " +
            "external=${propertyExternalSpecialists.keys}; " +
            "provider=${AiSystemConfigProvider.configuredSpecialists.map { it.name + if (it.external) "(ext)" else "(local)" }}")
    val mergedSpecialists =
        runCatching {
              AiSpecialistsStore.mergeRuntimeSpecialists(
                  effectiveLocalSpecialists(),
                  effectiveExternalSpecialists(),
                  AiSpecialistsStore.SYSTEM_MANDANT_ID)
            }
            .getOrElse { e ->
              log(
                  LogLevel.WARNING,
                  "Failed to merge config-page AI specialists — using plugin properties only: " +
                      e.message)
              propertyLocalSpecialists to propertyExternalSpecialists
            }
    return StandardConfig(
        modelUrl = modelUrl,
        mmprojUrl = str("MmprojUrl") ?: if (customModelUrl == null) DEFAULT_MMPROJ_URL else null,
        externalUrl = str("ExternalUrl")?.trimEnd('/'),
        externalApiKey = str("ExternalApiKey"),
        externalModel = str("ExternalModel"),
        externalNoPrompt = noPromptRaw == "true" || noPromptRaw == "1" || noPromptRaw == "yes",
        thinkingModelUrl = str("ThinkingModelUrl"),
        thinkingMmprojUrl = str("ThinkingMmprojUrl"),
        promptIdentity = str("PromptIdentity"),
        promptLocation = str("PromptLocation"),
        promptSearch = str("PromptSearch"),
        promptThinking = str("PromptThinking"),
        promptNoInternet = str("PromptNoInternet"),
        promptRules = str("PromptRules"),
        maxPixels = lng("MaxPixels")?.takeIf { it >= 3136 } ?: 3_211_264L,
        maxUploadBytes = lng("MaxUploadBytes")?.takeIf { it >= 1_048_576 } ?: (50L * 1024 * 1024),
        maxTokens = int("MaxTokens")?.takeIf { it > 0 } ?: 2048,
        maxRAMPercent = dbl("MaxRAMPercent")?.takeIf { it in 1.0..110.0 } ?: 101.0,
        maxComputePercent =
            (dbl("MaxComputePercent") ?: dbl("MaxCPUPercent"))?.takeIf { it in 1.0..110.0 }
                ?: 101.0,
        checkIntervalHours =
            lng("UpdateCheckHours")?.takeIf { it >= 0 } ?: DEFAULT_CHECK_INTERVAL_HOURS,
        notifyEmail = str("NotifyEmail"),
        pluginFolder = configData.fileHelper.pluginFolder,
        fallbackLocation = str("FallbackLocation"),
        nominatimDomain = str("NominatimDomain") ?: DEFAULT_NOMINATIM_DOMAIN,
        ipGeolocationDomain = str("IpGeolocationDomain") ?: DEFAULT_IP_GEOLOCATION_DOMAIN,
        maxSearchRoundTrips = int("MaxSearchRoundTrips")?.takeIf { it in 1..10 } ?: 2,
        forcedLanguage = str("Language")?.trim()?.takeIf { it.length == 2 },
        specialists = mergedSpecialists.first,
        externalSpecialists = mergedSpecialists.second,
        maxConcurrent = int("ENGINE_MaxConcurrent")?.takeIf { it > 0 } ?: 2,
        extraParamsJson = parseExtraParams(str("ExtraParams")),
        priceCurrency = str("PriceCurrency")?.trim()?.takeIf { it.isNotEmpty() },
        pricePerMInput = dbl("PricePerMInput")?.takeIf { it >= 0.0 },
        pricePerMOutput = dbl("PricePerMOutput")?.takeIf { it >= 0.0 },
        pricePerMCachedInput = dbl("PricePerMCachedInput")?.takeIf { it >= 0.0 },
        thinkingPriceCurrency = str("ThinkingPriceCurrency")?.trim()?.takeIf { it.isNotEmpty() },
        thinkingPricePerMInput = dbl("ThinkingPricePerMInput")?.takeIf { it >= 0.0 },
        thinkingPricePerMOutput = dbl("ThinkingPricePerMOutput")?.takeIf { it >= 0.0 },
        thinkingPricePerMCachedInput = dbl("ThinkingPricePerMCachedInput")?.takeIf { it >= 0.0 })
  }

  /**
   * Parses the raw ExtraParams JSON string, removes blacklisted keys, and returns the filtered JSON
   * object as a string, or `null` if the input is blank or unparseable.
   */
  private fun parseExtraParams(raw: String?): String? {
    if (raw.isNullOrBlank()) return null
    return try {
      val blacklist = setOf("messages", "stream", "model", "id_slot", "logprobs")
      val src = JsonParser.parseString(raw).asJsonObject
      val filtered = JsonObject()
      for ((key, value) in src.entrySet()) {
        if (key.lowercase() !in blacklist) filtered.add(key, value)
      }
      if (filtered.size() > 0) filtered.toString() else null
    } catch (e: Exception) {
      log(LogLevel.WARNING, "[ExtraParams] Invalid JSON — ignored: ${e.message}")
      null
    }
  }

  /**
   * Scans all plugin properties for `AI_LLAMA_STD_SPECIALIST_XXX` entries (excluding
   * `SPECIALIST_MMProj_`) and pairs each with its optional `SPECIALIST_MMProj_XXX` counterpart.
   *
   * @param props The raw plugin properties map.
   * @return A case-preserving map of specialist name → [StandardConfig.SpecialistEntry].
   */
  private fun parseSpecialists(
      props: java.util.Properties
  ): Map<String, StandardConfig.SpecialistEntry> {
    val prefix = "${PROP_PREFIX}_SPECIALIST_"
    val mmprojPrefix = "${PROP_PREFIX}_SPECIALIST_MMProj_"
    val currencyPrefix = "${PROP_PREFIX}_SPECIALIST_PriceCurrency_"
    val priceInPrefix = "${PROP_PREFIX}_SPECIALIST_PricePerMInput_"
    val priceOutPrefix = "${PROP_PREFIX}_SPECIALIST_PricePerMOutput_"
    val priceCachedInPrefix = "${PROP_PREFIX}_SPECIALIST_PricePerMCachedInput_"
    val specialists = mutableMapOf<String, StandardConfig.SpecialistEntry>()

    for (key in props.stringPropertyNames()) {
      if (!key.startsWith(prefix)) continue
      // Skip MMProj, SHA256 and price entries — they're looked up as companions below
      if (key.startsWith(mmprojPrefix)) continue
      if (key.startsWith(currencyPrefix)) continue
      if (key.startsWith(priceInPrefix)) continue
      if (key.startsWith(priceOutPrefix)) continue
      if (key.startsWith(priceCachedInPrefix)) continue
      if (key.endsWith("_SHA256")) continue

      val specialistName = key.removePrefix(prefix).trim()
      if (specialistName.isEmpty()) continue

      val modelUrl = props.getProperty(key)?.trim()?.takeIf { it.isNotEmpty() } ?: continue
      val mmprojUrl =
          props.getProperty("${mmprojPrefix}$specialistName")?.trim()?.takeIf { it.isNotEmpty() }
      val sha256 =
          props.getProperty("${prefix}${specialistName}_SHA256")?.trim()?.lowercase()?.takeIf {
            it.isNotEmpty()
          }
      val mmprojSha256 =
          props
              .getProperty("${mmprojPrefix}${specialistName}_SHA256")
              ?.trim()
              ?.lowercase()
              ?.takeIf { it.isNotEmpty() }
      val currency =
          props.getProperty("${currencyPrefix}$specialistName")?.trim()?.takeIf { it.isNotEmpty() }
      val pricePerMInput =
          props.getProperty("${priceInPrefix}$specialistName")?.trim()?.toDoubleOrNull()?.takeIf {
            it >= 0.0
          }
      val pricePerMOutput =
          props.getProperty("${priceOutPrefix}$specialistName")?.trim()?.toDoubleOrNull()?.takeIf {
            it >= 0.0
          }
      val pricePerMCachedInput =
          props
              .getProperty("${priceCachedInPrefix}$specialistName")
              ?.trim()
              ?.toDoubleOrNull()
              ?.takeIf { it >= 0.0 }

      specialists[specialistName] =
          StandardConfig.SpecialistEntry(
              modelUrl = modelUrl,
              mmprojUrl = mmprojUrl,
              sha256 = sha256,
              mmprojSha256 = mmprojSha256,
              currency = currency,
              pricePerMInput = pricePerMInput,
              pricePerMOutput = pricePerMOutput,
              pricePerMCachedInput = pricePerMCachedInput)
    }

    return specialists
  }

  /**
   * Scans all plugin properties for `AI_LLAMA_STD_EXT_SPECIALIST_XXX` entries and pairs each with
   * its optional `EXT_SPECIALIST_Key_XXX`, `EXT_SPECIALIST_Model_XXX`, and
   * `EXT_SPECIALIST_MaxTokens_XXX` companions.
   *
   * @param props The raw plugin properties map.
   * @return A case-preserving map of specialist name → [StandardConfig.ExternalSpecialistEntry].
   */
  private fun parseExternalSpecialists(
      props: java.util.Properties
  ): Map<String, StandardConfig.ExternalSpecialistEntry> {
    val prefix = "${PROP_PREFIX}_EXT_SPECIALIST_"
    val keyPrefix = "${PROP_PREFIX}_EXT_SPECIALIST_Key_"
    val modelPrefix = "${PROP_PREFIX}_EXT_SPECIALIST_Model_"
    val maxTokensPrefix = "${PROP_PREFIX}_EXT_SPECIALIST_MaxTokens_"
    val extraParamsPrefix = "${PROP_PREFIX}_EXT_SPECIALIST_ExtraParams_"
    val currencyPrefix = "${PROP_PREFIX}_EXT_SPECIALIST_PriceCurrency_"
    val priceInPrefix = "${PROP_PREFIX}_EXT_SPECIALIST_PricePerMInput_"
    val priceOutPrefix = "${PROP_PREFIX}_EXT_SPECIALIST_PricePerMOutput_"
    val priceCachedInPrefix = "${PROP_PREFIX}_EXT_SPECIALIST_PricePerMCachedInput_"
    val result = mutableMapOf<String, StandardConfig.ExternalSpecialistEntry>()

    for (key in props.stringPropertyNames()) {
      if (!key.startsWith(prefix)) continue
      if (key.startsWith(keyPrefix) ||
          key.startsWith(modelPrefix) ||
          key.startsWith(maxTokensPrefix) ||
          key.startsWith(extraParamsPrefix) ||
          key.startsWith(currencyPrefix) ||
          key.startsWith(priceInPrefix) ||
          key.startsWith(priceOutPrefix) ||
          key.startsWith(priceCachedInPrefix))
          continue

      val specialistName = key.removePrefix(prefix).trim()
      if (specialistName.isEmpty()) continue

      val url = props.getProperty(key)?.trim()?.trimEnd('/')?.takeIf { it.isNotEmpty() } ?: continue
      val apiKey =
          props.getProperty("${keyPrefix}$specialistName")?.trim()?.takeIf { it.isNotEmpty() }
      val model =
          props.getProperty("${modelPrefix}$specialistName")?.trim()?.takeIf { it.isNotEmpty() }
      val maxTokens =
          props.getProperty("${maxTokensPrefix}$specialistName")?.trim()?.toIntOrNull()?.takeIf {
            it > 0
          }
      val extraParams =
          props.getProperty("${extraParamsPrefix}$specialistName")?.trim()?.takeIf {
            it.isNotEmpty()
          }
      val currency =
          props.getProperty("${currencyPrefix}$specialistName")?.trim()?.takeIf { it.isNotEmpty() }
      val pricePerMInput =
          props.getProperty("${priceInPrefix}$specialistName")?.trim()?.toDoubleOrNull()?.takeIf {
            it >= 0.0
          }
      val pricePerMOutput =
          props.getProperty("${priceOutPrefix}$specialistName")?.trim()?.toDoubleOrNull()?.takeIf {
            it >= 0.0
          }
      val pricePerMCachedInput =
          props
              .getProperty("${priceCachedInPrefix}$specialistName")
              ?.trim()
              ?.toDoubleOrNull()
              ?.takeIf { it >= 0.0 }

      result[specialistName] =
          StandardConfig.ExternalSpecialistEntry(
              url = url,
              apiKey = apiKey,
              model = model,
              maxTokens = maxTokens,
              extraParams = extraParams,
              currency = currency,
              pricePerMInput = pricePerMInput,
              pricePerMOutput = pricePerMOutput,
              pricePerMCachedInput = pricePerMCachedInput)
    }

    return result
  }

  /**
   * Reads all plugin properties, downloads model files if needed, launches the LLAMA-Server
   * process, and starts the resource monitor and version-check daemon.
   *
   * Does nothing if `Active_AI` does not contain `llama_std`.
   *
   * @param configData The formcycle initialisation payload containing plugin properties and file
   *   helpers.
   */
  override fun initialize(configData: IPluginInitializeData) {
    idLogMessages = "LlamaSrv"
    // Check activation: "llama_std" (local) or "external" (external-only), case-insensitive.
    val activeAiRaw = configData.properties.getProperty("Active_AI") ?: ""
    val activeAi = activeAiRaw.lowercase()
    // External-only mode may come from the `external` keyword in Active_AI OR from the per-mandant
    // CodBi → AI → System switch (see AiSystemConfigProvider.externalActive()). Honour the property
    // directly as well: the provider cache is seeded by the form-resources plugin and may not be
    // populated yet when this instance initializes, which would otherwise skip initialization (and
    // leave the assistant without any model at all).
    externalOnly = activeAi.contains("external") || AiSystemConfigProvider.externalActive()

    if (!activeAi.contains("llama_std") && !externalOnly) {
      log(LogLevel.INFO, "Standard initialization skipped because Active_AI='$activeAiRaw'")

      return
    }

    // region Reset stale state from any previous initialization attempt.
    loadError = null
    serverReady = false
    specialistsReady = false
    // endregion Reset stale state from any previous initialization attempt.
    super.initialize(configData) // Let base class set up directories and read LLAMA properties
    config = readPluginProperties(configData)
    AI.updateMaxConcurrent(config.maxConcurrent)
    // region Create services
    val logFn: (LogLevel, String) -> Unit = { level, msg -> log(level, msg) }

    imageService = ImageProcessingService(config.maxPixels, config.maxUploadBytes, logFn)
    geoService = GeoLocationService(logFn, config.nominatimDomain, config.ipGeolocationDomain)
    langService = LanguageDetectionService(logFn)

    val platform = detectPlatform()

    executor?.shutdownNow()
    executor =
        Executors.newCachedThreadPool { r ->
          Thread(r, "codbi-llama-${threadCounter.getAndIncrement()}").apply { isDaemon = true }
        }

    notificationService =
        NotificationService(
            llamaRelease = llamaRelease,
            platformKey = "${platform.os}_${platform.arch}",
            notifyEmail = config.notifyEmail,
            pluginFolder = config.pluginFolder,
            llamaEngineDir = llamaEngineDir!!,
            propPrefix = PROP_PREFIX,
            githubReleasesApi = GITHUB_RELEASES_API,
            buildServerUrls = ::buildServerUrls,
            log = logFn,
            executor = executor!!)

    if (config.externalUrl != null) {
      externalClient =
          ExternalAiClient(config.externalUrl!!, config.externalApiKey, config.externalModel, logFn)
    }

    @Suppress("DEPRECATION")
    thinkingServer =
        ThinkingServerManager(
            mainServerPort = serverPort,
            threadCount = threadCount,
            gpuLayers = gpuLayers,
            detectedGpu = detectedGpu,
            ctxSize = ctxSize,
            parallelSlots = parallelSlots,
            extraServerArgs = extraServerArgs,
            detectPhysicalCores = ::detectPhysicalCores,
            log = logFn,
            cpuLimitPercent = cpuLimitPercent)

    messageBuilder =
        MessageBuilder(
            promptIdentity = config.promptIdentity,
            promptLocation = config.promptLocation,
            promptSearch = config.promptSearch,
            promptThinking = config.promptThinking,
            promptNoInternet = config.promptNoInternet,
            promptRules = config.promptRules,
            isExternalMode = config.isExternalMode,
            externalNoPrompt = config.externalNoPrompt,
            langService = langService!!,
            filterResults = BraveSearch.filterResults)

    chatCompletionService =
        ChatCompletionService(
            serverPort = { serverPort },
            maxTokens = { config.maxTokens },
            isExternalMode = { config.isExternalMode },
            externalUrl = { config.externalUrl },
            thinkingServerReady = { thinkingServerReady },
            thinkingServerPort = { thinkingServerPort },
            localPost = ::httpPost,
            localPostStreaming = ::httpPostStreaming,
            externalPost =
                externalClient?.let { c -> { e: String, b: String, t: Int -> c.post(e, b, t) } },
            externalPostStreaming =
                externalClient?.let { c ->
                  { e: String, b: String, ol: (String) -> Unit, ss: () -> Boolean, t: Int ->
                    c.postStreaming(e, b, ol, ss, t)
                  }
                },
            injectModelField = externalClient?.let { c -> { b: String -> c.injectModelField(b) } },
            log = logFn,
            extraParamsJson = config.extraParamsJson)

    webSearchHandler =
        WebSearchHandler(
            maxSearchRoundTrips = config.maxSearchRoundTrips,
            searchFollowUpPrompt = { q, dl, last ->
              val base = langService!!.searchFollowUpPrompt(q, dl, last)
              if (MailBridge.isAvailable) {
                "$base ${ChatPromptFragments.section("mail_followup") ?: ""}"
              } else base
            },
            buildMessages = { q, ip, ch, se, et, dl, le, ul ->
              messageBuilder!!.buildMessages(q, ip, ch, se, et, dl, le, ul)
            },
            chatCompletion = { mj, et, ids, mt, op, oec ->
              chatCompletionService!!.chatCompletion(mj, et, ids, mt, op, oec)
            },
            streamChatCompletion = { mj, s, et, ids, op, oec ->
              chatCompletionService!!.streamChatCompletion(mj, s, et, ids, op, oec)
            },
            log = logFn)

    // endregion Create services
    // region Log server state.
    log(LogLevel.INFO, "Llama release: $llamaRelease")
    log(LogLevel.INFO, "Model URL:   ${config.modelUrl}")
    log(LogLevel.INFO, "mmproj URL:  ${config.mmprojUrl ?: "(none — text-only mode)"}")
    log(LogLevel.INFO, "MaxPixels:   ${config.maxPixels}")
    log(LogLevel.INFO, "MaxUpload:   ${config.maxUploadBytes / (1024 * 1024)} MB")
    log(LogLevel.INFO, "MaxTokens:   ${config.maxTokens}")

    if (config.isExternalMode) {
      log(
          LogLevel.INFO,
          "External AI: ${config.externalUrl} (model: ${config.externalModel ?: "default"})")
    }

    if (config.hasThinkingModel) {
      log(LogLevel.INFO, "Thinking model URL:   ${config.thinkingModelUrl}")
      log(LogLevel.INFO, "Thinking mmproj URL:  ${config.thinkingMmprojUrl}")
    } else {
      log(LogLevel.INFO, "Thinking model: hybrid mode (no separate model configured)")
    }

    if (config.hasSpecialists) {
      log(
          LogLevel.INFO,
          "Specialists: ${config.specialists.size + config.externalSpecialists.size} configured")
      for ((name, entry) in config.specialists) {
        log(LogLevel.INFO, "  $name (local): ${entry.modelUrl}")
        if (entry.mmprojUrl != null) log(LogLevel.INFO, "    mmproj: ${entry.mmprojUrl}")
      }
      for ((name, entry) in config.externalSpecialists) {
        log(LogLevel.INFO, "  $name (external): ${entry.url} (model: ${entry.model ?: "default"})")
      }
    } else {
      log(LogLevel.INFO, "Specialists: none configured")
    }

    log(
        LogLevel.INFO,
        "BraveSearch: ${if (BraveSearch.isAvailable) "enabled" else "disabled (no API key)"}")
    log(
        LogLevel.INFO,
        "Update check: every ${config.checkIntervalHours}h" +
            (if (config.checkIntervalHours == 0L) " (disabled)" else ""))

    // Create external specialist clients for EVERY definition (system + every mandant), so a
    // tenant-private specialist can be routed as soon as the tenant is allowed to use it.
    syncRuntimeClients()

    // Register instance and available models for AI Form Assistance
    instance = this
    availableModels = buildAvailableModels()

    if (config.isExternalMode || externalOnly) {
      if (config.isExternalMode) {
        log(LogLevel.INFO, "External AI mode — skipping local model download and server startup")
        log(LogLevel.INFO, "  URL:   ${config.externalUrl}")
        log(
            LogLevel.INFO,
            "  Model: ${config.externalModel ?: "(not set — WARNING: most APIs require a model name)"}")
        log(
            LogLevel.INFO,
            "  Key:   ${if (config.externalApiKey != null) "(set, ${config.externalApiKey!!.length} chars)" else "(not set)"}")
      } else {
        log(
            LogLevel.INFO,
            "External-only mode (external) — no local engine started; external specialists only")
      }

      isActive = true
      serverReady = true
      specialistsReady = true
      // Start resource monitor (still useful for resource-gate even with external AI)
      startResourceMonitor(logFn)
      notificationService?.start(config.checkIntervalHours)
      log(LogLevel.INFO, "Standard (external) initialized and ready for requests")

      return
    }
    // endregion Log server state.
    // Start resource monitor
    startResourceMonitor(logFn)

    executor!!.submit {
      try {
        val localPlatform = detectPlatform()

        log(LogLevel.INFO, "Platform: ${localPlatform.os}/${localPlatform.arch}")

        val binary = downloadServerBinary(localPlatform)

        if (binary == null) {
          loadError = IllegalStateException("Failed to download LLAMA-Server binary")

          return@submit
        }

        val modelFileName = config.modelUrl.substringAfterLast("/")

        modelFile = File(modelsDir, modelFileName)

        if (!downloadWithResume(config.modelUrl, modelFile!!, "GGUF model")) {
          loadError = IllegalStateException("Failed to download GGUF model")

          return@submit
        }

        val mmprojUrl = config.mmprojUrl
        if (mmprojUrl != null) {
          val mmprojFileName = mmprojUrl.substringAfterLast("/")

          mmprojFile = File(modelsDir, mmprojFileName)

          if (!downloadWithResume(mmprojUrl, mmprojFile!!, "mmproj (vision projector)")) {
            loadError = IllegalStateException("Failed to download mmproj file")

            return@submit
          }
        } else {
          log(LogLevel.WARNING, "No mmproj configured — vision/image features will be unavailable")
        }

        val started = startServer(binary, modelFile!!, mmprojFile)

        if (!started) {
          loadError = IllegalStateException("LLAMA-Server failed to start")

          return@submit
        }

        isActive = true
        serverReady = true

        log(LogLevel.INFO, "Standard (llama) fast model initialized and ready for requests")

        if (config.hasThinkingModel) {
          val thinkingModelFileName = config.thinkingModelUrl!!.substringAfterLast("/")

          thinkingModelFile = File(modelsDir, thinkingModelFileName)

          if (!downloadWithResume(
              config.thinkingModelUrl!!, thinkingModelFile!!, "Thinking GGUF model")) {
            log(LogLevel.WARNING, "Failed to download thinking model — using fast model only")
            thinkingModelFile = null
          }

          if (thinkingModelFile != null && config.thinkingMmprojUrl != null) {
            val thinkingMmprojFileName = config.thinkingMmprojUrl!!.substringAfterLast("/")

            thinkingMmprojFile = File(modelsDir, thinkingMmprojFileName)

            if (!downloadWithResume(
                config.thinkingMmprojUrl!!, thinkingMmprojFile!!, "Thinking mmproj")) {
              log(LogLevel.WARNING, "Failed to download thinking mmproj — using fast model only")

              thinkingModelFile = null
              thinkingMmprojFile = null
            }
          }
        }

        if (thinkingModelFile != null) {
          val thinkingStarted =
              thinkingServer!!.start(binary, thinkingModelFile!!, thinkingMmprojFile, executor!!)

          if (thinkingStarted) {
            activeThinkingServerPort = thinkingServer!!.port

            log(LogLevel.INFO, "Thinking model server started on port ${thinkingServer!!.port}")
          } else {
            log(LogLevel.WARNING, "Thinking server failed to start — using fast model only")

            thinkingModelFile = null
          }
        }

        // Start specialist servers
        if (config.hasSpecialists) {
          var portOffset = 0

          for ((name, entry) in config.specialists) {
            log(LogLevel.INFO, "Downloading specialist '$name' model: ${entry.modelUrl}")

            val specModelFile = File(modelsDir, entry.modelUrl.substringAfterLast("/"))

            if (!downloadWithResume(
                entry.modelUrl, specModelFile, "Specialist '$name' model", entry.sha256)) {
              log(LogLevel.WARNING, "Failed to download specialist '$name' model — skipping")
              continue
            }

            var specMmprojFile: File? = null

            if (entry.mmprojUrl != null) {
              specMmprojFile = File(modelsDir, entry.mmprojUrl.substringAfterLast("/"))

              if (!downloadWithResume(
                  entry.mmprojUrl,
                  specMmprojFile,
                  "Specialist '$name' mmproj",
                  entry.mmprojSha256)) {
                log(
                    LogLevel.WARNING,
                    "Failed to download specialist '$name' mmproj — starting without vision")
                specMmprojFile = null
              }
            }

            @Suppress("DEPRECATION")
            val manager =
                SpecialistServerManager(
                    name = name,
                    mainServerPort = serverPort,
                    threadCount = threadCount,
                    gpuLayers = gpuLayers,
                    detectedGpu = detectedGpu,
                    ctxSize = ctxSize,
                    parallelSlots = parallelSlots,
                    extraServerArgs = extraServerArgs,
                    detectPhysicalCores = ::detectPhysicalCores,
                    log = logFn)

            val specStarted =
                manager.start(
                    binary,
                    specModelFile,
                    specMmprojFile,
                    executor!!,
                    preferredPortStart = serverPort + 200 + portOffset)

            if (specStarted) {
              specialistServers[name.lowercase()] = manager

              log(LogLevel.INFO, "Specialist '$name' server started on port ${manager.port}")
            } else {
              log(LogLevel.WARNING, "Specialist '$name' server failed to start — skipping")
            }

            portOffset += 20
          }
        }

        specialistsReady = true

        log(LogLevel.INFO, "Standard (llama) fully initialized and ready for requests")
      } catch (e: Exception) {
        loadError = e

        log(LogLevel.ERROR, "Initialization failed: ${e.message}", "", e)
      }
    }
    // Start the update checker independently of server startup
    notificationService?.start(config.checkIntervalHours)
  }

  /**
   * Shuts down any existing resource monitor and starts a fresh one.
   *
   * @param logFn Logger callback used by the monitor for diagnostics.
   */
  private fun startResourceMonitor(logFn: (LogLevel, String) -> Unit) {
    resourceMonitor?.shutdown()
    resourceMonitor =
        ResourceMonitor(
                detectedGpu, gpuLayers, config.maxComputePercent, config.maxRAMPercent, logFn)
            .also { it.start(executor!!) }
  }

  /**
   * Tears down all background resources: update checker, resource monitor, streaming sessions,
   * thinking server, and the base-class server process.
   *
   * @param shutdownData The formcycle shutdown payload (may be `null`).
   */
  override fun shutdown(shutdownData: IPluginShutdownData?) {
    notificationService?.shutdown()
    notificationService = null
    resourceMonitor?.shutdown()
    resourceMonitor = null
    serverReady = false

    thinkingServer?.stop()
    thinkingServer = null
    activeThinkingServerPort = 0

    specialistServers.values.forEach { it.stop() }
    specialistServers.clear()
    externalSpecialistClients.clear()
    specialistsReady = false

    externalClient = null
    messageBuilder = null
    chatCompletionService = null
    webSearchHandler = null

    streamingSessions.clear()

    executor?.shutdownNow()
    try {
      executor?.awaitTermination(5, TimeUnit.SECONDS)
    } catch (_: InterruptedException) {
      Thread.currentThread().interrupt()
    }
    executor = null

    instance = null
    availableModels = emptyList()

    super.shutdown(shutdownData)
  }

  // region AI Form Assistance

  /**
   * Routes a form-assist request to the appropriate AI model and returns the raw completion text.
   *
   * When a Brave Search API key is configured, the model gains design-time web access: it may reply
   * with ONLY a `CALL:search(query='…')` (or `CALL:fetch(url='…')`) marker, which is executed here
   * and whose results are fed back before the model produces its normal output — so it can look up
   * current API documentation instead of inventing endpoints. The marker protocol is injected into
   * the conversation's system message by [injectWebAccessInstruction], so it works with the
   * DB-seeded prompts as they are. Without a key — or when the plugin property
   * [WEB_ACCESS_PROPERTY] (`AI_FormAssistant_WebAccess`) is set to `false` — nothing changes.
   *
   * @param modelId One of: `"standard"`, `"thinking"`, `"specialist:<name>"`,
   *   `"ext-specialist:<name>"`.
   * @param messagesJson A JSON array of chat-completion messages (system + user roles).
   * @return The raw text response from the AI model.
   */
  internal fun performFormAssist(
      modelId: String,
      messagesJson: String,
      // TRUE for a FORM BUILD pass: the answer is a large JSON document, so the output budget must
      // go
      // into the JSON and not into a long chain of thought. A reasoning-capable provider otherwise
      // burns the whole budget in its reasoning channel and returns EMPTY content (observed: 144k
      // chars of reasoning, `finish_reason="length"`, no form JSON at all). See
      // [resolveReasoningEffort].
      buildPass: Boolean = false
  ): String {
    // Cap the reasoning budget for a BUILD pass (see [resolveReasoningEffort]). Kept per THREAD
    // because the routing happens several calls deeper ([callFormAssistModel]) and every web-access
    // round must inherit it. It is overwritten by the very next call, so a pooled thread can never
    // leak a previous run's cap.
    buildPassReasoningCap.set(if (buildPass) BUILD_REASONING_CAP else null)
    val svc = chatCompletionService ?: error("AI service not ready")
    // Start a fresh usage accumulator: takeLastAssistUsage() must report exactly THIS call (with
    // all
    // of its web-access rounds), never a mixture with an earlier pass of the same run.
    assistUsage.remove()
    // ext-specialist uses its own external client — skip local server readiness check.
    // In external-only mode (externalOnly) there is no local server at all.
    val usesLocalServer =
        !config.isExternalMode && !externalOnly && !modelId.startsWith("ext-specialist:")
    if (usesLocalServer) {
      if (!serverReady || !isServerAlive()) {
        error(
            "Local AI model is not ready. It may still be loading or the server process has stopped.")
      }
    }
    // region Design-time web access (Brave Search). Disabled without an API key or when the
    // effective Brave Search switch (per-mandant override > system default > auto-from-key) is off
    // for the assistant passes.
    val webAccessMandantId = AiSystemConfigProvider.currentMandantId()
    if (!AiSystemConfigProvider.hasBraveSearchApiKey(webAccessMandantId) ||
        !AiSystemConfigProvider.braveSearchEnabledFor(webAccessMandantId)) {
      return callFormAssistModel(svc, modelId, messagesJson, ::accumulateAssistUsage)
    }
    // Apply the effective per-mandant Brave Search settings (override > system > plugin) for the
    // requests issued during this web-access round-trip.
    BraveSearch.maxResults = AiSystemConfigProvider.braveSearchMaxResultsFor(webAccessMandantId)
    BraveSearch.filterResults = AiSystemConfigProvider.braveSearchFilterResultsFor(webAccessMandantId)
    var roundMessages = injectWebAccessInstruction(messagesJson)
    var answer = callFormAssistModel(svc, modelId, roundMessages, ::accumulateAssistUsage)
    for (round in 1..maxWebAccessRoundTrips) {
      val request = resolveWebAccessRequest(answer) ?: break
      log(
          LogLevel.INFO,
          "Web access enabled — feeding the tool result back to the model " +
              "(round $round/$maxWebAccessRoundTrips): ${request.first.take(120)}")
      roundMessages = appendWebAccessMessages(roundMessages, request.second, request.first)
      // Remember what was just looked up: a LATER pass of the SAME request (the build pass that
      // follows this one) receives these notes through [takeWebAccessNotes], so a URL found here is
      // not thrown away.
      webAccessNotes.set((webAccessNotes.get()?.plus("\n\n") ?: "") + request.second)
      answer = callFormAssistModel(svc, modelId, roundMessages, ::accumulateAssistUsage)
    }
    return stripWebAccessMarkers(answer)
    // endregion Design-time web access
  }

  /**
   * Web-search/fetch results collected by an EARLIER pass of the CURRENT request on this thread.
   *
   * The assistant runs SEVERAL passes per request (intent classification, chat classification, the
   * clarification/history round, then the form/workflow build) and web access is enabled for all of
   * them. The model regularly looks something up in an early pass and then never sees it again:
   * observed — the clarification round searched for a browser-game page and restated the working
   * URL in its answer, but a clarification answer that is not a question is DISCARDED (it is not a
   * form), so the build pass re-emitted the OLD iframe `src` that led to a 404. These notes are
   * handed to the build pass instead (see `AICodBiAssistant`).
   */
  private val webAccessNotes = ThreadLocal<String?>()

  /**
   * Reasoning-budget CAP for the FORM BUILD pass executing on this thread, or `null` for "no cap".
   * Set by [performFormAssist]'s `buildPass` flag and consumed by [resolveReasoningEffort].
   */
  private val buildPassReasoningCap = ThreadLocal<String?>()

  /**
   * Returns the web-access transcript collected on THIS thread since the last call and clears it.
   *
   * A request that never builds anything (e.g. it ends in the clarification popup) leaves its notes
   * behind; the next request on the same pooled thread drains them when it starts, so notes can
   * only ever come from the run that consumes them.
   */
  internal fun takeWebAccessNotes(): String? {
    val notes = webAccessNotes.get()
    webAccessNotes.remove()
    return notes?.takeIf { it.isNotBlank() }
  }

  /** Normalizes a reasoning-effort value; `null`/blank/`default` mean "not configured". */
  private fun normalizeReasoningEffort(raw: String?): String? =
      raw?.trim()?.lowercase()?.takeIf { it.isNotEmpty() && it != "default" }

  /**
   * Sets the PER-REQUEST reasoning-budget override for the run executing on the current thread.
   *
   * `AICodBiAssistant.handleRun` calls this ONCE at the start of every run — `null` included — so a
   * pooled thread can never leak the previous run's value. A blank or `default` value means "use
   * the configured property", i.e. no per-request override.
   */
  internal fun setRequestReasoningEffort(value: String?) {
    requestReasoningEffort.set(normalizeReasoningEffort(value))
  }

  /**
   * The specialist name a `modelId` refers to, or `null` for the non-specialist routes. The name is
   * lowercased to match the keys of [specialistReasoningEffort].
   */
  private fun specialistNameForReasoning(modelId: String): String? =
      when {
        modelId.startsWith("ext-specialist:") ->
            modelId.removePrefix("ext-specialist:").trim().lowercase().takeIf { it.isNotEmpty() }
        modelId.startsWith("specialist:") ->
            modelId.removePrefix("specialist:").trim().lowercase().takeIf { it.isNotEmpty() }
        else -> null
      }

  /**
   * The reasoning budget configured for [modelId] — the per-specialist value from the *Specialists*
   * page (mandant > system), then the plugin property `AI_Assistant_ReasoningEffort_<name>`, then
   * the global value. `null` when none is set (the provider default applies). Ignores any
   * per-request override — this is the value the assistant dialog shows as the effective default for
   * the selected model.
   */
  internal fun configuredReasoningEffort(modelId: String): String? {
    val mandantId = AiSystemConfigProvider.currentMandantId()
    val specialistName = specialistNameForReasoning(modelId)
    if (specialistName != null) {
      AiSystemConfigProvider.specialistReasoningEffortFor(mandantId, specialistName)?.let {
        return it
      }
      specialistReasoningEffort[specialistName]?.let {
        return it
      }
    }
    return AiSystemConfigProvider.reasoningEffortFor(mandantId)
  }

  /**
   * Resolves the reasoning budget for a form-assist call to [modelId], applying the precedence
   * (highest first):
   * 1. the per-REQUEST selection (the assistant dialog's dropdown, set via
   *    [setRequestReasoningEffort]);
   * 2. the per-specialist row on the *Specialists* page, then the plugin property
   *    `AI_Assistant_ReasoningEffort_<specialistName>`;
   * 3. the global value (config page, then `AI_Assistant_ReasoningEffort`);
   * 4. `null` — send nothing and use the provider's own default.
   *
   * The result is handed to [ChatCompletionService.chatCompletion] as its per-call override. A
   * `default`/blank request value (or none) falls through to the configured sources.
   */
  internal fun resolveReasoningEffort(modelId: String): String? {
    val resolved = requestReasoningEffort.get() ?: configuredReasoningEffort(modelId)
    // BUILD passes are CAPPED at the lowest level. Building a form OR a workflow from a document is
    // a transcription task: the model must emit a large JSON document, and every token spent
    // thinking is a token not spent on the answer. A reasoning provider left on its default (or on
    // `medium`/`high`) otherwise answers a build with EMPTY content and a 100k+ char analysis
    // (observed on a 5-image request: 35598 reasoning tokens, `content` empty — the workflow pass
    // then had nothing to parse). The cap is a MAXIMUM, so an explicitly configured `low` stays
    // `low`, and the chat/classify/translate passes (no cap set) keep the user's or the plugin's
    // setting unchanged.
    val cap = buildPassReasoningCap.get() ?: return resolved
    return if (reasoningRank(resolved) > reasoningRank(cap)) cap else resolved
  }

  /**
   * The reasoning level a FORM BUILD pass is capped at. `low` is the lowest level the external
   * reasoning APIs accept (`low`/`medium`/`high`), so it both frees the output budget and stays
   * within every provider's supported set.
   */
  private val BUILD_REASONING_CAP = "low"

  /** `low` < `medium` < `high`; an unset/provider-default budget ranks highest, so a cap wins. */
  private fun reasoningRank(effort: String?): Int =
      when (effort?.trim()?.lowercase()) {
        "low" -> 0
        "medium" -> 1
        "high" -> 2
        else -> 3
      }

  /** The value the assistant dropdown should preselect for [modelId] (`default` when unset). */
  internal fun reasoningEffortSelectionFor(modelId: String): String =
      configuredReasoningEffort(modelId) ?: "default"

  /**
   * Provider-reported token usage of one form-assist call, summed over all of its rounds.
   *
   * [cachedPromptTokens] is the share of [promptTokens] the provider served from its own prompt
   * cache — reported by [ChatCompletionService] when the provider exposes such a counter. It is a
   * DIAGNOSTIC value: `AICodBiAssistant` shows it per AI call in the change log so the
   * cache-friendly prompt layout (see `AI_Assistant_PromptCaching`) can be verified to actually
   * produce cache hits instead of being assumed to. Providers without prompt caching always
   * report 0.
   */
  /**
   * A configured specialist model for AI Form Assistance, with its exact (case-preserving) [name]
   * and whether it is an [external] OpenAI-compatible API specialist (as opposed to a local GGUF
   * specialist).
   *
   * The name is the value to write into a `data-cb-Specialist` attribute.
   */
  data class SpecialistInfo(val name: String, val external: Boolean)

  internal data class AssistUsage(
      val promptTokens: Int,
      val completionTokens: Int,
      val cachedPromptTokens: Int = 0
  ) {
    val total: Int
      get() = promptTokens + completionTokens
  }

  /** Accumulator for [assistUsage] — one entry per thread, reset at the start of each call. */
  private val assistUsage = ThreadLocal<AssistUsage?>()

  private fun accumulateAssistUsage(
      promptTokens: Int,
      completionTokens: Int,
      cachedPromptTokens: Int = 0
  ) {
    val current = assistUsage.get()
    assistUsage.set(
        AssistUsage(
            (current?.promptTokens ?: 0) + promptTokens,
            (current?.completionTokens ?: 0) + completionTokens,
            (current?.cachedPromptTokens ?: 0) + cachedPromptTokens))
  }

  /**
   * The REAL, provider-reported token usage of the last [performFormAssist] call on THIS thread —
   * including every web-access round it performed — or null when the server reported none (then the
   * caller keeps its chars/4 estimate as a fallback).
   *
   * Must be read immediately after the matching [performFormAssist] call: it clears the
   * accumulator.
   */
  internal fun takeLastAssistUsage(): AssistUsage? = assistUsage.get().also { assistUsage.remove() }

  /**
   * Sends one chat-completion request for [messagesJson] through the route selected by [modelId]
   * (the original [performFormAssist] routing, shared by every web-access round).
   */
  private fun callFormAssistModel(
      svc: ChatCompletionService,
      modelId: String,
      messagesJson: String,
      onUsage: ((Int, Int, Int) -> Unit)? = null
  ): String {
    // Apply the reasoning-budget precedence for THIS call: per-request selection > per-specialist
    // property > global property > provider default (see [resolveReasoningEffort]).
    val reasoningEffort = resolveReasoningEffort(modelId)
    return when {
      modelId == "thinking" ->
          svc.chatCompletion(
              messagesJson,
              enableThinking = true,
              reasoningEffort = reasoningEffort,
              onUsage = onUsage)
      modelId.startsWith("specialist:") -> {
        val name = modelId.removePrefix("specialist:")
        val port = specialistServers[name]?.port ?: error("Specialist '$name' not ready")
        svc.chatCompletion(
            messagesJson, overridePort = port, reasoningEffort = reasoningEffort, onUsage = onUsage)
      }
      modelId.startsWith("ext-specialist:") -> {
        val name = modelId.removePrefix("ext-specialist:")
        val client =
            externalSpecialistClients[name] ?: error("External specialist '$name' not found")
        val specialistMaxTokens =
            config.externalSpecialists.entries
                .firstOrNull { it.key.equals(name, ignoreCase = true) }
                ?.value
                ?.maxTokens
        svc.chatCompletion(
            messagesJson,
            overrideExternalClient = client,
            overrideMaxTokens = specialistMaxTokens,
            reasoningEffort = reasoningEffort,
            onUsage = onUsage)
      }
      // For form-assist the response is a full form JSON, which can be large.
      // Local models default to AI_LLAMA_STD_MaxTokens (default 2048), which is too small for
      // complex multi-page forms. Force a larger budget for local models only.
      // External APIs (e.g. Groq) use their own generous defaults and count requested max_tokens
      // toward rate limits, so we do not override them here.
      else -> {
        val formMaxTokens = if (config.isExternalMode) null else 16384
        svc.chatCompletion(
            messagesJson,
            overrideMaxTokens = formMaxTokens,
            reasoningEffort = reasoningEffort,
            onUsage = onUsage)
      }
    }
  }

  /** Maximum web-access tool round-trips per form-assist request (mirrors the chat/proxy cap). */
  private val maxWebAccessRoundTrips = 2

  /**
   * The design-time web-access protocol, appended to the conversation's system message. It is an
   * extra, self-contained paragraph so the model can use web access regardless of which DB-seeded
   * form prompt is active, and it is deliberately strict about emitting the marker ALONE so the
   * strict-JSON output format is never mixed with a tool call.
   */
  private val WEB_ACCESS_INSTRUCTION =
      "\n\nWEB ACCESS (available: Brave web search): if you need external, current or verifiable " +
          "information that you do not know reliably — e.g. the CURRENT documentation, endpoint " +
          "URL or parameters of a third-party API, or current data such as weather, prices or " +
          "opening hours — NEVER guess and NEVER invent a URL or endpoint. Instead reply with " +
          "EXACTLY this and NOTHING else: CALL:search(query='your search query') — the system runs " +
          "the search and sends you the results, then you answer again with your normal output. To " +
          "read ONE specific page whose URL is already known (e.g. an API documentation page) " +
          "reply with ONLY: CALL:fetch(url='https://…'). Never combine a CALL: marker with your " +
          "normal JSON answer, never emit more than one marker, and use web access at most twice " +
          "per request."

  /**
   * Appends [WEB_ACCESS_INSTRUCTION] to the first `system` message of the conversation, or prepends
   * a new system message when none exists (or its content is not a plain string, e.g. vision
   * parts).
   *
   * @return The re-serialized messages array, or [messagesJson] unchanged when it cannot be parsed.
   */
  private fun injectWebAccessInstruction(messagesJson: String): String {
    return try {
      val messages = JsonParser.parseString(messagesJson) as? JsonArray ?: return messagesJson
      val system =
          messages
              .firstOrNull { it.isJsonObject && it.asJsonObject.get("role")?.asString == "system" }
              ?.asJsonObject
      val content = system?.get("content")
      if (system != null && content != null && content.isJsonPrimitive) {
        system.addProperty("content", content.asString + WEB_ACCESS_INSTRUCTION)
      } else {
        val withInstruction = JsonArray()
        withInstruction.add(
            JsonObject().apply {
              addProperty("role", "system")
              addProperty("content", WEB_ACCESS_INSTRUCTION.trim())
            })
        messages.forEach { withInstruction.add(it) }
        return withInstruction.toString()
      }
      messages.toString()
    } catch (_: Exception) {
      messagesJson
    }
  }

  /**
   * Detects and executes a tool request in the model's answer.
   *
   * @param answer The model's raw answer.
   * @return A pair of (result context fed back to the model, the model's tool-request answer), or
   *   `null` when the answer asks for no tool (the normal case).
   */
  private fun resolveWebAccessRequest(answer: String): Pair<String, String>? {
    UrlFetcher.CALL_FETCH_PATTERN.find(answer)?.let { match ->
      val url = match.groupValues[1]
      log(LogLevel.INFO, "Web access: fetching URL requested by the model: '$url'")
      return UrlFetcher.formatResultForModel(UrlFetcher.fetch(url)) to answer
    }
    BraveSearch.CALL_SEARCH_PATTERN.find(answer)?.let { match ->
      val query = BraveSearch.sanitizeQuery(match.groupValues[1])
      log(LogLevel.INFO, "Web access: searching the web for: '$query'")
      val results = BraveSearch.search(query)
      if (results.isEmpty()) {
        log(LogLevel.WARNING, "Web access: the search returned no results for '$query'")
        return "The web search returned no results. Answer with your normal output now." to answer
      }
      return BraveSearch.formatResultsForModel(results) to answer
    }
    return null
  }

  /**
   * Appends the model's tool request and the tool's result as two extra conversation messages so
   * the model can answer again with its normal output.
   */
  private fun appendWebAccessMessages(
      messagesJson: String,
      assistantContent: String,
      toolResult: String
  ): String {
    return try {
      val messages = JsonParser.parseString(messagesJson) as? JsonArray ?: return messagesJson
      messages.add(
          JsonObject().apply {
            addProperty("role", "assistant")
            addProperty("content", assistantContent)
          })
      messages.add(
          JsonObject().apply {
            addProperty("role", "user")
            addProperty(
                "content",
                "$toolResult\n\nNow produce your normal output for the original request (strict " +
                    "JSON where the task requires it). Do NOT emit another CALL: marker unless it " +
                    "is really necessary.")
          })
      messages.toString()
    } catch (_: Exception) {
      messagesJson
    }
  }

  /** Removes leftover tool markers so a `CALL:…` can never leak into the persisted form JSON. */
  private fun stripWebAccessMarkers(answer: String): String {
    var cleaned = BraveSearch.CALL_SEARCH_PATTERN.replace(answer, "")
    cleaned = UrlFetcher.CALL_FETCH_PATTERN.replace(cleaned, "")
    val trimmed = cleaned.trim()
    return if (trimmed.isEmpty()) answer.trim() else trimmed
  }

  /**
   * Resolves the configured price per 1,000,000 tokens for the given model id, or `null` when the
   * model has no configured price (or the config has not been parsed yet).
   *
   * @param modelId One of: `"standard"`, `"thinking"`, `"specialist:<name>"`,
   *   `"ext-specialist:<name>"`.
   */
  fun priceForModel(modelId: String): ModelPrice? =
      if (::config.isInitialized) config.priceForModel(modelId) else null

  /**
   * The configured specialist models (local GGUF and external API), with their exact
   * (case-preserving) names. Used during form assistance so the AI knows which `data-cb-Specialist`
   * values are valid. Empty when no specialists are configured or the config has not been parsed.
   */
  fun configuredSpecialists(): List<SpecialistInfo> {
    if (!::config.isInitialized) return emptyList()
    return buildList {
      for (name in config.specialists.keys) add(SpecialistInfo(name, external = false))
      for (name in config.externalSpecialists.keys) add(SpecialistInfo(name, external = true))
    }
  }

  /**
   * Re-reads the persisted specialists and applies them to the RUNNING configuration: re-merges the
   * plugin-property specialists with the config-page rows, recreates the external specialist clients
   * and rebuilds [availableModels]. A no-op until [initialize] has parsed the properties.
   */
  private fun refreshSpecialistsInternal() {
    if (!::config.isInitialized) return
    runCatching { syncRuntimeClients() }
        .onFailure { e ->
          log(LogLevel.WARNING, "Failed to refresh config-page AI specialists: ${e.message}")
        }
  }

  /**
   * Rebuilds the global specialist definitions and external clients from the union of plugin
   * properties and all config-page rows, then rebuilds [availableModels] (the system-agnostic list;
   * per-request model lists are produced by [effectiveModels]).
   */
  private fun syncRuntimeClients() {
    val definitions =
        AiSpecialistsStore.runtimeDefinitions(
            effectiveLocalSpecialists(), effectiveExternalSpecialists())
    config = config.copy(specialists = definitions.first, externalSpecialists = definitions.second)
    rebuildExternalSpecialistClients()
    availableModels = buildAvailableModels()
    log(
        LogLevel.INFO,
        "AI specialists synced: local=${config.specialists.keys} " +
            "external=${config.externalSpecialists.keys} -> models=${availableModels.map { it.id }}")
  }

  /**
   * The local (GGUF) specialists for the runtime: union of the instance's own property parse and
   * the deployment specialists cached by [AiSystemConfigProvider]. The provider snapshot is seeded
   * from the full plugin properties, so it also works when this instance's `configData` did not
   * carry the specialist keys.
   */
  private fun effectiveLocalSpecialists(): Map<String, StandardConfig.SpecialistEntry> {
    val result = LinkedHashMap<String, StandardConfig.SpecialistEntry>()
    for (p in AiSystemConfigProvider.configuredSpecialists) {
      if (p.external) continue
      val url = p.url?.trim()?.takeIf { it.isNotEmpty() } ?: continue
      result[p.name] =
          StandardConfig.SpecialistEntry(
              modelUrl = url,
              mmprojUrl = p.mmprojUrl?.trim()?.takeIf { it.isNotEmpty() },
              currency = p.currency?.trim()?.takeIf { it.isNotEmpty() },
              pricePerMInput = p.pricePerMInput?.takeIf { it >= 0.0 },
              pricePerMOutput = p.pricePerMOutput?.takeIf { it >= 0.0 },
              pricePerMCachedInput = p.pricePerMCachedInput?.takeIf { it >= 0.0 })
    }
    for ((name, entry) in propertyLocalSpecialists) result.putIfAbsent(name, entry)
    return result
  }

  /**
   * The external (OpenAI-compatible) specialists for the runtime: union of the instance's own
   * property parse and the deployment specialists cached by [AiSystemConfigProvider].
   */
  private fun effectiveExternalSpecialists(): Map<String, StandardConfig.ExternalSpecialistEntry> {
    val result = LinkedHashMap<String, StandardConfig.ExternalSpecialistEntry>()
    for (p in AiSystemConfigProvider.configuredSpecialists) {
      if (!p.external) continue
      val url = p.url?.trim()?.trimEnd('/')?.takeIf { it.isNotEmpty() } ?: continue
      result[p.name] =
          StandardConfig.ExternalSpecialistEntry(
              url = url,
              apiKey = p.apiKey?.trim()?.takeIf { it.isNotEmpty() },
              model = p.model?.trim()?.takeIf { it.isNotEmpty() },
              maxTokens = p.maxTokens?.takeIf { it > 0 },
              extraParams = p.extraParams?.trim()?.takeIf { it.isNotEmpty() },
              currency = p.currency?.trim()?.takeIf { it.isNotEmpty() },
              pricePerMInput = p.pricePerMInput?.takeIf { it >= 0.0 },
              pricePerMOutput = p.pricePerMOutput?.takeIf { it >= 0.0 },
              pricePerMCachedInput = p.pricePerMCachedInput?.takeIf { it >= 0.0 })
    }
    for ((name, entry) in propertyExternalSpecialists) result.putIfAbsent(name, entry)
    return result
  }

  /** Recreates the [ExternalAiClient] of every external specialist in the current [config]. */
  private fun rebuildExternalSpecialistClients() {
    val wanted = config.externalSpecialists.keys.map { it.lowercase() }.toSet()
    externalSpecialistClients.keys.retainAll(wanted)
    for ((name, entry) in config.externalSpecialists) {
      externalSpecialistClients[name.lowercase()] =
          ExternalAiClient(
              entry.url,
              entry.apiKey,
              entry.model,
              { level, msg -> log(level, msg) },
              entry.extraParams)
    }
  }

  /** Builds the assistant model list from the CURRENT [config] (standard, thinking, specialists). */
  private fun buildAvailableModels(): List<ModelEntry> =
      buildModelList(config.specialists, config.externalSpecialists)

  /** Builds a model list from explicit specialist maps (standard, thinking, specialists). */
  private fun buildModelList(
      local: Map<String, StandardConfig.SpecialistEntry>,
      external: Map<String, StandardConfig.ExternalSpecialistEntry>
  ): List<ModelEntry> =
      buildList {
        if (config.isExternalMode) {
          add(ModelEntry("standard", "External (${config.externalModel ?: "default"})"))
        } else if (!externalOnly) {
          // Local mode: standard + optional thinking + local specialists
          add(ModelEntry("standard", "Standard (local)"))
        }
        // externalOnly without AI_LLAMA_STD_ExternalUrl: no local standard/thinking model is
        // usable, so only the (external) specialists are registered below.
        if (config.hasThinkingModel && !externalOnly) {
          add(ModelEntry("thinking", "Thinking (local)"))
        }
        for (name in local.keys) {
          add(ModelEntry("specialist:${name.lowercase()}", "Specialist: $name"))
        }
        for (name in external.keys) {
          add(ModelEntry("ext-specialist:${name.lowercase()}", "External: $name"))
        }
      }

  /**
   * The model list available to [mandantId]: standard/thinking plus the specialists the mandant is
   * actually allowed to use (system-wide + private, with per-mandant enable switches applied).
   */
  fun effectiveModels(mandantId: Long): List<ModelEntry> {
    val (local, external) = effectiveSpecialists(mandantId)
    return buildModelList(local, external)
  }

  /** Whether [modelId] is usable for [mandantId] (used to reject cross-tenant specialist access). */
  fun isModelAllowed(mandantId: Long, modelId: String): Boolean =
      when {
        modelId == "standard" -> config.isExternalMode || !externalOnly
        modelId == "thinking" -> config.hasThinkingModel && !externalOnly
        modelId.startsWith("specialist:") || modelId.startsWith("ext-specialist:") ->
            effectiveModels(mandantId).any { it.id.equals(modelId, ignoreCase = true) }
        else -> false
      }

  /** The specialist names visible to [mandantId] (for `data-cb-Specialist` prompt context). */
  fun configuredSpecialists(mandantId: Long): List<SpecialistInfo> {
    val (local, external) = effectiveSpecialists(mandantId)
    return buildList {
      for (name in local.keys) add(SpecialistInfo(name, external = false))
      for (name in external.keys) add(SpecialistInfo(name, external = true))
    }
  }

  /** Resolves the effective specialist maps for [mandantId]. */
  private fun effectiveSpecialists(
      mandantId: Long
  ): Pair<
      Map<String, StandardConfig.SpecialistEntry>,
      Map<String, StandardConfig.ExternalSpecialistEntry>> =
      runCatching {
            AiSpecialistsStore.mergeRuntimeSpecialists(
                effectiveLocalSpecialists(), effectiveExternalSpecialists(), mandantId)
          }
          .getOrElse { e ->
            log(
                LogLevel.WARNING,
                "Failed to resolve specialists for mandant $mandantId: ${e.message}")
            effectiveLocalSpecialists() to effectiveExternalSpecialists()
          }

  /** The request mandant set via [withMandantId], for prompt-building helpers without request context. */
  fun currentMandantId(): Long = currentMandant.get()

  /**
   * Whether a default/main model (the `standard` routing id) is available for AI Form Assistance.
   * `false` in external-only mode without an external URL, where only external specialists are
   * usable.
   */
  fun hasDefaultModel(): Boolean {
    if (!::config.isInitialized) return false
    return config.isExternalMode || !externalOnly
  }

  // endregion AI Form Assistance
  // endregion Lifecycle
  // region Thinking Model Server
  // Extracted to ThinkingServerManager -- see ThinkingServerManager.kt
  // endregion Thinking Model Server
  // region Servlet-Execution
  /**
   * Routes incoming requests to one of three handlers:
   * 1. [handleStreamPoll] -- returns the current state of an in-flight streaming session.
   * 2. [handleHealthCheck] -- returns server readiness, model info, and resource status.
   * 3. [handleNewQuestion] -- processes a new question (streaming or synchronous).
   *
   * @param params Servlet execution context with request headers and payload data.
   * @return A JSON servlet response containing polling data, health state, or inference output.
   * @throws FCPluginException If request handling fails unexpectedly.
   */
  override fun execute(params: IPluginServletActionParams): IPluginServletActionRetVal {
    withMandantId(AiSystemConfigProvider.resolveMandantId(params))
    try {
      val pollId =
          params.headerMap.entries.find { it.key.equals("X-Stream-Poll", ignoreCase = true) }?.value

      if (pollId != null) return handleStreamPoll(pollId, params)

      val isHealthCheck =
          params.headerMap.entries.any {
            it.key.equals("X-Health-Check", ignoreCase = true) &&
                it.value.equals("true", ignoreCase = true)
          }

      if (isHealthCheck) return handleHealthCheck(params)

      val mailForwardTo =
          params.headerMap.entries
              .find { it.key.equals("X-Mail-Forward", ignoreCase = true) }
              ?.value
      if (mailForwardTo != null) return handleMailForward(params, mailForwardTo)

      return handleNewQuestion(params)
    } catch (e: FCPluginException) {
      throw e
    } catch (e: Exception) {
      throw FCPluginException("Unexpected error in CodBi AI LLAMA STD: ${e.message}", e)
    } finally {
      clearMandantId()
    }
  }

  /**
   * Returns the current state of an in-flight streaming session identified by [pollId]. Handles
   * stop requests via X-Stream-Stop header.
   *
   * @param pollId The stream session identifier from `X-Stream-Poll`.
   * @param params The current servlet action parameters and headers.
   * @return A JSON response with stream text, completion flag, optional error, and metadata.
   */
  private fun handleStreamPoll(
      pollId: String,
      params: IPluginServletActionParams
  ): IPluginServletActionRetVal {
    cleanupStaleSessions()

    val wantsStop =
        params.headerMap.entries.any {
          it.key.equals("X-Stream-Stop", ignoreCase = true) &&
              it.value.equals("true", ignoreCase = true)
        }
    val session = streamingSessions[pollId]
    session?.let { it.lastActivityTime = System.currentTimeMillis() }

    if (session != null && wantsStop) {
      session.stopRequested = true

      log(LogLevel.INFO, "Stop requested for stream $pollId")
    }

    if (session == null) {
      return gsonResponse(ErrorResponse("Unknown or expired stream session."))
    }

    val text = session.currentText()
    val done = session.done
    val err = session.error
    val resStatus = session.resourceStatus

    session.resourceStatus = null

    val visibleText =
        if (!session.searching &&
            !session.fetching &&
            !session.sendingMail &&
            text.trimStart().startsWith("CALL"))
            ""
        else text
    val thinkingText = session.currentThinking()

    val confidence =
        if (done && session.logprobsAvailable) {
          val uncertainTokens = mutableListOf<UncertainToken>()
          var charOffset = 0
          for ((tok, lp) in session.snapshotLogprobs()) {
            if (lp < -2.0) uncertainTokens.add(UncertainToken(tok, lp, charOffset))
            charOffset += tok.length
          }
          ConfidenceData(
              mean = session.meanLogprob(),
              uncertainTokens = uncertainTokens,
              logprobRepetition = if (session.logprobRepetitionDetected) true else null)
        } else null

    // Read live queue size so the badge actualizes on every poll (subtract 1 to exclude own
    // ticket).
    val qPos = if (session.queuePosition > 0) (AI.queueTickets.size - 1).takeIf { it > 0 } else null
    val qBadge =
        if (qPos != null) true
        else AiSystemConfigProvider.queueBadgeEnabledFor(AiSystemConfigProvider.currentMandantId()).takeIf { it }
    val qWait = if (qPos != null) AI.estimateWaitMs(session.queueTicket) else null

    val response =
        StreamPollResponse(
            text = visibleText,
            done = if (err != null) true else done,
            error = err,
            resourceStatus = resStatus,
            searching = if (session.searching) true else null,
            searchQuery = session.searchQuery,
            fetching = if (session.fetching) true else null,
            fetchUrl = session.fetchUrl,
            sendingMail = if (session.sendingMail) true else null,
            mailRecipient = session.mailRecipient,
            thinking = thinkingText.ifEmpty { null },
            modelType = session.modelType,
            i18n =
                I18nLabels(
                    reasoningLabel = session.labels.reasoningLabel,
                    showReasoningLabel = session.labels.showReasoningLabel,
                    showSourcesLabel = session.labels.showSourcesLabel,
                    searchingLabel = session.labels.searchingLabel,
                    searchingLabelNoQuery = session.labels.searchingLabelNoQuery,
                    readingLabel = session.labels.readingLabel,
                    readingLabelNoUrl = session.labels.readingLabelNoUrl,
                    sendingMailLabel = session.labels.sendingMailLabel,
                    sendingMailLabelNoRecipient = session.labels.sendingMailLabelNoRecipient,
                    thinkingLabel = session.labels.thinkingLabel,
                    copyResponseLabel = session.labels.copyResponseLabel,
                    copyReasoningLabel = session.labels.copyReasoningLabel),
            confidence = confidence,
            queuePosition = qPos,
            queueBadge = qBadge,
            estimatedWaitMs = qWait,
            autoMailSent = session.autoMailSent,
            autoMailError = session.autoMailError)

    return gsonResponse(response)
  }

  /**
   * Returns server readiness status, model info, and optional thinking-model state.
   *
   * @return A health-check response describing readiness or initialization errors.
   */
  private fun handleHealthCheck(
      params: IPluginServletActionParams? = null
  ): IPluginServletActionRetVal {
    if (loadError != null) {
      return gsonResponse(ErrorResponse("Failed to initialize: ${loadError?.message ?: "unknown"}"))
    }

    if (!::config.isInitialized) {
      return gsonResponse(ErrorResponse("Plugin is still initializing. Please wait."))
    }

    // ...existing code...

    if (!config.isExternalMode && !externalOnly && !serverReady) {
      return gsonResponse(
          ErrorResponse("Model is not ready yet. It may still be downloading or loading."))
    }

    // Optional specialist name from X-Specialist header. When a specialist is selected via
    // the `specialist` toLoad property, the chat page sends this header so the status bubble
    // can reflect the specialist's actual model name rather than the default.
    val specialistName =
        params
            ?.headerMap
            ?.entries
            ?.find { it.key.equals("X-Specialist", ignoreCase = true) }
            ?.value
            ?.trim()
            ?.takeIf { it.isNotEmpty() }

    fun stripModelSuffix(raw: String): String =
        raw.removeSuffix(".gguf").replace(Regex("-[QFqf][0-9_]+[A-Za-z_]*$"), "")

    val resolvedDisplayModel: String? =
        specialistName?.let { name ->
          val extEntry =
              config.externalSpecialists.entries
                  .find { it.key.equals(name, ignoreCase = true) }
                  ?.value
          val localEntry =
              config.specialists.entries.find { it.key.equals(name, ignoreCase = true) }?.value
          extEntry?.let { ext -> (ext.model ?: name).substringAfterLast("/") }
              ?: localEntry?.let { spec -> stripModelSuffix(spec.modelUrl.substringAfterLast("/")) }
        }

    val displayModel =
        resolvedDisplayModel
            ?: if (config.isExternalMode) {
              (config.externalModel ?: "External AI").substringAfterLast("/")
            } else {
              stripModelSuffix(config.modelUrl.substringAfterLast("/"))
            }

    val badgeFlag = AiSystemConfigProvider.queueBadgeEnabledFor(AiSystemConfigProvider.currentMandantId()).takeIf { it }

    // In external mode (default or specialist), thinking is handled by the external model itself —
    // there is no separate local thinking server to announce.
    val isResolvedExternal =
        specialistName != null &&
            config.externalSpecialists.keys.any { it.equals(specialistName, ignoreCase = true) }
    val effectivelyExternal = config.isExternalMode || isResolvedExternal

    val healthResponse =
        if (!effectivelyExternal && thinkingServerReady && config.thinkingModelUrl != null) {
          val raw = config.thinkingModelUrl!!.substringAfterLast("/").removeSuffix(".gguf")
          val name = raw.replace(Regex("-[QFqf][0-9_]+[A-Za-z_]*$"), "")
          HealthCheckResponse(
              status = "ready", model = displayModel, thinkingModel = name, queueBadge = badgeFlag)
        } else if (!effectivelyExternal && config.hasThinkingModel && !thinkingServerReady) {
          HealthCheckResponse(
              status = "ready",
              model = displayModel,
              pendingThinkingModel = true,
              queueBadge = badgeFlag)
        } else {
          HealthCheckResponse(status = "ready", model = displayModel, queueBadge = badgeFlag)
        }

    return gsonResponse(healthResponse)
  }

  /**
   * Handles a client-driven mail-forward request. The client sends the AI response text and
   * recipient address after inference completes (so the checkbox can be toggled at any time).
   *
   * @param params The servlet request containing mail headers.
   * @param mailForwardRaw The raw (base64-encoded) value of the `X-Mail-Forward` header.
   * @return A JSON response with `success` and optional `error`.
   */
  @Suppress("UNUSED_PARAMETER")
  private fun handleMailForward(
      params: IPluginServletActionParams,
      _mailForwardRaw: String
  ): IPluginServletActionRetVal {
    val headers = params.headerMap

    fun decodeHeader(name: String): String? =
        headers.entries
            .find { it.key.equals(name, ignoreCase = true) }
            ?.value
            ?.trim()
            ?.takeIf { it.isNotEmpty() }
            ?.let {
              try {
                String(java.util.Base64.getDecoder().decode(it), Charsets.UTF_8).trim()
              } catch (_: Exception) {
                it
              }
            }

    val to =
        decodeHeader("X-Mail-Forward")?.takeIf { it.contains("@") }
            ?: return gsonResponse(mapOf("success" to false, "error" to "Invalid recipient"))
    val subject = decodeHeader("X-Mail-Subject") ?: "AI Response"
    val body =
        decodeHeader("X-Mail-Body")
            ?: return gsonResponse(mapOf("success" to false, "error" to "Empty body"))

    if (!MailBridge.isAvailable) {
      return gsonResponse(mapOf("success" to false, "error" to "Mail not available"))
    }

    val clientIP = run {
      val xff = headers.entries.find { it.key.equals("X-Forwarded-For", ignoreCase = true) }?.value
      if (!xff.isNullOrBlank()) xff.split(",").first().trim()
      else {
        val xri = headers.entries.find { it.key.equals("X-Real-IP", ignoreCase = true) }?.value
        if (!xri.isNullOrBlank()) xri.trim() else params.remoteAddr?.trim() ?: "unknown"
      }
    }

    val sessionId =
        headers.entries.find { it.key.equals("X-Session-Id", ignoreCase = true) }?.value
            ?: "forward"

    val result = MailBridge.sendMail(to, subject, body, "fwd-$sessionId", clientIP)
    log(LogLevel.INFO, "Mail-forward to '$to': success=${result.success}")

    return gsonResponse(mapOf("success" to result.success, "error" to result.error))
  }

  /** All values parsed from request headers for a new question. */
  private data class RequestContext(
      val questions: Map<String, String>,
      val chatHistory: List<Pair<String, String>>,
      val imageData: Map<String, ByteArray>,
      val manualRotation: Int?,
      val slotId: Int,
      val enableThinking: Boolean,
      val thinkingTokenBudget: Int?,
      val searchEnabled: Boolean,
      val filterResults: Boolean?,
      val locationEnabled: Boolean,
      val userLatitude: String?,
      val userLongitude: String?,
      val clientIP: String?,
      val wantsStream: Boolean,
      val forcedLanguageCode: String?,
      val specialistName: String?,
      val queueTicket: String?,
      val autoMailTo: String?
  )

  /**
   * Parses all request headers into a [RequestContext], or `null` if no questions were asked.
   *
   * @param params The servlet request context containing incoming headers and uploads.
   * @return A parsed [RequestContext], or `null` when no question headers are present.
   */
  private fun parseRequestHeaders(params: IPluginServletActionParams): RequestContext? {
    val questions = mutableMapOf<String, String>()
    params.headerMap.forEach { (headerName, headerValue) ->
      if (headerName.startsWith("x-question-", ignoreCase = true)) {
        val key = headerName.lowercase().substringAfter("x-question-", "")
        if (key.isNotBlank() && headerValue != null) {
          questions[key] =
              try {
                String(java.util.Base64.getDecoder().decode(headerValue), Charsets.UTF_8)
              } catch (e: Exception) {
                try {
                  String(headerValue.toByteArray(Charsets.ISO_8859_1), Charsets.UTF_8)
                } catch (e: Exception) {
                  headerValue
                }
              }
        }
      }
    }
    if (questions.isEmpty()) return null
    val chatHistory: List<Pair<String, String>> = run {
      val raw =
          params.headerMap.entries
              .find { it.key.equals("X-Chat-History", ignoreCase = true) }
              ?.value ?: return@run emptyList()
      try {
        val decoded = String(java.util.Base64.getDecoder().decode(raw), Charsets.UTF_8)
        val array = com.google.gson.JsonParser.parseString(decoded).asJsonArray
        array.map {
          val obj = it.asJsonObject
          Pair(obj.get("role").asString, obj.get("content").asString)
        }
      } catch (e: Exception) {
        log(LogLevel.WARNING, "Failed to parse chat history: ${e.message}")
        emptyList()
      }
    }
    if (chatHistory.isNotEmpty()) {
      log(LogLevel.INFO, "Chat history: ${chatHistory.size} turns")
    }
    val headers = params.headerMap
    @Suppress("DEPRECATION")
    val slotId: Int = run {
      val sid =
          headers.entries.find { it.key.equals("X-Session-Id", ignoreCase = true) }?.value
              ?: return@run -1
      Math.floorMod(sid.hashCode(), parallelSlots).also {
        log(LogLevel.INFO, "Session ${sid.take(8)}… → slot $it (of $parallelSlots)")
      }
    }
    val userWantsThinking =
        headers.entries.any {
          it.key.equals("X-Thinking", ignoreCase = true) &&
              it.value.equals("true", ignoreCase = true)
        }
    val enableThinking = userWantsThinking && thinkingServerReady
    log(
        LogLevel.INFO,
        "Thinking mode: ${when {
          enableThinking -> "dedicated (port $thinkingServerPort)"
          userWantsThinking -> "unavailable (thinking server not ready, using fast model)"
          else -> "off"
        }}")
    val searchEnabled =
        headers.entries.any {
          it.key.equals("X-Search", ignoreCase = true) && it.value.equals("true", ignoreCase = true)
        }
    log(LogLevel.INFO, "Search enabled: $searchEnabled")
    // Diagnosability: X-Search=true only EXPRESSES the wish to search — the actual capability comes
    // from the Brave Search API key. Without this line the run looks like "search on" while the
    // model is told it has no internet access and answers live-data questions with "no access".
    if (searchEnabled && !BraveSearch.isAvailable) {
      log(
          LogLevel.WARNING,
          "Search requested (X-Search=true) but BraveSearch is NOT configured " +
              "(plugin property AI_BraveSearch_ApiKey is empty) — the model is told it has no " +
              "internet access and will refuse live data (weather, prices, news).")
    }
    val locationEnabled =
        headers.entries.any {
          it.key.equals("X-Location", ignoreCase = true) &&
              it.value.equals("true", ignoreCase = true)
        }
    val userLatitude =
        headers.entries.firstOrNull { it.key.equals("X-Latitude", ignoreCase = true) }?.value
    val userLongitude =
        headers.entries.firstOrNull { it.key.equals("X-Longitude", ignoreCase = true) }?.value
    log(
        LogLevel.INFO,
        "Location enabled: $locationEnabled" +
            if (userLatitude != null && userLongitude != null)
                " (lat=$userLatitude, lon=$userLongitude)"
            else "")
    val clientIP =
        if (locationEnabled) {
          val xff =
              headers.entries.find { it.key.equals("X-Forwarded-For", ignoreCase = true) }?.value
          if (!xff.isNullOrBlank()) xff.split(",").first().trim()
          else {
            val xri = headers.entries.find { it.key.equals("X-Real-IP", ignoreCase = true) }?.value
            if (!xri.isNullOrBlank()) xri.trim() else params.remoteAddr?.trim() ?: "unknown"
          }
        } else null
    return RequestContext(
        questions = questions,
        chatHistory = chatHistory,
        imageData = imageService!!.collectImageData(params),
        manualRotation =
            headers.entries
                .find { it.key.equals("X-Rotate", ignoreCase = true) }
                ?.value
                ?.trim()
                ?.toIntOrNull(),
        slotId = slotId,
        enableThinking = enableThinking,
        thinkingTokenBudget =
            headers.entries
                .find { it.key.equals("X-Max-Thinking-Tokens", ignoreCase = true) }
                ?.value
                ?.trim()
                ?.toIntOrNull(),
        searchEnabled = searchEnabled,
        filterResults =
            headers.entries
                .find { it.key.equals("X-Filter-Results", ignoreCase = true) }
                ?.value
                ?.trim()
                ?.lowercase()
                ?.let { it == "true" || it == "1" || it == "yes" },
        locationEnabled = locationEnabled,
        userLatitude = userLatitude,
        userLongitude = userLongitude,
        clientIP = clientIP,
        wantsStream =
            headers.entries.any {
              it.key.equals("X-Stream", ignoreCase = true) &&
                  it.value.equals("true", ignoreCase = true)
            },
        forcedLanguageCode =
            headers.entries
                .find { it.key.equals("X-Forced-Language", ignoreCase = true) }
                ?.value
                ?.trim()
                ?.takeIf { it.length == 2 } ?: config.forcedLanguage,
        specialistName =
            headers.entries
                .find { it.key.equals("X-Specialist", ignoreCase = true) }
                ?.value
                ?.trim()
                ?.takeIf { it.isNotEmpty() },
        queueTicket =
            headers.entries
                .find { it.key.equals("X-Queue-Ticket", ignoreCase = true) }
                ?.value
                ?.trim()
                ?.takeIf { it.isNotEmpty() },
        autoMailTo =
            headers.entries
                .find { it.key.equals("X-Auto-Mail", ignoreCase = true) }
                ?.value
                ?.trim()
                ?.takeIf { it.isNotEmpty() }
                ?.let {
                  try {
                    String(java.util.Base64.getDecoder().decode(it), Charsets.UTF_8).trim()
                  } catch (_: Exception) {
                    it
                  }
                }
                ?.takeIf { it.contains("@") })
  }

  /**
   * Resolves the user's location from coordinates or IP, or `null` if location is disabled.
   *
   * @param ctx Parsed request context containing location-related flags and values.
   * @return A resolved location string, fallback location, or `null` when unavailable.
   */
  private fun resolveLocation(ctx: RequestContext): String? {
    if (!ctx.locationEnabled) return null
    if (ctx.userLatitude != null && ctx.userLongitude != null)
        return geoService!!.reverseGeocode(ctx.userLatitude, ctx.userLongitude)
    return ctx.clientIP?.let { geoService!!.geolocateByIP(it) } ?: config.fallbackLocation
  }

  /**
   * Detects the language of the question using the configured inference backend.
   *
   * @param question The user question to classify.
   * @return Detected language metadata, or `null` if detection fails.
   */
  private fun detectLanguage(question: String): DetectedLanguage? =
      langService!!.detectLanguageViaModel(question) { body ->
        if (config.isExternalMode)
            externalClient!!.post(
                "/v1/chat/completions", externalClient!!.injectModelField(body), timeoutMs = 15_000)
        else httpPost("/v1/chat/completions", body, timeoutMs = 15_000, port = serverPort)
      }

  /**
   * Resolves the response language — forced code takes precedence over model/regex detection.
   *
   * @param question The user question text.
   * @param forcedCode Two-letter ISO 639-1 code from toLoad or plugin property, or `null`.
   * @return Detected language metadata, or `null` for English / unrecognised codes.
   */
  private fun resolveLanguage(question: String, forcedCode: String?): DetectedLanguage? {
    if (forcedCode != null) {
      val forced = langService!!.lookupByCode(forcedCode)
      if (forced != null) {
        log(LogLevel.INFO, "Language forced to ${forced.languageName} (code=$forcedCode)")
        return forced
      }
      val name = langService!!.languageNameForCode(forcedCode)
      log(
          LogLevel.WARNING,
          "Forced language code '$forcedCode' resolved to '$name' but no localised prompts — falling back to detection")
    }
    return detectLanguage(question)
  }

  /** Result of specialist resolution — either a local port override or an external AI client. */
  private sealed interface SpecialistRoute {
    /** Route to a local llama-server specialist on the given [port]. */
    data class Local(val port: Int) : SpecialistRoute

    /** Route to an external OpenAI-compatible API via the given [client]. */
    data class External(val client: ExternalAiClient) : SpecialistRoute
  }

  /**
   * Resolves the specialist route for the given name: a local server port, an external client, or
   * `null` to use the default model.
   *
   * @param specialistName The case-insensitive specialist name from the `X-Specialist` header.
   * @return The specialist route, or `null` to use the default server.
   */
  private fun resolveSpecialist(specialistName: String?): SpecialistRoute? {
    if (specialistName == null) return null
    val key = specialistName.lowercase()

    // Check external specialists first (instant — no startup needed)
    val extClient = externalSpecialistClients[key]
    if (extClient != null) {
      log(LogLevel.INFO, "Routing to external specialist '$specialistName'")
      return SpecialistRoute.External(extClient)
    }

    // Check local specialist servers
    val manager = specialistServers[key]
    if (manager == null) {
      val isLocalConfigured =
          config.specialists.keys.any { it.equals(specialistName, ignoreCase = true) }
      val isExtConfigured =
          config.externalSpecialists.keys.any { it.equals(specialistName, ignoreCase = true) }
      if (isLocalConfigured && !specialistsReady) {
        log(
            LogLevel.WARNING,
            "Specialist '$specialistName' is still starting — using default model")
      } else if (isLocalConfigured) {
        log(LogLevel.WARNING, "Specialist '$specialistName' failed to start — using default model")
      } else if (isExtConfigured) {
        log(
            LogLevel.WARNING,
            "External specialist '$specialistName' client not found — using default model")
      } else {
        log(
            LogLevel.WARNING,
            "Unknown specialist '$specialistName' — no matching plugin property found")
      }
      return null
    }
    if (!manager.isReady) {
      log(LogLevel.WARNING, "Specialist '$specialistName' server not ready — using default model")
      return null
    }
    log(LogLevel.INFO, "Routing to local specialist '$specialistName' on port ${manager.port}")
    return SpecialistRoute.Local(manager.port)
  }

  /**
   * Validates server state, parses request headers, and dispatches to [executeStreaming] or
   * [executeSynchronous].
   *
   * @param params Servlet execution context with headers and uploaded payloads.
   * @return A servlet response containing either an error payload or inference result.
   */
  private fun handleNewQuestion(params: IPluginServletActionParams): IPluginServletActionRetVal {
    log(
        LogLevel.INFO,
        "Processing VQA request" +
            if (config.isExternalMode) " (external: ${config.externalUrl})"
            else " (LLAMA-Server on port $serverPort)")
    resourceMonitor?.let { monitor ->
      val reason = monitor.exceedReason()
      if (reason != null) {
        val waitSec = monitor.estimateWaitSeconds()
        log(LogLevel.WARNING, "Resource gate BLOCKED: $reason — estimated wait ${waitSec}s")
        return gsonResponse(
            ErrorResponse(
                "Server resources exceeded ($reason). Please retry in ~${waitSec} seconds.",
                retryAfter = waitSec))
      }
    }
    if (loadError != null) {
      return gsonResponse(ErrorResponse("Failed to initialize: ${loadError?.message ?: "unknown"}"))
    }
    if (!config.isExternalMode && !externalOnly && (!serverReady || !isServerAlive())) {
      if (serverReady && !isServerAlive()) {
        log(LogLevel.WARNING, "LLAMA-Server process died — attempting restart")
        serverReady = false
        val binary = serverBinary
        val model = modelFile
        if (binary != null && model != null) {
          val restarted = startServer(binary, model, mmprojFile)
          if (restarted) {
            serverReady = true
            isActive = true
          } else {
            return gsonResponse(ErrorResponse("LLAMA-Server crashed and restart failed."))
          }
        }
      }
      if (!serverReady) {
        return gsonResponse(
            ErrorResponse("Model is not ready yet. It may still be downloading or loading."))
      }
    }
    val ctx =
        parseRequestHeaders(params) ?: return gsonResponse(ErrorResponse("No questions asked."))
    return if (ctx.wantsStream) executeStreaming(ctx) else executeSynchronous(ctx)
  }

  /**
   * Starts a background streaming session and returns the session UUID immediately.
   *
   * @param ctx Parsed request context for the incoming question and options.
   * @return A response containing the newly created stream session ID.
   */
  private fun executeStreaming(ctx: RequestContext): IPluginServletActionRetVal {
    cleanupStaleSessions()
    val sessionId = UUID.randomUUID().toString()
    val session = StreamingSession(enableThinking = ctx.enableThinking)
    session.autoMailTo = ctx.autoMailTo
    streamingSessions[sessionId] = session
    if (ctx.slotId >= 0) activeStreamingSlots.merge(ctx.slotId, 1, Int::plus)
    MDC.put("X-CodBi-Request-Id", sessionId)
    val mdcContext = MDC.getCopyOfContextMap()
    executor!!.submit {
      if (mdcContext != null) MDC.setContextMap(mdcContext) else MDC.clear()
      val specialistRoute = resolveSpecialist(ctx.specialistName)
      val isLocal = !config.isExternalMode && specialistRoute !is SpecialistRoute.External
      var inferenceTicket: String? = null
      val inferenceModelType = if (ctx.enableThinking) "llama-thinking" else "llama-fast"
      var inferenceStartMs = 0L
      if (isLocal) {
        inferenceTicket = java.util.UUID.randomUUID().toString()
        AI.queueTickets[inferenceTicket] = Long.MAX_VALUE
        AI.ticketModelTypes[inferenceTicket] = inferenceModelType
        session.queueTicket = inferenceTicket
        session.queuePosition = (AI.queueTickets.size - 1).coerceAtLeast(0)
        AI.inferenceSemaphore.acquire()
        inferenceStartMs = System.currentTimeMillis()
      }
      try {
        val question = ctx.questions.values.first()
        val detectedLang = resolveLanguage(question, ctx.forcedLanguageCode)
        if (detectedLang != null) {
          session.labels =
              SessionLabels(
                  reasoningLabel = detectedLang.uiReasoningLabel,
                  showReasoningLabel = detectedLang.uiShowReasoningLabel,
                  showSourcesLabel = detectedLang.uiShowSourcesLabel,
                  searchingLabel = detectedLang.uiSearchingLabel,
                  searchingLabelNoQuery = detectedLang.uiSearchingLabelNoQuery,
                  readingLabel = detectedLang.uiReadingLabel,
                  readingLabelNoUrl = detectedLang.uiReadingLabelNoUrl,
                  sendingMailLabel = detectedLang.uiSendingMailLabel,
                  sendingMailLabelNoRecipient = detectedLang.uiSendingMailLabelNoRecipient,
                  thinkingLabel = detectedLang.uiThinkingLabel,
                  copyResponseLabel = detectedLang.uiCopyResponseLabel,
                  copyReasoningLabel = detectedLang.uiCopyReasoningLabel)
        }
        val userLocation = resolveLocation(ctx)
        val specialistPort = (specialistRoute as? SpecialistRoute.Local)?.port
        val specialistClient = (specialistRoute as? SpecialistRoute.External)?.client
        try {
          val imageParts =
              if (ctx.imageData.isNotEmpty()) {
                imageService!!.prepareImageParts(ctx.imageData, ctx.manualRotation)
              } else emptyList()
          val messages =
              messageBuilder!!.buildMessages(
                  question,
                  imageParts,
                  ctx.chatHistory,
                  ctx.searchEnabled,
                  ctx.enableThinking,
                  detectedLang,
                  ctx.locationEnabled,
                  userLocation)
          if (ctx.enableThinking || ctx.locationEnabled) {
            log(LogLevel.INFO, "Messages JSON (first 500): ${messages.take(500)}")
          }
          chatCompletionService!!.streamChatCompletion(
              messages,
              session,
              ctx.enableThinking,
              ctx.slotId,
              specialistPort,
              specialistClient,
              onUsage = ::accumulateAssistUsage)
          val fullText = session.currentText()
          val thinkText = session.currentThinking()
          log(
              LogLevel.INFO,
              "Stream done. Text: ${fullText.take(80)}…, Thinking: ${thinkText.take(120)}… (${thinkText.length} chars)")
          if (ctx.searchEnabled &&
              BraveSearch.isAvailable &&
              BraveSearch.CALL_SEARCH_PATTERN.containsMatchIn(fullText)) {
            val rawQuery = BraveSearch.CALL_SEARCH_PATTERN.find(fullText)?.groupValues?.get(1) ?: ""
            session.searchQuery =
                BraveSearch.sanitizeQuery(rawQuery, detectedLang?.languageName, ctx.filterResults)
            session.searching = true
            session.clearText()
            webSearchHandler!!.handleSearchToolCallStreaming(
                fullText,
                question,
                imageParts,
                ctx.chatHistory,
                session,
                ctx.enableThinking,
                ctx.slotId,
                detectedLang,
                userLocation,
                ctx.filterResults,
                specialistPort,
                specialistClient)
            session.searching = false
            session.searchQuery = null
          }
          // region CALL:fetch handling (streaming, main path)
          val postSearchText = session.currentText()
          if (ctx.searchEnabled &&
              BraveSearch.isAvailable &&
              UrlFetcher.CALL_FETCH_PATTERN.containsMatchIn(postSearchText)) {
            val fetchUrl =
                UrlFetcher.CALL_FETCH_PATTERN.find(postSearchText)?.groupValues?.get(1) ?: ""
            session.fetchUrl = fetchUrl
            session.fetching = true
            session.clearText()
            webSearchHandler!!.handleFetchToolCallStreaming(
                postSearchText,
                question,
                imageParts,
                ctx.chatHistory,
                session,
                ctx.enableThinking,
                ctx.slotId,
                detectedLang,
                specialistPort,
                specialistClient)
            session.fetching = false
            session.fetchUrl = null
          }
          // endregion CALL:fetch handling (streaming, main path)
          // region CALL:mail handling (streaming, main path)
          val postFetchText = session.currentText()
          val mailMatch =
              MailBridge.CALL_MAIL_PATTERN.containsMatchIn(postFetchText) ||
                  MailBridge.CALL_MAIL_PATTERN_TRUNCATED.containsMatchIn(postFetchText)
          log(
              LogLevel.INFO,
              "CALL:mail check — isAvailable=${MailBridge.isAvailable} " +
                  "(enabled=${MailBridge.enabled}, emf=${CodbiEntities.entityManagerFactory != null}), " +
                  "patternMatch=$mailMatch, " +
                  "textLen=${postFetchText.length}")
          if (MailBridge.isAvailable && mailMatch) {
            val match =
                MailBridge.CALL_MAIL_PATTERN.find(postFetchText)
                    ?: MailBridge.CALL_MAIL_PATTERN_TRUNCATED.find(postFetchText)
            val mailTo = MailBridge.cleanEmail(match?.groupValues?.get(1) ?: "")
            session.mailRecipient = mailTo
            session.sendingMail = true
            session.clearText()
            webSearchHandler!!.handleMailToolCallStreaming(
                postFetchText,
                question,
                imageParts,
                ctx.chatHistory,
                session,
                ctx.enableThinking,
                ctx.slotId,
                sessionId,
                detectedLang,
                ctx.clientIP ?: "unknown")
            session.sendingMail = false
            session.mailRecipient = null
          }
          // endregion CALL:mail handling (streaming, main path)
        } catch (e: Exception) {
          session.error = e.message ?: "Unknown error"
          log(LogLevel.ERROR, "Streaming error: ${e.message}", "", e)
        } finally {
          if (isLocal) {
            val durationMs = System.currentTimeMillis() - inferenceStartMs
            if (durationMs > 0) AI.recordInferenceDuration(inferenceModelType, durationMs)
            AI.inferenceSemaphore.release()
            inferenceTicket?.let {
              AI.queueTickets.remove(it)
              AI.ticketModelTypes.remove(it)
            }
            session.queuePosition = 0
          }
          if (ctx.enableThinking &&
              session.currentText().isBlank() &&
              session.currentThinking().isNotBlank()) {
            log(
                LogLevel.INFO,
                "Thinking model failed to produce answer — falling back to fast model")
            val fallbackWarningEnglish =
                "The thinking model used all available tokens for reasoning without producing a final answer. The fast model was used to generate this response instead."
            val translatedWarning =
                try {
                  val lang = detectedLang?.languageName ?: "English"
                  if (lang == "English") {
                    "⚠ $fallbackWarningEnglish"
                  } else {
                    val prompt =
                        """[{"role":"user","content":"Translate the following message to $lang. Output ONLY the translated sentence, nothing else: '$fallbackWarningEnglish'"}]"""
                    "⚠ " +
                        chatCompletionService!!
                            .chatCompletion(prompt, enableThinking = false, idSlot = ctx.slotId)
                            .trim()
                            .removeSurrounding("\"")
                            .removeSurrounding("'")
                  }
                } catch (e: Exception) {
                  log(LogLevel.WARNING, "Fallback warning translation failed: ${e.message}")
                  "⚠ $fallbackWarningEnglish"
                }
            session.addThinking("\n$translatedWarning\n")
            session.modelType = "fast"
            session.clearText()
            val reasoning =
                session
                    .currentThinking()
                    .replace("[Reasoning truncated — repetition detected]", "")
                    .replace("[Reasoning truncated — repetitive pattern detected]", "")
                    .trim()
            val fallbackMessages =
                messageBuilder!!.buildMessages(
                    question,
                    emptyList(),
                    ctx.chatHistory,
                    ctx.searchEnabled,
                    enableThinking = false,
                    detectedLang = detectedLang,
                    locationEnabled = ctx.locationEnabled,
                    userLocation = userLocation)
            val messagesWithReasoning =
                if (reasoning.length > 50) {
                  val reasoningSnippet =
                      if (reasoning.length > 4000) reasoning.takeLast(4000) else reasoning
                  val injection =
                      ",{\"role\":\"system\",\"content\":\"" +
                          "A previous analysis of this question produced the following reasoning " +
                          "(it was interrupted before a final answer could be generated). " +
                          "Use these insights to formulate your answer:\\n\\n" +
                          jsonEscape(reasoningSnippet) +
                          "\"}]"
                  fallbackMessages.removeSuffix("]") + injection
                } else {
                  fallbackMessages
                }
            chatCompletionService!!.streamChatCompletion(
                messagesWithReasoning,
                session,
                false,
                ctx.slotId,
                specialistPort,
                specialistClient,
                onUsage = ::accumulateAssistUsage)
            val fallbackText = session.currentText()
            if (ctx.searchEnabled &&
                BraveSearch.isAvailable &&
                BraveSearch.CALL_SEARCH_PATTERN.containsMatchIn(fallbackText)) {
              val rawQuery =
                  BraveSearch.CALL_SEARCH_PATTERN.find(fallbackText)?.groupValues?.get(1) ?: ""
              session.searchQuery =
                  BraveSearch.sanitizeQuery(rawQuery, detectedLang?.languageName, ctx.filterResults)
              session.searching = true
              session.clearText()
              webSearchHandler!!.handleSearchToolCallStreaming(
                  fallbackText,
                  question,
                  emptyList(),
                  ctx.chatHistory,
                  session,
                  false,
                  ctx.slotId,
                  detectedLang,
                  userLocation,
                  ctx.filterResults,
                  specialistPort,
                  specialistClient)
              session.searching = false
              session.searchQuery = null
            }
            // region CALL:fetch handling (streaming, thinking fallback)
            val postSearchFallback = session.currentText()
            if (ctx.searchEnabled &&
                BraveSearch.isAvailable &&
                UrlFetcher.CALL_FETCH_PATTERN.containsMatchIn(postSearchFallback)) {
              val fetchUrlFb =
                  UrlFetcher.CALL_FETCH_PATTERN.find(postSearchFallback)?.groupValues?.get(1) ?: ""
              session.fetchUrl = fetchUrlFb
              session.fetching = true
              session.clearText()
              webSearchHandler!!.handleFetchToolCallStreaming(
                  postSearchFallback,
                  question,
                  emptyList(),
                  ctx.chatHistory,
                  session,
                  false,
                  ctx.slotId,
                  detectedLang,
                  specialistPort,
                  specialistClient)
              session.fetching = false
              session.fetchUrl = null
            }
            // endregion CALL:fetch handling (streaming, thinking fallback)
            // region CALL:mail handling (streaming, thinking fallback)
            val postFetchFallback = session.currentText()
            val mailMatchFb =
                MailBridge.CALL_MAIL_PATTERN.containsMatchIn(postFetchFallback) ||
                    MailBridge.CALL_MAIL_PATTERN_TRUNCATED.containsMatchIn(postFetchFallback)
            log(
                LogLevel.INFO,
                "CALL:mail check (fallback) — isAvailable=${MailBridge.isAvailable} " +
                    "(enabled=${MailBridge.enabled}, emf=${CodbiEntities.entityManagerFactory != null}), " +
                    "patternMatch=$mailMatchFb, " +
                    "textLen=${postFetchFallback.length}")
            if (MailBridge.isAvailable && mailMatchFb) {
              val matchFb =
                  MailBridge.CALL_MAIL_PATTERN.find(postFetchFallback)
                      ?: MailBridge.CALL_MAIL_PATTERN_TRUNCATED.find(postFetchFallback)
              val mailToFb = MailBridge.cleanEmail(matchFb?.groupValues?.get(1) ?: "")
              session.mailRecipient = mailToFb
              session.sendingMail = true
              session.clearText()
              webSearchHandler!!.handleMailToolCallStreaming(
                  postFetchFallback,
                  question,
                  emptyList(),
                  ctx.chatHistory,
                  session,
                  false,
                  ctx.slotId,
                  sessionId,
                  detectedLang,
                  ctx.clientIP ?: "unknown")
              session.sendingMail = false
              session.mailRecipient = null
            }
            // endregion CALL:mail handling (streaming, thinking fallback)
          }
          if (session.currentText().isBlank() && session.error == null) {
            log(
                LogLevel.WARNING,
                "Model produced no visible text for question: '${question.take(100)}' — generating fallback")
            try {
              val lang = detectedLang?.languageName ?: "English"
              val fallbackPrompt =
                  """[{"role":"user","content":"Translate the following message to $lang. Output ONLY the translated sentence, nothing else: 'I was unable to generate a response. Please try rephrasing your question.'"}]"""
              val translated =
                  chatCompletionService!!
                      .chatCompletion(fallbackPrompt, enableThinking = false, idSlot = ctx.slotId)
                      .trim()
                      .removeSurrounding("\"")
                      .removeSurrounding("'")
              if (translated.isNotBlank()) {
                session.replaceText(translated)
              }
            } catch (e: Exception) {
              log(LogLevel.WARNING, "Fallback translation failed: ${e.message}")
            }
          }
          val truncationMarkers =
              listOf(
                  "[Reasoning truncated — repetition detected]",
                  "[Reasoning truncated — repetitive pattern detected]")
          val lang = detectedLang?.languageName
          if (lang != null && lang != "English") {
            for (marker in truncationMarkers) {
              if (session.thinkingContains(marker)) {
                try {
                  val prompt =
                      """[{"role":"user","content":"Translate the following message to $lang. Output ONLY the translated sentence in square brackets, nothing else: '$marker'"}]"""
                  val translated =
                      chatCompletionService!!
                          .chatCompletion(prompt, enableThinking = false, idSlot = ctx.slotId)
                          .trim()
                          .removeSurrounding("\"")
                          .removeSurrounding("'")
                  if (translated.isNotBlank()) {
                    session.replaceThinkingMarker(marker, translated)
                  }
                } catch (e: Exception) {
                  log(LogLevel.WARNING, "Truncation marker translation failed: ${e.message}")
                }
              }
            }
          }
          // endregion Auto-mail forward
          session.done = true
        }
      } finally {
        if (ctx.slotId >= 0)
            activeStreamingSlots.merge(ctx.slotId, -1) { a, b ->
              (a + b).let { if (it <= 0) null else it }
            }
        MDC.remove("X-CodBi-Request-Id")
      }
    }
    MDC.remove("X-CodBi-Request-Id")
    log(LogLevel.INFO, "Streaming session started: $sessionId")
    return gsonResponse(StreamIdResponse(sessionId))
  }

  /**
   * Processes questions synchronously and returns all answers.
   *
   * @param ctx Parsed request context for synchronous execution.
   * @return A servlet JSON response containing per-question answers or an error.
   */
  private fun executeSynchronous(ctx: RequestContext): IPluginServletActionRetVal {
    val syncRequestId = UUID.randomUUID().toString()
    MDC.put("X-CodBi-Request-Id", syncRequestId)
    try {
      // If the hashed slot is occupied by an active stream, let llama-server auto-assign a free
      // slot
      val effectiveSlot =
          if (ctx.slotId >= 0 && activeStreamingSlots.containsKey(ctx.slotId)) {
            log(LogLevel.INFO, "Slot ${ctx.slotId} occupied by stream — using auto-assign")
            -1
          } else ctx.slotId
      val syncCtx = if (effectiveSlot != ctx.slotId) ctx.copy(slotId = effectiveSlot) else ctx

      val finalResults = mutableMapOf<String, Map<String, Any>>()
      val specialistRoute = resolveSpecialist(syncCtx.specialistName)
      val specialistPort = (specialistRoute as? SpecialistRoute.Local)?.port
      val specialistClient = (specialistRoute as? SpecialistRoute.External)?.client
      val isLocal = !config.isExternalMode && specialistRoute !is SpecialistRoute.External
      val syncModelType = if (syncCtx.enableThinking) "llama-thinking" else "llama-fast"
      var syncInferenceStartMs = 0L
      if (isLocal) {
        val existingTicket = syncCtx.queueTicket
        if (!AI.inferenceSemaphore.tryAcquire()) {
          AI.cleanupStaleTickets()
          val ticket = existingTicket ?: java.util.UUID.randomUUID().toString()
          AI.queueTickets[ticket] = System.currentTimeMillis()
          AI.ticketModelTypes[ticket] = syncModelType
          val pos = (AI.queueTickets.size - 1).coerceAtLeast(1)
          val waitMs = AI.estimateWaitMs(ticket)
          val response =
              mutableMapOf<String, Any?>(
                  "queued" to true,
                  "position" to pos,
                  "queueBadge" to AiSystemConfigProvider.queueBadgeEnabledFor(AiSystemConfigProvider.currentMandantId()),
                  "queueTicket" to ticket)
          if (waitMs != null) response["estimatedWaitMs"] = waitMs
          return gsonResponse(response)
        }
        existingTicket?.let {
          AI.queueTickets[it] = Long.MAX_VALUE
          AI.ticketModelTypes[it] = syncModelType
        }
        syncInferenceStartMs = System.currentTimeMillis()
      }
      try {
        val imageParts =
            if (syncCtx.imageData.isNotEmpty()) {
              imageService!!.prepareImageParts(syncCtx.imageData, syncCtx.manualRotation)
            } else emptyList()
        for ((questionKey, question) in syncCtx.questions) {
          val detectedLang = resolveLanguage(question, syncCtx.forcedLanguageCode)
          val userLocation = resolveLocation(syncCtx)
          val messages =
              messageBuilder!!.buildMessages(
                  question,
                  imageParts,
                  syncCtx.chatHistory,
                  syncCtx.searchEnabled,
                  syncCtx.enableThinking,
                  detectedLang,
                  syncCtx.locationEnabled,
                  userLocation)
          var answer =
              chatCompletionService!!.chatCompletion(
                  messages,
                  syncCtx.enableThinking,
                  syncCtx.slotId,
                  syncCtx.thinkingTokenBudget,
                  specialistPort,
                  specialistClient)
          if (syncCtx.enableThinking && answer.isBlank()) {
            log(
                LogLevel.INFO,
                "Thinking model produced no visible answer for Q[$questionKey] — falling back to fast model")
            val fallbackMessages =
                messageBuilder!!.buildMessages(
                    question,
                    imageParts,
                    syncCtx.chatHistory,
                    syncCtx.searchEnabled,
                    enableThinking = false,
                    detectedLang,
                    syncCtx.locationEnabled,
                    userLocation)
            answer =
                chatCompletionService!!.chatCompletion(
                    fallbackMessages,
                    enableThinking = false,
                    idSlot = syncCtx.slotId,
                    overridePort = specialistPort,
                    overrideExternalClient = specialistClient)
          }
          if (syncCtx.searchEnabled) {
            answer =
                webSearchHandler!!.handleSearchToolCall(
                    answer,
                    question,
                    imageParts,
                    syncCtx.chatHistory,
                    syncCtx.enableThinking,
                    syncCtx.slotId,
                    detectedLang,
                    userLocation,
                    syncCtx.filterResults,
                    specialistPort,
                    specialistClient)
          }
          // region CALL:fetch handling (sync path)
          if (syncCtx.searchEnabled) {
            answer =
                webSearchHandler!!.handleFetchToolCall(
                    answer,
                    question,
                    imageParts,
                    syncCtx.chatHistory,
                    syncCtx.enableThinking,
                    syncCtx.slotId,
                    detectedLang,
                    specialistPort,
                    specialistClient)
          }
          // endregion CALL:fetch handling (sync path)
          // region CALL:mail handling (sync path)
          if (MailBridge.isAvailable) {
            answer =
                webSearchHandler!!.handleMailToolCall(
                    answer,
                    question,
                    imageParts,
                    syncCtx.chatHistory,
                    syncCtx.enableThinking,
                    syncCtx.slotId,
                    "sync-$questionKey",
                    detectedLang,
                    syncCtx.clientIP ?: "unknown")
          }
          // endregion CALL:mail handling (sync path)
          val sources =
              webSearchHandler!!.lastSearchResults.map {
                mapOf("title" to it.title, "url" to it.url, "description" to it.description)
              }
          finalResults[questionKey] =
              if (sources.isNotEmpty()) {
                mapOf("answer" to answer, "sources" to sources)
              } else {
                mapOf("answer" to answer)
              }
          log(LogLevel.INFO, "Q[$questionKey]: ${question.take(80)}… → $answer")
        }
      } catch (e: Exception) {
        log(LogLevel.ERROR, "Inference error: ${e.message}", "", e)
        return gsonResponse(ErrorResponse(e.message ?: "Inference failed"))
      } finally {
        if (isLocal) {
          val durationMs = System.currentTimeMillis() - syncInferenceStartMs
          if (durationMs > 0) AI.recordInferenceDuration(syncModelType, durationMs)
          AI.inferenceSemaphore.release()
          syncCtx.queueTicket?.let {
            AI.queueTickets.remove(it)
            AI.ticketModelTypes.remove(it)
          }
        }
      }
      return gsonResponse(finalResults)
    } finally {
      MDC.remove("X-CodBi-Request-Id")
    }
  }

  // endregion Servlet-Execution
  // region Logging
  /**
   * Logs a message with the `LlamaSrv` identifier prefix.
   *
   * @param importance The severity level.
   * @param toLog The main log message.
   * @param adjenct Additional context appended to the message.
   * @param exception Optional throwable to attach.
   */
  override fun log(importance: LogLevel, toLog: String, adjenct: String, exception: Throwable?) {
    super.idLogMessages = "LlamaSrv"
    super.log(importance, toLog, adjenct, exception)
  }

  // endregion Logging
}
