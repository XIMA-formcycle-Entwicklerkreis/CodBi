package com.github.xima_formcycle_entwicklerkreis.fc.plugin.codbi.logic.guard

import java.util.Date
import javax.persistence.Column
import javax.persistence.Entity
import javax.persistence.Id
import javax.persistence.Table

/**
 * Per-mandant Guardian (anti-bot / Friendly Captcha) configuration.
 *
 * One row per mandant/client, keyed by the formcycle mandant id (`mandant_id`). This is the new home
 * of the **global** Guardian options that were previously stored on the `CodeGuardian` workflow node:
 * the failure-alert e-mail settings (`alertEnabled`, `alertThreshold`, [alertWindowMinutes],
 * [alertTo], [alertFrom], [alertSubject], [alertBody]).
 *
 * Administrators edit these values on the mandant's backend page
 * *Mandant → CodBi → Guardian → Friendly Captcha* (see [GuardianConfigServletAction] and the
 * `CodBiMenuEntries` plugin), instead of inside an individual workflow node. The node itself keeps
 * only per-form / per-node logic (sitekey override, bypass/simulate, branch semantics).
 *
 * Storing the configuration per mandant works even though CodBi is a **system** plugin: the row is
 * selected by the current mandant's id, which the servlet action resolves from the active request
 * context. There is intentionally **no foreign-key to the formcycle `mandant` entity** — CodBi owns
 * its own tables and only stores the numeric mandant id as a plain column, mirroring how
 * [CodbiGuardianFailure] stores `project_id`.
 *
 * @since 1.2.0
 */
@Entity
@Table(name = "codbi_guardian_settings")
class CodbiGuardianSettings(
    /** The formcycle mandant/client id this row belongs to. */
    @Id @Column(name = "mandant_id", nullable = false) var mandantId: Long = 0L,
    /** When the configuration was last changed. */
    @Column(name = "updated_at") var updatedAt: Date = Date(),
    /** Whether the failure-alert e-mail is active. */
    @Column(name = "alert_enabled") var alertEnabled: Boolean = false,
    /** Number of blocked submissions that triggers the alert within a window. */
    @Column(name = "alert_threshold") var alertThreshold: Int = 0,
    /** Alert window in minutes. */
    @Column(name = "alert_window_minutes") var alertWindowMinutes: Int = 60,
    /** Comma-/semicolon-separated alert recipients. */
    @Column(name = "alert_to", length = 1000) var alertTo: String = "",
    /** Sender address used for the alert. */
    @Column(name = "alert_from", length = 500) var alertFrom: String = "",
    /** Alert e-mail subject (supports the Guardian placeholders). */
    @Column(name = "alert_subject", length = 1000) var alertSubject: String = "",
    /** Alert e-mail body (TinyMCE HTML, supports the Guardian placeholders). */
    @Column(name = "alert_body", length = 4000) var alertBody: String = "",
    /**
     * Whether the Friendly Captcha module is active for this mandant. This replaces the
     * deployment-wide plugin property (`Guardian_Scope`), so the scope is now edited on the
     * *CodBi → Guardian → Friendly Captcha* page.
     */
    @Column(name = "captcha_enabled") var captchaEnabled: Boolean = true,
    /** Which forms the Friendly Captcha module applies to (`ALL`, `PUBLISHED_ONLY`, `INTERNAL_ONLY`). */
    @Column(name = "captcha_scope", length = 30) var captchaScope: String = "ALL",
    /** Whether the honeypot module is active for this mandant. */
    @Column(name = "honeypot_enabled") var honeypotEnabled: Boolean = false,
    /** Which forms the honeypot module applies to (`ALL`, `PUBLISHED_ONLY`, `INTERNAL_ONLY`). */
    @Column(name = "honeypot_scope", length = 30) var honeypotScope: String = "ALL",
    /** Number of decoy fields injected per form when [honeypotRandom] is off. */
    @Column(name = "honeypot_field_count") var honeypotFieldCount: Int = 2,
    /** When true a random count between [honeypotMin] and [honeypotMax] is injected. */
    @Column(name = "honeypot_random") var honeypotRandom: Boolean = false,
    /** Lower bound of the random decoy count. */
    @Column(name = "honeypot_min") var honeypotMin: Int = 1,
    /** Upper bound of the random decoy count. */
    @Column(name = "honeypot_max") var honeypotMax: Int = 4,
) {

  /**
   * Copies the effective values (e.g. the system-wide row) to a new mandant id without sharing the
   * JPA identity. Used to display inherited values on the mandant page; saving then persists an
   * explicit mandant override.
   */
  fun copyForMandant(newMandantId: Long): CodbiGuardianSettings =
      CodbiGuardianSettings(
          mandantId = newMandantId,
          updatedAt = Date(),
          alertEnabled = alertEnabled,
          alertThreshold = alertThreshold,
          alertWindowMinutes = alertWindowMinutes,
          alertTo = alertTo,
          alertFrom = alertFrom,
          alertSubject = alertSubject,
          alertBody = alertBody,
          captchaEnabled = captchaEnabled,
          captchaScope = captchaScope,
          honeypotEnabled = honeypotEnabled,
          honeypotScope = honeypotScope,
          honeypotFieldCount = honeypotFieldCount,
          honeypotRandom = honeypotRandom,
          honeypotMin = honeypotMin,
          honeypotMax = honeypotMax,
      )
}