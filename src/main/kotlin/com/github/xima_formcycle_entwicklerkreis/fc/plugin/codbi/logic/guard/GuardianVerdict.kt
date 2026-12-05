package com.github.xima_formcycle_entwicklerkreis.fc.plugin.codbi.logic.guard

/**
 * The result of a guardian (anti-bot) proof verification.
 *
 * The verdict is deliberately represented as a small, immutable value object so that every consumer
 * (form server-side validation, the workflow node, the shared handler workflow) sees the very same
 * outcome model. It never contains secrets or tokens.
 *
 * @param ok `true` when the proof was accepted and the caller may proceed.
 * @param error The error code when the proof was rejected or verification could not be completed.
 *   `null` when [ok] is `true`.
 *
 * @since 1.1.0
 */
data class GuardianVerdict(
    val ok: Boolean,
    val error: EGuardianErrorCode? = null,
) {
  companion object {
    /** A successful verdict: the submitted proof was accepted. */
    @JvmStatic
    fun accepted(): GuardianVerdict = GuardianVerdict(ok = true, error = null)

    /** Builds a rejected verdict for the given [error] code. */
    @JvmStatic
    fun rejected(error: EGuardianErrorCode): GuardianVerdict =
        GuardianVerdict(ok = false, error = error)
  }
}