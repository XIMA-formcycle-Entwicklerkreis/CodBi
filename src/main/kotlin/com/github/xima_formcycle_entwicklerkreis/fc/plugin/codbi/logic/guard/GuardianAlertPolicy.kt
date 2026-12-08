package com.github.xima_formcycle_entwicklerkreis.fc.plugin.codbi.logic.guard

import com.github.xima_formcycle_entwicklerkreis.fc.plugin.codbi.logic.CodbiEntities
import java.util.Date
import java.util.concurrent.ConcurrentHashMap

/**
 * Threshold-based failure alerting (item 5), split into **two independent channels**.
 *
 * After a **blocked** submission, the number of blocked submissions for the form inside the
 * configured window is counted from the audit table ([CodbiGuardianFailure], item 2). When it reaches
 * the configured threshold, **one** alert mail is sent per form and window — an in-memory throttle
 * keeps a bot wave from turning into an e-mail storm. The mail itself is dispatched to a daemon
 * worker ([GuardianMailSender.sendAsync]), so a slow SMTP server can never hold the form request.
 *
 * The Friendly Captcha and the honeypot module each have their own switch, threshold, window,
 * recipients, sender, subject and body:
 *
 * - a `CAPTCHA` block is judged by the `alert*` fields and counts only `CAPTCHA` rows;
 * - a `HONEYPOT` block is judged by the `honeypotAlert*` fields and counts only `HONEYPOT` rows.
 *
 * The channels therefore cannot mask each other: enabling the honeypot alert never changes what the
 * captcha alert reports, and a captcha outage never suppresses a honeypot alert.
 *
 * Subject and HTML body support the placeholders `{outcome}`, `{errorCode}`, `{formKey}`, `{count}`
 * and `{window}`. Values inserted into the HTML body are escaped; the body itself is sent as
 * `text/html`.
 *
 * Never throws: alerting must not affect form processing.
 *
 * @since 1.1.0
 */
object GuardianAlertPolicy {

  /** Channel + form key -> last alert timestamp, to enforce one alert per window per channel. */
  private val lastAlertAt = ConcurrentHashMap<String, Long>()

  private const val DEFAULT_SUBJECT = "Guardian: captcha failures detected"

  private val DEFAULT_BODY =
      "<p>Guardian hat <strong>{count}</strong> abgebrochene Einsendungen im letzten " +
          "Zeitfenster ({window} Minuten) blockiert.</p>" +
          "<ul><li>Formular: {formKey}</li><li>Ergebnis: {outcome}</li>" +
          "<li>Fehlercode: {errorCode}</li></ul>"

  private const val HONEYPOT_DEFAULT_SUBJECT = "Guardian: honeypot blocks detected"

  private val HONEYPOT_DEFAULT_BODY =
      "<p>Guardian hat <strong>{count}</strong> Einsendungen im letzten Zeitfenster " +
          "({window} Minuten) blockiert, weil ein Honeypot-K\u00F6derfeld ausgef\u00FCllt war.</p>" +
          "<ul><li>Formular: {formKey}</li><li>Ergebnis: {outcome}</li></ul>"

  /**
   * One alert channel: its configuration plus the audit `source` it counts. A channel is only
   * evaluated when [configured] is true (switch on, positive threshold and at least one recipient).
   */
  private data class Channel(
      /** Distinguishes the throttles of the two channels for the same form. */
      val keyPrefix: String,
      val configured: Boolean,
      val threshold: Int,
      val windowMinutes: Int,
      val to: String,
      val from: String,
      val subject: String,
      val body: String,
      val defaultSubject: String,
      val defaultBody: String,
      /** `CodbiGuardianFailure.source` rows counted for this channel. */
      val source: String,
  )

  /**
   * Records one blocked submission and sends an alert when the threshold of the matching channel is
   * reached.
   *
   * @param tenantId tenant/client id used to resolve the SMTP server.
   * @param formKey project/form key used for counting.
   * @param source `CAPTCHA` or `HONEYPOT` ([CodbiGuardianFailure]); selects the alert channel.
   */
  fun onBlocked(
      projectId: Long?,
      tenantId: Long?,
      formKey: String?,
      outcome: String,
      errorCode: String?,
      settings: GuardianSettings?,
      source: String? = null,
  ) {
    val config = settings ?: return
    val channel =
        if (source == CodbiGuardianFailure.SOURCE_HONEYPOT) {
          Channel(
              keyPrefix = "honeypot:",
              configured = config.honeypotAlertConfigured,
              threshold = config.honeypotAlertThreshold,
              windowMinutes = config.honeypotAlertWindowMinutes,
              to = config.honeypotAlertTo,
              from = config.honeypotAlertFrom,
              subject = config.honeypotAlertSubject,
              body = config.honeypotAlertBody,
              defaultSubject = HONEYPOT_DEFAULT_SUBJECT,
              defaultBody = HONEYPOT_DEFAULT_BODY,
              source = CodbiGuardianFailure.SOURCE_HONEYPOT)
        } else {
          Channel(
              keyPrefix = "captcha:",
              configured = config.alertConfigured,
              threshold = config.alertThreshold,
              windowMinutes = config.alertWindowMinutes,
              to = config.alertTo,
              from = config.alertFrom,
              subject = config.alertSubject,
              body = config.alertBody,
              defaultSubject = DEFAULT_SUBJECT,
              defaultBody = DEFAULT_BODY,
              source = CodbiGuardianFailure.SOURCE_CAPTCHA)
        }
    if (!channel.configured) return

    val key =
        channel.keyPrefix +
            (formKey?.takeIf { it.isNotBlank() } ?: projectId?.toString() ?: return)
    val windowMinutes = channel.windowMinutes.coerceAtLeast(1)
    val windowMs = windowMinutes * 60_000L
    val now = System.currentTimeMillis()

    val last = lastAlertAt[key]
    if (last != null && now - last < windowMs) return

    val count = countFailures(formKey, now - windowMs, channel.source)
    if (count < channel.threshold) return

    // Claim the window before sending so concurrent requests cannot send twice.
    val previous = lastAlertAt.put(key, now)
    if (previous != null && now - previous < windowMs) return

    val values =
        mapOf(
            "outcome" to outcome,
            "errorCode" to errorCode.orEmpty(),
            "formKey" to formKey.orEmpty(),
            "count" to count.toString(),
            "window" to windowMinutes.toString(),
        )
    val subject =
        render(channel.subject.ifBlank { channel.defaultSubject }, values, escape = false)
    val body = render(channel.body.ifBlank { channel.defaultBody }, values, escape = true)
    val recipients =
        channel.to.split(',', ';').map { it.trim() }.filter { it.isNotEmpty() }

    // Asynchronous on purpose: the SMTP conversation must never be part of the form request. The
    // blocking variant held an HTTP worker + DB connection long enough to make unrelated Simon calls
    // from a frontend time out (`InvokeTimeoutException` in TextbausteinAPI/ProjektAPI -> bogus
    // "unknown project" errors). The throttle above has already claimed the window, so an aborted
    // queue entry can never produce a mail storm.
    GuardianMailSender.sendAsync(
        tenantId = tenantId,
        from = channel.from,
        to = recipients,
        subject = subject,
        htmlBody = body)
  }

  /** Replaces `{name}` tokens in [template]; escapes the inserted values when [escape] is true. */
  internal fun render(template: String, values: Map<String, String>, escape: Boolean): String {
    var result = template
    for ((name, value) in values) {
      val replacement = if (escape) escapeHtml(value) else value
      result = result.replace("{$name}", replacement)
    }
    return result
  }

  internal fun escapeHtml(value: String): String {
    // Entities are assembled from parts so this source file never contains a raw entity literal.
    val amp = "&"
    val quote = "\""
    return value
        .replace(amp, amp + "amp;")
        .replace("<", amp + "lt;")
        .replace(">", amp + "gt;")
        .replace(quote, amp + "quot;")
  }

  /**
   * Number of blocked submissions of [source] for [formKey] since [sinceMs]. Counting is restricted
   * to the channel's own module, so a honeypot wave never trips the captcha alert and vice versa.
   */
  private fun countFailures(formKey: String?, sinceMs: Long, source: String): Int {
    val emf = CodbiEntities.entityManagerFactory ?: return 0
    return runCatching {
          val em = emf.createEntityManager()
          try {
            val query =
                em.createQuery(
                    "SELECT COUNT(f) FROM CodbiGuardianFailure f " +
                        "WHERE f.ts >= :since AND f.source = :source" +
                        (if (formKey.isNullOrBlank()) "" else " AND f.formKey = :formKey"))
            query.setParameter("since", Date(sinceMs))
            query.setParameter("source", source)
            if (!formKey.isNullOrBlank()) {
              query.setParameter("formKey", formKey)
            }
            (query.singleResult as? Number)?.toInt() ?: 0
          } finally {
            em.close()
          }
        }
        .getOrDefault(0)
  }
}
