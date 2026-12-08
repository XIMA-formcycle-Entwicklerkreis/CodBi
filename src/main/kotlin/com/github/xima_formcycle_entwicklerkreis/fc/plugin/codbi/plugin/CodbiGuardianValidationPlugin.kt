package com.github.xima_formcycle_entwicklerkreis.fc.plugin.codbi.plugin

import com.github.xima_formcycle_entwicklerkreis.fc.plugin.codbi.localize
import com.github.xima_formcycle_entwicklerkreis.fc.plugin.codbi.logic.guard.GuardianFormValidation
import de.xima.fc.interfaces.plugin.param.form.IFormLifecycleShouldExecuteParams
import de.xima.fc.interfaces.plugin.param.form.IPluginFormPreProcessParams
import de.xima.fc.interfaces.plugin.retval.form.IPluginFormPreProcessRetVal
import de.xima.fc.plugin.interfaces.form.IPluginFormPreProcess
import de.xima.fc.plugin.models.retval.form.PluginGenericFormProcessingRetVal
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

  /**
   * Runs the always-on guard check and returns **FORMCYCLE's own** result object.
   *
   * The returned value is stored in the `FormProcessData` that a frontend server receives from the
   * master over Simon (plain Java serialization). Two hard requirements follow from that, each of
   * which produced a blank page after EVERY frontend submission:
   *
   * 1. **Nothing unserializable may be captured.** An anonymous `object : IPluginFormPreProcessRetVal`
   *    that captured the `GuardianFormValidation.SubmissionCheck` result failed with
   *    `NotSerializableException: GuardianFormValidation$SubmissionCheck`.
   * 2. **Every class in the stream must be loadable by the FRONTEND's webapp classloader.** Plugin
   *    classes live in the plugin classloader there, so even a serializable plugin class (e.g.
   *    `CodbiGuardianValidationPlugin$execute$1`) failed with
   *    `ClassNotFoundException: …CodbiGuardianValidationPlugin$execute$1`
   *    while deserializing `FormProcessData`.
   *
   * Returning [`PluginGenericFormProcessingRetVal`] — a FORMCYCLE class that is already on the
   * frontend's classpath — satisfies both: the stream contains only FORMCYCLE and JDK types.
   */
  override fun execute(params: IPluginFormPreProcessParams): IPluginFormPreProcessRetVal =
      PluginGenericFormProcessingRetVal(
          GuardianFormValidation.default.check(params).continueProcessing)

  private companion object {
    /** Stable plugin id (must never change once deployed). */
    const val PLUGIN_ID: String =
        "com.github.xima_formcycle_entwicklerkreis.fc.plugin.codbi.CodbiGuardianValidation"

    const val NAME_KEY: String = "plugin.form_validation.name"
    const val DESC_KEY: String = "plugin.form_validation.desc"
  }
}
