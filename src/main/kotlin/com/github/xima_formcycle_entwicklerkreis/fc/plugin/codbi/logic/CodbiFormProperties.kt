package com.github.xima_formcycle_entwicklerkreis.fc.plugin.codbi.logic

import com.github.xima_formcycle_entwicklerkreis.fc.plugin.codbi.logic.guard.GuardianScopeResolver
import com.github.xima_formcycle_entwicklerkreis.fc.plugin.codbi.model.CodbiConfigTemplate
import com.github.xima_formcycle_entwicklerkreis.fc.plugin.codbi.model.Constants.DESIGNER_PROPERTY_CONFIG_TEMPLATE
import com.github.xima_formcycle_entwicklerkreis.fc.plugin.codbi.model.Constants.DESIGNER_PROPERTY_CONFIG_TEMPLATE_DEFAULT
import com.github.xima_formcycle_entwicklerkreis.fc.plugin.codbi.model.Constants.DESIGNER_PROPERTY_DISABLE_LOADER
import com.github.xima_formcycle_entwicklerkreis.fc.plugin.codbi.model.Constants.DESIGNER_PROPERTY_DISABLE_LOADER_DEFAULT
import com.github.xima_formcycle_entwicklerkreis.fc.plugin.codbi.model.Constants.DESIGNER_PROPERTY_GUARD_CORNER
import com.github.xima_formcycle_entwicklerkreis.fc.plugin.codbi.model.Constants.DESIGNER_PROPERTY_GUARD_CORNER_DEFAULT
import com.github.xima_formcycle_entwicklerkreis.fc.plugin.codbi.model.Constants.DESIGNER_PROPERTY_GUARD_HONEYPOT_COUNT
import com.github.xima_formcycle_entwicklerkreis.fc.plugin.codbi.model.Constants.DESIGNER_PROPERTY_GUARD_HONEYPOT_COUNT_DEFAULT
import com.github.xima_formcycle_entwicklerkreis.fc.plugin.codbi.model.Constants.DESIGNER_PROPERTY_GUARD_HONEYPOT_MAX
import com.github.xima_formcycle_entwicklerkreis.fc.plugin.codbi.model.Constants.DESIGNER_PROPERTY_GUARD_HONEYPOT_MAX_DEFAULT
import com.github.xima_formcycle_entwicklerkreis.fc.plugin.codbi.model.Constants.DESIGNER_PROPERTY_GUARD_HONEYPOT_MIN
import com.github.xima_formcycle_entwicklerkreis.fc.plugin.codbi.model.Constants.DESIGNER_PROPERTY_GUARD_HONEYPOT_MIN_DEFAULT
import com.github.xima_formcycle_entwicklerkreis.fc.plugin.codbi.model.Constants.DESIGNER_PROPERTY_GUARD_HONEYPOT_RANDOM
import com.github.xima_formcycle_entwicklerkreis.fc.plugin.codbi.model.Constants.DESIGNER_PROPERTY_GUARD_HONEYPOT_RANDOM_DEFAULT
import com.github.xima_formcycle_entwicklerkreis.fc.plugin.codbi.model.Constants.DESIGNER_PROPERTY_GUARD_HONEYPOT_SWITCH
import com.github.xima_formcycle_entwicklerkreis.fc.plugin.codbi.model.Constants.DESIGNER_PROPERTY_GUARD_HONEYPOT_SWITCH_DEFAULT
import com.github.xima_formcycle_entwicklerkreis.fc.plugin.codbi.model.Constants.DESIGNER_PROPERTY_GUARD_SECRET
import com.github.xima_formcycle_entwicklerkreis.fc.plugin.codbi.model.Constants.DESIGNER_PROPERTY_GUARD_SECRET_DEFAULT
import com.github.xima_formcycle_entwicklerkreis.fc.plugin.codbi.model.Constants.DESIGNER_PROPERTY_GUARD_SITEKEY
import com.github.xima_formcycle_entwicklerkreis.fc.plugin.codbi.model.Constants.DESIGNER_PROPERTY_GUARD_SITEKEY_DEFAULT
import com.github.xima_formcycle_entwicklerkreis.fc.plugin.codbi.model.Constants.DESIGNER_PROPERTY_GUARD_SWITCH
import com.github.xima_formcycle_entwicklerkreis.fc.plugin.codbi.model.Constants.DESIGNER_PROPERTY_GUARD_SWITCH_DEFAULT
import com.github.xima_formcycle_entwicklerkreis.fc.plugin.codbi.model.Constants.DESIGNER_PROPERTY_GUARD_WIDGET_ANIMATION
import com.github.xima_formcycle_entwicklerkreis.fc.plugin.codbi.model.Constants.DESIGNER_PROPERTY_GUARD_WIDGET_ANIMATION_DEFAULT
import com.github.xima_formcycle_entwicklerkreis.fc.plugin.codbi.model.Constants.DESIGNER_PROPERTY_GUARD_WIDGET_CSS
import com.github.xima_formcycle_entwicklerkreis.fc.plugin.codbi.model.Constants.DESIGNER_PROPERTY_GUARD_WIDGET_CSS_DEFAULT
import com.github.xima_formcycle_entwicklerkreis.fc.plugin.codbi.model.Constants.DESIGNER_PROPERTY_GUARD_WIDGET_DARK_ANIMATION
import com.github.xima_formcycle_entwicklerkreis.fc.plugin.codbi.model.Constants.DESIGNER_PROPERTY_GUARD_WIDGET_DARK_ANIMATION_DEFAULT
import com.github.xima_formcycle_entwicklerkreis.fc.plugin.codbi.model.Constants.DESIGNER_PROPERTY_GUARD_WIDGET_DARK_CSS
import com.github.xima_formcycle_entwicklerkreis.fc.plugin.codbi.model.Constants.DESIGNER_PROPERTY_GUARD_WIDGET_DARK_CSS_DEFAULT
import com.github.xima_formcycle_entwicklerkreis.fc.plugin.codbi.model.Constants.DESIGNER_PROPERTY_ENABLE_CODBI
import com.github.xima_formcycle_entwicklerkreis.fc.plugin.codbi.model.Constants.DESIGNER_PROPERTY_ENABLE_CODBI_DEFAULT
import com.github.xima_formcycle_entwicklerkreis.fc.plugin.codbi.model.Constants.DESIGNER_PROPERTY_GIT_BRANCH
import com.github.xima_formcycle_entwicklerkreis.fc.plugin.codbi.model.Constants.DESIGNER_PROPERTY_GIT_BRANCH_DEFAULT
import com.github.xima_formcycle_entwicklerkreis.fc.plugin.codbi.model.Constants.DESIGNER_PROPERTY_GIT_PASSWORD
import com.github.xima_formcycle_entwicklerkreis.fc.plugin.codbi.model.Constants.DESIGNER_PROPERTY_GIT_PASSWORD_DEFAULT
import com.github.xima_formcycle_entwicklerkreis.fc.plugin.codbi.model.Constants.DESIGNER_PROPERTY_GIT_REPO_URL
import com.github.xima_formcycle_entwicklerkreis.fc.plugin.codbi.model.Constants.DESIGNER_PROPERTY_GIT_REPO_URL_DEFAULT
import com.github.xima_formcycle_entwicklerkreis.fc.plugin.codbi.model.Constants.DESIGNER_PROPERTY_GIT_TOKEN
import com.github.xima_formcycle_entwicklerkreis.fc.plugin.codbi.model.Constants.DESIGNER_PROPERTY_GIT_TOKEN_DEFAULT
import com.github.xima_formcycle_entwicklerkreis.fc.plugin.codbi.model.Constants.DESIGNER_PROPERTY_GIT_USERNAME
import com.github.xima_formcycle_entwicklerkreis.fc.plugin.codbi.model.Constants.DESIGNER_PROPERTY_GIT_USERNAME_DEFAULT
import com.github.xima_formcycle_entwicklerkreis.fc.plugin.codbi.model.Constants.DESIGNER_PROPERTY_MARK_ELEMENTS
import com.github.xima_formcycle_entwicklerkreis.fc.plugin.codbi.model.Constants.DESIGNER_PROPERTY_MARK_ELEMENTS_DEFAULT
import com.github.xima_formcycle_entwicklerkreis.fc.plugin.codbi.model.Constants.DESIGNER_PROPERTY_MARK_LABELS
import com.github.xima_formcycle_entwicklerkreis.fc.plugin.codbi.model.Constants.DESIGNER_PROPERTY_MARK_LABELS_DEFAULT
import com.github.xima_formcycle_entwicklerkreis.fc.plugin.codbi.model.Constants.DESIGNER_PROPERTY_PREVIEW_ELEMENTS
import com.github.xima_formcycle_entwicklerkreis.fc.plugin.codbi.model.Constants.DESIGNER_PROPERTY_PREVIEW_ELEMENTS_DEFAULT
import com.github.xima_formcycle_entwicklerkreis.fc.plugin.codbi.model.Constants.DESIGNER_PROPERTY_STANDARDS
import com.github.xima_formcycle_entwicklerkreis.fc.plugin.codbi.model.Constants.DESIGNER_PROPERTY_STANDARDS_DEFAULT
import de.xima.fc.form.common.models.XFormProperties
import java.util.Locale.ROOT

/**
 * Wraps an [XFormProperties] object and exposes methods to access properties specific to the code
 * library.
 *
 * @since 1.0.0
 */
internal class CodbiFormProperties(private val properties: XFormProperties) {
  /** Whether the code library is enabled for the form. */
  val enabled
    get(): Boolean =
        booleanProperty(DESIGNER_PROPERTY_ENABLE_CODBI, DESIGNER_PROPERTY_ENABLE_CODBI_DEFAULT)

  /**
   * Whether the designer should paint CodBi overlays onto the design canvas ("mark CodBi elements"
   * mode). This only affects the designer UI; the published form is unaffected.
   */
  val markElements
    get(): Boolean =
        booleanProperty(DESIGNER_PROPERTY_MARK_ELEMENTS, DESIGNER_PROPERTY_MARK_ELEMENTS_DEFAULT)

  /**
   * Whether markers should show their entire text without hovering. Only affects the designer UI.
   */
  val markLabels
    get(): Boolean =
        booleanProperty(DESIGNER_PROPERTY_MARK_LABELS, DESIGNER_PROPERTY_MARK_LABELS_DEFAULT)

  /**
   * Designer "Preview mode": when enabled, a preview switch appears on every form element in the
   * design canvas so each element's CodBi functionalities can be previewed in isolation. Only
   * affects the designer UI; the published form is unaffected.
   */
  val previewElements
    get(): Boolean =
        booleanProperty(
            DESIGNER_PROPERTY_PREVIEW_ELEMENTS, DESIGNER_PROPERTY_PREVIEW_ELEMENTS_DEFAULT)

  /**
   * Whether the CodBi loading animation is disabled for ALL CodBi elements of the form (the
   * "disable loader" switch in the CodBi form panel). This overrides the plugin-level
   * `DISABLE_LOADER` property but is itself overridden by a per-element `data-cb-LOADER="none"`.
   */
  val disableLoader
    get(): Boolean =
        booleanProperty(DESIGNER_PROPERTY_DISABLE_LOADER, DESIGNER_PROPERTY_DISABLE_LOADER_DEFAULT)

  /** The configuration template for the code library, if any. */
  val configTemplate
    get(): CodbiConfigTemplate =
        enumProperty<CodbiConfigTemplate>(
            DESIGNER_PROPERTY_CONFIG_TEMPLATE,
            DESIGNER_PROPERTY_CONFIG_TEMPLATE_DEFAULT,
            { it.value })

  /**
   * The per-form guardian (anti-bot) 3-way switch: whether this form overrides the plugin-level
   * protection scope. Defaults to [GuardianScopeResolver.GuardSwitch.AUTO] (inherit the global
   * scope).
   */
  val guardSwitch
    get(): GuardianScopeResolver.GuardSwitch =
        enumProperty<GuardianScopeResolver.GuardSwitch>(
            DESIGNER_PROPERTY_GUARD_SWITCH,
            DESIGNER_PROPERTY_GUARD_SWITCH_DEFAULT,
            { it.wireValue })

  /**
   * The per-form override of the guardian widget's custom **light-mode CSS** stylesheet (encoded with
   * the CodBi stylesheet dialect, see the shared CSS editor). When empty the plugin-level
   * `Guardian_WidgetCss` default applies.
   */
  val guardWidgetCss
    get(): String =
        stringProperty(DESIGNER_PROPERTY_GUARD_WIDGET_CSS, DESIGNER_PROPERTY_GUARD_WIDGET_CSS_DEFAULT)

  /**
   * The per-form override of the guardian widget's custom **light-mode entrance animation** (a CSS
   * animation stylesheet containing `@keyframes`). When empty the plugin-level
   * `Guardian_WidgetAnimation` default applies.
   */
  val guardWidgetAnimation
    get(): String = stringProperty(
        DESIGNER_PROPERTY_GUARD_WIDGET_ANIMATION, DESIGNER_PROPERTY_GUARD_WIDGET_ANIMATION_DEFAULT)

  /**
   * The per-form override of the guardian widget's custom **dark-mode CSS** stylesheet. When empty
   * the plugin-level `Guardian_WidgetDarkCss` default applies.
   */
  val guardWidgetDarkCss
    get(): String =
        stringProperty(
            DESIGNER_PROPERTY_GUARD_WIDGET_DARK_CSS, DESIGNER_PROPERTY_GUARD_WIDGET_DARK_CSS_DEFAULT)

  /**
   * The per-form override of the guardian widget's custom **dark-mode entrance animation** (a CSS
   * animation stylesheet containing `@keyframes`). When empty the plugin-level
   * `Guardian_WidgetDarkAnimation` default applies.
   */
  val guardWidgetDarkAnimation
    get(): String = stringProperty(
        DESIGNER_PROPERTY_GUARD_WIDGET_DARK_ANIMATION,
        DESIGNER_PROPERTY_GUARD_WIDGET_DARK_ANIMATION_DEFAULT)

  /**
   * The per-form **Friendly Captcha sitekey**. Non-blank values win over the mandant configuration
   * page, the system-wide configuration and the deployment plugin property; an empty value inherits
   * the next layer.
   */
  val guardSitekey
    get(): String =
        stringProperty(DESIGNER_PROPERTY_GUARD_SITEKEY, DESIGNER_PROPERTY_GUARD_SITEKEY_DEFAULT)

  /**
   * The per-form **Friendly Captcha secret** (server-only). Same precedence as [guardSitekey]: a
   * non-blank value wins over the mandant and system configuration and the plugin property.
   */
  val guardSecret
    get(): String =
        stringProperty(DESIGNER_PROPERTY_GUARD_SECRET, DESIGNER_PROPERTY_GUARD_SECRET_DEFAULT)

  /**
   * Per-form 3-way switch of the **honeypot** module ([GuardianScopeResolver.GuardSwitch]):
   * `AUTO` inherits the configured scope, `ON` injects decoys for this form regardless of it, `OFF`
   * disables the decoys for this form.
   */
  val guardHoneypotSwitch
    get(): GuardianScopeResolver.GuardSwitch =
        enumProperty<GuardianScopeResolver.GuardSwitch>(
            DESIGNER_PROPERTY_GUARD_HONEYPOT_SWITCH,
            DESIGNER_PROPERTY_GUARD_HONEYPOT_SWITCH_DEFAULT,
            { it.wireValue })

  /** Per-form decoy count override; `null` = inherit the configured count. */
  val guardHoneypotCount
    get(): Int? =
        stringProperty(DESIGNER_PROPERTY_GUARD_HONEYPOT_COUNT, DESIGNER_PROPERTY_GUARD_HONEYPOT_COUNT_DEFAULT)
            .trim()
            .toIntOrNull()
            ?.takeIf { it > 0 }

  /** Whether the per-form decoy count is randomised between [guardHoneypotMin] and [guardHoneypotMax]. */
  val guardHoneypotRandom
    get(): Boolean =
        booleanProperty(
            DESIGNER_PROPERTY_GUARD_HONEYPOT_RANDOM, DESIGNER_PROPERTY_GUARD_HONEYPOT_RANDOM_DEFAULT)

  /** Lower bound of the per-form random range; `null` = inherit the configured bound. */
  val guardHoneypotMin
    get(): Int? =
        stringProperty(DESIGNER_PROPERTY_GUARD_HONEYPOT_MIN, DESIGNER_PROPERTY_GUARD_HONEYPOT_MIN_DEFAULT)
            .trim()
            .toIntOrNull()
            ?.takeIf { it > 0 }

  /** Upper bound of the per-form random range; `null` = inherit the configured bound. */
  val guardHoneypotMax
    get(): Int? =
        stringProperty(DESIGNER_PROPERTY_GUARD_HONEYPOT_MAX, DESIGNER_PROPERTY_GUARD_HONEYPOT_MAX_DEFAULT)
            .trim()
            .toIntOrNull()
            ?.takeIf { it > 0 }

  /**
   * The per-form override of the guardian widget's pinned **screen corner** (see [GuardianCorner]).
   * The empty string means "no form-level override; inherit the plugin-level `Guardian_Corner`
   * default". A non-blank value is one of the persisted corner wire values
   * (`BOTTOM_RIGHT`/`BOTTOM_LEFT`/`TOP_RIGHT`/`TOP_LEFT`) and overrides the plugin default for THIS
   * form via [GuardianCredentials.withWidgetOverrides].
   */
  val guardCorner
    get(): String =
        stringProperty(DESIGNER_PROPERTY_GUARD_CORNER, DESIGNER_PROPERTY_GUARD_CORNER_DEFAULT)

  /** The standard configurations to use. */
  val standards
    get(): String = stringProperty(DESIGNER_PROPERTY_STANDARDS, DESIGNER_PROPERTY_STANDARDS_DEFAULT)

  /**
   * The Forgejo/Gitea (or GitHub/GitLab-compatible) repository URL the form's designer JS/CSS and
   * file-management files are pulled from. Empty = repository sync not configured for this form.
   */
  val gitRepoUrl
    get(): String = stringProperty(DESIGNER_PROPERTY_GIT_REPO_URL, DESIGNER_PROPERTY_GIT_REPO_URL_DEFAULT)

  /** The repository branch the backend pulls from (defaults to `main`). */
  val gitBranch
    get(): String = stringProperty(DESIGNER_PROPERTY_GIT_BRANCH, DESIGNER_PROPERTY_GIT_BRANCH_DEFAULT)

  /**
   * API access token for private repositories. Persisted in the form definition exactly like
   * [guardSecret]; an empty value means "unauthenticated access" (public repositories only).
   */
  val gitToken
    get(): String = stringProperty(DESIGNER_PROPERTY_GIT_TOKEN, DESIGNER_PROPERTY_GIT_TOKEN_DEFAULT)

  /**
   * Optional HTTP basic-auth user. When both [gitUsername] and [gitPassword] are set, the backend
   * authenticates with `Authorization: Basic <base64(user:pass)>` instead of the token header.
   */
  val gitUsername
    get(): String = stringProperty(DESIGNER_PROPERTY_GIT_USERNAME, DESIGNER_PROPERTY_GIT_USERNAME_DEFAULT)

  /** Optional HTTP basic-auth password. Never sent back to the UI. */
  val gitPassword
    get(): String = stringProperty(DESIGNER_PROPERTY_GIT_PASSWORD, DESIGNER_PROPERTY_GIT_PASSWORD_DEFAULT)

  /**
   * Gets a boolean value at the given key from the form properties, falling back to the default if
   * unavailable.
   *
   * @param key The key of the property.
   * @param defaultValue The default value to return when the property is not set, e.g. `0` for
   *   `false`.
   * @return The boolean value at the given key, or the default value if the property is not set.
   */
  private fun booleanProperty(key: String, defaultValue: String): Boolean {
    val value = stringProperty(key, defaultValue)
    return convertToBoolean(value)
  }

  /**
   * Gets a string value at the given key from the form properties, falling back to the default if
   * unavailable.
   *
   * @param key The key of the property.
   * @param defaultValue The default value to return when the property is not set.
   * @return The string value at the given key, or the default value if the property is not set.
   */
  private fun stringProperty(key: String, defaultValue: String): String {
    return properties.getProperty(key).getDefaultString(defaultValue)
  }

  /**
   * Gets an enum constant at the given key from the form properties. Reads the string value of the
   * property at the key, then chooses the enum constant whose `by` function returns the same value.
   *
   * @param key The key of the property.
   * @param defaultValue The default value to return when the property is not set.
   * @param by A function that returns the string representation of an enum constant.
   */
  private inline fun <reified E : Enum<E>> enumProperty(
      key: String,
      defaultValue: String,
      by: (E) -> String
  ): E {
    val value = stringProperty(key, defaultValue)
    return enumValues<E>().firstOrNull { by(it) == value }
        ?: enumValues<E>().firstOrNull { by(it) == defaultValue }
        ?: throw IllegalArgumentException("Illegal default enum value $defaultValue")
  }

  /**
   * Converts a string representing a boolean value to a boolean, using the convention as employed
   * by the formcycle form designer.
   */
  private fun convertToBoolean(value: String): Boolean {
    return when (value.lowercase(ROOT)) {
      "",
      "false",
      "0" -> false
      else -> true
    }
  }
}
