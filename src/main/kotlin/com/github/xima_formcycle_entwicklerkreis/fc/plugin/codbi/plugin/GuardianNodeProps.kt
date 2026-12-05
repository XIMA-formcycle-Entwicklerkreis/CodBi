package com.github.xima_formcycle_entwicklerkreis.fc.plugin.codbi.plugin

import de.xima.fc.workflow.taglib.model.BaseActionProps

/**
 * Configuration of the CodBi workflow **CodeGuardian** node.
 *
 * The node is a **condition** (binary selection) with two fixed canvas branches:
 *
 * - **alternate** (`parent_order_idx` 1, continues on the regular lane) → outcome **OK**,
 * - **consequent** (`parent_order_idx` 0, drawn offset to the right) → outcome **MISSING** or
 *   **FAULTY**.
 *
 * Only two branch drop points can be rendered for a plugin node: the designer offers
 * `Flowchart.registerBaseAction` (no branch points) and `Flowchart.registerBaseCondition` (exactly
 * two). The N-way switch layout is reserved for the built-in `FC_SWITCH` node type. Both failure
 * outcomes therefore share the alternate branch; `RESULT.outcome` (`MISSING` / `FAULTY`) and
 * `RESULT.error` let a downstream `FC_IF` split them.
 *
 * The node never chooses the branch itself; it only decides *which* abstract outcome occurred and
 * then executes that branch container inline. Which concrete nodes follow each outcome is configured
 * graphically in the workflow designer as the node's two child branches.
 *
 * @since 1.1.0
 */
class GuardianNodeProps : BaseActionProps() {

  /**
   * Designer-only hint text for the branch semantics. It is stored so the properties view can render
   * it, but it plays no role in verification or routing.
   */
  var verdictRestrictionhint: String? = ""
    get() = field ?: ""
    set(value) {
      field = value
    }

  /**
   * Optional per-node sitekey override. When empty, the deployment-wide sitekey from
   * [com.github.xima_formcycle_entwicklerkreis.fc.plugin.codbi.logic.guard.GuardianConfigProvider]
   * is used. Only meaningful for advanced multi-tenant setups; most deployments leave it empty.
   */
  var sitekeyOverride: String? = ""
    get() = field ?: ""
    set(value) {
      field = value
    }

  /**
   * Development escape-hatch. When `true` the verification is skipped and the node behaves as if the
   * outcome were **OK** (branch A). MUST NOT be enabled in production.
   */
  var bypassVerify: Boolean = false
    get() = field
    set(value) {
      field = value
    }

  /**
   * Test switch: forces a specific failure outcome even when the submitted proof is valid, so the
   * error lane can be tried out without manipulating the browser.
   *
   * - [SIMULATE_OFF] (`""`) → normal behaviour,
   * - [SIMULATE_MISSING] → the node always reports outcome `MISSING` and takes the error lane,
   * - [SIMULATE_FAULTY] → the node always reports outcome `FAULTY` and takes the error lane.
   *
   * Takes precedence over [bypassVerify]. The verification request is skipped while simulating.
   */
  var simulateOutcome: String? = SIMULATE_OFF
    get() = field ?: SIMULATE_OFF
    set(value) {
      field = value
    }

  companion object {
    /** Normal behaviour: the outcome comes from the actual verification. */
    const val SIMULATE_OFF = ""

    /** Forces the "token missing" outcome. */
    const val SIMULATE_MISSING = "MISSING"

    /** Forces the "token faulty" outcome. */
    const val SIMULATE_FAULTY = "FAULTY"
  }
}