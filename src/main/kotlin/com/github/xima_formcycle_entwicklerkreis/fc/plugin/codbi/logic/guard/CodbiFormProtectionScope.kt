package com.github.xima_formcycle_entwicklerkreis.fc.plugin.codbi.logic.guard

/**
 * Plugin-level protection scope: which forms the guardian is applied to automatically (global
 * default), configured via the Formcycle system property
 * `de.xima.fc.plugin.codbi.guardian.scope`.
 *
 * The [wireValue] is the persisted value of that system property / of the designer dropdown so a
 * deployment can keep its config in sync with the published property values.
 *
 * @since 1.1.0
 */
enum class CodbiFormProtectionScope(val wireValue: String) {
  /** No form is protected automatically (guardian is only effective where a form forces it ON). */
  OFF("OFF"),

  /** Every form is protected automatically. */
  ALL_FORMS("ALL"),

  /** Only published forms are protected automatically. */
  PUBLISHED_ONLY("PUBLISHED_ONLY"),

  /** Only internal (non-published) forms are protected automatically. */
  INTERNAL_ONLY("INTERNAL_ONLY");

  companion object {
    /** The system-property value the plugin falls back to when none is configured. */
    const val DEFAULT_WIRE_VALUE: String = "ALL"

    /**
     * Resolves a [CodbiFormProtectionScope] from its [wireValue], falling back to
     * [DEFAULT_WIRE_VALUE] (i.e. [ALL_FORMS]) when the value is blank or unknown. This matches the
     * lenient fallback the Formcycle customization form uses for its dropdowns.
     */
    @JvmStatic
    fun fromWire(wireValue: String?): CodbiFormProtectionScope =
        entries.firstOrNull { it.wireValue.equals(wireValue, ignoreCase = true) } ?: ALL_FORMS
  }
}