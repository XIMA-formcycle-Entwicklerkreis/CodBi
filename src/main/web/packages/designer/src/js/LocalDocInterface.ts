// #region Imports
// #region XIMA
import { getJQuery, instance as getDesignerInstance } from "@de-xima/fc-form-designer";
// #endregion XIMA
// #region XDBC
import { DEFINED } from "xdbc/src/DBC/DEFINED";
import { INSTANCE } from "xdbc/src/DBC/INSTANCE";
// #endregion XDBC
import { Optioninput } from "./OptionInput.js";
import { SVManager } from "./SVManager.js";
import { EPManager } from "./EPManager.js";
import { openCssEditor } from "./CssEditor.js";
import type { ICssParameterSpec } from "./CssEditor.js";
import { openCsvGridEditor } from "./CsvGridEditor.js";
import { openEPBuilder } from "./EPBuilder.js";
import type { IFunctionalityParameterSpec } from "./FunctionalityConfigEditor.js";
import { notifyFormPreviewChanged, setSelectedItemAttributeValue } from "./CodbiElementMarkers.js";
import { codbiManagerCacheSuffix } from "./CodbiManagerBundle.js";
import { i18n } from "./i18n.js";
// #endregion Imports
// #region Helper
/**
 * Determines the size in pixels of one EM within the context of the specified **element**.
 *
 * @param element The {@link HTMLElement } which's  corresponding EM shall be calculated.
 *
 * @returns The requested EM in pixels. */
function getEmSizeInPixels(element: Element) {
  const computedStyles = window.getComputedStyle(element);
  const fontSizeString = computedStyles.getPropertyValue("font-size");
  const result = Number.parseFloat(fontSizeString);

  return result;
}
/**
 * Inserts the {@link string } **toInsert** into the specified {@link HTMLTextAreaElement }.
 *
 * @param into      The {@link HTMLTextAreaElement } to insert the {@link string } **toInsert** to.
 * @param toInsert  The {@link string } to insert into the specified {@link HTMLTextAreaElement }. */
function insertText(into: HTMLTextAreaElement, toInsert: string) {
  const start = into.selectionStart;
  const end = into.selectionEnd;
  const value = into.value;

  into.value = value.substring(0, start) + toInsert + value.substring(end);

  into.dispatchEvent(new Event("input", { bubbles: true }));
}
/** `part` marker of the EP-builder launcher button appended to the `<XC-EPManager>` flat listing. */
const EP_BUILDER_LAUNCHER_PART = "CodBiEPBuilderButton";
/**
 * Ensures the EP-builder launcher button exists in the `epManager`'s (open) shadow root, pinned to
 * the top-right corner of the flat listing. The button opens the {@link openEPBuilder } popup and,
 * on apply, writes the composed value straight into the currently {@link EPManager.target }ed input
 * (the attribute-grid cell) — the same way the functionality-badge parameter table writes into its
 * value input.
 *
 * @param epManager The `<XC-EPManager>` listing.
 *
 * @returns The launcher button, or **undefined** when the shadow root is unavailable. */
function ensureEPBuilderLauncher(epManager: EPManager, attributeName: string): HTMLButtonElement | undefined {
  const shadow = epManager.shadowRoot;

  if (!shadow) {
    return undefined;
  }

  let button = shadow.querySelector<HTMLButtonElement>(`[part="${EP_BUILDER_LAUNCHER_PART}"]`);

  if (!button) {
    button = document.createElement("button");
    button.type = "button";
    button.setAttribute("part", EP_BUILDER_LAUNCHER_PART);
    button.textContent = "Builder";
    button.title = "EP-Builder (ALT+E)";
    Object.assign(button.style, {
      position: "absolute",
      top: "2px",
      right: "2px",
      zIndex: "101",
      font: "inherit",
      fontSize: "11px",
      lineHeight: "1",
      padding: "2px 6px",
      border: "1px solid darkorange",
      borderRadius: "4px",
      background: "#fff",
      color: "#a85a00",
      cursor: "pointer",
      boxShadow: "0 0 .25em black",
    });
    button.addEventListener("click", (event) => {
      event.preventDefault();
      event.stopImmediatePropagation();

      // Never open a second popup while one is already open.
      if (document.querySelector(".codbi-epb-overlay")) {
        return;
      }

      const input = epManager.target;

      if (!input) {
        return;
      }

      // The attribute name is refreshed on every Alt+E (see below), so read it at click time.
      const name = (button.dataset.codbiAttributeName ?? attributeName).trim();

      // Hide the flat listing so it does not obscure the popup, but keep the target bound.
      epManager.enabled = false;
      epManager.enteringEP = false;

      openEPBuilder({
        document: window.document,
        anchor: input,
        value: input.value,
        listEPs: () => (epManager.epOptions ?? []).map((option) => option.replace(/\.js$/, "")),
        onApply: (value) => {
          // Update the item's attribute model — the SAME path the functionality-badge parameter table
          // uses — so the element config's attribute table (and the persisted model) actually changes,
          // independent of any slickgrid editor input that may have been re-rendered meanwhile.
          const applied = name !== "" && setSelectedItemAttributeValue(name, value);

          if (!applied) {
            // Fall back to the live grid-editor input when the model update was not possible.
            const live = epManager.target ?? input;

            if (live?.isConnected) {
              live.value = value;
              live.dispatchEvent(new Event("input", { bubbles: true }));
              live.dispatchEvent(new Event("change", { bubbles: true }));
              live.focus();
              live.blur();
            }
          }
        },
      });
    });
    shadow.appendChild(button);
  }

  // The button is available right away; remember the attribute name for the next click.
  button.dataset.codbiAttributeName = attributeName;
  button.disabled = false;
  button.style.opacity = "1";
  button.style.cursor = "pointer";
  button.style.display = epManager.mode === "EP" ? "block" : "none";

  return button;
}
/** Builds a comma-separated list from a JSON-encoded array of file names.
 *
 * @param serializedFiles The JSON-encoded array string.
 *
 * @returns The normalized comma-separated list. */
function buildFileList(serializedFiles: string): string {
  return JSON.parse(serializedFiles)
    .map((file: string) => {
      return file.lastIndexOf(".") !== -1 ? file.substring(0, file.lastIndexOf(".")) : file;
    })
    .join(",");
}
/**
 * Drops LOCAL entries of one live registry that the stored documentation no longer contains.
 *
 * The live `CodbiPluginData.det*` registries are MERGED on every local-doc reload — entries are only
 * ever added. An element that was DELETED in the local API-doc manager therefore stayed in the
 * designer forever (reported: the per-element standard-configuration listing kept offering deleted
 * configurations). Built-in entries are untouched: only entries carrying `local === true` (i.e.
 * written by the manager/assistant) may be pruned, and only when the stored doc does not have them.
 *
 * @param registry The live registry (`detFunctionalities` / `detElementplaceholder` / `detStandards`).
 * @param stored   The corresponding map of the stored documentation.
 * @returns The removed keys (lowercased), so their `.js` listings can be pruned too.
 */
function pruneRemovedLocalEntries(
  registry: Record<string, { local?: boolean } | undefined>,
  stored: Record<string, unknown> | undefined,
): string[] {
  const present = new Set(Object.keys(stored ?? {}).map((key) => key.toLowerCase()));
  const removed: string[] = [];
  for (const key of Object.keys(registry)) {
    const entry = registry[key];
    if (entry?.local !== true) {
      continue;
    }
    if (!present.has(key.toLowerCase())) {
      delete registry[key];
      removed.push(key.toLowerCase());
    }
  }
  return removed;
}

/**
 * Removes `<key>.js` from the three serialized file listings of `CodbiPluginData`.
 *
 * The listings are merged (never replaced) the same way, so a deleted local element's file name kept
 * the form-level standards editor (which builds its tree from `fileListing`) offering it.
 *
 * @param keys The lowercased element keys whose file entries are removed.
 */
function pruneLocalFileListings(keys: readonly string[]): void {
  if (keys.length === 0) {
    return;
  }
  const wanted = new Set(keys.map((key) => `${key}.js`));
  const prune = (serialized: string | undefined): string => {
    let files: string[];
    try {
      files = JSON.parse(String(serialized ?? "[]"));
    } catch {
      return String(serialized ?? "[]");
    }
    if (!Array.isArray(files)) {
      return String(serialized ?? "[]");
    }
    const kept = files.filter((file) => !wanted.has(String(file).toLowerCase()));
    return JSON.stringify(kept);
  };
  const data = window.CodbiPluginData;
  data.fileListing = prune(data.fileListing);
  data.fslFunctionalities = prune(data.fslFunctionalities);
  data.fslElementplaceholder = prune(data.fslElementplaceholder);
}

/** Parses a file-list value from a server response, handling both JSON array strings and legacy CSV.
 *
 * @param raw The raw value from the response (may be a JSON array string or a CSV string).
 *
 * @returns The parsed file names as an array. */
function parseFileListResponse(raw: string): string[] {
  if (typeof raw === "string") {
    try {
      const parsed = JSON.parse(raw);

      if (Array.isArray(parsed)) {
        return parsed;
      }
    } catch {
      // Not valid JSON — fall through to CSV split.
    }

    return raw
      .split(",")
      .map((s) => s.trim())
      .filter((s) => s.length > 0);
  }

  if (Array.isArray(raw)) {
    return raw;
  }

  return [];
}
/** Blocks keystrokes for a short duration to avoid accidental input.
 *
 * @param durationMs The blocking duration in milliseconds. */
function addTemporaryKeyblocker(durationMs: number): void {
  const blocker = (event: KeyboardEvent) => {
    const keyboardEvent = INSTANCE.tsCheck<KeyboardEvent>(event, KeyboardEvent);

    keyboardEvent.preventDefault();
    keyboardEvent.stopImmediatePropagation();
    keyboardEvent.stopPropagation();

    setTimeout(() => {
      document.removeEventListener("keydown", blocker);
    }, durationMs);
  };

  document.addEventListener("keydown", blocker);
}
/** Finds the first element that matches any of the given selectors.
 *
 * @param selectors CSS selectors to try in order.
 *
 * @returns The first matching element or null. */
function queryFirst<T extends Element>(selectors: Array<string>): T | null {
  for (const selector of selectors) {
    const found = document.querySelector(selector);

    if (found) {
      return found as T;
    }
  }

  return null;
}
/** Finds the first element that matches any of the given selectors within a root.
 *
 * @param root Root element to search in.
 * @param selectors CSS selectors to try in order.
 *
 * @returns The first matching element or null. */
function queryFirstWithin<T extends Element>(root: Element, selectors: Array<string>): T | null {
  for (const selector of selectors) {
    const found = root.querySelector(selector);

    if (found) {
      return found as T;
    }
  }

  return null;
}
/** Attempts to resolve a grid cell by class with fallbacks for grid renderers.
 *
 * @param root Root element to search in.
 * @param cellClass Grid cell class name (e.g., "r1").
 *
 * @returns The matching grid cell or null. */
function queryGridCell(root: Element, cellClass: "r1" | "r2" | "r4"): HTMLElement | null {
  return queryFirstWithin<HTMLElement>(root, [`.${cellClass}`, `.slick-cell.${cellClass}`, `[class~="${cellClass}"]`]);
}
/** Returns all grid cells matching a class with fallbacks for grid renderers.
 *
 * @param root Root element to search in.
 * @param cellClass Grid cell class name (e.g., "r1").
 *
 * @returns Array of matching grid cells. */
function queryGridCells(root: Element, cellClass: "r1" | "r2" | "r4"): Array<HTMLElement> {
  const selectors = [`.${cellClass}`, `.slick-cell.${cellClass}`, `[class~="${cellClass}"]`];
  const results = new Set<HTMLElement>();

  for (const selector of selectors) {
    for (const element of root.querySelectorAll(selector)) {
      results.add(element as HTMLElement);
    }
  }

  return Array.from(results);
}
/** Checks if an element matches a grid cell class with fallbacks.
 *
 * @param element Element to test.
 * @param cellClass Grid cell class name (e.g., "r1").
 *
 * @returns True if the element matches. */
function matchesGridCellClass(element: Element, cellClass: "r1" | "r2" | "r4"): boolean {
  return element.matches(`.${cellClass}, .slick-cell.${cellClass}, [class~="${cellClass}"]`);
}
/** Safely walks up the DOM tree.
 *
 * @param element Starting element.
 * @param levels Number of parent levels to climb.
 *
 * @returns The ancestor element or null. */
function getAncestor(element: Element | null | undefined, levels: number): HTMLElement | null {
  let current: Element | null | undefined = element;

  for (let i = 0; i < levels; i += 1) {
    if (!current?.parentElement) {
      return null;
    }

    current = current.parentElement;
  }

  return (current as HTMLElement) ?? null;
}
/** Finds the attributes panel using fallback selectors.
 *
 * @returns The attributes panel element or null. */
function getAttributesPanel(): HTMLElement | null {
  return queryFirst<HTMLElement>([
    '[data-panel-id="attributes"]',
    '[data-panel-id*="attributes"]',
    '[id$="attributes"]',
    '[id*="attributes"]',
  ]);
}
/** Safely retrieves the <object> element inside the details container.
 *
 * @param container The details container.
 *
 * @returns The object element or null. */
function getDetailsObject(container: Element): HTMLObjectElement | null {
  const obj = container.querySelector("object");

  return obj instanceof HTMLObjectElement ? obj : null;
}
/** Normalizes an element's text content to lower case.
 *
 * @param element The element to read.
 *
 * @returns Lower-case trimmed text. */
function getLowerText(element: Element | null | undefined): string {
  return (element?.textContent ?? "").trim().toLowerCase();
}
/** Safely extracts a description string.
 *
 * @param value Object containing optional Description.
 *
 * @returns Description or empty string. */
function getDescription(value: { Description?: string } | null | undefined): string {
  return value?.Description ?? "";
}
/** Renders API documentation into the details container safely.
 *
 * @param container Target element.
 * @param baseDocURL Base URL for API docs.
 * @param description Description or doc path.
 */
function renderDetails(container: HTMLElement, baseDocURL: string, description: string): void {
  container.replaceChildren();

  if (description.startsWith("/")) {
    const detailsObject = document.createElement("object");

    detailsObject.style.cssText = "width: 100%; height: 100%; opacity: .8;";
    detailsObject.setAttribute("data", `${baseDocURL}${description}`);
    container.appendChild(detailsObject);

    return;
  }

  const wrapper = document.createElement("div");

  wrapper.style.cssText = "width: 100%; height: 100%; overflow: auto;";
  wrapper.innerHTML = description;
  container.appendChild(wrapper);
}
/** Ensures the details container has a placeholder object element.
 *
 * @param container Target element.
 * @returns The object element.
 */
function ensureDetailsObject(container: HTMLElement): HTMLObjectElement {
  const existing = getDetailsObject(container);

  if (existing) {
    return existing;
  }

  const detailsObject = document.createElement("object");

  detailsObject.style.cssText = "width: 100%; height: 100%;";
  container.appendChild(detailsObject);

  return detailsObject;
}
// #endregion Helper
/* Creates and manages the CodBi interface for the local API documentation within the XIMA Form Cycle Designer.
 * This interface includes components for browsing functionalities and element placeholders, viewing corresponding
 * documentation, and inserting code templates. It also handles the retrieval of local API documentation and integrates
 * it into the interface. */
export function enableLocalDocInterface(): void {
  let codbiToggle: HTMLElement | undefined;

  if (window.CodbiPluginData === undefined) {
    return;
  }

  // Snapshot the built-in functionalities and EPs so they can be restored when DB overrides are removed.
  const builtinFunctionalities: { [key: string]: (typeof window.CodbiPluginData.detFunctionalities)[string] } = {};

  for (const key in window.CodbiPluginData.detFunctionalities) {
    builtinFunctionalities[key] = JSON.parse(JSON.stringify(window.CodbiPluginData.detFunctionalities[key]));
  }

  // Snapshots of the BUILT-IN file listings (functionalities, EPs and standard configurations), taken
  // before the stored local documentation is merged in. They are the base every reload rebuilds from —
  // merging on top of the PREVIOUS merged state is what kept DELETED local elements in the listings
  // forever (reported: `Paul.Saul` / `Peter.Hase` stayed in the form's standard-configuration
  // listing long after they had been removed in the local API-doc manager).
  const builtinFileListing: string = String(window.CodbiPluginData.fileListing ?? "[]");
  const builtinFslFunctionalities: string = String(window.CodbiPluginData.fslFunctionalities ?? "[]");
  const builtinFslElementplaceholder: string = String(window.CodbiPluginData.fslElementplaceholder ?? "[]");

  const builtinElementplaceholder: { [key: string]: (typeof window.CodbiPluginData.detElementplaceholder)[string] } =
    {};

  for (const key in window.CodbiPluginData.detElementplaceholder) {
    builtinElementplaceholder[key] = JSON.parse(JSON.stringify(window.CodbiPluginData.detElementplaceholder[key]));
  }

  window.addEventListener("load", () => {
    const baseURL: string = `${window.location.href.split("/").slice(0, 4).join("/")}/`; // URL we're coming from.
    const parentWindows: Window[] = window.parent as unknown as Window[];
    // Specifies whether the attribute panel is currently being forced to be enlarged or not.
    let attributePanelForcedToEnlarge = false;
    // #region Determine current language.
    let currentLanguage: string = "de";

    if (parentWindows.length > 0) {
      currentLanguage = parentWindows[0]?.XFC_METADATA.currentLanguage || "de";
    }
    // #endregion Determine current language.
    // Initiate if every needed component is fine only...
    if (SVManager.registered && EPManager.registered) {
      const docsApi = window.CodbiPluginData.docsAPI ?? {};
      const baseDocURL = docsApi[currentLanguage] ?? docsApi.en ?? "";
      // #region Define Flag for Keystroke blocking
      let keystrokeBlockingStart: Date | undefined = new Date();
      // #endregion Define Flag for Keystroke blocking
      // #region Inject <XC-EPManager> & <XC-OptionInput>.
      document.body.insertAdjacentHTML(
        "beforeend",
        `<style>
                        .CodBi_Print_Remove_PrintOnly:after {
                          content: "x";
                          padding-left: .5em;
                          color: white;
                          border:solid;
                          background-color: black;
                          border-radius: .5em;
                          position: absolute;
                          opacity: 0.6;}
                        </style>
          <div  is          = "xc-epmanager"
                options     = "${buildFileList(window.CodbiPluginData.fslFunctionalities)}"
                epoptions  = "${buildFileList(window.CodbiPluginData.fslElementplaceholder)}"></div>
          <div  is = "xc-optioninput"></div>`,
      );
      // #endregion Inject <XC-EPManager> & <XC-OptionInput>.
      // #region Acquire references to <XC-EPManager> & <XC-OptionInput>.
      const epManager = INSTANCE.tsCheck<EPManager>(document.querySelector('div[is="xc-epmanager"]'), EPManager);
      const optioninput = INSTANCE.tsCheck<Optioninput>(
        document.querySelector('div[is="xc-optioninput"]'),
        Optioninput,
      );
      // #endregion Acquire references to <XC-EPManager> & <XC-OptionInput>.
      // #region View corresponding API-Doc
      epManager.onOptionChanged.push((newOption: string) => {
        if (newOption === "") {
          return;
        }

        const description = getDescription(
          window.CodbiPluginData[epManager.mode === "SV" ? "detFunctionalities" : "detElementplaceholder"][
            newOption.replace(".js", "").toLowerCase()
          ],
        );

        renderDetails(cDetails, baseDocURL, description);

        cDetails.style.display = "block";
      });
      // #endregion View corresponding API-Doc
      // #region Attach event to set keystroke blocker.
      epManager.onAutocomplete.push((completedOption: string) => {
        keystrokeBlockingStart = new Date();
      });
      // #endregion Attach event to set keystroke blocker.
      // #region Register Template-Selected Handler
      optioninput.onOptionSelected.push((selectedOption: string) => {
        if (optioninput.mode === "Code Template") {
          switch (selectedOption) {
            case window.CodbiPluginData.retrieveManagerTranslatedResource("CodeTemplate_OnLoaded"):
              insertText(
                optioninput.target as unknown as HTMLTextAreaElement,
                'window.addEventListener("load", (event) => {});',
              );

              break;

            case window.CodbiPluginData.retrieveManagerTranslatedResource("CodeTemplate_Functionality"):
              insertText(
                optioninput.target as unknown as HTMLTextAreaElement,
                `window.codbi.registerFunctionality("${window.CodbiPluginData.retrieveManagerTranslatedResource("CodeTemplate_Functionality_Placeholder")}",( toLoad, toProcess ) =>  {});`,
              );

              break;

            case window.CodbiPluginData.retrieveManagerTranslatedResource("CodeTemplate_EP"):
              insertText(
                optioninput.target as unknown as HTMLTextAreaElement,
                `window.codbi.registerEP("${window.CodbiPluginData.retrieveManagerTranslatedResource("CodeTemplate_EP_Placeholder")}",( params ) =>  {});`,
              );

              break;

            case window.CodbiPluginData.retrieveManagerTranslatedResource("CodeTemplate_Standard"):
              insertText(
                optioninput.target as unknown as HTMLTextAreaElement,
                `window.codbi.loadConfig({ targets: "${window.CodbiPluginData.retrieveManagerTranslatedResource("CodeTemplate_Standard_Placeholder_Targets")}", FUNC: "${window.CodbiPluginData.retrieveManagerTranslatedResource("CodeTemplate_Standard_Placeholder_FUNC")}"});`,
              );

              break;

            case window.CodbiPluginData.retrieveManagerTranslatedResource("CodeTemplate_Functionality_Extend"):
              insertText(
                optioninput.target as unknown as HTMLTextAreaElement,
                `window.codbi.extendFunctionality("${window.CodbiPluginData.retrieveManagerTranslatedResource("CodeTemplate_Functionality_Extend_Placeholder")}",( toLoad, toProcess, original ) =>  {});`,
              );

              break;

            case window.CodbiPluginData.retrieveManagerTranslatedResource("CodeTemplate_EP_Extend"):
              insertText(
                optioninput.target as unknown as HTMLTextAreaElement,
                `window.codbi.extendEP("${window.CodbiPluginData.retrieveManagerTranslatedResource("CodeTemplate_EP_Extend_Placeholder")}",( params, original ) => {});`,
              );

              break;

            case window.CodbiPluginData.retrieveManagerTranslatedResource("CodeTemplate_Start"):
              insertText(optioninput.target as unknown as HTMLTextAreaElement, "window.codbi.checkAttributes();");

              break;

            default:
              insertText(optioninput.target as unknown as HTMLTextAreaElement, "!! UNKNOWN SELECTION !!");
          }

          optioninput.enabled = false;
        }
      });
      // #endregion Register Template-Selected Handler
      // #region Define handler for the <XC-OptionInput>'s changes in option.
      optioninput.onAutocomplete.push((completedOption: string) => {
        if (optioninput.mode === "Functionality Parameter") {
          if (completedOption.indexOf("/") !== -1) {
            optioninput.target.value = `data-cb-${completedOption.substring(completedOption.indexOf("/") + 1).trim()}`;
          } else {
            optioninput.target.value = completedOption;
          }

          cDetails.style.display = "none";
          optioninput.enabled = false;

          const optionTargetRow = getAncestor(optioninput.target, 2);

          if (!optionTargetRow) {
            return;
          }

          const valueColumn = INSTANCE.tsCheck<HTMLElement>(queryGridCell(optionTargetRow, "r2"), HTMLElement);
          // #region Prevent keystrokes for 250ms to avoid accidentally typing into the next field.
          addTemporaryKeyblocker(250);
          // #endregion Prevent keystrokes for 250ms to avoid accidentally typing into the next field.
          valueColumn.click();

          return;
        }

        if (optioninput.mode === "Global Variable") {
          if (completedOption.indexOf("[") !== -1) {
            optioninput.target.value = completedOption.substring(completedOption.indexOf("]") + 1).trim();
          } else {
            optioninput.target.value = completedOption;
          }

          cDetails.style.display = "none";
          optioninput.enabled = false;

          const optionTargetRow = getAncestor(optioninput.target, 2);

          if (!optionTargetRow) {
            return;
          }

          const valueColumn = INSTANCE.tsCheck<HTMLElement>(queryGridCell(optionTargetRow, "r4"), HTMLElement);
          // #region Prevent keystrokes for 250ms to avoid accidentally typing into the next field.
          addTemporaryKeyblocker(250);
          // #endregion Prevent keystrokes for 250ms to avoid accidentally typing into the next field.
          valueColumn.click();

          return;
        }

        const optionTargetRow = getAncestor(optioninput.target, 2);

        if (!optionTargetRow) {
          return;
        }

        const r2 = INSTANCE.tsCheck<HTMLElement>(queryGridCell(optionTargetRow, "r2"), HTMLElement);
        // #region Create separate observer for the case of autocompletion necessary.
        const cellObserver = new MutationObserver((mutationsList, observer) => {
          for (const mutation of mutationsList) {
            if (mutation.type === "childList") {
              for (const added of mutation.addedNodes) {
                let bound = false; // States whether the epManager's target is already bound to this <input>.

                const addedElement = added instanceof HTMLElement ? added : null;
                const inputs = addedElement
                  ? addedElement instanceof HTMLInputElement
                    ? [addedElement]
                    : Array.from(addedElement.querySelectorAll("input"))
                  : [];

                for (const input of inputs) {
                  input.addEventListener("keydown", (event) => {
                    const keyboardEvent = INSTANCE.tsCheck<KeyboardEvent>(event, KeyboardEvent);

                    if (keyboardEvent.altKey && keyboardEvent.key.toLowerCase() === "e") {
                      // #region Prevent default actions & bubbling.
                      keyboardEvent.preventDefault();
                      keyboardEvent.stopImmediatePropagation();
                      keyboardEvent.stopPropagation();
                      // #endregion Prevent default actions & bubbling.
                      epManager.mode = "SV";
                      epManager.mode = "EP";
                      // #region Rebuild listing.
                      INSTANCE.tsCheck<HTMLElement>(
                        document.querySelector('div[is = "xc-epmanager"]'),
                        HTMLElement,
                      ).setAttribute("epoptions", buildFileList(window.CodbiPluginData.fslElementplaceholder));
                      // #endregion Rebuild listing.
                      // First time load of APIDoc
                      const detailsObject = getDetailsObject(cDetails);

                      if (detailsObject) {
                        detailsObject.setAttribute(
                          "data",
                          `${window.CodbiPluginData.docsAPI?.[currentLanguage] ?? window.CodbiPluginData.docsAPI?.en ?? ""}${window.CodbiPluginData.detElementplaceholder[epManager.currentOption]?.Description}`,
                        );
                      }
                      // #region Show interface.
                      epManager.enabled = true;
                      lastPanelShownAt = Date.now();
                      epManager.enteringEP = true;
                      cDetails.style.display = "block";

                      updateLayoutEPManager(input);
                      updateLayoutCDetails(epManager);
                      // #endregion Show interface.
                      // #region Bind epManager's target to this <input> evading unnecessary multiple binding.
                      if (!bound) {
                        bound = true;

                        epManager.target = INSTANCE.tsCheck<HTMLInputElement>(event.target, HTMLInputElement);
                      }
                      // #endregion Bind epManager's target to this <input> evading unnecessary multiple binding.
                    }
                  });
                }
              }
            }
          }
        });
        // #region Create separate observer for the case of autocompletion necessary.
        const r2Container = getAncestor(r2, 2);

        if (!r2Container) {
          return;
        }

        cellObserver.observe(r2Container, {
          childList: true,
          subtree: true,
        });

        r2.click();
      });

      optioninput.onOptionChanged.push((newOption: string) => {
        // #region Determining and setting the correct documentation of standard configurations.
        if (inTag) {
          const description = getDescription(
            window.CodbiPluginData.detStandards[newOption.substring(0, newOption.indexOf("/") - 1).trim()],
          );

          renderDetails(cDetails, baseDocURL, description);

          return;
        }
        // #endregion Determining and setting the correct documentation of standard configurations.
        // #region Retrieve the proper description according to the new option's structure that identifies the type of dialogue we're actually in.
        const description =
          getDescription(
            window.CodbiPluginData.detFunctionalities[
              newOption
                .substring(0, newOption.indexOf("/") - 1)
                .toLowerCase()
                .trim()
            ],
          ) ||
          (newOption.indexOf("[") !== -1
            ? getDescription(
                window.CodbiPluginData.detStandards[newOption.substring(1, newOption.indexOf("]") - 1).trim()],
              )
            : getDescription(
                window.CodbiPluginData.detFunctionalities[
                  newOption.substring(0, newOption.lastIndexOf("_")).replace(/_/g, ".").trim()
                ],
              ));
        // #endregion Retrieve the proper description according to the new option's structure that identifies the type of dialogue we're actually in.
        renderDetails(cDetails, baseDocURL, description);
      });
      // #endregion Define handler for the <XC-OptionInput>'s changes in option.
      // #region Define handler for the <XC-OptionInput>'s selection.
      optioninput.onOptionSelected.push((selectedOption: string) => {
        if (optioninput.mode === "Code Template") {
          return;
        }

        cDetails.style.display = "none";

        const optionTargetRow = getAncestor(optioninput.target, 2);

        if (!optionTargetRow) {
          return;
        }

        INSTANCE.tsCheck<HTMLElement>(queryGridCell(optionTargetRow, "r2"), HTMLElement).click();

        const parent = INSTANCE.tsCheck<HTMLElement>(queryGridCell(optionTargetRow, "r2"), HTMLElement);

        const cell = parent.querySelector("input");

        if (cell === null) {
          return;
        }

        let bound = false;

        cell.addEventListener("keydown", (keyboardEvent: KeyboardEvent) => {
          // #region Prevent default actions & bubbling.
          keyboardEvent.preventDefault();
          keyboardEvent.stopImmediatePropagation();
          keyboardEvent.stopPropagation();
          // #endregion Prevent default actions & bubbling.
          epManager.mode = "EP";
          // #region Rebuild listing.

          epManager.setAttribute("epoptions", buildFileList(window.CodbiPluginData.fslElementplaceholder));
          // #endregion Rebuild listing.
          // First time load of APIDoc
          renderDetails(
            cDetails,
            baseDocURL,
            window.CodbiPluginData.detElementplaceholder[epManager.currentOption]?.Description ?? "",
          );
          // #region Show interface.
          epManager.enabled = true;
          lastPanelShownAt = Date.now();
          epManager.enteringEP = true;
          cDetails.style.display = "block";

          updateLayoutEPManager(cell);
          updateLayoutCDetails(epManager);
          // #endregion Show interface.
          // #region Bind epManager's target to this <input> evading unnecessary multiple binding.
          if (!bound) {
            bound = true;

            epManager.target = INSTANCE.tsCheck<HTMLInputElement>(keyboardEvent.target, HTMLInputElement);
          }
          // #endregion Bind epManager's target to this <input> evading unnecessary multiple binding.
        });
      });
      // #endregion Define handler for the <XC-OptionInput>'s selection.
      // #region Define handler for the <XC-EPManager>'s selection.
      epManager.onOptionSelected.push((selectedOption: string) => {
        cDetails.style.display = "none";
      });
      // #endregion Define handler for the <XC-EPManager>'s selection.
      // #region Define transformer for <XC-EPManager> & <XC-OptionInput>.
      /**
       * Prefixes **"data-cb-"** to the string **toTransform** adding just the {@link string } after the slash to
       * the prefix to generate the resulting {@link string }.
       *
       * @param toTransform The {@link string } to transform.
       *
       * @returns The transformed {@link string }. */
      optioninput.targetOptionTransformer = (toTransform: string) => {
        return `data-cb-${toTransform.substring(toTransform.indexOf("/") + 1).trim()}`;
      };
      /**
       * Changes the {@link string } **toTransform** into an uppercase one.
       *
       * @param toTransform The {@link string } to transform.
       *
       * @returns The transformed {@string }. */
      optioninput.optionTransformer = epManager.optionTransformer = (toTransform: string): string => {
        return toTransform.toUpperCase();
      };
      // #endregion Define transformer for <XC-EPManager> & <XC-OptionInput>.
      // #region Style <XC-EPManager> & <XC-OptionInput>.
      optioninput.style.position = epManager.style.position = "absolute";
      optioninput.style.border = epManager.style.border = "solid";
      optioninput.style.padding = epManager.style.padding = ".5em";
      optioninput.style.zIndex = epManager.style.zIndex = "100";
      optioninput.style.borderRadius = epManager.style.borderRadius = ".5em";
      optioninput.style.boxShadow = epManager.style.boxShadow = "0 0 .5em black";
      optioninput.style.overflowY = epManager.style.overflowY = "auto";
      optioninput.backgroundImage =
        epManager.backgroundImage = `${baseURL}plugin?name=Resource&Path=/com/github/xima_formcycle_entwicklerkreis/fc/plugin/codbi/Symbol_CodBi.svg`;
      // #region Define methods for layout updates for <XC-EPManager> & <XC-OptionInput>.
      /**
       * Update the {@link epManager }'s layout according to the specified {@link HTMLElement }.
       *
       * @param cell The {@link HTMLElement } the {@link epManager } shall align to. */
      const updateLayoutEPManager = (cell: HTMLElement) => {
        const rectCell = cell.getBoundingClientRect();

        epManager.style.maxHeight = `${window.innerHeight - Math.ceil(rectCell.bottom)}px`;
        epManager.style.top = `${Math.ceil(rectCell.bottom)}px`;
        epManager.style.left = `${Math.ceil(rectCell.right - epManager.getBoundingClientRect().width - (window.innerWidth / 100) * 2)}px`;
        epManager.style.maxHeight = `${Math.ceil(window.innerHeight - (window.innerHeight / 100) * 2 - rectCell.bottom)}px`;
      };
      /**
       * Update the {@link optioninput }'s layout according to the specified {@link HTMLElement }.
       *
       * @param cell The {@link HTMLElement } the {@link optioninput } shall align to. */
      const updateLayoutOptioninput = (cell: HTMLElement) => {
        const rectCell = cell.getBoundingClientRect();

        optioninput.style.maxHeight = `${window.innerHeight - Math.ceil(rectCell.bottom)}px`;
        optioninput.style.top = `${Math.ceil(rectCell.bottom)}px`;
        optioninput.style.left = `${Math.ceil(rectCell.right - optioninput.getBoundingClientRect().width - (window.innerWidth / 100) * 2)}px`;
        optioninput.style.maxHeight = `${Math.ceil(window.innerHeight - (window.innerHeight / 100) * 2 - rectCell.bottom)}px`;
      };
      // #region Define methods for  layout updates for <XC-EPManager> & <XC-OptionInput>.
      // #endregion Style <XC-EPManager> & <XC-OptionInput>.
      // #region Documentation Details Viewer
      const cDetails = document.createElement("div");
      // #region Set up Focus & Mouseover-Flag
      let flagMouseOverCDetails = false;
      let flagMouseOverList = false;
      let dismissTimeoutId: ReturnType<typeof setTimeout> | undefined;
      let currentCDetailBlurAction: (() => void) | undefined;
      // #region Grace period to prevent animation-triggered mouseleave from dismissing panels.
      let lastPanelShownAt = 0;
      const PANEL_GRACE_MS = 350;
      // #endregion Grace period to prevent animation-triggered mouseleave from dismissing panels.

      const cancelDismiss = () => {
        if (dismissTimeoutId !== undefined) {
          clearTimeout(dismissTimeoutId);
          dismissTimeoutId = undefined;
        }
      };

      const scheduleDismiss = (skipGrace = false) => {
        // #region Skip dismiss during animation grace period.
        if (!skipGrace && Date.now() - lastPanelShownAt < PANEL_GRACE_MS) {
          return;
        }
        // #endregion Skip dismiss during animation grace period.
        cancelDismiss();
        dismissTimeoutId = setTimeout(() => {
          dismissTimeoutId = undefined;

          if (!flagMouseOverCDetails && !flagMouseOverList && currentCDetailBlurAction) {
            currentCDetailBlurAction();
            currentCDetailBlurAction = undefined;
          }
        }, 250);
      };

      // #region Prevent cDetails clicks from blurring the active input (same pattern as SVManager).
      cDetails.addEventListener("mousedown", (event) => {
        event.preventDefault();
      });
      // #endregion Prevent cDetails clicks from blurring the active input (same pattern as SVManager).
      cDetails.addEventListener("mouseenter", (event) => {
        flagMouseOverCDetails = true;
        cancelDismiss();
      });
      cDetails.addEventListener("mouseleave", (event) => {
        flagMouseOverCDetails = false;

        if (currentCDetailBlurAction) {
          scheduleDismiss();
        }
      });

      epManager.addEventListener("mouseenter", () => {
        flagMouseOverList = true;
        cancelDismiss();
      });
      epManager.addEventListener("mouseleave", () => {
        flagMouseOverList = false;

        if (currentCDetailBlurAction) {
          scheduleDismiss();
        }
      });

      optioninput.addEventListener("mouseenter", () => {
        flagMouseOverList = true;
        cancelDismiss();
      });
      optioninput.addEventListener("mouseleave", () => {
        flagMouseOverList = false;

        if (currentCDetailBlurAction) {
          scheduleDismiss();
        }
      });
      // #endregion Set up Focus & Mouseover-Flag
      // #region Styling
      cDetails.style.position = "absolute";
      cDetails.style.display = "none";
      cDetails.style.border = "solid";
      cDetails.style.padding = ".5em";
      cDetails.style.zIndex = "100";
      cDetails.style.borderColor = "darkorange";
      cDetails.style.backgroundImage = `url("${baseURL}plugin?name=Resource&Path=/com/github/xima_formcycle_entwicklerkreis/fc/plugin/codbi/Symbol_CodBi.svg"), linear-gradient( 130deg,rgba( 42, 123, 155, 1 ) 0%, rgba( 216, 216, 235, 1 ) 50%, rgba( 42, 123, 155, 1 ) 100% )`;
      cDetails.style.backgroundSize = "contain";
      cDetails.style.backgroundPosition = "center";
      cDetails.style.backgroundRepeat = "no-repeat";
      cDetails.style.backgroundBlendMode = "overlay";
      cDetails.style.backgroundColor = "#FFFFFFCC";
      cDetails.style.borderRadius = ".5em";
      cDetails.style.boxShadow = "0 0 .5em black";
      cDetails.style.opacity = ".9";
      cDetails.style.display = "none";
      cDetails.style.padding = "0";

      // #region Keyboard Navigation List Forwarding
      document.addEventListener("keydown", (event) => {
        if (
          (event.key === "ArrowUp" || event.key === "ArrowDown") &&
          flagMouseOverCDetails &&
          cDetails.style.display !== "none"
        ) {
          event.preventDefault();

          if (epManager.enabled && epManager.target) {
            epManager.onKeydownTarget(event);
          } else if (optioninput.enabled && optioninput.target) {
            optioninput.onKeydownTarget(event);
          }
        }
      });
      // #endregion Keyboard Navigation List Forwarding
      // #region Global dismiss: hide cDetails when focus moves to an iframe or clicking outside.
      const dismissAll = () => {
        cDetails.style.display = "none";
        epManager.enabled = false;
        optioninput.enabled = false;
        cancelDismiss();
        currentCDetailBlurAction = undefined;
      };

      // #region Dismiss on focus leaving to iframe (designer canvas).
      document.addEventListener("focusout", () => {
        if (cDetails.style.display === "none") {
          return;
        }

        requestAnimationFrame(() => {
          const active = document.activeElement;
          // #region Determine whether focus has left the CodBi controls.
          const focusInCodbi =
            (active !== null && cDetails.contains(active)) ||
            (active !== null && epManager.contains(active)) ||
            (active !== null && optioninput.contains(active)) ||
            active === epManager.target ||
            active === optioninput.target;
          // #endregion Determine whether focus has left the CodBi controls.
          if (!focusInCodbi && !flagMouseOverCDetails) {
            dismissAll();
          }
        });
      });
      // #endregion Dismiss on focus leaving to iframe (designer canvas).

      // #region Dismiss on clicking outside CodBi controls.
      document.addEventListener("pointerdown", (event) => {
        if (cDetails.style.display === "none") {
          return;
        }

        const target = event.target as Node;

        if (
          cDetails.contains(target) ||
          epManager.contains(target) ||
          optioninput.contains(target) ||
          epManager.target?.contains(target) ||
          optioninput.target?.contains(target)
        ) {
          return;
        }

        dismissAll();
      });
      // #endregion Dismiss on clicking outside CodBi controls.
      // #endregion Global dismiss: hide cDetails when focus moves to an iframe or clicking outside.

      // #endregion Styling
      cDetails.classList.add("---CodBi", "--Panel", "--APIDoc");
      // #region Injection
      const loader = document.createElement("div");

      loader.classList.add("APIDocLoader");

      const docViewer = document.createElement("object");

      docViewer.id = "CodBi_APIDocViewer";

      cDetails.appendChild(loader);
      cDetails.appendChild(docViewer);

      const cssDetails = document.createElement("style");

      cssDetails.textContent = `
          @keyframes kfSpinner { 100% { transform : rotate( 1turn )}}
          .APIDocLoader          { align-self : anchor-center ; justify-self : anchor-center ; width : 10% ; position : absolute ; text-align : center ; margin : auto ; aspect-ratio : 1 ;
                                   display : grid ; border : 2px solid #0000 ; border-radius : 50% ;
                                   border-right-color :  #1e79ee ; animation : kfSpinner 1s infinite linear ;}
          .APIDocLoader::before,
          .APIDocLoader::after   { content : ""; grid-area : 1/1 ; margin : 2px ; border : inherit ;
                                   border-radius : 50% ; animation : kfSpinner 2s infinite ;}
          .APIDocLoader::after   { margin : 8px ;
                                   animation-duration : 1.5s ;}

          @keyframes kfFadeIN_APIDoc {
            0% { scale : 1.1 ; opacity : 0 ;}
            100% { scale : 1 ; opacity : .9 ;}}
          .---CodBi.--Panel.--APIDoc  { animation : kfFadeIN_APIDoc .25s ease-in forwards ;}
          object#CodBi_APIDocViewer   { opacity : .8 ; width : 100% !important ; height : 100% !important ; border-radius : .5em ;}`;

      cDetails.prepend(cssDetails);
      document.body?.appendChild(cDetails);
      // #endregion Injection
      // #region Remove loader when having loaded for the first time in session
      /**
       * Handles the {@link cDetails } **load** event.
       *
       * @param event The {@link Event } received. */
      const onFirstDocLoad = (event: Event) => {
        (cDetails.querySelector(".APIDocLoader") as HTMLDivElement).remove();

        getDetailsObject(cDetails)?.removeEventListener("load", onFirstDocLoad);
      };

      getDetailsObject(cDetails)?.addEventListener("load", onFirstDocLoad);

      // #endregion Remove loader when having loaded for the first time in session
      // #region Retrieve Local API Doc
      const $ = getJQuery();

      $.ajax({
        url: `${baseURL}plugin?name=CodBi_LocalAPIDoc`,
        type: "GET",
        headers: {
          "X-Action": "Retrieve",
        },
        success: (response) => {
          // #region Load into global structures and components
          // Restore built-in entries that may have been overridden by a previous sync.
          for (const key in builtinFunctionalities) {
            window.CodbiPluginData.detFunctionalities[key] = JSON.parse(JSON.stringify(builtinFunctionalities[key]));
          }

          for (const key in builtinElementplaceholder) {
            window.CodbiPluginData.detElementplaceholder[key] = JSON.parse(
              JSON.stringify(builtinElementplaceholder[key]),
            );
          }

          for (const functionality in response.detFunctionalities) {
            const stored = response.detFunctionalities[functionality];
            // Merge OVER the freshly restored built-in entry instead of replacing it wholesale, so the
            // build-time metadata the stored doc does not carry — the parameter TYPE map (`parameters`)
            // and the supported form-element types — survives. Otherwise a stored API-doc entry would
            // strip `parameters` and turn every typed editor back into a plain text input.
            const builtin = window.CodbiPluginData.detFunctionalities[functionality];

            window.CodbiPluginData.detFunctionalities[functionality] = {
              ...builtin,
              ...stored,
              parameters: stored?.parameters ?? builtin?.parameters,
              supportedFormelementtypes: stored?.supportedFormelementtypes ?? builtin?.supportedFormelementtypes,
              // The stored API-doc entry does not carry the short description, so keep the build-time one.
              Summary: stored?.Summary ?? builtin?.Summary,
            };

            getJQuery().ajax({
              url: `${baseURL}plugin?name=CodBi_LocalAPIDoc`,
              type: "GET",
              headers: {
                "X-Action": "Code",
                "X-ActionDetail": "Functionality",
                "X-Element": functionality,
              },
              success: (response) => {
                if (response.result !== "NONE") {
                  if (document.readyState === "complete") {
                    (window.CodbiPluginData.detFunctionalities[functionality] as unknown as { Code: string }).Code =
                      response.result.replaceAll("<|>", '"');
                  }
                  return;
                }
                // No code body in the database: this is a parent path-segment node (e.g. the `Lokaler`
                // of `Lokaler.Rechner`) — applying it to a form element is senseless, so drop it from
                // the registry. Only LOCAL entries reach here; built-ins are never part of the stored
                // response. Do not touch the registry while the document is still being parsed.
                if (document.readyState === "complete") {
                  delete window.CodbiPluginData.detFunctionalities[functionality];
                  window.CodbiPluginData?.refreshElementConfig?.();
                }
              },
            });
          }

          if (response.fslFunctionalities) {
            // Rebuilt from the BUILT-IN listing + the STORED one (never from the previously merged
            // state) — a deleted local functionality/EP must disappear instead of lingering.
            const newFsl = parseFileListResponse(response.fslFunctionalities);
            window.CodbiPluginData.fslFunctionalities = JSON.stringify([
              ...new Set([...parseFileListResponse(builtinFslFunctionalities), ...newFsl]),
            ]);
          }

          for (const placeholder in response.detElementplaceholder) {
            window.CodbiPluginData.detElementplaceholder[placeholder] = response.detElementplaceholder[placeholder];

            getJQuery().ajax({
              url: `${baseURL}plugin?name=CodBi_LocalAPIDoc`,
              type: "GET",
              headers: {
                "X-Action": "Code",
                "X-ActionDetail": "Elementplaceholder",
                "X-Element": placeholder,
              },
              success: (response) => {
                if (response.result !== "NONE") {
                  if (document.readyState === "complete") {
                    (window.CodbiPluginData.detElementplaceholder[placeholder] as unknown as { Code: string }).Code =
                      response.result.replaceAll("<|>", '"');
                  }
                }
              },
            });
          }

          if (response.fslElementplaceholder) {
            const newEp = parseFileListResponse(response.fslElementplaceholder);
            window.CodbiPluginData.fslElementplaceholder = JSON.stringify([
              ...new Set([...parseFileListResponse(builtinFslElementplaceholder), ...newEp]),
            ]);
          }

          if (response.detStandards) {
            for (const key in response.detStandards) {
              window.CodbiPluginData.detStandards[key] = response.detStandards[key];

              getJQuery().ajax({
                url: `${baseURL}plugin?name=CodBi_LocalAPIDoc`,
                type: "GET",
                headers: {
                  "X-Action": "Code",
                  "X-ActionDetail": "Standard",
                  "X-Element": key,
                },
                success: (response) => {
                  if (response.result !== "NONE") {
                    if (document.readyState === "complete") {
                      (window.CodbiPluginData.detStandards[key] as unknown as { Code: string }).Code =
                        response.result.replaceAll("<|>", '"');
                    }
                  }
                },
              });
            }
          }

          if (response.fileListing) {
            // THE form-level standard-configuration listing is built from this array, so it must be
            // rebuilt (built-ins + stored) rather than merged: a deleted local configuration kept its
            // `.js` here and therefore stayed offered in the form's CodBi panel forever (reported).
            //
            // The STORED list itself can carry such a leftover too (the manager removes the entry from
            // `detStandards` but a `.js` name that was added in an earlier session survives in the
            // documentation JSON). A name is therefore only kept when the stored documentation really
            // defines that standard configuration — a `.js` without an entry can never be activated,
            // it can only show up as a dead row.
            // Two conditions, both mirroring what the local API-doc MANAGER itself treats as a real
            // entry: (1) the stored documentation must define that key at all, and (2) its
            // `Description` must be non-empty — an empty one marks a bare tree PATH SEGMENT, which the
            // manager never lists. Assistant-generated entries that were deleted (or written with a
            // casing the manager lowercases) survived as such stubs: invisible in the manager, yet
            // listed here and impossible to remove there (reported).
            const storedStandards = new Set(
              Object.entries(response.detStandards ?? {})
                .filter(([, def]) => String((def as { Description?: string } | null)?.Description ?? "").trim() !== "")
                .map(([key]) => key.toLowerCase()),
            );
            const baseName = (file: string): string =>
              file.lastIndexOf(".") !== -1 ? file.substring(0, file.lastIndexOf(".")) : file;
            // The plugin's own (built-in) standards are ALWAYS legitimate, even though the stored
            // documentation never mentions them — only a name that is neither built-in nor backed by a
            // stored entry can be a leftover of a deleted local configuration.
            const builtinNames = new Set(
              parseFileListResponse(builtinFileListing).map((file) => baseName(file).toLowerCase()),
            );
            const isReal = (file: string): boolean => {
              const name = baseName(file).toLowerCase();
              return builtinNames.has(name) || storedStandards.has(name);
            };
            const storedEntries = parseFileListResponse(response.fileListing);
            const newFl = storedEntries.filter(isReal);
            const dropped = storedEntries.filter((file) => !isReal(file));
            if (dropped.length > 0) {
              console.info(
                "[[ CodBi ] ignored standard-configuration file(s) of deleted local elements " +
                  "(no matching entry in the local API doc):",
                dropped,
              );
            }
            window.CodbiPluginData.fileListing = JSON.stringify([
              ...new Set([...parseFileListResponse(builtinFileListing), ...newFl]),
            ]);
            // #region DIAGNOSTIC: why is a standard configuration missing from the form panel?
            // The form panel's tree (`MultiSelect.populateStandards`) is built from
            // `CodbiPluginData.fileListing` and from NOTHING else, and this block is the only place
            // that filters it. One verdict per STORED configuration plus the final listing, so a
            // missing id can be traced to its reason instead of guessed:
            //   - not in `detStandards`             -> never stored (check the server's Retrieve log)
            //   - in `detStandards`, description "" -> hidden on purpose (treated as a path segment)
            //   - in `detStandards` but no `.js`    -> cannot be listed at all
            //   - matches a built-in                -> always listed
            console.info(
              "[[ CodBi ][ StandardListing ] stored standard configurations:",
              Object.keys(response.detStandards ?? {}).map((key) => {
                const def = response.detStandards[key] as { Description?: string; Code?: string } | null;
                const description = String(def?.Description ?? "");
                const lower = key.toLowerCase();
                return {
                  id: key,
                  description:
                    description === "" ? "<EMPTY - hidden by the designer>" : `${description.length} char(s)`,
                  codeLength: String(def?.Code ?? "").length,
                  inStoredFileListing: storedEntries.some((file) => baseName(file).toLowerCase() === lower),
                  matchesBuiltin: builtinNames.has(lower),
                };
              }),
            );
            console.info(
              "[[ CodBi ][ StandardListing ] stored fileListing:",
              storedEntries,
              "| builtin fileListing:",
              parseFileListResponse(builtinFileListing),
              "| dropped (no detStandards entry with a description):",
              dropped,
              "| merged fileListing (before deriving missing entries):",
              JSON.parse(String(window.CodbiPluginData.fileListing ?? "[]")),
            );
            // #endregion
          } else {
            // No stored standards at all: the listing is the pure built-in one. Ghosts of deleted
            // local configurations must not survive here either.
            window.CodbiPluginData.fileListing = JSON.stringify(parseFileListResponse(builtinFileListing));
            console.info(
              "[[ CodBi ][ StandardListing ] the stored documentation carries NO fileListing - only " +
                "built-in configurations reach the form panel. Stored detStandards key(s):",
              Object.keys(response.detStandards ?? {}),
              "| builtin listing:",
              parseFileListResponse(builtinFileListing),
            );
          }

          // #region Derive missing listing entries from the stored documentation
          // `fileListing` is the ONLY source of the form panel's standard-configuration tree
          // (`MultiSelect.populateStandards`), and an entry whose `<id>.js` never made it into that
          // array can NEVER be listed - no matter that `detStandards` defines it completely. That
          // happened for configurations committed before the writer started appending the file name,
          // and it happens for every writer that does not touch the listings. Derive the file names
          // from the stored entries themselves, using the very same "non-empty Description" rule the
          // listings use, so anything the documentation DEFINES becomes selectable. Idempotent: the
          // names are de-duplicated on every merge.
          const derivedFileNames = (declared: Record<string, unknown> | undefined): string[] =>
            Object.entries(declared ?? {})
              .filter(([, def]) => String((def as { Description?: string } | null)?.Description ?? "").trim() !== "")
              .map(([key]) => `${key}.js`);
          const unionWithFileNames = (serialized: string | undefined, extra: readonly string[]): string =>
            JSON.stringify([...new Set([...parseFileListResponse(String(serialized ?? "[]")), ...extra])]);

          const derivedStandards = derivedFileNames(response.detStandards);
          const derivedFunctionalities = derivedFileNames(response.detFunctionalities);
          const derivedPlaceholders = derivedFileNames(response.detElementplaceholder);

          window.CodbiPluginData.fileListing = unionWithFileNames(window.CodbiPluginData.fileListing, derivedStandards);
          window.CodbiPluginData.fslFunctionalities = unionWithFileNames(
            window.CodbiPluginData.fslFunctionalities,
            derivedFunctionalities,
          );
          window.CodbiPluginData.fslElementplaceholder = unionWithFileNames(
            window.CodbiPluginData.fslElementplaceholder,
            derivedPlaceholders,
          );

          console.info(
            "[[ CodBi ][ StandardListing ] ensured listing entries for stored element(s) — standard " +
              "configurations:",
            derivedStandards,
            "| functionalities:",
            derivedFunctionalities,
            "| element placeholders:",
            derivedPlaceholders,
            "| final fileListing the panel receives:",
            JSON.parse(String(window.CodbiPluginData.fileListing ?? "[]")),
          );
          // #endregion

          // #region Prune LOCAL entries the stored documentation no longer contains
          // A deleted local element is simply absent from the response, but the merges above only ADD
          // — so the per-element listings (and the form-level standards tree, which is built from
          // `fileListing`) kept offering it until the page was reloaded (reported). Only entries the
          // local API doc itself created (`local === true`) are pruned; built-ins are never touched.
          const removedLocals = [
            ...pruneRemovedLocalEntries(
              window.CodbiPluginData.detFunctionalities as unknown as Record<string, { local?: boolean }>,
              response.detFunctionalities,
            ),
            ...pruneRemovedLocalEntries(
              window.CodbiPluginData.detElementplaceholder as unknown as Record<string, { local?: boolean }>,
              response.detElementplaceholder,
            ),
            ...pruneRemovedLocalEntries(
              window.CodbiPluginData.detStandards as unknown as Record<string, { local?: boolean }>,
              response.detStandards,
            ),
          ];
          // LOCAL standard configurations WITHOUT a description are only tree path segments for the
          // manager (it hides and never offers them), but the per-element panel offered them as dead
          // rows. Drop them here so both surfaces agree.
          const hiddenWithoutDescription: string[] = [];
          for (const key of Object.keys(window.CodbiPluginData.detStandards)) {
            const entry = window.CodbiPluginData.detStandards[key] as { local?: boolean; Description?: string };
            if (entry?.local === true && String(entry?.Description ?? "").trim() === "") {
              delete (window.CodbiPluginData.detStandards as Record<string, unknown>)[key];
              removedLocals.push(key.toLowerCase());
              hiddenWithoutDescription.push(key);
            }
          }
          if (hiddenWithoutDescription.length > 0) {
            // DIAGNOSTIC: the most common reason for "my local standard configuration is not listed" —
            // it is stored, but WITHOUT a description, so it counts as a tree path segment and is
            // hidden here AND removed from the form panel's `fileListing`. Give it a description in the
            // local API-doc manager to make it selectable.
            console.info(
              "[[ CodBi ][ StandardListing ] hid local standard configuration(s) WITHOUT a description " +
                "(also removed from the form panel listing):",
              hiddenWithoutDescription,
            );
          }
          if (removedLocals.length > 0) {
            pruneLocalFileListings(removedLocals);
            console.info("[[ CodBi ] removed deleted local API-doc element(s):", removedLocals);
          }
          // #endregion

          setTimeout(() => {
            window.CodbiPluginData.populateStandards();
          });

          INSTANCE.tsCheck<HTMLElement>(document.querySelector('div[is = "xc-epmanager"]'), HTMLElement).setAttribute(
            "options",
            buildFileList(window.CodbiPluginData.fslFunctionalities),
          );

          INSTANCE.tsCheck<HTMLElement>(document.querySelector('div[is = "xc-epmanager"]'), HTMLElement).setAttribute(
            "epoptions",
            buildFileList(window.CodbiPluginData.fslElementplaceholder),
          );
          // #endregion Load into global structures and components
          // #region Load and inject Angular local API-Documentation-Manager web component
          // Guard against double-loading: enableAICodBiAssistantDialog() already injects cb-manager.js
          // (which defines cb-manager, cb-ai-assistant and cb-prompt-manager) on designer startup. Loading
          // the bundle again would re-run main.ts and throw "the name cb-manager has already been used".
          // Both call sites append the SAME build token, so the guard matches and the bundle loads once.
          const managerCacheSuffix = codbiManagerCacheSuffix();
          const managerScriptSrc = `${baseURL}plugin?name=Resource&Path=/com/github/xima_formcycle_entwicklerkreis/fc/plugin/codbi/cb-manager.js${managerCacheSuffix}`;
          const scriptAPIManager = document.createElement("script");

          scriptAPIManager.src = managerScriptSrc;

          if (!document.querySelector(`script[src="${managerScriptSrc}"]`)) {
            document.head.appendChild(scriptAPIManager);
          }

          const cssAPIManager = document.createElement("link");
          cssAPIManager.rel = "stylesheet";
          cssAPIManager.type = "text/css";
          cssAPIManager.href = `${baseURL}plugin?name=Resource&Path=/com/github/xima_formcycle_entwicklerkreis/fc/plugin/codbi/cb-manager.css${managerCacheSuffix}`;

          document.head.appendChild(cssAPIManager);
          document.body.insertAdjacentHTML(
            "beforeend",
            `
          <style>
            #cCodBi_LocalAPIDoc { z-index: 100 ; position : absolute ; left : -100vw ; top : 20vh ; width : 70vw ; height : 50vh ; pointer-events : none ; opacity : 0 ; transition : .35s all ;}
            #cCodBi_LocalAPIDoc.--opened { left : 0vw ; opacity : .9 ; pointer-events : all !important ;}}
            #cCodBi_LocalAPIDoc.--maximized { left : 0vw ; top : 0vh ; width : 100vw ; height : 100vh ; opacity : 1 ; border-radius : 0 ;}
            #cCodBi_LocalAPIDoc cb-manager { display : block ; height : 100% ;}</style>
          <div id = "cCodBi_LocalAPIDoc">
            <cb-manager apidoc      = '${JSON.stringify(response).replace(/&/g, "&amp;").replace(/'/g, "&#39;")}'
                        baseURL     = "${baseURL}"
                        language    = "${currentLanguage}"
                        resourceURL = "${baseURL}plugin?name=Resource&Path=/com/github/xima_formcycle_entwicklerkreis/fc/plugin/codbi/tinymce"
                        docPath     = "CodbiPluginData"
                        watermark   = "${baseURL}plugin?name=Resource&Path=/com/github/xima_formcycle_entwicklerkreis/fc/plugin/codbi/Symbol_CodBi.svg"></cb-manager></div>`,
          );
          // #region Register Hotkey ALT+C for displaying the manager and handle the manager's close button.
          const manager = document.querySelector("#cCodBi_LocalAPIDoc") as HTMLElement;

          manager.style.pointerEvents = "none";

          document.addEventListener("keyup", (event) => {
            if (event.altKey && event.key.toLowerCase() === "c") {
              // #region Do nothing if CodBi-Toggle is not checked.
              codbiToggle = document.querySelector("#form-codbi-prop-enable-input");

              if (codbiToggle && !(codbiToggle as HTMLInputElement).checked) {
                return;
              }
              // #region Do nothing if CodBi-Toggle is not checked.
              const scriptEditor = queryFirst<HTMLElement>([
                "#scriptForm\\:scriptTabs\\:xm-editor-js_editor",
                '[id$=":xm-editor-js_editor"]',
                '[id*="xm-editor-js_editor"]',
              ]);

              const activeElement = document.activeElement;

              if (scriptEditor?.contains(activeElement)) {
                if (!(activeElement instanceof HTMLElement)) {
                  return;
                }

                if (optioninput.enabled) {
                  optioninput.enabled = false;
                } else {
                  // #region Hide options for code templates when JS-Editor gets blurred.
                  const listener = (event) => {
                    if (optioninput.enabled && optioninput.mode === "Code Template") {
                      optioninput.enabled = false;
                      activeElement.removeEventListener("blur", listener);
                    }
                  };

                  activeElement.addEventListener("blur", listener);
                  // #endregion Hide options for code templates when JS-Editor gets blurred.
                  // #region Calculate Layout
                  const clientRect = activeElement.getBoundingClientRect();
                  const emPixels = getEmSizeInPixels(activeElement) * 22;
                  const top = clientRect.top + clientRect.height;

                  optioninput.style.top = `${(top > 0 ? top : 0) + emPixels / 11}px`;
                  optioninput.style.left = `${clientRect.left + clientRect.width / 2}px`;
                  optioninput.style.maxHeight = `${emPixels}px`;
                  // #endregion Calculate Layout
                  optioninput.mode = "Code Template";
                  // #region Define Code Template Options
                  optioninput.options = [
                    window.CodbiPluginData.retrieveManagerTranslatedResource("CodeTemplate_Functionality"),
                    window.CodbiPluginData.retrieveManagerTranslatedResource("CodeTemplate_EP"),
                    window.CodbiPluginData.retrieveManagerTranslatedResource("CodeTemplate_Standard"),
                    window.CodbiPluginData.retrieveManagerTranslatedResource("CodeTemplate_Functionality_Extend"),
                    window.CodbiPluginData.retrieveManagerTranslatedResource("CodeTemplate_EP_Extend"),
                  ];
                  // #endregion Define Code Template Options
                  optioninput.enabled = true;
                  lastPanelShownAt = Date.now();
                  const target =
                    activeElement instanceof HTMLInputElement
                      ? activeElement
                      : activeElement instanceof HTMLTextAreaElement
                        ? (activeElement as unknown as HTMLInputElement)
                        : null;

                  if (!target) {
                    optioninput.enabled = false;
                    return;
                  }

                  optioninput.target = target;
                  optioninput.targetOptionTransformer = (toTransform: string): string => {
                    return "";
                  };
                  // #region Close the API Doc-Manager if it is opened.
                  if (manager.classList.contains("--opened")) {
                    manager.classList.remove("--opened");
                  }
                  // #endregion Close the API Doc-Manager if it is opened.
                }
              } else {
                manager.classList.toggle("--opened");
              }
            }
          });

          window.CodbiPluginData.managerClosed = () => {
            manager.classList.toggle("--opened");
          };

          window.CodbiPluginData.managerMaximize = () => {
            manager.classList.toggle("--maximized");
          };
          // #endregion Register Hotkey ALT+C for displaying the manager and handle the manager's close button.
          // #endregion Load and inject Angular local API-Documentation-Manager web component
        },
      });
      // #endregion Retrieve Local API Doc
      // #endregion Documentation Details Viewer
      // #region Define API-Doc layout update
      /**
       * Updates the {@link cDetails } layout according to the specified {@link HTMLElement } to **alignTo**.
       *
       * @param alignTo The {@link HTMLElement } to **alignTo**.*/
      const updateLayoutCDetails = (alignTo: HTMLElement) => {
        const rectToAlignTo = alignTo.getBoundingClientRect();
        const top = rectToAlignTo.top + (rectToAlignTo.height / 100) * 4.5;
        const margin = (window.innerWidth / 100) * 1;
        const leftSpace = rectToAlignTo.left;
        const rightSpace = window.innerWidth - rectToAlignTo.right;
        const useRightSide = rightSpace >= leftSpace;
        const availableWidth = Math.max(0, (useRightSide ? rightSpace : leftSpace) - margin * 2);

        cDetails.style.left = `${Math.ceil(
          useRightSide ? rectToAlignTo.right + margin : rectToAlignTo.left - availableWidth - margin,
        )}px`;
        cDetails.style.top = `${top > window.innerHeight / 2 ? window.innerHeight / 2 : top}px`;
        cDetails.style.width = `${Math.ceil(availableWidth)}px`;
        cDetails.style.height = `${(rectToAlignTo.height < window.innerHeight / 2 ? window.innerHeight / 2 : rectToAlignTo.height) - (rectToAlignTo.height / 100) * 10}px`;
      };
      // #endregion Define API-Doc layout update
      // #region Expose the shared documentation viewer to the per-element config panel
      /**
       * Opens the documentation of one **CodBi-Functionality** or **standard configuration** in the
       * shared API-Doc viewer (`cDetails`) — the very viewer the attribute-config (`ALT+F`) and
       * CSS-config (`.`) flows use — anchored next to the listing row it was invoked from (the
       * per-element CodBi config panel's listings call this on right-click).
       *
       * The viewer is kept open while the pointer reaches it in time: the pointer leaving the anchored
       * row schedules a dismissal (see {@link window.CodbiPluginData.codbiDocAnchorLeft}) that the
       * viewer's own `mouseenter` cancels.
       *
       * @param kind   The registry to read the description from.
       * @param id     The functionality id (matched case-insensitively) or the standard-configuration id.
       * @param anchor The listing row the viewer is positioned next to.
       */
      window.CodbiPluginData.showCodbiDoc = (
        kind: "functionality" | "standard",
        id: string,
        anchor?: HTMLElement | null,
      ): void => {
        const registry: Record<string, { Description?: string }> =
          kind === "standard" ? window.CodbiPluginData.detStandards : window.CodbiPluginData.detFunctionalities;
        const wanted = String(id ?? "").toLowerCase();
        let entry: { Description?: string } | undefined;

        for (const [candidate, value] of Object.entries(registry ?? {})) {
          if (candidate.toLowerCase() === wanted) {
            entry = value as { Description?: string };
            break;
          }
        }

        const description = getDescription(entry);

        if (description === "") {
          return;
        }

        renderDetails(cDetails, baseDocURL, description);
        cDetails.style.display = "block";
        lastPanelShownAt = Date.now();
        // The doc is dismissed when the pointer leaves the anchored listing row without reaching the
        // viewer in time — the action is registered here so `scheduleDismiss` can actually run it.
        currentCDetailBlurAction = () => {
          cDetails.style.display = "none";
          currentCDetailBlurAction = undefined;
        };

        if (anchor) {
          updateLayoutCDetails(anchor);
        }
      };
      /**
       * Notifies the shared API-Doc viewer that the pointer left the listing row whose documentation it
       * currently shows ({@link window.CodbiPluginData.showCodbiDoc}). Dismisses the viewer unless the
       * pointer reaches it within the grace period (the viewer's `mouseenter` cancels the dismissal).
       */
      window.CodbiPluginData.codbiDocAnchorLeft = (): void => {
        scheduleDismiss(true);
      };
      // #endregion Expose the shared documentation viewer to the per-element config panel
      // #endregion API-Documentation-Viewer
      // #endregion Style the functionality manager
      // #region Setup Attributes-Editor Monitoring
      const availableClasses = new Array<{ standard: string; name: string; description: string }>();

      let attributesEditorProcessed = false; // Set up dprocessing just once.
      let inTag = false;
      // #region Extend the variables tab.
      for (const globalVarsEditor of document.querySelectorAll(
        'a[href="#scriptForm:scriptTabs:varTab"], a[href$=":varTab"]',
      )) {
        globalVarsEditor.addEventListener("click", (event) => {
          const cellObserver = new MutationObserver((mutationsList, observer) => {
            for (const mutation of mutationsList) {
              if (mutation.type === "childList") {
                for (const added of mutation.addedNodes) {
                  const addedParent = added instanceof HTMLElement ? added.parentElement : null;

                  if (added instanceof HTMLInputElement && addedParent && matchesGridCellClass(addedParent, "r2")) {
                    // #region Do nothing if CodBi-Toggle is not checked.
                    codbiToggle = document.querySelector("#form-codbi-prop-enable-input");

                    if (codbiToggle && !(codbiToggle as HTMLInputElement).checked) {
                      return;
                    }
                    // #region Do nothing if CodBi-Toggle is not checked.
                    added.placeholder = "CodBi: ALT + V";

                    added.addEventListener("keydown", (event) => {
                      // #region Do nothing if CodBi-Toggle is not checked.
                      codbiToggle = document.querySelector("#form-codbi-prop-enable-input");
                      if (codbiToggle && !(codbiToggle as HTMLInputElement).checked) {
                        return;
                      }
                      // #region Do nothing if CodBi-Toggle is not checked.
                      if (event.altKey && (event.key === "v" || event.key === "V")) {
                        // #region Global variables listing
                        const globalVariables = new Array<string>();

                        for (const standard in window.CodbiPluginData.detStandards) {
                          if (window.CodbiPluginData.detStandards[standard]?.globals) {
                            for (const global in window.CodbiPluginData.detStandards[standard].globals) {
                              globalVariables.push(`[ ${standard} ] ${global}`);
                            }
                          }
                        }

                        for (const functionality in window.CodbiPluginData.detFunctionalities) {
                          for (const parameter in window.CodbiPluginData.detFunctionalities[functionality]?.Parameter) {
                            globalVariables.push(`${functionality.replace(/\./g, "_")}_${parameter}`);
                          }
                        }
                        // #endregion Global variables listing
                        // #region Configure <XC-OptionInput> to show the globally available variables.
                        optioninput.mode = "Global Variable";
                        optioninput.options = globalVariables;
                        optioninput.enabled = true;
                        lastPanelShownAt = Date.now();
                        optioninput.target = added;
                        optioninput.targetOptionTransformer = (toTransform: string): string => {
                          if (toTransform.indexOf("[") !== -1) {
                            return toTransform.substring(toTransform.indexOf("]") + 1).trim();
                          }

                          return toTransform;
                        };
                        // #endregion Configure <XC-OptionInput> to show the globally available variables.
                        // #region Show corresponding documentation when <XC-OptionInput>'s current option changed.
                        optioninput.onOptionChanged.push((newOption) => {
                          if (newOption.indexOf("_")) {
                            return;
                          }

                          const detailsObject = getDetailsObject(cDetails);

                          if (detailsObject) {
                            detailsObject.setAttribute(
                              "data",
                              `${window.CodbiPluginData.docsAPI?.[currentLanguage] ?? window.CodbiPluginData.docsAPI?.en ?? ""}${
                                newOption.indexOf("[") !== -1
                                  ? window.CodbiPluginData.detStandards[
                                      newOption
                                        .substring(newOption.indexOf("[") + 1, newOption.lastIndexOf("]") - 1)
                                        .trim()
                                    ]?.Description
                                  : window.CodbiPluginData.detFunctionalities[
                                      newOption.substring(0, newOption.lastIndexOf("_")).replace(/_/g, ".").trim()
                                    ]?.Description
                              }`,
                            );
                          }
                        });
                        // #endregion Show corresponding documentation when <XC-OptionInput>'s current option changed.
                        // #region Insert proper global variable when <XC-OptionInput>'s current option was selected.
                        optioninput.onOptionSelected.push((newOption) => {
                          if (optioninput.mode === "Code Template") {
                            return;
                          }

                          if (added.value.indexOf("[") !== -1) {
                            added.value = added.value.substring(added.value.indexOf("]") + 2).trim();
                          } else {
                            added.value = added.value.replace("data-cb-", "");
                          }

                          const optionTargetRow = getAncestor(optioninput.target, 2);

                          if (!optionTargetRow) {
                            return;
                          }

                          const valueCell = queryGridCell(optionTargetRow, "r4");
                          const spec = variableParameterSpec(added.value);
                          const specType = (spec?.type ?? "").toLowerCase();
                          // Mirror the conditions of `syncVariableControl`: a CodBi parameter that
                          // declares a usable datatype must NOT open the variables grid's plain
                          // string editor. Commit the NAME edit, let the type-aware value control
                          // (checkbox / number input / enum select) mount, and focus it.
                          const typed =
                            specType === "boolean" ||
                            specType === "integer" ||
                            specType === "number" ||
                            (specType === "enum" && (spec?.options?.length ?? 0) > 0);

                          if (typed) {
                            // Keep the proven commit path (clicking the value cell commits the
                            // NAME edit), then close the plain string editor it may have opened so
                            // the type-aware control can mount over the cell.
                            valueCell?.click();

                            const focusTypedControl = (attempt: number): void => {
                              const cell =
                                valueCell?.isConnected === true ? valueCell : queryGridCell(optionTargetRow, "r4");

                              if (!cell) {
                                return;
                              }

                              const control = cell.querySelector<HTMLElement>(`[${VAR_CONTROL_ATTR}]`);

                              if (control) {
                                const focusable = control.matches("input,select")
                                  ? control
                                  : control.querySelector<HTMLElement>("input,select");
                                (focusable ?? control).focus();
                                return;
                              }

                              const editor = Array.from(
                                cell.querySelectorAll<HTMLInputElement | HTMLTextAreaElement>("input,textarea"),
                              ).find((candidate) => !candidate.closest(`[${VAR_CONTROL_ATTR}]`));

                              if (editor) {
                                editor.blur();
                                scheduleVariableButtonDecorate();
                              }

                              if (attempt < 8) {
                                window.setTimeout(() => focusTypedControl(attempt + 1), 40);
                                return;
                              }

                              // No typed control mounted (e.g. the current value is an EP
                              // expression) — leave the grid's own editor usable.
                              cell.click();
                            };

                            window.setTimeout(() => focusTypedControl(0), 0);
                            return;
                          }

                          if (valueCell) {
                            valueCell.click();
                          }
                        });
                        // #endregion Insert proper global variable when <XC-OptionInput>'s current option was selected.
                        // #region Properly layout <XC-OptionInput>.
                        const addedContainer = added.parentElement;

                        if (addedContainer) {
                          const rectAdded = INSTANCE.tsCheck<HTMLElement>(
                            addedContainer,
                            HTMLElement,
                          ).getBoundingClientRect();

                          optioninput.style.maxHeight = `${window.innerHeight - Math.ceil(rectAdded.bottom)}px`;
                          optioninput.style.top = "5vh";
                          optioninput.style.left = `${Math.ceil(rectAdded.left)}px`;
                          optioninput.style.maxHeight = `${Math.ceil(rectAdded.top - (window.innerHeight / 100) * 7)}px`;

                          cDetails.style.display = "block";

                          updateLayoutCDetails(optioninput);
                          // #endregion Properly layout <XC-OptionInput>.
                          // #region Initial API Doc loading
                          const baseDocURL =
                            window.CodbiPluginData.docsAPI?.[currentLanguage] ??
                            window.CodbiPluginData.docsAPI?.en ??
                            "";
                          // #region Retrieve the proper description according to the new option's structure that identifies the type of dialogue we're actually in.
                          const description =
                            getDescription(
                              window.CodbiPluginData.detFunctionalities[
                                globalVariables[0]
                                  .substring(0, globalVariables[0].indexOf("/") - 1)
                                  .toLowerCase()
                                  .trim()
                              ],
                            ) ||
                            (globalVariables[0].indexOf("[") !== -1
                              ? getDescription(
                                  window.CodbiPluginData.detStandards[
                                    globalVariables[0].substring(1, globalVariables[0].indexOf("]") - 1).trim()
                                  ],
                                )
                              : getDescription(
                                  window.CodbiPluginData.detFunctionalities[
                                    globalVariables[0]
                                      .substring(0, globalVariables[0].lastIndexOf("_"))
                                      .replace(/_/g, ".")
                                      .trim()
                                  ],
                                ));
                          // #endregion Retrieve the proper description according to the new option's structure that identifies the type of dialogue we're actually in.
                          renderDetails(cDetails, baseDocURL, description);
                          // #endregion Initial API Doc loading
                        }
                      }
                    });
                    // #region Blend out CodBi-Interface when leaving a global variable input field.
                    added.addEventListener("blur", (event) => {
                      if (!flagMouseOverCDetails) {
                        cDetails.style.display = "none";
                        optioninput.enabled = false;
                      } else {
                        currentCDetailBlurAction = () => {
                          cDetails.style.display = "none";
                          optioninput.enabled = false;
                        };
                      }
                    });
                    // #endregion Blend out CodBi-Interface when leaving a global variable input field.
                  }
                }
              }
            }
          });
          // #region Observe the global variables.
          const varsEditor = queryFirst<HTMLElement>(["#varseditor", '[id$="varseditor"]']);

          if (!varsEditor) {
            return;
          }

          // #region Refresh RUNNING element previews after a form global variable changed.
          // The variables tab is where the ALT+V global-variable picker writes its value. A global
          // variable feeds the CodBi parameters (`<functionality>_<parameter>`) and the standard
          // configurations' `globals`, so the server-rendered element previews must be re-applied
          // with the freshly synced draft.
          //
          // FORMCYCLE's grid creates its cell editor on demand and removes it on commit (Enter or
          // focus loss), so the input's value is remembered on `focusin` and compared when the cell
          // is committed (`change`/`focusout` and the Enter keydown). Only an ACTUAL value change
          // notifies — merely moving through the grid must not reload any preview.
          const variableEditorValues = new WeakMap<Element, string>();
          const isVariableEditor = (
            node: EventTarget | null,
          ): node is HTMLInputElement | HTMLTextAreaElement | HTMLSelectElement =>
            node instanceof HTMLInputElement ||
            node instanceof HTMLTextAreaElement ||
            node instanceof HTMLSelectElement;
          const notifyVariablePreviewChange = (event: Event): void => {
            const target = event.target;

            if (!isVariableEditor(target)) {
              return;
            }

            const previous = variableEditorValues.get(target);
            variableEditorValues.set(target, target.value);

            // No baseline (the editor was not observed on focus) or an unchanged value: nothing to do.
            if (previous === undefined || previous === target.value) {
              return;
            }

            notifyFormPreviewChanged();
          };
          varsEditor.addEventListener(
            "focusin",
            (event: Event) => {
              if (isVariableEditor(event.target)) {
                variableEditorValues.set(event.target, event.target.value);
              }
            },
            true,
          );
          for (const type of ["change", "focusout"] as const) {
            varsEditor.addEventListener(type, notifyVariablePreviewChange, true);
          }
          // The grid commits on Enter; capture the keydown BEFORE the editor is removed, so the
          // freshly typed value still reaches the comparison above.
          varsEditor.addEventListener(
            "keydown",
            (event: KeyboardEvent) => {
              if (event.key === "Enter") {
                notifyVariablePreviewChange(event);
              }
            },
            true,
          );
          // #endregion Refresh RUNNING element previews after a form global variable changed.

          // #region EP-builder buttons for CodBi global variables in the variables grid.
          /** Structural view of one entry of the designer's variables model. */
          interface IVariableRowData {
            aliasname?: string;
            id?: string;
            idx?: number;
            name?: string;
            serveronly?: boolean;
            value?: string;
          }
          /** Structural view of the designer APIs used to read/write a form variable. */
          interface IVariableDesigner {
            getVariables?: () => Array<IVariableRowData>;
            getLayoutView?: () => { setVariables?: (vars: Array<IVariableRowData>) => void } | undefined;
            getPersistDiffer?: () => { checkForChanges?: () => void } | undefined;
          }
          /** Button class of the EP-builder launcher placed inside a variable's value cell. */
          const VAR_EPB_BUTTON_CLASS = "codbi-vars-epb-button";
          /** Button class of the CSV-grid-editor launcher placed inside a variable's value cell. */
          const VAR_CSV_BUTTON_CLASS = "codbi-vars-csv-button";
          /** Marks the type-aware value control inserted into a variable's value cell. */
          const VAR_CONTROL_ATTR = "data-codbi-vars-control";

          /**
           * One cell of a variables-editor row. The grid columns are (delete, serveronly, name,
           * aliasname, value), and SlickGrid renders each cell with its 0-based column index in the
           * `l<n>`/`r<n>` classes — so the variable's NAME is `r2` and its VALUE is `r4`.
           */
          const variableCell = (row: Element, marker: "r2" | "r4"): HTMLElement | null =>
            Array.from(row.querySelectorAll<HTMLElement>(".slick-cell")).find((cell) =>
              cell.classList.contains(marker),
            ) ?? null;

          /** @returns the visible text (or the active editor's value) of a variable cell. */
          const variableCellText = (cell: HTMLElement | null): string => {
            if (!cell) {
              return "";
            }
            // Our own type-aware control is authoritative while it is mounted (a checkbox reports
            // its checked state rather than its meaningless `value`).
            const overlay = cell.querySelector<HTMLElement>(`[${VAR_CONTROL_ATTR}]`);
            const overlayControl = overlay?.matches("input,select,textarea")
              ? (overlay as HTMLInputElement | HTMLSelectElement | HTMLTextAreaElement)
              : overlay?.querySelector<HTMLInputElement | HTMLSelectElement | HTMLTextAreaElement>(
                  "input,select,textarea",
                );
            if (overlayControl) {
              return overlayControl instanceof HTMLInputElement && overlayControl.type === "checkbox"
                ? overlayControl.checked
                  ? "true"
                  : "false"
                : overlayControl.value.trim();
            }
            // The grid's own cell editor (never one of our controls).
            const control = Array.from(
              cell.querySelectorAll<HTMLInputElement | HTMLTextAreaElement | HTMLSelectElement>(
                "input,textarea,select",
              ),
            ).find((candidate) => !candidate.closest(`[${VAR_CONTROL_ATTR}]`));
            if (control) {
              return control.value.trim();
            }
            // Exclude our own launcher button from the cell's text.
            const clone = cell.cloneNode(true) as HTMLElement;
            for (const node of Array.from(clone.querySelectorAll(`.${VAR_EPB_BUTTON_CLASS}`))) {
              node.remove();
            }
            return (clone.textContent ?? "").trim();
          };

          /** @returns the name and value of one variables-editor row. */
          const readVariableRow = (row: Element): { name: string; value: string } => ({
            name: variableCellText(variableCell(row, "r2")),
            value: variableCellText(variableCell(row, "r4")),
          });

          /**
           * Every name that counts as a **CodBi global variable**: the standard configurations'
           * `globals` keys plus the functionality parameters `<Functionality>_<parameter>` — exactly
           * the entries the ALT+V picker lists in the variables tab. Sorted longest-first so a
           * longer name is tested before one of its prefixes.
           */
          const codbiGlobalVariableNames = (): Array<string> => {
            const names = new Set<string>();
            try {
              const data = window.CodbiPluginData;
              for (const standard of Object.keys(data?.detStandards ?? {})) {
                for (const name of Object.keys(data?.detStandards?.[standard]?.globals ?? {})) {
                  if (name.trim() !== "") {
                    names.add(name.trim());
                  }
                }
              }
              const functionalities = data?.detFunctionalities ?? {};
              for (const func of Object.keys(functionalities)) {
                for (const parameter of Object.keys(functionalities[func]?.Parameter ?? {})) {
                  names.add(`${func.replace(/\./g, "_")}_${parameter}`);
                }
              }
            } catch {
              /* plugin data not ready — treat as "no CodBi globals" */
            }
            return Array.from(names).sort((left, right) => right.length - left.length);
          };

          /**
           * @returns whether the text references at least one CodBi global variable. The name must
           * appear as a WHOLE identifier token, so `CodBi_Holidays_States2` does not match
           * `CodBi_Holidays_States` (and therefore no stale EP launcher remains).
           */
          const containsCodbiGlobalVariable = (
            text: string,
            names: Array<string> = codbiGlobalVariableNames(),
          ): boolean => {
            const haystack = text.toLowerCase();
            return names.some((name) => {
              const needle = name.trim().toLowerCase();
              if (needle === "") {
                return false;
              }
              const escaped = needle.replace(/[.*+?^${}()|[\]\\]/g, "\\$&");
              return new RegExp(`(^|[^a-z0-9_])${escaped}(?![a-z0-9_])`, "i").test(haystack);
            });
          };

          /**
           * Writes a new value into the designer's variables model for the row that contains `row`.
           * The variables grid's own editor is only created on demand, so writing through the model
           * (`getVariables`/`setVariables`) is the reliable path; the persist differ is nudged so the
           * change is synced to the server draft the preview renders.
           */
          const applyVariableValue = (row: Element, value: string): void => {
            const info = readVariableRow(row);
            try {
              const designer = getDesignerInstance() as unknown as IVariableDesigner | undefined;
              const variables = designer?.getVariables?.() ?? [];
              let index = variables.findIndex(
                (entry) =>
                  String(entry.name ?? "").trim() === info.name && String(entry.value ?? "").trim() === info.value,
              );
              if (index < 0) {
                index = variables.findIndex((entry) => String(entry.name ?? "").trim() === info.name);
              }
              if (index < 0) {
                index = variables.findIndex((entry) => String(entry.value ?? "").trim() === info.value);
              }
              if (index >= 0) {
                const updated = variables.map((entry, entryIndex) =>
                  entryIndex === index ? { ...entry, value } : entry,
                );
                designer?.getLayoutView?.()?.setVariables?.(updated);
                designer?.getPersistDiffer?.()?.checkForChanges?.();
                notifyFormPreviewChanged();
                return;
              }
            } catch (x) {
              console.error("[CodBi] Variables: could not apply the composed EP value", x);
            }
            console.warn("[CodBi] Variables: could not resolve the edited variable row", info);
          };

          /** The datatype metadata of one CodBi functionality parameter. */
          interface IVariableParameterSpec {
            type?: string;
            options?: Array<string>;
            /** For `type: "csv"`: the ordered subpart (column) definitions. */
            columns?: Array<{
              name?: string;
              type?: string;
              options?: Array<string>;
              label?: string;
              default?: string;
              required?: boolean;
            }>;
            /** For `type: "csv"`: the singular name of one element/row. */
            itemName?: string;
            /** For `type: "csv"`: the separator between elements (rows). */
            itemSeparator?: string;
            /** For `type: "csv"`: the separator between subparts (columns) of one element. */
            fieldSeparator?: string;
            /** For `type: "css"`: which CSS flavour applies (stylesheet/declarations/classes/selector). */
            cssKind?: string;
          }

          /**
           * Resolves the datatype metadata of a global variable whose NAME is a CodBi functionality
           * parameter (`<Functionality>_<parameter>` — the long form the ALT+V picker inserts).
           * Standard configurations' `globals` carry no type information, so they stay plain text.
           */
          const variableParameterSpec = (name: string): IVariableParameterSpec | undefined => {
            const wanted = name.trim().toLowerCase();
            if (wanted === "") {
              return undefined;
            }
            const functionalities = window.CodbiPluginData?.detFunctionalities ?? {};
            for (const func of Object.keys(functionalities)) {
              const entry = functionalities[func];
              const prefix = `${func.replace(/\./g, "_")}_`.toLowerCase();
              if (!wanted.startsWith(prefix)) {
                continue;
              }
              const bare = wanted.substring(prefix.length);
              const parameterKey = Object.keys(entry.Parameter ?? {}).find((key) => key.toLowerCase() === bare);
              if (!parameterKey) {
                continue;
              }
              const metaKey = Object.keys(entry.parameters ?? {}).find((key) => key.toLowerCase() === bare);
              const meta = metaKey ? entry.parameters?.[metaKey] : undefined;
              // Legacy `{Type}` hint in the parameter description acts as the fallback (identical to
              // the form-element CodBi config panel).
              const legacyType = /\{\s*([A-Za-z]+)\s*\}/
                .exec(String(entry.Parameter?.[parameterKey] ?? ""))?.[1]
                ?.toLowerCase();
              const spec: IVariableParameterSpec = {
                type: meta?.type ?? legacyType ?? "string",
                options: meta?.options,
              };
              if (spec.type === "csv") {
                spec.columns = meta?.columns;
                spec.itemName = meta?.itemName;
                spec.itemSeparator = meta?.itemSeparator;
                spec.fieldSeparator = meta?.fieldSeparator;
              }
              if (spec.type === "css" || spec.type === "selector") {
                spec.cssKind = meta?.cssKind;
              }
              return spec;
            }
            return undefined;
          };

          /**
           * Keeps the type-aware value control of one variables-grid row in sync, mirroring the
           * parameter editors of the form-element CodBi config panel:
           * - `boolean` → checkbox (`true`/`false`),
           * - `integer`/`number` → number input (`step` `1`/`any`),
           * - `enum` (with options) → select.
           *
           * String/any parameters and **EP expressions** (`{ ... }`) keep the native text editing, so
           * a composed element-placeholder value can always be edited as text. The control writes
           * through {@link applyVariableValue } (model + persist differ + preview refresh).
           */
          const syncVariableControl = (
            row: Element,
            valueCell: HTMLElement,
            spec: IVariableParameterSpec | undefined,
          ): void => {
            const info = readVariableRow(row);
            const existing = valueCell.querySelector<HTMLElement>(`[${VAR_CONTROL_ATTR}]`);
            // The grid's own editor must always win while it is open.
            const gridEditing = Array.from(
              valueCell.querySelectorAll<HTMLInputElement | HTMLTextAreaElement | HTMLSelectElement>(
                "input,textarea,select",
              ),
            ).some((candidate) => !candidate.closest(`[${VAR_CONTROL_ATTR}]`));
            const type = (spec?.type ?? "").toLowerCase();
            const value = info.value;
            const looksLikeEp = /(^|[^°])\{/.test(value);
            const booleanLiteral = ["", "true", "false", "1", "0", "yes", "no", "on", "off"].includes(
              value.toLowerCase(),
            );
            const numericLiteral = value === "" || Number.isFinite(Number(value));

            let kind: "boolean" | "number" | "select" | null = null;
            if (!gridEditing && spec && !looksLikeEp) {
              if (type === "boolean" && booleanLiteral) {
                kind = "boolean";
              } else if ((type === "integer" || type === "number") && numericLiteral) {
                kind = "number";
              } else if (type === "enum" && (spec.options?.length ?? 0) > 0) {
                kind = "select";
              }
            }

            if (kind === null) {
              existing?.remove();
              return;
            }

            const signature = `${kind}\u0003${value}\u0003${(spec?.options ?? []).join("\u0002")}`;
            if (existing?.dataset.codbiControlSignature === signature) {
              return;
            }
            existing?.remove();

            const apply = (next: string): void => {
              applyVariableValue(row, next);
            };
            const control = document.createElement(
              kind === "boolean" ? "span" : kind === "number" ? "input" : "select",
            ) as HTMLElement;
            control.setAttribute(VAR_CONTROL_ATTR, "");
            control.dataset.codbiControlSignature = signature;
            control.dataset.codbiControlKind = kind;
            const bounds = {
              position: "absolute",
              right: "34px",
              top: "1px",
              bottom: "1px",
              boxSizing: "border-box",
              background: "#fff",
              zIndex: "4",
            } as const;

            if (kind === "boolean") {
              Object.assign(control.style, {
                ...bounds,
                left: "0",
                display: "flex",
                alignItems: "center",
                paddingLeft: "6px",
              });
              const checkbox = document.createElement("input");
              checkbox.type = "checkbox";
              checkbox.checked = ["true", "1", "yes", "on"].includes(value.toLowerCase());
              checkbox.addEventListener("change", () => apply(checkbox.checked ? "true" : "false"));
              control.appendChild(checkbox);
            } else if (kind === "number") {
              const input = control as HTMLInputElement;
              input.type = "number";
              input.step = type === "integer" ? "1" : "any";
              input.value = value;
              Object.assign(input.style, {
                ...bounds,
                left: "2px",
                border: "1px solid #d0d5dd",
                borderRadius: "3px",
                padding: "0 4px",
                font: "inherit",
              });
              input.addEventListener("change", () => apply(input.value));
              input.addEventListener("keydown", (event) => {
                if (event.key === "Enter") {
                  event.preventDefault();
                  input.blur();
                }
              });
            } else {
              const select = control as HTMLSelectElement;
              Object.assign(select.style, {
                ...bounds,
                left: "2px",
                border: "1px solid #d0d5dd",
                borderRadius: "3px",
                padding: "0 2px",
                font: "inherit",
              });
              const options = spec?.options ?? [];
              const blank = document.createElement("option");
              blank.value = "";
              select.appendChild(blank);
              for (const option of options) {
                const entry = document.createElement("option");
                entry.value = option;
                entry.textContent = option;
                select.appendChild(entry);
              }
              if (value !== "" && !options.includes(value)) {
                const custom = document.createElement("option");
                custom.value = value;
                custom.textContent = value;
                select.appendChild(custom);
              }
              select.value = value;
              select.addEventListener("change", () => apply(select.value));
            }

            // Never let the grid start editing/selecting when the control is used.
            for (const eventType of ["mousedown", "mouseup", "click", "dblclick", "keydown"] as const) {
              control.addEventListener(eventType, (event) => event.stopPropagation());
            }
            valueCell.appendChild(control);
          };

          /**
           * Adds (or removes) the EP-builder launcher at the RIGHT edge of every value cell (`l4 r4`)
           * whose row references a CodBi global variable. Idempotent; called after every grid
           * re-render (SlickGrid virtualises/culls rows and cells).
           */
          const decorateVariableValueCells = (): void => {
            const globalNames = codbiGlobalVariableNames();
            for (const row of varsEditor.querySelectorAll<HTMLElement>(".slick-row")) {
              const valueCell = variableCell(row, "r4");
              if (!valueCell) {
                continue;
              }
              const existing = valueCell.querySelector<HTMLButtonElement>(`:scope > .${VAR_EPB_BUTTON_CLASS}`);
              // The cell editor (when active) must leave room for the launcher at its right edge.
              // Our own type-aware control is not a grid editor and must be ignored here.
              const editorControl = Array.from(
                valueCell.querySelectorAll<HTMLInputElement | HTMLTextAreaElement | HTMLSelectElement>(
                  "input,textarea,select",
                ),
              ).find((candidate) => !candidate.closest(`[${VAR_CONTROL_ATTR}]`));
              const info = readVariableRow(row);
              const spec = variableParameterSpec(info.name);
              const wanted = containsCodbiGlobalVariable(`${info.name} ${info.value}`, globalNames);

              if (!wanted) {
                existing?.remove();
                valueCell.querySelector<HTMLElement>(`:scope > .${VAR_CSV_BUTTON_CLASS}`)?.remove();
                syncVariableControl(row, valueCell, undefined);
                valueCell.classList.remove("codbi-vars-has-builder");
                valueCell.classList.remove("codbi-vars-has-csv");
                valueCell.style.paddingRight = "";
                if (editorControl instanceof HTMLElement) {
                  editorControl.style.paddingRight = "";
                }
                continue;
              }
              // Type-aware value control (boolean checkbox / number input / enum select) next to
              // the launcher; EP expressions keep the native text editor.
              syncVariableControl(row, valueCell, spec);
              // A `csv` parameter opens the grid editor popup (openCsvGridEditor) from its own
              // compact launcher at the LEFT of the EP builder — the native text editor stays usable.
              const existingCsv = valueCell.querySelector<HTMLButtonElement>(`:scope > .${VAR_CSV_BUTTON_CLASS}`);
              const variableSpecType = (spec?.type ?? "").toLowerCase();
              const isCsv = variableSpecType === "csv";
              const isCss = variableSpecType === "css" || variableSpecType === "selector";
              if (!isCsv && !isCss) {
                existingCsv?.remove();
                valueCell.classList.remove("codbi-vars-has-csv");
              } else if (!existingCsv) {
                const csvButton = document.createElement("button");
                csvButton.type = "button";
                csvButton.className = `${VAR_CSV_BUTTON_CLASS} codbi-func-input`;
                csvButton.textContent = "⧉";
                csvButton.title = isCss ? "CSS editor" : "CSV editor";
                csvButton.setAttribute("aria-label", isCss ? "CSS editor" : "CSV editor");
                Object.assign(csvButton.style, {
                  position: "absolute",
                  top: "0",
                  right: "34px",
                  bottom: "0",
                  height: "100%",
                  minWidth: "26px",
                  boxSizing: "border-box",
                  display: "inline-flex",
                  alignItems: "center",
                  justifyContent: "center",
                  zIndex: "5",
                  border: "1px solid darkorange",
                  borderRadius: "999px",
                  background: "transparent",
                  boxShadow: "0 0 .25em #000",
                  color: "#925400",
                  font: "inherit",
                  fontSize: "12px",
                  lineHeight: "1",
                  padding: "0 4px",
                  cursor: "pointer",
                });
                // Never let the grid start editing/selecting when the launcher is pressed.
                for (const type of ["mousedown", "mouseup", "dblclick"] as const) {
                  csvButton.addEventListener(type, (event) => event.stopPropagation());
                }
                csvButton.addEventListener("click", (event) => {
                  event.preventDefault();
                  event.stopPropagation();
                  // Only one popup editor at a time (mirrors the EP-builder launcher).
                  if (document.querySelector(".codbi-csvg-overlay, .codbi-csse-overlay")) {
                    return;
                  }
                  if (isCss) {
                    openCssEditor({
                      document: window.document,
                      anchor: csvButton,
                      value: readVariableRow(row).value,
                      spec: spec as unknown as ICssParameterSpec,
                      onApply: (value: string) => applyVariableValue(row, value),
                    });
                    return;
                  }
                  openCsvGridEditor({
                    document: window.document,
                    anchor: csvButton,
                    value: readVariableRow(row).value,
                    spec: (spec ?? {}) as IFunctionalityParameterSpec,
                    onApply: (value: string) => applyVariableValue(row, value),
                  });
                });
                if (getComputedStyle(valueCell).position === "static") {
                  valueCell.style.position = "relative";
                }
                valueCell.classList.add("codbi-vars-has-csv");
                valueCell.style.paddingRight = "64px";
                if (editorControl instanceof HTMLElement) {
                  editorControl.style.paddingRight = "64px";
                }
                valueCell.appendChild(csvButton);
              }
              if (existing) {
                continue;
              }

              const button = document.createElement("button");
              button.type = "button";
              // Same launcher as the parameter fields of the element CodBi config (`ƒ`, darkorange,
              // rounded, transparent) — but stretched to the FULL cell height on the right edge.
              button.className = `${VAR_EPB_BUTTON_CLASS} codbi-func-config__ep`;
              button.textContent = "ƒ";
              button.title = "EP-Builder";
              button.setAttribute("aria-label", "EP-Builder");
              Object.assign(button.style, {
                position: "absolute",
                top: "0",
                right: "2px",
                bottom: "0",
                height: "100%",
                minWidth: "30px",
                boxSizing: "border-box",
                display: "inline-flex",
                alignItems: "center",
                justifyContent: "center",
                zIndex: "5",
                font: "inherit",
                fontSize: "13px",
                lineHeight: "1",
                padding: "0 4px",
                cursor: "pointer",
              });
              // Never let the grid start editing/selecting when the launcher is pressed.
              for (const type of ["mousedown", "mouseup", "dblclick"] as const) {
                button.addEventListener(type, (event) => event.stopPropagation());
              }
              button.addEventListener("click", (event) => {
                event.preventDefault();
                event.stopPropagation();

                // Only one builder popup at a time (mirrors the attribute-grid launcher).
                if (document.querySelector(".codbi-epb-overlay")) {
                  return;
                }

                openEPBuilder({
                  document: window.document,
                  anchor: button,
                  value: readVariableRow(row).value,
                  listEPs: () => {
                    try {
                      const raw = window.CodbiPluginData?.fslElementplaceholder ?? "[]";
                      const parsed = JSON.parse(raw) as Array<string>;
                      return Array.isArray(parsed) ? parsed.map((entry) => entry.replace(/\.(js|ts)$/i, "")) : [];
                    } catch {
                      return [];
                    }
                  },
                  onApply: (value: string) => applyVariableValue(row, value),
                });
              });

              if (getComputedStyle(valueCell).position === "static") {
                valueCell.style.position = "relative";
              }
              valueCell.classList.add("codbi-vars-has-builder");
              // Leave room for BOTH launchers when this is a csv parameter (the CSV launcher sits
              // directly to the LEFT of the EP builder).
              const reservedRight = isCsv ? "64px" : "36px";
              valueCell.style.paddingRight = reservedRight;
              // Keep the launcher visible while the cell is being edited and keep the typed text
              // clear of it.
              if (editorControl instanceof HTMLElement) {
                editorControl.style.paddingRight = reservedRight;
              }
              valueCell.appendChild(button);
            }
          };

          /** Debounced (re)decoration — the grid re-renders rows/cells frequently. */
          let variableButtonDecorateHandle: number | null = null;
          const scheduleVariableButtonDecorate = (): void => {
            if (variableButtonDecorateHandle !== null) {
              window.clearTimeout(variableButtonDecorateHandle);
            }
            variableButtonDecorateHandle = window.setTimeout(() => {
              variableButtonDecorateHandle = null;
              decorateVariableValueCells();
            }, 0);
          };
          new MutationObserver(scheduleVariableButtonDecorate).observe(varsEditor, {
            childList: true,
            subtree: true,
          });
          scheduleVariableButtonDecorate();

          /*
           * Deleting a variable row (the trash cell) removes a CodBi global variable that CodBi
           * parameters may reference. The grid splices the row in its own (bubble-phase) click
           * handler, so the consequence is evaluated on the next task; only a row whose NAME or
           * VALUE references a CodBi global variable triggers the preview refresh.
           */
          varsEditor.addEventListener(
            "click",
            (event: Event) => {
              const target = event.target;

              if (!(target instanceof Element) || !target.closest(".xm-delete")) {
                return;
              }

              const row = target.closest(".slick-row");

              if (!(row instanceof HTMLElement)) {
                return;
              }

              const deleted = readVariableRow(row);

              window.setTimeout(() => {
                if (!containsCodbiGlobalVariable(`${deleted.name} ${deleted.value}`)) {
                  return;
                }

                try {
                  (getDesignerInstance() as unknown as IVariableDesigner)?.getPersistDiffer?.()?.checkForChanges?.();
                } catch {
                  /* ignore */
                }

                notifyFormPreviewChanged();
              }, 0);
            },
            true,
          );
          // #endregion EP-builder buttons for CodBi global variables in the variables grid.

          cellObserver.observe(DEFINED.tsCheck(varsEditor), {
            childList: true,
            subtree: true,
          });
          // #endregion Observe the global variables.
        });
      }
      // #endregion Extend the variables tab.
      // #region Attributes-grid cell inputs
      /**
       * Inputs whose blur-to-dismiss listener is already attached. The grid creates a fresh `<input>`
       * per edit, but a cell may be re-rendered with the SAME node, so the wiring stays idempotent.
       */
      const gridCellInputsWired = new WeakSet<HTMLInputElement>();

      /**
       * Reacts to an `<input>` the attributes grid just inserted into a cell: it reveals the CodBi
       * interface for a `data-cb-func` row and hides it again when the input loses focus.
       *
       * This runs from the SINGLE panel-level observer (see the extended-tab monitor) instead of a
       * `MutationObserver` per grid CELL. The former per-cell observer was created for every decorated
       * row of every element selection and never disconnected, so observers piled up with each click and
       * every selection paid for the previous ones.
       *
       * @param added A node the grid inserted (an `<input>`, or a subtree that contains inputs).
       */
      const onGridCellInputAdded = (added: Node): void => {
        if (!(added instanceof HTMLElement)) {
          return;
        }
        const inputs = added instanceof HTMLInputElement ? [added] : Array.from(added.querySelectorAll("input"));

        for (const input of inputs) {
          // Same scope as before: an input inside the VALUE cell (`.r2`) of a grid row.
          const cell = getAncestor(input, 1);

          if (!cell || !matchesGridCellClass(cell, "r2")) {
            continue;
          }
          const row = getAncestor(input, 2);

          if (!row || !row.classList.contains("slick-row")) {
            continue;
          }
          // Only for a [data-cb-func]-attribute row the CodBi interface is revealed on focus.
          if (getLowerText(queryGridCell(row, "r1")) === "data-cb-func" && input.classList.contains("editor-text")) {
            if (!epManager.enabled) {
              epManager.enabled = true;
              lastPanelShownAt = Date.now();
            }

            if (cDetails.style.display !== "block") {
              cDetails.style.display = "block";
            }
          }

          if (gridCellInputsWired.has(input)) {
            continue;
          }

          gridCellInputsWired.add(input);
          // #region Disable CodBi-Interface when this newly created <input> looses focus
          input.addEventListener("blur", () => {
            if (!flagMouseOverCDetails) {
              epManager.enabled = false;
              cDetails.style.display = "none";
            } else {
              currentCDetailBlurAction = () => {
                epManager.enabled = false;
                cDetails.style.display = "none";
              };
            }
          });
          // #endregion Disable CodBi-Interface when this newly created <input> looses focus
        }
      };
      // #endregion Attributes-grid cell inputs
      // #region Extend the extended tab.
      for (const tabEditor of document.querySelectorAll('a[href="#tabsRight:extendedTab"], a[href$=":extendedTab"]')) {
        tabEditor.addEventListener("click", (event) => {
          // #region Prevent duplicate observer creation on repeated tab clicks.
          if (attributesEditorProcessed) {
            return;
          }
          // #endregion Prevent duplicate observer creation on repeated tab clicks.
          // #region Parametercells
          const paramCellObserver = new MutationObserver((mutationsList, observer) => {
            for (const mutation of mutationsList) {
              if (mutation.type === "childList") {
                for (const added of mutation.addedNodes) {
                  // Cell editors (created lazily by the grid) are handled by the shared helper.
                  onGridCellInputAdded(added);
                  // #region Handle CSS-Class inout
                  const possibleTagify = added.parentElement;

                  if (possibleTagify?.classList.contains("tagify__input")) {
                    let input: string | undefined;
                    // #region Hide Interface
                    possibleTagify.addEventListener("blur", (event) => {
                      if (!flagMouseOverCDetails) {
                        inTag = false;
                        cDetails.style.display = "none";
                        optioninput.enabled = false;
                      } else {
                        currentCDetailBlurAction = () => {
                          inTag = false;
                          cDetails.style.display = "none";
                          optioninput.enabled = false;
                        };
                      }
                    });
                    // #endregion Hide Interface
                    possibleTagify.addEventListener("keyup", (event) => {
                      const eventTarget = INSTANCE.tsCheck<HTMLElement>(event.target, HTMLElement);

                      if (input === undefined) {
                        if (event.key === ".") {
                          inTag = true;
                          input = "";
                          // #region Build available classes list
                          availableClasses.length = 0;

                          for (const standard in window.CodbiPluginData.detStandards) {
                            if (window.CodbiPluginData.detStandards[standard]?.Active) {
                              for (const cssClass in window.CodbiPluginData.detStandards[standard].classes) {
                                // The class entry may be a plain description string (legacy/manager
                                // shape) or an object `{ description, formelementtypes }` (optimised
                                // shape where the widget list lives with the description).
                                const entry = window.CodbiPluginData.detStandards[standard].classes[cssClass];
                                const description = typeof entry === "string" ? entry : (entry?.description ?? "");
                                availableClasses.push({
                                  standard: standard,
                                  name: cssClass,
                                  description: DEFINED.tsCheck(description),
                                });
                              }
                            }
                          }

                          optioninput.mode = "CSS-Class";
                          optioninput.options = availableClasses.map(
                            (cssClass) => `${cssClass.standard} / ${cssClass.name}`,
                          );
                          // #endregion Build available classes list
                          // #region No classes available — show tooltip and abort
                          if (availableClasses.length === 0) {
                            input = undefined;
                            inTag = false;

                            const tooltip = document.createElement("div");

                            tooltip.textContent = i18n("designer.no_css_classes");
                            tooltip.style.cssText =
                              "position:fixed;padding:8px 14px;background:#333;color:#fff;border-radius:4px;font-size:13px;z-index:999999;pointer-events:none;white-space:normal;max-width:320px;box-shadow:0 2px 8px rgba(0,0,0,.3)";

                            if (added.parentElement) {
                              const rect = added.parentElement.getBoundingClientRect();

                              tooltip.style.top = `${Math.ceil(rect.bottom + 4)}px`;
                              tooltip.style.left = `${Math.min(Math.ceil(rect.left), window.innerWidth - 336)}px`;
                            }

                            document.body.appendChild(tooltip);
                            setTimeout(() => tooltip.remove(), 3000);

                            return;
                          }
                          // #endregion No classes available — show tooltip and abort
                          // #region First load of documentation.
                          const realName = DEFINED.tsCheck<string>(
                            optioninput.currentOption.substring(0, optioninput.currentOption.indexOf("/") - 1).trim(),
                          );

                          const description = getDescription(window.CodbiPluginData.detStandards[realName]);

                          renderDetails(cDetails, baseDocURL, description);
                          // #endregion First load of documentation.
                          optioninput.enabled = true;
                          lastPanelShownAt = Date.now();
                          optioninput.optionTransformer = undefined;

                          if (added.parentElement !== null && added.parentElement !== undefined) {
                            const rectAdded = INSTANCE.tsCheck<HTMLElement>(
                              added.parentElement,
                              HTMLElement,
                            ).getBoundingClientRect();

                            optioninput.style.maxHeight = `${window.innerHeight - Math.ceil(rectAdded.bottom)}px`;
                            optioninput.style.top = `${Math.ceil(rectAdded.bottom)}px`;
                            optioninput.style.left = `${Math.ceil(rectAdded.right - optioninput.getBoundingClientRect().width - (window.innerWidth / 100) * 2)}px`;
                            optioninput.style.maxHeight = `${Math.ceil(window.innerHeight - (window.innerHeight / 100) * 2 - rectAdded.bottom)}px`;
                          }

                          cDetails.style.display = "block";

                          updateLayoutCDetails(optioninput);
                        }
                      } else {
                        if (event.key !== " ") {
                          optioninput.onKeydownTarget(event);
                          optioninput.currentOptionElement.scrollIntoView({
                            behavior: "smooth",
                            block: "center",
                            inline: "center",
                          });
                        }

                        if (inTag) {
                          currentCDetailBlurAction = () => {};

                          if (
                            /^[a-zA-Z0-9_ ]$/.test(event.key) ||
                            event.key === "Backspace" ||
                            event.key === "Delete"
                          ) {
                            if (event.key === " ") {
                              possibleTagify.innerHTML = optioninput.currentOption.substring(
                                optioninput.currentOption.indexOf("/") + 1,
                              );

                              inTag = false;
                              cDetails.style.display = "none";
                              optioninput.enabled = false;

                              event.target.dispatchEvent(new KeyboardEvent("keydown", { key: "Tab" }));

                              return;
                            }

                            if (eventTarget.innerHTML.indexOf(".") === -1) {
                              // #region Do nothing if CodBi-Toggle is not checked.
                              codbiToggle = document.querySelector("#form-codbi-prop-enable-input");
                              if (codbiToggle && !(codbiToggle as HTMLInputElement).checked) {
                                return;
                              }
                              // #region Do nothing if CodBi-Toggle is not checked.
                              inTag = false;
                              cDetails.style.display = "none";
                              optioninput.enabled = false;

                              return;
                            }
                            // #region Filter the options and end input if only one option is left.
                            if (optioninput.filter(eventTarget.innerHTML.substring(1)).length === 1) {
                              possibleTagify.innerHTML = optioninput.currentOption.substring(
                                optioninput.currentOption.indexOf("/") + 1,
                              );

                              inTag = false;
                              cDetails.style.display = "none";
                              optioninput.enabled = false;

                              event.target.dispatchEvent(new KeyboardEvent("keydown", { key: "Enter" }));
                              // #region Prevent keystrokes for 250ms to avoid accidentally typing into the next field.
                              addTemporaryKeyblocker(500);
                              // #endregion Prevent keystrokes for 250ms to avoid accidentally typing into the next field.
                              return;
                            }
                            // #endregion Filter the options and end input if only one option is left.
                          }
                        } else {
                          currentCDetailBlurAction = () => {
                            inTag = false;
                            cDetails.style.display = "none";
                            optioninput.enabled = false;
                          };
                        }

                        if (inTag) {
                          const realName = DEFINED.tsCheck<string>(
                            optioninput.currentOption.substring(0, optioninput.currentOption.indexOf("/") - 1).trim(),
                          );

                          const description = getDescription(window.CodbiPluginData.detStandards[realName]);

                          renderDetails(cDetails, baseDocURL, description);
                        }
                      }
                    });
                  }
                  // #endregion Handle CSS-Class inout
                  if (added instanceof HTMLInputElement) {
                    const addedRow = getAncestor(added, 2);

                    if (!addedRow) {
                      continue;
                    }
                    // #region Handle sole clicks on a [data-cb-func] value field
                    const dataFuncRowHeader = queryGridCell(addedRow, "r1");

                    if (getLowerText(dataFuncRowHeader) === "data-cb-func") {
                      window.CodbiPluginData.updateSVManager(window.CodbiPluginData.fslFunctionalities);

                      if (!epManager.enabled) {
                        added.setSelectionRange(added.value.length, added.value.length);
                        // #region Refresh listing.
                        INSTANCE.tsCheck<HTMLElement>(
                          document.querySelector('div[is = "xc-epmanager"]'),
                          HTMLElement,
                        ).setAttribute("options", buildFileList(window.CodbiPluginData.fslFunctionalities));
                        // #endregion Refresh listing.
                        epManager.mode = "SV";
                        epManager.target = INSTANCE.tsCheck<HTMLInputElement>(added, HTMLInputElement);
                        epManager.activeOptions = added.value.split(",").map((o) => o.trim());
                        epManager.enabled = true;
                        lastPanelShownAt = Date.now();

                        updateLayoutEPManager(added);
                        // #region Hide CodBi-Interface
                        added.addEventListener("blur", (event) => {
                          if (!flagMouseOverCDetails) {
                            epManager.enabled = false;
                            cDetails.style.display = "none";
                          } else {
                            currentCDetailBlurAction = () => {
                              epManager.enabled = false;
                              cDetails.style.display = "none";
                            };
                          }

                          return;
                        });
                        // #endregion Hide CodBi-Interface
                      }

                      if (cDetails.style.display !== "block") {
                        cDetails.style.display = "block";

                        const description = getDescription(
                          window.CodbiPluginData[
                            epManager.mode === "SV" ? "detFunctionalities" : "detElementplaceholder"
                          ][epManager.currentOption.replace(".js", "").toLowerCase()],
                        );

                        renderDetails(cDetails, baseDocURL, description);

                        updateLayoutCDetails(epManager);
                      }
                    }
                    // #endregion Handle sole clicks on a [data-cb-func] value field
                    if (added.parentElement) {
                      const addedParent = added.parentElement;
                      if (added.classList.contains("editor-text") && matchesGridCellClass(addedParent, "r1")) {
                        let cbFUNCs: string | undefined;

                        const addedRow = getAncestor(addedParent, 2);

                        if (addedRow) {
                          for (const possibleCBFunc of queryGridCells(addedRow, "r1")) {
                            if (possibleCBFunc.parentElement && getLowerText(possibleCBFunc) === "data-cb-func") {
                              cbFUNCs = INSTANCE.tsCheck<HTMLElement>(
                                queryGridCell(DEFINED.tsCheck<HTMLElement>(possibleCBFunc.parentElement), "r2"),
                                HTMLElement,
                              ).innerHTML;

                              break;
                            }
                          }
                        }

                        if (cbFUNCs) {
                          // #region If a data-cb-func field is existent...
                          INSTANCE.tsCheck<HTMLInputElement>(added, HTMLInputElement).placeholder = "CodBi: ALT+P";

                          added.addEventListener("keydown", (event) => {
                            // #region Show listing of available functionality parameter.
                            if (event.altKey && (event.key === "p" || event.key === "P")) {
                              // #region Build Parameter-listing according to selected functionalities
                              const parameterListing: { [key: string]: Array<string> } = {};

                              for (let functionality of cbFUNCs.trim().split(",")) {
                                // Process functionality only if it is not an empty string...
                                if (!/^\s*$/.test(functionality)) {
                                  functionality = functionality.toLowerCase();

                                  parameterListing[functionality] = new Array<string>();

                                  for (const parameter in window.CodbiPluginData.detFunctionalities[functionality]
                                    ?.Parameter) {
                                    DEFINED.tsCheck<Array<string>>(parameterListing[functionality]).push(parameter);
                                  }
                                }

                                const functionalityParameter = new Array<string>();

                                for (const functionality in parameterListing) {
                                  for (const parameter of DEFINED.tsCheck<Array<string>>(
                                    parameterListing[functionality],
                                  )) {
                                    functionalityParameter.push(`${functionality} / ${parameter}`);
                                  }
                                }
                                // If there is no parameter for the selected functionalities, abort showing the interface.
                                if (functionalityParameter.length === 0) {
                                  return;
                                }
                                // #endregion Build Parameter-listing according to selected functionalities
                                // #region Reset the <XC-OptionInput>'s option-transformer.
                                optioninput.optionTransformer = (toTransform: string): string => {
                                  return toTransform.toUpperCase();
                                };
                                // #endregion Reset the <XC-OptionInput>'s option-transformer.
                                // #region Show the interface.
                                optioninput.mode = "Functionality Parameter";
                                optioninput.target = added;
                                optioninput.enabled = true;
                                lastPanelShownAt = Date.now();
                                optioninput.options = functionalityParameter;
                                cDetails.style.display = "block";
                                optioninput.targetOptionTransformer = (toTransform: string): string => {
                                  return `data-cb-${toTransform.substring(toTransform.indexOf("/") + 1).trim()}`;
                                };

                                updateLayoutOptioninput(added);
                                updateLayoutCDetails(optioninput);
                                // #region Show the interface.
                                // #region Set initial documentation details.
                                const description = getDescription(
                                  window.CodbiPluginData.detFunctionalities[
                                    optioninput.currentOption.substring(0, optioninput.currentOption.indexOf("/") - 1)
                                  ],
                                );

                                renderDetails(cDetails, baseDocURL, description);
                                // #endregion Set initial documentation details.
                              }
                            }
                            // #endregion Show listing of available functionality parameter.
                            // #region Hide Interface on ESC.
                            if (event.key === "Escape") {
                              optioninput.enabled = false;
                              cDetails.style.display = "none";
                              // #endregion Hide Interface on ESC.
                            }
                          });
                          // #region Hide interface on blur.
                          added.addEventListener("blur", (event) => {
                            if (!flagMouseOverCDetails) {
                              optioninput.enabled = false;
                              cDetails.style.display = "none";
                            } else {
                              currentCDetailBlurAction = () => {
                                optioninput.enabled = false;
                                cDetails.style.display = "none";
                              };
                            }
                          });
                          // #endregion Hide interface on blur.
                          // #endregion If a data-cb-func field is existent...
                        } else {
                          // #region Do nothing if CodBi-Toggle is not checked.
                          codbiToggle = document.querySelector("#form-codbi-prop-enable-input");
                          if (codbiToggle && !(codbiToggle as HTMLInputElement).checked) {
                            return;
                          }
                          // #region Do nothing if CodBi-Toggle is not checked.
                          // #region If there is no data-cb-func field existent...
                          INSTANCE.tsCheck<HTMLInputElement>(added, HTMLInputElement).placeholder = "CodBi: ALT+F";
                          // #region Create a data-cb-func field on ALT + F.
                          added.addEventListener("keydown", (event) => {
                            if (event.altKey && event.key.toLowerCase() === "f") {
                              // #region Do nothing if CodBi-Toggle is not checked.
                              codbiToggle = document.querySelector("#form-codbi-prop-enable-input");
                              if (codbiToggle && !(codbiToggle as HTMLInputElement).checked) {
                                return;
                              }
                              // #region Do nothing if CodBi-Toggle is not checked.
                              event.preventDefault();
                              event.stopImmediatePropagation();
                              event.stopPropagation();

                              added.value = "data-cb-func";

                              INSTANCE.tsCheck<HTMLElement>(queryGridCell(addedRow, "r2"), HTMLElement).click();
                            }
                          });
                          // #endregion Create a data-cb-func field on ALT + F.
                          // #endregion If there is no data-cb-func field existent...
                        }
                      }
                    }

                    const rowHeader = queryGridCell(addedRow, "r1");

                    const rowHeaderText = getLowerText(rowHeader);

                    if (
                      rowHeaderText !== "data-cb-apply" &&
                      rowHeaderText !== "data-cb-func" &&
                      rowHeaderText.includes("data-cb-")
                    ) {
                      const cell = INSTANCE.tsCheck<HTMLElement>(queryGridCell(addedRow, "r2"), HTMLElement);

                      const currentFunctionalityParameterInput = cell.querySelector("input");

                      let bound = false; // States whether the epManager's target is already bound to this <input>.

                      cell.addEventListener(
                        "keydown",
                        (event) => {
                          if (!(event.target instanceof HTMLInputElement)) {
                            return;
                          }

                          const keyboardEvent = INSTANCE.tsCheck<KeyboardEvent>(event, KeyboardEvent);
                          // #region If ALT + X...
                          if (keyboardEvent.altKey && keyboardEvent.key.toLowerCase() === "x") {
                            // #region Prevent default actions & bubbling.
                            keyboardEvent.preventDefault();
                            keyboardEvent.stopImmediatePropagation();
                            keyboardEvent.stopPropagation();
                            // #endregion Prevent default actions & bubbling.
                            const attributePanel = getAttributesPanel();

                            if (!attributePanel) {
                              return;
                            }

                            attributePanelForcedToEnlarge = attributePanel.style.position !== "fixed";

                            attributePanel.style.position =
                              attributePanel.style.position === "fixed" ? "relative" : "fixed";
                            attributePanel.style.zIndex = attributePanel.style.position === "fixed" ? "1001" : "0";
                            attributePanel.style.left = attributePanel.style.position === "fixed" ? "10vw" : "";
                            attributePanel.style.top = attributePanel.style.position === "fixed" ? "10vh" : "";
                            attributePanel.style.width = attributePanel.style.position === "fixed" ? "80vw" : "";
                            attributePanel.style.height =
                              attributePanel.style.position === "fixed" ? "fit-content" : "";
                            attributePanel.style.boxShadow =
                              attributePanel.style.position === "fixed" ? "0 0 1em darkorange" : "";
                            attributePanel.style.borderRadius = attributePanel.style.position === "fixed" ? ".5em" : "";
                            attributePanel.style.borderColor = attributePanel.style.position === "fixed" ? "black" : "";
                            attributePanel.style.transition = attributePanel.style.position === "fixed" ? "1s all" : "";
                            attributePanel.style.border = attributePanel.style.position === "fixed" ? "solid" : "";
                          }
                          // #endregion If ALT + X...
                          // #region If ALT + E...
                          if (keyboardEvent.altKey && keyboardEvent.key.toLowerCase() === "e") {
                            // #region Prevent default actions & bubbling.
                            keyboardEvent.preventDefault();
                            keyboardEvent.stopImmediatePropagation();
                            keyboardEvent.stopPropagation();
                            // #endregion Prevent default actions & bubbling.
                            // A SECOND Alt+E on the already-open listing arms the EP-builder launcher.
                            const wasAlreadyOpen = epManager.enabled;

                            epManager.mode = "SV";
                            epManager.mode = "EP";
                            // #region Rebuild listing.
                            INSTANCE.tsCheck<HTMLElement>(
                              document.querySelector('div[is = "xc-epmanager"]'),
                              HTMLElement,
                            ).setAttribute("epoptions", buildFileList(window.CodbiPluginData.fslElementplaceholder));
                            // #endregion Rebuild listing.
                            // First time load of APIDoc
                            renderDetails(
                              cDetails,
                              baseDocURL,
                              window.CodbiPluginData.detElementplaceholder[epManager.currentOption]?.Description ?? "",
                            );

                            // #region Show interface.
                            epManager.enabled = true;
                            lastPanelShownAt = Date.now();
                            epManager.enteringEP = true;
                            cDetails.style.display = "block";

                            updateLayoutEPManager(cell);
                            updateLayoutCDetails(epManager);
                            // #endregion Show interface.
                            // #region Bind epManager's target to this <input> evading unnecessary multiple binding.
                            if (!bound && event.target !== null) {
                              bound = true;

                              epManager.target = INSTANCE.tsCheck<HTMLInputElement>(event.target, HTMLInputElement);
                            }
                            // #endregion Bind epManager's target to this <input> evading unnecessary multiple binding.
                            // #region EP-builder launcher (top-right corner of the flat listing).
                            const rowHeaderCell = queryGridCell(addedRow, "r1");
                            const headerInput = rowHeaderCell?.querySelector<HTMLInputElement>("input");
                            const attributeName = (headerInput?.value ?? rowHeaderCell?.textContent ?? "").trim();
                            const launcher = ensureEPBuilderLauncher(epManager, attributeName);

                            // A second Alt+E on the still-open listing opens the EP builder directly —
                            // no button click needed.
                            if (wasAlreadyOpen && launcher) {
                              launcher.click();
                            }
                            // #endregion EP-builder launcher (top-right corner of the flat listing).
                          }
                          // #endregion If ALT + E...
                        },
                        { capture: true },
                      );
                      // #region Hide CodBi-Interface on leaving <input>.
                      currentFunctionalityParameterInput?.addEventListener("blur", (event) => {
                        // #region End forced enlargement of the attributes panel, if necessary.
                        if (attributePanelForcedToEnlarge) {
                          const attributePanel = getAttributesPanel();

                          if (!attributePanel) {
                            return;
                          }

                          attributePanelForcedToEnlarge = false;
                          attributePanel.style.position = "relative";
                          attributePanel.style.zIndex = "0";
                          attributePanel.style.left = "";
                          attributePanel.style.top = "";
                          attributePanel.style.width = "";
                          attributePanel.style.height = "";
                          attributePanel.style.boxShadow = "";
                          attributePanel.style.borderRadius = "";
                          attributePanel.style.borderColor = "";
                          attributePanel.style.border = "";
                          attributePanel.style.transition = "";
                        }
                        // #endregion End forced enlargement of the attributes panel, if necessary.
                        if (!flagMouseOverCDetails) {
                          epManager.enabled = false;
                          cDetails.style.display = "none";
                        } else {
                          currentCDetailBlurAction = () => {
                            epManager.enabled = false;
                            cDetails.style.display = "none";
                          };
                        }
                      });
                      // #endregion Hide CodBi-Interface on leaving <input>.
                    }
                  }
                }
              }
            }
          });
          // #endregion Parametercells
          const extendedPanel = queryFirst<HTMLElement>([
            "#tabsRight\\:extendedTab .xm-editor-panel",
            '[id$=":extendedTab"] .xm-editor-panel',
            '[id*="extendedTab"] .xm-editor-panel',
          ]);

          if (!extendedPanel) {
            return;
          }

          attributesEditorProcessed = true;

          paramCellObserver.observe(extendedPanel, {
            childList: true,
            subtree: true,
          });

          /**
           * Rows whose cells were already decorated. A `WeakSet` (instead of an ever-growing array with
           * a linear `includes`) keeps the lookup O(1) and lets discarded rows be collected — the grid
           * re-creates every row on each element selection.
           */
          const decoratedRows = new WeakSet<HTMLElement>();

          const observer = new MutationObserver((mutationsList, observer) => {
            // #region Process each element of class slick-row
            for (const mutation of mutationsList) {
              if (mutation.type === "childList") {
                for (const added of mutation.addedNodes) {
                  if (!(added instanceof HTMLElement)) {
                    continue;
                  }

                  const rowCandidates: Array<HTMLElement> = [];

                  if (added.classList.contains("slick-row")) {
                    // A row never contains another row — no need to scan its subtree.
                    rowCandidates.push(added);
                  } else if (added.firstElementChild !== null) {
                    rowCandidates.push(...Array.from(added.querySelectorAll<HTMLElement>(".slick-row")));
                  }

                  for (const rowElement of rowCandidates) {
                    // #region Register each cell of class .r2
                    // A row without a value cell (e.g. a lazily rendered placeholder) is skipped instead
                    // of aborting the whole batch via `tsCheck`.
                    const cell = queryGridCell(rowElement, "r2");

                    if (!cell) {
                      continue;
                    }
                    // #region Register Keyblocker to block keystrokes for a certain amount of time after a CodBi-Option was selected
                    cell.addEventListener("keydown", (event) => {
                      if (event.key !== ",") {
                        if (
                          event.key !== "Tab" &&
                          keystrokeBlockingStart &&
                          keystrokeBlockingStart.getTime() + 1000 >= new Date().getTime()
                        ) {
                          event.preventDefault();
                          event.stopImmediatePropagation();
                          event.stopPropagation();
                        }
                      } else {
                        keystrokeBlockingStart = undefined;
                      }
                    });
                    // #endregion Register Keyblocker to block keystrokes for a certain amount of time after a CodBi-Option was selected
                    // #region  Blends in the CodBi-Interface even when not clicked on another cell before.
                    //          A new <input> is then created when the current one looses focus without another cell
                    //          having been clicked. Those inputs are handled by `onGridCellInputAdded` from
                    //          the SINGLE panel-level observer — the former per-cell `MutationObserver`
                    //          was created for every row of every selection and never disconnected.
                    // #endregion Blends in the CodBi-Interface even when not clicked on another cell before.
                    if (decoratedRows.has(rowElement)) {
                      continue;
                    }

                    decoratedRows.add(rowElement);
                    // Check if the corresponding cell of class .r1 has "data-cb-func" (case insensitive)...
                    const headerRow = cell.parentElement;

                    if (headerRow && getLowerText(queryGridCell(headerRow, "r1")) === "data-cb-func") {
                      const currentFunctionalityInput = cell.querySelector("input");
                      // If a new <input> was generated by clicking into a cell of class .r2
                      if (currentFunctionalityInput !== null) {
                        // #region Hide SVManager and API-Docs on blur
                        currentFunctionalityInput.addEventListener("blur", () => {
                          if (!flagMouseOverCDetails) {
                            epManager.enabled = false;
                            cDetails.style.display = "none";
                          } else {
                            currentCDetailBlurAction = () => {
                              epManager.enabled = false;
                              cDetails.style.display = "none";
                            };
                          }
                        });
                        // #endregion Hide SVManager and API-Docs on blur
                        currentFunctionalityInput.addEventListener("keydown", (event) => {
                          // #region Hide SVManager and API-Docs on ESC
                          if (event.key === "Escape") {
                            event.preventDefault();
                            event.stopPropagation();
                            event.stopImmediatePropagation();

                            epManager.enabled = false;
                            cDetails.style.display = "none";

                            return;
                          }
                          // #endregion Hide SVManager and API-Docs on ESC
                        });
                        // #region Show interface.
                        // #region Refresh listing.
                        INSTANCE.tsCheck<HTMLElement>(
                          document.querySelector('div[is = "xc-epmanager"]'),
                          HTMLElement,
                        ).setAttribute("options", buildFileList(window.CodbiPluginData.fslFunctionalities));
                        // #endregion Refresh listing.
                        epManager.mode = "SV";
                        epManager.target = currentFunctionalityInput;
                        epManager.enabled = true;
                        lastPanelShownAt = Date.now();

                        cDetails.style.display = "block";

                        updateLayoutEPManager(cell);
                        updateLayoutCDetails(epManager);
                        // #endregion Show interface.
                        // #endregion Style SVManager including dimensions and target input setting
                      }
                    }
                    // #endregion Register each cell of class .r2
                  }
                }
              }
            }
            // #endregion Process each element of class slick-row
          });

          const extendedGrid = queryFirst<HTMLElement>([
            "#tabsRight\\:extendedTab .grid-canvas",
            '[id$=":extendedTab"] .grid-canvas',
            '[id*="extendedTab"] .grid-canvas',
          ]);

          if (!extendedGrid) {
            return;
          }

          observer.observe(extendedGrid, {
            childList: true,
          });
        });
      }
      // #endregion Extend the extended tab.
      // #endregion Setup Attributes-Editor Monitoring
    } else {
      console.info(
        "Unable to register <XC-EPManager> & <XC-OptionInput>. Functionalities have to be specified manually.",
      );
    }
  });
}
