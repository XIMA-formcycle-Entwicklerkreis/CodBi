import { getJQuery, type IXUtilOnAddRowData, type IXUtilOnBeforeDeleteRowData } from "@de-xima/fc-form-renderer";
import { CodBiLogo } from "./Logo";
// #region XDBC
import { DBC } from "xdbc/src/DBC";
import { DEFINED } from "xdbc/src/DBC/DEFINED";
// #endregion XDBC
import {
  type IFormElementRequirement,
  normalizeSupportedFormelementtype,
  supportedFormelementtypeOf,
  type TSupportedFormelementtypeSpec,
} from "codbi-common";

/** The datatypes an **E**lement **P**laceholder parameter or result may assume. "any" is the
 *  deliberate fallback — a parameter value may itself be produced by another EP and is therefore
 *  often not statically known. */
export type EPValueType = "string" | "number" | "boolean" | "array" | "object" | "date" | "any";
/** Describes one positional parameter of an **E**lement **P**laceholder. */
export interface EPParamSpec {
  /** The 1-based position of this parameter within the EP's parameter array. */
  index: number;
  /** An optional human readable label (e.g. "array" or "path"). */
  name?: string;
  /** The datatype hint of the parameter (defaults to "any"). */
  type: EPValueType;
  /** Whether the parameter may be omitted. */
  optional?: boolean;
  /** Whether further trailing parameters may follow (e.g. OpenPLZ's "up to four more params"). */
  variadic?: boolean;
  /**
   * Known, valid literal values of this parameter (e.g. the directory properties the BayVIS EPs
   * accept). The designer's EP builder offers them as suggestions while still allowing free input.
   */
  options?: Array<string>;
  /** A short human readable description. */
  description?: string;
}
/** The signature of an **E**lement **P**laceholder as accepted by {@link CodbiGlobal.describeEP }. */
export interface EPSignatureInput {
  /** The ordered parameter specifications. */
  params: Array<EPParamSpec>;
  /** An optional datatype hint for the EP's result. */
  returnType?: EPValueType;
}
/** A fully resolved **E**lement **P**laceholder signature. */
export interface EPSignature {
  /** The ordered parameter specifications. */
  params: Array<EPParamSpec>;
  /** The datatype hint for the EP's result (defaults to "any"). */
  returnType?: EPValueType;
  /** Where the signature originated from. */
  source: "tsdoc" | "manager" | "runtime" | "heuristic";
}
/**
 * Describes which FORMCYCLE form-element types (widget class names, e.g. `XFieldSet`) a **CodBi
 * Functionality** may be applied to.
 *
 * A functionality with **no** metadata (empty list / never described) is treated as applicable to
 * **any** element — the resolver is deliberately fail-open, exactly like the EP signature resolver.
 */
export interface FunctionalityMetaInput {
  /**
   * The widget class names this functionality is intended for (e.g. `["XFieldSet", "XContainer"]`).
   * An empty array means "any element". Kept for back-compat; derived from
   * `supportedFormelementtypes` when that is provided. */
  formElements?: Array<string>;
  /**
   * The `@SupportedFormelementtype` spec: the supported widget classes plus optional per-type property
   * constraints (e.g. only an `XTextField` whose `datatype` is `dateDE`). */
  supportedFormelementtypes?: TSupportedFormelementtypeSpec;
}
/** A fully resolved **CodBi Functionality** metadata record. */
export interface FunctionalityMeta {
  /** The widget class names this functionality is intended for (empty = any). */
  formElements: Array<string>;
  /** The rich requirements (types + per-type property constraints); empty/absent = any element. */
  requirements?: IFormElementRequirement[];
  /** Where the metadata originated from. */
  source: "tsdoc" | "manager" | "runtime" | "heuristic" | "decorator";
}
/**
 * The global codbi object, available via `window.codbi`. Should only be used
 * when it is absolutely necessary to expose symbols externally. Use ESM imports
 * otherwise. */
export interface CodbiGlobal {
  /** Stores the base URL e.g. "https://localhost/xima-formcycle". */
  baseURL: string;
  /** See {@link CodBi.configTemplate }. */
  configTemplate: ConfigTemplate | undefined;
  /** See {@link CodBi.checkAttributes }. */
  checkAttributes: () => Promise<boolean>;
  /** See {@link CodBi.resolveFieldPlaceholders }. */
  resolveFieldPlaceholders(value: string, reference?: Element | null): string;
  /** See {@link CodBi.registerFunctionality }. */
  // biome-ignore lint/suspicious/noExplicitAny: Needed 'cause there is no way to restrict what future **E**lement **P**laceholder may acquire.
  registerFunctionality(id: string, init: (toLoad: any, toProcess: Element) => any): boolean;
  /** See {@link CodBi.describeFunctionality }. */
  describeFunctionality(id: string, meta: FunctionalityMetaInput): void;
  /** See {@link CodBi.resolveFunctionalityMeta }. */
  resolveFunctionalityMeta(id: string): FunctionalityMeta | undefined;
  /** Stores the **CodBi Functionality** metadata resolved so far (id → meta). */
  availableFunctionalityMeta: { [k: string]: FunctionalityMeta };
  /** See {@link CodBi.extendFunctionality }. */
  extendFunctionality(
    id: string,
    // biome-ignore lint/suspicious/noExplicitAny: Needed 'cause there is no way to restrict what future **E**lement **P**laceholder may acquire.
    init: (toLoad: any, toProcess: Element, original: (toLoad: any, toProcess: Element) => any) => any,
  ): boolean;
  /** See {@link CodBi.registerEP }. */
  registerEP(
    id: string,
    generator: (params: Array<string>) => Array<unknown> | Promise<Array<unknown>> | unknown | Promise<unknown>,
  ): boolean;
  /** See {@link CodBi.extendEP }. */
  extendEP(
    id: string,
    generator: (
      params: Array<string>,
      original: (params: Array<string>) => Array<unknown> | Promise<Array<unknown>> | unknown | Promise<unknown>,
    ) => Array<unknown> | Promise<Array<unknown>> | unknown | Promise<unknown>,
  ): boolean;
  /** See {@link CodBi.describeEP }. */
  describeEP(id: string, signature: EPSignatureInput): void;
  /** See {@link CodBi.resolveEPSignature }. */
  resolveEPSignature(id: string): EPSignature | undefined;
  /** Stores the **E**lement **P**laceholder signatures resolved so far (id → signature). */
  availableEPSignatures: { [k: string]: EPSignature };
  /** See {@link CodBi.reportError }. */
  reportError(message: string): undefined;
  /** See {@link CodBi.loadConfig }. */
  loadConfig(toLoad: { [key: string]: unknown }): void;
  /** See {@link CodBi.loadConfigs }. */
  loadConfigs(toLoad: Array<{ targets: string; [key: string]: unknown }>): void;
  /** Handles the loading of all **n**on **native** CodBi Standard-**C**onfigurations that're not native ones.*/
  nncHandler(toHandle: string): void;
  /** States whether {@link CodbiGlobal.checkAttributes } shall be invoked automatically or not. */
  autoCheckAttributes: boolean;
  /** States whether the initial form-ready event has already fired. */
  formReady: boolean;
  /**
   * Injects the **CodBi-Loading-Animation** after the given {@link destination }, only
   * if there is no animation present yet.
   *
   * @param destination The {@link Element } that shall precede the **Animation**. */
  injectLoadingAnim(destination: Element): void;
  /**
   * Removes the **CodBi-Loading-Animation** that was inserted via
   * {@link CodbiGlobal.injectLoadingAnimfrom the given {@link toRemoveFrom }.
   *
   * @param toRemoveFrom The {@link Element } all CSS-Class-**cCodBiLoader** shall be
   *                     removed from. */
  removeLoaderAnim(toRemoveFrom: Element): void;
  /**
   * Logs the provided {@link message} using the specified {@link level}.
   *
   * @param level   The log level to use ("INFO", "WARNING", "ERROR").
   * @param message The message to log.
   * @param adjunct An adjunct string to provide additional context or information.
   *                Will be placed after a slash in the log header ([[ CodBi / <adjunct> ] ... ]).
   */
  log(level: "INFO" | "WARNING" | "ERROR", message: string, adjunct?: string): void;
  /**
   * Submission trigger callbacks invoked by the HTML.Panel functionality.
   * Set these to run custom logic when a form submission is determined valid or invalid.
   */
  triggers: {
    validSubmission: (() => void) | null;
    invalidSubmission: (() => void) | null;
  };
}
/** Defines a contract for objects representing a **CodBi-Configuration**. */
export interface CodbiSettings {
  /** The configuration regarding **Matomo**-Tracking. */
  Matomo: {
    /** The SiteID for tracking. */
    SiteID: string;
    /** The URL to report to. */
    URL: string;
  };
  /** The configuration regarding **LDAP**. */
  LDAP: {
    /** The URL to the Formcycle-LDAP-Query to use by default (frontend server). */
    URL?: string;
    /** The URL to the Formcycle-LDAP-Query to use when accessed via the backend server. */
    URL_BACKEND?: string;
  };
  /** The configuration regarding **OpenPLZ**. */
  OpenPLZ: {
    /** The URL to the Formcycle-OpenPLZ-Query to use by default. */
    URL: string;
  };
  /** Global variables reflected from plugin properties prefixed with `GV_` (key is the part after the prefix). */
  gv: Record<string, string>;
  /**
   * GLOBALLY disables the CodBi loading animation for every form/element. Reflects the plugin
   * property `DISABLE_LOADER`. More specific overrides (the form's CodBi panel switch and the
   * per-element switch) take precedence (see {@link loaderDisabledFor}).
   */
  disableLoader?: boolean;
  /**
   * Disables the CodBi loading animation for ALL CodBi elements of the form this page renders.
   * Written by the render callback from the form's CodBi panel switch; overrides the global
   * `disableLoader`, but is itself overridden by a per-element `data-cb-LOADER="none"`.
   */
  disableFormLoader?: boolean;
}

/**
 * Resolves the correct LDAP URL from plugin settings based on the browser's current domain.
 *
 * Compares `window.location.hostname` against the hostnames of `LDAP.URL` and `LDAP.URL_BACKEND`.
 * Returns whichever URL shares the same domain as the browser, or falls back to whichever is available.
 *
 * @returns The resolved LDAP URL, or `undefined` if neither is configured.
 */
export function resolveLdapUrl(): string | undefined {
  const ldap = window.codbiSettings?.LDAP;
  if (!ldap) {
    return undefined;
  }

  const frontendUrl = ldap.URL && ldap.URL !== "null" ? ldap.URL : undefined;
  const backendUrl = ldap.URL_BACKEND && ldap.URL_BACKEND !== "null" ? ldap.URL_BACKEND : undefined;

  if (!frontendUrl && !backendUrl) {
    return undefined;
  }
  if (!frontendUrl) {
    return backendUrl;
  }
  if (!backendUrl) {
    return frontendUrl;
  }

  const browserHostname = window.location.hostname;

  try {
    const frontendHostname = new URL(frontendUrl).hostname;
    if (frontendHostname === browserHostname) {
      return frontendUrl;
    }
  } catch {
    /* invalid URL, skip */
  }

  try {
    const backendHostname = new URL(backendUrl).hostname;
    if (backendHostname === browserHostname) {
      return backendUrl;
    }
  } catch {
    /* invalid URL, skip */
  }

  // Neither matched exactly — default to frontend URL.
  return frontendUrl;
}

/**
 * The configuration template for the form, as configured by the user in the
 * form designer. */
export interface ConfigTemplate {
  /** The technical name of this template. */
  readonly name: string;
}
/** Augmenting global space. */
declare global {
  /**
   * Augmenting the global {@link Window } to contain also a reference to an {@link object } implementing
   * the {@link CodbiGlobal }-Interface. */
  interface Window {
    /**
     * The global codbi object, available via `window.codbi`. Should only be
     * used when it is absolutely necessary to expose symbols externally.
     * Use ESM imports otherwise. */
    codbi: CodbiGlobal;
    /** The current {@link CodbiSettings }. */
    codbiSettings: CodbiSettings;
  }
}
/**
 * Keys of a `loadConfig()` object that are standard-configuration **metadata** rather than CodBi
 * parameters. They are consumed by code-generation / designer tooling (e.g. to publish
 * `supportedFormelementtypes` into the matching `.json`) and must be ignored when the runtime
 * builds `data-cb-*` attributes or resolves element placeholders.
 */
function isStandardConfigMetadataKey(key: string): boolean {
  return key === "supportedFormelementtypes";
}
/**
 * Sentinel used to park an escaped field-reference opener (`°<[`) while `<[...]>` references are
 * resolved. It never matches the reference or placeholder patterns, so escaped openers survive a
 * resolution pass untouched.
 */
const ESCAPED_FIELD_REFERENCE = "\u0000FIELD_REFERENCE_OPEN";
/**
 * Path segments that must never be traversed by a `<[field::path]>` reference — they would reach the
 * JavaScript prototype chain instead of field data.
 */
const FORBIDDEN_FIELD_PATH_SEGMENTS: ReadonlySet<string> = new Set(["__proto__", "prototype", "constructor"]);
/**
 * DOM properties a `<[field::property]>` reference may read. Restricting the set keeps a reference
 * from reaching functions, owners or other internals of the element.
 */
const DOM_FIELD_PATH_PROPERTIES: ReadonlySet<string> = new Set([
  "checked",
  "className",
  "cols",
  "disabled",
  "hidden",
  "href",
  "id",
  "innerHTML",
  "innerText",
  "maxLength",
  "multiple",
  "name",
  "outerHTML",
  "placeholder",
  "readOnly",
  "rows",
  "selectedIndex",
  "src",
  "tagName",
  "textContent",
  "title",
  "type",
  "value",
]);
/** Implements the management functionality. */
export class CodBi implements CodbiGlobal {
  /**
   * Upper bound for resolving ONE functionality's parameters (element placeholders included).
   *
   * The resolution waits for every referenced placeholder; a placeholder whose own request never
   * settles (a hanging `fetch`, an unresolvable nested placeholder) used to keep the CodBi loading
   * animation over the tagged field forever (reported). After this window the loader is removed and
   * the condition is logged.
   */
  private static readonly EP_RESOLUTION_TIMEOUT_MS = 20_000;
  /**
   * Safely loads and executes code returned by the CodBi_LocalAPIDoc as an ES module.
   * This avoids direct eval and reduces bundler warnings.
   *
   * A failing import is reported WITH context: the stored value is a whole JavaScript file, and a
   * transport that flattened it (e.g. by dropping its line breaks) made every `//` comment swallow the
   * rest of the file — which surfaced only as a bare `SyntaxError: Unexpected end of input` and looked
   * like a broken generated functionality instead of a broken transport.
   *
   * @param rawCode The stored code as returned by the API-doc's `Code` action.
   */
  /**
   * The registered **E**lement **P**laceholder generator for [id] (case-insensitive), or `undefined`
   * when nothing callable is registered under it.
   *
   * Reported live: applying a standard configuration whose parameter referenced a local EP threw
   * `TypeError: this.availableEPs[…] is not a function` — the EP's stored code had been imported, but
   * it did not register that id (empty or renamed `registerEP` call), so the direct call dereferenced
   * `undefined` and aborted the WHOLE configuration. Callers use this helper and keep the raw value.
   */
  private registeredEP(
    id: string,
  ): ((params: Array<string>) => Array<unknown> | Promise<Array<unknown>> | unknown | Promise<unknown>) | undefined {
    const fn = this.availableEPs[id.toLowerCase()];
    return typeof fn === "function" ? fn : undefined;
  }

  /** Reports that a loaded EP code did not register the placeholder it was fetched for. */
  private reportUnregisteredEP(id: string): void {
    this.reportInfo(
      `Element-Placeholder (${id}) was loaded but did not register itself — check its stored code ` +
        `(exactly one registerEP('${id}', …) call). The parameter keeps its raw value.`,
    );
  }

  private async importRemoteModule(rawCode: string): Promise<void> {
    const code = rawCode.replace(/<\|>/g, '"');
    const blob = new Blob([code], { type: "text/javascript" });
    const url = URL.createObjectURL(blob);

    try {
      await import(url);
    } catch (error) {
      const flattened = !code.includes("\n") && code.includes("//");
      const hint = flattened
        ? " The code arrived as ONE line although it contains `//` comments — its line breaks were lost on the way, so everything after the first comment is gone. Check that the API-doc returns the code unchanged."
        : "";

      console.error(
        `[[ CodBi / Error ] The stored CodBi code could not be loaded: ${String(error)}. Length ${code.length}.${hint} Starts with: ${code.slice(0, 120)} … ends with: …${code.slice(-120)} ]`,
      );

      throw error;
    } finally {
      URL.revokeObjectURL(url);
    }
  }
  // #region Attributes
  /**
   * Transfer all CodBi-Attributes (**data-cb**) that're existent on the {@link HTMLElement } to copy **from** to the
   * one to copy **to**.
   *
   * @param from The {@link HTMLElement } to transfer from.
   * @param from The {@link HTMLElement } to transfer to. */
  protected copyCBAttributes(from: HTMLElement, to: HTMLElement): void {
    // #region Transfer attributes.
    for (const candidate of from.attributes) {
      // #region Prevent overriding of attributes...
      if (to.hasAttribute(candidate.name)) {
        continue;
      }
      // #endregion Prevent overriding of attributes...
      if (candidate.name.indexOf("data-cb-") !== -1 && candidate.name !== "data-cb-checked") {
        to.setAttribute(candidate.name, candidate.value);
      }
    }
    // #endregion Transfer attributes.
  }
  // #endregion Attributes
  /** See {@link CodbiGlobal.autoCheckAttributes }. */
  public autoCheckAttributes: boolean = false;
  /** See {@link CodbiGlobal.formReady }. */
  public formReady: boolean = false;
  /** See {@link CodbiGlobal.triggers }. */
  public triggers: { validSubmission: (() => void) | null; invalidSubmission: (() => void) | null } = {
    validSubmission: null,
    invalidSubmission: null,
  };
  /**
   * See {@link CodbiGlobal.nncHandler }.
   *
   * @param toHandle The non-native configuration to load. */
  public nncHandler(toHandle: string): void {
    getJQuery().ajax({
      url: `${this.baseURL}plugin?name=CodBi_LocalAPIDoc`,
      type: "GET",
      headers: {
        "X-Action": "Code",
        "X-ActionDetail": "Standard",
        "X-Element": toHandle,
      },
      success: async (response) => {
        if (response.result !== "NONE") {
          await this.importRemoteModule(response.result);
        }
      },
    });
  }
  /** Stores the path to the **XIMA**-Server's resources including the **CodBi** code fragments. */
  public readonly resourceBase: string = document
    .querySelector('script[src$="codbi.js"]')
    .getAttribute("src")
    .replace("codbi.js", "");
  /** See {@link CodbiGlobal.baseURL }. */
  public baseURL: string = `${window.location.href.split("/").slice(0, 4).join("/")}/`;
  /** Stores the {@link CodbiGlobal.configTemplate }.*/
  public configTemplate: ConfigTemplate | undefined = undefined;
  /** Stores all **E**lement **P**laceholder that were registered.*/
  protected availableEPs: {
    [k: string]: (params: Array<string>) => Array<unknown> | Promise<Array<unknown>> | unknown | Promise<unknown>;
  } = {};
  /** Stores the **E**lement **P**laceholder signatures resolved so far (id → signature). Public so
   *  that the designer's EP builder can read them. */
  public availableEPSignatures: { [k: string]: EPSignature } = {};
  /** Stores the arity (declared parameter count) captured at registration time (id → arity). This is
   *  stored explicitly because {@link CodBi.extendEP } replaces the generator with a 1-arg wrapper
   *  whose `length` no longer reflects the original arity. */
  protected epArities: { [k: string]: number } = {};
  /** Stores signatures provided via {@link CodBi.describeEP } before the EP itself was registered. */
  protected pendingEPSignatures: { [k: string]: EPSignature } = {};
  /** Stores the **CodBi Functionality** metadata resolved so far (id → meta). Public so the designer
   *  can read it (e.g. to filter the target-element selector by the allowed form-element types). */
  public availableFunctionalityMeta: { [k: string]: FunctionalityMeta } = {};
  /** Stores metadata provided via {@link CodBi.describeFunctionality } before the functionality
   *  itself was registered. */
  protected pendingFunctionalityMeta: { [k: string]: FunctionalityMeta } = {};
  /** Stores all active CSS-Classes that're references to CodBi Standard-Configurations. */
  protected configs: Array<string> = new Array<string>();
  /**
   * The loading animation per TARGET element.
   *
   * Removal must never depend on the DOM position or on the `data-name` attribute: a functionality may
   * MOVE its element into a wrapper of its own (the generated calculators do
   * `parent.insertBefore(wrapper, toProcess)`), and a standard configuration writes its `data-cb-*`
   * attributes onto an inner CARRIER element — both made the `cbFOR` selector miss the loader that had
   * been injected, so the CodBi spinner stayed over the field (reported: only when the functionality
   * came from a standard configuration).
   */
  protected loaderByTarget: WeakMap<Element, HTMLElement> = new WeakMap<Element, HTMLElement>();
  // biome-ignore lint/suspicious/noExplicitAny: Needed 'cause there is no way to restrict what future **E**lement **P**laceholder may acquire.
  protected functionalities: Map<string, (toLoad: any, toProcess: Element) => any> = new Map<
    string,
    // biome-ignore lint/suspicious/noExplicitAny: Needed 'cause there is no way to restrict what future **E**lement **P**laceholder may acquire.
    (toLoad: any, toProcess: Element | undefined) => any
  >();
  /** Tracks which functionalities have already been checked for DB overrides. */
  protected dbOverrideChecked: Set<string> = new Set<string>();
  /** Tracks which EPs have already been checked for DB overrides. */
  protected dbEPOverrideChecked: Set<string> = new Set<string>();
  /** Stores the CodBi's control characters. */
  protected nestingBraces: { opening: string; closing: string; epSeparator: string; paramSeparator: string } = {
    opening: "{",
    closing: "}",
    epSeparator: ">",
    paramSeparator: ";",
  };
  /** Indicates whether the CodBi is currently in the process of checking attributes ({@link checkAttributes }). */
  public checkingAttributes = false;
  /** Stores the current {@link checkAttributes } - {@link Promise }. */
  public currentAttributeCheck: Promise<boolean> | undefined;
  /**
   * Registers an **E**lement **P**laceholder using the specified {@link string} as it's id.
   *
   * The parameter signature is NOT passed here: use {@link CodBi.describeEP } (optionally before
   * this call — it is buffered and merged on registration), the `@epParam` / `@epReturn` tags, or
   * the signature published by the local API-doc manager instead.
   *
   * @param id        The {@link string } the placeholder should get as it's id.
   * @param generator The actual placeholder's ( params : Array < string >) => Array< unknown >.
   */
  public registerEP(
    id: string,
    generator: (params: Array<string>) => Array<unknown> | Promise<Array<unknown>> | unknown | Promise<unknown>,
  ): boolean {
    // biome-ignore lint/style/noParameterAssign: Reassignment resolves the necessity to define a new constant.
    id = id.toLowerCase();

    if (this.availableEPs[id]) {
      console.info(`[[ CodBi / Discard ] Element placeholder (${id}) is already registered. Replacement discarded. ]`);

      return false;
    }

    this.availableEPs[id] = generator;
    this.epArities[id] = generator.length;
    // #region Capture the EP's signature described BEFORE registration (see describeEP) without affecting behaviour.
    const provided = this.pendingEPSignatures[id];

    if (provided) {
      this.availableEPSignatures[id] = CodBi.normalizeEPSignature(provided, "runtime");

      delete this.pendingEPSignatures[id];
    }
    // #endregion Capture the EP's signature described BEFORE registration (see describeEP) without affecting behaviour.

    return true;
  }
  /**
   * Extends (replaces) a given **E**lement **P**laceholder so that the new one is invoked instead of the former one.
   * The original EP is passed as a third parameter to the **generator** callback so it can be
   * called optionally from within the new implementation.
   * If an **E**lement **P**laceholder with the given **id** hasn't been registered yet the new one will be registered
   * using {@link CodBi.registerEP }.
   *
   * @param id        See {@link CodBi.registerEP }.
   * @param generator The new EP. Receives **params** and the **original** generator function.
   *
   * @returns **TRUE** if an extension took place or **FALSE** if a regular registration was performed. */
  public extendEP(
    id: string,
    generator: (
      params: Array<string>,
      original: (params: Array<string>) => Array<unknown> | Promise<Array<unknown>> | unknown | Promise<unknown>,
    ) => Array<unknown> | Promise<Array<unknown>> | unknown | Promise<unknown>,
  ): boolean {
    // biome-ignore lint/style/noParameterAssign: Reassignment resolves the necessity to define a new constant.
    id = id.toLowerCase();

    if (this.availableEPs[id] === undefined) {
      this.reportInfo(`Element-Placeholder to extend (${id}) has not been registered. Extension discarded.`);

      return false;
    }

    const formerEP = this.availableEPs[id];

    this.availableEPs[id] = (
      params: Array<string>,
    ): Array<unknown> | Promise<Array<unknown>> | unknown | Promise<unknown> => {
      return generator(params, formerEP);
    };
    // #region Keep the original arity. A signature can still be replaced via describeEP(id, signature).
    if (this.epArities[id] === undefined) {
      this.epArities[id] = formerEP.length;
    }
    // #endregion Keep the original arity. A signature can still be replaced via describeEP(id, signature).

    return true;
  }
  /**
   * Records the parameter signature of an **E**lement **P**laceholder without touching its
   * implementation. Use it while PROTOTYPING an EP in FormCycle's JavaScript editor, and for
   * signatures created by the EP builder's **"Describe this EP…"** action. Once the EP is finished,
   * upload it to the local API-doc manager and define the metadata (including the signature) there —
   * that published channel is the authoritative one for the designer.
   *
   * If the EP is not registered yet the signature is buffered and merged on {@link CodBi.registerEP }.
   *
   * @param id        The **E**lement **P**laceholder's id (case insensitive).
   * @param signature The signature to record. */
  public describeEP(id: string, signature: EPSignatureInput): void {
    // biome-ignore lint/style/noParameterAssign: Reassignment resolves the necessity to define a new constant.
    id = id.toLowerCase().trim();

    const normalized = CodBi.normalizeEPSignature(signature, "runtime");

    if (this.availableEPs[id] === undefined) {
      this.pendingEPSignatures[id] = normalized;
    } else {
      this.availableEPSignatures[id] = normalized;
    }
  }
  /**
   * Resolves the parameter signature of the **E**lement **P**laceholder **id** lazily and never
   * throws. Resolution order (first hit wins):
   *
   * 1. signatures recorded via {@link CodBi.describeEP };
   * 2. `@epParam` / `@epReturn` tags found in the live generator's source
   *    (`Function.prototype.toString()` — only comments **inside** the function body are visible);
   * 3. the arity declared at registration (`generator.length`).
   *
   * Returns **undefined** when nothing is known — callers must treat that as "untyped" rather than as
   * an error.
   *
   * @param id The **E**lement **P**laceholder's id (case insensitive).
   *
   * @returns The resolved {@link EPSignature } or **undefined**. */
  public resolveEPSignature(id: string): EPSignature | undefined {
    const key = id.toLowerCase().trim();
    const known = this.availableEPSignatures[key];

    if (known) {
      return known;
    }

    const generator = this.availableEPs[key];

    if (generator === undefined) {
      return undefined;
    }

    const scanned = CodBi.scanEPSignatureFromSource(generator);

    if (scanned) {
      this.availableEPSignatures[key] = scanned;

      return scanned;
    }

    const arity = this.epArities[key] ?? generator.length;

    if (arity > 0) {
      const heuristic = CodBi.arityEPSignature(arity);

      this.availableEPSignatures[key] = heuristic;

      return heuristic;
    }

    return undefined;
  }
  /**
   * Records the **form-element-type** metadata of a **CodBi Functionality** without touching its
   * implementation. This is the primary way to describe functionalities authored in FormCycle's
   * JavaScript editor (which never pass through the LocalAPIDoc manager) and the ones the designer's
   * functionality configurator describes on the fly.
   *
   * If the functionality is not registered yet the metadata is buffered and merged on
   * {@link CodBi.registerFunctionality }.
   *
   * @param id   The functionality's id (case insensitive).
   * @param meta The metadata to record. */
  public describeFunctionality(id: string, meta: FunctionalityMetaInput): void {
    // biome-ignore lint/style/noParameterAssign: Reassignment resolves the necessity to define a new constant.
    id = id.toLowerCase().trim();

    const normalized = CodBi.normalizeFunctionalityMeta(meta, "runtime");

    if (!this.functionalities.has(id)) {
      this.pendingFunctionalityMeta[id] = normalized;
    } else {
      this.availableFunctionalityMeta[id] = normalized;
    }
  }
  /**
   * Resolves the **form-element-type** metadata of the functionality **id** lazily and never throws.
   * Resolution order (first hit wins):
   *
   * 1. metadata recorded via {@link CodBi.registerFunctionality } / {@link CodBi.describeFunctionality };
   * 2. `@funcElement <ClassName>` tags found in the live init function's source
   *    (`Function.prototype.toString()` — only comments **inside** the function body are visible);
   * 3. a `window.CodbiPluginData.funcMeta[id]` entry published by the build-time generator or the
   *    local API-doc manager.
   *
   * Returns **undefined** when nothing is known — callers must treat that as "any element"
   * (fail-open), exactly like the untyped EP signature case.
   *
   * @param id The functionality's id (case insensitive).
   *
   * @returns The resolved {@link FunctionalityMeta } or **undefined**. */
  public resolveFunctionalityMeta(id: string): FunctionalityMeta | undefined {
    const key = id.toLowerCase().trim();
    const known = this.availableFunctionalityMeta[key];

    if (known) {
      return known;
    }

    const init = this.functionalities.get(key);

    if (init !== undefined) {
      // Decorated `functionality()` methods (`@SupportedFormelementtype`) win over the comment scan.
      const decorated = supportedFormelementtypeOf(init);

      if (decorated !== undefined) {
        const normalized = CodBi.normalizeFunctionalityMeta({ supportedFormelementtypes: decorated }, "decorator");

        this.availableFunctionalityMeta[key] = normalized;

        return normalized;
      }

      const scanned = CodBi.scanFunctionalityMetaFromSource(init);

      if (scanned) {
        this.availableFunctionalityMeta[key] = scanned;

        return scanned;
      }
    }

    // Tier A/B: metadata published by the build-time generator or the local API-doc manager.
    try {
      const published = (
        window as unknown as {
          CodbiPluginData?: { funcMeta?: { [k: string]: FunctionalityMetaInput } };
        }
      ).CodbiPluginData?.funcMeta?.[key];

      if (published) {
        this.availableFunctionalityMeta[key] = CodBi.normalizeFunctionalityMeta(published, "manager");

        return this.availableFunctionalityMeta[key];
      }
    } catch {
      /* window not available */
    }

    return undefined;
  }
  /**
   * Normalizes a (possibly partial) metadata input into a well-formed {@link FunctionalityMeta },
   * trimming and de-duplicating the widget class names (preserving their order).
   *
   * @param input  The metadata input to normalize.
   * @param source The source to tag the resulting metadata with.
   *
   * @returns The normalized {@link FunctionalityMeta }. */
  protected static normalizeFunctionalityMeta(
    input: FunctionalityMetaInput,
    source: FunctionalityMeta["source"],
  ): FunctionalityMeta {
    // The rich `@SupportedFormelementtype` spec (types + property constraints) wins when present.
    if (input?.supportedFormelementtypes != null) {
      const normalized = normalizeSupportedFormelementtype(input.supportedFormelementtypes);

      return { formElements: normalized.formElements, requirements: normalized.requirements, source };
    }

    const formElements = Array.from(
      new Set((input?.formElements ?? []).map((entry) => String(entry).trim()).filter((entry) => entry.length > 0)),
    );
    // Type-only requirements, so consumers can always match against `requirements`.
    const requirements: IFormElementRequirement[] = formElements.map((type) => ({ type }));

    return { formElements, requirements, source };
  }
  /**
   * Scans the source of the live **init** function for `@funcElement <ClassName>` tags (repeatable,
   * comma/space separated names accepted) so functionalities authored without an explicit descriptor
   * can still declare the form-element types they apply to. Only comments inside the function body
   * are visible to `Function.prototype.toString()`.
   *
   * @param init The live functionality init function.
   *
   * @returns The scanned {@link FunctionalityMeta } or **undefined** when no tag was found. */
  protected static scanFunctionalityMetaFromSource(
    init: (toLoad: unknown, toProcess: Element) => unknown,
  ): FunctionalityMeta | undefined {
    let source = "";

    try {
      source = Function.prototype.toString.call(init);
    } catch {
      return undefined;
    }

    const formElements = new Array<string>();

    for (const match of source.matchAll(/@funcElement\s+([A-Za-z0-9_$.,\s]+)/g)) {
      for (const part of match[1].split(/[,\s]+/)) {
        const name = part.trim();

        if (name.length > 0) {
          formElements.push(name);
        }
      }
    }

    if (formElements.length === 0) {
      return undefined;
    }

    const unique = Array.from(new Set(formElements));

    return { formElements: unique, requirements: unique.map((type) => ({ type })), source: "tsdoc" };
  }
  /**
   * Normalizes a (possibly partial) signature input into a well-formed {@link EPSignature }, filling
   * in datatype defaults and sequential indices.
   *
   * @param input  The signature input to normalize.
   * @param source The source to tag the resulting signature with.
   *
   * @returns The normalized {@link EPSignature }. */
  protected static normalizeEPSignature(input: EPSignatureInput, source: EPSignature["source"]): EPSignature {
    const params = (input.params ?? []).map((param, index) => ({
      index: param.index ?? index + 1,
      name: param.name,
      type: param.type ?? "any",
      optional: param.optional ?? false,
      variadic: param.variadic ?? false,
      options: param.options,
      description: param.description,
    }));

    params.sort((a, b) => a.index - b.index);

    return { params, returnType: input.returnType ?? "any", source };
  }
  /**
   * Builds a best-effort signature from **count** declared parameters, all typed "any" and optional.
   *
   * @param count The amount of declared parameters.
   *
   * @returns The heuristic {@link EPSignature }. */
  protected static arityEPSignature(count: number): EPSignature {
    const params = new Array<EPParamSpec>();

    for (let index = 1; index <= count; index++) {
      params.push({ index, type: "any", optional: true });
    }

    return { params, returnType: "any", source: "heuristic" };
  }
  /**
   * Scans the source of the live **generator** for `@epParam` / `@epReturn` tags so EPs authored
   * without an explicit descriptor can still be described. Only comments inside the function body are
   * visible to `Function.prototype.toString()`.
   *
   * @param generator The live EP generator.
   *
   * @returns The scanned {@link EPSignature } or **undefined** when no tags were found. */
  protected static scanEPSignatureFromSource(
    generator: (params: Array<string>) => Array<unknown> | Promise<Array<unknown>> | unknown | Promise<unknown>,
  ): EPSignature | undefined {
    let source = "";

    try {
      source = Function.prototype.toString.call(generator);
    } catch {
      return undefined;
    }

    const params = new Array<EPParamSpec>();
    const paramPattern = /@epParam\s+(\d+)\s*(?:\{\s*([A-Za-z]+)\s*\})?\s*(?:(optional|variadic)\b)?\s*([^\r\n*]*)/g;

    for (const match of source.matchAll(paramPattern)) {
      params.push({
        index: Number.parseInt(match[1], 10),
        type: CodBi.normalizeEPValueType(match[2]),
        optional: match[3] === "optional",
        variadic: match[3] === "variadic",
        description: match[4]?.trim() || undefined,
      });
    }

    if (params.length === 0) {
      return undefined;
    }

    const returnMatch = /@epReturn\s*(?:\{\s*([A-Za-z]+)\s*\})?/.exec(source);

    return CodBi.normalizeEPSignature({ params, returnType: CodBi.normalizeEPValueType(returnMatch?.[1]) }, "runtime");
  }
  /**
   * Coerces an arbitrary datatype token into a known {@link EPValueType } (defaults to "any").
   *
   * @param token The raw datatype token (e.g. "Array").
   *
   * @returns The matching {@link EPValueType }. */
  protected static normalizeEPValueType(token: string | undefined): EPValueType {
    const normalized = token?.toLowerCase().trim() as EPValueType | undefined;

    return normalized && ["string", "number", "boolean", "array", "object", "date", "any"].includes(normalized)
      ? normalized
      : "any";
  }
  /**
   * Checks the DB for an override of the given EP (once per EP id).
   * Resolves immediately if the EP was already checked.
   *
   * @param epId The lowercase EP identifier. */
  protected checkEPOverride(epId: string): Promise<void> {
    if (this.dbEPOverrideChecked.has(epId)) {
      return Promise.resolve();
    }

    this.dbEPOverrideChecked.add(epId);

    return new Promise<void>((resolve) => {
      getJQuery().ajax({
        url: `${this.baseURL}plugin?name=CodBi_LocalAPIDoc`,
        type: "GET",
        headers: {
          "X-Action": "Code",
          "X-ActionDetail": "Elementplaceholder",
          "X-Element": epId,
        },
        success: async (response) => {
          if (response.result !== "NONE") {
            try {
              await this.importRemoteModule(response.result);
            } catch (error) {
              // A stored EP code that does not even evaluate must never leave this promise pending:
              // the caller AWAITS it before it can invoke the placeholder and remove the element's
              // loader — a failed import used to hang the whole resolution and the CodBi spinner
              // stayed over the field forever (reported).
              console.warn(`[CodBi] The stored code of the element placeholder '${epId}' could not be loaded`, error);
            }
          }

          resolve();
        },
        error: () => resolve(),
      });
    });
  }
  /**
   * Retrieves the inner {@link string } from the outermost braces pair specified out of the given {@link string }.
   *
   * @param toGetFrom   The {@link string } where to extract the one surrounded by the specified brackets pair from.
   * @param openBrace   The opening brace.
   * @param closeBrace  The closing brace.
   *
   * @returns The requested {@link string } or NULL if there're no braces.
   *
   * @throws A {@link CodBiError } if the count of the opening & closing {@link CodBi.nestingBraces } doesn't match. */
  public getOutermostEP(toGetFrom: string): { keyPlaceholder: string | null; params: string | null } | null {
    // #region Find the first unescaped opening brace (not preceded by °).
    let openingIdx = -1;
    for (let i = 0; i < toGetFrom.length; i++) {
      if (toGetFrom[i] === "{" && (i === 0 || toGetFrom[i - 1] !== "°")) {
        openingIdx = i;
        break;
      }
    }
    if (openingIdx === -1) {
      return null;
    }
    // #region Find the last unescaped closing brace (not preceded by °).
    let closingIdx = -1;
    for (let i = toGetFrom.length - 1; i >= 0; i--) {
      if (toGetFrom[i] === "}" && (i === 0 || toGetFrom[i - 1] !== "°")) {
        closingIdx = i;
        break;
      }
    }
    if (closingIdx === -1) {
      return null;
    }
    // #region Check if nesting braces count matches (only unescaped ones).
    let openCount = 0;
    let closeCount = 0;
    for (let i = 0; i < toGetFrom.length; i++) {
      if (toGetFrom[i] === "{" && (i === 0 || toGetFrom[i - 1] !== "°")) {
        openCount++;
      }
      if (toGetFrom[i] === "}" && (i === 0 || toGetFrom[i - 1] !== "°")) {
        closeCount++;
      }
    }
    if (openCount !== closeCount) {
      throw new EPCodBiError(toGetFrom, "Count of opening & closing nesting braces doesn't match");
    }
    // #endregion
    const result = { keyPlaceholder: "", params: "" };
    const parts = new Array<string>();
    const inner = toGetFrom.substring(openingIdx + 1, closingIdx);
    const innerParamseparator = inner.indexOf(this.nestingBraces.epSeparator);

    if (innerParamseparator !== -1) {
      parts.push(inner.substring(0, inner.indexOf(this.nestingBraces.epSeparator)).trim());
      parts.push(inner.substring(inner.indexOf(this.nestingBraces.epSeparator) + 1).trim());

      result.keyPlaceholder = DEFINED.tsCheck<string>(parts[0]).trim();
      result.params = DEFINED.tsCheck<string>(parts[1]).trim();
    } else {
      result.keyPlaceholder = inner;
    }

    return result;
  }
  /**
   * Splits all semicolon-separated parts of the {@link string } **toSplit** that're not within enclosing curly braces.
   *
   * @param toSplit The {@link string } to split.
   *
   * @returns The requested parts of the {@link string }. */
  public splitUnbracedParams(toSplit: string): Array<string> {
    if (!toSplit) {
      return [];
    }

    const parts: string[] = [];

    let currentPart = "";
    let braceLevel = 0;

    for (const candidate of toSplit) {
      if (candidate === "{") {
        braceLevel++;
        currentPart += candidate;
      } else if (candidate === "}") {
        braceLevel--;
        currentPart += candidate;
      } else if (candidate === ";" && braceLevel === 0) {
        parts.push(currentPart);
        currentPart = "";
      } else {
        currentPart += candidate;
      }
    }

    parts.push(currentPart); // Add the last part

    return parts.map((part) => part.trim());
  }
  /**
   * Resolves Formcycle placeholders in the notation `[%XXX%]` within a parameter string by replacing
   * them with the CURRENT value of the referenced field. The field is looked up by its CodBi
   * `data-name` attribute (falling back to the native `name` attribute); input/textarea/select
   * controls contribute their current value, other elements their `value` attribute or text content.
   * Placeholders whose field does not exist (or is not present in the DOM) are left untouched so
   * nothing silently disappears. Runs BEFORE element placeholders/functionalities are invoked, so a
   * parameter like `{ Data.CSV > [%tfCsv%] }` feeds the referenced field's value into the EP.
   *
   * @param value The raw parameter value that may contain `[%...%]` placeholders.
   *
   * @returns The value with every resolvable `[%...%]` placeholder replaced by the field's value. */
  protected resolveFormcyclePlaceholders(value: string): string {
    if (typeof value !== "string" || !value || value.indexOf("[%") === -1 || value.indexOf("%]") === -1) {
      return value;
    }

    const byName = this.indexFieldsByName();

    return value.replace(/\[%([^%\]]+?)%\]/g, (_m, rawName: string) => {
      const name = rawName.trim();

      if (!name) {
        return _m;
      }

      const el = byName.get(name);

      return el ? this.formcycleValueOfElement(el) : _m;
    });
  }
  /**
   * Indexes the form's fields by their CodBi `data-name` attribute (falling back to the native
   * `name` attribute). The FIRST match wins (like the V EP) — within a repeatable container the
   * first row's value is used, which keeps the behaviour deterministic.
   *
   * @returns A map of field name → {@link Element }. */
  protected indexFieldsByName(): Map<string, Element> {
    const byName = new Map<string, Element>();

    for (const candidate of document.querySelectorAll("[data-name],[name]")) {
      const key = candidate.getAttribute("data-name") ?? candidate.getAttribute("name");

      if (key && !byName.has(key)) {
        byName.set(key, candidate);
      }
    }

    return byName;
  }
  /**
   * Reads the current value of the given field {@link Element } the way Formcycle's `[%field%]`
   * placeholders do: controls contribute their live `value`, other elements their `value` attribute
   * or their trimmed text content.
   *
   * @param field The referenced {@link Element }.
   *
   * @returns The field's current value. */
  protected formcycleValueOfElement(field: Element): string {
    const control = field as HTMLInputElement | HTMLTextAreaElement | HTMLSelectElement;

    if (
      control instanceof HTMLInputElement ||
      control instanceof HTMLTextAreaElement ||
      control instanceof HTMLSelectElement
    ) {
      return control.value;
    }

    const valueAttr = field.getAttribute("value");

    if (valueAttr !== null) {
      return valueAttr;
    }

    return (field.textContent ?? "").trim();
  }
  /**
   * Reads the current value of an element referenced by the CodBi `<[...]>` notation. In addition to
   * the `[%field%]` semantics a wrapper element (e.g. a container that carries the referenced CSS
   * class) delegates to the first control it contains.
   *
   * @param field The referenced {@link Element }.
   *
   * @returns The field's current value or NULL if it cannot be determined. */
  protected fieldReferenceValueOfElement(field: Element): string | null {
    if (
      field instanceof HTMLInputElement ||
      field instanceof HTMLTextAreaElement ||
      field instanceof HTMLSelectElement
    ) {
      return field.value;
    }

    const inner = field.querySelector("input, textarea, select") as
      | HTMLInputElement
      | HTMLTextAreaElement
      | HTMLSelectElement
      | null;

    if (inner !== null) {
      return inner.value;
    }

    const valueAttr = field.getAttribute("value");

    if (valueAttr !== null) {
      return valueAttr;
    }

    return (field.textContent ?? "").trim();
  }
  /**
   * Executes {@link Node.querySelector } and swallows invalid-selector errors so a reference that is
   * not a valid CSS selector (e.g. a class name starting with a digit) cannot break resolution.
   *
   * @param root     The {@link ParentNode } to search in.
   * @param selector The CSS selector to search for.
   *
   * @returns The first matching {@link Element } or NULL. */
  protected querySelectorSafe(root: ParentNode, selector: string): Element | null {
    try {
      return root.querySelector(selector);
    } catch {
      return null;
    }
  }
  /**
   * Escapes a single CSS identifier part (e.g. a class name) for use in a selector.
   *
   * @param part The raw identifier part.
   *
   * @returns The escaped part. */
  protected cssEscapeSelectorPart(part: string): string {
    if (typeof CSS !== "undefined" && typeof CSS.escape === "function") {
      return CSS.escape(part);
    }

    return part.replace(/([^\w-])/g, "\\$1");
  }
  /**
   * Splits a CodBi `<[...]>` reference into the field part and an optional property/JSON path.
   *
   * Three notations are supported:
   *  - `<[Base]>`            — the field's value (unchanged).
   *  - `<[Base::path]>`      — explicit path; `Base` may be `this`, any name or any CSS selector.
   *  - `<[Base.path]>`       — shorthand, ONLY when `Base` is a bare name (no leading selector
   *                            character and no combinator) — e.g. `<[tfJson.total]>`.
   *
   * The shorthand is deliberately not applied to selector-like references, because `.tfName` would
   * otherwise be split into the class `tfName` and the path `...`. Use `<[.tfName::value]>` there.
   *
   * @param fieldReference The raw reference between `<[` and `]>`.
   *
   * @returns The field part and the parsed path segments. */
  protected parseFieldReference(fieldReference: string): {
    base: string;
    path: Array<{ key?: string; index?: number }>;
  } {
    const explicitSeparator = fieldReference.indexOf("::");

    if (explicitSeparator !== -1) {
      return {
        base: fieldReference.substring(0, explicitSeparator).trim(),
        path: this.parseFieldPath(fieldReference.substring(explicitSeparator + 2).trim()),
      };
    }

    const selectorLike = /^[.#\[:*>+~\s]/.test(fieldReference) || /[\s>+~,]/.test(fieldReference);

    if (selectorLike) {
      return { base: fieldReference.trim(), path: [] };
    }

    const pathStart = fieldReference.search(/[.[]/);

    if (pathStart === -1) {
      return { base: fieldReference.trim(), path: [] };
    }

    return {
      base: fieldReference.substring(0, pathStart).trim(),
      path: this.parseFieldPath(fieldReference.substring(pathStart)),
    };
  }
  /**
   * Parses a property path such as `foo.bar[0]["baz"]` into its segments.
   *
   * @param path The raw path (without the leading separator).
   *
   * @returns The path segments in traversal order. */
  protected parseFieldPath(path: string): Array<{ key?: string; index?: number }> {
    const segments: Array<{ key?: string; index?: number }> = [];
    const pattern = /([^.[\]]+)|\[\s*(\d+)\s*\]|\[\s*["']([^"']+)["']\s*\]/g;
    let match = pattern.exec(path);

    while (match !== null) {
      if (match[1] !== undefined) {
        segments.push({ key: match[1] });
      } else if (match[2] !== undefined) {
        segments.push({ index: Number(match[2]) });
      } else {
        segments.push({ key: match[3] });
      }

      match = pattern.exec(path);
    }

    return segments;
  }
  /**
   * Resolves a field reference (`Base`) to the {@link Element } it designates.
   *
   * A selector is searched in the nearest ancestor **XContainer** / **XFieldSet** of the referencing
   * element first and in the document as fallback — which keeps repeatable containers isolated. A
   * bare identifier is treated as a CSS class first (backwards compatible with the AI
   * functionalities), then as a `data-name` and finally as a plain selector.
   *
   * @param base    The field part of the reference.
   * @param origin  The element the parameter belongs to (scope + `this`).
   *
   * @returns The referenced {@link Element } or NULL. */
  protected resolveReferencedElement(base: string, origin: Element | null): Element | null {
    if (!base) {
      return null;
    }

    if (base.toLowerCase() === "this") {
      return origin;
    }

    const scope = origin?.closest(".XContainer, .XFieldSet") ?? null;
    const selectorLike = /^[.#\[:*>+~\s]/.test(base) || /[\s>+~,]/.test(base);
    const candidates = selectorLike
      ? [base]
      : [`.${this.cssEscapeSelectorPart(base)}`, `[data-name="${base.replace(/"/g, '\\"')}"]`, base];
    const roots: Array<ParentNode> = scope === null ? [document] : [scope, document];

    for (const root of roots) {
      for (const selector of candidates) {
        const el = this.querySelectorSafe(root, selector);

        if (el !== null) {
          return el;
        }
      }
    }

    return null;
  }
  /**
   * Reads a property/JSON path from a referenced field.
   *
   * A value that parses as JSON is traversed FIRST (this is what makes `<[tfJson.total]>` and
   * `<[tfJson::items[0].name]>` work); otherwise the path is read as a whitelisted DOM property
   * (e.g. `<[tfName::innerHTML]>`, `<[this::value]>`). Unknown paths resolve to NULL so the literal
   * token is kept.
   *
   * @param field The referenced {@link Element }.
   * @param path  The parsed path segments.
   *
   * @returns The path value as a string, or NULL when it cannot be resolved. */
  protected fieldReferencePathValue(field: Element, path: Array<{ key?: string; index?: number }>): string | null {
    const raw = this.fieldReferenceValueOfElement(field);
    const json = raw === null ? undefined : this.tryParseJson(raw);

    if (json !== undefined) {
      const resolved = this.walkFieldPath(json, path);

      if (resolved.found) {
        return this.stringifyFieldPathValue(resolved.value);
      }
    }

    const resolvedDom = this.walkDomFieldPath(field, path);

    return resolvedDom.found ? this.stringifyFieldPathValue(resolvedDom.value) : null;
  }
  /**
   * Parses a field value as JSON. Only objects, arrays and quoted strings qualify, so a plain value
   * like `Anna` is never mistaken for JSON.
   *
   * @param raw The raw field value.
   *
   * @returns The parsed value, or undefined when the value is not JSON. */
  protected tryParseJson(raw: string): unknown {
    const trimmed = raw.trim();

    if (trimmed.length === 0 || (trimmed[0] !== "{" && trimmed[0] !== "[" && trimmed[0] !== '"')) {
      return undefined;
    }

    try {
      return JSON.parse(trimmed);
    } catch {
      return undefined;
    }
  }
  /**
   * Walks a JSON value along the given path. Only own properties are read, so the prototype chain
   * (and thereby `__proto__` / `constructor`) can never be reached.
   *
   * @param root The parsed JSON value.
   * @param path The parsed path segments.
   *
   * @returns The found value and whether the path existed. */
  protected walkFieldPath(
    root: unknown,
    path: Array<{ key?: string; index?: number }>,
  ): { found: boolean; value: unknown } {
    let current = root;

    for (const segment of path) {
      if (current === null || current === undefined) {
        return { found: false, value: undefined };
      }

      if (segment.index !== undefined) {
        if (!Array.isArray(current) || segment.index >= current.length) {
          return { found: false, value: undefined };
        }

        current = current[segment.index];
        continue;
      }

      const key = segment.key ?? "";

      if (FORBIDDEN_FIELD_PATH_SEGMENTS.has(key) || typeof current !== "object") {
        return { found: false, value: undefined };
      }

      if (!Object.prototype.hasOwnProperty.call(current, key)) {
        return { found: false, value: undefined };
      }

      current = (current as { [key: string]: unknown })[key];
    }

    return { found: true, value: current };
  }
  /**
   * Walks the path as DOM properties of the referenced element (whitelist + `dataset`).
   *
   * @param field The referenced {@link Element }.
   * @param path  The parsed path segments.
   *
   * @returns The found value and whether the path existed. */
  protected walkDomFieldPath(
    field: Element,
    path: Array<{ key?: string; index?: number }>,
  ): { found: boolean; value: unknown } {
    let current: unknown = field;
    let atElement = true;

    for (const segment of path) {
      if (segment.index !== undefined || current === null || current === undefined) {
        return { found: false, value: undefined };
      }

      const key = segment.key ?? "";

      if (atElement) {
        atElement = false;

        if (key === "dataset") {
          current = (field as HTMLElement).dataset;
          continue;
        }

        if (!DOM_FIELD_PATH_PROPERTIES.has(key)) {
          return { found: false, value: undefined };
        }

        current = (field as unknown as { [key: string]: unknown })[key];

        if (typeof current === "function") {
          return { found: false, value: undefined };
        }

        continue;
      }

      if (FORBIDDEN_FIELD_PATH_SEGMENTS.has(key) || typeof current !== "object") {
        return { found: false, value: undefined };
      }

      if (!Object.prototype.hasOwnProperty.call(current, key)) {
        return { found: false, value: undefined };
      }

      current = (current as { [key: string]: unknown })[key];
    }

    return { found: true, value: current };
  }
  /**
   * Converts a resolved path value to the string a parameter expects. Objects and arrays are
   * serialized as JSON; NULL/undefined become an empty string (the path itself existed).
   *
   * @param value The resolved path value.
   *
   * @returns The string representation. */
  protected stringifyFieldPathValue(value: unknown): string {
    if (value === null || value === undefined) {
      return "";
    }

    if (typeof value === "string") {
      return value;
    }

    if (typeof value === "object") {
      return JSON.stringify(value);
    }

    return String(value);
  }
  /**
   * Resolves a single CodBi `<[...]>` field reference against the DOM.
   *
   * The reference is either `this` (the value of the element the parameter belongs to) or a CSS
   * selector / CSS class of another field. A selector is searched in the nearest ancestor
   * **XContainer** / **XFieldSet** of the referencing element first and in the document as fallback —
   * which keeps repeatable containers isolated. A bare identifier is treated as a CSS class first
   * (backwards compatible with the AI functionalities), then as a `data-name` and finally as a plain
   * selector.
   *
   * A path may be appended — `<[tfJson.total]>` (JSON property), `<[.tfJson::items[0].name]>` (JSON
   * path) or `<[this::innerHTML]>` (DOM property). See {@link CodBi.parseFieldReference }.
   *
   * @param fieldReference The raw reference between `<[` and `]>`.
   * @param reference      The element the parameter belongs to (context for `this` and the scope).
   *
   * @returns The referenced field's current value or NULL if it cannot be resolved. */
  protected resolveFieldReference(fieldReference: string, reference?: Element | null): string | null {
    if (!fieldReference) {
      return null;
    }

    const origin = reference != null && typeof reference.closest === "function" ? reference : null;
    const parsed = this.parseFieldReference(fieldReference);

    if (!parsed.base) {
      return null;
    }

    const el = this.resolveReferencedElement(parsed.base, origin);

    if (el === null) {
      return null;
    }

    if (parsed.path.length > 0) {
      return this.fieldReferencePathValue(el, parsed.path);
    }

    const value = this.fieldReferenceValueOfElement(el);

    // Keep the token when the field is currently empty: a config-time resolution must not destroy a
    // placeholder that a functionality resolves later against the live value (e.g. on blur).
    if (parsed.base.toLowerCase() === "this") {
      return value === null || value === "" ? null : value;
    }

    return value;
  }
  /**
   * Resolves all CodBi `<[reference]>` field references in the given parameter value.
   *
   * References that cannot be resolved are left untouched, so literal text like `<[Example]>` never
   * silently disappears. A literal `°<[` is unescaped to `<[` — use it when the text itself shall
   * show a reference-looking token.
   *
   * @param value     The parameter value that may contain `<[...]>` references.
   * @param reference The element the parameter belongs to (context for `this` and the scope).
   *
   * @returns The value with every resolvable reference replaced by the field's current value. */
  public resolveFieldPlaceholders(value: string, reference?: Element | null): string {
    if (typeof value !== "string" || value.indexOf("<[") === -1) {
      return value;
    }

    // Park escaped openers so they are neither resolved nor mistaken for a reference.
    const prepared = value.split("°<[").join(ESCAPED_FIELD_REFERENCE);
    const resolved = prepared.replace(/<\[([\s\S]*?)\]>/g, (_match: string, fieldReference: string) => {
      const resolvedField = this.resolveFieldReference(fieldReference.trim(), reference);

      return resolvedField === null ? _match : resolvedField;
    });

    return resolved.split(ESCAPED_FIELD_REFERENCE).join("<[");
  }
  /**
   * Resolves both Formcycle `[%field%]` and CodBi `<[reference]>` placeholders in a parameter value in
   * ONE pass, so a value substituted by one notation is never re-scanned by the other — otherwise the
   * content of a field could smuggle further placeholders into a parameter.
   *
   * @param value     The parameter value that may contain both notations.
   * @param reference The element the parameter belongs to (context for `this` and the scope).
   *
   * @returns The value with every resolvable placeholder replaced. */
  protected resolveParameterPlaceholders(value: string, reference?: Element | null): string {
    if (typeof value !== "string" || value.length === 0) {
      return value;
    }

    if (value.indexOf("[%") === -1 && value.indexOf("<[") === -1) {
      return value;
    }

    // Park escaped openers so they are neither resolved nor mistaken for a reference.
    const prepared = value.split("°<[").join(ESCAPED_FIELD_REFERENCE);
    const byName = prepared.indexOf("[%") === -1 ? null : this.indexFieldsByName();
    const resolved = prepared.replace(
      /\[%([^%\]]+?)%\]|<\[([\s\S]*?)\]>/g,
      (_match: string, fcName: string | undefined, fieldReference: string | undefined) => {
        if (fcName !== undefined) {
          if (byName === null) {
            return _match;
          }

          const el = byName.get(fcName.trim());

          return el ? this.formcycleValueOfElement(el) : _match;
        }

        const resolvedField = this.resolveFieldReference((fieldReference ?? "").trim(), reference);

        return resolvedField === null ? _match : resolvedField;
      },
    );

    return resolved.split(ESCAPED_FIELD_REFERENCE).join("<[");
  }
  /**
   * Resolves nested **E**lement **P**laceholder within **E**lement **P**laceholder Parameter
   * recursively ({@link CodBi.epSeparator }'s count of initiators determine the level of possible nesting).
   *
   * @param params    The **E**lement **P**laceholder Parameter to check for **E**lement **P**laceholder.
   * @param reference The element the parameters belong to — context for `<[this]>` and for the scope
   *                  of `<[selector]>` field references.
   *
   * @returns The resolved incoming **params**. */
  public resolveEPParams(params: Array<string>, reference?: Element | null): Promise<Array<string>> {
    return new Promise((resolve, reject) => {
      let cntPromises = 0;

      const result: Array<string> = new Array<string>();

      for (let i = 0; i < params.length; i++) {
        const candidate = this.resolveParameterPlaceholders((params[i] as string).trim(), reference);
        const outermostEP = this.getOutermostEP(candidate);

        if (outermostEP !== null) {
          outermostEP.keyPlaceholder = outermostEP.keyPlaceholder.toLowerCase();

          if (this.availableEPs[outermostEP.keyPlaceholder]) {
            cntPromises++;

            this.checkEPOverride(outermostEP.keyPlaceholder).then(() => {
              // The "candidate" is an EP, parameter are provided.
              this.resolveEPParams(this.splitUnbracedParams(outermostEP.params as string), reference)
                .then((real) => {
                  const epResult = DEFINED.tsCheck<
                    (params: Array<string>) => Array<unknown> | Promise<Array<unknown>> | unknown | Promise<unknown>
                  >(this.availableEPs[outermostEP.keyPlaceholder])(real);
                  // If the element placeholder is asynchronous...
                  if (epResult instanceof Promise) {
                    epResult
                      .then((real) => {
                        /*if (real[0] !== undefined && typeof real[0] === "string") {
                          real[0] = (real[0] as string).trim();
                        }*/

                        result.splice(i, 0, real as string);

                        if (--cntPromises === 0) {
                          resolve(result);
                        }
                      })
                      .catch((X: unknown) => {
                        reject(X);
                      });
                  } else {
                    // In case of a synchronous element placeholder...
                    /*if (epResult[0] !== undefined && typeof epResult[0] === "string") {
                      epResult[0] = (epResult[0] as string).trim();
                    }*/

                    result.splice(i, 0, epResult as string);

                    if (--cntPromises === 0) {
                      resolve(result);
                    }
                  }
                })
                .catch((X: unknown) => {
                  reject(X);
                });
            });
          } else {
            // #region Fix CSS recognized as an element placeholder bug.
            if (outermostEP.keyPlaceholder.indexOf("{") !== -1 || outermostEP.keyPlaceholder.indexOf("}") !== -1) {
              continue;
            }
            // #endregion Fix CSS recognized as an element placeholder bug.
            // Set counter for asynchronous download of EP code.
            cntPromises++;

            getJQuery().ajax({
              url: `${this.baseURL}plugin?name=CodBi_LocalAPIDoc`,
              type: "GET",
              headers: {
                "X-Action": "Code",
                "X-ActionDetail": "Elementplaceholder",
                "X-Element": outermostEP.keyPlaceholder.trim().toLowerCase(),
              },
              success: async (response) => {
                if (response.result === "NONE") {
                  // The EP could not be loaded — pass the raw parameter through and keep resolving
                  // instead of leaving the promise pending (which surfaced as a retrieval timeout).
                  result.splice(i, 0, candidate);

                  if (--cntPromises === 0) {
                    resolve(result);
                  }

                  return;
                }

                await this.importRemoteModule(response.result);

                this.resolveEPParams(this.splitUnbracedParams(outermostEP.params as string), reference)
                  .then((real) => {
                    // The imported code MUST have registered this placeholder (the id is lowercased
                    // at registration, the key here was not — the reported `… is not a function`).
                    const ep = this.registeredEP(outermostEP.keyPlaceholder);
                    if (ep === undefined) {
                      this.reportUnregisteredEP(outermostEP.keyPlaceholder);
                      result.splice(i, 0, candidate);

                      if (--cntPromises === 0) {
                        resolve(result);
                      }

                      return;
                    }
                    const epResult = ep(real);
                    // If the element placeholder is asynchronous...
                    if (epResult instanceof Promise) {
                      epResult
                        .then((real) => {
                          if (real[0] !== undefined && typeof real[0] === "string") {
                            real[0] = (real[0] as string).trim();
                          }

                          result.splice(i, 0, real[0] as string);

                          if (--cntPromises === 0) {
                            resolve(result);
                          }
                        })
                        .catch((X: unknown) => {
                          reject(X);
                        });
                    } else {
                      // In case of a synchronous element placeholder...
                      if (epResult[0] !== undefined && typeof epResult[0] === "string") {
                        epResult[0] = (epResult[0] as string).trim();
                      }

                      result.splice(i, 0, epResult[0] as string);

                      if (--cntPromises === 0) {
                        resolve(result);
                      }
                    }
                  })
                  .catch((X: unknown) => {
                    reject(X);
                  });
              },
              error: () => {
                // The DB lookup failed — pass the raw parameter through so resolution still settles.
                result.splice(i, 0, candidate);

                if (--cntPromises === 0) {
                  resolve(result);
                }
              },
            });
          }
        } else {
          result.push(candidate); // The "candidate" is not an EP (no opening curly brace).
        }
      }
      // In case there're no element placeholder at all.
      if (cntPromises === 0) {
        resolve(result);
      }
    });
  }
  /**
   * Resolves all {@link CodBi.availableEPs } in all {@link string }-values
   * and {@link Array <string >}-values that're defined within the given
   * {@params config} recursively. Plain parameters additionally get their Formcycle `[%field%]` and
   * CodBi `<[reference]>` placeholders resolved.
   *
   * @param config    The JSON-Config to resolve each EP in.
   * @param reference The element the config belongs to — context for `<[this]>` and for the scope of
   *                  `<[selector]>` field references.
   *
   * @returns A {@link Promise } resolving the resolved config.*/
  public resolveEP(
    config: { [key: string]: unknown },
    reference?: Element | null,
  ): Promise<{ [key: string]: unknown }> {
    return new Promise((resolve, reject) => {
      try {
        let cntPromises = 0;

        for (const key in config) {
          // Process keys that've been added to the config only.
          if (!Number.isNaN(key) && Object.prototype.hasOwnProperty.call(config, key)) {
            if (Array.isArray(config[key])) {
              for (let i = 0; i < (config[key] as []).length; i++) {
                if (typeof (config[key] as [])[i] === "string") {
                  const candidate: string | undefined = (config[key] as [])[i];

                  if (candidate !== undefined) {
                    const outermostEP = this.getOutermostEP(candidate);

                    if (outermostEP === null) {
                      // No element placeholder — still resolve Formcycle [%field%] and CodBi <[field]>
                      // placeholders so a plain parameter like "[%tfVorname%]" or "<[.tfVorname]>"
                      // yields the referenced field's value.
                      (config[key] as [])[i] = this.resolveParameterPlaceholders(candidate, reference);
                      continue;
                    }

                    if (outermostEP !== null) {
                      if (this.registeredEP(outermostEP.keyPlaceholder) !== undefined) {
                        cntPromises++;

                        this.checkEPOverride(outermostEP.keyPlaceholder.toLowerCase()).then(() => {
                          this.resolveEPParams(this.splitUnbracedParams(outermostEP.params), reference)
                            .then((real) => {
                              const epResult = this.availableEPs[outermostEP.keyPlaceholder.toLowerCase()](
                                outermostEP.params === "" ? new Array<string>() : real,
                              );

                              if (epResult instanceof Promise) {
                                epResult
                                  .then((real) => {
                                    (config[key] as []).splice(i, 1, ...(real as []));

                                    config[key] = (config[key] as []).filter((item) => item !== candidate);

                                    if (--cntPromises === 0) {
                                      resolve(config);
                                    }
                                  })
                                  .catch((X: unknown) => {
                                    reject(X);
                                  });
                              } else {
                                (config[key] as []).splice(i, 1, ...(epResult as []));

                                config[key] = (config[key] as []).filter((item) => item !== candidate);

                                if (--cntPromises === 0) {
                                  resolve(config);
                                }
                              }
                            })
                            .catch((X: unknown) => {
                              reject(X);
                            });
                        });
                      } else {
                        // Set counter for asynchronous download of EP code.
                        cntPromises++;

                        getJQuery().ajax({
                          url: `${this.baseURL}plugin?name=CodBi_LocalAPIDoc`,
                          type: "GET",
                          headers: {
                            "X-Action": "Code",
                            "X-ActionDetail": "Elementplaceholder",
                            "X-Element": outermostEP.keyPlaceholder.trim().toLowerCase(),
                          },
                          success: async (response) => {
                            if (response.result === "NONE") {
                              // Unknown EP — keep the original value and settle instead of hanging.
                              if (--cntPromises === 0) {
                                resolve(config);
                              }

                              return;
                            }

                            await this.importRemoteModule(response.result);
                            // Promises counter for this already set in advance 'cause of asynchronous download of EP code.
                            this.resolveEPParams(this.splitUnbracedParams(outermostEP.params), reference)
                              .then((real) => {
                                const ep = this.registeredEP(outermostEP.keyPlaceholder);
                                if (ep === undefined) {
                                  this.reportUnregisteredEP(outermostEP.keyPlaceholder);

                                  if (--cntPromises === 0) {
                                    resolve(config);
                                  }

                                  return;
                                }
                                const epResult = ep(outermostEP.params === "" ? new Array<string>() : real);

                                if (epResult instanceof Promise) {
                                  epResult
                                    .then((real) => {
                                      (config[key] as []).splice(i, 1, ...(real as []));
                                      config[key] = (config[key] as []).filter((item) => item !== candidate);

                                      if (--cntPromises === 0) {
                                        resolve(config);
                                      }
                                    })
                                    .catch((X: unknown) => {
                                      reject(X);
                                    });
                                } else {
                                  (config[key] as []).splice(i, 1, ...(epResult as []));

                                  config[key] = (config[key] as []).filter((item) => item !== candidate);

                                  if (--cntPromises === 0) {
                                    resolve(config);
                                  }
                                }
                              })
                              .catch((X: unknown) => {
                                reject(X);
                              });
                          },
                          error: () => {
                            // Lookup failed — keep the original value and settle instead of hanging.
                            if (--cntPromises === 0) {
                              resolve(config);
                            }
                          },
                        });
                      }
                    }
                  }
                }
              }
            } else {
              if (config[key] === null || config[key] === undefined) {
                continue;
              }

              const outermostEP = this.getOutermostEP(config[key] as string);

              if (outermostEP === null) {
                // No element placeholder — resolve Formcycle [%field%] and CodBi <[field]>
                // placeholders in the plain value.
                config[key] = this.resolveParameterPlaceholders(config[key] as string, reference);
                continue;
              }

              if (outermostEP !== null) {
                if (this.registeredEP(outermostEP.keyPlaceholder) !== undefined) {
                  cntPromises++;

                  this.checkEPOverride(outermostEP.keyPlaceholder.toLowerCase()).then(() => {
                    this.resolveEPParams(this.splitUnbracedParams(outermostEP.params), reference)
                      .then((real) => {
                        const ep = this.registeredEP(outermostEP.keyPlaceholder);
                        if (ep === undefined) {
                          this.reportUnregisteredEP(outermostEP.keyPlaceholder);

                          if (--cntPromises === 0) {
                            resolve(config);
                          }

                          return;
                        }
                        const epResult = ep(outermostEP.params === "" ? new Array<string>() : real);
                        // If parameter is a single element placeholder...
                        if (epResult instanceof Promise) {
                          epResult
                            .then((real) => {
                              config[key] = real;

                              if (--cntPromises === 0) {
                                resolve(config);
                              }
                            })
                            .catch((X: unknown) => {
                              reject(X);
                            });
                        } else {
                          // If parameter is not an array and contains no element placeholder...
                          config[key] = epResult;

                          if (--cntPromises === 0) {
                            resolve(config);
                          }
                        }
                      })
                      // A failing parameter resolution (an unresolvable NESTED placeholder) must reject
                      // this promise instead of leaving it pending — a pending promise kept the
                      // element's CodBi loader forever.
                      .catch((X: unknown) => reject(X));
                  });
                } else {
                  // #region Fix CSS recognized as an element placeholder bug.
                  if (
                    outermostEP.keyPlaceholder.indexOf("{") !== -1 ||
                    outermostEP.keyPlaceholder.indexOf("}") !== -1
                  ) {
                    continue;
                  }
                  // #endregion Fix CSS recognized as an element placeholder bug.
                  // Set counter for asynchronous download of EP code.
                  cntPromises++;

                  getJQuery().ajax({
                    url: `${this.baseURL}plugin?name=CodBi_LocalAPIDoc`,
                    type: "GET",
                    headers: {
                      "X-Action": "Code",
                      "X-ActionDetail": "Elementplaceholder",
                      "X-Element": outermostEP.keyPlaceholder.trim().toLowerCase(),
                    },
                    success: async (response) => {
                      if (response.result === "NONE") {
                        // Unknown EP — keep the original value and settle instead of hanging.
                        if (--cntPromises === 0) {
                          resolve(config);
                        }

                        return;
                      }

                      await this.importRemoteModule(response.result);

                      this.resolveEPParams(this.splitUnbracedParams(outermostEP.params), reference).then((real) => {
                        // The imported code must have registered the placeholder; a code row that is
                        // empty or registers a different id used to throw here (reported).
                        const ep = this.registeredEP(outermostEP.keyPlaceholder);
                        if (ep === undefined) {
                          this.reportUnregisteredEP(outermostEP.keyPlaceholder);

                          if (--cntPromises === 0) {
                            resolve(config);
                          }

                          return;
                        }
                        const epResult = ep(outermostEP.params === "" ? new Array<string>() : real);
                        // If parameter is a single element placeholder...
                        if (epResult instanceof Promise) {
                          epResult
                            .then((real) => {
                              config[key] = real;

                              if (--cntPromises === 0) {
                                resolve(config);
                              }
                            })
                            .catch((X: unknown) => {
                              reject(X);
                            });
                        } else {
                          // If parameter is not an array and contains no element placeholder...
                          config[key] = epResult;

                          if (--cntPromises === 0) {
                            resolve(config);
                          }
                        }
                      });
                    },
                    error: () => {
                      // Lookup failed — keep the original value and settle instead of hanging.
                      if (--cntPromises === 0) {
                        resolve(config);
                      }
                    },
                  });
                }
              }
            }
          }
        }

        if (cntPromises === 0) {
          resolve(config);
        }
      } catch (X: unknown) {
        reject(X);
      }
    });
  }
  /**
   * Invokes {@link CodBi.resolveEP } in order to retrieve the
   * given {@link elementPlaceholder }.
   *
   * @param elementPlaceholder The **e**lement **p**laceholder to resolve (case insensitive).
   *
   * @returns A JSON ({ toResolve : ... }) containing the resolution result in
   *          it's property 'toResolve'.*/
  public retrieveEPValue(elementPlaceholder: string): { toResolve: unknown } {
    // biome-ignore lint/style/noParameterAssign: Reassignment resolves the necessity to define a new constant.
    elementPlaceholder = elementPlaceholder.toLowerCase();

    const result = { toResolve: [elementPlaceholder] };

    this.resolveEP({ toResolve: [elementPlaceholder] });

    return result;
  }
  /**
   * Applies the method {@link toApply } on all {@link Element }s within the
   * document that correspond to the specified {@link targets }.
   * The parameter {@link targets } is a TSV (basically multiple CSS-Selectors )
   * that're separated by a tilde.
   *
   * @param targets The TSV specifying the {@link Element }s to invoke the
   *                method {@link toApply } on.
   * @param toApply The method to apply on each {@link Element } specified by
   *                the {@link targets }.
   */
  public apply(targets: string, toApply: (target: Element) => undefined): undefined {
    for (const selector of targets.split("~")) {
      for (const target of document.querySelectorAll(selector)) {
        toApply(target);
      }
    }
  }
  /**
   * Re-queries a DOM element if it has been detached (e.g. due to FORMCYCLE re-rendering
   * during async EP resolution). Handles repeatable containers where IDs may be suffixed.
   *
   * @param original The originally captured element reference.
   * @returns The connected element if found, otherwise the original reference. */
  protected reQueryIfDetached(original: Element): Element {
    if ((original as HTMLElement).isConnected) {
      return original;
    }

    const id = (original as HTMLElement).id;
    const dataName = original.getAttribute("data-name");

    // Try exact ID match first (non-repeatable case).
    if (id) {
      const byId = document.getElementById(id);
      if (byId) {
        return byId;
      }
      // Try ID-prefix match for repeatable containers (e.g. xi-txt-29 → xi-txt-29__1).
      const byPrefix = document.querySelector(`[id^="${id}__"]`);
      if (byPrefix) {
        return byPrefix;
      }
    }

    // Try data-name match.
    if (dataName) {
      const byName = document.querySelector(`[data-name="${dataName}"]`);
      if (byName) {
        return byName;
      }
    }

    return original;
  }
  /**
   * Registered a new functionality with the specified {@params id}.
   *
   * Element applicability metadata is NOT passed here: use {@link CodBi.describeFunctionality }
   * (optionally before this call — it is buffered and merged on registration), the
   * `@SupportedFormelementtype` decorator, or the published `funcMeta` channel instead.
   *
   * @param id    The {@link string } identifying the new functionality
   *              in {@CodBi.functionalities}.
   * @param init  The method to incorporating the new functionality.
   *
   * @return **TRUE** on successful registration, otherwise **FALSE**. */
  public registerFunctionality(id: string, init: (toLoad: unknown, toProcess: Element) => unknown): boolean {
    // biome-ignore lint/style/noParameterAssign: Reassignment resolves the necessity to define a new constant.
    id = id.toLowerCase();

    if (this.functionalities.has(id)) {
      console.info(`[[ CodBi / Discard ] Functionality (${id}) is already registered. Replacement discarded. ]`);

      return false;
    }

    this.functionalities.set(id, init);
    // #region Capture the functionality's metadata described BEFORE registration (see describeFunctionality) without affecting behaviour.
    const providedMeta = this.pendingFunctionalityMeta[id];

    if (providedMeta) {
      this.availableFunctionalityMeta[id] = CodBi.normalizeFunctionalityMeta(providedMeta, "runtime");

      delete this.pendingFunctionalityMeta[id];
    }
    // #endregion Capture the functionality's metadata described BEFORE registration (see describeFunctionality) without affecting behaviour.

    for (const element of document.querySelectorAll(`[data-cb-checked*="${id.toLowerCase()}"]`)) {
      element.setAttribute("data-cb-checked", element.getAttribute("data-cb-checked").replace(id.toLowerCase(), ""));
    }

    return true;
  }
  /**
   * Extends (replaces) a given functionality so that the new one is invoked instead of the former one.
   * The original functionality is passed as a third parameter to the **init** callback so it can be
   * called optionally from within the new implementation.
   * If a functionality with the given **id** hasn't been registered yet the new one will be registered using
   * {@link CodBi.registerFunctionality }.
   *
   * @param id    See {@link CodBi.registerFunctionality }.
   * @param init  The new functionality. Receives **toLoad**, **toProcess**, and the **original** function.
   *
   * @returns **TRUE** if an extension took place or **FALSE** if a regular registration was performed. */
  public extendFunctionality(
    id: string,
    init: (toLoad: unknown, toProcess: Element, original: (toLoad: unknown, toProcess: Element) => unknown) => unknown,
  ): boolean {
    // biome-ignore lint/style/noParameterAssign: Reassignment resolves the necessity to define a new constant.
    id = id.toLowerCase();

    if (!this.functionalities.has(id)) {
      this.registerFunctionality(id, init);

      this.reportInfo(`Functionality to extend (${id}) has not been registered. Registered as a new one instead.`);

      return false;
    }

    const formerFunctionality = this.functionalities.get(id);

    this.functionalities.set(id, (toLoad: unknown, toProcess: Element) => {
      return init(toLoad, toProcess, formerFunctionality);
    });

    return true;
  }
  /**
   * Extracts all **E**lement **P**laceholders used within a CodBi-Attribute's value with nesting supported.
   * Those placeholders are of following format { placeholder e.g. HTML.Text.Mapper > Parameter SSV }.
   *
   * @param toExtractFrom The CodBi-Attributes's string to extract the **E**lement **P**laceholders from.
   *
   * @return The listing of **E**lement **P**laceholders that were found in the string **toExtractFrom**. */
  public extractEPs(toExtractFrom: string): string[] {
    const result: string[] = [];
    const segmentStartStack: number[] = []; // Indices of segments

    let currentSegmentStart = 0; // Index of the current segment's start

    for (let i = 0; i < toExtractFrom.length; i++) {
      const char = toExtractFrom[i];
      // Skip escaped curly braces (preceded by °).
      if ((char === "{" || char === "}") && i > 0 && toExtractFrom[i - 1] === "°") {
        // If currently inside a segment, treat the °{ as literal text, not as brace.
        continue;
      }

      switch (char) {
        case "{":
          segmentStartStack.push(currentSegmentStart);
          currentSegmentStart = i + 1;
          break;
        case "}":
          if (segmentStartStack.length > 0) {
            currentSegmentStart = segmentStartStack.pop();
          } else {
            // Opening without closing curly brace encountered. Move on.
            currentSegmentStart = i + 1;
          }
          break;
        case ">":
          if (segmentStartStack.length > 0) {
            const leftPart = toExtractFrom.substring(currentSegmentStart, i).trim();

            if (leftPart.length > 0) {
              result.push(leftPart);
            }
            currentSegmentStart = i + 1;
          } else {
            // '>' encountered outside any segment defined by '{'
            currentSegmentStart = i + 1;
          }
          break;
        default:
          // If not in any segment (stack is empty), move the current segment start
          // This effectively skips characters that are not part of an EP definition
          if (segmentStartStack.length === 0) {
            currentSegmentStart = i + 1;
          }

          break;
      }
    }

    return result;
  }
  /**
   * Loads a configuration as a JSON by applying it to the {@link Element }s defined in it's targets attribute
   * (a tilde separated list of CSS-Selectors). All other properties define the tagged {@link Element }'s
   * CodBi-Attributes (e.g. **FUNC** will become **data-cb-FUNC** on the {@link Element }.
   *
   * Prior to applying the new attributes to the {@link Element }s the **FUNC** property of the **toLoad** will be
   * inspected in order to spot any functionalities that're not yet loaded and missing code fragments be loaded from
   * the **Formcycle**-Server. The same process will be used on every other property, except of **targets** to identify
   * **e**lement **p**laceholders and load missing code fragments prior to applying any new attribute on any
   * {@link Element }.
   *
   * @param toLoad The CodBi-Configuration to apply onto the **target**ed {@link Element }s.
   *
   * @returns A {@link Promise < void >} indicating when the operation including loading missing code fragments has
   *          been completed. */
  public async loadConfig(toLoad: { targets: string }): Promise<void> {
    // biome-ignore lint/suspicious/noAsyncPromiseExecutor: Necessary to await download of code in order to apply attributes afterwards.
    return new Promise(async (resolve) => {
      // #region Check dependencies
      for (const key in toLoad) {
        // Metadata keys (e.g. `supportedFormelementtypes`) are consumed by the code generator /
        // designer and must never be treated as CodBi parameters.
        if (isStandardConfigMetadataKey(key)) {
          continue;
        }
        if (key === "FUNC") {
          for (const functionality of toLoad[key].split(",")) {
            if (!this.functionalities.has(functionality.toLowerCase().trim())) {
              // If functionality is missing, try loading from file resource first, fall back to DB.
              await new Promise<void>((resolve) => {
                getJQuery().ajax({
                  url: `${this.baseURL}plugin?name=CodBi_LocalAPIDoc`,
                  type: "GET",
                  headers: {
                    "X-Action": "Code",
                    "X-ActionDetail": "Functionality",
                    "X-Element": functionality.trim().toLowerCase(),
                  },
                  success: async (response) => {
                    if (response.result !== "NONE") {
                      await this.importRemoteModule(response.result);
                      resolve();
                    } else {
                      // Not in DB — try file resource.
                      const toLoad = document.createElement("script");

                      toLoad.src = `${this.resourceBase}${functionality.trim().toLowerCase()}.js`;
                      toLoad.type = "module";
                      toLoad.onload = () => resolve();
                      toLoad.onerror = () => resolve();
                      document.head.appendChild(toLoad);
                    }
                  },
                  error: () => resolve(),
                });
              });
              // A standard configuration whose functionality never became available would write its
              // `data-cb-*` attributes onto the elements and STILL do nothing at runtime (the
              // functionality is looked up in `checkAttributes`, which silently skips unknown ids).
              // Report it instead of failing invisibly.
              if (!this.functionalities.has(functionality.toLowerCase().trim())) {
                console.warn(
                  `[[ CodBi / Warning ] The functionality "${functionality.trim()}" required by the standard configuration targeting "${toLoad.targets}" could not be loaded. Neither the plugin resources nor the CodBi_LocalAPIDoc database provided its code — a stale build or a missing API-doc sync is the usual cause. ]`,
                );
              }
            }
          }
        } else {
          if (key === "targets") {
            continue;
          }

          for (const ep of this.extractEPs(toLoad[key])) {
            if (!(ep.trim().toLowerCase() in this.availableEPs)) {
              await new Promise<void>((resolve) => {
                getJQuery().ajax({
                  url: `${this.baseURL}plugin?name=CodBi_LocalAPIDoc`,
                  type: "GET",
                  headers: {
                    "X-Action": "Code",
                    "X-ActionDetail": "Elementplaceholder",
                    "X-Element": ep.trim().toLowerCase(),
                  },
                  success: async (response) => {
                    if (response.result !== "NONE") {
                      await this.importRemoteModule(response.result);
                      resolve();
                    } else {
                      // Not in DB — try file resource.
                      const toLoad = document.createElement("script");
                      toLoad.src = `${this.resourceBase}${ep.trim().toLowerCase()}.js`;
                      toLoad.type = "module";
                      toLoad.async = true;
                      toLoad.onload = () => resolve();
                      toLoad.onerror = () => resolve();
                      document.head.appendChild(toLoad);
                    }
                  },
                  error: () => resolve(),
                });
              });
            }
          }
        }
      }
      // #endregion Check dependencies
      // #region Apply attributes
      const globals: { [key: string]: string } = {};

      for (const selTarget of toLoad.targets.split("~")) {
        if (this.configs.indexOf(selTarget) !== -1) {
          console.info(
            `[[ CodBi / Discard ] Standard-Configuration CSS-Class ${selTarget} has already been used for appliance. Discarding application. ]`,
          );

          continue;
        }

        this.configs.push(selTarget);

        for (const target of document.querySelectorAll(selTarget)) {
          if (target) {
            // #region Check for global overrides.
            for (const key in toLoad) {
              if (key.toLowerCase() === "func") {
                for (const functionality of toLoad[key].split(",")) {
                  const specificGlobals = this.extractGlobalParameter(functionality.toLowerCase().trim());

                  if (specificGlobals) {
                    for (const entry in specificGlobals) {
                      globals[entry] = specificGlobals[entry];
                    }
                  }
                }
              }
            }
            // #endregion Check for global overrides.
            // The attributes belong on the element the FUNC can actually process. A standard-configuration
            // CSS class may be rendered onto a WRAPPER around the control, though (e.g.
            // `CodBi_NoFutureDate` on the date field's container): the class then matched the wrapper
            // and the functionality — `Date.Min` requires an `<input>` — was applied to an element that
            // rejects it, so the configuration silently did nothing. See
            // {@link configAttributeCarriers}.
            for (const carrier of this.configAttributeCarriers(target)) {
              for (const key in toLoad) {
                // Metadata keys (e.g. `supportedFormelementtypes`) must never be written as `data-cb-*`
                // attributes on the targeted elements.
                if (isStandardConfigMetadataKey(key)) {
                  continue;
                }
                if (key.toLowerCase() === "func" && carrier.hasAttribute("data-cb-func")) {
                  carrier.setAttribute(
                    "data-cb-func",
                    globals[key.toLowerCase()]
                      ? `${globals[key.toLowerCase()]},${carrier.getAttribute("data-cb-func")}`
                      : // biome-ignore lint/suspicious/noExplicitAny: <explanation>
                        `${(toLoad as any)[key]},${carrier.getAttribute("data-cb-func")}`,
                  );

                  continue;
                }

                if (key !== "targets" && !carrier.hasAttribute(`data-cb-${key}`)) {
                  carrier.setAttribute(
                    `data-cb-${key}`,
                    globals[key.toLowerCase()] ? globals[key.toLowerCase()] : (toLoad as unknown)[key],
                  );
                }
              }
            }
          }
        }
      }
      // #endregion Apply attributes
      if (this.formReady) {
        await this.checkAttributes();
      }
      resolve();
    });
  }
  /**
   * The element(s) that receive a configuration's `data-cb-*` attributes.
   *
   * Normally the matched target itself. When a standard-configuration CSS class is rendered onto a
   * WRAPPER around the actual control, though, that target is not a control at all — while most
   * functionalities (e.g. `Date.Min`, `HTML.Input.Cleave`) require one, so the configuration would be
   * applied to an element that rejects it and silently do nothing. In that case the SINGLE form
   * control contained in the wrapper is used instead.
   *
   * Targets that ARE controls, and container-like targets (`fieldset`, `form`, `body`, `head`, `html`
   * — e.g. the panel/accordion classes, which are scoped to a whole section), are returned unchanged,
   * so a class spanning many fields never leaks its functionality onto unrelated controls.
   *
   * @param target The element matched by the configuration's `targets` selector.
   * @returns The element(s) the configuration attributes are written to.
   */
  protected configAttributeCarriers(target: Element): Element[] {
    const controlSelector = "input, select, textarea, button";
    if (target.matches(controlSelector) || target.matches("fieldset, form, body, head, html")) {
      return [target];
    }
    const controls = Array.from(target.querySelectorAll(controlSelector));
    return controls.length === 1 ? [controls[0]] : [target];
  }
  /**
   * Performs a call to {@link DBC.loadConfig } for each {targets:string} in **toLoad**.
   *
   * @param toLoad See {@link DBC.loadConfig }. */
  public loadConfigs(toLoad: Array<{ targets: string; [key: string]: unknown }>): void {
    for (const config of toLoad) {
      this.loadConfig(config);
    }
  }
  /**
   * Turns a `data-cb-*` attribute value into either the plain string or — when it contains commas —
   * an array of trimmed entries. Commas inside a CodBi `<[field reference]>` are NOT separators, so a
   * reference may carry a CSS selector list without being torn apart.
   *
   * @param value The raw attribute value.
   *
   * @returns The plain value, an array of trimmed entries, or the brace-escaped value for `^`-prefixed
   *          attributes (see {@link CodBi.getOutermostEP }). */
  protected parseAttributeValue(value: string): unknown {
    // A leading "^" escapes the value: no CSV splitting and braces are not treated as EP markers.
    if (value[0] === "^") {
      return value.substring(1).replace(/\{/g, "°{").replace(/\}/g, "°}");
    }

    const parts: Array<string> = [];
    let current = "";
    let referenceDepth = 0;

    for (let i = 0; i < value.length; i++) {
      const char = value[i];

      if (char === "<" && value[i + 1] === "[") {
        referenceDepth++;
        current += "<[";
        i++;
      } else if (char === "]" && referenceDepth > 0 && value[i + 1] === ">") {
        referenceDepth--;
        current += "]>";
        i++;
      } else if (char === "," && referenceDepth === 0) {
        parts.push(current.trim());
        current = "";
      } else {
        current += char;
      }
    }

    parts.push(current.trim());

    return parts.length > 1 ? parts : value;
  }
  /**
   * Retrieves the Attributes out of the given {@link Element } **toExtractFrom** that are related
   * to the CodBi (**data-cb-** prefixed).
   * Those attributes may contain **E**lement **P**laceholder that are introduced by an
   * {@link DBC.nestingBraces.opening } brace. The placeholder and it's optional parameter are separated
   *
   * @param toExtractFrom The {@link Element } to extract the CodBi-Attributes from.
   *
   * @returns The {[key: string]: unknown } containing the attribute names and values. */
  protected extractCBAttributes(toExtractFrom: Element): { [key: string]: unknown } {
    const codbiAttributes: { [key: string]: unknown } = {};

    for (const candidate of toExtractFrom.attributes) {
      // Consider only CodBi non system attributes.
      if (
        candidate.name.trim() !== "cbfunc" &&
        candidate.name.trim() !== "cbapply" &&
        candidate.name.trim() !== "data-cb-func" &&
        candidate.name.trim() !== "data-cb-apply" &&
        candidate.name.substring(0, 8) === "data-cb-"
      ) {
        codbiAttributes[candidate.name.substring(8)] = this.parseAttributeValue(candidate.value);
      }
    }

    return codbiAttributes;
  }
  /**
   * Merges **a** with **b** overwriting all properties in **a** that're existent in both. Properties that exist in **b**
   * will be added to **a**.
   *
   * @param a The {[key: string]: unknown } to merge.
   * @param b The {[key: string]: unknown } to merge.
   *
   * @returns **a** merged with **b**. */
  protected mergeParameter(a: { [key: string]: unknown }, b: { [key: string]: unknown }): { [key: string]: unknown } {
    const result: { [key: string]: unknown } = a;

    for (const key in b) {
      if (Object.defineProperty.hasOwnProperty.call(b, key)) {
        result[key] = b[key];
      }
    }

    return result;
  }
  /**
   * Retrieves all parameter that're globally available for the specified "namespace".
   * Those got to be underscore-separated (e.g. Date_Frame_MaxField) when entered in the "Variables" section
   * of the GUI. Transforming dot-separated to underscore-separated an vice versa is handled automatically.
   *
   * @param namespace The {@link string }-prefix a global parameter has to be tagged with to be retrieved.
   *
   * @param return The {[key : string] : string } of the requested global parameters. */
  protected extractGlobalParameter(namespace: string): { [key: string]: string | null } {
    const result: { [key: string]: string } = {};

    for (const parameter of document.querySelectorAll("[ data-name ]")) {
      const completeName = parameter.getAttribute("data-name")?.toLowerCase();
      if (completeName.indexOf(namespace.toLowerCase().replace(/\./g, "_")) !== -1) {
        const parameterName = parameter.getAttribute("data-name");
        result[parameterName.substring(parameterName?.lastIndexOf("_") + 1).toLocaleLowerCase()] =
          parameter.getAttribute("value");
      }
    }

    return result;
  }
  /**
   * Determines whether the loading animation shall be shown for the given {@link Element }, taking
   * every disabling level into account. The most specific switch always wins:
   *
   * 1. **Per-element** `data-cb-LOADER` / `cbLOADER` attribute set to `"none"` disables the loader
   *    for this element only (highest priority).
   * 2. **Form-level** `window.codbiSettings.disableFormLoader` (the form's CodBi panel switch)
   *    disables it for ALL CodBi elements of the form.
   * 3. **Global** `window.codbiSettings.disableLoader` (the plugin property) disables it everywhere.
   *
   * @param element The element to check.
   * @returns `true` when the loading animation must be suppressed for {@link element}, `false` otherwise.
   */
  protected loaderDisabledFor(element: Element): boolean {
    if (
      element
        .getAttribute(element.hasAttribute("cbLOADER") ? "cbLOADER" : "data-cb-LOADER")
        ?.toLocaleLowerCase()
        .trim() === "none"
    ) {
      return true;
    }
    const settings = window.codbiSettings;
    return settings?.disableFormLoader === true || settings?.disableLoader === true;
  }
  /**
   * Injects the {@link CodBiLogo } and a CSS loading animation after the given {@link destination }.
   *
   * @param destination The {@link Element } that shall precede the {@link CodBiLogo }. */
  public injectLoadingAnim(destination: Element): void {
    const loaderSelector = `.cCodBiLoader[cbFOR="${(destination as HTMLElement).getAttribute("data-name")}"]`;
    // Already animated? The per-element map is authoritative (position-independent).
    if (this.loaderByTarget.get(destination)?.isConnected === true) {
      return;
    }
    if (
      XFC_METADATA.requestType === "print" ||
      // Document-wide on purpose: a functionality may have MOVED the element into a wrapper, so the
      // loader of a previous run is no longer a sibling. Without this a second run injected a SECOND
      // loader into the new wrapper.
      document.querySelector(loaderSelector) !== null
    ) {
      return; // Don't inject a loader if there is already one present for this element.
    }

    const container = document.createElement("div");

    container.setAttribute("cbFOR", (destination as HTMLElement).getAttribute("data-name"));
    container.style.marginLeft = "auto";
    container.style.display = "flex";
    container.style.position = "relative";
    container.style.marginTop = "-5%";

    container.classList.add("cCodBiLoader");

    const loader = document.createElement("div");

    loader.style.width = "10%";
    loader.classList.add("CodBiLoader_Spinner");

    container.appendChild(loader);

    const svg = document.createElement("svg");

    svg.style.margin = "2%";
    svg.innerHTML = CodBiLogo();

    destination.parentElement.appendChild(container);

    const innerSVG: SVGSVGElement | null = svg.querySelector("svg");

    if (innerSVG === null) {
      return;
    }

    innerSVG.style.boxShadow = "0 0 .5em black";
    innerSVG.style.borderRadius = ".5em";
    innerSVG.style.backgroundColor = "white";
    innerSVG.style.width = "25%";
    innerSVG.style.height = "fit-content";
    innerSVG.style.padding = "0";
    innerSVG.style.paddingRight = ".1em";

    innerSVG.classList.add("CodBi_Logo", "CodBiLoader");
  }
  /**
   * Removes all {@link Element }s of CSS-Class-**cCodBiLoader** out of the one **toRemoveFrom**.
   *
   * @param toRemoveFrom The {@link Element } all CSS-Class-**cCodBiLoader** shall be remove from. */
  public removeLoaderAnim(toRemoveFrom: Element): void {
    const selector = `.cCodBiLoader[cbFOR="${toRemoveFrom.getAttribute("data-name")}"]`;

    // 1) The loader registered for THIS element — works no matter where the element (or its loader)
    //    was moved to. A standard configuration targets an inner CARRIER element, so `data-name` can
    //    even be missing; the map still resolves it.
    const mapped = this.loaderByTarget.get(toRemoveFrom);

    if (mapped !== undefined) {
      mapped.remove();
      this.loaderByTarget.delete(toRemoveFrom);
    }

    // 2) Selector sweep: also clears duplicates left by multi-functionality elements or DOM cloning.
    //    Searched in the WHOLE DOCUMENT, not only in `parentElement`, because a functionality may MOVE
    //    the element into a wrapper of its own (`parent.insertBefore(wrapper, toProcess);
    //    wrapper.appendChild(toProcess)`), which made the old parent-only lookup miss the loader.
    const loaders = (toRemoveFrom.parentElement ?? document).querySelectorAll(selector);
    const fallback = loaders.length === 0 ? document.querySelectorAll(selector) : loaders;

    for (const loader of Array.from(fallback)) {
      loader.remove();
    }
  }
  /**
   * Marks the loader animation of the given {@link Element } as erroneous by switching
   * the spinner to a red pulsating state. The loader remains visible to indicate which
   * element caused the error.
   *
   * @param toMarkError The {@link Element } whose loader shall be marked as erroneous. */
  public markLoaderError(toMarkError: Element): void {
    const selector = `.cCodBiLoader[cbFOR="${toMarkError.getAttribute("data-name")}"]`;
    // Same reasoning as removeLoaderAnim: the element may have been MOVED into a wrapper (or the
    // configuration applied it to an inner carrier), so the registered loader is the reliable handle.
    const loaderAnimation =
      this.loaderByTarget.get(toMarkError) ??
      toMarkError.parentElement?.querySelector(selector) ??
      document.querySelector(selector);

    if (loaderAnimation === null || loaderAnimation === undefined) {
      return;
    }

    const spinner = loaderAnimation.querySelector(".CodBiLoader_Spinner");
    if (spinner) {
      spinner.classList.add("CodBi_Error");
    }
  }
  /**
   * Processes all {@link Element }s that're tagged with a certain
   * Attribute (**data-cb-func**) in order to activate CodBi-Functionalities.
   * The Attribute **data-cb-func** is a CSV containing all CodBi-Functionalities to
   * activate.
   *
   * When having found an {@link Element } this methods will look for all
   * attributes named **data-cb-...**. When activating a CodBi-Functionality for an
   * {@link Element } those attributes will be passed as a Key/Value-JSON to the
   * functionality with the **data-cb-** prefix removed from the keys.
   *
   * This method also looks for global variables related to the functionality to be used. Those may be specified
   * in the GUI's "Variables" section and got to be prefixed with the functionality's name (using underscores
   * instead of dots separators however (e.g. time.frame becomes time_frame)) followed by the variable's name without
   * the **data-cb-** prefix (e.g. Time_Frame_MaxField).
   * For being useful to define values that're common to multiple functionalities but still pertain the possibility
   * to overwrite those values when needed, global variables have the least precedence and will be overwritten by
   * the ones the {@link Element } has.
   *
   * The attribute **data-cb-apply** may be used to apply all global variables and all attributes of the
   * {@link Element }s to the ones specified by the CSS-Selector-TSV, which is this attribute's value
   * (take care to use **data-org-name** in CSS-Attribute-Selectors in order for the application to also work in
   * repetitive containers).
   * Global variables and those received from the original {@link Element } may be overwritten simply by re-specifying
   * the variable-attribute on the {@link Element}s **data-cb-apply** refers to where suitable.
   *
   * The **data-cb-Loader** attribute, if set to "none" (case insensitive), does deactivate the loader-animation only,
   * not the disabling if {@link HTMLInputElement }s as long as the tagged {@link Element } hasn't been processed.
   *
   * > **CAUTION: The suspension of processing will also result in delaying the disabling for input of all further
   * elements.**
   *
   * @throws A {@link CodBiError } when the processing of an {@link Element } throws one.
   *
   * @returns A {@link Promise < boolean >} that resolves a soon as all {@link Elements } where initially processed
   *          and the application of functionalities as the retrieval of **E**lement **P**laceholder values has been
   *          triggered. */
  public checkAttributes(): Promise<boolean> {
    // biome-ignore lint/suspicious/noAssignInExpressions: No confusion.
    // biome-ignore lint/suspicious/noAsyncPromiseExecutor: Necessary to await DB override checks before invoking functionalities.
    return (this.currentAttributeCheck = new Promise(async (resolve) => {
      this.checkingAttributes = true;

      let cntPromises = 0;

      const toCheck = document.querySelectorAll("[data-cb-func]");

      for (const toProcess of document.querySelectorAll("[data-cb-func]")) {
        for (const functionality of toProcess.getAttribute("data-cb-func").split(",")) {
          // #region Process [data-cb-checked] in order to prevent double appliance of functionalities.
          if (toProcess.hasAttribute("data-cb-checked")) {
            if (toProcess.getAttribute("data-cb-checked").indexOf(functionality.toLowerCase().trim()) !== -1) {
              continue;
            }

            toProcess.setAttribute(
              "data-cb-checked",
              `${toProcess.getAttribute("data-cb-checked")} ${functionality.toLowerCase().trim()}`,
            );
          } else {
            toProcess.setAttribute("data-cb-checked", `${functionality.toLowerCase().trim()}`);
          }
          // #region Process [data-cb-checked] in order to prevent double appliance of functionalities.
          // Assign taking global-variables into consideration.
          let codbiAttributes: { [key: string]: unknown } = this.mergeParameter(
            this.extractGlobalParameter(functionality),
            this.extractCBAttributes(toProcess),
          );

          let toInvoke = this.functionalities.get(functionality.toLowerCase().trim());
          // If the functionality is a registered one...
          if (toInvoke) {
            cntPromises++;
            // #region Check DB for override (once per functionality).
            const funcKey = functionality.toLowerCase().trim();

            if (!this.dbOverrideChecked.has(funcKey)) {
              this.dbOverrideChecked.add(funcKey);

              await new Promise<void>((resolve) => {
                getJQuery().ajax({
                  url: `${this.baseURL}plugin?name=CodBi_LocalAPIDoc`,
                  type: "GET",
                  headers: {
                    "X-Action": "Code",
                    "X-ActionDetail": "Functionality",
                    "X-Element": funcKey,
                  },
                  success: async (response) => {
                    if (response.result !== "NONE") {
                      try {
                        await this.importRemoteModule(response.result);
                      } catch (error) {
                        // Never leave this promise pending — the whole element would stay in its
                        // "Processing" state (and keep its loader) without a single error message.
                        console.warn(
                          `[CodBi] The stored code of the functionality '${funcKey}' could not be loaded`,
                          error,
                        );
                      }
                    }

                    resolve();
                  },
                  error: () => resolve(),
                });
              });

              toInvoke = this.functionalities.get(funcKey);
            }
            // #endregion Check DB for override (once per functionality).
            // #region  Show loading animations and disable input as long as CodBi-Code for that element hasn't loaded,
            //          if not deactivated.
            if (!this.loaderDisabledFor(toProcess) && toProcess.tagName !== "HEAD") {
              this.injectLoadingAnim(toProcess);
            }
            // #endregion Show loading animations and disable input as long as CodBi-Code for that element hasn't loaded,
            //            if not deactivated.
            toProcess.classList.add("Processing", "CodBi");

            // SAFETY NET for the loader: the resolution below WAITS for element placeholders, and a
            // placeholder whose own request never settles (e.g. a hanging `fetch` in an offline
            // designer preview) left the CodBi spinner over the field indefinitely (reported). The
            // timer removes it and reports the condition; a settled resolution clears the timer.
            let loaderTimer: number | undefined;
            const clearLoaderTimer = (): void => {
              if (loaderTimer !== undefined) {
                window.clearTimeout(loaderTimer);
                loaderTimer = undefined;
              }
            };
            loaderTimer = window.setTimeout(() => {
              loaderTimer = undefined;
              const stuckElement = this.reQueryIfDetached(toProcess);
              console.warn(
                `[CodBi] Resolving the parameters of '${functionality}' did not finish within ` +
                  `${CodBi.EP_RESOLUTION_TIMEOUT_MS} ms — removing the loading animation. Check the element placeholders it references.`,
              );
              this.removeLoaderAnim(stuckElement);
              stuckElement.classList?.remove("Processing");
            }, CodBi.EP_RESOLUTION_TIMEOUT_MS);

            this.resolveEP(codbiAttributes, toProcess)
              .then((real) => {
                clearLoaderTimer();
                codbiAttributes = real;
                const currentElement = this.reQueryIfDetached(toProcess);
                toInvoke(codbiAttributes, currentElement);
                // #region Disable loading animation and remove logo when CodBi finished processing that element.
                if (!this.loaderDisabledFor(currentElement) && currentElement.tagName !== "HEAD") {
                  this.removeLoaderAnim(currentElement);
                }
                // #endregion Disable loading animation and remove logo when CodBi finished processing that element.
                currentElement.classList?.remove("Processing");

                if (--cntPromises === 0) {
                  this.checkingAttributes = false;

                  resolve(true);
                }
              })
              .catch((X: unknown) => {
                clearLoaderTimer();
                const failedElement = this.reQueryIfDetached(toProcess);
                this.reportFunctionalityError(failedElement, functionality, codbiAttributes, X, "");
                this.markLoaderError(failedElement);
                failedElement.classList?.remove("Processing");

                if (--cntPromises === 0) {
                  this.checkingAttributes = false;
                  resolve(true);
                }
              });
            // #region Check if further application wanted.
            if (toProcess.hasAttribute("data-cb-APPLY")) {
              for (const selector of toProcess.getAttribute("data-cb-APPLY").split("~")) {
                this.apply(selector.trim(), (target) => {
                  let codbiAttributesLocal: { [key: string]: unknown } = {};
                  // Assign taking global-variables into consideration.
                  const replacements: { [key: string]: unknown } = this.mergeParameter(
                    this.extractGlobalParameter(functionality),
                    this.extractCBAttributes(target),
                  );
                  // Copy by value.
                  for (const key in codbiAttributes) {
                    codbiAttributesLocal[key] = codbiAttributes[key];
                  }
                  // Replace parameter (overwrite received attributes whenever local ones are available)
                  for (const replacement in replacements) {
                    codbiAttributesLocal[replacement] = replacements[replacement];
                  }

                  for (const toApplyOn of document.querySelectorAll(selector)) {
                    cntPromises++;

                    this.resolveEP(codbiAttributesLocal, toApplyOn)
                      .then((real) => {
                        codbiAttributesLocal = real;

                        toApplyOn.classList.add("CodBi", "Processing");

                        toInvoke(codbiAttributesLocal, toApplyOn);
                        // #region Disable loading animation when CodBi finished processing that element.
                        if (!this.loaderDisabledFor(toApplyOn) && toApplyOn.tagName !== "HEAD") {
                          this.removeLoaderAnim(toApplyOn);
                        }

                        toApplyOn.classList?.remove("Processing");
                        // #endregion Disable loading animation when CodBi finished processing that element.
                        if (--cntPromises === 0) {
                          this.checkingAttributes = false;

                          resolve(true);
                        }
                      })
                      .catch((X: unknown) => {
                        this.reportFunctionalityError(toApplyOn, functionality, codbiAttributes, X, "");
                        this.markLoaderError(toApplyOn);
                        toApplyOn.classList?.remove("Processing");

                        if (--cntPromises === 0) {
                          this.checkingAttributes = false;

                          resolve(true);
                        }
                      });
                  }
                });
              }
            }
            // #endregion Check if further application wanted.
            // #endregion Show loading animations and disable input as long as CodBi-Code for that element hasn't loaded, if not deactivated.
          } else {
            // If no functionality...
            if (functionality === "") {
              continue;
            }
            // If no native functionality is existent...
            getJQuery().ajax({
              url: `${this.baseURL}plugin?name=CodBi_LocalAPIDoc`,
              type: "GET",
              headers: {
                "X-Action": "Code",
                "X-ActionDetail": "Functionality",
                "X-Element": functionality.trim().toLowerCase(),
              },
              success: async (response) => {
                if (response.result === "NONE") {
                  // Neither a registered functionality nor database code: the element stays marked
                  // with `data-cb-func` while NOTHING happens. That used to fail completely silently.
                  console.warn(
                    `[[ CodBi / Warning ] No code found for the functionality "${functionality.trim()}" tagged on <${toProcess.tagName.toLowerCase()}> — the functionality is ignored. Check that the plugin resources are up to date and that the CodBi API-doc was synced. ]`,
                  );

                  return;
                }
                // #region Evaluate the response and replace all placeholders.

                await this.importRemoteModule(response.result);
                // #endregion Evaluate the response and replace all placeholders.
                // Re-mark as checked so a subsequent checkAttributes() call won't re-invoke.
                const checkedAttr = toProcess.getAttribute("data-cb-checked") ?? "";
                if (checkedAttr.indexOf(functionality.toLowerCase()) === -1) {
                  toProcess.setAttribute("data-cb-checked", `${checkedAttr} ${functionality.toLowerCase()}`.trim());
                }

                toProcess.classList.add("Processing", "CodBi");

                cntPromises++;

                this.resolveEP(codbiAttributes, toProcess)
                  .then((real) => {
                    codbiAttributes = real;
                    const currentElement = this.reQueryIfDetached(toProcess);
                    this.functionalities.get(functionality.toLowerCase().trim())(codbiAttributes, currentElement);
                    // #region Disable loading animation and remove logo when CodBi finished processing that element.
                    if (!this.loaderDisabledFor(currentElement) && currentElement.tagName !== "HEAD") {
                      this.removeLoaderAnim(currentElement);
                    }
                    // #endregion Disable loading animation and remove logo when CodBi finished processing that element.
                    currentElement.classList?.remove("Processing");

                    if (--cntPromises === 0) {
                      this.checkingAttributes = false;

                      resolve(true);
                    }
                  })
                  .catch((X: unknown) => {
                    const failedElement = this.reQueryIfDetached(toProcess);
                    this.reportFunctionalityError(failedElement, functionality, codbiAttributes, X, "");
                    this.markLoaderError(failedElement);
                    failedElement.classList?.remove("Processing");

                    if (--cntPromises === 0) {
                      this.checkingAttributes = false;

                      resolve(true);
                    }
                  });
              },
            });
          }
        }
      }
    }));
  }
  // #region Info reporting
  /** Stores the settings for information reporting. */
  public settingsInfoReporting: {
    log: boolean; // Whether to use {@link console }'s **info** method to display the error to the console.
  } = { log: true };
  /**
   * Reports the informational {@link message } as defined in {@link CodBi.settingsErrorReporting }.
   *
   * @param message The information to report. */
  public reportInfo(message: string): undefined {
    if (this.settingsInfoReporting.log) {
      console.info(`[[ CodBi / Info ] ${message}]`);
    }
  }
  // #endregion Info reporting
  // #region Error reporting
  /** Stores the settings for error reporting. */
  public settingsErrorReporting: {
    throw: boolean; // Throw a CodBiError.
  } = { throw: true };
  /**
   * Reports an error specifying the given {@link message } as defined in {@link CodBi.settingsErrorReporting }.
   *
   * @param message The message describing the error. */
  public reportError(message: string): undefined {
    if (this.settingsErrorReporting.throw) {
      throw new CodBiError(`[ ${message} ]`);
    }
  }
  /**
   * Reports using {@link CodBi.reportError } using the specified details.
   *
   * @param cause         The currently processed {@link Element } the error occurred in.
   * @param functionality The functionality the error came up in.
   * @param parameter     The parameter that where passed to the "functionality".
   * @param exception     The {@link Error } that occurred.
   * @param message       An optional {@link string } containing further non conform details. */
  public reportFunctionalityError(
    cause: Element,
    functionality: string,
    parameter: { [key: string]: unknown },
    // biome-ignore lint/suspicious/noExplicitAny: <explanation>
    exception: any,
    message: string,
  ): void {
    this.reportError(
      `Processing "${cause.getAttribute(
        "data-name",
      )}" caused following error in functionality "${functionality}" with parameter (${JSON.stringify(
        parameter,
        null,
      )}):\n ${exception}${message ? ` | ${message}` : ""}`,
    );
  }
  // #endregion Error reporting
  /** */
  protected firstTimer: Array<HTMLElement> = new Array<HTMLElement>();
  /**
   * Creates an instance of {@link CodBi} also setting the specified
   * "initiator" & "paramSeparator".
   *
   * @param nestingBraces   The {@link CodBi.nestingBraces } configuration for this instance.
   * @param cssProcessing   The CSS to be applied on {@link Element }s that're currently being processed by the CodBi. */
  public constructor(
    nestingBraces: { opening: string; closing: string; epSeparator: string; paramSeparator: string } = {
      opening: "{",
      closing: "}",
      epSeparator: ">",
      paramSeparator: ";",
    },
    cssProcessing: string = `
      .CodBi.Processing { transition : .5s !important ;
                          pointer-events : none !important ; opacity : .1 ;}

      @keyframes kfSpinner { 100% { transform : rotate( 1turn )}}
      .CodBiLoader_Spinner          { position : relative ; text-align : center ; margin : auto ; aspect-ratio : 1 ;
                                      display : grid ; border : 2px solid #0000 ; border-radius : 50% ;
                                      border-right-color :  #1e79ee ; animation : kfSpinner 1s infinite linear ;}
      .CodBiLoader_Spinner::before,
      .CodBiLoader_Spinner::after   { content : ""; grid-area : 1/1 ; margin : 2px ; border : inherit ;
                                      border-radius : 50% ; animation : kfSpinner 2s infinite ;}
      .CodBiLoader_Spinner::after   { margin : 8px ;
                                      animation-duration : 1.5s ;}

      @keyframes kfFadeIN_CodBi_Loader {
        0%    { filter : blur( 1em ); opacity : 0 ;}
        90%   { scale : 1.1 ;}
        100%  { filter : blur( 0 ); opacity : 1 ; scale : 1 ;}}
      .CodBiLoader { animation : kfFadeIN_CodBi_Loader 1s ease-in forwards ; position : relative ; filter : blur( 1em ); opacity : 0 ; scale : .9 ;}

      @keyframes kfErrorPulse { 0%, 100% { transform : scale(1) ; opacity : 1 ;} 50% { transform : scale(.75) ; opacity : .6 ;}}
      .CodBiLoader_Spinner.CodBi_Error          { border-right-color : #e53935 ; animation : kfErrorPulse 1.5s ease-in-out infinite ;}
      .CodBiLoader_Spinner.CodBi_Error::before,
      .CodBiLoader_Spinner.CodBi_Error::after   { border-right-color : #e53935 ; animation : kfErrorPulse 1.5s ease-in-out infinite ;}`,
  ) {
    this.nestingBraces = nestingBraces;
    // #region Inject style for elements that're currently being processed.
    const style = document.createElement("style");

    style.innerHTML = cssProcessing;

    document.head.appendChild(style);
    // #endregion Inject style for elements that're currently being processed.
    getJQuery().xutil.on("addRow", (params: IXUtilOnAddRowData) => {
      const addedRow = params.container["0"].getAttribute("data-dynamic-row");
      // If added Element is not the first one...
      if (addedRow !== "0") {
        const newContainerID = params.container["0"].getAttribute("id");

        let copytarget: HTMLElement | undefined;
        let i = 0;

        while (copytarget === undefined || copytarget === null) {
          copytarget = document.querySelector(
            `#${newContainerID.substring(0, newContainerID.length - addedRow.length)}${i++}`,
          );
        }

        const codbiElements = copytarget.querySelectorAll("[ data-cb-func ]");
        // If the original row contained CodBi-Elements...
        if (codbiElements.length !== 0) {
          // #region Transfer CodBi-Attributes to cloned object.
          for (const toClone of codbiElements) {
            const clonedTarget = params.container["0"].querySelector(
              `[ data-org-id = "${toClone.getAttribute("data-org-id")}"]`,
            );
            this.copyCBAttributes(toClone as HTMLElement, clonedTarget as HTMLElement);
            // Clear data-cb-checked so functionalities are re-invoked on the new clone.
            clonedTarget?.removeAttribute("data-cb-checked");
          }
          // #endregion Transfer CodBi-Attributes to cloned object.
        }

        // Clean up any loaders or Processing state that FORMCYCLE's DOM cloning may have carried over.
        for (const orphan of params.container["0"].querySelectorAll(".cCodBiLoader")) {
          orphan.remove();
        }
        for (const proc of params.container["0"].querySelectorAll(".Processing")) {
          proc.classList.remove("Processing");
        }

        this.checkAttributes();
      } else {
      }
    });
    // #region Clear validation errors before a repeatable row is removed.
    getJQuery().xutil.on("beforeDeleteRow", (params: IXUtilOnBeforeDeleteRowData) => {
      const $ = getJQuery();
      const container = params.container["0"] as HTMLElement;

      for (const field of container.querySelectorAll("[data-name]")) {
        $(field).error("");
      }
    });
    // #endregion Clear validation errors before a repeatable row is removed.
  }
  /** See {@link CodbiGlobal.log }. */
  log(level: "INFO" | "WARNING" | "ERROR", message: string, adjunct?: string): void {
    switch (level) {
      case "INFO":
        console.info(`[[ CodBi ${adjunct ? ` / ${adjunct}` : ""} ] 💡${message} ]`);
        break;
      case "WARNING":
        console.warn(`[[ CodBi ${adjunct ? ` / ${adjunct}` : ""} ] ! ${message} ]`);
        break;
      case "ERROR":
        console.error(`[[ CodBi ${adjunct ? ` / ${adjunct}` : ""} ] ❌ ${message} ]`);
        break;
    }
  }
}
// #region Errors
/** An {@link Error } to be thrown whenever the CodBi causes one. */
export class CodBiError extends Error {
  /**
   * Constructs this {@link CodBiError } by tagging the specified message-{@link string } as an CodBi {@link Error }.
   *
   * @param message The {@link string } describing the error. */
  constructor(message?: string | undefined) {
    super(`${message}`);
  }
}
/** A {@link CodBiError } to be thrown whenever an **E**lement **P**laceholder causes an {@link Error }. */
export class EPCodBiError extends CodBiError {
  /**
   * Constructs this {@link EPCodBiError } by tagging this {@link CodBiError } as an {@link Error } caused by
   * an **E**lement **P**laceholder.
   *
   * @param placeholder The **e**lement **p**laceholder causing this {@link CodBiError }.
   * @param message     The {@link string } describing this {@link CodBiError }.
   */
  constructor(placeholder: string, message: string) {
    super(`[ Error in EP "${placeholder}": ${message} ]`);
  }
}
// #endregion Errors
// #region Tools
/**
 * KI Code.
 *
 * Generates a UUID v4. Uses `crypto.randomUUID()` when available (HTTPS / secure contexts),
 * and falls back to `crypto.getRandomValues()` otherwise (works on HTTP as well). */
export function generateUUID(): string {
  if (typeof crypto.randomUUID === "function") {
    return crypto.randomUUID();
  }
  return "10000000-1000-4000-8000-100000000000".replace(/[018]/g, (c) => {
    const n = +c;
    return (n ^ (crypto.getRandomValues(new Uint8Array(1))[0] & (15 >> (n / 4)))).toString(16);
  });
}

/**
 *
 * Turns the given {@link Date }-{@link String } of the specified format (e.g. DD/MM/YYYY) into the corresponding
 * {@link Date }.
 *
 * @param dateString  The {@link string } to convert.
 * @param formatting  The format of the "dateString" (e.g. DD/MM/YYYY).
 *
 * @returns The {@link Date } corresponding to the given **dateString**. */
export function stringToDate(input: string, format: string = "dd-mm-yyyy"): Date | null {
  const formatting = format.toLowerCase();
  const parts = input.match(/(\d+)/g);
  const fmt: { [key: string]: number } = {};
  let i = 0;
  let year: number | undefined;
  let month: number | undefined;
  let day: number | undefined;

  if (!parts) {
    return null; // Return null if no digits are found in the input
  }

  formatting.replace(/(yyyy|dd|mm)/g, (part: string): string => {
    fmt[part] = i++;
    return "";
  });
  // biome-ignore lint/complexity/useLiteralKeys: Foreign Code
  if (fmt["yyyy"] !== undefined) {
    // biome-ignore lint/complexity/useLiteralKeys: Foreign Code
    year = Number.parseInt(parts[fmt["yyyy"]] as string, 10);
  }
  // biome-ignore lint/complexity/useLiteralKeys: Foreign Code
  if (fmt["mm"] !== undefined) {
    // biome-ignore lint/complexity/useLiteralKeys: Foreign Code
    month = Number.parseInt(parts[fmt["mm"]] as string, 10) - 1; // Month is 0-indexed in JavaScript Date
  } // biome-ignore lint/complexity/useLiteralKeys: Foreign Code
  if (fmt["dd"] !== undefined) {
    // biome-ignore lint/complexity/useLiteralKeys: Foreign Code
    day = Number.parseInt(parts[fmt["dd"]] as string, 10);
  }

  if (year !== undefined && month !== undefined && day !== undefined) {
    return new Date(year, month, day);
  }

  return null; // Return null if the format doesn't contain all necessary parts
}
// #endregion Tools
export function createCodbiGlobal(): CodbiGlobal {
  return new CodBi();
}
