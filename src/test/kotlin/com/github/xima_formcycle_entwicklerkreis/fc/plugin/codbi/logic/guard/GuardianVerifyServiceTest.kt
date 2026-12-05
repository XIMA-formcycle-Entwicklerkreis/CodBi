package com.github.xima_formcycle_entwicklerkreis.fc.plugin.codbi.logic.guard

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

/**
 * Tests the server-side [GuardianVerifyService]: the neutral verdict/error mapping plus the
 * injectable HTTP [GuardianVerifyService.Transport] seam, so the vendor protocol and the wiring can
 * be verified without a network.
 *
 * @since 1.1.0
 */
class GuardianVerifyServiceTest {

  private fun credentials(
      siteKey: String = "site-key-1",
      secret: String = "secret-1",
      endpoint: GuardianEndpoint = GuardianEndpoint.EU,
      version: GuardianVersion = GuardianVersion.V2,
      corner: GuardianCorner = GuardianCorner.BOTTOM_RIGHT,
  ): GuardianCredentials =
      GuardianCredentials(
          siteKey = siteKey,
          secret = secret,
          endpoint = endpoint,
          version = version,
          scope = CodbiFormProtectionScope.ALL_FORMS,
          corner = corner,
      )

  // --- Verification short-circuits (no transport call) ---

  @Test
  fun `unconfigured credentials reject with GUA-7 without calling the vendor`() {
    var transportCalled = false
    val service =
        GuardianVerifyService(
            GuardianVerifyService.Transport { _, _, _, _ ->
              transportCalled = true
              "{}"
            })
    val verdict = service.verify(GuardianCredentials.unconfigured(), GuardianProof("proof"))

    assertFalse(verdict.ok)
    assertEquals(EGuardianErrorCode.GUA_7, verdict.error)
    assertFalse(transportCalled, "no HTTP call must happen when the deployment is unconfigured")
  }

  @Test
  fun `empty proof is rejected with GUA-2 before any HTTP call`() {
    var transportCalled = false
    val service =
        GuardianVerifyService(
            GuardianVerifyService.Transport { _, _, _, _ ->
              transportCalled = true
              "{\"success\":true}"
            })

    val verdict = service.verify(credentials(), GuardianProof.empty())

    assertFalse(verdict.ok)
    assertEquals(EGuardianErrorCode.GUA_2, verdict.error)
    assertFalse(transportCalled, "an empty payload must short-circuit")
  }

  @Test
  fun `unconfigured credentials honour the given scope placeholders`() {
    val un = GuardianCredentials.unconfigured(scope = CodbiFormProtectionScope.PUBLISHED_ONLY)
    assertEquals(CodbiFormProtectionScope.PUBLISHED_ONLY, un.scope)
    assertEquals(GuardianEndpoint.GLOBAL, un.endpoint)
    assertEquals(GuardianVersion.V2, un.version)
  }

  // --- Transport routing ---

  @Test
  fun `accepted verdict is returned when the vendor replies success`() {
    var capturedUrl: String? = null
    var capturedBody: String? = null
    var capturedContentType: String? = null
    var capturedHeaders: Map<String, String>? = null
    val service =
        GuardianVerifyService(
            GuardianVerifyService.Transport { url, body, contentType, headers ->
              capturedUrl = url
              capturedBody = body
              capturedContentType = contentType
              capturedHeaders = headers
              "{\"success\":true}"
            })

    val verdict = service.verify(credentials(), GuardianProof("my-proof"))

    assertTrue(verdict.ok)
    assertNull(verdict.error)
    assertNotNull(capturedUrl, "the transport must have been invoked")
    assertEquals("application/json", capturedContentType)
    assertTrue(capturedBody!!.contains("\"response\":\"my-proof\""))
    assertEquals("secret-1", capturedHeaders!!["X-API-Key"])
  }

  @Test
  fun `a non-success HTTP response maps to GUA-6`() {
    val service = GuardianVerifyService(GuardianVerifyService.Transport { _, _, _, _ -> null })
    val verdict = service.verify(credentials(), GuardianProof("proof"))

    assertFalse(verdict.ok)
    assertEquals(EGuardianErrorCode.GUA_6, verdict.error)
  }

  @Test
  fun `a transport exception maps to GUA-6 and does not propagate`() {
    val service =
        GuardianVerifyService(GuardianVerifyService.Transport { _, _, _, _ ->
          throw RuntimeException("vendor unreachable")
        })
    val verdict = service.verify(credentials(), GuardianProof("proof"))

    assertFalse(verdict.ok)
    assertEquals(EGuardianErrorCode.GUA_6, verdict.error)
  }

  // --- Endpoint / body building ---

  @Test
  fun `endpoint url reflects the region and version`() {
    val service = GuardianVerifyService()
    // V2 paths carry the `/captcha/` segment (omitting it returns HTTP 404).
    assertEquals(
        "https://global.frcapi.com/api/v2/captcha/siteverify",
        service.endpointUrl(GuardianEndpoint.GLOBAL, GuardianVersion.V2))
    assertEquals(
        "https://eu.frcapi.com/api/v2/captcha/siteverify",
        service.endpointUrl(GuardianEndpoint.EU, GuardianVersion.V2))
    // V1 still uses the friendlycaptcha.com hosts.
    assertEquals(
        "https://api.friendlycaptcha.com/api/v1/siteverify",
        service.endpointUrl(GuardianEndpoint.GLOBAL, GuardianVersion.V1))
    assertEquals(
        "https://eu-api.friendlycaptcha.com/api/v1/siteverify",
        service.endpointUrl(GuardianEndpoint.EU, GuardianVersion.V1))
  }

  @Test
  fun `v2 request authenticates via the X-API-Key header and sends response plus sitekey as json`() {
    val service = GuardianVerifyService()
    val request = service.buildRequest(credentials(version = GuardianVersion.V2), "r%c")

    assertEquals("application/json", request.contentType)
    assertEquals("secret-1", request.headers["X-API-Key"])
    assertTrue(request.body.contains("\"response\":\"r%c\""))
    assertTrue(request.body.contains("\"sitekey\":\"site-key-1\""))
    // The secret must NOT be leaked into the body for v2.
    assertFalse(request.body.contains("secret-1"))
  }

  @Test
  fun `v1 request carries solution secret and sitekey in the json body`() {
    val service = GuardianVerifyService()
    val request = service.buildRequest(credentials(version = GuardianVersion.V1), "r%c")

    assertEquals("application/json", request.contentType)
    assertTrue(request.headers.isEmpty())
    assertTrue(request.body.contains("\"solution\":\"r%c\""))
    assertTrue(request.body.contains("\"secret\":\"secret-1\""))
    assertTrue(request.body.contains("\"sitekey\":\"site-key-1\""))
  }

  // --- Verdict parsing / error mapping ---

  @Test
  fun `parse verdict accepts a success response`() {
    val service = GuardianVerifyService()
    val verdict = service.parseVerdict("{\"success\":true}")
    assertTrue(verdict.ok)
    assertNull(verdict.error)
  }

  @Test
  fun `parse verdict rejects malformed json with GUA-6`() {
    val service = GuardianVerifyService()
    val verdict = service.parseVerdict("not-json{{{")
    assertFalse(verdict.ok)
    assertEquals(EGuardianErrorCode.GUA_6, verdict.error)
  }

  @Test
  fun `parse verdict rejects a success flag that is not boolean`() {
    val service = GuardianVerifyService()
    val verdict = service.parseVerdict("{\"success\":\"yes\"}")
    assertFalse(verdict.ok)
    // no recognisable error → GUA_2
    assertEquals(EGuardianErrorCode.GUA_2, verdict.error)
  }

  @Test
  fun `parse verdict maps a known vendor error`() {
    val service = GuardianVerifyService()
    val verdict =
        service.parseVerdict("{\"success\":false,\"errors\":[\"timeout_or_duplicate\"]}")
    assertFalse(verdict.ok)
    assertEquals(EGuardianErrorCode.GUA_5, verdict.error)
  }

  @Test
  fun `parse verdict maps the v2 error object shape`() {
    val service = GuardianVerifyService()
    val verdict =
        service.parseVerdict(
            "{\"success\":false,\"error\":{\"error_code\":\"response_invalid\",\"detail\":\"[40501]\"}}")
    assertFalse(verdict.ok)
    assertEquals(EGuardianErrorCode.GUA_2, verdict.error)
  }

  @Test
  fun `parse verdict maps v2 auth errors to GUA-7`() {
    val service = GuardianVerifyService()
    val verdict =
        service.parseVerdict(
            "{\"success\":false,\"error\":{\"error_code\":\"invalid_api_key\"}}")
    assertFalse(verdict.ok)
    assertEquals(EGuardianErrorCode.GUA_7, verdict.error)
  }

  @Test
  fun `parse verdict falls back to GUA-2 for an unrecognised error list`() {
    val service = GuardianVerifyService()
    val verdict = service.parseVerdict("{\"success\":false,\"errors\":[\"some_unknown_code\"]}")
    assertFalse(verdict.ok)
    assertEquals(EGuardianErrorCode.GUA_2, verdict.error)
  }

  @Test
  fun `parse verdict with an absent success flag is rejected`() {
    val service = GuardianVerifyService()
    val verdict = service.parseVerdict("{}")
    assertFalse(verdict.ok)
    assertEquals(EGuardianErrorCode.GUA_2, verdict.error)
  }

  @Test
  fun `validate error maps type by type`() {
    val service = GuardianVerifyService()
    assertEquals(EGuardianErrorCode.GUA_1, service.mapErrors(listOf("bad_request")))
    assertEquals(EGuardianErrorCode.GUA_2, service.mapErrors(listOf("missing_input")))
    assertEquals(EGuardianErrorCode.GUA_2, service.mapErrors(listOf("bad_response")))
    assertEquals(EGuardianErrorCode.GUA_3, service.mapErrors(listOf("sitekey_secret_mismatch")))
    assertEquals(EGuardianErrorCode.GUA_7, service.mapErrors(listOf("secret_missing")))
    assertEquals(EGuardianErrorCode.GUA_5, service.mapErrors(listOf("timeout_or_duplicate")))
    assertNull(service.mapErrors(listOf("totally_unknown")))
    assertNull(service.mapErrors(emptyList()))
  }
}