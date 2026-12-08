package com.github.xima_formcycle_entwicklerkreis.fc.plugin.codbi.plugin

import com.github.xima_formcycle_entwicklerkreis.fc.plugin.codbi.logic.guard.EGuardianErrorCode
import com.github.xima_formcycle_entwicklerkreis.fc.plugin.codbi.logic.guard.GuardianConfigProvider
import com.github.xima_formcycle_entwicklerkreis.fc.plugin.codbi.logic.guard.GuardianProof
import com.github.xima_formcycle_entwicklerkreis.fc.plugin.codbi.logic.guard.GuardianVerdict
import com.github.xima_formcycle_entwicklerkreis.fc.plugin.codbi.logic.guard.GuardianVerifyService
import com.github.xima_formcycle_entwicklerkreis.fc.plugin.codbi.model.Constants
import de.xima.fc.CmnConst
import de.xima.fc.beans.interfaces.IGuiIcon
import de.xima.fc.entities.WorkflowNode
import de.xima.fc.interfaces.IActiveFlagProviding
import de.xima.fc.interfaces.form.IFormDataAdapter
import de.xima.fc.interfaces.workflow.IResourceDescriptor
import de.xima.fc.interfaces.workflow.execution.INormalCompletionResult
import de.xima.fc.interfaces.workflow.mixin.IElementCategory
import de.xima.fc.interfaces.workflow.mixin.IExecutingLikeBinarySelectionNode
import de.xima.fc.interfaces.workflow.nodes.IWorkflowNodeTypeProviding
import de.xima.fc.interfaces.workflow.params.ICreateFlowGraphParams
import de.xima.fc.interfaces.workflow.params.IGetElementPrototypesParams
import de.xima.fc.interfaces.workflow.params.INodeExecutionParams
import de.xima.fc.interfaces.workflow.retval.IFlowGraphEndPoints
import de.xima.fc.interfaces.workflow.value.IValueCreator
import de.xima.fc.interfaces.workflow.value.IValueDescriptor
import de.xima.fc.interfaces.workflow.value.IValueDescriptorFactory
import de.xima.fc.mdl.ui.CustomGuiIcon
import de.xima.fc.workflow.ByteArrayResourceDescriptor
import de.xima.fc.workflow.mixin.APluginActionNodeHandler
import de.xima.fc.workflow.taglib.model.ClientIcon
import de.xima.fc.workflow.taglib.model.ClientOpaqueColor
import java.net.URI
import java.net.URLEncoder
import java.nio.charset.StandardCharsets
import java.util.Locale
import java.util.UUID

/**
 * Workflow node **CodeGuardian**: server-side anti-bot gate for FriendlyCaptcha / Guardian.
 *
 * ## Why a *binary selection* (condition) node and not a switch
 *
 * The FORMCYCLE 8.5.x **flowchart designer** only exposes two client-side node layouts to plugins,
 * both delivered as a small script resource from [getJavaScript]:
 *
 * - `Flowchart.registerBaseAction(type, [...], selectable)` — the default from
 *   `IBaseActionClientHandlerNode`. Its layout is
 *   `e => ({data:{}, offsets:[], port: …, size:{height:42,width:180}})`, i.e. **one** output port and
 *   **no** branch drop points. Extra children therefore end up as stray connection points in the
 *   middle of the node — exactly the artefact this node used to show.
 * - `Flowchart.registerBaseCondition(type, {childConsequent, childAlternate, …})` — a rhombus with
 *   exactly **two** branch drop points, drawn *below* the node with the alternate branch offset to
 *   the right (`registerBaseCondition` → `layout: Dg({childConsequent, childAlternate, …})`).
 *
 * The N-way switch layout is **not** reusable: `FC_SWITCH` has no `getJavaScript` override, its
 * `IClientHandlerService` registration is baked into the built-in designer bundle, and its branch
 * children are the built-in-only node types `FC_SWITCH_DEFAULT` / `FC_SWITCH_CASE`.
 * `FC_SWITCH_CASE`/`FC_SWITCH_DEFAULT` are not registered for plugin nodes either, so neither the
 * client layout nor `isValidChildType` of `FcSwitchHandler` can be reproduced from a plugin.
 *
 * Therefore this node is registered as a **condition**: "is the anti-bot proof valid?".
 *
 * - **alternate** (child index 1, continues on the regular lane) → **OK**, succeeded,
 * - **consequent** (child index 0, offset to the right) → **error**, failed.
 *
 * The engine side uses the matching [IExecutingLikeBinarySelectionNode] mixin, so flow analysis and
 * the designer layout agree on the same two child indices ([BRANCH_OK] / [BRANCH_ERROR]).
 *
 * ## Distinguishing "token missing" from "token faulty"
 *
 * Both failures intentionally share the single error lane (the designer cannot render a third
 * drop point for a plugin node). To branch further, use the node's success value inside the error
 * lane:
 *
 * - `RESULT.outcome` → `"MISSING"` (no token at all) or `"FAULTY"` (token present but rejected),
 * - `RESULT.error` → the mapped [EGuardianErrorCode] wire code (e.g. `GUA-2`), or empty,
 * - `RESULT.verdict` → `"ok"` / `"fail"`.
 *
 * A single `FC_IF` on `RESULT.outcome` inside the error lane separates the two failure paths.
 *
 * Verification is always performed here server-side via [GuardianVerifyService] — the client token
 * is never trusted. For a *bypass* deployment ([GuardianNodeProps.bypassVerify]) the node always
 * follows the OK branch.
 *
 * Routing between the two branches is done by executing the chosen branch container inline via
 * [de.xima.fc.interfaces.workflow.execution.IWorkflowExecutor.executeChild] (the mechanism
 * `FC_SWITCH_CASE` uses). A control transfer is *not* used — see [executeBranch].
 *
 * @since 1.1.0
 */
class GuardianNodePlugin :
    APluginActionNodeHandler<GuardianNodeProps>(),
    IExecutingLikeBinarySelectionNode<GuardianNodeProps> {

  /**
   * The branch the designer draws **offset to the right**.
   *
   * In this designer the `childConsequent` slot owns the side branch, while `childAlternate`
   * continues on the regular lane. The error lane is therefore the consequent branch, which keeps
   * the verified/OK lane on the regular path.
   */
  override fun getConsequentChildIndex(): Int = BRANCH_ERROR

  /** Verified → **alternate** child (index 1): continues on the regular lane. */
  override fun getAlternateChildIndex(): Int = BRANCH_OK

  /**
   * Delegates flow analysis to the binary-selection implementation so the two branch children are
   * connected as consequent/alternate — the engine-side counterpart of `registerBaseCondition`.
   */
  override fun <TElement> createFlowGraph(
      params: ICreateFlowGraphParams<GuardianNodeProps, TElement>
  ): IFlowGraphEndPoints
      where TElement : IWorkflowNodeTypeProviding, TElement : IActiveFlagProviding =
      super<IExecutingLikeBinarySelectionNode<GuardianNodeProps>>.createFlowGraph(params)

  override fun getName(): String = NODE_TYPE

  override fun getPropertiesViewXhtmlName(): String = PROPERTIES_VIEW

  override fun getMainCategory(params: IGetElementPrototypesParams): IElementCategory =
      ECodbiWorkflowElementCategory.MAIN_CODBI

  override fun getSubCategory(params: IGetElementPrototypesParams): IElementCategory =
      ECodbiWorkflowElementCategory.SUB_CODBI_GUARDIAN

  /** Palette/canvas icon: a blue verified-shield (see §8 of the plan). */
  override fun getPrototypeIcon(params: IGetElementPrototypesParams): IGuiIcon =
      buildPrototypeIcon(currentContextPath())

  /** Blue node accent in the workflow designer (Friendly-Captcha-like blue identity). */
  override fun getThemeColor(): ClientOpaqueColor = ClientOpaqueColor.ofRgb(37, 99, 235)

  override fun getResourceBundlePath(): String = Constants.RESOURCE_PATH_BUNDLE.removePrefix("/")

  /**
   * Client-side registration in the FORMCYCLE flowchart designer.
   *
   * Replaces the inherited `Flowchart.registerBaseAction(...)` (one port, no branch drop points)
   * with `Flowchart.registerBaseCondition(...)`: a condition node whose **consequent** branch
   * continues straight down (regular lane, "OK") and whose **alternate** branch is offset to the
   * right ("Fehler"). That is the layout the designer draws below the node instead of in its middle.
   *
   * The emitted script is plain data understood by [`Flowchart.registerBaseCondition`], see the
   * documented option fields of `RegisterBaseConditionOptions`.
   */
  override fun getJavaScript(locale: Locale, minify: Boolean): IResourceDescriptor {
    return ByteArrayResourceDescriptor(
        URI.create("mem://workflow/codbi/guardian/$NODE_TYPE.js"),
        buildClientScript(),
        CmnConst.DFLT_CHARSET)
  }

  /**
   * Creates the two **branch containers** (index 0 = OK/regular lane, index 1 = error lane) as
   * prototype children, so a freshly dropped Guardian node already shows both drop points.
   */
  override fun getPrototypeElementChildren(
      params: IGetElementPrototypesParams
  ): Iterable<WorkflowNode> =
      BRANCH_CHILD_NAMES.mapIndexed { _, label ->
        WorkflowNode().apply {
          setType(BRANCH_CHILD_TYPE)
          setName("Guardian $label")
          setDescription(label)
          setActive(true)
          setUUIDObject(UUID.randomUUID())
          setCustomParameters("{}")
        }
      }

  /** The node owns exactly one SEQUENCE container per branch (OK + error). */
  override fun isValidChildCount(node: WorkflowNode, count: Int): Boolean =
      count <= BRANCH_CHILD_NAMES.size

  /** Only the two branch containers (SEQUENCE) are valid direct children. */
  override fun isValidChildType(node: WorkflowNode, childIndex: Int, childType: String): Boolean =
      childIndex in BRANCH_CHILD_NAMES.indices && childType == BRANCH_CHILD_TYPE

  override fun getSuccessValueDescriptor(factory: IValueDescriptorFactory): IValueDescriptor<*, *> =
      guardianValueDescriptor(factory)

  /**
   * Shape of the **current** value while the node is executing.
   *
   * `CurrentValueBuilder` (the implementation behind `INodeExecutionParams.currentValue()`) builds
   * its value builder from **this** descriptor. The inherited one is void-ish, so
   * `withValueBuilder(...)` produced a `VoidValueDescriptor$ValueBuilder` and `asRecord()` failed
   * with "Cannot cast VoidValueDescriptor$ValueBuilder to IRecordValueBuilder"; the exception is
   * swallowed and nothing is published. Declaring the record here makes the published value a
   * record, so a condition inside the branch can already resolve `[$%<node>.RESULT.outcome%]`.
   */
  override fun getCurrentValueDescriptor(factory: IValueDescriptorFactory): IValueDescriptor<*, *> =
      guardianValueDescriptor(factory)

  /** The node always provides the same record shape, so the always-value is the record as well. */
  override fun getAlwaysValueDescriptor(factory: IValueDescriptorFactory): IValueDescriptor<*, *> =
      guardianValueDescriptor(factory)

  /** The record shape published by this node: `verdict`, `outcome` and `error`. */
  private fun guardianValueDescriptor(
      factory: IValueDescriptorFactory
  ): IValueDescriptor<*, *> =
      factory
          .recordBuilder()
          .optionalProperty("verdict", factory.string())
          .optionalProperty("outcome", factory.string())
          .optionalProperty("error", factory.string())
          .build()

  override fun execute(params: INodeExecutionParams<GuardianNodeProps>): INormalCompletionResult {
    val props = params.data

    // Branch containers in parent_order_idx order: 0 = OK (regular lane), 1 = error (offset right).
    val children = params.node.children
    val branchOk = childAt(children, BRANCH_OK)
    val branchError = childAt(children, BRANCH_ERROR)

    // Test switch: force a failure lane even when the submitted proof would be valid.
    val simulated = props.simulateOutcome.orEmpty().trim().uppercase()
    if (simulated == GuardianNodeProps.SIMULATE_MISSING ||
        simulated == GuardianNodeProps.SIMULATE_FAULTY) {
      return executeBranch(
          params,
          props,
          branchError,
          BRANCH_ERROR,
          simulated,
          GuardianVerdictView.simulated(simulated))
    }

    // Dev escape-hatch: pretend the proof was valid.
    if (props.bypassVerify) {
      return executeBranch(
          params, props, branchOk, BRANCH_OK, OUTCOME_OK, GuardianVerdictView.accepted())
    }

    val adapter = params.workflowContext.env().formDataAdapter
    val token = readToken(adapter)
    val proof =
        GuardianProof(
            response = token, siteKey = props.sitekeyOverride?.takeIf { it.isNotBlank() })

    // Credentials precedence per field: mandant configuration > system configuration > deployment
    // plugin property — so a form verified by this node uses the very same sitekey/secret the widget
    // was rendered with.
    val credentials =
        GuardianConfigProvider.effectiveForWorkflow(
            runCatching { params.workflowContext.env() }.getOrNull())

    val verdict = GuardianVerifyService().verify(credentials, proof)

    // A proof that has ALREADY been redeemed or that timed out/expired while the workflow forwarded the
    // submission is the fingerprint of a legitimate multi-stage workflow re-presenting the same single-use
    // proof, not of an attack. The vendor only reports replay/timeout AFTER it verified and redeemed the
    // proof once, so routing it to the OK branch does not reopen a vector: a never-valid or foreign proof
    // still fails as GUA_2/GUA_3/GUA_7 and takes the error branch (also see GuardianFormValidation#decide).
    val reuseAccepted =
        !proof.isEmpty &&
            (verdict.error == EGuardianErrorCode.GUA_4 || verdict.error == EGuardianErrorCode.GUA_5)
    val effectiveOk = verdict.ok || reuseAccepted

    val outcome =
        when {
          effectiveOk -> OUTCOME_OK
          // No token at all → "missing"; a token that was rejected → "faulty".
          proof.isEmpty -> OUTCOME_MISSING
          else -> OUTCOME_FAULTY
        }
    val branchIndex = if (effectiveOk) BRANCH_OK else BRANCH_ERROR
    val branch = if (effectiveOk) branchOk else branchError
    // Report the vendor verdict (ok/fail) but let a reuse-accepted proof record the OK outcome.
    val view =
        if (reuseAccepted) GuardianVerdictView.accepted()
        else GuardianVerdictView.from(verdict, outcome)

    return executeBranch(
        params,
        props,
        branch,
        branchIndex,
        outcome,
        view)
  }

  /**
   * Reads the anti-bot token the client widget wrote into the hidden field.
   *
   * The injected hidden input is not a FORMCYCLE form element, so it may be absent from
   * `fieldValuesMap` (which `getStringValue` reads). Fall back to the raw posted request data.
   */
  private fun readToken(adapter: IFormDataAdapter): String {
    val direct = runCatching { adapter.getStringValue(FIELD_TOKEN) }.getOrNull()?.trim().orEmpty()
    if (direct.isNotEmpty()) {
      return direct
    }
    return runCatching { adapter.requestDataMap[FIELD_TOKEN]?.firstOrNull() }
        .getOrNull()
        ?.trim()
        .orEmpty()
  }

  /** The child branch at [index], or `null` when the node has no such child (a broken layout). */
  private fun childAt(children: List<WorkflowNode>, index: Int): WorkflowNode? =
      children.getOrNull(index)

  /**
   * Executes the branch container at [branchIndex] **inline** and returns this node's result.
   *
   * The branch is run through
   * [de.xima.fc.interfaces.workflow.execution.IWorkflowExecutor.executeChild] — the same mechanism
   * `FC_SWITCH_CASE` uses for its case containers. A control transfer
   * ([de.xima.fc.exceptions.NodeTransferredControlException]) is deliberately **not** used: this
   * node's flow graph (see [IExecutingLikeBinarySelectionNode.createFlowGraph]) exposes no
   * control-transfer endpoints, so the branch is not a valid control-transfer target and FORMCYCLE
   * silently continues with the next sibling of the enclosing sequence — exactly the "the OK path
   * runs although a failure was forced" symptom.
   */
  private fun executeBranch(
      params: INodeExecutionParams<GuardianNodeProps>,
      props: GuardianNodeProps,
      branch: WorkflowNode?,
      branchIndex: Int,
      outcome: String,
      report: GuardianVerdictView,
  ): INormalCompletionResult {
    // IValueCreator is a java.util.function.Consumer<IValueConfigurator>.
    val valueCreator =
        IValueCreator { configurator ->
          configurator
              .asRecord()
              .property("verdict", report.verdict)
              .property("outcome", report.outcome)
              .property("error", report.error.orEmpty())
              .build()
        }

    // Publish the node value BEFORE the branch runs. A condition inside the branch (for example an
    // FC_IF on `[$%<node>.RESULT.outcome%]`) resolves the placeholder while this node is still
    // executing, so the value must already be provided — attaching it only to the completion result
    // is too late and made every such condition evaluate as "not equal".
    params.currentValue().withValueBuilder(valueCreator).provide()

    if (branch == null) {
      return params.normalResult().success(valueCreator).build()
    }

    params.workflowContext.executor().executeChild(params.node, branchIndex)

    return params.normalResult().success(valueCreator).build()
  }

  /**
   * Builds the designer registration script.
   *
   * `childConsequent`/`childAlternate` are the branch child indices, `labelYes`/`labelNo` are the
   * two branch captions. `editable = false` keeps the captions fixed (this node has no per-instance
   * label properties), `collapsible = false` prevents the collapsed "+ ..." placeholder boxes.
   *
   * The rhombus shows the Guardian shield instead of a word: `conditionText` is empty and
   * `conditionIcon` carries the very same `styleClass`/`style` as the palette icon (an inline
   * background image), so no extra stylesheet has to be loaded on the workflow canvas.
   */
  private fun buildClientScript(): String {
    val icon = ClientIcon.of(buildPrototypeIcon(currentContextPath()))
    return """
        |Flowchart.registerBaseCondition("$NODE_TYPE", {
        |  childConsequent: $BRANCH_ERROR,
        |  childAlternate: $BRANCH_OK,
        |  conditionText: " ",
        |  conditionTitle: "Guardian: anti-bot verification",
        |  conditionIcon: { value: "${jsString(icon.value.orEmpty())}", styleClass: "${jsString(
        icon.styleClass.orEmpty())}", style: "${jsString(icon.style.orEmpty())}" },
        |  labelYes: "Error",
        |  labelNo: "OK",
        |  editable: false,
        |  collapsible: false,
        |  showInfo: true,
        |  conditionLineCount: 1,
        |  rhombusWidth: 60,
        |  rhombusHeight: 60,
        |  styleClass: "codbi-guardian-condition"
        |});
        """
        .trimMargin()
  }

  /** Escapes [value] for use inside a double-quoted JavaScript string literal. */
  private fun jsString(value: String): String =
      value
          .replace("\\", "\\\\")
          .replace("\"", "\\\"")
          .replace("\r", "")
          .replace("\n", "\\n")

  fun buildPrototypeIcon(contextPath: String): IGuiIcon {
    val iconUrl = pluginResourceUrl(ICON_PATH, contextPath)
    return CustomGuiIcon.builder()
        .styleClass(PROTOTYPE_ICON_STYLE_CLASS)
        .style(
            "color:transparent !important;" +
                "background-image:url('$iconUrl') !important;" +
                "background-repeat:no-repeat !important;" +
                "background-position:center !important;" +
                "background-size:1.4em 1.4em !important;" +
                "display:inline-block !important;" +
                "width:1.5em !important;height:1.5em !important;" +
                "vertical-align:middle !important;" +
                "filter:drop-shadow(0 0 .18em rgba(37,99,235,.55)) !important;")
        .build()
  }

  private fun pluginResourceUrl(path: String, contextPath: String): String {
    val encodedPath = URLEncoder.encode(path, StandardCharsets.UTF_8.name()).replace("+", "%20")
    return "$contextPath/plugin?name=Resource&Path=$encodedPath"
  }

  /** Value-object read out of a [GuardianVerdict] for the success record. */
  private data class GuardianVerdictView(
      val verdict: String,
      val outcome: String,
      val error: String?,
  ) {
    companion object {
      fun accepted(): GuardianVerdictView = GuardianVerdictView("ok", OUTCOME_OK, null)

      /** Test mode: report a forced failure outcome without contacting the vendor. */
      fun simulated(outcome: String): GuardianVerdictView =
          GuardianVerdictView("fail", outcome, null)

      fun from(
          verdict: GuardianVerdict,
          outcome: String = if (verdict.ok) OUTCOME_OK else OUTCOME_FAULTY,
      ): GuardianVerdictView =
          GuardianVerdictView(
              verdict = if (verdict.ok) "ok" else "fail",
              outcome = outcome,
              error = verdict.error?.wireCode,
          )
    }
  }

  private companion object {
    /** Registered node type (= persisted `WorkflowNode` type). */
    const val NODE_TYPE = "CodeGuardian"

    /** Properties view rendered by the workflow designer. */
    const val PROPERTIES_VIEW = "GuardianNode.xhtml"

    /** Name of the hidden form field that carries the anti-bot token. */
    const val FIELD_TOKEN = "codbi-guard-token"

    /** Type of the per-branch container nodes (FORMCYCLE's generic sequence container). */
    const val BRANCH_CHILD_TYPE = "SEQUENCE"

    /**
     * Branch container names, in branch-index order.
     *
     * The designer's condition layout renders child index 0 on the **side** branch and child index
     * 1 on the **regular lane**, so the error lane has to come first and the OK lane second.
     */
    val BRANCH_CHILD_NAMES = listOf("Error", "OK")

    /** Branch indices (`parent_order_idx`): 0 = error (side branch), 1 = OK (regular lane). */
    const val BRANCH_ERROR = 0
    const val BRANCH_OK = 1

    /** Outcome identifiers routed via [de.xima.fc.exceptions.NodeTransferredControlException]. */
    const val OUTCOME_OK = "OK"
    const val OUTCOME_MISSING = "MISSING"
    const val OUTCOME_FAULTY = "FAULTY"

    /** Blue verified-shield icon resource. */
    const val ICON_PATH =
        "/com/github/xima_formcycle_entwicklerkreis/fc/plugin/codbi/guardian-icon.svg"

    /** CSS class of the node icon (a FontAwesome fallback is shown when the SVG cannot load). */
    const val PROTOTYPE_ICON_STYLE_CLASS = "fa fa-shield"

    /** Context path of the current Faces request, or `""` when no FacesContext is active. */
    fun currentContextPath(): String =
        runCatching {
              val facesContextClass = Class.forName("javax.faces.context.FacesContext")
              val current =
                  facesContextClass.getMethod("getCurrentInstance").invoke(null)
                      ?: return@runCatching ""
              val externalContextClass = Class.forName("javax.faces.context.ExternalContext")
              val externalContext =
                  facesContextClass.getMethod("getExternalContext").invoke(current)
                      ?: return@runCatching ""
              externalContextClass.getMethod("getRequestContextPath").invoke(externalContext)
                  as? String ?: ""
            }
            .getOrDefault("")
  }
}
