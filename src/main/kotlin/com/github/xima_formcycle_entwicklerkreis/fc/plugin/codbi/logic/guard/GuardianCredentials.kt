package com.github.xima_formcycle_entwicklerkreis.fc.plugin.codbi.logic.guard

/**
 * Resolved guardian (anti-bot) configuration for the running deployment.
 *
 * This is a plain, immutable value object that is computed once per request from the deployment
 * configuration (see [GuardianCredentialResolver]). It deliberately never carries a verdict or any
 * proof payload.
 *
 * @param siteKey Public sitekey handed to the client widget.
 * @param secret Server-only secret used to verify submitted proofs. Never rendered to the client.
 * @param endpoint The proof-verification region/endpoint ([GuardianEndpoint.GLOBAL] or [GuardianEndpoint.EU]).
 * @param version The proof protocol version the widget and the verification service must agree on.
 * @param scope The plugin-level protection scope.
 * @param corner The screen corner the (always-visible) widget is pinned to. Defaults to
 *   [GuardianCorner.BOTTOM_RIGHT].
 * @param widgetCss Deployment-wide default custom CSS to apply onto the widget container (empty =
 *   none). Overridable per form via the `codbi-prop-guard-widget-css` designer property.
 * @param widgetAnimation Deployment-wide default entrance animation as a keyframe list (empty =
 *   none). Overridable per form via `codbi-prop-guard-widget-animation`.
 * @param widgetDarkCss Deployment-wide default dark-mode CSS (`@media (prefers-color-scheme: dark)`)
 *   for the widget (empty = none). Overridable per form via `codbi-prop-guard-widget-dark-css`.
 * @param widgetDarkAnimation Deployment-wide default dark-mode entrance animation (empty = none).
 *   Overridable per form via `codbi-prop-guard-widget-dark-animation`.
 * @param sdkV2 The challenge-SDK source (URL + optional SRI hash) for protocol [GuardianVersion.V2].
 *   Both URL and hash are deployment-configurable so an administrator can pin a new CDN release
 *   without shipping a CodBi update; the hardcoded jsDelivr URL of the current version is the default
 *   (see [GuardianCredentials.DEFAULT_SDK_V2]). An empty [GuardianSdkSource.hash] emits no
 *   `integrity` attribute (SRI disabled for that file).
 * @param sdkV1Module The module-build SDK source for [GuardianVersion.V1] (modern browsers).
 * @param sdkV1Legacy The legacy (nomodule) SDK source for [GuardianVersion.V1] (older browsers).
 *
 * @since 1.1.0
 */
data class GuardianCredentials(
    val siteKey: String,
    val secret: String,
    val endpoint: GuardianEndpoint,
    val version: GuardianVersion,
    val scope: CodbiFormProtectionScope,
    val corner: GuardianCorner,
    val widgetCss: String = "",
    val widgetAnimation: String = "",
    val widgetDarkCss: String = "",
    val widgetDarkAnimation: String = "",
    val sdkV2: GuardianSdkSource = GuardianSdkSource.DEFAULT_V2,
    val sdkV1Module: GuardianSdkSource = GuardianSdkSource.DEFAULT_V1_MODULE,
    val sdkV1Legacy: GuardianSdkSource = GuardianSdkSource.DEFAULT_V1_LEGACY,
    /**
     * Master base URL a frontend server uses to fetch the resolved Guardian settings when it cannot
     * read the shared database itself (see [GuardianRemoteSettings]). Empty = remote fetch disabled.
     */
    val masterUrl: String = "",
    /** Shared token authenticating that fetch; must be identical on master and frontend. */
    val syncToken: String = "",
) {
  /**
   * Whether the deployment is fully configured (a non-blank sitekey AND secret are present). The
   * [endpoint]/[version]/[scope]/[corner] fall back to defaults, so only the two secrets gate "ready".
   */
  val isConfigured: Boolean
    get() = siteKey.isNotBlank() && secret.isNotBlank()

  /** Whether at least one widget-presentation value (CSS / animation / dark variants) is set. */
  val hasWidgetOverrides: Boolean
    get() = widgetCss.isNotBlank() ||
        widgetAnimation.isNotBlank() ||
        widgetDarkCss.isNotBlank() ||
        widgetDarkAnimation.isNotBlank()

  /**
   * Produces a copy whose per-form WIDGET-PRESENTATION overrides (the values a designer entered in
   * the CodBi panel's "Schutzfunktion" foldable section) replace the deployment-wide defaults carried
   * by this instance. Only non-blank overrides win; a blank override keeps the [GuardianCredentialResolver]
   * default so the shared CSS editor's "empty default" semantics (inherit the plugin default) hold.
   *
   * @param widgetCss Form-level light-mode CSS override (blank = keep the plugin default).
   * @param widgetAnimation Form-level light-mode animation override (blank = keep the plugin default).
   * @param widgetDarkCss Form-level dark-mode CSS override (blank = keep the plugin default).
   * @param widgetDarkAnimation Form-level dark-mode animation override (blank = keep the plugin default).
   * @param corner Form-level widget-corner override (blank = keep the plugin default).
   */
  /**
   * Produces a copy whose **credentials** are taken from the per-mandant/per-system Guardian
   * configuration when they are configured there, falling back to this instance (the deployment
   * plugin properties) otherwise.
   *
   * Precedence per field: mandant row > system-wide row > plugin property. The system row is already
   * folded into [settingsSiteKey]/[settingsSecret] by the resolver, so this method only has to prefer
   * a non-blank configured value.
   *
   * @param settingsSiteKey Sitekey resolved from the Guardian settings (blank = keep the plugin
   *   property value).
   * @param settingsSecret Secret resolved from the Guardian settings (blank = keep the plugin
   *   property value).
   */
  fun withSettingsCredentials(
      settingsSiteKey: String = "",
      settingsSecret: String = "",
  ): GuardianCredentials =
      copy(
          siteKey = settingsSiteKey.ifBlank { this.siteKey },
          secret = settingsSecret.ifBlank { this.secret },
      )

  /**
   * Produces a copy whose credentials come from the **form's own CodBi panel**, which is the highest
   * precedence layer (form > mandant configuration > system configuration > plugin property).
   *
   * @param siteKey Sitekey entered in the form's Guardian properties (blank = keep the current one).
   * @param secret Secret entered in the form's Guardian properties (blank = keep the current one).
   */
  fun withFormCredentials(
      siteKey: String = "",
      secret: String = "",
  ): GuardianCredentials =
      copy(
          siteKey = siteKey.ifBlank { this.siteKey },
          secret = secret.ifBlank { this.secret },
      )

  fun withWidgetOverrides(
      widgetCss: String = "",
      widgetAnimation: String = "",
      widgetDarkCss: String = "",
      widgetDarkAnimation: String = "",
      corner: String = "",
  ): GuardianCredentials =
      copy(
          widgetCss = widgetCss.ifBlank { this.widgetCss },
          widgetAnimation = widgetAnimation.ifBlank { this.widgetAnimation },
          widgetDarkCss = widgetDarkCss.ifBlank { this.widgetDarkCss },
          widgetDarkAnimation = widgetDarkAnimation.ifBlank { this.widgetDarkAnimation },
          // A blank form value keeps the plugin-level corner; a non-blank one maps through
          // GuardianCorner.fromWire, which is lenient (unknown values fall back to BOTTOM_RIGHT).
          corner = if (corner.isBlank()) this.corner else GuardianCorner.fromWire(corner),
      )

  companion object {
    /**
     * An unconfigured placeholder: the guardian is effectively disabled regardless of scope. Used to
     * avoid a null-server-side special case.
     */
    @JvmStatic
    fun unconfigured(
        scope: CodbiFormProtectionScope = CodbiFormProtectionScope.ALL_FORMS,
    ): GuardianCredentials =
        GuardianCredentials(
            siteKey = "",
            secret = "",
            endpoint = GuardianEndpoint.GLOBAL,
            version = GuardianVersion.V2,
            scope = scope,
            corner = GuardianCorner.BOTTOM_RIGHT,
        )
  }
}