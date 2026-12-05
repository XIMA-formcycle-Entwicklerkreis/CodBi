package com.github.xima_formcycle_entwicklerkreis.fc.plugin.codbi.logic.guard

/**
 * Proof protocol version used by the client widget and understood by the verification service.
 *
 * @since 1.1.0
 */
enum class GuardianVersion(val wireValue: String) {
  V1("V1"),
  V2("V2");

  companion object {
    const val DEFAULT_WIRE_VALUE: String = "V2"

    @JvmStatic
    fun fromWire(wireValue: String?): GuardianVersion =
        entries.firstOrNull { it.wireValue.equals(wireValue, ignoreCase = true) } ?: V2
  }
}