package com.github.xima_formcycle_entwicklerkreis.fc.plugin.codbi.logic.guard

import java.util.Date
import javax.persistence.Column
import javax.persistence.Entity
import javax.persistence.GeneratedValue
import javax.persistence.GenerationType
import javax.persistence.Id
import javax.persistence.Table

/**
 * One **blocked** guardian submission — the audit trail of the always-on form-level check.
 *
 * Written when the form-level validation stops a submission because the anti-bot proof was missing
 * or invalid. It answers the questions a customer or auditor actually asks: is the protection
 * working, how often does it trigger, and why (missing token vs. rejected token vs. vendor error)?
 *
 * Deliberately PII-light: **no token, no IP address, no user agent**. Only the project/form
 * identity, the classified outcome, the vendor error code, the token length and the timestamp.
 *
 * Rows are also the data source for the failure counter that drives the alert threshold
 * (see [GuardianAlertPolicy]).
 *
 * @since 1.1.0
 */
@Entity
@Table(name = "codbi_guardian_failure")
class CodbiGuardianFailure(
    @Id @GeneratedValue(strategy = GenerationType.IDENTITY) var id: Long? = null,
    /** Timestamp of the blocked submission. */
    @Column(name = "ts") var ts: Date = Date(),
    /** Numeric project/form id the submission belonged to (when resolvable). */
    @Column(name = "project_id") var projectId: Long? = null,
    /** Project/form key (see `MirrorFormAccess.formKey`), used for the per-form counters. */
    @Column(name = "form_key", length = 200) var formKey: String? = null,
    /** `MISSING` (no token at all) or `FAULTY` (token present but rejected). */
    @Column(name = "outcome", length = 20) var outcome: String? = null,
    /**
     * Protection module that blocked the submission: `CAPTCHA` (Friendly Captcha) or `HONEYPOT`
     * (a decoy field was filled). Drives the per-module dashboard counters.
     */
    @Column(name = "source", length = 20) var source: String? = SOURCE_CAPTCHA,
    /** Neutral vendor error code such as `GUA-2` / `GUA-6`, when one was mapped. */
    @Column(name = "error_code", length = 20) var errorCode: String? = null,
    /** Length of the submitted token (never the token itself) — distinguishes truncated payloads. */
    @Column(name = "token_length") var tokenLength: Int = 0,
) {

  companion object {
    /** [source] value of a block caused by the Friendly Captcha proof. */
    const val SOURCE_CAPTCHA: String = "CAPTCHA"

    /** [source] value of a block caused by a filled honeypot decoy. */
    const val SOURCE_HONEYPOT: String = "HONEYPOT"
  }
}
