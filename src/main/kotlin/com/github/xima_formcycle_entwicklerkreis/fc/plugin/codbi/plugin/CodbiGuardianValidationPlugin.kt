package com.github.xima_formcycle_entwicklerkreis.fc.plugin.codbi.plugin

import com.github.xima_formcycle_entwicklerkreis.fc.plugin.codbi.localize
import com.github.xima_formcycle_entwicklerkreis.fc.plugin.codbi.logic.guard.GuardianFormValidation
import java.io.Serializable
import de.xima.fc.interfaces.plugin.param.form.IFormLifecycleShouldExecuteParams
import de.xima.fc.interfaces.plugin.param.form.IPluginFormPreProcessParams
import de.xima.fc.interfaces.plugin.retval.form.IPluginFormPreProcessRetVal
import de.xima.fc.plugin.interfaces.form.IPluginFormPreProcess
import java.util.Locale

/**
 * FORMCYCLE form **pre-process** plugin that enforces the guardian (anti-bot) proof on every
 * submission of a protected form.
 *
 * This is the missing "always-on" half of the protection: previously the token was only verified by
 * the Guardian workflow node, so a form that merely enabled the "Schutzprüfung" property rendered the
 * widget but never called the proof vendor's `siteverify` endpoint. This plugin runs the same
 * verification [GuardianFormValidation] from the submission pre-process phase and aborts processing
 * when the proof is missing or invalid.
 *
 * Auto-discovered by FORMCYCLE like the other plugin classes (it implements a plugin interface); no
 * explicit registration entry is required.
 *
 * @since 1.1.0
 */
class CodbiGuardianValidationPlugin : IPluginFormPreProcess {

  override fun getName(): String = PLUGIN_ID

  override fun getDisplayName(locale: Locale?): String =
      localize(NAME_KEY, locale ?: Locale.ENGLISH, "Guardian form validation")

  override fun getDescription(locale: Locale?): String =
      localize(
          DESC_KEY,
          locale ?: Locale.ENGLISH,
          "Validates the bot-protection proof on every submission of a protected form.")

  override fun shouldExecute(params: IFormLifecycleShouldExecuteParams?): Boolean = true

  override fun execute(params: IPluginFormPreProcessParams): IPluginFormPreProcessRetVal {
    val check = GuardianFormValidation.default.check(params)
    return object : IPluginFormPreProcessRetVal {
      override fun getContinueProcessing(): Boolean = check.continueProcessing

      /** No session attributes: this plugin only decides whether processing continues. */
      override fun getSessionAttributeMap(): Map<String, Serializable> = emptyMap()
    }
  }

  private companion object {
    /** Stable plugin id (must never change once deployed). */
    const val PLUGIN_ID: String =
        "com.github.xima_formcycle_entwicklerkreis.fc.plugin.codbi.CodbiGuardianValidation"

    const val NAME_KEY: String = "plugin.form_validation.name"
    const val DESC_KEY: String = "plugin.form_validation.desc"
  }
}
