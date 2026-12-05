package com.github.xima_formcycle_entwicklerkreis.fc.plugin.codbi.logic.guard

import com.github.xima_formcycle_entwicklerkreis.fc.plugin.codbi.logic.FormRenderProcessor
import com.github.xima_formcycle_entwicklerkreis.fc.plugin.codbi.logic.mirror.MirrorFormAccess

/**
 * Server-side render injector for the client-side Guardian protection.
 *
 * Two independent modules are injected per form render, both driven by the per-mandant
 * [GuardianSettings] row (edited on *CodBi → Guardian → Friendly Captcha* and *CodBi → Guardian →
 * Honeypot*). The deployment-wide plugin property is only the fallback for deployments without a
 * settings row:
 *
 * - **Friendly Captcha** — the black-box challenge widget plus `cbGuardInit.js`
 *   ([FormRenderProcessor.insertGuardianWidget]).
 * - **Honeypot** — off-screen decoy fields ([FormRenderProcessor.insertHoneypotFields]).
 *
 * Protection resolution follows the layer model (see [GuardianScopeResolver]): a form is covered iff
 * the per-form [GuardianScopeResolver.GuardSwitch], the module scope and the form's published state
 * agree. The published state is resolved through [GuardianPublication] because the render config only
 * exposes the numeric project id.
 *
 * If a form is *protected but the captcha is not configured* the widget is deliberately NOT injected:
 * the server side stays fail-closed (missing proof is rejected), so an administrator who enables the
 * module without a sitekey/secret gets a visible "doesn't work" instead of silently unprotecting
 * forms.
 *
 * @since 1.1.0
 */
object GuardianClientSupport {

  /**
   * Injects the protection markup into the given rendered form, if and only if the form is covered
   * by at least one enabled module.
   *
   * @param renderProcessor The render processor for the current form (owns the DOM injection).
   * @param guardSwitch The per-form 3-way switch ([GuardianScopeResolver.GuardSwitch.AUTO] when not
   *   configured).
   * @param widgetCss Form-level override of the light-mode CSS (blank = keep the plugin default).
   * @param widgetAnimation Form-level override of the light-mode animation (blank = keep the plugin
   *   default).
   * @param widgetDarkCss Form-level override of the dark-mode CSS (blank = keep the plugin default).
   * @param widgetDarkAnimation Form-level override of the dark-mode animation (blank = keep the
   *   plugin default).
   * @param corner Form-level override of the widget corner (blank = keep the plugin default).
   *
   * The widget-presentation overrides come from the CodBi panel's foldable "Schutzfunktion" section;
   * they WIN over the plugin-level defaults resolved in [GuardianCredentials].
   */
  internal fun apply(
      renderProcessor: FormRenderProcessor,
      guardSwitch: GuardianScopeResolver.GuardSwitch = GuardianScopeResolver.GuardSwitch.AUTO,
      widgetCss: String = "",
      widgetAnimation: String = "",
      widgetDarkCss: String = "",
      widgetDarkAnimation: String = "",
      corner: String = "",
  ) {
    val credentials = GuardianConfigProvider.current
    val projectId = longOf(runCatching { renderProcessor.renderConfig.projektID }.getOrNull())
    val clientId = longOf(runCatching { renderProcessor.renderConfig.clientId }.getOrNull())
    val settings =
        runCatching {
              GuardianSettingsResolver.resolve(MirrorFormAccess.systemContext(), projectId, clientId)
            }
            .getOrNull()

    val captchaScope = settings?.captchaProtectionScope ?: credentials.scope
    val honeypotScope = settings?.honeypotProtectionScope ?: CodbiFormProtectionScope.OFF
    // The published state costs a database/API lookup, so it is only resolved when a scope actually
    // consults it. `ALL` never does.
    val needsPublished =
        listOf(captchaScope, honeypotScope).any {
          it == CodbiFormProtectionScope.PUBLISHED_ONLY || it == CodbiFormProtectionScope.INTERNAL_ONLY
        }
    val published = if (needsPublished) GuardianPublication.isPublished(projectId) else false

    // Friendly Captcha module.
    val captchaProtected =
        GuardianScopeResolver().isProtected(guardSwitch, captchaScope, published) &&
            credentials.isConfigured
    if (captchaProtected) {
      val resolved =
          credentials.withWidgetOverrides(
              widgetCss, widgetAnimation, widgetDarkCss, widgetDarkAnimation, corner)
      renderProcessor.insertGuardianWidget(resolved)
    }

    // Honeypot module (independent of the captcha credentials). The decoy count is either fixed or
    // drawn from the configured random range per render.
    if (GuardianScopeResolver().isProtected(guardSwitch, honeypotScope, published)) {
      val count = settings?.honeypotFieldCountToInject() ?: GuardianFormValidation.DEFAULT_HONEYPOT_FIELDS
      renderProcessor.insertHoneypotFields(count)
    }
  }

  /** Normalises the loosely typed render-config ids (`Long`, `Int`, `String`) to a mandant id. */
  private fun longOf(value: Any?): Long? =
      when (value) {
        is Number -> value.toLong().takeIf { it > 0L }
        is String -> value.trim().toLongOrNull()?.takeIf { it > 0L }
        else -> null
      }
}
