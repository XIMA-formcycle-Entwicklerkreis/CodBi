package com.github.xima_formcycle_entwicklerkreis.fc.plugin.codbi.logic.guard

/**
 * Resolves whether a single form is protected by the guardian, following the layer model from the
 * anti-bot plan (§3). Resolution order, highest wins:
 *
 * ```
 * form.guard_switch = FORCE_OFF  → NOT protected
 * form.guard_switch = FORCE_ON   → protected
 * form.guard_switch = AUTO       → use global scope
 * global scope = OFF             → not protected
 * global scope = ALL             → protected
 * global scope = PUBLISHED_ONLY  → protected iff published
 * global scope = INTERNAL_ONLY   → protected iff NOT published
 * ```
 *
 * The result is always computed server-side per render and per submission and never trusted from
 * the client.
 *
 * @since 1.1.0
 */
class GuardianScopeResolver {

  /**
   * The guard switch a form can carry. This is intentionally separate from the plugin-level
   * [CodbiFormProtectionScope]: it is a per-form override stored in the form XML.
   */
  enum class GuardSwitch(val wireValue: String) {
    /** Inherit the plugin-level scope. */
    AUTO("AUTO"),

    /** Force protection for this form, regardless of the plugin-level scope. */
    ON("ON"),

    /** Force NO protection for this form, overriding the plugin-level scope. */
    OFF("OFF");

    companion object {
      /** Wire value of the default switch. */
      const val DEFAULT_WIRE_VALUE: String = "AUTO"

      @JvmStatic
      fun fromWire(wireValue: String?): GuardSwitch =
          entries.firstOrNull { it.wireValue.equals(wireValue, ignoreCase = true) } ?: AUTO
    }
  }

  /**
   * Computes whether the given form is protected.
   *
   * @param guardSwitch The per-form 3-way switch ([GuardSwitch.AUTO] when not configured).
   * @param scope The plugin-level scope.
   * @param published Whether the form is public/published (used by [CodbiFormProtectionScope.PUBLISHED_ONLY]
   *   and [CodbiFormProtectionScope.INTERNAL_ONLY]).
   */
  fun isProtected(
      guardSwitch: GuardSwitch,
      scope: CodbiFormProtectionScope,
      published: Boolean,
  ): Boolean =
      when (guardSwitch) {
        GuardSwitch.ON -> true
        GuardSwitch.OFF -> false
        GuardSwitch.AUTO ->
            when (scope) {
              CodbiFormProtectionScope.OFF -> false
              CodbiFormProtectionScope.ALL_FORMS -> true
              CodbiFormProtectionScope.PUBLISHED_ONLY -> published
              CodbiFormProtectionScope.INTERNAL_ONLY -> !published
            }
      }
}