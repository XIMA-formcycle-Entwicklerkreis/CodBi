package com.github.xima_formcycle_entwicklerkreis.fc.plugin.codbi.logic.guard

import de.xima.fc.interfaces.form.IFormDataAdapter
import de.xima.fc.interfaces.form.IFormRequestContext
import de.xima.fc.interfaces.plugin.param.form.IPluginFormPreProcessParams
import io.mockk.every
import io.mockk.mockk
import io.mockk.verify
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

/**
 * End-to-end exercise of the **server-side** honeypot decision ([GuardianFormValidation.check]).
 *
 * The browser guard cannot be covered here; what is covered is the part that runs on the server when a
 * request actually arrives: the posted-value lookup, the signed manifest, the legacy prefix fallback
 * and the resulting block. FORMCYCLE's request context is mocked, so no database, no Faces request
 * and no network is involved.
 *
 * The fakes are deliberately "unresolved": no settings row, no project, no form properties. That is
 * the fail-closed path the production code is designed for — a filled decoy alone must block.
 */
class GuardianHoneypotServerSideTest {

  private val validation = GuardianFormValidation { _, _ -> GuardianVerdict.accepted() }

  /**
   * Runs the check as a **frontend** server. The "do not secure forms on master server" switch is ON
   * by default (and applies whenever no settings row can be resolved), so the enforcement path only
   * exists on the public side.
   */
  private fun checkOnFrontend(probe: Probe): GuardianFormValidation.SubmissionCheck =
      GuardianServerRole.withRole(isMaster = false) { validation.check(probe.params) }

  /** A mocked pre-process call whose raw request data is [posted]. */
  private class Probe(
      val params: IPluginFormPreProcessParams,
      val context: IFormRequestContext,
  )

  private fun probe(posted: Map<String, List<String>>): Probe {
    val formData = mockk<IFormDataAdapter>(relaxed = true)
    every { formData.requestDataMap } returns posted
    val context = mockk<IFormRequestContext>(relaxed = true)
    every { context.formData } returns formData
    // No form version / project: the Guardian settings cannot resolve, so the decision must fall back
    // to "a filled decoy is proof enough".
    every { context.formVersion } returns null
    every { context.projekt } returns null
    every { context.valueParameters } returns null
    every { context.parameterWrapper } returns null
    val params = mockk<IPluginFormPreProcessParams>(relaxed = true)
    every { params.formRequestContext } returns context
    every { params.userData } returns null
    return Probe(params, context)
  }

  private fun decoyPost(filledValue: String): Map<String, List<String>> {
    val names = HoneypotDecoys.generateNames(2)
    return mapOf(
        names[0] to listOf(filledValue),
        names[1] to listOf(""),
        HoneypotDecoys.manifestFieldName() to listOf(HoneypotDecoys.manifestFor(names)))
  }

  @Test
  fun `filled decoy next to a valid manifest blocks the submission`() {
    val probe = probe(decoyPost("bot-0"))

    val result = checkOnFrontend(probe)

    assertFalse(result.continueProcessing, "a filled decoy must abort the submission")
    verify { probe.context.setContinueProcessing(false) }
  }

  @Test
  fun `empty decoys continue`() {
    val probe = probe(decoyPost(""))

    assertTrue(checkOnFrontend(probe).continueProcessing)
  }

  @Test
  fun `legacy codbi-hp decoy is still detected without a manifest`() {
    // Pages rendered by an older plugin version name the decoys `codbi-hp-<index>` and carry no
    // manifest; those must keep working (cache/CDN, in-flight pages after an upgrade).
    val probe = probe(mapOf("codbi-hp-1" to listOf("bot")))

    assertFalse(checkOnFrontend(probe).continueProcessing)
  }

  @Test
  fun `tampered manifest does not turn a genuine field into a decoy`() {
    val manifest = HoneypotDecoys.manifestFor(HoneypotDecoys.generateNames(1))
    val tampered = manifest.replace("f_", "f_0")
    val probe = probe(
        mapOf(
            "email" to listOf("visitor@example.org"),
            HoneypotDecoys.manifestFieldName() to listOf(tampered)))

    assertTrue(checkOnFrontend(probe).continueProcessing)
  }

  @Test
  fun `on the master server the decoy is not enforced while the switch is on`() {
    val probe = probe(decoyPost("bot-0"))

    val result = GuardianServerRole.withRole(isMaster = true) { validation.check(probe.params) }

    assertTrue(result.continueProcessing, "'do not secure forms on master server' must skip it")
  }
}
