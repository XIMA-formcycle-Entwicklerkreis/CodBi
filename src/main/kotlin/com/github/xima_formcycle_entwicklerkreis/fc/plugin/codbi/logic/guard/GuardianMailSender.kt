package com.github.xima_formcycle_entwicklerkreis.fc.plugin.codbi.logic.guard

import de.xima.fc.mail.EmailAddress
import de.xima.fc.mail.KnownMailServerIdentifier
import de.xima.fc.mail.MailMessageBody
import de.xima.fc.mail.MailMessageData
import de.xima.fc.mail.MailMessageSender
import de.xima.fc.mail.MailService
import java.util.concurrent.ArrayBlockingQueue
import java.util.concurrent.RejectedExecutionException
import java.util.concurrent.ThreadPoolExecutor
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import javax.enterprise.inject.spi.CDI
import org.slf4j.LoggerFactory

/**
 * Sends the Guardian failure alert through **formcycle's own mail stack**, so the SMTP settings,
 * authentication and TLS configuration of the tenant are used — no second mail configuration to
 * maintain, and no JavaMail bundled into the plugin JAR.
 *
 * `MailService` is a CDI bean of the formcycle deployment ([MailService.send] takes the mail-server
 * identifier plus the messages). Every call is guarded: a failing mail must never break form
 * processing, and the reason is logged.
 *
 * @since 1.1.0
 */
object GuardianMailSender {

  private val log = LoggerFactory.getLogger(GuardianMailSender::class.java)
  private val threadIds = AtomicInteger()

  /**
   * Bounded, daemon-only worker pool for [sendAsync].
   *
   * Alert mails used to be sent **synchronously inside the form request**, so a blocked submission
   * (or a bot wave) held an HTTP worker *and* a database connection for the whole SMTP conversation.
   * On a master that concurrently serves a frontend over Simon this produced
   * `InvokeTimeoutException: Waited too long for invocation result` in unrelated calls
   * (`TextbausteinAPI`, `ProjektAPI`) and bogus "unknown project" errors on the frontend. The queue
   * is deliberately small and the policy aborts: an alert is worth less than a working form.
   */
  private val executor: ThreadPoolExecutor =
      ThreadPoolExecutor(
          0,
          2,
          60L,
          TimeUnit.SECONDS,
          ArrayBlockingQueue(64),
          { runnable ->
            Thread(runnable, "codbi-guardian-mail-${threadIds.incrementAndGet()}")
                .apply { isDaemon = true }
          },
          ThreadPoolExecutor.AbortPolicy())

  /**
   * Sends the alert **asynchronously** on a daemon worker so the form request (and the master's
   * Simon connection) is never held by a slow SMTP server. Never throws; a full queue simply drops
   * the alert with a warning.
   */
  fun sendAsync(
      tenantId: Long?,
      from: String?,
      to: List<String>,
      subject: String,
      htmlBody: String,
  ) {
    if (to.isEmpty()) {
      return
    }
    try {
      executor.execute { runCatching { send(tenantId, from, to, subject, htmlBody) } }
    } catch (_: RejectedExecutionException) {
      log.warn("[Guardian] alert mail not queued (worker queue full) for {} recipient(s)", to.size)
    }
  }

  /**
   * @param tenantId client/tenant id used to resolve the SMTP server; `null` falls back to the
   *   system mail server.
   * @param from sender address; `null`/blank lets formcycle's default sender be used.
   * @param to recipient addresses (already split and validated by the caller).
   * @param subject rendered subject.
   * @param htmlBody rendered HTML body.
   * @return `true` when the mail service accepted the message.
   */
  fun send(
      tenantId: Long?,
      from: String?,
      to: List<String>,
      subject: String,
      htmlBody: String,
  ): Boolean {
    if (to.isEmpty()) {
      return false
    }
    return runCatching {
          val service = CDI.current().select(MailService::class.java).get()
          val builder =
              MailMessageData.builder()
                  .subject(subject)
                  .bodies(arrayOf(MailMessageBody(htmlBody, "text/html")))
                  .to(to.map { EmailAddress.of(it) }.toTypedArray())
          if (!from.isNullOrBlank()) {
            builder.from(MailMessageSender("CodBi Guardian", EmailAddress.of(from)))
          }
          val message = builder.build()
          val server =
              if (tenantId != null && tenantId > 0L) {
                KnownMailServerIdentifier.tenant(tenantId)
              } else {
                KnownMailServerIdentifier.system()
              }
          service.send(server, arrayOf(message))
          true
        }
        .getOrDefault(false)
  }
}
