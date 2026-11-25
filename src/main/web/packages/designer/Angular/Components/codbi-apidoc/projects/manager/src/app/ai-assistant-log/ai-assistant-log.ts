// #region Imports
import {
  ChangeDetectionStrategy,
  ChangeDetectorRef,
  Component,
  EventEmitter,
  Input,
  Output,
  ViewEncapsulation,
} from "@angular/core";
import type { OnDestroy, OnInit } from "@angular/core";
import { CommonModule } from "@angular/common";
import { FormsModule } from "@angular/forms";
import { Button } from "primeng/button";
import { Dialog } from "primeng/dialog";
import { Message } from "primeng/message";
import { ProgressSpinner } from "primeng/progressspinner";
import { TranslocoPipe } from "@ngneat/transloco";
import { getJQuery } from "@de-xima/fc-form-designer";
import { getCurrentFormKey } from "../ai-assistant/form-key";
import { applyDialogPosition, enableDialogDrag } from "../dialog-position";
import { markdownToHtml } from "../ai-assistant/markdown";
import { LogTreeNode } from "./log-tree-node";
import type { LogNode } from "./log-tree-node";
// chart.js is imported as the auto-registered bundle ("chart.js/auto") so all chart types and
// controllers are available without manual registration; it is bundled into cb-manager.js.
import Chart from "chart.js/auto";
import type { ChartConfiguration } from "chart.js";
// #endregion Imports

/**
 * Angular component that renders the change-log treeview (every AI assistant inference recorded in
 * the `codbi_ai_assistant_log` database table) as an inline panel.
 *
 * It is embedded inside the AI assistant dialog (see `AiAssistant`), where it unfolds to the right
 * of the regular assistant content. It is also registered as the `cb-ai-assistant-log` custom
 * element by main.ts for backward compatibility and still listens for the
 * `codbi:ai-assistant-log:open` custom event; when the panel is shown it emits the `opened` output
 * so the embedding dialog can make sure it is visible.
 *
 * By default the panel shows only the entries of the form that is currently being edited in the
 * designer: the current form's technical name/key is resolved via [getCurrentFormKey] and sent as
 * the `X-Form-Key` header, and the backend filters the records accordingly. Users listed in
 * `APIDoc_UsersAllowedToSYNC` additionally get a cross-form selector next to the Export button that
 * lists every form with a change log (deleted forms included and flagged); picking another form
 * loads exactly that form's entries.
 *
 * Tree layout per inference (top level = date + time of the inference):
 * - **Prompt**: unfold to see the complete prompt text that produced the inference.
 * - **Form**: `Widgets created` / `Widgets removed`, then `Classes set` and `Attributes set`.
 *   Every widget unfolds into a `Classes` node (all CSS classes), a `Config` node (the regular
 *   formcycle attributes the AI generated) and an `Attributes` node. The Attributes node contains
 *   one node per CodBi functionality (`data-cb-func`); unfolding a functionality node reveals the
 *   `data-cb-*` parameters used by it (a parameter shared by several functionalities is listed
 *   under each of them).
 * - **Workflow**: one node per created workflow element; unfolding a node reveals the parameters
 *   defined for it.
 * - **Inference trips**: one node per AI call of the run (phase, model, input/output tokens, cost),
 *   so the run's total token count is attributable (e.g. 2 clarification rounds + pass-1 + pass-2)
 *   instead of being a single opaque number.
 */

/**
 * Module-level cache of the change-log entries for the currently edited form, shared across
 * `AiAssistantLog` component re-creations (the change-log panel is destroyed and re-created every
 * time the assistant dialog reopens, and ngOnInit reloads from the DB each time). Reusing this
 * cache means a reopen shows the log instantly without the "Loading change log…" delay or the DB
 * round-trip. Invalidate by clearing and re-loading on the manual Refresh action.
 */
/** One selectable form of the cross-form selector (only shown to users allowed to sync). */
export interface LogFormOption {
  /** Technical form key used as the `X-Form-Key` of the log request. */
  key: string;
  /** Resolved display title of the form (falls back to the key when it no longer exists). */
  name: string;
  /** True when the form no longer exists (deleted meanwhile) — still selectable. */
  deleted: boolean;
  /** True for the form currently open in the designer. */
  current: boolean;
}

/**
 * The token/cost summary of ONE change-log view.
 *
 * The log has two views (`showApiDocLogs`): the edited FORM's inferences and the API-DOC inferences
 * (local CodBi element definitions). They are different scopes — a local element is
 * installation-wide catalogue data — so each view carries its own totals.
 */
interface LogViewTotals {
  tokensIn: number;
  tokensOut: number;
  cost: Map<string, number>;
}

let logEntriesCache: {
  formKey: string;
  raw: Array<Record<string, unknown>>;
  /** Page-independent totals of the FORM view (backend `totals`). */
  formTotals?: LogViewTotals;
  /** Page-independent totals of the API-DOC view (backend `totalsLocalElement`). */
  apiDocTotals?: LogViewTotals;
  /** Overall number of recorded inferences for the cached form (from the backend `total`). */
  total?: number;
  /** Whether the cached form still has older entries to load (backend `hasMore`). */
  hasMore?: boolean;
  forms?: LogFormOption[];
  isSyncUser?: boolean;
} | null = null;

@Component({
  selector: "cb-ai-assistant-log",
  standalone: true,
  imports: [CommonModule, Button, Dialog, ProgressSpinner, Message, LogTreeNode, TranslocoPipe, FormsModule],
  templateUrl: "./ai-assistant-log.html",
  styleUrl: "./ai-assistant-log.scss",
  encapsulation: ViewEncapsulation.None,
  changeDetection: ChangeDetectionStrategy.OnPush,
})
export class AiAssistantLog implements OnInit, OnDestroy {
  private readonly baseUrl = `${window.location.href.split("/").slice(0, 4).join("/")}/`;
  /** CodBi logo used in the full-prompt viewer header (same resource as the other CodBi dialogs). */
  readonly codbiLogoUrl =
    `${this.baseUrl}plugin?name=Resource&Path=/com/github/xima_formcycle_entwicklerkreis/fc/plugin/codbi/Symbol_CodBi.svg`;

  /**
   * Drops the module-level entry cache, so the next [load] really queries the database.
   *
   * The cache exists to make re-opening the panel instant, but a LOCAL API-DOC COMMIT changes what
   * the log must show (a new `codbi-local-element` entry appears) — and a cached list would keep
   * hiding it for the rest of the page session (reported: "the assistant created a local
   * functionality … but there is no entry for that process in the change log").
   */
  static invalidateCache(): void {
    logEntriesCache = null;
  }
  /** Prompt text of the full-prompt viewer popup — `null` while the popup is closed. */
  activePrompt: string | null = null;
  /** The chat-reply node currently shown in the draggable Markdown/chart viewer — `null` when closed. */
  activeChatReply: LogNode | null = null;
  /** Incremented to give each chat-reply viewer chart canvas a unique id. */
  private viewerChartSeq = 0;
  /** Live Chart.js instances of the chat-reply viewer, keyed by their canvas id. */
  private readonly viewerCharts = new Map<string, Chart>();
  /** Drag cleanup function for the chat-reply viewer popup. */
  private chatViewerDragCleanup: (() => void) | null = null;
  /** Remembered screen position of the chat-reply viewer (draggable popup). */
  private chatViewerPosition: { left: number; top: number } | null = null;
  /** True for a short moment after the viewer's reply was copied. */
  viewerCopied = false;
  private viewerCopyTimer: number | null = null;
  /** The plain Markdown text of the reply currently shown in the viewer. */
  viewText = "";
  /** The structured statistics of the reply currently shown in the viewer (charts). */
  viewStats: Record<string, unknown> | null = null;

  loading = false;
  errorText: string | null = null;
  logs: LogNode[] = [];
  /** The raw log entries as returned by the backend (used for the JSON export). */
  private rawEntries: Array<Record<string, unknown>> = [];
  /** Free-text filter applied to the log entries (prompt / model / widget names). */
  searchText = "";
  /**
   * Names of CodBi elements (from `AI_Log_SensitiveElements`) that were used by the last inference
   * and should be highlighted with a lightning icon. Temporary — cleared when the dialog closes.
   */
  highlightElements: string[] = [];
  /**
   * The currently configured sensitive elements (`AI_Log_SensitiveElements`), returned by the
   * backend with every log load. Every node whose label/value matches one of these is marked with an
   * **always-on red border** (persistent, in contrast to the transient [highlightElements] bolt).
   */
  sensitiveElements: string[] = [];
  /**
   * Stable node ids whose sensitive-marking checkbox the user has ticked. Such nodes are no longer
   * marked on any load (until unticked). Persists for the current page session — it is only reset
   * when the page reloads (which re-creates this component), so checked nodes stay checked while the
   * log is reopened within the same designer session.
   */
  private acknowledgedSensitive = new Set<string>();
  /** Login name of the user viewing the log (returned by the backend) — used to attribute a check. */
  currentUser = "";
  /** Per (entry, element) check details (user + timestamp) for rendering the "checked by" badge. */
  private readonly sensitiveCheckInfo = new Map<string, { username: string; checkedAt: string }>();
  /** Session-storage key used to survive a page reload (e.g. after a workflow is created). */
  private static readonly HIGHLIGHT_STORAGE_KEY = "codbi-log-sensitive-elements";
  /** Storage key used by the assistant to request revealing blocked SQL nodes after a reload. */
  private static readonly BLOCKED_STORAGE_KEY = "codbi-log-blocked-sql";
  /** Storage key holding the newest log entry that was already auto-surfaced (shared with the
   *  assistant: once surfaced, a closed log is not popped open again on reload). */
  private static readonly SURFACED_ENTRY_KEY = "codbi-log-surfaced-entry";
  expandedAll = false;
  /** When true, the next tree build expands (reveals) blocked SQL nodes. Set by open(). */
  private revealBlockedSql = false;
  /** How often an empty load result has been retried (see load). */
  private emptyLoadRetries = 0;
  /** Technical name/key of the form currently open in the designer. */
  currentFormKey = "";
  /**
   * Technical name/key of the form whose change log is currently DISPLAYED. Equals
   * [currentFormKey] unless the user (allowed to sync) picked a foreign form in the cross-form
   * selector.
   */
  selectedFormKey = "";
  /** Whether the current user may sync the API-Documentation (shows the cross-form selector). */
  isSyncUser = false;
  /**
   * All forms that have a change log, for the cross-form selector — the current form first, then
   * existing forms alphabetically, then forms that were deleted meanwhile (flagged `deleted`).
   */
  formOptions: LogFormOption[] = [];
  /** Last known selector option of the designer's CURRENT form, kept so it stays listed even when
   *  the backend returns the list for a FOREIGN form (that list omits the current form when it has
   *  no log entries of its own). */
  private knownCurrentOption: LogFormOption | null = null;
  /** Totals of the FORM view (the edited form's inferences). */
  private formTotals: LogViewTotals = { tokensIn: 0, tokensOut: 0, cost: new Map<string, number>() };
  /** Totals of the API-DOC view (local CodBi element inferences). */
  private apiDocTotals: LogViewTotals = { tokensIn: 0, tokensOut: 0, cost: new Map<string, number>() };
  /** Total tokens used by the inferences of the ACTIVE view (input / output / total). */
  totalTokensIn = 0;
  totalTokensOut = 0;
  totalTokens = 0;
  /**
   * Overall number of recorded AI inferences for the displayed form (backend `total`). Independent
   * of the loaded page: the caption uses it so it shows the TRUE inference count even though an
   * infinite-scroll page only holds [pageSize] entries.
   */
  totalInferences = 0;
  /** Whether the displayed form still has older entries that can be loaded via infinite scroll. */
  hasMoreInferences = false;
  /** Page size used by the change log's infinite scroll (matches the backend default / cap). */
  private readonly pageSize = 200;
  /** True while a "load older" request for the next page is in flight. */
  loadingOlder = false;
  /** Distance (px) from the bottom of the scroll container that triggers loading the next page. */
  private static readonly SCROLL_THRESHOLD = 120;
  /** Total estimated cost of all recorded inferences of the current form, per currency (models may be priced differently). */
  costByCurrency = new Map<string, number>();
  /**
   * Emitted whenever the change log is opened (either via [open], the `codbi:ai-assistant-log:open`
   * custom event, or the parent dialog's "Change log" toggle). The embedding dialog listens to this
   * to make sure it is visible and the log panel is unfolded (automatic popup for sensitive elements).
   */
  @Output() opened = new EventEmitter<void>();
  /** Emitted when the user folds the log panel via its close button. */
  @Output() closed = new EventEmitter<void>();
  /** Emitted after every change-log (re)load — the initial load, a reopen and the manual Refresh.
   *  The embedding dialog listens to re-assert its maximized state: PrimeNG can drop the dialog's
   *  `p-dialog-maximized` class when the log content re-renders, which would shrink the dialog back
   *  to its non-fullscreen size. */
  @Output() refreshed = new EventEmitter<void>();
  /** True while the assistant run is in flight. Forwarded to the tree nodes so their per-entry
   *  "apply this entry again" buttons are disabled, preventing a second run from being started. */
  @Input() applyAgainBusy = false;
  /** Emitted with a change-log entry's raw backend record when the user requests re-running that
   *  entry's request against the CURRENT form. Handled by the embedding assistant dialog
   *  (AiAssistant), which owns the run/apply state; this panel only forwards the intent. */
  @Output() applyAgain = new EventEmitter<Record<string, unknown>>();

  private readonly openHandler = (event: Event): void => {
    const detail = (event as CustomEvent<{ elements?: string[] } | undefined>).detail;
    this.open(detail?.elements ?? []);
  };

  private readonly cdr: ChangeDetectorRef;

  constructor(cdr: ChangeDetectorRef) {
    this.cdr = cdr;
  }

  /**
   * Console marker of the change-log build. A stale CACHED manager bundle silently keeps the old
   * behaviour (e.g. a sensitive check that is never persisted, with no server request at all) while
   * the server already runs the new plugin jar. Logging a marker makes "which bundle does the browser
   * execute?" answerable in one glance of the browser console.
   */
  private readonly buildMarker = "codbi-change-log 2026-11-15 sensitive-check-persist v4";

  // #region Lifecycle
  ngOnInit(): void {
    console.info("[[ CodBi ] change-log build:", this.buildMarker);
    // The panel is embedded in the assistant dialog and only rendered while unfolded, so this
    // component is created on every open. Load the entries right away so the change log is never
    // empty on first display — even if the parent's open() call is delayed. load() also retries an
    // empty result, so a transient wrong-scoped fetch does not leave the panel blank.
    document.addEventListener("codbi:ai-assistant-log:open", this.openHandler);
    this.load();
  }

  ngOnDestroy(): void {
    document.removeEventListener("codbi:ai-assistant-log:open", this.openHandler);
    this.chatViewerDragCleanup?.();
    this.chatViewerDragCleanup = null;
    this.viewerCharts.forEach((c) => c.destroy());
    this.viewerCharts.clear();
  }
  // #endregion Lifecycle

  // #region Open / close / load
  /** Opens the full-prompt viewer popup for the given prompt text and centers it in the viewport.
   *  The popup is rendered once at the top level of this component (not inside the recursive tree
   *  node) and appended to <body>, so it behaves like the chat/clarification popups: centered,
   *  above the Formcycle designer, never offset relative to the scrollable list container. */
  onPromptOpen(value: string): void {
    this.activePrompt = value || null;
    this.cdr.markForCheck();
    if (this.activePrompt === null) return;
    this.centerPromptDialog(0);
  }

  /** Centers the full-prompt viewer popup. Retries until PrimeNG has rendered the dialog (Angular
   *  change detection is asynchronous, so the element may not exist yet on the first try). PrimeNG's
   *  own centering is thrown off by the Formcycle designer's zoom transform, which would push a
   *  position:fixed dialog off its spot — the shared dialog-position helper pins position:fixed
   *  left/top, neutralizes the transform and re-clamps the final laid-out dialog into the viewport,
   *  the same mechanism the chat popup uses. */
  private centerPromptDialog(attempt = 0): void {
    const styleClass = "cb-log-prompt-dialog";
    const el = document.querySelector(`.${styleClass}`) as HTMLElement | null;
    if (!el || el.getBoundingClientRect().width === 0) {
      if (attempt < 30) setTimeout(() => this.centerPromptDialog(attempt + 1), 80);
      return;
    }
    el.style.zIndex = "2147483000";
    const mask = document.querySelector(".cb-log-prompt-mask") as HTMLElement | null;
    if (mask) mask.style.zIndex = "2147482000";
    const width = Math.min(720, Math.max(0, window.innerWidth - 16));
    const height = Math.min(Math.round(window.innerHeight * 0.7), Math.max(0, window.innerHeight - 16));
    applyDialogPosition(styleClass, {
      left: Math.round((window.innerWidth - width) / 2),
      top: Math.round((window.innerHeight - height) / 2),
      width,
      height,
    });
  }

  /** Closes the full-prompt viewer popup when the user dismisses it. */
  onPromptDialogVisibleChange(visible: boolean): void {
    if (!visible) this.activePrompt = null;
    this.cdr.markForCheck();
  }

  /** Opens the draggable chat-reply viewer for the given reply node (Markdown + charts + copy). */
  onChatReplyOpen(node: LogNode): void {
    this.viewText = node.chatReplyText ?? node.value ?? "";
    this.viewStats = node.chatStats ?? null;
    this.activeChatReply = node;
    this.viewerCopied = false;
    // Register the viewer as draggable/snappable (drag via the header, resizable), like the chat /
    // prompt-assistant popups, and restore its last remembered position once it has rendered.
    this.chatViewerDragCleanup?.();
    this.chatViewerDragCleanup = enableDialogDrag(
      "cb-log-reply-dialog",
      "codbi-dialog-log-reply-position",
      (p) => (this.chatViewerPosition = p),
    );
    this.cdr.markForCheck();
    setTimeout(() => applyDialogPosition("cb-log-reply-dialog", this.chatViewerPosition), 0);
    // Create the Chart.js instances once the dialog (and its canvases) has rendered.
    this.renderChatViewerCharts();
  }

  /** Closes the chat-reply viewer and destroys its charts + drag handler. */
  onChatReplyVisibleChange(visible: boolean): void {
    if (!visible) {
      this.activeChatReply = null;
      this.chatViewerDragCleanup?.();
      this.chatViewerDragCleanup = null;
      this.viewerCharts.forEach((c) => c.destroy());
      this.viewerCharts.clear();
    }
    this.cdr.markForCheck();
  }

  /** Renders the current chat-reply viewer's text as safe Markdown HTML. */
  viewerMarkdown(): string {
    return markdownToHtml(this.viewText);
  }

  /** Canvas id of one chat-reply viewer chart (matched by [renderChatViewerCharts]). */
  replyChartCanvasId(kind: "forms" | "fields" | "trend" | "day"): string {
    const token = this.activeChatReply?.chatViewerToken ?? "cb-log-viewer";
    return `${token}-${kind}`;
  }

  /** Copies the current chat-reply viewer's plain Markdown text to the clipboard. */
  copyViewerReply(): void {
    const text = this.viewText;
    if (!text) return;
    const done = (): void => {
      this.viewerCopied = true;
      this.cdr.markForCheck();
      if (this.viewerCopyTimer !== null) window.clearTimeout(this.viewerCopyTimer);
      this.viewerCopyTimer = window.setTimeout(() => {
        this.viewerCopied = false;
        this.cdr.markForCheck();
      }, 1500);
    };
    if (navigator.clipboard && typeof navigator.clipboard.writeText === "function") {
      navigator.clipboard
        .writeText(text)
        .then(done)
        .catch(() => window.prompt("Copy this reply", text));
    } else {
      window.prompt("Copy this reply", text);
    }
  }

  /** Creates the Chart.js instances for the chat-reply viewer. Retries (bounded) until the dialog
   *  (and its canvases) has rendered. */
  private renderChatViewerCharts(attempt = 0): void {
    if (!this.activeChatReply) return;
    const stats = this.viewStats;
    if (!stats) return;
    const token = this.activeChatReply.chatViewerToken ?? "cb-log-viewer";
    const kinds: Array<[string, "forms" | "fields" | "trend" | "day"]> = [
      [`${token}-forms`, "forms"],
      [`${token}-fields`, "fields"],
      [`${token}-trend`, "trend"],
      [`${token}-day`, "day"],
    ];
    let pending = 0;
    for (const [id, kind] of kinds) {
      if (this.viewerCharts.has(id)) continue;
      const canvas = document.getElementById(id) as HTMLCanvasElement | null;
      if (!canvas) {
        pending++;
        continue;
      }
      const chart = this.buildStatsChart(canvas, stats, kind, "bar");
      if (chart) {
        this.viewerCharts.set(id, chart);
      } else {
        canvas.remove();
      }
    }
    if (pending > 0 && attempt < 15) setTimeout(() => this.renderChatViewerCharts(attempt + 1), 100);
  }

  /** Builds one Chart.js instance for a statistics object on the given canvas (same dataset shapes
   *  as the chat popup: forms / fields / trend / day). Returns null when nothing can be derived. */
  private buildStatsChart(
    canvas: HTMLCanvasElement,
    stats: Record<string, unknown>,
    kind: "forms" | "fields" | "trend" | "day",
    type: "bar" | "line" | "doughnut",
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

  /**
   * Opens the change log. [elements] are names of sensitive CodBi elements to highlight. Emits the
   * `opened` output so the embedding dialog can unfold the panel / become visible if needed.
   */
  open(elements: string[] = []): void {
    // Consume any pending highlight so it does not auto-open again on a later page load.
    localStorage.removeItem(AiAssistantLog.HIGHLIGHT_STORAGE_KEY);
    // Consume a pending blocked-SQL reveal (written by the assistant before a workflow reload /
    // auto-popup) and expand those nodes once the entries have loaded.
    const pendingBlocked = localStorage.getItem(AiAssistantLog.BLOCKED_STORAGE_KEY);
    if (pendingBlocked) {
      localStorage.removeItem(AiAssistantLog.BLOCKED_STORAGE_KEY);
      this.revealBlockedSql = true;
    }
    this.highlightElements = elements ?? [];
    this.errorText = null;
    // A fresh open always shows the CURRENT designer form first; a foreign form the user picked
    // before is only re-used while the panel stays open (onFormSelectionChange keeps it).
    this.selectedFormKey = "";
    this.cdr.markForCheck();
    this.load();
    this.opened.emit();
  }

  /** Removes the transient sensitive-element highlights without reloading from the backend. */
  clearHighlights(): void {
    this.revealBlockedSql = false;
    if (this.highlightElements.length === 0) return;
    this.highlightElements = [];
    this.logs = this.buildTree(this.applyFilter(this.rawEntries));
    this.expandSearchMatches();
    this.markSensitiveNodes();
    this.cdr.markForCheck();
  }

  /**
   * Loads the change log. By default the CURRENT designer form is shown; passing [formKeyOverride]
   * (the cross-form selector, only offered to users allowed to sync) shows that foreign — possibly
   * deleted — form's log instead.
   */
  load(formKeyOverride: string | null = null): void {
    this.loading = true;
    this.errorText = null;
    this.cdr.markForCheck();
    // Only show the change log of the form that is currently being edited in the designer. After a
    // page reload (e.g. workflow creation) the designer may not have reported the form key yet —
    // wait briefly for it so the log is scoped correctly (falls back to all forms if it never
    // becomes available).
    const fetchWhenReady = (attempt: number): void => {
      const currentKey = getCurrentFormKey();
      if (!currentKey && attempt < 20) {
        setTimeout(() => fetchWhenReady(attempt + 1), 150);
        return;
      }
      this.currentFormKey = currentKey;
      // The form whose log is shown: an explicitly selected foreign form, otherwise the current one.
      const targetKey = formKeyOverride || this.selectedFormKey || currentKey;
      this.selectedFormKey = targetKey;
      // If we already loaded this form's change log this session, reuse it instantly instead of
      // calling the DB again on every reopen (avoids the "Loading change log…" delay).
      if (logEntriesCache && logEntriesCache.formKey === targetKey && logEntriesCache.raw.length > 0) {
        this.loading = false;
        this.errorText = null;
        this.isSyncUser = logEntriesCache.isSyncUser === true;
        this.rememberCurrentOption();
        this.formOptions = logEntriesCache.forms ?? this.formOptions;
        this.normalizeFormOptions();
        this.rawEntries = logEntriesCache.raw;
        this.totalInferences = logEntriesCache.total ?? logEntriesCache.raw.length;
        this.hasMoreInferences = logEntriesCache.hasMore === true;
        // The cached entries carry no backend totals — restore the ones stored with the cache, so a
        // reopen shows the same numbers and the ACTIVE view's own summary.
        this.formTotals = logEntriesCache.formTotals ?? AiAssistantLog.totalsFrom(undefined);
        this.apiDocTotals = logEntriesCache.apiDocTotals ?? AiAssistantLog.totalsFrom(undefined);
        // A LOCAL API-DOC commit carries no form key, so the FORM view filters it out — when the
        // requested highlights occur only there, the API-DOC view is the one that shows them.
        this.selectViewForHighlights();
        this.applyViewTotals();
        this.logs = this.buildTree(this.applyFilter(logEntriesCache.raw));
        this.expandSearchMatches();
        this.applyHighlights();
        this.markSensitiveNodes();
        this.cdr.markForCheck();
        return;
      }
      const headers: Record<string, string> = { "X-Action": "Log" };
      if (targetKey) {
        headers["X-Form-Key"] = targetKey;
      }
      // Infinite scroll pagination: always request the first page (newest entries) on (re)load;
      // older pages are appended by loadOlder() with X-Log-Offset set to the loaded count.
      headers["X-Log-Limit"] = String(this.pageSize);
      headers["X-Log-Offset"] = "0";
      getJQuery().ajax({
        url: `${this.baseUrl}plugin?name=CodBi_AICodBiAssistant`,
        type: "GET",
        headers,
        success: (response: unknown) => {
          this.loading = false;
          const payload = response as Record<string, unknown> | Array<Record<string, unknown>> | null;
          // Accept both the new `{ entries, totals }` shape and a bare array (backward compatible).
          const raw = Array.isArray(payload)
            ? payload
            : ((payload?.["entries"] as Array<Record<string, unknown>> | undefined) ?? []);
          const totals = !Array.isArray(payload)
            ? ((payload?.["totals"] as Record<string, unknown> | undefined) ?? {})
            : {};
          // The currently configured sensitive elements — always applied as a red border on matching
          // nodes, so the editor sees them even when the log was opened manually (not auto-opened).
          const sensitive = !Array.isArray(payload)
            ? ((payload?.["sensitiveElements"] as unknown[] | undefined) ?? [])
            : [];
          this.sensitiveElements = sensitive
            .filter((el): el is string => typeof el === "string")
            .map((el) => el.toLowerCase());
          this.updateSensitivePatterns();
          // The sensitive-element dismiss checks already persisted for this user. Nodes whose
          // (entry, element) pair is in this set stay unmarked.
          const checks = !Array.isArray(payload) ? ((payload?.["sensitiveChecks"] as unknown[] | undefined) ?? []) : [];
          // The login name of the user viewing the log (used to attribute a freshly-ticked check).
          this.currentUser = !Array.isArray(payload)
            ? String((payload?.["currentUser"] as string | undefined) ?? "")
            : "";
          // Cross-form selector: only offered to users allowed to sync. `forms` lists every form
          // that has a change log (deleted forms flagged), current form first.
          this.isSyncUser = !Array.isArray(payload) && payload?.["isSyncUser"] === true;
          const formsRaw = !Array.isArray(payload) ? (payload?.["forms"] as unknown[] | undefined) : undefined;
          this.rememberCurrentOption();
          if (Array.isArray(formsRaw)) {
            this.formOptions = formsRaw
              .filter((f): f is Record<string, unknown> => typeof f === "object" && f !== null)
              .map((f) => ({
                key: String(f["key"] ?? ""),
                name: String(f["name"] ?? f["key"] ?? ""),
                deleted: f["deleted"] === true,
                current: false,
              }))
              .filter((f) => f.key.length > 0);
          } else if (!this.isSyncUser) {
            this.formOptions = [];
          }
          // The backend's "current" refers to the REQUESTED form (which is the selected foreign
          // form while browsing another log). Recompute it against the designer's actual form so
          // the true current form stays marked and listed first.
          this.normalizeFormOptions();
          this.acknowledgedSensitive.clear();
          this.sensitiveCheckInfo.clear();
          for (const check of checks) {
            if (typeof check !== "object" || check === null) continue;
            const c = check as Record<string, unknown>;
            const entryId = String(c["entryId"] ?? "");
            const elementName = String(c["elementName"] ?? "").toLowerCase();
            if (entryId && elementName) {
              const key = this.sensitiveKey(entryId, elementName);
              this.acknowledgedSensitive.add(key);
              this.sensitiveCheckInfo.set(key, {
                username: String(c["username"] ?? "") || "?",
                checkedAt: String(c["checkedAt"] ?? ""),
              });
            }
          }
          // Diagnostic: what the backend reported as already-checked (the keys the marking compares
          // against) — the decisive line when a tick does not survive a reload.
          console.info("[[ CodBi ] sensitive checks loaded:", {
            user: this.currentUser,
            acknowledged: [...this.acknowledgedSensitive],
          });
          // The backend derives the totals from the summed tokens per model × configured price per 1M,
          // so we prefer those over summing per-entry values. TWO scopes are returned: the edited
          // form and the API-DOC view (local CodBi element inferences, installation-wide). The view
          // switch decides which one is DISPLAYED (see applyViewTotals).
          this.formTotals = AiAssistantLog.totalsFrom(totals);
          this.apiDocTotals = AiAssistantLog.totalsFrom(
            !Array.isArray(payload)
              ? (payload?.["totalsLocalElement"] as Record<string, unknown> | undefined)
              : undefined,
          );
          this.rawEntries = raw;
          // (see the cache path) keep the ACTIVE view consistent with the requested highlights.
          this.selectViewForHighlights();
          this.applyViewTotals();
          // Infinite-scroll metadata from the page-independent backend aggregate: `total` is the
          // TRUE number of recorded inferences for the form (not just this page's loaded count), and
          // `hasMore` tells us whether older entries can still be appended.
          this.totalInferences =
            Number(!Array.isArray(payload) ? (payload?.["total"] ?? raw.length) : raw.length) || raw.length;
          this.hasMoreInferences = !Array.isArray(payload) && payload?.["hasMore"] === true;
          this.loadingOlder = false;
          // Remember the freshly loaded entries so the next reopen of the dialog (which re-creates
          // this component and re-runs load()) can show them instantly without a DB round-trip.
          logEntriesCache = {
            formKey: targetKey,
            raw,
            total: this.totalInferences,
            hasMore: this.hasMoreInferences,
            forms: this.formOptions,
            isSyncUser: this.isSyncUser,
            formTotals: this.formTotals,
            apiDocTotals: this.apiDocTotals,
          };
          this.logs = this.buildTree(this.applyFilter(raw));
          this.expandSearchMatches();
          this.applyHighlights();
          this.markSensitiveNodes();
          // Reveal blocked SQL nodes after an auto-open requested it. The flag is deliberately NOT
          // consumed here: open() triggers a (re)load and the component's ngOnInit also loads, so the
          // tree can be built twice; consuming the flag on the first build would leave the second
          // (final) build collapsed. The flag is reset when the log panel closes (clearHighlights).
          if (this.revealBlockedSql) {
            this.expandBlockedSqlNodes();
            // Remember the surfaced entry so the assistant does not pop the log open again on the
            // next reload after the user closed it (see AiAssistant.checkSensitiveAutoOpen).
            const newest = raw[0];
            if (newest && typeof newest["id"] === "string") {
              try {
                localStorage.setItem(AiAssistantLog.SURFACED_ENTRY_KEY, newest["id"] as string);
              } catch {
                // ignore storage errors
              }
            }
          }
          // On the very first display the form key may not be final yet (right after the designer /
          // dialog opens), which can make a scoped query return zero entries. Retry a few times so
          // the change log is not empty until the user hits Refresh.
          if (raw.length === 0 && this.emptyLoadRetries < 3) {
            this.emptyLoadRetries++;
            setTimeout(() => this.load(formKeyOverride), 500);
          } else {
            this.emptyLoadRetries = 0;
          }
          this.cdr.markForCheck();
          this.refreshed.emit();
        },
        error: (xhr: unknown) => {
          this.loading = false;
          const jq = xhr as { responseJSON?: { error?: string }; statusText?: string };
          this.errorText = jq.responseJSON?.error ?? jq.statusText ?? "Failed to load the change log.";
          this.cdr.markForCheck();
          this.refreshed.emit();
        },
      });
    };
    fetchWhenReady(0);
  }

  /** Manually reloads the change log from the DB, bypassing the shared session cache (the Refresh
   *  button). The cached entries are always the same across reopens; only an explicit refresh pulls
   *  the newest DB state. */
  refresh(): void {
    logEntriesCache = null;
    this.load(this.selectedFormKey || null);
  }

  /**
   * Scroll handler for the change-log tree. When the user scrolls close to the bottom and the
   * backend reports that older entries exist, the next page is appended (infinite scroll).
   */
  onTreeScroll(event: Event): void {
    const el = event.target as HTMLElement | null;
    if (!el) return;
    const remaining = el.scrollHeight - el.scrollTop - el.clientHeight;
    if (remaining <= AiAssistantLog.SCROLL_THRESHOLD) {
      this.loadOlder();
    }
  }

  /**
   * Appends the next page of OLDER entries to the change log (infinite scroll). No-op while a
   * request is already in flight or the backend reports there is nothing more to load.
   */
  loadOlder(): void {
    if (this.loading || this.loadingOlder || !this.hasMoreInferences || !this.selectedFormKey) {
      return;
    }
    this.loadingOlder = true;
    this.cdr.markForCheck();
    const headers: Record<string, string> = {
      "X-Action": "Log",
      "X-Form-Key": this.selectedFormKey,
      "X-Log-Limit": String(this.pageSize),
      "X-Log-Offset": String(this.rawEntries.length),
    };
    getJQuery().ajax({
      url: `${this.baseUrl}plugin?name=CodBi_AICodBiAssistant`,
      type: "GET",
      headers,
      success: (response: unknown) => {
        this.loadingOlder = false;
        const payload = response as Record<string, unknown> | Array<Record<string, unknown>> | null;
        const page = Array.isArray(payload)
          ? payload
          : ((payload?.["entries"] as Array<Record<string, unknown>> | undefined) ?? []);
        // Avoid duplicate entries when the page boundary overlaps (e.g. a new inference was recorded
        // between two requests). Merge by stable `id` and append the rest at the end.
        const known = new Set<string>(this.rawEntries.map((e) => String(e["id"] ?? "")));
        const fresh = page.filter((e) => !known.has(String(e["id"] ?? "")));
        this.rawEntries = [...this.rawEntries, ...fresh];
        this.hasMoreInferences = !Array.isArray(payload) && payload?.["hasMore"] === true;
        if (!Array.isArray(payload)) {
          const t = Number(payload?.["total"] ?? this.rawEntries.length);
          if (Number.isFinite(t) && t > 0) this.totalInferences = t;
        }
        // Mirror the appended entries into the shared cache so a reopen keeps the full loaded set.
        if (logEntriesCache && logEntriesCache.formKey === this.selectedFormKey) {
          logEntriesCache.raw = this.rawEntries;
          logEntriesCache.hasMore = this.hasMoreInferences;
          logEntriesCache.total = this.totalInferences;
        }
        this.logs = this.buildTree(this.applyFilter(this.rawEntries));
        this.expandSearchMatches();
        this.applyHighlights();
        this.markSensitiveNodes();
        this.cdr.markForCheck();
      },
      error: () => {
        // A failed "load older" must not block the whole log — simply stop auto-loading and let
        // the user scroll again / refresh to retry.
        this.loadingOlder = false;
        this.cdr.markForCheck();
      },
    });
  }

  /** True while the change log shows the CURRENT designer form. The per-entry "apply again"
   *  buttons are only useful then — a foreign (or deleted) form's entries must never be applied to
   *  the form the user is editing. */
  get isShowingCurrentForm(): boolean {
    return !this.selectedFormKey || !this.currentFormKey || this.selectedFormKey === this.currentFormKey;
  }

  /** Whether the inline cross-form dropdown list is open. */
  formDropdownOpen = false;

  /** Display label of the selected option; empty → the placeholder is shown. */
  get selectedFormLabel(): string {
    const match = this.formOptions.find((form) => form.key === this.selectedFormKey);

    return match?.name ?? "";
  }

  /** Opens/closes the inline cross-form dropdown list. */
  toggleFormDropdown(): void {
    if (this.loading) {
      return;
    }
    this.formDropdownOpen = !this.formDropdownOpen;
    this.cdr.markForCheck();
  }

  /** Closes the inline cross-form dropdown list (backdrop click, after a selection). */
  closeFormDropdown(): void {
    if (!this.formDropdownOpen) {
      return;
    }
    this.formDropdownOpen = false;
    this.cdr.markForCheck();
  }

  /** Selects a form from the inline dropdown list and closes it. */
  selectFormFromDropdown(formKey: string): void {
    this.formDropdownOpen = false;
    this.onFormSelectionChange(formKey);
    this.cdr.markForCheck();
  }

  /**
   * Switches the change log to another form. Only offered to users allowed to sync; the list's
   * first entry is always the current designer form, and deleted forms stay listed (and selectable)
   * so their log remains reachable.
   */
  onFormSelectionChange(formKey: string): void {
    const target = (formKey ?? "").trim();
    if (!target || target === this.selectedFormKey) {
      return;
    }
    this.selectedFormKey = target;
    this.searchText = "";
    this.emptyLoadRetries = 0;
    this.load(target);
  }

  /**
   * Recomputes each option's `current` flag against the designer's actual current form and sorts
   * the list: the current form first, then the existing forms alphabetically, then the deleted ones.
   * (The backend marks the REQUESTED form as current, which is the selected foreign form while the
   * user browses another form's log — that must not leak into the selector.)
   */
  private normalizeFormOptions(): void {
    const current = this.currentFormKey;
    const options = [...this.formOptions];
    if (current && !options.some((form) => form.key === current)) {
      // The backend list for a foreign form omits the current form when it has no log entries —
      // re-add the remembered option so the user can always switch back.
      options.push(this.knownCurrentOption ?? { key: current, name: current, deleted: false, current: true });
    }
    const currentMatch = options.find((form) => form.key === current);
    if (currentMatch) {
      this.knownCurrentOption = { ...currentMatch };
    }
    this.formOptions = options
      .map((form) => ({ ...form, current: !!current && form.key === current }))
      .sort((a, b) => {
        if (a.current !== b.current) {
          return a.current ? -1 : 1;
        }
        if (a.deleted !== b.deleted) {
          return a.deleted ? 1 : -1;
        }
        return a.name.localeCompare(b.name);
      });
  }

  /** Remembers the selector option of the designer's current form before the options are replaced. */
  private rememberCurrentOption(): void {
    const current = this.currentFormKey;
    if (!current) {
      return;
    }
    const match = this.formOptions.find((form) => form.key === current);
    if (match) {
      this.knownCurrentOption = match;
    }
  }

  /** Re-applies the search filter to the already loaded entries and expands to the matches. */
  onSearchInput(event: Event): void {
    this.searchText = (event.target as HTMLInputElement | null)?.value ?? "";
    this.logs = this.buildTree(this.applyFilter(this.rawEntries));
    this.expandSearchMatches();
    this.applyHighlights();
    this.markSensitiveNodes();
    this.cdr.markForCheck();
  }

  /**
   * Selects the VIEW (form or API-doc) that can actually show the requested `[highlightElements]`.
   *
   * The two views are disjoint: [applyFilter] keeps only the half that matches
   * [showApiDocLogs], and a local CodBi element commit is an API-DOC entry without a form key. The
   * auto-open after such a run passes the committed element NAME as a highlight — in the FORM view
   * that entry does not exist, so the log opened with NO entry and NO highlighted node, which is
   * exactly how "the assistant created a local functionality but there is no entry for it in the
   * change log" was reported. When the highlights occur ONLY in API-doc entries, the API-DOC view is
   * therefore selected automatically (a highlight that exists in BOTH views changes nothing — the
   * user's current view then stays valid).
   */
  private selectViewForHighlights(): void {
    const names = this.highlightElements.map((e) => e.toLowerCase()).filter((e) => e.length > 0);
    if (names.length === 0) return;
    const mentions = (entry: Record<string, unknown>): boolean => {
      // The element name can sit in the prompt, in `sensitiveUsed` or in the stored
      // `form.localElement` payload — a substring test over the serialized entry covers all three
      // (it is only used to DECIDE THE VIEW, never to mark anything).
      let text = "";
      try {
        text = JSON.stringify(entry).toLowerCase();
      } catch {
        text = String(entry["prompt"] ?? "").toLowerCase();
      }
      return names.some((name) => text.includes(name));
    };
    const inApiDoc = this.rawEntries.some((entry) => this.isApiDocEntry(entry) && mentions(entry));
    const inForm = this.rawEntries.some((entry) => !this.isApiDocEntry(entry) && mentions(entry));
    if (inApiDoc && !inForm) {
      this.showApiDocLogs = true;
    }
  }

  /**
   * Marks every node whose label/value matches one of the [highlightElements] with the
   * `highlighted` flag (rendered with a lightning icon) and expands the tree down to those nodes.
   */
  private applyHighlights(): void {
    const elements = this.highlightElements.map((e) => e.toLowerCase()).filter((e) => e.length > 0);
    if (elements.length === 0) return;
    this.markAndExpandHighlights(this.logs, elements);
  }

  /**
   * All text of a node that searching and sensitive-element matching must look at: the label, the
   * technical id badge ([LogNode.idTag], e.g. `cbShowPersonData`) and the optional value. The id is
   * part of it because it used to be embedded in [LogNode.label].
   */
  private nodeText(node: LogNode): string {
    return `${node.label} ${node.idTag ?? ""} ${node.value !== undefined ? String(node.value) : ""}`.toLowerCase();
  }

  /** Recursively marks matching nodes and expands their ancestors. Returns true when a match was found. */
  private markAndExpandHighlights(nodes: LogNode[], elements: string[]): boolean {
    let anyMatch = false;
    for (const node of nodes) {
      const text = this.nodeText(node);
      const selfMatches = elements.some((el) => text.includes(el));
      const childMatches = node.children ? this.markAndExpandHighlights(node.children, elements) : false;
      if (selfMatches) node.highlighted = true;
      if (childMatches) node.expanded = true;
      if (selfMatches || childMatches) anyMatch = true;
    }
    return anyMatch;
  }

  /**
   * HARDCODED review requirement ("to be checked"): one entry of the intent
   * `codbi-local-element` per log entry — an AI-drafted **local CodBi element** (functionality /
   * element placeholder / standard configuration). Such an entry defines JavaScript that runs in
   * EVERY session of the installation, so it is ALWAYS marked with the sensitive red border +
   * verification checkbox, independent of `AI_Log_SensitiveElements`. Filled by [buildTree].
   */
  private readonly hardcodedReviewByEntry = new Map<string, string[]>();

  /**
   * The names a log entry must be flagged with regardless of `AI_Log_SensitiveElements`: the element
   * name(s) recorded by the backend for a local-element commit. Empty for every other entry.
   */
  private reviewNamesOf(entry: Record<string, unknown>): string[] {
    const form = entry["form"];
    const formObj = form && typeof form === "object" ? (form as Record<string, unknown>) : undefined;
    const localElement =
      formObj && formObj["localElement"] && typeof formObj["localElement"] === "object"
        ? (formObj["localElement"] as Record<string, unknown>)
        : undefined;
    // The review requirement comes from the backend flag OR — belt and braces — from the entry BEING a
    // local API-doc change: such an entry stores JavaScript that runs in every session, so it must be
    // marked even when the flag is missing (an entry recorded by an older build) or the deployment is
    // mixed. Without this a log could show an unreviewed element commitment with no checkbox at all.
    if (entry["mustReview"] !== true && localElement === undefined) return [];
    const used = Array.isArray(entry["sensitiveUsed"]) ? (entry["sensitiveUsed"] as unknown[]).map(String) : [];
    const names = used.filter((n) => n.trim().length > 0);
    if (names.length > 0) return names;
    // Fall back to the element name the entry itself carries, then to a stable generic label.
    const elementName = String(localElement?.["name"] ?? "").trim();
    return [elementName !== "" ? elementName : "Codbi local element"];
  }

  /**
   * Applies the **always-on** red border: every node whose label/value matches one of the configured
   * sensitive elements ([sensitiveElements]) — or whose entry carries the hardcoded review
   * requirement ([hardcodedReviewByEntry]) — is flagged with `sensitive = true`, unless the user has
   * dismissed it by ticking the node's checkbox ([acknowledgedSensitive]). Called on every load,
   * search and clear, so the marking is persistent and reflects the current configuration.
   */
  private markSensitiveNodes(): void {
    if (this.sensitiveElements.length === 0 && this.hardcodedReviewByEntry.size === 0) return;
    // Diagnostic: the facts the marking works from — which entries demand a review, which keys the
    // backend reported as checked, and which sensitive elements are configured.
    console.info("[[ CodBi ] mark sensitive nodes:", {
      entries: this.logs.length,
      hardcoded: [...this.hardcodedReviewByEntry.entries()],
      acknowledged: [...this.acknowledgedSensitive],
      configuredElements: this.sensitiveElements,
    });
    for (const top of this.logs) {
      const entryId = this.entryIdOf(top);
      // BOTH key shapes are tried: the numeric id is the canonical one, the `entry-<id>` shape is what
      // an earlier build filed the names under. Never let a naming difference drop the review names
      // again — that made the tick un-storable (no name → nothing to persist).
      const hardcoded =
        this.hardcodedReviewByEntry.get(entryId) ?? this.hardcodedReviewByEntry.get(`entry-${entryId}`) ?? [];
      // The entry row carries the marking, so it is visible even while the entry is collapsed …
      this.markNodeSensitive([top], entryId, hardcoded);
      if (hardcoded.length > 0) {
        // … and the row that NAMES the element ("Local …") carries the SAME review item, so expanding
        // the entry shows the marking on the element itself. Both rows flip together — see
        // `onSensitiveChecked`, which re-applies the marking to the whole log.
        for (const child of top.children ?? []) {
          if (String(child.id ?? "").endsWith("-localelement")) {
            this.markNodeSensitive([child], entryId, hardcoded);
          }
        }
      }
    }
  }

  /**
   * Applies the "to be checked" marking to ONE node: the red border + verification checkbox
   * (`sensitive = true`) — or, when the user already acknowledged this (entry, element) pair, the
   * ticked checkbox together with the "checked by … on …" badge.
   */
  private applyReviewMarking(node: LogNode, entryId: string, names: string[]): void {
    if (names.length === 0) return;
    node.entryId = entryId;
    node.sensitiveNames = names;
    const acknowledged = names.find((name) => this.acknowledgedSensitive.has(this.sensitiveKey(entryId, name)));
    if (acknowledged) {
      node.sensitive = false;
      node.checked = true;
      this.applyCheckInfoToNode(node, entryId);
    } else {
      node.sensitive = true;
      node.checked = false;
      node.checkedBy = undefined;
      node.checkedAt = undefined;
    }
  }

  /** Recursively flags matching nodes as `sensitive` (rendered with an always-on red border). */
  private markNodeSensitive(nodes: LogNode[], entryId: string, hardcoded: string[] = []): void {
    for (const node of nodes) {
      const matched = [...new Set([...this.matchingSensitiveNames(node), ...hardcoded])];
      // ONLY assign when something matched. An empty `matched` used to OVERWRITE the review names a
      // node received at build time (the "Local …" element row of an API-doc entry), so the checkbox
      // survived while the names were gone — the tick then had nothing to store and no request was
      // ever sent (the reported "ticking the box does nothing at all").
      if (matched.length > 0) {
        node.entryId = entryId;
        node.sensitiveNames = matched;
        this.applyReviewMarking(node, entryId, matched);
      } else if (node.entryId === undefined) {
        node.entryId = entryId;
      }
      if (node.children) this.markNodeSensitive(node.children, entryId);
    }
  }

  /**
   * The NUMERIC log-entry id used for persisted sensitive checks. Node ids are `entry-<id>` while the
   * backend stores `logEntryId` as a number, so EVERY key (stored review names, acknowledgement keys,
   * the request's `entryId`) must be built from the bare id. Filing the names under the prefixed id on
   * one side only made the lookup miss — the check was therefore never persisted.
   */
  private numericEntryId(entryId: string): string {
    const m = /^entry-([0-9]+)/.exec(entryId);
    return m ? m[1] : entryId;
  }

  /** Extracts the inference id from a top-level node's `entry-<id>` id. */
  private entryIdOf(top: LogNode): string {
    return this.numericEntryId(top.id);
  }

  /** Stable key for one (entry, element) sensitive acknowledgement. */
  private sensitiveKey(entryId: string, elementName: string): string {
    return `${entryId}|${elementName.toLowerCase()}`;
  }

  /**
   * Handles the user ticking/unticking a sensitive node's dismiss checkbox. The (entry, element)
   * pair is persisted to the backend (attributed to the current user) and kept in memory so the
   * node stays unmarked on later loads; unticking removes the check again.
   */
  onSensitiveChecked(node: LogNode): void {
    const entryId = node.entryId ?? this.entryIdOf(node);
    const hardcoded =
      this.hardcodedReviewByEntry.get(entryId) ?? this.hardcodedReviewByEntry.get(`entry-${entryId}`) ?? [];
    // The names are resolved in THREE steps, because a node whose `sensitiveNames` is missing used to
    // persist NOTHING: the tick survived until the next rebuild (view switch / reload) and then vanished
    // — reported as "toggling the API Doc button un-checks it again".
    //   1. the names the node was marked with,
    //   2. the entry's hardcoded review names (an API-doc element commit),
    //   3. the configured sensitive patterns that match the node's text.
    const names =
      node.sensitiveNames && node.sensitiveNames.length > 0
        ? node.sensitiveNames
        : hardcoded.length > 0
          ? hardcoded
          : this.matchingSensitiveNames(node);
    if (names.length === 0) {
      console.warn("[[ CodBi / Warning ] This node carries no review name — the check cannot be stored:", node.id);
    }
    // Traceable: shows in the browser console that the handler ran and WHICH pair is being stored, so a
    // check that does not survive a reload can be diagnosed without a server round-trip.
    console.info("[[ CodBi ] sensitive check:", {
      entryId,
      names,
      checked: node.checked === true,
      acknowledged: names.map((name) => this.sensitiveKey(entryId, name)),
    });
    for (const name of names) {
      const key = this.sensitiveKey(entryId, name);
      if (node.checked === true) {
        this.acknowledgedSensitive.add(key);
        this.sensitiveCheckInfo.set(key, {
          username: this.currentUser || "?",
          checkedAt: new Date().toISOString(),
        });
      } else {
        this.acknowledgedSensitive.delete(key);
        this.sensitiveCheckInfo.delete(key);
      }
      this.persistSensitiveCheck(entryId, name, node.checked === true);
    }
    // The "checked by … on …" badge must appear on the row the user just ticked. That row renders ITS
    // OWN node object (a recursive tree node may hold a re-created instance after expand/collapse), so
    // the fields are set on the received node directly — `markSensitiveNodes()` below only updates the
    // parent's tree objects.
    if (node.checked === true) {
      const info = names.length > 0 ? this.sensitiveCheckInfo.get(this.sensitiveKey(entryId, names[0])) : undefined;
      node.sensitive = false;
      node.checkedBy = info?.username ?? (this.currentUser || "?");
      node.checkedAt = this.formatTimestamp(info?.checkedAt ?? new Date().toISOString());
    } else {
      node.checkedBy = undefined;
      node.checkedAt = undefined;
    }
    // Re-apply the marking for the WHOLE log: an API-doc entry shows the same review item on the entry
    // row AND on its element row, so both must flip together.
    this.markSensitiveNodes();
    this.cdr.markForCheck();
  }

  /** True while at least one un-checked sensitive element exists in the log. Makes the
   *  "Sensitive" (bolt) button light up by its looks (no count) until everything is acknowledged. */
  get hasUncheckedSensitive(): boolean {
    const find = (nodes: LogNode[] | undefined): boolean => {
      if (!nodes) return false;
      for (const n of nodes) {
        if (n.sensitive === true) return true;
        if (find(n.children)) return true;
      }
      return false;
    };
    return find(this.logs);
  }

  /** Sets the "checked by … on …" badge fields on a node from the stored check details. */
  private applyCheckInfoToNode(node: LogNode, entryId: string): void {
    for (const name of node.sensitiveNames ?? []) {
      const info = this.sensitiveCheckInfo.get(this.sensitiveKey(entryId, name));
      if (info) {
        node.checkedBy = info.username;
        node.checkedAt = info.checkedAt ? this.formatTimestamp(info.checkedAt) : undefined;
        return;
      }
    }
    node.checkedBy = undefined;
    node.checkedAt = undefined;
  }

  /** Persists/removes one sensitive-element dismiss check for the current user on the backend. */
  private persistSensitiveCheck(entryId: string, elementName: string, checked: boolean): void {
    // Diagnostic: proves the write LEAVES the browser (the server logs every SensitiveCheck request
    // including refusals, so "no server line" means exactly this line is missing from the console).
    console.info("[[ CodBi ] posting SensitiveCheck:", { entryId, elementName, checked });
    getJQuery().ajax({
      url: `${this.baseUrl}plugin?name=CodBi_AICodBiAssistant`,
      type: "POST",
      headers: { "X-Action": "SensitiveCheck" },
      data: { entryId, elementName, checked: String(checked) },
      dataType: "json",
      // A refused check used to be invisible: the box stayed ticked until the next load silently reset
      // it. Now the console says WHY, so a non-persisting check can be diagnosed from a browser log.
      success: (response: { ok?: boolean; error?: string } | null) => {
        if (response?.ok !== true) {
          console.warn(
            `[[ CodBi / Warning ] The sensitive check for entry ${entryId} / '${elementName}' was NOT stored:`,
            response ?? "no answer",
          );
          this.sensitiveWarning = `The sensitive check for entry ${entryId} / “${elementName}” was NOT stored (see the browser console).`;
        } else {
          console.info(`[[ CodBi ] sensitive check stored: entry ${entryId} / '${elementName}' (checked=${checked})`);
          this.sensitiveWarning = null;
        }
        this.cdr.markForCheck();
      },
      error: (_xhr: unknown, _status: unknown, error: unknown) => {
        console.warn(
          `[[ CodBi / Warning ] The sensitive check for entry ${entryId} / '${elementName}' could not be sent:`,
          String(error),
        );
        this.sensitiveWarning = `The sensitive check for entry ${entryId} / “${elementName}” could not be sent (see the browser console).`;
        this.cdr.markForCheck();
      },
    });
  }

  /** The configured sensitive element names (lowercased) that match a node's label/id/value. */
  private matchingSensitiveNames(node: LogNode): string[] {
    const label = `${node.label} ${node.idTag ?? ""}`.toLowerCase();
    const value = node.value !== undefined ? String(node.value).toLowerCase() : "";
    const matched: string[] = [];
    for (const [name, pattern] of this.sensitivePatterns.entries()) {
      if (pattern.test(label) || (value && pattern.test(value))) matched.push(name);
    }
    return matched;
  }

  /** Cached word-boundary regexes (lowercased, regex-escaped) for each configured sensitive element. */
  private readonly sensitivePatterns = new Map<string, RegExp>();

  /** Rebuilds [sensitivePatterns] after the configured sensitive list changes. */
  private updateSensitivePatterns(): void {
    this.sensitivePatterns.clear();
    for (const name of this.sensitiveElements) {
      if (!name) continue;
      // Word-boundary match that mirrors the backend: "HTML" must not match inside "HTML.CSS".
      this.sensitivePatterns.set(name, new RegExp(`(?<![A-Za-z0-9_.])${this.escapeRegex(name)}(?![A-Za-z0-9_.])`));
    }
  }

  /** Escapes all regex-special characters in a literal string. */
  private escapeRegex(text: string): string {
    return text.replace(/[.*+?^${}()|[\]\\]/g, "\\$&");
  }

  /** Clears the search box and shows all log entries again. */
  clearSearch(): void {
    this.searchText = "";
    this.logs = this.buildTree(this.applyFilter(this.rawEntries));
    this.markSensitiveNodes();
    this.cdr.markForCheck();
  }

  /**
   * Expands every tree node that lies on the path down to a node whose label/value matches the
   * current [searchText], so search results are revealed instead of hidden behind collapsed
   * sections. Ancestors of a match are always opened; a matching **prompt** node is opened itself as
   * well, because the prompt's text body only renders when that leaf node is expanded.
   */
  private expandSearchMatches(): void {
    const q = this.searchText.trim().toLowerCase();
    if (!q) return;
    this.expandToSearchMatches(this.logs, q);
  }

  /** Recursively expands the ancestors (and matching prompt leaves) of nodes matching [q]. Returns true when a match was found in this sub-tree. */
  private expandToSearchMatches(nodes: LogNode[], q: string): boolean {
    let anyMatch = false;
    for (const node of nodes) {
      const selfMatches = this.nodeText(node).includes(q);
      const childMatches = node.children ? this.expandToSearchMatches(node.children, q) : false;
      if (selfMatches || childMatches) {
        // Open the section that contains the match. A prompt node whose own text matches is also
        // opened so its body (the prompt) is visible.
        if (childMatches || (selfMatches && node.kind === "prompt")) node.expanded = true;
        anyMatch = true;
      }
    }
    return anyMatch;
  }

  /**
   * The intent of a LOCAL API-DOC inference (a CodBi element definition/change) — mirrors the server's
   * `LocalElementDrafts.INTENT` and the `intent` field of a log entry.
   */
  private readonly apiDocIntent = "codbi-local-element";

  /**
   * Which half of the change log is shown: the FORM logs (default) or the LOCAL API-DOC logs.
   *
   * A local CodBi element belongs to the installation, not to a form, so its entries carry no
   * `formKey` and would otherwise be mixed into every form's log. The "API Doc" toolbar button
   * separates the two views instead of hiding either half.
   */
  showApiDocLogs = false;

  /**
   * Switches the change log between the form/workflow entries and the local API-doc entries and
   * rebuilds the tree from the cached raw entries (no reload needed — both halves are already loaded).
   */
  toggleApiDocLogs(): void {
    this.showApiDocLogs = !this.showApiDocLogs;
    this.rebuildLogs();
    // The token/cost summary belongs to the VIEW: the API-doc inferences are their own scope, so the
    // header must switch with it (reported: the API-doc view kept showing the form's totals).
    this.applyViewTotals();
    this.cdr.markForCheck();
  }

  /**
   * When ON, only entries that still contain an UNCHECKED review item are listed — I.e. the sensitive
   * elements and the local API-doc element commits the editor has not looked at yet. The toolbar button
   * lights up (like the "Sensitive" bolt button) while such entries exist, so nothing is overlooked.
   */
  uncheckedOnly = false;

  /** Switches the "only un-checked" filter on/off and rebuilds the tree. */
  toggleUncheckedOnly(): void {
    this.uncheckedOnly = !this.uncheckedOnly;
    this.rebuildLogs();
  }

  /**
   * Rebuilds the tree from the ALREADY loaded entries, re-applies the "to be checked" marking and the
   * active view filters (form/API-doc and only-unchecked). No reload — both halves are already loaded.
   */
  private rebuildLogs(): void {
    this.logs = this.buildTree(this.applyFilter(this.rawEntries));
    this.markSensitiveNodes();
    this.applyUncheckedFilter();
    this.expandSearchMatches();
    this.cdr.markForCheck();
  }

  /**
   * Drops every entry without an unchecked review item while [uncheckedOnly] is on. Runs AFTER the
   * marking (that is what sets `sensitive`), so it covers both the configured sensitive elements and the
   * hardcoded API-doc review items.
   */
  private applyUncheckedFilter(): void {
    if (!this.uncheckedOnly) {
      return;
    }
    const hasUnchecked = (nodes: LogNode[] | undefined): boolean => {
      if (!nodes) {
        return false;
      }
      for (const node of nodes) {
        if (node.sensitive === true) {
          return true;
        }
        if (hasUnchecked(node.children)) {
          return true;
        }
      }
      return false;
    };
    this.logs = this.logs.filter((top) => hasUnchecked([top]));
  }

  /** Whether [entry] is a local API-doc (CodBi element) inference. */
  private isApiDocEntry(entry: Record<string, unknown>): boolean {
    return String(entry["intent"] ?? "") === this.apiDocIntent;
  }

  /**
   * How many local API-doc entries the loaded window contains — shown as a badge on the "API Doc"
   * button so a pending review item cannot be overlooked while the form view is active (the two views
   * never mix, by design).
   */
  get apiDocEntryCount(): number {
    return this.rawEntries.filter((entry) => this.isApiDocEntry(entry)).length;
  }

  /** True while a restore request is in flight (disables the tree's buttons meanwhile). */
  restoreBusy = false;

  /**
   * Last failure of a sensitive-check WRITE, shown as a warning above the tree. A check that cannot be
   * stored must never fail silently: the tick would simply be gone after the next reload, which looks
   * like a broken checkbox instead of a backend/transport error.
   */
  sensitiveWarning: string | null = null;

  /**
   * Writes a recorded local API-doc change back into `codbi_local_apidoc` — the API-doc counterpart of
   * the form's "apply this entry again".
   *
   * The entry stores the COMPLETE payload (documentation entry + JavaScript), so the server performs a
   * plain write: nothing is re-generated and no manager synchronisation is required. Afterwards the
   * designer is told to re-read the storage (`codbi-local-doc-changed`), which refreshes the local
   * API-doc manager, the per-element config panel and the on-canvas markers.
   */
  onRestoreApiDoc(node: LogNode): void {
    const entryId = this.entryIdOf(node);
    if (!entryId || this.restoreBusy) {
      return;
    }
    this.restoreBusy = true;
    getJQuery().ajax({
      url: `${this.baseUrl}plugin?name=CodBi_AICodBiAssistant`,
      type: "POST",
      headers: { "X-Action": "RestoreLocalElement" },
      data: { entryId },
      success: (response: { status?: string; name?: string; message?: string; error?: string } | null) => {
        this.restoreBusy = false;
        const error = response?.error ? String(response.error) : "";
        this.errorText = error ? error : null;
        if (!error) {
          // The element now exists (again) in the local API-doc storage; let the manager/designer re-read
          // it instead of requiring a synchronisation.
          window.dispatchEvent(new CustomEvent("codbi-local-doc-changed"));
        }
        this.cdr.markForCheck();
      },
      error: () => {
        this.restoreBusy = false;
        this.errorText = "Restoring the element into the local API-doc failed.";
        this.cdr.markForCheck();
      },
    });
  }

  /**
   * Filters the raw log entries by the active VIEW ([showApiDocLogs]) and by the current [searchText].
   * A case-insensitive substring match is applied to the prompt, the model id and every value in the
   * entry's `form` change description (widget names, class names, attribute names/values, variable
   * names), so e.g. typing a class name or a global-variable name shows the matching inferences.
   */
  private applyFilter(entries: Array<Record<string, unknown>>): Array<Record<string, unknown>> {
    const scoped = entries.filter((entry) => this.isApiDocEntry(entry) === this.showApiDocLogs);
    const q = this.searchText.trim().toLowerCase();
    if (!q) return scoped;
    return scoped.filter((entry) => {
      const prompt = String(entry["prompt"] ?? "").toLowerCase();
      const model = String(entry["modelId"] ?? "").toLowerCase();
      if (prompt.includes(q) || model.includes(q)) return true;
      // Chat entries are searchable by their reply text as well.
      const chatReply = entry["chatReply"] as Record<string, unknown> | undefined;
      if (chatReply && typeof chatReply === "object") {
        if (
          String(chatReply["text"] ?? "")
            .toLowerCase()
            .includes(q)
        )
          return true;
      }
      const form = entry["form"] as Record<string, unknown> | undefined;
      if (form) {
        if (this.formMatches(form, q)) return true;
      }
      // Searchable by inference phase (e.g. "forced-final", "clarify-check#2") so a run that paid an
      // extra pass can be found directly.
      const trips = entry["trips"];
      if (Array.isArray(trips) && this.tripsMatch(trips as Array<Record<string, unknown>>, q)) return true;
      return false;
    });
  }

  /** Whether any widget/class/attribute/variable in the form change description matches [q]. */
  private formMatches(form: Record<string, unknown>, q: string): boolean {
    const sections = ["widgetsCreated", "widgetsRemoved", "classesSet", "attributesSet", "variablesSet"];
    for (const section of sections) {
      const items = form[section];
      if (!Array.isArray(items)) continue;
      for (const item of items) {
        if (typeof item !== "object" || item === null) continue;
        for (const value of Object.values(item as Record<string, unknown>)) {
          if (Array.isArray(value)) {
            if (value.some((v) => typeof v === "string" && v.toLowerCase().includes(q))) return true;
          } else if (value !== null && value !== undefined) {
            if (String(value).toLowerCase().includes(q)) return true;
          }
        }
      }
    }
    return false;
  }

  /** Downloads the currently loaded change-log entries as a JSON file. */
  exportLog(): void {
    if (this.rawEntries.length === 0) {
      return;
    }
    const blob = new Blob([JSON.stringify(this.rawEntries, null, 2)], { type: "application/json" });
    const url = URL.createObjectURL(blob);
    const a = document.createElement("a");
    a.href = url;
    const exportKey = this.selectedFormKey || this.currentFormKey;
    a.download = exportKey ? `codbi-ai-log-${exportKey}.json` : "codbi-ai-log.json";
    document.body.appendChild(a);
    a.click();
    document.body.removeChild(a);
    URL.revokeObjectURL(url);
  }

  formatTimestamp(ts: string | undefined): string {
    if (!ts) {
      return "";
    }
    // The backend returns a JDBC timestamp like "2026-08-03 16:59:19.123" (space-separated) which
    // is not parsed reliably by all browsers; normalize to ISO before constructing a Date.
    const normalized = ts.includes(" ") ? ts.replace(" ", "T") : ts;
    const date = new Date(normalized);
    if (Number.isNaN(date.getTime())) {
      return ts;
    }
    return date.toLocaleString([], {
      year: "numeric",
      month: "2-digit",
      day: "2-digit",
      hour: "2-digit",
      minute: "2-digit",
      second: "2-digit",
    });
  }

  /**
   * Reads one view's `{ tokensIn, tokensOut, costByCurrency }` block from a backend response.
   *
   * The backend aggregates page-independently, per model (tokens × configured price per 1M), so the
   * numbers never change while scrolling. A missing block yields zero totals instead of falling back
   * to the OTHER view's numbers — mixing the two scopes is exactly the reported defect.
   */
  private static totalsFrom(totals?: Record<string, unknown>): LogViewTotals {
    const costObj = (totals?.["costByCurrency"] as Record<string, unknown> | undefined) ?? {};
    return {
      tokensIn: Number(totals?.["tokensIn"] ?? 0) || 0,
      tokensOut: Number(totals?.["tokensOut"] ?? 0) || 0,
      cost: new Map<string, number>(Object.entries(costObj).map(([currency, value]) => [currency, Number(value) || 0])),
    };
  }

  /**
   * Points the displayed totals at the ACTIVE view: the edited form's inferences or the API-doc
   * (local CodBi element) inferences. Called after every (re)load and whenever the view is toggled.
   */
  private applyViewTotals(): void {
    const active = this.showApiDocLogs ? this.apiDocTotals : this.formTotals;
    this.totalTokensIn = active.tokensIn;
    this.totalTokensOut = active.tokensOut;
    this.totalTokens = active.tokensIn + active.tokensOut;
    this.costByCurrency = active.cost;
  }

  /** Formats a token count for display (e.g. "1,234 tokens"). Empty when there is no count. */
  private formatTokens(tokens: number): string {
    if (!tokens || tokens <= 0) return "";
    return `${tokens.toLocaleString()} tokens`;
  }

  /** Formats an input/output token split (e.g. "In 1,200 / Out 340"). Empty when both are zero. */
  private formatTokenSplit(tokensIn: number, tokensOut: number): string {
    if (!tokensIn && !tokensOut) return "";
    return `In ${tokensIn.toLocaleString()} / Out ${tokensOut.toLocaleString()}`;
  }

  /**
   * Formats the payload character sizes of one inference trip (e.g. "213,456\u219218,900 chars").
   * Empty when the backend recorded none. The char count is what makes a prompt-size change visible
   * directly in the change log (a pass whose transmitted prompt doubled shows up here even when the
   * token counts of two runs look similar).
   */
  private formatCharSplit(promptChars: number, completionChars: number): string {
    if (!promptChars && !completionChars) return "";
    return `${promptChars.toLocaleString()}\u2192${completionChars.toLocaleString()} chars`;
  }

  /** Formats a single entry's estimated cost with its currency. Empty when zero or no currency. */
  private formatEntryCost(cost: number, currency: string): string {
    if (!cost || cost <= 0 || !currency) return "";
    return `${currency} ${cost.toLocaleString(undefined, { minimumFractionDigits: 4, maximumFractionDigits: 6 })}`;
  }

  /** Formats a date-only string (e.g. "08/04/2026") from a backend timestamp. */
  private formatShortDate(ts: string | undefined): string {
    if (!ts) return "";
    const normalized = ts.includes(" ") ? ts.replace(" ", "T") : ts;
    const date = new Date(normalized);
    if (Number.isNaN(date.getTime())) return "";
    return date.toLocaleDateString([]);
  }

  /** The date range covered by the log: "(first inference – last inference)". */
  get inferenceRange(): string {
    if (this.logs.length === 0) return "";
    // Logs are ordered newest-first, so the chronological first is the last array element.
    const first = this.formatShortDate(this.logs[this.logs.length - 1].ts);
    const last = this.formatShortDate(this.logs[0].ts);
    if (!first || !last) return "";
    return `(${first} \u2013 ${last})`;
  }

  /** Toolbar counter: "N Inferences" plus the covered date range. When infinite scroll has only
   *  loaded a page of the true total, the caption reports the TRUE total (backend `total`) so the
   *  counter is not stuck at the 200-entry page size.
   *
   *  In the API-DOC view the backend total (which counts the form scope) does not apply, so the caption
   *  reports what that view actually lists — the local CodBi element changes of this installation. */
  get countLabel(): string {
    const range = this.inferenceRange;
    if (this.showApiDocLogs) {
      return `${this.logs.length} API-doc changes${range ? ` ${range}` : ""}`;
    }
    const shown = this.totalInferences > this.logs.length ? this.totalInferences : this.logs.length;
    return `${shown} Inferences${range ? ` ${range}` : ""}`;
  }

  /** Total input/output tokens used by all recorded inferences of the current form. */
  get totalTokensLabel(): string {
    if (!this.totalTokensIn && !this.totalTokensOut) return "";
    return `In ${this.totalTokensIn.toLocaleString()} / Out ${this.totalTokensOut.toLocaleString()} tokens`;
  }

  /** Total estimated cost of all recorded inferences of the current form, grouped per currency. */
  get totalCostLabel(): string {
    if (this.costByCurrency.size === 0) return "";
    return [...this.costByCurrency.entries()]
      .map(
        ([currency, cost]) =>
          `${currency} ${cost.toLocaleString(undefined, { minimumFractionDigits: 4, maximumFractionDigits: 6 })}`,
      )
      .join(" \u00B7 ");
  }
  // #endregion Open / close / load

  // #region Per-entry "apply again" (localization + event forwarding)
  /** Current Formcycle UI language (`de`/`it`/`nl`, otherwise English). Same mechanism the assistant
   *  dialog uses, so a localized UI shows no bare English string in the log. */
  private get uiLang(): string {
    return (
      (window as unknown as { XFC_METADATA?: { currentLanguage?: string } })?.XFC_METADATA?.currentLanguage ?? "en"
    );
  }

  /** Localized label of the re-apply button (shown on a whole entry AND on each element/path row). */
  get applyAgainLabel(): string {
    switch (this.uiLang) {
      case "de":
        return "Diesen Eintrag erneut anwenden";
      case "it":
        return "Applica di nuovo questa voce";
      case "nl":
        return "Dit item opnieuw toepassen";
      default:
        return "Apply this entry again";
    }
  }

  /** Localized tooltip of the re-apply button. The row's element(s)/workflow path(s) are applied
   *  DIRECTLY to the current form/workflow — never through a new inference. */
  get applyAgainTitle(): string {
    switch (this.uiLang) {
      case "de":
        return "Diese(s) Element / diesen Eintrag ohne erneute KI-Anfrage auf das AKTUELLE Formular bzw. den AKTUELLEN Workflow anwenden";
      case "it":
        return "Applica questo elemento/questa voce al modulo/al workflow ATTUALE senza una nuova richiesta all'IA";
      case "nl":
        return "Pas dit element/item zonder nieuwe AI-aanvraag toe op het HUIDIGE formulier of de HUIDIGE workflow";
      default:
        return "Apply this element/entry to the CURRENT form / workflow — without a new AI request";
    }
  }

  /** Localized label of the extra "apply this element only (without children)" button. */
  get applyWithoutChildrenLabel(): string {
    switch (this.uiLang) {
      case "de":
        return "Nur dieses Element anwenden (ohne Kind-Elemente)";
      case "it":
        return "Applica solo questo elemento (senza elementi figli)";
      case "nl":
        return "Alleen dit element toepassen (zonder kindelementen)";
      default:
        return "Apply this element only (without child elements)";
    }
  }

  /** Localized tooltip of the extra "apply this element only" button. */
  get applyWithoutChildrenTitle(): string {
    switch (this.uiLang) {
      case "de":
        return "NUR diesen Container ohne die darin erzeugten Kind-Elemente in das AKTUELLE Formular übernehmen";
      case "it":
        return "Applica SOLO questo contenitore, senza gli elementi figli creati al suo interno, al modulo ATTUALE";
      case "nl":
        return "Pas ALLEEN deze container toe op het HUIDIGE formulier, zonder de erin gemaakte kindelementen";
      default:
        return "Apply ONLY this container to the CURRENT form — without the child elements created inside it";
    }
  }

  /** Forwards a re-apply request to the embedding assistant dialog that owns the apply state.
   *  Two scopes reach here (both gated by LogTreeNode.canApplyAgain): a TOP-LEVEL inference row
   *  ([node.raw] = whole entry) and a per-element widget / per-path workflow child row ([node.applyRaw]
   *  plus [node.applyItemName] / [node.applyNodeName]). A `chat` / `reply` node never reaches this. */
  onApplyAgain(node: LogNode): void {
    // Re-applying always targets the form the designer has open — never a foreign form's log.
    if (!this.isShowingCurrentForm) {
      return;
    }
    if (node.raw) {
      this.applyAgain.emit(node.raw);
      return;
    }
    if (!node.applyRaw) {
      return;
    }
    const payload: Record<string, unknown> = { ...node.applyRaw };
    if (node.applyItemName) {
      payload["itemName"] = node.applyItemName;
    }
    if (node.applyNodeName) {
      payload["nodeName"] = node.applyNodeName;
    }
    // The extra "element only" button: forward the flag so the backend skips the logged children.
    if (node.withoutChildren) {
      payload["withoutChildren"] = true;
    }
    this.applyAgain.emit(payload);
  }
  // #endregion Per-entry "apply again" (localization + event forwarding)

  /** Track function for the `*ngFor` over the log entries. */
  trackById(_index: number, node: LogNode): string {
    return node.id;
  }

  // #region Tree building
  private buildTree(logs: Array<Record<string, unknown>>): LogNode[] {
    return logs.map((entry, index) => {
      const entryId = `entry-${String(entry["id"] ?? index)}`;
      // Persisted sensitive checks are keyed by the NUMERIC entry id (the backend stores `logEntryId`
      // as a number), so the review names are filed under that same key the marking and the checkbox
      // use. Filing them under `entry-<id>` made every later lookup miss.
      const checkKey = this.numericEntryId(entryId);
      // Reset/hardcode the review requirement of THIS entry (see [reviewNamesOf]).
      const reviewNames = this.reviewNamesOf(entry);
      if (reviewNames.length > 0) {
        this.hardcodedReviewByEntry.set(checkKey, reviewNames);
      } else {
        this.hardcodedReviewByEntry.delete(checkKey);
      }
      const prompt = String(entry["prompt"] ?? "");
      const inferenceTs = this.formatTimestamp(String(entry["ts"] ?? ""));
      const inferenceUser = String(entry["username"] ?? "");
      const modelLabel = this.formatModelName(String(entry["modelId"] ?? ""));
      // The user's AI reply, when this run produced a chat answer: stored as JSON
      // {"text":"...","matomoStats":{...}}. It is rendered as a Markdown (and charts) reply node.
      const chatReply = entry["chatReply"];
      const cr = chatReply && typeof chatReply === "object" ? (chatReply as Record<string, unknown>) : null;
      // Chat-only entries (a chat question WITHOUT a form/workflow change) render as a dedicated
      // chat entry whose children are EXACTLY the question and the reply — the reply unfolding
      // shows it as rendered Markdown (and charts from the attached statistics) with copy buttons,
      // and the topmost icon is the CodBi logo.
      if (cr && !entry["form"] && !entry["workflow"]) {
        const chatChildren: LogNode[] = [
          {
            id: `${entryId}-question`,
            kind: "param-item",
            label: "Question",
            value: prompt,
            multiline: prompt.includes("\n"),
          },
          this.buildReplyNode(cr, entryId),
        ];
        const chatTrips = Array.isArray(entry["trips"]) ? (entry["trips"] as Array<Record<string, unknown>>) : [];
        if (chatTrips.length > 0) {
          chatChildren.push(this.buildTripsNode(chatTrips, entryId));
        }
        return {
          id: entryId,
          kind: "chat",
          codbi: true,
          label: inferenceTs,
          userLabel: inferenceUser,
          modelLabel,
          badge: [
            this.formatTokenSplit(Number(entry["tokensIn"] ?? 0), Number(entry["tokensOut"] ?? 0)) ||
              this.formatTokens(Number(entry["tokens"] ?? 0)),
            this.formatEntryCost(Number(entry["cost"] ?? 0), String(entry["currency"] ?? "")),
          ]
            .filter(Boolean)
            .join(" \u00B7 "),
          ts: String(entry["ts"] ?? ""),
          raw: entry,
          children: chatChildren,
          expanded: false,
        };
      }
      const children: LogNode[] = [
        {
          id: `${entryId}-prompt`,
          kind: "prompt",
          label: "Prompt",
          value: prompt,
          expanded: false,
        },
      ];
      // Mixed "instructions + question" runs keep their normal form/workflow rendering but ALSO
      // expose the reply (rendered as Markdown / charts), so the log shows both the change AND the
      // answer.
      if (cr) {
        children.push(this.buildReplyNode(cr, entryId));
      }
      // Show the clarifying questions the AI asked and the answers it received (if any).
      const clarification = entry["clarification"];
      if (Array.isArray(clarification) && clarification.length > 0) {
        children.push(this.buildClarificationNode(clarification as Array<Record<string, unknown>>, entryId));
      }
      const form = entry["form"] as Record<string, unknown> | undefined;
      // A LOCAL CodBi element commit ("codbi-local-element"): the stored `form` payload holds only
      // the element definition (no widgets/classes/attributes), so it is rendered as its own row
      // instead of an empty "Form" node.
      const localElementEntry =
        form && typeof form["localElement"] === "object" && form["localElement"] !== null
          ? (form["localElement"] as Record<string, unknown>)
          : undefined;
      if (localElementEntry) {
        // Everything that was WRITTEN is shown (and copyable): the recorded documentation entry, its
        // typed parameter metadata and the complete JavaScript. Without this the entry only showed
        // "created · with code", so the stored definition could not be inspected or copied from the log.
        const recorded =
          localElementEntry["restore"] && typeof localElementEntry["restore"] === "object"
            ? (localElementEntry["restore"] as Record<string, unknown>)
            : {};
        const stored =
          recorded["entry"] && typeof recorded["entry"] === "object"
            ? (recorded["entry"] as Record<string, unknown>)
            : {};
        /** Any recorded value as displayable text (objects/arrays as pretty JSON). */
        const asText = (value: unknown): string => {
          if (value === undefined || value === null) {
            return "";
          }
          if (typeof value === "string") {
            return value;
          }
          if (typeof value === "number" || typeof value === "boolean") {
            return String(value);
          }
          return JSON.stringify(value, null, 2);
        };
        /** One copyable `label → value` row, omitted when the value is empty. */
        const row = (key: string, label: string, value: unknown, multiline = false): LogNode | null => {
          const text = asText(value);
          if (text.trim() === "") {
            return null;
          }
          return {
            id: `${entryId}-localelement-${key}`,
            kind: "param-item",
            label,
            value: text,
            multiline,
            expanded: false,
          };
        };
        // The manager stores the short description per language — show each language on its own line.
        const summary = stored["Summary"];
        const summaryText =
          summary && typeof summary === "object" && !Array.isArray(summary)
            ? ["en", "de", "it"]
                .map((lang) => {
                  const text = asText((summary as Record<string, unknown>)[lang]);
                  return text.trim() === "" ? "" : `${lang}: ${text}`;
                })
                .filter((line) => line !== "")
                .join("\n") || asText(summary)
            : asText(summary);
        const details = [
          row("name", "Name", localElementEntry["name"]),
          row("kind", "Kind", localElementEntry["kind"]),
          row("description", "Description", stored["Description"], true),
          row("summary", "Summary", summaryText, true),
          row("condensed", "CondensedPrompt", stored["CondensedPrompt"], true),
          row("detailed", "DetailedPrompt", stored["DetailedPrompt"], true),
          row("parameter", "Parameter", stored["Parameter"], true),
          row("parameter-meta", "parameters (typed)", stored["parameters"], true),
          row("types", "supportedFormelementtypes", stored["supportedFormelementtypes"], true),
          // The JavaScript LAST: it is the longest row, so nothing important hides below it.
          row("code", "Code", recorded["code"], true),
        ].filter((node): node is LogNode => node !== null);
        const restoreApiDoc = entry["apiDocRestorable"] === true;
        const localNode: LogNode = {
          id: `${entryId}-localelement`,
          kind: "func",
          codbi: true,
          label: `Local ${String(localElementEntry["kind"] ?? "element")}`,
          idTag: String(localElementEntry["name"] ?? ""),
          value: [
            String(localElementEntry["action"] ?? "created"),
            localElementEntry["hasCode"] === true ? "with code" : "",
          ]
            .filter(Boolean)
            .join(" \u00b7 "),
          // Only an entry that carries the COMPLETE payload can be written back; older entries (recorded
          // before the payload was stored) get no restore button.
          restoreApiDoc,
          children: details,
          expanded: false,
        };
        // An AI-drafted local element defines JavaScript that runs in EVERY session of the installation,
        // so this row is ALWAYS "to be checked" — red border + verification checkbox, and once the user
        // ticked it, the ticked checkbox with the "checked by … on …" badge.
        this.applyReviewMarking(localNode, checkKey, reviewNames);
        children.push(localNode);
      } else if (form) {
        // The form items that are CONTAINERS in the entry (their logged children sit beneath them);
        // only those get the extra "element only (without children)" re-apply button.
        const containerItems = new Set<string>(
          Array.isArray(entry["containerItems"]) ? (entry["containerItems"] as string[]) : [],
        );
        children.push(this.buildFormNode(form, entryId, entry, containerItems));
      }
      const workflow = entry["workflow"];
      if (Array.isArray(workflow) && workflow.length > 0) {
        // The workflow paths the entry can re-create individually (each carries a stored task spec,
        // exposed as `workflowItemNames`). The per-node button is offered ONLY for these names — an
        // older entry (recorded before the spec payload existed) has no such array and therefore
        // gets no workflow re-apply button.
        const workflowItemNames = new Set<string>(
          Array.isArray(entry["workflowItemNames"]) ? (entry["workflowItemNames"] as string[]) : [],
        );
        children.push(
          this.buildWorkflowNode(workflow as Array<Record<string, unknown>>, entryId, entry, workflowItemNames),
        );
      }
      // Per-inference token/cost breakdown: one node per AI call the run made (see buildTripsNode).
      const trips = entry["trips"];
      if (Array.isArray(trips) && trips.length > 0) {
        children.push(this.buildTripsNode(trips as Array<Record<string, unknown>>, entryId));
      }
      return {
        id: entryId,
        kind: "inference",
        label: inferenceTs,
        userLabel: inferenceUser,
        modelLabel,
        badge: [
          this.formatTokenSplit(Number(entry["tokensIn"] ?? 0), Number(entry["tokensOut"] ?? 0)) ||
            this.formatTokens(Number(entry["tokens"] ?? 0)),
          this.formatEntryCost(Number(entry["cost"] ?? 0), String(entry["currency"] ?? "")),
        ]
          .filter(Boolean)
          .join(" \u00B7 "),
        ts: String(entry["ts"] ?? ""),
        value: prompt,
        raw: entry,
        children,
        expanded: false,
      };
    });
  }

  /** Builds a "Reply" tree node from a stored chat reply (JSON {"text":"...","matomoStats":{...}}).
   *  The node renders the answer as Markdown (with copy buttons) and, when statistics were
   *  attached, provides the data + canvas token for the draggable chart viewer. */
  private buildReplyNode(cr: Record<string, unknown>, entryId: string): LogNode {
    const replyText = String(cr["text"] ?? "");
    const stats = cr["matomoStats"] as Record<string, unknown> | undefined;
    const viewerToken = `cb-log-viewer-${Date.now()}-${this.viewerChartSeq++}`;
    return {
      id: `${entryId}-reply`,
      kind: "reply",
      label: "Reply",
      value: replyText,
      chatReplyText: replyText,
      chatStats:
        stats && typeof stats === "object" && Object.keys(stats).length > 0 ? (stats as Record<string, unknown>) : null,
      chatViewerToken: viewerToken,
      expanded: false,
    };
  }

  /** Turns a stored model id (e.g. "ext-specialist:cerebras") into a readable model name. */
  private formatModelName(modelId: string): string {
    const m = (modelId ?? "").trim();
    if (!m) return "";
    const lower = m.toLowerCase();
    if (lower === "standard") return "Standard";
    if (lower === "thinking") return "Thinking";
    const ext = m.match(/^ext-specialist:(.+)$/i);
    if (ext) return `External: ${this.capitalize(ext[1])}`;
    const spec = m.match(/^specialist:(.+)$/i);
    if (spec) return `Specialist: ${this.capitalize(spec[1])}`;
    return m;
  }

  private capitalize(s: string): string {
    return s.length > 0 ? s.charAt(0).toUpperCase() + s.slice(1) : s;
  }

  /** Builds the "Clarification" section: the questions the AI asked and the answers it got. */
  private buildClarificationNode(clarification: Array<Record<string, unknown>>, entryId: string): LogNode {
    const children: LogNode[] = clarification.map((turn, i) => {
      const baseId = `${entryId}-clarification-${i}`;
      const q = String(turn["question"] ?? "");
      const a = String(turn["answer"] ?? "");
      const attachment = turn["attachmentName"] ? String(turn["attachmentName"]) : "";
      // The question is already shown in the parent node's label (`Q{n}: <question>`), so it is
      // NOT repeated as a separate child — only the answer (and an optional attachment) go below.
      const turnChildren: LogNode[] = [{ id: `${baseId}-a`, kind: "param-item", label: "Answer", value: a }];
      if (attachment) {
        turnChildren.push({
          id: `${baseId}-attachment`,
          kind: "param-item",
          label: "Attachment",
          value: attachment,
        });
      }
      return {
        id: baseId,
        kind: "node",
        label: `Q${i + 1}: ${q || "(question)"}`,
        // The question text may contain multiple questions and "- option" lines (separated by
        // newlines) — keep those line breaks visible in the label.
        multiline: true,
        children: turnChildren,
        expanded: false,
      };
    });
    return {
      id: `${entryId}-clarification`,
      kind: "section",
      label: `Clarification (${clarification.length})`,
      children,
      expanded: false,
    };
  }

  /**
   * Builds the "Inference trips" section: one node per AI call of the run, so a run's TOTAL token
   * count becomes attributable instead of being a single opaque number. This is what makes the
   * difference between two runs visible — e.g. a run that paid the clarification prompt twice (2
   * rounds) plus pass-1 and pass-2 versus a run with a single round, or a run that additionally paid
   * a forced final pass.
   *
   * The trips are ordered by INPUT tokens descending (biggest cost driver first) and the section
   * label carries the summed input/output split as a cross-check against the run's total.
   *
   * `cachedIn` (when the provider reported it) is the prompt-cache hit of that call — the
   * cache-friendly prompt assembly (`AI_Assistant_PromptCaching`) is verifiable here instead of
   * being assumed. The per-trip cost is an UPPER bound in that case, because it prices every prompt
   * token at the full input rate.
   */
  private buildTripsNode(trips: Array<Record<string, unknown>>, entryId: string): LogNode {
    const totalIn = trips.reduce((sum, t) => sum + Number(t["tokensIn"] ?? 0), 0);
    const totalOut = trips.reduce((sum, t) => sum + Number(t["tokensOut"] ?? 0), 0);
    const totalCached = this.tripsCachedIn(trips);
    const nodes: Array<{ node: LogNode; tokensIn: number }> = trips.map((trip, i) => {
      const model = this.formatModelName(String(trip["modelId"] ?? ""));
      const cost = this.formatEntryCost(Number(trip["cost"] ?? 0), String(trip["currency"] ?? ""));
      const chars = this.formatCharSplit(Number(trip["promptChars"] ?? 0), Number(trip["completionChars"] ?? 0));
      const cachedIn = Number(trip["cachedIn"] ?? 0);
      return {
        node: {
          id: `${entryId}-trip-${i}`,
          kind: "param-item",
          label: String(trip["phase"] ?? "") || `Trip ${i + 1}`,
          value: [
            this.formatTokenSplit(Number(trip["tokensIn"] ?? 0), Number(trip["tokensOut"] ?? 0)),
            cachedIn > 0 ? `cached in ${cachedIn}` : "",
            chars,
            model,
            cost,
          ]
            .filter(Boolean)
            .join(" \u00B7 "),
        },
        tokensIn: Number(trip["tokensIn"] ?? 0),
      };
    });
    nodes.sort((a, b) => b.tokensIn - a.tokensIn);
    return {
      id: `${entryId}-trips`,
      kind: "section",
      label: `Inference trips (${trips.length})\u2009\u2014\u2009${this.formatTokenSplit(totalIn, totalOut)}${totalCached > 0 ? `\u2009\u2014\u2009cached in ${totalCached}` : ""}`,
      children: nodes.map((x) => x.node),
      expanded: false,
    };
  }

  /** Whether any inference trip (its phase or model) matches [q]. */
  private tripsMatch(trips: Array<Record<string, unknown>>, q: string): boolean {
    return trips.some(
      (trip) =>
        String(trip["phase"] ?? "")
          .toLowerCase()
          .includes(q) ||
        String(trip["modelId"] ?? "")
          .toLowerCase()
          .includes(q),
    );
  }

  /** Total provider-reported prompt-cache hit of a run's trips (0 when the provider reported none). */
  private tripsCachedIn(trips: Array<Record<string, unknown>>): number {
    return trips.reduce((sum, t) => sum + Number(t["cachedIn"] ?? 0), 0);
  }

  private buildFormNode(
    form: Record<string, unknown>,
    entryId: string,
    entry: Record<string, unknown>,
    containerItems: Set<string>,
  ): LogNode {
    const children: LogNode[] = [];
    const created = (form["widgetsCreated"] as Array<Record<string, unknown>> | undefined) ?? [];
    const removed = (form["widgetsRemoved"] as Array<Record<string, unknown>> | undefined) ?? [];
    const classes = (form["classesSet"] as Array<Record<string, unknown>> | undefined) ?? [];
    const attributes = (form["attributesSet"] as Array<Record<string, unknown>> | undefined) ?? [];
    const variables = (form["variablesSet"] as Array<Record<string, unknown>> | undefined) ?? [];

    // Group the classes/attributes by widget name so they can be nested under the widgets.
    const classesByWidget = new Map<string, string[]>();
    const attributesByWidget = new Map<string, Array<Record<string, unknown>>>();
    const classNameByWidget = new Map<string, string>();
    for (const entry of classes) {
      const name = String(entry["widget"] ?? "");
      if (!name) continue;
      classesByWidget.set(name, Array.isArray(entry["classes"]) ? (entry["classes"] as string[]) : []);
      classNameByWidget.set(name, String(entry["className"] ?? ""));
    }
    for (const entry of attributes) {
      const name = String(entry["widget"] ?? "");
      if (!name) continue;
      attributesByWidget.set(
        name,
        Array.isArray(entry["attributes"]) ? (entry["attributes"] as Array<Record<string, unknown>>) : [],
      );
      classNameByWidget.set(name, String(entry["className"] ?? "") || (classNameByWidget.get(name) ?? ""));
    }

    const createdNames = new Set(created.map((w) => String(w["name"])));
    const removedNames = new Set(removed.map((w) => String(w["name"])));
    // Widgets that already existed but had classes/attributes changed by the AI.
    const changedNames = [...new Set([...classesByWidget.keys(), ...attributesByWidget.keys()])].filter(
      (name) => !createdNames.has(name) && !removedNames.has(name),
    );

    if (created.length > 0) {
      children.push({
        id: `${entryId}-created`,
        kind: "section",
        label: `Widgets created (${created.length})`,
        children: created.map((widget, i) =>
          this.widgetDetailsNode(
            widget,
            `${entryId}-created-${i}`,
            classesByWidget.get(String(widget["name"])) ?? [],
            attributesByWidget.get(String(widget["name"])) ?? [],
            entry,
            containerItems,
          ),
        ),
        expanded: false,
      });
    }
    if (removed.length > 0) {
      children.push({
        id: `${entryId}-removed`,
        kind: "section",
        label: `Widgets removed (${removed.length})`,
        children: removed.map((widget, i) => this.widgetNode(widget, `${entryId}-removed-${i}`)),
        expanded: false,
      });
    }
    if (changedNames.length > 0) {
      children.push({
        id: `${entryId}-changed`,
        kind: "section",
        label: `Widgets changed (${changedNames.length})`,
        children: changedNames.map((name, i) => {
          const widget = { name, className: classNameByWidget.get(name) ?? "" } as Record<string, unknown>;
          return this.widgetDetailsNode(
            widget,
            `${entryId}-changed-${i}`,
            classesByWidget.get(name) ?? [],
            attributesByWidget.get(name) ?? [],
            entry,
            containerItems,
          );
        }),
        expanded: false,
      });
    }
    if (variables.length > 0) {
      children.push({
        id: `${entryId}-variables`,
        kind: "section",
        label: `Global variables set (${variables.length})`,
        children: variables.map((variable, i) => {
          const name = String(variable["name"] ?? "");
          const value = String(variable["value"] ?? "");
          return {
            id: `${entryId}-variables-${i}`,
            kind: "var",
            label: variable["removed"] ? `Remove ${name}` : `${name} = ${value}`,
            raw: variable as Record<string, unknown>,
          };
        }),
        expanded: false,
      });
    }
    return { id: `${entryId}-form`, kind: "section", label: "Form", children, expanded: false };
  }

  /**
   * A widget node: the element TYPE is the label, the technical element id is the [LogNode.idTag]
   * badge (rendered as a darkorange rounded box). Previously both were packed into one
   * `Type "id"` string, which hid the id behind the type name.
   */
  private widgetNode(widget: Record<string, unknown>, id: string): LogNode {
    const className = String(widget["className"] ?? "");
    const name = String(widget["name"] ?? "");
    if (!className) return { id, kind: "widget", label: name || "Widget" };
    return { id, kind: "widget", label: className, idTag: name || undefined };
  }

  /**
   * Whether a CSS class name belongs to a CodBi standard configuration. Recognizes the system
   * class-name prefixes (`CodBi_` / `AI_`) as well as every class defined by a standard
   * configuration in the local API doc manager (`window.CodbiPluginData.detStandards[].classes`).
   */
  private isCodbiClass(name: string): boolean {
    if (name.startsWith("CodBi_") || name.startsWith("AI_")) return true;
    const standards = (window as unknown as Record<string, unknown>)["CodbiPluginData"] as
      | Record<string, unknown>
      | undefined;
    const detStandards = standards?.["detStandards"] as Record<string, Record<string, unknown>> | undefined;
    if (!detStandards) return false;
    for (const standard of Object.values(detStandards)) {
      const classes = standard?.["classes"] as Record<string, string> | undefined;
      if (classes && Object.prototype.hasOwnProperty.call(classes, name)) return true;
    }
    return false;
  }

  /** A widget node whose Classes, Config and Attributes are nested as its sub-elements. */
  private widgetDetailsNode(
    widget: Record<string, unknown>,
    id: string,
    classes: string[],
    attributes: Array<Record<string, unknown>>,
    applyEntryRaw?: Record<string, unknown>,
    containerItems?: Set<string>,
  ): LogNode {
    const children: LogNode[] = [];
    // Top-level "Classes" node holding all CSS classes that are set on the element.
    if (classes.length > 0) {
      children.push({
        id: `${id}-classes`,
        kind: "section",
        label: `Classes (${classes.length})`,
        children: classes.map((cls, i) => ({
          id: `${id}-classes-${i}`,
          kind: "class",
          label: cls,
          // Flag CodBi classes so the tree can render a distinct (CodBi) icon for them.
          codbi: this.isCodbiClass(cls),
        })),
        expanded: false,
      });
    }
    // "Config" — the regular formcycle configuration attributes the AI generated/changed.
    const configAttributes = attributes.filter((a) => a["codbi"] !== true);
    if (configAttributes.length > 0) {
      children.push({
        id: `${id}-config`,
        kind: "section",
        label: `Config (${configAttributes.length})`,
        children: this.buildAttributeNodes(configAttributes, `${id}-config`),
        expanded: false,
      });
    }
    // "Attributes" — the CodBi attributes (data-cb-func / data-cb-*) the AI set on the element.
    const codbiAttributes = attributes.filter((a) => a["codbi"] === true);
    if (codbiAttributes.length > 0) {
      children.push({
        id: `${id}-attrs`,
        kind: "section",
        label: `Attributes (${codbiAttributes.length})`,
        children: this.buildAttributeNodes(codbiAttributes, `${id}-attrs`),
        expanded: false,
      });
    }
    const className = String(widget["className"] ?? "");
    const name = String(widget["name"] ?? "");
    // Type as the label, id as the badge — same convention as [widgetNode].
    const label = className || name || "Widget";
    const idTag = className && name ? name : undefined;
    // A created/changed widget offers the per-element re-apply button; its scope is the element's
    // technical NAME (the backend `item` param). Removed widgets never pass [applyEntryRaw], so they
    // get no button.
    const applyScope = applyEntryRaw
      ? {
          applyRaw: applyEntryRaw,
          applyItemName: name || undefined,
          // A container also gets the extra "element only" button (its logged children are separate
          // items, so re-applying it alone is a meaningful, distinct action).
          applyContainer: !!name && containerItems?.has(name) === true,
        }
      : {};
    return { id, kind: "widget", label, idTag, children, expanded: false, ...applyScope };
  }

  /** Converts a widget's attribute list into tree nodes (special data-cb-func / data-cb-* handling). */
  private buildAttributeNodes(attributes: Array<Record<string, unknown>>, baseId: string): LogNode[] {
    const result: LogNode[] = [];
    attributes.forEach((attribute, i) => {
      const kind = String(attribute["kind"] ?? "attr");
      const childChildren: LogNode[] = [];
      // A data-cb-func node unfolds to show the CodBi parameters used by the functionality.
      if (kind === "func" && Array.isArray(attribute["params"])) {
        const params = attribute["params"] as Array<Record<string, unknown>>;
        params.forEach((param, pi) => {
          childChildren.push({
            id: `${baseId}-${i}-p${pi}`,
            kind: String(param["kind"] ?? "param"),
            label: String(param["name"] ?? ""),
            value: String(param["value"] ?? ""),
          });
        });
      }
      result.push({
        id: `${baseId}-${i}`,
        kind,
        label: String(attribute["name"] ?? ""),
        value: String(attribute["value"] ?? ""),
        // Propagate the CodBi flag so functionality (func) nodes render the CodBi logo icon.
        codbi: attribute["codbi"] === true,
        children: childChildren,
        expanded: false,
      });
    });
    return result;
  }

  private buildWorkflowNode(
    workflow: Array<Record<string, unknown>>,
    entryId: string,
    entry: Record<string, unknown>,
    workflowItemNames: Set<string>,
  ): LogNode {
    const children: LogNode[] = [];
    workflow.forEach((element, i) => {
      const baseId = `${entryId}-workflow-${i}`;
      const childChildren: LogNode[] = [];
      // This path's task NAME — the re-apply scope. The button is offered only when the entry
      // carries a stored spec for it (see [workflowItemNames]); an older entry has none.
      const pathName = String(element["name"] ?? "");
      const applyScope =
        pathName && workflowItemNames.has(pathName) ? { applyRaw: entry, applyNodeName: pathName } : {};

      if (Array.isArray(element["elements"])) {
        // New path-based format: { name, trigger, elements, status }.
        // Trigger
        const trigger = element["trigger"] as Record<string, unknown> | undefined;
        const triggerChildren: LogNode[] = [];
        if (trigger) {
          const triggerType = String(trigger["type"] ?? "");
          if (triggerType) {
            triggerChildren.push({
              id: `${baseId}-trigger-type`,
              kind: "param-item",
              label: "Type",
              value: triggerType,
            });
          }
          const triggerParams = (trigger["params"] ?? {}) as Record<string, unknown>;
          for (const [key, value] of Object.entries(triggerParams)) {
            triggerChildren.push({
              id: `${baseId}-trigger-${key}`,
              kind: "param-item",
              label: key,
              value: typeof value === "object" && value !== null ? JSON.stringify(value) : String(value),
            });
          }
        }
        childChildren.push({
          id: `${baseId}-trigger`,
          kind: "section",
          label: "Trigger",
          children: triggerChildren,
          expanded: false,
        });

        // Path elements
        const elements = element["elements"] as Array<Record<string, unknown>>;
        const elementChildren: LogNode[] = elements.map((el, ei) => {
          const elChildren: LogNode[] = [];
          const params = (el["params"] ?? {}) as Record<string, unknown>;
          for (const [key, value] of Object.entries(params)) {
            elChildren.push(...this.workflowParamNodes(key, value, `${baseId}-elem-${ei}-${key}`, 0));
          }
          const blocked = params["blockedSql"] === true;
          const blockedReasons = Array.isArray(params["blockedSqlReasons"])
            ? (params["blockedSqlReasons"] as string[]).filter((r): r is string => typeof r === "string")
            : [];
          return {
            id: `${baseId}-elem-${ei}`,
            kind: "node",
            label: `${String(el["nodeType"] ?? "")} "${String(el["name"] ?? "")}"`,
            children: elChildren,
            expanded: false,
            ...applyScope,
            ...(blocked ? { blockedSql: true, blockedSqlReasons: blockedReasons } : {}),
          };
        });
        childChildren.push({
          id: `${baseId}-elements`,
          kind: "section",
          label: `Path elements (${elementChildren.length})`,
          children: elementChildren,
          expanded: false,
        });

        // Status
        const status = element["status"] as Record<string, unknown> | undefined;
        const statusChildren: LogNode[] = [];
        if (status) {
          const stateName = String(status["endpointState"] ?? "");
          const stateType = String(status["endpointType"] ?? "");
          if (stateName)
            statusChildren.push({ id: `${baseId}-status-state`, kind: "param-item", label: "State", value: stateName });
          if (stateType)
            statusChildren.push({ id: `${baseId}-status-type`, kind: "param-item", label: "Type", value: stateType });
          const stateProps = (status["stateProperties"] ?? {}) as Record<string, unknown>;
          for (const [key, value] of Object.entries(stateProps)) {
            statusChildren.push({
              id: `${baseId}-status-${key}`,
              kind: "param-item",
              label: key,
              value: typeof value === "object" && value !== null ? JSON.stringify(value) : String(value),
            });
          }
        }
        childChildren.push({
          id: `${baseId}-status`,
          kind: "section",
          label: "Status",
          children: statusChildren,
          expanded: false,
        });

        children.push({
          id: baseId,
          kind: "node",
          label: `Path "${String(element["name"] ?? "")}"`,
          children: childChildren,
          expanded: false,
          ...applyScope,
        });
      } else {
        // Legacy flat format: a single node with its parameters.
        const params = (element["params"] ?? {}) as Record<string, unknown>;
        const paramChildren: LogNode[] = [];
        for (const [key, value] of Object.entries(params)) {
          paramChildren.push(...this.workflowParamNodes(key, value, `${baseId}-${key}`, 0));
        }
        const blocked = params["blockedSql"] === true;
        const blockedReasons = Array.isArray(params["blockedSqlReasons"])
          ? (params["blockedSqlReasons"] as string[]).filter((r): r is string => typeof r === "string")
          : [];
        children.push({
          id: baseId,
          kind: "node",
          label: `${String(element["nodeType"] ?? "")} "${String(element["name"] ?? "")}"`,
          children: paramChildren,
          expanded: false,
          ...applyScope,
          ...(blocked ? { blockedSql: true, blockedSqlReasons: blockedReasons } : {}),
        });
      }
    });
    return {
      id: `${entryId}-workflow`,
      kind: "section",
      label: `Workflow (${workflow.length})`,
      children,
      expanded: false,
    };
  }

  /**
   * Recursively converts a workflow parameter value into readable tree nodes ("one property under
   * another"), so nested structures like `_childNodes` / `nodeParams` / `attributes` render as
   * expandable nodes instead of one dense JSON string.
   *
   * @param depth 0 for the parameters of a workflow node; increases with each nesting level. The
   *   first few levels are auto-expanded so the structure is immediately readable.
   */
  private workflowParamNodes(key: string, value: unknown, baseId: string, depth: number): LogNode[] {
    if (value === null || typeof value !== "object") {
      return [{ id: baseId, kind: "param-item", label: key, value: String(value) }];
    }
    if (Array.isArray(value)) {
      if (value.length === 0) return [{ id: baseId, kind: "param-item", label: key, value: "[]" }];
      return value.map((item, i) => {
        const itemBase = `${baseId}-${i}`;
        if (item !== null && typeof item === "object") {
          const itemObj = item as Record<string, unknown>;
          const childLabel = String(itemObj["nodeType"] ?? itemObj["name"] ?? itemObj["key"] ?? `${key}[${i}]`);
          return {
            id: itemBase,
            kind: "node",
            label: childLabel,
            children: this.objectParamNodes(itemObj, itemBase, depth + 1),
            expanded: depth <= 2,
          };
        }
        return { id: itemBase, kind: "param-item", label: `${key}[${i}]`, value: String(item) };
      });
    }
    return [
      {
        id: baseId,
        kind: "section",
        label: key,
        children: this.objectParamNodes(value as Record<string, unknown>, baseId, depth + 1),
        expanded: depth <= 2,
      },
    ];
  }

  /** Converts each key of an object into tree nodes (used for `nodeParams`, `attributes`, ...). */
  private objectParamNodes(obj: Record<string, unknown>, baseId: string, depth: number): LogNode[] {
    const nodes: LogNode[] = [];
    for (const [k, v] of Object.entries(obj)) {
      nodes.push(...this.workflowParamNodes(k, v, `${baseId}-${k}`, depth));
    }
    return nodes;
  }
  // #endregion Tree building

  // #region Expand / collapse all
  /** Expands the whole tree. */
  expandAll(): void {
    this.expandedAll = true;
    this.logs = this.setAllExpanded(this.logs, true);
    this.cdr.markForCheck();
  }

  /** Collapses the whole tree. */
  collapseAll(): void {
    this.expandedAll = false;
    this.logs = this.setAllExpanded(this.logs, false);
    this.cdr.markForCheck();
  }

  private setAllExpanded(nodes: LogNode[], expanded: boolean): LogNode[] {
    return nodes.map((node) => ({
      ...node,
      expanded,
      children:
        node.children && node.children.length > 0 ? this.setAllExpanded(node.children, expanded) : node.children,
    }));
  }

  /**
   * Expands every un-checked sensitive node and all of its ancestors (up to the top-level inference
   * rows), so the elements that still need attention are revealed in the tree at a glance. New node
   * objects are created so the OnPush recursive tree components re-render their `[open]` bindings.
   */
  expandSensitiveNodes(): void {
    this.logs = this.expandMatchingNodes(this.logs, (n) => n.sensitive === true);
    this.cdr.markForCheck();
  }

  /** Expands every blocked SQL node and all of its ancestors, so destructive statements are revealed. */
  expandBlockedSqlNodes(): void {
    this.logs = this.expandMatchingNodes(this.logs, (n) => n.blockedSql === true);
    this.cdr.markForCheck();
  }

  /** Expands every checked (acknowledged) sensitive node and all of its ancestors. */
  expandCheckedSensitiveNodes(): void {
    this.logs = this.expandMatchingNodes(this.logs, (n) => n.checked === true);
    this.cdr.markForCheck();
  }

  /** Returns a copy of [nodes] where every node matching [match] — or having a matching descendant —
   *  is marked as expanded (recursively, so the whole path down to each matching node is opened). */
  private expandMatchingNodes(nodes: LogNode[], match: (n: LogNode) => boolean): LogNode[] {
    return nodes.map((node) => {
      const children = node.children ? this.expandMatchingNodes(node.children, match) : node.children;
      const childHasMatch = children?.some((c) => c.expanded === true) ?? false;
      return { ...node, expanded: match(node) || childHasMatch, children };
    });
  }
  // #endregion Expand / collapse all
}
