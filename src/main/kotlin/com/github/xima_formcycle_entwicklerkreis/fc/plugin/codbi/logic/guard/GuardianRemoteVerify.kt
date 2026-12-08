package com.github.xima_formcycle_entwicklerkreis.fc.plugin.codbi.logic.guard

import com.google.gson.JsonParser
import de.xima.fc.api.APIProvider
import java.net.HttpURLConnection
import java.net.URI
import java.net.URLEncoder
import java.nio.charset.StandardCharsets.UTF_8
import org.slf4j.LoggerFactory

/**
 * Frontend-side client for the master's verification relay ([GuardianVerifyServletAction]).
 *
 * A FORMCYCLE frontend that handles a submission itself must verify the submitted proof. Frontends
 * usually sit in a DMZ **without internet egress**, so the direct call to the proof vendor fails
 * (transport error [EGuardianErrorCode.GUA_6]) — and the pre-process check then rejected every
 * submission: a long white page after the frontend's 10 s + 10 s connect/read timeouts, while the
 * very same form worked when it was loaded from the master. This client asks the instance that owns
 * the database instead.
 *
 * **No master URL is needed.** Exactly like the other plugin servlets the browser calls on a
 * frontend ([GuardianPublicConfigServletAction], the Local API Doc and the BayVIS endpoints), a
 * `plugin?name=…` request is executed by the instance that has the database — FORMCYCLE routes it.
 * This client therefore targets `<origin of the current request><context path>/plugin?name=…`, i.e.
 * the very route the browser uses for the widget configuration. A configured master URL
 * (`Guardian_MasterUrl` / system property `codbi.guardian.master.url`, see [GuardianRemoteSettings])
 * is only a *fallback* candidate for deployments where the frontend cannot reach its own public
 * origin (hairpin NAT, DNS split).
 *
 * Authentication uses FORMCYCLE's own frontend-server token (`fstoken`), so nothing has to be
 * configured on either side.
 *
 * Returns `null` when no relay could be made (`null` = "no verdict from here", which the caller
 * treats as the previous outcome). It never throws.
 *
 * @since 1.2.0
 */
object GuardianRemoteVerify {

  /**
   * Bounded like the direct verification: the relay is tried **inside the form request** (on a
   * frontend it is even the first attempt), so a slow master must not hold the visitor for long. The
   * relay is a LAN/TLS hop to a server that already answers the settings call, hence the shorter
   * read timeout compared to a public CDN endpoint.
   */
  private const val CONNECT_TIMEOUT_MS: Int = 4_000
  private const val READ_TIMEOUT_MS: Int = 8_000

  private val log = LoggerFactory.getLogger(GuardianRemoteVerify::class.java)
  private val skipLogged = java.util.concurrent.atomic.AtomicBoolean(false)

  /** `true` when this JVM is a FORMCYCLE frontend (the only server that may need the relay). */
  internal fun isFrontend(): Boolean =
      runCatching { APIProvider.SETTINGS.isFrontendServer() }.getOrDefault(false)

  /**
   * Asks the instance that owns the database for a verdict on [proof].
   *
   * @param clientId the mandant id the settings row is keyed by (may be `null`, in which case no
   *   relay is attempted — the credentials cannot be resolved without it).
   * @param proof the submitted, NOT yet accepted proof token.
   * @return the relayed verdict, or `null` when no relay could be made.
   */
  fun verify(clientId: Long?, proof: String): GuardianVerdict? {
    if (clientId == null || clientId <= 0L || proof.isBlank()) {
      return null
    }
    if (!isFrontend()) {
      // On a master the direct call IS the authoritative check; asking itself would be pointless.
      return null
    }
    val token = GuardianRemoteSettings.resolveToken(GuardianConfigProvider.current)
    if (token.isEmpty()) {
      logOnce(
          "[Guardian] verify relay not possible: no frontend-server token available on this server")
      return null
    }
    val bases = candidateBases()
    if (bases.isEmpty()) {
      logOnce(
          "[Guardian] verify relay not possible: neither the current request's origin nor a " +
              "configured master URL could be resolved (optional fallback: system property {} / " +
              "plugin property {})",
          GuardianRemoteSettings.MS_KEY_MASTER_URL,
          GuardianCredentialResolver.PROP_MASTER_URL)
      return null
    }
    for (base in bases) {
      log.info("[Guardian][diag] relaying proof verification to {} (client {})", base, clientId)
      val verdict =
          runCatching { request(base, token, clientId, proof) }
              .onFailure {
                log.warn("[Guardian] verify relay to {} failed: {}", base, it.message)
              }
              .getOrNull()
      if (verdict != null) {
        return verdict
      }
    }
    return null
  }

  /**
   * Bases to try, most likely first:
   * 1. the **origin + context path of the current request** — the plugin-servlet route the browser
   *    already uses, executed by the instance that owns the database (no configuration at all);
   * 2. a configured master URL ([GuardianRemoteSettings.resolveBase]), for frontends that cannot
   *    reach their own public origin.
   */
  private fun candidateBases(): List<String> =
      listOf(requestOriginBase(), GuardianRemoteSettings.resolveBase(GuardianConfigProvider.current))
          .map { it.trim().trimEnd('/') }
          .filter { it.isNotEmpty() }
          .distinct()

  /**
   * `scheme://host[:port]<contextPath>` of the **current Faces request**, or `""` outside a request.
   *
   * Only standard ports are omitted; everything is read reflectively from the request so the plugin
   * keeps no compile dependency on the servlet API (same approach as
   * [GuardianClientSupport]'s context-path lookup).
   */
  internal fun requestOriginBase(): String =
      runCatching {
            val facesContextClass = Class.forName("javax.faces.context.FacesContext")
            val current = facesContextClass.getMethod("getCurrentInstance").invoke(null)
                ?: return@runCatching ""
            val externalContext =
                facesContextClass.getMethod("getExternalContext").invoke(current)
                    ?: return@runCatching ""
            val contextPath =
                Class.forName("javax.faces.context.ExternalContext")
                    .getMethod("getRequestContextPath")
                    .invoke(externalContext) as? String
                    ?: ""
            val request =
                Class.forName("javax.faces.context.ExternalContext")
                    .getMethod("getRequest")
                    .invoke(externalContext)
                    ?: return@runCatching ""
            val scheme =
                runCatching { request.javaClass.getMethod("getScheme").invoke(request) as? String }
                    .getOrNull()
                    ?: "https"
            val serverName =
                runCatching {
                      request.javaClass.getMethod("getServerName").invoke(request) as? String
                    }
                    .getOrNull()
                    ?: return@runCatching ""
            val serverPort =
                runCatching {
                      (request.javaClass.getMethod("getServerPort").invoke(request) as? Number)?.toInt()
                    }
                    .getOrNull()
                    ?: -1
            val defaultPort =
                (scheme.equals("https", ignoreCase = true) && serverPort == 443) ||
                    (scheme.equals("http", ignoreCase = true) && serverPort == 80)
            val portPart =
                if (serverPort <= 0 || defaultPort) "" else ":$serverPort"
            "$scheme://$serverName$portPart${contextPath.trimEnd('/')}"
          }
          .getOrDefault("")

  /** POSTs the proof to the relay endpoint of [base] and maps the JSON answer to a verdict. */
  private fun request(
      base: String,
      token: String,
      clientId: Long,
      proof: String,
  ): GuardianVerdict? {
    val body =
        "client=$clientId" +
            "&proof=${URLEncoder.encode(proof, UTF_8.name())}" +
            "&token=${URLEncoder.encode(token, UTF_8.name())}"
    val url = "$base/plugin?name=${GuardianVerifyServletAction.SERVLET_ACTION_NAME}"
    val connection = URI(url).toURL().openConnection() as HttpURLConnection
    try {
      connection.requestMethod = "POST"
      connection.doOutput = true
      connection.connectTimeout = CONNECT_TIMEOUT_MS
      connection.readTimeout = READ_TIMEOUT_MS
      connection.setRequestProperty("Content-Type", "application/x-www-form-urlencoded")
      connection.setRequestProperty("Accept", "application/json")
      connection.outputStream.use { it.write(body.toByteArray(UTF_8)) }
      val status = connection.responseCode
      val stream = if (status in 200..299) connection.inputStream else connection.errorStream
      val responseText = stream?.bufferedReader(UTF_8)?.use { it.readText() }
      if (status !in 200..299 || responseText.isNullOrBlank()) {
        log.warn(
            "[Guardian] verify relay at {} answered HTTP {} for client {}",
            base,
            status,
            clientId)
        return null
      }
      return parseRelayResponse(responseText)
    } finally {
      connection.disconnect()
    }
  }

  /**
   * Maps a relay response body to a verdict — or to `null` when the answer carries **no verdict**.
   *
   * ONLY a neutral `GUA-x` code is a verdict. A transport-level answer of the endpoint itself
   * (`forbidden`, `bad request`, `unavailable` — e.g. the request was executed by an instance without
   * the database) must never be mistaken for "the proof was rejected", otherwise the fallback would
   * block a legitimate visitor. Internal for tests.
   */
  internal fun parseRelayResponse(responseText: String): GuardianVerdict? {
    val root = runCatching { JsonParser.parseString(responseText).asJsonObject }.getOrNull()
        ?: return null
    if (root.get("ok")?.takeUnless { it.isJsonNull }?.asBoolean == true) {
      return GuardianVerdict.accepted()
    }
    val error =
        EGuardianErrorCode.fromWire(root.get("error")?.takeUnless { it.isJsonNull }?.asString)
    if (error == null) {
      log.warn(
          "[Guardian] verify relay answered without a verdict: {}",
          root.get("error")?.takeUnless { it.isJsonNull }?.asString.orEmpty())
      return null
    }
    return GuardianVerdict.rejected(error)
  }

  private fun logOnce(message: String, vararg args: Any?) {
    if (skipLogged.compareAndSet(false, true)) {
      log.warn(message, *args)
    }
  }
}
