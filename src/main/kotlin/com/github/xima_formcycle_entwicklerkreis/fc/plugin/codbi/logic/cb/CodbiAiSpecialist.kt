package com.github.xima_formcycle_entwicklerkreis.fc.plugin.codbi.logic.cb

import java.util.Date
import javax.persistence.Column
import javax.persistence.Entity
import javax.persistence.Id
import javax.persistence.IdClass
import javax.persistence.Table

/**
 * A CodBi AI **specialist** definition edited on the *CodBi → AI → Specialists* page
 * ([AiSpecialistsServletAction]).
 *
 * Specialists can come from two sources:
 * - the **deployment plugin properties** (`AI_LLAMA_STD_SPECIALIST_XXX` /
 *   `AI_LLAMA_STD_EXT_SPECIALIST_XXX`), cached by [AiSystemConfigProvider]; those are shown
 *   read-only (their properties belong to the plugin options) and only their **enabled** state and
 *   the **reasoning-effort override** can be changed here — persisted as a row with
 *   [origin] = [ORIGIN_PLUGIN] that carries no model definition;
 * - the **system config page** itself: rows created/edited on the page. They carry all properties
 *   and are fully editable (origin = [ORIGIN_CONFIG]).
 *
 * A specialist is addressed by its case-insensitively unique name **within a mandant**
 * (`data-cb-Specialist`, `specialist:<name>` / `ext-specialist:<name>` model ids). Rows with
 * [mandantId] = 0 are system-wide and inherited by every mandant; a positive [mandantId] is a
 * private specialist of that mandant. The composite primary key is therefore `(mandant_id, name)`.
 *
 * @since 1.3.0
 */
@IdClass(CodbiAiSpecialistId::class)
@Entity
@Table(name = "codbi_ai_specialist")
class CodbiAiSpecialist(
    /**
     * The formcycle mandant/client id this specialist row belongs to. `0` = system-wide (inherited
     * by all mandants).
     */
    @Id @Column(name = "mandant_id", nullable = false) var mandantId: Long = 0L,
    /** The case-preserving specialist name (unique per mandant, matched case-insensitively). */
    @Id @Column(name = "name", nullable = false) var name: String = "",
    /**
     * Where the row comes from: [ORIGIN_CONFIG] for a specialist defined on the config page,
     * [ORIGIN_PLUGIN] for a row that only stores the enabled switch of a plugin-property specialist.
     */
    @Column(name = "origin", nullable = false) var origin: String = ORIGIN_CONFIG,
    /** Whether this is an external OpenAI-compatible API specialist (vs. a local GGUF model). */
    @Column(name = "external", nullable = false) var external: Boolean = false,
    /** Whether the specialist is usable. Default ON. */
    @Column(name = "enabled", nullable = false) var enabled: Boolean = true,
    /** When the row was last changed. */
    @Column(name = "updated_at") var updatedAt: Date = Date(),
    // region Local (GGUF) specialist properties
    /** Download URL of the specialist's GGUF model. */
    @Column(name = "model_url") var modelUrl: String? = null,
    /** Download URL of the specialist's multimodal projector (optional). */
    @Column(name = "mmproj_url") var mmprojUrl: String? = null,
    /** Optional SHA-256 digest (lowercase hex) of the GGUF model. */
    @Column(name = "sha256") var sha256: String? = null,
    /** Optional SHA-256 digest (lowercase hex) of the mmproj file. */
    @Column(name = "mmproj_sha256") var mmprojSha256: String? = null,
    // endregion
    // region External (OpenAI-compatible) specialist properties
    /** Base URL of the external OpenAI-compatible API. */
    @Column(name = "url") var url: String? = null,
    /** API key sent as Bearer token (optional). */
    @Column(name = "api_key") var apiKey: String? = null,
    /** Model name injected into requests (optional — API default when unset). */
    @Column(name = "model") var model: String? = null,
    /** Maximum output tokens for this specialist (optional). */
    @Column(name = "max_tokens") var maxTokens: Int? = null,
    /** Extra JSON parameters injected into every request for this specialist (optional). */
    @Column(name = "extra_params") var extraParams: String? = null,
    // endregion
    // region Common properties
    /**
     * Per-specialist reasoning budget (`AI_Assistant_ReasoningEffort_<name>`): `low`, `medium` or
     * `high`. `null` means inherit (plugin property, then the global per-mandant/plugin value).
     * Only external, reasoning-capable providers evaluate it.
     */
    @Column(name = "reasoning_effort") var reasoningEffort: String? = null,
    /** ISO 4217 currency code of this specialist's prices (optional). */
    @Column(name = "price_currency") var currency: String? = null,
    /** Price per 1,000,000 input tokens (optional). */
    @Column(name = "price_per_m_input") var pricePerMInput: Double? = null,
    /** Price per 1,000,000 output tokens (optional). */
    @Column(name = "price_per_m_output") var pricePerMOutput: Double? = null,
    /** Discounted price per 1,000,000 cache-hit input tokens (optional). */
    @Column(name = "price_per_m_cached_input") var pricePerMCachedInput: Double? = null,
) {

  companion object {
    /** A specialist fully defined on the config page (all properties editable). */
    const val ORIGIN_CONFIG: String = "config"

    /** A row that only persists the enabled switch of a plugin-property specialist. */
    const val ORIGIN_PLUGIN: String = "plugin"
  }
}
