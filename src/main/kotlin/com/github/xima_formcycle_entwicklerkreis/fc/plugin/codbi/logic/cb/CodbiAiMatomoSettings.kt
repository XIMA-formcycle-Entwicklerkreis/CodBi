package com.github.xima_formcycle_entwicklerkreis.fc.plugin.codbi.logic.cb

import java.util.Date
import javax.persistence.Column
import javax.persistence.Entity
import javax.persistence.Id
import javax.persistence.Table

/**
 * Per-mandant CodBi **AI / Matomo** configuration.
 *
 * One row per mandant/client, keyed by the formcycle mandant id. Carries the per-mandant override of
 * the Matomo statistics plugin properties. Every column is nullable: a `null` means "not set at this
 * level" and the runtime resolution is `mandant row > system-wide row > deployment plugin property >
 * hardcoded default`.
 *
 * @since 1.2.0
 */
@Entity
@Table(name = "codbi_ai_matomo_settings")
class CodbiAiMatomoSettings(
    /** The formcycle mandant/client id this row belongs to. */
    @Id @Column(name = "mandant_id", nullable = false) var mandantId: Long = 0L,
    /** When the configuration was last changed. */
    @Column(name = "updated_at") var updatedAt: Date = Date(),
    /** Matomo server base URL (`AI_FormAssistant_Matomo_URL`). */
    @Column(name = "matomo_url") var matomoUrl: String? = null,
    /** Matomo `token_auth` API key (`AI_FormAssistant_Matomo_APIKey`). */
    @Column(name = "matomo_api_key") var matomoApiKey: String? = null,
    /** Matomo site id (`AI_FormAssistant_Matomo_SiteID`). */
    @Column(name = "matomo_site_id") var matomoSiteId: String? = null,
    /** Usage severity thresholds CSV (`AI_FormAssistant_Matomo_FieldThresholds_Usage`, default `5,15,30`). */
    @Column(name = "matomo_thresholds_usage") var matomoThresholdsUsage: String? = null,
    /** Dwell-time severity thresholds CSV (`AI_FormAssistant_Matomo_FieldThresholds_Dwell`, default `10,20,30`). */
    @Column(name = "matomo_thresholds_dwell") var matomoThresholdsDwell: String? = null,
    /** Corrections severity thresholds CSV (`AI_FormAssistant_Matomo_FieldThresholds_Corrections`, default `1,3,10`). */
    @Column(name = "matomo_thresholds_corrections") var matomoThresholdsCorrections: String? = null,
) {

    /** Copies the values to a new mandant id without sharing the JPA identity. */
    fun copyForMandant(newMandantId: Long): CodbiAiMatomoSettings =
        CodbiAiMatomoSettings(
            mandantId = newMandantId,
            updatedAt = Date(),
            matomoUrl = matomoUrl,
            matomoApiKey = matomoApiKey,
            matomoSiteId = matomoSiteId,
            matomoThresholdsUsage = matomoThresholdsUsage,
            matomoThresholdsDwell = matomoThresholdsDwell,
            matomoThresholdsCorrections = matomoThresholdsCorrections)
}
