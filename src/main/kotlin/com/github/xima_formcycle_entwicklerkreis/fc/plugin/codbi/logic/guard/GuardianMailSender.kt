package com.github.xima_formcycle_entwicklerkreis.fc.plugin.codbi.logic.guard

import de.xima.fc.mail.EmailAddress
import de.xima.fc.mail.KnownMailServerIdentifier
import de.xima.fc.mail.MailMessageBody
import de.xima.fc.mail.MailMessageData
import de.xima.fc.mail.MailMessageSender
import de.xima.fc.mail.MailService
import javax.enterprise.inject.spi.CDI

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
