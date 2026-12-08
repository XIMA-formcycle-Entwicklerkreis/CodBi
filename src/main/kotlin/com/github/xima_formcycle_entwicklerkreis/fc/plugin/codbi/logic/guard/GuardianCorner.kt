package com.github.xima_formcycle_entwicklerkreis.fc.plugin.codbi.logic.guard

/**
 * Which corner of the viewport the guardian (anti-bot) widget is pinned to.
 *
 * The widget container is always rendered `position: fixed` so it stays visible no matter where the
 * user scrolls; this enum selects the corner that fixed position sits in. It is carried onto the
 * container as `data-guard-corner` (see [FormRenderProcessor.insertGuardianWidget]) and consumed by
 * `guardian-widget.css`, which [FormRenderProcessor.insertGuardianWidget] injects together with the
 * container (deliberately not part of the code-library bundle `codbi.css`).
 *
 * Names stay vendor-neutral so the CodBi source does not reveal the underlying proof vendor.
 *
 * @since 1.1.0
 */
enum class GuardianCorner(val wireValue: String) {
  /** Bottom-right corner of the viewport (the default). */
  BOTTOM_RIGHT("BOTTOM_RIGHT"),
  /** Bottom-left corner of the viewport. */
  BOTTOM_LEFT("BOTTOM_LEFT"),
  /** Top-right corner of the viewport. */
  TOP_RIGHT("TOP_RIGHT"),
  /** Top-left corner of the viewport. */
  TOP_LEFT("TOP_LEFT");

  companion object {
    const val DEFAULT_WIRE_VALUE: String = "BOTTOM_RIGHT"

    @JvmStatic
    fun fromWire(wireValue: String?): GuardianCorner =
        entries.firstOrNull { it.wireValue.equals(wireValue, ignoreCase = true) } ?: BOTTOM_RIGHT
  }
}