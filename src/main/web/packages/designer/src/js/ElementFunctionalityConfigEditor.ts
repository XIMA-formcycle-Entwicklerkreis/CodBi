// #region Imports
import {
  $,
  Editors,
  type IPropertyDescriptor,
  type TEditorCfg,
  instance,
  registerCustomCategory,
  registerCustomEditor,
  registerCustomProperty,
  registerLocalizableProperty,
} from "@de-xima/fc-form-designer";
import {
  Constants,
  type TStandardConfigClassSpec,
  type TStandardConfigSupportedSpec,
  standardConfigAppliesTo,
  standardConfigClassTypes,
  standardConfigIsHolistic,
} from "codbi-common";
import { codbiDocsUrl } from "./CodbiDocs.js";
import {
  clipPreviewToElement,
  designerPreviewUrl,
  elementCssClasses,
  flushElementCssClassChange,
  refreshCodbiElementMarkers,
  removeFuncAttributeQuiet,
  setElementCssClass,
  setItemAttributeValueQuiet,
  setItemPropertyValueQuiet,
} from "./CodbiElementMarkers.js";
import { attachCssValueTooltip, openCssEditor } from "./CssEditor.js";
import { cssValueSummary } from "./CssValueCodec.js";
import { attachCsvValueTooltip, openCsvGridEditor } from "./CsvGridEditor.js";
import { ensureElementDesignerCssEditorStyle } from "./ElementDesignerCssEditor.js";
import { openEPBuilder } from "./EPBuilder.js";
import {
  FUNC_ATTRIBUTE as VALUE_EDITOR_FUNC_ATTRIBUTE,
  PARAM_ATTRIBUTE as VALUE_EDITOR_PARAM_ATTRIBUTE,
  openParameterValueEditorFor,
  valueFieldTitle,
} from "./ParameterValueEditor.js";
import {
  CB_FUNC_ATTRIBUTE,
  type IApplicabilityElement,
  type IDesignerLike,
  type IFunctionalityBranch,
  type IFunctionalityParameterSpec,
  type IItemLike,
  branchFuncAttribute,
  branchParamsToRemove,
  branchQueryKey,
  buildBranchFunctionalityPicker,
  currentAttributeValueForItem,
  findParameterSpec,
  functionalityAppliesTo,
  functionalityBranches,
  functionalityParameterTypes,
  functionalityParameters,
  functionalitySummary,
  listFunctionalities,
  parameterLabel,
  parameterType,
  parseCsv,
  resolveFunctionalityEntry,
  selectedProperty,
} from "./FunctionalityConfigEditor.js";
import { ensureCodbiBranding } from "./MirrorSelect.js";
import {
  type IStandardConfigClassEntry,
  activateStandardConfig as activateStandardConfigForForm,
  activeStandardConfigIds,
  confirmStandardConfigActivation as confirmStandardConfigActivationDialog,
  formatMessage,
  isStandardConfigActive,
  standardConfigClassEntries,
  standardConfigOwnerOfClass,
  standardConfigTooltip,
} from "./StandardConfigActivation.js";
import { i18n as i18nTyped, localizedParameterDescription } from "./i18n.js";
// #endregion Imports

// Kept part of this module's public surface (it is the shape of the activation dialog's class list).
export type { IStandardConfigClassEntry };

/** One functionality contributed by a standard-configuration CSS class on the edited element. */
interface IStandardConfigParamGroup {
  /** The standard configuration the class belongs to. */
  configId: string;
  /** The CSS class that is applied to the element (it carries the functionality). */
  cssClass: string;
  /** The functionality the class applies. */
  functionalityId: string;
  /** The literal values the class's `loadConfig` object applies (used to pre-fill the rows). */
  defaults: Readonly<Record<string, string>>;
}

/**
 * Loosened `i18n` accessor (see the identical widening in FunctionalityConfigEditor). The strongly
 * typed `TMessageKey` union is generated from `i18n_en.properties` and may not yet include the newly
 * added keys in every (stale) build artifact; the cast is a harmless no-op once refreshed.
 */
const kI18n = i18nTyped as unknown as (key: string) => string;

/**
 * The DOM id of the form-level "CodBi aktiviert" checkbox that gates this panel's visibility. When the
 * user flips it, the panel must react immediately (no save + reload) — see {@link
 * ElementFunctionalityConfigEditor#registerCodBiEnableListener}.
 */
const CODBI_ENABLE_CHECKBOX_SELECTOR = "#form-codbi-prop-enable-input";

/**
 * The attribute that disables the loading animation for a SINGLE element. When set to `"none"` the
 * runtime's {@link loaderDisabledFor} check in `global-scope.ts` skips the spinner for that element —
 * which takes precedence over BOTH the form-level "disable loader" switch and the plugin property.
 * The relay also recognizes the legacy `cbLOADER` spelling, which `writeLoaderAttribute` resolves
 * case-insensitively so no case duplicate is ever created.
 */
const LOADER_DISABLE_ATTRIBUTE = "data-cb-LOADER";
/** The value that disables the loading animation (any other value / absence leaves it enabled). */
const LOADER_DISABLE_VALUE = "none";

/**
 * Tracks which "CodBi aktiviert" checkboxes already carry our `change` listener, so re-instantiating the
 * editor (each element selection rebuilds it) never stacks a second listener on the same checkbox.
 */
const codBiEnableCheckboxesWithListener = new WeakSet<HTMLInputElement>();

/**
 * The editors whose (heavy) listing render is queued in {@link scheduleElementConfigRender}.
 *
 * FORMCYCLE RE-INSTANTIATES this editor on EVERY element selection and then calls `setValue`. Building
 * every functionality/standard-configuration row synchronously in that same task delayed the designer's
 * own selection highlight by up to a second — the click felt slow although only the panel was being
 * populated. The rows are therefore built in a LATER macrotask, so the highlight (and the rest of the
 * designer chrome) paints first while the panel looks exactly the same (both listings start collapsed
 * anyway). Nothing is dropped: the queued render is coalesced and always runs.
 */
const pendingConfigRenders = new Set<ElementFunctionalityConfigEditor>();
/** Handle of the single timer that flushes {@link pendingConfigRenders}. */
let configRenderTimer: ReturnType<typeof setTimeout> | null = null;

/**
 * Runs every queued editor render IMMEDIATELY (and cancels the pending timer).
 *
 * Exported so tests can populate the panel synchronously and so a caller that must have the panel ready
 * in the SAME task (e.g. after an external registry update, see {@link refreshElementFunctionalityConfig})
 * can force it. Safe to call when nothing is pending.
 */
export function flushElementConfigRenders(): void {
  if (configRenderTimer !== null) {
    clearTimeout(configRenderTimer);
    configRenderTimer = null;
  }
  const editors = Array.from(pendingConfigRenders);
  pendingConfigRenders.clear();
  for (const editor of editors) {
    try {
      editor.renderNow();
    } catch (x) {
      console.error("[CodBi] Element: deferred config panel render failed", x);
    }
  }
}

/**
 * Runs the deferred (CHUNKED) render of every queued editor. Used by the scheduler; the force-flush
 * above is the synchronous variant (tests, external registry sync).
 */
function runDeferredRenders(): void {
  const editors = Array.from(pendingConfigRenders);
  pendingConfigRenders.clear();
  for (const editor of editors) {
    try {
      editor.renderDeferred();
    } catch (x) {
      console.error("[CodBi] Element: deferred config panel render failed", x);
    }
  }
}

/**
 * Queues one editor's render as a macrotask — coalesced, so a selection (constructor + `setValue` in the
 * same task) renders the panel exactly ONCE. A MACROtask (not a microtask) is required: only it yields to
 * the browser's rendering step, which is what lets the designer paint the selection highlight BEFORE the
 * (potentially hundreds of) option rows are built. The render itself is then split across further
 * macrotasks (see {@link ElementFunctionalityConfigEditor.renderDeferred}).
 */
function scheduleElementConfigRender(editor: ElementFunctionalityConfigEditor): void {
  pendingConfigRenders.add(editor);
  if (configRenderTimer !== null) {
    return;
  }
  configRenderTimer = setTimeout(() => {
    configRenderTimer = null;
    runDeferredRenders();
  }, 0);
}

/**
 * Computes which `data-cb-<param>` attributes should be removed from an element when the
 * functionality `removedId` is deactivated, given the still-active functionalities `remainingIds`.
 *
 * A removed functionality's parameter is dropped ONLY when no other still-active functionality also
 * declares the same parameter (comparison is case-insensitive). Parameters shared with a remaining
 * functionality are kept so that remaining functionality keeps working. Pure — no DOM / persistence
 * side effects, so it can be unit-tested in isolation.
 *
 * @param removedId    The functionality id that was just removed.
 * @param remainingIds The functionality ids that remain active (e.g. `this.selected` after removal).
 * @returns The full `data-cb-<param>` attribute names to remove (e.g. `data-cb-Unit`).
 */
export function paramsToRemoveForRemovedFunctionality(removedId: string, remainingIds: string[]): string[] {
  // The parameters still needed by the remaining active functionalities.
  const stillNeeded = new Set<string>();
  for (const id of remainingIds) {
    for (const name of Object.keys(functionalityParameters(id))) {
      stillNeeded.add(name.toLowerCase());
    }
  }
  // Only the removed functionality's parameters that no remaining functionality needs are dropped.
  return Object.keys(functionalityParameters(removedId))
    .filter((name) => !stillNeeded.has(name.toLowerCase()))
    .map((name) => `data-cb-${name}`);
}

/** Editor type for the per-element CodBi functionality configurator (any form element). */
export const ElementFunctionalityConfigType =
  "com.github.xima_formcycle_entwicklerkreis.fc.plugin:fc-plugin-codbi:ElementFunctionalityConfig";

/** Describes {@link ElementFunctionalityConfigType}. */
export interface IElementFunctionalityConfigDescriptor
  extends IPropertyDescriptor<typeof ElementFunctionalityConfigType> {}

/** Augments **@de-xima/fc-form-designer** so the editor is known to the {@link IEditorMap}. */
declare module "@de-xima/fc-form-designer" {
  export interface IEditorMap {
    [ElementFunctionalityConfigType]: {
      descriptor: IElementFunctionalityConfigDescriptor;
      editor: ElementFunctionalityConfigEditor;
      value: string;
    };
  }
}

/** Category id grouping the per-element CodBi property (the existing "CodBi" category). */
export const ELEMENT_FUNCTIONALITY_CATEGORY_ID = "codbi-cat-main";

/** Platform-available `designer.element.property.funcs` (the CSV of applied functionality ids). */
export const ELEMENT_FUNCS_PROPERTY = String(Constants["designer.element.property.funcs"]);
/** Platform-available `designer.element.property.funcs_name` (cached display names). */
export const ELEMENT_FUNCS_NAME_PROPERTY = String(Constants["designer.element.property.funcs_name"]);
/**
 * Platform-available `designer.element.property.designer_css`: an optional designer-only stylesheet
 * written to the element's CodBi config panel. Mirrors reflecting this element apply it - scoped to
 * the designer form - so the mirrored content can be styled while designing (read by
 * `XMirror.renderItemPreview`, never shipped to the published form).
 */
export const ELEMENT_DESIGNER_CSS_PROPERTY = String(Constants["designer.element.property.designer_css"]);

/**
 * The **per-element CodBi configuration** editor. Unlike the Functionality widget (which wraps a
 * contained child), this editor is bound to a property exposed on EVERY form element (via the
 * element properties extension plugin) and applies the chosen functionalities DIRECTLY onto that
 * element:
 *
 * 1. a **functionality picker** with a filter box and a **“+”** button (multi-select);
 * 2. the **parameter table** of the selected functionalities (checkbox for boolean parameters, text
 *    input for string/any, each with an EP-builder launcher).
 *
 * Every change is written straight onto the selected element's config attribute table via
 * `data-cb-func` (functionalities) and `data-cb-<param>` (parameters) — the same attributes the
 * CodBi runtime and the designer preview read — and the selection is also mirrored into the
 * element's `funcs` / `funcs_name` persisted properties so it survives reloads.
 */
export class ElementFunctionalityConfigEditor extends Editors.BaseEditor<typeof ElementFunctionalityConfigType> {
  private readonly root: HTMLDivElement;
  /**
   * Monotonic token that invalidates the not-yet-run continuations of a superseded CHUNKED render.
   * Bumped by every {@link renderDeferred} start and by every forced {@link renderNow}.
   */
  private renderGeneration = 0;
  /** Currently applied functionality ids (lowercase). */
  private selected: string[] = [];
  /** The root of the parameter table (rebuilt whenever the selection changes). */
  private readonly paramsHost: HTMLDivElement;
  /** The "Parameter" heading above the table — shown only when at least one parameter is present. */
  private readonly paramTitle: HTMLElement;
  /** The container holding the (filtered) functionality option rows. */
  private readonly funcOptions: HTMLDivElement;
  /** The inline filter input of the functionality listing. */
  private readonly funcFilter: HTMLInputElement;
  /** The "only checked" toggle sitting RIGHT OF the functionality listing's filter input. */
  private readonly funcOnlyCheckedButton: HTMLButtonElement;
  /** Whether the functionality listing shows only the entries APPLIED (checked) on the element. */
  private onlyCheckedFunc = false;
  /** The inline filter input of the SECOND (non-applicable) functionality listing. */
  private readonly allFuncFilter: HTMLInputElement;
  /** The "only checked" toggle right of the SECOND functionality listing's filter input. */
  private readonly allFuncOnlyCheckedButton: HTMLButtonElement;
  /** Whether the SECOND functionality listing shows only the entries APPLIED (checked) on the element. */
  private onlyCheckedFuncAll = false;
  /** The container of the SECOND list: functionalities NOT applicable to the element. */
  private readonly funcOptionsAll: HTMLDivElement;
  /** The wrapper of the second list (its visibility is toggled by {@link allToggleButton}). */
  private readonly funcAllList: HTMLDivElement;
  /** The header button that shows/hides the second (non-applicable) functionality list. */
  private readonly allToggleButton: HTMLButtonElement;
  /** Whether the second (non-applicable) functionality list is currently visible. */
  private showInapplicable = false;
  /** The current filter query for the functionality picker. */
  private funcQuery = "";
  /** The current filter query for the second (non-applicable) functionality listing. */
  private allQuery = "";
  /**
   * The remembered FILTER query of every conditional branch picker, keyed by
   * {@link branchQueryKey} (`ownerId|prefix`). Selecting a branch functionality re-renders the whole
   * parameter table; without this the branch's filter box would be reset to empty each time.
   */
  private readonly branchQueries = new Map<string, string>();
  /** The listing box of the APPLICABLE functionality list (toggled by {@link mainToggleButton}). */
  private readonly funcList: HTMLDivElement;
  /** The header button that shows/hides the APPLICABLE functionality list. */
  private readonly mainToggleButton: HTMLButtonElement;
  /** Whether the APPLICABLE functionality list is currently visible (collapsed by default). */
  private showApplicable = false;
  /** The listing box of the APPLICABLE standard-configuration list (toggled by {@link stdMainToggleButton}). */
  private readonly stdList: HTMLDivElement;
  /** The header button that shows/hides the APPLICABLE standard-configuration list. */
  private readonly stdMainToggleButton: HTMLButtonElement;
  /** Whether the APPLICABLE standard-configuration list is currently visible (collapsed by default). */
  private showStdApplicable = false;
  /** The container holding the (filtered) APPLICABLE standard-configuration option rows. */
  private readonly stdOptions: HTMLDivElement;
  /** The inline filter input of the applicable standard-configuration listing. */
  private readonly stdFilter: HTMLInputElement;
  /** The "only checked" toggle sitting RIGHT OF the standard-configuration filter input. */
  private readonly stdOnlyCheckedButton: HTMLButtonElement;
  /** Whether the standard-configuration listing shows only the APPLIED (checked) entries. */
  private onlyCheckedStd = false;
  /** The inline filter input of the SECOND (non-applicable) standard-configuration listing. */
  private readonly stdAllFilter: HTMLInputElement;
  /** The "only checked" toggle right of the SECOND standard-configuration filter input. */
  private readonly stdAllOnlyCheckedButton: HTMLButtonElement;
  /** Whether the SECOND standard-configuration listing shows only the entries APPLIED (checked). */
  private onlyCheckedStdAll = false;
  /** The container of the SECOND standard-config listing: configurations NOT applicable to the element. */
  private readonly stdOptionsAll: HTMLDivElement;
  /** The wrapper of the second standard-config listing (its visibility is toggled by {@link stdToggleButton}). */
  private readonly stdAllList: HTMLDivElement;
  /** The header button that shows/hides the second (non-applicable) standard-configuration list. */
  private readonly stdToggleButton: HTMLButtonElement;
  /** Whether the second (non-applicable) standard-configuration list is currently visible. */
  private showStdInapplicable = false;
  /** The current filter query for the applicable standard-configuration listing. */
  private stdQuery = "";
  /** The current filter query for the second (non-applicable) standard-configuration listing. */
  private stdAllQuery = "";
  /**
   * The listing row whose documentation the shared API-Doc viewer currently shows (right-click), if
   * any. Used to ignore `mouseleave` events of unrelated rows when deciding whether to dismiss it.
   */
  private docAnchorRow: HTMLElement | undefined;
  /**
   * Standard configurations activated through THIS panel (see {@link activateStandardConfig}), in their
   * original casing. Merged into {@link locallyActiveIds} so the listing reflects an activation
   * immediately — even when the `codbi-prop-standards` property cannot be read back yet (no standards
   * editor mounted, running element preview, …).
   */
  private readonly locallyActivatedStandards = new Set<string>();
  /** The standard-configuration section, hidden while the form-level CodBi enable checkbox is unchecked. */
  private readonly stdSection: HTMLElement;
  /** The functionality section, hidden while the form-level CodBi enable checkbox is unchecked. */
  private readonly funcSection: HTMLElement;
  /** The parameter table section, hidden while the form-level CodBi enable checkbox is unchecked. */
  private readonly paramSection: HTMLElement;
  /** The activation notice shown in place of the panel while the form-level CodBi enable checkbox is unchecked. */
  private readonly codBiDisabledHint: HTMLElement;
  /** The loading-animation disable section (a foldable `<details>`, hidden while the form-level CodBi
   * enable checkbox is unchecked). */
  private readonly loaderSection: HTMLElement;
  /** The horizontal ruler that separates the functionality double-button from the loader section. It is
   * a sibling before the loader `<details>` and is hidden together with that section while CodBi is off. */
  private readonly loaderRuler: HTMLElement;
  /** The switch checkbox of the loaderSection (ON disables the loader for the element). */
  private readonly loaderSwitchInput: HTMLInputElement;
  /** The designer-CSS launcher button inside the loaderSection (its value is the encoded
   * stylesheet stored on the element's persist `properties` under `codbi_mirror_designer_css`). */
  private readonly loaderCssButton: HTMLButtonElement;

  constructor(config: TEditorCfg<IElementFunctionalityConfigDescriptor>) {
    super(config, "", "text");
    this.selected = this.currentSelectedFunctionalities(selectedProperty(ELEMENT_FUNCS_PROPERTY));

    this.root = document.createElement("div");
    this.root.className = "codbi-func-config codbi-func-config--element";
    this.root.style.cssText = "display:flex;flex-direction:column;gap:10px;";

    // #region 1. Functionality picker (list with an INLINE filter + checkboxes). The "+" button that
    // used to sit in the header was removed as useless: the checkbox list below adds/removes
    // functionalities directly.
    const funcSection = document.createElement("div");
    funcSection.className = "codbi-func-config__section";
    // The toggle for the SECOND (non-applicable) functionality list. It is ALWAYS visible but placed
    // BELOW the list(s); the list it controls stays hidden until the user clicks it.
    const allToggleButton = document.createElement("button");
    allToggleButton.type = "button";
    allToggleButton.className = "codbi-func-config__show-all";
    allToggleButton.setAttribute("aria-expanded", "false");
    allToggleButton.addEventListener("click", () => this.toggleInapplicableList());
    // Explains what the button is for (native tooltip).
    allToggleButton.title = kI18n("designer.element.property.funcs.more.hint");
    // The toggle of the APPLICABLE list, placed ABOVE the list it controls (the "not declared" toggle
    // sits BELOW its list). It carries the SAME `.codbi-func-config__show-all` style; only the top
    // margin is neutralized by the `--main` modifier (see frame.css). Like the second list, the
    // applicable list starts COLLAPSED and is revealed by this button.
    const mainToggleButton = document.createElement("button");
    mainToggleButton.type = "button";
    mainToggleButton.className = "codbi-func-config__show-all codbi-func-config__show-all--main";
    mainToggleButton.setAttribute("aria-expanded", "false");
    mainToggleButton.addEventListener("click", () => this.toggleApplicableList());
    // Explains what the button is for (native tooltip).
    mainToggleButton.title = kI18n("designer.element.property.funcs.hint");
    // The listing box CONTAINS the filter input (top) and the option rows below it.
    const funcList = document.createElement("div");
    funcList.className = "codbi-func-config__funclist";
    // Inside the double-button frame, so it carries no border of its own (see frame.css).
    funcList.style.cssText = "max-height:220px;overflow:auto;padding:4px;";
    const funcFilter = document.createElement("input");
    funcFilter.type = "text";
    funcFilter.className = "codbi-func-config__filter";
    funcFilter.placeholder = kI18n("designer.widget.functionality.filterFuncs");
    funcFilter.value = this.funcQuery;
    funcFilter.style.cssText = "flex:1 1 auto;min-width:0;box-sizing:border-box;margin:0;";
    funcFilter.addEventListener("input", () => {
      this.funcQuery = funcFilter.value;
      this.renderFunctionalityList();
    });
    // The "only checked" toggle right of the filter: narrows the listing to the functionalities
    // currently APPLIED to the element (the same control the form-level standards tree offers).
    const funcOnlyCheckedButton = this.buildOnlyCheckedButton(
      "designer.element.functionality.onlyChecked",
      () => this.onlyCheckedFunc,
      () => {
        this.onlyCheckedFunc = !this.onlyCheckedFunc;
        this.renderFunctionalityList();
      },
    );
    // One row: the filter input takes the remaining width, the toggle keeps its natural size.
    const funcFilterRow = document.createElement("div");
    funcFilterRow.className = "codbi-func-config__filterrow";
    funcFilterRow.append(funcFilter, funcOnlyCheckedButton);
    const funcOptions = document.createElement("div");
    funcOptions.className = "codbi-func-config__options";
    funcList.append(funcFilterRow, funcOptions);
    // The SECOND list: functionalities NOT applicable to the currently selected element. It is hidden
    // until the user clicks the show-all toggle (placed BELOW the list). It exists so a functionality whose applicability is not
    // (yet) declared for this element — e.g. a future plugin-provided widget type that IS in fact
    // compatible — can still be applied deliberately.
    const funcAllList = document.createElement("div");
    funcAllList.className = "codbi-func-config__funclist codbi-func-config__funclist--all";
    // Inside the double-button frame, so it carries no border of its own (see frame.css).
    funcAllList.style.cssText = "max-height:220px;overflow:auto;padding:4px;display:none;";
    const allFuncFilter = document.createElement("input");
    allFuncFilter.type = "text";
    allFuncFilter.className = "codbi-func-config__filter";
    allFuncFilter.placeholder = kI18n("designer.widget.functionality.filterFuncs");
    allFuncFilter.value = this.allQuery;
    allFuncFilter.style.cssText = "flex:1 1 auto;min-width:0;box-sizing:border-box;margin:0;";
    allFuncFilter.addEventListener("input", () => {
      this.allQuery = allFuncFilter.value;
      this.renderFunctionalityList();
    });
    // The SAME "only checked" toggle right of this listing's filter — the switch belongs to EVERY
    // listing, not just the applicable one.
    const allFuncOnlyCheckedButton = this.buildOnlyCheckedButton(
      "designer.element.functionality.onlyChecked",
      () => this.onlyCheckedFuncAll,
      () => {
        this.onlyCheckedFuncAll = !this.onlyCheckedFuncAll;
        this.renderFunctionalityList();
      },
    );
    const allFuncFilterRow = document.createElement("div");
    allFuncFilterRow.className = "codbi-func-config__filterrow";
    allFuncFilterRow.append(allFuncFilter, allFuncOnlyCheckedButton);
    const funcOptionsAll = document.createElement("div");
    funcOptionsAll.className = "codbi-func-config__options codbi-func-config__options--all";
    funcAllList.append(allFuncFilterRow, funcOptionsAll);
    // The two toggles (the section's "Funktionalitäten" opener and the "more" opener below it) form
    // ONE stacked double button split into a TOP part and a BOTTOM part (see frame.css). The top part
    // holds the "Funktionalitäten" half AND its applicability listing (which therefore sits above the
    // divider); the bottom part holds the "Weitere Funktionalitäten" half and the complement listing.
    const funcTop = document.createElement("div");
    funcTop.className = "codbi-func-config__part";
    funcTop.append(mainToggleButton, funcList);
    const funcBottom = document.createElement("div");
    funcBottom.className = "codbi-func-config__part";
    funcBottom.append(allToggleButton, funcAllList);
    const funcToggles = document.createElement("div");
    funcToggles.className = "codbi-func-config__double";
    funcToggles.append(funcTop, funcBottom);
    funcSection.append(funcToggles);
    this.funcSection = funcSection;
    this.funcFilter = funcFilter;
    this.funcOnlyCheckedButton = funcOnlyCheckedButton;
    this.allFuncFilter = allFuncFilter;
    this.allFuncOnlyCheckedButton = allFuncOnlyCheckedButton;
    this.funcOptions = funcOptions;
    this.funcList = funcList;
    this.mainToggleButton = mainToggleButton;
    this.funcAllList = funcAllList;
    this.funcOptionsAll = funcOptionsAll;
    this.allToggleButton = allToggleButton;
    // #endregion 1. Functionality picker.

    // #region 2. Standard-configuration listing. Shows the AVAILABLE CodBi standard configurations as
    // two lists split by whether the class applies to the selected element's widget type — the same
    // "applicable / not-applicable" split as the functionality lists. Holistic configurations and any
    // `Active` (form-level toggle) state are ignored here: the Configurations metadata is global, not
    // per-form. Each row carries a checkbox (styled identically to the functionality checkboxes) that
    // applies/removes the class on the selected element — the class IS the runtime hook of the
    // configuration. A config that provides no CSS class renders an informational row without a
    // checkbox, since there is nothing to apply.
    const stdSection = document.createElement("div");
    stdSection.className = "codbi-func-config__section codbi-func-config__section--standards";
    // NOTE: no separate `<strong>` section title — the APPLICABLE list's toggle button carries the
    // "Standard configurations" label, so it acts as BOTH the section heading and its collapse control.
    // The toggle for the SECOND (non-applicable) standard-configuration list. It stays hidden until
    // the user clicks it (placed BELOW the list it controls), mirroring the functionality toggle.
    const stdToggleButton = document.createElement("button");
    stdToggleButton.type = "button";
    stdToggleButton.className = "codbi-func-config__show-all codbi-func-config__show-all--std";
    stdToggleButton.setAttribute("aria-expanded", "false");
    stdToggleButton.addEventListener("click", () => this.toggleStdInapplicableList());
    // Explains what the button is for (native tooltip).
    stdToggleButton.title = kI18n("designer.element.standardConfig.more.hint");
    // The listing box CONTAINS the filter input (top) and the option rows below it.
    const stdList = document.createElement("div");
    stdList.className = "codbi-func-config__funclist";
    // Inside the double-button frame, so it carries no border of its own (see frame.css).
    stdList.style.cssText = "max-height:160px;overflow:auto;padding:4px;";
    const stdFilter = document.createElement("input");
    stdFilter.type = "text";
    stdFilter.className = "codbi-func-config__filter";
    stdFilter.placeholder = kI18n("designer.element.standardConfig.filter");
    stdFilter.value = this.stdQuery;
    stdFilter.style.cssText = "flex:1 1 auto;min-width:0;box-sizing:border-box;margin:0;";
    stdFilter.addEventListener("input", () => {
      this.stdQuery = stdFilter.value;
      this.renderStandardConfigList();
    });
    // The "only checked" toggle right of the filter: narrows the listing to the standard-configuration
    // classes currently APPLIED to the element (mirrors the functionality listing and the
    // form-level standards tree).
    const stdOnlyCheckedButton = this.buildOnlyCheckedButton(
      "designer.element.standardConfig.onlyChecked",
      () => this.onlyCheckedStd,
      () => {
        this.onlyCheckedStd = !this.onlyCheckedStd;
        this.renderStandardConfigList();
      },
    );
    const stdFilterRow = document.createElement("div");
    stdFilterRow.className = "codbi-func-config__filterrow";
    stdFilterRow.append(stdFilter, stdOnlyCheckedButton);
    // The toggle of the APPLICABLE standard-configuration list, placed between the section title and
    // the list (mirrors the functionality section). Same `.codbi-func-config__show-all` style; the
    // list starts COLLAPSED like the second one.
    const stdMainToggleButton = document.createElement("button");
    stdMainToggleButton.type = "button";
    stdMainToggleButton.className = "codbi-func-config__show-all codbi-func-config__show-all--main";
    stdMainToggleButton.setAttribute("aria-expanded", "false");
    stdMainToggleButton.addEventListener("click", () => this.toggleStdApplicableList());
    // Explains what the button is for (native tooltip).
    stdMainToggleButton.title = kI18n("designer.element.standardConfig.label.hint");
    const stdOptions = document.createElement("div");
    stdOptions.className = "codbi-func-config__options";
    stdList.append(stdFilterRow, stdOptions);
    // The SECOND list: available standard configurations NOT applicable to the selected element.
    const stdAllList = document.createElement("div");
    stdAllList.className = "codbi-func-config__funclist codbi-func-config__funclist--all";
    // Inside the double-button frame, so it carries no border of its own (see frame.css).
    stdAllList.style.cssText = "max-height:160px;overflow:auto;padding:4px;display:none;";
    const stdAllFilter = document.createElement("input");
    stdAllFilter.type = "text";
    stdAllFilter.className = "codbi-func-config__filter";
    stdAllFilter.placeholder = kI18n("designer.element.standardConfig.filter");
    stdAllFilter.value = this.stdAllQuery;
    stdAllFilter.style.cssText = "flex:1 1 auto;min-width:0;box-sizing:border-box;margin:0;";
    stdAllFilter.addEventListener("input", () => {
      this.stdAllQuery = stdAllFilter.value;
      this.renderStandardConfigList();
    });
    // The SAME "only checked" toggle right of this listing's filter — every listing has it.
    const stdAllOnlyCheckedButton = this.buildOnlyCheckedButton(
      "designer.element.standardConfig.onlyChecked",
      () => this.onlyCheckedStdAll,
      () => {
        this.onlyCheckedStdAll = !this.onlyCheckedStdAll;
        this.renderStandardConfigList();
      },
    );
    const stdAllFilterRow = document.createElement("div");
    stdAllFilterRow.className = "codbi-func-config__filterrow";
    stdAllFilterRow.append(stdAllFilter, stdAllOnlyCheckedButton);
    const stdOptionsAll = document.createElement("div");
    stdOptionsAll.className = "codbi-func-config__options codbi-func-config__options--all";
    stdAllList.append(stdAllFilterRow, stdOptionsAll);
    // Same stacked double-button wrapper as the functionality section (see the comment there): a TOP
    // part (opener + its applicability listing, above the divider) and a BOTTOM part (the "Weitere"
    // opener + the complement listing).
    const stdTop = document.createElement("div");
    stdTop.className = "codbi-func-config__part";
    stdTop.append(stdMainToggleButton, stdList);
    const stdBottom = document.createElement("div");
    stdBottom.className = "codbi-func-config__part";
    stdBottom.append(stdToggleButton, stdAllList);
    const stdToggles = document.createElement("div");
    stdToggles.className = "codbi-func-config__double";
    stdToggles.append(stdTop, stdBottom);
    stdSection.append(stdToggles);
    this.stdSection = stdSection;
    this.stdOptions = stdOptions;
    this.stdFilter = stdFilter;
    this.stdOnlyCheckedButton = stdOnlyCheckedButton;
    this.stdAllFilter = stdAllFilter;
    this.stdAllOnlyCheckedButton = stdAllOnlyCheckedButton;
    this.stdList = stdList;
    this.stdMainToggleButton = stdMainToggleButton;
    this.stdAllList = stdAllList;
    this.stdOptionsAll = stdOptionsAll;
    this.stdToggleButton = stdToggleButton;
    // #endregion 2. Standard-configuration listing.
    // #region 2b. Loading-animation disable. A ruler below the functionality double-button opens a new
    // section holding exactly ONE setting: a switch that, when ON, writes `data-cb-LOADER="none"` onto
    // the element so the runtime skips the loading spinner FOR THIS element - overriding BOTH the
    // form-level "disable loader" switch and the plugin property (see loaderDisabledFor in global-scope).
    // The section is a FOLDABLE `<details>`: the ruler + title header stay visible as the summary, and
    // the switch collapses / expands on the header click (mirrors the CodBi-inactive notice so the
    // panel stays compact until the user wants to configure the loader).
    const loaderSection = document.createElement("details");
    loaderSection.className = "codbi-func-config__section codbi-func-config__section--loader";
    loaderSection.open = false;
    // A `<div>` (not an `<hr>`) with an explicit height/background: the designer's host stylesheets
    // reset `<hr>` elements (border/height zero), which left the divider invisible. A flex item with
    // an explicit 1px border-top always renders.
    const loaderRuler = document.createElement("div");
    loaderRuler.className = "codbi-func-config__ruler";
    loaderRuler.style.cssText =
      "flex:0 0 auto;display:block;width:100%;height:0;margin:2em 0 0;" +
      "border:0;border-top:1px solid rgba(0,0,0,0.18);";
    const loaderTitle = document.createElement("summary");
    loaderTitle.className = "codbi-func-config__title";
    loaderTitle.style.cursor = "pointer";
    // The designer host stylesheets hide the native `<details>` marker, so WITHOUT an explicit
    // disclosure arrow nobody can tell the header unfolds a panel. An inline chevron (▸/▾) renders
    // in every font and is flipped by the `toggle` listener on the `<details>` below.
    const loaderChevron = document.createElement("span");
    loaderChevron.className = "codbi-func-config__chevron";
    loaderChevron.setAttribute("aria-hidden", "true");
    loaderChevron.textContent = "▸";
    const loaderTitleText = document.createElement("span");
    // The section holds ALL settings that are common to form elements (currently the per-element
    // loader switch and the designer-only stylesheet), so it must NOT be titled "Lade-Animation" —
    // that is only one of its settings. "Elementeinstellungen" is the correct scoping title.
    loaderTitleText.textContent = kI18n("designer.element.property.elementSettings.title");
    loaderTitle.append(loaderChevron, loaderTitleText);
    // A row that carries the per-element loader-disable setting: a VISIBLE text label next to the
    // switch (the switch alone had only a tooltip, so its purpose was invisible).
    const loaderControlRow = document.createElement("span");
    loaderControlRow.className = "codbi-func-config__loader-row";
    const loaderLabelText = document.createElement("span");
    loaderLabelText.className = "codbi-func-config__loader-label";
    loaderLabelText.textContent = kI18n("designer.element.property.loader.disable");
    const loaderLabel = document.createElement("label");
    loaderLabel.className = "codbi-switch";
    loaderLabel.title = kI18n("designer.element.property.loader.disable");
    const loaderSwitch = document.createElement("input");
    loaderSwitch.type = "checkbox";
    loaderSwitch.className = "codbi-switch__input";
    loaderSwitch.title = kI18n("designer.element.property.loader.disable");
    loaderSwitch.setAttribute("aria-label", kI18n("designer.element.property.loader.disable"));
    loaderSwitch.addEventListener("change", () => this.writeLoaderAttribute(loaderSwitch.checked));
    const loaderTrack = document.createElement("span");
    loaderTrack.className = "codbi-switch__track";
    const loaderThumb = document.createElement("span");
    loaderThumb.className = "codbi-switch__thumb";
    loaderTrack.appendChild(loaderThumb);
    loaderLabel.append(loaderSwitch, loaderTrack);
    loaderControlRow.append(loaderLabelText, loaderLabel);
    // The designer-only stylesheet launcher: the same compact button the standalone property row used,
    // but now living INSIDE this section so it travels with the other per-element settings. The value
    // is read/written on the SELECTED element's persist `properties` bag (see `currentDesignerCssValue`
    // / `applyDesignerCssValue`), and mirrors reflecting this element apply it in the designer.
    const loaderCssButton = document.createElement("button");
    loaderCssButton.type = "button";
    loaderCssButton.className = "codbi-element-css-button";
    loaderCssButton.title = kI18n("designer.element.property.designerCss");
    loaderCssButton.setAttribute("aria-label", kI18n("designer.element.property.designerCss"));
    this.loaderCssButton = loaderCssButton;
    attachCssValueTooltip(
      loaderCssButton,
      () => this.currentDesignerCssValue(),
      kI18n("designer.element.property.designerCss"),
    );
    loaderCssButton.addEventListener("click", (event) => {
      event.preventDefault();
      event.stopPropagation();
      openCssEditor({
        document: window.document,
        anchor: loaderCssButton,
        parameterName: kI18n("designer.element.property.designerCss"),
        value: this.currentDesignerCssValue(),
        spec: { type: "css", cssKind: "stylesheet" },
        onApply: (applied: string): void => this.applyDesignerCssValue(applied),
      });
    });
    // The `<summary>` must be the FIRST child of `<details>` for the disclosure widget to collapse.
    // The ruler (`loaderRuler`) therefore lives as a sibling BEFORE the `<details>` (see the append
    // call in the constructor), so the divider + title stay visible while only the settings fold away.
    loaderSection.append(loaderTitle, loaderControlRow, loaderCssButton);
    // Flip the chevron whenever the section opens/closes (the native marker is hidden by the host CSS).
    loaderSection.addEventListener("toggle", () => {
      loaderChevron.textContent = loaderSection.open ? "▾" : "▸";
    });
    this.loaderSection = loaderSection;
    this.loaderRuler = loaderRuler;
    this.loaderSwitchInput = loaderSwitch;
    // #endregion 2b. Loading-animation disable.

    // #region 3. Parameter table (applied directly to the selected element).
    const paramSection = document.createElement("div");
    paramSection.className = "codbi-func-config__section";
    const paramTitle = document.createElement("strong");
    paramTitle.className = "codbi-func-config__title";
    paramTitle.textContent = kI18n("designer.widget.functionality.parameters");
    // Hidden until the first parameter is rendered (see `renderParams`).
    paramTitle.style.display = "none";
    this.paramTitle = paramTitle;
    this.paramsHost = document.createElement("div");
    this.paramsHost.className = "codbi-func-config__params";
    paramSection.append(paramTitle, this.paramsHost);
    this.paramSection = paramSection;
    // #endregion 3. Parameter table.

    // #region 4. CodBi-disabled notice. Shown INSTEAD of the three sections above while the form-level
    // "CodBi aktiviert" checkbox (`codbi-prop-enable`) is unchecked. Rendered as a `<details>` block
    // that is FOLDED by default: with CodBi switched off the whole settings panel collapses to one
    // line (the summary) instead of occupying the pane with the full explanation; expanding it shows
    // the message on how to enable CodBi. It is hidden completely while CodBi IS enabled
    // (`syncCodBiEnabledVisibility` toggles the `display`).
    const codBiDisabledHint = document.createElement("details");
    codBiDisabledHint.className = "codbi-func-config__disabled";
    codBiDisabledHint.open = false;
    codBiDisabledHint.style.display = "none";
    const codBiDisabledTitle = document.createElement("summary");
    codBiDisabledTitle.className = "codbi-func-config__disabled-title";
    codBiDisabledTitle.textContent = kI18n("designer.element.property.codbi.inactive.title");
    const codBiDisabledText = document.createElement("p");
    codBiDisabledText.className = "codbi-func-config__disabled-text";
    codBiDisabledText.textContent = kI18n("designer.element.property.codbi.inactive.message");
    codBiDisabledHint.append(codBiDisabledTitle, codBiDisabledText);
    this.codBiDisabledHint = codBiDisabledHint;
    // #endregion 4. CodBi-disabled notice.

    // The loader ruler is a sibling BEFORE the foldable `<details>` loader section, so the divider
    // always separates the functionality double-button from the (collapsible) loader switch section.
    this.root.append(stdSection, funcSection, loaderRuler, loaderSection, paramSection, codBiDisabledHint);
    // The (potentially hundreds of) listing rows are built OFF the selection critical path — see
    // `scheduleElementConfigRender`. The collapsed lists look identical until the deferred pass runs.
    this.scheduleRender();
    this.syncApplicableVisibility();
    this.syncInapplicableVisibility();
    this.syncStdApplicableVisibility();
    this.syncStdInapplicableVisibility();
    // React immediately when the user flips the form-level "CodBi aktiviert" checkbox (no save needed).
    this.registerCodBiEnableListener();
    this.syncCodBiEnabledVisibility();
    this.syncLoaderSwitchState();
    this.syncLoaderCssState();
  }

  /** See {@link Editors.BaseEditor }'s **getElement**. */
  public override getElement(): JQuery {
    return $(this.root);
  }

  /** See {@link Editors.BaseEditor }'s **setValue**. Refreshes when FORMCYCLE (re)assigns the value. */
  public override setValue(data: unknown): void {
    this.selected = this.currentSelectedFunctionalities(
      data != null && String(data) !== "" ? String(data) : selectedProperty(ELEMENT_FUNCS_PROPERTY),
    );
    // Re-render BOTH listings when Formcycle (re)assigns the value / a different element is selected.
    // The standard-config listing depends on the currently selected element's widget class; without a
    // re-render here it stays locked to the state from construction time (when no element is selected
    // yet, so only fail-open configs like the "Print" ones appear applicable).
    //
    // Deferred (coalesced with the constructor's render): the selection highlight must paint first, so
    // the heavy row building happens in a later macrotask. A single selection therefore renders ONCE.
    this.scheduleRender();
    // Re-check the form-level "CodBi aktiviert" checkbox: the panel is hidden while CodBi is disabled.
    this.syncCodBiEnabledVisibility();
    this.syncLoaderSwitchState();
    this.syncLoaderCssState();
  }

  /** See {@link Editors.BaseEditor }'s **getValue**. */
  public override getValue(): string {
    return this.selected.join(",");
  }

  /**
   * Queues the heavy listing/parameter (re)render — see {@link scheduleElementConfigRender}. Coalesced,
   * so a selection (constructor + `setValue`) renders the panel exactly once and never blocks the
   * designer's selection highlight.
   */
  private scheduleRender(): void {
    scheduleElementConfigRender(this);
  }

  /**
   * Builds/refreshes all three listing areas NOW. Public because the deferred scheduler (and
   * {@link flushElementConfigRenders}) must be able to run it; the interactive handlers keep calling the
   * individual render methods directly so a user click still redraws immediately.
   */
  public renderNow(): void {
    // Invalidate any not-yet-run continuation of a chunked render: this pass supersedes it.
    this.renderGeneration++;
    this.renderFunctionalityList();
    this.renderStandardConfigList();
    this.renderParams();
  }

  /**
   * Deferred render entry point used by the scheduler: renders the three areas CHUNKED across
   * macrotasks, so one selection never produces a single long task that stalls input or paint.
   *
   * The LAZINESS lives HERE — the `shouldBuild*` gates are applied only on this (selection) path, so a
   * collapsed list is skipped while an interactive call ({@link renderNow}, the filter, the toggles, a
   * checkbox change) still redraws its list immediately. The chunking matters once a list was expanded.
   * A newer render (next selection / `setValue` / a forced {@link renderNow}) bumps
   * {@link renderGeneration}, which silently cancels the not-yet-run chunks of the superseded pass.
   */
  public renderDeferred(): void {
    const generation = ++this.renderGeneration;
    const step = (work: () => void, next?: () => void): void => {
      if (generation !== this.renderGeneration) {
        return;
      }
      try {
        work();
      } catch (x) {
        console.error("[CodBi] Element: deferred config panel render failed", x);
      }
      if (next) {
        window.setTimeout(next, 0);
      }
    };
    step(
      () => {
        if (this.shouldBuildFunctionalityRows()) {
          this.renderFunctionalityList();
        }
      },
      () =>
        step(
          () => {
            if (this.shouldBuildStandardConfigRows()) {
              this.renderStandardConfigList();
            }
          },
          () => step(() => this.renderParams()),
        ),
    );
  }

  /**
   * Whether the DEFERRED (selection) render must (re)build the functionality rows.
   *
   * BOTH functionality lists are COLLAPSED by default, and their filter / "only checked" controls live
   * INSIDE the collapsed box — so nobody can see the rows until the user expands a list. Rebuilding the
   * (potentially hundreds of) rows on every selection is exactly what made the click feel slow, so the
   * deferred pass builds only the lists that are actually expanded; the others are materialized on first
   * expand (see toggleApplicableList / toggleInapplicableList).
   *
   * NOTE: this gate is applied ONLY on the deferred path. It deliberately does NOT consider
   * `root.isConnected` any more: the designer mounts the editor's root at an arbitrary point AFTER
   * `setValue` (sometimes not at all before the panel is shown), and the former `!isConnected` fail-open
   * therefore built every row of both collapsed lists on such a selection — the very stall this
   * laziness exists to avoid. Interactive renders (filter, toggles, checkbox changes, an explicit
   * {@link renderNow}) are never gated, so they behave exactly as before.
   */
  private shouldBuildFunctionalityRows(): boolean {
    return this.showApplicable || this.showInapplicable;
  }

  /** Same gate for the standard-configuration rows (see {@link shouldBuildFunctionalityRows}). */
  private shouldBuildStandardConfigRows(): boolean {
    return this.showStdApplicable || this.showStdInapplicable;
  }

  /**
   * @returns the live DOM node of the element being edited, used as the CSS editor's preview root so
   * the preview shows exactly the element the parameter belongs to.
   *
   * @param element - The item being configured.
   */
  private previewRootFor(element: IItemLike | undefined): HTMLElement | null {
    try {
      const provider = element as unknown as { getItemContentCell?: () => Array<HTMLElement | undefined> };
      return provider?.getItemContentCell?.()[0] ?? null;
    } catch {
      return null;
    }
  }

  /** The element the editor currently applies to (the selected master item), or `undefined`. */
  private targetElement(): IItemLike | undefined {
    try {
      const designer = instance() as unknown as IDesignerLike | undefined;
      return designer?.getSelectedMasterItem?.();
    } catch {
      return undefined;
    }
  }

  /**
   * The functionalities to show as APPLIED on the selected element, in normalized (lowercase) form.
   *
   * Built from BOTH sources of truth, de-duplicated through {@link parseCsv}:
   * 1. the Formcycle-derived `funcs` property value (usually the `data-cb-func` CSV);
   * 2. the RAW `data-cb-func` attribute on the element itself.
   *
   * Formcycle's own attribute → `funcs` derivation can be unreliable when a functionality is written
   * with an atypical casing (e.g. `DATE.MIN` instead of `Date.Min`): entries it cannot match
   * case-sensitively may be dropped from the derived property while still living on the actual
   * `data-cb-func` attribute. Merging the raw attribute (both through the case-insensitive
   * {@link parseCsv}) guarantees a functionality is marked as selected no matter which casing it was
   * written with; `parseCsv` lowercases and de-duplicates, so the casing variant is not duplicated.
   */
  private currentSelectedFunctionalities(propertyValue: string): string[] {
    const fromProperty = parseCsv(propertyValue);
    const raw = currentAttributeValueForItem(this.targetElement(), CB_FUNC_ATTRIBUTE);
    return parseCsv([fromProperty.join(","), raw].filter((entry) => entry.length > 0).join(","));
  }

  /**
   * The applicability view of the selected element (widget class name + property bag), used to filter
   * the functionality list by the element's type and properties (e.g. its `datatype`).
   */
  private applicabilityElement(): IApplicabilityElement | undefined {
    const item = this.targetElement();

    if (!item) {
      return undefined;
    }

    let properties: Record<string, unknown> | undefined;

    try {
      properties = item.getPersist?.()?.properties;
    } catch {
      properties = undefined;
    }
    const result = { className: item.className ?? undefined, properties };
    return result;
  }

  /**
   * Writes OR removes the per-element loader-disable attribute (`data-cb-LOADER="none"`) on the
   * SELECTED element. Called from the loader section's switch. Since the runtime's `loaderDisabledFor`
   * treats `=== "none"` as "skip the spinner", switching the toggle ON persists the attribute and OFF
   * removes it (case-resolved, so no `cbLOADER`/`data-cb-LOADER` duplicate is ever created).
   */
  private writeLoaderAttribute(disabled: boolean): void {
    const item = this.targetElement();
    if (!item) {
      // No element selected - cannot persist; reflect that by resetting the switch to OFF.
      this.loaderSwitchInput.checked = false;
      return;
    }
    const resolved = this.resolveAttributeCase(item, LOADER_DISABLE_ATTRIBUTE);
    if (disabled) {
      setItemAttributeValueQuiet(item as never, resolved, LOADER_DISABLE_VALUE);
    } else {
      removeFuncAttributeQuiet(item as never, resolved);
    }
    this.writeFuncAttribute(item, this.selected.join(","));
  }

  /**
   * Syncs the loader-disable switch to the CURRENT value of `data-cb-LOADER` on the selected element,
   * so the switch reflects the true per-element state whenever the editor (re)opens.
   */
  private syncLoaderSwitchState(): void {
    const item = this.targetElement();
    const value = this.resolveAttributeCaseValue(item, LOADER_DISABLE_ATTRIBUTE);
    this.loaderSwitchInput.checked = value.trim().toLocaleLowerCase() === LOADER_DISABLE_VALUE.toLocaleLowerCase();
  }

  /**
   * The (encoded) designer-only stylesheet currently stored on the SELECTED element's persist
   * `properties` bag under `ELEMENT_DESIGNER_CSS_PROPERTY` (`codbi_mirror_designer_css`). Mirrors
   * reflecting this element read the very same property server-side to stamp the CSS onto their
   * designer-only preview (see `XMirror.renderItemPreview`).
   *
   * @returns The stored value, or `""` when absent (also when no element is selected).
   */
  private currentDesignerCssValue(): string {
    try {
      const persisted = this.targetElement()?.getPersist?.()?.properties;
      const raw: unknown = persisted?.[ELEMENT_DESIGNER_CSS_PROPERTY];
      return raw == null ? "" : String(raw);
    } catch {
      return "";
    }
  }

  /**
   * Writes `value` into the SELECTED element's persist `properties` bag as the designer-only
   * stylesheet (`codbi_mirror_designer_css`). An empty value REMOVES the property so no stale CSS is
   * shipped to mirrors. Uses the fast property-bag write (the same quiet path the parameter table and
   * the loader switch use) so the panel stays responsive on the SELECTED master item; it writes into
   * every writable property bag and nudges the persist differ, which is all that is needed to persist.
   */
  private applyDesignerCssValue(value: string): void {
    const item = this.targetElement();
    if (!item) {
      return;
    }
    const applied = String(value ?? "");
    if (applied === "") {
      // Remove the key entirely (writing `""` would leave the mirror reading an empty-but-present CSS).
      try {
        const persisted = item.getPersist?.()?.properties;
        if (persisted && ELEMENT_DESIGNER_CSS_PROPERTY in persisted) {
          delete persisted[ELEMENT_DESIGNER_CSS_PROPERTY];
        }
      } catch {
        // ignore
      }
    } else {
      setItemPropertyValueQuiet(item as never, ELEMENT_DESIGNER_CSS_PROPERTY, applied);
    }
    this.syncLoaderCssState();
  }

  /** Repaints the designer-CSS launcher button to the selected element's CURRENT stored value. */
  private syncLoaderCssState(): void {
    this.renderDesignerCssButton(this.currentDesignerCssValue());
  }

  /** Reflects whether a stylesheet value is currently stored (green fill vs. orange outline). */
  private renderDesignerCssButton(value: string): void {
    const hasValue = value.trim().length > 0;
    this.loaderCssButton.classList.toggle("codbi-element-css-button--has-value", hasValue);
    this.loaderCssButton.textContent = hasValue
      ? `✎ ${kI18n("designer.element.property.designerCss.edit")}`
      : `✎ ${kI18n("designer.element.property.designerCss.add")}`;
  }

  /**
   * Writes the `data-cb-func` attribute onto an element — or REMOVES it entirely when no functionality
   * is active (`csv` empty). Leaving an empty `data-cb-func` behind would make the runtime/preview
   * still treat the element as having a functionality applied, so an empty selection must drop the
   * attribute rather than persist an empty value.
   */
  private writeFuncAttribute(item: IItemLike, csv: string): void {
    if (csv === "") {
      removeFuncAttributeQuiet(item as never, CB_FUNC_ATTRIBUTE);
    } else {
      setItemAttributeValueQuiet(item as never, CB_FUNC_ATTRIBUTE, csv);
    }
  }

  /**
   * Writes one `data-cb-*` attribute onto the SELECTED element itself (the element being edited) and
   * re-asserts its `data-cb-func` tag. A no-op when no element is selected (there is no valid node to
   * carry the attribute). Uses the same write path as the Functionality widget (see
   * `setItemAttributeValue`), so the change lands in both the live and the persisted property bags.
   */
  private writeAttribute(name: string, value: string): void {
    const item = this.targetElement();
    if (item) {
      // Use the QUIET write paths: they mutate the property bags and nudge the persist differ
      // without forcing the designer's shared AttributesEditor to re-valuate. The badge tables are
      // fast because their item is never the SELECTED one (so `syncAttributesEditor` early-returns);
      // this editor works on the SELECTED master item, so the non-quiet variant would run the full
      // `editor.setValue` + `triggerSetProperty` re-valuation on every keystroke — the ~1s lag.
      setItemAttributeValueQuiet(item as never, name, value);
      this.writeFuncAttribute(item, this.selected.join(","));
    }
  }

  /**
   * Writes one `data-cb-*` attribute for a parameter that a STANDARD CONFIGURATION provides, WITHOUT
   * touching `data-cb-func`: the configuration's CSS class carries the functionality, so tagging the
   * element would apply the functionality twice. An empty value REMOVES the attribute, which restores
   * the value the configuration itself applies (i.e. drops the override).
   *
   * @param name  - The full attribute name (e.g. `data-cb-cssheaderunfolded`).
   * @param value - The (changed) value; empty removes the override.
   */
  private writeOverrideAttribute(name: string, value: string): void {
    const item = this.targetElement();
    if (!item) {
      return;
    }
    // The runtime writes the attributes lowercased (`data-cb-cssheaderunfolded`) while the parameter key
    // keeps its declared casing — write under the EXISTING name so no case-duplicate is created.
    const resolved = this.resolveAttributeCase(item, name);
    if (value === "") {
      removeFuncAttributeQuiet(item as never, resolved);
      return;
    }
    setItemAttributeValueQuiet(item as never, resolved, value);
  }

  /**
   * Resolves the existing attribute name of `element` that equals `name` case-insensitively.
   *
   * @param element - The element whose attribute bag is inspected.
   * @param name    - The wanted attribute name.
   * @returns The existing name when one matches, else `name` itself.
   */
  private resolveAttributeCase(element: IItemLike | undefined, name: string): string {
    const existing = this.attributeEntriesOf(element).find(
      (entry) => String(entry.text).toLowerCase() === name.toLowerCase(),
    );
    return existing ? String(existing.text) : name;
  }

  /**
   * @returns the value of the attribute matching `name` case-insensitively (empty when absent).
   *
   * @param element - The element whose attribute bag is inspected.
   * @param name    - The wanted attribute name.
   */
  private resolveAttributeCaseValue(element: IItemLike | undefined, name: string): string {
    const entry = this.attributeEntriesOf(element).find(
      (candidate) => String(candidate.text).toLowerCase() === name.toLowerCase(),
    );
    return entry ? String(entry.value) : "";
  }

  /** @returns the raw `{ text, value }` attribute entries of the item (empty when unavailable). */
  private attributeEntriesOf(element: IItemLike | undefined): Array<{ text: string; value: string }> {
    try {
      const persisted = (
        element as unknown as {
          getPersist?: () => { properties?: { attributes?: Array<{ text: string; value: string }> } };
        }
      )?.getPersist?.();
      return persisted?.properties?.attributes ?? [];
    } catch {
      return [];
    }
  }

  /**
   * Resolves the functionalities contributed by the STANDARD CONFIGURATIONS that are currently applied
   * to the edited element (their CSS class is present). Their parameters are offered as OVERRIDES: the
   * rows show the values the configuration's runtime application wrote onto the element, and only a
   * CHANGED value is persisted as an attribute.
   *
   * A functionality already present in {@link selected} is skipped — it is listed once, as a regular
   * functionality group (which does tag `data-cb-func`).
   *
   * @param element - The edited element (its `cssclasses` decide which configurations apply).
   * @returns One entry per contributed functionality.
   */
  private standardConfigParameterGroups(element: IItemLike | undefined): IStandardConfigParamGroup[] {
    const groups: IStandardConfigParamGroup[] = [];
    if (!element) {
      return groups;
    }
    const applied = new Set(elementCssClasses(element as never).map((cssClass) => String(cssClass).toLowerCase()));
    const seen = new Set<string>();

    for (const [configId, classes, funcs] of activeStandardConfigs()) {
      for (const [cssClass, funcCsv] of Object.entries(funcs ?? {})) {
        if (!applied.has(cssClass.toLowerCase())) {
          continue;
        }
        // The literal parameter values the configuration applies (published by the config generator).
        const classSpec = classes?.[cssClass];
        const defaults: Readonly<Record<string, string>> =
          classSpec != null && typeof classSpec === "object" ? (classSpec.params ?? {}) : {};
        for (const funcId of parseCsv(funcCsv)) {
          const key = funcId.toLowerCase();
          if (key === "" || seen.has(key) || this.selected.includes(key)) {
            continue;
          }
          if (Object.keys(functionalityParameters(funcId)).length === 0) {
            continue;
          }
          seen.add(key);
          groups.push({ configId, cssClass, functionalityId: funcId, defaults });
        }
      }
    }

    return groups;
  }

  /**
   * Persists the current functionality selection into the element's `funcs` / `funcs_name` props.
   *
   * The values are written DIRECTLY into the item's property bags (quiet write) instead of firing the
   * designer's `set-property` callback. The callback makes FORMCYCLE re-valuate the whole property view
   * of the SELECTED item (~1s) — that was the lag that made toggling a functionality feel slow — while
   * the quiet bag write + persist-differ nudge is instant, exactly like the parameter writes
   * ({@link writeAttribute}) and the standard-config class toggle (`setElementCssClass`). The on-canvas
   * badges, which the `set-property` callback used to refresh, are refreshed explicitly instead.
   */
  private persistFunctionalities(): void {
    const csv = this.selected.join(",");
    // Cache the display names (original casing) resolved from the registry for the designer.
    const names = this.selected.map((id) => originalCaseKey(id)).filter((entry) => entry !== "");
    // The `data-cb-func` attribute lives directly on the selected element so the runtime/preview see
    // the applied functionalities even when only toggled without touching a parameter.
    const item = this.targetElement();
    if (item) {
      setItemPropertyValueQuiet(item as never, ELEMENT_FUNCS_PROPERTY, csv);
      setItemPropertyValueQuiet(item as never, ELEMENT_FUNCS_NAME_PROPERTY, names.join(","));
      this.writeFuncAttribute(item, csv);
    }
    // The `set-property` callback used to re-apply the canvas badges; keep them in sync after the
    // quiet write (the selected item's config panel re-renders itself below).
    refreshCodbiElementMarkers();
    this.renderParams();
  }

  /** Toggles a functionality in the current selection and persists the change. */
  private toggleFunctionality(id: string, on: boolean): void {
    const key = id.toLowerCase();
    if (on && !this.selected.includes(key)) {
      this.selected.push(key);
    } else if (!on) {
      this.selected = this.selected.filter((entry) => entry !== key);
    }
    // Persist (and re-render) FIRST, so the `funcs` / `data-cb-func` reflect the reduced selection
    // BEFORE any pruning. Persisting first guarantees that any subsequent read of the property (e.g. a
    // re-valuation triggered by the pruning's removals) already sees the reduced selection, so a
    // removed functionality cannot be re-added and its checkbox cannot stay checked.
    this.persistFunctionalities();
    this.renderFunctionalityList();
    if (!on) {
      // Removing a functionality also removes the element's `data-cb-<param>` attributes for the
      // parameters that belonged to it — but only when no OTHER still-active functionality needs the
      // same parameter (see {@link pruneRemovedFunctionalityParams}).
      this.pruneRemovedFunctionalityParams(key);
    }
  }

  /**
   * Removes this element's `data-cb-<param>` attributes for the parameters declared by the just
   * removed functionality (`removedId`) — but ONLY when no other still-active functionality (in
   * `this.selected`) also declares the same parameter. Parameters shared with another functionality
   * that remains active are kept, so that remaining functionality keeps working. Delegates the
   * decision (which attributes to drop) to the pure {@link paramsToRemoveForRemovedFunctionality}.
   */
  private pruneRemovedFunctionalityParams(removedId: string): void {
    const item = this.targetElement();
    if (!item) {
      return;
    }
    for (const attrName of paramsToRemoveForRemovedFunctionality(removedId, this.selected)) {
      // `removeFuncAttributeQuiet` matches both the prefixed and the bare attribute name, and is a
      // no-op when the attribute is not actually set on the element. It skips the shared
      // AttributesEditor re-valuation: the selection is already persisted quietly in
      // `persistFunctionalities`, so forcing a re-valuation here would only add the ~1s lag back.
      removeFuncAttributeQuiet(item as never, attrName);
    }
  }

  /**
   * Renders the two functionality option lists:
   *
   * 1. the **main** list with the functionalities applicable to the selected element (plus any
   *    already-selected one, which is never hidden so a selection cannot silently disappear);
   * 2. the **second** list (hidden until toggled) with the complement — the functionalities NOT deemed
   *    applicable to this element — so they can still be applied deliberately (e.g. when a future
   *    plugin-provided widget type IS compatible but the CodBi applicability metadata does not list it).
   */
  private renderFunctionalityList(): void {
    const query = this.funcQuery.trim().toLowerCase();
    const allQuery = this.allQuery.trim().toLowerCase();
    const available = listFunctionalities();
    const target = this.applicabilityElement();
    const mainFragment = document.createDocumentFragment();
    const otherFragment = document.createDocumentFragment();
    let mainShown = 0;
    for (const id of available) {
      const isSelected = this.selected.includes(id.toLowerCase());
      // Applicable = applicable to THIS element's widget type and, where the functionality declares
      // them (via `@SupportedFormelementtype`), property constraints such as `datatype`.
      const applicable = isSelected || functionalityAppliesTo(id, target);
      // Each listing has its OWN inline filter. Selected entries are never hidden by a filter
      // mismatch so a selection cannot silently disappear — UNLESS the "only checked" view is
      // active, which deliberately hides everything that is not applied to the element. The switch
      // is per LISTING: the applicable list uses `onlyCheckedFunc`, the complement uses
      // `onlyCheckedFuncAll`.
      const filterMatches =
        (applicable
          ? query.length === 0 || id.toLowerCase().includes(query)
          : allQuery.length === 0 || id.toLowerCase().includes(allQuery)) || isSelected;
      const onlyChecked = applicable ? this.onlyCheckedFunc : this.onlyCheckedFuncAll;
      const matches = filterMatches && (!onlyChecked || isSelected);
      if (!matches) {
        continue;
      }
      const row = this.buildFunctionalityRow(id, isSelected);
      if (applicable) {
        mainShown += 1;
        mainFragment.appendChild(row);
      } else {
        otherFragment.appendChild(row);
      }
    }
    if (mainShown === 0) {
      const empty = document.createElement("div");
      empty.style.cssText = "padding:4px;color:#6b7280;";
      empty.textContent = kI18n("designer.widget.functionality.noResults");
      mainFragment.appendChild(empty);
    }
    if (otherFragment.childElementCount === 0) {
      const empty = document.createElement("div");
      empty.style.cssText = "padding:4px;color:#6b7280;";
      empty.textContent = kI18n("designer.widget.functionality.noInapplicable");
      otherFragment.appendChild(empty);
    }
    this.funcOptions.replaceChildren(mainFragment);
    this.funcOptionsAll.replaceChildren(otherFragment);
    // Keep BOTH "only checked" toggles truthful even when a state changed programmatically.
    this.syncOnlyCheckedButton(this.funcOnlyCheckedButton, this.onlyCheckedFunc);
    this.syncOnlyCheckedButton(this.allFuncOnlyCheckedButton, this.onlyCheckedFuncAll);
  }

  /** Builds one functionality option row (checkbox + id) wired to {@link toggleFunctionality}. */
  private buildFunctionalityRow(id: string, isSelected: boolean): HTMLElement {
    const row = document.createElement("label");
    row.className = "codbi-func-config__option";
    row.style.cssText = "display:flex;align-items:center;gap:6px;padding:2px 4px;cursor:pointer;";
    // Hovering the row shows the functionality's short, localized description. The id is the
    // fallback so the row still has a useful tooltip when no Summary is published.
    const tooltip = functionalitySummary(id) || id;
    row.title = tooltip;
    const checkbox = document.createElement("input");
    checkbox.type = "checkbox";
    checkbox.value = id;
    checkbox.checked = isSelected;
    checkbox.addEventListener("change", () => this.toggleFunctionality(id, checkbox.checked));
    const text = document.createElement("span");
    text.textContent = id;
    text.title = tooltip;
    row.append(checkbox, text);
    // Right-clicking a row opens its documentation in the shared API-Doc viewer; leaving the row
    // without reaching the viewer closes it again.
    row.addEventListener("contextmenu", (event) => this.openDocsOnRightClick(event, "functionality", id, row));
    row.addEventListener("mouseleave", () => this.onRowPointerLeave(row));
    return row;
  }

  /**
   * Whether the form-level "CodBi aktiviert" checkbox (`codbi-prop-enable`, default `"0"`) is
   * currently checked for the edited form. Mirrors the `WhenCodBiEnabled` descriptor used for the
   * form-level CodBi panel (see `register-custom-form-properties.ts`): every non-essential CodBi
   * surface stays hidden while CodBi is disabled for the form.
   *
   * The LIVE DOM checkbox is consulted FIRST: it reflects the current UI state — including an
   * unsaved toggle — so flipping it updates this panel immediately, without a save + reload. The saved
   * form-property model is only consulted when no checkbox is present (e.g. the element panel is open
   * while the form's CodBi settings panel is not rendered), mirroring `getFormPropertyValueForCurrentLang`.
   * If neither is available the panel stays visible (the previous behaviour, so the gate never hides
   * the panel due to missing plumbing).
   */
  private isCodBiEnabled(): boolean {
    // The live checkbox is the authoritative, immediate source of truth when it exists.
    try {
      const checkbox = document.querySelector<HTMLInputElement>(CODBI_ENABLE_CHECKBOX_SELECTOR);
      if (checkbox) {
        return checkbox.checked === true;
      }
    } catch {
      // ignore, fall back to the saved form-property model below
    }
    try {
      const designer = instance() as unknown as
        | {
            getFormPropertyValueForCurrentLang?: (property: string) => unknown;
          }
        | undefined;
      const value = designer?.getFormPropertyValueForCurrentLang?.(Constants["designer.property.enable_codbi"]);
      if (value === "1" || value === 1 || value === true) {
        return true;
      }
      if (value !== undefined && value !== null && value !== "") {
        // A definitive non-truthy value ("0" / 0 / false) means CodBi is disabled for this form.
        return false;
      }
    } catch {
      // ignore
    }
    // Neither the checkbox nor the property model is available — keep the panel visible.
    return true;
  }

  /**
   * Registers a `change` listener on the form-level "CodBi aktiviert" checkbox so the panel reacts
   * IMMEDIATELY when the user flips it — no save + reload required. The checkbox lives in the form's
   * CodBi settings panel (a different DOM subtree), so it is queried by id. Only one listener is ever
   * attached to a given checkbox (tracked in a module-level {@link WeakSet}), because the editor is
   * re-instantiated on every element selection but the checkbox persists.
   */
  private registerCodBiEnableListener(): void {
    try {
      const checkbox = document.querySelector<HTMLInputElement>(CODBI_ENABLE_CHECKBOX_SELECTOR);
      if (checkbox && !codBiEnableCheckboxesWithListener.has(checkbox)) {
        codBiEnableCheckboxesWithListener.add(checkbox);
        checkbox.addEventListener("change", () => this.syncCodBiEnabledVisibility());
      }
    } catch {
      // The checkbox is not rendered yet — the next editor construction re-tries the registration.
    }
  }

  /**
   * Synchronizes the panel with the form-level "CodBi aktiviert" checkbox. While CodBi is disabled the
   * three configurable sections are hidden and a notice is shown in their place (the CodBi watermark
   * stays visible behind it), so the user sees an explanation instead of an empty shell. The root stays
   * attached so the watermark renders. Re-evaluated on every {@link setValue} and on every `change` of
   * the enabling checkbox (see {@link registerCodBiEnableListener}).
   */
  private syncCodBiEnabledVisibility(): void {
    const enabled = this.isCodBiEnabled();
    const contentHidden = enabled ? "" : "none";
    this.stdSection.style.display = contentHidden;
    this.funcSection.style.display = contentHidden;
    this.paramSection.style.display = contentHidden;
    this.loaderSection.style.display = contentHidden;
    this.loaderRuler.style.display = contentHidden;
    this.codBiDisabledHint.style.display = enabled ? "none" : "";
    // FOLD the panel while CodBi is inactive: without the padding/gap/watermark the editor shrinks to
    // the single collapsed summary row instead of looking like a full settings panel.
    this.root.classList.toggle("codbi-func-config--inactive", !enabled);
  }

  /** Shows/hides the APPLICABLE functionality list (and syncs its toggle button). */
  private toggleApplicableList(): void {
    this.showApplicable = !this.showApplicable;
    this.syncApplicableVisibility();
    // Focus the listing's filter right after expanding it, so the user can type immediately.
    if (this.showApplicable) {
      // The rows are built LAZILY (see shouldBuildFunctionalityRows) — materialize them on first expand.
      this.renderFunctionalityList();
      this.funcFilter.focus();
    }
  }

  /**
   * Builds the **“only checked”** toggle that sits RIGHT OF a listing's filter input.
   *
   * It is the same control the form-level standard-configuration tree (`MultiSelect`) offers: a
   * compact `✓` button that narrows the listing to the entries currently APPLIED to the selected
   * element. The state is exposed through `aria-pressed` (and the `--active` modifier that
   * `frame.css` paints darkorange), so it is both accessible and visually unmistakable. The button
   * calls back into the OWNING listing's render method, so the current filter query and the checked
   * state are always re-evaluated together — the filter input stays usable while the view is narrowed.
   *
   * @param labelKey The message key of the tooltip / accessible label.
   * @param isActive Reads whether the "only checked" view is currently on.
   * @param toggle   Flips the state and re-renders the owning listing.
   */
  private buildOnlyCheckedButton(labelKey: string, isActive: () => boolean, toggle: () => void): HTMLButtonElement {
    const button = document.createElement("button");
    button.type = "button";
    button.className = "codbi-func-config__only";
    // The check mark is decorative: the accessible name comes from the tooltip / aria-label below.
    button.textContent = "\u2713";
    const label = kI18n(labelKey);
    button.title = label;
    button.setAttribute("aria-label", label);
    button.setAttribute("aria-pressed", String(isActive()));
    button.classList.toggle("codbi-func-config__only--active", isActive());
    button.addEventListener("click", (event) => {
      // The button lives INSIDE the listing's `<label>`-free filter row but a click must never
      // bubble up to the collapsible double button that frames the whole listing.
      event.preventDefault();
      event.stopPropagation();
      toggle();
      const active = isActive();
      button.setAttribute("aria-pressed", String(active));
      button.classList.toggle("codbi-func-config__only--active", active);
    });
    return button;
  }

  /**
   * Re-applies the current "only checked" state to a listing's toggle button (`aria-pressed` plus the
   * `--active` modifier that `frame.css` paints darkorange), so the button never lies about the view.
   *
   * @param button The toggle button of a listing.
   * @param active Whether that listing currently shows only the checked entries.
   */
  private syncOnlyCheckedButton(button: HTMLButtonElement, active: boolean): void {
    button.setAttribute("aria-pressed", String(active));
    button.classList.toggle("codbi-func-config__only--active", active);
  }

  /**
   * Sets a toggle button's `▾`/`▸` state indicator, its `aria-expanded` attribute and its
   * state-INDEPENDENT label resolved from `labelKey` — the text never changes with the state, only
   * the arrow does (e.g. "▸ Funktionalitäten" / "▾ Funktionalitäten").
   *
   * @param button   The toggle button to update.
   * @param expanded Whether the list it controls is currently expanded.
   * @param labelKey The message key of the (fixed) button label.
   */
  private syncToggleButton(button: HTMLButtonElement, expanded: boolean, labelKey: string): void {
    // The chevron is its OWN element (not part of the label text) so `frame.css` can render it larger
    // than the label — the `▸`/`▾` glyphs are barely visible at the button's 11px label size. It is
    // purely decorative (the state is exposed via `aria-expanded`).
    const chevron = document.createElement("span");
    chevron.className = "codbi-func-config__show-all__chevron";
    chevron.setAttribute("aria-hidden", "true");
    chevron.textContent = expanded ? "\u25BE" : "\u25B8";
    // The label is its OWN element as well: a half of a double button must stay ONE thin line, so the
    // label is ellipsized instead of WRAPPING (a wrapped label made the "Funktionalitäten" double
    // taller than the "Standard-Konfigurationen" one — see frame.css).
    const label = document.createElement("span");
    label.className = "codbi-func-config__show-all__label";
    // The leading space keeps `textContent` identical to the previous plain-text form.
    label.textContent = ` ${kI18n(labelKey)}`;
    button.replaceChildren(chevron, label);
    button.setAttribute("aria-expanded", String(expanded));
  }

  /** Applies {@link showApplicable} to the APPLICABLE functionality list and its toggle button. */
  private syncApplicableVisibility(): void {
    this.funcList.style.display = this.showApplicable ? "block" : "none";
    // The button doubles as the section heading: "Funktionalitäten".
    this.syncToggleButton(this.mainToggleButton, this.showApplicable, "designer.widget.functionality.funcs");
  }

  /** Shows/hides the second (non-applicable) functionality list. */
  private toggleInapplicableList(): void {
    this.showInapplicable = !this.showInapplicable;
    this.syncInapplicableVisibility();
    // Focus the listing's filter right after expanding it, so the user can type immediately.
    if (this.showInapplicable) {
      // The rows are built LAZILY (see shouldBuildFunctionalityRows) — materialize them on first expand.
      this.renderFunctionalityList();
      this.allFuncFilter.focus();
    }
  }

  /** Applies {@link showInapplicable} to the second list and its toggle button. */
  private syncInapplicableVisibility(): void {
    this.funcAllList.style.display = this.showInapplicable ? "block" : "none";
    // "Weitere Funktionalitäten".
    this.syncToggleButton(this.allToggleButton, this.showInapplicable, "designer.element.property.funcs.more");
  }

  /**
   * Renders the two **standard-configuration** lists:
   *
   * 1. the **main** list with the CSS standard **classes** the AVAILABLE CodBi standard
   *    configurations provide AND that are applicable to the selected element (applicability by the
   *    class's own widget list / the functionalities it applies — fail-open when the config declares
   *    none), plus every class already applied to the element;
   * 2. the **second** list (hidden until toggled) with the complement — the CSS standard classes
   *    provided by configurations NOT deemed applicable to this element.
   *
   * Each row is one CSS-Class (e.g. `CodBi_NoFutureDate`, shown without the leading `.`) that a
   * standard configuration defines via `loadConfig`/`loadConfigs`. The row carries a checkbox that
   * applies/removes the class on the selected element (see {@link toggleStandardConfigClass}); its
   * checked state reflects the element's current `cssclasses`. A configuration that provides no CSS
   * classes falls back to its config id as a single informational row (no checkbox — an id is not a
   * class and cannot be applied to the element).
   */
  private renderStandardConfigList(): void {
    const query = this.stdQuery.trim().toLowerCase();
    const allQuery = this.stdAllQuery.trim().toLowerCase();
    const target = this.applicabilityElement();
    const element = this.targetElement();
    // The classes already on the element decide every checkbox's initial state.
    const applied = new Set(element ? elementCssClasses(element as never) : []);
    // The standard configurations ACTIVE for the form decide whether a class row is dimmed and gets an
    // "activate" button: a class whose configuration is not active is only a marker.
    const activeIds = new Set(activeStandardConfigIds(this.locallyActiveIds()).map((id) => id.toLowerCase()));
    const mainFragment = document.createDocumentFragment();
    const otherFragment = document.createDocumentFragment();
    let mainShown = 0;

    for (const [id, classes, funcs, spec] of activeStandardConfigs()) {
      // The labels shown are the config's CSS classes (when it provides any), else its id. Only a
      // real CSS class is applicable per element, so an id-only row stays informational.
      const hasClasses = classes != null && Object.keys(classes).length > 0;
      const labels = hasClasses ? Object.keys(classes as Record<string, unknown>) : [id];
      // EVERY class of this configuration with its short description (prefixed with the configuration
      // path). Used by the activation question, which lists the classes that become available.
      const configClasses = Object.keys(classes ?? {}).map((cssClass) => ({
        cssClass,
        description: standardConfigTooltip(id, cssClass, classes?.[cssClass], funcs?.[cssClass], true),
      }));
      for (const label of labels) {
        // A class the element already carries is ALWAYS shown (and checked) in the main list, so an
        // applied class cannot silently disappear even when its declared applicability excludes this
        // element (it can then still be unchecked).
        const isSelected = hasClasses && applied.has(label);
        // Applicability is decided PER CSS-CLASS from that class's own widget list (its `classes`
        // entry) / the functionalities it actually applies (`funcs[class]`), so a config file may
        // legitimately split its classes across widget types.
        const applicable = isSelected || this.standardConfigClassApplies(funcs, classes, spec, label, target);
        const lower = label.toLowerCase();
        // Each listing has its OWN inline filter. Selected entries are never hidden by a filter
        // mismatch so a selection cannot silently disappear — UNLESS the "only checked" view is
        // active, which deliberately hides every class the element does not carry. The switch is per
        // LISTING: the applicable list uses `onlyCheckedStd`, the complement uses `onlyCheckedStdAll`.
        const filterMatches =
          (applicable
            ? query.length === 0 || lower.includes(query)
            : allQuery.length === 0 || lower.includes(allQuery)) || isSelected;
        const onlyChecked = applicable ? this.onlyCheckedStd : this.onlyCheckedStdAll;
        const matches = filterMatches && (!onlyChecked || isSelected);
        if (!matches) {
          continue;
        }
        // The class entry carries the short, human-readable description of the standard
        // configuration's CSS class (under the optimised `classes` shape). Fall back to the id so the
        // row always has a meaningful tooltip.
        const classSpec = hasClasses ? classes?.[label] : undefined;
        const configActive = activeIds.has(id.toLowerCase());
        const tooltip = standardConfigTooltip(id, label, classSpec, funcs?.[label], configActive);
        const row = this.buildStandardConfigRow({
          id,
          label,
          isSelected,
          hasCheckbox: hasClasses,
          tooltip,
          configActive,
          configClasses,
        });
        if (applicable) {
          mainShown += 1;
          mainFragment.appendChild(row);
        } else {
          otherFragment.appendChild(row);
        }
      }
    }
    if (mainShown === 0) {
      const empty = document.createElement("div");
      empty.style.cssText = "padding:4px;color:#6b7280;";
      empty.textContent = kI18n("designer.element.standardConfig.noResults");
      mainFragment.appendChild(empty);
    }
    if (otherFragment.childElementCount === 0) {
      const empty = document.createElement("div");
      empty.style.cssText = "padding:4px;color:#6b7280;";
      empty.textContent = kI18n("designer.element.standardConfig.noInapplicable");
      otherFragment.appendChild(empty);
    }
    this.stdOptions.replaceChildren(mainFragment);
    this.stdOptionsAll.replaceChildren(otherFragment);
    // Keep BOTH "only checked" toggles truthful even when a state changed programmatically.
    this.syncOnlyCheckedButton(this.stdOnlyCheckedButton, this.onlyCheckedStd);
    this.syncOnlyCheckedButton(this.stdAllOnlyCheckedButton, this.onlyCheckedStdAll);
  }

  /**
   * Whether a single standard-configuration CSS class applies to the given element.
   *
   * The preferred, self-contained path reads the class's OWN entry of the config's `classes` map
   * (`classes[cssClass].formelementtypes` — the widget types derived at build time from that class's
   * FUNC `@SupportedFormelementtype` metadata and persisted into the config `.json`). This needs no
   * `detFunctionalities`/functionality-registry resolution.
   *
   * When the class entry carries no widget types, applicability falls back to the OR across the
   * functionalities that class actually applies (`funcs[cssClass]`, a comma-separated FUNC list),
   * then to a legacy/synthetic file-level ARRAY/string `spec`, else fail-open (applies to any
   * element).
   */
  private standardConfigClassApplies(
    funcs: Record<string, string> | undefined,
    classes: Record<string, TStandardConfigClassSpec> | undefined,
    spec: TStandardConfigSupportedSpec | undefined,
    cssClass: string,
    element: IApplicabilityElement | undefined,
  ): boolean {
    // Preferred: the class's OWN widget-type list (held in its `classes` entry) — no registry lookup.
    const perClass = standardConfigClassTypes(classes, cssClass);
    if (perClass != null) {
      return standardConfigAppliesTo(perClass, element);
    }
    const csv = funcs?.[cssClass];
    if (csv == null || String(csv).trim() === "") {
      // No per-class FUNC mapping and no per-class widget list. Honor a legacy/synthetic
      // file-level ARRAY/string `spec` when present; otherwise fail-open — a config class with no
      // applicable functionality targets ANY element.
      if (Array.isArray(spec)) {
        return standardConfigAppliesTo(spec, element);
      }
      if (typeof spec === "string") {
        return standardConfigAppliesTo(spec, element);
      }
      return true;
    }
    const funcNames = String(csv)
      .split(",")
      .map((name) => name.trim())
      .filter(Boolean);
    return funcNames.some((name) => functionalityAppliesTo(name, element));
  }

  /**
   * Applies/removes a standard configuration's CSS class on the SELECTED element. The class is the
   * runtime hook of a standard configuration: each configuration's `loadConfig({ targets: ".<class>",
   * FUNC })` matches elements by that class, so adding/removing the class enables/disables the
   * configuration for THIS element — no `data-cb-func` needs to be written (the class carries it).
   *
   * The class alone is only a MARKER, though: the behaviour (e.g. `Date.Min`, max = today, for
   * `CodBi_NoFutureDate`) is applied by the owning configuration's script. Applying a class whose
   * configuration is NOT active for the form therefore ASKS whether to activate it (see
   * {@link confirmStandardConfigActivation}) and lists the classes that become available — instead of
   * silently activating it (the user never saw which configuration was switched on) and instead of
   * leaving a dead marker behind. A configuration is never DEACTIVATED here, because other elements of
   * the form may still use one of its classes.
   *
   * While the activation question is OPEN, the change is written WITHOUT the persist-differ nudge and
   * without the preview refresh: re-rendering the canvas under the modal clips the element preview and
   * brings FORMCYCLE's own preview menu back, and the user has not even decided yet. Both are flushed
   * once when the question is answered (see {@link confirmStandardConfigActivation}).
   *
   * The listing is re-rendered afterwards so the checkbox state and the list ordering stay in sync.
   */
  private toggleStandardConfigClass(label: string, on: boolean): void {
    const item = this.targetElement();
    if (!item) {
      return;
    }
    const owner = on ? standardConfigOwnerOfClass(label) : undefined;
    const askForActivation = owner !== undefined && !isStandardConfigActive(owner, this.locallyActiveIds());
    setElementCssClass(item as never, label, on, { deferNotify: askForActivation });
    // The class may contribute a standard-configuration functionality whose parameters are now offered
    // as overrides — re-render the parameter table so the group appears/disappears immediately.
    this.renderParams();
    if (askForActivation && owner !== undefined) {
      // The SHARED activation question (also opened by the on-canvas marker badges) freezes ALL element
      // previews while it is open — every draft sync / badge refresh / preview (re)fit makes FORMCYCLE
      // re-render the cell, and a preview rebuilt under the modal comes back clipped with the platform's
      // own preview chrome visible. The freeze is released when the question is answered.
      this.confirmStandardConfigActivation(owner, standardConfigClassEntries(owner));
    }
    this.renderStandardConfigList();
  }

  /**
   * The ids this panel additionally considers ACTIVE: the configurations activated through it
   * ({@link locallyActivatedStandards}), which cannot be read back from the form property yet (no
   * standards editor mounted, no draft sync, …).
   */
  private locallyActiveIds(): string[] {
    return [...this.locallyActivatedStandards];
  }

  /**
   * Makes the standard CONFIGURATION `configId` active for the edited form — the SHARED
   * `activateStandardConfig` the on-canvas marker badges use as well, so both surfaces activate a
   * configuration exactly the same way (three paths, most reliable first: the standards editor's
   * `setStandardsValue`, the designer's own `set-property` callback, the tree's checkbox).
   *
   * A configuration activated here is remembered locally ({@link locallyActivatedStandards}) so the
   * listing reflects the new state immediately, and the listing re-renders itself.
   *
   * @param configId The standard-configuration id to activate.
   * @returns **True** when the configuration was activated, **false** when it already was or could not
   *   be activated.
   */
  private activateStandardConfig(configId: string): boolean {
    return activateStandardConfigForForm(configId, {
      extraActiveIds: this.locallyActiveIds(),
      sender: this,
      onActivated: (id) => {
        this.locallyActivatedStandards.add(id);
        this.renderStandardConfigList();
      },
    });
  }

  /**
   * Asks the user whether the standard configuration `configId` — whose class was just applied to the
   * element, or whose activate button was clicked — shall be activated for the form.
   *
   * This delegates to the SHARED activation dialog, which the on-canvas marker badges open in exactly
   * the same way (when a DIMMED standard-configuration class sub-badge is clicked): the dialog names the
   * configuration and lists every class it provides — each entry with the class's short description as
   * its tooltip — so it is clear what becomes available. Confirming activates the configuration;
   * dismissing leaves everything as it is (the class stays applied and the row keeps its dimmed "not
   * activated" state plus the activate button).
   *
   * @param configId The standard-configuration id.
   * @param classes  The classes that configuration provides, with their short descriptions.
   */
  private confirmStandardConfigActivation(configId: string, classes: IStandardConfigClassEntry[]): void {
    confirmStandardConfigActivationDialog(configId, classes, {
      extraActiveIds: this.locallyActiveIds(),
      sender: this,
      onActivated: (id) => {
        this.locallyActivatedStandards.add(id);
        this.renderStandardConfigList();
      },
      // The class was written with `deferNotify` while the question was OPEN: the deferred draft sync
      // (and, when the user CONFIRMED, the canvas/preview refresh) belongs to the answer.
      onClose: (answered) => flushElementCssClassChange({ refreshPreview: answered }),
    });
  }

  /**
   * Builds one standard-configuration option row.
   *
   * When the row is a real CSS class it carries the SAME cheque-box as a functionality row (the same
   * `codbi-func-config__option` class + a plain `input[type="checkbox"]`, which `frame.css` paints
   * darkorange) and applies/removes the class on the element via {@link toggleStandardConfigClass}.
   * A configuration that provides no CSS class falls back to its id as a plain informational row (an
   * id is not a class — there is nothing to apply per element).
   *
   * Right-clicking ANY row opens the documentation of the owning standard CONFIGURATION (its
   * `detStandards[id].Description`) in the shared API-Doc viewer — independent of the CSS class shown,
   * since the doc lives with the configuration, not the class.
   *
   * A class whose owning configuration is NOT active for the form is dimmed (`.5` opacity, see
   * `frame.css`) and gets an ACTIVATE button on its right, so the missing activation can be fixed
   * right from the listing instead of having to find the configuration in the form's CodBi section.
   *
   * @param options Everything the row needs: the owning configuration id, the class label, whether the
   *   element carries it, whether a checkbox is shown, the tooltip and the configuration's ACTIVE state
   *   (plus the classes that configuration provides, shown in the activate button's tooltip).
   */
  private buildStandardConfigRow(options: {
    id: string;
    label: string;
    isSelected: boolean;
    hasCheckbox: boolean;
    tooltip: string;
    configActive: boolean;
    configClasses: IStandardConfigClassEntry[];
  }): HTMLElement {
    const { id, label, isSelected, hasCheckbox, tooltip, configActive, configClasses } = options;
    if (!hasCheckbox) {
      const readOnly = document.createElement("div");
      readOnly.className = "codbi-func-config__option codbi-func-config__option--readonly";
      readOnly.style.cssText = "display:flex;align-items:center;gap:6px;padding:2px 4px;";
      readOnly.title = tooltip;
      const readOnlyText = document.createElement("span");
      readOnlyText.textContent = label;
      readOnlyText.title = tooltip;
      readOnly.append(readOnlyText);
      if (!configActive) {
        readOnly.classList.add("codbi-func-config__option--inactive");
        readOnly.append(this.buildStandardConfigActivateButton(id, configClasses));
      }
      // Right-clicking the row opens its configuration's documentation in the shared API-Doc viewer;
      // leaving the row without reaching the viewer closes it again.
      readOnly.addEventListener("contextmenu", (event) => this.openDocsOnRightClick(event, "standard", id, readOnly));
      readOnly.addEventListener("mouseleave", () => this.onRowPointerLeave(readOnly));
      return readOnly;
    }
    const row = document.createElement("label");
    row.className = "codbi-func-config__option";
    row.style.cssText = "display:flex;align-items:center;gap:6px;padding:2px 4px;cursor:pointer;";
    row.title = tooltip;
    const checkbox = document.createElement("input");
    checkbox.type = "checkbox";
    checkbox.value = label;
    checkbox.checked = isSelected;
    checkbox.title = tooltip;
    checkbox.addEventListener("change", () => this.toggleStandardConfigClass(label, checkbox.checked));
    const text = document.createElement("span");
    text.textContent = label;
    text.title = tooltip;
    row.append(checkbox, text);
    if (!configActive) {
      // Dimmed marker: the owning configuration is not activated for this form yet.
      row.classList.add("codbi-func-config__option--inactive");
      row.append(this.buildStandardConfigActivateButton(id, configClasses));
    }
    // Right-clicking the row opens its configuration's documentation in the shared API-Doc viewer;
    // leaving the row without reaching the viewer closes it again.
    row.addEventListener("contextmenu", (event) => this.openDocsOnRightClick(event, "standard", id, row));
    row.addEventListener("mouseleave", () => this.onRowPointerLeave(row));
    return row;
  }

  /**
   * Builds the compact "activate this standard configuration" button that sits on the right of every
   * class row whose configuration is not active for the form.
   *
   * The row is a `<label>` (clicking it toggles the class checkbox), so the button must swallow the
   * click — otherwise activating the configuration would also apply the class to the element.
   *
   * @param configId      The standard-configuration id to activate.
   * @param configClasses The classes that configuration provides (named in the button's tooltip).
   */
  private buildStandardConfigActivateButton(
    configId: string,
    configClasses: IStandardConfigClassEntry[],
  ): HTMLButtonElement {
    const activate = document.createElement("button");
    activate.type = "button";
    activate.className = "codbi-func-config__std-activate";
    activate.textContent = "+";
    const hint = formatMessage(kI18n("designer.element.standardConfig.activate"), configId);
    activate.title =
      configClasses.length > 0
        ? `${hint}\n${kI18n("designer.element.standardConfig.dialog.classes")}\n${configClasses
            .map((entry) => entry.cssClass)
            .join("\n")}`
        : hint;
    activate.setAttribute("aria-label", hint);
    activate.addEventListener("click", (event) => {
      // Never toggle the class of the surrounding `<label>` when activating the configuration.
      event.preventDefault();
      event.stopPropagation();
      this.activateStandardConfig(configId);
      this.renderStandardConfigList();
    });
    return activate;
  }

  /**
   * Opens the documentation of one functionality / standard configuration in the shared API-Doc
   * viewer — the same viewer the attribute-config `ALT+F` and CSS-config `.` flows use — when the user
   * right-clicks a listing row. The viewer is anchored to the row and stays open while the pointer
   * reaches it in time; leaving the row without doing so closes it again (see
   * {@link onRowPointerLeave}). A no-op when the local API-doc interface has not published its hook.
   *
   * @param event The originating `contextmenu` event (its default browser menu is suppressed).
   * @param kind  The registry to read the documentation from.
   * @param id    The functionality id (case-insensitive) or the standard-configuration id.
   * @param row   The listing row the viewer is anchored to.
   */
  private openDocsOnRightClick(
    event: MouseEvent,
    kind: "functionality" | "standard",
    id: string,
    row: HTMLElement,
  ): void {
    event.preventDefault();
    event.stopPropagation();
    this.docAnchorRow = row;
    try {
      window.CodbiPluginData?.showCodbiDoc?.(kind, id, row);
    } catch (x) {
      console.error("[CodBi] Element: could not open the documentation", x);
    }
  }

  /**
   * Notifies the shared API-Doc viewer that the pointer left the listing row whose documentation it
   * currently shows, so it can dismiss unless the pointer reaches the viewer in time. Restricted to
   * the row the doc was actually opened from, so leaving an unrelated row does not close it.
   *
   * @param row The listing row the pointer left.
   */
  private onRowPointerLeave(row: HTMLElement): void {
    if (this.docAnchorRow !== row) {
      return;
    }
    try {
      window.CodbiPluginData?.codbiDocAnchorLeft?.();
    } catch {
      /* ignore */
    }
  }

  /** Shows/hides the APPLICABLE standard-configuration list (and syncs its toggle button). */
  private toggleStdApplicableList(): void {
    this.showStdApplicable = !this.showStdApplicable;
    this.syncStdApplicableVisibility();
    // Focus the listing's filter right after expanding it, so the user can type immediately.
    if (this.showStdApplicable) {
      // The rows are built LAZILY (see shouldBuildStandardConfigRows) — materialize them on first expand.
      this.renderStandardConfigList();
      this.stdFilter.focus();
    }
  }

  /** Applies {@link showStdApplicable} to the APPLICABLE standard-configuration list and its button. */
  private syncStdApplicableVisibility(): void {
    this.stdList.style.display = this.showStdApplicable ? "block" : "none";
    // The button doubles as the section heading: "Standard-Konfigurationen".
    this.syncToggleButton(this.stdMainToggleButton, this.showStdApplicable, "designer.element.standardConfig.label");
  }

  /** Shows/hides the second (non-applicable) standard-configuration list. */
  private toggleStdInapplicableList(): void {
    this.showStdInapplicable = !this.showStdInapplicable;
    this.syncStdInapplicableVisibility();
    // Focus the listing's filter right after expanding it, so the user can type immediately.
    if (this.showStdInapplicable) {
      // The rows are built LAZILY (see shouldBuildStandardConfigRows) — materialize them on first expand.
      this.renderStandardConfigList();
      this.stdAllFilter.focus();
    }
  }

  /** Applies {@link showStdInapplicable} to the second list and its toggle button. */
  private syncStdInapplicableVisibility(): void {
    this.stdAllList.style.display = this.showStdInapplicable ? "block" : "none";
    // "Weitere Standard-Konfigurationen".
    this.syncToggleButton(this.stdToggleButton, this.showStdInapplicable, "designer.element.standardConfig.more");
  }

  /** Renders the parameter table (and the TRUE/FALSE branch editors) of every selected functionality. */
  private renderParams(): void {
    const fragment = document.createDocumentFragment();
    const element = this.targetElement();
    let any = false;
    for (const id of this.selected) {
      const params = functionalityParameters(id);
      const types = functionalityParameterTypes(id);
      const branches = functionalityBranches(id);
      const names = Object.keys(params);
      // A functionality may declare NO own parameters but BRANCHES (a conditional keeps its whole
      // configuration in its `_T_`/`_F_` branches), so it must still render a group.
      if (names.length === 0 && branches.length === 0) {
        continue;
      }
      any = true;
      const header = document.createElement("div");
      header.className = "codbi-func-config__param-group";
      header.textContent = originalCaseKey(id) !== "" ? originalCaseKey(id) : id;
      // Hovering the group header shows the functionality's short description (localized), analogous to
      // the per-parameter rows' description tooltips. The `cursor:default` on
      // `.codbi-func-config__param-group` (see frame.css) suppresses the text-selection caret.
      const summary = functionalitySummary(id);
      if (summary) {
        header.title = summary;
      }
      fragment.appendChild(header);
      for (const name of names) {
        try {
          fragment.appendChild(
            this.buildParamRow(
              element,
              name,
              params[name],
              findParameterSpec(types, name),
              "",
              true,
              undefined,
              // The dialog header shows the same (original-cased) functionality name as the group header.
              originalCaseKey(id) || id,
            ),
          );
        } catch (x) {
          console.error("[CodBi] Element: could not render parameter", id, name, x);
        }
      }
      // The conditional TRUE/FALSE branches of the functionality (e.g. OnLoad.Conditional /
      // OnChange.Conditional): each one is an ordinary functionality picker plus the parameter rows of
      // the picked functionality, stored as `data-cb-_T_*` / `data-cb-_F_*` attributes of THIS element.
      for (const branch of branches) {
        try {
          fragment.appendChild(this.buildBranchSection(element, id, branch));
        } catch (x) {
          console.error("[CodBi] Element: could not render branch", id, branch.key, x);
        }
      }
    }
    // Parameters of the functionalities contributed by APPLIED standard configurations. They are listed
    // exactly like the parameters of a selected functionality (grouped under the functionality's name),
    // but their rows read the values the configuration applied and persist ONLY a changed value (see
    // `writeOverrideAttribute`) — `data-cb-func` is never written for them.
    for (const group of this.standardConfigParameterGroups(element)) {
      const params = functionalityParameters(group.functionalityId);
      const types = functionalityParameterTypes(group.functionalityId);
      const names = Object.keys(params);
      if (names.length === 0) {
        continue;
      }
      any = true;
      const header = document.createElement("div");
      header.className = "codbi-func-config__param-group";
      header.title = `${group.configId} · ${group.cssClass}`;
      // A slider/tune icon (SVG) marking "these values come from a standard configuration". It is sized
      // in `em`, so it always matches the caption's font size (same as the badge text).
      const mark = document.createElement("span");
      mark.className = "codbi-func-config__param-source";
      mark.title = header.title;
      mark.setAttribute("aria-hidden", "true");
      mark.style.cssText =
        "display:inline-flex;align-items:center;justify-content:center;margin-right:4px;color:#925400;" +
        "font-size:1em;line-height:1;vertical-align:-0.1em;";
      const svgNs = "http://www.w3.org/2000/svg";
      const icon = document.createElementNS(svgNs, "svg");
      icon.setAttribute("viewBox", "0 0 24 24");
      icon.setAttribute("width", "1em");
      icon.setAttribute("height", "1em");
      icon.setAttribute("fill", "none");
      icon.setAttribute("stroke", "currentColor");
      icon.setAttribute("stroke-width", "2.2");
      icon.setAttribute("stroke-linecap", "round");
      for (const d of ["M4 7h16", "M4 12h16", "M4 17h16"]) {
        const track = document.createElementNS(svgNs, "path");
        track.setAttribute("d", d);
        icon.appendChild(track);
      }
      for (const [cx, cy] of [
        [9, 7],
        [15, 12],
        [7, 17],
      ] as const) {
        const knob = document.createElementNS(svgNs, "circle");
        knob.setAttribute("cx", String(cx));
        knob.setAttribute("cy", String(cy));
        knob.setAttribute("r", "2.4");
        knob.setAttribute("fill", "#fff");
        icon.appendChild(knob);
      }
      mark.appendChild(icon);
      header.append(mark, document.createTextNode(originalCaseKey(group.functionalityId) || group.functionalityId));
      fragment.appendChild(header);
      for (const name of names) {
        try {
          fragment.appendChild(
            this.buildParamRow(
              element,
              name,
              params[name],
              findParameterSpec(types, name),
              "",
              false,
              group.defaults,
              group.functionalityId,
            ),
          );
        } catch (x) {
          console.error("[CodBi] Element: could not render standard-config parameter", group.functionalityId, name, x);
        }
      }
    }
    // The "Parameter" title is shown only when there is at least one parameter to display. When the
    // selection has no parameters, both the heading and the (former) "Keine Parameter" hint are
    // hidden entirely — nothing is rendered below the highlighted double button in that case.
    this.paramTitle.style.display = any ? "" : "none";
    this.paramsHost.replaceChildren(fragment);
  }

  /**
   * Builds the editor of ONE conditional branch (`_T_` / `_F_`) of a functionality: a selector naming
   * the functionality that runs in that branch plus the value rows of ITS parameters. The values are
   * written as prefixed attributes (`data-cb-_T_<param>`), exactly what the conditional reads at
   * runtime; `data-cb-_T_func` names the branch functionality itself.
   *
   * @param element The element being configured (the attributes land on it).
   * @param ownerId The functionality declaring the branch (never offered as a branch functionality,
   *                which would make it run itself).
   * @param branch  The resolved branch (prefix + localized label/description). */
  private buildBranchSection(
    element: IItemLike | undefined,
    ownerId: string,
    branch: IFunctionalityBranch,
  ): HTMLElement {
    const section = document.createElement("div");
    section.className = "codbi-func-config__branch";
    const header = document.createElement("div");
    header.className = "codbi-func-config__branch-header";
    header.textContent = branch.label;
    if (branch.description) {
      header.title = branch.description;
    }
    // The branch functionality picker LOOKS AND BEHAVES like the regular functionality listing: the same
    // darkorange-bordered translucent box, the same inline filter box and the same styled rows (radios
    // instead of checkboxes — a branch holds exactly one functionality).
    const selectedId = currentAttributeValueForItem(element, branchFuncAttribute(branch.prefix));
    const queryKey = branchQueryKey(ownerId, branch.prefix);
    section.append(
      header,
      buildBranchFunctionalityPicker({
        document: window.document,
        ownerId,
        branch,
        selectedId,
        query: this.branchQueries.get(queryKey) ?? "",
        noneLabel: kI18n("designer.widget.functionality.branchNone"),
        filterPlaceholder: kI18n("designer.widget.functionality.filterFuncs"),
        summaryOf: (id) => functionalitySummary(id),
        onQueryChange: (query) => {
          this.branchQueries.set(queryKey, query);
        },
        onSelect: (id) => this.changeBranchFunctionality(branch.prefix, id),
      }),
    );
    if (selectedId === "") {
      const hint = document.createElement("div");
      hint.className = "codbi-func-config__branch-hint";
      hint.textContent = kI18n("designer.widget.functionality.branchHint");
      section.appendChild(hint);
      return section;
    }
    const params = functionalityParameters(selectedId);
    const types = functionalityParameterTypes(selectedId);
    for (const name of Object.keys(params)) {
      try {
        section.appendChild(
          this.buildParamRow(
            element,
            name,
            params[name],
            findParameterSpec(types, name),
            branch.prefix,
            true,
            undefined,
            selectedId,
          ),
        );
      } catch (x) {
        console.error("[CodBi] Element: could not render branch parameter", ownerId, branch.key, name, x);
      }
    }
    return section;
  }

  /**
   * Persists the functionality chosen for one branch: writes `data-cb-<prefix>func` onto the element,
   * drops the attributes of the FORMER branch functionality (unless the new one declares the same
   * parameter) and re-renders the parameter table so the new branch's rows appear immediately.
   */
  private changeBranchFunctionality(prefix: string, nextId: string): void {
    const item = this.targetElement();
    if (!item) {
      return;
    }
    const attrName = branchFuncAttribute(prefix);
    const previousId = currentAttributeValueForItem(item, attrName);
    for (const stale of branchParamsToRemove(prefix, previousId, nextId)) {
      // Quiet removal: the selection itself is unchanged, so no property-panel re-valuation is needed.
      removeFuncAttributeQuiet(item as never, stale);
    }
    if (nextId === "") {
      removeFuncAttributeQuiet(item as never, attrName);
    } else {
      setItemAttributeValueQuiet(item as never, attrName, nextId);
    }
    this.renderParams();
  }

  /**
   * Builds one parameter row: name + (checkbox | text input) + EP button.
   *
   * @param attributePrefix The branch marker stored in front of the parameter name (`_T_` / `_F_` for a
   *                        conditional branch, `""` for the regular parameters of the functionality).
   * @param assertFunc      `false` for a STANDARD-CONFIGURATION parameter: only the changed value is
   *                        written (no `data-cb-func`).
   * @param configDefaults  The literal values a standard configuration applies — pre-fills the row and
   *                        defines "unchanged".
   * @param funcLabel       The functionality the parameter belongs to — shown in the ALT+X dialog header. */
  private buildParamRow(
    element: IItemLike | undefined,
    name: string,
    description: string,
    spec?: IFunctionalityParameterSpec,
    attributePrefix = "",
    assertFunc = true,
    configDefaults?: Readonly<Record<string, string>>,
    funcLabel = "",
  ): HTMLElement {
    const row = document.createElement("div");
    row.className = "codbi-func-config__param-row";
    // Layout is delegated to the `.codbi-func-config__param-row` CSS (an aligned grid with a fixed
    // label column) so every value field of every parameter group lines up on the same column.
    /**
     * Paints the row's label while its value control is hovered/active/focused.
     *
     * This used to be a `:has()` rule on the row. A `:has()` selector invalidates the ANCESTORS of every
     * changed node, so it re-evaluated on every property-panel mutation (i.e. on every element
     * selection). The row tracks the state itself instead — exact, and only while the table is shown.
     */
    const setActive = (active: boolean): void => {
      row.classList.toggle("codbi-func-config__param-row--active", active);
    };

    const label = document.createElement("label");
    label.className = "codbi-func-config__param-label";
    // `display: block` + `min-width: 0` + wrapping lets long labels break inside the fixed label
    // column instead of pushing the value controls out of the panel's visible area.
    label.style.cssText = "display:block;min-width:0;overflow-wrap:anywhere;word-break:break-word;";
    // Hovering the parameter name shows a short description. The structured `parameters[*].description`
    // wins; the legacy `Parameter`-map description (after stripping any {Type} hint) is the fallback.
    label.title = localizedParameterDescription(spec) || parameterLabel(description) || name;
    label.textContent = name;

    // The parameter key is stored BARE (e.g. `Unit`), but it lives in the element config's attribute
    // table as `data-cb-<key>` (e.g. `data-cb-Unit`) — or, for a conditional branch, as
    // `data-cb-<branch-prefix><key>` (e.g. `data-cb-_T_Name`). Both the read and the write below must
    // use the FULL prefixed attribute name so the value lands in (and is read from) the persisted
    // attribute, otherwise the config panel and the badge/runtime would target different attributes.
    const attrName = `data-cb-${attributePrefix}${name}`;
    let currentValue = currentAttributeValueForItem(element, attrName);
    if (currentValue === "" && !assertFunc) {
      // A standard configuration's runtime wrote the attribute lowercased — read it case-insensitively.
      currentValue = this.resolveAttributeCaseValue(element, attrName);
    }
    if (currentValue === "" && !assertFunc && configDefaults != null) {
      // Nothing on the element yet → show the value the configuration itself applies.
      const defaultKey = Object.keys(configDefaults).find((key) => key.toLowerCase() === name.toLowerCase());
      currentValue = defaultKey === undefined ? "" : String(configDefaults[defaultKey] ?? "");
    }
    // The structured type wins; the legacy `{Type}`-in-description hint stays as a fallback.
    const type = spec?.type ?? parameterType(description);

    const cell = document.createElement("span");
    cell.style.cssText = "display:flex;align-items:center;gap:4px;flex:1 1 auto;min-width:0;";
    // The label highlight follows the VALUE CONTROL (hover/active/focus), exactly like the former
    // `.codbi-func-config__param-row:has(.codbi-func-config__value:hover …)` rules did. The pointer
    // state is remembered in a flag instead of re-querying `:hover`, so leaving the control with focus
    // still inside the row keeps the highlight (the former `:focus` half of the rule).
    let hovering = false;
    cell.addEventListener("pointerenter", () => {
      hovering = true;
      setActive(true);
    });
    cell.addEventListener("pointerleave", () => {
      hovering = false;
      setActive(row.contains(row.ownerDocument?.activeElement ?? null));
    });
    row.addEventListener("focusin", () => setActive(true));
    row.addEventListener("focusout", (event) => {
      // Moving focus BETWEEN the row's own controls must not blink the highlight off.
      const next = (event as FocusEvent).relatedTarget;
      if (!(next instanceof Node) || !row.contains(next)) {
        setActive(hovering);
      }
    });

    let textInput: HTMLInputElement | undefined;
    let checkbox: HTMLInputElement | undefined;
    let select: HTMLSelectElement | undefined;
    let csvStack: HTMLSpanElement | undefined;
    let csvButton: HTMLButtonElement | undefined;
    let csvSummary: HTMLSpanElement | undefined;
    // Mutable holder so the launcher's summary and the re-opened grid always see the latest value.
    const csvState = { value: currentValue };

    // Writes a parameter (and re-asserts `data-cb-func`) directly onto the selected element. Uses the
    // FULL `data-cb-<key>` attribute name (see `attrName` above) so it matches the persisted attribute.
    const write = (value: string): void => {
      if (!assertFunc) {
        // A standard-configuration parameter: persist ONLY a CHANGED value. `data-cb-func` stays
        // untouched — the configuration's CSS class carries the functionality. Writing the
        // configuration's own value back REMOVES the attribute again (no redundant override).
        const defaults = configDefaults ?? {};
        const defaultKey = Object.keys(defaults).find((key) => key.toLowerCase() === name.toLowerCase());
        const defaultValue = defaultKey === undefined ? "" : String(defaults[defaultKey] ?? "");
        this.writeOverrideAttribute(attrName, value === defaultValue ? "" : value);
        return;
      }
      this.writeAttribute(attrName, value);
      // Only a REGULAR parameter re-asserts the functionality tag. A branch parameter must not touch
      // `data-cb-func` — the branch functionality is named by its own `data-cb-<prefix>func`.
      if (attributePrefix === "") {
        this.writeAttribute(CB_FUNC_ATTRIBUTE, this.selected.join(","));
      }
    };

    const showText = (value: string): void => {
      if (checkbox) {
        checkbox.remove();
        checkbox = undefined;
      }
      if (select) {
        select.remove();
        select = undefined;
      }
      // A CSV parameter temporarily switches to a plain text input (e.g. an EP placeholder was
      // composed). Hide the grid-editor launcher so only the text field remains visible; it returns
      // once the field holds a real grid-editable value again (see revertToOriginal/revertIfEmpty).
      if (csvStack) {
        csvStack.remove();
        csvStack = undefined;
        csvButton = undefined;
        csvSummary = undefined;
      }
      if (!textInput) {
        textInput = document.createElement("input");
        // A DATE parameter gets a real date picker instead of a plain string field (requested): the
        // stored value is the browser's own `yyyy-mm-dd` (or `yyyy-mm-ddThh:mm`) string, which is
        // exactly what Formcycle/CodBi pass on. An EP expression (`{ Mein.Wetter > … }`) never matches
        // that shape and therefore stays editable in a plain text field.
        const dateType = dateInputType(type, value);
        textInput.type = dateType ?? (type === "integer" || type === "number" ? "number" : "text");
        if (type === "integer") {
          textInput.step = "1";
        } else if (type === "number") {
          textInput.step = "any";
        }
        textInput.className =
          dateType === null ? "codbi-func-config__value" : "codbi-func-config__value codbi-func-config__date";
        textInput.style.flex = "1";
        // The ALT+X large value editor navigates the parameter fields in their VISUAL order, so every
        // text input remembers the functionality and the parameter it edits (see ParameterValueEditor).
        textInput.setAttribute(VALUE_EDITOR_PARAM_ATTRIBUTE, name);
        textInput.setAttribute(VALUE_EDITOR_FUNC_ATTRIBUTE, funcLabel);
        // Hovering the value field shows its WHOLE content (a narrow input only shows a fraction of a
        // long value) plus the two shortcuts it supports (ALT+X / ALT+E).
        textInput.title = valueFieldTitle(name, value);
        textInput.addEventListener("change", () => {
          const next = textInput?.value ?? "";
          write(next);
          // The tooltip always carries the WHOLE (current) value, not the one from the last render.
          if (textInput) {
            textInput.title = valueFieldTitle(name, next);
          }
          // If the text is emptied (e.g. all characters removed), revert to the ORIGINAL control.
          revertIfEmpty();
        });
        textInput.addEventListener("keydown", (event) => {
          if (event.altKey && event.key.toLowerCase() === "e") {
            event.preventDefault();
            event.stopPropagation();
            this.openBuilder(textInput as HTMLInputElement, write, revertIfEmpty, revertToOriginal);
          }
          // ALT+X opens the large, wrapping value dialog for this parameter (and lets Tab jump to the
          // next parameter field inside that dialog).
          if (event.altKey && event.key.toLowerCase() === "x") {
            event.preventDefault();
            event.stopPropagation();
            this.openValueEditor(textInput as HTMLInputElement);
          }
          if (event.key === "Enter") {
            event.preventDefault();
            textInput?.blur();
          }
        });
        cell.insertBefore(textInput, epButton);
      }
      textInput.value = value;
      // Keep the tooltip in sync with the value the row currently shows (it carries the WHOLE value).
      textInput.title = valueFieldTitle(name, value);
    };

    const showCheckbox = (): void => {
      if (textInput) {
        textInput.remove();
        textInput = undefined;
      }
      if (!checkbox) {
        checkbox = document.createElement("input");
        checkbox.type = "checkbox";
        checkbox.className = "codbi-func-config__bool";
        checkbox.addEventListener("change", () => write(checkbox?.checked ? "true" : "false"));
        cell.insertBefore(checkbox, epButton);
      }
      checkbox.checked = TRUTHY_FLAG_VALUES.has(currentValue.trim().toLowerCase());
    };

    const showSelect = (options: string[]): void => {
      if (textInput) {
        textInput.remove();
        textInput = undefined;
      }
      if (checkbox) {
        checkbox.remove();
        checkbox = undefined;
      }
      if (!select) {
        select = document.createElement("select");
        // `__select` carries the CodBi dropdown look (white surface, darkorange border + chevron);
        // `__value` keeps the shared border/focus transitions of every parameter editor.
        select.className = "codbi-func-config__value codbi-func-config__select";
        select.style.flex = "1";
        const blank = document.createElement("option");
        blank.value = "";
        select.appendChild(blank);
        for (const option of options) {
          const opt = document.createElement("option");
          opt.value = option;
          opt.textContent = option;
          select.appendChild(opt);
        }
        select.addEventListener("change", () => write(select?.value ?? ""));
        cell.insertBefore(select, epButton);
      }
      select.value = currentValue;
    };

    const isBooleanParam = (): boolean => type === "boolean";

    /** Whether this parameter is a `csv` (grid-edited) parameter. */
    const isCsvParam = (): boolean => type === "csv";

    /** Whether this parameter is a CSS parameter (edited in the CSS editor popup). */
    const isCssParam = (): boolean => type === "css" || type === "selector";

    /** Computes the short human-readable summary of a CSV value (element count). */
    const csvSummaryLabel = (value: string): string => {
      if (isCssParam()) {
        return cssValueSummary(value, spec);
      }
      let itemSep = ",";
      let fieldSep = ";";
      if (spec?.itemSeparator) {
        itemSep = spec.itemSeparator;
      }
      if (spec?.fieldSeparator) {
        fieldSep = spec.fieldSeparator;
      }
      const itemCount = String(value ?? "")
        .split(itemSep)
        .filter((item) => item.trim().length > 0).length;
      const subCount = spec?.columns?.length ?? 0;
      const itemName = spec?.itemName ?? "element";
      if (itemCount === 0) {
        return `0 ${itemName}s`;
      }
      return subCount > 0 ? `${itemCount} ${itemName}s · ${subCount} fields` : `${itemCount} ${itemName}s`;
    };

    // The CSV launcher: a compact "⧉ Edit" button plus a summary line of the current element count.
    // Clicking it opens the grid editor popup (see {@link openCsvGridEditor}). The EP button on the
    // right keeps working so the value can also be hand-typed.
    const showCsv = (value: string): void => {
      if (textInput) {
        textInput.remove();
        textInput = undefined;
      }
      if (checkbox) {
        checkbox.remove();
        checkbox = undefined;
      }
      if (select) {
        select.remove();
        select = undefined;
      }
      // A single column-flex wrapper stacks the "⧉ Edit" button and its summary line BELOW the button
      // (instead of side by side), so the button keeps a natural width and the text no longer forces
      // the row to shrink it.
      if (!csvStack) {
        csvStack = document.createElement("span");
        csvStack.style.cssText =
          "flex:1 1 auto;min-width:0;display:flex;flex-direction:column;align-items:stretch;gap:2px;";
        cell.insertBefore(csvStack, epButton);
      }
      if (!csvButton) {
        csvButton = document.createElement("button");
        csvButton.type = "button";
        csvButton.className = "codbi-func-config__value";
        csvButton.textContent = "⧉ Edit";
        csvButton.style.cssText =
          "width:100%;box-sizing:border-box;background:transparent;color:#925400;" +
          "border:1px solid darkorange;border-radius:999px;box-shadow:0 0 .25em #000;" +
          "padding:4px 14px;font:inherit;font-weight:600;cursor:pointer;" +
          "transition:background-color .15s ease,color .15s ease;";
        // A soft fill on hover (inline handlers, so the host designer's button CSS cannot overrule it).
        csvButton.addEventListener("mouseenter", () => {
          csvButton.style.background = "rgba(255,140,0,.18)";
          csvButton.style.color = "#7a4600";
        });
        csvButton.addEventListener("mouseleave", () => {
          csvButton.style.background = "transparent";
          csvButton.style.color = "#925400";
        });
        csvButton.addEventListener("click", () => {
          const onApply = (next: string): void => {
            csvState.value = next;
            write(next);
            if (csvSummary) {
              csvSummary.textContent = csvSummaryLabel(next);
            }
          };
          try {
            if (isCssParam()) {
              openCssEditor({
                document: window.document,
                anchor: row,
                parameterName: name,
                value: csvState.value,
                spec,
                // Use the platform's OWN preview page (the one the element preview switch loads) so the
                // author sees the fully rendered form with the CSS applied live.
                previewSrc: designerPreviewUrl(),
                previewElementId: String((element as unknown as { getId?: () => string } | undefined)?.getId?.() ?? ""),
                // Isolate the element and drop the platform preview menu — exactly like the element
                // preview switch does.
                previewClip: clipPreviewToElement,
                previewRoot: this.previewRootFor(element),
                onApply,
              });
            } else {
              openCsvGridEditor({
                document: window.document,
                anchor: row,
                value: csvState.value,
                spec,
                onApply,
              });
            }
          } catch (err) {
            // The popup could not open — fall back to plain text editing.
            console.error("[CodBi] Formelement: could not open the parameter editor", err);
            showText(csvState.value);
          }
        });
        csvStack.appendChild(csvButton);
        // Hover shows a tooltip of the current parameter value (re-rendered on every mouseenter from
        // the live csvState). A simple static title stays as a native fallback.
        csvButton.title = isCssParam() ? `Edit ${name} (CSS editor)` : `Edit ${name}`;
        if (isCssParam()) {
          attachCssValueTooltip(csvButton, () => csvState.value, csvSummaryLabel(csvState.value));
        } else {
          attachCsvValueTooltip(csvButton, () => csvState.value, spec, csvSummaryLabel(csvState.value));
        }
      }
      csvState.value = value;
      if (!csvSummary) {
        csvSummary = document.createElement("span");
        csvSummary.className = "codbi-func-config__csv-summary";
        csvSummary.style.cssText = "text-align:center;color:#6b7280;font-size:11px;line-height:1.2;";
        csvStack.appendChild(csvSummary);
      }
      csvSummary.textContent = csvSummaryLabel(value);
    };

    // Restores the ORIGINAL control for a parameter type that was temporarily switched to a text
    // input: a boolean back to its checkbox, an enum back to its select. Pure string parameters have
    // no other control to go back to and simply stay a text input.
    const revertToOriginal = (): void => {
      if (isBooleanParam()) {
        showCheckbox();
      } else if (type === "enum" && spec?.options && spec.options.length > 0) {
        showSelect(spec.options);
      } else if (isCsvParam() || isCssParam()) {
        showCsv(currentValue);
      }
    };

    // When the (temporary) text input holds no value — the EP builder was applied without a result,
    // or the user removed all characters — restore the ORIGINAL control for the parameter type.
    const revertIfEmpty = (): void => {
      if ((textInput?.value ?? "").trim() !== "") {
        return;
      }
      revertToOriginal();
    };

    // The EP button opens the flat EP listing + the EP builder; on a boolean it first flips to text.
    const epButton = document.createElement("button");
    epButton.type = "button";
    epButton.className = "codbi-func-config__ep";
    epButton.title = "EP";
    epButton.textContent = "ƒ";
    epButton.style.cssText = "min-width:24px;";
    // Tab should flow from one parameter value field to the NEXT parameter value field, not jump onto
    // the EP launcher between them. Removing the button from the tab order (it stays clickable, and
    // the inline ALT+E shortcut still opens the builder from the focused field) keeps the sequence of
    // value inputs contiguous when tabbing through the panel.
    epButton.tabIndex = -1;
    epButton.addEventListener("click", () => {
      // Triggering the builder on a checkbox converts it into a text input (per spec).
      showText(currentValue);
      if (textInput) {
        // on applied: revert if nothing was generated; on cancel (no EP picked): always restore the
        // original boolean/enum control instead of leaving a dead text input behind.
        this.openBuilder(textInput, write, revertIfEmpty, revertToOriginal);
      }
    });
    // The EP button must already be a child of the cell before showText/showCheckbox insert the
    // value control BEFORE it (otherwise insertBefore throws).
    cell.appendChild(epButton);

    if (isBooleanParam() && isBooleanFlagValue(currentValue)) {
      showCheckbox();
    } else if (type === "enum" && spec?.options && spec.options.length > 0) {
      showSelect(spec.options);
    } else if (isCsvParam() || isCssParam()) {
      showCsv(currentValue);
    } else {
      showText(currentValue);
    }

    row.append(label, cell);
    return row;
  }

  /**
   * Opens the ALT+X large value editor for one parameter text input of this panel.
   *
   * The dialog starts at `input` and can Tab through the OTHER parameter inputs of the panel (see
   * {@link openParameterValueEditorFor }).
   *
   * @param input The parameter input the dialog shall show first. */
  private openValueEditor(input: HTMLInputElement): void {
    openParameterValueEditorFor(input, this.paramsHost);
  }

  /** Opens the EP builder / flat listing for one parameter value input and applies the result. */
  private openBuilder(
    input: HTMLInputElement,
    write: (value: string) => void,
    onApplied?: () => void,
    onCancel?: () => void,
  ): void {
    try {
      openEPBuilder({
        document: window.document,
        anchor: this.root,
        value: input.value,
        listEPs: () => {
          try {
            const raw = window.CodbiPluginData?.fslElementplaceholder ?? "[]";
            const parsed = JSON.parse(raw) as string[];
            return Array.isArray(parsed) ? parsed.map((entry) => entry.replace(/\.(js|ts)$/i, "")) : [];
          } catch {
            return [];
          }
        },
        onApply: (value: string) => {
          input.value = value;
          write(value);
          // Let the row restore its original input type when the builder applied nothing.
          onApplied?.();
        },
        // Closing the builder WITHOUT applying (Cancel / Escape) means no EP was generated — restore
        // the original control (a boolean back to its checkbox, an enum back to its select).
        onCancel: onCancel,
      });
    } catch (x) {
      console.error("[CodBi] Element: could not open the EP builder", x);
    }
  }
}

/** The values that mean "checked" for a boolean parameter, compared case-insensitively. */
const TRUTHY_FLAG_VALUES: ReadonlySet<string> = new Set(["true", "1", "yes", "on"]);

/** The parameter datatypes rendered as a DATE PICKER (all spellings the API-doc uses). */
const DATE_PARAM_TYPES: ReadonlySet<string> = new Set(["date", "datum", "iso-date", "isodate"]);
/** The parameter datatypes rendered as a DATE+TIME picker. */
const DATETIME_PARAM_TYPES: ReadonlySet<string> = new Set([
  "datetime",
  "datetime-local",
  "date-time",
  "timestamp",
  "zeitpunkt",
]);

/**
 * The `<input type>` to use for a date/datetime parameter.
 *
 * @param type  The parameter's declared datatype (may be `undefined`).
 * @param value The current value.
 * @returns `"date"` / `"datetime-local"`, or **`null`** when the parameter is no date type — or when
 *   its value is not a plain (date)time string. The latter keeps an EP expression editable: a date
 *   input would silently EMPTY such a value, which would destroy a composed placeholder.
 */
function dateInputType(type: string | undefined, value: string): "date" | "datetime-local" | null {
  const kind = String(type ?? "")
    .trim()
    .toLowerCase();
  const isDateTime = DATETIME_PARAM_TYPES.has(kind);
  if (!isDateTime && !DATE_PARAM_TYPES.has(kind)) {
    return null;
  }
  const raw = String(value ?? "").trim();
  if (raw === "") {
    return isDateTime ? "datetime-local" : "date";
  }
  const dateTimePattern = /^\d{4}-\d{2}-\d{2}([T ]\d{2}:\d{2}(:\d{2})?)?$/;
  const datePattern = /^\d{4}-\d{2}-\d{2}$/;
  if (isDateTime) {
    return dateTimePattern.test(raw) ? "datetime-local" : null;
  }
  return datePattern.test(raw) ? "date" : null;
}

/**
 * @param value - A parameter value.
 * @returns Whether it is one of the spellings a boolean parameter uses (`TRUE`, `true`, `1`, …).
 *
 * Standard configurations write their flags UPPERCASE (`GenerateHeader: "TRUE"` in `UI.Panels`),
 * runtime attributes may be lowercased. Comparing case-sensitively showed such a parameter as a plain
 * text input (with the literal `TRUE`) instead of its checkbox.
 */
function isBooleanFlagValue(value: string): boolean {
  const raw = String(value ?? "")
    .trim()
    .toLowerCase();
  return raw === "" || raw === "false" || raw === "0" || raw === "no" || raw === "off" || TRUTHY_FLAG_VALUES.has(raw);
}

/** What a standard configuration's stored `loadConfig({ … })` call defines. */
interface IStandardConfigCodeInfo {
  /** The `targets` selector (empty when the code carries none). */
  targets: string;
  /** The `FUNC` (first entry of a comma-separated list). */
  func: string;
  /** The literal parameter values (`extravalue`, `layout`, …), reserved keys excluded. */
  params: Record<string, string>;
}

/** Keys of a `loadConfig` object that are runtime/metadata, never functionality parameters. */
const STANDARD_CONFIG_RESERVED_KEYS = new Set(["targets", "func", "funcs", "classes", "globals"]);

/**
 * Reads `targets`, `FUNC` and the literal parameter values out of a standard configuration's stored
 * `Code`.
 *
 * The built-in configurations publish all of it as build-time metadata (`targets`, `func`,
 * `funcs[cssClass]`, `classes[cssClass].params`). A LOCAL element (assistant / local API-doc manager)
 * carries only the `loadConfig({ … })` call, so the element panel had nothing to offer — applying such a
 * class showed no functionality parameters at all (reported). Derived here so both flavours behave
 * identically.
 */
function standardConfigCodeInfo(code: string): IStandardConfigCodeInfo {
  const text = String(code ?? "").replace(/<\|>/g, '"');
  const targets = /targets\s*:\s*(['"`])(.*?)\1/s.exec(text)?.[2]?.trim() ?? "";
  const func = (/FUNC\s*:\s*(['"`])(.*?)\1/s.exec(text)?.[2] ?? "").split(",")[0]?.trim() ?? "";
  const params: Record<string, string> = {};
  const pair = /(?:^|[,{]\s*)(?:(['"])([^'"]+)\1|([A-Za-z_][A-Za-z0-9_]*))\s*:\s*(?:(["'])([^"']*)\4|([^,}\n]+))/g;

  for (const match of text.matchAll(pair)) {
    const key = (match[2] || match[3] || "").trim();

    if (key === "" || STANDARD_CONFIG_RESERVED_KEYS.has(key.toLowerCase())) {
      continue;
    }
    params[key] = (match[5] ?? match[6] ?? "").trim();
  }

  return { targets, func, params };
}

/**
 * The AVAILABLE (non-holistic) CodBi standard configurations as
 * `[id, classes, funcs, spec]` tuples.
 *
 * Every configured standard configuration is offered here — the per-element listing is NOT gated on
 * the form-level toggle state (`detStandards[*].Active`), since that flag is only populated by the
 * form-level "Standard Configurations" MultiSelect editor at runtime and is absent from the
 * `detStandards` injected by the plugin (the Configurations `.json` metadata carries no `Active`
 * field). `classes` maps each CSS-Class this configuration provides (via `loadConfig`/`loadConfigs`)
 * to its entry — under the optimised shape each class's description AND its FORMCYCLE widget list
 * are stored together (`classes[cssClass].formelementtypes`), so the class name appears as a key
 * exactly once. `funcs` maps each CSS-Class to the comma-separated FUNC list it applies. `spec` is
 * the config's top-level `supportedFormelementtypes`: absent for regular configs, `["Holistic"]`
 * for a holistic one.
 *
 * **Holistic** configurations — those published with the `"Holistic"` keyword in their
 * `supportedFormelementtypes` (case-insensitive) — are EXCLUDED: they resolve their targets by a
 * runtime selector and must not appear in the per-element standard-configuration listings. Entries
 * are sorted by id so the panel listing is stable.
 */
function activeStandardConfigs(): Array<
  [
    string,
    Record<string, TStandardConfigClassSpec> | undefined,
    Record<string, string> | undefined,
    TStandardConfigSupportedSpec,
  ]
> {
  try {
    const entries = window.CodbiPluginData?.detStandards ?? {};
    const result: Array<
      [
        string,
        Record<string, TStandardConfigClassSpec> | undefined,
        Record<string, string> | undefined,
        TStandardConfigSupportedSpec,
      ]
    > = [];
    for (const [id, def] of Object.entries(entries)) {
      if (!def || standardConfigIsHolistic(def.supportedFormelementtypes)) {
        continue;
      }
      const codeInfo = standardConfigCodeInfo(String((def as { Code?: string }).Code ?? ""));
      const classes = def.classes;
      // `funcs` (class → FUNC) may be MISSING on a local element: derive it from the code, restricted to
      // the classes the selector really targets.
      let funcs = def.funcs;

      if ((funcs == null || Object.keys(funcs).length === 0) && codeInfo.func !== "" && classes != null) {
        const derived: Record<string, string> = {};

        for (const cssClass of Object.keys(classes)) {
          if (codeInfo.targets === "" || codeInfo.targets.split("~").some((part) => part.includes(cssClass))) {
            derived[cssClass] = codeInfo.func;
          }
        }
        if (Object.keys(derived).length > 0) {
          funcs = derived;
        }
      }
      // `classes[…].params` may be missing as well: pre-fill the values the configuration sets.
      let classesOut: Record<string, TStandardConfigClassSpec> | undefined = classes;

      if (classes != null && Object.keys(codeInfo.params).length > 0) {
        const merged: Record<string, TStandardConfigClassSpec> = {};

        for (const [cssClass, spec] of Object.entries(classes)) {
          if (spec != null && typeof spec === "object") {
            // Optimised shape: description + widget list live in the class entry. Add the values ONLY
            // when the published metadata carries none (`spec.params == null`).
            merged[cssClass] =
              spec.params == null ? { ...(spec as Record<string, unknown>), params: { ...codeInfo.params } } : spec;
          } else {
            // Legacy / local API-doc manager shape: the class entry is a plain DESCRIPTION STRING
            // (no structured `params`). Convert it so the values the `loadConfig` applies reach the
            // per-element panel as pre-filled defaults while the description is kept.
            merged[cssClass] = {
              description: spec != null ? String(spec) : undefined,
              params: { ...codeInfo.params },
            } as unknown as TStandardConfigClassSpec;
          }
        }
        classesOut = merged;
      }
      result.push([id, classesOut, funcs, def.supportedFormelementtypes]);
    }
    return result.sort((a, b) => a[0].localeCompare(b[0]));
  } catch {
    return [];
  }
}

/**
 * Resolves the ORIGINAL-CASED registry key for a (lowercased) functionality id, so display names
 * keep the casing users configure (e.g. `Date.Min`). Falls back to the id itself when no match is
 * found. (`resolveFunctionalityEntry` returns parameter/formElement metadata only, not the name.)
 */
function originalCaseKey(id: string): string {
  try {
    const entries = window.CodbiPluginData?.detFunctionalities ?? {};
    const wanted = id.toLowerCase();
    for (const candidate of Object.keys(entries)) {
      if (candidate.toLowerCase() === wanted) {
        return candidate;
      }
    }
  } catch {
    /* ignore */
  }
  return id;
}

/**
 * Re-renders the per-element CodBi config panel of the CURRENTLY SELECTED element.
 *
 * The panel's functionality/standard-configuration listings are derived from
 * `window.CodbiPluginData.detFunctionalities` (`supportedFormelementtypes`) at render time. When
 * something OUTSIDE the designer updates that registry — notably the Angular local API-doc manager
 * after a successful sync — the panel would keep showing the stale split until the element is
 * re-selected or the designer is reloaded. This hook re-runs the panel's own `setValue` (with the
 * element's unchanged selection), which rebuilds both listings and the parameter table in place.
 *
 * A no-op when no element is selected or the panel is not mounted.
 */
export function refreshElementFunctionalityConfig(): void {
  try {
    const view = (
      instance() as unknown as
        | {
            getPropertyView?: () =>
              | {
                  getEditorForProperty?: (property: string) => { setValue?: (value: unknown) => void } | undefined;
                  getPropertyEditors?: () => ReadonlyArray<{
                    config?: { property?: string };
                    setValue?: (value: unknown) => void;
                  }>;
                }
              | undefined;
          }
        | undefined
    )?.getPropertyView?.();
    // Locate the mounted panel (some designer builds key the editor differently — fall back to a scan).
    const editor =
      view?.getEditorForProperty?.(ELEMENT_FUNCS_PROPERTY) ??
      view?.getPropertyEditors?.().find((entry) => entry?.config?.property === ELEMENT_FUNCS_PROPERTY);

    // Re-render with the element's CURRENT selection: `setValue` re-reads the property and redraws.
    editor?.setValue?.(selectedProperty(ELEMENT_FUNCS_PROPERTY));
    // The editor now DEFERS its (heavy) render off the selection critical path. This hook is the rare,
    // non-hot path invoked after an EXTERNAL registry update that must be visible immediately, so flush
    // the queue instead of waiting for the next macrotask.
    flushElementConfigRenders();
    // The on-canvas marker badges resolve their orange sub-badges from the SAME registry
    // (`detFunctionalities`), so they must be rebuilt too. Without this a functionality that was just
    // REMOVED from the local API-doc kept its badge on the element until the designer was reloaded —
    // the panel was already correct, which made the stale marker look like a separate bug.
    refreshCodbiElementMarkers();
  } catch (x) {
    console.warn("[CodBi] Element: could not refresh the config panel", x);
  }
}

/**
 * Registers the per-element CodBi configuration: the existing "CodBi" category and the composite
 * configurator bound to the element-scoped `funcs` property exposed on EVERY form element.
 */
export function registerElementFunctionalityProperties(): void {
  try {
    // Publishes the CodBi logo URL so the panel CSS can paint the CodBi watermark (`--codbi-logo-url`).
    ensureCodbiBranding();

    registerCustomCategory(
      {
        id: ELEMENT_FUNCTIONALITY_CATEGORY_ID,
        label: kI18n("designer.category.codbi_panel"),
        // Help icon in the current designer language (honours the `Docs_Frontend_<lang>` redirects).
        help: { type: "url", url: codbiDocsUrl() },
      },
      (items) => items.length,
    );

    registerLocalizableProperty(ELEMENT_FUNCS_PROPERTY);
    registerLocalizableProperty(ELEMENT_FUNCS_NAME_PROPERTY);
    registerLocalizableProperty(ELEMENT_DESIGNER_CSS_PROPERTY);

    try {
      registerCustomEditor(ElementFunctionalityConfigType, ElementFunctionalityConfigEditor);
    } catch (x) {
      console.error("[CodBi] Failed to register the element functionality config editor", x);
    }
    try {
      ensureElementDesignerCssEditorStyle();
    } catch (x) {
      console.error("[CodBi] Failed to install the element designer-CSS editor style", x);
    }

    // The designer-only stylesheet has NO standalone property row: its launcher button lives INSIDE
    // the composite panel's "Elementeinstellungen" section (see the loader section in the editor's
    // constructor), where it is written straight onto the selected element's persist `properties` bag
    // under `ELEMENT_DESIGNER_CSS_PROPERTY`. Mirrors reflecting this element apply it in the designer
    // (see `XMirror.renderItemPreview`); it is never applied to the published form.
    registerCustomProperty({
      editor: ElementFunctionalityConfigType,
      cat: ELEMENT_FUNCTIONALITY_CATEGORY_ID,
      property: ELEMENT_FUNCS_PROPERTY,
      // No left-hand property label ("Funktionalitäten"): the panel is self-explanatory.
      label: "",
    } satisfies IElementFunctionalityConfigDescriptor);

    // Publish the refresh hook so any OTHER part of the designer (e.g. the Angular local API-doc
    // manager after a successful sync) can make the panel re-evaluate its listings in place.
    if (window.CodbiPluginData) {
      window.CodbiPluginData.refreshElementConfig = refreshElementFunctionalityConfig;
    }
  } catch (x) {
    console.error("[CodBi] Failed to register the per-element CodBi properties", x);
  }
}
