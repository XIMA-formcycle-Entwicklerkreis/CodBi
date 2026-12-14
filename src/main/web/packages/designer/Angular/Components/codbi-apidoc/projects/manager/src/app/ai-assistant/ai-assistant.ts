// #region Imports
import {
  ChangeDetectionStrategy,
  ChangeDetectorRef,
  Component,
  OnDestroy,
  OnInit,
  ViewChild,
  ViewEncapsulation,
} from "@angular/core";
import { NgTemplateOutlet } from "@angular/common";
import { FormsModule } from "@angular/forms";
import { DomSanitizer, type SafeResourceUrl } from "@angular/platform-browser";
import { Button } from "primeng/button";
import { Dialog } from "primeng/dialog";
import { ProgressSpinner } from "primeng/progressspinner";
import { Select } from "primeng/select";
import { Textarea } from "primeng/textarea";
import { Callbacks, getJQuery, instance as getDesignerInstance } from "@de-xima/fc-form-designer";
import { getCurrentFormKey } from "./form-key";
import { AiAssistantLog } from "../ai-assistant-log/ai-assistant-log";
import { EditorModule, TINYMCE_SCRIPT_SRC } from "@tinymce/tinymce-angular";
// pdf.js is loaded lazily by loadPdfJs() (on-demand script tag for the UMD pdf.min.js copy) so the
// heavy pdf.js code is NOT part of the initial cb-manager.js bundle — the assistant dialog then
// appears immediately on ALT+A.
import type { PDFPageProxy } from "pdfjs-dist";
import {
  applyDialogPosition,
  clampRenderedToViewport,
  enableDialogDrag,
  loadDialogPosition,
  readDialogPosition,
  saveDialogPosition,
  type DialogPosition,
} from "../dialog-position";
import { markdownToHtml } from "./markdown";
// chart.js is imported as the auto-registered bundle ("chart.js/auto") so all chart types and
// controllers are available without manual registration; it is bundled into cb-manager.js.
import Chart from "chart.js/auto";
import type { ChartConfiguration } from "chart.js";
// #endregion Imports

// #region Matomo dashboard in-flight request handle
/**
 * Minimal structural type for an in-flight jQuery ajax handle returned by `getJQuery().ajax(...)`.
 * Only the `abort()` capability is needed by the dashboard's Abort button; the concrete jQuery
 * type is intentionally not referenced so no global `JQuery` namespace declaration is required.
 */
interface CobMatomoInflight {
  abort(reasonText?: string): void;
}
// #endregion Matomo dashboard in-flight request handle

// #region Workflow-refresh network tracking
/**
 * Activity bookkeeping for the automatic workflow-tab refresh after a workflow-touching inference.
 *
 * The designer has to finish booting and loading its own model (`workflowSetupBean.onPageLoad`)
 * before the workflow tab is loaded again — otherwise the refresh aborts that load and the tab
 * ends up on the previous workflow again. Reloading on a FIXED timer therefore raced the designer's
 * own requests; these counters let the refresh wait until the page's network has settled instead of
 * guessing a delay.
 */
let lastNetworkActivityAt = 0;
let inflightNetworkRequests = 0;
let networkTrackingInstalled = false;

/** Records that the page's network was active right now (request start or completion). */
function noteNetworkActivity(): void {
  lastNetworkActivityAt = Date.now();
}

/** Minimal structural view of a tracked XMLHttpRequest. */
interface ITrackedXhr extends XMLHttpRequest {
  __codbiTracked?: boolean;
  __codbiCounted?: boolean;
}

/** Instruments XMLHttpRequest + fetch exactly ONCE so the follow-up reload can wait for idle. */
function installNetworkTracking(): void {
  if (networkTrackingInstalled || typeof window === "undefined") {
    return;
  }
  networkTrackingInstalled = true;
  noteNetworkActivity();
  // Requests that finished BEFORE this code ran are still visible in the Resource Timing buffer;
  // fold their end times in so we do not treat "just finished" as "idle" (which would reload too
  // early when the workflow model request completed milliseconds before the assistant booted).
  try {
    const timeOrigin = performance.timeOrigin;
    const origin = timeOrigin && timeOrigin > 0 ? timeOrigin : Date.now() - performance.now();
    for (const entry of performance.getEntriesByType("resource")) {
      const end = origin + entry.startTime + entry.duration;
      if (Number.isFinite(end) && end > lastNetworkActivityAt) {
        lastNetworkActivityAt = end;
      }
    }
  } catch {
    // Resource Timing unavailable — the live counters below still apply.
  }
  try {
    const proto = XMLHttpRequest.prototype as unknown as {
      open: (...args: unknown[]) => void;
      send: (...args: unknown[]) => void;
    };
    const originalOpen = proto.open;
    const originalSend = proto.send;
    proto.open = function (this: ITrackedXhr, ...args: unknown[]): void {
      this.__codbiTracked = true;
      this.__codbiCounted = false;
      originalOpen.apply(this, args);
    };
    proto.send = function (this: ITrackedXhr, ...args: unknown[]): void {
      if (this.__codbiTracked && !this.__codbiCounted) {
        this.__codbiCounted = true;
        inflightNetworkRequests++;
        noteNetworkActivity();
        this.addEventListener(
          "loadend",
          () => {
            inflightNetworkRequests = Math.max(0, inflightNetworkRequests - 1);
            noteNetworkActivity();
          },
          { once: true },
        );
      }
      originalSend.apply(this, args);
    };
  } catch {
    // XHR prototype not patchable (e.g. a hardened environment) — fall back to the timer.
  }
  try {
    const originalFetch = window.fetch;
    if (typeof originalFetch === "function") {
      window.fetch = ((...args: Parameters<typeof fetch>): Promise<Response> => {
        inflightNetworkRequests++;
        noteNetworkActivity();
        const settle = (): void => {
          inflightNetworkRequests = Math.max(0, inflightNetworkRequests - 1);
          noteNetworkActivity();
        };
        try {
          return originalFetch(...args).finally(settle);
        } catch (err) {
          settle();
          throw err;
        }
      }) as typeof fetch;
    }
  } catch {
    // fetch not patchable — the XHR tracking / timer still applies.
  }
}

// Install as early as possible: the receiving page's designer may start its data requests before the
// assistant element's ngOnInit runs, and only requests observed from now on can be counted.
installNetworkTracking();

/** The persisted marker written right before a workflow-touching reload. */
interface WorkflowReloadMarker {
  /** When the reload was requested (epoch ms). */
  ts: number;
  /** Designer page path at that time, so a navigation to ANOTHER form is not reloaded. */
  path?: string;
}

/** The subset of FORMCYCLE's designer-tab API used to load a single designer tab again. */
interface DesignerTabbingApi {
  reloadIframe?: (pageId: string) => void;
}

/** Minimal structural view of the designer SHELL window (`window.top`). */
interface DesignerShellWindow extends Window {
  Formcycle?: { DesignerTabbing?: DesignerTabbingApi };
  /**
   * Token of the currently active tab-repair watchdog per `data-page-id` (see
   * {@link installDesignerTabRepairWatchdog}). Lives in the SHELL window on purpose: it must
   * survive the reload of the tab frame it watches.
   */
  __codbiTabRepair?: Record<string, number | undefined>;
}

/** Whether an `<iframe>` of the designer tab shell is the WORKFLOW designer tab. */
function isWorkflowTabFrame(frame: HTMLIFrameElement): boolean {
  try {
    const pageId = frame.getAttribute("data-page-id") ?? "";
    const target = frame.getAttribute("data-target-url") ?? frame.getAttribute("src") ?? "";
    return /workflow/i.test(pageId) || /workflow/i.test(target);
  } catch {
    return false;
  }
}

/**
 * [url] with a cache-busting query parameter appended.
 *
 * Assigning an iframe the URL it already shows is not guaranteed to navigate in every browser, and
 * the documents are served with a long-lived cache — so the parameter makes the re-fetch certain.
 * Unknown query parameters are ignored by the designer pages.
 */
function cacheBustedUrl(url: string): string {
  const separator = url.includes("?") ? "&" : "?";
  return `${url}${separator}codbiReload=${Date.now()}`;
}

/**
 * Loads the FORMCYCLE workflow-designer tab iframe(s) of the designer SHELL again.
 *
 * The designer is a tab shell where every tab is one `<iframe>` (`frameContent.xhtml`,
 * `data-page-id`/`data-target-url`). The iframe is navigated to its `data-target-url` (cache-busted,
 * see [cacheBustedUrl]); `Formcycle.DesignerTabbing.reloadIframe(<pageId>)` — FORMCYCLE's own way of
 * loading a tab again, what the tab's "reload" link invokes — is the fallback.
 *
 * `workflowSetupBean.onPageLoad()` reads the workflow from the DATABASE on every load
 * (`WorkflowProcessDao.loadMainProcess` in a fresh entity context), so a freshly loaded workflow
 * tab always shows the workflow the AI wrote. An already rendered workflow tab instead keeps the
 * workflow it loaded when it was opened — reloading only the FORM frame therefore left that tab on
 * the previous workflow, which is exactly the "switch to the workflow view and nothing changed"
 * symptom.
 *
 * Returns true when at least one workflow tab iframe was told to load again.
 */
function reloadWorkflowTabIframes(): boolean {
  let shell: DesignerShellWindow;
  try {
    shell = (window.top ?? window) as DesignerShellWindow;
    if (shell.document == null) {
      return false;
    }
  } catch {
    // Cross-origin shell (not expected for the designer) — nothing we can do from this frame.
    return false;
  }
  let frames: HTMLIFrameElement[];
  try {
    frames = Array.from(shell.document.querySelectorAll<HTMLIFrameElement>("iframe"));
  } catch {
    return false;
  }
  const tabbing = shell.Formcycle?.DesignerTabbing;
  let reloaded = false;
  for (const frame of frames) {
    if (!isWorkflowTabFrame(frame)) {
      continue;
    }
    const url = frame.getAttribute("data-target-url") ?? frame.getAttribute("src");
    if (url) {
      try {
        frame.src = cacheBustedUrl(url);
        reloaded = true;
        continue;
      } catch {
        // Fall through to the tab API below.
      }
    }
    const pageId = frame.getAttribute("data-page-id");
    if (pageId && typeof tabbing?.reloadIframe === "function") {
      try {
        tabbing.reloadIframe(pageId);
        reloaded = true;
      } catch {
        // Ignore — nothing else we can do for this frame.
      }
    }
  }
  return reloaded;
}

// #region Designer tab repair watchdog
/**
 * Marks the error overlay FORMCYCLE renders next to a designer tab that failed to load
 * (`frameContent.xhtml`: `div.tab-view__error-overlay`).
 */
const TAB_ERROR_OVERLAY_CLASS = "tab-view__error-overlay";

/** The tab container (`div.tab-view__item[data-component-id]`) of the designer tab [pageId]. */
function designerTabContainer(shell: DesignerShellWindow, pageId: string): HTMLElement | undefined {
  try {
    const containers = Array.from(shell.document.querySelectorAll<HTMLElement>(".tab-view__item[data-component-id]"));
    return containers.find((container) => container.getAttribute("data-component-id") === pageId);
  } catch {
    return undefined;
  }
}

/**
 * The error overlay FORMCYCLE renders directly AFTER the tab container [container], or
 * `undefined`. The overlay only contains the error text and the "reload" link while that tab is in
 * the error state (`ui:fragment rendered="#{not empty tab.error}"`).
 */
function designerTabErrorOverlay(container: HTMLElement | undefined): HTMLElement | undefined {
  if (!container) {
    return undefined;
  }
  try {
    let sibling = container.nextElementSibling;
    while (sibling) {
      const element = sibling as HTMLElement;
      if (element.classList.contains(TAB_ERROR_OVERLAY_CLASS)) {
        return element;
      }
      // The overlay always directly follows its own tab container — stop at the next tab.
      if (element.classList.contains("tab-view__item")) {
        return undefined;
      }
      sibling = sibling.nextElementSibling;
    }
  } catch {
    // Fall through — no overlay found.
  }
  return undefined;
}

/** The `<iframe>` of the designer tab [pageId], or `undefined`. */
function designerTabIframe(shell: DesignerShellWindow, pageId: string): HTMLIFrameElement | undefined {
  try {
    const frames = Array.from(shell.document.querySelectorAll<HTMLIFrameElement>("iframe"));
    return frames.find((frame) => frame.getAttribute("data-page-id") === pageId);
  } catch {
    return undefined;
  }
}

/** Whether FORMCYCLE currently shows its error overlay for the designer tab [pageId]. */
function isDesignerTabBroken(shell: DesignerShellWindow, pageId: string): boolean {
  try {
    const overlay = designerTabErrorOverlay(designerTabContainer(shell, pageId));
    return overlay != null && overlay.querySelector(".tab-view__error") != null;
  } catch {
    return false;
  }
}

/**
 * Whether the page inside [frame] finished loading AND our designer bundle mounted.
 *
 * `cb-ai-assistant` is mounted by `enableAICodBiAssistantDialog()` on EVERY designer form page load
 * (see `AICodBiAssistantDialog`), so its absence in a finished document means the page itself did
 * not render — e.g. FORMCYCLE's `FormDesignerPluginBean.getPluginCssUrls()` NPE during the
 * `RestoreView` phase, which leaves the tab on the error overlay.
 */
function isDesignerTabContentHealthy(frame: HTMLIFrameElement | undefined): boolean {
  if (!frame) {
    return false;
  }
  try {
    const doc = frame.contentDocument;
    if (!doc || doc.readyState === "loading") {
      return false;
    }
    return doc.querySelector("cb-ai-assistant") != null;
  } catch {
    return false;
  }
}

/**
 * Loads the designer tab [pageId] again by navigating its iframe to its own `data-target-url`
 * (what FORMCYCLE's own tab reload does, see `Formcycle.DesignerTabbing.reloadIframe`). The URL is
 * cache-busted (see [cacheBustedUrl]) so the browser really re-fetches the page instead of
 * restoring it from the cache.
 */
function reloadDesignerTabIframe(shell: DesignerShellWindow, pageId: string): boolean {
  const frame = designerTabIframe(shell, pageId);
  const target = frame?.getAttribute("data-target-url") ?? frame?.getAttribute("src") ?? "";
  if (!frame || target.trim() === "") {
    return false;
  }
  try {
    frame.src = cacheBustedUrl(target);
    return true;
  } catch {
    return false;
  }
}

/**
 * Repairs a designer tab that came back BROKEN after an inference-driven reload, so the user no
 * longer has to close the tab and reopen the designer.
 *
 * Background: the assistant reloads its own tab after a workflow-touching run. Occasionally the
 * freshly loaded designer page failed to render because `FormDesignerPluginBean.getPluginCssUrls()`
 * read a `null` Mandant (WELD-000019 destroying `DesignerPlaceholderBean` right before it) — the
 * `RestoreView` phase then aborted with an NPE and FORMCYCLE left the tab on its error overlay,
 * where every further request of that tab failed.
 *
 * The watchdog is installed in the designer SHELL window (so it survives the tab frame's own
 * reload) and polls the tab:
 * - tab rendered (our bundle mounted) — nothing to do, stop;
 * - tab in FORMCYCLE's error state — click the overlay's own "reload" link, which clears
 *   `tab.error` server-side (`DesignerTabBean.reloadTab`) and loads the iframe again;
 * - tab neither rendered nor flagged as broken (e.g. a blank/teared-down document) — navigate the
 *   iframe to its `data-target-url` again.
 *
 * At most {@link MAX_ATTEMPTS} repairs are attempted, then the tab is left to FORMCYCLE's own error
 * overlay — a genuinely broken installation must not loop forever.
 */
function installDesignerTabRepairWatchdog(pageId: string): void {
  let shell: DesignerShellWindow;
  try {
    shell = (window.top ?? window) as DesignerShellWindow;
    if (!shell || shell.document == null || (shell as Window) === window) {
      return;
    }
  } catch {
    // Cross-origin shell (not expected for the designer) — nothing we can watch from here.
    return;
  }

  // One watchdog per tab: a newer run supersedes (and thereby stops) an older one.
  const token = Date.now();
  try {
    shell.__codbiTabRepair = shell.__codbiTabRepair ?? {};
    shell.__codbiTabRepair[pageId] = token;
  } catch {
    return;
  }

  /** FORMCYCLE's error overlay is trustworthy right away — repair it after this grace period. */
  const ERROR_GRACE_MS = 8_000;
  /**
   * A designer page that has not mounted our bundle after this long is treated as broken. Longer
   * than {@link ERROR_GRACE_MS} on purpose: a merely SLOW designer boot must not be reloaded.
   */
  const MOUNT_GRACE_MS = 25_000;
  /** How much time a repair attempt gets before the tab is inspected again. */
  const RETRY_AFTER_MS = 8_000;
  /** Watching stops here; after that FORMCYCLE's own error overlay stays in charge. */
  const MAX_WATCH_MS = 90_000;
  /** Repair attempts — never loop on a genuinely broken installation. */
  const MAX_ATTEMPTS = 2;

  const startedAt = Date.now();
  let attempts = 0;

  const stop = (): void => {
    try {
      if (shell.__codbiTabRepair?.[pageId] === token) {
        delete shell.__codbiTabRepair[pageId];
      }
    } catch {
      // Ignore — the watchdog simply ends here.
    }
  };

  /** Runs one repair attempt and reports whether anything was triggered. */
  const repair = (): boolean => {
    // Preferred: FORMCYCLE's own repair action — it clears `tab.error` server-side and loads the
    // tab again (`p:commandLink actionListener="#{designerTabBean.reloadTab(tab)}"`).
    const overlay = designerTabErrorOverlay(designerTabContainer(shell, pageId));
    const reloadLink = overlay?.querySelector<HTMLElement>("a.load-action");
    if (reloadLink) {
      try {
        reloadLink.click();
        return true;
      } catch {
        // Fall through to the plain iframe reload below.
      }
    }
    return reloadDesignerTabIframe(shell, pageId);
  };

  const tick = (): void => {
    try {
      if (shell.__codbiTabRepair?.[pageId] !== token) {
        return; // superseded by a newer watchdog
      }
      const elapsed = Date.now() - startedAt;
      if (elapsed > MAX_WATCH_MS) {
        stop();
        return;
      }
      const broken = isDesignerTabBroken(shell, pageId);
      const healthy = isDesignerTabContentHealthy(designerTabIframe(shell, pageId));
      if (healthy && !broken) {
        // The tab rendered (our bundle mounted) — the reload worked, nothing left to repair.
        stop();
        return;
      }
      if (elapsed < (broken ? ERROR_GRACE_MS : MOUNT_GRACE_MS)) {
        shell.setTimeout(tick, 1_000);
        return;
      }
      if (attempts >= MAX_ATTEMPTS) {
        stop();
        return;
      }
      attempts++;
      repair();
      shell.setTimeout(tick, RETRY_AFTER_MS);
    } catch {
      // The watchdog runs inside the SHELL window — never let it throw there.
      stop();
    }
  };
  shell.setTimeout(tick, 1_000);
}
// #endregion Designer tab repair watchdog

/** Parses the stored marker (JSON now, plain epoch-ms for older tabs). */
function parseWorkflowReloadMarker(raw: string): WorkflowReloadMarker | null {
  try {
    const parsed = JSON.parse(raw) as unknown;
    if (parsed != null && typeof parsed === "object") {
      const obj = parsed as Record<string, unknown>;
      const ts = Number(obj["ts"]);
      if (Number.isFinite(ts)) {
        const path = typeof obj["path"] === "string" ? (obj["path"] as string) : undefined;
        return { ts, path };
      }
    }
  } catch {
    // Legacy marker: a plain epoch-ms timestamp.
  }
  const ts = Number(raw);
  return Number.isFinite(ts) ? { ts } : null;
}
// #endregion Workflow-refresh network tracking

// #region Interfaces
/** Minimal pdf.js API surface used by the assistant — the global `pdfjsLib` exposed by the UMD
 *  `pdf.min.js` build that is loaded lazily on demand (see loadPdfJs). */
interface PdfJsLib {
  GlobalWorkerOptions: { workerSrc: string };
  getDocument: (args: { data: ArrayBuffer }) => { promise: Promise<PdfJsDocument> };
}

/** The pdf.js PDFDocument instance (minimal surface used by the assistant). */
interface PdfJsDocument {
  numPages: number;
  getPage: (pageNumber: number) => Promise<PDFPageProxy>;
}

interface AiModel {
  id: string;
  label: string;
  /** ISO 4217 currency of the configured price (present when pricing is configured). */
  currency?: string;
  /** Price per 1,000,000 input tokens, when configured in the plugin properties. */
  pricePerMInput?: number;
  /** Price per 1,000,000 output tokens, when configured in the plugin properties. */
  pricePerMOutput?: number;
  /** Selectable reasoning-effort values for this model, sent by the backend (e.g.
   *  ["default","low","medium","high","off"]) so the assistant does not hard-code the list. */
  reasoningEffortOptions?: string[];
  /** The reasoning budget currently configured for this model (per-specialist or global plugin
   *  property), or "default" when no property is set. */
  reasoningEffort?: string;
}

interface FormElement {
  technicalId: string;
  displayText?: string;
  type: string;
  required?: boolean;
  placeholder?: string;
  options?: Array<{ text: string; value: string }>;
  actionPage?: string;
}

/** One clarifying question the AI asks the user (multiple-choice + optional free text). */
interface ClarificationQuestion {
  id: string;
  question: string;
  options?: string[];
  allowFreeText?: boolean;
  /** True when the user may pick MORE THAN ONE option (checkboxes); false = exactly one (radio). */
  multiSelect?: boolean;
  /**
   * The EXACT text of the option that means "turn the CodBi switch on and repeat the request with
   * the functionalities available". Declared by the AI for a question asked while the switch is
   * OFF, so picking that option can switch CodBi on and re-run the inference with the functionality
   * catalog — without matching the user's wording in any language.
   */
  codbiOption?: string;
}

/**
 * Param-name prefix marking an attached document as a CLARIFICATION document (appended to the
 * `codbi-base64:` param name). A clarification attachment only ANSWERS a question - the backend must
 * not treat it as the document the form is built from, because that one activates the document
 * parsing rules (FILE UPLOAD OVERRIDE, one page per image, ...).
 *
 * Must stay in sync with `ImageProcessingService.CLARIFICATION_IMAGE_PREFIX`.
 */
const CLARIFICATION_IMAGE_PREFIX = "clarification:";

/** One answered clarification round (used for the change log and the re-run conversation). */
interface ClarificationTurn {
  question: string;
  answer: string;
  attachmentName?: string;
}

/** Options that mark a phase-2 run as coming from the chat popup (chat about the form). */
interface ChatRunOptions {
  chatMode: boolean;
  chatHistory: Array<{ user: string; assistant: string }>;
  /** System-generated post-run résumé: the backend must ALWAYS answer it, never "execute" it. */
  resumeRequest?: boolean;
}

/** One changed attribute of a form element / workflow element. */
interface HistoryFieldDelta {
  attr?: string;
  from?: string | null;
  to?: string | null;
  /** Human-readable summaries (diff table) — preferred over the raw values. */
  fromDisplay?: string | null;
  toDisplay?: string | null;
}

/** One added/removed/changed element in a version delta. */
interface HistoryChangeEntry {
  path?: string;
  name?: string;
  label?: string;
  type?: string;
  fields?: HistoryFieldDelta[];
}

/** One moved element in a version delta. */
interface HistoryMoveEntry {
  name?: string;
  type?: string;
  from?: string;
  to?: string;
}

/** The delta of one form version. */
interface HistoryChanges {
  added?: HistoryChangeEntry[];
  removed?: HistoryChangeEntry[];
  moved?: HistoryMoveEntry[];
  changed?: HistoryChangeEntry[];
  totalAdded?: number;
  totalRemoved?: number;
  totalMoved?: number;
  totalChanged?: number;
  truncated?: boolean;
  detailDropped?: boolean;
}

/** One compared form snapshot (a save backup or an explicit version) with attribution and delta. */
interface HistoryVersionEntry {
  label?: string;
  source?: string;
  version?: number | null;
  previousVersion?: number;
  previousLabel?: string;
  publishedAt?: string | null;
  author?: string | null;
  editor?: string | null;
  modifiedAt?: string | null;
  changes?: HistoryChanges;
}

/** One row of the version timeline chart. */
interface HistoryTimelineEntry {
  label?: string;
  source?: string;
  version?: number | null;
  date?: string | null;
  author?: string | null;
  added?: number;
  removed?: number;
  moved?: number;
  changed?: number;
}

/** One saved state of the form (a save backup "Speicherung" or an explicit version). The COMPLETE,
 *  limit-independent list drives the time-slice slider so every saved state is a stop. */
interface HistorySnapshotEntry {
  label?: string;
  source?: string;
  version?: number | null;
  at?: string | null;
  author?: string | null;
}

/** One changed attribute of an element event. */
interface HistoryNodeEventField {
  attr?: string;
  from?: string | null;
  to?: string | null;
  /** Human-readable summaries (diff table) — preferred over the raw values. */
  fromDisplay?: string | null;
  toDisplay?: string | null;
}

/** One change event of a single element (who changed what when). */
interface HistoryNodeEvent {
  snapshot?: string;
  at?: string | null;
  author?: string | null;
  action?: string;
  fields?: HistoryNodeEventField[];
  from?: string;
  to?: string;
}

/** The snapshot in which an element first appeared in the compared range. */
interface HistoryNodeCreated {
  snapshot?: string;
  at?: string | null;
  author?: string | null;
}

/** A serialised property snapshot of a node at one backup (`props` = attribute → value map). */
interface HistoryNodePropSnapshot {
  at?: string | null;
  props?: Record<string, unknown>;
}

/** One node of the form/workflow structure diagram. */
interface HistoryDiagramNode {
  depth?: number;
  label?: string;
  kind?: string;
  name?: string | null;
  path?: string;
  type?: string;
  /** Stable technical id of the element (workflow nodes carry a `uuid`). */
  uuid?: string | null;
  /** Index of this node's parent in the same node array (absent for a root). */
  parent?: number | null;
  /** Per-element change events (who changed which attribute when). */
  events?: HistoryNodeEvent[];
  /** Where the element was created (null when it predates the compared range). */
  created?: HistoryNodeCreated | null;
  /** True for a REMOVED element, rendered as a faded ghost node. */
  removed?: boolean;
  /** Serialised property snapshots per backup, used for the "properties at selected time" table. */
  props?: HistoryNodePropSnapshot[];
  /** Current (latest-state) properties of the node, shown as "Aktuelle Eigenschaften". */
  currentProps?: Record<string, unknown>;
}

/** A parent→child edge of the workflow node tree, referenced by the nodes' `uuid`s. */
interface WorkflowEdge {
  from?: string | null;
  to?: string | null;
}

/** A laid-out diagram box (x/y is the vertical CENTER of the box). */
interface HistoryDiagramBox {
  x: number;
  y: number;
  label: string;
  /** Stable key for expand/scroll state (technical name, path or index). */
  key: string;
  /** Index in the source node array. */
  index: number;
  node: HistoryDiagramNode;
  events: HistoryNodeEvent[];
  created: HistoryNodeCreated | null;
  /** Indices of descendant nodes that carry change events. */
  changedDescendants: number[];
}

/** One SVG path of a laid-out diagram. `from`/`to` are the source/target node indices (when the
 *  layout has connectivity info) and are used to colour the arrows of the selected path. */
interface HistoryDiagramLink {
  d: string;
  /** Node index of the arrow source (workflow flow graphs only). */
  from?: number;
  /** Node index of the arrow target (workflow flow graphs only). */
  to?: number;
}

/** A laid-out diagram ready for the SVG template. */
interface HistoryDiagramLayout {
  boxes: HistoryDiagramBox[];
  links: HistoryDiagramLink[];
  width: number;
  height: number;
}

const EMPTY_DIAGRAM_LAYOUT: HistoryDiagramLayout = {
  boxes: [],
  links: [],
  width: 120,
  height: 40,
};

/** One draggable "time slice" stop on the vertical history slider rail. Each stop corresponds to a
 *  saved state (Speicherung / workflow backup) of the form. `top` (0..100) is the vertical position
 *  of the stop on the rail; selecting it re-filters the diagram so only changes recorded up to and
 *  including `at` remain marked as changed/added. */
interface HistorySliceStop {
  at: string;
  author: string | null;
  label: string;
  top: number;
}

/** Structured FORMCYCLE version history attached to a chat answer. */
interface HistoryReport {
  kind?: string;
  snapshotCounts?: {
    formVersions?: number;
    saveBackups?: number;
    snapshots?: number;
    comparisonPossible?: boolean;
  };
  timeline?: HistoryTimelineEntry[];
  versions?: HistoryVersionEntry[];
  /** The COMPLETE list of every saved state of the form (see HistorySnapshotEntry). */
  snapshots?: HistorySnapshotEntry[];
  summary?: {
    versionsInRange?: number;
    added?: number;
    removed?: number;
    moved?: number;
    changed?: number;
    mostChanged?: Array<{ name?: string; changes?: number }>;
  };
  diagram?: { type?: string; title?: string; nodes?: HistoryDiagramNode[] };
  workflow?: {
    available?: boolean;
    backupsAvailable?: number;
    note?: string;
    history?: Array<Record<string, unknown>>;
    diagram?: { type?: string; nodes?: HistoryDiagramNode[]; links?: WorkflowEdge[] };
  };
  warnings?: string[];
}

/** One bubble in the Form Assistant Chat. `view` selects the per-bubble rendering — it defaults to
 *  Markdown, so AI answers are shown formatted; the user can switch a bubble to raw plain text.
 *  When the answer carries structured statistics (e.g. the Matomo summary) they are rendered as
 *  Chart.js charts below the text bubble. */
interface ChatMessage {
  role: "user" | "assistant";
  text: string;
  /** Optional quick-reply options this bubble offers to select from (rendered as clickable chips). */
  options?: string[];
  /** Filter text narrowing the bubble's option chips (only relevant while the bubble has >10 options). */
  optionFilter?: string;
  /** Option the user already picked from this bubble — locks the chips so it cannot be sent twice. */
  answeredOption?: string;
  /** Per-bubble view: "markdown" (default) renders the text, "plain" shows the raw text. */
  view?: "markdown" | "plain";
  /** True while the raw Matomo statistics JSON of this bubble is expanded (transient, not persisted). */
  showRaw?: boolean;
  /** Structured statistics (e.g. the Matomo summary) attached to this answer — rendered as charts. */
  matomoStats?: Record<string, unknown> | null;
  /** Canvas id of the "most called forms" chart (present when matomoStats is attached). */
  chartId?: string;
  /** Canvas id of the "field usage" chart (present when matomoStats is attached). */
  fieldsChartId?: string;
  /** Canvas id of the "last 7 days" trend chart (present when matomoStats is attached). */
  trendChartId?: string;
  /** Canvas id of the single-day chart (present when matomoStats is attached). */
  dayChartId?: string;
  /** FORMCYCLE form/workflow version history attached to this answer — rendered as a report. */
  history?: HistoryReport | null;
  /** Canvas id of the "changes per version" timeline chart (present when history is attached). */
  historyChartId?: string;
  /** Composed external-recipient e-mail draft {to, subject, body} attached to this answer — when
   *  present the bubble renders a "Send" button that forwards it to the backend SEND-MAIL action. */
  mailDraft?: ChatMailDraft | null;
  /** True while the backend is sending this bubble's mail draft (transient, not persisted). */
  mailSending?: boolean;
  /** True after this bubble's mail draft was sent successfully (transient, not persisted). */
  mailSent?: boolean;
  /** Error message when the send attempt failed (transient, not persisted). */
  mailError?: string;
}

/** A composed e-mail draft the user can review and send from the chat bubble. */
interface ChatMailDraft {
  to: string;
  subject: string;
  body: string;
}

/** Chart.js types offered by the statistics-card toolbar. */
type StatsChartType = "bar" | "line" | "doughnut";
// #endregion Interfaces

/**
 * Angular component that implements the unified CodBi AI Assistant dialog.
 *
 * Registered as the `cb-ai-assistant` custom element by main.ts. Listens for the
 * `codbi:ai-assistant:open` custom event dispatched by AICodBiAssistantDialog.ts
 * (ALT+A hotkey) and shows a PrimeNG dialog that handles the two-phase AI workflow.
 *
 * Phase 1: classify the user's intent (form / workflow / both).
 * Phase 2: collect the required designer data and execute the AI action.
 */
@Component({
  selector: "cb-ai-assistant",
  standalone: true,
  imports: [
    FormsModule,
    NgTemplateOutlet,
    Dialog,
    Select,
    Textarea,
    Button,
    ProgressSpinner,
    AiAssistantLog,
    EditorModule,
  ],
  providers: [
    {
      // Point the TinyMCE Angular wrapper at the bundled tinymce build shipped by the plugin, exactly
      // like the Manager dialog does, so the mail-draft editor in chat bubbles can load TinyMCE.
      provide: TINYMCE_SCRIPT_SRC,
      useValue: `${window.location.href.split("/").slice(0, 4).join("/")}/plugin?name=Resource&Path=/com/github/xima_formcycle_entwicklerkreis/fc/plugin/codbi/tinymce/tinymce.min.js`,
    },
  ],
  templateUrl: "./ai-assistant.html",
  styleUrl: "./ai-assistant.scss",
  encapsulation: ViewEncapsulation.None,
  changeDetection: ChangeDetectionStrategy.OnPush,
})
export class AiAssistant implements OnInit, OnDestroy {
  // #region State
  private readonly baseUrl = `${window.location.href.split("/").slice(0, 4).join("/")}/`;
  /** CodBi logo shown in the clarification popup header (same resource as the prompt manager). */
  readonly codbiLogoUrl =
    `${this.baseUrl}plugin?name=Resource&Path=/com/github/xima_formcycle_entwicklerkreis/fc/plugin/codbi/Symbol_CodBi.svg`;

  visible = false;
  models: AiModel[] = [];
  selectedModel: string | null = null;
  promptText = "";
  loading = false;
  spinnerText = "Thinking\u2026";
  resultText: string | null = null;
  errorText: string | null = null;
  /** Toast message (top-right of the whole window, stays until dismissed via X). */
  toastMessage: string | null = null;
  /** Severity of the current toast — controls the icon and accent color. */
  toastSeverity: "error" | "success" | "info" = "error";
  /** True for ~1.6 s after the toast text was copied — the copy button then shows a check mark. */
  copiedToast = false;
  /** Whether the CodBi prompt database is reachable. When false, the assistant inputs are
   *  disabled (but still visible) because there are no DB prompts to send to the AI. */
  dbAvailable = true;
  /** Whether CodBi prompts (functionalities, element placeholders, standard configurations) are
   *  sent to the AI at all. Defaults to ON. When OFF, the AI only receives Formcycle widgets and
   *  workflow nodes, and no CodBi is applied in any pass. */
  useCodbi = true;
  /** Set when the user's clarification answer picked the option the AI marked as "activate the
   *  CodBi functions". The NEXT run then sends `codbiActivated=true`, so the backend executes the
   *  approved request instead of opening another clarify round (which produced useless follow-up
   *  questions). Cleared as soon as that run is dispatched. */
  private codbiActivatedForNextRun = false;
  /** Reasoning-effort override for the next run (footer dropdown placed directly BEFORE the CodBi
   *  switch). "default" = use the configured plugin property; any other value overrides BOTH the
   *  per-specialist (AI_Assistant_ReasoningEffort_<name>) and the global
   *  (AI_Assistant_ReasoningEffort) property for that run. */
  reasoningEffort = "default";
  /** When true, the AI asks ALL clarification questions at once in a single round instead of at
   *  most 3 per round. Defaults to OFF. */
  askAllQuestions = false;
  /** When true, the AI names generated form fields with the Bürgerservice technical IDs
   *  (BundID/BayernID auto-fill compatible) instead of freely-chosen names. Defaults to OFF. */
  useBuergerserviceNaming = false;
  /** When true, the AI may create ANY Formcycle widget / workflow node / trigger — including ones
   *  that are NOT installed on this system. When OFF (default), only the elements the user
   *  explicitly allowed (see the element picker dialog) are transmitted to the AI. */
  allowUninstalledElements = false;
  /** When true (default), the AI generates a résumé explaining what it just did after every
   *  inference and presents it in the chat popup, where the user can place follow-up prompts. */
  resumeEnabled = true;
  /** Before/after item diff captured right before the AI form is applied. It is handed to the AI as
   *  CONTEXT for the post-run résumé request so the model can write a natural-language summary even
   *  when the form was previously empty (where there are no "changes", only creations). */
  private pendingResumeContext: string | null = null;
  /** Whether the element-picker dialog is open. */
  elementSettingsVisible = false;
  /** True while the element catalog (widgets/nodes/triggers + availability) is being loaded. */
  elementsLoading = false;
  /** In-flight catalog load promise so concurrent callers share one request and can await it. */
  private elementsLoadPromise: Promise<void> | null = null;
  /** The known Formcycle widgets with their installed-status (from the backend). */
  widgetElements: Array<{ id: string; name: string; available: boolean }> = [];
  /** The known Formcycle workflow nodes with their installed-status (from the backend). */
  nodeElements: Array<{ id: string; name: string; available: boolean }> = [];
  /** The known Formcycle workflow triggers with their installed-status (from the backend). */
  triggerElements: Array<{ id: string; name: string; available: boolean }> = [];
  /** Widget identifiers the user allows the AI to use (persisted). Empty = nothing allowed. */
  private allowedWidgets = new Set<string>();
  /** Workflow-node identifiers the user allows the AI to use (persisted). */
  private allowedNodes = new Set<string>();
  /** Workflow-trigger identifiers the user allows the AI to use (persisted). */
  private allowedTriggers = new Set<string>();
  /** True once the user has configured the allowed-element sets (opened the picker / toggled the
   *  switch / changed a check). Until then the current "everything allowed" behaviour is kept — no
   *  allowed lists are sent to the backend. */
  private elementsConfigured = false;
  /** Estimated tokens used by the most recent inference (returned by the backend). */
  lastTokens = 0;
  /** Accumulated token total for the current session. */
  sessionTokens = 0;
  /** Estimated cost of the most recent inference (returned by the backend). */
  lastCost = 0;
  /** ISO 4217 currency code of the most recent run (e.g. "EUR"). Empty when no price is configured. */
  lastCurrency = "";
  /** Accumulated session cost per currency — models may be priced in different currencies. */
  sessionCostByCurrency = new Map<string, number>();
  /** Files attached to the current prompt (multiple attachments are supported). */
  attachedFiles: File[] = [];
  /** Object URLs for the attachment thumbnails/lightbox, keyed by the File (revoked on remove). */
  private attachmentObjectUrls = new Map<File, string>();
  /** The file currently shown in the enlarge preview (null while the preview is closed). */
  attachmentPreviewFile: File | null = null;
  // Multi-round clarification: the questions the AI asked and the answers the user gave. The
  // history is sent back to the backend on every phase-2 re-run so the AI can ask again or proceed.
  clarificationHistory: ClarificationTurn[] = [];
  /** Popup visibility for the AI's clarifying questions. */
  clarificationVisible = false;
  /** The clarification questions currently shown in the popup. */
  pendingClarification: ClarificationQuestion[] = [];
  /** Per-question selected options (multi-select — the user may pick several answers). */
  clarificationOption: Record<string, string[]> = {};
  /** Per-question filter text (only shown while the question offers more than 10 options). */
  clarificationOptionFilter: Record<string, string> = {};
  /** Option auto-selected because the filter left exactly one option (single-select questions only). */
  private clarificationAutoSelected: Record<string, string> = {};
  /** Combined free-text/voice answer covering all questions (single textarea). */
  clarificationAnswerText = "";
  /** File attached to the current clarification answers (optional document). */
  clarificationFile: File | null = null;
  /** The phase-2 context needed to re-run after a clarification round (prompt/model/intent/images). */
  private phase2Context: {
    prompt: string;
    modelId: string;
    intent: "form" | "workflow" | "both" | "codbi-local-element";
    imageParams: Array<{ name: string; dataUrl: string }>;
    chatOptions?: ChatRunOptions;
  } | null = null;
  // The Web Speech API only works in a secure context (HTTPS); on plain HTTP the mic would show a
  // brief gauge and never transcribe, so the mic icon is only offered over HTTPS.
  readonly speechSupported =
    window.location.protocol === "https:" && ("SpeechRecognition" in window || "webkitSpeechRecognition" in window);
  isSpeechRecording = false;
  /** Lazily-loaded pdf.js API (window.pdfjsLib, set by loading the UMD pdf.min.js copy), fetched
   *  only when a PDF file is attached, so the initial cb-manager.js bundle stays small and the
   *  assistant dialog opens instantly. */
  private pdfJs: Promise<PdfJsLib> | null = null;
  private speechRecognition: any = null;
  /** True while the model-list AJAX is in flight, so repeated opens (e.g. rapid ALT+A presses or
   *  the log-panel restore racing the Status check) never fire duplicate "Models" requests. */
  private modelsLoading = false;
  /** True once the user dismissed the dialog while a background Status/Models request was still in
   *  flight, so those callbacks must not re-open it (e.g. ALT+A open, then immediately close).
   *  Cleared on the next explicit open (or the dialog's visibleChange(true)). */
  private dialogDismissed = false;
  /** Timestamp of the last time the dialog was opened — a stray second open event within the first
   *  400ms (poll tick / host re-mount) must never toggle the freshly opened dialog closed (see
   *  openHandler). */
  private lastOpenedAt = 0;
  /** Performance timestamp of the most recent request to show the dialog (set in open()). Used by
   *  onDialogShow() to measure how long PrimeNG takes to actually render the dialog on reopen. */
  private lastShowRequestedAt = 0;
  /** True while the dialog is intentionally hidden (via CSS) but still mounted. We keep `visible`
   *  `true` so PrimeNG never tears the dialog down (which forces a full re-bootstrap / re-mount on
   *  every reopen) and hide/show is a pure CSS flip (user-preferred approach).
   *  Starts `true` (dialog closed on a fresh host) so the FIRST ALT+A opens directly instead of
   *  running the toggle's close() branch on a dialog that was never open. */
  private dialogHidden = true;
  private speechBaseText = "";
  private speechFinalText = "";
  /** The full `codbi-prop-standards` CSV that the AI set on its most recent run.
   *  `null` means the AI has never run yet this session (first-run mode). */
  private prevAiStandards: string | null = null;
  /** Workflow version id of the last workflow-touching run, captured while `designer.config` is
   *  definitely available. Used to re-assert the invalidation right before the reload — at that
   *  point `designer.config` can already be gone (e.g. after `publish()`). */
  private lastWorkflowVersionId: string | null = null;
  /** Whether the change-log side panel is unfolded to the right of the assistant content. */
  showLog = false;
  /** Width (px) of the unfolded change-log panel — adjustable via the draggable splitter. */
  logPanelWidth = 560;
  /** Whether the user is currently dragging the splitter between assistant content and change log. */
  logResizing = false;
  /** Current width (px) of the assistant dialog — widens to the right viewport edge when the
   *  change-log panel is unfolded and returns to the folded width when it is folded. */
  private dialogWidth = 620;
  /** Width (px) of the assistant dialog while the change-log panel is folded. The user can resize
   *  the dialog when it is not snapped; that width is remembered and restored when the log closes. */
  private foldedDialogWidth = 620;
  /** In-flight splitter-drag state (start mouse X + panel width at drag start). */
  private logResizeState: { startX: number; startWidth: number } | null = null;
  private static readonly LOG_PANEL_MIN_WIDTH = 320;
  private static readonly LOG_PANEL_MAIN_MIN_WIDTH = 430;
  /** Minimum width of each side (assistant content / change log) as a fraction of the dialog width. */
  private static readonly LOG_PANE_MIN_RATIO = 0.25;
  private readonly LOG_PANEL_WIDTH_KEY = "codbi-ai-log-panel-width";
  /** localStorage key remembering the open/closed state of the change-log panel. */
  private readonly LOG_PANEL_OPEN_KEY = "codbi-ai-log-panel-open";
  /** localStorage key remembering the CodBi on/off switch state. */
  private readonly USE_CODBI_KEY = "codbi-ai-use-codbi";
  /** localStorage key remembering the reasoning-effort dropdown selection. */
  private readonly REASONING_EFFORT_KEY = "codbi-ai-reasoning-effort";
  /** localStorage key remembering the Bürgerservice field-naming switch state. */
  private readonly USE_BUERGERSERVICE_NAMING_KEY = "codbi-ai-use-buergerservice-naming";
  /** localStorage key remembering the "Nicht installierte Elemente erstellen" switch state. */
  private readonly ALLOW_UNINSTALLED_KEY = "codbi-ai-allow-uninstalled";
  /** localStorage key remembering the "Résumé" (post-inference résumé) switch state. */
  private readonly USE_RESUME_KEY = "codbi-ai-use-resume";
  /** localStorage key remembering the user's allowed-widget checks. */
  private readonly ALLOWED_WIDGETS_KEY = "codbi-ai-allowed-widgets";
  /** localStorage key remembering the user's allowed-workflow-node checks. */
  private readonly ALLOWED_NODES_KEY = "codbi-ai-allowed-nodes";
  /** localStorage key remembering the user's allowed-workflow-trigger checks. */
  private readonly ALLOWED_TRIGGERS_KEY = "codbi-ai-allowed-triggers";
  /** localStorage key remembering whether the allowed-element sets have been configured. */
  private readonly ELEMENTS_CONFIGURED_KEY = "codbi-ai-elements-configured";
  /** Whether the current user is allowed to sync the API-Documentation (Prompt Manager visibility). */
  syncAllowed = false;
  /** Cookie name for persisting the selected AI model across page reloads. */
  private readonly MODEL_COOKIE = "codbi-ai-selected-model";
  /** A log entry that used sensitive elements is auto-opened only if it is at most this old. */
  private static readonly AUTO_OPEN_WINDOW_MINUTES = 10;
  /** localStorage key written before a reload when the run generated blocked destructive SQL. */
  private static readonly BLOCKED_SQL_STORAGE_KEY = "codbi-log-blocked-sql";
  /** localStorage key holding the newest log entry that was already auto-surfaced, so a closed log
   *  is not popped open again on every reload (a NEW entry re-triggers it). */
  private static readonly SURFACED_ENTRY_KEY = "codbi-log-surfaced-entry";
  // #endregion State

  /** Reference to the embedded change-log panel (unfolds to the right of the assistant content). */
  @ViewChild("logPanel") logPanel?: AiAssistantLog;
  /** The main dialog — used to toggle maximize/restore when PrimeNG's own click is swallowed. */
  @ViewChild("assistantDialog") assistantDialog?: Dialog;
  /** The version-history graph popup — its `maskVisible` flag is cleared on close (see below). */
  @ViewChild("historyDialog") historyDialogRef?: Dialog;

  private readonly openHandler = (): void => {
    // ALT+A toggles the assistant: close it when it is already open, otherwise open it. Only
    // treat it as "open" once the dialog is actually rendered in the DOM (not just visible in
    // state) — the opening poll in AICodBiAssistantDialog.ts re-dispatches codbi:ai-assistant:open
    // until the dialog element appears, and a second dispatch while this.visible is already true
    // (but the DOM is not rendered yet) must not close the freshly opened dialog. A stray second
    // event shortly after opening (a poll tick or a host re-mount) must also never close it — only a
    // deliberate ALT+A press once the dialog has been open for a moment toggles it closed.
    if (!this.dialogHidden) {
      this.close();
    } else {
      this.open();
      this.focusPrompt();
    }
  };

  /** ESC key: close the Form Assistant dialog and its chat popup. The main dialog is kept MOUNTED
   *  (hidden via display:none) so a subsequent ALT+A / open reopens it with a fast pure-CSS flip —
   *  this mirrors the close() behaviour. When only the chat popup is open, pressing ESC closes the
   *  chat and leaves the assistant dialog alone. */
  private readonly escapeHandler = (event: KeyboardEvent): void => {
    if (event.key !== "Escape") return;
    // The attachment preview is the top-most surface: ESC closes it first, leaving the assistant
    // dialog (and the attachments) untouched.
    if (this.attachmentPreviewFile) {
      this.closeAttachmentPreview();
      return;
    }
    // The Matomo dashboard is a modal surface, and a maximized single chart sits on top of it: ESC
    // closes the popup first, then the dashboard, before anything in the assistant dialog.
    if (this.dashboardGraphVisible) {
      this.closeDashboardGraph();
      return;
    }
    if (this.dashboardVisible) {
      this.closeMatomoDashboard();
      return;
    }
    const target = event.target as HTMLElement | null;
    // While the find bar of the local-element code panel is open, ESC closes that bar first
    // (instead of the dialog) — the focus leaves the input, so this early branch catches it.
    if (this.localElementFindOpen && !this.typingInFormDesigner(target)) {
      this.closeLocalElementFind();
      return;
    }
    // When the code panel is maximized to fullscreen, ESC first leaves the fullscreen layer
    // (putting the editor back into the dialog) before a second ESC can close the dialog.
    if (this.localElementFullscreen) {
      this.toggleLocalElementFullscreen();
      return;
    }
    // Skip the binding while the user is typing in an input/textarea/contentEditable so ESC does
    // not yank focus away mid-edit inside the form designer.
    if (target && (target.tagName === "INPUT" || target.tagName === "TEXTAREA" || target.isContentEditable === true)) {
      return;
    }
    // Close the chat popup first (it is the top-most surface); then close the assistant dialog.
    if (this.chatVisible) {
      this.closeChat();
    } else {
      this.close();
    }
  };

  /** True while [target] is a text input belonging to the Formcycle designer (never the find bar). */
  private typingInFormDesigner(target: HTMLElement | null): boolean {
    if (!target || (target.tagName !== "INPUT" && target.tagName !== "TEXTAREA"))
      return target?.isContentEditable === true;
    // The find bar's own input closes via its (keydown.escape); Escape anywhere else in the
    // review dialog should close the find bar, not the assistant dialog.
    return target.closest(".cb-ai-code-findbar") == null;
  }

  /** Ctrl+F / Strg+F (and F3 / Shift+F3 / Ctrl+G) inside the local-element review code panel. */
  private readonly localElementFindKeyHandler = (event: KeyboardEvent): void => {
    const findable =
      this.localElementReview !== null &&
      this.localElementCodeEdit.trim().length > 0 &&
      this.localElementFindOpen === false;
    // Ctrl+F / Strg+F: open the find bar and focus it (suppressing the native browser find).
    if (findable && (event.ctrlKey || event.metaKey) && !event.altKey && event.key.toLowerCase() === "f") {
      event.preventDefault();
      this.openLocalElementFind();
      return;
    }
    // Only act on find-navigation keys while the find bar is open.
    if (!this.localElementFindOpen) return;
    const target = event.target as HTMLElement | null;
    // Only route F3 / Ctrl+G when focus is inside the code panel (so the app-wide shortcuts keep
    // working everywhere else).
    if (!target?.closest(".cb-ai-code-panel")) return;
    if (event.key === "F3") {
      // F3 = next, Shift+F3 = previous (mirrors the browser find).
      event.preventDefault();
      if (event.shiftKey) this.findLocalElementPrev();
      else this.findLocalElementNext();
      return;
    }
    if (event.key.toLowerCase() === "g" && (event.ctrlKey || event.metaKey)) {
      event.preventDefault();
      if (event.shiftKey) this.findLocalElementPrev();
      else this.findLocalElementNext();
      return;
    }
  };

  /** ALT+A+S hotkey (speech): open the assistant and start voice input when speech is available. */
  private readonly speechHandler = (): void => {
    this.open();
    this.focusPrompt();
    this.startSpeechWhenReady();
  };

  /**
   * "Form History" / "Workflow History" config-panel buttons: fetch the deterministic history report
   * from the backend (`X-Action: HistoryReport`, no AI) and open the MAXIMIZED graph. The two
   * buttons both dispatch `codbi:history:open`; `event.detail.kind` selects which side we render —
   * `"form"` shows the structure diagram, `"workflow"` the workflow graph.
   */
  private readonly historyOpenHandler = (event: Event): void => {
    const kind =
      (event as CustomEvent<{ kind?: "form" | "workflow" }>).detail?.kind === "workflow" ? "workflow" : "form";
    const formKey = getCurrentFormKey();
    // Building the history graph report is slow, so reuse the page-reload banner as a transient
    // "please wait" indicator while the AJAX round-trip is in flight (hidden again in the callbacks).
    const lang = (document.documentElement.lang || navigator.language || "de").toLowerCase();
    const loadingText =
      kind === "workflow"
        ? lang.startsWith("en")
          ? "Loading the workflow graph…"
          : lang.startsWith("it")
            ? "Caricamento del grafico del flusso di lavoro…"
            : "Der Workflow-Graph wird geladen…"
        : lang.startsWith("en")
          ? "Loading the form history graph…"
          : lang.startsWith("it")
            ? "Caricamento del grafico della cronologia del modulo…"
            : "Der Formular-Verlaufsgraph wird geladen…";
    AiAssistant.showReloadOverlay(loadingText);
    // `limit=20` (the builder's cap) so EVERY stored save backup / version is included — the
    // "complete changes stored" view. `scope` merely pre-selects the graph side on the report.
    getJQuery().ajax({
      url: `${this.baseUrl}plugin?name=CodBi_AICodBiAssistant`,
      type: "POST",
      headers: { "X-Action": "HistoryReport" },
      data: {
        scope: kind,
        limit: "20",
        ...(formKey ? { formKey } : {}),
      },
      dataType: "json",
      success: (response: unknown) => {
        AiAssistant.hideReloadOverlay();
        const r = response as Record<string, unknown> | null;
        if (!r || typeof r !== "object" || "error" in r) {
          console.warn("[CodBi][history] HistoryReport failed", r);
          return;
        }
        this.openHistoryGraph(r as unknown as HistoryReport, kind);
      },
      error: (xhr: unknown, status: string, err: string) => {
        AiAssistant.hideReloadOverlay();
        console.warn("[CodBi][history] HistoryReport request failed", { status, err });
      },
    });
  };

  /**
   * "Matomo statistics" config-panel button: fetch the per-form Matomo dashboard data from the
   * backend (`X-Action: MatomoDashboard`, no AI) and open the chat popup with the Chart.js charts
   * for the CURRENTLY edited form. The button dispatches `codbi:matomo:open` (CodbiSwitchEditor.ts);
   * the backend scopes the query strictly to the current form via its title.
   */
  /**
   * "Matomo statistics" config-panel button: fetch the per-form Matomo dashboard data from the
   * backend (`X-Action: MatomoDashboard`, no AI) and open the DEDICATED dashboard dialog (NOT the
   * form-assistant chat) for the CURRENTLY edited form. The button dispatches `codbi:matomo:open`
   * (CodbiSwitchEditor.ts); the backend scopes the query strictly to the current form via its title
   * and never exposes other forms' data. The dashboard defaults to the current month and lets the
   * user pick other periods / a custom date range.
   */
  private readonly matomoOpenHandler = (): void => {
    console.info("[CodBi][matomo] DIAG open handler fired", {
      dashboardVisible: this.dashboardVisible,
      dashboardClosing: this.dashboardClosing,
    });
    // DIAG-FIX: if dashboardVisible lingered true but the dialog was already unmounted from the DOM
    // (e.g. a close committed via the mask/ESC path without the 250 ms timer resetting the flag), a
    // re-click would silently no-op ("Matomo-Statistik works only once"). Reset the stale flag and
    // reopen on the next CD tick so PrimeNG sees a true false→true transition and re-fires onShow.
    if (this.dashboardVisible && !document.querySelector(".cb-matomo-dialog")) {
      console.info("[CodBi][matomo] DIAG stale visible flag, resetting + reopen next tick");
      this.dashboardVisible = false;
      this.dashboardClosing = false;
      this.cdr.markForCheck();
      window.setTimeout(() => this.matomoOpenHandler(), 0);
      return;
    }
    if (this.dashboardVisible) {
      // Already open — do not reset the period or throw away the cached parts, just resume the
      // still-missing data (e.g. after an abort) if any.
      this.dashboardAborted = false;
      this.fetchDashboardData();
      return;
    }
    // Each open starts with the current month, matching the reference dashboard's default view.
    this.dashboardPeriod = "month";
    this.dashboardDate = `${this.currentMonthStartIso()}`;
    this.dashboardDateTo = `${this.todayIso()}`;
    this.dashboardAborted = false;
    this.fetchDashboardData();
  };

  // #region Matomo per-field stats badges (designer overlay bridge)
  /** Badge severity thresholds for the per-field Matomo badges (fetched once via X-Action: Status). */
  private matomoFieldThresholds: { usage: number[]; dwell: number[]; corrections: number[] } | null = null;
  /** Whether [matomoFieldThresholds] was already fetched. */
  private matomoFieldThresholdsFetched = false;

  /** Config-panel "show Matomo field stats" switch (CodbiSwitchEditor.ts) was flipped. */
  private readonly matomoFieldStatsToggleHandler = (event: Event): void => {
    const enabled = (event as CustomEvent<{ enabled?: boolean }>).detail?.enabled;
    if (enabled === false) {
      // Clear the overlay immediately when the switch is turned off.
      this.publishMatomoFieldStats(null);
      return;
    }
    void this.loadMatomoFieldStats();
  };

  /** The designer overlay asks for the field stats on load (switch persisted ON). */
  private readonly matomoFieldStatsRequestHandler = (): void => {
    void this.loadMatomoFieldStats();
  };

  /**
   * Loads (or REUSES) the current form's Matomo field analytics for the current month and pushes it —
   * together with the severity thresholds — to the designer overlay so it can paint the per-element
   * badges. When the dashboard dialog already fetched the "fields" part for the current month frame,
   * that data is reused instead of querying Matomo again.
   */
  private async loadMatomoFieldStats(): Promise<void> {
    if (!this.matomoFieldThresholdsFetched) {
      await this.fetchMatomoFieldThresholds();
    }
    const existing = this.dashboardData?.["fieldAnalytics"] as Record<string, unknown> | undefined;
    if (existing && this.dashboardQueried) {
      this.publishMatomoFieldStats(existing);
      return;
    }
    const formKey = getCurrentFormKey();
    if (!formKey) {
      this.publishMatomoFieldStats(null);
      return;
    }
    getJQuery().ajax({
      url: `${this.baseUrl}plugin?name=CodBi_AICodBiAssistant`,
      type: "POST",
      headers: { "X-Action": "MatomoDashboard" },
      data: { formKey, period: "month", part: "fields" },
      dataType: "json",
      success: (response: unknown) => {
        const r = response as Record<string, unknown> | null;
        const stats = (r?.["matomoStats"] as Record<string, unknown> | null | undefined) ?? null;
        const fieldAnalytics = (stats?.["fieldAnalytics"] as Record<string, unknown> | undefined) ?? null;
        if (fieldAnalytics && this.dashboardData) {
          this.dashboardData["fieldAnalytics"] = fieldAnalytics;
        }
        this.publishMatomoFieldStats(fieldAnalytics);
      },
      error: () => this.publishMatomoFieldStats(null),
    });
  }

  /** Fetches the badge severity thresholds once (X-Action: Status). Best effort. */
  private fetchMatomoFieldThresholds(): Promise<void> {
    return new Promise<void>((resolve) => {
      if (this.matomoFieldThresholdsFetched) {
        resolve();
        return;
      }
      getJQuery().ajax({
        url: `${this.baseUrl}plugin?name=CodBi_AICodBiAssistant`,
        type: "GET",
        headers: { "X-Action": "Status" },
        dataType: "json",
        success: (response: unknown) => {
          const t = (response as Record<string, unknown> | null)?.["matomoFieldThresholds"] as
            | Record<string, unknown>
            | undefined;
          const arr = (v: unknown, d: number[]): number[] => {
            const a = Array.isArray(v) ? v.map((x) => Number(x)).filter((x) => Number.isFinite(x)) : [];
            return a.length >= 2 ? a : d;
          };
          this.matomoFieldThresholds = {
            usage: arr(t?.["usage"], [5, 15, 30]),
            dwell: arr(t?.["dwell"], [10, 20, 30]),
            corrections: arr(t?.["corrections"], [1, 3, 10]),
          };
          this.matomoFieldThresholdsFetched = true;
          resolve();
        },
        error: () => resolve(),
      });
    });
  }

  /** Pushes the field analytics (or `null` to clear) plus thresholds to the designer overlay. */
  private publishMatomoFieldStats(fieldAnalytics: Record<string, unknown> | null): void {
    try {
      document.dispatchEvent(
        new CustomEvent("codbi:matomo:fieldstats:update", {
          detail: { fieldAnalytics, thresholds: this.matomoFieldThresholds },
        }),
      );
    } catch {
      /* ignore */
    }
  }
  // #endregion Matomo per-field stats badges

  /** Resolves to today's ISO date (`YYYY-MM-DD`). */
  private todayIso(): string {
    const d = new Date();
    const mm = `${d.getMonth() + 1}`.padStart(2, "0");
    const dd = `${d.getDate()}`.padStart(2, "0");
    return `${d.getFullYear()}-${mm}-${dd}`;
  }

  /** Resolves to the first day of the current month as an ISO date. */
  private currentMonthStartIso(): string {
    const d = new Date();
    const mm = `${d.getMonth() + 1}`.padStart(2, "0");
    return `${d.getFullYear()}-${mm}-01`;
  }

  /**
   * Fetches the per-form Matomo dashboard data for the currently selected period/date frame and
   * opens (or refreshes) the dashboard dialog. Period defaults to "month" (current month).
   *
   * The dashboard loads its three sections (trend / kpis / fields) as independent, in-parallel
   * requests (backend `part` param). Only the sections that are NOT yet cached for this
   * period/date frame are requested, so after the user aborts a slow load the already-received
   * parts are kept and the next open fetches just the still-missing parts.
   */
  private fetchDashboardData(): void {
    const formKey = getCurrentFormKey();
    const period = this.dashboardPeriod;
    const date = this.dashboardDate || "";
    const dateTo = this.dashboardDateTo || "";
    const cacheKey = `${formKey ?? ""}|${period}|${date}|${dateTo}`;
    this.dashboardVisible = true;
    this.cdr.markForCheck();
    console.info("[CodBi][matomo] DIAG fetchDashboardData (dashboardVisible=true)", {
      cacheKey,
      hadData: this.dashboardData !== null,
    });

    const cached = this.dashboardPartsCache.get(cacheKey) ?? new Set<string>();
    const base: Record<string, unknown> = {
      formKey: formKey ?? "",
      period,
      ...(date ? { date } : {}),
      ...(dateTo ? { dateTo } : {}),
    };
    const requested: string[] = [];
    const request = (part: "trend" | "kpis" | "fields"): void => {
      if (cached.has(part)) return;
      requested.push(part);
      // Guard against a re-open/double-click while this same part is still in flight: abort the
      // stale request so we never stack duplicate identical queries.
      const previous = this.dashboardInflight.get(part);
      if (previous) {
        try {
          previous.abort("abort");
        } catch {
          /* already settled */
        }
        this.dashboardInflight.delete(part);
      }
      const req = getJQuery().ajax({
        url: `${this.baseUrl}plugin?name=CodBi_AICodBiAssistant`,
        type: "POST",
        headers: { "X-Action": "MatomoDashboard" },
        data: { ...base, part },
        dataType: "json",
        context: { part },
        success: (response: unknown) => {
          this.dashboardInflight.delete(part);
          if (this.dashboardAborted) {
            // The user pressed Abort while this request was still in flight: the request already
            // arrived, so we still keep its data — but the UI has already returned to a partially
            // rendered dashboard and we must not flip it back to loading / trigger another render.
            this.recordDashboardPart(part, response, cacheKey, cached, period, date, dateTo, true);
            return;
          }
          this.recordDashboardPart(part, response, cacheKey, cached, period, date, dateTo, false);
        },
        error: (_xhr: unknown, status: string, err: string) => {
          this.dashboardInflight.delete(part);
          if (status === "abort") {
            // Aborted by the user: keep whatever parts already arrived, do NOT flag a failure.
            return;
          }
          console.warn("[CodBi][matomo] MatomoDashboard part failed", part, { status, err });
          // A failed part must stay missing so the next open re-tries it — it is intentionally NOT
          // added to [cached], so a later open resumes it automatically.
        },
      });
      this.dashboardInflight.set(part, req);
    };

    ["trend", "kpis", "fields"].forEach((p) => request(p as "trend" | "kpis" | "fields"));

    if (requested.length === 0) {
      // Everything already cached for this frame — just render from the retained data.
      this.dashboardLoading = false;
      this.dashboardAborted = false;
      this.cdr.markForCheck();
      requestAnimationFrame(() => this.renderDashboardCharts());
      return;
    }

    this.dashboardLoading = true;
    this.cdr.markForCheck();
  }

  /** Merges a successfully returned dashboard part into [dashboardData] and renders the charts. */
  private recordDashboardPart(
    part: "trend" | "kpis" | "fields",
    response: unknown,
    cacheKey: string,
    cached: Set<string>,
    period: string,
    date: string,
    dateTo: string,
    aborted: boolean,
  ): void {
    const r = response as Record<string, unknown> | null;
    if (r && typeof r === "object" && !("error" in r)) {
      const stats = (r["matomoStats"] as Record<string, unknown> | null | undefined) ?? null;
      if (stats) {
        if (this.dashboardData === null) this.dashboardData = {};
        // Merge only this part's keys so earlier parts are preserved.
        if (part === "trend") {
          this.dashboardData["dailyTrend"] = stats["dailyTrend"];
          this.dashboardData["totals"] = stats["totals"];
          this.dashboardData["thisFormFound"] = stats["thisFormFound"];
        } else if (part === "kpis") {
          this.dashboardData["kpis"] = stats["kpis"];
        } else if (part === "fields") {
          this.dashboardData["fieldAnalytics"] = stats["fieldAnalytics"];
        }
        // The first part to arrive also carries the form title / period label.
        if (this.dashboardFormTitle === "" || this.dashboardData["periodLabel"] === undefined) {
          this.dashboardFormTitle = (r["formTitle"] as string) || this.dashboardFormTitle;
          this.dashboardData["periodLabel"] = (stats["periodLabel"] as string) || this.dashboardData["periodLabel"];
        }
        cached.add(part);
        this.dashboardPartsCache.set(cacheKey, cached);
      }
    }

    const anyStillInflight = this.dashboardInflight.size > 0;
    this.dashboardLoading = anyStillInflight;
    if (this.dashboardData !== null) {
      this.dashboardTrendChartId = `cb-matomo-trend-${Date.now()}-${++this.dashboardChartSeq}`;
      this.dashboardFieldsChartId = `cb-matomo-fields-${Date.now()}-${++this.dashboardChartSeq}`;
      this.dashboardTimingsChartId = `cb-matomo-timings-${Date.now()}-${++this.dashboardChartSeq}`;
    }
    this.dashboardQueried = `${period}|${date}|${dateTo}`;
    // The per-field analytics just arrived: push them to the designer overlay so the "show Matomo
    // field stats" badges can reuse this data without querying Matomo again.
    if (part === "fields" && this.dashboardData) {
      this.publishMatomoFieldStats(
        (this.dashboardData["fieldAnalytics"] as Record<string, unknown> | undefined) ?? null,
      );
    }
    this.cdr.markForCheck();
    // Re-render whatever exists (charts for the parts that already arrived). When [aborted] the
    // user already sees a partial dashboard — rendering again is harmless and keeps it consistent.
    requestAnimationFrame(() => this.renderDashboardCharts());
    if (aborted) this.dashboardLoading = false;
  }

  /**
   * Aborts all in-flight dashboard part requests. Already-received parts are kept (not thrown
   * away) and are NOT re-fetched on the next open; only the still-missing parts are requested then.
   */
  abortDashboardLoad(): void {
    this.dashboardAborted = true;
    this.dashboardLoading = false;
    for (const req of this.dashboardInflight.values()) {
      try {
        req.abort("abort");
      } catch {
        /* already settled */
      }
    }
    this.dashboardInflight.clear();
    this.cdr.markForCheck();
    if (this.dashboardData !== null) {
      requestAnimationFrame(() => this.renderDashboardCharts());
    }
  }

  /** Resumes a previously aborted dashboard load — requests only the still-missing parts. */
  resumeDashboardLoad(): void {
    this.dashboardAborted = false;
    this.fetchDashboardData();
  }

  /**
   * True for ~0.25s while the dashboard dialog plays its shrink/fade-out animation before the
   * PrimeNG mask + dialog are unmounted, so the designer becomes usable again immediately.
   * (Non-private because the template reads it for the `--closing` CSS classes.)
   */
  dashboardClosing = false;

  /** Closes the dashboard dialog and destroys its charts. The dialog is now MOUNTED/UNMOUNTED via
   *  `@if (dashboardVisible)` with a fixed PrimeNG `[visible]="true"`, so closing is instant — there
   *  is no PrimeNG [visible]-close animation to wait for, and the @if removal tears the mask down
   *  with the dialog. Any residual PrimeNG masks are swept so the next "Matomo-Statistiken" open
   *  reliably recreates the dialog (fixing "opens only once"). */
  closeMatomoDashboard(): void {
    if (!this.dashboardVisible) return;
    console.info("[CodBi][matomo] DIAG closeMatomoDashboard", {
      wasVisible: this.dashboardVisible,
    });
    this.dashboardVisible = false;
    this.closeDashboardGraph();
    this.destroyDashboardCharts();
    // Remove any residual PrimeNG mask / graph mask so nothing intercepts pointer events in the
    // designer afterwards and the next open can mount the dialog afresh.
    this.sweepDashboardMasks();
    this.cdr.markForCheck();
  }

  /** Removes any residual PrimeNG mask elements so the designer is fully usable after a close. */
  private sweepDashboardMasks(): void {
    document
      .querySelectorAll<HTMLElement>(
        ".cb-matomo-mask, .cb-matomo-graph-mask, body > .p-dialog-mask, body > .p-dialog-mask-scrollblocker",
      )
      .forEach((el) => {
        try {
          el.remove();
        } catch {
          /* ignore */
        }
      });
  }

  /** Keeps [visible] in sync when the dialog mask is clicked / ESC pressed. */
  onDashboardVisibleChange(visible: boolean): void {
    console.info("[CodBi][matomo] DIAG dashboard visibleChange", { visible });
    if (!visible) this.closeMatomoDashboard();
  }

  /** Re-fetches the dashboard data ("Aktualisieren"). Drops the cached part set for the CURRENT
   *  frame (and any in-flight requests) so the data is actually queried again — otherwise the button
   *  appeared to do nothing, because all parts were already cached and `fetchDashboardData` merely
   *  re-rendered the retained data. */
  reloadDashboard(): void {
    this.dashboardAborted = false;
    const formKey = getCurrentFormKey();
    const cacheKey = `${formKey ?? ""}|${this.dashboardPeriod}|${this.dashboardDate || ""}|${this.dashboardDateTo || ""}`;
    this.dashboardPartsCache.delete(cacheKey);
    for (const req of this.dashboardInflight.values()) {
      try {
        req.abort("abort");
      } catch {
        /* already settled */
      }
    }
    this.dashboardInflight.clear();
    this.dashboardQueried = null;
    this.fetchDashboardData();
  }

  /**
   * Called when the period preset or the custom range changes. The period frame changed, so the
   * previously cached parts no longer apply and must be re-requested.
   */
  onDashboardPeriodChange(): void {
    this.dashboardAborted = false;
    this.dashboardData = null;
    this.dashboardQueried = null;
    // The period frame changed: abort any still-in-flight requests (they belong to the previous
    // frame) so their late callbacks cannot overlay the new frame's data or part-cache.
    for (const req of this.dashboardInflight.values()) {
      try {
        req.abort("abort");
      } catch {
        /* already settled */
      }
    }
    this.dashboardInflight.clear();
    this.fetchDashboardData();
  }

  /** Opens the "Feld-Analyse" perspective — simply scrolls to the field-analysis section. */
  focusDashboardFields(): void {
    const id = "cb-matomo-field-analysis";
    requestAnimationFrame(() => {
      document.getElementById(id)?.scrollIntoView({ behavior: "smooth", block: "start" });
    });
  }

  /** Human-readable label for the currently selected period (used in the header/summary). */
  get dashboardPeriodLabel(): string {
    const lang = (document.documentElement.lang || navigator.language || "de").toLowerCase();
    const de = lang !== "en" && lang !== "it" && lang !== "nl";
    const rel = AiAssistant.describeRelativePeriod(this.dashboardPeriod, de);
    if (rel) return rel;
    switch (this.dashboardPeriod) {
      case "day":
        return de ? "Heute" : "Today";
      case "yesterday":
        return de ? "Gestern" : "Yesterday";
      case "week":
        return de ? "Letzte 7 Tage" : "Last 7 days";
      case "last_week":
        return de ? "Vorherige Woche" : "Previous week";
      case "month":
        return de ? "Aktueller Monat" : "Current month";
      case "last_month":
        return de ? "Letzter Monat" : "Previous month";
      case "year":
        return de ? "Dieses Jahr" : "This year";
      case "range":
        return de ? "Benutzerdefinierter Zeitraum" : "Custom date range";
      default:
        return de ? "Aktueller Monat" : "Current month";
    }
  }

  /** Localizes a relative "last_days:14" style period into a human string ("Letzte 14 Tage"). */
  private static describeRelativePeriod(period: string, de: boolean): string | null {
    const idx = period.indexOf(":");
    if (idx <= 0) return null;
    const kind = period.substring(0, idx);
    const n = Number(period.substring(idx + 1));
    if (!Number.isFinite(n) || n < 1) return null;
    if (de) {
      switch (kind) {
        case "last_days":
          return `Letzte ${n} Tage`;
        case "last_weeks":
          return `Letzte ${n} Wochen`;
        case "last_months":
          return `Letzte ${n} Monate`;
        case "last_years":
          return n === 1 ? "Letztes Jahr" : `Letzte ${n} Jahre`;
      }
    } else {
      switch (kind) {
        case "last_days":
          return `Last ${n} days`;
        case "last_weeks":
          return n === 1 ? "Last week" : `Last ${n} weeks`;
        case "last_months":
          return n === 1 ? "Last month" : `Last ${n} months`;
        case "last_years":
          return n === 1 ? "Last year" : `Last ${n} years`;
      }
    }
    return null;
  }

  // ---- KPIs -----------------------------------------------------------------------------------

  /** The dashboard KPIs from the backend response (or a fallback derived from totals). */
  private dashboardKpis(): Record<string, unknown> {
    const kpis = this.dashboardData?.["kpis"] as Record<string, unknown> | null | undefined;
    if (kpis && typeof kpis === "object") return kpis;
    return {};
  }

  /** Total page views (hits) of the current form in the selected period. */
  get dashboardTotalHits(): number {
    const k = this.dashboardKpis();
    const v = this.num(k["nb_hits"]);
    if (v > 0) return v;
    // Fallback: sum the daily trend when the KPI row is absent.
    const trend = this.dashboardData?.["dailyTrend"] as Array<Record<string, unknown>> | null | undefined;
    if (Array.isArray(trend)) {
      return trend.reduce((sum, d) => sum + this.num(d["nb_hits"]), 0);
    }
    return 0;
  }

  /** Unique visits of the current form in the selected period. */
  get dashboardTotalVisits(): number {
    const k = this.dashboardKpis();
    const v = this.num(k["nb_visits"]);
    if (v > 0) return v;
    const trend = this.dashboardData?.["dailyTrend"] as Array<Record<string, unknown>> | null | undefined;
    if (Array.isArray(trend)) {
      return trend.reduce((sum, d) => sum + this.num(d["nb_visits"]), 0);
    }
    return 0;
  }

  /** Average success (conversion) rate in percent (best-effort). */
  get dashboardSuccessRate(): number {
    const k = this.dashboardKpis();
    const v = this.num(k["success_rate"]);
    return v > 0 ? v : 0;
  }

  /** Average page load time in seconds (best-effort). */
  get dashboardAvgLoadSeconds(): number {
    const k = this.dashboardKpis();
    const v = this.num(k["avg_page_load_time_seconds"]);
    return v;
  }

  /** Average time on page in seconds (best-effort). */
  get dashboardAvgTimeOnPageSeconds(): number {
    const k = this.dashboardKpis();
    const v = this.num(k["avg_time_on_page_seconds"]);
    return v;
  }

  /** Bounce rate in percent (best-effort). */
  get dashboardBounceRate(): number {
    const k = this.dashboardKpis();
    return this.num(k["bounce_rate"]);
  }

  /** Formats a number with a thousands separator and a fixed number of decimals. */
  fmtNumber(value: number, decimals = 0): string {
    if (!Number.isFinite(value)) return "0";
    return value.toLocaleString(undefined, {
      minimumFractionDigits: decimals,
      maximumFractionDigits: decimals,
    });
  }

  // ---- Charts ---------------------------------------------------------------------------------

  /** Destroys every cached dashboard chart (including the separate full-screen popup chart, so a
   *  refresh while the popup is open can never leave a stale instance behind). */
  private destroyDashboardCharts(): void {
    for (const chart of this.dashboardCharts.values()) chart.destroy();
    this.dashboardCharts.clear();
    this.destroyDashboardGraphChart();
  }

  /** Renders (or re-renders) the dashboard charts from the current data. Guards against canvases
   *  not yet in the DOM by retrying briefly after the dialog's open animation. */
  private renderDashboardCharts(attempt = 0): void {
    this.destroyDashboardCharts();
    const trend = (this.dashboardData?.["dailyTrend"] as Array<Record<string, unknown>> | null | undefined) ?? [];
    const fieldAnalytics = this.dashboardData?.["fieldAnalytics"] as Record<string, unknown> | null | undefined;
    const mostUsed = Array.isArray(fieldAnalytics?.["mostUsedFields"])
      ? (fieldAnalytics!["mostUsedFields"] as Array<Record<string, unknown>>)
      : [];
    const timings = Array.isArray(fieldAnalytics?.["fieldTimings"])
      ? (fieldAnalytics!["fieldTimings"] as Array<Record<string, unknown>>)
      : [];

    let pending = 0;
    if (this.dashboardTrendChartId) {
      const canvas = document.getElementById(this.dashboardTrendChartId) as HTMLCanvasElement | null;
      const chart = canvas ? this.buildDashboardTrendChart(canvas, trend) : null;
      if (chart) this.dashboardCharts.set(this.dashboardTrendChartId, chart);
      else pending++;
    }
    if (this.dashboardFieldsChartId) {
      const canvas = document.getElementById(this.dashboardFieldsChartId) as HTMLCanvasElement | null;
      const chart = canvas ? this.buildDashboardFieldsChart(canvas, mostUsed) : null;
      if (chart) this.dashboardCharts.set(this.dashboardFieldsChartId, chart);
      else pending++;
    }
    if (this.dashboardTimingsChartId) {
      const canvas = document.getElementById(this.dashboardTimingsChartId) as HTMLCanvasElement | null;
      const chart = canvas ? this.buildDashboardTimingsChart(canvas, timings) : null;
      if (chart) this.dashboardCharts.set(this.dashboardTimingsChartId, chart);
      else pending++;
    }
    if (pending > 0 && attempt < 15) setTimeout(() => this.renderDashboardCharts(attempt + 1), 100);
  }

  /** Line chart of the current form's daily page views (animated on load). */
  private buildDashboardTrendChart(canvas: HTMLCanvasElement, trend: Array<Record<string, unknown>>): Chart | null {
    if (!trend || trend.length === 0) return null;
    const labels = trend.map((t) => {
      const iso = String(t["date"] ?? "");
      const parts = iso.split("-");
      return parts.length === 3 ? `${parts[2]}.${parts[1]}.` : iso;
    });
    const hits = trend.map((t) => this.num(t["nb_hits"]));
    const visits = trend.map((t) => this.num(t["nb_visits"]));
    const config = {
      type: "line",
      data: {
        labels,
        datasets: [
          {
            label: this.mt("Aufrufe", "Views", "Visualizzazioni", "Weergaven"),
            data: hits,
            borderColor: "#39D088",
            backgroundColor: "rgba(57, 208, 136, 0.15)",
            tension: 0.3,
            fill: true,
            pointRadius: 3,
          },
          {
            label: this.mt("Besucher", "Visitors", "Visitatori", "Bezoekers"),
            data: visits,
            borderColor: "#17BAFF",
            backgroundColor: "rgba(23, 186, 255, 0.1)",
            tension: 0.3,
            fill: true,
            pointRadius: 3,
          },
        ],
      },
      options: {
        responsive: true,
        maintainAspectRatio: false,
        animation: { duration: 800, easing: "easeOutQuart" },
        plugins: { legend: { position: "bottom", labels: { color: "#e2e8f0" } } },
        scales: {
          x: { ticks: { color: "#f1f5f9" } },
          y: { beginAtZero: true, ticks: { color: "#f1f5f9", precision: 0 } },
        },
      },
    } as unknown as ChartConfiguration;
    return new Chart(canvas, config);
  }

  /** Doughnut chart of the most used fields of the current form. */
  private buildDashboardFieldsChart(canvas: HTMLCanvasElement, rows: Array<Record<string, unknown>>): Chart | null {
    if (!rows || rows.length === 0) return null;
    const palette = ["#39D088", "#17BAFF", "#FFBB38", "#FF6B6B", "#BA84FF", "#49D1E3", "#FC5100"];
    const labels = rows.map((r) => String(r["label"] ?? r["name"] ?? "?"));
    // Use an EXPLICIT usage metric column instead of "first numeric" (which could pick a timing or
    // id column and produce nonsensical segment sizes).
    const values = rows.map((r) => this.matomoMetric(r, AiAssistant.USAGE_METRIC_KEYS));
    const config = {
      type: "doughnut",
      data: {
        labels,
        datasets: [
          {
            data: values,
            // Each segment keeps its own distinct base colour (taken from the palette) so the
            // parts remain distinguishable, while the fill still fades from a lighter tint towards
            // the base colour via a radial gradient from the ring's inner to outer edge.
            backgroundColor: (context: never): unknown => {
              const crt = (context as { chart: Chart }).chart;
              const dataIndex = (context as { dataIndex?: number }).dataIndex ?? 0;
              const base = palette[dataIndex % palette.length] ?? palette[0];
              const area = crt.chartArea;
              if (!area || !crt.ctx) return base;
              const cx = (area.left + area.right) / 2;
              const cy = (area.top + area.bottom) / 2;
              const outerR = Math.min(area.right - area.left, area.bottom - area.top) / 2;
              const innerR = outerR * 0.38; // cutout "62%" leaves the ring's inner radius at 38%
              if (!(outerR > 0) || !(innerR >= 0)) return base;
              const g = crt.ctx.createRadialGradient(cx, cy, innerR, cx, cy, outerR);
              g.addColorStop(0, AiAssistant.lighten(base, 0.7));
              g.addColorStop(1, base);
              return g;
            },
            borderWidth: 1,
          },
        ],
      },
      options: {
        responsive: true,
        maintainAspectRatio: false,
        cutout: "62%",
        animation: { animateRotate: true, duration: 900, easing: "easeOutQuart" },
        plugins: { legend: { position: "bottom", labels: { boxWidth: 12, color: "#e2e8f0" } } },
      },
    } as unknown as ChartConfiguration;
    return new Chart(canvas, config);
  }

  /** Horizontal bar chart of the average time users spend per field (hesitation). */
  private buildDashboardTimingsChart(canvas: HTMLCanvasElement, rows: Array<Record<string, unknown>>): Chart | null {
    if (!rows || rows.length === 0) return null;
    const labels = rows.map((r) => String(r["label"] ?? r["name"] ?? "?"));
    // Use the explicit `time` column (NOT "first numeric", which could pick `nb_visits`/an id) and
    // normalise a millisecond dataset to seconds so the bars show sane "Verweildauer" values.
    const scale = this.matomoDwellScale(rows);
    const values = rows.map((r) => this.matomoDwellRaw(r) * scale);
    const config = {
      type: "bar",
      data: {
        labels,
        datasets: [
          {
            label: this.mt("Zeit (s)", "Time (s)", "Tempo (s)", "Tijd (s)"),
            data: values,
            // Left-to-right gradient per bar, matching `.cb-matomo-list-bar-fill` on the
            // (horizontal) "Verweildauer" bars. Falls back to a plain orange fill while Chart.js
            // has not yet laid the bar out (no element geometry / no drawing context), so the bars
            // are never left empty.
            backgroundColor: (context: never): unknown => {
              const chart = (context as { chart: Chart }).chart;
              const el = (context as { element?: { x?: number; width?: number } }).element;
              if (!chart.ctx || !el || typeof el.x !== "number" || typeof el.width !== "number" || !(el.width > 0)) {
                return "#ffbb38";
              }
              const g = chart.ctx.createLinearGradient(el.x, 0, el.x + el.width, 0);
              g.addColorStop(0, "#ffbb38");
              g.addColorStop(1, "#ff8a3d");
              return g;
            },
            borderRadius: 4,
            borderSkipped: false,
            maxBarThickness: 22,
          },
        ],
      },
      options: {
        responsive: true,
        maintainAspectRatio: false,
        indexAxis: "y",
        animation: { duration: 800, easing: "easeOutQuart" },
        plugins: {
          legend: { display: false },
          // Tooltips show the same seconds/minutes formatting as the value axis.
          tooltip: {
            callbacks: {
              label: (ctx: { raw?: unknown }) => this.matomoDwellLabel(this.num(ctx?.raw)),
            },
          },
        },
        scales: {
          // White ticks so the field labels (left of the bars) and the value axis are readable
          // on the dark dialog surface. The value axis (seconds) is relabelled to minutes once a
          // value reaches 60 s, matching the badges.
          x: {
            beginAtZero: true,
            ticks: {
              color: "#f1f5f9",
              callback: (value: string | number) => this.matomoDwellLabel(this.num(value)),
            },
          },
          y: { ticks: { color: "#f1f5f9" } },
        },
      },
    } as unknown as ChartConfiguration;
    return new Chart(canvas, config);
  }

  /** Known column keys that carry the actual correction count of a field row. The first present key
   *  wins; Matomo's `FormAnalytics.getFieldCorrections` may expose the count under any of these. */
  private static readonly CORRECTION_METRIC_KEYS = [
    "nb_corrections",
    "corrections",
    "nb_edits",
    "edits",
    "nb_changes",
    "count",
    "total",
    "nb_hits",
    "hits",
  ];

  /** Non-metric keys that are never treated as a correction count when scanning a row. */
  private static readonly CORRECTION_SKIP_KEYS = new Set(["label", "name", "rank", "idsiteform", "siteId", "title"]);

  /** Preferred metric columns for the "most used fields" (usage) statistic, most specific first. */
  private static readonly USAGE_METRIC_KEYS = [
    "nb_visits",
    "nb_hits",
    "hits",
    "nb_actions",
    "nb_interactions",
    "interactions",
    "nb_form_starters",
    "count",
    "value",
  ];

  /** Preferred metric columns for the field "dwell time" statistic. Matomo returns the average time
   *  under `time`; the other names cover API/plugin variants. */
  private static readonly TIMING_METRIC_KEYS = [
    "time",
    "avg_time",
    "average_time",
    "time_avg",
    "avgtime",
    "duration",
    "time_spent",
    "timespent",
    "avg",
    "value",
  ];

  /** Reads the first present preferred metric column from [keys], else the largest remaining numeric
   *  value (ignoring the meta columns). This keeps a timing/id/count column from masquerading as a
   *  different statistic. */
  private matomoMetric(row: Record<string, unknown>, keys: readonly string[]): number {
    for (const key of keys) {
      if (key in row) {
        const n = this.num(row[key]);
        if (n > 0) return n;
      }
    }
    let max = 0;
    for (const [key, value] of Object.entries(row)) {
      if (AiAssistant.CORRECTION_SKIP_KEYS.has(key)) continue;
      const n = this.num(value);
      if (n > max) max = n;
    }
    return max;
  }

  /** Raw dwell-time metric of one field-timings row. */
  private matomoDwellRaw(row: Record<string, unknown>): number {
    return this.matomoMetric(row, AiAssistant.TIMING_METRIC_KEYS);
  }

  /**
   * Unit factor for a field-timings dataset. Matomo's FormAnalytics returns field time in
   * MILLISECONDS in some versions (the `time` column). An average dwell of many minutes per field is
   * implausible, so when the MEDIAN raw value is large the whole dataset is treated as milliseconds
   * (÷1000); a dataset already in seconds (median small) is left as-is. Computed once per dataset so
   * every bar scales consistently.
   */
  private matomoDwellScale(rows: Array<Record<string, unknown>>): number {
    const values = rows
      .map((r) => this.matomoDwellRaw(r))
      .filter((v) => v > 0)
      .sort((a, b) => a - b);
    if (values.length === 0) return 1;
    const median = values[Math.floor(values.length / 2)];
    return median > 300 ? 1 / 1000 : 1;
  }

  /** Formats a dwell value for display: seconds below 60 s, minutes (one decimal, no trailing `.0`)
   *  at/above 60 s (e.g. `45s`, `1min`, `1.5min`). Matches the badge formatting. */
  private matomoDwellLabel(seconds: number): string {
    if (!Number.isFinite(seconds)) {
      return "0s";
    }
    if (seconds >= 60) {
      const minutes = Math.round((seconds / 60) * 10) / 10;
      return `${minutes}min`;
    }
    return `${Math.round(seconds)}s`;
  }

  /** Lightens a `#rrggbb` colour by mixing it with white by the given factor (`0..1`). Returns the
   *  original colour unchanged if it cannot be parsed. */
  private static lighten(hex: string, factor: number): string {
    const m = /^#?([0-9a-f]{6})$/i.exec(hex.trim());
    if (!m) return hex;
    const n = parseInt(m[1], 16);
    const r = (n >> 16) & 0xff;
    const g = (n >> 8) & 0xff;
    const b = n & 0xff;
    const mix = (c: number): number => Math.round(c + (255 - c) * Math.max(0, Math.min(1, factor)));
    const to2 = (c: number): string => c.toString(16).padStart(2, "0");
    return `#${to2(mix(r))}${to2(mix(g))}${to2(mix(b))}`;
  }

  /** The most-corrected fields list rows for the field-analysis section. */
  dashboardCorrectionsRows(): Array<Record<string, unknown>> {
    const fa = this.dashboardData?.["fieldAnalytics"] as Record<string, unknown> | null | undefined;
    if (!fa || !Array.isArray(fa["fieldCorrections"])) return [];
    return fa["fieldCorrections"] as Array<Record<string, unknown>>;
  }

  /** The numeric correction count of a single field row (best-effort regardless of the JSON column
   *  name). Prefers an explicit correction/count metric; otherwise falls back to the largest
   *  remaining numeric value. Returns 0 when no usable metric is present. */
  dashboardCorrectionCount(row: Record<string, unknown> | undefined): number {
    if (!row) return 0;
    for (const key of AiAssistant.CORRECTION_METRIC_KEYS) {
      if (key in row) {
        const n = this.num(row[key]);
        if (n > 0) return n;
      }
    }
    let max = 0;
    for (const [key, value] of Object.entries(row)) {
      if (AiAssistant.CORRECTION_SKIP_KEYS.has(key)) continue;
      const n = this.num(value);
      if (n > max) max = n;
    }
    return max;
  }

  /** Relative bar width (0-100%) of a corrected-fields row, relative to the max correction count. */
  correctionWidth(index: number): number {
    const rows = this.dashboardCorrectionsRows();
    const row = rows[index];
    if (!row) return 0;
    let max = 1;
    for (const r of rows) {
      const n = this.dashboardCorrectionCount(r);
      if (n > max) max = n;
    }
    const val = this.dashboardCorrectionCount(row);
    return max > 0 ? Math.round((val / max) * 100) : 0;
  }

  /** Numeric extraction shared by the dashboard helpers (handles strings / missing values). */
  private num(value: unknown): number {
    if (typeof value === "number") return Number.isFinite(value) ? value : 0;
    if (typeof value === "string") {
      const n = parseFloat(String(value).replace("%", "").replace(",", "."));
      return Number.isFinite(n) ? n : 0;
    }
    return 0;
  }

  /** Persists the chat conversation and the dialogs' maximized state on ANY page unload, so they
   *  survive a reload that is not routed through the explicit persistPendingChat() calls in the
   *  reload paths (e.g. Formcycle's own publish-reload). Without this, maximizing the dialog and
   *  then reloading the form would reopen the dialog at its pre-maximize size. */
  private readonly beforeUnloadHandler = (): void => {
    this.persistPendingChat();
    this.persistChatSession();
    this.persistMaximized();
    this.persistChatMaximized();
  };

  /** Focuses the prompt textarea once the dialog is visible (dialog opening is async). */
  private focusPrompt(): void {
    const tryFocus = (attempt: number): void => {
      if (!this.visible) return;
      const el = document.querySelector<HTMLElement>(".cb-ai-prompt");
      if (el) {
        el.focus();
        return;
      }
      if (attempt < 20) setTimeout(() => tryFocus(attempt + 1), 100);
    };
    setTimeout(() => tryFocus(0), 200);
  }

  /** Focuses the clarification answer textarea once the "The AI needs some information" popup is
   *  visible (dialog opening is async — retry briefly until it has rendered). */
  private focusClarificationInput(): void {
    const tryFocus = (attempt: number): void => {
      if (!this.clarificationVisible) return;
      const el = document.querySelector<HTMLElement>(".cb-ai-clarification-text");
      if (el) {
        // Focus the answer textarea WITHOUT scrolling it into view. The textarea sits at the very
        // bottom of the popup (below ALL questions), so a plain el.focus() makes the browser scroll
        // the dialog's scroll container (.p-dialog-content) down and the popup opens showing the
        // LAST question instead of the first.
        el.focus({ preventScroll: true });
        // Open the popup scrolled to the TOP so the first question is always visible, even when the
        // question list is taller than the dialog and a previous open left it scrolled down.
        const container = document.querySelector<HTMLElement>(
          `.${AiAssistant.CLARIFICATION_DIALOG_STYLE_CLASS} .p-dialog-content`,
        );
        if (container) container.scrollTop = 0;
        return;
      }
      if (attempt < 20) setTimeout(() => tryFocus(attempt + 1), 100);
    };
    setTimeout(() => tryFocus(0), 200);
  }

  /** Starts speech recognition once the assistant is visible; no-op when speech is unsupported or already recording. */
  private startSpeechWhenReady(): void {
    if (!this.speechSupported) return;
    const tryStart = (attempt: number): void => {
      if (this.visible) {
        if (!this.isSpeechRecording) this.toggleSpeech();
        return;
      }
      if (attempt < 30) setTimeout(() => tryStart(attempt + 1), 100);
    };
    setTimeout(() => tryStart(0), 200);
  }

  /** Remembered dialog position, persisted across reloads so the browser keeps the location. */
  private dialogPosition: DialogPosition | null = loadDialogPosition("codbi-dialog-assistant-position");
  /** localStorage key remembering whether the assistant dialog was maximized (persisted so a dialog
   *  closed while maximized reopens maximized). */
  private static readonly MAXIMIZED_KEY = "codbi-ai-assistant-maximized";
  private static readonly DIALOG_STYLE_CLASS = "cb-ai-assistant-dialog";
  /** CSS class marking the kept-mounted dialog as CLOSED. The dialog is hidden by a stylesheet rule
   *  carrying `!important` (see ai-assistant.scss) in addition to the inline styles, because
   *  PrimeNG re-applies its OWN inline `display:flex` on re-render (inlineStyles.root) — an inline
   *  `display:none` written here can be overwritten, which left the dialog visible after a run that
   *  does NOT reload the page (e.g. a form/widgets-only inference, notably with a maximized dialog). */
  private static readonly DIALOG_HIDDEN_CLASS = "cb-ai-assistant-dialog--hidden";
  /** sessionStorage key caching the loaded AI model list so a re-bootstrapped host (the Angular
   *  custom element is re-created on reopen) does not have to re-fetch it with a 2-3s AJAX call. */
  private static readonly MODELS_CACHE_KEY = "codbi-models-cache";
  /**
   * How long a restored model list is trusted before the Models endpoint is queried again. Kept
   * short so specialists added/toggled on the CodBi AI config page show up in the dropdown without
   * needing a new browser tab (the page persists them immediately, but the list is cached here).
   */
  private static readonly MODELS_CACHE_TTL_MS = 2 * 60_000;
  /** Cleanup for the custom header-drag handlers (re-enabled on every dialog show). */
  private dragCleanup: (() => void) | null = null;
  /** Remembered clarification popup position, persisted across reloads. */
  private clarificationPosition: DialogPosition | null = loadDialogPosition("codbi-dialog-clarification-position");
  private static readonly CLARIFICATION_DIALOG_STYLE_CLASS = "cb-ai-clarification-dialog";
  /** Cleanup for the clarification popup's custom drag handlers (registered on each open). */
  private clarificationDragCleanup: (() => void) | null = null;
  // #region Form chat popup
  /** Popup visibility for the AI chat (answer + continued conversation about the form). */
  chatVisible = false;
  /** The conversation shown in the chat popup (user + assistant messages). */
  chatMessages: Array<ChatMessage> = [];
  /** Live Chart.js instances keyed by their canvas id, so charts can be destroyed when the chat
   *  dialog closes (its DOM — and therefore the canvases — is removed) and re-created on reopen. */
  private readonly chatCharts = new Map<string, Chart>();
  /** Monotonic counter for generating unique chart canvas ids. */
  private chatChartSeq = 0;
  /** Layout caches for the SVG structure/workflow diagrams (keyed by the history report object). */
  private readonly historyTreeLayouts = new WeakMap<HistoryReport, HistoryDiagramLayout>();
  private readonly historyFlowLayouts = new WeakMap<HistoryReport, HistoryDiagramLayout>();
  /** Diagram box metrics shared by the layout and the template. */
  readonly historyDiagramBoxWidth = 170;
  readonly historyDiagramBoxHeight = 30;
  /** Key of the element whose change details are open in the graph (shared by chat + popup). */
  expandedHistoryNode: string | null = null;
  /** Whether the maximized graph popup is open, and the report it shows. */
  historyGraphVisible = false;
  historyGraphData: HistoryReport | null = null;
  /** Which graph kind the popup shall show. Both kinds are laid out next to each other in the chat
   *  card, but expanding one opens a popup with ONLY that graph (the one whose expand button was
   *  clicked), not a duplicate of both. */
  historyGraphKind: "form" | "workflow" | null = null;
  /** Our OWN maximize state — PrimeNG's maximizable depends on an animation lifecycle that does not
   *  run in this embedded context (its `container` stays undefined), so we size the dialog directly. */
  historyGraphMaximized = false;
  /** Selected time-slice cutoff per rendered graph instance, keyed by `${scope}:${kind}`. A `null`
   *  entry means "show everything" (the default, newest state). Setting a cutoff re-filters each
   *  node box so only changes whose `at`/`created.at` fall on or before the cutoff stay marked. */
  private readonly historyTimeSlice = new Map<string, string | null>();

  /** Manual pan offset (px) the user dragged the details popup to, so it can be moved within the
   *  graph. Cleared whenever a (different) node is opened or the popup is closed. */
  private historyDetailPan = { x: 0, y: 0 };
  /** Whether the details popup is currently being dragged by its header. */
  historyDetailDragging = false;
  /** Pointer + pan coordinates captured when the popup drag started. */
  private historyDetailDragStart: { px: number; py: number; x: number; y: number } | null = null;
  /** Whether the "Aktuelle Eigenschaften" block inside the details popup is collapsed. Starts
   *  folded so the popup stays compact; toggled by clicking the block header. */
  historyPropsCollapsed = true;

  // #region Matomo dashboard dialog
  /** Whether the Matomo statistics dashboard dialog is open. */
  dashboardVisible = false;
  /** True while the dashboard data is being fetched from the backend (spinner overlay in dialog). */
  dashboardLoading = false;
  /** The raw `matomoStats` JSON returned by the `X-Action: MatomoDashboard` endpoint. */
  dashboardData: Record<string, unknown> | null = null;
  /** Title of the currently edited form (shown in the dashboard header). */
  dashboardFormTitle = "";
  /** The Matomo period preset currently selected ("month" is the default = current month). */
  dashboardPeriod: string = "month";
  /** Custom range start (ISO `YYYY-MM-DD`), used when [dashboardPeriod] is "range". */
  dashboardDate = "";
  /** Custom range end (ISO `YYYY-MM-DD`), used when [dashboardPeriod] is "range". */
  dashboardDateTo = "";
  /** Cached localized period options, keyed by language so the getter returns a stable array
   *  reference (avoids re-rendering the p-select on every change-detection cycle). */
  private dashboardPeriodOptionsCache: {
    lang: string;
    options: Array<{ label: string; value: string }>;
  } | null = null;

  /** Options for the period selector (a PrimeNG p-select to reliably unfold above the modal). */
  get dashboardPeriodOptions(): Array<{ label: string; value: string }> {
    const lang = this.uiLang;
    if (this.dashboardPeriodOptionsCache?.lang === lang) {
      return this.dashboardPeriodOptionsCache.options;
    }
    const options: Array<{ label: string; value: string }> = [
      { label: this.mt("Heute", "Today", "Oggi", "Vandaag"), value: "day" },
      { label: this.mt("Gestern", "Yesterday", "Ieri", "Gisteren"), value: "yesterday" },
      { label: this.mt("Letzte 7 Tage", "Last 7 days", "Ultimi 7 giorni", "Afgelopen 7 dagen"), value: "week" },
      {
        label: this.mt("Letzte 14 Tage", "Last 14 days", "Ultimi 14 giorni", "Afgelopen 14 dagen"),
        value: "last_days:14",
      },
      {
        label: this.mt("Letzte 30 Tage", "Last 30 days", "Ultimi 30 giorni", "Afgelopen 30 dagen"),
        value: "last_days:30",
      },
      {
        label: this.mt("Letzte 90 Tage", "Last 90 days", "Ultimi 90 giorni", "Afgelopen 90 dagen"),
        value: "last_days:90",
      },
      {
        label: this.mt("Letzte 2 Wochen", "Last 2 weeks", "Ultime 2 settimane", "Afgelopen 2 weken"),
        value: "last_weeks:2",
      },
      {
        label: this.mt("Letzte 4 Wochen", "Last 4 weeks", "Ultime 4 settimane", "Afgelopen 4 weken"),
        value: "last_weeks:4",
      },
      { label: this.mt("Vorherige Woche", "Previous week", "Settimana precedente", "Vorige week"), value: "last_week" },
      { label: this.mt("Aktueller Monat", "Current month", "Mese corrente", "Huidige maand"), value: "month" },
      { label: this.mt("Letzter Monat", "Previous month", "Mese precedente", "Vorige maand"), value: "last_month" },
      {
        label: this.mt("Letzte 3 Monate", "Last 3 months", "Ultimi 3 mesi", "Afgelopen 3 maanden"),
        value: "last_months:3",
      },
      {
        label: this.mt("Letzte 6 Monate", "Last 6 months", "Ultimi 6 mesi", "Afgelopen 6 maanden"),
        value: "last_months:6",
      },
      {
        label: this.mt("Letzte 12 Monate", "Last 12 months", "Ultimi 12 mesi", "Afgelopen 12 maanden"),
        value: "last_months:12",
      },
      { label: this.mt("Dieses Jahr", "This year", "Quest'anno", "Dit jaar"), value: "year" },
      { label: this.mt("Letztes Jahr", "Last year", "Anno scorso", "Vorig jaar"), value: "last_years:1" },
      { label: this.mt("Letzte 2 Jahre", "Last 2 years", "Ultimi 2 anni", "Afgelopen 2 jaar"), value: "last_years:2" },
      {
        label: this.mt(
          "Benutzerdefinierter Zeitraum",
          "Custom date range",
          "Intervallo personalizzato",
          "Aangepast bereik",
        ),
        value: "range",
      },
    ];
    this.dashboardPeriodOptionsCache = { lang, options };
    return options;
  }

  /** Returns the German [de] string for the current UI language (or the [it]/[nl] variant when
   *  supplied), falling back to English for languages without a dedicated translation. Used by the
   *  Matomo dialog so every visible label follows the Formcycle UI language. */
  mt(de: string, en: string, it?: string, nl?: string): string {
    switch (this.uiLang) {
      case "de":
        return de;
      case "it":
        return it ?? en;
      case "nl":
        return nl ?? en;
      default:
        return en;
    }
  }
  /** Canvas id of the daily trend chart (line). */
  dashboardTrendChartId = "";
  /** Canvas id of the field-usage chart (doughnut). */
  dashboardFieldsChartId = "";
  /** Canvas id of the field-timings chart (bar). */
  dashboardTimingsChartId = "";
  /** Cache of the rendered dashboard charts so they can be re-rendered/destroyed on refresh. */
  private readonly dashboardCharts = new Map<string, Chart>();
  /** Monotonic counter for generating unique dashboard chart canvas ids. */
  private dashboardChartSeq = 0;
  /** The last selected [dashboardPeriod]/[dashboardDate]/[dashboardDateTo] actually queried, so a
   *  refresh only re-fetches when one of them changed (and period "range" got a valid range). */
  private dashboardQueried: string | null = null;
  /** Cache of already-retrieved dashboard parts per queried frame, so that on reopen or after an
   *  abort we only fetch the still-missing parts (trend / kpis / fields). Key: the same
   *  `formKey|period|date|dateTo` key that [dashboardQueried] maps to. */
  private readonly dashboardPartsCache = new Map<string, Set<string>>();
  /** The currently in-flight (possibly abortable) dashboard part requests. Keyed by part name so
   *  already-answered parts can be spliced out and aborted requests can be completed immediately. */
  private readonly dashboardInflight = new Map<string, CobMatomoInflight>();
  /** True when the dashboard load was aborted by the user, so follow-up opens only request the
   *  still-missing parts (the freshly received ones are kept and NOT re-fetched). */
  dashboardAborted = false;
  /** Whether the dashboard dialog is shown full-screen (takes the whole designer window). */
  dashboardMaximized = false;
  /** Persisted collapse state of each dashboard panel ("kpis" / "charts" / "fields"). The browser
   *  remembers it across forms (localStorage), so the dialog reopens in its last state. */
  dashboardPanels: Record<string, boolean> = this.restoreDashboardPanels();
  /** Which panel the current maximize is for: "trend" | "fields" | "timings" | null. */
  dashboardGraphMaximized: "trend" | "fields" | "timings" | null = null;
  // #endregion Matomo dashboard dialog

  /** Restores the persisted per-panel collapsed flags from localStorage (shared across forms). */
  private restoreDashboardPanels(): Record<string, boolean> {
    try {
      const raw = window.localStorage.getItem("cb.matomo.panels");
      if (!raw) return {};
      const parsed = JSON.parse(raw) as Record<string, boolean>;
      return parsed && typeof parsed === "object" ? parsed : {};
    } catch {
      return {};
    }
  }

  /** Persists the per-panel collapsed flags to localStorage (shared across forms). */
  private saveDashboardPanels(): void {
    try {
      window.localStorage.setItem("cb.matomo.panels", JSON.stringify(this.dashboardPanels));
    } catch {
      /* storage unavailable — collapse state simply is not persisted */
    }
  }

  /** Whether a dashboard panel (kpis/charts/fields) is currently collapsed. */
  dashboardPanelCollapsed(kind: string): boolean {
    return this.dashboardPanels[kind] === true;
  }

  /** Toggles a dashboard panel and persists the new state to localStorage. */
  toggleDashboardPanel(kind: string): void {
    const wasCollapsed = this.dashboardPanels[kind] === true;
    this.dashboardPanels[kind] = !wasCollapsed;
    this.saveDashboardPanels();
    // Collapsing a panel removes its <canvas> from the DOM; expanding recreates an EMPTY canvas, but
    // the retained Chart.js instance was bound to the old (removed) canvas, so the chart stayed blank
    // ("content disappears after fold/unfold"). Once the fresh canvases are in the DOM, rebuild ONLY
    // the charts of the re-opened panel (a full renderDashboardCharts() would retry for canvases of
    // still-collapsed panels and restart every animation).
    if (wasCollapsed && (kind === "charts" || kind === "fields")) {
      this.cdr.markForCheck();
      window.setTimeout(() => this.rerenderChartsForPanels(kind), 0);
    }
  }

  /** Rebuilds the charts of a just-expanded panel against its freshly mounted canvases. */
  private rerenderChartsForPanels(kind: string): void {
    const ids =
      kind === "charts"
        ? [this.dashboardTrendChartId, this.dashboardFieldsChartId]
        : kind === "fields"
          ? [this.dashboardTimingsChartId]
          : [];
    const fieldAnalytics = this.dashboardData?.["fieldAnalytics"] as Record<string, unknown> | undefined;
    for (const id of ids) {
      if (!id) {
        continue;
      }
      // The old instance was bound to the canvas that the @if removed; drop it.
      const old = this.dashboardCharts.get(id);
      old?.destroy();
      this.dashboardCharts.delete(id);
      const canvas = document.getElementById(id) as HTMLCanvasElement | null;
      if (!canvas) {
        continue;
      }
      let chart: Chart | null = null;
      try {
        if (id === this.dashboardTrendChartId) {
          const trend = (this.dashboardData?.["dailyTrend"] as Array<Record<string, unknown>> | undefined) ?? [];
          chart = this.buildDashboardTrendChart(canvas, trend);
        } else if (id === this.dashboardFieldsChartId) {
          const mostUsed = Array.isArray(fieldAnalytics?.["mostUsedFields"])
            ? (fieldAnalytics!["mostUsedFields"] as Array<Record<string, unknown>>)
            : [];
          chart = this.buildDashboardFieldsChart(canvas, mostUsed);
        } else if (id === this.dashboardTimingsChartId) {
          const timings = Array.isArray(fieldAnalytics?.["fieldTimings"])
            ? (fieldAnalytics!["fieldTimings"] as Array<Record<string, unknown>>)
            : [];
          chart = this.buildDashboardTimingsChart(canvas, timings);
        }
      } catch (x) {
        console.warn("[CodBi][matomo] panel re-render failed", { id, err: x });
      }
      if (chart) {
        this.dashboardCharts.set(id, chart);
      }
    }
  }

  /** Toggles the dashboard dialog between its normal size and full screen. */
  toggleDashboardMaximized(): void {
    this.dashboardMaximized = !this.dashboardMaximized;
    this.cdr.markForCheck();
    // The dialog's box changes (full-screen 100vw vs. the 1100px panel), so the chart panels get
    // wider/narrower. Chart.js' own ResizeObserver does not reliably fire inside this embedded
    // custom-element host, which left the canvas at its old pixel size (the panel widened but the
    // graph did not). Re-fit every dashboard chart once the new layout has settled, twice: once on
    // the next animation frame and once shortly after (the dialog size transition/reflow may still
    // be running on the first frame).
    requestAnimationFrame(() => {
      this.resizeDashboardCharts();
      window.setTimeout(() => this.resizeDashboardCharts(), 90);
    });
  }

  /** Re-fits every rendered dashboard chart to its (possibly resized) container. Safe to call
   *  repeatedly; destroyed charts are skipped. Used after the dialog is maximized/restored. */
  private resizeDashboardCharts(): void {
    for (const chart of this.dashboardCharts.values()) {
      try {
        chart.resize();
        chart.render();
      } catch {
        /* the chart may already have been destroyed by a concurrent re-render */
      }
    }
  }

  /** Max-size style for the dashboard dialog, depending on its maximize state. */
  get dashboardDialogStyle(): Record<string, string> {
    return this.dashboardMaximized
      ? { width: "100vw", height: "100vh", maxWidth: "100vw", borderRadius: "0" }
      : { width: "1100px", maxWidth: "96vw", height: "86vh" };
  }

  /** The full-screen single-chart popup renders its OWN Chart.js instance into a freshly created
   *  canvas, so the Angular-owned in-dialog canvas is never moved or reparented. Moving that canvas
   *  out of its `@if` template slot with raw DOM calls corrupted Angular's view reconciliation,
   *  which silently dropped the <canvas> and made every panel unstretchable on the next open. */
  private dashboardGraphChart: Chart | null = null;

  /** Whether the full-screen single-chart popup is visible (boolean mirror of the superset
   *  [dashboardGraphMaximized], because PrimeNG's visible binding wants a real boolean). */
  dashboardGraphVisible = false;

  /** Opens a single dashboard chart full-screen (trend / fields / timings) on top of everything,
   *  including the Matomo dialog. Creates a dedicated, detached Chart.js instance on a fresh canvas
   *  in the popup so the original in-dialog chart (and its Angular template slot) is left untouched. */
  openDashboardGraph(kind: "trend" | "fields" | "timings"): void {
    const id = this.chartIdFor(kind);
    // The maximized chart is now a plain @if overlay (no PrimeNG p-dialog), so there is no (onShow)
    // event and no [visible]-lifecycle race. We set the state, let the @if render #cb-matomo-graph-body
    // into the DOM, then create the chart. createDashboardGraphChart retries (up to 25×60 ms) until the
    // body and the source chart are connected, so this is deterministic and re-usable on every click —
    // fixing both "maximize works only once" and "maximized chart shows nothing".
    this.dashboardGraphChartId = id;
    this.dashboardGraphMaximized = kind;
    this.dashboardGraphVisible = true;
    this.cdr.markForCheck();
    console.info("[CodBi][matomo-graph] DIAG openDashboardGraph", {
      kind,
      id,
      idEmpty: id === "",
      sourceRegistered: id ? this.dashboardCharts.has(id) : false,
    });
    // Wait one tick for the @if overlay (and thus #cb-matomo-graph-body) to be in the DOM, then start
    // (re)creating the popup chart. Safe to call repeatedly; createDashboardGraphChart replaces the old.
    window.setTimeout(() => this.onDashboardGraphShow(), 0);
  }

  /** Creates the detached Chart.js instance for the full-screen overlay popup. Called one tick after
   *  openDashboardGraph sets dashboardGraphVisible=true, once the @if overlay has mounted
   *  #cb-matomo-graph-body into the DOM. This deterministic call (instead of a PrimeNG (onShow)
   *  event, which never fired and made the maximize button work only once / show nothing) + the
   *  retry inside createDashboardGraphChart makes the popup reliable on every open. */
  onDashboardGraphShow(): void {
    const id = this.dashboardGraphChartId;
    if (this.dashboardGraphMaximized === null || !id) return;
    console.info("[CodBi][matomo-graph] DIAG onShow firing", {
      id,
      maximized: this.dashboardGraphMaximized,
      sourceRegistered: this.dashboardCharts.has(id),
      bodyPresent: document.getElementById("cb-matomo-graph-body") !== null,
    });
    this.createDashboardGraphChart(id, 0);
    // The popup is laid out by the time onShow fires, but re-sizing once more shortly after gives
    // Chart.js the final container size so the maximized diagram is never clipped at the bottom.
    window.setTimeout(() => this.resizeDashboardGraphCanvas(), 120);
  }

  /** Creates the dedicated (detached) Chart.js instance inside the full-screen popup. Because the
   *  dialog body and the in-dialog source chart are mounted asynchronously, this retries a limited
   *  number of times instead of silently no-op'ing like the old early-return did. */
  private createDashboardGraphChart(id: string, attempt: number): void {
    // Bail out if the popup was closed while waiting for the dialog to mount.
    if (this.dashboardGraphMaximized === null || !this.dashboardGraphVisible) {
      console.info("[CodBi][matomo-graph] DIAG create aborted (closed while waiting)", { attempt });
      return;
    }
    const body = document.getElementById("cb-matomo-graph-body");
    const sourceChart = id ? (this.dashboardCharts.get(id) ?? null) : null;
    const ready = body !== null && body.isConnected && sourceChart !== null;
    if (!ready) {
      // The dialog/lifecycle is still coming up — retry shortly instead of giving up.
      if (attempt < 25) {
        window.setTimeout(() => this.createDashboardGraphChart(id, attempt + 1), 60);
      } else {
        console.info("[CodBi][matomo-graph] DIAG create gave up after retries", {
          attempt,
          bodyPresent: body !== null && body.isConnected,
          sourcePresent: sourceChart !== null,
        });
      }
      return;
    }
    // Tear down a previous popup chart first so a rapid maximize→restore→maximize leaves one canvas.
    this.destroyDashboardGraphChart();
    const liveBody = document.getElementById("cb-matomo-graph-body");
    if (!liveBody || this.dashboardGraphMaximized === null || !this.dashboardGraphVisible) return;
    const canvas = document.createElement("canvas");
    canvas.className = "cb-matomo-graph-canvas";
    liveBody.innerHTML = "";
    liveBody.appendChild(canvas);
    const config = sourceChart.config as ChartConfiguration;
    // DIAG-FIX: do NOT JSON-deep-clone the source data here. The "Meistgenutzte Felder" doughnut's
    // dataset uses a *scriptable* `backgroundColor` (a radial-gradient function, see
    // buildDashboardFieldsChart). JSON.stringify drops functions, so the maximized doughnut lost its
    // gradient and rendered as an invisible dark ring ("shows nothing when maximized"). Chart.js
    // destroy() (in destroyDashboardGraphChart) resets each dataset's `_meta`, so sharing the same
    // config across sequential (never concurrent) instances is safe.
    const data = config.data;
    const options = {
      ...(config.options ?? {}),
      responsive: true,
      maintainAspectRatio: false,
      animation: false,
    } as Record<string, unknown>;
    // The "Meistgenutzte Felder" doughnut is best read with the diagram on the left and its
    // legend on the right, matching the layout the user asked for when the panel is maximized.
    const legend = (options["plugins"] as Record<string, unknown> | undefined)?.["legend"] as
      | Record<string, unknown>
      | undefined;
    (options["plugins"] as Record<string, unknown>) = {
      ...(options["plugins"] as Record<string, unknown> | undefined),
      legend: {
        ...(legend ?? {}),
        position: id === this.dashboardFieldsChartId ? ("right" as const) : (legend?.["position"] ?? "bottom"),
      },
    };
    const bg = (
      data as {
        datasets?: Array<{ backgroundColor?: unknown }>;
      }
    ).datasets?.[0]?.backgroundColor;
    this.dashboardGraphChart = new Chart(canvas, {
      type: config.type,
      data: data as never,
      options,
    } as unknown as ChartConfiguration);
    // Sync the backing store to the physical pixels (display size × devicePixelRatio) so the
    // maximized chart — Verweildauer included — is never blurry ("verpixelt").
    this.resizeDashboardGraphCanvas();
    console.info("[CodBi][matomo-graph] DIAG popup chart created", {
      kind: this.dashboardGraphMaximized,
      id,
      type: config.type,
      datasetCount: (data as { datasets?: unknown[] }).datasets?.length ?? 0,
      bgType: typeof bg, // should be "function" for the fields doughnut after the fix
    });
  }

  /** Destroys the chart rendered inside the full-screen popup (and empties its container). */
  private destroyDashboardGraphChart(): void {
    this.dashboardGraphChart?.destroy();
    this.dashboardGraphChart = null;
    const body = document.getElementById("cb-matomo-graph-body");
    if (body) body.innerHTML = "";
  }

  /** Re-sizes the popup's Chart.js instance for its container. Chart.js semantics: resize(width,
   *  height) takes the *CSS-pixel* display size and scales the canvas backing store by
   *  devicePixelRatio itself. Passing px × devicePixelRatio here inflated the canvas several-fold,
   *  which clipped the maximized chart (e.g. "Meistgenutzte Felder") at the bottom and pushed whole
   *  rows of the "Verweildauer" chart out of the popup's overflow:hidden content edge. */
  private resizeDashboardGraphCanvas(): void {
    const chart = this.dashboardGraphChart;
    const body = document.getElementById("cb-matomo-graph-body");
    const canvas = body ? (body.querySelector<HTMLCanvasElement>(".cb-matomo-graph-canvas") ?? null) : null;
    if (!chart || !canvas) {
      console.info("[CodBi][matomo-graph] DIAG resize skipped", { chart: !!chart, canvas: !!canvas });
      return;
    }
    // Size the canvas to the container's *content* box (excluding padding) so the chart keeps an even
    // margin to every border of its container. Using clientWidth/clientHeight (which include padding)
    // made the canvas taller/wider than the available content area, clipping the bottom of the fields
    // chart against the popup's overflow:hidden content edge.
    const style = body ? window.getComputedStyle(body) : null;
    const padLeft = style ? parseFloat(style.paddingLeft) || 0 : 0;
    const padRight = style ? parseFloat(style.paddingRight) || 0 : 0;
    const padTop = style ? parseFloat(style.paddingTop) || 0 : 0;
    const padBottom = style ? parseFloat(style.paddingBottom) || 0 : 0;
    const w = body ? body.clientWidth - padLeft - padRight : canvas.clientWidth;
    const h = body ? body.clientHeight - padTop - padBottom : canvas.clientHeight;
    console.info("[CodBi][matomo-graph] DIAG resize", {
      clientW: body?.clientWidth,
      clientH: body?.clientHeight,
      pad: { padLeft, padRight, padTop, padBottom },
      targetW: w,
      targetH: h,
    });
    if (w > 0 && h > 0) {
      // CSS-pixel display size; Chart.js scales the backing store to the physical pixels itself.
      chart.resize(Math.round(w), Math.round(h));
    } else {
      chart.resize();
    }
    chart.render();
  }

  /** Closes the full-screen dashboard chart popup. Only the graph popup is closed — the Matomo
   *  dialog itself stays open. The in-dialog canvas is never touched. PrimeNG's [(visible)]
   *  binding unmounts the dialog + its mask; a *synchronous* cleanup here additionally removes any
   *  residual graph mask so nothing keeps blurring / intercepting clicks above the Matomo dialog.
   *  (The old manual removal was async (300 ms timer) and could hit a freshly re-opened mask,
   *  making the popup appear to "work only once" — a synchronous removal cannot race a later open.) */
  closeDashboardGraph(): void {
    this.destroyDashboardGraphChart();
    this.dashboardGraphMaximized = null;
    this.dashboardGraphChartId = "";
    this.dashboardGraphVisible = false;
    this.removeGraphMasks();
    this.cdr.markForCheck();
    console.info("[CodBi][matomo-graph] DIAG closeDashboardGraph called (graph masked removed)");
  }

  /** Removes any residual full-screen chart/corrections popup mask from the DOM. Called
   *  synchronously on close (never from a delayed timer) so it cannot remove the mask of a
   *  freshly re-opened popup, but cleans up a mask PrimeNG may have left in place. */
  private removeGraphMasks(): void {
    document.querySelectorAll<HTMLElement>(".cb-matomo-graph-mask").forEach((el) => {
      try {
        el.remove();
      } catch {
        /* ignore */
      }
    });
  }

  /** Keeps [visible] in sync; closing clears the maximized chart even if no onHide fires. */
  onDashboardGraphVisibleChange(visible: boolean): void {
    this.dashboardGraphVisible = visible;
    console.info("[CodBi][matomo-graph] DIAG visibleChange", { visible, maximized: this.dashboardGraphMaximized });
    if (!visible) this.closeDashboardGraph();
  }

  /** The canvas id of the currently maximized dashboard chart (re-)detached into the full-screen. */
  dashboardGraphChartId = "";

  /** Whether the "Häufig korrigierte Felder" list is shown as its own full-screen popup. */
  dashboardCorrectionsMaximized = false;

  /** Opens the "Häufig korrigierte Felder" list in its own full-screen popup. */
  openDashboardCorrections(): void {
    console.info("[CodBi][corrections] DIAG open", { maximized: this.dashboardCorrectionsMaximized });
    this.dashboardCorrectionsMaximized = true;
    this.cdr.markForCheck();
  }

  /** Closes the full-screen "Häufig korrigierte Felder" popup (keeps the Matomo dialog open).
   *  The [visible] binding unmounts the dialog + its own mask; a synchronous cleanup also removes
   *  any residual mask so nothing blurring / intercepting clicks stays above the Matomo dialog.
   *  (An old async mask-removal timer raced PrimeNG's lifecycle and removed a freshly re-opened
   *  popup's mask — a synchronous removal cannot race a later open.) */
  closeDashboardCorrections(): void {
    console.info("[CodBi][corrections] DIAG close");
    this.dashboardCorrectionsMaximized = false;
    this.removeGraphMasks();
    this.cdr.markForCheck();
  }

  /** Keeps the corrections popup's [visible] in sync (ESC / backdrop click) and closes it via the
   *  regular path so its mask is removed too. */
  onDashboardCorrectionsVisibleChange(visible: boolean): void {
    console.info("[CodBi][corrections] DIAG visibleChange", { visible });
    if (!visible) this.closeDashboardCorrections();
  }

  /** Returns the individual canvas id for each dashboard chart kind. */
  private chartIdFor(kind: "trend" | "fields" | "timings"): string {
    switch (kind) {
      case "trend":
        return this.dashboardTrendChartId;
      case "fields":
        return this.dashboardFieldsChartId;
      case "timings":
        return this.dashboardTimingsChartId;
    }
  }

  /** Title shown in the header of the full-screen maximized chart. */
  get dashboardGraphTitle(): string {
    switch (this.dashboardGraphMaximized) {
      case "trend":
        return this.mt(
          "Seitenaufrufe & Besucher pro Tag",
          "Page views & visitors per day",
          "Visualizzazioni e visitatori al giorno",
          "Paginaweergaven en bezoekers per dag",
        );
      case "fields":
        return this.mt("Meistgenutzte Felder", "Most used fields", "Campi più usati", "Meest gebruikte velden");
      case "timings":
        return this.mt(
          "Verweildauer je Feld (Ø)",
          "Dwell time per field (avg.)",
          "Tempo per campo (media)",
          "Verblijftijd per veld (gem.)",
        );
      default:
        return this.mt("Diagramm", "Chart", "Grafico", "Grafiek");
    }
  }

  /** Dialog size for the current maximize state (CSS transition animates the change). */
  get historyGraphDialogStyle(): Record<string, string> {
    return this.historyGraphMaximized ? { width: "100vw", height: "100vh" } : { width: "92vw", height: "88vh" };
  }

  /** Toggles between the normal popup size and full screen. */
  toggleHistoryGraphMaximized(): void {
    this.historyGraphMaximized = !this.historyGraphMaximized;
    console.info("[CodBi][history-graph] DIAG maximize toggled", {
      maximized: this.historyGraphMaximized,
    });
    this.cdr.markForCheck();
  }
  /** Chart type the user selected per statistics bubble (keyed by the message's primary chart id). */
  private readonly chatChartTypes = new Map<string, StatsChartType>();
  /** Cache of rendered Markdown (keyed by message text) so unchanged bubbles are not re-parsed on
   *  every change-detection cycle. */
  private readonly markdownCache = new Map<string, string>();
  /** Current chat input text. */
  chatInput = "";
  /** Position in the sent-prompt history while browsing it with Arrow Up/Down. -1 = not browsing
   *  (the input shows the current draft). */
  private chatHistoryIndex = -1;
  /** Text that was in the input when history browsing started; restored once the user arrows past
   *  the newest prompt. */
  private chatDraft = "";
  /** Index of the chat message whose copy button currently shows the "copied" state (-1 = none). */
  copiedChatIndex = -1;
  /** Index of the chat message whose raw-Matomo-JSON copy button shows "copied" (-1 = none). */
  copiedRawIndex = -1;
  /** True while the "copy ALL questions" button in the clarification dialog shows the copied check. */
  clarificationCopiedAll = false;
  /** Id of the clarification question whose copy button currently shows the copied check. */
  clarificationCopiedQuestionId: string | null = null;
  /** True while a chat turn is being processed. */
  chatLoading = false;
  /** Remembered chat popup position, persisted across reloads. */
  private chatPosition: DialogPosition | null = loadDialogPosition("codbi-dialog-chat-position");
  /** Cleanup for the chat popup's custom drag handlers (registered on each open). */
  private chatDragCleanup: (() => void) | null = null;
  private static readonly CHAT_DIALOG_STYLE_CLASS = "cb-ai-chat-dialog";
  /** localStorage key remembering whether the chat popup was maximized. */
  private static readonly CHAT_MAXIMIZED_KEY = "codbi-ai-chat-maximized";
  /** localStorage key used to re-open the chat popup after a workflow-triggered reload. */
  private static readonly PENDING_CHAT_KEY = "codbi-pending-chat";
  /** sessionStorage key written right before a workflow-touching page reload. FORMCYCLE rebuilds its
   *  session-scoped workflow model LAZILY: after the AI wrote workflow tasks/nodes directly to the
   *  database and the designer reloaded, the freshly loaded page can still be served the PREVIOUS
   *  workflow until that rebuild finished — which is why a second manual reload was needed before.
   *  The marker (JSON `{ts, path}`) makes the assistant perform exactly ONE automatic follow-up
   *  reload once the page has booted AND its network has settled — waiting for the designer's own
   *  workflow-model request to finish is what guarantees the revalidation happened. Consumed
   *  immediately, so it never loops. */
  private static readonly WORKFLOW_RELOAD_KEY = "codbi-pending-workflow-reload";
  /** sessionStorage key persisting the current chat conversation within the tab session — survives
   *  closing/reopening the chat and host re-creation, and is cleared automatically when the tab
   *  closes (no DB storage). */
  private static readonly CHAT_SESSION_KEY = "codbi-chat-session";
  // #endregion Form chat popup

  constructor(
    private readonly cdr: ChangeDetectorRef,
    private readonly sanitizer: DomSanitizer,
  ) {}

  /** Opens the Prompt Manager dialog (only available to users allowed to sync). */
  openPromptManager(): void {
    if (!this.syncAllowed) return;
    if (!document.querySelector("cb-prompt-manager")) {
      document.body.appendChild(document.createElement("cb-prompt-manager"));
    }
    // Small delay to ensure the custom element is ready in the DOM
    setTimeout(() => {
      document.dispatchEvent(new CustomEvent("codbi:prompt-manager:open"));
    }, 50);
  }

  /**
   * Queries the Local API-Doc servlet to determine whether the current user may sync the
   * API-Documentation. The Prompt Manager button is only shown for sync-allowed users.
   */
  private checkSyncAllowed(): void {
    getJQuery().ajax({
      url: `${this.baseUrl}plugin?name=CodBi_LocalAPIDoc`,
      type: "GET",
      headers: { "X-Action": "Sync Allowed" },
      success: (response: { message?: string } | null) => {
        this.syncAllowed = response?.message !== "FALSE";
        this.cdr.markForCheck();
      },
      error: () => {
        this.syncAllowed = false;
        this.cdr.markForCheck();
      },
    });
  }

  /**
   * Unfolds the change-log side panel to the right of the assistant content and opens it.
   * [elements] are names of sensitive CodBi elements that should be highlighted. Used both by the
   * manual "Change log" toggle and by the automatic popup when the last inference used sensitive
   * elements that are not marked as checked yet.
   */
  openLog(elements: string[] = []): void {
    // Explicit request to show the log/dialog — an earlier dismissal must not block this open.
    this.dialogDismissed = false;
    // The change-log panel unfolds inside the assistant dialog, so make sure the dialog is visible
    // and the model list is populated (e.g. right after a workflow-triggered page reload).
    if (this.models.length === 0) {
      this.loadModelsAndOpen();
    } else {
      this.open(); //this.visible = true;
    }
    this.cdr.markForCheck();
    this.expandAndUnfoldLog(elements);
  }

  /** Starts resizing the change-log panel via the draggable splitter. */
  startLogResize(event: MouseEvent): void {
    if (event.button !== 0) return;
    event.preventDefault();
    this.logResizeState = { startX: event.clientX, startWidth: this.logPanelWidth };
    this.logResizing = true;
    this.cdr.markForCheck();
    document.addEventListener("mousemove", this.onLogResizeMove);
    document.addEventListener("mouseup", this.endLogResize);
    document.body.style.userSelect = "none";
  }

  /** Moves the splitter. The change-log panel is anchored to the right edge of the dialog, so
   *  dragging the splitter right makes it NARROWER (its left edge follows the mouse). Clamped to
   *  keep the assistant content at a usable minimum width. */
  private readonly onLogResizeMove = (event: MouseEvent): void => {
    const state = this.logResizeState;
    if (!state) return;
    const next = state.startWidth - (event.clientX - state.startX);
    // Clamp so BOTH sides stay at least 25% of the ACTUAL dialog width.
    this.logPanelWidth = this.clampLogPanelWidth(next);
    // Keep the watermark centered over the left (assistant) content as the splitter moves.
    this.applyWatermarkPosition();
    this.cdr.markForCheck();
  };

  /** Ends the splitter drag and persists the chosen panel width. */
  private readonly endLogResize = (): void => {
    this.logResizeState = null;
    this.logResizing = false;
    document.removeEventListener("mousemove", this.onLogResizeMove);
    document.removeEventListener("mouseup", this.endLogResize);
    document.body.style.userSelect = "";
    try {
      localStorage.setItem(this.LOG_PANEL_WIDTH_KEY, String(this.logPanelWidth));
    } catch {
      // ignore storage errors
    }
    this.cdr.markForCheck();
  };

  /** Restores the previously chosen change-log panel width (if any). */
  private loadLogPanelWidth(): void {
    try {
      const raw = localStorage.getItem(this.LOG_PANEL_WIDTH_KEY);
      if (raw) {
        const w = Number(raw);
        if (Number.isFinite(w) && w >= AiAssistant.LOG_PANEL_MIN_WIDTH) {
          this.logPanelWidth = w;
        }
      }
    } catch {
      // ignore storage errors
    }
  }

  /** The dialog's ACTUAL rendered width (measured from the DOM). Falls back to the stored width when
   *  the dialog is not rendered/measurable yet (e.g. before its first layout). This is used instead
   *  of `this.dialogWidth` because that field can be stale — it is set to the full viewport width
   *  when the change log widens the dialog, but stays there after the user undocks/drags the dialog
   *  to a much smaller floating width, so the 25% guard would be computed against the wrong width. */
  private actualDialogWidth(): number {
    const el = document.querySelector(`.${AiAssistant.DIALOG_STYLE_CLASS}`) as HTMLElement | null;
    const w = el ? Math.round(el.getBoundingClientRect().width) : 0;
    return w > 0 ? w : this.dialogWidth;
  }

  /** Clamps the change-log panel width so that BOTH sides of the dialog (assistant content + change
   *  log) always stay at least 25% of the ACTUAL dialog width. No absolute pixel floor — a hard
   *  minimum would break the 25% rule on small dialogs (it would force a wide log panel into a
   *  narrow dialog and squeeze the main content to nothing). [refWidth] overrides the measured width
   *  (e.g. the viewport, when the dialog is about to be widened). */
  private clampLogPanelWidth(width: number, refWidth?: number): number {
    const actual = this.actualDialogWidth();
    const w = refWidth ?? actual;
    const min = Math.round(w * AiAssistant.LOG_PANE_MIN_RATIO);
    const max = Math.max(min, Math.round(w * (1 - AiAssistant.LOG_PANE_MIN_RATIO) - 8));
    const result = Math.round(Math.min(Math.max(width, min), max));
    return result;
  }

  /** Persists the open/closed state of the change-log panel across reloads. */
  private setLogOpenState(open: boolean): void {
    try {
      localStorage.setItem(this.LOG_PANEL_OPEN_KEY, open ? "open" : "closed");
    } catch {
      // ignore storage errors
    }
  }

  /** Re-opens the change-log panel when the user left it open the last time. */
  private restoreLogOpenState(): void {
    const stored = localStorage.getItem(this.LOG_PANEL_OPEN_KEY);
    try {
      if (stored === "open") {
        this.openLog();
      }
    } catch {
      // ignore storage errors
    }
  }

  /** Folds / unfolds the change-log side panel (the footer "Change log" toggle). */
  toggleLog(): void {
    if (this.showLog) {
      this.showLog = false;
      this.logPanel?.clearHighlights();
      this.restoreDialogSize();
      this.setLogOpenState(false);
    } else {
      this.openLog();
      this.setLogOpenState(true);
    }
    this.cdr.markForCheck();
    // The dialog width changed — re-evaluate the footer wrap state.
    setTimeout(() => this.updateFooterLayout(), 0);
  }

  /** The embedded change-log panel auto-opened (e.g. from the `codbi:ai-assistant-log:open`
   *  event) — make sure the assistant dialog is visible, widened to the right edge and the panel is
   *  unfolded. The log data is already loaded by the opening component, so it is NOT re-opened. */
  onLogOpened(): void {
    this.open(); //this.visible = true;
    this.cdr.markForCheck();
    const show = (attempt: number): void => {
      if (this.expandDialogForLog()) {
        this.showLog = true;
        this.cdr.markForCheck();
      } else if (attempt < 30) {
        setTimeout(() => show(attempt + 1), 100);
      }
    };
    setTimeout(() => show(0), 100);
    // The dialog widened — re-evaluate the footer wrap state once the layout settles.
    setTimeout(() => this.updateFooterLayout(), 250);
  }

  /** The user folded the change-log panel via its close button. */
  onLogClosed(): void {
    this.showLog = false;
    this.logPanel?.clearHighlights();
    this.restoreDialogSize();
    this.setLogOpenState(false);
    this.cdr.markForCheck();
    // The dialog narrowed — re-evaluate whether the footer switches/buttons wrapped.
    setTimeout(() => this.updateFooterLayout(), 0);
  }

  /** The change-log finished a (re)load — including the toolbar's Refresh button. PrimeNG can drop
   *  the dialog's `p-dialog-maximized` class when the log content re-renders, which shrinks the
   *  dialog back to its non-fullscreen size. Re-assert the maximized state (a no-op while the dialog
   *  still carries the class), or re-assert the widened change-log geometry when it is not
   *  maximized. */
  onLogRefreshed(): void {
    let wantsMaximized = false;
    try {
      wantsMaximized = localStorage.getItem(AiAssistant.MAXIMIZED_KEY) === "1";
    } catch {
      // ignore storage errors
    }
    if (wantsMaximized) {
      this.restoreMaximized();
    } else if (this.showLog) {
      this.expandDialogForLog();
      this.applyWatermarkPosition();
    }
    setTimeout(() => this.updateFooterLayout(), 0);
  }

  /**
   * Restores the elements recorded in a change-log entry into the CURRENT form.
   *
   * This is the change-log panel's per-entry "apply this entry again" button, and it NEVER triggers an
   * AI inference: the backend rebuilds the entry's elements from the log (the stored `items` payload,
   * or — for entries recorded before that existed — from the entry's recorded change description) and
   * merges them into the form sent here. An element whose id (or technical name) already exists in the
   * form receives a `_cb_ressurected_N` suffix, so no duplicate can be introduced.
   *
   * The returned form is applied and published through the normal designer path; only a busy state and
   * a result toast are shown (no model, no spinner text about an inference).
   */
  async onApplyAgain(entry: Record<string, unknown>): Promise<void> {
    if (this.loading) {
      return;
    }
    // Chat entries reflect a chat message — nothing to restore (the button is hidden for them). A
    // per-element/widget or per-node/workflow row carries no `intent`, so this guard only affects
    // the whole-entry (top-level) scope.
    if (String(entry["intent"] ?? "") === "chat") {
      return;
    }
    const itemName = typeof entry["itemName"] === "string" ? (entry["itemName"] as string) : undefined;
    const nodeName = typeof entry["nodeName"] === "string" ? (entry["nodeName"] as string) : undefined;
    // The extra "element only" button on a CONTAINER row: re-apply the element WITHOUT its children.
    const withoutChildren = entry["withoutChildren"] === true;
    await this.applyLogEntryToCurrentForm(entry, itemName, nodeName, withoutChildren);
  }

  /**
   * Applies the elements/workflow paths recorded in a change-log entry to the CURRENT form/workflow
   * **without an inference** (backend action `ApplyLogEntry`). For the form the backend merges the
   * entry's stored items into the form sent here and returns the merged persist JSON; an element
   * whose id — or technical name — already exists receives a `_cb_ressurected_N` suffix, so no
   * duplicate id/name is introduced. The returned form is then loaded and published exactly like a
   * run's result. For the WORKFLOW the backend re-creates the logged path(s) on the server
   * directly, so the designer is RELOADED afterwards (like a workflow run). No AI is called and
   * nothing is billed either way.
   *
   * [itemName] applies only that one form element (per-element button in the log tree); [nodeName]
   * applies only that one workflow path (per-node button). Both omitted applies every element AND
   * every workflow path the entry created or changed. [withoutChildren] — only meaningful with
   * [itemName] — re-applies a CONTAINER element WITHOUT the children that were logged beneath it (the
   * default pulls them in, so a container is not restored empty).
   */
  async applyLogEntryToCurrentForm(
    entry: Record<string, unknown>,
    itemName?: string,
    nodeName?: string,
    withoutChildren = false,
  ): Promise<void> {
    if (this.loading) {
      return;
    }
    const entryId = String(entry["id"] ?? "").trim();
    if (!entryId) {
      return;
    }
    const designer = getDesignerInstance();
    const d = designer as unknown as Record<string, unknown> | undefined;
    const persistWrapper = designer?.getPersist?.() as unknown as Record<string, unknown> | undefined;
    const innerJson =
      typeof persistWrapper?.["persist"] === "string"
        ? (persistWrapper["persist"] as string)
        : persistWrapper
          ? JSON.stringify(persistWrapper)
          : null;
    if (!d || !innerJson) {
      this.setError("Designer is not available or has no form data.");
      return;
    }
    const scope = itemName ? `"${itemName}"` : nodeName ? `"${nodeName}"` : this.applyFromLogAllText;
    if (!window.confirm(this.applyFromLogConfirmText(scope))) {
      return;
    }
    const formKey = getCurrentFormKey();
    this.loading = true;
    this.spinnerText = this.applyFromLogSpinnerText;
    this.resultText = null;
    this.errorText = null;
    this.cdr.markForCheck();
    const finish = (message: string): void => {
      this.loading = false;
      this.setError(message);
      this.cdr.markForCheck();
    };
    getJQuery().ajax({
      url: `${this.baseUrl}plugin?name=CodBi_AICodBiAssistant`,
      type: "POST",
      headers: { "X-Action": "ApplyLogEntry" },
      data: {
        entryId,
        formJson: innerJson,
        ...(itemName ? { item: itemName } : {}),
        ...(nodeName ? { node: nodeName } : {}),
        ...(withoutChildren ? { withoutChildren: "true" } : {}),
        ...(formKey ? { formKey } : {}),
      },
      dataType: "json",
      success: (response: unknown) => {
        const r = response as Record<string, unknown> | null;
        if (!r || typeof r !== "object") {
          finish("Unexpected response from server.");
          return;
        }
        if ("error" in r) {
          finish(String(r["error"]));
          return;
        }
        const form = r["form"];
        const workflowApplied = Array.isArray(r["workflowApplied"]) ? (r["workflowApplied"] as string[]) : [];
        // A WORKFLOW re-apply writes nodes/tasks on the server directly (a per-node apply returns no
        // form), so the designer must be reloaded for the Workflow tab to pick them up — exactly like
        // a workflow run.
        const reloadForWorkflow = (): void => {
          this.resultText = this.applyFromLogDoneText(workflowApplied.join(", "), []);
          this.showToast(this.resultText, "success");
          this.loading = true;
          this.spinnerText = "Reloading designer\u2026";
          setTimeout(() => {
            this.markWorkflowReloadPending();
            this.persistPendingChat();
            this.revalidateWorkflowAndReload();
          }, 1500);
        };
        if (form == null || typeof form !== "object") {
          if (workflowApplied.length > 0) {
            reloadForWorkflow();
            return;
          }
          finish("The backend returned no form.");
          return;
        }
        try {
          if (typeof d["loadPersistJson"] === "function") {
            (d["loadPersistJson"] as (json: unknown) => void).call(designer, form);
          } else if (typeof d["loadPersist"] === "function") {
            (d["loadPersist"] as (...args: unknown[]) => void).call(
              designer,
              JSON.stringify(form),
              "ai-form.json",
              "json",
            );
          } else {
            finish("Neither loadPersistJson nor loadPersist is available on the designer instance.");
            return;
          }
        } catch (err) {
          finish(err instanceof Error ? err.message : "Failed to apply the logged elements.");
          return;
        }
        // loadPersistJson triggers async rendering; poll _isLoading before publishing (the same guard
        // the run path uses) so publish() is not rejected with "please wait until loading is finished".
        const waitUntilReady = (): Promise<void> =>
          new Promise<void>((resolve) => {
            const maxWait = 10_000;
            const start = Date.now();
            const poll = (): void => {
              if (!d["_isLoading"] || Date.now() - start >= maxWait) {
                resolve();
              } else {
                setTimeout(poll, 100);
              }
            };
            poll();
          });
        void waitUntilReady().then(() => {
          if (typeof d["publish"] === "function") {
            (d["publish"] as () => unknown).call(designer);
          }
          // An apply that ALSO re-created workflow paths (the all-scope button on a "both" entry):
          // publish the form first, then reload so the workflow is picked up too.
          if (workflowApplied.length > 0) {
            reloadForWorkflow();
            return;
          }
          const applied = Array.isArray(r["applied"]) ? (r["applied"] as string[]).join(", ") : "";
          const resurrected = Array.isArray(r["resurrected"]) ? (r["resurrected"] as string[]) : [];
          this.resultText = this.applyFromLogDoneText(applied, resurrected);
          this.showToast(this.resultText, "success");
          this.loading = false;
          this.cdr.markForCheck();
        });
      },
      error: () => {
        finish("Failed to apply the log entry.");
      },
    });
  }

  /** Localized confirmation of the no-inference apply ([scope] = the element(s)/path(s) it will
   *  insert). A widget re-applies into the form, a workflow path into the workflow. */
  private applyFromLogConfirmText(scope: string): string {
    switch (this.uiLang) {
      case "de":
        return `Dies übernimmt ${scope} aus diesem Log-Eintrag DIREKT in das AKTUELLE Formular bzw. den AKTUELLEN Workflow – ohne erneute KI-Anfrage und ohne Abrechnung. Bereits vorhandene Formular-IDs erhalten ein _cb_ressurected_N.`;
      case "it":
        return `Questa azione applica ${scope} da questa voce di log al modulo/al workflow ATTUALE – senza una nuova richiesta all'IA e senza addebito. Gli ID già presenti ricevono _cb_ressurected_N.`;
      case "nl":
        return `Hiermee worden ${scope} uit dit logitem DIRECT op het HUIDIGE formulier of de HUIDIGE workflow toegepast – zonder nieuwe AI-aanvraag en zonder facturering. Bestaande formulier-ID's krijgen _cb_ressurected_N.`;
      default:
        return `This applies ${scope} from this log entry DIRECTLY to the CURRENT form / workflow — no new AI request and nothing billed. Existing form ids receive _cb_ressurected_N.`;
    }
  }

  /** Localized label for "all elements and workflow paths of the entry" (the scope used by
   *  [applyFromLogConfirmText]). */
  private get applyFromLogAllText(): string {
    switch (this.uiLang) {
      case "de":
        return "alle Elemente und Workflow-Pfade";
      case "it":
        return "tutti gli elementi e i percorsi del workflow";
      case "nl":
        return "alle elementen en workflowpaden";
      default:
        return "all elements and workflow paths";
    }
  }

  /** Localized spinner text while a log entry is applied without an inference. */
  private get applyFromLogSpinnerText(): string {
    switch (this.uiLang) {
      case "de":
        return "Log-Eintrag wird ohne Inferenz übernommen…";
      case "it":
        return "Applicazione della voce di log senza inferenza…";
      case "nl":
        return "Logitem wordt zonder inferentie toegepast…";
      default:
        return "Applying the log entry without an inference…";
    }
  }

  /** Localized success message of the no-inference apply. */
  private applyFromLogDoneText(applied: string, resurrected: string[]): string {
    const raised = resurrected.length > 0 ? ` (${resurrected.join(", ")} → _cb_ressurected_N)` : "";
    switch (this.uiLang) {
      case "de":
        return `Ohne Inferenz übernommen: ${applied}${raised}`;
      case "it":
        return `Applicato senza inferenza: ${applied}${raised}`;
      case "nl":
        return `Zonder inferentie toegepast: ${applied}${raised}`;
      default:
        return `Applied without an inference: ${applied}${raised}`;
    }
  }

  /** Keeps the dialog footer layout in sync: when the switch group and the button group wrap onto
   *  separate lines (the dialog is too narrow), they are centered; otherwise they stay left/right
   *  aligned on one row. */
  private updateFooterLayout(): void {
    const footer = document.querySelector<HTMLElement>(".cb-ai-assistant-dialog .p-dialog-footer");
    if (!footer) return;
    const codbi = footer.querySelector<HTMLElement>(".cb-ai-footer-codbi");
    const actions = footer.querySelector<HTMLElement>(".cb-ai-footer-actions");
    const wrapped = !!codbi && !!actions && actions.offsetTop > codbi.offsetTop;
    footer.classList.toggle("cb-ai-footer-wrapped", wrapped);
  }

  /** On a viewport resize (change-log open), re-measures the ACTUAL rendered dialog width — the
   *  stored `dialogWidth` can be stale after the window shrank or after the dialog was undocked —
   *  and re-clamps the change-log panel so both sides stay at least 25% of the dialog width. Runs
   *  deferred so the viewport guard (which caps the dialog width on resize) has already applied. */
  private updatePanelWidthsForViewport(): void {
    if (!this.showLog) return;
    setTimeout(() => {
      const el = document.querySelector(`.${AiAssistant.DIALOG_STYLE_CLASS}`) as HTMLElement | null;
      if (!el) {
        return;
      }
      const actualWidth = Math.round(el.getBoundingClientRect().width);
      if (actualWidth > 0) {
        this.dialogWidth = actualWidth;
      }
      this.logPanelWidth = this.clampLogPanelWidth(this.logPanelWidth);
      this.applyWatermarkPosition();
      this.cdr.markForCheck();
    }, 0);
  }

  private readonly onWindowResize = (): void => {
    this.updatePanelWidthsForViewport();
    this.updateFooterLayout();
  };

  /**
   * Widens the assistant dialog so its right edge reaches the right edge of the viewport, then
   * unfolds the change-log panel. The panel only unfolds once the dialog is already wide, so the
   * regular assistant content is never squeezed while the panel slides in. [elements] are the
   * sensitive CodBi elements to highlight in the log.
   */
  private expandAndUnfoldLog(elements: string[]): void {
    const expandAndShow = (attempt: number): void => {
      if (this.expandDialogForLog()) {
        // Never let the panel width leave either side below 25% of the actual dialog width.
        this.logPanelWidth = this.clampLogPanelWidth(this.logPanelWidth);
        this.showLog = true;
        this.cdr.markForCheck();
        // The embedded change-log component is created together with the dialog content; retry for
        // a few seconds until it is ready before asking it to open (with any sensitive highlights).
        const tryOpen = (openAttempt: number): void => {
          if (this.logPanel) {
            this.logPanel.open(elements);
          } else if (openAttempt < 20) {
            setTimeout(() => tryOpen(openAttempt + 1), 150);
          }
        };
        tryOpen(0);
      } else if (attempt < 30) {
        // The dialog is not rendered yet (model list may still be loading) — retry, but keep the
        // retry window short so this never floods the main thread while the dialog is rendering.
        setTimeout(() => expandAndShow(attempt + 1), 150);
      }
    };
    // Give the dialog a moment to render (and its open animation to settle) before measuring, so the
    // left edge — and therefore the expanded width — is computed from the settled position.
    setTimeout(() => expandAndShow(0), 400);
  }

  /**
   * Widens the assistant dialog so its right edge reaches the right edge of the viewport. The left
   * edge is pinned to its current position (the dialog grows to the right instead of re-centering),
   * which gives the unfolded change-log panel the maximum available space. Returns true when the
   * dialog element was measured and widened.
   */
  private expandDialogForLog(): boolean {
    const el = document.querySelector(`.${AiAssistant.DIALOG_STYLE_CLASS}`) as HTMLElement | null;
    if (!el) {
      return false;
    }
    // Only measure/widen a dialog that is actually visible. When the assistant auto-opens right
    // after a code-triggered form reload, it can be asked to unfold the change log before the
    // model list has loaded and the dialog is still hidden (display:none). getBoundingClientRect on
    // a hidden dialog returns all zeros, which would pin the dialog full-viewport at (0,0) and
    // render the change-log panel before it is ready — leaving an empty right side. Return false so
    // the caller retries once the dialog is really on screen.
    const mask = el.closest(".p-dialog-mask") as HTMLElement | null;
    const visible = mask ? getComputedStyle(mask).display !== "none" : el.offsetParent !== null;
    // Neutralize any scale/translate transform (e.g. the Formcycle designer's zoom) BEFORE measuring,
    // so rect.left/top reflect the real (unscaled) position — otherwise the transform offsets the
    // measurement and the dialog is pushed further off-screen.
    el.style.transform = "none";
    const rect = el.getBoundingClientRect();
    if (!visible) return false;
    if (rect.width < 50 || rect.height < 50) return false;
    // The dialog must be wide enough for both panes. If its current left edge leaves too little
    // room to reach the right edge of the viewport, shift the left edge left so the dialog always
    // expands and the change-log panel never overlaps the assistant content. Never place it left of
    // the viewport edge.
    // Clamp the panel width against the viewport so a stale/huge saved width can't blow up the
    // expansion math (which would otherwise squeeze the assistant content to nothing).
    const minTotal =
      this.clampLogPanelWidth(this.logPanelWidth, window.innerWidth) + AiAssistant.LOG_PANEL_MAIN_MIN_WIDTH + 8;
    const left = Math.max(0, Math.min(rect.left, Math.max(0, Math.round(window.innerWidth - minTotal))));
    const dialogWidth = Math.max(620, Math.round(window.innerWidth - left));
    el.style.position = "fixed";
    el.style.transform = "none";
    el.style.left = `${left}px`;
    el.style.top = `${Math.max(0, Math.round(rect.top))}px`;
    this.dialogWidth = dialogWidth;
    // Apply the expanded width directly (no Angular style binding) so the resize handle and manual
    // resize are never overwritten.
    el.style.width = `${this.dialogWidth}px`;
    el.style.maxWidth = "none";
    this.applyWatermarkPosition();
    this.cdr.markForCheck();
    return true;
  }

  /** Centers the watermark over the left (assistant) content — not the whole widened dialog — and
   *  recalculates it whenever the splitter moves / the areas are resized. The watermark is capped
   *  at 200px, so its left edge sits ~100px left of the content center. */
  private applyWatermarkPosition(): void {
    if (!this.showLog) return;
    const el = document.querySelector(`.${AiAssistant.DIALOG_STYLE_CLASS}`) as HTMLElement | null;
    if (!el) return;
    const mainWidth = this.dialogWidth - 8 - this.logPanelWidth;
    el.style.backgroundPosition = `0 0, ${Math.max(0, Math.round(mainWidth / 2) - 100)}px center`;
  }

  /** Restores the dialog to its folded width (the last width while the change-log panel was hidden). */
  private restoreDialogSize(): void {
    this.dialogWidth = this.foldedDialogWidth;
    const el = document.querySelector(`.${AiAssistant.DIALOG_STYLE_CLASS}`) as HTMLElement | null;
    if (el) {
      el.style.width = `${this.foldedDialogWidth}px`;
      el.style.maxWidth = "";
      el.style.backgroundPosition = "";
    }
    this.cdr.markForCheck();
  }

  // #region Lifecycle
  ngOnInit(): void {
    // Global bridge so the plain designer scripts (e.g. the GitSync editor) can reuse the same
    // "designer is reloading" overlay the assistant shows.
    (
      window as unknown as {
        CodbiReloadOverlay?: { show: (message?: string) => void; hide: () => void };
      }
    ).CodbiReloadOverlay = {
      show: (message?: string) => AiAssistant.showReloadOverlay(message),
      hide: () => AiAssistant.hideReloadOverlay(),
    };
    // Restore the persisted CodBi on/off switch state.
    try {
      const saved = localStorage.getItem(this.USE_CODBI_KEY);
      if (saved !== null) {
        this.useCodbi = saved === "1" || saved === "true";
      }
    } catch {
      // ignore storage errors
    }
    // Restore the persisted reasoning-effort dropdown selection (footer, before the CodBi switch).
    try {
      const savedEffort = localStorage.getItem(this.REASONING_EFFORT_KEY);
      if (savedEffort && this.reasoningEffortOptions.includes(savedEffort)) {
        this.reasoningEffort = savedEffort;
      }
    } catch {
      // ignore storage errors
    }
    // Restore the persisted Bürgerservice field-naming switch state.
    try {
      const savedNaming = localStorage.getItem(this.USE_BUERGERSERVICE_NAMING_KEY);
      if (savedNaming !== null) {
        this.useBuergerserviceNaming = savedNaming === "1" || savedNaming === "true";
      }
    } catch {
      // ignore storage errors
    }
    // Restore the persisted "Nicht installierte Elemente erstellen" switch state and the user's
    // per-element allowed sets (the element picker). The switch itself only resets the checks to a
    // preset; manual per-element changes persist until the switch is toggled again.
    try {
      const savedAllow = localStorage.getItem(this.ALLOW_UNINSTALLED_KEY);
      if (savedAllow !== null) {
        this.allowUninstalledElements = savedAllow === "1" || savedAllow === "true";
      }
    } catch {
      // ignore storage errors
    }
    // Restore the persisted "Résumé" switch state (defaults ON per the property initializer, so an
    // absent key keeps it enabled).
    try {
      const savedResume = localStorage.getItem(this.USE_RESUME_KEY);
      if (savedResume !== null) {
        this.resumeEnabled = savedResume === "1" || savedResume === "true";
      }
    } catch {
      // ignore storage errors
    }
    this.restoreAllowedElementSets();
    // The switch defaults OFF, so the element filter is active from the start: load the catalog
    // (with availability) once and establish the baseline checks (installed only) so the very first
    // run already transmits only the allowed elements — no need to open the picker first.
    void this.ensureElementsLoaded();
    document.addEventListener("codbi:ai-assistant:open", this.openHandler);
    document.addEventListener("codbi:ai-assistant:speech", this.speechHandler);
    // "Form History" / "Workflow History" config-panel buttons (CodbiSwitchEditor.ts).
    document.addEventListener("codbi:history:open", this.historyOpenHandler);
    // "Matomo statistics" config-panel button (CodbiSwitchEditor.ts).
    document.addEventListener("codbi:matomo:open", this.matomoOpenHandler);
    // "Show Matomo field stats" switch + the designer overlay's data request.
    document.addEventListener("codbi:matomo:fieldstats:toggle", this.matomoFieldStatsToggleHandler);
    document.addEventListener("codbi:matomo:fieldstats:request", this.matomoFieldStatsRequestHandler);
    // DIAGNOSTIC: log every physical click on the graph's maximize button in the CAPTURE phase, so
    // a click that is swallowed before reaching Angular's handler is still visible in the console.
    document.addEventListener("click", this.historyGraphClickProbe, true);
    // Bubble-phase twin: if the capture log appears but this one does not, an ancestor called
    // stopPropagation() and the Angular (click) handler never ran.
    document.addEventListener("click", this.historyGraphClickBubbleProbe);
    // Close the details popup when the user clicks outside it (see historyDetailOutsideHandler).
    document.addEventListener("mousedown", this.historyDetailOutsideHandler);
    // DIAGNOSTIC build marker: confirms the deployed cb-manager.js actually contains the probes.
    console.info("[CodBi][history-graph] DIAG diagnostics active — build 2026-11-22T15:12Z");
    // ESC closes the assistant dialog / chat popup (see escapeHandler for the full behaviour).
    document.addEventListener("keydown", this.escapeHandler);
    // Ctrl+F / Strg+F (and F3 / Ctrl+G) find inside the local-element review code panel: the native
    // browser find is suppressed while that dialog is open so the search stays in the code editor.
    document.addEventListener("keydown", this.localElementFindKeyHandler);
    // Persist the chat before ANY reload so it re-opens afterwards (our own reload or Formcycle's).
    window.addEventListener("beforeunload", this.beforeUnloadHandler);
    // On window resizes, re-clamp the change-log panel (25%-75% of the actual dialog width) and
    // refresh the footer wrap state.
    window.addEventListener("resize", this.onWindowResize);
    // Re-open the chat popup with a persisted conversation after a workflow-triggered reload. This
    // MUST run before the steps below: checkSensitiveAutoOpen() can throw "Designer instance was
    // not created yet" when the Formcycle designer is not ready on first paint, and an uncaught
    // error in ngOnInit would otherwise prevent the chat from ever being restored.
    this.restorePendingChat();
    // After a workflow-touching reload, load the workflow tab iframe once more as soon as the
    // designer is ready — an already rendered workflow tab keeps the workflow it loaded before the
    // run, so without this the user had to reload the page manually to see the changes.
    this.scheduleWorkflowRefreshIfPending();
    // Pre-load the AI models so a restored chat can continue immediately without waiting for the
    // assistant dialog to be opened (selectedModel is otherwise null on a fresh page).
    this.ensureModelLoaded();
    try {
      this.checkSyncAllowed();
      this.loadLogPanelWidth();
    } catch {
      // ignore designer-not-ready errors at bootstrap time
    }
    // Register the drag handle once. PrimeNG only emits (onShow) after the open animation, which is
    // disabled in this app — so we must not depend on onShow for the drag registration.
    this.dragCleanup?.();
    this.dragCleanup = enableDialogDrag(
      AiAssistant.DIALOG_STYLE_CLASS,
      "codbi-dialog-assistant-position",
      (p) => (this.dialogPosition = p),
    );
    document.documentElement.style.setProperty(
      "--cb-ai-watermark-url",
      `url('${this.baseUrl}plugin?name=Resource&Path=/com/github/xima_formcycle_entwicklerkreis/fc/plugin/codbi/Symbol_CodBi.svg')`,
    );
    // Auto-open the change-log side panel when the last inference used sensitive elements that are
    // not all marked as checked. Two independent triggers (so it works even if one is missed):
    //  1. A pending localStorage value ("codbi-log-sensitive-elements") written by the assistant
    //     right before a workflow-triggered page reload.
    //  2. The database itself: the newest log entry of the current form used sensitive elements
    //     within the last few minutes (see checkSensitiveAutoOpen).
    try {
      const pendingSensitive = localStorage.getItem("codbi-log-sensitive-elements");
      if (pendingSensitive) {
        localStorage.removeItem("codbi-log-sensitive-elements");
        let elements: string[] = [];
        try {
          const parsed = JSON.parse(pendingSensitive) as unknown;
          elements = Array.isArray(parsed)
            ? (parsed as string[]).filter((e): e is string => typeof e === "string")
            : [];
        } catch {
          // ignore malformed payload
        }
        if (elements.length > 0) {
          this.openLog(elements);
        }
      } else {
        const pendingBlocked = localStorage.getItem(AiAssistant.BLOCKED_SQL_STORAGE_KEY);
        if (pendingBlocked) {
          // The log component consumes the key and reveals the blocked SQL nodes (error icons).
          this.openLog([]);
        } else {
          this.checkSensitiveAutoOpen();
        }
      }
    } catch (err) {
      // A designer-not-ready error here must never prevent the rest of the initialisation.
      console.warn("[AICodBiAssistant] ngOnInit: sensitive auto-open skipped", err);
    }
  }

  ngOnDestroy(): void {
    // A body-appended graph popup must not outlive the component (it would keep a modal mask over
    // the designer and slow scrolling down).
    this.closeHistoryGraph();
    document.removeEventListener("codbi:ai-assistant:open", this.openHandler);
    document.removeEventListener("codbi:ai-assistant:speech", this.speechHandler);
    document.removeEventListener("codbi:history:open", this.historyOpenHandler);
    document.removeEventListener("codbi:matomo:open", this.matomoOpenHandler);
    document.removeEventListener("codbi:matomo:fieldstats:toggle", this.matomoFieldStatsToggleHandler);
    document.removeEventListener("codbi:matomo:fieldstats:request", this.matomoFieldStatsRequestHandler);
    document.removeEventListener("click", this.historyGraphClickProbe, true);
    document.removeEventListener("click", this.historyGraphClickBubbleProbe);
    document.removeEventListener("mousedown", this.historyDetailOutsideHandler);
    document.removeEventListener("keydown", this.escapeHandler);
    document.removeEventListener("keydown", this.localElementFindKeyHandler);
    window.removeEventListener("beforeunload", this.beforeUnloadHandler);
    window.removeEventListener("resize", this.onWindowResize);
    this.stopSpeech();
    this.destroyChatCharts();
    this.dragCleanup?.();
    this.dragCleanup = null;
    this.chatDragCleanup?.();
    this.chatDragCleanup = null;
    this.endLogResize();
    this.removeMaximizeRestoreFallback();
    this.releaseAttachmentUrls();
  }
  // #endregion Lifecycle

  // #region Template helpers
  onVisibleChange(v: boolean): void {
    if (v) {
      // PrimeNG (re)showed the dialog — ensure it is not marked hidden and its CSS is restored.
      this.dialogHidden = false;
      //this.visible = true;
      this.dialogDismissed = false;
      this.applyDialogHidden(false);
    } else {
      // Native close (Escape / close button / mask click). Keep the dialog MOUNTED (user-preferred
      // approach) so a subsequent open is a fast, pure CSS flip — do NOT set visible=false, which
      // would make PrimeNG remove the dialog from the DOM and force a full host re-bootstrap (the
      // 2-3s reopen). Hide it purely via CSS instead.
      this.dialogHidden = true;
      this.dialogDismissed = true;
      // Keep visible=true so PrimeNG never destroys the element.
      //this.visible = true;
      this.applyDialogHidden(true);
      // Preserve the change-log panel state across a native close (Escape / close button / mask
      // click) so it reopens exactly as the user left it — the same behavior as the ALT+A close()
      // path. Only reset the dialog width when the log was NOT open (it was already folded then).
      if (!this.showLog) {
        this.dialogWidth = this.foldedDialogWidth;
      }
      // Remember the maximized state so a dialog closed while maximized reopens maximized.
      this.persistMaximized();
      // The dialog is kept MOUNTED (hidden via display:none), and PrimeNG nests the dialog inside its
      // mask — so removing the mask here would destroy the kept-mounted dialog. Only remove a mask
      // that is genuinely orphaned (no mounted dialog underneath it).
      setTimeout(() => {
        if (!document.querySelector(`.${AiAssistant.DIALOG_STYLE_CLASS}`)) {
          this.removeOverlayMask(".cb-ai-assistant-mask");
        }
        if (!document.querySelector(".cb-prompt-manager-dialog")) {
          this.removeOverlayMask(".cb-prompt-manager-mask");
        }
      }, 0);
    }
    this.cdr.markForCheck();
  }

  /** Restores the remembered dialog position/size once it has rendered (best effort — see ngOnInit). */
  onDialogShow(): void {
    const el = document.querySelector(`.${AiAssistant.DIALOG_STYLE_CLASS}`) as HTMLElement | null;
    if (el) {
      // A maximized dialog fills the viewport — never reset its width.
      if (!el.classList.contains("p-dialog-maximized")) {
        el.style.width = `${this.foldedDialogWidth}px`;
        el.style.maxWidth = "";
        el.style.backgroundPosition = "";
      }
    }
    setTimeout(() => applyDialogPosition(AiAssistant.DIALOG_STYLE_CLASS, this.dialogPosition), 0);
  }

  /** Remembers the dialog position after the user dragged it. */
  onDialogDragEnd(): void {
    const p = readDialogPosition(AiAssistant.DIALOG_STYLE_CLASS);
    if (p) {
      this.dialogPosition = p;
      saveDialogPosition("codbi-dialog-assistant-position", p);
    }
  }

  /** Re-maximizes the assistant dialog after a reopen when it was closed while maximized. Clicks
   *  PrimeNG's own maximize button so it uses the correct fill styles AND captures the current
   *  position as the pre-maximize state — un-maximizing later returns to the saved spot. */
  private restoreMaximized(): void {
    let want = false;
    try {
      want = localStorage.getItem(AiAssistant.MAXIMIZED_KEY) === "1";
    } catch {
      // ignore storage errors
    }
    if (!want) return;
    const tryRestore = (attempt: number): void => {
      const el = document.querySelector(`.${AiAssistant.DIALOG_STYLE_CLASS}`) as HTMLElement | null;
      if (!el || el.classList.contains("p-dialog-maximized")) return;
      const rect = el.getBoundingClientRect();
      if (rect.width === 0 || rect.height === 0) {
        if (attempt < 30) setTimeout(() => tryRestore(attempt + 1), 100);
        return;
      }
      // Apply the saved floating position first so PrimeNG captures it as the pre-maximize size.
      applyDialogPosition(AiAssistant.DIALOG_STYLE_CLASS, this.dialogPosition);
      // PrimeNG v20 renders the maximize button as .p-dialog-maximize-button (the old
      // .p-dialog-maximize-icon class no longer exists) — match both.
      const btn = el.querySelector<HTMLElement>(".p-dialog-maximize-button, .p-dialog-maximize-icon");
      if (btn) {
        btn.click();
      }
    };
    setTimeout(() => tryRestore(0), 150);
  }

  /** Persists the assistant dialog's maximized state the moment PrimeNG toggles it (the (onMaximize)
   *  event fires on BOTH maximize and restore), so a form reload right after maximizing reopens the
   *  dialog maximized — not just a close-while-maximized. */
  onDialogMaximize(event: { maximized: boolean }): void {
    this.persistMaximized(event.maximized);
    // In the maximized state PrimeNG v20's header buttons can lose their click handling (the
    // restore icon then does nothing). Install a capture-phase fallback that toggles the dialog
    // through the Dialog instance itself; it is removed again on restore.
    if (event.maximized) {
      this.installMaximizeRestoreFallback();
    } else {
      this.removeMaximizeRestoreFallback();
      // Restored: re-place the dialog at its remembered floating position, so it is immediately
      // movable again (PrimeNG only drops the fullscreen class and leaves the layout to CSS).
      setTimeout(() => applyDialogPosition(AiAssistant.DIALOG_STYLE_CLASS, this.dialogPosition), 0);
    }
  }

  /** Cleanup of the capture-phase maximize/restore fallback listener (see onDialogMaximize). */
  private maximizeRestoreCleanup: (() => void) | null = null;

  /**
   * Makes the restore (minimize) click work even when PrimeNG's own `(onClick)` is swallowed in the
   * maximized state. A capture-phase listener on the dialog host intercepts clicks on the maximize
   * button before Angular's handler, stops it and toggles the dialog directly — so exactly ONE
   * toggle happens, never two.
   */
  private installMaximizeRestoreFallback(): void {
    this.removeMaximizeRestoreFallback();

    const el = document.querySelector<HTMLElement>(`.${AiAssistant.DIALOG_STYLE_CLASS}`);

    if (!el) return;

    const onClick = (event: Event): void => {
      const target = event.target as HTMLElement | null;

      if (!target?.closest(".p-dialog-maximize-button")) return;

      event.preventDefault();
      event.stopPropagation();
      this.assistantDialog?.maximize();
    };

    el.addEventListener("click", onClick, true);
    this.maximizeRestoreCleanup = () => el.removeEventListener("click", onClick, true);
  }

  private removeMaximizeRestoreFallback(): void {
    this.maximizeRestoreCleanup?.();
    this.maximizeRestoreCleanup = null;
  }

  /** Persists the current maximized state, so a dialog closed or reloaded while maximized reopens
   *  maximized. Reads the rendered `p-dialog-maximized` class (robust against any PrimeNG internal
   *  reset) unless an explicit [maximized] value is supplied from PrimeNG's (onMaximize) event. */
  private persistMaximized(maximized?: boolean): void {
    const el = document.querySelector(`.${AiAssistant.DIALOG_STYLE_CLASS}`) as HTMLElement | null;
    const isMaximized = maximized ?? !!el?.classList.contains("p-dialog-maximized");
    try {
      localStorage.setItem(AiAssistant.MAXIMIZED_KEY, isMaximized ? "1" : "0");
    } catch {
      // ignore storage errors
    }
  }

  /** Restores the chat popup's maximized state (clicking PrimeNG's own maximize button) so a chat
   *  closed while maximized reopens maximized. */
  private restoreChatMaximized(): void {
    let want = false;
    try {
      want = localStorage.getItem(AiAssistant.CHAT_MAXIMIZED_KEY) === "1";
    } catch {
      // ignore storage errors
    }
    if (!want) return;
    const tryRestore = (attempt: number): void => {
      const el = document.querySelector(`.${AiAssistant.CHAT_DIALOG_STYLE_CLASS}`) as HTMLElement | null;
      if (!el || el.classList.contains("p-dialog-maximized")) return;
      const rect = el.getBoundingClientRect();
      if (rect.width === 0 || rect.height === 0) {
        if (attempt < 30) setTimeout(() => tryRestore(attempt + 1), 100);
        return;
      }
      // Apply the saved floating position first so PrimeNG captures it as the pre-maximize size.
      applyDialogPosition(AiAssistant.CHAT_DIALOG_STYLE_CLASS, this.chatPosition);
      // PrimeNG v20 renders the maximize button as .p-dialog-maximize-button (the old
      // .p-dialog-maximize-icon class no longer exists) — match both.
      const btn = el.querySelector<HTMLElement>(".p-dialog-maximize-button, .p-dialog-maximize-icon");
      if (btn) {
        btn.click();
      }
    };
    setTimeout(() => tryRestore(0), 150);
  }

  /** Persists the chat popup's maximized state the moment PrimeNG toggles it (the (onMaximize)
   *  event fires on BOTH maximize and restore), so a form reload right after maximizing reopens the
   *  popup maximized — not just a close-while-maximized. */
  onChatMaximize(event: { maximized: boolean }): void {
    this.persistChatMaximized(event.maximized);
  }

  /** Persists the chat popup's current maximized state so it reopens maximized. Reads the rendered
   *  `p-dialog-maximized` class (robust against any PrimeNG internal reset) unless an explicit
   *  [maximized] value is supplied from PrimeNG's (onMaximize) event. */
  private persistChatMaximized(maximized?: boolean): void {
    const el = document.querySelector(`.${AiAssistant.CHAT_DIALOG_STYLE_CLASS}`) as HTMLElement | null;
    const isMaximized = maximized ?? !!el?.classList.contains("p-dialog-maximized");
    try {
      localStorage.setItem(AiAssistant.CHAT_MAXIMIZED_KEY, isMaximized ? "1" : "0");
    } catch {
      // ignore storage errors
    }
  }

  /**
   * The robust auto-open fallback: queries the newest log entry of the current form directly in the
   * database. If it used sensitive elements within the last few minutes and not all of them are
   * already acknowledged (per the persisted `sensitiveChecks`), the change-log side panel is
   * unfolded automatically (opening the assistant dialog if it is not visible). Runs once on every
   * page load, so it also works after the workflow-triggered form reload without relying on
   * localStorage or event timing.
   */
  private checkSensitiveAutoOpen(): void {
    const checkWhenReady = (attempt: number): void => {
      let formKey: string | null = null;
      try {
        formKey = getCurrentFormKey();
      } catch {
        // Designer not ready yet (e.g. right after a workflow-triggered reload) — retry briefly
        // instead of throwing out of ngOnInit.
        if (attempt < 10) {
          setTimeout(() => checkWhenReady(attempt + 1), 150);
          return;
        }
      }
      if (!formKey && attempt < 10) {
        setTimeout(() => checkWhenReady(attempt + 1), 150);
        return;
      }
      const headers: Record<string, string> = { "X-Action": "Log" };
      if (formKey) {
        headers["X-Form-Key"] = formKey;
      }
      getJQuery().ajax({
        url: `${this.baseUrl}plugin?name=CodBi_AICodBiAssistant`,
        type: "GET",
        headers,
        success: (response: unknown) => {
          const payload = response as Record<string, unknown> | null;
          const entries = (payload?.["entries"] as Array<Record<string, unknown>> | undefined) ?? [];
          const newest = entries[0];
          if (!newest) return;
          const ageMin = this.ageMinutes(String(newest["ts"] ?? ""));
          if (ageMin === null || ageMin > AiAssistant.AUTO_OPEN_WINDOW_MINUTES) return;
          const entryId = String(newest["id"] ?? "");
          // If this exact entry was already surfaced by an earlier auto-open (and the user closed
          // the log), do not pop it open again on every reload — only a NEW entry re-triggers it.
          try {
            if (localStorage.getItem(AiAssistant.SURFACED_ENTRY_KEY) === entryId) return;
          } catch {
            // ignore storage errors
          }
          // Blocked destructive SQL statements in this entry's workflow changes — auto-open the log
          // with those nodes revealed (error icons), like the sensitive-element popup.
          const blockedUsed = Array.isArray(newest["blockedSqlUsed"])
            ? (newest["blockedSqlUsed"] as unknown[]).filter((n) => typeof n === "string" && (n as string).length > 0)
            : [];
          // The (entry, element) dismiss checks already persisted for this user.
          const checks = (payload?.["sensitiveChecks"] as unknown[] | undefined) ?? [];
          const acknowledged = new Set<string>();
          for (const check of checks) {
            if (typeof check !== "object" || check === null) continue;
            const c = check as Record<string, unknown>;
            if (String(c["entryId"] ?? "") === entryId) {
              acknowledged.add(String(c["elementName"] ?? "").toLowerCase());
            }
          }
          const used = newest["sensitiveUsed"];
          const unacknowledged = Array.isArray(used)
            ? (used as unknown[])
                .map((name) => String(name))
                .filter((name) => name && !acknowledged.has(name.toLowerCase()))
            : [];
          if (unacknowledged.length === 0 && blockedUsed.length === 0) return;
          if (blockedUsed.length > 0) {
            try {
              localStorage.setItem(AiAssistant.BLOCKED_SQL_STORAGE_KEY, JSON.stringify(blockedUsed));
            } catch {
              // ignore storage errors
            }
          }
          try {
            localStorage.setItem(AiAssistant.SURFACED_ENTRY_KEY, entryId);
          } catch {
            // ignore storage errors
          }
          this.openLog(unacknowledged);
        },
        error: () => {
          // Ignore — the change log can still be opened manually.
        },
      });
    };
    checkWhenReady(0);
  }

  /** Minutes since a backend timestamp ("yyyy-MM-dd HH:mm:ss.SSS"); null when unparseable. */
  private ageMinutes(ts: string): number | null {
    if (!ts) return null;
    const normalized = ts.includes(" ") ? ts.replace(" ", "T") : ts;
    const date = new Date(normalized);
    if (Number.isNaN(date.getTime())) return null;
    return (Date.now() - date.getTime()) / 60000;
  }

  get resultHtml(): string | null {
    return this.resultText?.replace(/\n/g, "<br>") ?? null;
  }

  // #endregion Template helpers

  // #region Model cookie persistence
  private saveModelCookie(modelId: string): void {
    document.cookie = `${this.MODEL_COOKIE}=${encodeURIComponent(modelId)}; path=/; max-age=31536000; SameSite=Lax`;
  }

  private loadModelCookie(): string | null {
    const match = document.cookie.match(new RegExp(`(?:^|;\\s*)${this.MODEL_COOKIE}=([^;]*)`));
    return match ? decodeURIComponent(match[1]) : null;
  }
  // #endregion Model cookie persistence

  // #region Open / close
  private open(): void {
    // Reopen-fast FIRST: if the dialog element is still mounted (kept hidden via display:none on
    // close), restore its display/pointer-events so it shows instantly — no Angular re-bootstrap, no
    // PrimeNG re-create. This MUST run before the re-entry guard below, which would otherwise treat
    // the mounted-but-hidden dialog as "already visible" and return without ever showing it again.
    const openEl = document.querySelector(`.${AiAssistant.DIALOG_STYLE_CLASS}`) as HTMLElement | null;
    if (openEl) {
      // Clear the closed state FIRST (dialogHidden=false) so a still-pending re-assert tick from the
      // previous close cannot re-hide the dialog we are about to show.
      this.dialogHidden = false;
      this.applyDialogHidden(false);
      this.dialogDismissed = false;
      this.lastOpenedAt = Date.now();
      this.lastShowRequestedAt = performance.now();
      this.forceAssistantOnScreen();
      this.restoreMaximized();
      this.cdr.markForCheck();
      setTimeout(() => this.updateFooterLayout(), 300);
      return;
    }

    // A genuinely rendered, visible dialog ignores re-entry — the opening poll in
    // AICodBiAssistantDialog.ts can re-dispatch the open event while the dialog is still rendering.
    // Only when `visible` has been true for a long time with NO dialog rendered (a stuck state, e.g.
    // caused by a dialog element destroyed externally while the state still says visible) is the
    // state reset, so the next open event (a poll tick or the next ALT+A) can render the dialog
    // afresh — otherwise it could never appear again until a page reload.
    if (this.visible) {
      if (Date.now() - this.lastOpenedAt < 1500) {
        return;
      }
      // Stuck state: reset visible and fall through to the fresh-open below, so the CURRENT open
      // renders the dialog (no need to wait for another poll tick). (close() must NOT be used here
      // — it keeps visible=true, which would leave the dialog stuck closed.)
      this.visible = false;
      this.dialogHidden = true;
      this.dialogDismissed = false;
      this.cdr.markForCheck();
    }
    // Remember when the dialog was opened so openHandler's toggle only closes it on a deliberate
    // later ALT+A press, never on a stray second open event right after opening.
    this.lastOpenedAt = Date.now();
    this.resultText = null;
    this.errorText = null;
    this.clearAttachment();
    // Always recover from a stuck busy state so the ALT+A hotkey can reopen the dialog even after
    // an inference that closed it without a page reload.
    this.loading = false;
    // Remove any lingering modal mask from a previous close SYNCHRONOUSLY, before the dialog
    // renders again. Removing it with a setTimeout(0) races the new dialog's render: when Angular
    // renders the fresh mask fast enough, the delayed cleanup deletes it and the dialog "flashes up
    // and vanishes" (and, being stuck at visible=true with no DOM, would then refuse to open on
    // later ALT+A presses). Removing it up front is safe — the newly rendered mask is never touched.
    this.removeOverlayMask(".cb-ai-assistant-mask");

    // Show the dialog IMMEDIATELY so ALT+A responds instantly — do NOT wait for the Status/Models
    // AJAX round-trips below (they used to delay the popup by seconds while the user kept pressing
    // the hotkey). The model list and DB-status check continue in the background; the model
    // dropdown simply populates when the list arrives. When the models are already loaded (page
    // load / prior open), restore the persisted change-log panel state right away as well.
    this.dialogDismissed = false;
    this.lastShowRequestedAt = performance.now();
    this.dialogHidden = false;
    this.visible = true;
    this.forceAssistantOnScreen();
    // Re-maximize the dialog when it was closed while maximized.
    this.restoreMaximized();
    // NOTE: deliberately NOT auto-expanding the change-log panel here (no restoreLogOpenState on the
    // manual ALT+A path). Auto-expanding it runs expandAndUnfoldLog, which retry-polled the dialog
    // and flooded the main thread — that is what kept delaying a subsequent manual reopen by
    // seconds. The change-log auto-open remains only on the inference-driven auto-popup paths
    // (loadModelsAndOpen / sensitive-element popups), where it is needed to surface results.
    this.cdr.markForCheck();

    // Keep the footer (switches vs buttons) centered when it wraps onto two lines.
    setTimeout(() => this.updateFooterLayout(), 300);

    // Verify the CodBi prompt database is reachable in the background. Without DB prompts there is
    // no point sending anything to the AI — show an error and disable the inputs (still visible).
    getJQuery().ajax({
      url: `${this.baseUrl}plugin?name=CodBi_AICodBiAssistant`,
      type: "GET",
      headers: { "X-Action": "Status" },
      success: (statusResponse: unknown) => {
        const status = (statusResponse as { status?: string; error?: string } | null)?.status;
        if (status !== "ok") {
          this.dbAvailable = false;
          this.errorText =
            (statusResponse as { error?: string } | null)?.error ??
            "Database not available — AI prompts cannot be loaded.";
          this.showToast(this.errorText);
          this.cdr.markForCheck();
          return;
        }
        this.dbAvailable = true;
        // Load the models in the background (no-op when they are already available).
        this.loadModelsAndOpen();
      },
      error: (xhr: unknown) => {
        const jq = xhr as { responseJSON?: { error?: string }; statusText?: string };
        this.dbAvailable = false;
        this.errorText =
          jq.responseJSON?.error ?? jq.statusText ?? "Database not available — AI prompts cannot be loaded.";
        this.showToast(this.errorText);
        this.cdr.markForCheck();
      },
    });
  }

  /** Formats a per-1M-token price for the model dropdown (e.g. "3.00"). */
  formatModelPrice(value: number): string {
    return value.toLocaleString(undefined, { minimumFractionDigits: 2, maximumFractionDigits: 6 });
  }

  /** Persists the CodBi on/off switch state when the user toggles it. */
  onUseCodbiChange(use: boolean): void {
    this.useCodbi = use;
    try {
      localStorage.setItem(this.USE_CODBI_KEY, use ? "1" : "0");
    } catch {
      // ignore storage errors
    }
  }

  /** Persists the reasoning-effort dropdown selection; it is applied to every subsequent run. */
  onReasoningEffortChange(value: string): void {
    this.reasoningEffort = value;
    try {
      localStorage.setItem(this.REASONING_EFFORT_KEY, value);
    } catch {
      // ignore storage errors
    }
  }

  /** The reasoning-effort values offered for the selected model. Supplied by the backend models
   *  payload (so the list is not hard-coded); falls back to the standard set when the cached model
   *  list predates the field. */
  get reasoningEffortOptions(): string[] {
    const model = this.models.find((m) => m.id === this.selectedModel);
    return model?.reasoningEffortOptions?.length
      ? model.reasoningEffortOptions
      : ["default", "low", "medium", "high", "off"];
  }

  /** The reasoning budget currently configured for the selected model — the effective default the
   *  "Default" option represents — or "default" when no property is set. */
  get configuredReasoningEffort(): string {
    const model = this.models.find((m) => m.id === this.selectedModel);
    return model?.reasoningEffort && model.reasoningEffort.length > 0 ? model.reasoningEffort : "default";
  }

  /** Current Formcycle UI language (`de`/`it`/`nl`, otherwise English). */
  private get uiLang(): string {
    return (
      (window as unknown as { XFC_METADATA?: { currentLanguage?: string } })?.XFC_METADATA?.currentLanguage ?? "en"
    );
  }

  /** Localized label for the reasoning-effort dropdown. */
  get reasoningEffortLabel(): string {
    switch (this.uiLang) {
      case "de":
        return "Reasoning-Aufwand";
      case "it":
        return "Impegno di ragionamento";
      case "nl":
        return "Redeneerinspanning";
      default:
        return "Reasoning effort";
    }
  }

  /** Tooltip explaining the precedence chain of the reasoning-effort dropdown. */
  get reasoningEffortTitle(): string {
    switch (this.uiLang) {
      case "de":
        return "Reasoning-Aufwand für diesen Lauf. Überschreibt die Specialist-Einstellung und die globale Plugin-Eigenschaft AI_Assistant_ReasoningEffort. „Standard“ = konfigurierte Eigenschaft verwenden (nichts senden, wenn keine gesetzt ist). „Aus“ sendet die niedrigste vom Anbieter unterstützte Stufe (low) — Anbieter akzeptieren nur low/medium/high; jeder andere Wert wird auf low abgebildet, damit eine Anfrage nie abgelehnt wird.";
      case "it":
        return "Impegno di ragionamento per questa esecuzione. Prevale sull'impostazione dello specialist e sulla proprietà globale AI_Assistant_ReasoningEffort. «Predefinito» = usa la proprietà configurata. «Disattivato» invia il livello minimo supportato dal provider (low) — i provider accettano solo low/medium/high; ogni altro valore viene ricondotto a low.";
      case "nl":
        return "Redeneerinspanning voor deze run. Overschrijft de specialist-instelling en de globale plugin-eigenschap AI_Assistant_ReasoningEffort. “Standaard” = de geconfigureerde eigenschap gebruiken. “Uit” stuurt het laagste door de provider ondersteunde niveau (low) — providers accepteren alleen low/medium/high; elke andere waarde wordt naar low omgezet.";
      default:
        return 'Reasoning effort for this run. Overrides the per-specialist setting and the global plugin property AI_Assistant_ReasoningEffort. "Default" = use the configured property (send nothing when none is set). "Off" sends the lowest level the provider supports (low) — providers only accept low/medium/high, so any other value is mapped to low and a request is never rejected.';
    }
  }

  /** Localized label for a reasoning-effort option; the "default" option shows the configured value
   *  (the effective default) when one is set. */
  reasoningEffortOptionLabel(option: string): string {
    switch (option) {
      case "default": {
        const configured = this.configuredReasoningEffort;
        const base =
          this.uiLang === "de"
            ? "Standard"
            : this.uiLang === "it"
              ? "Predefinito"
              : this.uiLang === "nl"
                ? "Standaard"
                : "Default";
        return configured !== "default" ? `${base} (${configured})` : base;
      }
      case "low":
        return this.uiLang === "de"
          ? "Niedrig"
          : this.uiLang === "it"
            ? "Basso"
            : this.uiLang === "nl"
              ? "Laag"
              : "Low";
      case "medium":
        return this.uiLang === "de"
          ? "Mittel"
          : this.uiLang === "it"
            ? "Medio"
            : this.uiLang === "nl"
              ? "Gemiddeld"
              : "Medium";
      case "high":
        return this.uiLang === "de" ? "Hoch" : this.uiLang === "it" ? "Alto" : this.uiLang === "nl" ? "Hoog" : "High";
      case "off":
        // The lowest level the provider supports — providers reject anything outside
        // low/medium/high, so "off" is honest about being a minimum, not a true disable.
        return this.uiLang === "de"
          ? "Aus (Minimum)"
          : this.uiLang === "it"
            ? "Disattivato (minimo)"
            : this.uiLang === "nl"
              ? "Uit (minimum)"
              : "Off (minimum)";
      default:
        return option;
    }
  }

  /** Persists the Bürgerservice field-naming switch state when the user toggles it. */
  onUseBuergerserviceNamingChange(use: boolean): void {
    this.useBuergerserviceNaming = use;
    try {
      localStorage.setItem(this.USE_BUERGERSERVICE_NAMING_KEY, use ? "1" : "0");
    } catch {
      // ignore storage errors
    }
  }

  /** Localized label for the Bürgerservice-naming switch, following the Formcycle UI language. */
  get buergerserviceSwitchLabel(): string {
    const lang = (window as unknown as { XFC_METADATA?: { currentLanguage?: string } })?.XFC_METADATA?.currentLanguage;
    switch (lang) {
      case "de":
        return "Bürgerservice-Benennung";
      case "it":
        return "Denominazione Bürgerservice";
      case "nl":
        return "Bürgerservice-naamgeving";
      default:
        return "Bürgerservice naming";
    }
  }

  /** Localized label for the "Nicht installierte Elemente erstellen" switch. */
  get allowUninstalledSwitchLabel(): string {
    const lang = (window as unknown as { XFC_METADATA?: { currentLanguage?: string } })?.XFC_METADATA?.currentLanguage;
    switch (lang) {
      case "de":
        return "Nicht installierte Elemente erstellen";
      case "it":
        return "Crea elementi non installati";
      case "nl":
        return "Niet-geïnstalleerde elementen maken";
      default:
        return "Create non-installed elements";
    }
  }

  /** Localized label for the "Ask all" clarification switch. */
  get askAllSwitchLabel(): string {
    switch (this.uiLang) {
      case "de":
        return "Alle Fragen";
      case "it":
        return "Tutte le domande";
      case "nl":
        return "Alle vragen";
      default:
        return "Ask all";
    }
  }

  /** Localized tooltip for the "Ask all" clarification switch. */
  get askAllSwitchTitle(): string {
    switch (this.uiLang) {
      case "de":
        return "Alle Rückfragen in einer einzigen Runde stellen. Aus (Standard) = die KI stellt höchstens 3 Fragen pro Runde und kann später weitere Fragen stellen.";
      case "it":
        return "Poni tutte le domande di chiarimento in un'unica tornata. Disattivato (predefinito) = l'IA pone al massimo 3 domande per tornata e può chiederne altre in seguito.";
      case "nl":
        return "Stel alle verduidelijkingsvragen in één enkele ronde. Uit (standaard) = de AI stelt maximaal 3 vragen per ronde en kan later meer vragen stellen.";
      default:
        return "Ask ALL clarification questions in one single round. Off (default) = the AI asks at most 3 questions per round and may ask further questions in later rounds.";
    }
  }

  /** Persists the "Résumé" post-inference switch state when the user toggles it. */
  onResumeChange(use: boolean): void {
    this.resumeEnabled = use;
    try {
      localStorage.setItem(this.USE_RESUME_KEY, use ? "1" : "0");
    } catch {
      // ignore storage errors
    }
  }

  /** Localized label for the "Résumé" post-inference switch. */
  get resumeSwitchLabel(): string {
    switch (this.uiLang) {
      case "de":
        return "Résumé";
      case "it":
        return "Riepilogo";
      case "nl":
        return "Samenvatting";
      default:
        return "Résumé";
    }
  }

  /** Localized tooltip for the "Résumé" post-inference switch. */
  get resumeSwitchTitle(): string {
    switch (this.uiLang) {
      case "de":
        return "Nach jeder Ausführung ein Résumé erstellen, das erklärt, was die KI gerade gemacht hat. An (Standard) = die Zusammenfassung wird im Chat-Popup angezeigt, in dem du Folgefragen stellen kannst.";
      case "it":
        return "Crea un riepilogo dopo ogni esecuzione che spieghi cosa ha appena fatto l'IA. On (predefinito) = il riepilogo viene mostrato nel popup di chat, dove puoi porre domande di follow-up.";
      case "nl":
        return "Maak na elke uitvoering een samenvatting die uitlegt wat de AI zojuist heeft gedaan. Aan (standaard) = de samenvatting wordt getoond in de chat-popup, waar je vervolgvragen kunt stellen.";
      default:
        return "After every inference, generate a résumé explaining what the AI just did. On (default) = the summary appears in the chat popup, where you can place follow-up prompts.";
    }
  }

  /** Toast text shown after a single clarification question was copied. */
  get questionCopiedToast(): string {
    switch (this.uiLang) {
      case "de":
        return "Frage in die Zwischenablage kopiert";
      case "it":
        return "Domanda copiata negli appunti";
      case "nl":
        return "Vraag naar het klembord gekopieerd";
      default:
        return "Question copied to clipboard";
    }
  }

  /** Toast text shown after all clarification questions were copied. */
  get allQuestionsCopiedToast(): string {
    switch (this.uiLang) {
      case "de":
        return "Alle Fragen in die Zwischenablage kopiert";
      case "it":
        return "Tutte le domande copiate negli appunti";
      case "nl":
        return "Alle vragen naar het klembord gekopieerd";
      default:
        return "All questions copied to clipboard";
    }
  }

  /** Fallback window.prompt title when the Clipboard API is unavailable (single question). */
  get copyQuestionPromptTitle(): string {
    switch (this.uiLang) {
      case "de":
        return "Diese Frage kopieren";
      case "it":
        return "Copia questa domanda";
      case "nl":
        return "Deze vraag kopiëren";
      default:
        return "Copy this question";
    }
  }

  /** Fallback window.prompt title when the Clipboard API is unavailable (all questions). */
  get copyQuestionsPromptTitle(): string {
    switch (this.uiLang) {
      case "de":
        return "Die Fragen kopieren";
      case "it":
        return "Copia le domande";
      case "nl":
        return "De vragen kopiëren";
      default:
        return "Copy the questions";
    }
  }

  /** Localized label above the free-text answer field of the clarification dialog. */
  get clarificationAnswerLabel(): string {
    switch (this.uiLang) {
      case "de":
        return "Ihre Antwort(en)";
      case "it":
        return "Le tue risposte";
      case "nl":
        return "Uw antwoord(en)";
      default:
        return "Your answer(s)";
    }
  }

  /** Localized placeholder of the free-text answer field. */
  get clarificationAnswerPlaceholder(): string {
    switch (this.uiLang) {
      case "de":
        return "Antwort(en) hier eintippen oder diktieren — Sie können alle Fragen auf einmal beantworten.";
      case "it":
        return "Digita o detta le tue risposte qui — puoi rispondere a tutte le domande in una volta.";
      case "nl":
        return "Typ of dicteer hier uw antwoord(en) — u kunt alle vragen in één keer beantwoorden.";
      default:
        return "Type or dictate your answer(s) here — you can answer all questions at once.";
    }
  }

  /** Localized hint explaining that selections and free text can be mixed. */
  get clarificationMixHint(): string {
    switch (this.uiLang) {
      case "de":
        return "Sie können die Optionen oben auswählen und/oder Ihre Entscheidung als Text eingeben (auch gemischt, z. B. „Alle Felder zu XY: erste Option“). Bleibt etwas offen, fragt die KI gezielt nach.";
      case "it":
        return "Puoi selezionare le opzioni sopra e/o digitare la tua decisione come testo (anche misto, ad es. «Tutti i campi su XY: prima opzione»). Se qualcosa resta aperto, l'IA te lo chiederà di nuovo.";
      case "nl":
        return "U kunt hierboven opties selecteren en/of uw beslissing als tekst typen (ook gemengd, bijv. „Alle velden over XY: eerste optie”). Blijft er iets open, dan vraagt de AI daar gericht naar.";
      default:
        return 'You can select the options above and/or type your decision as text (also mixed, e.g. "All fields about XY: first option"). Anything left open will be asked again by the AI.';
    }
  }

  /** Localized label of the submit button in the clarification dialog. */
  get clarificationSendButton(): string {
    switch (this.uiLang) {
      case "de":
        return "Antworten senden";
      case "it":
        return "Invia risposte";
      case "nl":
        return "Antwoorden verzenden";
      default:
        return "Send answers";
    }
  }

  /** Localized placeholder of the >3-options dropdown. */
  get clarificationSelectPlaceholder(): string {
    switch (this.uiLang) {
      case "de":
        return "Option auswählen…";
      case "it":
        return "Seleziona un'opzione…";
      case "nl":
        return "Optie selecteren…";
      default:
        return "Select an option…";
    }
  }

  /** Localized tooltip for a multi-select clarification option. */
  get clarificationMultiSelectHint(): string {
    switch (this.uiLang) {
      case "de":
        return "Alle zutreffenden auswählen — erneut klicken zum Abwählen";
      case "it":
        return "Seleziona tutte le opzioni applicabili — clicca di nuovo per deselezionare";
      case "nl":
        return "Selecteer alle toepasselijke opties — klik opnieuw om te deselecteren";
      default:
        return "Select all that apply — click again to deselect";
    }
  }

  /** Localized tooltip for a single-select clarification option. */
  get clarificationSingleSelectHint(): string {
    switch (this.uiLang) {
      case "de":
        return "Eine Option auswählen";
      case "it":
        return "Seleziona un'opzione";
      case "nl":
        return "Selecteer één optie";
      default:
        return "Select one option";
    }
  }

  /** Localized tooltip for the clarification header drag handle. */
  get clarificationDropAllTitle(): string {
    switch (this.uiLang) {
      case "de":
        return "Kopfzeile in einen E-Mail-Entwurf (z. B. Outlook) ziehen, um ALLE Fragen einzufügen";
      case "it":
        return "Trascina l'intestazione in una bozza e-mail (ad es. Outlook) per inserire TUTTE le domande";
      case "nl":
        return "Sleep de koptekst naar een e-mailconcept (bijv. Outlook) om ALLE vragen in te voegen";
      default:
        return "Drag the header into an email draft (e.g. Outlook) to insert ALL questions";
    }
  }

  /** Localized tooltip for dragging a single clarification question. */
  get clarificationDropQuestionTitle(): string {
    switch (this.uiLang) {
      case "de":
        return "Diese Frage in einen E-Mail-Entwurf (z. B. Outlook) ziehen, um den Fragetext einzufügen";
      case "it":
        return "Trascina questa domanda in una bozza e-mail (ad es. Outlook) per inserire il testo della domanda";
      case "nl":
        return "Sleep deze vraag naar een e-mailconcept (bijv. Outlook) om de vraagtekst in te voegen";
      default:
        return "Drag this question into an email draft (e.g. Outlook) to insert the question text";
    }
  }

  /** Localized title of the "copy all questions" button (not yet copied). */
  get clarificationCopyAllTitle(): string {
    switch (this.uiLang) {
      case "de":
        return "ALLE Fragen in die Zwischenablage kopieren (wie Drag & Drop)";
      case "it":
        return "Copia TUTTE le domande negli appunti (come il drag & drop)";
      case "nl":
        return "ALLE vragen naar het klembord kopiëren (zoals slepen en neerzetten)";
      default:
        return "Copy ALL questions to the clipboard (like the drag & drop)";
    }
  }

  /** Localized title of the "copy this question" button (not yet copied). */
  get clarificationCopyQuestionTitle(): string {
    switch (this.uiLang) {
      case "de":
        return "Diese Frage (mit ihren Optionen) kopieren, um sie in eine E-Mail einzufügen";
      case "it":
        return "Copia questa domanda (con le sue opzioni) per incollarla in un'e-mail";
      case "nl":
        return "Deze vraag (met opties) kopiëren om in een e-mail te plakken";
      default:
        return "Copy this question (with its options) so you can paste it into an email";
    }
  }

  /** Localized "copied" state label for the copy buttons. */
  get clarificationCopiedLabel(): string {
    switch (this.uiLang) {
      case "de":
        return "Kopiert";
      case "it":
        return "Copiato";
      case "nl":
        return "Gekopieerd";
      default:
        return "Copied";
    }
  }

  /**
   * Persists the "Nicht installierte Elemente erstellen" switch state and — because toggling the
   * switch REPLACES the current per-element settings with a preset — also resets the checks:
   * turning the switch ON checks every element, turning it OFF checks only the installed ones.
   */
  onAllowUninstalledElementsChange(use: boolean): void {
    this.allowUninstalledElements = use;
    this.markElementsConfigured();
    try {
      localStorage.setItem(this.ALLOW_UNINSTALLED_KEY, use ? "1" : "0");
    } catch {
      // ignore storage errors
    }
    // Ensure the catalog is loaded (fetching it if needed) so the preset can be applied — otherwise
    // an empty allowed-set would filter EVERY element out on the next run.
    void this.ensureElementsLoaded().then(() => this.applySwitchPreset());
  }

  /** Opens the element-picker dialog, loading the catalog (with availability) if not loaded yet. */
  openElementSettings(): void {
    this.elementSettingsVisible = true;
    // Opening the dialog alone does NOT reset the user's per-element settings — only toggling the
    // switch does. On the very first use the catalog load establishes the baseline (see
    // ensureElementsLoaded), afterwards the persisted manual checks are preserved.
    void this.ensureElementsLoaded();
  }

  /** Closes the element-picker dialog (visibility changes). */
  onElementSettingsVisibleChange(visible: boolean): void {
    this.elementSettingsVisible = visible;
  }

  /**
   * Loads the catalog of all known Formcycle widgets / workflow nodes / workflow triggers together
   * with their installed-status from the backend (once), then invokes [onLoaded]. When the user has
   * never configured the allowed sets yet, the loaded catalog also establishes the baseline from the
   * current switch state (ON → everything checked; OFF → installed only).
   */
  private ensureElementsLoaded(): Promise<void> {
    if (this.widgetElements.length > 0 || this.nodeElements.length > 0) {
      return Promise.resolve(); // already loaded
    }
    if (this.elementsLoadPromise) {
      return this.elementsLoadPromise; // a load is already in flight — await it
    }
    this.elementsLoading = true;
    this.elementsLoadPromise = new Promise<void>((resolve) => {
      getJQuery().ajax({
        url: `${this.baseUrl}plugin?name=CodBi_AICodBiAssistant`,
        type: "GET",
        headers: { "X-Action": "AvailableElements" },
        success: (response: unknown) => {
          this.elementsLoading = false;
          this.elementsLoadPromise = null;
          const payload = (response ?? {}) as {
            widgets?: Array<{ id?: unknown; name?: unknown; available?: unknown }>;
            nodes?: Array<{ id?: unknown; name?: unknown; available?: unknown }>;
            triggers?: Array<{ id?: unknown; name?: unknown; available?: unknown }>;
          };
          this.widgetElements = this.normalizeElementList(payload.widgets);
          this.nodeElements = this.normalizeElementList(payload.nodes);
          this.triggerElements = this.normalizeElementList(payload.triggers);
          // First-ever use (no persisted settings): establish the baseline from the switch state — a
          // fresh user with the switch ON keeps the current "everything allowed" behaviour, a user
          // who turned it OFF starts with only the installed elements checked.
          if (!this.elementsConfigured) {
            this.applySwitchPreset();
          }
          this.cdr.markForCheck();
          resolve();
        },
        error: () => {
          this.elementsLoading = false;
          this.elementsLoadPromise = null;
          // Fall back to "everything allowed" (current behaviour) when the catalog cannot be loaded:
          // keep the element lists empty AND reset the configured flag so no allowed-lists are sent
          // (an empty list would filter every element out on the next run).
          this.widgetElements = [];
          this.nodeElements = [];
          this.triggerElements = [];
          this.elementsConfigured = false;
          try {
            localStorage.removeItem(this.ELEMENTS_CONFIGURED_KEY);
          } catch {
            // ignore storage errors
          }
          this.cdr.markForCheck();
          resolve();
        },
      });
    });
    return this.elementsLoadPromise;
  }

  /**
   * Applies the current switch state as the checked-set preset: switch ON → check every element;
   * switch OFF → check only the installed (available) ones. This is what REPLACES the user's manual
   * per-element settings whenever the switch is toggled.
   */
  private applySwitchPreset(): void {
    if (this.allowUninstalledElements) {
      this.checkAllElements();
    } else {
      this.checkAvailableElements();
    }
  }

  /** Maps the backend catalog entries to the frontend shape ({id, name, available}). */
  private normalizeElementList(
    list: Array<{ id?: unknown; name?: unknown; available?: unknown }> | undefined,
  ): Array<{ id: string; name: string; available: boolean }> {
    return (list ?? [])
      .map((e) => ({
        id: String(e.id ?? "").trim(),
        name: String(e.name ?? e.id ?? "").trim(),
        available: e.available === true,
      }))
      .filter((e) => e.id.length > 0);
  }

  /** Whether the given element (by category + id) is currently checked (allowed). */
  isElementChecked(category: "widgets" | "nodes" | "triggers", id: string): boolean {
    const set = this.allowedSetFor(category);
    return set.has(id);
  }

  /** Toggles an element's checked state and persists the change. */
  toggleElement(category: "widgets" | "nodes" | "triggers", id: string, event: Event): void {
    const checked = (event.target as HTMLInputElement | null)?.checked ?? false;
    this.markElementsConfigured();
    const set = this.allowedSetFor(category);
    if (checked) {
      set.add(id);
    } else {
      set.delete(id);
    }
    this.persistAllowedElementSets();
  }

  /** Checks every widget, node and trigger (the "switch ON" preset). */
  checkAllElements(): void {
    this.markElementsConfigured();
    this.widgetElements.forEach((e) => this.allowedWidgets.add(e.id));
    this.nodeElements.forEach((e) => this.allowedNodes.add(e.id));
    this.triggerElements.forEach((e) => this.allowedTriggers.add(e.id));
    this.persistAllowedElementSets();
  }

  /** Checks only the installed (available) widgets, nodes and triggers (the "switch OFF" preset). */
  checkAvailableElements(): void {
    this.markElementsConfigured();
    this.widgetElements.forEach((e) => {
      if (e.available) this.allowedWidgets.add(e.id);
      else this.allowedWidgets.delete(e.id);
    });
    this.nodeElements.forEach((e) => {
      if (e.available) this.allowedNodes.add(e.id);
      else this.allowedNodes.delete(e.id);
    });
    this.triggerElements.forEach((e) => {
      if (e.available) this.allowedTriggers.add(e.id);
      else this.allowedTriggers.delete(e.id);
    });
    this.persistAllowedElementSets();
  }

  /** The allowed set for the given element category. */
  private allowedSetFor(category: "widgets" | "nodes" | "triggers"): Set<string> {
    switch (category) {
      case "widgets":
        return this.allowedWidgets;
      case "nodes":
        return this.allowedNodes;
      default:
        return this.allowedTriggers;
    }
  }

  /** Restores the persisted per-element allowed sets from localStorage. */
  private restoreAllowedElementSets(): void {
    this.allowedWidgets = this.readAllowedSet(this.ALLOWED_WIDGETS_KEY);
    this.allowedNodes = this.readAllowedSet(this.ALLOWED_NODES_KEY);
    this.allowedTriggers = this.readAllowedSet(this.ALLOWED_TRIGGERS_KEY);
    try {
      this.elementsConfigured = localStorage.getItem(this.ELEMENTS_CONFIGURED_KEY) === "1";
    } catch {
      // ignore storage errors
    }
  }

  /** Marks the allowed-element sets as user-configured (persisted), so they are sent on each run. */
  private markElementsConfigured(): void {
    this.elementsConfigured = true;
    try {
      localStorage.setItem(this.ELEMENTS_CONFIGURED_KEY, "1");
    } catch {
      // ignore storage errors
    }
  }

  /** Reads a persisted allowed set (JSON array) from localStorage. */
  private readAllowedSet(key: string): Set<string> {
    try {
      const raw = localStorage.getItem(key);
      if (!raw) return new Set<string>();
      const arr = JSON.parse(raw) as unknown;
      if (!Array.isArray(arr)) return new Set<string>();
      return new Set(arr.filter((v): v is string => typeof v === "string" && v.length > 0));
    } catch {
      return new Set<string>();
    }
  }

  /** Persists the per-element allowed sets to localStorage. */
  private persistAllowedElementSets(): void {
    try {
      localStorage.setItem(this.ALLOWED_WIDGETS_KEY, JSON.stringify([...this.allowedWidgets]));
      localStorage.setItem(this.ALLOWED_NODES_KEY, JSON.stringify([...this.allowedNodes]));
      localStorage.setItem(this.ALLOWED_TRIGGERS_KEY, JSON.stringify([...this.allowedTriggers]));
    } catch {
      // ignore storage errors
    }
  }

  /** Adds the checked (allowed) element lists to the phase-2 request so the backend filters the
   *  transmitted widget/node/trigger reference sections accordingly. When the switch is ON the AI may
   *  create anything (no lists are sent → no restriction); when it is OFF only the checked elements
   *  are transmitted. The lists are only sent once the catalog is loaded so they are meaningful. */
  private appendAllowedElements(data: Record<string, string>): void {
    // Switch ON = current behaviour: the AI may create any node and any widget — no filtering.
    if (this.allowUninstalledElements) return;
    const catalogLoaded =
      this.widgetElements.length > 0 || this.nodeElements.length > 0 || this.triggerElements.length > 0;
    if (!catalogLoaded) return;
    // Switch OFF: only AVAILABLE (installed) elements may be transmitted. A checked non-installed
    // element (e.g. the ePayBL node) is only usable when the switch is ON — so even a stale or
    // manual check of an unavailable element is NOT sent while the switch is OFF. This is the
    // actual guarantee behind "Nicht installierte Elemente erstellen".
    const availableOnly = (list: Array<{ id: string; available: boolean }>, set: Set<string>): string[] =>
      [...set].filter((id) => list.some((e) => e.id === id && e.available));
    data["allowedWidgets"] = JSON.stringify(availableOnly(this.widgetElements, this.allowedWidgets));
    data["allowedNodes"] = JSON.stringify(availableOnly(this.nodeElements, this.allowedNodes));
    data["allowedTriggers"] = JSON.stringify(availableOnly(this.triggerElements, this.allowedTriggers));
  }

  private loadModelsAndOpen(): void {
    if (this.models.length === 0) {
      this.restoreCachedModels();
    }
    if (this.models.length > 0) {
      // Keep the persisted selection only while the model is still offered (a specialist may have
      // been disabled on the CodBi AI config page).
      const saved = this.loadModelCookie();
      this.selectedModel = saved && this.models.some((m) => m.id === saved) ? saved : (this.models[0]?.id ?? null);
      // Do not re-open the dialog when the user dismissed it while the request was in flight.
      if (!this.dialogDismissed) {
        this.visible = true;
        this.forceAssistantOnScreen();
        // Re-maximize the dialog when it was closed/reloaded while maximized.
        this.restoreMaximized();
        // Re-open the change-log panel if the user left it open the last time (persisted).
        this.restoreLogOpenState();
      }
      this.cdr.markForCheck();
      return;
    }
    // A request is already fetching the model list (e.g. the log-panel restore racing the Status
    // check) — let it finish instead of firing a duplicate.
    if (this.modelsLoading) return;
    this.modelsLoading = true;
    getJQuery().ajax({
      url: `${this.baseUrl}plugin?name=CodBi_AICodBiAssistant`,
      type: "GET",
      headers: { "X-Action": "Models" },
      success: (response: unknown) => {
        this.modelsLoading = false;
        if (!Array.isArray(response)) {
          this.errorText = (response as { error?: string } | null)?.error ?? "AI service not available.";
        } else {
          const list = response as AiModel[];
          this.models = list;
          this.cacheModels();
          const saved = this.loadModelCookie();
          this.selectedModel = saved && list.some((m) => m.id === saved) ? saved : (list[0]?.id ?? null);
        }
        // Do not re-open the dialog when the user dismissed it while the request was in flight.
        if (!this.dialogDismissed) {
          this.visible = true;
          this.forceAssistantOnScreen();
          if (this.errorText) this.showToast(this.errorText);
          // Re-maximize the dialog when it was closed/reloaded while maximized.
          this.restoreMaximized();
          // Re-open the change-log panel if the user left it open the last time (persisted).
          this.restoreLogOpenState();
        }
        this.cdr.markForCheck();
      },
      error: (xhr: unknown) => {
        this.modelsLoading = false;
        const jq = xhr as { responseJSON?: { error?: string }; statusText?: string };
        this.errorText = jq.responseJSON?.error ?? jq.statusText ?? "AI service not available.";
        // Do not re-open the dialog when the user dismissed it while the request was in flight.
        if (!this.dialogDismissed) {
          this.visible = true;
          this.forceAssistantOnScreen();
          this.showToast(this.errorText);
        }
        this.cdr.markForCheck();
      },
    });
  }

  /** Restores the AI model list from sessionStorage when present (covers the Angular host being
   *  re-created on reopen), so a reopen does not wait on the models AJAX. Returns true on restore. */
  private restoreCachedModels(): boolean {
    if (this.models.length > 0) return true;
    try {
      const raw = sessionStorage.getItem(AiAssistant.MODELS_CACHE_KEY);
      if (!raw) return false;
      const parsed = JSON.parse(raw) as unknown;
      // Only the timestamped format is trusted. A legacy bare-array cache has no age and is
      // treated as stale, so it is refreshed through the Models endpoint.
      if (!parsed || typeof parsed !== "object" || Array.isArray(parsed)) return false;
      const entry = parsed as { t?: unknown; models?: unknown };
      const writtenAt = typeof entry.t === "number" ? entry.t : 0;
      if (Date.now() - writtenAt > AiAssistant.MODELS_CACHE_TTL_MS) return false;
      if (!Array.isArray(entry.models)) return false;
      const list = entry.models.filter(
        (m): m is AiModel => !!m && typeof m === "object" && typeof (m as { id?: unknown }).id === "string",
      );
      if (list.length === 0) return false;
      this.models = list;
      const saved = this.loadModelCookie();
      this.selectedModel = saved && list.some((m) => m.id === saved) ? saved : (list[0]?.id ?? null);
      // The cached list is only a fast first paint: refresh it from the backend right away so
      // specialists saved/toggled on the config page are visible after a simple form reload.
      this.refreshModelsInBackground();
      return true;
    } catch {
      return false;
    }
  }

  /**
   * Fetches the current model list from the backend WITHOUT opening the dialog and swaps it in when
   * it arrives. Used after a sessionStorage restore so a config-page change is reflected on the next
   * form reload instead of only after a plugin reload.
   */
  private refreshModelsInBackground(): void {
    if (this.modelsLoading) return;
    this.modelsLoading = true;
    getJQuery().ajax({
      url: `${this.baseUrl}plugin?name=CodBi_AICodBiAssistant`,
      type: "GET",
      headers: { "X-Action": "Models" },
      success: (response: unknown) => {
        this.modelsLoading = false;
        if (!Array.isArray(response)) return;
        const list = response as AiModel[];
        this.models = list;
        this.cacheModels();
        const saved = this.loadModelCookie();
        const currentStillOffered =
          this.selectedModel != null && list.some((m) => m.id === this.selectedModel);
        if (!currentStillOffered) {
          this.selectedModel = saved && list.some((m) => m.id === saved) ? saved : (list[0]?.id ?? null);
        }
        this.cdr.markForCheck();
      },
      error: () => {
        this.modelsLoading = false;
      },
    });
  }

  /** Saves the loaded AI model list to sessionStorage for the next host bootstrap. */
  private cacheModels(): void {
    try {
      sessionStorage.setItem(
        AiAssistant.MODELS_CACHE_KEY,
        JSON.stringify({ t: Date.now(), models: this.models }),
      );
    } catch {
      // ignore storage errors
    }
  }

  /** Ensures the AI models are loaded and a model is selected, WITHOUT opening the assistant dialog
   *  (used on page load / after a workflow-triggered reload so the restored chat can continue
   *  immediately). Invokes [onLoaded] once the models are available (or the load failed). */
  private ensureModelLoaded(onLoaded?: () => void): void {
    if (!this.selectedModel && this.models.length === 0) {
      this.restoreCachedModels();
    }
    if (this.selectedModel) {
      onLoaded?.();
      return;
    }
    if (this.models.length > 0) {
      const saved = this.loadModelCookie();
      this.selectedModel = saved && this.models.some((m) => m.id === saved) ? saved : (this.models[0]?.id ?? null);
      onLoaded?.();
      return;
    }
    getJQuery().ajax({
      url: `${this.baseUrl}plugin?name=CodBi_AICodBiAssistant`,
      type: "GET",
      headers: { "X-Action": "Models" },
      success: (response: unknown) => {
        if (Array.isArray(response)) {
          const list = response as AiModel[];
          this.models = list;
          this.cacheModels();
          const saved = this.loadModelCookie();
          this.selectedModel = saved && list.some((m) => m.id === saved) ? saved : (list[0]?.id ?? null);
        }
        this.cdr.markForCheck();
        onLoaded?.();
      },
      error: () => {
        onLoaded?.();
      },
    });
  }

  /**
   * Applies/removes the robust CLOSED state of the kept-mounted assistant dialog.
   *
   * Hiding uses a stylesheet class with `!important` (see ai-assistant.scss) in addition to the
   * inline styles: PrimeNG re-applies its own inline `display:flex` to the dialog on re-render, so
   * an inline `display:none` alone can be undone and the dialog stays visible — observed after a
   * form-only inference (no page reload) while the dialog was maximized. A short re-assert loop
   * keeps it hidden even when PrimeNG re-renders the dialog right after the close (maximize
   * transition / change-log re-render). Ticks are skipped once the dialog was reopened.
   */
  private applyDialogHidden(hidden: boolean): void {
    const apply = (): void => {
      const el = document.querySelector(`.${AiAssistant.DIALOG_STYLE_CLASS}`) as HTMLElement | null;
      if (!el) return;
      const mask = el.closest(".p-dialog-mask") as HTMLElement | null;
      if (hidden) {
        el.classList.add(AiAssistant.DIALOG_HIDDEN_CLASS);
        el.style.display = "none";
        el.style.pointerEvents = "none";
        if (mask) {
          mask.style.display = "none";
          mask.style.pointerEvents = "none";
        }
      } else {
        el.classList.remove(AiAssistant.DIALOG_HIDDEN_CLASS);
        el.style.display = "";
        el.style.pointerEvents = "";
        if (mask) {
          mask.style.display = "";
          mask.style.pointerEvents = "";
        }
      }
    };
    apply();
    if (hidden) {
      for (const delay of [0, 120, 400, 900]) {
        setTimeout(() => {
          if (this.dialogHidden) apply();
        }, delay);
      }
    }
  }

  close(): void {
    // Keep the dialog MOUNTED: DO NOT set `visible=false` — that is what makes PrimeNG remove the
    // dialog from the DOM, which then triggers the host re-bootstrap/re-mount on the next open
    // (the 2-3s reopening). Instead keep `visible=true` and hide the element purely via CSS
    // (display:none / pointer-events:none), so a reopen is a fast, pure CSS flip.
    this.dialogHidden = true;
    this.dialogDismissed = true;
    this.applyDialogHidden(true);
    // The maximized graph lives in its own body-appended dialog; close it with the chat so it can
    // never stay open (and keep a modal mask over the designer) after the chat is hidden.
    this.closeHistoryGraph();
    // Remember the maximized state so a dialog closed while maximized reopens maximized.
    this.persistMaximized();
    this.cdr.markForCheck();
    // The dialog is kept MOUNTED (hidden via display:none), and PrimeNG nests the dialog inside its
    // mask — so removing the mask here would destroy the dialog we just kept mounted. Only remove a
    // mask that is genuinely orphaned (no mounted dialog underneath it).
    setTimeout(() => {
      if (!document.querySelector(`.${AiAssistant.DIALOG_STYLE_CLASS}`)) {
        this.removeOverlayMask(".cb-ai-assistant-mask");
      }
      if (!document.querySelector(".cb-prompt-manager-dialog")) {
        this.removeOverlayMask(".cb-prompt-manager-mask");
      }
    }, 0);
  }

  /** Forces the assistant dialog back fully inside the viewport shortly after it opens (guards
   *  against a stale/off-screen saved position leaving the header unreachable). Re-checks a few
   *  times until the dialog has actually rendered (a clamp before layout measures a 0×0 rect and
   *  does nothing), and once more shortly after so a late position restore is corrected too. */
  private forceAssistantOnScreen(): void {
    let attempts = 0;
    const tryClamp = (): void => {
      attempts++;
      const el = document.querySelector(`.${AiAssistant.DIALOG_STYLE_CLASS}`) as HTMLElement | null;
      if (el) {
        const rect = el.getBoundingClientRect();
        if (rect.width > 0 && rect.height > 0) {
          clampRenderedToViewport(AiAssistant.DIALOG_STYLE_CLASS);
          if (attempts === 1) setTimeout(tryClamp, 200);
          return;
        }
      }
      if (attempts < 10) setTimeout(tryClamp, 80);
    };
    setTimeout(tryClamp, 0);
  }

  onModelChange(modelId: string): void {
    this.selectedModel = modelId;
    if (modelId) {
      this.saveModelCookie(modelId);
    }
  }
  // #endregion Open / close

  // #region Attachment
  /**
   * What the attachment picker accepts. The BACKEND decides what it can actually read (see
   * `DocumentIngestion`); this list only spares the user a pointless upload. Word/Excel/PowerPoint
   * files are ZIP+XML and are converted to text server-side, images and PDFs are rasterised, and an
   * archive is expanded entry by entry.
   */
  private static readonly ATTACHMENT_ACCEPT = [
    ".pdf",
    ".png",
    ".jpg",
    ".jpeg",
    ".webp",
    ".gif",
    ".bmp",
    ".tif",
    ".tiff",
    ".docx",
    ".odt",
    ".rtf",
    ".xlsx",
    ".ods",
    ".pptx",
    ".txt",
    ".md",
    ".csv",
    ".tsv",
    ".json",
    ".xml",
    ".xsd",
    ".html",
    ".htm",
    ".svg",
    ".zip",
    ".tar",
    ".gz",
    ".tgz",
    "image/*",
    "application/pdf",
  ].join(",");

  /** Upper bound of files that may be attached to one prompt (keeps the request size sane). */
  private static readonly MAX_ATTACHMENTS = 10;

  /** Per-file size limit (matches the single-attachment limit used before). */
  private static readonly MAX_ATTACHMENT_BYTES = 10 * 1024 * 1024;

  /** The MIME types the backend reads directly. An empty/misleading type falls back to the extension. */
  private static readonly ATTACHMENT_MIME_TYPES = [
    "image/png",
    "image/jpeg",
    "image/webp",
    "image/gif",
    "image/bmp",
    "image/x-ms-bmp",
    "image/tiff",
    "application/pdf",
    "application/vnd.openxmlformats-officedocument.wordprocessingml.document",
    "application/vnd.oasis.opendocument.text",
    "application/rtf",
    "text/rtf",
    "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet",
    "application/vnd.oasis.opendocument.spreadsheet",
    "application/vnd.openxmlformats-officedocument.presentationml.presentation",
    "text/plain",
    "text/markdown",
    "text/csv",
    "text/tab-separated-values",
    "application/json",
    "application/xml",
    "text/xml",
    "text/html",
    "image/svg+xml",
    "application/zip",
    "application/x-zip-compressed",
    "application/gzip",
    "application/x-gzip",
    "application/x-tar",
    "application/x-gtar",
  ];

  /** The extensions the backend reads, used when the browser reports no usable MIME type. */
  private static readonly ATTACHMENT_EXTENSIONS = [
    "pdf",
    "png",
    "jpg",
    "jpeg",
    "webp",
    "gif",
    "bmp",
    "tif",
    "tiff",
    "docx",
    "odt",
    "rtf",
    "xlsx",
    "ods",
    "pptx",
    "txt",
    "md",
    "csv",
    "tsv",
    "json",
    "xml",
    "xsd",
    "html",
    "htm",
    "svg",
    "zip",
    "tar",
    "gz",
    "tgz",
  ];

  /** True when [file] is something the backend can turn into form information. */
  private static isSupportedAttachment(file: File): boolean {
    if (AiAssistant.ATTACHMENT_MIME_TYPES.includes(file.type)) return true;
    const extension = file.name.includes(".") ? file.name.split(".").pop()!.toLowerCase() : "";
    return AiAssistant.ATTACHMENT_EXTENSIONS.includes(extension);
  }

  /**
   * True when the BROWSER can render the document to page images.
   *
   * That is PDF (PDF.js, one image per page) and SVG (drawn onto a canvas). Nothing else: a
   * Word/Excel/ODT/ZIP/TIFF file cannot be rendered by a browser, so for those the server decides
   * per page (text extraction, archive expansion, TIFF splitting) and the rasterise switch has no
   * meaning - which is why it switches itself off and is locked.
   */
  private static isRasterizable(file: File): boolean {
    if (file.type === "application/pdf" || file.type === "image/svg+xml") return true;
    return /\.(pdf|svg)$/i.test(file.name);
  }

  /**
   * Whether a rasterisable attachment is uploaded as PAGE IMAGES.
   *
   * ON  - the page is rendered in the browser and the AI sees the layout (vision).
   * OFF - the document is uploaded unchanged and the SERVER extracts its TEXT per page
   *       (exact labels/checkbox glyphs, a fraction of the tokens) and only rasterises the pages
   *       that have no text layer.
   */
  rasterizeAttachment = false;

  /** The switch is only usable while at least one document the browser can render is attached. */
  get canRasterizeAttachment(): boolean {
    return this.attachedFiles.some((file) => AiAssistant.isRasterizable(file));
  }

  /**
   * Turns rasterisation on/off. Turning it ON is only accepted while a rasterisable document is
   * attached - otherwise the UI would promise something the browser cannot do.
   */
  onRasterizeToggle(value: boolean): void {
    this.rasterizeAttachment = value && this.canRasterizeAttachment;
    this.cdr.markForCheck();
  }

  /** Label of the rasterise switch. */
  get rasterizeLabel(): string {
    switch (this.uiLang) {
      case "de":
        return "Rastern";
      case "it":
        return "Rasterizza";
      case "nl":
        return "Rasteren";
      default:
        return "Rasterise";
    }
  }

  /**
   * Short state hint next to the switch: the formats it currently applies to, or why it cannot be
   * used for the attached file. Empty while nothing is attached.
   */
  get rasterizeHint(): string {
    if (this.canRasterizeAttachment) return "PDF, SVG";
    if (this.attachedFiles.length === 0) return "";
    switch (this.uiLang) {
      case "de":
        return "für dieses Format nicht möglich";
      case "it":
        return "non possibile per questo formato";
      case "nl":
        return "niet mogelijk voor dit formaat";
      default:
        return "not possible for this format";
    }
  }

  /** Tooltip of the rasterise switch: which formats it converts, and what happens without it. */
  get rasterizeTooltip(): string {
    switch (this.uiLang) {
      case "de":
        return (
          "Rastern: PDF- und SVG-Seiten werden im Browser in Bilder umgewandelt (eine Bildseite pro " +
          "Druckseite) und als Bilder an die KI geschickt – sie sieht dann das Layout. " +
          "Ohne Rastern wird das Dokument unverändert hochgeladen und der Server liest die TEXTschicht " +
          "seiner Seiten aus (exakte Beschriftungen, deutlich weniger Tokens); Seiten ohne Textschicht " +
          "rastet der Server selbst. " +
          "Nicht rastern lassen sich Word/ODT, Excel/ODS, PowerPoint, Archive (ZIP/TAR/GZ), TIFF und " +
          "Textdateien – für sie ist der Schalter deshalb aus und gesperrt."
        );
      case "it":
        return (
          "Rasterizza: le pagine PDF e SVG vengono convertite in immagini nel browser (una immagine " +
          "per pagina stampata) e inviate all'IA, che ne vede il layout. " +
          "Senza rasterizzazione il documento viene caricato invariato e il server estrae il TESTO " +
          "delle pagine (etichette esatte, molti meno token); le pagine senza livello di testo le " +
          "rasterizza il server. " +
          "Word/ODT, Excel/ODS, PowerPoint, archivi (ZIP/TAR/GZ), TIFF e file di testo non possono " +
          "essere rasterizzati: per questi l'interruttore è disattivato e bloccato."
        );
      case "nl":
        return (
          "Rasteren: PDF- en SVG-pagina's worden in de browser omgezet naar afbeeldingen (één " +
          "afbeelding per afgedrukte pagina) en als afbeelding naar de AI gestuurd, die dan de " +
          "opmaak ziet. " +
          "Zonder rasteren wordt het document ongewijzigd geüpload en leest de server de TEKSTlaag " +
          "van de pagina's uit (exacte labels, veel minder tokens); pagina's zonder tekstlaag " +
          "rastert de server zelf. " +
          "Word/ODT, Excel/ODS, PowerPoint, archieven (ZIP/TAR/GZ), TIFF en tekstbestanden kunnen " +
          "niet gerasterd worden: daarvoor staat de schakelaar uit en is hij vergrendeld."
        );
      default:
        return (
          "Rasterise: PDF and SVG pages are converted to images in the browser (one image per " +
          "printed page) and sent to the AI as images, so it sees the layout. " +
          "Without rasterising the document is uploaded unchanged and the server extracts the TEXT " +
          "layer of its pages (exact labels, far fewer tokens); pages without a text layer are " +
          "rasterised by the server. " +
          "Word/ODT, Excel/ODS, PowerPoint, archives (ZIP/TAR/GZ), TIFF and text files cannot be " +
          "rasterised, so the switch is off and locked for them."
        );
    }
  }

  /** Localised label of the attach button (the dialog used a hardcoded English one). */
  get attachFileLabel(): string {
    switch (this.uiLang) {
      case "de":
        return "Dateien anhängen";
      case "it":
        return "Allega file";
      case "nl":
        return "Bestanden toevoegen";
      default:
        return "Attach files";
    }
  }

  /** Localised tooltip of the attach button: accepted formats + the drag & drop hint. */
  get attachFileTooltip(): string {
    switch (this.uiLang) {
      case "de":
        return (
          "Bis zu 10 Dateien anhängen: PDF, Bild (PNG/JPG/WebP/GIF/BMP/TIFF), Word/ODT, Excel/ODS, " +
          "PowerPoint, Text/CSV/JSON/XML/HTML oder ein Archiv (ZIP/TAR/GZ) – oder die Dateien einfach " +
          "in das Eingabefeld ziehen."
        );
      case "it":
        return (
          "Allega fino a 10 file: PDF, un'immagine (PNG/JPG/WebP/GIF/BMP/TIFF), Word/ODT, Excel/ODS, " +
          "PowerPoint, testo/CSV/JSON/XML/HTML o un archivio (ZIP/TAR/GZ) – oppure trascina i file nel " +
          "campo di input."
        );
      case "nl":
        return (
          "Voeg tot 10 bestanden toe: PDF, afbeelding (PNG/JPG/WebP/GIF/BMP/TIFF), Word/ODT, " +
          "Excel/ODS, PowerPoint, tekst/CSV/JSON/XML/HTML of een archief (ZIP/TAR/GZ) – of sleep de " +
          "bestanden gewoon in het invoerveld."
        );
      default:
        return (
          "Attach up to 10 files: PDF, an image (PNG/JPG/WebP/GIF/BMP/TIFF), Word/ODT, Excel/ODS, " +
          "PowerPoint, text/CSV/JSON/XML/HTML or an archive (ZIP/TAR/GZ) – or simply drag the files " +
          "into the input field."
        );
    }
  }

  /** Localised title of the remove-attachment button. */
  get removeAttachmentTitle(): string {
    switch (this.uiLang) {
      case "de":
        return "Anhang entfernen";
      case "it":
        return "Rimuovi allegato";
      case "nl":
        return "Bijlage verwijderen";
      default:
        return "Remove attachment";
    }
  }

  /**
   * PrimeIcons class for an attachment card's icon tile — mirrors the file-type icons of the
   * Media.MultipleUpload widget (image, PDF, Word/text, spreadsheet, archive, generic file). Images
   * normally show a real thumbnail; the icon is the fallback.
   */
  attachmentIcon(file: File): string {
    const extension = (file.name.split(".").pop() ?? "").toLowerCase();

    if (AiAssistant.isImageFile(file)) return "pi pi-image";

    if (extension === "pdf") return "pi pi-file-pdf";

    if (["doc", "docx", "odt", "rtf", "txt", "md"].includes(extension)) return "pi pi-file-word";

    if (["xls", "xlsx", "csv", "ods"].includes(extension)) return "pi pi-file-excel";

    if (["zip", "rar", "7z", "tar", "gz", "bz2"].includes(extension)) return "pi pi-box";

    return "pi pi-file";
  }

  /** Human readable size of an attached file (e.g. "812 KB"), like the upload widget's card. */
  attachmentSizeLabel(file: File): string {
    const bytes = file.size;

    if (!Number.isFinite(bytes) || bytes <= 0) return "0 B";

    const units = ["B", "KB", "MB", "GB", "TB"];
    const exponent = Math.min(Math.floor(Math.log(bytes) / Math.log(1024)), units.length - 1);
    const value = bytes / 1024 ** exponent;

    return `${value >= 10 || exponent === 0 ? Math.round(value) : value.toFixed(1)} ${units[exponent]}`;
  }

  /**
   * Object URL of an image attachment, used for the card thumbnail. Cached per File; released again
   * when the attachment is removed (or the component is destroyed).
   */
  attachmentThumbnailUrl(file: File): string | null {
    return AiAssistant.isImageFile(file) ? this.ensureAttachmentUrl(file) : null;
  }

  /** The file currently shown in the enlarge preview, as a plain object URL (image or PDF). */
  get attachmentPreviewUrl(): string | null {
    return this.attachmentPreviewFile ? this.ensureAttachmentUrl(this.attachmentPreviewFile) : null;
  }

  /** Sanitised resource URL for the PDF iframe (a plain blob: URL would be rejected there). */
  attachmentPreviewSafeUrl: SafeResourceUrl | null = null;

  get attachmentPreviewIsImage(): boolean {
    return !!this.attachmentPreviewFile && AiAssistant.isImageFile(this.attachmentPreviewFile);
  }

  /** Localised tooltip of a card's thumbnail (opens the enlarge preview). */
  get attachmentPreviewTitle(): string {
    switch (this.uiLang) {
      case "de":
        return "Vorschau vergrößern";
      case "it":
        return "Ingrandisci anteprima";
      case "nl":
        return "Voorbeeld vergroten";
      default:
        return "Enlarge preview";
    }
  }

  /** Shown in the preview dialog for file types a browser cannot render. */
  get attachmentPreviewUnavailable(): string {
    switch (this.uiLang) {
      case "de":
        return "Für diesen Dateityp ist keine Vorschau verfügbar.";
      case "it":
        return "Nessuna anteprima disponibile per questo tipo di file.";
      case "nl":
        return "Geen voorbeeld beschikbaar voor dit bestandstype.";
      default:
        return "No preview is available for this file type.";
    }
  }

  /** Localised labels of the preview's navigation/remove controls. */
  private static readonly PREVIEW_TEXTS = {
    de: { prev: "Vorherige Datei", next: "Nächste Datei", remove: "Entfernen" },
    it: { prev: "File precedente", next: "File successivo", remove: "Rimuovi" },
    nl: { prev: "Vorig bestand", next: "Volgend bestand", remove: "Verwijderen" },
    en: { prev: "Previous file", next: "Next file", remove: "Remove" },
  };

  private get previewTexts(): { prev: string; next: string; remove: string } {
    const lang = this.uiLang as keyof typeof AiAssistant.PREVIEW_TEXTS;
    return AiAssistant.PREVIEW_TEXTS[lang] ?? AiAssistant.PREVIEW_TEXTS.en;
  }

  get attachmentPreviousTitle(): string {
    return this.previewTexts.prev;
  }

  get attachmentNextTitle(): string {
    return this.previewTexts.next;
  }

  /** Localised text of the preview's remove button (the tooltip reuses removeAttachmentTitle). */
  get attachmentRemoveLabel(): string {
    return this.previewTexts.remove;
  }

  /** Index of the previewed file inside the attachment list (-1 while the preview is closed). */
  get attachmentPreviewIndex(): number {
    return this.attachmentPreviewFile ? this.attachedFiles.indexOf(this.attachmentPreviewFile) : -1;
  }

  /** Moves the preview by [step] files (-1 = previous, +1 = next), wrapping like the upload widget. */
  navigateAttachment(step: number): void {
    const length = this.attachedFiles.length;
    const index = this.attachmentPreviewIndex;
    if (index < 0 || length < 2) return;
    this.openAttachmentPreview(this.attachedFiles[(index + step + length) % length]);
  }

  /**
   * Removes the previewed file and keeps the preview open on the next remaining attachment —
   * exactly like the Media.MultipleUpload lightbox, which stays in the same view after a removal.
   */
  removePreviewAttachment(): void {
    const file = this.attachmentPreviewFile;
    if (!file) return;

    const index = this.attachmentPreviewIndex;
    this.removeAttachment(file);

    if (this.attachedFiles.length === 0) return;

    const nextIndex = Math.min(Math.max(index, 0), this.attachedFiles.length - 1);
    this.openAttachmentPreview(this.attachedFiles[nextIndex]);
  }

  /** Opens the enlarge preview for [file] (image, PDF, or an icon + name placeholder). */
  openAttachmentPreview(file: File): void {
    this.attachmentPreviewFile = file;
    const url = this.ensureAttachmentUrl(file);
    this.attachmentPreviewSafeUrl =
      url && AiAssistant.isPdfFile(file) ? this.sanitizer.bypassSecurityTrustResourceUrl(url) : null;
    this.cdr.markForCheck();
  }

  closeAttachmentPreview(): void {
    this.attachmentPreviewFile = null;
    this.attachmentPreviewSafeUrl = null;
    this.cdr.markForCheck();
  }

  /** True for raster images the browser can display in an <img> (SVG included). */
  private static isImageFile(file: File): boolean {
    const extension = (file.name.split(".").pop() ?? "").toLowerCase();
    return (
      file.type.startsWith("image/") ||
      ["jpg", "jpeg", "png", "gif", "webp", "bmp", "svg", "heic", "avif", "tif", "tiff"].includes(extension)
    );
  }

  private static isPdfFile(file: File): boolean {
    return file.type === "application/pdf" || /\.pdf$/i.test(file.name);
  }

  /** Same name, size and modification time = the same file (prevents duplicate attachments). */
  private static isSameFile(a: File, b: File): boolean {
    return a.name === b.name && a.size === b.size && a.lastModified === b.lastModified;
  }

  /** Creates (once) and caches the object URL of [file]. */
  private ensureAttachmentUrl(file: File): string | null {
    if (typeof URL === "undefined" || typeof URL.createObjectURL !== "function") return null;

    const existing = this.attachmentObjectUrls.get(file);

    if (existing) return existing;

    const url = URL.createObjectURL(file);

    this.attachmentObjectUrls.set(file, url);
    return url;
  }

  private releaseAttachmentUrl(file: File): void {
    const url = this.attachmentObjectUrls.get(file);

    if (url && typeof URL !== "undefined" && typeof URL.revokeObjectURL === "function") {
      URL.revokeObjectURL(url);
    }

    this.attachmentObjectUrls.delete(file);
  }

  private releaseAttachmentUrls(): void {
    for (const file of Array.from(this.attachmentObjectUrls.keys())) {
      this.releaseAttachmentUrl(file);
    }

    this.attachmentObjectUrls.clear();
  }

  /** Localised label of the change-log toggle (it doubles as the section title). */
  get changeLogToggleLabel(): string {
    switch (this.uiLang) {
      case "de":
        return this.showLog ? "Protokoll ausblenden" : "Änderungsprotokoll";
      case "it":
        return this.showLog ? "Nascondi registro" : "Registro modifiche";
      case "nl":
        return this.showLog ? "Logboek verbergen" : "Wijzigingslogboek";
      default:
        return this.showLog ? "Hide log" : "Change log";
    }
  }

  triggerFileInput(): void {
    const input = document.createElement("input");
    input.type = "file";
    // Multiple files may be attached — exactly like the Media.MultipleUpload widget.
    input.multiple = true;
    input.accept = AiAssistant.ATTACHMENT_ACCEPT;
    input.style.display = "none";
    input.addEventListener("change", (e) => this.onFileSelected(e));
    document.body.appendChild(input);
    input.click();
    // Remove input element after a short delay to keep the DOM clean
    setTimeout(() => document.body.removeChild(input), 60_000);
  }

  private onFileSelected(event: Event): void {
    const input = event.target as HTMLInputElement;
    this.acceptAttachments(Array.from(input.files ?? []));
  }

  /** True while a file is dragged over the prompt area (drives the drop highlight). */
  attachmentDragActive = false;

  /**
   * Shared acceptance path for the file picker AND drag & drop: validates type/size and adds every
   * accepted document to the attachment list. Rasterisation is NEVER enabled implicitly - a
   * rasterisable document starts with the switch OFF and the user decides whether the AI should see
   * images or the extracted text.
   */
  private acceptAttachments(files: File[]): void {
    if (files.length === 0) return;

    const rejected: string[] = [];
    const known = [...this.attachedFiles];
    const accepted: File[] = [];

    for (const file of files) {
      if (known.length >= AiAssistant.MAX_ATTACHMENTS) {
        rejected.push(`A maximum of ${AiAssistant.MAX_ATTACHMENTS} files can be attached.`);
        break;
      }
      // Re-selecting the same file must not add a duplicate card.
      if (known.some((existing) => AiAssistant.isSameFile(existing, file))) continue;
      if (!AiAssistant.isSupportedAttachment(file)) {
        rejected.push(`"${file.name}": unsupported file type.`);
        continue;
      }
      if (file.size > AiAssistant.MAX_ATTACHMENT_BYTES) {
        rejected.push(`"${file.name}": file is too large (maximum 10\u00a0MB).`);
        continue;
      }
      known.push(file);
      accepted.push(file);
    }

    if (accepted.length > 0) {
      this.attachedFiles = known;
      // Create the thumbnail URLs for images up front so the cards render immediately.
      for (const file of accepted) {
        if (AiAssistant.isImageFile(file)) this.ensureAttachmentUrl(file);
      }
    }

    if (rejected.length > 0) {
      this.setError(rejected.join(" "));
    } else if (accepted.length > 0) {
      this.errorText = null;
    }

    // Leaving no rasterisable document must not leave the switch ON (the UI would promise
    // something the browser cannot do for the remaining files).
    if (!this.canRasterizeAttachment) this.rasterizeAttachment = false;
    this.cdr.markForCheck();
  }

  /** Removes ONE attachment (its card's X) and frees its object URL. */
  removeAttachment(file: File): void {
    if (!this.attachedFiles.includes(file)) return;

    this.attachedFiles = this.attachedFiles.filter((existing) => existing !== file);
    this.releaseAttachmentUrl(file);

    if (this.attachmentPreviewFile === file) this.closeAttachmentPreview();
    if (!this.canRasterizeAttachment) this.rasterizeAttachment = false;

    this.cdr.markForCheck();
  }

  /** Highlights the prompt area while a FILE is dragged over it (text drags are left alone). */
  onAttachmentDragOver(event: DragEvent): void {
    const types = event.dataTransfer?.types;
    if (!types || !Array.from(types).includes("Files")) return;
    event.preventDefault();
    if (event.dataTransfer) event.dataTransfer.dropEffect = "copy";
    this.attachmentDragActive = true;
  }

  onAttachmentDragLeave(): void {
    this.attachmentDragActive = false;
  }

  /** Dropping files onto the prompt input attaches them exactly like the paperclip button. */
  onAttachmentDrop(event: DragEvent): void {
    this.attachmentDragActive = false;
    const files = event.dataTransfer?.files;
    if (!files || files.length === 0) return;
    event.preventDefault();
    this.acceptAttachments(Array.from(files));
  }

  /** Removes ALL attachments (e.g. when the dialog is freshly opened). */
  clearAttachment(): void {
    this.attachedFiles = [];
    this.releaseAttachmentUrls();
    this.attachmentPreviewFile = null;
    this.attachmentPreviewSafeUrl = null;
    // Nothing selected means nothing to rasterise; a later document starts from "off" as well.
    this.rasterizeAttachment = false;
    this.cdr.markForCheck();
  }
  // #endregion Attachment

  // #region Speech input
  toggleSpeech(): void {
    if (this.isSpeechRecording) {
      this.stopSpeech();
      return;
    }
    const SR = (window as any).SpeechRecognition ?? (window as any).webkitSpeechRecognition;
    if (!SR) return;

    this.speechBaseText = this.promptText;
    this.speechFinalText = "";
    const rec = new SR() as any;
    rec.continuous = true;
    rec.interimResults = true;

    rec.onresult = (e: any) => {
      let interim = "";
      for (let i = e.resultIndex; i < e.results.length; i++) {
        const t = String(e.results[i][0].transcript);
        if (e.results[i].isFinal) {
          this.speechFinalText += t;
        } else {
          interim = t;
        }
      }
      const parts = [this.speechBaseText, this.speechFinalText + interim].filter((s) => s.trim());
      this.promptText = parts.join(" ").trim();
      this.cdr.markForCheck();
    };

    rec.onend = () => {
      this.isSpeechRecording = false;
      this.speechRecognition = null;
      this.cdr.markForCheck();
    };

    rec.onerror = () => {
      this.isSpeechRecording = false;
      this.speechRecognition = null;
      this.cdr.markForCheck();
    };

    this.speechRecognition = rec;
    rec.start();
    this.isSpeechRecording = true;
    this.cdr.markForCheck();
  }

  private stopSpeech(): void {
    if (this.speechRecognition) {
      this.speechRecognition.stop();
      this.speechRecognition = null;
    }
    this.isSpeechRecording = false;
  }
  // #endregion Speech input

  // #region PDF.js helpers
  /** Loads (once) the pdf.js global API (window.pdfjsLib) by appending the UMD pdf.min.js script on
   *  demand, then configures its worker. Resolves to the pdf.js API so callers can use
   *  pdfjs.getDocument() right away. */
  private loadPdfJs(): Promise<PdfJsLib> {
    if (!this.pdfJs) {
      this.pdfJs = new Promise<PdfJsLib>((resolve, reject) => {
        const win = window as Window & { pdfjsLib?: PdfJsLib };
        if (win.pdfjsLib) {
          win.pdfjsLib.GlobalWorkerOptions.workerSrc = `${this.baseUrl}plugin?name=Resource&Path=/com/github/xima_formcycle_entwicklerkreis/fc/plugin/codbi/pdf.worker.min.js`;
          resolve(win.pdfjsLib);
          return;
        }
        const script = document.createElement("script");
        script.src = `${this.baseUrl}plugin?name=Resource&Path=/com/github/xima_formcycle_entwicklerkreis/fc/plugin/codbi/pdf.min.js`;
        script.onload = () => {
          if (win.pdfjsLib) {
            win.pdfjsLib.GlobalWorkerOptions.workerSrc = `${this.baseUrl}plugin?name=Resource&Path=/com/github/xima_formcycle_entwicklerkreis/fc/plugin/codbi/pdf.worker.min.js`;
            resolve(win.pdfjsLib);
          } else {
            reject(new Error("pdf.js did not initialize the global pdfjsLib"));
          }
        };
        script.onerror = () => reject(new Error("Failed to load pdf.js"));
        document.head.appendChild(script);
      });
    }
    return this.pdfJs;
  }

  private blobToDataUrl(blob: Blob): Promise<string> {
    return new Promise<string>((resolve, reject) => {
      const reader = new FileReader();
      reader.onload = () => resolve(reader.result as string);
      reader.onerror = reject;
      reader.readAsDataURL(blob);
    });
  }

  private canvasToBlob(canvas: HTMLCanvasElement): Promise<Blob> {
    return new Promise<Blob>((resolve, reject) => {
      canvas.toBlob((blob) => {
        if (blob) resolve(blob);
        else reject(new Error("Failed to convert canvas to blob"));
      }, "image/png");
    });
  }

  private async renderPdfPageToImage(page: PDFPageProxy): Promise<Blob> {
    const viewport = page.getViewport({ scale: 2.0 });
    const canvas = document.createElement("canvas");
    const context = canvas.getContext("2d");
    if (!context) throw new Error("Failed to get canvas 2D context");
    canvas.width = viewport.width;
    canvas.height = viewport.height;
    await page.render({ canvasContext: context, viewport: viewport }).promise;
    return this.canvasToBlob(canvas);
  }

  private async processPdfFile(file: File): Promise<Array<{ name: string; dataUrl: string }>> {
    const pdfjs = await this.loadPdfJs();
    const arrayBuffer = await file.arrayBuffer();
    const pdf = await pdfjs.getDocument({ data: arrayBuffer }).promise;
    const results: Array<{ name: string; dataUrl: string }> = [];
    const baseName = file.name.replace(/\.pdf$/i, "");

    for (let pageNum = 1; pageNum <= pdf.numPages; pageNum++) {
      const page = await pdf.getPage(pageNum);
      const blob = await this.renderPdfPageToImage(page);
      const dataUrl = await this.blobToDataUrl(blob);
      results.push({ name: `${baseName}_page_${pageNum}.png`, dataUrl });
    }
    return results;
  }

  /**
   * Param-name prefix of the ORIGINAL document sent along with its rasterised page images. The
   * server uses it ONLY to extract the artwork printed on the pages (a logo, an icon, an
   * illustration - see DocumentGraphics), never as a page of its own.
   */
  private static readonly GRAPHICS_SOURCE_PREFIX = "graphics-source:";

  /** Converts a file to a list of {name, dataUrl} entries ready for codbi-base64 params. */
  private async fileToImageParams(file: File | null): Promise<Array<{ name: string; dataUrl: string }>> {
    if (!file) return [];
    const dataUrl = await this.blobToDataUrl(file);
    if (this.rasterizeAttachment && AiAssistant.isRasterizable(file)) {
      const rasterized = await this.rasterizeFile(file);
      // A failed render falls through: the document is sent unchanged and the SERVER extracts its
      // pages, so an attachment is never lost because of a browser problem.
      if (rasterized.length > 0) {
        // The page images carry the LAYOUT, but not the artwork embedded in the PDF - so the
        // original document is sent along under the reserved prefix and the server extracts a
        // logo or illustration from it EXACTLY (vector paths as inline SVG). Skipped for very
        // large files, where the extra upload would cost more than the artwork is worth.
        const isPdf = file.type === "application/pdf" || /\.pdf$/i.test(file.name);
        if (isPdf && file.size <= 8 * 1024 * 1024) {
          return [...rasterized, { name: `${AiAssistant.GRAPHICS_SOURCE_PREFIX}${file.name}`, dataUrl }];
        }
        return rasterized;
      }
    }
    return [{ name: file.name, dataUrl }];
  }

  /** Renders a rasterisable document to page images (PDF via PDF.js, SVG via a canvas). */
  private async rasterizeFile(file: File): Promise<Array<{ name: string; dataUrl: string }>> {
    try {
      if (file.type === "application/pdf" || /\.pdf$/i.test(file.name)) {
        return await this.processPdfFile(file);
      }
      if (file.type === "image/svg+xml" || /\.svg$/i.test(file.name)) {
        return await this.processSvgFile(file);
      }
    } catch {
      // reported by the caller's normal error path; the document is still sent unchanged
    }
    return [];
  }

  /**
   * Draws an SVG onto a canvas (2x, white background so a transparent drawing stays readable) and
   * returns it as ONE image page - the same contract the PDF path produces.
   */
  private async processSvgFile(file: File): Promise<Array<{ name: string; dataUrl: string }>> {
    const source = await this.blobToDataUrl(file);
    const blob = await new Promise<Blob>((resolve, reject) => {
      const image = new Image();
      image.onload = () => {
        const width = Math.max(1, Math.round((image.naturalWidth || 1024) * 2));
        const height = Math.max(1, Math.round((image.naturalHeight || 1024) * 2));
        const canvas = document.createElement("canvas");
        canvas.width = width;
        canvas.height = height;
        const context = canvas.getContext("2d");
        if (!context) {
          reject(new Error("Failed to get canvas 2D context"));
          return;
        }
        context.fillStyle = "#ffffff";
        context.fillRect(0, 0, width, height);
        context.drawImage(image, 0, 0, width, height);
        this.canvasToBlob(canvas).then(resolve, reject);
      };
      image.onerror = () => reject(new Error("Failed to load the SVG"));
      image.src = source;
    });
    const baseName = file.name.replace(/\.svg$/i, "");
    return [{ name: `${baseName}_page_1.png`, dataUrl: await this.blobToDataUrl(blob) }];
  }

  /** Converts ALL attached files to {name, dataUrl} entries ready for codbi-base64 params. */
  private async buildImageParams(): Promise<Array<{ name: string; dataUrl: string }>> {
    const params: Array<{ name: string; dataUrl: string }> = [];

    for (const file of this.attachedFiles) {
      params.push(...(await this.fileToImageParams(file)));
    }

    return params;
  }

  // #region Clarification popup

  /** Opens the clarification popup for the given questions (animated fade in). */
  private openClarification(questions: ClarificationQuestion[]): void {
    this.pendingClarification = questions;
    this.clarificationOption = {};
    this.clarificationOptionFilter = {};
    this.clarificationAutoSelected = {};
    this.clarificationAnswerText = "";
    this.clarificationFile = null;
    this.loading = false;
    this.clarificationVisible = true;
    // The user should be able to type an answer immediately — move focus to the answer textarea.
    this.focusClarificationInput();
    // Register the popup as draggable/snappable like the main assistant dialog, and restore its
    // last remembered position once it has rendered.
    this.clarificationDragCleanup?.();
    this.clarificationDragCleanup = enableDialogDrag(
      AiAssistant.CLARIFICATION_DIALOG_STYLE_CLASS,
      "codbi-dialog-clarification-position",
      (p) => {
        this.clarificationPosition = p;
      },
    );
    setTimeout(() => applyDialogPosition(AiAssistant.CLARIFICATION_DIALOG_STYLE_CLASS, this.clarificationPosition), 0);
    this.cdr.markForCheck();
  }

  /** Handles an option click for [questionId] (quick multiple-choice answer). For multi-select
   *  questions ("multiSelect":true) the option is TOGGLED so the user may pick several (e.g. "which
   *  personal data?"). For single-select questions exactly one option is kept (radio behavior). */
  selectClarificationOption(questionId: string, option: string): void {
    // A manual click takes over from any filter-driven auto-selection of this question.
    delete this.clarificationAutoSelected[questionId];
    const question = this.pendingClarification.find((q) => q.id === questionId);
    const multiSelect = question?.multiSelect === true;
    const current = this.clarificationOption[questionId] ?? [];
    if (multiSelect) {
      this.clarificationOption[questionId] = current.includes(option)
        ? current.filter((o) => o !== option)
        : [...current, option];
    } else {
      this.clarificationOption[questionId] = [option];
    }
    this.cdr.markForCheck();
  }

  /** Whether [option] is currently selected for [questionId] (multi-select). */
  isClarificationOptionSelected(questionId: string, option: string): boolean {
    return (this.clarificationOption[questionId] ?? []).includes(option);
  }

  /**
   * Handles a dropdown selection for a clarification question that offers MORE than 3 options (the
   * template renders <=3 options as chips and >3 as a [p-select]). For multi-select questions the
   * value is a string[]; for single-select questions a string (or null) — both are normalized into
   * the same `clarificationOption` map the chips use, so the answer/submit logic stays unchanged.
   */
  onClarificationDropdownChange(q: ClarificationQuestion, value: string | string[] | null): void {
    // A manual selection takes over from any filter-driven auto-selection of this question.
    delete this.clarificationAutoSelected[q.id];
    if (q.multiSelect === true) {
      this.clarificationOption[q.id] = Array.isArray(value) ? [...value] : [];
    } else {
      const single = Array.isArray(value) ? (value[0] ?? "") : (value ?? "");
      this.clarificationOption[q.id] = single ? [single] : [];
    }
    this.cdr.markForCheck();
  }

  /** Current dropdown value of a question: the string[] for multi-select, else the single string. */
  clarificationDropdownValue(q: ClarificationQuestion): string | string[] | null {
    const selected = this.clarificationOption[q.id] ?? [];
    return q.multiSelect === true ? selected : (selected[0] ?? null);
  }

  /** The options of a clarification question, reduced by its filter text (case-insensitive). */
  visibleClarificationOptions(q: ClarificationQuestion): string[] {
    const options = q.options ?? [];
    const filter = (this.clarificationOptionFilter[q.id] ?? "").trim().toLocaleLowerCase();
    if (!filter) return options;
    return options.filter((o) => o.toLocaleLowerCase().includes(filter));
  }

  /** True when the question's filter text is set but no option matches it anymore. */
  clarificationOptionFilterEmpty(q: ClarificationQuestion): boolean {
    const filter = (this.clarificationOptionFilter[q.id] ?? "").trim();
    return filter.length > 0 && this.visibleClarificationOptions(q).length === 0;
  }

  /** Stores the filter text of a question and re-applies any filter-driven auto-selection. */
  setClarificationOptionFilter(questionId: string, value: string): void {
    this.clarificationOptionFilter[questionId] = value;
    const q = this.pendingClarification.find((x) => x.id === questionId);
    if (q) this.onClarificationOptionFilterChange(q);
  }

  /**
   * Recomputes the visible options after the user typed into a question's option filter (the filter
   * field only appears when the question offers more than 10 options). For single-select questions,
   * the only remaining option is auto-selected; as soon as more options become visible again the
   * auto-selection is undone.
   */
  private onClarificationOptionFilterChange(q: ClarificationQuestion): void {
    const visible = this.visibleClarificationOptions(q);
    if (visible.length === 1 && q.multiSelect !== true) {
      const auto = visible[0];
      this.clarificationOption[q.id] = [auto];
      this.clarificationAutoSelected[q.id] = auto;
    } else if (this.clarificationAutoSelected[q.id] !== undefined) {
      // The previously unique match is no longer the only visible option — undo the auto-selection.
      const auto = this.clarificationAutoSelected[q.id] as string;
      delete this.clarificationAutoSelected[q.id];
      const current = this.clarificationOption[q.id] ?? [];
      if (current.length === 1 && current[0] === auto) {
        this.clarificationOption[q.id] = [];
      }
    }
    this.cdr.markForCheck();
  }

  /**
   * Builds the email-friendly text for a clarification question: a leading carriage return, then
   * "- " + the question, then each option on its own line prefixed with a tab and a dash ("\t- ").
   * Only the inserted text is affected — the question is displayed in the popup exactly as it is.
   */
  private formatQuestionForEmail(q: ClarificationQuestion): string {
    const optionLines = (q.options ?? []).filter((o) => o.trim().length > 0).map((o) => `\t- ${o}`);
    return ["", `- ${q.question}`, ...optionLines].join("\n");
  }

  /**
   * Builds the email-friendly text for ALL pending clarification questions at once (each formatted
   * by [formatQuestionForEmail], joined with a blank line between them).
   */
  private formatAllQuestionsForEmail(): string {
    return this.pendingClarification.map((q) => this.formatQuestionForEmail(q)).join("\n\n");
  }

  /**
   * Copies a clarification question (with its options) to the clipboard so it can be pasted into an
   * email to the person who requested the form. Falls back to showing the text in a prompt if the
   * Clipboard API is unavailable.
   */
  copyClarificationQuestion(q: ClarificationQuestion): void {
    const text = this.formatQuestionForEmail(q);
    const done = (): void => {
      this.clarificationCopiedQuestionId = q.id;
      this.showToast(this.questionCopiedToast, "success");
      this.cdr.markForCheck();
      setTimeout(() => {
        if (this.clarificationCopiedQuestionId === q.id) {
          this.clarificationCopiedQuestionId = null;
          this.cdr.markForCheck();
        }
      }, 1600);
    };
    if (navigator.clipboard && typeof navigator.clipboard.writeText === "function") {
      navigator.clipboard
        .writeText(text)
        .then(done)
        .catch(() => {
          window.prompt(this.copyQuestionPromptTitle, text);
        });
    } else {
      window.prompt(this.copyQuestionPromptTitle, text);
    }
  }

  /** Copies ALL pending clarification questions (formatted like the header drag & drop) to the
   *  clipboard, so they can be pasted into an email without dragging. */
  copyAllClarificationQuestions(): void {
    const text = this.formatAllQuestionsForEmail();
    if (!text) return;
    const done = (): void => {
      this.clarificationCopiedAll = true;
      this.showToast(this.allQuestionsCopiedToast, "success");
      this.cdr.markForCheck();
      setTimeout(() => {
        this.clarificationCopiedAll = false;
        this.cdr.markForCheck();
      }, 1600);
    };
    if (navigator.clipboard && typeof navigator.clipboard.writeText === "function") {
      navigator.clipboard
        .writeText(text)
        .then(done)
        .catch(() => {
          window.prompt(this.copyQuestionsPromptTitle, text);
        });
    } else {
      window.prompt(this.copyQuestionsPromptTitle, text);
    }
  }

  /**
   * Starts an HTML5 drag of the whole question container so it can be dropped into a mail draft
   * (e.g. Outlook) WITHOUT having to highlight the text first. Setting `text/plain` in `dragstart`
   * makes the browser synthesize a native text drop, which email clients accept as pasted text.
   */
  onClarificationQuestionDragStart(event: Event, q: ClarificationQuestion): void {
    const e = event as DragEvent;
    if (!e.dataTransfer) {
      return;
    }
    const text = this.formatQuestionForEmail(q);
    const htmlOptions =
      q.options && q.options.length > 0
        ? `<p>&nbsp;&nbsp;&nbsp;&nbsp;- ${q.options.join("</p><p>&nbsp;&nbsp;&nbsp;&nbsp;- ")}</p>`
        : "";
    e.dataTransfer.setData("text/plain", text);
    e.dataTransfer.setData("text/html", `<p>&nbsp;</p><p>- ${q.question}</p>${htmlOptions}`);
    e.dataTransfer.effectAllowed = "copy";
  }

  /**
   * Starts an HTML5 drag of the WHOLE question list so all pending questions (each formatted like a
   * single question) are dropped into the mail draft at once.
   */
  onAllClarificationQuestionsDragStart(event: Event): void {
    const e = event as DragEvent;
    if (!e.dataTransfer || this.pendingClarification.length === 0) {
      return;
    }
    const text = this.formatAllQuestionsForEmail();
    const html = this.pendingClarification
      .map((q) => {
        const options =
          q.options && q.options.length > 0
            ? `<p>&nbsp;&nbsp;&nbsp;&nbsp;- ${q.options.join("</p><p>&nbsp;&nbsp;&nbsp;&nbsp;- ")}</p>`
            : "";
        return `<p>- ${q.question}</p>${options}`;
      })
      .join("<p>&nbsp;</p>");
    e.dataTransfer.setData("text/plain", text);
    e.dataTransfer.setData("text/html", `<p>&nbsp;</p>${html}`);
    e.dataTransfer.effectAllowed = "copy";
  }

  /** Stores the document the user attached to the clarification answers. */
  onClarificationFileSelected(event: Event): void {
    const input = event.target as HTMLInputElement;
    this.clarificationFile = input?.files?.[0] ?? null;
    this.cdr.markForCheck();
  }

  /** File-name label for the attachment button (falls back to a localized prompt). */
  get clarificationFileLabel(): string {
    if (this.clarificationFile) return this.clarificationFile.name;
    switch (this.uiLang) {
      case "de":
        return "Dokument anhängen";
      case "it":
        return "Allega un documento";
      case "nl":
        return "Een document bijvoegen";
      default:
        return "Attach a document";
    }
  }

  /** Whether the clarification can be submitted. Enabled whenever questions are pending, so the user
   *  can skip optional questions (e.g. "don't answer if … is not wished") without being forced to
   *  type a placeholder — answers given via quick options, voice or the text field are all optional. */
  get clarificationReady(): boolean {
    return this.pendingClarification.length > 0;
  }

  /** Handles manual dismissal of the popup (X / Escape) without answering. */
  onClarificationVisibleChange(visible: boolean): void {
    if (!visible) this.closeClarification();
  }

  /** Called once PrimeNG requests to hide the popup — unmounts it. */
  onClarificationHide(): void {
    this.closeClarification();
  }

  /**
   * Unmounts the popup. It is mounted/unmounted via `@if` (see the template), so a fresh dialog
   * (and its modal mask) is created on every open and fully destroyed on close — the other dialogs
   * stay reachable and the popup reliably reappears on the next run.
   */
  private closeClarification(): void {
    this.clarificationVisible = false;
    // Unregister the popup's drag handler — it is re-registered on every open.
    this.clarificationDragCleanup?.();
    this.clarificationDragCleanup = null;
    // Remove any lingering clarification overlay mask (PrimeNG can leave it behind when the modal
    // is destroyed via @if), which would otherwise keep the background darkened.
    setTimeout(() => this.removeOverlayMask(".cb-ai-clarification-mask"), 0);
    this.cdr.markForCheck();
  }

  /**
   * Submits the clarification answers, hides the popup (animated fade out) and re-runs phase 2 with
   * the accumulated history so the AI can ask again or finally execute.
   */
  submitClarification(): void {
    const ctx = this.phase2Context;
    if (!ctx || !this.clarificationReady) return;
    // Combine all answers into ONE turn: the questions are listed with their number and, when a
    // multiple-choice option was picked, its answer; the single textarea holds the free/voice text.
    // Each question is followed by its available options ("- option" on its own line) so the change
    // log can display them clearly.
    const questionText = this.pendingClarification
      .map((q, i) => {
        const head = `${i + 1}. ${q.question}`;
        const opts = (q.options ?? []).filter((o) => o).map((o) => `- ${o}`);
        return opts.length > 0 ? [head, ...opts].join("\n") : head;
      })
      .join("\n");
    const optionLines = this.pendingClarification
      .map((q, i) => {
        const opts = (this.clarificationOption[q.id] ?? []).filter((o) => (o ?? "").trim().length > 0);
        // Keep only the question number + the chosen answer(s): the question text itself is already
        // shown in the change log's parent question node (and in the AI's "Question:" line), so
        // repeating it here is redundant. The number maps the answer(s) back to its question.
        return opts.length > 0 ? `${i + 1}. ${opts.join(", ")}` : "";
      })
      .filter((s) => s.length > 0);
    const free = (this.clarificationAnswerText ?? "").trim();
    const answer = [...optionLines, free].filter((s) => s.length > 0).join("\n");
    const turns: ClarificationTurn[] = [
      {
        question: questionText,
        answer: answer || "(no answer)",
        ...(this.clarificationFile ? { attachmentName: this.clarificationFile.name } : {}),
      },
    ];
    this.clarificationHistory.push(...turns);
    // CODBI: picking the option the AI marked as "activate the CodBi functions" switches the CodBi
    // switch ON (and persists it) BEFORE the re-run, so the re-run carries the functionality
    // catalog and the requested capability is actually applied — instead of only the plain field
    // being built with a hint. The marker is AI-declared (`codbiOption`), so no language or wording
    // matching is involved.
    this.applyClarificationCodbiChoice();
    const file = this.clarificationFile;
    this.clarificationVisible = false;
    setTimeout(() => this.removeOverlayMask(".cb-ai-clarification-mask"), 0);
    this.loading = true;
    this.spinnerText = "Executing\u2026";
    this.cdr.markForCheck();
    void (async () => {
      let extra: Array<{ name: string; dataUrl: string }> = [];
      if (file) {
        try {
          // Mark it as a CLARIFICATION document: an attachment that only answers a question must not
          // activate the document-parsing rules of the build pass.
          extra = (await this.fileToImageParams(file)).map((p) => ({
            ...p,
            name: `${CLARIFICATION_IMAGE_PREFIX}${p.name}`,
          }));
        } catch {
          extra = [];
        }
      }
      this.runPhase2(ctx.prompt, ctx.modelId, ctx.intent, [...ctx.imageParams, ...extra], ctx.chatOptions);
    })();
  }

  /**
   * Switches the CodBi switch ON when the user picked the option the AI marked as the CodBi choice
   * (`codbiOption`) in ANY of the pending questions.
   *
   * The option text is compared whitespace-normalized and case-insensitively, but it is the AI's
   * OWN option text — never the user's wording — so the check is language-agnostic by construction.
   * Nothing happens when CodBi is already on, when no question carries the marker, or when the user
   * answered differently (free text): then the run continues exactly as before.
   */
  private applyClarificationCodbiChoice(): void {
    if (this.useCodbi) return;
    const normalize = (s: string | undefined): string =>
      String(s ?? "")
        .replace(/\s+/g, " ")
        .trim()
        .toLocaleLowerCase();
    const activates = this.pendingClarification.some((q) => {
      const marked = normalize(q.codbiOption);
      if (!marked) return false;
      return (this.clarificationOption[q.id] ?? []).some((o) => normalize(o) === marked);
    });
    if (!activates) return;
    this.onUseCodbiChange(true);
    // Tell the backend that THIS run is the user's approved build, so it does not open another
    // clarify round (the answers already settle how to proceed).
    this.codbiActivatedForNextRun = true;
    this.cdr.markForCheck();
  }

  /** Ctrl+Enter in the clarification textarea submits the answers. */
  onClarificationKeydown(event: Event): void {
    const e = event as KeyboardEvent;
    if (e.key === "Enter" && (e.ctrlKey || e.metaKey)) {
      e.preventDefault();
      this.submitClarification();
    }
  }

  // #endregion Clarification popup
  // #endregion PDF.js helpers

  // #region Form chat popup

  /** Shows a run/chat error in the right surface: an error bubble in the chat popup, or a toast. */
  private failRun(msg: string, chatOptions?: ChatRunOptions): void {
    if (chatOptions?.chatMode) {
      this.chatLoading = false;
      this.chatMessages.push({ role: "assistant", text: `! ${msg}` });
      this.cdr.markForCheck();
    } else {
      this.setError(msg);
    }
  }

  /**
   * Returns a short acknowledgment bubble text for pure instruction chat turns, in the UI language.
   * This keeps the conversation coherent: a later question typed into the form assistant must not
   * appear to be answering this instruction turn.
   */
  private chatAckText(): string {
    // Prefer the plugin's own translation bundle (served through the manager's TranslocoService) so
    // the text matches the Formcycle/plugin UI language exactly. Fall back to the language switch
    // when the manager global is not available yet or the key is missing.
    const key = "codbi.chat.ack";
    try {
      const tr = (
        window as unknown as {
          CodbiPluginData?: { retrieveManagerTranslatedResource?: (id: string) => string };
        }
      )?.CodbiPluginData?.retrieveManagerTranslatedResource;
      if (tr) {
        const value = tr(key);
        if (value && value !== key) return value;
      }
    } catch {
      // ignore lookup errors and fall back to the switch below
    }
    const lang = (window as unknown as { XFC_METADATA?: { currentLanguage?: string } })?.XFC_METADATA?.currentLanguage;
    switch (lang) {
      case "de":
        return "✅ Anweisung ausgeführt.";
      case "it":
        return "✅ Istruzione eseguita.";
      case "nl":
        return "✅ Instructie uitgevoerd.";
      default:
        return "✅ Instruction applied.";
    }
  }

  /**
   * Localized placeholder for the chat input field. Prefers the plugin's own translation bundle
   * (served through the manager's TranslocoService) and falls back to the UI-language switch.
   */
  get chatInputPlaceholder(): string {
    const key = "codbi.chat.inputPlaceholder";
    try {
      const tr = (
        window as unknown as {
          CodbiPluginData?: { retrieveManagerTranslatedResource?: (id: string) => string };
        }
      )?.CodbiPluginData?.retrieveManagerTranslatedResource;
      if (tr) {
        const value = tr(key);
        if (value && value !== key) return value;
      }
    } catch {
      // ignore lookup errors and fall back to the switch below
    }
    switch (this.uiLang) {
      case "de":
        return "Nach dem Formular fragen oder eine Anweisung geben…";
      case "it":
        return "Chiedi informazioni sul modulo o dai un'istruzione…";
      case "nl":
        return "Vraag naar het formulier of geef een instructie…";
      default:
        return "Ask about the form or give an instruction…";
    }
  }

  /** Localized "thinking…" bubble shown while the assistant is generating a reply. */
  get thinkingLabel(): string {
    switch (this.uiLang) {
      case "de":
        return "Denke…";
      case "it":
        return "Pensando…";
      case "nl":
        return "Denkt…";
      default:
        return "Thinking…";
    }
  }

  /** Localized title of the collapsed raw Matomo data block in a statistics answer. */
  get rawMatomoTitle(): string {
    switch (this.uiLang) {
      case "de":
        return "Rohdaten (Matomo)";
      case "it":
        return "Dati grezzi Matomo";
      case "nl":
        return "Ruwe Matomo-gegevens";
      default:
        return "Raw Matomo data";
    }
  }

  /** Localized label for the Matomo request(s) block in the raw statistics section. */
  get matomoRequestsLabel(): string {
    switch (this.uiLang) {
      case "de":
        return "Matomo-Anfrage(n)";
      case "it":
        return "Richiesta/e Matomo";
      case "nl":
        return "Matomo-verzoek(en)";
      default:
        return "Matomo request(s)";
    }
  }

  /** Localized label for the Matomo response block in the raw statistics section. */
  get matomoResponseLabel(): string {
    switch (this.uiLang) {
      case "de":
        return "Matomo-Antwort";
      case "it":
        return "Risposta Matomo";
      case "nl":
        return "Matomo-antwoord";
      default:
        return "Matomo response";
    }
  }

  /** Opens the chat popup, optionally appending an assistant answer to the conversation. When the
   *  answer carries structured statistics (e.g. the Matomo summary), chart canvases are attached to
   *  the bubble and rendered once the dialog is visible. */
  openChat(answer?: string, stats?: unknown | null, history?: unknown | null, mailDraft?: ChatMailDraft | null): void {
    // Restore the in-session conversation when the component was re-created (e.g. host re-mount),
    // so closing and reopening the chat keeps the bubbles.
    if (this.chatMessages.length === 0) {
      this.restoreChatSession();
    }
    if (answer && answer.trim()) {
      const last = this.chatMessages[this.chatMessages.length - 1];
      if (!(last && last.role === "assistant" && last.text === answer)) {
        const msg: ChatMessage = { role: "assistant", text: answer };
        const s = stats && typeof stats === "object" ? (stats as Record<string, unknown>) : null;
        if (s) {
          msg.matomoStats = s;
          msg.chartId = `cb-ai-chart-forms-${Date.now()}-${this.chatChartSeq++}`;
          msg.fieldsChartId = `cb-ai-chart-fields-${Date.now()}-${this.chatChartSeq++}`;
          msg.trendChartId = `cb-ai-chart-trend-${Date.now()}-${this.chatChartSeq++}`;
          msg.dayChartId = `cb-ai-chart-day-${Date.now()}-${this.chatChartSeq++}`;
        }
        // FORMCYCLE version history: rendered as a report table + timeline chart below the answer.
        const h = history && typeof history === "object" ? (history as HistoryReport) : null;
        if (h) {
          msg.history = h;
          msg.historyChartId = `cb-ai-chart-history-${Date.now()}-${this.chatChartSeq++}`;
        }
        // Composed external-recipient e-mail: show a Send button under the answer so the user can
        // review it and send it via the FORMCYCLE mail server with one click. The AI returns the
        // conversational answer (chatAnswer) and the mail draft body as two separate fields; the
        // draft body is plain text while the answer carries the formatted Markdown. Use the SAME
        // converted HTML for the in-bubble TinyMCE editor as rendered in the bubble (from the
        // answer), so the editor opens visually identical to the preview and the sent mail keeps
        // that formatting.
        const m = mailDraft && typeof mailDraft === "object" ? (mailDraft as ChatMailDraft) : null;
        if (m && m.to && m.subject && m.body) {
          m.body = this.markdownHtml(msg.text || m.body);
          msg.mailDraft = m;
        }
        this.chatMessages.push(msg);
      }
    }
    this.chatVisible = true;
    this.chatLoading = false;
    // Register the popup as draggable/snappable like the other CodBi dialogs, and restore its last
    // remembered position once it has rendered.
    this.chatDragCleanup?.();
    this.chatDragCleanup = enableDialogDrag(
      AiAssistant.CHAT_DIALOG_STYLE_CLASS,
      "codbi-dialog-chat-position",
      (p) => (this.chatPosition = p),
    );
    setTimeout(() => applyDialogPosition(AiAssistant.CHAT_DIALOG_STYLE_CLASS, this.chatPosition), 0);
    // When the chat is opened from a prompt question the main assistant dialog closes and the
    // masks are removed right after, which re-renders the chat dialog and can wipe a just-applied
    // saved size/position before it has laid out. Re-apply the saved position once the dialog is
    // actually visible so it is restored even on that late-render path.
    const reapply = (attempt: number): void => {
      const el = document.querySelector(`.${AiAssistant.CHAT_DIALOG_STYLE_CLASS}`) as HTMLElement | null;
      if (el && this.chatVisible) {
        if (!el.classList.contains("p-dialog-maximized")) {
          applyDialogPosition(AiAssistant.CHAT_DIALOG_STYLE_CLASS, this.chatPosition);
        }
        return;
      }
      if (attempt < 10) setTimeout(() => reapply(attempt + 1), 150);
    };
    setTimeout(() => reapply(0), 250);
    // Re-maximize the chat popup when it was closed while maximized.
    this.restoreChatMaximized();
    // Force the chat dialog (and its mask) above the Formcycle designer: the designer's own
    // overlays use very high z-index values and PrimeNG's z-index manager may not assign a high
    // enough one for this dynamically created modal dialog.
    setTimeout(() => {
      const el = document.querySelector(`.${AiAssistant.CHAT_DIALOG_STYLE_CLASS}`) as HTMLElement | null;
      if (el) el.style.zIndex = "2147483000";
      const mask = document.querySelector(".cb-ai-chat-mask") as HTMLElement | null;
      if (mask) mask.style.zIndex = "2147482000";
    }, 0);
    this.scrollChatToBottom();
    this.persistChatSession();
    // Create the Chart.js instances for any bubble that carries statistics once the dialog (and its
    // canvases) has rendered. The retry loop handles the async dialog render.
    this.renderChatCharts();
    this.cdr.markForCheck();
  }

  /** Closes the chat popup and unregisters its drag handler. */
  closeChat(): void {
    // Persist the current size/position BEFORE the dialog is removed from the DOM, so closing and
    // reopening keeps the last spot. Dragging already saves via the custom drag coordinator, but a
    // PrimeNG resize — or a close without a preceding drag — would otherwise never reach the store.
    const p = readDialogPosition(AiAssistant.CHAT_DIALOG_STYLE_CLASS);
    if (p) {
      this.chatPosition = p;
      saveDialogPosition("codbi-dialog-chat-position", p);
    }
    this.chatVisible = false;
    // The chat dialog's DOM (including the chart canvases) is destroyed when it closes — drop the
    // cached Chart.js instances so they are re-created on reopen.
    this.destroyChatCharts();
    // Remember the maximized state so a chat closed while maximized reopens maximized.
    this.persistChatMaximized();
    // Keep the conversation for this session (sessionStorage) so reopening shows the bubbles.
    this.persistChatSession();
    this.chatDragCleanup?.();
    this.chatDragCleanup = null;
    // A chat the user explicitly closed must not reappear on the next reload.
    try {
      localStorage.removeItem(AiAssistant.PENDING_CHAT_KEY);
    } catch {
      // ignore storage errors
    }
    this.cdr.markForCheck();
  }

  /** Persists the chat popup's size/position after the user resized it (PrimeNG `(onResizeEnd)`).
   *  Dragging already persists via the custom drag coordinator; this covers the resize handle so a
   *  resized chat reopens at the same size and spot. */
  onChatResizeEnd(): void {
    const p = readDialogPosition(AiAssistant.CHAT_DIALOG_STYLE_CLASS);
    if (p) {
      this.chatPosition = p;
      saveDialogPosition("codbi-dialog-chat-position", p);
    }
  }

  /** Handles manual dismissal of the chat popup (X / Escape). */
  onChatVisibleChange(visible: boolean): void {
    if (!visible) this.closeChat();
  }

  /**
   * Renders a chat message's text as safe Markdown HTML for the bubble's markdown view (the
   * default). Results are memoized per text, so re-renders (e.g. toggling another bubble) do not
   * re-parse unchanged messages.
   */
  markdownHtml(text: string): string {
    const cached = this.markdownCache.get(text);
    if (cached !== undefined) return cached;
    const html = markdownToHtml(text);
    // Bound the cache so a very long chat session cannot grow it unboundedly.
    if (this.markdownCache.size >= 200) this.markdownCache.clear();
    this.markdownCache.set(text, html);
    return html;
  }

  /**
   * Toggles one chat bubble between the rendered Markdown view (default) and the raw plain-text
   * view. The choice is stored on the message itself, so it survives reopening the chat.
   */
  toggleChatMessageView(index: number): void {
    const msg = this.chatMessages[index];
    if (!msg) return;
    msg.view = msg.view === "plain" ? "markdown" : "plain";
    this.cdr.markForCheck();
  }

  /** Toggles the raw Matomo statistics JSON view of a bubble (only bubbles carrying matomoStats). */
  toggleRawStats(index: number): void {
    const msg = this.chatMessages[index];
    if (!msg) return;
    msg.showRaw = !msg.showRaw;
    this.cdr.markForCheck();
  }

  /** True when a chat bubble offers more than 10 options — only then the filter field is shown. */
  chatOffersManyOptions(m: ChatMessage): boolean {
    return (m.options?.length ?? 0) > 10;
  }

  /** The options of a bubble, reduced by its filter text (case-insensitive substring match). */
  visibleChatOptions(m: ChatMessage): string[] {
    const options = m.options ?? [];
    const filter = (m.optionFilter ?? "").trim().toLocaleLowerCase();
    if (!filter) return options;
    return options.filter((o) => o.toLocaleLowerCase().includes(filter));
  }

  /** True when the bubble's option filter text is set but nothing matches any more. */
  chatOptionFilterEmpty(m: ChatMessage): boolean {
    const filter = (m.optionFilter ?? "").trim();
    return filter.length > 0 && this.visibleChatOptions(m).length === 0;
  }

  /** Marks the current option-filter text as changed so the (OnPush) view re-renders the list. */
  onChatOptionFilterChanged(): void {
    this.cdr.markForCheck();
  }

  /**
   * Sends one of a chat bubble's quick-reply options as the user's next chat turn. The chips of the
   * offering bubble are locked (see [answeredOption]) so a choice is never submitted twice.
   */
  onChatOption(m: ChatMessage, option: string): void {
    if (!m || m.answeredOption || this.chatLoading) return;
    m.answeredOption = option;
    m.optionFilter = "";
    this.persistChatSession();
    const history = this.chatHistoryPayload();
    this.chatMessages.push({ role: "user", text: option });
    this.persistChatSession();
    this.chatLoading = true;
    this.scrollChatToBottom();
    this.cdr.markForCheck();
    this.runChatTurn(option, history);
  }

  /**
   * The automatically highlighted option of a bubble: while the filter leaves exactly ONE option
   * visible (and nothing has been answered yet) that option is treated as selected. As soon as more
   * options become visible again the auto-selection clears itself — selection purely follows the
   * filter. Pressing Enter (or clicking the chip) then confirms it.
   */
  chatOptionAutoSelected(m: ChatMessage): string | undefined {
    if (m.answeredOption) return undefined;
    const visible = this.visibleChatOptions(m);
    return visible.length === 1 ? visible[0] : undefined;
  }

  /** Enter in the bubble's option filter sends its automatically selected single option, if any. */
  onChatOptionFilterEnter(m: ChatMessage): void {
    const auto = this.chatOptionAutoSelected(m);
    if (auto) this.onChatOption(m, auto);
  }

  /** The sanitized Matomo request(s) the backend sent, pretty-printed (empty when none were made). */
  rawStatsRequests(stats: Record<string, unknown> | null | undefined): string {
    if (!stats) return "";
    const reqs = stats["matomoRequests"];
    return Array.isArray(reqs) && reqs.length > 0 ? JSON.stringify(reqs, null, 2) : "";
  }

  /** The statistics response the backend received from Matomo, pretty-printed (minus the requests). */
  rawStatsResponse(stats: Record<string, unknown> | null | undefined): string {
    if (!stats) return "";
    const { matomoRequests: _requests, ...rest } = stats;
    return JSON.stringify(rest, null, 2);
  }

  /**
   * Destroys all live Chart.js instances. Called when the chat dialog closes (its DOM — including the
   * chart canvases — is removed) and when the component is destroyed, so no stale chart keeps
   * referencing a detached canvas.
   */
  private destroyChatCharts(): void {
    this.chatCharts.forEach((chart) => chart.destroy());
    this.chatCharts.clear();
  }

  /**
   * Creates the Chart.js instances for every chat bubble that carries statistics. The chat dialog
   * renders asynchronously, so the canvases may not exist on the first attempt — the method retries
   * (bounded) until they are found or the data yields no chart.
   */
  private renderChatCharts(attempt = 0): void {
    let pending = 0;
    for (const m of this.chatMessages) {
      if (!m.matomoStats) continue;
      const kinds: Array<[string | undefined, "forms" | "fields" | "trend" | "day"]> = [
        [m.chartId, "forms"],
        [m.fieldsChartId, "fields"],
        [m.trendChartId, "trend"],
        [m.dayChartId, "day"],
      ];
      let messagePending = false;
      let anyCanvasRemaining = false;
      let statsEl: HTMLElement | null = null;
      for (const [id, kind] of kinds) {
        if (!id) continue;
        if (this.chatCharts.has(id)) {
          // Already rendered in a previous pass — its canvas is still present.
          anyCanvasRemaining = true;
          continue;
        }
        const canvas = document.getElementById(id) as HTMLCanvasElement | null;
        if (!canvas) {
          // The dialog has not laid out yet — retry in a later pass.
          messagePending = true;
          pending++;
          continue;
        }
        if (!statsEl) statsEl = canvas.closest(".cb-ai-chat-stats") as HTMLElement | null;
        const type = m.chartId ? this.currentChartType(m.chartId) : "bar";
        const chart = this.buildStatsChart(canvas, m.matomoStats, kind, type);
        if (chart) {
          this.chatCharts.set(id, chart);
          anyCanvasRemaining = true;
        } else {
          // The data yields no chart for this canvas (e.g. no tracked forms) — drop the empty canvas.
          canvas.remove();
        }
      }
      // Hide the whole stats card only once every chart has been attempted and none could be
      // rendered (so a still-pending async render never collapses it prematurely).
      if (!messagePending && statsEl && !anyCanvasRemaining) {
        statsEl.style.display = "none";
      }
    }
    // Version-history timeline charts (changes per compared version) are independent of the Matomo
    // cards and rendered in the same retry pass, because the dialog lays out asynchronously.
    for (const m of this.chatMessages) {
      if (!m.history || !m.historyChartId) continue;
      if (this.chatCharts.has(m.historyChartId)) continue;
      const canvas = document.getElementById(m.historyChartId) as HTMLCanvasElement | null;
      if (!canvas) {
        pending++;
        continue;
      }
      const chart = this.buildHistoryChart(canvas, m.history);
      if (chart) this.chatCharts.set(m.historyChartId, chart);
      else canvas.remove();
    }
    if (pending > 0 && attempt < 15) setTimeout(() => this.renderChatCharts(attempt + 1), 100);
  }

  /** The compared versions of a history report (empty for a missing/older payload). */
  historyVersions(history: HistoryReport | null | undefined): HistoryVersionEntry[] {
    return history?.versions ?? [];
  }

  /** The report's warning lines (retention, missing snapshots, single version, …). */
  historyWarnings(history: HistoryReport | null | undefined): string[] {
    return history?.warnings ?? [];
  }

  /** How many save backups / explicit versions the report is based on. */
  historySnapshotHint(history: HistoryReport | null | undefined): string {
    const c = history?.snapshotCounts;
    if (!c) return "";
    return `${c.snapshots ?? 0} Stände · ${c.formVersions ?? 0} Version(en) · ${c.saveBackups ?? 0} Speicherung(en)`;
  }

  /** The structure diagram nodes of the newest compared form version. */
  historyDiagram(history: HistoryReport | null | undefined): HistoryDiagramNode[] {
    return history?.diagram?.nodes ?? [];
  }

  /** The workflow diagram nodes (present only when the workflow history was requested). */
  historyWorkflowDiagram(history: HistoryReport | null | undefined): HistoryDiagramNode[] {
    return history?.workflow?.diagram?.nodes ?? [];
  }

  /** Laid-out SVG tree of the form structure (cached per report; boxes carry a parent index). */
  historyDiagramLayout(history: HistoryReport | null | undefined): HistoryDiagramLayout {
    if (!history) return EMPTY_DIAGRAM_LAYOUT;
    const cached = this.historyTreeLayouts.get(history);
    if (cached) return cached;
    const layout = this.layoutHistoryTree(history.diagram?.nodes ?? []);
    this.historyTreeLayouts.set(history, layout);
    return layout;
  }

  /** Laid-out SVG flow of the workflow elements (cached per report). */
  historyWorkflowLayout(history: HistoryReport | null | undefined): HistoryDiagramLayout {
    if (!history) return EMPTY_DIAGRAM_LAYOUT;
    const cached = this.historyFlowLayouts.get(history);
    if (cached) return cached;
    const layout = this.layoutHistoryFlow(
      history.workflow?.diagram?.nodes ?? [],
      history.workflow?.diagram?.links ?? [],
    );
    this.historyFlowLayouts.set(history, layout);
    return layout;
  }

  /** The workflow backup deltas of a history report, normalized for the template. */
  historyWorkflowEntries(history: HistoryReport | null | undefined): Array<{
    at: string | null;
    author: string | null;
    name: string | null;
    added: number;
    removed: number;
    changed: number;
  }> {
    const raw = history?.workflow?.history ?? [];
    return raw.map((r) => ({
      at: typeof r["at"] === "string" ? r["at"] : null,
      author: typeof r["author"] === "string" ? r["author"] : null,
      name: typeof r["name"] === "string" ? r["name"] : null,
      added: typeof r["added"] === "number" ? r["added"] : 0,
      removed: typeof r["removed"] === "number" ? r["removed"] : 0,
      changed: typeof r["changed"] === "number" ? r["changed"] : 0,
    }));
  }

  /**
   * Lays out the form structure as a left-to-right tree: x is the depth column, y is derived from
   * the leaves (a parent sits at the midpoint of its children), and every child gets an elbow link
   * to its parent. The node array carries the parent INDEX, so this needs no extra data.
   */
  private layoutHistoryTree(nodes: HistoryDiagramNode[]): HistoryDiagramLayout {
    if (nodes.length === 0) return EMPTY_DIAGRAM_LAYOUT;
    const boxW = this.historyDiagramBoxWidth;
    const rowH = 46;
    const colW = 200;
    const children: number[][] = nodes.map(() => []);
    const roots: number[] = [];
    nodes.forEach((n, i) => {
      const parent = typeof n.parent === "number" ? n.parent : -1;
      if (parent >= 0 && parent < nodes.length && parent !== i) children[parent].push(i);
      else roots.push(i);
    });
    const ys = new Array<number>(nodes.length).fill(0);
    const visited = new Array<boolean>(nodes.length).fill(false);
    let nextY = rowH;
    const place = (index: number): number => {
      if (visited[index]) return ys[index];
      visited[index] = true;
      const kids = children[index].filter((k) => k !== index);
      if (kids.length === 0) {
        ys[index] = nextY;
        nextY += rowH;
        return ys[index];
      }
      const placed = kids.map(place);
      ys[index] = (placed[0] + placed[placed.length - 1]) / 2;
      return ys[index];
    };
    roots.forEach(place);
    // Orphans/cycles (malformed data) get their own row instead of collapsing to y=0.
    nodes.forEach((_, i) => {
      if (!visited[i]) {
        ys[i] = nextY;
        nextY += rowH;
      }
    });
    const keys = this.historyNodeKeys(nodes);
    // A parent "has changes" when any descendant changed: collect those descendant indices.
    const changedDescendants: number[][] = nodes.map(() => []);
    const collectChanged = (index: number, seen: Set<number>): number[] => {
      const found: number[] = [];
      for (const child of children[index]) {
        if (seen.has(child)) continue;
        seen.add(child);
        if ((nodes[child].events?.length ?? 0) > 0) found.push(child);
        found.push(...collectChanged(child, seen));
      }
      return found;
    };
    nodes.forEach((_, i) => {
      changedDescendants[i] = collectChanged(i, new Set([i]));
    });
    const boxes: HistoryDiagramBox[] = nodes.map((n, i) => ({
      x: 16 + (n.depth ?? 0) * colW,
      y: ys[i],
      label: this.diagramNodeLabel(n),
      key: keys[i],
      index: i,
      node: n,
      events: n.events ?? [],
      created: n.created ?? null,
      changedDescendants: changedDescendants[i],
    }));
    const links: HistoryDiagramLink[] = [];
    nodes.forEach((_, i) => {
      for (const child of children[i]) {
        if (child === i) continue;
        const x1 = boxes[i].x + boxW;
        const y1 = boxes[i].y;
        const x2 = boxes[child].x;
        const y2 = boxes[child].y;
        const midX = (x1 + x2) / 2;
        links.push({ d: `M ${x1} ${y1} H ${midX} V ${y2} H ${x2}` });
      }
    });
    const maxDepth = nodes.reduce((max, n) => Math.max(max, n.depth ?? 0), 0);
    return {
      boxes,
      links,
      // Extra horizontal room for the floating detail card (it is opened next to the node).
      width: 32 + (maxDepth + 1) * colW + 380,
      height: nextY + rowH / 2 + AiAssistant.HISTORY_DIAGRAM_BOTTOM_PAD,
    };
  }

  /** Empty space (px) added below the last diagram node so it is not clipped by the panel edge. */
  private static readonly HISTORY_DIAGRAM_BOTTOM_PAD = 64;

  /**
   * Lays out the workflow elements along their execution paths from left to right: each column is a
   * "layer" (nodes at the same execution depth), and every node is linked to its children by a
   * left-to-right elbow connector. When the payload carries no edges (older backups or a flat
   * graph) it falls back to the previous vertical flow so the graph stays readable.
   */
  private layoutHistoryFlow(nodes: HistoryDiagramNode[], edges: WorkflowEdge[] = []): HistoryDiagramLayout {
    if (nodes.length === 0) return EMPTY_DIAGRAM_LAYOUT;
    const boxW = 200;
    const boxH = this.historyDiagramBoxHeight;
    const gap = 26;
    const startX = 16;
    const startY = 24;
    const colW = 240;
    const keys = this.historyNodeKeys(nodes).map((key) => `wf:${key}`);

    // Resolve the uuid edges onto node indices.
    const uuidToIndex = new Map<string, number>();
    nodes.forEach((n, i) => {
      if (n.uuid) uuidToIndex.set(n.uuid, i);
    });
    const children: number[][] = nodes.map(() => []);
    const hasParent = new Array<boolean>(nodes.length).fill(false);
    edges.forEach((e) => {
      if (!e.from || !e.to) return;
      const from = uuidToIndex.get(e.from);
      const to = uuidToIndex.get(e.to);
      if (from === undefined || to === undefined || from === to) return;
      if (!children[from].includes(to)) children[from].push(to);
      hasParent[to] = true;
    });
    const hasEdges = edges.some((e) => e.from && e.to);

    // Assign every node a layer = longest path from a root, so a path is read left to right.
    const layer = new Array<number>(nodes.length).fill(0);
    const roots = nodes.map((_, i) => i).filter((i) => !hasParent[i]);
    const visited = new Array<boolean>(nodes.length).fill(false);
    const topoOrder: number[] = [];
    const topsort = (index: number): void => {
      if (visited[index]) return;
      visited[index] = true;
      topoOrder.push(index);
      children[index].forEach((c) => {
        layer[c] = Math.max(layer[c], layer[index] + 1);
        topsort(c);
      });
    };
    roots.forEach(topsort);
    // Orphans / cycles that are not reachable from a root get their own first column.
    nodes.forEach((_, i) => {
      if (!visited[i]) {
        layer[i] = 0;
        topoOrder.push(i);
      }
    });
    // Keep the layer (left/right column) assignment from the topological walk, but give every node
    // a stable vertical slot that mirrors the original workflow order: the first node in the workflow
    // is drawn at the top, the next below it, and so on. This matches the sorting the user sees in the
    // workflow designer, regardless of DFS visit order.
    const slot = new Array<number>(nodes.length).fill(0);
    nodes.forEach((_, i) => {
      slot[i] = i;
    });

    const boxes: HistoryDiagramBox[] = nodes.map((n, i) => ({
      x: startX + (hasEdges ? layer[i] * colW : 0),
      y: startY + slot[i] * (boxH + gap),
      label: this.diagramNodeLabel(n),
      key: keys[i],
      index: i,
      node: n,
      events: n.events ?? [],
      created: n.created ?? null,
      changedDescendants: [],
    }));

    let links: HistoryDiagramLink[] = [];
    if (hasEdges) {
      // Left-to-right elbow connectors: out of the parent's right edge, into the child's left edge.
      links = [];
      children.forEach((kids, i) => {
        kids.forEach((child) => {
          const x1 = boxes[i].x + boxW;
          const y1 = boxes[i].y;
          const x2 = boxes[child].x;
          const y2 = boxes[child].y;
          const midX = (x1 + x2) / 2;
          links.push({ d: `M ${x1} ${y1} H ${midX} V ${y2} H ${x2}`, from: i, to: child });
        });
      });
    } else {
      // No connectivity info: keep a simple downward chain between consecutive nodes.
      links = nodes.slice(1).map((_, i) => {
        const y1 = boxes[i].y + boxH / 2;
        const y2 = boxes[i + 1].y - boxH / 2;
        return { d: `M ${startX + boxW / 2} ${y1} V ${y2}`, from: i, to: i + 1 };
      });
    }

    const maxLayer = hasEdges ? nodes.reduce((max, _n, i) => Math.max(max, layer[i]), 0) : 0;
    const bottom = startY + nodes.length * (boxH + gap);
    return {
      boxes,
      links,
      width: startX + (maxLayer + 1) * colW + 32 + 380,
      height: bottom + AiAssistant.HISTORY_DIAGRAM_BOTTOM_PAD,
    };
  }

  /** Truncated `label · kind` text for a diagram box. */
  private diagramNodeLabel(node: HistoryDiagramNode): string {
    const base = (node.label ?? node.name ?? "").trim();
    const kind = (node.kind ?? node.type ?? "").trim();
    const text = kind && kind !== base ? `${base} · ${kind}` : base;
    return text.length > 28 ? `${text.slice(0, 27)}…` : text;
  }

  /** Lazily created 2D context used to measure diagram label widths for truncation. */
  private labelMeasure: { ctx: CanvasRenderingContext2D } | null = null;

  /**
   * The label of a diagram box, truncated so it never overflows the rounded box rect. The box width
   * differs by kind (workflow 200px, form tree 170px) and the text starts right of the change dot, so
   * the available width is measured with the real font and `…`-appended when it does not fit.
   */
  historyBoxText(kind: string, box: HistoryDiagramBox): string {
    const text = box.label ?? "";
    const boxW = this.historyBoxWidth(kind);
    // Text x is b.x+18 when a change dot is drawn (see template), else b.x+8. Use the tighter (dot)
    // offset so the label never collides with the dot; box rect has 6px corner radius.
    const avail = boxW - 18 - 9;
    return this.fitLabel(text, avail);
  }

  /**
   * The horizontal size of a diagram box, matching the layout width used for the given kind.
   */
  historyBoxWidth(kind: string): number {
    return kind === "workflow" ? 200 : this.historyDiagramBoxWidth;
  }

  /**
   * Tooltip for a diagram box. When its label had to be truncated to fit the box (i.e. it ends with an
   * ellipsis), the FULL label is returned so hovering the node reveals the whole text. Otherwise the
   * tip falls back to the existing future-node hint (or an empty string for a plain node).
   */
  historyNodeTooltip(scope: string, kind: string, box: HistoryDiagramBox): string {
    const shown = this.historyBoxText(kind, box);
    const full = box.label ?? "";
    // fitLabel only ever appends "…" when the text did not fit, so its presence means truncation.
    if (full && shown.endsWith("…") && shown !== full) return full;
    return this.historyFutureNode(scope, kind, box)
      ? "Element existiert in diesem Stand noch nicht (wird in einem späteren Stand erzeugt)"
      : "";
  }

  /** Closes the open change-details popup (used when the user clicks anywhere outside of it). */
  closeHistoryDetail(): void {
    if (!this.expandedHistoryNode) return;
    this.expandedHistoryNode = null;
    this.historyDetailPan = { x: 0, y: 0 };
    this.historyDetailDragging = false;
    this.historyDetailDragStart = null;
    this.historyPropsCollapsed = true;
    this.cdr.markForCheck();
  }

  /** Truncates a label with an ellipsis so it fits `avail` px in the 11px box font. */
  private fitLabel(text: string, avail: number): string {
    if (avail <= 0 || !text) return "";
    if (!this.labelMeasure) {
      const canvas = document.createElement("canvas");
      this.labelMeasure = { ctx: canvas.getContext("2d") as CanvasRenderingContext2D };
    }
    const ctx = this.labelMeasure.ctx;
    ctx.font = "11px system-ui, -apple-system, 'Segoe UI', sans-serif";
    if (ctx.measureText(text).width <= avail) return text;
    // Binary search the longest prefix whose width fits, then append an ellipsis.
    let lo = 1;
    let hi = text.length;
    let best = 1;
    while (lo <= hi) {
      const mid = (lo + hi) >> 1;
      const w = ctx.measureText(text.slice(0, mid)).width;
      if (w <= avail) {
        best = mid;
        lo = mid + 1;
      } else {
        hi = mid - 1;
      }
    }
    if (best >= text.length) return text;
    let cut = best;
    let shown = text.slice(0, cut) + "…";
    while (cut > 0 && ctx.measureText(shown).width > avail) {
      cut -= 1;
      shown = text.slice(0, cut) + "…";
    }
    return shown;
  }

  /** Unique, stable keys for the diagram nodes (technical name → path → index). */
  private historyNodeKeys(nodes: HistoryDiagramNode[]): string[] {
    const used = new Map<string, number>();
    return nodes.map((n, i) => {
      const base = (n.name ?? "").trim() || (n.path ?? "").trim() || `#${i}`;
      const count = used.get(base) ?? 0;
      used.set(base, count + 1);
      return count === 0 ? base : `${base}#${count + 1}`;
    });
  }

  /** The layout for either diagram kind ("form" tree or "workflow" flow). */
  historyGraphLayout(history: HistoryReport | null | undefined, kind: string): HistoryDiagramLayout {
    return kind === "workflow" ? this.historyWorkflowLayout(history) : this.historyDiagramLayout(history);
  }

  /** Title of a diagram (form title or "Workflow"). */
  historyGraphTitle(history: HistoryReport | null | undefined, kind: string): string {
    if (kind === "workflow") return "Workflow";
    return `Aufbau — ${history?.diagram?.title ?? "Formular"}`;
  }

  /** Resolves the currently selected time-slice cutoff for a rendered graph instance. */
  private historyCutoff(scope: string, kind: string): string | null {
    return this.historyTimeSlice.get(`${scope}:${kind}`) ?? null;
  }

  /** Whether the time-slice slider should be shown (needs at least two saved states). */
  historySliceVisible(history: HistoryReport | null | undefined, kind: string): boolean {
    return this.historySliceStops(history, kind).length > 1;
  }

  /** The stops (saved states / Speicherungen) of the time-slice slider, oldest at the top. */
  historySliceStops(history: HistoryReport | null | undefined, kind: string): HistorySliceStop[] {
    if (!history) return [];
    const raw: Array<{ at: string; author: string | null; label: string }> = [];
    if (kind === "workflow") {
      for (const w of this.historyWorkflowEntries(history)) {
        if (!w.at) continue;
        raw.push({
          at: w.at,
          author: w.author,
          label: w.name?.trim() || "Workflow-Aktualisierung",
        });
      }
    } else {
      // The COMPLETE `history.snapshots` list (every save backup + every explicit version) drives the
      // time-slice slider, so each saved state of the form is a stop — independent of the diff limit.
      // Older payloads fall back to the diffed `versions` and then the chart `timeline`.
      const snapshots = history.snapshots ?? [];
      if (snapshots.length > 0) {
        for (const s of snapshots) {
          const at = s.at ?? null;
          if (!at) continue;
          raw.push({
            at,
            author: s.author ?? null,
            label:
              [s.label, s.version != null ? `Version ${s.version}` : null, s.source]
                .filter((val) => !!val)
                .join(" · ") || "Speicherung",
          });
        }
      }
      if (raw.length === 0) {
        for (const v of history.versions ?? []) {
          const at = v.publishedAt ?? v.modifiedAt ?? null;
          if (!at) continue;
          raw.push({
            at,
            author: v.author ?? v.editor ?? null,
            label:
              [v.label, v.version != null ? `Version ${v.version}` : null, v.source]
                .filter((val) => !!val)
                .join(" · ") || "Speicherung",
          });
        }
      }
      if (raw.length === 0) {
        for (const t of history.timeline ?? []) {
          if (!t.date) continue;
          raw.push({
            at: t.date,
            author: t.author ?? null,
            label:
              [t.label, t.version != null ? `Version ${t.version}` : null, t.source]
                .filter((val) => !!val)
                .join(" · ") || "Speicherung",
          });
        }
      }
    }
    raw.sort((a, b) => (a.at < b.at ? -1 : a.at > b.at ? 1 : 0));
    if (raw.length === 1) {
      return [{ ...raw[0], top: 50 }];
    }
    return raw.map((r, i) => ({
      ...r,
      top: (i / (raw.length - 1)) * 100,
    }));
  }

  /** Compact display of an ISO/date-time string for the slider labels. */
  private historyShortTime(at: string): string {
    const trimmed = at.replace(/\.[0-9]{1,6}Z$/i, "Z");
    const d = new Date(trimmed);
    if (Number.isNaN(d.getTime())) return at;
    return d.toLocaleString([], {
      day: "2-digit",
      month: "2-digit",
      year: "2-digit",
      hour: "2-digit",
      minute: "2-digit",
    });
  }

  /** Vertical label of a time-slice stop: time + user. */
  historySliceStopLabel(stop: HistorySliceStop): string {
    const when = this.historyShortTime(stop.at);
    return stop.author ? `${when} · ${stop.author}` : when;
  }

  /** Whether a stop is the currently active one. */
  historySliceActive(scope: string, kind: string, stop: HistorySliceStop): boolean {
    return this.historyCutoff(scope, kind) === stop.at;
  }

  /** Selects a time-slice stop (toggling back to "everything" when it is already selected). */
  historySliceSelect(scope: string, kind: string, stop: HistorySliceStop): void {
    const key = `${scope}:${kind}`;
    const next = this.historyCutoff(scope, kind) === stop.at ? null : stop.at;
    this.historyTimeSlice.set(key, next);
    this.expandedHistoryNode = null;
    this.cdr.markForCheck();
  }

  /** Vertical position (0..100 %) of the draggable round thumb on the time-slice rail. */
  historySliceThumbTop(scope: string, kind: string, history: HistoryReport | null | undefined): number {
    const active = this.historyCutoff(scope, kind);
    if (active) {
      const match = this.historySliceStops(history, kind).find((s) => s.at === active);
      if (match) return match.top;
    }
    const stops = this.historySliceStops(history, kind);
    if (stops.length === 0) return 0;
    // No slice selected: park the thumb on the newest state at the bottom.
    return stops[stops.length - 1].top;
  }

  /** Whether a drag on the time-slice rail is currently in progress. */
  private timesliceDragging = false;

  /** Starts dragging the round thumb along the vertical rail. */
  onTimesliceThumbDown(
    event: PointerEvent,
    scope: string,
    kind: string,
    history: HistoryReport | null | undefined,
  ): void {
    event.preventDefault();
    this.timesliceDragging = true;
    this.expandedHistoryNode = null;
    (event.currentTarget as HTMLElement | null)?.setPointerCapture?.(event.pointerId);
    this.onTimesliceThumbMove(event, scope, kind, history);
  }

  /** While dragging, maps the pointer Y to the nearest slice and selects it (scrolls the timeline). */
  onTimesliceThumbMove(
    event: PointerEvent,
    scope: string,
    kind: string,
    history: HistoryReport | null | undefined,
  ): void {
    if (!this.timesliceDragging) return;
    const host = (event.currentTarget as HTMLElement | null)?.closest?.(".cb-ai-history-timeslice");
    if (!host) return;
    const rect = host.getBoundingClientRect();
    if (rect.height <= 0) return;
    const stops = this.historySliceStops(history, kind);
    if (stops.length === 0) return;
    let pct = ((event.clientY - rect.top) / rect.height) * 100;
    pct = Math.max(0, Math.min(100, pct));
    // Snap to the nearest stop so dragging always lands on an actual saved state.
    let nearest = stops[0];
    let bestDist = Number.POSITIVE_INFINITY;
    for (const s of stops) {
      const dist = Math.abs(s.top - pct);
      if (dist < bestDist) {
        bestDist = dist;
        nearest = s;
      }
    }
    this.historyTimeSlice.set(`${scope}:${kind}`, nearest.at);
    this.expandedHistoryNode = null;
    this.cdr.markForCheck();
  }

  /** Ends the thumb drag. */
  onTimesliceThumbUp(event?: PointerEvent): void {
    if (event?.currentTarget) {
      try {
        (event.currentTarget as HTMLElement).releasePointerCapture?.(event.pointerId);
      } catch {
        /* ignore */
      }
    }
    this.timesliceDragging = false;
  }

  /** Count of the currently active stop index in the time-slice list, or the newest state if none
   *  is selected. Used by the wheel handler to step through saved states. */
  private historyActiveStopIndex(scope: string, kind: string, history: HistoryReport | null | undefined): number {
    const stops = this.historySliceStops(history, kind);
    if (stops.length === 0) return -1;
    const active = this.historyCutoff(scope, kind);
    if (active) {
      const idx = stops.findIndex((s) => s.at === active);
      if (idx >= 0) return idx;
    }
    return stops.length - 1; // no selection → newest state at the bottom
  }

  /** Moves the time-slice thumb with the mouse wheel (step through the saved states). Flying over
   *  the rail or the thumb and scrolling walks the timeline one state per wheel step — like a zoom
   *  into an earlier (negative delta) or later (positive delta) saved state. */
  onTimesliceWheel(event: WheelEvent, scope: string, kind: string, history: HistoryReport | null | undefined): void {
    event.preventDefault();
    const stops = this.historySliceStops(history, kind);
    if (stops.length === 0) return;
    const current = this.historyActiveStopIndex(scope, kind, history);
    if (current < 0) return;
    const direction = event.deltaY > 0 ? 1 : -1;
    const next = Math.max(0, Math.min(stops.length - 1, current + direction));
    if (next === current) return;
    this.historyTimeSlice.set(`${scope}:${kind}`, stops[next].at);
    this.expandedHistoryNode = null;
    this.cdr.markForCheck();
  }

  /** The events of a node box, filtered by the active time-slice cutoff. */
  historyVisibleEvents(scope: string, kind: string, box: HistoryDiagramBox): HistoryNodeEvent[] {
    const cutoff = this.historyCutoff(scope, kind);
    if (!cutoff) return box.events;
    return box.events.filter((e) => (e.at ?? "") <= cutoff);
  }

  /** Number of events of a node box visible within the active time-slice. */
  historyVisibleEventsLength(scope: string, kind: string, box: HistoryDiagramBox): number {
    return this.historyVisibleEvents(scope, kind, box).length;
  }

  /** Whether a node box counts as "changed/added" within the active time-slice. */
  historyVisibleChanged(scope: string, kind: string, box: HistoryDiagramBox): boolean {
    return this.historyVisibleEventsLength(scope, kind, box) > 0;
  }

  /** Whether the "created" indicator of a node box is visible within the active time-slice. */
  historyVisibleCreated(scope: string, kind: string, box: HistoryDiagramBox): boolean {
    if (box.node.removed) return true;
    if (!box.node.created || !box.node.created.at) return box.node.created != null;
    const cutoff = this.historyCutoff(scope, kind);
    if (!cutoff) return true;
    return box.node.created.at <= cutoff;
  }

  /**
   * Whether a node does NOT yet exist at the selected time-slice cutoff, i.e. it was only added in a
   * LATER (future) snapshot. Such nodes stay visible so the structure is readable, but are marked as
   * "Zukunft" (dashed/faded) so it is obvious they are generated only in a later timeline.
   */
  historyFutureNode(scope: string, kind: string, box: HistoryDiagramBox): boolean {
    if (box.node.removed) return false;
    if (!box.node.created || !box.node.created.at) return false;
    const cutoff = this.historyCutoff(scope, kind);
    if (!cutoff) return false;
    return box.node.created.at > cutoff;
  }

  /** Descendant boxes that still count as "changed" within the active time-slice. */
  historyVisibleChangedDescendantBoxes(
    scope: string,
    kind: string,
    history: HistoryReport | null | undefined,
    box: HistoryDiagramBox,
  ): HistoryDiagramBox[] {
    if (!history || box.changedDescendants.length === 0) return [];
    const layout = this.historyDiagramLayout(history);
    return box.changedDescendants
      .map((i) => layout.boxes[i])
      .filter((b): b is HistoryDiagramBox => !!b && this.historyVisibleChanged(scope, kind, b));
  }

  /** Latest visible change of a descendant, shown on the parent's badge. */
  historyVisibleLastChangeLabel(scope: string, kind: string, box: HistoryDiagramBox): string {
    const events = this.historyVisibleEvents(scope, kind, box);
    const last = events[events.length - 1];
    if (!last) return "";
    return [this.historyEventActionLabel(last.action), last.snapshot, last.author].filter((v) => !!v).join(" · ");
  }

  /** Name of the user that made the most recent visible change on a node (or ""). */
  historyVisibleAuthor(scope: string, kind: string, box: HistoryDiagramBox): string {
    const events = this.historyVisibleEvents(scope, kind, box);
    const last = events[events.length - 1];
    return (last && last.author) || "";
  }

  /** Approximate pixel width of the author badge pill for a given name. */
  historyAuthorBadgeWidth(name: string): number {
    const n = (name || "").length;
    return n === 0 ? 0 : Math.max(30, n * 6 + 16);
  }

  /** Unique SVG marker id per rendered diagram instance (chat vs popup, form vs workflow). Pass
   *  `active` to address the darkorange variant used for the currently selected path. */
  historyArrowId(scope: string, kind: string, active = false): string {
    return `${`cb-ai-arrow-${scope}-${kind}`}${active ? "-active" : ""}`;
  }

  /** `url(#…)` reference to that marker. Pass `active` for the darkorange selected-path variant. */
  historyArrowUrl(scope: string, kind: string, active = false): string {
    return `url(#${this.historyArrowId(scope, kind, active)})`;
  }

  /** DOM id of a graph cell (used by the badge "scroll to the changed element" action). */
  historyNodeDomId(scope: string, kind: string, box: HistoryDiagramBox): string {
    return `cb-hist-${scope}-${kind}-${box.index}`;
  }

  /** Opens/closes the change details of one element (the element acts like a switch). The event is
   *  stopped so the click does not bubble to the graph background (which closes the popup). */
  toggleHistoryNode(key: string, event?: Event): void {
    event?.stopPropagation();
    // Opening a node starts the popup from its auto-computed position next to the box.
    this.historyDetailPan = { x: 0, y: 0 };
    this.historyDetailDragging = false;
    this.historyDetailDragStart = null;
    this.expandedHistoryNode = this.expandedHistoryNode === key ? null : key;
    // Always start a freshly opened popup with the properties block folded.
    this.historyPropsCollapsed = true;
    this.cdr.markForCheck();
  }

  /** Expands/collapses the "Aktuelle Eigenschaften" block inside the open details popup. */
  toggleHistoryProps(): void {
    this.historyPropsCollapsed = !this.historyPropsCollapsed;
    this.cdr.markForCheck();
  }

  isHistoryNodeExpanded(key: string): boolean {
    return this.expandedHistoryNode === key;
  }

  /** Whether a box represents an HTML-Abschlusseite / ending-page node (FC_SHOW_TEMPLATE). Painted as
   *  a darkorange node with white text so the consumer-facing end pages stand out. */
  historyIsEndPage(box: HistoryDiagramBox): boolean {
    const type = (box.node.type ?? "").trim();
    const label = ((box.node.label ?? "") + " " + (box.node.name ?? "")).toLowerCase();
    return (
      /show.?template/i.test(type) ||
      /html/i.test(type) ||
      /abschluss/i.test(type.concat(" ", label)) ||
      /ending.?page|endpage|endseite|end page/i.test(label)
    );
  }

  /** Whether a box represents a trigger-button node (the SEQUENCE root that opens a workflow path,
   *  named after its "Absenden" submit button). Painted as a blue node with white text. */
  historyIsTrigger(box: HistoryDiagramBox): boolean {
    const type = (box.node.type ?? "").trim();
    return /SEQUENCE/i.test(type);
  }

  /** Whether a box represents a state-change node (FC_CHANGE_STATE). Painted as a green node with
   *  white text so "Set status to …" steps stand out from ordinary action nodes. */
  historyIsChangeState(box: HistoryDiagramBox): boolean {
    const type = (box.node.type ?? "").trim();
    return /CHANGE.?STATE/i.test(type);
  }

  /** Rows (attribute → value) of a node's CURRENT properties. Every node carries its latest-state
   *  properties (`currentProps`) so the "Aktuelle Eigenschaften" area is visible on all of them. When
   *  the live `currentProps` is sparse (e.g. a structural/workflow node whose parameters are only
   *  present in the snapshots), the node's attached per-backup property snapshots (`props`) and its
   *  change-event fields are merged in as well, so every real property still shows — mirroring the
   *  form tree, which lists every element property. */
  historyNodePropertiesAt(scope: string, kind: string, box: HistoryDiagramBox): Array<{ key: string; value: string }> {
    const current = (box.node?.currentProps ?? {}) as Record<string, unknown>;
    const rows: Array<{ key: string; value: string }> = [];
    const add = (key: string, value: unknown): void => {
      if (value === undefined || value === null || String(value) === "") return;
      if (!rows.some((r) => r.key === key)) rows.push({ key, value: String(value) });
    };
    // Primary source: the node's CURRENT (latest-state) properties.
    Object.keys(current).forEach((k) => add(k, current[k]));
    // Supplement: serialised property snapshots attached per backup, so nodes whose live
    // custom-parameter extraction came up sparse still show their real parameters.
    const snapshots = (box.node?.props ?? []) as HistoryNodePropSnapshot[];
    const snapshotProps = snapshots[snapshots.length - 1]?.props;
    if (snapshotProps && typeof snapshotProps === "object") {
      Object.entries(snapshotProps).forEach(([k, v]) => add(k, v));
    }
    // Supplement: attribute values reconstructed from the change events.
    this.historyNodePropertiesFromEvents(scope, kind, box).forEach((r) => add(r.key, r.value));
    // Always surface at least the node's identity fields, so structural containers that carry no
    // custom parameters still show a non-empty "Aktuelle Eigenschaften" area.
    if (!current["Name"]) add("Name", box.node?.name ?? box.node?.label ?? box.label);
    if (!current["Type"]) add("Type", box.node?.type ?? box.node?.kind);
    return rows;
  }

  /** Reconstructs a best-effort property table from the node's visible change events: for every
   *  attribute ever changed it shows the value it had at the selected time (the most recent visible
   *  `to`), which lets the form tree (no serialised snapshots) still show a properties table. */
  private historyNodePropertiesFromEvents(
    scope: string,
    kind: string,
    box: HistoryDiagramBox,
  ): Array<{ key: string; value: string }> {
    const byAttr = new Map<string, string>();
    this.historyVisibleEvents(scope, kind, box).forEach((e) => {
      (e.fields ?? []).forEach((f) => {
        const attr = f.attr;
        if (!attr) return;
        const to = f.toDisplay ?? f.to;
        if (to != null && to !== "") byAttr.set(attr, String(to));
      });
    });
    return [...byAttr.entries()].map(([key, value]) => ({ key, value }));
  }

  /** Indices of all nodes on the straight path that contains the selected (expanded) box: its root
   *  ancestor, itself and every descendant. Used to colour the arrows of that path darkorange. */
  private historySelectedPathNodeIndexes(graph: HistoryDiagramLayout): Set<number> {
    const out = new Set<number>();
    if (!this.expandedHistoryNode || graph.boxes.length === 0) return out;
    const sel = graph.boxes.findIndex((b) => b.key === this.expandedHistoryNode);
    if (sel < 0) return out;

    // Walk the ancestor chain (root → selected) using the parent back-reference on each node.
    let cur: number | null | undefined = sel;
    while (cur != null && !out.has(cur)) {
      out.add(cur);
      cur = graph.boxes[cur]?.node?.parent ?? null;
    }
    // Walk every descendant of the selected node via the flow links (selected → leaves).
    let grow = true;
    while (grow) {
      grow = false;
      for (const link of graph.links) {
        if (link.from == null || link.to == null) continue;
        if (out.has(link.from) && !out.has(link.to)) {
          out.add(link.to);
          grow = true;
        }
      }
    }
    return out;
  }

  /** Whether an edge arrow belongs to the path of the currently selected node (and thus should be
   *  coloured darkorange). Only meaningful for the workflow flow graph. */
  historySelectedPathLink(
    kind: string,
    graph: HistoryDiagramLayout | null | undefined,
    link: HistoryDiagramLink,
  ): boolean {
    if (kind !== "workflow" || !graph || link.from == null || link.to == null) return false;
    if (!this.expandedHistoryNode) return false;
    const onPath = this.historySelectedPathNodeIndexes(graph);
    return onPath.has(link.from) && onPath.has(link.to);
  }

  /** Descendant boxes that carry change events (a parent's badge list). */
  historyChangedDescendantBoxes(
    history: HistoryReport | null | undefined,
    box: HistoryDiagramBox,
  ): HistoryDiagramBox[] {
    if (!history || box.changedDescendants.length === 0) return [];
    const layout = this.historyDiagramLayout(history);
    return box.changedDescendants.map((i) => layout.boxes[i]).filter((b): b is HistoryDiagramBox => !!b);
  }

  /** Opens the details of a descendant and scrolls its representation into view. */
  focusHistoryNode(event: Event, scope: string, kind: string, target: HistoryDiagramBox): void {
    event.stopPropagation();
    this.expandedHistoryNode = target.key;
    this.historyDetailPan = { x: 0, y: 0 };
    this.historyDetailDragging = false;
    this.historyDetailDragStart = null;
    this.historyPropsCollapsed = true;
    this.cdr.markForCheck();
    setTimeout(() => {
      const el = document.getElementById(this.historyNodeDomId(scope, kind, target));
      el?.scrollIntoView({ behavior: "smooth", block: "center", inline: "center" });
    }, 30);
  }

  /** Monotonic id to correlate the diagnostic dumps of one maximize attempt. */
  private historyGraphDebugSeq = 0;

  /**
   * DIAGNOSTIC (capture phase): proves whether the maximize button receives the physical click at
   * all. If this logs but `openHistoryGraph` does not, an ancestor cancelled the event; if neither
   * logs, the button is not hit (covered / clipped / not rendered).
   */
  private readonly historyGraphClickProbe = (event: MouseEvent): void => {
    const target = event.target as Element | null;
    const button = target?.closest?.(".cb-ai-history-expand") ?? null;
    if (!button) return;
    const rect = button.getBoundingClientRect();
    console.info("[CodBi][history-graph] DIAG expand-button click (capture)", {
      targetTag: target?.tagName,
      targetClass: typeof target?.className === "string" ? target.className : null,
      buttonRect: {
        x: Math.round(rect.x),
        y: Math.round(rect.y),
        w: Math.round(rect.width),
        h: Math.round(rect.height),
      },
      defaultPrevented: event.defaultPrevented,
    });
  };

  private readonly historyGraphClickBubbleProbe = (event: MouseEvent): void => {
    const target = event.target as Element | null;
    if (!target?.closest?.(".cb-ai-history-expand")) return;
    console.info("[CodBi][history-graph] DIAG expand-button click (bubble — event reached document)", {
      defaultPrevented: event.defaultPrevented,
    });
  };

  /**
   * Closes the details popup when the user clicks (mousedown) anywhere OUTSIDE it. The previous
   * approach — closing on the `<svg (click)>` — failed because the details popup can overflow the svg
   * bounds (it is a `<foreignObject>` whose content is not clipped), so a click on the part of the
   * overlay that sticks out of the svg never bubbles through the svg element. A document-level
   * `mousedown` listener (capture-free) instead inspects the actual click target: if it is neither
   * inside the detail overlay div nor inside a graph node `<g>` (and not a descendant badge/button
   * inside the overlay), the popup is closed. Using `mousedown` (not `click`) makes it feel immediate
   * and still lets a drag gesture on the popup's drag handle work (pointer-driven drag handles its
   * own events).
   */
  private readonly historyDetailOutsideHandler = (event: MouseEvent): void => {
    if (!this.expandedHistoryNode) return;
    const target = event.target as Element | null;
    if (!target || typeof target.closest !== "function") return;
    // A click inside the popup itself or on a graph node box keeps the popup open.
    if (
      target.closest(".cb-ai-history-detail-overlay") ||
      target.closest(".cb-ai-history-node") ||
      target.closest(".cb-ai-history-timeslice") ||
      target.closest(".cb-ai-history-subbadge")
    ) {
      return;
    }
    this.closeHistoryDetail();
  };

  /** Opens the maximized graph popup for the given kind (the graph whose expand button was clicked). */
  openHistoryGraph(history: HistoryReport, kind: "form" | "workflow"): void {
    const seq = ++this.historyGraphDebugSeq;
    this.historyGraphMaximized = false;
    this.historyGraphKind = kind;
    console.info(`[CodBi][history-graph] #${seq} DIAG maximize handler reached`, {
      kind,
      historyPresent: !!history,
      diagramNodes: history?.diagram?.nodes?.length ?? 0,
      workflowNodes: history?.workflow?.diagram?.nodes?.length ?? 0,
      visibleBefore: this.historyGraphVisible,
    });
    this.historyGraphData = history;
    this.historyGraphVisible = true;
    this.cdr.markForCheck();
    // Dump the rendered popup + stacking after PrimeNG has appended it and the open animation ran.
    setTimeout(() => this.logHistoryGraphDom(`#${seq} open+0ms`), 0);
    setTimeout(() => this.logHistoryGraphDom(`#${seq} open+250ms`), 250);
    setTimeout(() => this.logHistoryGraphDom(`#${seq} open+900ms`), 900);
  }

  /**
   * Closes the maximized graph popup. The data is cleared so the (potentially large) SVG is torn
   * down instead of lingering behind the designer after the dialog is hidden.
   */
  closeHistoryGraph(): void {
    this.historyGraphVisible = false;
    // Let PrimeNG finish its hide animation before the content is destroyed, then sweep any mask
    // PrimeNG may have orphaned (the "dark area stays and blocks the designer" symptom).
    setTimeout(() => {
      if (this.historyGraphVisible) return; // reopened during the close transition
      this.historyGraphData = null;
      this.hideHistoryGraphMask();
      this.cdr.markForCheck();
    }, 260);
  }

  /** Keeps [visible] in sync; closing also sweeps the mask even if PrimeNG emits no onHide. */
  onHistoryGraphVisibleChange(visible: boolean): void {
    console.info("[CodBi][history-graph] DIAG visibleChange", visible, {
      dataPresent: !!this.historyGraphData,
    });
    this.historyGraphVisible = visible;
    if (!visible) {
      // PrimeNG's onHide is emitted from its animation lifecycle, which does not run in this
      // embedded context — remove the mask/scroll-lock ourselves after the close transition.
      setTimeout(() => {
        if (this.historyGraphVisible) return; // reopened during the close transition
        this.hideHistoryGraphMask();
        this.historyGraphData = null;
        this.cdr.markForCheck();
      }, 260);
      this.cdr.markForCheck();
    }
  }

  /** DIAGNOSTIC: proves whether PrimeNG's animation lifecycle (`onShow`) runs at all here. */
  onHistoryGraphShow(): void {
    console.info("[CodBi][history-graph] DIAG onShow emitted");
  }

  /**
   * Runs after PrimeNG has hidden the dialog: tears the graph down and hides the modal mask.
   */
  onHistoryGraphHide(): void {
    this.historyGraphVisible = false;
    this.historyGraphData = null;
    this.hideHistoryGraphMask();
    this.cdr.markForCheck();
  }

  /**
   * Hides the modal mask WITHOUT touching the DOM directly.
   *
   * PrimeNG renders the mask as `<div *ngIf="maskVisible">` and the dialog container lives INSIDE
   * it. Removing the mask element ourselves therefore detached a node Angular still owned and broke
   * every subsequent open (the dialog element no longer existed). PrimeNG's `onAnimationEnd` would
   * set `maskVisible = false`, but its animation lifecycle does not run in this embedded context, so
   * we set the flag on the component instance — Angular then removes mask+dialog consistently and
   * the next open recreates them.
   */
  private hideHistoryGraphMask(): void {
    const dialog = this.historyDialogRef as unknown as
      | { maskVisible?: boolean; cd?: { markForCheck?: () => void } }
      | undefined;
    console.info("[CodBi][history-graph] DIAG hideHistoryGraphMask", {
      componentFound: !!dialog,
      maskVisible: dialog?.maskVisible ?? null,
      masksInDom: document.querySelectorAll(".cb-ai-history-mask").length,
      bodyLocked: document.body.classList.contains("p-overflow-hidden"),
    });
    // Never hide a mask while the popup is (again) visible — a fast close→reopen must not win.
    if (this.historyGraphVisible) return;
    if (dialog && dialog.maskVisible) {
      dialog.maskVisible = false;
      dialog.cd?.markForCheck?.();
    }
    // Only release the body lock when no other modal mask is still present (other dialogs).
    setTimeout(() => {
      if (document.querySelectorAll(".p-dialog-mask").length === 0) {
        document.body.classList.remove("p-overflow-hidden");
        document.body.style.removeProperty("overflow");
      }
    }, 0);
  }

  /** Width of the floating detail card, in graph coordinates. Wide enough that the long property
   *  values ("Aktuelle Eigenschaften") do not wrap to only a few characters per line. */
  readonly historyDetailWidth = 470;

  /** Horizontal position of a detail card: right of the box when it fits, else left of it. The
   *  user's manual drag offset (`historyDetailPan`) is added so the popup can be moved within the
   *  graph. */
  historyDetailX(graph: HistoryDiagramLayout, box: HistoryDiagramBox): number {
    const right = box.x + this.historyDiagramBoxWidth + 8;
    const base =
      right + this.historyDetailWidth <= graph.width ? right : Math.max(8, box.x - this.historyDetailWidth - 8);
    return Math.max(0, Math.min(graph.width - this.historyDetailWidth, base + this.historyDetailPan.x));
  }

  /** Vertical position of a detail card: below the box when it fits, else above it. The user's
   *  manual drag offset (`historyDetailPan`) is added so the popup can be moved within the graph. */
  historyDetailY(scope: string, kind: string, graph: HistoryDiagramLayout, box: HistoryDiagramBox): number {
    const height = this.historyDetailHeight(scope, kind, box);
    const below = box.y + this.historyDiagramBoxHeight / 2 + 6;
    const base =
      below + height <= graph.height ? below : Math.max(4, box.y - this.historyDiagramBoxHeight / 2 - 6 - height);
    return Math.max(0, Math.min(Math.max(0, graph.height - height), base + this.historyDetailPan.y));
  }

  /** Height of a detail card (grows with the number of events / changed descendants, capped). */
  historyDetailHeight(scope: string, kind: string, box: HistoryDiagramBox): number {
    const events = box.events.length;
    const descendants = box.changedDescendants.length;
    // Every node now also lists its CURRENT properties ("Aktuelle Eigenschaften"), so the popup must
    // grow with that table too — otherwise content is cut off. The row count mirrors the merged rows
    // rendered by historyNodePropertiesAt (currentProps + snapshot + event-derived properties). When
    // the block is collapsed (default) only its header contributes, so the popup stays compact.
    const propsRows = this.historyPropsCollapsed ? 0 : this.historyNodePropertiesAt(scope, kind, box).length;
    return Math.min(520, Math.max(150, 96 + events * 74 + descendants * 34 + Math.max(0, propsRows - 1) * 22));
  }

  /** Starts dragging the details popup by its header. Pointer capture keeps the move events flowing
   *  even when the pointer leaves the popup, and left-click only so text selection inside the popup
   *  is not blocked. */
  onHistoryDetailPanStart(event: PointerEvent): void {
    if (event.button !== 0) return;
    event.preventDefault();
    this.historyDetailDragging = true;
    this.historyDetailDragStart = {
      px: event.clientX,
      py: event.clientY,
      x: this.historyDetailPan.x,
      y: this.historyDetailPan.y,
    };
    (event.currentTarget as HTMLElement | null)?.setPointerCapture?.(event.pointerId);
  }

  /** While dragging the popup header, translates the pointer delta into a new pan offset. */
  onHistoryDetailPanMove(event: PointerEvent): void {
    if (!this.historyDetailDragging || !this.historyDetailDragStart) return;
    this.historyDetailPan = {
      x: this.historyDetailDragStart.x + (event.clientX - this.historyDetailDragStart.px),
      y: this.historyDetailDragStart.y + (event.clientY - this.historyDetailDragStart.py),
    };
    this.cdr.markForCheck();
  }

  /** Ends the popup drag. */
  onHistoryDetailPanEnd(event?: PointerEvent): void {
    if (event?.currentTarget) {
      try {
        (event.currentTarget as HTMLElement).releasePointerCapture?.(event.pointerId);
      } catch {
        /* ignore */
      }
    }
    this.historyDetailDragging = false;
    this.historyDetailDragStart = null;
  }

  /** DIAGNOSTIC: dumps the popup/mask/chat stacking so a hidden or covered popup is visible. */
  private logHistoryGraphDom(stage: string): void {
    const dialogs = Array.from(document.querySelectorAll<HTMLElement>(".cb-ai-history-dialog")).map((el) =>
      this.describeHistoryGraphElement(el),
    );
    const masks = Array.from(document.querySelectorAll<HTMLElement>(".cb-ai-history-mask")).map((el) =>
      this.describeHistoryGraphElement(el),
    );
    const allDialogs = Array.from(document.querySelectorAll<HTMLElement>(".p-dialog"))
      .map((el) => this.describeHistoryGraphElement(el))
      .sort((a, b) => Number(b["computedZ"] ?? 0) - Number(a["computedZ"] ?? 0));
    console.info(`[CodBi][history-graph] DIAG DOM ${stage}`, {
      state: {
        visible: this.historyGraphVisible,
        dataPresent: !!this.historyGraphData,
        expandedNode: this.expandedHistoryNode,
      },
      historyDialogCount: dialogs.length,
      historyMaskCount: masks.length,
      historyDialogs: dialogs,
      historyMasks: masks,
      allDialogStack: allDialogs.slice(0, 8),
      viewport: { w: window.innerWidth, h: window.innerHeight },
      activeElement: document.activeElement?.tagName,
    });
  }

  private describeHistoryGraphElement(el: HTMLElement): Record<string, unknown> {
    const style = getComputedStyle(el);
    const rect = el.getBoundingClientRect();
    return {
      tag: el.tagName,
      cls: typeof el.className === "string" ? el.className : String(el.className),
      inlineZ: el.style.zIndex,
      computedZ: style.zIndex,
      display: style.display,
      visibility: style.visibility,
      opacity: style.opacity,
      position: style.position,
      pointerEvents: style.pointerEvents,
      rect: {
        x: Math.round(rect.x),
        y: Math.round(rect.y),
        w: Math.round(rect.width),
        h: Math.round(rect.height),
      },
      parent: el.parentElement
        ? `${el.parentElement.tagName}.${
            typeof el.parentElement.className === "string" ? el.parentElement.className : ""
          }`
        : null,
      inCodbiHost: !!el.closest("cb-ai-assistant"),
      offsetParent: el.offsetParent
        ? `${(el.offsetParent as HTMLElement).tagName}.${
            typeof (el.offsetParent as HTMLElement).className === "string"
              ? (el.offsetParent as HTMLElement).className
              : ""
          }`
        : null,
    };
  }

  historyEventActionLabel(action: string | undefined): string {
    switch (action) {
      case "added":
        return "hinzugefügt";
      case "removed":
        return "entfernt";
      case "moved":
        return "verschoben";
      case "changed":
        return "geändert";
      default:
        return action ?? "";
    }
  }

  /** Who created the element and when (or that it predates the compared range). */
  historyCreatedLabel(box: HistoryDiagramBox): string {
    if (box.node.removed) return "Dieses Element wurde im verglichenen Zeitraum entfernt.";
    const created = box.created;
    if (!created) return "Erstellt vor dem verglichenen Zeitraum (nicht erfasst).";
    const when = [created.snapshot, created.at].filter((v) => !!v).join(" · ");
    return `Erstellt${when ? " in " + when : ""}${created.author ? " von " + created.author : ""}`;
  }

  /** Latest change of a descendant, shown on the parent's badge. */
  historyNodeLastChangeLabel(box: HistoryDiagramBox): string {
    const last = box.events[box.events.length - 1];
    if (!last) return "";
    return [this.historyEventActionLabel(last.action), last.snapshot, last.author].filter((v) => !!v).join(" · ");
  }

  /**
   * Builds the stacked bar chart "changes per version" from a history report: added (green),
   * removed (red) and changed (amber) counts per compared version.
   */
  private buildHistoryChart(canvas: HTMLCanvasElement, history: HistoryReport): Chart | null {
    const timeline = history.timeline ?? [];
    if (timeline.length === 0) return null;
    const config = {
      type: "bar",
      data: {
        labels: timeline.map((t) => t.label ?? `v${t.version ?? "?"}`),
        datasets: [
          {
            label: "Added",
            data: timeline.map((t) => t.added ?? 0),
            backgroundColor: "#39D088",
          },
          {
            label: "Removed",
            data: timeline.map((t) => t.removed ?? 0),
            backgroundColor: "#FF6B6B",
          },
          {
            label: "Changed",
            data: timeline.map((t) => t.changed ?? 0),
            backgroundColor: "#FFBB38",
          },
        ],
      },
      options: {
        responsive: true,
        maintainAspectRatio: false,
        plugins: { legend: { position: "bottom" } },
        scales: { x: { stacked: true }, y: { stacked: true, beginAtZero: true } },
      },
    } as unknown as ChartConfiguration;
    return new Chart(canvas, config);
  }

  /**
   * Builds one Chart.js instance for a statistics object (e.g. the Matomo summary JSON) on the given
   * canvas. `kind` selects the data source ("forms" / "fields" / "trend" / "day"), `type` the chart
   * type (bar / line / doughnut). Returns null when the requested chart cannot be derived from the
   * data — the canvas then stays empty.
   */
  private buildStatsChart(
    canvas: HTMLCanvasElement,
    stats: Record<string, unknown>,
    kind: "forms" | "fields" | "trend" | "day",
    type: StatsChartType,
  ): Chart | null {
    const palette = [
      "#2563eb",
      "#e67e22",
      "#16a34a",
      "#8b5cf6",
      "#0ea5e9",
      "#ef4444",
      "#f59e0b",
      "#14b8a6",
      "#ec4899",
      "#64748b",
    ];
    const labelFor = (r: Record<string, unknown>): string => {
      const raw = String(r["title"] ?? r["label"] ?? r["name"] ?? "?");
      return raw.length > 30 ? `${raw.slice(0, 29)}…` : raw;
    };
    const num = (v: unknown): number => {
      if (typeof v === "number") return Number.isFinite(v) ? v : 0;
      if (typeof v === "string") {
        const n = Number(v.replace(/,/g, ".").replace("%", ""));
        return Number.isFinite(n) ? n : 0;
      }
      return 0;
    };
    const trendDateLabel = (r: Record<string, unknown>): string => {
      const wd = String(r["weekdayDe"] ?? r["weekday"] ?? "");
      const m = String(r["date"] ?? "").match(/^(\d{4})-(\d{2})-(\d{2})$/);
      return m ? `${wd} ${m[3]}.${m[2]}.` : String(r["date"] ?? "");
    };

    let labels: string[] = [];
    let values: number[] = [];
    let colors: string[] = [];
    let label = "Page views";

    if (kind === "forms") {
      const rows = stats["top10MostCalledForms"] as Array<Record<string, unknown>> | undefined;
      if (!Array.isArray(rows) || rows.length === 0) return null;
      // Most-called forms by page views, ascending so the biggest sits on top.
      const sorted = [...rows].sort((a, b) => num(a["nb_hits"]) - num(b["nb_hits"]));
      labels = sorted.map(labelFor);
      values = sorted.map((r) => num(r["nb_hits"]));
      colors = sorted.map((_, i) => palette[i % palette.length]);
    } else if (kind === "day") {
      const day = stats["day"] as Record<string, unknown> | undefined;
      if (!day || typeof day !== "object") return null;
      const wd = String(day["weekdayDe"] ?? day["weekday"] ?? "");
      labels = [`${wd} ${String(day["date"] ?? "")}`.trim()];
      values = [num(day["nb_hits"])];
      colors = [palette[0]];
    } else if (kind === "trend") {
      const rows = stats["dailyTrend"] as Array<Record<string, unknown>> | undefined;
      if (!Array.isArray(rows) || rows.length === 0) return null;
      labels = rows.map(trendDateLabel);
      values = rows.map((r) => num(r["nb_hits"]));
      colors = [palette[0]];
      label = "Page views per day";
    } else {
      const fieldAnalytics = (stats["fieldAnalytics"] as Record<string, unknown> | undefined) ?? {};
      const rows = Array.isArray(fieldAnalytics["mostUsedFields"])
        ? (fieldAnalytics["mostUsedFields"] as Array<Record<string, unknown>>)
        : [];
      if (rows.length === 0) return null;
      labels = rows.map(labelFor);
      values = rows.map((r) => {
        for (const [key, value] of Object.entries(r)) {
          if (key === "label" || key === "name" || key === "rank") continue;
          const n = num(value);
          if (n > 0) return n;
        }
        return 0;
      });
      colors = values.map((_, i) => palette[i % palette.length]);
      label = "Field usage";
    }

    const dataset: Record<string, unknown> = {
      label,
      data: values,
      backgroundColor: type === "line" ? `${palette[0]}33` : colors,
    };
    if (type === "line") {
      dataset["borderColor"] = palette[0];
      dataset["tension"] = 0.25;
      dataset["fill"] = true;
      dataset["pointRadius"] = 3;
    } else if (type === "doughnut") {
      dataset["borderWidth"] = 1;
    } else {
      dataset["borderRadius"] = 4;
    }

    // The config is intentionally assembled dynamically (type + conditional options), so it is cast
    // via `unknown` — Chart.js's strict per-type config generics reject the union shape directly.
    const config = {
      type,
      data: { labels, datasets: [dataset] },
      options: {
        responsive: true,
        maintainAspectRatio: false,
        ...(type === "doughnut"
          ? { plugins: { legend: { position: "right" as const } } }
          : { plugins: { legend: { display: false } }, scales: { y: { beginAtZero: true } } }),
        ...(type === "bar" && kind === "forms" ? { indexAxis: "y" as const } : {}),
      },
    } as unknown as ChartConfiguration;
    return new Chart(canvas, config);
  }

  /** The chart types offered in the statistics-card toolbar (Bar / Line / Donut). */
  chartTypeOptions: Array<StatsChartType> = ["bar", "line", "doughnut"];

  /** English label for a chart-type toolbar button. */
  chartTypeLabel(t: StatsChartType): string {
    switch (t) {
      case "line":
        return "Line";
      case "doughnut":
        return "Donut";
      default:
        return "Bar";
    }
  }

  /** The chart type currently selected for a statistics bubble (default "bar"). */
  currentChartType(chartId: string): StatsChartType {
    return this.chatChartTypes.get(chartId) ?? "bar";
  }

  /** Switches the chart type of a statistics bubble and re-renders all its charts. */
  switchChartType(chartId: string, type: StatsChartType): void {
    this.chatChartTypes.set(chartId, type);
    const msg = this.chatMessages.find((m) => m.chartId === chartId);
    if (msg) {
      for (const id of [msg.chartId, msg.fieldsChartId, msg.trendChartId, msg.dayChartId]) {
        if (!id) continue;
        this.chatCharts.get(id)?.destroy();
        this.chatCharts.delete(id);
      }
    }
    this.renderChatCharts();
    this.cdr.markForCheck();
  }

  /**
   * Copies a chat message's text to the clipboard and briefly shows a "copied" state on its button.
   * Falls back to the legacy execCommand path when the async Clipboard API is unavailable.
   */
  copyChatMessage(text: string, index: number): void {
    const done = (): void => {
      this.copiedChatIndex = index;
      this.cdr.markForCheck();
      setTimeout(() => {
        if (this.copiedChatIndex === index) {
          this.copiedChatIndex = -1;
          this.cdr.markForCheck();
        }
      }, 1600);
    };
    const fallback = (): void => {
      try {
        const ta = document.createElement("textarea");
        ta.value = text;
        ta.style.position = "fixed";
        ta.style.opacity = "0";
        document.body.appendChild(ta);
        ta.select();
        document.execCommand("copy");
        document.body.removeChild(ta);
        done();
      } catch {
        window.prompt("Copy message", text);
      }
    };
    if (navigator.clipboard && typeof navigator.clipboard.writeText === "function") {
      navigator.clipboard.writeText(text).then(done).catch(fallback);
    } else {
      fallback();
    }
  }

  /** Copies the complete raw Matomo JSON (requests + response) to the clipboard in one click. */
  copyRawStats(index: number): void {
    const msg = this.chatMessages[index];
    if (!msg?.matomoStats) return;
    const text = JSON.stringify(msg.matomoStats, null, 2);
    const done = (): void => {
      this.copiedRawIndex = index;
      this.cdr.markForCheck();
      setTimeout(() => {
        if (this.copiedRawIndex === index) {
          this.copiedRawIndex = -1;
          this.cdr.markForCheck();
        }
      }, 1600);
    };
    const fallback = (): void => {
      try {
        const ta = document.createElement("textarea");
        ta.value = text;
        ta.style.position = "fixed";
        ta.style.opacity = "0";
        document.body.appendChild(ta);
        ta.select();
        document.execCommand("copy");
        document.body.removeChild(ta);
        done();
      } catch {
        window.prompt("Copy Matomo data", text);
      }
    };
    if (navigator.clipboard && typeof navigator.clipboard.writeText === "function") {
      navigator.clipboard.writeText(text).then(done).catch(fallback);
    } else {
      fallback();
    }
  }

  /**
   * Handles Arrow Up in the chat input: when the caret is on the first line, browse the previously
   * sent prompts (shell-style history). When the caret is not on the first line the default
   * "move to the previous line" behavior is left untouched.
   */
  onChatArrowUp(event: Event): void {
    const e = event as KeyboardEvent;
    const input = this.chatInput ?? "";
    const caret = (e.target as HTMLTextAreaElement | null)?.selectionStart ?? input.length;
    if (input.slice(0, caret).includes("\n")) return;
    e.preventDefault();
    this.navigateChatHistory(1);
  }

  /** Handles Arrow Down in the chat input: browses forward through the prompt history when the
   *  caret is on the last line (otherwise the caret simply moves to the next line). */
  onChatArrowDown(event: Event): void {
    const e = event as KeyboardEvent;
    const input = this.chatInput ?? "";
    const caret = (e.target as HTMLTextAreaElement | null)?.selectionStart ?? input.length;
    if (input.slice(caret).includes("\n")) return;
    e.preventDefault();
    this.navigateChatHistory(-1);
  }

  /** Previously sent chat prompts, newest first — the entries recalled with Arrow Up. */
  private chatPromptHistory(): string[] {
    return this.chatMessages
      .filter((m) => m.role === "user")
      .map((m) => m.text)
      .reverse();
  }

  /**
   * Moves through the sent-prompt history. `delta` is +1 for Arrow Up (towards older prompts) and
   * -1 for Arrow Down (towards newer prompts / back to the draft). Browsing starts from the text
   * currently typed in the input, which is restored again once the user arrows past the newest
   * prompt.
   */
  private navigateChatHistory(delta: number): void {
    const history = this.chatPromptHistory();
    if (history.length === 0) return;
    // Remember the typed text when history browsing starts, so Arrow Down can bring it back.
    if (this.chatHistoryIndex === -1) {
      this.chatDraft = this.chatInput ?? "";
    }
    let next = this.chatHistoryIndex + delta;
    if (next > history.length - 1) next = history.length - 1;
    if (next < -1) next = -1;
    this.chatHistoryIndex = next;
    this.chatInput = next === -1 ? this.chatDraft : history[next];
    this.cdr.markForCheck();
  }

  /** Sends the current chat input as a new chat turn (question or instruction). */
  sendChatMessage(): void {
    const text = (this.chatInput ?? "").trim();
    if (!text || this.chatLoading) return;
    const history = this.chatHistoryPayload();
    this.chatInput = "";
    // A newly sent prompt is the newest history entry — reset the browsing position to the draft.
    this.chatHistoryIndex = -1;
    this.chatDraft = "";
    this.chatMessages.push({ role: "user", text });
    this.persistChatSession();
    this.chatLoading = true;
    this.scrollChatToBottom();
    this.cdr.markForCheck();
    this.runChatTurn(text, history);
  }

  /** Builds the completed user/assistant turn pairs of the current conversation. */
  private chatHistoryPayload(): Array<{ user: string; assistant: string }> {
    const turns: Array<{ user: string; assistant: string }> = [];
    const msgs = this.chatMessages;
    for (let i = 0; i < msgs.length; i++) {
      if (msgs[i].role !== "user") continue;
      const assistant = msgs[i + 1]?.role === "assistant" ? msgs[i + 1].text : "";
      turns.push({ user: msgs[i].text, assistant });
      i++; // the next message is this turn's assistant reply
    }
    return turns;
  }

  /**
   * Runs a chat turn as a normal phase-2 run flagged with chatMode + chatHistory. The backend
   * decides whether the message is answer-only or also contains instructions (which then modify the
   * form/workflow exactly like a regular prompt). The response is handled by the shared phase-2
   * handler (form apply / workflow reload / clarification / chat answer).
   */
  private runChatTurn(message: string, history: Array<{ user: string; assistant: string }>): void {
    const modelId = this.selectedModel;
    if (!modelId) {
      // After a workflow-triggered reload the models may not be loaded yet (the assistant dialog
      // was never opened). Load them first, then re-run the turn once a model is available.
      const retry = (): void => {
        if (this.selectedModel) {
          this.runChatTurn(message, history);
        } else {
          this.failRun("No AI model selected.", { chatMode: true, chatHistory: [] });
        }
      };
      this.ensureModelLoaded(retry);
      return;
    }
    this.runPhase2(message, modelId, "both", [], { chatMode: true, chatHistory: history });
  }

  /**
   * Generates a RÉSUMÉ of a just-finished inference: asks the AI (in a chat turn) to explain what
   * it just did and presents the answer in the chat popup, so the user can place follow-up prompts.
   * Only runs when the "Résumé" switch is ON and the run was NOT itself a chat turn (to avoid
   * recursing). A refusal to run is silently ignored — the assistant simply stays closed.
   */
  private generateResume(isChatTurn: boolean): void {
    if (isChatTurn) return;
    if (!this.resumeEnabled) return;
    if (this.chatLoading) return;
    const modelId = this.selectedModel;
    if (!modelId) return;
    // The user bubble pairs with the assistant's résumé reply (the backend history pairing relies on
    // user → assistant turns). The user didn't type anything — this is a system-generated reminder.
    const request = this.resumeRequestText();
    // Give the AI the concrete before/after diff as context so it can write a natural-language
    // summary. Without it the AI only sees the CURRENT form and cannot tell what was just created
    // vs. changed — a freshly populated (previously empty) form has no "changes", which is exactly
    // why the résumé stayed empty. The diff context is data for the AI, not the résumé itself.
    const context = this.pendingResumeContext;
    this.pendingResumeContext = null;
    const requestForAi =
      context != null && context.trim().length > 0
        ? `${request}\n\nWHAT JUST CHANGED (facts for your summary — rephrase into prose, do NOT copy them):\n${context}`
        : request;
    this.chatMessages.push({ role: "user", text: request });
    this.chatVisible = true;
    this.chatLoading = true;
    this.persistChatSession();
    this.scrollChatToBottom();
    this.cdr.markForCheck();
    const history = this.chatHistoryPayload();
    this.runPhase2(requestForAi, modelId, "both", [], {
      chatMode: true,
      chatHistory: history,
      resumeRequest: true,
    });
  }

  /** Localized user-facing request that asks the AI to résumé what it just did.
   *  It must cover BOTH changes to existing elements AND elements created from scratch: a freshly
   *  populated (previously empty) form has no "changes", so a request that only asks for changes
   *  leaves the résumé empty. */
  private resumeRequestText(): string {
    switch (this.uiLang) {
      case "de":
        return "Beschreibe in natürlicher Sprache und in vollständigen Sätzen (KEINE Aufzählung, KEINE Liste, KEINE Tabelle — wiederhole die unten genannten Fakten NICHT wörtlich), was du gerade am Formular gemacht hast. Fasse die neu erstellten Elemente und die Änderungen verständlich in ein paar Fließtext-Sätzen zusammen (auch wenn das Formular zuvor leer war).";
      case "it":
        return "Descrivi in linguaggio naturale e frasi complete (NESSUN elenco puntato, NESSUNA lista, NESSUNA tabella — non ripetere alla lettera i fatti qui sotto) cosa hai appena fatto nel modulo: riassumi gli elementi creati e le modifiche in poche frasi di testo scorrevole (anche se il modulo era vuoto).";
      case "nl":
        return "Beschrijf in natuurlijke taal en volledige zinnen (GEEN opsomming, GEEN lijst, GEEN tabel — herhaal de onderstaande feiten NIET letterlijk) wat je zojuist in het formulier hebt gedaan: vat de nieuw aangemaakte elementen en wijzigingen samen in een paar lopende zinnen (ook als het formulier eerst leeg was).";
      default:
        return "Describe in natural language and complete sentences (NO bullet list, NO list, NO table — do NOT repeat the facts below verbatim) what you just did in the form: summarise the newly created elements and the changes in a few flowing sentences (also when the form was empty before).";
    }
  }

  /** Builds a concise before/after item diff used as CONTEXT for the AI's post-run résumé request.
   *  It lists the created/changed/removed elements so the model can phrase a natural-language summary
   *  (the model itself writes the résumé — this string is only the facts it summarises). */
  private buildResumeContext(
    oldItems: Array<Record<string, unknown>>,
    newItems: Array<Record<string, unknown>>,
  ): string {
    const propsOf = (item: Record<string, unknown>): Record<string, unknown> =>
      (item["properties"] as Record<string, unknown> | undefined) ?? {};
    const labelOf = (item: Record<string, unknown>): string => {
      const p = propsOf(item);
      return String(p["label"] ?? p["name"] ?? "");
    };
    // Recursively flatten containers (XPage/XFieldSet/XContainer) so nested widgets are counted too.
    const flatten = (items: Array<Record<string, unknown>>, out: Array<Record<string, unknown>>): void => {
      for (const item of items) {
        out.push(item);
        const nested = propsOf(item)["elements"];
        if (Array.isArray(nested)) {
          flatten(nested as Array<Record<string, unknown>>, out);
        }
      }
    };
    const oldFlat: Array<Record<string, unknown>> = [];
    const newFlat: Array<Record<string, unknown>> = [];
    flatten(oldItems, oldFlat);
    flatten(newItems, newFlat);
    const keyOf = (item: Record<string, unknown>): string => {
      const cls = String(item["className"] ?? "");
      const name = String(propsOf(item)["name"] ?? "");
      // A name may repeat across sibling containers; disambiguate via className so
      // cross-container moves/renames don't alias into false "changed" entries.
      return name ? `${cls}:${name}` : cls;
    };
    const oldByKey = new Map<string, Record<string, unknown>>();
    for (const item of oldFlat) {
      oldByKey.set(keyOf(item), item);
    }
    const created: string[] = [];
    const changed: string[] = [];
    const seen = new Set<string>();
    for (const item of newFlat) {
      const key = keyOf(item);
      seen.add(key);
      const cls = String(item["className"] ?? "");
      const label = labelOf(item);
      const old = oldByKey.get(key);
      if (!old) {
        created.push(label ? `${cls} „${label}“` : cls);
      } else if (JSON.stringify(old) !== JSON.stringify(item)) {
        changed.push(label ? `${cls} „${label}“` : cls);
      }
    }
    const removed: string[] = [];
    for (const [key, item] of oldByKey) {
      if (!seen.has(key)) {
        const cls = String(item["className"] ?? "");
        const label = labelOf(item);
        removed.push(label ? `${cls} „${label}“` : cls);
      }
    }
    const de = this.uiLang === "de";
    const lines: string[] = [];
    if (created.length) {
      lines.push(
        de
          ? `**Neu erstellt (${created.length}):** ${created.join(", ")}`
          : `**Created (${created.length}):** ${created.join(", ")}`,
      );
    }
    if (changed.length) {
      lines.push(
        de
          ? `**Geändert (${changed.length}):** ${changed.join(", ")}`
          : `**Changed (${changed.length}):** ${changed.join(", ")}`,
      );
    }
    if (removed.length) {
      lines.push(
        de
          ? `**Entfernt (${removed.length}):** ${removed.join(", ")}`
          : `**Removed (${removed.length}):** ${removed.join(", ")}`,
      );
    }
    if (!lines.length) {
      return de ? "Das Formular wurde ohne Änderungen übernommen." : "The form was applied without changes.";
    }
    return lines.join("\n");
  }

  /** Persists the chat conversation so the chat popup re-opens after a workflow-triggered reload.
   *  Only persists while the chat is actually open — a chat the user closed must NOT reappear on
   *  the next reload. */
  private persistPendingChat(): void {
    if (this.chatMessages.length === 0) return;
    if (!this.chatVisible) return;
    try {
      localStorage.setItem(
        AiAssistant.PENDING_CHAT_KEY,
        JSON.stringify({
          messages: this.chatMessages,
          clarificationHistory: this.clarificationHistory,
        }),
      );
    } catch {
      // ignore storage errors
    }
  }

  /** Persists the current chat conversation to sessionStorage (tab session only, no DB). Runs even
   *  when the chat is closed, so closing and reopening keeps the bubbles. */
  private persistChatSession(): void {
    if (this.chatMessages.length === 0) return;
    try {
      sessionStorage.setItem(
        AiAssistant.CHAT_SESSION_KEY,
        JSON.stringify({
          messages: this.chatMessages,
          clarificationHistory: this.clarificationHistory,
        }),
      );
    } catch {
      // ignore storage errors
    }
  }

  /** Restores the in-session chat conversation from sessionStorage. Returns true when messages were
   *  restored (used on open when the component was re-created). */
  private restoreChatSession(): boolean {
    try {
      const raw = sessionStorage.getItem(AiAssistant.CHAT_SESSION_KEY);
      if (!raw) return false;
      const parsed: unknown = JSON.parse(raw);
      const obj = parsed as { messages?: unknown; clarificationHistory?: unknown } | null;
      const messages = Array.isArray(obj?.messages)
        ? (obj.messages as Array<Record<string, unknown>>)
            .filter((m) => m && (m["role"] === "user" || m["role"] === "assistant") && typeof m["text"] === "string")
            .map((m) => {
              const msg: ChatMessage = { role: m["role"] as "user" | "assistant", text: m["text"] as string };
              // Re-attach the bubble's offered quick-reply options and a previous pick.
              if (Array.isArray(m["options"])) {
                msg.options = (m["options"] as Array<unknown>).filter((o): o is string => typeof o === "string");
              }
              if (typeof m["answeredOption"] === "string") {
                msg.answeredOption = m["answeredOption"] as string;
              }
              // Re-attach statistics so the bubble's charts are re-created on reopen; fresh canvas
              // ids are generated because the previous canvases died with the closed dialog.
              if (m["matomoStats"] && typeof m["matomoStats"] === "object") {
                msg.matomoStats = m["matomoStats"] as Record<string, unknown>;
                msg.chartId = `cb-ai-chart-forms-${Date.now()}-${this.chatChartSeq++}`;
                msg.fieldsChartId = `cb-ai-chart-fields-${Date.now()}-${this.chatChartSeq++}`;
                msg.trendChartId = `cb-ai-chart-trend-${Date.now()}-${this.chatChartSeq++}`;
                msg.dayChartId = `cb-ai-chart-day-${Date.now()}-${this.chatChartSeq++}`;
              }
              if (m["history"] && typeof m["history"] === "object") {
                msg.history = m["history"] as HistoryReport;
                msg.historyChartId = `cb-ai-chart-history-${Date.now()}-${this.chatChartSeq++}`;
              }
              // Re-attach a composed external-recipient e-mail draft so its Send button survives a
              // session restore.
              if (m["mailDraft"] && typeof m["mailDraft"] === "object") {
                const d = m["mailDraft"] as ChatMailDraft;
                if (d && d.to && d.subject && d.body) msg.mailDraft = d;
              }
              return msg;
            })
        : [];
      if (messages.length === 0) return false;
      this.chatMessages = messages;
      if (Array.isArray(obj?.clarificationHistory)) {
        this.clarificationHistory = obj.clarificationHistory;
      }
      return true;
    } catch {
      return false;
    }
  }

  /** Restores a persisted chat conversation (from a workflow-triggered reload) and re-opens the popup. */
  private restorePendingChat(): void {
    try {
      const raw = localStorage.getItem(AiAssistant.PENDING_CHAT_KEY);
      if (!raw) return;
      const parsed = JSON.parse(raw) as {
        messages?: Array<ChatMessage>;
        clarificationHistory?: Array<ClarificationTurn>;
      };
      if (!Array.isArray(parsed?.messages) || parsed.messages.length === 0) return;
      const messages = parsed.messages
        .filter((m) => m && (m.role === "user" || m.role === "assistant") && typeof m.text === "string")
        .map((m) => {
          const msg: ChatMessage = { role: m.role, text: m.text };
          // Re-attach the bubble's offered quick-reply options and a previous pick.
          if (Array.isArray(m.options)) {
            msg.options = m.options.filter((o): o is string => typeof o === "string");
          }
          if (typeof m.answeredOption === "string") {
            msg.answeredOption = m.answeredOption;
          }
          // Re-attach statistics so the bubble's charts are re-created after the reload; fresh
          // canvas ids are generated because the previous canvases died with the old page.
          if (m.matomoStats && typeof m.matomoStats === "object") {
            msg.matomoStats = m.matomoStats;
            msg.chartId = `cb-ai-chart-forms-${Date.now()}-${this.chatChartSeq++}`;
            msg.fieldsChartId = `cb-ai-chart-fields-${Date.now()}-${this.chatChartSeq++}`;
            msg.trendChartId = `cb-ai-chart-trend-${Date.now()}-${this.chatChartSeq++}`;
            msg.dayChartId = `cb-ai-chart-day-${Date.now()}-${this.chatChartSeq++}`;
          }
          if (m.history && typeof m.history === "object") {
            msg.history = m.history;
            msg.historyChartId = `cb-ai-chart-history-${Date.now()}-${this.chatChartSeq++}`;
          }
          // Re-attach a composed external-recipient e-mail draft so its Send button survives the
          // workflow reload.
          if (m.mailDraft && typeof m.mailDraft === "object") {
            const d = m.mailDraft as ChatMailDraft;
            if (d && d.to && d.subject && d.body) msg.mailDraft = d;
          }
          return msg;
        });
      if (messages.length === 0) return;
      this.chatMessages = messages;
      // Also restore the clarification answers (e.g. email sender/subject) so a new instruction
      // after a reload does not re-ask questions that were already answered.
      if (Array.isArray(parsed.clarificationHistory)) {
        this.clarificationHistory = parsed.clarificationHistory.filter(
          (t) => t && typeof t.question === "string" && typeof t.answer === "string",
        );
      }
      // Keep the pending key until the chat dialog has actually been rendered — if the component is
      // (re)created or the view renders late, a later attempt must still be able to restore it.
      // Once on screen, the key is cleared so a normal next page load does not re-open a stale chat.
      let attempts = 0;
      const tryOpen = (): void => {
        attempts++;
        this.openChat();
        const el = document.querySelector(`.${AiAssistant.CHAT_DIALOG_STYLE_CLASS}`) as HTMLElement | null;
        if (el && this.chatVisible) {
          try {
            localStorage.removeItem(AiAssistant.PENDING_CHAT_KEY);
          } catch {
            // ignore storage errors
          }
          return;
        }
        if (attempts < 10) setTimeout(tryOpen, 150);
      };
      setTimeout(tryOpen, 0);
    } catch {
      // ignore malformed payload
    }
  }

  /** Marks a workflow-touching reload, so the NEXT page load knows to load the workflow tab iframe
   *  again once the designer has booted (see [scheduleWorkflowRefreshIfPending]).
   *  The current designer path is stored as well, so a navigation to ANOTHER form while the page
   *  boots is never touched. */
  private markWorkflowReloadPending(): void {
    try {
      const marker: WorkflowReloadMarker = { ts: Date.now(), path: window.location.pathname };
      sessionStorage.setItem(AiAssistant.WORKFLOW_RELOAD_KEY, JSON.stringify(marker));
    } catch {
      // ignore storage errors (e.g. blocked storage) — the follow-up reload is skipped then
    }
  }

  /**
   * Brings the designer onto the state the AI just wrote: the FORM tab is loaded again (so the
   * newly generated form elements show up) and the WORKFLOW tab is refreshed right after that.
   *
   * The workflow tab must be loaded again because an already rendered workflow tab keeps the
   * workflow it loaded when it was opened — reloading only the form frame left it on the previous
   * workflow (the "switch to the workflow view and nothing changed" symptom).
   *
   * That refresh is deliberately NOT triggered here: the reload below writes
   * [WORKFLOW_RELOAD_KEY], and the reloaded page loads the workflow tab itself once the designer
   * has booted AND its network has settled ([scheduleWorkflowRefreshIfPending] →
   * [refreshWorkflowTabAfterReload]). Poking the tab iframes here as well meant loading the same
   * tab twice and, worse, doing it while the shell navigated/re-rendered its tabs — the concurrency
   * that produced the broken form tab (see [installDesignerTabRepairWatchdog]).
   */
  private revalidateWorkflowAndReload(): void {
    // Every workflow-driven reload goes through here, so the darkened screen with the CodBi banner and
    // the localized loading message is shown for ALL of them (workflow only, workflow + form, and the
    // re-apply paths) — the same overlay used after a local-element commit.
    AiAssistant.showReloadOverlay();
    this.reloadDesigner();
  }

  /**
   * Loads the workflow tab iframe(s) again once the designer has booted, retrying briefly while the
   * shell has not rendered the tab yet (tabs are rendered lazily, right after a reload).
   *
   * The retry window is intentionally short: a tab the user opens LATER is created with a fresh
   * iframe and loads the workflow from the database anyway, so there is nothing to refresh there —
   * and touching it late would only throw away what the user is doing in it.
   */
  private refreshWorkflowTabAfterReload(): void {
    const startedAt = Date.now();
    /** How long to keep trying for the shell to render the (already open) workflow tab. */
    const RETRY_MS = 5_000;
    const attempt = (): void => {
      if (reloadWorkflowTabIframes()) {
        return;
      }
      if (Date.now() - startedAt < RETRY_MS) {
        setTimeout(attempt, 500);
      }
    };
    attempt();
  }

  /** The edited form's active workflow version id, or `null` when it has no workflow. */
  private currentWorkflowVersionId(): string | number | null {
    try {
      const designer = getDesignerInstance() as unknown as Record<string, unknown> | undefined;
      const cfg = designer?.["config"] as Record<string, unknown> | undefined;
      const id = cfg?.["workflowVersionId"];
      if (typeof id === "string" && id.trim() !== "") return id;
      if (typeof id === "number" && Number.isFinite(id)) return id;
      // Fall back to the id captured when the run was started — `designer.config` can already be
      // gone at reload time (notably after publish()).
      return this.lastWorkflowVersionId;
    } catch {
      return this.lastWorkflowVersionId;
    }
  }

  /** The designer shell window and the `data-page-id` of the tab this assistant runs in. */
  private currentDesignerTab(): { shell: DesignerShellWindow; pageId: string } | null {
    try {
      const shell = (window.top ?? window) as DesignerShellWindow;
      if (!shell || shell.document == null || (shell as Window) === window) {
        // Not running inside the designer tab shell (e.g. opened standalone).
        return null;
      }
      const frames = Array.from(shell.document.querySelectorAll<HTMLIFrameElement>("iframe"));
      const own = frames.find((frame) => {
        try {
          return frame.contentWindow === window;
        } catch {
          return false;
        }
      });
      const pageId = own?.getAttribute("data-page-id")?.trim() ?? "";
      return pageId !== "" ? { shell, pageId } : null;
    } catch {
      return null;
    }
  }

  /**
   * Reloads THIS designer tab (the form iframe the assistant runs in).
   *
   * History: this used to reload the whole designer SHELL (`window.top.location.reload()`, see the
   * git history of this method). That recreated every tab iframe of the shell at once while the
   * shell itself was booting — and that reload storm is what occasionally killed the form tab: the
   * freshly created form page was requested while the designer conversation/`DesignerPlaceholderBean`
   * was being torn down, `FormDesignerPluginBean.getPluginCssUrls()` then resolved a `null` Mandant
   * (`Cannot invoke "de.xima.fc.entities.Mandant.getId()" because "client" is null` in
   * `WidgetPluginHelper.createWidgetBeanParams`) and the `RestoreView` phase failed. FORMCYCLE then
   * showed the tab error overlay and every further request of that tab failed — closing the tab and
   * reopening the designer was the only way out.
   *
   * Loading only this tab is exactly what FORMCYCLE's own tab reload does
   * (`Formcycle.DesignerTabbing.reloadIframe` navigates the same `data-target-url`), so it uses the
   * very same supported path instead of recreating the whole shell. The workflow tab is refreshed by
   * the reloaded page via [scheduleWorkflowRefreshIfPending] (that is what the shell reload was
   * needed for), and — because the shell stays alive — [installDesignerTabRepairWatchdog] can repair
   * this tab if it still comes back broken.
   *
   * Falls back to reloading the shell when the tab cannot be identified (e.g. the assistant runs
   * outside the designer tab shell) or when the iframe cannot be navigated.
   */
  private reloadDesigner(): void {
    const tab = this.currentDesignerTab();
    if (tab) {
      // Installed BEFORE the reload: it lives in the shell window and therefore survives it.
      installDesignerTabRepairWatchdog(tab.pageId);
      if (reloadDesignerTabIframe(tab.shell, tab.pageId)) {
        return;
      }
    }
    try {
      const top = window.top;
      if (top && top !== window) {
        top.location.reload();
        return;
      }
    } catch {
      // Cross-origin/denied access to the top window — reload this frame instead.
    }
    window.location.reload();
  }

  /**
   * Runs on EVERY page load. When the previous page wrote [WORKFLOW_RELOAD_KEY] (i.e. a run that
   * changed the workflow just reloaded the designer), the workflow tab iframe is loaded again once
   * the designer is ready AND its own network work has settled. Without that, a workflow tab the
   * browser had restored from its cache kept showing the workflow it rendered before the run — the
   * reason a second manual reload was needed to see the changes.
   *
   * Waiting for network idle instead of a fixed grace period is the important part: firing while
   * the designer is still loading its own model aborts that load and leaves the tab on the previous
   * workflow again. The marker is consumed BEFORE the refresh, so it cannot loop.
   */
  private scheduleWorkflowRefreshIfPending(): void {
    let pending: string | null = null;
    try {
      pending = sessionStorage.getItem(AiAssistant.WORKFLOW_RELOAD_KEY);
    } catch {
      // ignore storage errors
    }
    if (!pending) return;
    // Consume the marker now — the follow-up reload below must not trigger another one.
    try {
      sessionStorage.removeItem(AiAssistant.WORKFLOW_RELOAD_KEY);
    } catch {
      // ignore storage errors
    }
    const marker = parseWorkflowReloadMarker(pending);
    // Ignore stale markers from a long-gone session that were never consumed.
    if (!marker || Date.now() - marker.ts > 120_000) return;
    // Never reload a DIFFERENT designer page (another form) that the user opened meanwhile. Only the
    // path is compared, so switching to the workflow view of the SAME form (hash / route / query
    // change) still triggers the refresh — and that switch is usually what requests the model.
    if (marker.path && marker.path !== window.location.pathname) return;
    installNetworkTracking();
    const startedAt = Date.now();
    /** Let the designer start its own data requests before evaluating idle (a fixed 0 ms would
     *  reload before the workflow model was requested at all). */
    const MIN_WAIT_MS = 4_000;
    /** The network must have been quiet this long before reloading. */
    const QUIET_MS = 1_000;
    /** How long to wait for the designer instance/config to appear at all (slow first paint). */
    const READY_MAX_MS = 60_000;
    /** Absolute cap: reload even if the page never becomes quiet (e.g. a long-polling status). */
    const HARD_MAX_MS = 12_000;
    const tick = (): void => {
      const elapsed = Date.now() - startedAt;
      if (!this.isDesignerReadyForWorkflowRefresh()) {
        if (elapsed < READY_MAX_MS) setTimeout(tick, 250);
        return;
      }
      if (elapsed < MIN_WAIT_MS) {
        setTimeout(tick, 250);
        return;
      }
      const quiet = inflightNetworkRequests === 0 && Date.now() - lastNetworkActivityAt >= QUIET_MS;
      if (quiet || elapsed >= HARD_MAX_MS) {
        // Only the workflow tab is loaded again here (not the whole designer): the shell was just
        // reloaded, and reloading it a second time would cost another full designer boot plus
        // another form persist/publish round trip.
        this.refreshWorkflowTabAfterReload();
        return;
      }
      setTimeout(tick, 250);
    };
    setTimeout(tick, 300);
  }

  /** Whether the Formcycle designer is booted AND done loading its own model (best effort). */
  private isDesignerReadyForWorkflowRefresh(): boolean {
    try {
      const dg = getDesignerInstance() as unknown as Record<string, unknown> | undefined;
      if (!dg || dg["config"] == null) return false;
      return dg["_isLoading"] !== true;
    } catch {
      return false;
    }
  }

  /** Scrolls the chat message list to the newest message. */
  private scrollChatToBottom(): void {
    setTimeout(() => {
      const el = document.querySelector(".cb-ai-chat-dialog .cb-ai-chat-messages") as HTMLElement | null;
      if (el) el.scrollTop = el.scrollHeight;
    }, 0);
  }

  /**
   * TinyMCE `init` shared by every mail-draft editor in the chat bubbles. Bound to the bundled
   * tinymce build (see TINYMCE_SCRIPT_SRC provider above). The `autosave` and `quickbars` plugins give
   * a rich but unobtrusive editing surface while typing; `min_height`/`max_height` keep the bubble
   * compact and always scrollable.
   */
  readonly mailEditorInit: Record<string, unknown> = {
    plugins:
      "autoresize advlist autolink lists link image table code help wordcount charmap preview " +
      "searchreplace visualblocks fullscreen insertdatetime media emoticons autosave visualchars",
    selector: "textarea",
    onboarding: false,
    toolbar:
      "undo redo searchreplace | blocks | bold italic underline forecolor | alignleft aligncenter " +
      "alignright alignjustify | bullist numlist outdent indent | link | media charmap emoticons image | " +
      "removeformat | table | code fullscreen preview | help",
    menubar: false,
    statusbar: false,
    branding: false,
    paste_data_images: false,
    min_height: 120,
    max_height: 420,
    base_url: `${window.location.href.split("/").slice(0, 4).join("/")}/plugin?name=Resource&Path=/com/github/xima_formcycle_entwicklerkreis/fc/plugin/codbi/tinymce`,
    suffix: ".min",
  };

  /** Writes a user edit from a bubble's mail-draft TinyMCE editor back into the draft so the Send
   *  button transmits the reviewed/edited body. Called from `(ngModelChange)` on the <editor>. */
  onChatMailBodyChange(msg: ChatMessage, value: string): void {
    const draft = msg.mailDraft;
    if (!draft) return;
    draft.body = typeof value === "string" ? value : "";
    this.cdr.markForCheck();
  }

  /**
   * Sends a composed external-recipient e-mail draft via the backend `X-Action: SendMail` action,
   * which routes it through the FORMCYCLE system mail server (the same one the workflow MAIL node
   * uses). Only the bubble whose draft was confirmed is affected; the outcome is shown as a small
   * status line under that bubble.
   */
  sendChatMail(msg: ChatMessage): void {
    const draft = msg.mailDraft;
    if (!draft || msg.mailSending || msg.mailSent) return;
    msg.mailSending = true;
    msg.mailError = undefined;
    getJQuery().ajax({
      url: `${this.baseUrl}plugin?name=CodBi_AICodBiAssistant`,
      type: "POST",
      headers: { "X-Action": "SendMail" },
      data: { to: draft.to, subject: draft.subject, body: draft.body },
      dataType: "json",
      success: (response: unknown) => {
        const res = (response as Record<string, unknown> | null) ?? null;
        const mail = res && typeof res["mail"] === "object" ? (res["mail"] as Record<string, unknown>) : null;
        msg.mailSending = false;
        if (mail && mail["success"] === true) {
          msg.mailSent = true;
          msg.mailError = undefined;
        } else {
          msg.mailError = (mail && typeof mail["error"] === "string" ? mail["error"] : null) ?? "Send failed";
        }
        this.persistChatSession();
        this.cdr.markForCheck();
      },
      error: () => {
        msg.mailSending = false;
        msg.mailError = "Send failed (network or server error).";
        this.cdr.markForCheck();
      },
    });
  }

  // #endregion Form chat popup

  // #region Run (phase 1 + phase 2)
  /** Ctrl+Enter in the prompt textarea submits the request. */
  onPromptKeydown(event: Event): void {
    const e = event as KeyboardEvent;
    if (e.key === "Enter" && (e.ctrlKey || e.metaKey)) {
      e.preventDefault();
      void this.run();
    }
  }

  async run(): Promise<void> {
    if (!this.dbAvailable) {
      this.setError("Database not available — AI prompts cannot be loaded.");
      return;
    }
    const modelId = this.selectedModel;
    const prompt = this.promptText.trim();

    if (!prompt || !modelId) {
      return;
    }

    // Reset multi-round clarification state for a fresh run.
    this.clarificationHistory = [];
    this.clarificationVisible = false;
    setTimeout(() => this.removeOverlayMask(".cb-ai-clarification-mask"), 0);
    this.phase2Context = null;
    this.loading = true;
    this.spinnerText = "Classifying request\u2026";
    this.resultText = null;
    this.errorText = null;
    this.cdr.markForCheck();

    // Convert attached file to codbi-base64 params (PDF → per-page PNG images via PDF.js;
    // images → single data URL). This matches the ai.llama.standard.qa pattern and works with
    // ImageProcessingService on the backend — no Jetty URL-encoded size limit issues.
    const imageParams = await this.buildImageParams();

    // Ensure the element catalog is loaded so the phase-1 (intent classification) AND phase-2
    // requests both carry the allowed widget/node/trigger lists — otherwise the "Nicht installierte
    // Elemente erstellen" filter would be inactive and non-installed elements would leak through.
    await this.ensureElementsLoaded();

    const phase1Data: Record<string, string> = {
      prompt,
      useCodbi: String(this.useCodbi),
      askAllQuestions: String(this.askAllQuestions),
      useBuergerserviceNaming: String(this.useBuergerserviceNaming),
      // Per-request reasoning budget (the footer dropdown); "default" = use the configured property.
      reasoningEffort: this.reasoningEffort,
    };
    this.appendAllowedElements(phase1Data);
    const phase1Form = new FormData();
    for (const [key, value] of Object.entries(phase1Data)) {
      phase1Form.append(key, value);
    }
    for (const { name, dataUrl } of imageParams) {
      phase1Form.append(`codbi-base64:${name}`, dataUrl);
    }

    getJQuery().ajax({
      url: `${this.baseUrl}plugin?name=CodBi_AICodBiAssistant`,
      type: "POST",
      headers: { "X-Action": "Run", "X-Model": modelId },
      data: phase1Form,
      processData: false,
      contentType: false,
      dataType: "json",
      success: (phase1Response: unknown) => {
        const p1 = phase1Response as Record<string, unknown> | null;

        if (!p1 || typeof p1 !== "object") {
          this.setError("Unexpected response from server.");
          return;
        }

        if ("error" in p1) {
          this.setError(String(p1["error"]));
          return;
        }

        if (p1["status"] !== "need_data" || typeof p1["intent"] !== "string") {
          this.setError("Unexpected phase 1 response format.");
          return;
        }

        const intent = p1["intent"] as "form" | "workflow" | "both" | "codbi-local-element";

        // Count the intent-classification inference in the token counter as well.
        const classTokens = typeof p1["tokens"] === "number" ? p1["tokens"] : 0;
        if (classTokens > 0) {
          this.lastTokens = classTokens;
          this.sessionTokens += classTokens;
        }
        // Count the cost of the classification inference (currency included when a price is set).
        const classCost = typeof p1["cost"] === "number" ? p1["cost"] : 0;
        if (classCost > 0) {
          this.lastCost = classCost;
          this.addSessionCost(String(p1["currency"] ?? ""), classCost);
        }
        if (typeof p1["currency"] === "string" && p1["currency"]) {
          this.lastCurrency = p1["currency"] as string;
        }

        this.spinnerText = "Collecting context\u2026";
        this.cdr.markForCheck();
        this.runPhase2(prompt, modelId, intent, imageParams);
      },
      error: (xhr: unknown) => {
        const jq = xhr as { responseJSON?: { error?: string }; statusText?: string };
        this.setError(jq.responseJSON?.error ?? jq.statusText ?? "Request failed.");
      },
    });
  }

  /** Accumulates [cost] into the session total for the given [currency]. */
  private addSessionCost(currency: string, cost: number): void {
    if (!currency || cost <= 0) return;
    this.sessionCostByCurrency.set(currency, (this.sessionCostByCurrency.get(currency) ?? 0) + cost);
  }

  /** Cost of the most recent run, formatted with its currency (e.g. "EUR 0.0005"). Empty when zero or no currency. */
  get lastCostLabel(): string {
    if (!this.lastCost || !this.lastCurrency) return "";
    return `${this.lastCurrency} ${this.lastCost.toLocaleString(undefined, { minimumFractionDigits: 4, maximumFractionDigits: 6 })}`;
  }

  /** Accumulated session cost (grouped per currency), formatted for display. */
  get sessionCostLabel(): string {
    if (this.sessionCostByCurrency.size === 0) return "";
    return [...this.sessionCostByCurrency.entries()]
      .map(
        ([currency, cost]) =>
          `${currency} ${cost.toLocaleString(undefined, { minimumFractionDigits: 4, maximumFractionDigits: 6 })}`,
      )
      .join(" \u00B7 ");
  }

  /**
   * State of the local-element REVIEW dialog (`null` while it is closed). It shows what the drafting
   * pass produced — kind, name, wiring, parameters and the prepared code — so the user decides BEFORE
   * anything is written into the installation-wide local API-Doc storage.
   */
  localElementReview: {
    draft: Record<string, unknown>;
    kind: string;
    name: string;
    isUpdate: boolean;
    code: string;
    parameterText: string;
    usageText: string;
    infoText: string;
    modelId: string;
    prompt: string;
    tokensIn: number;
    tokensOut: number;
    cost: number;
    currency: string;
    // Per-inference breakdown and clarification Q&A from the drafting pass — threaded to the
    // deterministic commit so the change-log entry shows the same "Inference trips" and
    // "Clarification" sections as a form/workflow entry.
    trips: Array<Record<string, unknown>>;
    clarification: Array<Record<string, unknown>>;
  } | null = null;

  /** True when the user confirmed replacing an EXISTING definition (only relevant for `isUpdate`). */
  localElementOverwrite = false;

  /** True while the deterministic commit POST is in flight. */
  localElementCommitBusy = false;

  /** Result of the commit (success message or a refusal), shown in the SAME dialog. */
  localElementResultText: string | null = null;

  /**
   * Highlighted + foldable view of the drafted JavaScript shown in the review dialog. One entry per
   * source line, so the template can render a gutter (line numbers + fold toggles) and hide the
   * lines of a collapsed block.
   */
  localElementCodeLines: Array<{
    no: number;
    html: string;
    foldable: boolean;
    collapsed: boolean;
    hidden: boolean;
  }> = [];

  /** Distinct risky constructs found in the reviewed code (`eval`, `Function`, `alert`, …). */
  localElementCodeWarnings: string[] = [];

  /** Total number of source lines of the reviewed code (shown in the panel header). */
  localElementCodeLineCount = 0;

  /** True for two seconds after the code was copied (button feedback). */
  localElementCodeCopied = false;

  /** Soft-wrap the code panel (default ON: a minified one-liner would otherwise need a scrollbar). */
  localElementCodeWrapped = true;

  /** True when the code panel is maximized to fullscreen (pinned above the dialog). */
  localElementFullscreen = false;

  /** True when the code was reformatted for DISPLAY (it arrived minified on a single line). */
  localElementCodeReformatted = false;

  /** Raw code behind the editor — editable, copied verbatim, and committed. */
  private localElementCodeRaw = "";

  /** The code as DISPLAYED in the editor (possibly reformatted/indented once at open). */
  private localElementCodeDisplay = "";

  /** The value bound to the editable code <textarea> (always mirrors what the user sees/types). */
  localElementCodeEdit = "";

  /** Joined highlighted HTML of the code shown as the underlay behind the transparent <textarea>. */
  localElementEditHtml = "";

  /** The currently selected word in the editor, if any. When non-empty, every other occurrence of
      that exact word is highlighted in the underlay (IDE-style "references highlight"). */
  localElementCodeSelection = "";

  /** Highlighted HTML per source line (kept so folding never re-tokenises the code). */
  private localElementCodeHtml: string[] = [];

  /** Fold range per opening line: `start line index → last line index of the block`. */
  private localElementCodeFoldEnd = new Map<number, number>();

  /** Line indexes whose block is currently collapsed. */
  private localElementCollapsedFolds = new Set<number>();

  /** True while the in-dialog find bar (Ctrl+F / Strg+F) of the code panel is open. */
  localElementFindOpen = false;

  /** The current find query (matched case-insensitively). */
  localElementFindQuery = "";

  /** 0-based source-line indexes whose (display) text contains the find query. */
  localElementFindMatches: number[] = [];

  /** Position into [localElementFindMatches] of the currently active match. */
  localElementFindIndex = 0;

  // ------------------------------------------------------------------------
  // Localization of the local-element REVIEW dialog / generator dialogues.
  // Follows the same convention as `reasoningEffortLabel` / `buergerserviceSwitchLabel`:
  // switch on [uiLang] with de / it / nl and an English default.
  // ------------------------------------------------------------------------

  /** Title of the review dialog. */
  get localElementReviewTitle(): string {
    switch (this.uiLang) {
      case "de":
        return "Neues CodBi-Element prüfen";
      case "it":
        return "Rivedi il nuovo elemento CodBi";
      case "nl":
        return "Nieuw CodBi-element beoordelen";
      default:
        return "Review the new CodBi element";
    }
  }

  /** Title of the clarification dialog ("the AI needs some information"). */
  get clarificationTitle(): string {
    switch (this.uiLang) {
      case "de":
        return "Die KI benötigt einige Informationen";
      case "it":
        return "L'IA ha bisogno di alcune informazioni";
      case "nl":
        return "De AI heeft wat informatie nodig";
      default:
        return "The AI needs some information";
    }
  }

  /** Intro line of the clarification dialog. */
  get clarificationIntro(): string {
    switch (this.uiLang) {
      case "de":
        return "Bitte beantworten Sie die folgenden Fragen, damit der KI-Assistent Ihre Anfrage fortsetzen kann. Wählen Sie je Entscheidung eine Option aus und/oder beschreiben Sie sie im Textfeld — beides lässt sich mischen. Bleibt etwas offen, fragt die KI gezielt nach.";
      case "it":
        return "Rispondere alle seguenti domande affinché l'assistente IA possa proseguire la richiesta. Per ogni decisione seleziona un'opzione e/o descrivila nel campo di testo — puoi combinare entrambi. Se qualcosa resta aperto, l'IA te lo chiederà di nuovo.";
      case "nl":
        return "Beantwoord de volgende vragen zodat de AI-assistent uw verzoek kan voortzetten. Kies per beslissing een optie en/of beschrijf deze in het tekstveld — u kunt beide combineren. Blijft er iets open, dan vraagt de AI daar gericht naar.";
      default:
        return "Please answer the following questions so the AI assistant can continue your request. For each decision pick an option and/or describe it in the text field — you can mix both. Anything left open will be asked again by the AI.";
    }
  }

  /** Fallback label for an element without a name. */
  get localElementUnnamed(): string {
    switch (this.uiLang) {
      case "de":
        return "(ohne Namen)";
      case "it":
        return "(senza nome)";
      case "nl":
        return "(zonder naam)";
      default:
        return "(unnamed)";
    }
  }

  /** Close button of the result view. */
  get localElementCloseButton(): string {
    switch (this.uiLang) {
      case "de":
        return "Schließen";
      case "it":
        return "Chiudi";
      case "nl":
        return "Sluiten";
      default:
        return "Close";
    }
  }

  /** Cancel button of the review dialog. */
  get localElementCancelButton(): string {
    switch (this.uiLang) {
      case "de":
        return "Abbrechen";
      case "it":
        return "Annulla";
      case "nl":
        return "Annuleren";
      default:
        return "Cancel";
    }
  }

  /** Heading above the wiring / usage snippet. */
  get localElementWiringLabel(): string {
    switch (this.uiLang) {
      case "de":
        return "Einbindung in ein Formular";
      case "it":
        return "Cablaggio in un modulo";
      case "nl":
        return "Inbedding in een formulier";
      default:
        return "Wiring in a form";
    }
  }

  /** Heading above the parameter list. */
  get localElementParametersLabel(): string {
    switch (this.uiLang) {
      case "de":
        return "Parameter";
      case "it":
        return "Parametri";
      case "nl":
        return "Parameters";
      default:
        return "Parameters";
    }
  }

  /** Code-panel meta line: "N lines · JavaScript". */
  get localElementLinesLabel(): string {
    return this.uiLang === "de" ? "Zeilen" : this.uiLang === "it" ? "righe" : this.uiLang === "nl" ? "regels" : "lines";
  }

  /** Code-panel meta suffix when the code was reformatted for display. */
  get localElementReformattedLabel(): string {
    switch (this.uiLang) {
      case "de":
        return "für die Anzeige formatiert";
      case "it":
        return "riformattato per la visualizzazione";
      case "nl":
        return "opgemaakt voor weergave";
      default:
        return "reformatted for display";
    }
  }

  /** Risk tooltip: dynamic code evaluation / modal browser dialogs in the generated code. */
  get localElementRiskTitle(): string {
    switch (this.uiLang) {
      case "de":
        return "Dynamische Code-Auswertung oder modale Browser-Dialoge im generierten Code";
      case "it":
        return "Valutazione dinamica del codice o finestre modali del browser nel codice generato";
      case "nl":
        return "Dynamische code-evaluatie of modale browserdialogen in de gegenereerde code";
      default:
        return "Dynamic code evaluation or modal browser dialogs in the generated code";
    }
  }

  /** Tooltip of the wrap toggle when lines ARE wrapped. */
  get localElementWrapTitleWrapped(): string {
    switch (this.uiLang) {
      case "de":
        return "Lange Zeilen werden umbrochen – klicken für horizontales Scrollen";
      case "it":
        return "Le righe lunghe vanno a capo – clic per lo scorrimento orizzontale";
      case "nl":
        return "Lange regels worden afgebroken – klik voor horizontaal scrollen";
      default:
        return "Long lines are wrapped — click for horizontal scrolling";
    }
  }

  /** Tooltip of the wrap toggle when lines scroll horizontally. */
  get localElementWrapTitleScroll(): string {
    switch (this.uiLang) {
      case "de":
        return "Lange Zeilen scrollen horizontal – klicken zum Umbruch";
      case "it":
        return "Le righe lunghe scorrono orizzontalmente – clic per andare a capo";
      case "nl":
        return "Lange regels scrollen horizontaal – klik om af te breken";
      default:
        return "Long lines scroll horizontally — click to wrap them";
    }
  }

  /** Wrap-toggle button label (wrapped state). */
  get localElementWrapLabelWrapped(): string {
    return this.uiLang === "de"
      ? "⏎ umbrochen"
      : this.uiLang === "it"
        ? "⏎ a capo"
        : this.uiLang === "nl"
          ? "⏎ afgebroken"
          : "⏎ wrapped";
  }

  /** Wrap-toggle button label (scroll state). */
  get localElementWrapLabelScroll(): string {
    return this.uiLang === "de"
      ? "⏎ scrollen"
      : this.uiLang === "it"
        ? "⏎ scroll"
        : this.uiLang === "nl"
          ? "⏎ scroll"
          : "⏎ scroll";
  }

  /** Tooltip: fold all blocks. */
  get localElementFoldAllTitle(): string {
    switch (this.uiLang) {
      case "de":
        return "Alle Blöcke einklappen";
      case "it":
        return "Comprimi tutti i blocchi";
      case "nl":
        return "Alle blokken inklappen";
      default:
        return "Fold all blocks";
    }
  }

  /** Tooltip: expand all blocks. */
  get localElementExpandAllTitle(): string {
    switch (this.uiLang) {
      case "de":
        return "Alle Blöcke ausklappen";
      case "it":
        return "Espandi tutti i blocchi";
      case "nl":
        return "Alle blokken uitklappen";
      default:
        return "Expand all blocks";
    }
  }

  /** Tooltip of the find button. */
  get localElementFindTitle(): string {
    switch (this.uiLang) {
      case "de":
        return "Im Code suchen (Strg+F)";
      case "it":
        return "Cerca nel codice (Ctrl+F)";
      case "nl":
        return "Zoeken in de code (Ctrl+F)";
      default:
        return "Search in the code (Ctrl+F / Strg+F)";
    }
  }

  /** Placeholder of the find input. */
  get localElementFindPlaceholder(): string {
    switch (this.uiLang) {
      case "de":
        return "Im Code suchen…";
      case "it":
        return "Cerca nel codice…";
      case "nl":
        return "Zoeken in de code…";
      default:
        return "Find in code…";
    }
  }

  /** Tooltip of the previous-match button. */
  get localElementFindPrevTitle(): string {
    switch (this.uiLang) {
      case "de":
        return "Vorheriger Treffer (Umschalt+F3)";
      case "it":
        return "Risultato precedente (Maiusc+F3)";
      case "nl":
        return "Vorige overeenkomst (Shift+F3)";
      default:
        return "Previous match (Shift+F3)";
    }
  }

  /** Tooltip of the next-match button. */
  get localElementFindNextTitle(): string {
    switch (this.uiLang) {
      case "de":
        return "Nächster Treffer (F3 / Strg+G)";
      case "it":
        return "Risultato successivo (F3 / Ctrl+G)";
      case "nl":
        return "Volgende overeenkomst (F3 / Ctrl+G)";
      default:
        return "Next match (F3 / Ctrl+G)";
    }
  }

  /** Tooltip of the close-find button. */
  get localElementFindCloseTitle(): string {
    switch (this.uiLang) {
      case "de":
        return "Suche schließen (Esc)";
      case "it":
        return "Chiudi la ricerca (Esc)";
      case "nl":
        return "Zoeken sluiten (Esc)";
      default:
        return "Close find (Esc)";
    }
  }

  /** Tooltip of the maximize (fullscreen) button of the code panel (normal state). */
  get localElementMaximizeTitle(): string {
    switch (this.uiLang) {
      case "de":
        return "Editor vergrößern (Vollbild)";
      case "it":
        return "Ingrandisci l'editor (schermo intero)";
      case "nl":
        return "Editor vergroten (volledig scherm)";
      default:
        return "Maximize editor (fullscreen)";
    }
  }

  /** Tooltip of the maximize (fullscreen) button of the code panel (fullscreen state). */
  get localElementMinimizeTitle(): string {
    switch (this.uiLang) {
      case "de":
        return "Editor wieder in den Dialog setzen (Vollbild beenden)";
      case "it":
        return "Riporta l'editor nel dialogo (esci da schermo intero)";
      case "nl":
        return "Editor terug in het dialoogvenster (schermvullende modus verlaten)";
      default:
        return "Put editor back into the dialog (exit fullscreen)";
    }
  }

  /** Tooltip of a fold toggle when its block is collapsed. */
  get localElementFoldExpandTitle(): string {
    switch (this.uiLang) {
      case "de":
        return "Block ausklappen";
      case "it":
        return "Espandi blocco";
      case "nl":
        return "Blok uitklappen";
      default:
        return "Expand block";
    }
  }

  /** Tooltip of a fold toggle when its block is expanded. */
  get localElementFoldCollapseTitle(): string {
    switch (this.uiLang) {
      case "de":
        return "Block einklappen";
      case "it":
        return "Comprimi blocco";
      case "nl":
        return "Blok inklappen";
      default:
        return "Fold block";
    }
  }

  /** Tooltip of the copy button (copied state). */
  get localElementCopyTitleCopied(): string {
    return this.uiLang === "de"
      ? "Kopiert"
      : this.uiLang === "it"
        ? "Copiato"
        : this.uiLang === "nl"
          ? "Gekopieerd"
          : "Copied";
  }

  /** Tooltip of the copy button (normal state). */
  get localElementCopyTitle(): string {
    switch (this.uiLang) {
      case "de":
        return "Code kopieren";
      case "it":
        return "Copia il codice";
      case "nl":
        return "Code kopiëren";
      default:
        return "Copy the code";
    }
  }

  /** Copy-button label (copied state). */
  get localElementCopyLabelCopied(): string {
    return this.uiLang === "de"
      ? "✓ kopiert"
      : this.uiLang === "it"
        ? "✓ copiato"
        : this.uiLang === "nl"
          ? "✓ gekopieerd"
          : "✓ copied";
  }

  /** Copy-button label (normal state). */
  get localElementCopyLabel(): string {
    return this.uiLang === "de"
      ? "⧉ kopieren"
      : this.uiLang === "it"
        ? "⧉ copia"
        : this.uiLang === "nl"
          ? "⧉ kopiëren"
          : "⧉ copy";
  }

  /** Label of the replace-existing-definition confirmation. */
  get localElementReplaceLabel(): string {
    switch (this.uiLang) {
      case "de":
        return "Vorhandene Definition von";
      case "it":
        return "Sostituisci la definizione esistente di";
      case "nl":
        return "Vervang de bestaande definitie van";
      default:
        return "Replace the existing definition of";
    }
  }

  /** Write-into-storage button label (busy state). */
  get localElementWritingButton(): string {
    switch (this.uiLang) {
      case "de":
        return "Wird geschrieben…";
      case "it":
        return "Scrittura…";
      case "nl":
        return "Bezig met schrijven…";
      default:
        return "Writing…";
    }
  }

  /** Write-into-storage button label. */
  get localElementWriteButton(): string {
    switch (this.uiLang) {
      case "de":
        return "In den lokalen API-Doc-Speicher schreiben";
      case "it":
        return "Scrivi nell'archivio locale API-Doc";
      case "nl":
        return "Schrijven naar de lokale API-Doc-opslag";
      default:
        return "Write into the local API-Doc storage";
    }
  }

  /** Info text: the registration id was adjusted to the element name. */
  get localElementInfoCodeNormalized(): string {
    switch (this.uiLang) {
      case "de":
        return "Die Registrierungs-ID im Code wurde an den Elementnamen angepasst (sie ist der Laufzeit-Schlüssel).";
      case "it":
        return "L'ID di registrazione nel codice è stato adeguato al nome dell'elemento (è la chiave in fase di esecuzione).";
      case "nl":
        return "De registratie-id in de code is aangepast aan de elementnaam (dit is de runtime-sleutel).";
      default:
        return "The registration id inside the code was adjusted to the element name (it is the runtime key).";
    }
  }

  /** Info text: there was no registration call, so the code was wrapped. */
  get localElementInfoCodeWrapped(): string {
    switch (this.uiLang) {
      case "de":
        return "Der Code enthielt keinen Registrierungsaufruf und wurde daher in window.codbi.registerFunctionality(...) eingebettet.";
      case "it":
        return "Il codice non conteneva una chiamata di registrazione, quindi è stato avvolto in window.codbi.registerFunctionality(...).";
      case "nl":
        return "De code bevatte geen registratie-aanroep, dus is deze ingepakt in window.codbi.registerFunctionality(...).";
      default:
        return "The code contained no registration call, so it was wrapped in window.codbi.registerFunctionality(...).";
    }
  }

  /** Info text: the undefined 'element' variable was replaced by 'toProcess'. */
  get localElementInfoCodeElementFixed(): string {
    switch (this.uiLang) {
      case "de":
        return "Der Code referenzierte die undefinierte Variable „element“; sie wurde durch „toProcess“ ersetzt – das Formularelement, an dem die Funktionalität hängt.";
      case "it":
        return "Il codice faceva riferimento alla variabile indefinita 'element'; è stata sostituita con 'toProcess' – l'elemento del modulo a cui è collegata la funzionalità.";
      case "nl":
        return "De code verwees naar de ongedefinieerde variabele 'element'; deze is vervangen door 'toProcess' – het formulierelement waaraan de functionaliteit is gekoppeld.";
      default:
        return "The code referenced the undefined variable 'element'; it was replaced by 'toProcess' — the form element the functionality is attached to.";
    }
  }

  /** Info text: this REPLACES an existing local definition. */
  get localElementInfoIsUpdate(): string {
    switch (this.uiLang) {
      case "de":
        return "Dies ERSETZT eine vorhandene lokale Definition.";
      case "it":
        return "Questo SOSTITUISCE una definizione locale esistente.";
      case "nl":
        return "Dit VERVANGT een bestaande lokale definitie.";
      default:
        return "This REPLACES an existing local definition.";
    }
  }

  /** Info text: this is a NEW local definition. */
  get localElementInfoIsNew(): string {
    switch (this.uiLang) {
      case "de":
        return "Dies ist eine NEUE lokale Definition.";
      case "it":
        return "Questa è una NUOVA definizione locale.";
      case "nl":
        return "Dit is een NIEUWE lokale definitie.";
      default:
        return "This is a NEW local definition.";
    }
  }

  /** Info text: the definition is installation-wide and its JavaScript runs in every session. */
  get localElementInfoInstallationWide(): string {
    switch (this.uiLang) {
      case "de":
        return "Die Definition ist installationsweit (sie betrifft jedes Formular) und ihr JavaScript läuft in jeder Sitzung.";
      case "it":
        return "La definizione è a livello di installazione (riguarda ogni modulo) e il suo JavaScript viene eseguito in ogni sessione.";
      case "nl":
        return "De definitie geldt voor de hele installatie (het beïnvloedt elk formulier) en de JavaScript ervan draait in elke sessie.";
      default:
        return "The definition is installation-wide (it affects every form) and its JavaScript runs in every session.";
    }
  }

  /** Result message shown after a successful commit of a local CodBi element. */
  get localElementCommittedText(): string {
    switch (this.uiLang) {
      case "de":
        return "Gespeichert.";
      case "it":
        return "Salvato.";
      case "nl":
        return "Opgeslagen.";
      default:
        return "Committed.";
    }
  }

  /** Result message shown when the commit of a local CodBi element failed. */
  get localElementCommitFailedText(): string {
    switch (this.uiLang) {
      case "de":
        return "Das Speichern des CodBi-Elements ist fehlgeschlagen.";
      case "it":
        return "Salvataggio dell'elemento CodBi non riuscito.";
      case "nl":
        return "Het opslaan van het CodBi-element is mislukt.";
      default:
        return "Committing the CodBi element failed.";
    }
  }

  /**
   * Review + commit of an AI-drafted **local CodBi element** (functionality / element placeholder /
   * standard configuration).
   *
   * The draft was produced by the backend (`status: "codbi_element_draft"`); committing it is a
   * DETERMINISTIC, inference-free write into the installation-wide local API-doc storage. The
   * backend records the commit in the change log and marks that entry as "to be checked" (hardcoded,
   * like a sensitive element), because the definition's JavaScript runs in every session.
   */
  private onLocalElementDraft(draft: Record<string, unknown>, modelId: string, prompt: string): void {
    const kind = String(draft["kind"] ?? "");
    const name = String(draft["name"] ?? "");
    const errors = Array.isArray(draft["validationErrors"]) ? (draft["validationErrors"] as string[]) : [];
    const isUpdate = draft["isUpdate"] === true;
    const usage =
      draft["usage"] && typeof draft["usage"] === "object" ? (draft["usage"] as Record<string, unknown>) : undefined;

    // Count the drafting inference in the token / cost counters (the early return below skips the
    // generic bookkeeping of a form/workflow run).
    const draftTokens = typeof draft["tokens"] === "number" ? (draft["tokens"] as number) : 0;
    if (draftTokens > 0) {
      this.lastTokens = draftTokens;
      this.sessionTokens += draftTokens;
    }
    const draftCost = typeof draft["cost"] === "number" ? (draft["cost"] as number) : 0;
    if (draftCost > 0) {
      this.lastCost = draftCost;
      this.addSessionCost(String(draft["currency"] ?? ""), draftCost);
    }

    const wiring = usage
      ? Object.entries(usage)
          .map(([key, value]) => `${key}="${String(value)}"`)
          .join(" ")
      : "";
    // REVIEW CONTENT: the user must be able to judge what is about to be installed into the
    // installation-wide catalogue — the parameters AND the JavaScript (truncated for very long code;
    // the complete code is stored as drafted).
    const draftBody =
      draft["draft"] && typeof draft["draft"] === "object" ? (draft["draft"] as Record<string, unknown>) : {};
    // A parameter may be a plain description OR the typed object the contract asks for
    // (`{ type, enum, default, description }`) — both are rendered readably.
    const parameterValueText = (name: string, value: unknown): string => {
      if (value && typeof value === "object") {
        const meta = value as Record<string, unknown>;
        const rawOptions = meta["options"] ?? meta["enum"];
        const type = typeof meta["type"] === "string" ? ` (${meta["type"]})` : "";
        const options = Array.isArray(rawOptions) ? ` [${rawOptions.map(String).join(", ")}]` : "";
        const fallback =
          meta["default"] === undefined || meta["default"] === null ? "" : ` = ${String(meta["default"])}`;
        const description = typeof meta["description"] === "string" ? ` — ${meta["description"]}` : "";
        return `  ${name}${type}${options}${fallback}${description}`;
      }
      return `  ${name}: ${String(value)}`;
    };
    const parameters =
      draftBody["Parameter"] && typeof draftBody["Parameter"] === "object"
        ? Object.entries(draftBody["Parameter"] as Record<string, unknown>)
            .map(([name, value]) => parameterValueText(name, value))
            .join("\n")
        : "";
    const code = typeof draftBody["Code"] === "string" ? (draftBody["Code"] as string) : "";
    const infoText = [
      draft["codeNormalized"] === true ? this.localElementInfoCodeNormalized : "",
      draft["codeWrapped"] === true ? this.localElementInfoCodeWrapped : "",
      draft["codeElementFixed"] === true ? this.localElementInfoCodeElementFixed : "",
      isUpdate ? this.localElementInfoIsUpdate : this.localElementInfoIsNew,
      this.localElementInfoInstallationWide,
    ]
      .filter(Boolean)
      .join(" ");

    // A draft the backend did not clear is reported in the assistant's own error area — never in an
    // alert, and it is never committed.
    if (errors.length > 0 || draft["committable"] === false) {
      this.setError(
        `${kind || "element"} ${name || "(unnamed)"}: ` + (errors.length > 0 ? errors.join(" ") : "not committable"),
      );
      return;
    }

    // Open the REVIEW dialog (the same PrimeNG dialog the clarification round uses) instead of
    // window.confirm/alert: the user must SEE the code and the parameters before they enter the
    // installation-wide local API-Doc storage.
    this.localElementReview = {
      draft: draftBody,
      kind,
      name,
      isUpdate,
      code,
      parameterText: parameters,
      usageText: wiring,
      infoText,
      modelId,
      prompt,
      tokensIn: Number(draft["tokensIn"] ?? 0),
      tokensOut: Number(draft["tokensOut"] ?? 0),
      cost: draftCost,
      currency: String(draft["currency"] ?? ""),
      // Keep the drafting pass's per-inference breakdown and clarification Q&A so the deterministic
      // commit can store them in the change log (the same sections a form/workflow entry shows).
      trips: Array.isArray(draft["trips"]) ? (draft["trips"] as Array<Record<string, unknown>>) : [],
      clarification: Array.isArray(draft["clarification"])
        ? (draft["clarification"] as Array<Record<string, unknown>>)
        : [],
    };
    this.localElementOverwrite = false;
    this.localElementResultText = null;
    this.localElementCommitBusy = false;
    // Syntax highlighting + folding for the code panel (structural, from the code itself).
    this.buildLocalElementCodeView(code);
    this.cdr.markForCheck();
  }

  /** Toggles the "replace the existing definition" confirmation of the review dialog. */
  onLocalElementOverwriteChange(event: Event): void {
    this.localElementOverwrite = (event.target as HTMLInputElement).checked;
    this.cdr.markForCheck();
  }

  /** Closes the review dialog (Cancel, Escape, or the Close button of the result view). */
  closeLocalElementReview(): void {
    this.localElementReview = null;
    this.localElementResultText = null;
    this.localElementCommitBusy = false;
    this.localElementCodeLines = [];
    this.localElementCodeWarnings = [];
    this.localElementCodeLineCount = 0;
    this.localElementCodeCopied = false;
    this.localElementCodeRaw = "";
    this.localElementCodeDisplay = "";
    this.localElementCodeReformatted = false;
    this.localElementCodeEdit = "";
    this.localElementEditHtml = "";
    this.localElementCodeSelection = "";
    this.localElementCodeHtml = [];
    this.localElementCodeFoldEnd = new Map<number, number>();
    this.localElementCollapsedFolds = new Set<number>();
    this.localElementFullscreen = false;
    this.closeLocalElementFind();
    this.cdr.markForCheck();
  }

  /** Expands/collapses ONE code block of the review dialog. */
  toggleLocalElementCodeFold(index: number): void {
    if (!this.localElementCodeFoldEnd.has(index)) return;
    if (this.localElementCollapsedFolds.has(index)) {
      this.localElementCollapsedFolds.delete(index);
    } else {
      this.localElementCollapsedFolds.add(index);
    }
    this.refreshLocalElementCodeLines();
  }

  /** Collapses every block of the reviewed code (outline view). */
  collapseAllLocalElementCodeFolds(): void {
    this.localElementCollapsedFolds = new Set(this.localElementCodeFoldEnd.keys());
    this.refreshLocalElementCodeLines();
  }

  /** Expands every block of the reviewed code. */
  expandAllLocalElementCodeFolds(): void {
    this.localElementCollapsedFolds.clear();
    this.refreshLocalElementCodeLines();
  }

  /** Copies the reviewed JavaScript verbatim (the code, never the highlighted markup). */
  copyLocalElementCode(): void {
    const text = this.localElementCodeRaw;
    if (!text) return;
    const done = (): void => {
      this.localElementCodeCopied = true;
      this.cdr.markForCheck();
      setTimeout(() => {
        this.localElementCodeCopied = false;
        this.cdr.markForCheck();
      }, 2000);
    };
    const fallback = (): void => {
      try {
        const area = document.createElement("textarea");
        area.value = text;
        area.style.position = "fixed";
        area.style.opacity = "0";
        document.body.appendChild(area);
        area.select();
        document.execCommand("copy");
        document.body.removeChild(area);
        done();
      } catch {
        // Clipboard unavailable — the code stays selectable in the panel.
      }
    };
    if (navigator.clipboard?.writeText) {
      navigator.clipboard.writeText(text).then(done).catch(fallback);
      return;
    }
    fallback();
  }

  // #region Code panel of the review dialog (syntax highlighting + folding)

  /** Keywords that get the keyword colour of the code panel. */
  private static readonly JS_KEYWORDS = new Set<string>([
    "async",
    "await",
    "break",
    "case",
    "catch",
    "class",
    "const",
    "continue",
    "debugger",
    "default",
    "delete",
    "do",
    "else",
    "export",
    "extends",
    "finally",
    "for",
    "from",
    "function",
    "get",
    "if",
    "import",
    "in",
    "instanceof",
    "let",
    "new",
    "of",
    "return",
    "set",
    "static",
    "super",
    "switch",
    "this",
    "throw",
    "try",
    "typeof",
    "var",
    "void",
    "while",
    "with",
    "yield",
  ]);

  /** `true`/`false`/`null`/… get the literal colour. */
  private static readonly JS_LITERALS = new Set<string>(["true", "false", "null", "undefined", "NaN", "Infinity"]);

  /** Browser/CodBi globals get the builtin colour. */
  private static readonly JS_BUILTINS = new Set<string>([
    "window",
    "document",
    "console",
    "Math",
    "JSON",
    "Object",
    "Array",
    "String",
    "Number",
    "Boolean",
    "Promise",
    "Date",
    "RegExp",
    "Map",
    "Set",
    "WeakMap",
    "Intl",
    "Symbol",
    "Reflect",
    "fetch",
    "codbi",
    "jQuery",
    "$",
    "localStorage",
    "sessionStorage",
    "setTimeout",
    "setInterval",
    "clearTimeout",
    "clearInterval",
    "requestAnimationFrame",
    "parseInt",
    "parseFloat",
    "isNaN",
    "encodeURIComponent",
    "decodeURIComponent",
  ]);

  /**
   * Constructs an editor should flag in a REVIEW: dynamic code evaluation and modal browser dialogs.
   * They are highlighted in the warning colour and summarised in the panel header, so the user sees
   * the risk before committing something that runs in every session.
   */
  private static readonly JS_RISKY = new Set<string>(["eval", "Function", "alert", "confirm", "prompt"]);

  /**
   * Builds the highlighted, foldable view of the drafted JavaScript.
   *
   * Folding is derived STRUCTURALLY from the brace balance of the code characters (the tokeniser
   * excludes strings and comments), so it works for any formatting the model produced.
   */
  private buildLocalElementCodeView(code: string): void {
    this.localElementCodeRaw = code ?? "";
    // Kinds without code (e.g. a standard configuration) get no code panel at all.
    if (this.localElementCodeRaw.trim().length === 0) {
      this.localElementEditHtml = "";
      this.localElementCodeEdit = "";
      this.localElementCodeLineCount = 0;
      this.localElementCodeWarnings = [];
      this.localElementFullscreen = false;
      return;
    }
    // A model answer is sometimes ONE minified line. Reformat it once for the panel — the displayed
    // text becomes the editable source; an already formatted answer is returned untouched.
    this.localElementCodeDisplay = AiAssistant.autoFormatJavaScript(this.localElementCodeRaw);
    this.localElementCodeReformatted = this.localElementCodeDisplay !== this.localElementCodeRaw;
    this.localElementCodeEdit = this.localElementCodeDisplay;
    this.applyLocalElementEditUnderlay(this.localElementCodeDisplay);
    // Each new draft starts scrolled into the dialog, wrapped, and NOT maximized.
    this.localElementFullscreen = false;
    this.localElementCodeWrapped = true;
  }

  /**
   * (Re)tokenises the edited code for the highlighting underlay of the editable editor — keeps the
   * line count, the risky-construct warnings and the highlighted HTML in sync with what the user
   * types, WITHOUT reformatting (so typing never causes the caret to jump).
   */
  private applyLocalElementEditUnderlay(code: string): void {
    const text = code ?? "";
    // Re-tokenise with the currently selected word so every other occurrence of it is highlighted
    // in the underlay (IDE-style references highlight).
    const tokenized = AiAssistant.tokenizeJavaScript(text, this.localElementCodeSelection);
    // Each tokenised array entry is one source line without its trailing newline → joining with "\n"
    // reproduces the code 1:1 for the <pre> underlay (blank lines stay blank).
    this.localElementEditHtml = tokenized.html.join("\n");
    this.localElementCodeLineCount = tokenized.html.length;
    this.localElementCodeWarnings = tokenized.risky;
    this.cdr.markForCheck();
  }

  /**
   * Called on every change of the code editor's <textarea>. The edited text becomes the code that is
   * copied and committed, the highlight underlay is refreshed, and the find results are recomputed.
   */
  onLocalElementEdit(value: string): void {
    const code = value ?? "";
    this.localElementCodeEdit = code;
    this.localElementCodeRaw = code;
    const review = this.localElementReview;
    if (review) {
      review.code = code;
      review.draft["Code"] = code;
    }
    this.applyLocalElementEditUnderlay(code);
    this.recomputeLocalElementFind(this.localElementFindQuery);
  }

  /**
   * Fired whenever the editor's text selection changes (drag-select, Shift+arrows, click). If the
   * selection is a single word, every other occurrence of that word is highlighted in the underlay;
   * any other selection (multi-token, empty, or too long) clears the references highlight.
   */
  onLocalElementEditorSelect(event: Event): void {
    const target = event.target as HTMLTextAreaElement | null;
    const value = target?.value ?? this.localElementCodeEdit;
    const start = Math.min(target?.selectionStart ?? 0, target?.selectionEnd ?? 0);
    const end = Math.max(target?.selectionStart ?? 0, target?.selectionEnd ?? 0);
    const selected = (end > start ? value.slice(start, end) : "").trim();
    // A "word" must be short, contiguous, and free of whitespace & characters that never form an
    // identifier — anything else (a whole line, an expression, nothing) clears the highlight.
    const word = /^[A-Za-z_$][A-Za-z0-9_$]*$/.test(selected) && selected.length <= 100 ? selected : "";
    if (word === this.localElementCodeSelection) return;
    this.localElementCodeSelection = word;
    this.applyLocalElementEditUnderlay(this.localElementCodeEdit);
    this.cdr.markForCheck();
  }

  /** Keeps the highlight underlay aligned with the <textarea> while the editor scrolls. */
  syncLocalElementEditorScroll(event: Event): void {
    const target = event.target as HTMLTextAreaElement;
    const underlay = this.localElementUnderlayElement(target);
    if (underlay) {
      underlay.scrollTop = target.scrollTop;
      underlay.scrollLeft = target.scrollLeft;
    }
  }

  /**
   * Lets Tab insert an indentation at the caret instead of moving focus out of the editor, and lets
   * Escape close the in-dialog find bar (the dialog's own closeOnEscape is suppressed while editing).
   */
  onLocalElementEditorKeydown(event: KeyboardEvent): void {
    const target = event.target as HTMLTextAreaElement;
    if (event.key === "Tab") {
      event.preventDefault();
      const start = target.selectionStart;
      const end = target.selectionEnd;
      const indent = this.localElementCodeEdit;
      const next = indent.slice(0, start) + "\t" + indent.slice(end);
      this.localElementCodeEdit = next;
      this.localElementCodeRaw = next;
      if (this.localElementReview) {
        this.localElementReview.code = next;
        this.localElementReview.draft["Code"] = next;
      }
      this.applyLocalElementEditUnderlay(next);
      this.recomputeLocalElementFind(this.localElementFindQuery);
      // Restore the caret after the inserted tab (Angular's re-render would otherwise move it).
      this.cdr.markForCheck();
      requestAnimationFrame(() => {
        target.focus();
        target.setSelectionRange(start + 1, start + 1);
      });
    } else if (event.key === "Escape" && this.localElementFindOpen) {
      this.closeLocalElementFind();
    }
  }

  /**
   * The (optional) DOM node of the highlight underlay that belongs to the given editor element. It is
   * scoped to the code panel the editor lives in (via `closest`) instead of a document-wide query, so
   * the mirror always targets the underlay that actually stacks behind THIS textarea.
   */
  private localElementUnderlayElement(from?: HTMLElement): HTMLElement | null {
    if (from) {
      return from.closest<HTMLElement>(".cb-ai-code-panel")?.querySelector<HTMLElement>(".cb-ai-code-underlay") ?? null;
    }
    return document.querySelector<HTMLElement>(".cb-ai-code-underlay");
  }

  /**
   * Reformats a MINIFIED answer (one physical line) for display: a newline + indentation after every
   * `{` and `;`, and before every `}`. Whitespace and every token are copied VERBATIM (strings, template
   * literals and comments included), so the display can never alter the code — and an already formatted
   * answer is returned untouched.
   */
  private static autoFormatJavaScript(code: string): string {
    if (!code) return code;
    const physical = code.split("\n").filter((line) => line.trim().length > 0).length;
    if (physical > 3) return code;
    let out = "";
    let indent = 0;
    let i = 0;
    const pad = (): string => "  ".repeat(Math.max(0, indent));
    const length = code.length;
    while (i < length) {
      const c = code[i];
      // Strings, template literals and comments are copied verbatim (no formatting inside them).
      if (c === '"' || c === "'" || c === "`") {
        const quote = c;
        let j = i + 1;
        let body = c;
        while (j < length) {
          const d = code[j];
          if (d === "\\") {
            body += d + (code[j + 1] ?? "");
            j += 2;
            continue;
          }
          body += d;
          j += 1;
          if (d === quote) break;
          if (d === "\n" && quote !== "`") break;
        }
        out += body;
        i = j;
        continue;
      }
      if (c === "/" && code[i + 1] === "*") {
        const end = code.indexOf("*/", i + 2);
        const stop = end < 0 ? length : end + 2;
        out += code.slice(i, stop);
        i = stop;
        continue;
      }
      if (c === "/" && code[i + 1] === "/") {
        const end = code.indexOf("\n", i);
        const stop = end < 0 ? length : end;
        out += code.slice(i, stop) + "\n" + pad();
        i = stop;
        continue;
      }
      out += c;
      if (c === "{") {
        indent += 1;
        out += "\n" + pad();
      } else if (c === ";") {
        out += "\n" + pad();
      } else if (c === "}") {
        indent = Math.max(0, indent - 1);
        out = out.replace(/[ \t]+$/, "");
        out = out.slice(0, -1) + "\n" + pad() + "}";
      }
      i += 1;
    }
    return out.replace(/\n{3,}/g, "\n\n").trim();
  }

  /** Toggles soft-wrapping of the code panel. */
  toggleLocalElementCodeWrap(): void {
    this.localElementCodeWrapped = !this.localElementCodeWrapped;
    this.cdr.markForCheck();
  }

  /**
   * Toggles the code panel between the in-dialog view and a fullscreen layer pinned above every
   * other element (`.cb-ai-code-panel--fullscreen`: `position: fixed; inset: 0`). When leaving
   * fullscreen the mounted element keeps its DOM identity, so scroll/fold state and find matches
   * are preserved.
   */
  toggleLocalElementFullscreen(): void {
    this.localElementFullscreen = !this.localElementFullscreen;
    this.cdr.markForCheck();
  }

  /** Re-applies the fold state to [localElementCodeLines] (no re-tokenising). */
  private refreshLocalElementCodeLines(): void {
    const hidden: boolean[] = new Array<boolean>(this.localElementCodeHtml.length).fill(false);
    for (const start of this.localElementCollapsedFolds) {
      const end = this.localElementCodeFoldEnd.get(start);
      if (end === undefined) continue;
      for (let i = start + 1; i <= end; i += 1) hidden[i] = true;
    }
    this.localElementCodeLines = this.localElementCodeHtml.map((html, index) => ({
      no: index + 1,
      html,
      foldable: this.localElementCodeFoldEnd.has(index),
      collapsed: this.localElementCollapsedFolds.has(index),
      hidden: hidden[index] ?? false,
    }));
    this.cdr.markForCheck();
  }

  // #region In-dialog find (Ctrl+F / Strg+F) of the review code panel

  /** Opens the find bar of the code panel and focuses its input (prefills a selection if any). */
  openLocalElementFind(): void {
    if (!this.localElementCodeEdit || this.localElementCodeEdit.trim().length === 0) return;
    this.localElementFindOpen = true;
    // Prefill the user's selection (the browser `window.getSelection()`) so Ctrl+F over a word
    // starts the search right away, mirroring the native find.
    const selection = window.getSelection()?.toString()?.trim();
    if (selection && selection.length > 0 && selection.length <= 200 && !selection.includes("\n")) {
      this.localElementFindQuery = selection;
    }
    this.recomputeLocalElementFind(this.localElementFindQuery);
    this.cdr.markForCheck();
    // Focus the input on the next tick (the bar renders now that find is open).
    setTimeout(() => {
      const input = document.querySelector<HTMLInputElement>(".cb-ai-code-findbar-input");
      input?.focus();
      input?.select();
    }, 0);
  }

  /** Closes the find bar and clears the match highlighting. */
  closeLocalElementFind(): void {
    this.localElementFindOpen = false;
    this.localElementFindQuery = "";
    this.localElementFindMatches = [];
    this.localElementFindIndex = 0;
    this.cdr.markForCheck();
  }

  /** Recomputed the matching lines whenever the user types in the find input. */
  onLocalElementFindInput(value: string): void {
    this.localElementFindQuery = value ?? "";
    this.recomputeLocalElementFind(this.localElementFindQuery);
  }

  /** (Re)computes the list of 0-based source lines whose display text contains [query]. */
  private recomputeLocalElementFind(query: string): void {
    const q = (query ?? "").toLowerCase();
    const matches: number[] = [];
    if (q.length > 0 && this.localElementCodeEdit) {
      this.localElementCodeEdit.split("\n").forEach((text, index) => {
        if (text.toLowerCase().includes(q)) matches.push(index);
      });
    }
    const keepIndex = this.localElementFindMatches[this.localElementFindIndex];
    this.localElementFindMatches = matches;
    // Keep the previously active match focused when the query is only being refined; otherwise jump
    // to the first match.
    const prior = keepIndex === undefined ? -1 : matches.indexOf(keepIndex);
    this.localElementFindIndex = matches.length === 0 ? 0 : Math.max(0, prior < 0 ? 0 : prior);
    this.scrollToLocalElementFindLine();
  }

  /** Moves to and scrolls to the NEXT match. */
  findLocalElementNext(): void {
    if (this.localElementFindMatches.length === 0) return;
    this.localElementFindIndex = (this.localElementFindIndex + 1) % this.localElementFindMatches.length;
    this.scrollToLocalElementFindLine();
  }

  /** Moves to and scrolls to the PREVIOUS match. */
  findLocalElementPrev(): void {
    if (this.localElementFindMatches.length === 0) return;
    this.localElementFindIndex =
      (this.localElementFindIndex - 1 + this.localElementFindMatches.length) % this.localElementFindMatches.length;
    this.scrollToLocalElementFindLine();
  }

  /** The 0-based source-line index of the currently active match (−1 when none). */
  private activeLocalElementFindLine(): number {
    const line = this.localElementFindMatches[this.localElementFindIndex];
    return line === undefined ? -1 : line;
  }

  /** True when the given 0-based source-line index is part of the current find result set. */
  isLocalElementFindMatch(index: number): boolean {
    return (
      this.localElementFindOpen && this.localElementFindQuery.length > 0 && this.localElementFindMatches.includes(index)
    );
  }

  /** True when the given 0-based source-line index is the currently active find match. */
  isLocalElementFindCurrent(index: number): boolean {
    return this.localElementFindOpen && index === this.activeLocalElementFindLine();
  }

  /** "n/m" match counter for the find bar (empty when the query is empty). */
  get localElementFindCounter(): string {
    if (!this.localElementFindOpen || this.localElementFindQuery.length === 0) return "";
    if (this.localElementFindMatches.length === 0) return "0/0";
    return `${this.localElementFindIndex + 1}/${this.localElementFindMatches.length}`;
  }

  /**
   * Scrolls the active find match into view inside the editable code editor (the textarea is the
   * scrolling element; the highlight underlay is kept in sync by the mirror handler).
   */
  private scrollToLocalElementFindLine(): void {
    const line = this.activeLocalElementFindLine();
    if (line < 0) return;
    setTimeout(() => {
      const editor = document.querySelector<HTMLTextAreaElement>(".cb-ai-code-editor");
      const underlay = this.localElementUnderlayElement();
      if (!editor) return;
      const lineHeight = parseFloat(getComputedStyle(editor).lineHeight) || 18;
      const target = Math.max(0, line * lineHeight - editor.clientHeight / 2);
      editor.scrollTop = target;
      if (underlay) underlay.scrollTop = target;
    }, 0);
  }

  // #endregion In-dialog find (Ctrl+F / Strg+F) of the review code panel

  /**
   * Minimal JavaScript tokeniser for the review panel: escapes the source and wraps keywords,
   * strings, template literals, comments, numbers, function names and risky constructs in the
   * `cb-ai-code-*` spans. It also returns the raw "structure" of every line (strings and comments
   * removed) which drives the fold computation.
   */
  private static tokenizeJavaScript(
    code: string,
    highlight = "",
  ): {
    html: string[];
    plain: string[];
    risky: string[];
  } {
    const html: string[] = [];
    const plain: string[] = [];
    const risky = new Set<string>();
    let h = "";
    let p = "";
    // Escaping FIRST: the highlighted markup is injected via [innerHTML], so an unescaped `<` or
    // `&` in the generated code would break the panel (and could smuggle markup into the dialog).
    const esc = (s: string): string => s.replace(/&/g, "&").replace(/</g, "<").replace(/>/g, ">");
    const span = (cls: string, text: string): string =>
      text.length === 0 ? "" : `<span class="${cls}">${esc(text)}</span>`;
    // When the user selects a word in the editor, `highlight` is that word: any WHOLE token that
    // equals it (case-insensitively) gets the `cb-ai-code-selmatch` class IN ADDITION to its token
    // colour, so all other occurrences light up like an IDE "references" highlight. Only identifier/
    // keyword/number tokens are matched — never fragments inside strings or comments.
    const highlightLower = highlight.length === 0 ? null : highlight.toLowerCase();
    const sel = (cls: string, word: string): string =>
      highlightLower !== null && word.toLowerCase() === highlightLower
        ? span(`${cls} cb-ai-code-selmatch`, word)
        : span(cls, word);
    const breakLine = (): void => {
      html.push(h);
      plain.push(p);
      h = "";
      p = "";
    };
    const length = code.length;
    let i = 0;
    while (i < length) {
      const c = code[i];
      if (c === "\n") {
        breakLine();
        i += 1;
        continue;
      }
      // Block comment (may span lines; carries no structure).
      if (c === "/" && code[i + 1] === "*") {
        const end = code.indexOf("*/", i + 2);
        const stop = end < 0 ? length : end + 2;
        code
          .slice(i, stop)
          .split("\n")
          .forEach((part, idx) => {
            if (idx > 0) breakLine();
            h += span("cb-ai-code-cmt", part);
          });
        i = stop;
        continue;
      }
      // Line comment.
      if (c === "/" && code[i + 1] === "/") {
        const end = code.indexOf("\n", i);
        const stop = end < 0 ? length : end;
        h += span("cb-ai-code-cmt", code.slice(i, stop));
        i = stop;
        continue;
      }
      // String or template literal.
      if (c === '"' || c === "'" || c === "`") {
        const quote = c;
        let j = i + 1;
        let body = c;
        while (j < length) {
          const d = code[j];
          if (d === "\\") {
            body += d + (code[j + 1] ?? "");
            j += 2;
            continue;
          }
          body += d;
          j += 1;
          if (d === quote) break;
          if (d === "\n" && quote !== "`") break;
        }
        const cls = quote === "`" ? "cb-ai-code-tpl" : "cb-ai-code-str";
        body.split("\n").forEach((part, idx) => {
          if (idx > 0) breakLine();
          h += span(cls, part);
        });
        i = j;
        continue;
      }
      // Number literal (hex/binary/octal/exponent/separators).
      if (c >= "0" && c <= "9") {
        let j = i + 1;
        while (j < length) {
          const d = code[j];
          if (/[0-9a-fA-FxXbBoO._]/.test(d)) {
            j += 1;
            continue;
          }
          if ((d === "+" || d === "-") && /[eE]/.test(code[j - 1] ?? "")) {
            j += 1;
            continue;
          }
          break;
        }
        h += sel("cb-ai-code-num", code.slice(i, j));
        i = j;
        continue;
      }
      // Identifier / keyword / literal / function name / builtin / risky construct.
      if (/[A-Za-z_$]/.test(c)) {
        let j = i + 1;
        while (j < length && /[A-Za-z0-9_$]/.test(code[j])) j += 1;
        const word = code.slice(i, j);
        let cls = "cb-ai-code-ident";
        if (AiAssistant.JS_RISKY.has(word)) {
          cls = "cb-ai-code-warn";
          risky.add(word);
        } else if (AiAssistant.JS_KEYWORDS.has(word)) {
          cls = "cb-ai-code-kw";
        } else if (AiAssistant.JS_LITERALS.has(word)) {
          cls = "cb-ai-code-lit";
        } else if (AiAssistant.JS_BUILTINS.has(word)) {
          cls = "cb-ai-code-builtin";
        } else {
          let k = j;
          while (k < length && (code[k] === " " || code[k] === "\t")) k += 1;
          if (code[k] === "(") cls = "cb-ai-code-fn";
        }
        h += sel(cls, word);
        p += word;
        i = j;
        continue;
      }
      // Punctuation and operators (structure for the fold computation).
      if (/[{}()\[\];,.]/.test(c)) {
        h += span("cb-ai-code-punct", c);
        p += c;
        i += 1;
        continue;
      }
      if (/[+\-*\/%=<>!&|^~?:]/.test(c)) {
        h += span("cb-ai-code-op", c);
        p += c;
        i += 1;
        continue;
      }
      // Whitespace and anything else.
      h += esc(c);
      i += 1;
    }
    breakLine();
    return { html, plain, risky: Array.from(risky) };
  }

  // #endregion

  /** Commits the reviewed draft — deterministic and inference-free (`CommitLocalElement`). */
  onLocalElementCommit(): void {
    const review = this.localElementReview;
    if (!review || this.localElementCommitBusy) return;
    // Showing the "the designer is going to reload" banner as soon as the user clicks the commit /
    // implement button: from THIS instant the reload is semantically decided — the commit below
    // stores the element and every successful path ends in scheduleDesignerReloadAfterLocalElement().
    // Previously the banner only appeared ~1.5s later, right before the actual window.location.reload().
    // (Idempotent: the later call in scheduleDesignerReloadAfterLocalElement is a no-op when it is
    // already visible, so the review dialog still gets a brief moment to show its success text.)
    AiAssistant.showReloadOverlay();
    this.localElementCommitBusy = true;
    this.cdr.markForCheck();
    // The review holds the draft BODY; the envelope's resolved kind/name are NOT necessarily part of
    // it (the model usually omits `kind`). Both are added explicitly — otherwise the deterministic
    // commit refused an already validated draft with "Unknown draft kind".
    const commitDraft: Record<string, unknown> = {
      ...review.draft,
      kind: review.kind,
      Name: review.name,
    };
    getJQuery().ajax({
      url: `${this.baseUrl}plugin?name=CodBi_AICodBiAssistant`,
      type: "POST",
      headers: { "X-Action": "CommitLocalElement", "X-Model": review.modelId },
      data: {
        draft: JSON.stringify(commitDraft),
        kind: review.kind,
        name: review.name,
        overwrite: String(this.localElementOverwrite),
        prompt: review.prompt,
        tokensIn: String(review.tokensIn),
        tokensOut: String(review.tokensOut),
        cost: String(review.cost),
        currency: review.currency,
        // The drafting pass's inference breakdown + clarification Q&A, stored with the change-log
        // entry (see handleLocalElementCommit) so the log shows them for a local element too.
        trips: review.trips.length > 0 ? JSON.stringify(review.trips) : "",
        clarification: review.clarification.length > 0 ? JSON.stringify(review.clarification) : "",
        formKey: getCurrentFormKey() ?? "",
      },
      dataType: "json",
      success: (commitResponse: unknown) => {
        const r = commitResponse as Record<string, unknown> | null;
        this.localElementCommitBusy = false;
        this.localElementResultText =
          !r || "error" in r
            ? String(r?.["error"] ?? this.localElementCommitFailedText)
            : String(r["message"] ?? this.localElementCommittedText);
        if (r && !("error" in r)) {
          // Make the stored element visible EVERYWHERE in the designer's DATA (manager trees, element
          // config panel, on-canvas markers) …
          try {
            window.dispatchEvent(new CustomEvent("codbi-local-doc-changed"));
          } catch {
            // A blocked event is harmless — the element is committed either way.
          }
          // The change log keeps a SESSION cache of the entries it loaded; a commit adds a
          // `codbi-local-element` entry, so that cache must be dropped — otherwise reopening the
          // panel in this page session keeps showing the log WITHOUT the new commit (reported as
          // "there is no entry for that process in the change log").
          AiAssistantLog.invalidateCache();
          // … and then RELOAD the designer: a changed functionality / EP / standard configuration
          // defines JavaScript that the RUNNING document has already imported and registered, and the
          // plugin data (`CodbiPluginData.det*`) was read once at boot. Neither can be swapped in
          // place, so the new code only becomes active after a reload (reported: "the change takes
          // effect only after reloading the designer").
          this.scheduleDesignerReloadAfterLocalElement();
        }
        this.spinnerText = "";
        this.cdr.markForCheck();
      },
      error: () => {
        this.localElementCommitBusy = false;
        this.localElementResultText = this.localElementCommitFailedText;
        this.cdr.markForCheck();
      },
    });
  }

  /**
   * Full-screen "the designer is reloading" overlay: a darkened backdrop with a centred CodBi banner
   * that FADES IN, carrying a big localized loading message. Shown before every assistant-driven
   * designer reload (a generated workflow, or a changed local functionality / EP / standard
   * configuration), so the user knows why the page disappears instead of seeing it blink away.
   *
   * The same banner is reused as a transient "please wait" indicator (e.g. while the Form/Workflow
   * history graph is being fetched), where an explicit `message` overrides the localized reload text
   * and `hideReloadOverlay()` clears it once the awaited work has finished.
   *
   * @param message - Optional custom loading message. When omitted, the localized reload text is used.
   */
  static showReloadOverlay(message?: string): void {
    try {
      if (document.getElementById("codbi-reload-overlay") !== null) {
        // Already visible — refresh the message so the second request wins (idempotent callers).
        if (message) {
          const existing = document.getElementById("codbi-reload-overlay-label");
          if (existing) existing.textContent = message;
        }
        return;
      }
      const lang = (document.documentElement.lang || navigator.language || "de").toLowerCase();
      const text =
        message ??
        (lang.startsWith("en")
          ? "Reloading the designer…"
          : lang.startsWith("it")
            ? "Ricaricamento del designer…"
            : "Der Designer wird neu geladen…");
      const base = `${window.location.href.split("/").slice(0, 4).join("/")}/`;
      const overlay = document.createElement("div");
      overlay.id = "codbi-reload-overlay";
      overlay.setAttribute("role", "status");
      overlay.setAttribute("aria-live", "polite");
      // TRANSPARENT scrim: the designer stays fully visible behind the banner — the banner itself
      // carries all the contrast, the backdrop only positions it.
      overlay.style.cssText =
        "position:fixed;inset:0;z-index:2147483600;display:flex;align-items:center;justify-content:center;" +
        "background:transparent;" +
        "opacity:0;transition:opacity .45s ease;";
      const card = document.createElement("div");
      // A FULL-WIDTH banner across the designer window (same height as before), with the logo and the
      // message CENTRED inside it.
      // Professional look: a translucent graphite/slate band with a very subtle vertical gradient and
      // a blurred backdrop (the designer stays visible through it), one thin accent line at the bottom
      // and a soft drop shadow. No neon glow, no grid, no rounded card.
      card.style.cssText =
        "position:relative;overflow:hidden;display:flex;align-items:center;justify-content:center;gap:18px;width:100%;box-sizing:border-box;" +
        "padding:24px 36px;" +
        "background-image:linear-gradient(180deg,rgba(17,29,45,.94) 0%,rgba(9,17,28,.94) 100%);" +
        "-webkit-backdrop-filter:blur(8px) saturate(1.05);backdrop-filter:blur(8px) saturate(1.05);" +
        "border-top:1px solid rgba(148,197,255,.22);" +
        "border-bottom:2px solid rgba(56,189,248,.75);" +
        "box-shadow:0 10px 30px rgba(2,8,20,.35);opacity:0;" +
        "transform:translateY(10px);transition:opacity .45s ease,transform .45s ease;";
      const logo = document.createElement("img");
      logo.src = `${base}plugin?name=Resource&Path=/com/github/xima_formcycle_entwicklerkreis/fc/plugin/codbi/Symbol_CodBi.svg`;
      logo.alt = "CodBi";
      logo.style.cssText = "width:64px;height:64px;flex:0 0 auto;";
      // --- Technical abstract background animation layer --------------------------------
      // The banner has no Angular SCSS classes (it is built with inline styles + DOM), so the
      // keyframes/classes for the floating ABSTRACT FORMS (outlined rings, diamonds, rounded
      // chips, filled dots) and the neon shimmer are injected once via a guarded <style> element.
      // NOTE: there is deliberately NO vertical scanning bar any more — it crossed the full banner
      // width and read as a stray loading bar rather than as a background.
      if (!document.getElementById("codbi-reload-style-v2")) {
        const st = document.createElement("style");
        st.id = "codbi-reload-style-v2";
        st.textContent =
          "#codbi-reload-tech{position:absolute;inset:0;overflow:hidden;pointer-events:none;}" +
          ".cb-reload-tech-form{position:absolute;}" +
          ".cb-reload-tech-shape{display:block;box-sizing:border-box;}" +
          ".cb-reload-shimmer{position:absolute;top:-10%;bottom:-10%;width:22%;" +
          "background:linear-gradient(115deg,rgba(34,211,238,0),rgba(103,232,249,.14),rgba(34,211,238,0));" +
          "transform:skewX(-18deg);}" +
          // Sliding LINES: each one is a thin, softly faded stroke that travels across the band. `left`
          // (not `transform`) is animated so the travel is a percentage of the BAND, independent of how
          // wide the individual line is.
          ".cb-reload-line{position:absolute;height:2px;border-radius:2px;pointer-events:none;" +
          "background:linear-gradient(90deg,rgba(56,189,248,0),rgba(125,211,252,.75),rgba(56,189,248,0));}" +
          "@keyframes cbReloadSlideRL{0%{left:110%}100%{left:-70%}}" +
          "@keyframes cbReloadSlideLR{0%{left:-70%}100%{left:110%}}" +
          "@keyframes cbReloadFloatA{0%{transform:translate(0,0)}" +
          "50%{transform:translate(14px,-20px)}100%{transform:translate(0,0)}}" +
          "@keyframes cbReloadFloatB{0%{transform:translate(0,0)}" +
          "50%{transform:translate(-16px,18px)}100%{transform:translate(0,0)}}" +
          "@keyframes cbReloadShimmer{0%{transform:translateX(-140%) skewX(-18deg)}" +
          "100%{transform:translateX(560%) skewX(-18deg)}}" +
          "@keyframes cbReloadPulse{0%,100%{opacity:.16}50%{opacity:.46}}";
        document.head.appendChild(st);
      }
      const tech = document.createElement("div");
      tech.id = "codbi-reload-tech";
      // Official brand logos (coloured SVGs from Devicon) of the technology systems used across
      // CodBi. They are served from the plugin resources instead of hand-drawn inline SVG path
      // data (the former paths rendered as distorted, "PNG converted to SVG" looking glyphs).
      // Each logo drifts on the same float + pulse cycle as before.
      const logoMarkers: Array<{ file: string; size: number }> = [
        { file: "angular.svg", size: 48 },
        { file: "typescript.svg", size: 44 },
        { file: "javascript.svg", size: 44 },
        { file: "html5.svg", size: 46 },
        { file: "css3.svg", size: 46 },
        { file: "nodejs.svg", size: 46 },
        { file: "rxjs.svg", size: 44 },
        { file: "chartjs.svg", size: 44 },
        { file: "java.svg", size: 46 },
        { file: "primeng.svg", size: 44 },
      ];
      logoMarkers.forEach((mk, i) => {
        const wrap = document.createElement("span");
        wrap.className = "cb-reload-tech-form";
        wrap.style.left = 3 + ((i * 13) % 90) + "%";
        wrap.style.top = 10 + ((i * 21) % 72) + "%";
        wrap.style.animation =
          (i % 2 === 0 ? "cbReloadFloatA" : "cbReloadFloatB") +
          " " +
          (6 + (i % 5)) +
          "s ease-in-out infinite, cbReloadPulse " +
          (2.8 + (i % 4)) +
          "s ease-in-out infinite";
        const tile = document.createElement("span");
        tile.className = "cb-reload-tech-shape";
        // Dark translucent "chip" backing so the coloured brand logos stay readable on the band.
        tile.style.cssText =
          `width:${mk.size + 18}px;height:${mk.size + 18}px;display:flex;align-items:center;` +
          "justify-content:center;box-sizing:border-box;border-radius:10px;" +
          `background:rgba(10,18,30,.55);border:1px solid rgba(120,170,230,.28);` +
          `box-shadow:0 4px 14px rgba(0,0,0,.3);`;
        // The brand logo is an <img> loaded from the plugin's resource endpoint. Using the real
        // asset (instead of inline path data) is what makes the glyphs crisp at every size.
        const img = document.createElement("img");
        img.src =
          `${base}plugin?name=Resource&Path=/com/github/xima_formcycle_entwicklerkreis/fc/plugin/codbi/techlogos/` +
          mk.file;
        img.alt = "";
        img.decoding = "sync";
        img.loading = "eager";
        img.style.cssText = `width:${mk.size}px;height:${mk.size}px;display:block;`;
        tile.appendChild(img);
        wrap.appendChild(tile);
        tech.appendChild(wrap);
      });
      const shimmer = document.createElement("div");
      shimmer.className = "cb-reload-shimmer";
      shimmer.style.animation = "cbReloadShimmer 5s ease-in-out infinite";
      tech.appendChild(shimmer);
      // #region Parallax sliding lines — two layers travelling in OPPOSITE directions
      // Fast, short strokes run right → left, slower and longer ones left → right, which reads as depth.
      // Every line owns a DISTINCT vertical position (and is only 2px high), so no two can ever overlap.
      const lines: Array<{ top: number; width: number; seconds: number; rightToLeft: boolean; opacity: number }> = [
        { top: 7, width: 22, seconds: 4.5, rightToLeft: true, opacity: 0.85 },
        { top: 15, width: 34, seconds: 6.2, rightToLeft: false, opacity: 0.55 },
        { top: 24, width: 16, seconds: 3.8, rightToLeft: true, opacity: 0.9 },
        { top: 33, width: 46, seconds: 9.5, rightToLeft: false, opacity: 0.45 },
        { top: 44, width: 28, seconds: 5.4, rightToLeft: true, opacity: 0.75 },
        { top: 55, width: 38, seconds: 12.5, rightToLeft: false, opacity: 0.4 },
        { top: 64, width: 20, seconds: 4.1, rightToLeft: true, opacity: 0.8 },
        { top: 73, width: 52, seconds: 16, rightToLeft: false, opacity: 0.35 },
        { top: 82, width: 26, seconds: 6.8, rightToLeft: true, opacity: 0.7 },
        { top: 91, width: 30, seconds: 11, rightToLeft: false, opacity: 0.45 },
      ];
      for (const line of lines) {
        const stroke = document.createElement("div");
        stroke.className = "cb-reload-line";
        stroke.style.top = `${line.top}%`;
        stroke.style.width = `${line.width}%`;
        stroke.style.opacity = String(line.opacity);
        stroke.style.animation = `${line.rightToLeft ? "cbReloadSlideRL" : "cbReloadSlideLR"} ${line.seconds}s linear infinite`;
        tech.appendChild(stroke);
      }
      // #endregion
      // Keep the logo + message above the animated background. The logo sits on a quiet "plate" so it
      // reads on the dark band without a neon halo.
      logo.style.cssText +=
        ";position:relative;z-index:1;padding:6px;border-radius:10px;" +
        "background:rgba(255,255,255,.06);border:1px solid rgba(148,197,255,.22);";
      const label = document.createElement("div");
      label.id = "codbi-reload-overlay-label";
      label.textContent = text;
      // Restrained typography: a clean system sans-serif in near-white with light tracking — no glow,
      // no monospace. Reads as a product dialog, not as a terminal.
      label.style.cssText =
        "font:600 clamp(16px,1.9vw,23px)/1.35 system-ui,'Segoe UI',Arial,sans-serif;" +
        "color:#eaf3ff;letter-spacing:.015em;" +
        "text-align:center;position:relative;z-index:1;";
      card.append(tech, logo, label);
      overlay.appendChild(card);
      document.body.appendChild(overlay);
      // Next frame: fade the backdrop in and lift the banner, so the change is ANIMATED.
      requestAnimationFrame(() => {
        overlay.style.opacity = "1";
        card.style.opacity = "1";
        card.style.transform = "translateY(0) scale(1)";
      });
    } catch (x) {
      // The overlay is cosmetic — it must never block the reload.
      console.warn("[CodBi] Could not show the reload overlay", x);
    }
  }

  /**
   * Hides and removes the transient loading banner created by {@link showReloadOverlay}.
   *
   * Used when the banner is shown as a temporary "please wait" indicator (e.g. while a history graph
   * is being fetched) instead of right before a page reload. The banner fades out, is removed from the
   * DOM and swept from the cache; calling it when no banner is visible is a safe no-op.
   */
  static hideReloadOverlay(): void {
    const overlay = document.getElementById("codbi-reload-overlay");
    if (!overlay) return;
    // Fade out first so the removal is animated, then detach once the transition finished.
    overlay.style.opacity = "0";
    const card = overlay.firstElementChild as HTMLElement | null;
    if (card) {
      card.style.opacity = "0";
      card.style.transform = "translateY(10px)";
    }
    window.setTimeout(() => {
      // Only remove if it is still the SAME overlay (a re-show during the fade keeps its own).
      if (document.getElementById("codbi-reload-overlay") === overlay) {
        overlay.remove();
      }
    }, 450);
  }

  /**
   * Reloads the designer after a committed local element (functionality, element placeholder or
   * standard configuration).
   *
   * The element's code is loaded into the RUNNING document (`importRemoteModule()`) and registered in
   * `window.codbi`, and `window.CodbiPluginData.det*` is filled once when the designer boots — none of
   * those caches can be replaced in place, so a reload is the only reliable way to activate a CHANGED
   * definition. The short delay lets the review dialog show its success text first.
   */
  private scheduleDesignerReloadAfterLocalElement(): void {
    window.setTimeout(() => {
      try {
        this.spinnerText = "Reloading designer\u2026";
        this.cdr.markForCheck();
        AiAssistant.showReloadOverlay();
        window.location.reload();
      } catch (x) {
        console.warn("[CodBi] Could not reload the designer after a local element commit", x);
      }
    }, 1500);
  }

  private runPhase2(
    prompt: string,
    modelId: string,
    intent: "form" | "workflow" | "both" | "codbi-local-element",
    imageParams: Array<{ name: string; dataUrl: string }> = [],
    chatOptions?: ChatRunOptions,
  ): void {
    // Remember the context so a clarification round can re-run phase 2 with the same inputs.
    this.phase2Context = { prompt, modelId, intent, imageParams, ...(chatOptions ? { chatOptions } : {}) };
    const designer = getDesignerInstance();
    const data: Record<string, string> = {
      prompt,
      phase: "2",
      intent,
      useCodbi: String(this.useCodbi),
      askAllQuestions: String(this.askAllQuestions),
      // ONE-SHOT: the previous clarification answer was the option the AI marked as "activate the
      // CodBi functions". This run is therefore the user's APPROVED build — the backend executes it
      // instead of opening another clarify round (which used to ask useless follow-ups such as the
      // field title or the text of a message placeholder).
      ...(this.codbiActivatedForNextRun ? { codbiActivated: "true" } : {}),
      useBuergerserviceNaming: String(this.useBuergerserviceNaming),
      // Per-request reasoning budget (the footer dropdown); "default" = use the configured property.
      reasoningEffort: this.reasoningEffort,
      // Formcycle UI language, so the backend can localize stored change-log text (e.g. the
      // "earlier chat turns" context label) to match the UI.
      lang: (window as unknown as { XFC_METADATA?: { currentLanguage?: string } })?.XFC_METADATA?.currentLanguage ?? "",
    };
    // Consume the one-shot go-ahead flag: every later run behaves normally again.
    this.codbiActivatedForNextRun = false;
    // The checked Formcycle elements (widgets / nodes / triggers) that may be transmitted to the
    // AI, when the user has configured them via the element picker.
    this.appendAllowedElements(data);
    // Chat popup turns are sent as a normal phase-2 run flagged with chatMode + the conversation
    // history; the backend decides whether to answer only or also execute instructions.
    if (chatOptions?.chatMode) {
      data["chatMode"] = "true";
      data["chatHistory"] = JSON.stringify(chatOptions.chatHistory ?? []);
    }
    // The system-generated post-run résumé must ALWAYS be answered (never treated as a change
    // instruction); the backend forces the answer-only path for this flag.
    if (chatOptions?.resumeRequest) {
      data["resumeRequest"] = "true";
    }
    // Send the accumulated clarifying questions/answers so the AI keeps the full conversation.
    if (this.clarificationHistory.length > 0) {
      data["clarificationHistory"] = JSON.stringify(this.clarificationHistory);
    }
    // Scope the change log to the form that is currently being edited.
    const formKey = getCurrentFormKey();
    if (formKey) {
      data["formKey"] = formKey;
    }

    // Collect form persist JSON (needed for form and both)
    if (intent === "form" || intent === "both") {
      const persistWrapper = designer?.getPersist?.() as unknown as Record<string, unknown> | undefined;
      const innerJson =
        typeof persistWrapper?.["persist"] === "string"
          ? (persistWrapper["persist"] as string)
          : persistWrapper
            ? JSON.stringify(persistWrapper)
            : null;

      if (!innerJson) {
        this.setError("Designer is not available or has no form data.");
        return;
      }
      data["persist"] = innerJson;
      // Send the FORM ELEMENTS (technicalId, displayText, and for XSelect the options as
      // {text,value}) for form-only runs too — the clarification AI needs the option values to
      // resolve which value a selected option like "Ja" maps to (e.g. "nur erscheint, wenn 'Ja'
      // gewählt wurde") instead of asking the user. Previously this list was only sent for
      // workflow/both runs; the backend also derives it from `persist` as a fallback.
      try {
        const formJson = JSON.parse(innerJson) as { items?: Array<Record<string, unknown>> };
        data["formElements"] = JSON.stringify(this.extractFormElements(formJson.items ?? []));
      } catch {
        // formElements will be absent; backend will proceed without them
      }
      // Read current CodBi standards from the MultiSelect editor DOM or fallback to form property model.
      const standardsContainer = document.getElementById("CodBi_Standardslisting");
      const storedStandards = designer?.getFormPropertyValueForCurrentLang("codbi-prop-standards");
      const fallbackStandards = typeof storedStandards === "string" ? storedStandards : "";
      if (standardsContainer) {
        // DOM is available: read the actual checkbox state.
        data["currentStandards"] = Array.from(
          standardsContainer.querySelectorAll<HTMLInputElement>("input[type=checkbox]:checked"),
        )
          .map((cb) => cb.value)
          .join(",");
      } else {
        // DOM absent: read from the form property model directly.
        data["currentStandards"] = fallbackStandards;
      }
      // Tell the backend what the AI set on its last run so it can detect user overrides.
      // Omitted when null (first-run mode) — backend then treats all Cleave configs as AI-controlled.
      if (this.prevAiStandards !== null) {
        data["aiSetStandards"] = this.prevAiStandards;
      }
    }

    // Collect form elements + workflowVersionId. Mandatory for workflow/both runs (creating lanes
    // needs the workflow). For form-only runs the id is ALSO sent when a workflow exists, so a
    // whole-form translation can multilingualize the existing consumer-facing mails (the backend
    // wraps them in an FC_SWITCH on the [%lang%] placeholder when the form AI signals
    // "_workflowMailLanguages"); it is never a hard requirement there — a form edit without a
    // workflow still runs normally.
    const workflowVersionId =
      (designer as unknown as Record<string, unknown>)?.["config"] != null
        ? (designer as unknown as Record<string, Record<string, unknown>>)["config"]["workflowVersionId"]
        : undefined;

    if (intent === "workflow" || intent === "both") {
      if (!workflowVersionId) {
        this.setError("Could not determine the workflow version ID. Make sure a workflow is configured for this form.");
        return;
      }
      this.lastWorkflowVersionId = String(workflowVersionId);
      data["workflowVersionId"] = String(workflowVersionId);

      try {
        const persistWrapper = designer?.getPersist?.() as unknown as Record<string, unknown> | undefined;
        const innerJson =
          typeof persistWrapper?.["persist"] === "string"
            ? (persistWrapper["persist"] as string)
            : persistWrapper
              ? JSON.stringify(persistWrapper)
              : null;

        if (innerJson) {
          const formJson = JSON.parse(innerJson) as { items?: Array<Record<string, unknown>> };
          data["formElements"] = JSON.stringify(this.extractFormElements(formJson.items ?? []));
          // Also send the full persist so the backend can derive the repeatable-container structure
          // (which fields belong to a dynamic container) and pass it to the workflow AI.
          data["persist"] = innerJson;
        }
      } catch {
        // formElements will be absent; backend will proceed without them
      }
    } else if (workflowVersionId) {
      // Form-only run (incl. whole-form translation): pass the workflow id so the backend can
      // multilingualize consumer-facing workflow mails after a form translation when the form AI
      // signals "_workflowMailLanguages". No error when absent — the form edit still runs.
      this.lastWorkflowVersionId = String(workflowVersionId);
      data["workflowVersionId"] = String(workflowVersionId);
    }

    this.spinnerText = "Executing\u2026";
    this.cdr.markForCheck();

    // Build FormData with codbi-base64 image params (already processed by buildImageParams)
    const formData = new FormData();
    for (const [key, value] of Object.entries(data)) {
      formData.append(key, value);
    }
    for (const { name, dataUrl } of imageParams) {
      formData.append(`codbi-base64:${name}`, dataUrl);
    }

    getJQuery().ajax({
      url: `${this.baseUrl}plugin?name=CodBi_AICodBiAssistant`,
      type: "POST",
      headers: { "X-Action": "Run", "X-Model": modelId },
      data: formData,
      processData: false,
      contentType: false,
      dataType: "json",
      success: async (phase2Response: unknown) => {
        this.loading = false;
        if (chatOptions?.chatMode) {
          this.chatLoading = false;
        }
        const p2 = phase2Response as Record<string, unknown> | null;

        if (!p2 || typeof p2 !== "object") {
          this.failRun("Unexpected response from server.", chatOptions);
          return;
        }

        if ("error" in p2) {
          this.failRun(String(p2["error"]), chatOptions);
          return;
        }

        // The AI needs more information from the user — show the clarification popup and stop.
        // The popup collects the answers and re-runs phase 2 (multi-round) until the AI proceeds.
        // A real clarification REQUEST is an OBJECT carrying a "questions" array (or a legacy
        // single-question key). The successful LOCAL-element draft response ALSO carries a
        // "clarification" key — but as the answer-HISTORY ARRAY that is threaded to the commit for
        // the change log. An array must never open the popup, otherwise an answered name would
        // re-open an empty "asks no question" dialog and swallow the actual draft.
        const clarificationPayload = p2["clarification"];
        const isClarificationRequest =
          clarificationPayload != null &&
          typeof clarificationPayload === "object" &&
          !Array.isArray(clarificationPayload);
        if (isClarificationRequest) {
          const clar = clarificationPayload as Record<string, unknown>;
          const rawQuestions = Array.isArray(clar["questions"])
            ? (clar["questions"] as Array<Record<string, unknown>>)
            : [];
          this.openClarification(
            rawQuestions.map((q, i) => ({
              id: String(q["id"] ?? `q${i + 1}`),
              question: String(q["question"] ?? ""),
              options: Array.isArray(q["options"]) ? (q["options"] as string[]).map(String) : [],
              allowFreeText: q["allowFreeText"] !== false,
              multiSelect: q["multiSelect"] === true,
              ...(typeof q["codbiOption"] === "string" && String(q["codbiOption"]).trim()
                ? { codbiOption: String(q["codbiOption"]) }
                : {}),
            })),
          );
          return;
        }

        // LOCAL CodBi element (functionality / element placeholder / standard configuration).
        // A permission refusal or an unfixable draft is INFORMATIONAL — it is shown in the dialog and
        // never pops an alert that would abort the run.
        const localElementStatus = String(p2["status"] ?? "");
        if (localElementStatus === "codbi_element_denied" || localElementStatus === "codbi_element_invalid") {
          this.setError(String(p2["message"] ?? ""));
          return;
        }
        // A reviewable draft: review it and commit it deterministically (no second inference). The
        // form is NOT touched by this intent.
        if (localElementStatus === "codbi_element_draft") {
          this.onLocalElementDraft(p2, modelId, prompt);
          return;
        }

        // Sensitive CodBi elements (AI_Log_SensitiveElements) that were used by this inference.
        // The change log is opened automatically with them highlighted.
        //  - Form-only run: no page reload — the log is opened directly via the event below.
        //  - Workflow / both run: the designer reloads the page (to store the workflow). The
        //    sensitive elements are persisted to sessionStorage inside doReload() / the
        //    workflow-only reload path, immediately before window.location.reload(), so no
        //    intermediate async rendering (loadPersistJson / MultiSelect reconstruction) can consume
        //    them. After the reload the change-log component reopens the log with them highlighted.
        const sensitive = Array.isArray(p2["sensitiveElements"])
          ? (p2["sensitiveElements"] as string[]).filter((e) => typeof e === "string" && e.length > 0)
          : [];
        // Destructive SQL statements blocked by the backend sanitizer. When present, the change log
        // is auto-opened with an error icon (same popup mechanism as sensitive elements).
        const blockedSql = Array.isArray(p2["blockedSqlElements"])
          ? (p2["blockedSqlElements"] as string[]).filter((e) => typeof e === "string" && e.length > 0)
          : [];
        const hasWorkflowReload =
          typeof p2["workflowMessage"] === "string" && (p2["workflowMessage"] as string).length > 0;
        // Form-only run (no page reload) with sensitive elements: the change-log side panel is
        // unfolded (automatic popup) inside the form-only branch below, AFTER the form changes have
        // been applied and the assistant has been closed — otherwise the close would hide it.

        const hasFormJson = "formJson" in p2 && p2["formJson"] != null;
        const hasWorkflowMessage = "workflowMessage" in p2 && typeof p2["workflowMessage"] === "string";

        // Update the token counter from the backend's estimated token count for this run.
        // lastTokens accumulates (classification + form passes) so it reflects the whole Run,
        // while sessionTokens accumulates across runs for the page session.
        const tokens = typeof p2["tokens"] === "number" ? p2["tokens"] : 0;
        if (tokens > 0) {
          this.lastTokens += tokens;
          this.sessionTokens += tokens;
        }
        // Update the cost counter the same way (input+output tokens × configured price).
        const runCost = typeof p2["cost"] === "number" ? p2["cost"] : 0;
        if (runCost > 0) {
          this.lastCost += runCost;
          this.addSessionCost(String(p2["currency"] ?? ""), runCost);
        }
        if (typeof p2["currency"] === "string" && p2["currency"]) {
          this.lastCurrency = p2["currency"] as string;
        }

        // Form chat: if the prompt contained a question, open the chat popup with the AI's answer.
        // This runs for ALL branches — the popup stays open while the form changes are applied, or
        // the conversation is persisted and the popup re-opens after a workflow-triggered reload.
        const chatAnswer = typeof p2["chatAnswer"] === "string" ? (p2["chatAnswer"] as string) : null;
        // Structured statistics (e.g. the Matomo summary) embedded by the backend — attached to the
        // answer bubble so it is rendered as a chart.
        const matomoStats =
          p2["matomoStats"] != null && typeof p2["matomoStats"] === "object"
            ? (p2["matomoStats"] as Record<string, unknown>)
            : null;
        // FORMCYCLE version history report (form versions / workflow backups) embedded by the
        // backend — attached to the answer bubble so the versions, deltas and diagram are shown.
        const historyReport =
          p2["history"] != null && typeof p2["history"] === "object" ? (p2["history"] as HistoryReport) : null;
        // Composed external-recipient e-mail draft {to, subject, body} — when present the answer
        // bubble offers a Send button that sends it via the FORMCYCLE mail server.
        const chatMailDraft =
          p2["mailDraft"] != null && typeof p2["mailDraft"] === "object" ? (p2["mailDraft"] as ChatMailDraft) : null;
        const hasChat = chatAnswer !== null && chatAnswer.trim().length > 0;
        if (hasChat) {
          // A question typed into the FORM ASSISTANT prompt (non-chat mode) must appear as a user
          // bubble in the chat conversation, otherwise the answer seems to reply to the previous
          // chat message. In chat mode the user bubble was already pushed by sendChatMessage().
          if (!chatOptions?.chatMode) {
            const currentPrompt = (this.promptText ?? "").trim();
            const lastMsg = this.chatMessages[this.chatMessages.length - 1];
            if (currentPrompt && !(lastMsg && lastMsg.role === "user" && lastMsg.text === currentPrompt)) {
              this.chatMessages.push({ role: "user", text: currentPrompt });
            }
          }
          this.openChat(chatAnswer as string, matomoStats, historyReport, chatMailDraft);
        } else if (chatOptions?.chatMode) {
          // A pure instruction chat turn gets an acknowledgment bubble so the conversation stays
          // coherent (see chatAckText). This bubble is also persisted across workflow reloads.
          this.chatMessages.push({ role: "assistant", text: this.chatAckText() });
          this.persistChatSession();
          this.cdr.markForCheck();
        }

        // REFRESH THE DESIGNER CONFIG WHEN THIS RUN RAN A WORKFLOW PASS.
        // A workflow pass may CREATE new workflow states (e.g. the end state of an endpoint node that
        // a form element references in its "Available only if" / "Disabled if" property). The
        // designer's state list (config.statusList - see DefaultFD2StatusProvider.createStatusJSON:
        // entries {id,name} whose `id` IS the WorkflowState UUID) is fetched ONCE when the page
        // loads, i.e. BEFORE the state existed. The ViewStatusEditor resolves the element's
        // `viewstatus` / `readonly_viewstatus` UUIDs against that list, so a freshly created state is
        // not offered and the property shows NO state selected (and the value would be lost on the
        // next manual edit of that element).
        // Formcycle normally pushes the "fd2ReloadConfig" event (CmnConst.FormDesigner.PushEvent)
        // to the client when a state is added in the WORKFLOW designer; a state created by this
        // plugin through the entity/API layer does not trigger that push, so re-fetch the config
        // here. reloadConfig() refreshes states, user groups, templates and datasources and does not
        // touch the form model, so the AI form JSON applied below is unaffected.
        if (intent !== "form" && designer != null) {
          const dCfg = designer as unknown as Record<string, unknown>;
          if (typeof dCfg["reloadConfig"] === "function") {
            try {
              await (dCfg["reloadConfig"] as (showLoadingDialog?: boolean) => Promise<void>).call(designer, false);
            } catch {
              // Best effort - continue with the (possibly stale) configuration.
            }
          }
        }

        // Apply form changes if present
        if (hasFormJson) {
          try {
            const d = designer as unknown as Record<string, unknown>;
            // Embed standards into the form JSON before loading so FORMCYCLE parses
            // codbi-prop-standards as part of the form from the start, avoiding any
            // post-load patching race where formI18n gets overwritten before publish().
            const formJsonToLoad = p2["formJson"] as Record<string, unknown>;
            // Résumé context: diff the CURRENT (pre-apply) form against the AI result now, BEFORE
            // loadPersistJson replaces it. The diff is handed to the AI as the factual basis for its
            // post-run natural-language summary (the assistant bubble is emitted after publish).
            try {
              const rawPersist = designer.getPersist?.() as unknown;
              const wrapper = rawPersist as Record<string, unknown> | undefined;
              const parsedOld =
                wrapper != null && typeof wrapper["persist"] === "string"
                  ? (JSON.parse(wrapper["persist"] as string) as Record<string, unknown>)
                  : wrapper;
              const oldItems = (parsedOld?.["items"] as Array<Record<string, unknown>> | undefined) ?? [];
              const newItems = (formJsonToLoad["items"] as Array<Record<string, unknown>> | undefined) ?? [];
              this.pendingResumeContext = this.buildResumeContext(oldItems, newItems);
            } catch {
              this.pendingResumeContext = null;
            }
            if (typeof p2["standards"] === "string") {
              const lang: string = d["getFormEditLanguage"] ? (d["getFormEditLanguage"] as () => string)() : "default";
              const existingI18n =
                (formJsonToLoad["formI18n"] as Record<string, Record<string, unknown>> | undefined) ?? {};
              existingI18n[lang] = existingI18n[lang] ?? {};
              existingI18n[lang]["codbi-prop-standards"] = p2["standards"];
              formJsonToLoad["formI18n"] = existingI18n;
            }
            // Preserve the "CodBi" enable checkbox across the inference-driven form load.
            // Formcycle reads form properties (codbi-prop-enable) from formI18n[lang] for the
            // current edit language, but the AI's returned form JSON carries the value at the top
            // level. Copy it into formI18n[lang] so the checkbox stays checked after the load
            // (mirrors the codbi-prop-standards handling above).
            {
              const lang: string = d["getFormEditLanguage"] ? (d["getFormEditLanguage"] as () => string)() : "default";
              const existingI18n =
                (formJsonToLoad["formI18n"] as Record<string, Record<string, unknown>> | undefined) ?? {};
              existingI18n[lang] = existingI18n[lang] ?? {};
              let topEnable = formJsonToLoad["codbi-prop-enable"];
              // If the AI's returned form JSON does not carry codbi-prop-enable (models usually only
              // echo the form items), PRESERVE the currently enabled value instead of defaulting to
              // "0" — otherwise every inference-driven form load (which does not reload the page)
              // would uncheck the "CodBi" checkbox, making isCodBiEnabled() return false so that the
              // ALT+A hotkey stops opening the assistant.
              if (topEnable === undefined || topEnable === null) {
                const currentEnable =
                  typeof d["getFormPropertyValueForCurrentLang"] === "function"
                    ? (d["getFormPropertyValueForCurrentLang"] as (name: string) => unknown).call(
                        designer,
                        "codbi-prop-enable",
                      )
                    : undefined;
                topEnable = currentEnable === undefined || currentEnable === null ? "0" : currentEnable;
              }
              // Normalize to the canonical truthy "1" / falsy "0" so every downstream read
              // (enableValue below, isCodBiEnabled) sees the same value.
              topEnable = topEnable === "1" || topEnable === 1 || topEnable === true ? "1" : String(topEnable);
              existingI18n[lang]["codbi-prop-enable"] = topEnable;
              // Also write it to the top level so all subsequent reads in this handler see it.
              formJsonToLoad["codbi-prop-enable"] = topEnable;
              formJsonToLoad["formI18n"] = existingI18n;
            }
            if (typeof d["loadPersistJson"] === "function") {
              (d["loadPersistJson"] as (...args: unknown[]) => void).call(designer, formJsonToLoad);
            } else if (typeof d["loadPersist"] === "function") {
              (d["loadPersist"] as (...args: unknown[]) => void).call(
                designer,
                JSON.stringify(formJsonToLoad),
                "ai-form.json",
                false,
              );
            } else {
              throw new Error("Neither loadPersistJson nor loadPersist is available on the designer instance.");
            }
            // Notify the workflow UI that the form changed so its trigger button dropdown
            // refreshes immediately (same event the designer fires on manual property edits).
            Callbacks["persist-changed"].fire();
            // Patch the LIVE designer model so Formcycle reads the "CodBi" enable checkbox
            // correctly after the inference-driven form load. loadPersistJson drops the
            // top-level codbi-prop-enable from the live model; getFormPropertyValueForCurrentLang
            // reads the form property from there (and formI18n[lang]). Write BOTH locations and
            // also flip the visible CheckboxEditor input directly (it may already be rendered
            // unchecked).
            {
              const livePersist = designer.getPersist?.() as unknown as Record<string, unknown> | undefined;
              const liveLang = designer.getFormEditLanguage?.();
              const topEnable = formJsonToLoad["codbi-prop-enable"];
              const enableValue = topEnable === undefined || topEnable === null ? "0" : topEnable;
              if (livePersist != null) {
                livePersist["codbi-prop-enable"] = enableValue;
              }
              if (livePersist?.["formI18n"] != null && liveLang != null) {
                const liveI18n = livePersist["formI18n"] as Record<string, Record<string, unknown>>;
                liveI18n[liveLang] = liveI18n[liveLang] ?? {};
                liveI18n[liveLang]["codbi-prop-enable"] = enableValue;
              }
              setTimeout(() => {
                const cb = document.querySelector("#form-codbi-prop-enable-input") as HTMLInputElement | null;
                if (cb) {
                  const shouldCheck = enableValue === "1" || enableValue === 1 || enableValue === true;
                  if (cb.checked !== shouldCheck) {
                    cb.checked = shouldCheck;
                    cb.dispatchEvent(new Event("change", { bubbles: true }));
                  }
                }
              }, 400);
            }
            setTimeout(() => {
              const dg = getDesignerInstance();
              let readBack: unknown = "n/a";
              try {
                const api = (dg as unknown as Record<string, unknown> | null)?.["getFormPropertyValueForCurrentLang"];
                readBack =
                  typeof api === "function"
                    ? (api as (...args: unknown[]) => unknown).call(dg, "codbi-prop-enable")
                    : "no-api";
              } catch (err) {
                readBack = "err:" + String(err);
              }
              const lp = getDesignerInstance()?.getPersist?.() as unknown as Record<string, unknown> | undefined;
              const ll = getDesignerInstance()?.getFormEditLanguage?.();
              const liveI18n = (lp?.["formI18n"] as Record<string, Record<string, unknown>> | undefined)?.[
                String(ll ?? "default")
              ];
            }, 900);
            // Apply updated CodBi standard configurations if returned by the backend
            if (typeof p2["standards"] === "string") {
              const newStandards = p2["standards"] as string;
              const cpd = (window as any).CodbiPluginData as typeof window.CodbiPluginData | undefined;

              // ALWAYS patch formI18n directly first — this is the most reliable path because
              // getPersist() returns the live model object. Regardless of panel state or whether
              // setStandardsValue points to a stale instance, this ensures the value is serialised
              // when FORMCYCLE saves the form (publish / auto-save / Ctrl+S).
              {
                const persist = designer.getPersist?.();
                const lang = designer.getFormEditLanguage?.();
                if (persist?.formI18n != null && lang != null) {
                  (persist.formI18n[lang] as Record<string, unknown>) ??= {};
                  (persist.formI18n[lang] as Record<string, unknown>)["codbi-prop-standards"] = newStandards;
                }
              }

              if (typeof cpd?.setStandardsValue === "function") {
                // MultiSelect is live — also update its UI checkboxes immediately.
                cpd.setStandardsValue(newStandards);
              } else {
                // MultiSelect not yet instantiated — fire set-property as a best-effort signal
                // (may be ignored if FORMCYCLE's handler doesn't find a live editor).
                const jq = getJQuery();
                const fakeEditor = {
                  config: {
                    property: "codbi-prop-standards",
                    base: jq(),
                    id: "codbi-ai-standards-editor",
                    designer,
                  },
                  className: "MultiSelect",
                  property: "codbi-prop-standards",
                  getPropertyType: () => "form",
                  getPropertyRow: () => jq(),
                  getPanelBox: () => jq(),
                  getEditorPanel: () => jq(),
                  getElement: () => jq(),
                  getValue: () => newStandards,
                  setValue: (_v: unknown) => undefined,
                  setValueTo: (_v: unknown) => undefined,
                  hide: () => undefined,
                  show: () => undefined,
                } as any;
                Callbacks["set-property"].fire("codbi-prop-standards", newStandards, fakeEditor);
              }

              // Always record as pending so any upcoming reload (our doReload, FORMCYCLE's
              // publish-reload, or beforeunload) can restore the value via sessionStorage.
              // Use localStorage so the value survives the designer being closed and reopened.
              if (cpd) cpd.pendingStandards = newStandards;
              localStorage.setItem("codbi-pending-standards", newStandards);
              // Remember what AI set so the next run can detect user overrides.
              this.prevAiStandards = newStandards;
            }
          } catch (err) {
            this.setError(err instanceof Error ? err.message : "Failed to apply form changes.");
            return;
          }
        }

        if (hasFormJson && hasWorkflowMessage) {
          // Both: publish the form to the server so the new button is persisted, then reload.
          // This makes the workflow trigger immediately valid without any manual steps.
          // NOTE: designer.save() downloads a local file — designer.publish() saves to the server.
          // loadPersistJson() is synchronous but triggers async internal rendering; poll _isLoading
          // before calling publish() to avoid the "please wait until loading is finished" warning.
          // The backend reports a WORKFLOW NOTE ("The form was created, but no workflow automation
          // could be generated …") when the workflow step failed AFTER the form build of the same
          // run succeeded. Do not prefix that with "Workflow created:" and show it as an info toast,
          // so a partial result is never advertised as a full success.
          const wfMessage = String(p2["workflowMessage"]);
          const workflowStepFailed = /no workflow automation could be generated/i.test(wfMessage);
          this.resultText = workflowStepFailed
            ? `${wfMessage} Saving form and reloading designer\u2026`
            : `Workflow created: ${wfMessage} Saving form and reloading designer\u2026`;
          this.showToast(this.resultText, workflowStepFailed ? "info" : "success");
          // Keep the dialog busy (inputs/buttons disabled) until the reload happens, so the user
          // cannot click on it while the form is being saved/reloaded.
          this.loading = true;
          this.spinnerText = "Reloading designer\u2026";
          // Show the "the designer is going to reload" banner NOW — as soon as the run confirms a
          // reload is coming — so it covers the save/publish and the short delay before the actual
          // reload, instead of popping up at the very last instant. (Idempotent: revalidateWorkflowAndReload
          // calls it again right before reloading, which is a no-op when it is already visible.)
          AiAssistant.showReloadOverlay();
          const dSave = designer as unknown as Record<string, unknown>;
          // Capture the AI-computed standards value now, before anything can consume it.
          // We do NOT write sessionStorage here — an earlier write may be consumed by a
          // MultiSelect reconstruction that loadPersistJson's async rendering triggers.
          // Instead, write sessionStorage inside doReload(), right before window.location.reload().
          const standardsForReload = typeof p2["standards"] === "string" ? (p2["standards"] as string) : undefined;
          const doReload = (): void => {
            // Tell the user why the page is about to disappear (generated workflow → the designer has
            // to reload): darkened screen + centred CodBi banner with the localized loading message.
            AiAssistant.showReloadOverlay();
            // Write pending standards at the very last moment — after publish() completes and
            // immediately before the page unloads — so the value cannot be consumed by any
            // MultiSelect reconstruction that happened during async rendering.
            // Use localStorage so the value survives the designer being closed and reopened.
            if (typeof standardsForReload === "string") {
              localStorage.setItem("codbi-pending-standards", standardsForReload);
            }
            // Persist the sensitive elements (AI_Log_SensitiveElements) used by this run at the very
            // last moment as well, so they survive the reload and the change-log component reopens
            // with them highlighted after the page reload. localStorage (same as the standards
            // value) so it survives any reload/navigation.
            if (sensitive.length > 0) {
              localStorage.setItem("codbi-log-sensitive-elements", JSON.stringify(sensitive));
            }
            if (blockedSql.length > 0) {
              localStorage.setItem(AiAssistant.BLOCKED_SQL_STORAGE_KEY, JSON.stringify(blockedSql));
            }
            // Persist the chat conversation so the chat popup re-opens after the reload, and mark
            // that a workflow-touching reload happens so the next page load loads the workflow tab
            // iframe again (see scheduleWorkflowRefreshIfPending).
            this.markWorkflowReloadPending();
            this.persistPendingChat();
            this.revalidateWorkflowAndReload();
          };
          const waitUntilReady = (): Promise<void> =>
            new Promise<void>((resolve) => {
              const maxWait = 10_000;
              const start = Date.now();
              const poll = (): void => {
                if (!dSave["_isLoading"] || Date.now() - start >= maxWait) {
                  resolve();
                } else {
                  setTimeout(poll, 100);
                }
              };
              poll();
            });
          if (typeof dSave["publish"] === "function") {
            waitUntilReady()
              .then(() => {
                // loadPersistJson triggers async internal rendering that can reset formI18n
                // after our synchronous patch above. By the time waitUntilReady() resolves
                // (_isLoading is false), rendering is done and the model is stable — so we
                // re-apply the formI18n patch HERE, right before publish(), to ensure it is
                // actually serialised to the server.
                if (typeof p2["standards"] === "string") {
                  const stdVal = p2["standards"] as string;
                  const lang2 = designer.getFormEditLanguage?.() ?? "default";
                  // Patch 1: update the live formI18n object (for publish() implementations
                  // that read from the live model rather than the cached persist string).
                  const persist2 = designer.getPersist?.() as unknown as Record<string, unknown> | undefined;
                  if (persist2?.["formI18n"] != null) {
                    const i18n = persist2["formI18n"] as Record<string, Record<string, unknown>>;
                    i18n[lang2] = i18n[lang2] ?? {};
                    i18n[lang2]["codbi-prop-standards"] = stdVal;
                  }
                  // Patch 2: update persist.persist (the cached serialised JSON string).
                  // publish() reads directly from this string when serialising the form to
                  // the server — patching the live formI18n object alone is not enough.
                  if (persist2 != null && typeof persist2["persist"] === "string") {
                    try {
                      const parsed = JSON.parse(persist2["persist"] as string) as Record<string, unknown>;
                      const pI18n = (parsed["formI18n"] as Record<string, Record<string, unknown>> | undefined) ?? {};
                      pI18n[lang2] = pI18n[lang2] ?? {};
                      pI18n[lang2]["codbi-prop-standards"] = stdVal;
                      parsed["formI18n"] = pI18n;
                      persist2["persist"] = JSON.stringify(parsed);
                    } catch {
                      // Ignore parse errors — fall back to the live-object patch above.
                    }
                  }
                  // Patch 3: push the value through the live editor so FORMCYCLE's
                  // set-property handler also updates its internal state (updates checkboxes
                  // + fires Callbacks so any debounced serialisation also picks up fullCSV).
                  const cpd2 = (window as any).CodbiPluginData as typeof window.CodbiPluginData | undefined;
                  if (typeof cpd2?.setStandardsValue === "function") {
                    cpd2.setStandardsValue(stdVal);
                  }
                }
                return (dSave["publish"] as () => Promise<void>).call(designer);
              })
              // Delay the reload (same as the workflow-only branch) so the workflow editor has
              // finished refreshing its model from the server. Reloading immediately after
              // publish() could otherwise leave the workflow paths of the previous version on
              // screen until a second manual reload.
              .then(() => setTimeout(doReload, 1500))
              .catch(() => setTimeout(doReload, 1500));
          } else {
            setTimeout(doReload, 2000);
          }
        } else if (hasWorkflowMessage) {
          // Workflow only: show message and reload. Persist the sensitive elements used by this run
          // right before the reload so the change-log component reopens with them highlighted.
          this.resultText = `${String(p2["workflowMessage"])} Reloading designer\u2026`;
          this.showToast(this.resultText, "success");
          // Keep the dialog busy (inputs/buttons disabled) until the reload happens.
          this.loading = true;
          this.spinnerText = "Reloading designer\u2026";
          // Show the "the designer is going to reload" banner NOW — as soon as the run confirms a
          // reload — instead of only at the final reload instant (idempotent, see "both" branch).
          AiAssistant.showReloadOverlay();
          setTimeout(() => {
            if (sensitive.length > 0) {
              localStorage.setItem("codbi-log-sensitive-elements", JSON.stringify(sensitive));
            }
            if (blockedSql.length > 0) {
              localStorage.setItem(AiAssistant.BLOCKED_SQL_STORAGE_KEY, JSON.stringify(blockedSql));
            }
            // Persist the chat conversation so the chat popup re-opens after the reload, and mark
            // that a workflow-touching reload happens so the next page load performs the automatic
            // follow-up reload (see scheduleWorkflowRefreshIfPending).
            this.markWorkflowReloadPending();
            this.persistPendingChat();
            this.revalidateWorkflowAndReload();
          }, 1500);
        } else if (hasFormJson) {
          // Form only: wait for async rendering to complete (same as "both"), then patch
          // everything exactly as the "both" flow does to ensure standards stick, and PUBLISH the
          // form to the server so the AI-generated widgets are persisted even when no workflow is
          // generated (previously the widgets only lived in the browser until a manual save).
          // NOTE: designer.save() downloads a local file — designer.publish() saves to the server.
          const dSave = designer as unknown as Record<string, unknown>;
          const doPatch = (): void => {
            if (typeof p2["standards"] === "string") {
              const stdVal = p2["standards"] as string;
              const lang2 = designer.getFormEditLanguage?.() ?? "default";
              // Patch 1: update the live formI18n object
              const persist2 = designer.getPersist?.() as unknown as Record<string, unknown> | undefined;
              if (persist2?.["formI18n"] != null) {
                const i18n = persist2["formI18n"] as Record<string, Record<string, unknown>>;
                i18n[lang2] = i18n[lang2] ?? {};
                i18n[lang2]["codbi-prop-standards"] = stdVal;
              }
              // Patch 2: update persist.persist (the cached serialised JSON string)
              if (persist2 != null && typeof persist2["persist"] === "string") {
                try {
                  const parsed = JSON.parse(persist2["persist"] as string) as Record<string, unknown>;
                  const pI18n = (parsed["formI18n"] as Record<string, Record<string, unknown>> | undefined) ?? {};
                  pI18n[lang2] = pI18n[lang2] ?? {};
                  pI18n[lang2]["codbi-prop-standards"] = stdVal;
                  parsed["formI18n"] = pI18n;
                  persist2["persist"] = JSON.stringify(parsed);
                } catch {
                  // Ignore parse errors
                }
              }
              // Patch 3: update the live checkboxes via the editor API
              const cpd2 = (window as any).CodbiPluginData as typeof window.CodbiPluginData | undefined;
              if (typeof cpd2?.setStandardsValue === "function") {
                cpd2.setStandardsValue(stdVal);
              }
            }
            // AUTO-SAVE: publish the form to the server exactly like the "both" flow does before its
            // reload, so the generated widgets survive a page reload without a manual save. publish()
            // reads the serialised persist (which was patched above) and returns a promise; the
            // dialog is closed only after the save completes so the state is not torn down mid-save.
            const afterSave = (): void => {
              this.close(); //this.visible = false;
              this.cdr.markForCheck();
              // Form-only flow has no page reload, so PrimeNG's modal mask would otherwise linger and
              // keep the background darkened. close() already hides the mask via display:none (the
              // dialog is kept mounted), so only strip a mask that is genuinely orphaned — removing a
              // mounted mask would destroy the dialog and force a slow fresh recreate on the next open.
              setTimeout(() => {
                if (!document.querySelector(`.${AiAssistant.DIALOG_STYLE_CLASS}`)) {
                  this.removeOverlayMask(".cb-ai-assistant-mask");
                }
              }, 0);
              // Automatic popup: after the form changes are applied (assistant closed), unfold the
              // change-log side panel again if the last inference used sensitive elements that are not
              // marked as checked yet, or generated destructive SQL that was blocked. openLog
              // re-opens the dialog, so it stays visible with the log.
              if (blockedSql.length > 0) {
                try {
                  localStorage.setItem(AiAssistant.BLOCKED_SQL_STORAGE_KEY, JSON.stringify(blockedSql));
                } catch {
                  // ignore storage errors
                }
              }
              if (sensitive.length > 0 || blockedSql.length > 0) {
                this.openLog(sensitive);
              }
              // RÉSUMÉ: after the form changes are applied and the assistant closes, ask the AI to
              // explain what it just did and show the answer in the chat popup (only for a normal
              // prompt run — never for a chat turn, which would recurse).
              this.generateResume(chatOptions?.chatMode === true);
            };
            if (typeof dSave["publish"] === "function") {
              (dSave["publish"] as () => Promise<void>).call(designer).then(afterSave).catch(afterSave);
            } else {
              // Older designer without a publish() API — nothing to persist automatically.
              afterSave();
            }
          };
          const waitUntilReady = (): Promise<void> =>
            new Promise<void>((resolve) => {
              const maxWait = 10_000;
              const start = Date.now();
              const poll = (): void => {
                if (!dSave["_isLoading"] || Date.now() - start >= maxWait) {
                  resolve();
                } else {
                  setTimeout(poll, 100);
                }
              };
              poll();
            });
          waitUntilReady().then(doPatch).catch(doPatch);
        } else if (hasChat) {
          // Answer-only run: close the main assistant dialog so the chat popup with the answer is
          // clearly visible and becomes the focus (the popup was opened above).
          this.close(); //this.visible = false;
          // close() already hides the mask via display:none (dialog kept mounted); only strip a mask
          // that is genuinely orphaned so a later reopen stays a fast CSS flip.
          setTimeout(() => {
            if (!document.querySelector(`.${AiAssistant.DIALOG_STYLE_CLASS}`)) {
              this.removeOverlayMask(".cb-ai-assistant-mask");
            }
          }, 0);
        } else {
          this.setError("Unexpected response format.");
        }
        this.cdr.markForCheck();
      },
      error: (xhr: unknown) => {
        const jq = xhr as { responseJSON?: { error?: string }; statusText?: string };
        const msg = jq.responseJSON?.error ?? jq.statusText ?? "Request failed.";
        if (chatOptions?.chatMode) {
          this.chatLoading = false;
          this.chatMessages.push({ role: "assistant", text: `! ${msg}` });
          this.cdr.markForCheck();
          return;
        }
        this.setError(msg);
      },
    });
  }

  private extractFormElements(items: Array<Record<string, unknown>>): FormElement[] {
    const containerClasses = new Set(["XPage", "XFieldSet", "XContainer", "XHeader", "XFooter"]);
    const interactiveClasses = new Set([
      "XTextField",
      "XTextArea",
      "XUpload",
      "XSelect",
      "XCheckbox",
      "XButtonList",
      "XSignature",
      "XAppointment",
    ]);
    const stripHtml = (raw: string): string =>
      raw
        .replace(/<[^>]*>/g, "")
        .replace(/\s+/g, " ")
        .trim();

    return items.flatMap((item) => {
      const className = String(item["className"] ?? "");
      const props = (item["properties"] ?? {}) as Record<string, unknown>;

      if (containerClasses.has(className)) {
        const nested = props["elements"];
        return Array.isArray(nested) ? this.extractFormElements(nested as Array<Record<string, unknown>>) : [];
      }

      if (!interactiveClasses.has(className)) {
        return [];
      }

      if (className === "XButtonList") {
        const buttons = props["buttons"];
        if (!Array.isArray(buttons) || buttons.length === 0) {
          return [];
        }
        return buttons
          .map((btn: unknown) => {
            const b = (btn ?? {}) as Record<string, unknown>;
            const technicalId = String(b["name"] ?? "");
            if (!technicalId) {
              return null;
            }
            const action = (b["action"] ?? {}) as Record<string, unknown>;
            const el: FormElement = { technicalId, type: "BUTTON" };
            const displayText = stripHtml(String(b["value"] ?? ""));
            if (displayText) el.displayText = displayText;
            const actionPage = String(action["page"] ?? "");
            if (actionPage) el.actionPage = actionPage;
            return el;
          })
          .filter(Boolean) as FormElement[];
      }

      const technicalId = String(props["name"] ?? "");
      if (!technicalId) {
        return [];
      }
      const el: FormElement = { technicalId, type: className };
      const label = stripHtml(String(props["label"] ?? ""));
      if (label) el.displayText = label;
      if (props["required"] === "1") el.required = true;
      const placeholder = stripHtml(String(props["placeholder"] ?? ""));
      if (placeholder) el.placeholder = placeholder;
      if (className === "XSelect") {
        const options = props["options"];
        if (Array.isArray(options) && options.length > 0) {
          const mapped = options
            .map((opt: unknown) => {
              const o = (opt ?? {}) as Record<string, unknown>;
              return {
                text: stripHtml(String(o["text"] ?? "")),
                value: String(o["value"] ?? ""),
              };
            })
            .filter((o) => o.text || o.value);
          if (mapped.length > 0) el.options = mapped;
        }
      }
      return [el];
    });
  }

  private setError(message: string): void {
    this.loading = false;
    this.errorText = message;
    this.showToast(message);
    this.cdr.markForCheck();
  }

  /** Shows a persistent toast (top-right, stays until the user dismisses it via X). */
  private showToast(message: string, severity: "error" | "success" | "info" = "error"): void {
    this.toastMessage = message;
    this.toastSeverity = severity;
    this.copiedToast = false;
    this.cdr.markForCheck();
  }

  /**
   * Copies the CURRENT toast text to the clipboard.
   *
   * Error/diagnostic toasts are the messages users forward to support ("Workflow creation failed:
   * …"), and a toast is a transient overlay — without a copy button the text had to be retyped from
   * the screen. Mirrors [copyChatMessage]: the async Clipboard API with a legacy `execCommand`
   * fallback, plus a short "copied" state on the button.
   */
  copyToast(): void {
    const text = this.toastMessage;
    if (!text) return;
    const done = (): void => {
      this.copiedToast = true;
      this.cdr.markForCheck();
      setTimeout(() => {
        this.copiedToast = false;
        this.cdr.markForCheck();
      }, 1600);
    };
    const fallback = (): void => {
      try {
        const ta = document.createElement("textarea");
        ta.value = text;
        ta.style.position = "fixed";
        ta.style.opacity = "0";
        document.body.appendChild(ta);
        ta.select();
        document.execCommand("copy");
        document.body.removeChild(ta);
        done();
      } catch {
        window.prompt("Copy message", text);
      }
    };
    if (navigator.clipboard && typeof navigator.clipboard.writeText === "function") {
      navigator.clipboard.writeText(text).then(done).catch(fallback);
    } else {
      fallback();
    }
  }

  /** PrimeNG icon shown on the toast, depending on its severity. */
  get toastIconClass(): string {
    switch (this.toastSeverity) {
      case "success":
        return "pi pi-check-circle";
      case "info":
        return "pi pi-info-circle";
      default:
        return "pi pi-exclamation-triangle";
    }
  }

  /** Dismisses the error toast (X button). */
  dismissToast(): void {
    this.toastMessage = null;
    this.cdr.markForCheck();
  }

  /** Defensively removes any leftover PrimeNG overlay mask (keeps the background from staying dark). */
  private removeOverlayMask(selector: string): void {
    document.querySelectorAll<HTMLElement>(selector).forEach((el) => el.remove());
  }
  // #endregion Run
}
