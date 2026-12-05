package com.github.xima_formcycle_entwicklerkreis.fc.plugin.codbi.logic.guard

import com.github.xima_formcycle_entwicklerkreis.fc.plugin.codbi.logic.CodbiEntities
import java.util.Date
import java.util.concurrent.ConcurrentHashMap

/**
 * Threshold-based failure alerting (item 5).
 *
 * After a **blocked** submission, the number of blocked submissions for the form inside the
 * configured window is counted from the audit table ([CodbiGuardianFailure], item 2). When it reaches
 * the configured threshold, **one** alert mail is sent per form and window — an in-memory throttle
 * keeps a bot wave from turning into an e-mail storm.
 *
 * Subject and HTML body come from the Guardian node properties and support the placeholders
 * `{outcome}`, `{errorCode}`, `{formKey}`, `{count}` and `{window}`. Values inserted into the HTML
 * body are escaped; the body itself is sent as `text/html`.
 *
 * Never throws: alerting must not affect form processing.
 *
 * @since 1.1.0
 */
object GuardianAlertPolicy {

  /** FormKey -> last alert timestamp, to enforce one alert per window. */
  private val lastAlertAt = ConcurrentHashMap<String, Long>()

  private const val DEFAULT_SUBJECT = "Guardian: captcha failures detected"

  private val DEFAULT_BODY =
      "<p>Guardian hat <strong>{count}</strong> abgebrochene Einsendungen im letzten " +
          "Zeitfenster ({window} Minuten) blockiert.</p>" +
          "<ul><li>Formular: {formKey}</li><li>Ergebnis: {outcome}</li>" +
          "<li>Fehlercode: {errorCode}</li></ul>"

  /**
   * Records one blocked submission and sends an alert when the threshold is reached.
   *
   * @param tenantId tenant/client id used to resolve the SMTP server.
   * @param formKey project/form key used for counting.
   */
  fun onBlocked(
      projectId: Long?,
      tenantId: Long?,
      formKey: String?,
      outcome: String,
      errorCode: String?,
      settings: GuardianSettings?,
  ) {
    val config = settings ?: return
    if (!config.alertConfigured) return

    val key = formKey?.takeIf { it.isNotBlank() } ?: projectId?.toString() ?: return
    val windowMinutes = config.alertWindowMinutes.coerceAtLeast(1)
    val windowMs = windowMinutes * 60_000L
    val now = System.currentTimeMillis()

    val last = lastAlertAt[key]
    if (last != null && now - last < windowMs) return

    val count = countFailures(formKey, now - windowMs)
    if (count < config.alertThreshold) return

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
    val subject = render(config.alertSubject.ifBlank { DEFAULT_SUBJECT }, values, escape = false)
    val body = render(config.alertBody.ifBlank { DEFAULT_BODY }, values, escape = true)
    val recipients =
        config.alertTo.split(',', ';').map { it.trim() }.filter { it.isNotEmpty() }

    GuardianMailSender.send(
        tenantId = tenantId,
        from = config.alertFrom,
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

  /** Number of blocked submissions for [formKey] since [sinceMs]. */
  private fun countFailures(formKey: String?, sinceMs: Long): Int {
    val emf = CodbiEntities.entityManagerFactory ?: return 0
    return runCatching {
          val em = emf.createEntityManager()
          try {
            val query =
                em.createQuery(
                    "SELECT COUNT(f) FROM CodbiGuardianFailure f " +
                        "WHERE f.ts >= :since" +
                        (if (formKey.isNullOrBlank()) "" else " AND f.formKey = :formKey"))
            query.setParameter("since", Date(sinceMs))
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
