package com.github.xima_formcycle_entwicklerkreis.fc.plugin.codbi.plugin

import com.github.xima_formcycle_entwicklerkreis.fc.plugin.codbi.model.Constants
import de.xima.fc.interfaces.workflow.params.IGetElementPrototypesParams
import de.xima.fc.interfaces.workflow.value.ValueBuilderOptions
import de.xima.fc.workflow.processor.value.ValueDescriptorFactory
import io.mockk.mockk
import java.util.Locale
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNotEquals
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

/**
 * Tests the **CodeGuardian** workflow node registration (the anti-bot branching node with its
 * three outcomes). Covers the stable node identity, its CodBi categories, the blue theme accent,
 * the locaized palette strings, the properties view, and the success value descriptor that carries
 * the verdict/outcome/error report consumed by the engine after control is transferred.
 *
 * The actual N-way transfer is performed by FORMCYCLE through the thrown
 * `NodeTransferredControlException`; the pure decision logic (which outcome a given
 * [com.github.xima_formcycle_entwicklerkreis.fc.plugin.codbi.logic.guard.GuardianVerdict] leads to)
 * is covered by [GuardianVerifyServiceTest] and [GuardianScopeResolverTest].
 *
 * @since 1.1.0
 */
class GuardianNodePluginTest {
  private val plugin = GuardianNodePlugin()
  private val params = mockk<IGetElementPrototypesParams>(relaxed = true)

  @Test
  fun `uses the stable technical name CodeGuardian`() {
    assertEquals("CodeGuardian", plugin.name)
  }

  @Test
  fun `provides the properties view`() {
    assertEquals("GuardianNode.xhtml", plugin.propertiesViewXhtmlName)
  }

  @Test
  fun `provides localized display name and description`() {
    // Display name is "Guardian"; the persisted technical node type stays "CodeGuardian" for
    // backward compatibility (see `uses the stable technical name CodeGuardian`).
    assertEquals("Guardian", plugin.getDisplayName(Locale.ENGLISH))
    assertTrue(plugin.getDescription(Locale.ENGLISH).isNotBlank())
    assertEquals("Guardian", plugin.getDisplayName(Locale.GERMAN))
    assertTrue(plugin.getDescription(Locale.GERMAN).isNotBlank())
  }

  @Test
  fun `uses the CodBi guardian category`() {
    val main = plugin.getMainCategory(params)
    val sub = plugin.getSubCategory(params)

    assertEquals("CodBi", main.getName(Locale.ENGLISH))
    assertEquals("Form protection (Guardian)", sub.getName(Locale.ENGLISH))
    assertEquals("Formsicherung (Guardian)", sub.getName(Locale.GERMAN))
  }

  @Test
  fun `uses the blue verified-shield brand colour`() {
    // Friendly-Captcha-like blue identity: #2563EB → rgb(37, 99, 235).
    assertEquals("#2563EB", plugin.themeColor.toHexString())
  }

  @Test
  fun `uses the CodBi resource bundle layer`() {
    assertEquals(
        Constants.RESOURCE_PATH_BUNDLE.removePrefix("/"), plugin.getResourceBundlePath())
  }

  @Test
  fun `reuses the guardian shield icon`() {
    val icon = plugin.getPrototypeIcon(params)

    assertNotNull(icon)
    assertEquals("fa fa-shield", icon.styleClass)
    assertTrue(icon.style.contains("guardian-icon.svg"))
  }

  @Test
  fun `builds the prototype icon with the request context path`() {
    val icon = plugin.buildPrototypeIcon("/formcycle")

    assertEquals("fa fa-shield", icon.styleClass)
    assertTrue(icon.style.contains("/formcycle/plugin?name=Resource"))
    assertTrue(icon.style.contains("guardian-icon.svg"))
  }

  @Test
  fun `properties view offers the guard fields`() {
    val view = plugin.propertiesViewXhtml.readText()

    assertTrue(view.contains("Guardian.name"))
    assertTrue(view.contains("workflow.guardian.section_source"))
    assertTrue(view.contains("workflow.guardian.section_outcomes"))
    assertTrue(view.contains("sitekeyOverride"))
    assertTrue(view.contains("bypassVerify"))
    // The description explains how to branch on RESULT.outcome within the error lane.
    assertTrue(view.contains("workflow.guardian.branches.hint"))
    assertTrue(view.contains("codbi-guardian-node__description"))
  }

  @Test
  fun `offers an outcome simulation switch with off and both failure outcomes`() {
    val view = plugin.propertiesViewXhtml.readText()

    assertTrue(view.contains("simulateOutcome"))
    assertTrue(view.contains("workflow.guardian.simulate.off"))
    assertTrue(view.contains("workflow.guardian.branch.missing"))
    assertTrue(view.contains("workflow.guardian.branch.faulty"))

    val props = GuardianNodeProps()
    assertEquals("", props.simulateOutcome)
    assertEquals("MISSING", GuardianNodeProps.SIMULATE_MISSING)
    assertEquals("FAULTY", GuardianNodeProps.SIMULATE_FAULTY)
  }

  @Test
  fun `keeps the OK lane on the regular path and the error lane to the right`() {
    // The designer renders child 0 on the side branch and child 1 on the regular lane, so the
    // error container is child 0 (consequent) and the OK container is child 1 (alternate).
    assertEquals(0, plugin.consequentChildIndex)
    assertEquals(1, plugin.alternateChildIndex)
  }

  @Test
  fun `creates one sequence container per canvas branch`() {
    val children = plugin.getPrototypeElementChildren(params).toList()

    assertEquals(2, children.size)
    assertTrue(children.all { it.getType() == "SEQUENCE" })
    assertEquals(listOf("Guardian Error", "Guardian OK"), children.map { it.getName() })
  }

  @Test
  fun `emits a condition registration so the branch drop points render below the node`() {
    val script =
        String(plugin.getJavaScript(Locale.ENGLISH, false).open().use { it.readBytes() }, Charsets.UTF_8)

    // The default base-action registration has no branch drop points at all; registering as a
    // condition makes the designer draw the branches below the node, alternate branch to the right.
    assertTrue(script.contains("Flowchart.registerBaseCondition(\"CodeGuardian\""))
    assertTrue(script.contains("childConsequent: 0"))
    assertTrue(script.contains("childAlternate: 1"))
    assertTrue(script.contains("labelYes: \"Error\""))
    assertTrue(script.contains("labelNo: \"OK\""))
    // The rhombus shows the Guardian shield instead of the word "Guardian"; the single space keeps
    // the text-line geometry (and therefore the child port offsets) intact.
    assertTrue(script.contains("conditionText: \" \""))
    assertTrue(script.contains("conditionIcon"))
    assertTrue(script.contains("guardian-icon.svg"))
    assertTrue(script.contains("labelYes"))
    assertTrue(script.contains("labelNo"))
    assertTrue(!script.contains("registerBaseAction"))
  }

  @Test
  fun `rejects a third branch child`() {
    val node = io.mockk.mockk<de.xima.fc.entities.WorkflowNode>(relaxed = true)

    assertTrue(plugin.isValidChildCount(node, 2))
    assertTrue(!plugin.isValidChildCount(node, 3))
    assertTrue(plugin.isValidChildType(node, 0, "SEQUENCE"))
    assertTrue(plugin.isValidChildType(node, 1, "SEQUENCE"))
    assertTrue(!plugin.isValidChildType(node, 2, "SEQUENCE"))
    assertTrue(!plugin.isValidChildType(node, 0, "FC_IF"))
  }

  @Test
  fun `success value descriptor carries verdict outcome and error`() {
    val descriptor =
        plugin.getSuccessValueDescriptor(ValueDescriptorFactory.getInstance()).asRecord()

    val result =
        descriptor
            .builder(ValueBuilderOptions.immutable())
            .property("verdict", "ok")
            .property("outcome", "OK")
            .property("error", (null as String?))
            .build()

    assertEquals("ok", result["verdict"])
    assertEquals("OK", result["outcome"])
    assertNotNull(result["error"])
  }

  @Test
  fun `declares non-void current and always values so the result can be published mid-execution`() {
    val factory = ValueDescriptorFactory.getInstance()
    val voidClass = factory.voidish().javaClass

    // `CurrentValueBuilder` builds `currentValue()` from getCurrentValueDescriptor; with the
    // inherited void-ish descriptor `asRecord()` throws a ClassCastException and the value is never
    // published, so an FC_IF inside the branch cannot see RESULT.outcome.
    assertNotEquals(voidClass, plugin.getCurrentValueDescriptor(factory).javaClass)
    assertNotEquals(voidClass, plugin.getAlwaysValueDescriptor(factory).javaClass)
  }

  @Test
  fun `success value descriptor accepts a rejected verdict with a wire error code`() {
    val descriptor =
        plugin.getSuccessValueDescriptor(ValueDescriptorFactory.getInstance()).asRecord()

    val result =
        descriptor
            .builder(ValueBuilderOptions.immutable())
            .property("verdict", "fail")
            .property("outcome", "FAULTY")
            .property("error", "GUA-5")
            .build()

    assertEquals("fail", result["verdict"])
    assertEquals("FAULTY", result["outcome"])
    assertEquals("GUA-5", result["error"])
  }
}