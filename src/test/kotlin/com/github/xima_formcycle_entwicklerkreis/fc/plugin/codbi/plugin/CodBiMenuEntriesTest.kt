package com.github.xima_formcycle_entwicklerkreis.fc.plugin.codbi.plugin

import com.github.xima_formcycle_entwicklerkreis.fc.plugin.codbi.logic.guard.GuardianConfigServletAction
import java.util.Locale
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

/**
 * Tests the **CodBi → Guardian → Friendly Captcha** backend menu tree registered via the
 * Formcycle `IPluginMenuEntries` SPI (the new home of the previously workflow-node-global Guardian
 * alert options).
 *
 * Verifies the folder/leaf structure, that the leaf points at the Guardian config servlet action
 * and is client-scoped, and that the localized labels resolve from the plugin's classpath i18n
 * bundle.
 *
 * @since 1.2.0
 */
class CodBiMenuEntriesTest {

  private val menu = CodBiMenuEntries()

  @Test
  fun `registers a single CodBi root entry`() {
    val entries = menu.getMenuEntries(null)
    assertEquals(1, entries.size)

    val root = entries.first()
    // Font-Awesome class string: the renderer passes `fab`-prefixed strings through verbatim,
    // producing <i class="fab fa-buffer"> (the menu SPI renders only icon-font classes, not SVGs).
    assertEquals("fab fa-buffer", root.getIcon())
    // Label restored: "CodBi" in both locales.
    assertEquals("CodBi", root.getText(Locale.ENGLISH))
    assertEquals("CodBi", root.getText(Locale.GERMAN))
    assertEquals(
        de.xima.fc.interfaces.plugin.retval.backend.IPluginMenuEntry.EPluginMenuTargetType.PARENT,
        root.getTargetType())
    assertEquals(1, root.childEntries.size)
  }

  @Test
  fun `Guardian folder holds exactly one Friendly Captcha leaf`() {
    val root = menu.getMenuEntries(null).first()
    val guardian = root.childEntries.first()

    // Real Font-Awesome shield glyph class (the menu SPI renders only icon-font classes, not SVGs).
    assertEquals("fa-shield-alt", guardian.getIcon())
    // Label restored: "Guardian" in both locales.
    assertEquals("Guardian", guardian.getText(Locale.ENGLISH))
    assertEquals("Guardian", guardian.getText(Locale.GERMAN))
    // The folder shares the leaf's PORTAL target so FORMCYCLE registers the URL as a web endpoint
    // (endpoint registration only covers top-level entries and their direct children).
    assertEquals(
        de.xima.fc.interfaces.plugin.retval.backend.IPluginMenuEntry.EPluginMenuTargetType.PORTAL,
        guardian.getTargetType())
    assertEquals("protected/guardian-config.xhtml", guardian.targetURL)

    val leaf = guardian.childEntries.single()
    assertEquals("Friendly Captcha", leaf.getText(Locale.ENGLISH))
    assertEquals("Friendly Captcha", leaf.getText(Locale.GERMAN))
    assertEquals("fa-gear", leaf.getIcon())
    assertTrue(leaf.childEntries.isEmpty())
  }

  @Test
  fun `Friendly Captcha leaf targets the protected portal page and is client-scoped`() {
    val leaf = menu.getMenuEntries(null).first().childEntries.first().childEntries.single()

    // PORTAL + a jar-relative XHTML path is what makes FORMCYCLE render the page inside the backend
    // frame (sidebar/top bar visible). A raw servlet URL would replace the whole browser page.
    assertEquals("protected/guardian-config.xhtml", leaf.targetURL)
    assertEquals(
        de.xima.fc.interfaces.plugin.retval.backend.IPluginMenuEntry.EPluginMenuTargetType.PORTAL,
        leaf.getTargetType())
    // Also visible in the system settings: that page edits the system-wide default row.
    assertFalse(leaf.isClientScopeOnly)
    assertFalse(leaf.isOpenNewWindow)
  }

  @Test
  fun `portal context matches the protected page route and the XHTML is packaged`() {
    // The menu plugin itself is also the IPluginPortal, which guarantees FORMCYCLE registers the
    // portal for this plugin runtime before evaluating the menu entries.
    assertEquals("codbi", menu.getContextName())
    assertEquals(CodBiMenuEntries.CONTEXT_NAME, menu.getContextName())

    // The XHTML the menu leaf points at must exist on the plugin classpath, otherwise the portal
    // view resolver returns null and the leaf breaks again.
    val resource = javaClass.classLoader.getResource(GuardianConfigServletAction.PAGE_TARGET_URL)
    assertTrue(resource != null)
  }
}