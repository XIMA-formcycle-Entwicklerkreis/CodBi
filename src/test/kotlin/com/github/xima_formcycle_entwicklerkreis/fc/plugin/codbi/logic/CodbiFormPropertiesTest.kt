package com.github.xima_formcycle_entwicklerkreis.fc.plugin.codbi.logic

import com.github.xima_formcycle_entwicklerkreis.fc.plugin.codbi.logic.guard.GuardianScopeResolver.GuardSwitch
import com.github.xima_formcycle_entwicklerkreis.fc.plugin.codbi.model.CodbiConfigTemplate
import de.xima.fc.form.common.models.XFormProperties
import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Test

/** Tests for [CodbiFormProperties]. */
class CodbiFormPropertiesTest {
  private val xFormProperties = XFormProperties()
  private val props = CodbiFormProperties(xFormProperties)

  @Test
  fun getEnabled() {
    assertFalse(props.enabled)

    xFormProperties.setProperty("codbi-prop-enable", "")
    assertFalse(props.enabled)

    xFormProperties.setProperty("codbi-prop-enable", "0")
    assertFalse(props.enabled)

    xFormProperties.setProperty("codbi-prop-enable", "1")
    assertTrue(props.enabled)
  }

  @Test
  fun getMarkElements() {
    // Defaults to disabled.
    assertFalse(props.markElements)

    xFormProperties.setProperty("codbi-prop-mark-elements", "")
    assertFalse(props.markElements)

    xFormProperties.setProperty("codbi-prop-mark-elements", "0")
    assertFalse(props.markElements)

    xFormProperties.setProperty("codbi-prop-mark-elements", "1")
    assertTrue(props.markElements)
  }

  @Test
  fun getMarkLabels() {
    // Defaults to disabled.
    assertFalse(props.markLabels)

    xFormProperties.setProperty("codbi-prop-mark-labels", "")
    assertFalse(props.markLabels)

    xFormProperties.setProperty("codbi-prop-mark-labels", "0")
    assertFalse(props.markLabels)

    xFormProperties.setProperty("codbi-prop-mark-labels", "1")
    assertTrue(props.markLabels)
  }

  @Test
  fun getConfigTemplate() {
    assertEquals(CodbiConfigTemplate.DEFAULT, props.configTemplate)

    xFormProperties.setProperty("codbi-prop-config-template", "default")
    assertEquals(CodbiConfigTemplate.DEFAULT, props.configTemplate)

    xFormProperties.setProperty("codbi-prop-config-template", "xtensible")
    assertEquals(CodbiConfigTemplate.XTENSIBLE, props.configTemplate)

    xFormProperties.setProperty("codbi-prop-config-template", "xxx")
    assertEquals(CodbiConfigTemplate.DEFAULT, props.configTemplate)
  }

  @Test
  fun getGuardSwitch() {
    // Defaults to AUTO (inherit the plugin-level protection scope).
    assertEquals(GuardSwitch.AUTO, props.guardSwitch)

    xFormProperties.setProperty("codbi-prop-guard-switch", "ON")
    assertEquals(GuardSwitch.ON, props.guardSwitch)

    xFormProperties.setProperty("codbi-prop-guard-switch", "OFF")
    assertEquals(GuardSwitch.OFF, props.guardSwitch)

    xFormProperties.setProperty("codbi-prop-guard-switch", "AUTO")
    assertEquals(GuardSwitch.AUTO, props.guardSwitch)

    // Unknown values fall back to AUTO.
    xFormProperties.setProperty("codbi-prop-guard-switch", "??")
    assertEquals(GuardSwitch.AUTO, props.guardSwitch)
  }

  @Test
  fun getGuardWidgetCss() {
    // Defaults to the empty ("inherit plugin default") value.
    assertEquals("", props.guardWidgetCss)

    xFormProperties.setProperty("codbi-prop-guard-widget-css", "^.codbi-guardian{color:red}")
    assertEquals("^.codbi-guardian{color:red}", props.guardWidgetCss)

    xFormProperties.setProperty("codbi-prop-guard-widget-css", "")
    assertEquals("", props.guardWidgetCss)
  }

  @Test
  fun getGuardWidgetAnimation() {
    assertEquals("", props.guardWidgetAnimation)

    xFormProperties.setProperty("codbi-prop-guard-widget-animation", "^from{opacity:0}to{opacity:1}")
    assertEquals("^from{opacity:0}to{opacity:1}", props.guardWidgetAnimation)

    xFormProperties.setProperty("codbi-prop-guard-widget-animation", "")
    assertEquals("", props.guardWidgetAnimation)
  }

  @Test
  fun getGuardWidgetDarkCss() {
    assertEquals("", props.guardWidgetDarkCss)

    xFormProperties.setProperty("codbi-prop-guard-widget-dark-css", "^.codbi-guardian{color:#fff}")
    assertEquals("^.codbi-guardian{color:#fff}", props.guardWidgetDarkCss)

    xFormProperties.setProperty("codbi-prop-guard-widget-dark-css", "")
    assertEquals("", props.guardWidgetDarkCss)
  }

  @Test
  fun getGuardWidgetDarkAnimation() {
    assertEquals("", props.guardWidgetDarkAnimation)

    xFormProperties.setProperty("codbi-prop-guard-widget-dark-animation", "^from{opacity:0}to{opacity:.5}")
    assertEquals("^from{opacity:0}to{opacity:.5}", props.guardWidgetDarkAnimation)

    xFormProperties.setProperty("codbi-prop-guard-widget-dark-animation", "")
    assertEquals("", props.guardWidgetDarkAnimation)
  }
}
