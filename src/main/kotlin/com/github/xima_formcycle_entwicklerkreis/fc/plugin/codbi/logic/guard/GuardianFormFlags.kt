package com.github.xima_formcycle_entwicklerkreis.fc.plugin.codbi.logic.guard

/**
 * Interpretation of the Guardian configuration forms' POST parameters.
 *
 * Extracted because of a real bug: a browser does **not** submit an unchecked checkbox, so
 * "parameter absent" is ambiguous — it can mean *switched off* or *this page did not render the
 * control*. The two configuration pages share one settings row, and each page only renders its own
 * controls, so guessing wrong either made it impossible to disable a module (the original bug) or
 * would silently switch off the other page's module.
 *
 * Each page therefore posts a hidden **section marker**; [isSectionPosted] answers "did this page
 * render these controls", and [isOn] answers "was the box ticked" (absent ⇒ `false`).
 */
internal object GuardianFormFlags {

  /**
   * `true` when the requesting page rendered the section that owns [controls].
   *
   * The marker is authoritative; the control names are accepted as a fallback so a page from an older
   * build (which posted only the checkbox) keeps working.
   *
   * @param params   The posted request parameters.
   * @param marker   Hidden marker field of the section (e.g. `captchaSection`).
   * @param controls Checkbox names rendered by that section.
   */
  fun isSectionPosted(params: Map<String, *>, marker: String, vararg controls: String): Boolean =
      params.containsKey(marker) || controls.any { params.containsKey(it) }

  /**
   * `true` when the checkbox [name] was posted as `on`.
   *
   * Call this **only** when [isSectionPosted] is `true`; otherwise an absent parameter (page did not
   * render the control) would be misread as "switched off".
   */
  fun isOn(params: Map<String, *>, name: String): Boolean =
      (params[name] as? Collection<*>)?.firstOrNull()?.toString() == "on"
}
