package com.github.xima_formcycle_entwicklerkreis.fc.plugin.codbi.logic.guard

import java.util.Properties

/**
 * Resolves the guardian (anti-bot) deployment configuration from Formcycle plugin properties.
 *
 * The properties are read from the deployment-wide plugin configuration (the same source a
 * Formcycle customization form would write) using CodBi-style keys so no third-party vendor name
 * ever appears in Confluence-able configuration docs or in the CodBi source.
 *
 * Two key families are supported, in this precedence order (higher wins):
 *
 * 1. **Flat CodBi plugin-config keys** (the ones an administrator enters in the Formcycle
 *    customization / plugin-config form):
 *
 *    ```
 *    Guardian_Endpoint                     = GLOBAL | EU          (default GLOBAL)
 *    Guardian_Version                      = V1 | V2             (default V2)
 *    Guardian_Scope                        = OFF|ALL|PUBLISHED_ONLY|INTERNAL_ONLY
 *                                                                 (default ALL)
 *    Guardian_Corner                       = BOTTOM_RIGHT|BOTTOM_LEFT|TOP_RIGHT|TOP_LEFT
 *                                                                 (default BOTTOM_RIGHT)
 *    Guardian_Sitekey                      = <sitekey>            (default "")
 *    Guardian_Secret                       = <secret>             (default "")
 *    Guardian_SdkUrlV2                     = <SDK url>            (default pinned @friendlycaptcha/sdk@1.1.1)
 *    Guardian_SdkSriV2                     = <sha384-SRI>         (default digest of the pinned V2 build)
 *    Guardian_SdkUrlV1Module               = <SDK url>            (default pinned friendly-challenge@0.9.16 module)
 *    Guardian_SdkSriV1Module               = <sha384-SRI>         (default digest of the V1 module build)
 *    Guardian_SdkUrlV1Legacy               = <SDK url>            (default pinned friendly-challenge@0.9.16 legacy)
 *    Guardian_SdkSriV1Legacy               = <sha384-SRI>         (default digest of the V1 legacy build)
 *    ```
 *
 * 2. **Dotted system-property keys** (the plan's original layout, kept as a fallback):
 *
 *    ```
 *    de.xima.fc.plugin.codbi.guardian.endpoint                 = ...
 *    de.xima.fc.plugin.codbi.guardian.version                  = ...
 *    de.xima.fc.plugin.codbi.guardian.scope                    = ...
 *    de.xima.fc.plugin.codbi.guardian.corner                   = ...
 *    de.xima.fc.plugin.codbi.guardian.sitekey                  = ...
 *    de.xima.fc.plugin.codbi.guardian.secret                   = ...
 *    de.xima.fc.plugin.codbi.guardian.sdk_url_v2               = ...
 *    de.xima.fc.plugin.codbi.guardian.sdk_sri_v2               = ...
 *    de.xima.fc.plugin.codbi.guardian.sdk_url_v1_module        = ...
 *    de.xima.fc.plugin.codbi.guardian.sdk_sri_v1_module        = ...
 *    de.xima.fc.plugin.codbi.guardian.sdk_url_v1_legacy        = ...
 *    de.xima.fc.plugin.codbi.guardian.sdk_sri_v1_legacy        = ...
 *    ```
 *
 * For the SDK sources an explicit configured URL wins over the pinned default, and its SRI hash is
 * always the configured digest or (when blank) the hardcoded pinned digest — a deployment can never
 * accidentally drop the integrity guarantee by clearing a field. This lets an administrator pin a
 * newer Friendly Captcha release — and the matching digest — without a CodBi update.
 *
 * All keys fall back leniently to defaults, matching the Formcycle customization form behaviour.
 *
 * @since 1.1.0
 */
class GuardianCredentialResolver(private val lookup: (String) -> String?) {

  companion object {
    /** Property-name prefix shared by all guardian deployment properties. */
    const val PROPERTY_PREFIX: String = "de.xima.fc.plugin.codbi.guardian"

    const val PROP_SITEKEY: String = "$PROPERTY_PREFIX.sitekey"
    const val PROP_SECRET: String = "$PROPERTY_PREFIX.secret"
    const val PROP_ENDPOINT: String = "$PROPERTY_PREFIX.endpoint"
    const val PROP_VERSION: String = "$PROPERTY_PREFIX.version"
    const val PROP_SCOPE: String = "$PROPERTY_PREFIX.scope"
    const val PROP_CORNER: String = "$PROPERTY_PREFIX.corner"
    const val PROP_WIDGET_CSS: String = "$PROPERTY_PREFIX.widget_css"
    const val PROP_WIDGET_ANIMATION: String = "$PROPERTY_PREFIX.widget_animation"
    const val PROP_WIDGET_DARK_CSS: String = "$PROPERTY_PREFIX.widget_dark_css"
    const val PROP_WIDGET_DARK_ANIMATION: String = "$PROPERTY_PREFIX.widget_dark_animation"
    const val PROP_SDK_URL_V2: String = "$PROPERTY_PREFIX.sdk_url_v2"
    const val PROP_SDK_SRI_V2: String = "$PROPERTY_PREFIX.sdk_sri_v2"
    const val PROP_SDK_URL_V1_MODULE: String = "$PROPERTY_PREFIX.sdk_url_v1_module"
    const val PROP_SDK_SRI_V1_MODULE: String = "$PROPERTY_PREFIX.sdk_sri_v1_module"
    const val PROP_SDK_URL_V1_LEGACY: String = "$PROPERTY_PREFIX.sdk_url_v1_legacy"
    const val PROP_SDK_SRI_V1_LEGACY: String = "$PROPERTY_PREFIX.sdk_sri_v1_legacy"
    const val PROP_MASTER_URL: String = "$PROPERTY_PREFIX.master_url"
    const val PROP_SYNC_TOKEN: String = "$PROPERTY_PREFIX.sync_token"

    // ---- Flat CodBi plugin-config keys (set via the Formcycle customization / plugin-config
    // form). These are the keys an administrator enters in the deployment configuration UI; each
    // maps onto the same value as its dotted counterpart above. The dotted system-property variants
    // remain supported as a fallback so deployments can keep using the plan's property layout.
    const val PROP_SITEKEY_CODBI: String = "Guardian_Sitekey"
    const val PROP_SECRET_CODBI: String = "Guardian_Secret"
    const val PROP_ENDPOINT_CODBI: String = "Guardian_Endpoint"
    const val PROP_VERSION_CODBI: String = "Guardian_Version"
    const val PROP_SCOPE_CODBI: String = "Guardian_Scope"
    const val PROP_CORNER_CODBI: String = "Guardian_Corner"
    const val PROP_WIDGET_CSS_CODBI: String = "Guardian_WidgetCss"
    const val PROP_WIDGET_ANIMATION_CODBI: String = "Guardian_WidgetAnimation"
    const val PROP_WIDGET_DARK_CSS_CODBI: String = "Guardian_WidgetDarkCss"
    const val PROP_WIDGET_DARK_ANIMATION_CODBI: String = "Guardian_WidgetDarkAnimation"
    const val PROP_SDK_URL_V2_CODBI: String = "Guardian_SdkUrlV2"
    const val PROP_SDK_SRI_V2_CODBI: String = "Guardian_SdkSriV2"
    const val PROP_SDK_URL_V1_MODULE_CODBI: String = "Guardian_SdkUrlV1Module"
    const val PROP_SDK_SRI_V1_MODULE_CODBI: String = "Guardian_SdkSriV1Module"
    const val PROP_SDK_URL_V1_LEGACY_CODBI: String = "Guardian_SdkUrlV1Legacy"
    const val PROP_SDK_SRI_V1_LEGACY_CODBI: String = "Guardian_SdkSriV1Legacy"
    const val PROP_MASTER_URL_CODBI: String = "Guardian_MasterUrl"
    const val PROP_SYNC_TOKEN_CODBI: String = "Guardian_SyncToken"

    /**
     * Builds a resolver backed by a [Properties] source (e.g. the plugin's `configData.properties`).
     */
    @JvmStatic
    fun fromProperties(properties: Properties): GuardianCredentialResolver =
        GuardianCredentialResolver { key -> properties.getProperty(key)?.trim()?.ifEmpty { null } }

    /**
     * Builds a resolver backed by [System.getProperty]. Useful for tests and for deployments that
     * configure the guardian via JVM system properties.
     */
    @JvmStatic
    fun fromSystem(): GuardianCredentialResolver =
        GuardianCredentialResolver { key -> System.getProperty(key)?.trim()?.ifEmpty { null } }

    private fun String?.nullIfBlank(): String? = this?.takeIf { it.isNotBlank() }
  }

  /**
   * Resolves the full guardian configuration. Never returns `null`; when the deployment is not
   * configured ([GuardianCredentials.isConfigured] is `false`) the guardian is simply disabled.
   *
   * Each value prefers the flat CodBi plugin-config key ([PROP_SITEKEY_CODBI] etc.) — the ones an
   * administrator can enter in the Formcycle customization / plugin-config form — and falls back to
   * the dotted system-property key so deployments that use the plan's property layout keep working.
   */
  fun resolve(): GuardianCredentials =
      GuardianCredentials(
          siteKey = valueOf(PROP_SITEKEY, PROP_SITEKEY_CODBI).nullIfBlank() ?: "",
          secret = valueOf(PROP_SECRET, PROP_SECRET_CODBI).nullIfBlank() ?: "",
          endpoint = GuardianEndpoint.fromWire(valueOf(PROP_ENDPOINT, PROP_ENDPOINT_CODBI)),
          version = GuardianVersion.fromWire(valueOf(PROP_VERSION, PROP_VERSION_CODBI)),
          scope = CodbiFormProtectionScope.fromWire(valueOf(PROP_SCOPE, PROP_SCOPE_CODBI)),
          corner = GuardianCorner.fromWire(valueOf(PROP_CORNER, PROP_CORNER_CODBI)),
          widgetCss = valueOf(PROP_WIDGET_CSS, PROP_WIDGET_CSS_CODBI).nullIfBlank() ?: "",
          widgetAnimation = valueOf(PROP_WIDGET_ANIMATION, PROP_WIDGET_ANIMATION_CODBI).nullIfBlank() ?: "",
          widgetDarkCss = valueOf(PROP_WIDGET_DARK_CSS, PROP_WIDGET_DARK_CSS_CODBI).nullIfBlank() ?: "",
          widgetDarkAnimation =
              valueOf(PROP_WIDGET_DARK_ANIMATION, PROP_WIDGET_DARK_ANIMATION_CODBI).nullIfBlank() ?: "",
          // Challenge-SDK sources: an explicit URL wins, otherwise the currently pinned jsDelivr
          // default keeps the pre-existing behaviour. The SRI hash defaults to the digest that
          // matches that pinned default; an empty hash simply disables the integrity attribute.
          sdkV2 =
              GuardianSdkSource(
                  url = valueOf(PROP_SDK_URL_V2, PROP_SDK_URL_V2_CODBI).nullIfBlank()
                      ?: GuardianSdkSource.DEFAULT_V2.url,
                  hash = valueOf(PROP_SDK_SRI_V2, PROP_SDK_SRI_V2_CODBI)
                      ?: GuardianSdkSource.DEFAULT_V2.hash,
              ),
          sdkV1Module =
              GuardianSdkSource(
                  url = valueOf(PROP_SDK_URL_V1_MODULE, PROP_SDK_URL_V1_MODULE_CODBI).nullIfBlank()
                      ?: GuardianSdkSource.DEFAULT_V1_MODULE.url,
                  hash = valueOf(PROP_SDK_SRI_V1_MODULE, PROP_SDK_SRI_V1_MODULE_CODBI)
                      ?: GuardianSdkSource.DEFAULT_V1_MODULE.hash,
              ),
          sdkV1Legacy =
              GuardianSdkSource(
                  url = valueOf(PROP_SDK_URL_V1_LEGACY, PROP_SDK_URL_V1_LEGACY_CODBI).nullIfBlank()
                      ?: GuardianSdkSource.DEFAULT_V1_LEGACY.url,
                  hash = valueOf(PROP_SDK_SRI_V1_LEGACY, PROP_SDK_SRI_V1_LEGACY_CODBI)
                      ?: GuardianSdkSource.DEFAULT_V1_LEGACY.hash,
              ),
          masterUrl = valueOf(PROP_MASTER_URL, PROP_MASTER_URL_CODBI).nullIfBlank() ?: "",
          syncToken = valueOf(PROP_SYNC_TOKEN, PROP_SYNC_TOKEN_CODBI).nullIfBlank() ?: "",
      )

  /**
   * Resolves a single setting, preferring the [codbiKey] (flat plugin-config key) over the
   * [dottedKey] (system-property style key). The CodBi key wins so an admin's plugin-config entry is
   * authoritative even when the same deployment also carries system properties.
   */
  private fun valueOf(dottedKey: String, codbiKey: String): String? =
      lookup(codbiKey) ?: lookup(dottedKey)
}