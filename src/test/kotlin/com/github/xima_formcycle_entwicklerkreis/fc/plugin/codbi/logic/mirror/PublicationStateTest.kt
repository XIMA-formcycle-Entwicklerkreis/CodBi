package com.github.xima_formcycle_entwicklerkreis.fc.plugin.codbi.logic.mirror

import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

/**
 * Pins the `PUBLISHED_ONLY` decision. Agreed definition of "publicly available":
 *
 * ```
 * active version exists  AND  Freigabe-Status == FREIGEGEBEN  AND  project online
 *                        AND  assigned to at least one ACTIVE frontend server
 * ```
 *
 * Every part is required — a form that merely has an active version (FORMCYCLE keeps one for
 * drafts) or that is only reachable on the master is NOT public.
 */
class PublicationStateTest {

  private fun state(
      hasActiveVersion: Boolean = true,
      freigabeStatus: String = "FREIGEGEBEN",
      online: Boolean = true,
      assigned: Boolean = true,
  ) = MirrorFormAccess.PublicationState(hasActiveVersion, freigabeStatus, online, assigned)

  @Test
  fun `all four conditions make a form public`() {
    assertTrue(state().published)
  }

  @Test
  fun `a missing active version is not public`() {
    assertFalse(state(hasActiveVersion = false).published)
  }

  @Test
  fun `an offline project is not public`() {
    assertFalse(state(online = false).published)
  }

  @Test
  fun `a form without an active frontend-server assignment is not public`() {
    assertFalse(state(assigned = false).published)
  }

  @Test
  fun `only the released status counts as public`() {
    for (status in
        listOf(
            "NICHT_FREIGEGEBEN",
            "FREIGABE_BEANTRAGT",
            "FREIGABE_GENEHMIGT",
            "FREIGABE_ABGELEHNT",
            "FREIGABE_ERNEUT_BEANTRAGT",
            "",
            "-",
            "SOMETHING_NEW")) {
      assertFalse(state(freigabeStatus = status).published, "must not be public: '$status'")
    }
    // Case-insensitive on the single accepted value.
    assertTrue(state(freigabeStatus = "freigegeben").published)
    assertTrue(state(freigabeStatus = " FREIGEGEBEN ").published)
  }
}
