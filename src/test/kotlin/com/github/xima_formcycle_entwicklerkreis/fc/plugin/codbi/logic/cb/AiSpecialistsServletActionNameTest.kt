package com.github.xima_formcycle_entwicklerkreis.fc.plugin.codbi.logic.cb

import de.xima.fc.interfaces.plugin.param.servlet.IPluginServletActionParams
import io.mockk.every
import io.mockk.mockk
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Test

/**
 * Regression tests for the specialist-name resolution.
 *
 * The servlet action is routed by the query parameter `name=CodBi_AiSpecialists`
 * (`plugin?name=CodBi_AiSpecialists`), so a form field that was also called `name` collided with it
 * and the query value could win. The page now posts `specName`; these tests pin that the entered
 * name (and never the servlet action name) is resolved.
 */
class AiSpecialistsServletActionNameTest {

  private val action = AiSpecialistsServletAction()

  private fun params(values: Map<String, List<String>>): IPluginServletActionParams =
      mockk<IPluginServletActionParams> { every { requestParameters } returns values }

  @Test
  fun `prefers specName over the routing name parameter`() {
    val name =
        action.requestedSpecialistName(
            params(
                mapOf(
                    "specName" to listOf("Zoo"),
                    "name" to listOf(AiSpecialistsServletAction.SERVLET_ACTION_NAME))))

    assertEquals("Zoo", name)
  }

  @Test
  fun `ignores the routing value when only name is posted`() {
    val name =
        action.requestedSpecialistName(
            params(
                mapOf(
                    "name" to
                        listOf(AiSpecialistsServletAction.SERVLET_ACTION_NAME, "Zoo"))))

    assertEquals("Zoo", name)
  }

  @Test
  fun `returns null when only the routing value is present`() {
    val name =
        action.requestedSpecialistName(
            params(mapOf("name" to listOf(AiSpecialistsServletAction.SERVLET_ACTION_NAME))))

    assertNull(name)
  }

  @Test
  fun `trims surrounding whitespace`() {
    val name = action.requestedSpecialistName(params(mapOf("specName" to listOf("  Zoo  "))))

    assertEquals("Zoo", name)
  }

  @Test
  fun `accepts a specName equal to the routing value`() {
    val name =
        action.requestedSpecialistName(
            params(mapOf("specName" to listOf(AiSpecialistsServletAction.SERVLET_ACTION_NAME))))

    assertEquals(AiSpecialistsServletAction.SERVLET_ACTION_NAME, name)
  }

  @Test
  fun `returns null when no name parameter exists`() {
    assertNull(action.requestedSpecialistName(params(emptyMap())))
  }
}
