package com.github.xima_formcycle_entwicklerkreis.fc.plugin.codbi.logic.cb

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test

/**
 * Regression tests for the model TEXT of one workflow pass (`workflowPassContent`).
 *
 * Reported failure (5 attached images, "create a form out of it"): the workflow pass-2 answered
 * with a chat-completion ENVELOPE whose `content` was empty because the whole completion budget
 * went into the reasoning channel (35598 reasoning tokens, `finish_reason=stop`,
 * `completion_tokens_details. reasoning_tokens=35598`, no content). The envelope is VALID JSON, so
 * it passed every "is this well-formed?" guard, described no workflow task at all, and the run
 * aborted with the misleading "The AI did not return a workflow specification - it described form
 * elements instead of a workflow task".
 *
 * The pass text must therefore be the unwrapped `choices[0].message.content`, never the envelope.
 */
class WorkflowPassContentTest {

  private val assistant = AICodBiAssistant()

  private fun content(raw: String): String {
    val method =
        AICodBiAssistant::class
            .java
            .getDeclaredMethod("workflowPassContent", String::class.java)
            .apply { isAccessible = true }
    return method.invoke(assistant, raw) as String
  }

  @Test
  fun `a plain model answer is returned unchanged`() {
    val answer = """{"operations":[{"nodeType":"FC_EMAIL","taskName":"Mail senden"}]}"""
    assertEquals(answer, content(answer))
  }

  @Test
  fun `the content of a chat-completion envelope is unwrapped`() {
    val envelope =
        """{"id":"chatcmpl-1","object":"chat.completion","choices":[{"index":0,"finish_reason":"stop","message":{"role":"assistant","content":"{\"operations\":[]}"}}],"usage":{"total_tokens":42}}"""
    assertEquals("""{"operations":[]}""", content(envelope))
  }

  @Test
  fun `a reasoning-only envelope yields no text at all`() {
    // Observed shape: `message` carries ONLY `reasoning`, `content` is absent/empty.
    val envelope =
        """{"id":"chatcmpl-2","object":"chat.completion","choices":[{"index":0,"finish_reason":"stop","message":{"role":"assistant","reasoning":"Let me carefully analyze the attached documents …","content":""}}],"usage":{"completion_tokens":35598,"completion_tokens_details":{"reasoning_tokens":35598},"total_tokens":59599}}"""
    assertEquals("", content(envelope))
  }
}
