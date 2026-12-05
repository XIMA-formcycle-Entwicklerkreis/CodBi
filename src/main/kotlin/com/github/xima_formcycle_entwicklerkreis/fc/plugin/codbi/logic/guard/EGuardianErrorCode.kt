package com.github.xima_formcycle_entwicklerkreis.fc.plugin.codbi.logic.guard

/**
 * Error codes returned by the guardian (anti-bot) verification service.
 *
 * The codes use the local "GUA_" prefix so that the CodBi source never exposes that the underlying
 * proof service is a third-party anti-bot provider. They mirror, 1:1, the stable wire-level error
 * categories of the configured proof vendor (see
 * [GuardianVerifyService], which maps the vendor responses onto these codes internally).
 *
 * @since 1.1.0
 */
enum class EGuardianErrorCode(val wireCode: String) {
  /** The verification endpoint rejected the request (configuration / endpoint issue). */
  GUA_1("GUA-1"),

  /** The proof payload was missing, malformed or could not be decoded. */
  GUA_2("GUA-2"),

  /** The configured sitekey does not match the proof's origin. */
  GUA_3("GUA-3"),

  /** The proof was already redeemed (replay / duplicated use). */
  GUA_4("GUA-4"),

  /** The proof was not solved by the time it was submitted (timeout / stale). */
  GUA_5("GUA-5"),

  /** The proof could not be verified because the vendor is unreachable or returned no verdict. */
  GUA_6("GUA-6"),

  /** The verification service is not configured (no sitekey / no secret / disabled). */
  GUA_7("GUA-7");

  companion object {
    /**
     * Resolves an [EGuardianErrorCode] from its [wireCode]. Returns `null` when the given code is
     * not a known guardian wire code. Used when a proof carries a code produced by another
     * component (e.g. the workflow node writing it to a form property).
     */
    @JvmStatic
    fun fromWire(wireCode: String?): EGuardianErrorCode? =
        entries.firstOrNull { it.wireCode.equals(wireCode, ignoreCase = true) }
  }
}