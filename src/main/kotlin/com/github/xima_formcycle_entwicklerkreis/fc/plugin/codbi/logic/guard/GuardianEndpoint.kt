package com.github.xima_formcycle_entwicklerkreis.fc.plugin.codbi.logic.guard

/**
 * Region of the proof-verification endpoints. Encodes the data-residency choice of a deployment:
 * [GLOBAL] is the worldwide endpoint, [EU] is the European (DSGVO-friendly) endpoint.
 *
 * Only used to pick the correct server-side verification URL; the names stay vendor-neutral so the
 * CodBi source does not reveal the underlying proof vendor.
 *
 * @since 1.1.0
 */
enum class GuardianEndpoint(val wireValue: String) {
  GLOBAL("GLOBAL"),
  EU("EU");

  companion object {
    const val DEFAULT_WIRE_VALUE: String = "GLOBAL"

    @JvmStatic
    fun fromWire(wireValue: String?): GuardianEndpoint =
        entries.firstOrNull { it.wireValue.equals(wireValue, ignoreCase = true) } ?: GLOBAL
  }
}