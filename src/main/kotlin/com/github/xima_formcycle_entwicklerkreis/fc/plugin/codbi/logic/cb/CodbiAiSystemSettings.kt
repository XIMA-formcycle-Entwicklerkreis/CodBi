package com.github.xima_formcycle_entwicklerkreis.fc.plugin.codbi.logic.cb

import java.util.Date
import javax.persistence.Column
import javax.persistence.Entity
import javax.persistence.Id
import javax.persistence.Table

/**
 * Per-mandant CodBi **AI / System** configuration.
 *
 * One row per mandant/client, keyed by the formcycle mandant id. This row carries the per-mandant
 * override of the **`external`** keyword of the deployment-wide `Active_AI` plugin property.
 *
 * The deployment plugin property `Active_AI` is read from the plugin configuration at init and
 * survives only as a **read-only fallback** (the same inheritance pattern the Guardian pages use for
 * `Guardian_Sitekey` / `Guardian_Secret` / `Guardian_Scope`). The AI System page therefore never
 * rewrites the installed plugin property — it upserts this per-mandant override row, and the runtime
 * resolution is `mandant row > system-wide row > deployment `Active_AI``.
 *
 * `external` in `Active_AI` means **external-only** mode (see the activation check in
 * `Standard.kt`/`LLAMA.kt`): no local llama.cpp engine is started and only external/cloud models are
 * usable. When the local AI stack is configured in the plugin options (e.g. `AI_LLAMA_STD_ModelUrl`)
 * this external-only mode is unnecessary — the config page then disables the switch and explains why.
 *
 * @since 1.2.0
 */
@Entity
@Table(name = "codbi_ai_system_settings")
class CodbiAiSystemSettings(
    /** The formcycle mandant/client id this row belongs to. */
    @Id @Column(name = "mandant_id", nullable = false) var mandantId: Long = 0L,
    /** When the configuration was last changed. */
    @Column(name = "updated_at") var updatedAt: Date = Date(),
    /**
     * Whether **external AI** is used for this mandant. Maps onto the `external` keyword of the
     * `Active_AI` plugin property. Default **ON**: when a fresh row is created (no explicit per-mandant
     * choice yet) external AI is treated as available unless the local AI stack is configured.
     */
    @Column(name = "external_enabled") var externalEnabled: Boolean = true,
    /**
     * Whether the AI mail bridge is enabled. `null` = inherit from the system-wide row / plugin
     * property (`AI_Mail_Enabled`, default `true`).
     */
    @Column(name = "mail_enabled") var mailEnabled: Boolean? = null,
    /** Recipient whitelist regex; `null` = inherit (`AI_Mail_AllowedRecipients`). */
    @Column(name = "mail_allowed_recipients") var mailAllowedRecipients: String? = null,
    /** Global mails-per-hour cap; `null` = inherit (`AI_Mail_MaxPerHour`, default `10`). */
    @Column(name = "mail_max_per_hour") var mailMaxPerHour: Int? = null,
    /** Per-session mails cap; `null` = inherit (`AI_Mail_MaxPerSession`, default `3`). */
    @Column(name = "mail_max_per_session") var mailMaxPerSession: Int? = null,
    /** Disclaimer appended to every AI-sent email; `null` = inherit (`AI_Mail_Disclaimer`). */
    @Column(name = "mail_disclaimer") var mailDisclaimer: String? = null,
    /**
     * Whether Brave Search / web access is enabled system-wide. `null` = auto-derive from whether an
     * API key is configured (overrides act like an explicit on/off toggle per scope).
     */
    @Column(name = "brave_search_enabled") var braveSearchEnabled: Boolean? = null,
    /** Optional Brave Search API key override. A secret — never echoed back to any config page. */
    @Column(name = "brave_search_api_key") var braveSearchApiKey: String? = null,
    /** Max Brave Search results per query (1..20); `null` = inherit (`AI_BraveSearch_MaxResults`). */
    @Column(name = "brave_search_max_results") var braveSearchMaxResults: Int? = null,
    /** Whether to filter sensitive data out of search queries; `null` = inherit (`AI_BraveSearch_FilterResults`). */
    @Column(name = "brave_search_filter_results") var braveSearchFilterResults: Boolean? = null,
) {

    /**
     * Copies the effective values to a new mandant id without sharing the JPA identity. Used to display
     * inherited values on the mandant page; saving then persists an explicit mandant override.
     */
    fun copyForMandant(newMandantId: Long): CodbiAiSystemSettings =
        CodbiAiSystemSettings(
            mandantId = newMandantId,
            updatedAt = Date(),
            externalEnabled = externalEnabled,
            mailEnabled = mailEnabled,
            mailAllowedRecipients = mailAllowedRecipients,
            mailMaxPerHour = mailMaxPerHour,
            mailMaxPerSession = mailMaxPerSession,
            mailDisclaimer = mailDisclaimer,
            braveSearchEnabled = braveSearchEnabled,
            braveSearchApiKey = braveSearchApiKey,
            braveSearchMaxResults = braveSearchMaxResults,
            braveSearchFilterResults = braveSearchFilterResults)
}