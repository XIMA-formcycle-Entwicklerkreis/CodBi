package com.github.xima_formcycle_entwicklerkreis.fc.plugin.codbi.logic.cb

import java.util.Date
import javax.persistence.Column
import javax.persistence.Entity
import javax.persistence.Id
import javax.persistence.Table

/**
 * Per-mandant CodBi **AI / Form Assistant** configuration.
 *
 * One row per mandant/client, keyed by the formcycle mandant id. Carries the per-mandant override of
 * the form-assistant behaviour, workflow and sensitive-elements plugin properties. Every column is
 * nullable: a `null` means "not set at this level" and the runtime resolution is
 * `mandant row > system-wide row > deployment plugin property > hardcoded default`.
 *
 * The deployment plugin properties survive only as a **read-only fallback** (the same inheritance
 * pattern the Guardian pages use); the page never rewrites them — it upserts this per-mandant row.
 *
 * @since 1.2.0
 */
@Entity
@Table(name = "codbi_ai_form_assistant_settings")
class CodbiAiFormAssistantSettings(
    /** The formcycle mandant/client id this row belongs to. */
    @Id @Column(name = "mandant_id", nullable = false) var mandantId: Long = 0L,
    /** When the configuration was last changed. */
    @Column(name = "updated_at") var updatedAt: Date = Date(),
    /** Whether design-time assistant passes may use web search (`AI_FormAssistant_WebAccess`). */
    @Column(name = "web_access_enabled") var webAccessEnabled: Boolean? = null,
    /** Maximum additional detail-reruns (`AI_FormAssistant_MaxFormReruns`, default `2`). */
    @Column(name = "max_form_reruns") var maxFormReruns: Int? = null,
    /** Global reasoning budget (`AI_Assistant_ReasoningEffort`: low/medium/high). */
    @Column(name = "reasoning_effort") var reasoningEffort: String? = null,
    /** Auxiliary-inference model id (`AI_Assistant_AuxModel`). */
    @Column(name = "aux_model") var auxModel: String? = null,
    /** Per-role auxiliary model for intent classification (`AI_Assistant_AuxModel_classify`). */
    @Column(name = "aux_model_classify") var auxModelClassify: String? = null,
    /** Per-role auxiliary model for the clarification check (`AI_Assistant_AuxModel_clarify`). */
    @Column(name = "aux_model_clarify") var auxModelClarify: String? = null,
    /** Per-role auxiliary model for the identity-repair round (`AI_Assistant_AuxModel_repair`). */
    @Column(name = "aux_model_repair") var auxModelRepair: String? = null,
    /** Per-role auxiliary model for the translation passes (`AI_Assistant_AuxModel_translate`). */
    @Column(name = "aux_model_translate") var auxModelTranslate: String? = null,
    /** Cache-friendly prompt assembly (`AI_Assistant_PromptCaching`: false/true/auto). */
    @Column(name = "prompt_caching") var promptCaching: String? = null,
    /** Workflow existing-structure character cap (`AI_Workflow_ExistingStructureCap`, default `4096`). */
    @Column(name = "workflow_existing_structure_cap") var workflowExistingStructureCap: Int? = null,
    /** Workflow existing-structure per-node preview cap (`AI_Workflow_ExistingStructurePreview`, default `128`). */
    @Column(name = "workflow_existing_structure_preview") var workflowExistingStructurePreview: Int? = null,
    /** Default sender address for workflow FC_EMAIL nodes (`AI_Workflow_DefaultFromEmail`). */
    @Column(name = "workflow_default_from_email") var workflowDefaultFromEmail: String? = null,
    /** CSV of sensitive element names (`AI_Log_SensitiveElements`). */
    @Column(name = "log_sensitive_elements") var logSensitiveElements: String? = null,
    /** Explicit empty-list override: true enforces an empty sensitive-elements list for this scope. */
    @Column(name = "log_sensitive_elements_empty") var logSensitiveElementsEmpty: Boolean? = null,
) {

    /**
     * Copies the values to a new mandant id without sharing the JPA identity. Used to display
     * inherited values on the mandant page; saving then persists an explicit mandant override.
     */
    fun copyForMandant(newMandantId: Long): CodbiAiFormAssistantSettings =
        CodbiAiFormAssistantSettings(
            mandantId = newMandantId,
            updatedAt = Date(),
            webAccessEnabled = webAccessEnabled,
            maxFormReruns = maxFormReruns,
            reasoningEffort = reasoningEffort,
            auxModel = auxModel,
            auxModelClassify = auxModelClassify,
            auxModelClarify = auxModelClarify,
            auxModelRepair = auxModelRepair,
            auxModelTranslate = auxModelTranslate,
            promptCaching = promptCaching,
            workflowExistingStructureCap = workflowExistingStructureCap,
            workflowExistingStructurePreview = workflowExistingStructurePreview,
            workflowDefaultFromEmail = workflowDefaultFromEmail,
            logSensitiveElements = logSensitiveElements,
            logSensitiveElementsEmpty = logSensitiveElementsEmpty)
}
