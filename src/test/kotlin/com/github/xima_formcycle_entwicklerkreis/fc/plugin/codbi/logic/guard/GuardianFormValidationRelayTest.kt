package com.github.xima_formcycle_entwicklerkreis.fc.plugin.codbi.logic.guard

import java.util.UUID
import java.util.concurrent.atomic.AtomicInteger
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

/**
 * Tests the **master verification relay** of [GuardianFormValidation].
 *
 * A frontend that cannot reach the proof vendor (DMZ without egress) used to reject every submission
 * with [EGuardianErrorCode.GUA_6] — reported as "the form loads very long and ends on a white page on
 * the frontend, while the same form works from the master". A transport error must therefore be
 * re-checked once via the master, whose verdict replaces it; a verification that actually ran and
 * rejected must never be relayed.
 *
 * `isFrontendServer()` is false in a unit test, so these tests exercise the *fallback* branch (local
 * call first, relay only on GUA_6); the relay-first branch is covered by the frontend integration
 * run.
 */
class GuardianFormValidationRelayTest {

  private val configured =
      GuardianCredentials(
          siteKey = "sitekey",
          secret = "secret",
          endpoint = GuardianEndpoint.GLOBAL,
          version = GuardianVersion.V2,
          scope = CodbiFormProtectionScope.ALL_FORMS,
          corner = GuardianCorner.BOTTOM_RIGHT)

  private fun token(): String = "token-${UUID.randomUUID()}"

  @Test
  fun `a transport error is rescued by an accepting master relay`() {
    val relayCalls = AtomicInteger()
    val validation =
        GuardianFormValidation(
            relay = { _, _ ->
              relayCalls.incrementAndGet()
              GuardianVerdict.accepted()
            },
            verifier = { _, _ -> GuardianVerdict.rejected(EGuardianErrorCode.GUA_6) })

    assertTrue(
        validation.evaluate(
            protected = true,
            credentials = configured,
            localNodePresent = false,
            token = token(),
            clientId = 7L))
    assertTrue(relayCalls.get() == 1, "the relay must be consulted exactly once")
  }

  @Test
  fun `a rejecting master relay keeps the submission blocked with its code`() {
    val validation =
        GuardianFormValidation(
            relay = { _, _ -> GuardianVerdict.rejected(EGuardianErrorCode.GUA_4) },
            verifier = { _, _ -> GuardianVerdict.rejected(EGuardianErrorCode.GUA_6) })

    assertFalse(
        validation.evaluate(
            protected = true,
            credentials = configured,
            localNodePresent = false,
            token = token(),
            clientId = 7L))
  }

  @Test
  fun `an unavailable relay keeps the transport rejection (fail closed)`() {
    val validation =
        GuardianFormValidation(
            relay = { _, _ -> null },
            verifier = { _, _ -> GuardianVerdict.rejected(EGuardianErrorCode.GUA_6) })

    assertFalse(
        validation.evaluate(
            protected = true,
            credentials = configured,
            localNodePresent = false,
            token = token(),
            clientId = 7L))
  }

  @Test
  fun `a genuine rejection is never relayed`() {
    val relayCalls = AtomicInteger()
    val validation =
        GuardianFormValidation(
            relay = { _, _ ->
              relayCalls.incrementAndGet()
              GuardianVerdict.accepted()
            },
            verifier = { _, _ -> GuardianVerdict.rejected(EGuardianErrorCode.GUA_2) })

    assertFalse(
        validation.evaluate(
            protected = true,
            credentials = configured,
            localNodePresent = false,
            token = token(),
            clientId = 7L))
    assertTrue(relayCalls.get() == 0, "a real rejection must not reach the master relay")
  }

  @Test
  fun `an accepted proof never relays`() {
    val relayCalls = AtomicInteger()
    val validation =
        GuardianFormValidation(
            relay = { _, _ ->
              relayCalls.incrementAndGet()
              GuardianVerdict.accepted()
            },
            verifier = { _, _ -> GuardianVerdict.accepted() })

    assertTrue(
        validation.evaluate(
            protected = true,
            credentials = configured,
            localNodePresent = false,
            token = token(),
            clientId = 7L))
    assertTrue(relayCalls.get() == 0)
  }
}
