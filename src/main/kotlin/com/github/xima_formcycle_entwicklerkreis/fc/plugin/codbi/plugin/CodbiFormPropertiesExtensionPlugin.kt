package com.github.xima_formcycle_entwicklerkreis.fc.plugin.codbi.plugin

import com.github.xima_formcycle_entwicklerkreis.fc.plugin.codbi.localize
import com.github.xima_formcycle_entwicklerkreis.fc.plugin.codbi.model.Constants.DESIGNER_PROPERTY_CONFIG_TEMPLATE
import com.github.xima_formcycle_entwicklerkreis.fc.plugin.codbi.model.Constants.DESIGNER_PROPERTY_CONFIG_TEMPLATE_DEFAULT
import com.github.xima_formcycle_entwicklerkreis.fc.plugin.codbi.model.Constants.DESIGNER_PROPERTY_DISABLE_LOADER
import com.github.xima_formcycle_entwicklerkreis.fc.plugin.codbi.model.Constants.DESIGNER_PROPERTY_DISABLE_LOADER_DEFAULT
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
import com.github.xima_formcycle_entwicklerkreis.fc.plugin.codbi.model.Constants.DESIGNER_PROPERTY_GUARD_HONEYPOT_COUNT
import com.github.xima_formcycle_entwicklerkreis.fc.plugin.codbi.model.Constants.DESIGNER_PROPERTY_GUARD_HONEYPOT_COUNT_DEFAULT
import com.github.xima_formcycle_entwicklerkreis.fc.plugin.codbi.model.Constants.DESIGNER_PROPERTY_GUARD_HONEYPOT_MAX
import com.github.xima_formcycle_entwicklerkreis.fc.plugin.codbi.model.Constants.DESIGNER_PROPERTY_GUARD_HONEYPOT_MAX_DEFAULT
import com.github.xima_formcycle_entwicklerkreis.fc.plugin.codbi.model.Constants.DESIGNER_PROPERTY_GUARD_HONEYPOT_MIN
import com.github.xima_formcycle_entwicklerkreis.fc.plugin.codbi.model.Constants.DESIGNER_PROPERTY_GUARD_HONEYPOT_MIN_DEFAULT
import com.github.xima_formcycle_entwicklerkreis.fc.plugin.codbi.model.Constants.DESIGNER_PROPERTY_GUARD_HONEYPOT_RANDOM
import com.github.xima_formcycle_entwicklerkreis.fc.plugin.codbi.model.Constants.DESIGNER_PROPERTY_GUARD_HONEYPOT_RANDOM_DEFAULT
import com.github.xima_formcycle_entwicklerkreis.fc.plugin.codbi.model.Constants.DESIGNER_PROPERTY_GUARD_HONEYPOT_SECTION
import com.github.xima_formcycle_entwicklerkreis.fc.plugin.codbi.model.Constants.DESIGNER_PROPERTY_GUARD_HONEYPOT_SWITCH
import com.github.xima_formcycle_entwicklerkreis.fc.plugin.codbi.model.Constants.DESIGNER_PROPERTY_GUARD_HONEYPOT_SWITCH_DEFAULT
import com.github.xima_formcycle_entwicklerkreis.fc.plugin.codbi.model.Constants.DESIGNER_PROPERTY_GUARD_SECRET
import com.github.xima_formcycle_entwicklerkreis.fc.plugin.codbi.model.Constants.DESIGNER_PROPERTY_GUARD_SECRET_DEFAULT
import com.github.xima_formcycle_entwicklerkreis.fc.plugin.codbi.model.Constants.DESIGNER_PROPERTY_GUARD_SITEKEY
import com.github.xima_formcycle_entwicklerkreis.fc.plugin.codbi.model.Constants.DESIGNER_PROPERTY_GUARD_SITEKEY_DEFAULT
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
import com.github.xima_formcycle_entwicklerkreis.fc.plugin.codbi.model.Constants.DESIGNER_PROPERTY_SHOW_MATOMO_FIELD_STATS
import com.github.xima_formcycle_entwicklerkreis.fc.plugin.codbi.model.Constants.DESIGNER_PROPERTY_SHOW_MATOMO_FIELD_STATS_DEFAULT
import com.github.xima_formcycle_entwicklerkreis.fc.plugin.codbi.model.Constants.DESIGNER_PROPERTY_STANDARDS
import com.github.xima_formcycle_entwicklerkreis.fc.plugin.codbi.model.Constants.DESIGNER_PROPERTY_STANDARDS_DEFAULT
import com.github.xima_formcycle_entwicklerkreis.fc.plugin.codbi.model.Constants.PLUGIN_FORM_PROPERTIES_EXTENSION_ID
import com.github.xima_formcycle_entwicklerkreis.fc.plugin.codbi.model.EMessageKey.PLUGIN_FORM_PROPERTIES_EXTENSION_DESC
import com.github.xima_formcycle_entwicklerkreis.fc.plugin.codbi.model.EMessageKey.PLUGIN_FORM_PROPERTIES_EXTENSION_NAME
import de.xima.fc.form.common.models.XItemPropertyDesc
import de.xima.fc.interfaces.plugin.param.form.IPluginFormPropertiesExtensionParams
import de.xima.fc.interfaces.plugin.retval.form.IPluginFormPropertiesExtensionRetVal
import de.xima.fc.plugin.interfaces.IFCRemoteSyncPlugin
import de.xima.fc.plugin.interfaces.form.IPluginFormPropertiesExtension
import java.util.*

/**
 * Plugin that makes additional form properties known to the formcycle application.
 *
 * These properties let the user configure the code library dynamically, e.g. whether to enable the
 * code library or which configuration template to use.
 *
 * @since 1.0.0
 */
class CodbiFormPropertiesExtensionPlugin : IPluginFormPropertiesExtension, IFCRemoteSyncPlugin {
  override fun getName(): String {
    // We use a fixed string, not the name of this class via reflection
    // The class might be refactored, but the name must stay the same
    return PLUGIN_FORM_PROPERTIES_EXTENSION_ID
  }

  override fun getDisplayName(locale: Locale?): String {
    return localize(PLUGIN_FORM_PROPERTIES_EXTENSION_NAME, locale ?: Locale.ENGLISH)
  }

  override fun getDescription(locale: Locale?): String {
    return localize(PLUGIN_FORM_PROPERTIES_EXTENSION_DESC, locale ?: Locale.ENGLISH)
  }

  override fun extendFormProperties(
      params: IPluginFormPropertiesExtensionParams?
  ): IPluginFormPropertiesExtensionRetVal {
    return IPluginFormPropertiesExtensionRetVal {
      listOf(
          XItemPropertyDesc(DESIGNER_PROPERTY_ENABLE_CODBI, DESIGNER_PROPERTY_ENABLE_CODBI_DEFAULT),
          XItemPropertyDesc(
              DESIGNER_PROPERTY_MARK_ELEMENTS, DESIGNER_PROPERTY_MARK_ELEMENTS_DEFAULT),
          XItemPropertyDesc(DESIGNER_PROPERTY_MARK_LABELS, DESIGNER_PROPERTY_MARK_LABELS_DEFAULT),
          XItemPropertyDesc(
              DESIGNER_PROPERTY_PREVIEW_ELEMENTS, DESIGNER_PROPERTY_PREVIEW_ELEMENTS_DEFAULT),
          XItemPropertyDesc(
              DESIGNER_PROPERTY_DISABLE_LOADER, DESIGNER_PROPERTY_DISABLE_LOADER_DEFAULT),
          XItemPropertyDesc(
              DESIGNER_PROPERTY_SHOW_MATOMO_FIELD_STATS,
              DESIGNER_PROPERTY_SHOW_MATOMO_FIELD_STATS_DEFAULT),
          XItemPropertyDesc(DESIGNER_PROPERTY_STANDARDS, DESIGNER_PROPERTY_STANDARDS_DEFAULT),
          XItemPropertyDesc(
              DESIGNER_PROPERTY_CONFIG_TEMPLATE, DESIGNER_PROPERTY_CONFIG_TEMPLATE_DEFAULT),
          // Repository-sync configuration (the designer's "Repository Sync" panel persists these).
          XItemPropertyDesc(
              DESIGNER_PROPERTY_GIT_REPO_URL, DESIGNER_PROPERTY_GIT_REPO_URL_DEFAULT),
          XItemPropertyDesc(
              DESIGNER_PROPERTY_GIT_BRANCH, DESIGNER_PROPERTY_GIT_BRANCH_DEFAULT),
          XItemPropertyDesc(
              DESIGNER_PROPERTY_GIT_TOKEN, DESIGNER_PROPERTY_GIT_TOKEN_DEFAULT),
          XItemPropertyDesc(
              DESIGNER_PROPERTY_GIT_USERNAME, DESIGNER_PROPERTY_GIT_USERNAME_DEFAULT),
          XItemPropertyDesc(
              DESIGNER_PROPERTY_GIT_PASSWORD, DESIGNER_PROPERTY_GIT_PASSWORD_DEFAULT),
          XItemPropertyDesc(DESIGNER_PROPERTY_GUARD_SWITCH, DESIGNER_PROPERTY_GUARD_SWITCH_DEFAULT),
          XItemPropertyDesc(
              DESIGNER_PROPERTY_GUARD_SITEKEY, DESIGNER_PROPERTY_GUARD_SITEKEY_DEFAULT),
          XItemPropertyDesc(
              DESIGNER_PROPERTY_GUARD_SECRET, DESIGNER_PROPERTY_GUARD_SECRET_DEFAULT),
          // Honeypot block (separated from the captcha block by the divider row in the panel).
          XItemPropertyDesc(DESIGNER_PROPERTY_GUARD_HONEYPOT_SECTION, ""),
          XItemPropertyDesc(
              DESIGNER_PROPERTY_GUARD_HONEYPOT_SWITCH,
              DESIGNER_PROPERTY_GUARD_HONEYPOT_SWITCH_DEFAULT),
          XItemPropertyDesc(
              DESIGNER_PROPERTY_GUARD_HONEYPOT_COUNT, DESIGNER_PROPERTY_GUARD_HONEYPOT_COUNT_DEFAULT),
          XItemPropertyDesc(
              DESIGNER_PROPERTY_GUARD_HONEYPOT_RANDOM,
              DESIGNER_PROPERTY_GUARD_HONEYPOT_RANDOM_DEFAULT),
          XItemPropertyDesc(
              DESIGNER_PROPERTY_GUARD_HONEYPOT_MIN, DESIGNER_PROPERTY_GUARD_HONEYPOT_MIN_DEFAULT),
          XItemPropertyDesc(
              DESIGNER_PROPERTY_GUARD_HONEYPOT_MAX, DESIGNER_PROPERTY_GUARD_HONEYPOT_MAX_DEFAULT),
          XItemPropertyDesc(
              DESIGNER_PROPERTY_GUARD_WIDGET_CSS, DESIGNER_PROPERTY_GUARD_WIDGET_CSS_DEFAULT),
          XItemPropertyDesc(
              DESIGNER_PROPERTY_GUARD_WIDGET_ANIMATION,
              DESIGNER_PROPERTY_GUARD_WIDGET_ANIMATION_DEFAULT),
          XItemPropertyDesc(
              DESIGNER_PROPERTY_GUARD_WIDGET_DARK_CSS,
              DESIGNER_PROPERTY_GUARD_WIDGET_DARK_CSS_DEFAULT),
          XItemPropertyDesc(
              DESIGNER_PROPERTY_GUARD_WIDGET_DARK_ANIMATION,
              DESIGNER_PROPERTY_GUARD_WIDGET_DARK_ANIMATION_DEFAULT),
          XItemPropertyDesc("LDAP_URL", ""),
          XItemPropertyDesc("LDAP_URL_BACKEND", ""))
    }
  }
}
