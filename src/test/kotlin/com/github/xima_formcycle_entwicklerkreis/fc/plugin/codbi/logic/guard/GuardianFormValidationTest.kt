package com.github.xima_formcycle_entwicklerkreis.fc.plugin.codbi.logic.guard

import java.util.UUID
import java.util.concurrent.atomic.AtomicInteger
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

/**
 * Tests the pure "always-on" submission decision of [GuardianFormValidation].
 *
 * The vendor HTTP round-trip is replaced by an injected verifier, so these tests assert exactly
 * *when* a protected submission is verified and aborted.
 */
class GuardianFormValidationTest {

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
  fun `unprotected form continues without verifying`() {
    val calls = AtomicInteger()
    val validation =
        GuardianFormValidation { _, _ ->
          calls.incrementAndGet()
          GuardianVerdict.accepted()
        }

    assertTrue(
        validation.evaluate(
            protected = false,
            credentials = configured,
            localNodePresent = false,
            token = token()))
    assertTrue(calls.get() == 0)
  }

  @Test
  fun `unconfigured deployment continues without verifying`() {
    val calls = AtomicInteger()
    val validation =
        GuardianFormValidation { _, _ ->
          calls.incrementAndGet()
          GuardianVerdict.accepted()
        }

    assertTrue(
        validation.evaluate(
            protected = true,
            credentials = GuardianCredentials.unconfigured(),
            localNodePresent = false,
            token = token()))
    assertTrue(calls.get() == 0)
  }

  @Test
  fun `accepted token continues`() {
    val validation = GuardianFormValidation { _, _ -> GuardianVerdict.accepted() }

    assertTrue(
        validation.evaluate(
            protected = true,
            credentials = configured,
            localNodePresent = false,
            token = token()))
  }

  @Test
  fun `missing or rejected token aborts`() {
    val validation = GuardianFormValidation { _, _ ->
      GuardianVerdict.rejected(EGuardianErrorCode.GUA_2)
    }

    assertFalse(
        validation.evaluate(
            protected = true,
            credentials = configured,
            localNodePresent = false,
            token = ""))
  }

  @Test
  fun `local guardian node delegates verification`() {
    val calls = AtomicInteger()
    val validation =
        GuardianFormValidation { _, _ ->
          calls.incrementAndGet()
          GuardianVerdict.accepted()
        }

    assertTrue(
        validation.evaluate(
            protected = true,
            credentials = configured,
            localNodePresent = true,
            token = token()))
    assertTrue(calls.get() == 0)
  }

  @Test
  fun `an accepted token is not verified twice (single-use proof)`() {
    val calls = AtomicInteger()
    val validation =
        GuardianFormValidation { _, _ ->
          calls.incrementAndGet()
          GuardianVerdict.accepted()
        }
    val proof = token()

    assertTrue(
        validation.evaluate(
            protected = true, credentials = configured, localNodePresent = false, token = proof))
    assertTrue(
        validation.evaluate(
            protected = true, credentials = configured, localNodePresent = false, token = proof))

    assertTrue(calls.get() == 1)
  }

  @Test
  fun `a rejected token is not cached and is verified again`() {
    val calls = AtomicInteger()
    val validation =
        GuardianFormValidation { _, _ ->
          calls.incrementAndGet()
          GuardianVerdict.rejected(EGuardianErrorCode.GUA_2)
        }
    val proof = token()

    assertFalse(
        validation.evaluate(
            protected = true, credentials = configured, localNodePresent = false, token = proof))
    assertFalse(
        validation.evaluate(
            protected = true, credentials = configured, localNodePresent = false, token = proof))

    assertTrue(calls.get() == 2)
  }
}
