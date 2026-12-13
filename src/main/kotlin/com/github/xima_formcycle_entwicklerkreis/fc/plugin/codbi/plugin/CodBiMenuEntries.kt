package com.github.xima_formcycle_entwicklerkreis.fc.plugin.codbi.plugin

import com.github.xima_formcycle_entwicklerkreis.fc.plugin.codbi.localize
import com.github.xima_formcycle_entwicklerkreis.fc.plugin.codbi.logic.cb.ApiDocSyncUsersServletAction
import com.github.xima_formcycle_entwicklerkreis.fc.plugin.codbi.logic.cb.AiMatomoConfigServletAction
import com.github.xima_formcycle_entwicklerkreis.fc.plugin.codbi.logic.cb.LdapConfigServletAction
import com.github.xima_formcycle_entwicklerkreis.fc.plugin.codbi.logic.cb.OpenPlzConfigServletAction
import com.github.xima_formcycle_entwicklerkreis.fc.plugin.codbi.logic.cb.BayVisConfigServletAction
import com.github.xima_formcycle_entwicklerkreis.fc.plugin.codbi.logic.cb.HolidaysConfigServletAction
import com.github.xima_formcycle_entwicklerkreis.fc.plugin.codbi.logic.cb.AiSpecialistsServletAction
import com.github.xima_formcycle_entwicklerkreis.fc.plugin.codbi.logic.cb.AiSystemConfigServletAction
import com.github.xima_formcycle_entwicklerkreis.fc.plugin.codbi.logic.gitsync.CodbiGitDashboardServletAction
import com.github.xima_formcycle_entwicklerkreis.fc.plugin.codbi.logic.guard.GuardianConfigServletAction
import com.github.xima_formcycle_entwicklerkreis.fc.plugin.codbi.logic.guard.GuardianHoneypotServletAction
import de.xima.fc.interfaces.plugin.lifecycle.IPluginInitializeData
import de.xima.fc.interfaces.plugin.param.backend.IPluginMenuEntriesParams
import de.xima.fc.interfaces.plugin.retval.backend.IPluginMenuEntry
import de.xima.fc.interfaces.plugin.retval.backend.IPluginMenuEntry.EPluginMenuTargetType
import de.xima.fc.plugin.interfaces.backend.IPluginMenuEntries
import de.xima.fc.plugin.interfaces.portal.IPluginPortal
import java.util.Locale
import org.slf4j.LoggerFactory

/**
 * Adds the **CodBi → Guardian → Friendly Captcha** menu tree to the mandant's backend left-hand
 * navigation panel (the panel that also contains "Start", "Meine Formulare", "Statistik", ...).
 *
 * Formcycle auto-discovers this SPI because it implements [IPluginMenuEntries]. Because CodBi is a
 * **system** plugin the entries are evaluated for every mandant; per-mandant behaviour is achieved
 * by resolving the row of [CodbiGuardianSettings] for the active client (`IPluginMenuEntriesParams
 * .getClient()`) inside the servlet action this menu points to.
 *
 * Menu structure:
 *
 * ```
 * CodBi            (folder, target type PARENT, Font-Awesome Brands glyph + label "CodBi")
 * └── Guardian     (folder, target type PARENT, Font-Awesome shield + label "Guardian")
 *     └── Friendly Captcha   (leaf → opens the protected portal XHTML page)
 * ```
 *
 * **The leaf targets a portal XHTML page, not a raw servlet response.** FORMCYCLE resolves
 * `EPluginMenuTargetType.PORTAL` to `/ui/portal/<contextName>/<targetURL>` and then renders that view
 * inside the backend layout (sidebar + top bar). The page is
 * `protected/guardian-config.xhtml` in the plugin jar and is served by the portal context declared
 * by this class ([getContextName]).
 * A raw servlet target (`plugin?name=...`) would replace the whole backend page and hide all
 * FORMCYCLE menus/toolbars, which is exactly the bug this setup fixes.
 *
 * **Icons** use real Font-Awesome glyph classes (`fab fa-buffer` / `fa-shield-alt` / `fa-gear`),
 * because the backend menu `IPluginMenuEntry.getIcon()` only renders icon-**font** classes: the
 * Serenity menu renderer (`SerenityMenuRendererExtension#encodeItemIcon`) emits
 * `<i class="fa <icon>">` for `fa-*` strings, passes `fas`/`far`/`fal`/`fab` class strings through
 * verbatim, and drops every other string into `<i class="material-icons">` (ligature text). SVG asset
 * URLs therefore render as literal text and cannot be used here; the CodBi logo / guardian node SVGs
 * remain in use in the form designer palette, where a real SVG-inlining mechanism exists.
 *
 * - CodBi root    → `fab fa-buffer` (Font Awesome Brands glyph, passed through verbatim) + label "CodBi"
 * - Guardian      → `fa-shield-alt` (Font Awesome shield, always renders) + label "Guardian"
 * - Friendly Captcha leaf → `fa-gear` (still a class, no dedicated SVG)   + label "Friendly Captcha"
 *
 * @since 1.2.0
 */
class CodBiMenuEntries : IPluginMenuEntries, IPluginPortal {

  private val logger = LoggerFactory.getLogger(CodBiMenuEntries::class.java)

  override fun getName(): String = "CodBi_MenuEntries"

  /**
   * Portal context required by FORMCYCLE for [EPluginMenuTargetType.PORTAL] menu targets.
   *
   * Implementing [IPluginPortal] on this same plugin class guarantees the portal is registered for
   * this plugin runtime before the menu entries are registered, so the target page resolves under
   * `/ui/portal/codbi/...` and renders inside the backend frame.
   */
  override fun getContextName(): String = CONTEXT_NAME

  override fun initialize(data: IPluginInitializeData) {
    // Diagnostic: confirms that the XHTML the menu leaf points at is actually available to the
    // portal view resolver (which loads it from this plugin's classloader).
    val resource = runCatching { javaClass.classLoader.getResource(PAGE_TARGET_RESOURCE) }.getOrNull()
    logger.info(
        "[CodBi] Portal context '{}' registered; menu page '{}' resource={}",
        CONTEXT_NAME,
        PAGE_TARGET_RESOURCE,
        resource)
  }

  override fun getMenuEntries(params: IPluginMenuEntriesParams?): Collection<IPluginMenuEntry> {
    return listOf(menuRoot())
  }

  /**
   * The outermost "CodBi" folder item holding the Guardian sub-tree.
   *
   * The tree is intentionally visible in the system settings too: that page edits the system-wide
   * default row (`mandant_id = 0`). Mandants inherit it until they save their own explicit override.
   */
  private fun menuRoot(): IPluginMenuEntry =
      MenuEntry(
          textKey = "codbi.menu.title",
          icon = "fab fa-buffer",
          iconOnly = false,
          targetType = EPluginMenuTargetType.PARENT,
          targetUrl = "",
          children =
              listOf(
                  systemLeaf(),
                  directoriesFolder(),
                  guardianFolder(),
                  aiFolder(),
                  trackingFolder(),
                  codeFolder()))

  /**
   * The "System" leaf, a direct child of the "CodBi" root. It edits deployment-wide settings such as
   * the API-documentation sync-user list. Being a direct child is what registers its portal endpoint.
   */
  private fun systemLeaf(): IPluginMenuEntry =
      MenuEntry(
          textKey = "codbi.menu.system",
          icon = "fa-users-cog",
          targetType = EPluginMenuTargetType.PORTAL,
          targetUrl = ApiDocSyncUsersServletAction.PAGE_TARGET_URL)

  /**
   * The "Directories" folder holding the LDAP, OpenPLZ, BayVIS and Feiertage config leaves. It
   * carries the same PORTAL target as its leaves so FORMCYCLE registers the endpoint (the leaves
   * only add URL fragments for tab selection, which are never sent to the server).
   */
  private fun directoriesFolder(): IPluginMenuEntry =
      MenuEntry(
          textKey = "codbi.menu.directories",
          icon = "fa-sitemap",
          iconOnly = false,
          targetType = EPluginMenuTargetType.PORTAL,
          targetUrl = LdapConfigServletAction.PAGE_TARGET_URL,
          children = listOf(ldapLeaf(), openPlzLeaf(), bayvisLeaf(), holidaysLeaf()))

  /** The "LDAP" leaf, editing the installation-wide LDAP query URLs. */
  private fun ldapLeaf(): IPluginMenuEntry =
      MenuEntry(
          textKey = "codbi.menu.ldap",
          icon = "fa-address-book",
          targetType = EPluginMenuTargetType.PORTAL,
          targetUrl = LdapConfigServletAction.PAGE_TARGET_URL + "#ldap")

  /** The "OpenPLZ" leaf, editing the installation-wide OpenPLZ settings. */
  private fun openPlzLeaf(): IPluginMenuEntry =
      MenuEntry(
          textKey = "codbi.menu.openplz",
          icon = "fa-map-location-dot",
          targetType = EPluginMenuTargetType.PORTAL,
          targetUrl = OpenPlzConfigServletAction.PAGE_TARGET_URL + "#openplz")

  /** The "BayVIS" leaf, editing the installation-wide BayVIS credentials, cache and endpoints. */
  private fun bayvisLeaf(): IPluginMenuEntry =
      MenuEntry(
          textKey = "codbi.menu.bayvis",
          icon = "fa-landmark",
          targetType = EPluginMenuTargetType.PORTAL,
          targetUrl = BayVisConfigServletAction.PAGE_TARGET_URL + "#bayvis")

  /** The "Feiertage" leaf, editing the holiday-API endpoint (system-wide or per mandant). */
  private fun holidaysLeaf(): IPluginMenuEntry =
      MenuEntry(
          textKey = "codbi.menu.holidays",
          icon = "fa-calendar-days",
          targetType = EPluginMenuTargetType.PORTAL,
          targetUrl = HolidaysConfigServletAction.PAGE_TARGET_URL + "#holidays")

  /**
   * The "Guardian" folder item holding the "Friendly Captcha" config leaf.
   *
   * It deliberately carries the same [EPluginMenuTargetType.PORTAL] target as the leaf. FORMCYCLE
   * registers web endpoints only for **top-level entries and their direct children**
   * (`WebEndpointManager.getPluginMenuEntryEndpoints`), not for grandchildren. Without this, a
   * request to the third-level leaf URL is not recognised as a web endpoint and is redirected to
   * `not-found`. Because this entry has children, FORMCYCLE still renders it as an expandable
   * submenu and ignores its target URL — it only serves to register the endpoint.
   *
   * IMPORTANT: the endpoint match is on the **exact target-URL string**. Every child leaf must
   * use the *identical* `targetUrl` as this folder (no `#fragment`, no query string), otherwise
   * the leaf URL is not recognised and renders "page not found".
   */
  private fun guardianFolder(): IPluginMenuEntry =
      MenuEntry(
          textKey = "codbi.menu.guardian",
          icon = "fa-shield-alt",
          iconOnly = false,
          targetType = EPluginMenuTargetType.PORTAL,
          targetUrl = GuardianConfigServletAction.PAGE_TARGET_URL,
          children = listOf(friendlyCaptchaConfigLeaf(), honeypotConfigLeaf()))

  /**
   * The "AI" config category folder, a sibling of "Guardian" under the "CodBi" root. It holds the
   * "System" and "Specialists" config leaves. As for Guardian, the folder itself carries the same
   * PORTAL target as its leaves, because FORMCYCLE registers web endpoints only for top-level entries
   * and their direct children — the leaf URLs are only resolvable when this folder first registers the
   * endpoint. Both leaves therefore use the same page (`protected/ai-system-config.xhtml`), which
   * provides a "System"/"Specialists" tab bar; each leaf appends its tab as a URL fragment
   * (`#system` / `#specialists`), which only selects the tab client-side and is never sent to the
   * server, so the endpoint registration is unaffected.
   */
  private fun aiFolder(): IPluginMenuEntry =
      MenuEntry(
          textKey = "codbi.menu.ai",
          icon = "fa-microchip",
          iconOnly = false,
          targetType = EPluginMenuTargetType.PORTAL,
          targetUrl = AiSystemConfigServletAction.PAGE_TARGET_URL,
          children =
              listOf(
                  aiSystemConfigLeaf(),
                  aiSpecialistsLeaf(),
                  aiFormAssistantLeaf(),
                  aiFrontendLeaf()))

  /** The "System" leaf that opens the per-mandant AI / System configuration page. */
  private fun aiSystemConfigLeaf(): IPluginMenuEntry =
      MenuEntry(
          textKey = "codbi.menu.ai.system",
          icon = "fa-gear",
          targetType = EPluginMenuTargetType.PORTAL,
          // Same page as [aiFolder] (for endpoint registration); the fragment selects the
          // "System" tab on load.
          targetUrl = AiSystemConfigServletAction.PAGE_TARGET_URL + "#system")

  /** The "Specialists" leaf that opens the AI specialist management page. */
  private fun aiSpecialistsLeaf(): IPluginMenuEntry =
      MenuEntry(
          textKey = "codbi.menu.ai.specialists",
          icon = "fa-robot",
          targetType = EPluginMenuTargetType.PORTAL,
          // Same page as [aiFolder] (for endpoint registration); the fragment selects the
          // "Specialists" tab on load.
          targetUrl = AiSpecialistsServletAction.PAGE_TARGET_URL + "#specialists")

  /** The "Form Assistant" leaf (label intentionally NOT localized). */
  private fun aiFormAssistantLeaf(): IPluginMenuEntry =
      MenuEntry(
          textKey = "",
          text = "Form Assistant",
          icon = "fa-sliders-h",
          targetType = EPluginMenuTargetType.PORTAL,
          targetUrl = AiSystemConfigServletAction.PAGE_TARGET_URL + "#formassistant")

  /** The "Matomo" leaf, the single module under the "Tracking" category. */
  private fun trackingMatomoLeaf(): IPluginMenuEntry =
      MenuEntry(
          textKey = "",
          text = "Matomo",
          icon = "fa-chart-simple",
          targetType = EPluginMenuTargetType.PORTAL,
          targetUrl = AiMatomoConfigServletAction.PAGE_TARGET_URL)

  /**
   * The "Tracking" config category folder (label intentionally NOT localized), a sibling of
   * "Guardian"/"AI" under the "CodBi" root. Holds the single "Matomo" module. Like the other folders
   * it carries the same PORTAL target as its leaf so FORMCYCLE registers the endpoint for it.
   */
  private fun trackingFolder(): IPluginMenuEntry =
      MenuEntry(
          textKey = "",
          text = "Tracking",
          icon = "fa-chart-line",
          iconOnly = false,
          targetType = EPluginMenuTargetType.PORTAL,
          targetUrl = AiMatomoConfigServletAction.PAGE_TARGET_URL,
          children = listOf(trackingMatomoLeaf()))

  /**
   * The "Code" config category folder, a sibling of "System"/"Directories"/"Guardian"/"AI"/"Tracking".
   * Holds the "Git" dashboard leaf. Like the other folders it carries the same PORTAL target as its
   * leaf so FORMCYCLE registers the web endpoint for the third-level leaf URL.
   */
  private fun codeFolder(): IPluginMenuEntry =
      MenuEntry(
          textKey = "codbi.menu.code",
          icon = "fa-code",
          iconOnly = false,
          targetType = EPluginMenuTargetType.PORTAL,
          targetUrl = CodbiGitDashboardServletAction.PAGE_TARGET_URL,
          children = listOf(gitLeaf()))

  /** The "Git" leaf opening the repository-sync dashboard (`Codbi → Code → Git`). */
  private fun gitLeaf(): IPluginMenuEntry =
      MenuEntry(
          textKey = "codbi.menu.git",
          icon = "fa-code-branch",
          targetType = EPluginMenuTargetType.PORTAL,
          targetUrl = CodbiGitDashboardServletAction.PAGE_TARGET_URL)

  /** The "Frontend" leaf. */
  private fun aiFrontendLeaf(): IPluginMenuEntry =
      MenuEntry(
          textKey = "",
          text = "Frontend",
          icon = "fa-desktop",
          targetType = EPluginMenuTargetType.PORTAL,
          targetUrl = AiSystemConfigServletAction.PAGE_TARGET_URL + "#frontend")

  /** The "Friendly Captcha" leaf that opens the per-mandant configuration page. */
  private fun friendlyCaptchaConfigLeaf(): IPluginMenuEntry =
      MenuEntry(
          textKey = "codbi.menu.guardian.friendlyCaptcha",
          icon = "fa-gear",
          // PORTAL resolves against /ui/portal/<CONTEXT_NAME>/ so FORMCYCLE renders the XHTML page
          // inside the backend frame (sidebar/top bar visible) instead of navigating to a bare
          // servlet response.
          targetType = EPluginMenuTargetType.PORTAL,
          targetUrl = GuardianConfigServletAction.PAGE_TARGET_URL)

  /**
   * The "Honeypot" leaf, listed directly below "Friendly Captcha". It is a sibling module of the same
   * Guardian suite and has its own configuration page (switch, scope dropdown, dashboard).
   */
  private fun honeypotConfigLeaf(): IPluginMenuEntry =
      MenuEntry(
          textKey = "codbi.menu.guardian.honeypot",
          icon = "fa-bug",
          targetType = EPluginMenuTargetType.PORTAL,
          targetUrl = GuardianHoneypotServletAction.PAGE_TARGET_URL)

  /**
   * Minimal [IPluginMenuEntry] implementation.
   *
   * [IPluginMenuEntry] declares only `getText`, `getIcon`, `getTargetURL`, `isOpenNewWindow` and
   * `getTargetType` as abstract; all other members (children, view, access control) have sensible
   * defaults that this implementation relies on.
   *
   * When [iconOnly] is set, [getText] returns an empty string so the entry renders as just its
   * centered icon. Both the "CodBi" root and "Guardian" folder currently pass `false` so their
   * localized labels render next to the icon.
   */
  private class MenuEntry(
      private val textKey: String,
      private val icon: String,
      private val iconOnly: Boolean = false,
      private val targetType: EPluginMenuTargetType,
      private val targetUrl: String,
      private val children: List<IPluginMenuEntry> = emptyList(),
      private val clientScopeOnly: Boolean = false,
      private val text: String? = null,
  ) : IPluginMenuEntry {

    override fun getText(locale: Locale?): String =
        if (iconOnly) "" else text ?: localize(textKey, locale ?: Locale.ENGLISH)

    override fun getIcon(): String = icon

    override fun getTargetURL(): String = targetUrl

    override fun isOpenNewWindow(): Boolean = false

    override fun getTargetType(): EPluginMenuTargetType = targetType

    override fun getChildEntries(): Collection<IPluginMenuEntry> = children

    override fun isClientScopeOnly(): Boolean = clientScopeOnly
  }

  companion object {
    /**
     * Portal context used in the backend URL (`/ui/portal/codbi/...`). Must match the XHTML route
     * under `src/main/resources/protected/`.
     */
    const val CONTEXT_NAME: String = "codbi"

    /** XHTML page the menu leaf points at, relative to the plugin jar root. */
    const val PAGE_TARGET_RESOURCE: String = GuardianConfigServletAction.PAGE_TARGET_URL
  }
}