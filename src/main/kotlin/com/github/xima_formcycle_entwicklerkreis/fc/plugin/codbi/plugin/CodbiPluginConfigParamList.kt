package com.github.xima_formcycle_entwicklerkreis.fc.plugin.codbi.plugin

import de.xima.fc.interfaces.plugin.lifecycle.helper.IPluginResourceHelper
import de.xima.fc.plugin.config.IBundleConfigParam
import de.xima.fc.plugin.config.IBundleProperties
import de.xima.fc.plugin.models.config.BundleConfigGroupItem
import de.xima.fc.plugin.models.config.BundleConfigParam
import java.util.LinkedHashMap
import java.util.Locale

/**
 * Declares the **deployment plugin properties** of CodBi to FORMCYCLE as grouped, typed input
 * fields on the plugin configuration page (**Plugins → CodBi**), instead of the bare key/value
 * editor.
 *
 * FORMCYCLE discovers this class via `Reflections.getSubTypesOf(IBundleProperties.class)` (public,
 * concrete, no-arg constructor) and reads [getConfigProperties] with the two-arg overload. It then
 * renders:
 * - a [BundleConfigGroupItem] as a collapsible section panel, and
 * - a [BundleConfigParam] as a labelled input whose key is fixed (`nameEditable = false`, so the raw
 *   key/value grid and these panels stay in sync because both edit the very same property name),
 *   with an optional default value and an optional masked ("cryptic") value for secrets.
 *
 * The raw key/value editor remains available: properties not listed here (or listed but left empty)
 * are still editable there, and the platform stores panel values under the same keys, so a change in
 * either view is reflected in the other.
 *
 * Properties that are already managed by the CodBi backend pages (LDAP, OpenPLZ, BayVIS, Feiertage,
 * Guardian, API-doc sync users, specialists, global variables, documentation links, DISABLE_LOADER)
 * are intentionally NOT declared here — those pages are the single source of truth for them.
 *
 * @since 1.4.0
 */
class CodbiPluginConfigParamList : IBundleProperties {

  override fun getConfigProperties(): Map<String, IBundleConfigParam> = buildConfigProperties()

  override fun getConfigProperties(
      resourceHelper: IPluginResourceHelper,
      locale: Locale
  ): Map<String, IBundleConfigParam> = buildConfigProperties()

  private fun buildConfigProperties(): Map<String, IBundleConfigParam> {
    val map = LinkedHashMap<String, IBundleConfigParam>()

    fun section(name: String) {
      map[name] = BundleConfigGroupItem(name)
    }

    fun field(
        key: String,
        description: String,
        defaultValue: String? = null,
        cryptic: Boolean = false
    ) {
      map[key] = BundleConfigParam(key, description, false, cryptic, defaultValue)
    }

    // region AI - module activation & assistant behaviour
    section("AI - Module activation")
    field(
        "Active_AI",
        "Comma-separated list of active AI modules: external, llama_std, llama_engine, whisper, tesseract.")
    field("AI_Remove", "Comma-separated list of modules to remove/disable on startup.")
    field(
        "AI_Assistant_PromptCaching",
        "Prompt caching mode for the AI assistant: false, true or auto.")
    field("AI_Assistant_ReasoningEffort", "Default reasoning effort: low, medium or high.")
    field("AI_Assistant_AuxModel", "Fallback auxiliary model id used for the assistant sub-tasks.")
    field(
        "AI_CachedImageExpiration",
        "Expiration of cached document images (e.g. in seconds).")
    field("AI_QueueBadge", "Show the queue-position badge: true or false.")
    field(
        "AI_Log_SensitiveElements",
        "Comma-separated list of element ids whose content may be logged.")
    field(
        "AI_FormAssistant_MaxFormReruns",
        "Maximum number of additional detail-reruns of the form assistant.")
    field(
        "AI_Workflow_ExistingStructureCap",
        "Cap applied to the existing workflow structure context.")
    field(
        "AI_Workflow_ExistingStructurePreview",
        "Number of existing-structure items shown as a preview.")
    field("AI_Workflow_DefaultFromEmail", "Default From address for workflow e-mails.")
    // endregion

    // region AI - LLAMA engine
    section("AI - LLAMA engine")
    field("AI_LLAMA_ENGINE_Port", "TCP port of the local llama.cpp engine (1024-65535).")
    field("AI_LLAMA_ENGINE_Threads", "Number of CPU threads for the llama.cpp engine.")
    field("AI_LLAMA_ENGINE_CtxSize", "Context size of the llama.cpp engine.")
    field("AI_LLAMA_ENGINE_GpuLayers", "Number of layers offloaded to the GPU (-1 = all).")
    field("AI_LLAMA_ENGINE_Parallel", "Parallel slots of the llama.cpp engine.")
    field("AI_LLAMA_ENGINE_MaxConcurrent", "Maximum concurrent local inferences.")
    field("AI_LLAMA_ENGINE_ServerArgs", "Additional command-line arguments for the engine server.")
    field("AI_LLAMA_ENGINE_Release", "llama.cpp release tag to use (e.g. b1234).")
    // endregion

    // region AI - Tesseract
    section("AI - Tesseract")
    field("AI_Tesseract_Languages", "Comma-separated OCR languages (e.g. deu,eng).")
    field("AI_Tesseract_PoolSize", "Size of the Tesseract engine pool.")
    field("AI_Tesseract_MaxRAMPercent", "Maximum RAM share of the OCR process (1-110).")
    field("AI_Tesseract_MaxCPUPercent", "Maximum CPU share of the OCR process (1-110).")
    field("codbi-audio-size-limit-mb", "Maximum uploaded audio size in MB for Whisper.")
    // endregion

    // region AI - Matomo (form assistant)
    section("AI - Matomo (form assistant)")
    field("AI_FormAssistant_Matomo_URL", "Matomo endpoint of the form-assistant analytics.")
    field("AI_FormAssistant_Matomo_SiteID", "Matomo site id of the form-assistant analytics.")
    field(
        "AI_FormAssistant_Matomo_APIKey",
        "Matomo API key of the form-assistant analytics (masked).",
        cryptic = true)
    field("AI_FormAssistant_Matomo_FieldThresholds_Usage", "Usage badge threshold CSV.")
    field("AI_FormAssistant_Matomo_FieldThresholds_Dwell", "Dwell badge threshold CSV.")
    field("AI_FormAssistant_Matomo_FieldThresholds_Corrections", "Corrections badge threshold CSV.")
    // endregion

    // region AI - Brave Search
    section("AI - Brave Search")
    field("AI_BraveSearch_ApiKey", "Brave Search API key (masked).", cryptic = true)
    field("AI_BraveSearch_MaxResults", "Maximum number of search results returned.")
    field("AI_BraveSearch_FilterResults", "Enable result filtering: true or false.")
    // endregion

    // region AI - Mail bridge
    section("AI - Mail bridge")
    field("AI_Mail_Enabled", "Enable the mail bridge: true or false (default enabled).")
    field("AI_Mail_AllowedRecipients", "Regex the recipient must match (blank = all).")
    field("AI_Mail_MaxPerHour", "Maximum mails per hour.")
    field("AI_Mail_MaxPerSession", "Maximum mails per session.")
    field("AI_Mail_Disclaimer", "Disclaimer appended to mail-bridge messages.")
    // endregion

    // region AI - Proxy
    section("AI - Proxy")
    field("AI_Proxy_AllowedIPs", "Comma-separated client IPs allowed to reach the AI proxy.")
    field("AI_Proxy_Users", "Proxy credentials (masked).", cryptic = true)
    // endregion

    // region Tracking - Matomo (deployment)
    section("Tracking - Matomo (deployment)")
    field("Matomo_SiteID", "Deployment-wide Matomo site id.")
    field("Matomo_URL", "Deployment-wide Matomo endpoint.")
    // endregion

    // region Editor - TinyMCE
    section("Editor - TinyMCE")
    field("TinyMCE_AutoUpdate", "Automatically update TinyMCE: true or false.")
    field("TinyMCE_Update_VersionURL", "URL that resolves the latest TinyMCE version.")
    field(
        "TinyMCE_Update_DownloadBaseURL",
        "Download URL template containing the {version} placeholder.")
    field("TinyMCE_Update_ExternalDir", "Directory where the external TinyMCE copy is stored.")
    // endregion

    // region Sync - Mirror
    section("Sync - Mirror")
    field(
        "wgtMirror_WatcherIntervalSeconds",
        "Interval in seconds at which the Mirror auto-sync watcher runs.")
    // endregion

    return map
  }
}
