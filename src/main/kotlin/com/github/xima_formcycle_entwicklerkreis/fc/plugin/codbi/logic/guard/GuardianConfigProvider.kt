package com.github.xima_formcycle_entwicklerkreis.fc.plugin.codbi.logic.guard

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
}