package com.github.xima_formcycle_entwicklerkreis.fc.plugin.codbi.logic

import com.hp.gagawa.java.elements.Div
import de.xima.fc.form.common.models.IXFormRenderConfig
import io.mockk.mockk
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

/**
 * Asserts the **rendered markup** of the honeypot decoys, i.e. what a bot actually sees in the page.
 *
 * Covers the anti-fingerprinting decisions: random field names, no `codbi-hp` class or name left in
 * the markup, the signed manifest, and the accessibility/autofill attributes. `IXFormRenderConfig` is
 * not touched by the injection path, so a relaxed mock is enough.
 */
class FormRenderProcessorHoneypotMarkupTest {

  private fun render(count: Int): String {
    val form = Div()
    val processor =
        FormRenderProcessor(mockk<IXFormRenderConfig>(relaxed = true), null, form)
    processor.insertHoneypotFields(count = count, reportUrl = "", projectId = null, formKey = "")
    return processor.renderedFormMarkup()
  }

  @Test
  fun `decoy names are random and no codbi-hp name or class is rendered`() {
    val markup = render(3)

    val names = Regex("name=\"(f_[0-9a-f]{12})\"").findAll(markup).map { it.groupValues[1] }.toList()
    assertEquals(3, names.size, "expected three randomly named decoys in: $markup")
    assertEquals(3, names.toSet().size, "decoy names must be unique")

    // The old fingerprint must be gone entirely: no field name, no wrapper class, no script id.
    assertFalse(markup.contains("codbi-hp"), "a codbi-hp identifier leaked into the markup")
  }

  @Test
  fun `signed manifest and hardened attributes are rendered`() {
    val markup = render(2)

    assertTrue(markup.contains("type=\"hidden\""), "the manifest input must be hidden")
    assertTrue(markup.contains("v1."), "the manifest value must carry the version marker")
    // Accessibility / autofill hardening of both the wrapper and the decoys.
    assertTrue(markup.contains("inert"), "the wrapper must be inert")
    assertTrue(markup.contains("aria-hidden=\"true\""))
    assertTrue(markup.contains("tabindex=\"-1\""))
    assertTrue(markup.contains("autocomplete=\"new-password\""))
    assertTrue(markup.contains("data-lpignore=\"true\""))
    // The bridge addresses the decoys by their generated names, not by a selector.
    assertTrue(markup.contains(".split(',')"), "the bridge must embed the generated name list")
  }
}
