// #region Imports
import {
  $,
  Callbacks,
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
  type IFormElementRequirement,
  type TSupportedFormelementtypeSpec,
  formElementMatchesRequirements,
  normalizeSupportedFormelementtype,
} from "codbi-common";
import { removeFuncAttributeQuiet, setItemAttributeValue } from "./CodbiElementMarkers.js";
import { attachCssValueTooltip, openCssEditor } from "./CssEditor.js";
import { cssValueSummary } from "./CssValueCodec.js";
import { attachCsvValueTooltip, openCsvGridEditor } from "./CsvGridEditor.js";
import { openEPBuilder } from "./EPBuilder.js";
import { containedElementItem, syncSelectedFunctionalityChild } from "./FunctionalityChildItems.js";
import { ensureCodbiBranding } from "./MirrorSelect.js";
import {
  FUNC_ATTRIBUTE as VALUE_EDITOR_FUNC_ATTRIBUTE,
  PARAM_ATTRIBUTE as VALUE_EDITOR_PARAM_ATTRIBUTE,
  openParameterValueEditorFor,
  valueFieldTitle,
} from "./ParameterValueEditor.js";
import { i18n as i18nTyped, localizedFunctionalitySummary, localizedParameterDescription } from "./i18n.js";
// #endregion Imports

/**
 * Loosened `i18n` accessor. The `designer.widget.functionality.*` keys are newly added; the strongly
 * typed `TMessageKey` union is generated from `i18n_en.properties` and may not yet include them in
 * every (stale) build artifact, so the call sites use this widened signature. The keys resolve as
 * soon as the generated `localization.ts` is refreshed; the cast is then a harmless no-op.
 */
const i18n = i18nTyped as unknown as (key: string) => string;

/** Editor type for the Functionality widget's composite configurator. */
export const FunctionalityConfigType =
  "com.github.xima_formcycle_entwicklerkreis.fc.plugin:fc-plugin-codbi:FunctionalityConfig";

/** Describes {@link FunctionalityConfigType}. */
export interface IFunctionalityConfigDescriptor extends IPropertyDescriptor<typeof FunctionalityConfigType> {}

/** Augments **@de-xima/fc-form-designer** so the editor is known to the {@link IEditorMap}. */
declare module "@de-xima/fc-form-designer" {
  export interface IEditorMap {
    [FunctionalityConfigType]: {
      descriptor: IFunctionalityConfigDescriptor;
      editor: FunctionalityConfigEditor;
      value: string;
    };
  }
}

/** Category id grouping the Functionality widget's properties in the element properties panel. */
export const FUNCTIONALITY_CATEGORY_ID = "codbi-cat-functionality";

/** The `data-cb-*` attribute carrying the applied functionalities (mirrors the runtime's FUNC attribute). */
export const CB_FUNC_ATTRIBUTE = "data-cb-func";

/** One form element of the current form, as offered by the target-element selector. */
interface IFormElementOption {
  /** The stable reference stored on the widget (the element's id, falling back to its name). */
  value: string;
  /** The element's display label (falls back to name/id). */
  text: string;
  /** The FORMCYCLE widget class name (e.g. `XFieldSet`), used for the allowed-type filter. */
  className: string;
}

/** The minimal structural view of a designer item this editor needs. */
export interface IItemLike {
  getId?: () => string;
  className?: string;
  getPersist?: () => { properties?: Record<string, unknown> } | undefined;
  properties?: Record<string, unknown>;
}

/** The minimal structural view of the designer instance this editor needs. */
export interface IDesignerLike {
  items?: Record<string, IItemLike>;
  getSelectedMasterItem?: () => IItemLike | undefined;
}

/** Platform-available `functionality.property.funcs` (the CSV of applied functionality ids). */
export const FUNCS_PROPERTY = String(Constants["functionality.property.funcs"]);
/** Platform-available `functionality.property.element` (the single contained element reference). */
export const ELEMENT_PROPERTY = String(Constants["functionality.property.element"]);

/** Reads a property from the selected item's persisted property bag (or `""`). */
export function selectedProperty(name: string): string {
  try {
    const designer = instance() as unknown as IDesignerLike;
    const props = designer?.getSelectedMasterItem?.()?.getPersist?.()?.properties;
    return String(props?.[name] ?? "");
  } catch {
    return "";
  }
}

/**
 * Parses a CSV of functionality ids into a trimmed, de-duplicated, **lowercase** array.
 *
 * The lowercase form is the invariant of every selection list: the ids are rendered from the
 * functionality registry (which is keyed case-insensitively) and compared against it with
 * `id.toLowerCase()`. Normalizing HERE — not only on a toggle — keeps a selection that was persisted
 * with the registry's original casing (e.g. `Date.Min`, written by the AI assistant or an older
 * build) recognized as checked, so its checkbox starts checked and the "only checked" view lists it.
 */
export function parseCsv(value: string): string[] {
  return Array.from(
    new Set(
      String(value ?? "")
        .split(",")
        .map((entry) => entry.trim().toLowerCase())
        .filter((entry) => entry.length > 0),
    ),
  );
}

/**
 * Cache of the lowercase → ORIGINAL-key index of `CodbiPluginData.detFunctionalities` plus the sorted
 * key listing. The registry is read on EVERY panel render (once per element selection) for every
 * functionality row, so a linear scan per lookup turned a render into an O(n²) walk over hundreds of
 * entries. The index is rebuilt only when the registry object or its KEY COUNT changes; the entry VALUE
 * is always read from the live registry, so an entry replaced in place by the local API-doc manager is
 * picked up without invalidating the index.
 */
let functionalityKeyIndexSource: object | undefined;
let functionalityKeyIndexCount = -1;
let functionalityKeyIndex: Map<string, string> | undefined;
/** Cache of the sorted functionality ids (same invalidation rule as the key index). */
let functionalityListSource: object | undefined;
let functionalityListCount = -1;
let functionalityListCache: string[] | undefined;

/** @returns The lowercase → original-casing key index of `entries` (rebuilt only when it changed). */
function functionalityKeyIndexFor(entries: Record<string, unknown>): Map<string, string> {
  const keys = Object.keys(entries);

  if (
    functionalityKeyIndex === undefined ||
    functionalityKeyIndexSource !== (entries as object) ||
    functionalityKeyIndexCount !== keys.length
  ) {
    const index = new Map<string, string>();

    for (const key of keys) {
      index.set(key.toLowerCase(), key);
    }

    functionalityKeyIndex = index;
    functionalityKeyIndexSource = entries as object;
    functionalityKeyIndexCount = keys.length;
  }

  return functionalityKeyIndex;
}

/** All available CodBi functionality ids (from the designer's `detFunctionalities`), lowercased. */
export function listFunctionalities(): string[] {
  try {
    const entries = (window.CodbiPluginData?.detFunctionalities ?? {}) as Record<string, unknown>;
    const keys = Object.keys(entries);

    if (
      functionalityListCache === undefined ||
      functionalityListSource !== (entries as object) ||
      functionalityListCount !== keys.length
    ) {
      functionalityListCache = keys.sort((a, b) => a.localeCompare(b));
      functionalityListSource = entries as object;
      functionalityListCount = keys.length;
    }

    return functionalityListCache;
  } catch {
    return [];
  }
}

/**
 * The minimal shape of one `window.CodbiPluginData.detFunctionalities[*]` entry (the descriptor JSON of
 * a functionality, merged by `CodbiFormDesignerResourcePlugin.getDetails()`).
 */
export interface IFunctionalityEntry {
  /** The legacy name → description parameter map. */
  Parameter?: Record<string, string>;
  /** The structured parameter metadata (`type`, `options`, `default`, descriptions, …). */
  parameters?: Record<string, IFunctionalityParameterSpec>;
  /** The short (localized) description of the functionality. */
  Summary?: string | Record<string, string>;
  /** The plain widget class names the functionality supports (legacy applicability channel). */
  formElements?: string[];
  /** The conditional TRUE/FALSE branches declared by the functionality (see {@link functionalityBranches}). */
  branches?: Record<string, IFunctionalityBranchSpec>;
}

/**
 * Resolves the `detFunctionalities` entry for a functionality id **case-insensitively**. The
 * registry keys use the original casing (e.g. `Date.Min`), while the selection is stored lowercased.
 *
 * Uses the cached key index (see {@link functionalityKeyIndexFor}) so repeated lookups during a render
 * stay O(1) instead of scanning the whole registry per row.
 */
export function resolveFunctionalityEntry(id: string): IFunctionalityEntry | undefined {
  try {
    const entries = (window.CodbiPluginData?.detFunctionalities ?? {}) as Record<string, unknown>;
    const key = functionalityKeyIndexFor(entries).get(id.toLowerCase());

    if (key !== undefined) {
      return entries[key] as IFunctionalityEntry;
    }
  } catch {
    /* ignore */
  }
  return undefined;
}

/** Normalizes a functionality's parameters into a name → description map. */
function normalizeParameters(raw: unknown): Record<string, string> {
  if (!raw) {
    return {};
  }
  if (Array.isArray(raw)) {
    const out: Record<string, string> = {};
    for (const item of raw) {
      if (item && typeof item === "object") {
        const record = item as {
          Name?: string;
          name?: string;
          id?: string;
          Description?: string;
          description?: string;
        };
        const key = String(record.Name ?? record.name ?? record.id ?? "").trim();
        if (key !== "") {
          out[key] = String(record.Description ?? record.description ?? "");
        }
      }
    }
    return out;
  }
  if (typeof raw === "object") {
    return raw as Record<string, string>;
  }
  return {};
}

/**
 * The parameter map (name → description) of a functionality, or an empty map. Accepts both the
 * designer's object-map shape (`{ Name: "desc" }`) and the manager's array shape
 * (`[{ Name, Description }]`), under the `Parameter` or `parameters` key.
 */
export function functionalityParameters(id: string): Record<string, string> {
  const entry = resolveFunctionalityEntry(id) as { Parameter?: unknown; parameters?: unknown } | undefined;
  return normalizeParameters(entry?.Parameter ?? entry?.parameters);
}

/** The editor type of ONE subpart (grid column) of a `csv` component parameter. */
export type TCsvSubpartType = "string" | "integer" | "number" | "boolean" | "enum";

/** The description of ONE subpart (grid column) of a `type: "csv"` parameter. */
export interface ICsvSubpartSpec {
  /** The subpart's readable **name** (fallback column header / field reference). */
  name?: string;
  /** The subpart's editor TYPE (one of the simple {@link TCsvSubpartType}s). */
  type?: TCsvSubpartType;
  /** For `type: "enum"`: the allowed, fixed set of values (in display order). */
  options?: string[];
  /** The human-readable **column name** (grid header). Falls back to {@link ICsvSubpartSpec.name }. */
  label?: string;
  /** The default value for this subpart (expressed as a string). */
  default?: string;
  /** Whether the subpart is mandatory. `false`/absent marks it as **optional**. */
  required?: boolean;
}

/** The structured type spec of one functionality parameter (the `parameters` metadata channel). */
export interface IFunctionalityParameterSpec {
  type?: "string" | "integer" | "number" | "boolean" | "enum" | "csv" | "css" | "selector";
  options?: string[];
  /**
   * For `type: "csv"`: the ordered definition of the grid columns / subparts. Every element (row) of
   * the CSV is serialized as the subpart values joined with {@link fieldSeparator }, and the elements
   * are joined with {@link itemSeparator }.
   */
  columns?: ICsvSubpartSpec[];
  /** For `type: "csv"`: the singular display name of ONE element/row (e.g. `"column"`). */
  itemName?: string;
  /** For `type: "csv"`: the separator between the elements (rows). Defaults to `,`. */
  itemSeparator?: string;
  /** For `type: "csv"`: the separator between the subparts (fields) of one element. Defaults to `;`. */
  fieldSeparator?: string;
  /**
   * For `type: "css"`: WHICH of the four CSS meanings the parameter has. Absent means `"stylesheet"`;
   * `type: "selector"` implies `"selector"`.
   */
  cssKind?: "stylesheet" | "declarations" | "classes" | "selector";
  /** For `type: "css"`: optional per-parameter snippets offered by the CSS editor. */
  snippets?: string[];
  default?: string;
  /**
   * A short human readable description of the parameter (the base/English locale). When present this
   * is shown (e.g. as a tooltip) in the functionality config panel and takes precedence over the
   * legacy {@link Parameter}-map description.
   */
  description?: string;
  /** The parameter's localized description in German (`de`). */
  descriptionDe?: string;
  /** The parameter's localized description in Italian (`it`). */
  descriptionIt?: string;
}

/**
 * The short (one-sentence) description of a functionality, localized to the current designer language,
 * or an empty string when the functionality declares none. Reads the `Summary` field of the
 * `detFunctionalities` entry (a plain string or a per-language map), mirroring the EP `Summary`.
 *
 * @param id The functionality id (matched case-insensitively). */
export function functionalitySummary(id: string): string {
  const entry = resolveFunctionalityEntry(id) as { Summary?: string | Record<string, string> } | undefined;
  return localizedFunctionalitySummary(entry?.Summary);
}

/**
 * The structured TYPE metadata (`detFunctionalities[*].parameters`) of a functionality, keyed by
 * parameter name. Empty when the functionality declares none (fall back to the legacy behaviour).
 */
export function functionalityParameterTypes(id: string): Record<string, IFunctionalityParameterSpec> {
  const entry = resolveFunctionalityEntry(id) as
    | {
        parameters?: Record<string, IFunctionalityParameterSpec>;
      }
    | undefined;
  const raw = entry?.parameters;
  const out: Record<string, IFunctionalityParameterSpec> = {};
  if (raw && typeof raw === "object" && !Array.isArray(raw)) {
    for (const [name, spec] of Object.entries(raw)) {
      if (spec && typeof spec === "object") {
        out[name] = spec as IFunctionalityParameterSpec;
      }
    }
  }
  return out;
}

/** Case-insensitive lookup of one parameter's spec in a {@link functionalityParameterTypes} map. */
export function findParameterSpec(
  types: Record<string, IFunctionalityParameterSpec>,
  name: string,
): IFunctionalityParameterSpec | undefined {
  const wanted = name.toLowerCase();
  for (const key of Object.keys(types)) {
    if (key.toLowerCase() === wanted) {
      return types[key];
    }
  }
  return undefined;
}

/**
 * The declaration of ONE conditional branch of a functionality (the `branches` channel of the
 * descriptor JSON). A branch stores the functionality that runs in that case plus ITS parameters as
 * prefixed attributes on the TAGGED element — e.g. `data-cb-_T_func="HTML.SETAttribute"`,
 * `data-cb-_T_Name="style"`, `data-cb-_T_ToSet="display:block"` for the TRUE branch of
 * `OnLoad.Conditional` / `OnChange.Conditional`. The runtime strips the marker, so `data-cb-_T_func`
 * becomes `data-cb-func` on the TARGET element.
 */
export interface IFunctionalityBranchSpec {
  /** The attribute prefix the branch is stored with (`_T_` → `data-cb-_T_func`). Defaults per key. */
  prefix?: string;
  /** The branch's label (localized map or plain string), shown above its selector. */
  label?: string | Record<string, string>;
  /** An explanation shown as the branch selector's tooltip (localized map or plain string). */
  description?: string | Record<string, string>;
}

/** A RESOLVED conditional branch: its key, attribute prefix and localized texts. */
export interface IFunctionalityBranch {
  /** The branch key as declared (lowercased), e.g. `true` / `false`. */
  key: string;
  /** The attribute prefix, e.g. `_T_`. Every parameter lands as `data-cb-<prefix><parameter>`. */
  prefix: string;
  /** The localized label (falls back to the upper-cased key). */
  label: string;
  /** The localized tooltip (empty when the descriptor declares none). */
  description: string;
}

/** Fallback prefixes for the conventional branch keys (`true` → `_T_`, `false` → `_F_`). */
const DEFAULT_BRANCH_PREFIXES: Record<string, string> = { true: "_T_", false: "_F_" };

/**
 * The conditional branches declared by a functionality (`detFunctionalities[*].branches`), in
 * declaration order. An EMPTY array means the functionality declares no branches (the common case),
 * so no branch editor is rendered. The descriptor only lists the branch keys and (optionally) their
 * prefix and localized texts; everything else is generic, so ANY functionality can declare branches
 * without a code change — the designer renders the TRUE/FALSE branch editors automatically.
 *
 * @param id The functionality id (matched case-insensitively). */
export function functionalityBranches(id: string): IFunctionalityBranch[] {
  const raw = resolveFunctionalityEntry(id)?.branches;
  if (raw == null || typeof raw !== "object" || Array.isArray(raw)) {
    return [];
  }
  const branches: IFunctionalityBranch[] = [];
  for (const [key, spec] of Object.entries(raw)) {
    const branchKey = String(key ?? "")
      .trim()
      .toLowerCase();
    if (branchKey === "") {
      continue;
    }
    // A branch without an explicit prefix falls back to the conventional `_T_`/`_F_` (or a generic
    // `_<KEY>_` for an unknown branch name), so a descriptor can declare just `"true": {}`.
    const prefix = String(
      (spec as IFunctionalityBranchSpec | undefined)?.prefix ??
        DEFAULT_BRANCH_PREFIXES[branchKey] ??
        `_${branchKey.charAt(0).toUpperCase()}_`,
    ).trim();
    if (prefix === "") {
      continue;
    }
    const branchSpec = spec as IFunctionalityBranchSpec | undefined;
    branches.push({
      key: branchKey,
      prefix,
      label: localizedFunctionalitySummary(branchSpec?.label) || branchKey.toUpperCase(),
      description: localizedFunctionalitySummary(branchSpec?.description),
    });
  }
  return branches;
}

/** The `data-cb-<prefix>func` attribute naming the functionality of a branch (e.g. `data-cb-_T_func`). */
export function branchFuncAttribute(prefix: string): string {
  return `data-cb-${prefix}func`;
}

/**
 * The attribute names to REMOVE from the element when a branch switches from the functionality
 * `removedId` to `nextId`: every parameter of the former branch functionality that the NEW one does
 * not declare itself (shared parameter names are kept). Comparison is case-insensitive, mirroring
 * {@link paramsToRemoveForRemovedFunctionality}.
 *
 * @param prefix    The branch's attribute prefix (e.g. `_T_`).
 * @param removedId The functionality previously named by `data-cb-<prefix>func` (empty = none).
 * @param nextId    The functionality now named by `data-cb-<prefix>func` (empty = branch cleared).
 *
 * @returns The full prefixed attribute names to remove (e.g. `data-cb-_T_Name`). */
export function branchParamsToRemove(prefix: string, removedId: string, nextId: string): string[] {
  if (removedId === "") {
    return [];
  }
  const kept = new Set(
    Object.keys(functionalityParameters(nextId))
      .map((name) => name.toLowerCase())
      .filter((name) => name.length > 0),
  );
  return Object.keys(functionalityParameters(removedId))
    .filter((name) => !kept.has(name.toLowerCase()))
    .map((name) => `data-cb-${prefix}${name}`);
}

/**
 * The key under which a branch's FILTER query is remembered between re-renders of the parameter table
 * (selecting a branch functionality re-renders the whole table, which would otherwise reset the box).
 */
export function branchQueryKey(ownerId: string, prefix: string): string {
  return `${ownerId.toLowerCase()}|${prefix}`;
}

/** Options of {@link buildBranchFunctionalityPicker}. */
export interface IBranchPickerOptions {
  /** The document the controls are created in. */
  document: Document;
  /** The functionality DECLARING the branch (never offered as a branch functionality — no recursion). */
  ownerId: string;
  /** The resolved branch (its prefix makes the radio group unique). */
  branch: IFunctionalityBranch;
  /** The currently stored branch functionality id (empty = none). */
  selectedId: string;
  /** The remembered filter query (see {@link branchQueryKey}). */
  query: string;
  /** The label of the "no functionality" row. */
  noneLabel: string;
  /** The filter box's placeholder. */
  filterPlaceholder: string;
  /** Called on every keystroke in the filter box so the caller can remember the query. */
  onQueryChange: (query: string) => void;
  /** Called when the user picks a functionality (empty string = the "none" row). */
  onSelect: (id: string) => void;
  /** The localized short description of a functionality, shown as the row's tooltip. */
  summaryOf?: (id: string) => string;
}

/**
 * Builds the SINGLE-SELECT functionality picker of one conditional branch. It deliberately reuses the
 * exact classes and layout of the regular (multi-select) functionality listing, so a branch looks and
 * behaves like the regular picker: the same translucent darkorange-bordered box, the same inline filter
 * box and the same checkbox-styled rows (radios instead of checkboxes, since a branch holds exactly one
 * functionality). A permanent "no functionality" row clears the branch at any time and is never hidden
 * by the filter.
 *
 * @param options The picker's configuration (owner, current selection, callbacks).
 *
 * @returns The picker element (the filter box plus the option rows). */
export function buildBranchFunctionalityPicker(options: IBranchPickerOptions): HTMLDivElement {
  const doc = options.document;
  const pick = doc.createElement("div");
  pick.className = "codbi-func-config__branch-pick codbi-func-config__funclist";
  pick.style.cssText = "max-height:150px;overflow:auto;padding:4px;";

  const filterRow = doc.createElement("div");
  filterRow.className = "codbi-func-config__filterrow";
  const filter = doc.createElement("input");
  filter.type = "text";
  filter.className = "codbi-func-config__filter";
  filter.placeholder = options.filterPlaceholder;
  filter.value = options.query;
  filter.style.cssText = "flex:1 1 auto;min-width:0;box-sizing:border-box;margin:0;";
  filterRow.appendChild(filter);

  const optionsHost = doc.createElement("div");
  optionsHost.className = "codbi-func-config__options";
  // One functionality PER ROW (reported: the "Wenn"/"Sonst" names were shown side by side). The shared
  // `__options` container of the regular listing flows its rows; an INLINE style is used here because
  // the designer's own panel CSS may outrank any class-based override.
  optionsHost.style.cssText = "display:block;width:100%;";
  // One radio group per branch, so the TRUE and FALSE pickers (and two conditionals on one element)
  // never interfere.
  const radioName = `codbi-branch-${options.branch.prefix}-${options.ownerId}`;
  const rows: HTMLLabelElement[] = [];

  const rowFor = (id: string): HTMLLabelElement => {
    const row = doc.createElement("label");
    row.className = "codbi-func-config__option";
    row.style.cssText = "display:flex;align-items:center;gap:6px;padding:2px 4px;cursor:pointer;";
    row.dataset.codbiBranchFunc = id;
    const label = id === "" ? options.noneLabel : id;
    // Hovering a row shows the functionality's short, localized description (the id is the fallback).
    const tooltip = id === "" ? options.noneLabel : options.summaryOf?.(id) || id;
    row.title = tooltip;
    const radio = doc.createElement("input");
    radio.type = "radio";
    radio.name = radioName;
    radio.value = id;
    // The "none" row is checked while the branch holds no functionality (empty selected id).
    radio.checked = id === options.selectedId;
    radio.addEventListener("change", () => {
      if (radio.checked) {
        options.onSelect(id);
      }
    });
    const text = doc.createElement("span");
    text.textContent = label;
    text.title = tooltip;
    row.append(radio, text);
    rows.push(row);
    return row;
  };

  // The "no functionality" row comes FIRST and is always visible (even while filtering), so a branch
  // can be cleared without typing anything.
  const fragment = doc.createDocumentFragment();
  fragment.appendChild(rowFor(""));
  for (const id of listFunctionalities()) {
    if (id.toLowerCase() === options.ownerId.toLowerCase()) {
      continue;
    }
    fragment.appendChild(rowFor(id));
  }
  optionsHost.appendChild(fragment);

  /** Hides every option row whose id does not contain the query (the "none" row always stays). */
  const applyFilter = (): void => {
    const query = filter.value.trim().toLowerCase();
    for (const row of rows) {
      const id = String(row.dataset.codbiBranchFunc ?? "").toLowerCase();
      row.style.display = id === "" || query === "" || id.includes(query) ? "" : "none";
    }
  };
  filter.addEventListener("input", () => {
    options.onQueryChange(filter.value);
    applyFilter();
  });
  applyFilter();

  pick.append(filterRow, optionsHost);
  return pick;
}

/**
 * The minimal view of a form element used for applicability matching: its FORMCYCLE widget class name
 * (e.g. `XTextField`) and its property bag (e.g. its `datatype`). */
export interface IApplicabilityElement {
  className?: string | null;
  properties?: Record<string, unknown>;
}

/**
 * Resolves the applicability requirements of a functionality (widget classes + optional per-type
 * property constraints). An **empty** array means the functionality applies to **any** element
 * (fail-open). Resolution order (first hit wins):
 *
 * 1. the live runtime registry `window.codbi.resolveFunctionalityMeta(id).requirements` — the rich
 *    `@SupportedFormelementtype` / `describeFunctionality` metadata;
 * 2. the published `window.CodbiPluginData.funcMeta[id]` (its `requirements`, else its `formElements`);
 * 3. `detFunctionalities[id].formElements` (the local API-doc manager's CSV of widget classes).
 *
 * @param id The functionality id (case-insensitive).
 *
 * @returns The resolved requirements (never `undefined`; empty = any). */
function functionalityRequirements(id: string): IFormElementRequirement[] {
  try {
    const runtime = (
      window as unknown as {
        codbi?: {
          resolveFunctionalityMeta?: (id: string) => { requirements?: IFormElementRequirement[] } | undefined;
        };
      }
    ).codbi;
    const resolved = runtime?.resolveFunctionalityMeta?.(id);

    if (resolved?.requirements && resolved.requirements.length > 0) {
      return resolved.requirements;
    }
  } catch {
    /* runtime not available */
  }
  /** A published entry carrying any of the three supported shapes. */
  type TPublished = {
    supportedFormelementtypes?: TSupportedFormelementtypeSpec;
    requirements?: IFormElementRequirement[];
    formElements?: string[];
  };
  /** Normalizes a raw `supportedFormelementtypes` spec into requirements (or undefined when absent). */
  const fromSpec = (spec: TSupportedFormelementtypeSpec | undefined): IFormElementRequirement[] | undefined =>
    spec != null ? normalizeSupportedFormelementtype(spec).requirements : undefined;
  /** Resolves the requirements from a published entry (spec → requirements → type-only `formElements`). */
  const fromEntry = (entry: TPublished | undefined): IFormElementRequirement[] | undefined => {
    const fromSpecReqs = fromSpec(entry?.supportedFormelementtypes);

    if (fromSpecReqs) {
      return fromSpecReqs;
    }
    if (entry?.requirements && entry.requirements.length > 0) {
      return entry.requirements;
    }
    if (Array.isArray(entry?.formElements) && entry.formElements.length > 0) {
      return entry.formElements.map((type) => ({ type: String(type) }));
    }
    return undefined;
  };

  // Resolves a published entry case-insensitively. The `funcMeta` and `detFunctionalities` registries
  // are keyed by (lowercase) functionality id (merged from the `.json` file base names), while the id
  // passed here may use any casing (e.g. `HTML.Input.Regex` vs the `html.input.regex` registry key).
  const findEntry = (registry: { [key: string]: TPublished } | undefined): TPublished | undefined => {
    if (!registry) {
      return undefined;
    }
    const wanted = id.toLowerCase();
    for (const key of Object.keys(registry)) {
      if (key.toLowerCase() === wanted) {
        return registry[key];
      }
    }
    return undefined;
  };

  try {
    const publishedReqs = fromEntry(
      findEntry(window.CodbiPluginData?.funcMeta as { [key: string]: TPublished } | undefined),
    );

    if (publishedReqs) {
      return publishedReqs;
    }
    // The designer's built-in functionality registry (`detFunctionalities`, merged from the `.json`
    // files by `CodbiFormDesignerResourcePlugin.getDetails()`); carries `supportedFormelementtypes`.
    // Resolved through the INDEXED lookup (same registry) — a linear `findEntry` scan per functionality
    // was the other half of the O(n²) render cost.
    const detReqs = fromEntry(resolveFunctionalityEntry(id) as unknown as TPublished | undefined);

    if (detReqs) {
      return detReqs;
    }
    const formElements = resolveFunctionalityEntry(id)?.formElements;

    if (Array.isArray(formElements) && formElements.length > 0) {
      return formElements.map((type) => ({ type: String(type) }));
    }
  } catch {
    /* ignore */
  }
  return [];
}

/**
 * Whether a functionality is applicable to the given form element. When the functionality declares no
 * requirements the check is **fail-open** (any element). Matching evaluates the element's widget class
 * name and, for requirements that carry property constraints, the element's property bag — e.g. the
 * requirement `{ XTextField: { datatype: "dateDE" } }` only matches a German date field.
 *
 * @param id      The functionality id.
 * @param element The element (`className` + property bag); a bare widget class name is accepted too.
 *
 * @returns **true** when the functionality may be applied to the element. */
export function functionalityAppliesTo(id: string, element: IApplicabilityElement | string | undefined): boolean {
  const requirements = functionalityRequirements(id);

  if (requirements.length === 0) {
    return true;
  }

  const className = typeof element === "string" ? element : (element?.className ?? undefined);
  const properties = typeof element === "string" ? undefined : element?.properties;

  return formElementMatchesRequirements(requirements, className ?? undefined, properties);
}

/** The union of allowed widget class names across the selected functionalities (empty = any). */
export function allowedFormElementsFor(ids: string[]): Set<string> {
  const allowed = new Set<string>();

  for (const id of ids) {
    for (const requirement of functionalityRequirements(id)) {
      const type = requirement.type.trim().toLowerCase();

      // A `"*"` requirement (any widget class) contributes no specific type; when only such
      // requirements exist the set stays empty, which callers treat as "no restriction" (any).
      if (type !== "*") {
        allowed.add(type);
      }
    }
  }
  return allowed;
}

/**
 * The selectable FORMCYCLE form-element **types** the Functionality widget can contain. Choosing a
 * type creates a NEW element of that type inside the widget (see
 * {@link syncSelectedFunctionalityChild}). The Functionality widget itself is excluded.
 *
 * Mirrors the server-side core-widget list (`InstalledFormcycleElements.CORE_WIDGETS`).
 */
const FORM_ELEMENT_TYPES: string[] = [
  "XTextField",
  "XTextArea",
  "XUpload",
  "XSelect",
  "XCheckbox",
  "XButtonList",
  "XSpan",
  "XImage",
  "XFieldSet",
  "XContainer",
  "XContainerInvisible",
  "XLine",
  "XSpacer",
  "XPage",
  "XHeader",
  "XFooter",
].filter((type) => type !== "XFunctionality");

/** Widget types contributed by INSTALLED plugins, fetched from the server (see the `widgets` action). */
let installedWidgetTypes: string[] = [];
/** Listeners notified when {@link installedWidgetTypes} arrives, so open editors re-render. */
const widgetTypeListeners = new Set<() => void>();
/** Guards {@link fetchInstalledWidgetTypes} against duplicate requests. */
let widgetTypesRequested = false;

/** Lists the selectable form-element TYPES (option text == the widget class name). */
function listFormElementTypes(): IFormElementOption[] {
  const merged = new Set<string>([...FORM_ELEMENT_TYPES, ...installedWidgetTypes]);
  merged.delete("XFunctionality");
  return Array.from(merged)
    .sort((a, b) => a.localeCompare(b))
    .map((className) => ({ value: className, text: className, className }));
}

/**
 * Fetches the FORMCYCLE form-element TYPES installed on this system (core widgets + every
 * plugin-provided widget) from the CodBi_Mirror servlet (`action=widgets`). Runs at most once; the
 * result is merged into {@link listFormElementTypes}. Failure is non-fatal (the core list remains).
 */
function fetchInstalledWidgetTypes(): void {
  if (widgetTypesRequested) {
    return;
  }
  widgetTypesRequested = true;
  try {
    const baseURL = `${window.location.href.split("/").slice(0, 4).join("/")}/`;
    const action = encodeURIComponent(String(Constants["mirror.servlet_action.name"]));
    const url = `${baseURL}plugin?name=${action}&action=widgets`;
    $.ajax({ url, type: "GET", dataType: "json" })
      .done((data: unknown) => {
        if (Array.isArray(data)) {
          installedWidgetTypes = data
            .map((entry) => String(entry))
            .filter((entry) => entry !== "" && entry !== "XFunctionality");
          for (const listener of widgetTypeListeners) {
            try {
              listener();
            } catch {
              /* a broken listener must not break the others */
            }
          }
        }
      })
      .fail(() => {
        /* keep the core list */
      });
  } catch {
    /* keep the core list */
  }
}

/**
 * Extracts a datatype hint (`{boolean}`, `{string}`, …) from a parameter's description, so boolean
 * parameters render as checkboxes and all others as text inputs. Missing hint ⇒ `"string"`.
 */
export function parameterType(description: string): "boolean" | "string" {
  const match = /\{\s*([A-Za-z]+)\s*\}/.exec(String(description ?? ""));
  return match?.[1]?.toLowerCase() === "boolean" ? "boolean" : "string";
}

/** Removes the leading `{Type}` hint from a description for display. */
export function parameterLabel(description: string): string {
  return String(description ?? "")
    .replace(/^\s*\{\s*[A-Za-z]+\s*\}\s*/, "")
    .trim();
}

/**
 * Reads the current value of one `data-cb-*` attribute from an item's persisted property bag.
 * Reused by both the Functionality widget editor (target = the contained child) and the per-element
 * CodBi editor (target = the selected element itself).
 */
export function currentAttributeValueForItem(item: IItemLike | undefined, name: string): string {
  try {
    const props = item?.getPersist?.()?.properties as
      | { attributes?: Array<{ text?: string; value?: string }> }
      | undefined;
    const attrs = props?.attributes;
    if (Array.isArray(attrs)) {
      const wanted = name.toLowerCase();
      const found = attrs.find(
        (entry) =>
          String(entry?.text ?? "")
            .trim()
            .toLowerCase() === wanted,
      );
      if (found) {
        return String(found.value ?? "");
      }
    }
  } catch {
    /* ignore */
  }
  return "";
}

/**
 * The **Functionality** widget's composite configurator (a single {@link Editors.BaseEditor} bound
 * to the widget's `element` property, rendering the whole configuration):
 *
 * 1. a **functionality picker** with a filter box and a **“+”** button (multi-select);
 * 2. a **target element** selector (filtered by the union of the allowed form-element types of the
 *    selected functionalities);
 * 3. the **parameter table** of the selected functionalities — a checkbox for boolean parameters
 *    and a text input for string/any parameters, each with a button that opens the flat EP listing
 *    and the EP builder (see {@link openEPBuilder}). Triggering the EP builder on a checkbox turns
 *    it into a text input; clearing the text restores the checkbox.
 *
 * Every change is written straight into the widget's persisted properties (functionalities, element)
 * or into the element's config attribute table (parameters), so it survives reloads.
 */
export class FunctionalityConfigEditor extends Editors.BaseEditor<typeof FunctionalityConfigType> {
  private readonly root: HTMLDivElement;
  /** Currently applied functionality ids (lowercase). */
  private selected: string[] = [];
  /** The chosen contained element reference. */
  private elementRef = "";
  /** The root of the parameter table (rebuilt whenever the selection changes). */
  private readonly paramsHost: HTMLDivElement;
  /** The option list shown by the functionality picker. */
  private readonly funcList: HTMLDivElement;
  /** The current filter query for the functionality picker. */
  private funcQuery = "";
  /**
   * The remembered FILTER query of every conditional branch picker, keyed by
   * {@link branchQueryKey} (`ownerId|prefix`). Selecting a branch functionality re-renders the whole
   * parameter table; without this the branch's filter box would be reset to empty each time.
   */
  private readonly branchQueries = new Map<string, string>();

  constructor(config: TEditorCfg<IFunctionalityConfigDescriptor>) {
    super(config, "", "text");
    this.selected = parseCsv(selectedProperty(FUNCS_PROPERTY));
    this.elementRef = selectedProperty(ELEMENT_PROPERTY);

    this.root = document.createElement("div");
    this.root.className = "codbi-func-config";
    this.root.style.cssText = "display:flex;flex-direction:column;gap:10px;";

    // #region 1. Functionality picker (list with an INLINE filter + checkboxes). The "+" button that
    // used to sit in the header was removed as useless: the checkbox list below adds/removes
    // functionalities directly.
    const funcSection = document.createElement("div");
    funcSection.className = "codbi-func-config__section";
    // The list label sits ABOVE the checkbox list (block level, left aligned, bold).
    const funcTitle = document.createElement("strong");
    funcTitle.className = "codbi-func-config__title";
    funcTitle.textContent = i18n("designer.widget.functionality.funcs");
    // The listing box CONTAINS the filter input (top) and the option rows below it.
    this.funcList = document.createElement("div");
    this.funcList.className = "codbi-func-config__funclist";
    this.funcList.style.cssText =
      "max-height:220px;overflow:auto;border:1px solid #d0d5dd;border-radius:4px;padding:4px;";
    const funcFilter = document.createElement("input");
    funcFilter.type = "text";
    funcFilter.className = "codbi-func-config__filter";
    funcFilter.placeholder = i18n("designer.widget.functionality.filterFuncs");
    funcFilter.value = this.funcQuery;
    funcFilter.style.cssText = "width:100%;box-sizing:border-box;margin:0 0 4px;";
    funcFilter.addEventListener("input", () => {
      this.funcQuery = funcFilter.value;
      this.renderFunctionalityList();
    });
    this.funcFilter = funcFilter;
    this.funcOptions = document.createElement("div");
    this.funcList.append(funcFilter, this.funcOptions);
    funcSection.append(funcTitle, this.funcList);
    // #endregion 1. Functionality picker.

    // #region 2. Contained element TYPE selector (a new element of the chosen type is created).
    const elemSection = document.createElement("div");
    elemSection.className = "codbi-func-config__section";
    const elemTitle = document.createElement("strong");
    elemTitle.className = "codbi-func-config__title";
    elemTitle.textContent = i18n("designer.widget.functionality.element");
    const elemSelect = document.createElement("select");
    elemSelect.className = "codbi-func-config__element";
    elemSelect.style.cssText = "width:100%;";
    elemSelect.addEventListener("change", () => {
      this.elementRef = elemSelect.value;
      Callbacks["set-property"].fire(this.config.property, this.elementRef, this);
      // Create a new element of the chosen TYPE inside the widget (removing the former one).
      void syncSelectedFunctionalityChild(this.elementRef).then(() => {
        this.renderParams();
        // Tag the freshly materialized child with the currently selected functionalities so the
        // CONTAINED element carries `data-cb-func` even when the user never toggles a functionality
        // afterwards (the attribute never lives on the widget itself).
        const child = containedElementItem();
        if (child) {
          setItemAttributeValue(child as never, CB_FUNC_ATTRIBUTE, this.selected.join(","));
        }
      });
    });
    elemSection.append(elemTitle, elemSelect);
    this.elementSelect = elemSelect;
    // #endregion 2. Contained element TYPE selector.

    // #region 3. Parameter table.
    const paramSection = document.createElement("div");
    paramSection.className = "codbi-func-config__section";
    const paramTitle = document.createElement("strong");
    paramTitle.className = "codbi-func-config__title";
    paramTitle.textContent = i18n("designer.widget.functionality.parameters");
    this.paramsHost = document.createElement("div");
    this.paramsHost.className = "codbi-func-config__params";
    paramSection.append(paramTitle, this.paramsHost);
    // #endregion 3. Parameter table.

    this.root.append(funcSection, elemSection, paramSection);
    // Re-render the type selector as soon as the installed widget types arrive.
    widgetTypeListeners.add(() => this.renderElementOptions());
    this.renderFunctionalityList();
    this.renderElementOptions();
    this.renderParams();
  }

  private readonly elementSelect: HTMLSelectElement;
  /** The inline filter input of the functionality listing. */
  private readonly funcFilter: HTMLInputElement;
  /** The container holding the (filtered) functionality option rows (inside {@link funcList}). */
  private readonly funcOptions: HTMLDivElement;

  /** See {@link Editors.BaseEditor }'s **getElement**. */
  public override getElement(): JQuery {
    return $(this.root);
  }

  /** See {@link Editors.BaseEditor }'s **setValue**. Refreshes the state when FORMCYCLE (re)assigns the value. */
  public override setValue(data: unknown): void {
    this.elementRef = data != null ? String(data) : "";
    this.selected = parseCsv(selectedProperty(FUNCS_PROPERTY));
    this.renderFunctionalityList();
    this.renderElementOptions();
    this.renderParams();
  }

  /** See {@link Editors.BaseEditor }'s **getValue**. */
  public override getValue(): string {
    return this.elementRef;
  }

  /** Persists the current functionality selection into the widget's `funcs` property (as a CSV). */
  private persistFunctionalities(): void {
    const csv = this.selected.join(",");
    Callbacks["set-property"].fire(FUNCS_PROPERTY, csv, this);
    // Mirror the selected functionality ids onto the CONTAINED element as the `data-cb-func`
    // attribute so the CodBi runtime and the designer preview see them even when the user only
    // toggles a functionality without touching a parameter. The attribute must live ONLY on the
    // CONTAINED element (a real form control) — never on the Functionality widget itself, which is
    // a container <div> the runtime would wrongly try to apply textarea-only functionalities (e.g.
    // an HTML.Input.TinyMCE tagged on the widget would be invalid). If no contained element exists
    // yet, nothing is tagged here; the new child is tagged when it materializes (see the element
    // type selector).
    const child = containedElementItem();
    if (child) {
      setItemAttributeValue(child as never, CB_FUNC_ATTRIBUTE, csv);
    }
    // The available element types may have changed ⇒ re-filter the element selector and params.
    this.renderElementOptions();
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
    this.persistFunctionalities();
    this.renderFunctionalityList();
  }

  /** Renders the (filtered) functionality option list with a checkbox per available functionality. */
  private renderFunctionalityList(): void {
    const query = this.funcQuery.trim().toLowerCase();
    const available = listFunctionalities();
    const fragment = document.createDocumentFragment();
    let shown = 0;
    for (const id of available) {
      const isSelected = this.selected.includes(id.toLowerCase());
      // When filtering, keep matches; without a query, always show selected entries plus everything
      // (so the user can browse). Selected entries are never hidden by a filter mismatch.
      const matches = query.length === 0 || id.toLowerCase().includes(query) || isSelected;
      if (!matches) {
        continue;
      }
      shown += 1;
      const row = document.createElement("label");
      row.style.cssText = "display:flex;align-items:center;gap:6px;padding:2px 4px;cursor:pointer;";
      const checkbox = document.createElement("input");
      checkbox.type = "checkbox";
      checkbox.value = id;
      checkbox.checked = isSelected;
      checkbox.addEventListener("change", () => this.toggleFunctionality(id, checkbox.checked));
      const text = document.createElement("span");
      text.textContent = id;
      row.append(checkbox, text);
      fragment.appendChild(row);
    }
    if (shown === 0) {
      const empty = document.createElement("div");
      empty.style.cssText = "padding:4px;color:#6b7280;";
      empty.textContent = i18n("designer.widget.functionality.noResults");
      fragment.appendChild(empty);
    }
    this.funcOptions.replaceChildren(fragment);
  }

  /** Renders the contained-element TYPE `<select>`, filtered by the union of the allowed types. */
  private renderElementOptions(): void {
    const allowed = allowedFormElementsFor(this.selected);
    const options = listFormElementTypes().filter(
      (option) => allowed.size === 0 || allowed.has(option.className.toLowerCase()),
    );
    const fragment = document.createDocumentFragment();
    const empty = document.createElement("option");
    empty.value = "";
    empty.textContent = i18n("designer.widget.functionality.filter");
    fragment.appendChild(empty);
    for (const option of options) {
      const opt = document.createElement("option");
      opt.value = option.value;
      opt.textContent = option.text;
      fragment.appendChild(opt);
    }
    this.elementSelect.replaceChildren(fragment);
    this.elementSelect.value = this.elementRef;
  }

  /** Renders the parameter table (and the TRUE/FALSE branch editors) of every selected functionality. */
  private renderParams(): void {
    const fragment = document.createDocumentFragment();
    let any = false;
    for (const id of this.selected) {
      const params = functionalityParameters(id);
      const types = functionalityParameterTypes(id);
      const branches = functionalityBranches(id);
      const names = Object.keys(params);
      // A functionality may declare NO own parameters but BRANCHES (e.g. a conditional whose whole
      // configuration lives in its `_T_`/`_F_` branches), so it must still render a group.
      if (names.length === 0 && branches.length === 0) {
        continue;
      }
      any = true;
      const header = document.createElement("div");
      // `cursor:default` keeps the group header from showing the text-selection caret the surrounding
      // editor/label styling would otherwise apply (the header is not editable).
      header.style.cssText = "font-weight:600;margin:6px 0 2px;cursor:default;";
      header.textContent = id;
      // Hovering the group header shows the functionality's short description (localized), analogous to
      // the per-parameter rows' description tooltips.
      const summary = functionalitySummary(id);
      if (summary) {
        header.title = summary;
      }
      fragment.appendChild(header);
      for (const name of names) {
        try {
          fragment.appendChild(this.buildParamRow(name, params[name], findParameterSpec(types, name), "", id));
        } catch (x) {
          console.error("[CodBi] Functionality: could not render parameter", id, name, x);
        }
      }
      // The conditional TRUE/FALSE branches of the functionality (e.g. OnLoad.Conditional): each one is
      // an ordinary functionality picker plus the parameter rows of the picked functionality, stored as
      // `data-cb-_T_*` / `data-cb-_F_*` attributes of the contained element.
      for (const branch of branches) {
        try {
          fragment.appendChild(this.buildBranchSection(id, branch));
        } catch (x) {
          console.error("[CodBi] Functionality: could not render branch", id, branch.key, x);
        }
      }
    }
    if (!any) {
      const none = document.createElement("div");
      none.style.cssText = "color:#6b7280;";
      none.textContent = i18n("designer.widget.functionality.noParams");
      fragment.appendChild(none);
    }
    this.paramsHost.replaceChildren(fragment);
  }

  /**
   * Builds the editor of ONE conditional branch (`_T_` / `_F_`) of a functionality: a selector naming
   * the functionality that runs in that branch plus the value rows of ITS parameters. The values are
   * written as prefixed attributes (`data-cb-_T_<param>`), exactly what the conditional reads at
   * runtime; `data-cb-_T_func` names the branch functionality itself.
   *
   * @param ownerId The functionality declaring the branch (never offered as a branch functionality,
   *                which would make it run itself).
   * @param branch  The resolved branch (prefix + localized label/description). */
  private buildBranchSection(ownerId: string, branch: IFunctionalityBranch): HTMLElement {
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
    const selectedId = this.currentAttributeValue(branchFuncAttribute(branch.prefix));
    const queryKey = branchQueryKey(ownerId, branch.prefix);
    section.append(
      header,
      buildBranchFunctionalityPicker({
        document: window.document,
        ownerId,
        branch,
        selectedId,
        query: this.branchQueries.get(queryKey) ?? "",
        noneLabel: i18n("designer.widget.functionality.branchNone"),
        filterPlaceholder: i18n("designer.widget.functionality.filterFuncs"),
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
      hint.textContent = i18n("designer.widget.functionality.branchHint");
      section.appendChild(hint);
      return section;
    }
    const params = functionalityParameters(selectedId);
    const types = functionalityParameterTypes(selectedId);
    for (const name of Object.keys(params)) {
      try {
        section.appendChild(
          this.buildParamRow(name, params[name], findParameterSpec(types, name), branch.prefix, selectedId),
        );
      } catch (x) {
        console.error("[CodBi] Functionality: could not render branch parameter", ownerId, branch.key, name, x);
      }
    }
    return section;
  }

  /**
   * Persists the functionality chosen for one branch: writes `data-cb-<prefix>func` onto the contained
   * element, drops the attributes of the FORMER branch functionality (unless the new one declares the
   * same parameter) and re-renders the parameter table so the new branch's rows appear immediately.
   */
  private changeBranchFunctionality(prefix: string, nextId: string): void {
    const attrName = branchFuncAttribute(prefix);
    const child = containedElementItem();
    if (child) {
      const previousId = currentAttributeValueForItem(child as IItemLike | undefined, attrName);
      for (const stale of branchParamsToRemove(prefix, previousId, nextId)) {
        removeFuncAttributeQuiet(child as never, stale);
      }
      if (nextId === "") {
        removeFuncAttributeQuiet(child as never, attrName);
      } else {
        setItemAttributeValue(child as never, attrName, nextId);
      }
    }
    this.renderParams();
  }

  /**
   * Builds one parameter row: name + (checkbox | text input) + EP button.
   *
   * @param attributePrefix The branch marker stored in front of the parameter name (`_T_` / `_F_` for a
   *                        conditional branch, `""` for the regular parameters of the functionality).
   * @param funcLabel       The functionality the parameter belongs to — shown in the ALT+X dialog header. */
  private buildParamRow(
    name: string,
    description: string,
    spec?: IFunctionalityParameterSpec,
    attributePrefix = "",
    funcLabel = "",
  ): HTMLElement {
    const row = document.createElement("div");
    row.style.cssText = "display:flex;align-items:center;gap:6px;margin:2px 0;";

    const label = document.createElement("label");
    label.style.cssText = "flex:1;";
    label.title = localizedParameterDescription(spec) || parameterLabel(description);
    label.textContent = name;

    // The parameter key is stored BARE (e.g. `Unit`), but it lives in the contained element's config
    // attribute table as `data-cb-<key>` (e.g. `data-cb-Unit`) — or, for a conditional branch, as
    // `data-cb-<branch-prefix><key>` (e.g. `data-cb-_T_Name`). Both the read and the write below must
    // use the FULL prefixed attribute name so the value lands in (and is read from) the persisted
    // attribute, otherwise the config panel and the badge/runtime would target different attributes.
    const attrName = `data-cb-${attributePrefix}${name}`;
    const currentValue = this.currentAttributeValue(attrName);
    // The structured type wins; the legacy `{Type}`-in-description hint stays as a fallback.
    const type = spec?.type ?? parameterType(description);

    // The value cell can flip between a checkbox (boolean) and a text input (any/string). The
    // current implementation always creates the text input first when the value is not a plain
    // boolean literal, and a checkbox otherwise; the flip is applied on demand below.
    const cell = document.createElement("span");
    cell.style.cssText = "display:flex;align-items:center;gap:4px;flex:1;";

    let textInput: HTMLInputElement | undefined;
    let checkbox: HTMLInputElement | undefined;
    let select: HTMLSelectElement | undefined;
    let csvStack: HTMLSpanElement | undefined;
    let csvButton: HTMLButtonElement | undefined;
    let csvSummary: HTMLSpanElement | undefined;
    // Mutable holder so the launcher's summary and the re-opened grid always see the latest value.
    const csvState = { value: currentValue };

    // Writes a parameter (and the FUNC attribute) into the CONTAINED element's config attribute
    // table. The attributes live ONLY on the contained element (a real form control), never on the
    // Functionality widget itself — writing them to the container <div> would be invalid and the
    // runtime/preview must never see them there. If no contained element exists yet, the value is
    // not persisted (there is no valid node to carry it); it reapplies once a child materializes.
    const write = (value: string): void => {
      const child = containedElementItem();
      if (child) {
        // Uses the FULL `data-cb-<key>` attribute name (see `attrName` above) so it matches the
        // persisted attribute table entry.
        setItemAttributeValue(child as never, attrName, value);
        // Only a REGULAR parameter re-asserts the functionality tag. A branch parameter must not touch
        // `data-cb-func` — the branch functionality is named by its own `data-cb-<prefix>func`.
        if (attributePrefix === "") {
          setItemAttributeValue(child as never, CB_FUNC_ATTRIBUTE, this.selected.join(","));
        }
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
        textInput.type = type === "integer" || type === "number" ? "number" : "text";
        if (type === "integer") {
          textInput.step = "1";
        } else if (type === "number") {
          textInput.step = "any";
        }
        textInput.className = "codbi-func-config__value";
        textInput.style.flex = "1";
        // The ALT+X large value editor navigates the parameter fields in their VISUAL order, so every
        // text input remembers the functionality and the parameter it edits (see ParameterValueEditor).
        textInput.setAttribute(VALUE_EDITOR_PARAM_ATTRIBUTE, name);
        textInput.setAttribute(VALUE_EDITOR_FUNC_ATTRIBUTE, funcLabel);
        // Hovering the value field shows its WHOLE content (the visible part of a narrow input is only
        // a fraction of a long value) plus the two shortcuts it supports (ALT+X / ALT+E).
        textInput.title = valueFieldTitle(name, value);
        textInput.addEventListener("change", () => {
          const next = textInput?.value ?? "";
          write(next);
          // The tooltip always carries the WHOLE (current) value, not the one from the last render.
          if (textInput) {
            textInput.title = valueFieldTitle(name, next);
          }
          // If the text is emptied (e.g. all characters removed), revert to the ORIGINAL control —
          // the checkbox for a boolean, the select for an enum, the CSV grid-editor for a csv param.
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
      checkbox.checked = currentValue === "true" || currentValue === "1";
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
        select.className = "codbi-func-config__value";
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

    /** Whether this parameter is a `csv` (grid-edited) parameter. */
    const isCsvParam = (): boolean => type === "csv";

    /** Whether this parameter is a CSS parameter (edited in the CSS editor popup). */
    const isCssParam = (): boolean => type === "css" || type === "selector";

    // Restores the ORIGINAL control for a parameter type that was temporarily switched to a text
    // input: a boolean back to its checkbox, an enum back to its select, a CSV back to the grid
    // editor button. Pure string parameters have no other control and simply stay a text input.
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

    // The CSV launcher: a compact "⧉ Edit" button plus a summary line of the current element count.
    // Clicking it opens the grid editor popup (see {@link openCsvGridEditor}). A small "⨯" clears the
    // CSV entirely. The EP button on the right keeps working so the value can also be hand-typed.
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
                anchor: this.root,
                parameterName: name,
                value: csvState.value,
                spec,
                onApply,
              });
            } else {
              openCsvGridEditor({
                document: window.document,
                anchor: this.root,
                value: csvState.value,
                spec,
                onApply,
              });
            }
          } catch (err) {
            // The popup could not open (e.g. no document) — fall back to plain text editing.
            console.error("[CodBi] Functionality: could not open the parameter editor", err);
            showText(csvState.value);
          }
        });
        csvStack.appendChild(csvButton);
        // Hover shows a tooltip of the current parameter value (re-rendered on every mouseenter from
        // the live csvState). A simple static title stays as a native fallback.
        csvButton.title = isCssParam() ? `Edit ${name} (CSS editor)` : `Edit ${name} (tabular CSV editor)`;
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

    /** Computes the short human-readable summary of the value (CSV counts / CSS summary). */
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

    const isBooleanParam = (): boolean => type === "boolean";

    // The EP button opens the flat EP listing + the EP builder; on a boolean it first flips to text.
    const epButton = document.createElement("button");
    epButton.type = "button";
    epButton.className = "codbi-func-config__ep";
    // The tooltip also names the ALT+E shortcut (same wording as the value field's own hint), so
    // hovering the "ƒ" button reveals that pressing ALT+E opens the EP builder for this parameter.
    epButton.title = `${name} — ${i18n("designer.widget.functionality.altE")}`;
    epButton.textContent = "ƒ";
    epButton.style.cssText = "min-width:24px;";
    epButton.addEventListener("click", () => {
      // Triggering the builder on a checkbox (or CSV grid editor) converts it into a text input (per
      // spec), so the composed EP placeholder can be shown and edited as a string.
      showText(currentValue);
      if (textInput) {
        // on applied: revert if nothing was generated; on cancel (no EP picked): always restore the
        // original boolean/enum/csv control instead of leaving a dead text input behind.
        this.openBuilder(textInput, write, revertIfEmpty, revertToOriginal);
      }
    });
    // The EP button must already be a child of the cell before showText/showCheckbox insert the
    // value control BEFORE it (otherwise insertBefore throws).
    cell.appendChild(epButton);

    if (
      isBooleanParam() &&
      (currentValue === "" ||
        currentValue === "true" ||
        currentValue === "false" ||
        currentValue === "1" ||
        currentValue === "0")
    ) {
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
          // on applied: revert if nothing was generated; on cancel (no EP picked): always restore the
          // original boolean/enum/csv control instead of leaving a dead text input behind.
          if (value.trim() !== "") {
            onApplied?.();
          } else {
            onCancel?.();
          }
        },
      });
    } catch (x) {
      console.error("[CodBi] Functionality: could not open the EP builder", x);
    }
  }

  /** Reads the current value of one `data-cb-*` attribute from the selected item. */
  private currentAttributeValue(name: string): string {
    try {
      // Prefer the CONTAINED element (its attribute table is the one the user sees); fall back to
      // the selected widget when no contained element exists yet.
      const child = containedElementItem() as
        | { getPersist?(): { properties?: Record<string, unknown> } | undefined }
        | undefined;
      const item =
        child ?? ((instance() as unknown as IDesignerLike)?.getSelectedMasterItem?.() as IItemLike | undefined);
      const props = item?.getPersist?.()?.properties as
        | { attributes?: Array<{ text?: string; value?: string }> }
        | undefined;
      const attrs = props?.attributes;
      if (Array.isArray(attrs)) {
        const wanted = name.toLowerCase();
        const found = attrs.find(
          (entry) =>
            String(entry?.text ?? "")
              .trim()
              .toLowerCase() === wanted,
        );
        if (found) {
          return String(found.value ?? "");
        }
      }
    } catch {
      /* ignore */
    }
    return "";
  }
}

/**
 * Registers the Functionality widget's designer UI: a dedicated category and the composite
 * configurator bound to the widget's `element` property. The `funcs` / `*_name` properties are
 * persisted by the configurator (via `set-property`) and need no visual editor of their own.
 */
export function registerCustomFunctionalityProperties(): void {
  try {
    // Publishes the CodBi logo URL so the panel CSS can paint the CodBi watermark (`--codbi-logo-url`).
    ensureCodbiBranding();

    // Fetch the installed widget types once (merged into the contained-element type selector).
    fetchInstalledWidgetTypes();

    registerCustomCategory(
      { id: FUNCTIONALITY_CATEGORY_ID, label: i18n("designer.widget.functionality.label") },
      (items) => items.length,
    );

    registerLocalizableProperty(ELEMENT_PROPERTY);
    registerLocalizableProperty(FUNCS_PROPERTY);

    try {
      registerCustomEditor(FunctionalityConfigType, FunctionalityConfigEditor);
    } catch (x) {
      console.error("[CodBi] Failed to register the Functionality config editor", x);
    }

    registerCustomProperty({
      editor: FunctionalityConfigType,
      cat: FUNCTIONALITY_CATEGORY_ID,
      property: ELEMENT_PROPERTY,
      label: i18n("designer.widget.functionality.element"),
    } satisfies IFunctionalityConfigDescriptor);
  } catch (x) {
    // Never let the Functionality registration abort the other CodBi designer registrations.
    console.error("[CodBi] Failed to register the Functionality widget's designer properties", x);
  }
}
