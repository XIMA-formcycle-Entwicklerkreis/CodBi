package com.github.xima_formcycle_entwicklerkreis.fc.plugin.codbi.logic.guard

import com.github.xima_formcycle_entwicklerkreis.fc.plugin.codbi.logic.CodbiFormProperties
import de.xima.fc.form.common.models.XFormProperties

import java.util.Properties
import java.util.concurrent.atomic.AtomicReference

/**
 * Holds the deployment-wide guardian (anti-bot) configuration for the running server.
 *
 * The plugin reads its configuration once per plugin (re-)initialization — unlike the per-form
 * properties, there is no per-request config-object that a render callback could inspect. CodBi
 * therefore caches the resolved [GuardianCredentials] here (mirroring how
 * [`CodbiFormResourcesPlugin`] caches the form resources in a static field) and re-reads it on every
 * plugin start/hot deploy, so configuration changes take effect with the next request.
 *
 * The holder is deliberately separate from [GuardianCredentialResolver]: that resolver is the pure
 * "read + default" logic (unit-testable), this holder is the process-wide cache it feeds.
 *
 * @since 1.1.0
 */
object GuardianConfigProvider {

  /**
   * The currently cached, fully resolved deployment configuration. Starts "unconfigured" and is
   * replaced on every [apply] call. Never `null`.
   *
   * @see GuardianCredentials.unconfigured
   */
  @Volatile
  var current: GuardianCredentials = GuardianCredentials.unconfigured()
    private set

  private val lock = Any()

  /**
   * Re-reads the configuration from [properties] and stores the resolved result as [current].
   *
   * Thread-safe and idempotent: used from the plugin's `initialize(...)` on every plugin start and
   * hot deploy.
   */
  fun apply(properties: Properties) {
    val resolved = GuardianCredentialResolver.fromProperties(properties).resolve()
    synchronized(lock) {
      current = resolved
    }
  }

  /** Resolves the current configuration against a JVM system-property source. To be used by tests. */
  fun refreshFromSystem() {
    val resolved = GuardianCredentialResolver.fromSystem().resolve()
    synchronized(lock) {
      current = resolved
    }
  }

  /** Forwards to [current]. */
  fun credentials(): GuardianCredentials = current

  /**
   * Effective credentials for the given workflow execution environment.
   *
   * Precedence per field, highest first: form CodBi properties > mandant row > system-wide row >
   * deployment plugin property (this holder).
   * The project/mandant ids are read reflectively from the render config (or the form record) so the
   * workflow node does not need a compile-time dependency on those interfaces, and every lookup is
   * fail-quiet: an unresolvable context simply yields the plugin-property credentials.
   *
   * @param environment The workflow execution environment (`params.workflowContext.env()`), may be
   *   `null`.
   */
  fun effectiveForWorkflow(environment: Any?): GuardianCredentials {
    val renderConfig = invoke(environment, "getXFormRenderConfig")
    var projectId = idOf(invoke(renderConfig, "getProjektID")) ?: idOf(invoke(renderConfig, "getProjektId"))
    var mandantId = idOf(invoke(renderConfig, "getClientId"))
    if (projectId == null || mandantId == null) {
      val projekt = invoke(invoke(environment, "getFormRecord"), "getProjekt")
      if (projectId == null) {
        projectId = idOf(invoke(projekt, "getId"))
      }
      if (mandantId == null) {
        mandantId = idOf(invoke(invoke(projekt, "getMandant"), "getId"))
      }
    }
    val settings =
        runCatching { GuardianSettingsResolver.resolve(null, projectId, mandantId) }.getOrNull()
    // The form's own CodBi panel is the highest precedence layer. `IXForm.getFormProperties()`
    // returns the same `XFormProperties` the render callback wraps, so the values are identical.
    val formProperties =
        runCatching {
              val properties = invoke(invoke(environment, "getXForm"), "getFormProperties") as? XFormProperties
              properties?.let { CodbiFormProperties(it) }
            }
            .getOrNull()
    return current
        .withSettingsCredentials(
            settingsSiteKey = settings?.captchaSitekey.orEmpty(),
            settingsSecret = settings?.captchaSecret.orEmpty())
        .withFormCredentials(
            siteKey = formProperties?.guardSitekey.orEmpty(),
            secret = formProperties?.guardSecret.orEmpty())
  }

  /** Invokes a no-arg getter reflectively; every failure yields `null`. */
  private fun invoke(target: Any?, method: String): Any? =
      runCatching { target?.javaClass?.getMethod(method)?.invoke(target) }.getOrNull()

  /** Normalises a loosely typed id (`Number`, numeric `String`) to a positive `Long`. */
  private fun idOf(value: Any?): Long? =
      when (value) {
        is Number -> value.toLong().takeIf { it > 0L }
        is String -> value.trim().toLongOrNull()?.takeIf { it > 0L }
        else -> null
      }
}