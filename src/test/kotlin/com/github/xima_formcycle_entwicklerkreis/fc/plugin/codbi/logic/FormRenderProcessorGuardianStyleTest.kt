package com.github.xima_formcycle_entwicklerkreis.fc.plugin.codbi.logic

import com.github.xima_formcycle_entwicklerkreis.fc.plugin.codbi.logic.guard.GuardianCredentials
import com.hp.gagawa.java.elements.Div
import de.xima.fc.form.common.models.IXFormRenderConfig
import io.mockk.every
import io.mockk.mockk
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

/**
 * Regression test for a real deployment bug: the Guardian container's styling used to live in the
 * code-library bundle (`codbi.css`), which is injected only when the form's CodBi switch is ON - so
 * a protected form with CodBi switched OFF received the widget container without any stylesheet and
 * the widget appeared to be missing (unstyled, in the normal document flow, no fixed corner).
 *
 * The guard stylesheet must therefore be emitted by [FormRenderProcessor.insertGuardianWidget]
 * itself, i.e. **independently of the code library**.
 */
class FormRenderProcessorGuardianStyleTest {

  private fun render(): String {
    val form = Div()
    val renderConfig =
        mockk<IXFormRenderConfig> {
          // Render inline so no resource URL has to be built (the descriptors are empty in tests).
          every { isForceInline } returns true
          every { isFormOnly } returns true
        }
    val processor = FormRenderProcessor(renderConfig, null, form)
    processor.insertGuardianWidget(GuardianCredentials.unconfigured())
    return processor.renderedFormMarkup()
  }

  @Test
  fun `container, guard stylesheet and bootstrap are rendered together`() {
    val markup = render()

    assertTrue(
        markup.contains("data-cb-guard=\"true\""),
        "the guardian container must be rendered: $markup")
    assertTrue(
        markup.contains("id=\"codbi-guard-style\""),
        "the guard stylesheet must ship with the widget (not with the code library): $markup")
    assertTrue(
        markup.contains("id=\"codbi-guard-init\""),
        "the guard bootstrap script must be rendered: $markup")
  }

  @Test
  fun `guard stylesheet is emitted only once`() {
    val form = Div()
    val renderConfig =
        mockk<IXFormRenderConfig> {
          every { isForceInline } returns true
          every { isFormOnly } returns true
        }
    val processor = FormRenderProcessor(renderConfig, null, form)

    processor.insertGuardianWidget(GuardianCredentials.unconfigured())
    processor.insertGuardianWidget(GuardianCredentials.unconfigured())

    val occurrences =
        Regex("id=\"codbi-guard-style\"").findAll(processor.renderedFormMarkup()).count()
    assertTrue(occurrences == 1, "expected exactly one guard stylesheet, found $occurrences")
  }
}
