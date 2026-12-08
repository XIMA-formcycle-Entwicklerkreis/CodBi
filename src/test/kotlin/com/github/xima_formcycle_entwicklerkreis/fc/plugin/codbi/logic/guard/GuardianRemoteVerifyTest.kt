package com.github.xima_formcycle_entwicklerkreis.fc.plugin.codbi.logic.guard

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

/**
 * Tests the response mapping of the master verification relay ([GuardianRemoteVerify]).
 *
 * The distinction between "the proof was rejected" and "this answer carries no verdict" is
 * security-relevant: only a neutral `GUA-x` code may block a submission, otherwise the frontend's
 * fallback would reject legitimate visitors (which is exactly the bug the relay fixes).
 */
class GuardianRemoteVerifyTest {

  @Test
  fun `an accepted relay answer is an accepting verdict`() {
    val verdict = GuardianRemoteVerify.parseRelayResponse("""{"ok":true,"error":""}""")

    assertEquals(true, verdict?.ok)
    assertNull(verdict?.error)
  }

  @Test
  fun `a neutral error code is a rejecting verdict`() {
    val verdict = GuardianRemoteVerify.parseRelayResponse("""{"ok":false,"error":"GUA-4"}""")

    assertEquals(false, verdict?.ok)
    assertEquals(EGuardianErrorCode.GUA_4, verdict?.error)
  }

  @Test
  fun `a transport-level endpoint answer is not a verdict`() {
    for (body in
        listOf(
            """{"ok":false,"error":"forbidden"}""",
            """{"ok":false,"error":"bad request"}""",
            """{"ok":false,"error":"unavailable"}""",
            """{"ok":false}""",
            """{}""",
            "not-json")) {
      assertNull(GuardianRemoteVerify.parseRelayResponse(body), "must not be a verdict: $body")
    }
  }

  @Test
  fun `a relay verdict without an accepted flag defaults to a rejection`() {
    val verdict = GuardianRemoteVerify.parseRelayResponse("""{"ok":"maybe","error":"GUA-6"}""")

    assertEquals(false, verdict?.ok)
    assertEquals(EGuardianErrorCode.GUA_6, verdict?.error)
  }

  @Test
  fun `no request origin is derived outside a faces request`() {
    // Unit tests run without a FacesContext: the helper must degrade to "" instead of throwing, so
    // the relay then falls back to a configured master URL (or is skipped).
    assertTrue(GuardianRemoteVerify.requestOriginBase().isEmpty())
  }
}
