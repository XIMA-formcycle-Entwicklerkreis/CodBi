package com.github.xima_formcycle_entwicklerkreis.fc.plugin.codbi.logic.guard

import de.xima.fc.api.APIProvider

/**
 * Which kind of FORMCYCLE server executes the current request.
 *
 * Needed by the **"Do not secure forms on master server"** switch
 * ([GuardianSettings.captchaSkipMaster] / [GuardianSettings.honeypotSkipMaster]): the module is inert
 * on the master (editing, test, vorschau) but keeps protecting the public path served by a frontend.
 *
 * Read defensively — an unavailable `APISettings` (unit tests, a bare renderer) is treated as the
 * **master**, the safe default for this switch: it only ever relaxes protection on a server an
 * editor is using, never on the public one.
 *
 * @since 1.2.0
 */
object GuardianServerRole {

  /**
   * Test seam: when non-`null` it overrides the detected role, so unit tests can exercise both the
   * master and the frontend branch of the switch without a FORMCYCLE installation.
   */
  @Volatile internal var override: Boolean? = null

  /** `true` on the master server, `false` on a frontend (REMOTE) server. */
  val isMaster: Boolean
    get() = override ?: runCatching { !APIProvider.SETTINGS.isFrontendServer() }.getOrDefault(true)

  /** Runs [block] with the role forced to [isMaster] and restores the previous value afterwards. */
  internal fun <T> withRole(isMaster: Boolean, block: () -> T): T {
    val previous = override
    override = isMaster
    try {
      return block()
    } finally {
      override = previous
    }
  }
}
