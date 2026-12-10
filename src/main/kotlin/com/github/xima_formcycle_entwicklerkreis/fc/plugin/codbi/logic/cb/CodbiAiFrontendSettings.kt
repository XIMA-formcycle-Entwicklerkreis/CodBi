package com.github.xima_formcycle_entwicklerkreis.fc.plugin.codbi.logic.cb

import java.util.Date
import javax.persistence.Column
import javax.persistence.Entity
import javax.persistence.Id
import javax.persistence.Table

/**
 * Per-mandant CodBi **AI / Frontend** configuration.
 *
 * One row per mandant/client, keyed by the formcycle mandant id. Carries the per-mandant override of
 * the queue-position badge plugin property (`AI_QueueBadge`). The column is nullable: `null` means
 * "not set at this level" and the runtime resolution is `mandant row > system-wide row > deployment
 * plugin property > default (false)`.
 *
 * @since 1.2.0
 */
@Entity
@Table(name = "codbi_ai_frontend_settings")
class CodbiAiFrontendSettings(
    /** The formcycle mandant/client id this row belongs to. */
    @Id @Column(name = "mandant_id", nullable = false) var mandantId: Long = 0L,
    /** When the configuration was last changed. */
    @Column(name = "updated_at") var updatedAt: Date = Date(),
    /** Whether the queue-position badge is shown (`AI_QueueBadge`, default `false`). */
    @Column(name = "queue_badge_enabled") var queueBadgeEnabled: Boolean? = null,
    /**
     * Whether Brave Search / web access is enabled for this mandant (tenant override). `null` =
     * auto-derive from the system-wide row / plugin property / whether an API key is configured.
     */
    @Column(name = "brave_search_enabled") var braveSearchEnabled: Boolean? = null,
    /** Optional Brave Search API key override. A secret — never echoed back to any config page. */
    @Column(name = "brave_search_api_key") var braveSearchApiKey: String? = null,
    /** Max Brave Search results per query (1..20); `null` = inherit (`AI_BraveSearch_MaxResults`). */
    @Column(name = "brave_search_max_results") var braveSearchMaxResults: Int? = null,
    /** Whether to filter sensitive data from queries; `null` = inherit (`AI_BraveSearch_FilterResults`). */
    @Column(name = "brave_search_filter_results") var braveSearchFilterResults: Boolean? = null,
) {

    /** Copies the values to a new mandant id without sharing the JPA identity. */
    fun copyForMandant(newMandantId: Long): CodbiAiFrontendSettings =
        CodbiAiFrontendSettings(
            mandantId = newMandantId,
            updatedAt = Date(),
            queueBadgeEnabled = queueBadgeEnabled,
            braveSearchEnabled = braveSearchEnabled,
            braveSearchApiKey = braveSearchApiKey,
            braveSearchMaxResults = braveSearchMaxResults,
            braveSearchFilterResults = braveSearchFilterResults)
}
