package com.github.xima_formcycle_entwicklerkreis.fc.plugin.codbi.logic.guard

import com.google.gson.JsonObject
import com.google.gson.JsonParser
import java.net.HttpURLConnection
import java.net.URI
import java.nio.charset.StandardCharsets.UTF_8
import org.slf4j.LoggerFactory

/**
 * Server-side verification of a submitted anti-bot [GuardianProof].
 *
 * This is the ONLY component that talks to the proof vendor. It keeps the vendor protocol fully
 * internal: the public surface accepts/returns only neutrally-named CodBi types
 * ([GuardianCredentials], [GuardianProof], [GuardianVerdict]) so no third-party vendor name ever
 * appears in the CodBi API. Parsing, endpoint selection and error mapping are decoupled behind
 * injectable seams so the wired HTTP call and the mapping logic can be unit-tested independently.
 *
 * The wire format differs per protocol version (verified against the vendor's reference plugin):
 *
 * - **V2** (`/api/v2/captcha/siteverify`): JSON body `{"response": token, "sitekey": key}` and the
 *   secret is sent as the **`X-API-Key` header** (NOT as a body field).
 * - **V1** (`/api/v1/siteverify`): JSON body `{"solution": token, "secret": secret, "sitekey": key}`.
 *
 * Security: verification is ALWAYS performed here server-side and NEVER trusted from the client. A
 * freshly-submitted proof is sent to the vendor once; a non-configured deployment rejects with
 * [EGuardianErrorCode.GUA_7] (the guardian is effectively disabled, which is a safe-by-default
 * rejection rather than an open gate).
 *
 * @param transport Performs the raw HTTP round-trip. Overridable for tests.
 * @since 1.1.0
 */
class GuardianVerifyService(
    private val transport: Transport = Transport.Http,
) {

  /**
   * Abstraction over the raw HTTP POST so tests can stub the vendor response without a network.
   */
  fun interface Transport {
    /**
     * POSTs [body] with the given [contentType] and [headers] to [url] and returns the response
     * body (also for non-2xx JSON error responses), or `null` when no response could be read.
     */
    fun post(url: String, body: String, contentType: String, headers: Map<String, String>): String?

    /** Default implementation using [HttpURLConnection]. */
    companion object {
      @JvmStatic
      val Http: Transport =
          Transport { url, body, contentType, headers ->
            val connection = URI(url).toURL().openConnection() as HttpURLConnection
            try {
              connection.requestMethod = "POST"
              connection.connectTimeout = CONNECT_TIMEOUT_MS
              connection.readTimeout = READ_TIMEOUT_MS
              connection.doOutput = true
              connection.setRequestProperty("Content-Type", contentType)
              connection.setRequestProperty("Accept", "application/json")
              for ((name, value) in headers) {
                connection.setRequestProperty(name, value)
              }
              connection.outputStream.use { it.write(body.toByteArray(UTF_8)) }

              val status = connection.responseCode
              val stream = if (status in 200..299) connection.inputStream else connection.errorStream
              val responseText = stream?.bufferedReader(UTF_8)?.use { it.readText() }
              if (status !in 200..299) {
                // Keep the vendor's JSON error body: it carries the precise reason (e.g.
                // `sitekey_secret_mismatch`) and lets parseVerdict map a specific error code.
                log.warn(
                    "Guardian verification returned HTTP {} body={}",
                    status,
                    responseText?.take(MAX_LOG_BODY_CHARS))
              }
              responseText
            } finally {
              connection.disconnect()
            }
          }

      /**
       * Deliberately short: a verification happens **inside the form request**, so these timeouts are
       * the worst case a visitor waits (and a master serving a frontend over Simon is blocked for).
       * The vendor normally answers in well under a second; 10 s + 10 s made one broken route look
       * like a hanging form ("loads very long, then a white page") and starved concurrent Simon calls.
       */
      private const val CONNECT_TIMEOUT_MS: Int = 4_000
      private const val READ_TIMEOUT_MS: Int = 6_000
      private const val MAX_LOG_BODY_CHARS: Int = 500
      private val log = LoggerFactory.getLogger(GuardianVerifyService::class.java)
    }
  }

  /** Version-specific vendor request (body + transport metadata). */
  internal data class VendorRequest(
      val body: String,
      val contentType: String,
      val headers: Map<String, String>,
  )

  /**
   * Verifies a submitted [proof].
   *
   * @return [GuardianVerdict.accepted] when the vendor accepted the proof, a negative verdict with
   *   a neutral [EGuardianErrorCode] otherwise. Never throws for ordinary verification outcomes; a
   *   transport/parse failure is mapped to [EGuardianErrorCode.GUA_6].
   */
  fun verify(credentials: GuardianCredentials, proof: GuardianProof): GuardianVerdict {
    if (!credentials.isConfigured) return GuardianVerdict.rejected(EGuardianErrorCode.GUA_7)
    if (proof.isEmpty) return GuardianVerdict.rejected(EGuardianErrorCode.GUA_2)

    val endpointUrl = endpointUrl(credentials.endpoint, credentials.version)
    val request = buildRequest(credentials, proof.response)

    return when (
        val responseBody =
            runCatching {
                  transport.post(endpointUrl, request.body, request.contentType, request.headers)
                }
                .getOrNull()
    ) {
      null -> GuardianVerdict.rejected(EGuardianErrorCode.GUA_6)
      else -> parseVerdict(responseBody)
    }
  }

  /**
   * Resolves the vendor verification URL for the given [endpoint] and [version].
   *
   * The paths differ per protocol version (and V1 uses different hosts than V2), matching the
   * vendor's published endpoints:
   *
   * - V1 global: `https://api.friendlycaptcha.com/api/v1/siteverify`
   * - V1 EU:     `https://eu-api.friendlycaptcha.com/api/v1/siteverify`
   * - V2 global: `https://global.frcapi.com/api/v2/captcha/siteverify`
   * - V2 EU:     `https://eu.frcapi.com/api/v2/captcha/siteverify`
   *
   * Note the `/captcha/` segment in the V2 path — omitting it makes the endpoint answer HTTP 404.
   */
  internal fun endpointUrl(endpoint: GuardianEndpoint, version: GuardianVersion): String =
      when (version) {
        GuardianVersion.V1 ->
            when (endpoint) {
              GuardianEndpoint.GLOBAL -> "https://api.friendlycaptcha.com/api/v1/siteverify"
              GuardianEndpoint.EU -> "https://eu-api.friendlycaptcha.com/api/v1/siteverify"
            }
        GuardianVersion.V2 ->
            when (endpoint) {
              GuardianEndpoint.GLOBAL -> "https://global.frcapi.com/api/v2/captcha/siteverify"
              GuardianEndpoint.EU -> "https://eu.frcapi.com/api/v2/captcha/siteverify"
            }
      }

  /**
   * Builds the version-specific vendor request.
   *
   * V2 authenticates with the `X-API-Key` header and sends `response`/`sitekey` as JSON; sending
   * `secret` in a form body (or omitting the header) yields HTTP 401 from the vendor.
   */
  internal fun buildRequest(credentials: GuardianCredentials, response: String): VendorRequest =
      when (credentials.version) {
        GuardianVersion.V2 -> {
          val json =
              JsonObject().apply {
                addProperty("response", response)
                addProperty("sitekey", credentials.siteKey)
              }
          VendorRequest(
              body = json.toString(),
              contentType = "application/json",
              headers = mapOf("X-API-Key" to credentials.secret))
        }
        GuardianVersion.V1 -> {
          val json =
              JsonObject().apply {
                addProperty("solution", response)
                addProperty("secret", credentials.secret)
                addProperty("sitekey", credentials.siteKey)
              }
          VendorRequest(body = json.toString(), contentType = "application/json", headers = emptyMap())
        }
      }

  /** Parses the vendor JSON response into a neutral [GuardianVerdict]. */
  internal fun parseVerdict(json: String): GuardianVerdict {
    val root = runCatching { JsonParser.parseString(json).asJsonObject }.getOrNull()
        ?: return GuardianVerdict.rejected(EGuardianErrorCode.GUA_6)

    val success = root.successFlag()
    if (success) return GuardianVerdict.accepted()

    val error = mapErrors(root.errorStrings())
    if (error != null) return GuardianVerdict.rejected(error)
    // Verdict said "not ok" but carried no recognisable error → assume stale/invalid payload.
    return GuardianVerdict.rejected(EGuardianErrorCode.GUA_2)
  }

  /**
   * Maps the vendor's raw error strings to the neutral [EGuardianErrorCode] set. Returns `null`
   * when none of the raw codes is recognisable.
   */
  internal fun mapErrors(rawErrors: List<String>): EGuardianErrorCode? {
    for (raw in rawErrors) {
      when (raw) {
        "bad_request" -> return EGuardianErrorCode.GUA_1
        // V1 array codes AND V2 `error.error_code` values.
        "missing_input", "bad_response", "response_invalid" -> return EGuardianErrorCode.GUA_2
        "sitekey_missing", "sitekey_secret_mismatch", "sitekey_invalid" ->
            return EGuardianErrorCode.GUA_3
        "secret_missing", "sitekey_or_secret_missing", "invalid_api_key", "unauthorized" ->
            return EGuardianErrorCode.GUA_7
        "timeout_or_duplicate", "response_timeout", "response_duplicate", "response_expired" ->
            return EGuardianErrorCode.GUA_5
      }
    }
    return null
  }

  private fun JsonObject.successFlag(): Boolean =
      runCatching { get("success")?.asBoolean ?: false }.getOrElse { false }

  /**
   * Collects the vendor's error identifiers from BOTH response shapes:
   *
   * - V1/legacy: `{"success":false,"errors":["bad_response"]}` (array of strings)
   * - V2:        `{"success":false,"error":{"error_code":"response_invalid","detail":"…"}}`
   */
  private fun JsonObject.errorStrings(): List<String> {
    val codes = mutableListOf<String>()
    runCatching { getAsJsonArray("errors") }.getOrNull()
        ?.mapNotNullTo(codes) { it?.asString }
    runCatching { getAsJsonObject("error")?.get("error_code")?.asString }
        .getOrNull()
        ?.let { codes.add(it) }
    return codes
  }

  private companion object {
    private val log = LoggerFactory.getLogger(GuardianVerifyService::class.java)
  }
}
