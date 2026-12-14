// #region Imports
import {
  $,
  Callbacks,
  Editors,
  getJQuery,
  type IPropertyDescriptor,
  type TEditorCfg,
} from "@de-xima/fc-form-designer";
import { Constants } from "codbi-common";
import { i18n } from "./i18n.js";
import { openParameterValueEditorFor } from "./ParameterValueEditor.js";
// #endregion Imports

/**
 * Custom property editor for the **repository sync** section of the CodBi form panel.
 *
 * Renders the repository-URL input together with (to its RIGHT, in the same row):
 * - a **check status** action (magnifier icon) that asks the `CodBi_GitSync` servlet whether the
 *   form's designer JS/CSS and file-management files are up to date with the repository,
 * - a **pull** action (download icon) that writes the repository files into the form,
 * - a status badge (up to date / behind / not configured / error) and an inline error line.
 *
 * The input uses the CodBi visual language (darkorange border, transparent background), accepts only
 * URL-legal characters, validates on blur, and can be enlarged with ALT+X through the shared
 * {@link openParameterValueEditorFor} dialog (the same editor the form-element CodBi parameter
 * fields use).
 */

/** Editor type id for the repository-sync editor. */
export const CodbiGitSyncType =
  "com.github.xima_formcycle_entwicklerkreis.fc.plugin:fc-plugin-codbi:CodbiGitSync";

/** Prefix for the repository-sync debug logging in the browser console. */
const GIT_DEBUG_PREFIX = "[CodBi|GitSync]";

/** Writes a message to the browser console only when enabled via `localStorage.CODBI_GIT_DEBUG=1`. */
function gitDebug(...args: unknown[]): void {
  try {
    if (typeof window !== "undefined" && window.localStorage.getItem("CODBI_GIT_DEBUG") === "1") {
      // eslint-disable-next-line no-console
      console.log(GIT_DEBUG_PREFIX, ...args);
    }
  } catch {
    /* logging must never break the editor */
  }
}

/** Augments **@de-xima/fc-form-designer** so the editor is known to the {@link IEditorMap}. */
declare module "@de-xima/fc-form-designer" {
  export interface IEditorMap {
    [CodbiGitSyncType]: {
      descriptor: IPropertyDescriptor<typeof CodbiGitSyncType>;
      editor: CodbiGitSyncEditor;
      value: string;
    };
  }
}

/** Magnifier icon used by the "check status" button. */
const CHECK_ICON_SVG =
  '<svg viewBox="0 0 16 16" fill="none" stroke="currentColor" stroke-width="1.2" stroke-linecap="round" aria-hidden="true"><circle cx="7" cy="7" r="4.3"/><line x1="10.4" y1="10.4" x2="14" y2="14"/></svg>';

/** Download/into-tray icon used by the "pull" button. */
const PULL_ICON_SVG =
  '<svg viewBox="0 0 16 16" fill="none" stroke="currentColor" stroke-width="1.2" stroke-linecap="round" stroke-linejoin="round" aria-hidden="true"><path d="M8 2.5v7.5"/><path d="M4.7 7.2 8 10.5l3.3-3.3"/><path d="M3 13h10"/></svg>';

/** Maximize icon (box) used in the popup header control. */
const MAXIMIZE_ICON_SVG =
  '<svg viewBox="0 0 16 16" fill="none" stroke="currentColor" stroke-width="1.2" aria-hidden="true"><rect x="3" y="3" width="10" height="10" rx="1"/></svg>';

/** Restore / un-maximize icon (two overlapping boxes) used in the popup header control. */
const RESTORE_ICON_SVG =
  '<svg viewBox="0 0 16 16" fill="none" stroke="currentColor" stroke-width="1.2" aria-hidden="true"><rect x="2" y="2" width="9" height="9" rx="1"/><rect x="5" y="5" width="9" height="9" rx="1"/></svg>';

/** Close (×) icon used in the popup header control. */
const CLOSE_ICON_SVG =
  '<svg viewBox="0 0 16 16" fill="none" stroke="currentColor" stroke-width="1.2" stroke-linecap="round" aria-hidden="true"><path d="M3.5 3.5l9 9M12.5 3.5l-9 9"/></svg>';

/** Expand icon used in the inline "enlarge details" button. */
const EXPAND_ICON_SVG =
  '<svg viewBox="0 0 16 16" fill="none" stroke="currentColor" stroke-width="1.2" stroke-linecap="round" stroke-linejoin="round" aria-hidden="true"><path d="M2 7V2h5M9 14h5V9M2 9v5h5M14 7V2H9"/></svg>';

/** History icon used by the "previous versions" button. */
const VERSIONS_ICON_SVG =
  '<svg viewBox="0 0 16 16" fill="none" stroke="currentColor" stroke-width="1.2" stroke-linecap="round" stroke-linejoin="round" aria-hidden="true"><path d="M2.5 8a5.5 5.5 0 1 0 1.6-3.9L2.5 5.5"/><path d="M2.5 2.5v3h3"/><path d="M8 4.5V8l2.5 1.5"/></svg>';

/** Upload/into-tray icon used by the "push" button. */
const PUSH_ICON_SVG =
  '<svg viewBox="0 0 16 16" fill="none" stroke="currentColor" stroke-width="1.2" stroke-linecap="round" stroke-linejoin="round" aria-hidden="true"><path d="M8 10.5V3"/><path d="M4.7 5.8 8 2.5l3.3 3.3"/><path d="M3 13h10"/></svg>';

/** Category icon for the "changed" group (pencil/edit). */
const GROUP_CHANGED_ICON =
  '<svg viewBox="0 0 16 16" fill="none" stroke="currentColor" stroke-width="1.2" stroke-linecap="round" stroke-linejoin="round" aria-hidden="true"><path d="M11.3 2.7a1.4 1.4 0 0 1 2 2L5 13l-3 1 1-3 8.3-8.3z"/></svg>';

/** Category icon for the "added" group (plus in circle). */
const GROUP_ADDED_ICON =
  '<svg viewBox="0 0 16 16" fill="none" stroke="currentColor" stroke-width="1.2" stroke-linecap="round" aria-hidden="true"><circle cx="8" cy="8" r="6"/><path d="M8 5v6M5 8h6"/></svg>';

/** Category icon for the "removed" group (trash). */
const GROUP_REMOVED_ICON =
  '<svg viewBox="0 0 16 16" fill="none" stroke="currentColor" stroke-width="1.2" stroke-linecap="round" stroke-linejoin="round" aria-hidden="true"><path d="M2.5 4h11M6.5 2h3M5.5 4l.5 9h4l.5-9"/></svg>';

/** Minimum dialog dimensions (px) when a user resizes the popup. */
const MIN_DIALOG_W = 280;
const MIN_DIALOG_H = 180;

/** Distance (px) within which a dragged dialog snaps to a viewport edge. */
const SNAP_DISTANCE = 14;

/** Characters permitted in a URL (RFC 3986 plus the common unreserved set). */
const URL_CHAR_PATTERN = /^[A-Za-z0-9\-._~:/?#[\]@!$&'()*+,;=%]$/;

/** Self-contained stylesheet injected once per document (matches the CodBi darkorange look). */
const GIT_SYNC_CSS = `
.codbi-git-sync{display:flex;flex-direction:column;gap:2px;width:100%}
.codbi-git-sync__row{display:flex;flex-wrap:nowrap;align-items:center;gap:6px;width:100%}
.codbi-git-sync__input{flex:1 1 auto;min-width:0;box-sizing:border-box;padding:3px 6px;border:1px solid darkorange;border-radius:5px;background:rgba(255,255,255,.7);color:#172b4d;font:inherit;font-size:12px;outline:none}
.codbi-git-sync__input:hover{background-color:rgba(255,243,230,.75)}
.codbi-git-sync__input:focus{border-color:darkorange;box-shadow:0 0 0 2px rgba(255,140,0,.25)}
.codbi-git-sync__input--invalid{border-color:#c62828;box-shadow:0 0 0 2px rgba(198,40,40,.2)}
.codbi-git-sync__btn{flex:0 0 auto;display:inline-flex;align-items:center;justify-content:center;width:26px;height:26px;padding:0;border:1px solid darkorange;border-radius:0.5em;background:transparent;color:darkorange;cursor:pointer}
.codbi-git-sync__btn:hover:not(:disabled){box-shadow:0 0 0.5em darkorange}
.codbi-git-sync__btn:disabled{opacity:.45;cursor:default;box-shadow:none}
.codbi-git-sync__btn svg{display:block;width:15px;height:15px}
.codbi-git-sync__status{display:block;margin-top:2px;padding:4px 8px;border:1px solid #cbd5e1;border-radius:6px;box-shadow:0 1px 3px rgba(15,23,42,.2);font-weight:600;font-size:11px;line-height:1.3;transition:border-color .15s ease,box-shadow .15s ease}
.codbi-git-sync__error{color:#c62828;font-size:11px;line-height:1.3}
.codbi-git-sync__detail{margin-top:4px;padding:5px 8px;border:1px solid #cbd5e1;border-left:3px solid #b26a00;border-radius:4px;background:rgba(255,243,230,.4);font-size:11px;line-height:1.5}
.codbi-git-sync__detail-title{font-weight:600;color:#172b4d;margin-bottom:2px}
.codbi-git-sync__detail-date{color:#5b6b80;margin-top:2px}
.codbi-git-sync__detail-group{margin-top:2px}
.codbi-git-sync__detail-group-label{font-weight:600;color:#172b4d}
.codbi-git-sync__detail-list{margin:0;padding:0 0 0 14px;color:#172b4d}
.codbi-git-sync__detail-file{margin:0}
.codbi-git-sync__detail--missing{border-left-color:#c62828;background:rgba(198,40,40,.05)}
.codbi-git-sync__detail-head{display:flex;align-items:center;gap:8px}
.codbi-git-sync__detail-head .codbi-git-sync__detail-title{margin-bottom:0;flex:1 1 auto;min-width:0}
.codbi-git-sync__detail-expand{flex:0 0 auto;display:inline-flex;align-items:center;gap:4px;padding:2px 7px;border:1px solid #b26a00;border-radius:4px;background:transparent;color:#b26a00;cursor:pointer;font-size:10px;line-height:1.2}
.codbi-git-sync__detail-expand:hover{background:rgba(255,140,0,.15)}
.codbi-git-sync__detail-expand svg{display:block;width:11px;height:11px}
.codbi-git-sync__detail-summary{margin-top:2px;color:#172b4d}
.codbi-git-sync__overlay{position:fixed;inset:0;z-index:2147482999;background:rgba(15,23,42,.45);display:none}
.codbi-git-sync__overlay--open{display:block}
.codbi-git-sync__dialog{position:fixed;z-index:2147483000;left:0;top:0;width:50vw;height:50vh;min-width:280px;min-height:180px;display:flex;flex-direction:column;background:#fff;border:1px solid #b26a00;border-radius:8px;box-shadow:0 10px 40px rgba(15,23,42,.5);overflow:hidden;font-size:12px;color:#172b4d}
.codbi-git-sync__dialog--maximized{left:0!important;top:0!important;width:100vw!important;height:100vh!important;border-radius:0}
.codbi-git-sync__dialog-header{display:flex;align-items:center;gap:6px;padding:5px 8px;background:rgba(255,140,0,.14);border-bottom:1px solid #e6cdab;cursor:move;user-select:none;touch-action:none;flex:0 0 auto}
.codbi-git-sync__dialog-title{flex:1 1 auto;font-weight:700;color:#172b4d;white-space:nowrap;overflow:hidden;text-overflow:ellipsis}
.codbi-git-sync__dialog-btn{flex:0 0 auto;display:inline-flex;align-items:center;justify-content:center;width:24px;height:24px;padding:0;border:1px solid #b26a00;border-radius:5px;background:transparent;color:#b26a00;cursor:pointer}
.codbi-git-sync__dialog-btn:hover{background:rgba(255,140,0,.2)}
.codbi-git-sync__dialog-btn svg{display:block;width:14px;height:14px}
.codbi-git-sync__dialog-body{flex:1 1 auto;overflow:auto;padding:8px 12px}
.codbi-git-sync__dialog .codbi-git-sync__detail-title{font-size:13px}
.codbi-git-sync__dialog .codbi-git-sync__detail-group{margin-top:6px}
.codbi-git-sync__dialog .codbi-git-sync__detail-list{font-size:12px}
.codbi-git-sync__grip{position:absolute;z-index:2}
.codbi-git-sync__grip--n{top:0;left:8px;right:8px;height:6px;cursor:ns-resize}
.codbi-git-sync__grip--s{bottom:0;left:8px;right:8px;height:6px;cursor:ns-resize}
.codbi-git-sync__grip--e{top:8px;bottom:8px;right:0;width:6px;cursor:ew-resize}
.codbi-git-sync__grip--w{top:8px;bottom:8px;left:0;width:6px;cursor:ew-resize}
.codbi-git-sync__grip--ne{top:0;right:0;width:16px;height:16px;cursor:ne-resize}
.codbi-git-sync__grip--nw{top:0;left:0;width:16px;height:16px;cursor:nwse-resize}
.codbi-git-sync__grip--se{bottom:0;right:0;width:18px;height:18px;cursor:se-resize}
.codbi-git-sync__grip--sw{bottom:0;left:0;width:16px;height:16px;cursor:nesw-resize}
.codbi-git-sync__dialog--maximized .codbi-git-sync__grip{display:none}
.codbi-git-sync__dialog--maximized .codbi-git-sync__dialog-header{cursor:default}
.codbi-git-sync__dialog--docked .codbi-git-sync__grip{display:none}
.codbi-git-sync__dialog--docked{border-radius:0}
/* Pull-confirmation popup: same chrome as the detail popup, with a soft pop-in animation
   (opacity 0 -> 1, scale 1.1 -> 1 over .5s). */
.codbi-git-sync__dialog--confirm{animation:codbi-git-sync-pop .5s ease}
@keyframes codbi-git-sync-pop{from{opacity:0;transform:scale(1.1)}to{opacity:1;transform:scale(1)}}
.codbi-git-sync__dialog--confirm .codbi-git-sync__dialog-body{display:flex;flex-direction:column;align-items:center;text-align:center;padding:14px 16px}
.codbi-git-sync__confirm-group{display:flex;flex-direction:column;align-items:center;gap:4px;margin-top:14px;width:100%}
.codbi-git-sync__confirm-group-label{display:inline-flex;align-items:center;gap:6px;font-weight:700;color:#172b4d}
.codbi-git-sync__confirm-group-icon{display:inline-flex;width:16px;height:16px;color:#b26a00}
.codbi-git-sync__confirm-group-icon svg{display:block;width:16px;height:16px}
.codbi-git-sync__confirm-list{margin:4px 0 0;padding:0;color:#172b4d;list-style:none;display:flex;flex-direction:column;align-items:center;gap:5px}
.codbi-git-sync__confirm-list li{display:flex;align-items:center;gap:8px}
.codbi-git-sync__confirm-list input[type="checkbox"]{flex:0 0 auto;margin:0}
.codbi-git-sync__confirm-file{font-family:ui-monospace,SFMono-Regular,Consolas,"Liberation Mono",monospace;font-size:11px;word-break:break-all}
.codbi-git-sync__confirm-empty{color:#5b6b80;margin-top:8px}
.codbi-git-sync__file-badge{flex:0 0 auto;display:inline-flex;align-items:center;justify-content:center;min-width:36px;height:16px;padding:0 5px;border-radius:4px;font-size:9px;font-weight:700;letter-spacing:.4px;font-family:ui-monospace,SFMono-Regular,Consolas,monospace;text-transform:uppercase}
.codbi-git-sync__file-badge--js{background:#f0db4f;color:#323330}
.codbi-git-sync__file-badge--css{background:#2965f1;color:#fff}
.codbi-git-sync__file-badge--xml{background:#e8a33d;color:#fff}
.codbi-git-sync__file-badge--html{background:#e34c26;color:#fff}
.codbi-git-sync__file-badge--json{background:#6b7280;color:#fff}
.codbi-git-sync__file-badge--img{background:#7c4dff;color:#fff}
.codbi-git-sync__file-badge--file{background:#8b9cb3;color:#fff}
.codbi-git-sync__confirm-actions{flex:0 0 auto;display:flex;justify-content:flex-end;gap:8px;padding:8px 12px;border-top:1px solid #e6cdab;background:#fff}
.codbi-git-sync__confirm-btn{display:inline-flex;align-items:center;justify-content:center;padding:5px 12px;border:1px solid #b26a00;border-radius:5px;background:transparent;color:#b26a00;cursor:pointer;font-size:12px;font-weight:600}
.codbi-git-sync__confirm-btn:hover{background:rgba(255,140,0,.15)}
.codbi-git-sync__confirm-btn--primary{background:darkorange;color:#fff;border-color:darkorange}
.codbi-git-sync__confirm-btn--primary:hover{background:#e07c00}
/* Previous-versions picker. */
.codbi-git-sync__dialog--versions{width:60vw;height:70vh}
.codbi-git-sync__version-list{display:flex;flex-direction:column;gap:6px}
.codbi-git-sync__version-item{display:flex;flex-direction:column;gap:2px;text-align:left;padding:7px 9px;border:1px solid #cbd5e1;border-radius:6px;background:transparent;cursor:pointer;color:#172b4d}
.codbi-git-sync__version-item:hover{background:rgba(255,140,0,.1);border-color:darkorange}
.codbi-git-sync__version-sha{font-family:monospace;font-size:11px;color:#b26a00}
.codbi-git-sync__version-msg{font-size:12px;color:#172b4d;white-space:nowrap;overflow:hidden;text-overflow:ellipsis}
.codbi-git-sync__version-date{font-size:11px;color:#5b6b80}
/* Faint centered CodBi watermark behind the content of every git popup. */
.codbi-git-sync__dialog::after{content:"";position:absolute;inset:0;z-index:0;pointer-events:none;opacity:.07;background-image:var(--codbi-git-logo,none);background-repeat:no-repeat;background-position:center;background-size:180px auto}
.codbi-git-sync__dialog>.codbi-git-sync__dialog-header,
.codbi-git-sync__dialog>.codbi-git-sync__dialog-body,
.codbi-git-sync__dialog>.codbi-git-sync__confirm-actions{position:relative;z-index:1}
/* Professional detail popup: grouped lists with category icons + file-type badges. */
.codbi-git-sync__dialog .codbi-git-sync__detail-group{display:flex;flex-direction:column;gap:4px;margin-top:12px}
.codbi-git-sync__dialog .codbi-git-sync__detail-group-label{display:inline-flex;align-items:center;gap:6px;font-weight:700;color:#172b4d}
.codbi-git-sync__detail-group-icon{display:inline-flex;width:16px;height:16px;color:#b26a00}
.codbi-git-sync__detail-group-icon svg{display:block;width:16px;height:16px}
.codbi-git-sync__dialog .codbi-git-sync__detail-list{list-style:none;margin:0;padding:0;display:flex;flex-direction:column;gap:4px}
.codbi-git-sync__detail-file{display:flex;align-items:center;gap:8px;margin:0}
.codbi-git-sync__detail-file-name{font-family:ui-monospace,SFMono-Regular,Consolas,"Liberation Mono",monospace;font-size:11px;word-break:break-all}
.codbi-git-sync__detail-meta{margin-top:14px;padding-top:8px;border-top:1px dashed #e6cdab;color:#5b6b80}
`;

/** Absolute URL of the shared CodBi logo (`Symbol_CodBi.svg`), served through the plugin resource endpoint. */
function codbiLogoUrl(): string {
  const baseURL = `${window.location.href.split("/").slice(0, 4).join("/")}/`;
  const path = encodeURIComponent("/com/github/xima_formcycle_entwicklerkreis/fc/plugin/codbi/Symbol_CodBi.svg");
  return `${baseURL}plugin?name=Resource&Path=${path}`;
}

/** Ensures the self-contained stylesheet is present exactly once. */
function ensureGitSyncStyle(doc: Document): void {
  if (doc.head?.querySelector("style[data-codbi-git-sync]")) {
    return;
  }
  const style = doc.createElement("style");
  style.setAttribute("data-codbi-git-sync", "");
  style.textContent = GIT_SYNC_CSS;
  doc.head?.appendChild(style);
}

/** The repository-sync property editor. */
export class CodbiGitSyncEditor extends Editors.BaseEditor<typeof CodbiGitSyncType> {
  private readonly root: HTMLDivElement;
  private readonly input: HTMLInputElement;
  private readonly status: HTMLSpanElement;
  private readonly error: HTMLDivElement;
  private readonly detail: HTMLDivElement;
  private readonly checkButton: HTMLButtonElement;
  private readonly pullButton: HTMLButtonElement;
  private readonly pushButton: HTMLButtonElement;
  private value = "";
  private busy = false;
  private readonly popupMaximize: HTMLButtonElement;
  private readonly popupBody: HTMLDivElement;
  private readonly overlay: HTMLDivElement;
  private readonly dialog: HTMLDivElement;
  private popupOpen = false;
  private maximized = false;
  /** Viewport half the dialog is currently docked to after dragging it to a left/right border. */
  private snapped: "left" | "right" | null = null;
  /** Last floating (un-docked) geometry, restored when the dialog is dragged off a border. */
  private floating: { left: number; top: number; width: number; height: number } | null = null;
  private lastDetail: { behind: string[]; missing: string[]; date: string; formDate: string } | null = null;
  // Pull-confirmation popup (animated, draggable/resizable/maximizable like the detail popup).
  private readonly confirmOverlay: HTMLDivElement;
  private readonly confirmDialog: HTMLDivElement;
  private readonly confirmBody: HTMLDivElement;
  private readonly confirmOk: HTMLButtonElement;
  private readonly confirmMaximize: HTMLButtonElement;
  private confirmOpen = false;
  private confirmMaximized = false;
  // Previous-versions picker.
  private readonly versionsOverlay: HTMLDivElement;
  private readonly versionsDialog: HTMLDivElement;
  private readonly versionsBody: HTMLDivElement;
  private readonly versionsButton: HTMLButtonElement;
  private readonly versionsMaximize: HTMLButtonElement;
  private versionsOpen = false;
  private versionsMaximized = false;
  /** The repository ref the next confirmed pull should use (commit SHA when a version was chosen). */
  private pendingRef: string | null = null;

  constructor(config: TEditorCfg<IPropertyDescriptor<typeof CodbiGitSyncType>>) {
    super(config, "", "text");

    const root = document.createElement("div");
    root.className = "codbi-git-sync";
    ensureGitSyncStyle(document);

    const input = document.createElement("input");
    input.type = "text";
    input.className = "codbi-git-sync__input";
    input.placeholder = "https://<host>/<owner>/<repo>";
    input.spellcheck = false;
    input.title = `${i18n("designer.property.git_repo_url.tooltip")}\n${i18n("designer.widget.functionality.altX")}`;
    // Tag the input so the shared ALT+X large-value dialog can host it (same mechanism as the
    // form-element CodBi parameter fields).
    input.setAttribute("data-codbi-param", i18n("designer.property.git_repo_url"));
    input.setAttribute("data-codbi-func", i18n("designer.property.git_section"));
    input.addEventListener("input", () => this.onInput());
    input.addEventListener("change", () => {
      this.value = input.value;
      gitDebug("change -> value=", JSON.stringify(this.value), "propertyKey=", this.config.property);
      this.persist(this.config.property, this.value);
      void this.checkStatus();
    });
    input.addEventListener("blur", () => this.validate());
    input.addEventListener("keydown", (event) => {
      // ALT+X opens the large, wrapping value dialog (exactly like the CodBi parameter fields).
      if (event.altKey && event.key.toLowerCase() === "x") {
        event.preventDefault();
        openParameterValueEditorFor(input, root);
      }
    });
    this.input = input;

    const checkButton = document.createElement("button");
    checkButton.type = "button";
    checkButton.className = "codbi-git-sync__btn";
    checkButton.title = i18n("designer.git.check");
    checkButton.setAttribute("aria-label", i18n("designer.git.check"));
    checkButton.innerHTML = CHECK_ICON_SVG;
    checkButton.addEventListener("click", () => {
      void this.checkStatus();
    });
    this.checkButton = checkButton;

    const pullButton = document.createElement("button");
    pullButton.type = "button";
    pullButton.className = "codbi-git-sync__btn";
    pullButton.title = i18n("designer.git.pull");
    pullButton.setAttribute("aria-label", i18n("designer.git.pull"));
    pullButton.innerHTML = PULL_ICON_SVG;
    pullButton.addEventListener("click", () => {
      void this.pull();
    });
    this.pullButton = pullButton;

    const pushButton = document.createElement("button");
    pushButton.type = "button";
    pushButton.className = "codbi-git-sync__btn";
    pushButton.title = i18n("designer.git.push");
    pushButton.setAttribute("aria-label", i18n("designer.git.push"));
    pushButton.innerHTML = PUSH_ICON_SVG;
    pushButton.addEventListener("click", () => {
      void this.push();
    });
    this.pushButton = pushButton;

    const versionsButton = document.createElement("button");
    versionsButton.type = "button";
    versionsButton.className = "codbi-git-sync__btn";
    versionsButton.title = i18n("designer.git.versions");
    versionsButton.setAttribute("aria-label", i18n("designer.git.versions"));
    versionsButton.innerHTML = VERSIONS_ICON_SVG;
    versionsButton.addEventListener("click", () => {
      void this.loadVersions();
    });
    this.versionsButton = versionsButton;

    const status = document.createElement("span");
    status.className = "codbi-git-sync__status";
    status.hidden = true;
    this.status = status;

    const error = document.createElement("div");
    error.className = "codbi-git-sync__error";
    error.hidden = true;
    this.error = error;

    const detail = document.createElement("div");
    detail.className = "codbi-git-sync__detail";
    detail.hidden = true;
    this.detail = detail;

    // The input and the two icon buttons share ONE non-wrapping row (buttons sit to the RIGHT of the
    // field, never below it). The status badge sits on its OWN line, the error line underneath it,
    // and the detailed per-file status list (which files are behind/missing + the git version date)
    // sits below that again.
    const row = document.createElement("div");
    row.className = "codbi-git-sync__row";
    row.append(input, checkButton, pullButton, pushButton, versionsButton);
    root.append(row, status, error, detail);
    this.root = root;

    // Popup dialog. The compact inline detail box delegates its full rendering to this draggable,
    // resizable, snappable and maximizeable overlay so the per-file status can be inspected at a
    // much larger (up to full designer window) size.
    const overlay = document.createElement("div");
    overlay.className = "codbi-git-sync__overlay";
    const dialog = document.createElement("div");
    dialog.className = "codbi-git-sync__dialog";
    dialog.setAttribute("role", "dialog");
    dialog.setAttribute("aria-modal", "true");
    dialog.setAttribute(
      "aria-label",
      i18n("designer.git.detail.headline"),
    );
    const header = document.createElement("div");
    header.className = "codbi-git-sync__dialog-header";
    header.title = i18n("designer.git.detail.drag");
    const title = document.createElement("span");
    title.className = "codbi-git-sync__dialog-title";
    title.textContent = i18n("designer.git.detail.headline");
    header.append(title);
    const maximize = document.createElement("button");
    maximize.type = "button";
    maximize.className = "codbi-git-sync__dialog-btn";
    maximize.title = i18n("designer.git.detail.maximize");
    maximize.setAttribute("aria-label", i18n("designer.git.detail.maximize"));
    maximize.innerHTML = MAXIMIZE_ICON_SVG;
    maximize.addEventListener("click", () => {
      this.toggleMaximize();
    });
    this.popupMaximize = maximize;
    const close = document.createElement("button");
    close.type = "button";
    close.className = "codbi-git-sync__dialog-btn";
    close.title = i18n("designer.git.detail.close");
    close.setAttribute("aria-label", i18n("designer.git.detail.close"));
    close.innerHTML = CLOSE_ICON_SVG;
    close.addEventListener("click", () => {
      this.closePopup();
    });
    header.append(maximize, close);
    const body = document.createElement("div");
    body.className = "codbi-git-sync__dialog-body";
    this.popupBody = body;
    dialog.append(header, body);
    const gripEdges = [
      ["n", { n: true }],
      ["s", { s: true }],
      ["e", { e: true }],
      ["w", { w: true }],
      ["ne", { n: true, e: true }],
      ["nw", { n: true, w: true }],
      ["se", { s: true, e: true }],
      ["sw", { s: true, w: true }],
    ];
    for (const [dir, edges] of gripEdges) {
      const grip = document.createElement("div");
      grip.className = `codbi-git-sync__grip codbi-git-sync__grip--${dir}`;
      grip.title = i18n("designer.git.detail.resize");
      grip.addEventListener("pointerdown", (event) => {
        this.startResize(event, edges as { n?: boolean; s?: boolean; e?: boolean; w?: boolean });
      });
      dialog.append(grip);
    }
    header.addEventListener("pointerdown", (event) => {
      this.startDrag(event);
    });
    dialog.addEventListener("pointerdown", (event) => {
      event.stopPropagation();
    });
    overlay.addEventListener("pointerdown", (event) => {
      if (event.target === overlay) {
        this.closePopup();
      }
    });
    this.overlay = overlay;
    this.dialog = dialog;
    overlay.appendChild(dialog);
    document.body?.appendChild(overlay);

    // Pull-confirmation popup: asks for confirmation before the pull runs, showing the planned
    // changed / added / removed files. Same chrome as the detail popup (draggable, resizable,
    // maximizable) plus the animated pop-in declared in GIT_SYNC_CSS.
    const confirmOverlay = document.createElement("div");
    confirmOverlay.className = "codbi-git-sync__overlay";
    const confirmDialog = document.createElement("div");
    confirmDialog.className = "codbi-git-sync__dialog codbi-git-sync__dialog--confirm";
    confirmDialog.setAttribute("role", "dialog");
    confirmDialog.setAttribute("aria-modal", "true");
    confirmDialog.setAttribute("aria-label", i18n("designer.git.pull.confirmTitle"));
    const confirmHeader = document.createElement("div");
    confirmHeader.className = "codbi-git-sync__dialog-header";
    confirmHeader.title = i18n("designer.git.detail.drag");
    const confirmTitle = document.createElement("span");
    confirmTitle.className = "codbi-git-sync__dialog-title";
    confirmTitle.textContent = i18n("designer.git.pull.confirmTitle");
    confirmHeader.append(confirmTitle);
    const confirmMaximize = document.createElement("button");
    confirmMaximize.type = "button";
    confirmMaximize.className = "codbi-git-sync__dialog-btn";
    confirmMaximize.title = i18n("designer.git.detail.maximize");
    confirmMaximize.setAttribute("aria-label", i18n("designer.git.detail.maximize"));
    confirmMaximize.innerHTML = MAXIMIZE_ICON_SVG;
    confirmMaximize.addEventListener("click", () => {
      this.toggleConfirmMaximize();
    });
    this.confirmMaximize = confirmMaximize;
    const confirmClose = document.createElement("button");
    confirmClose.type = "button";
    confirmClose.className = "codbi-git-sync__dialog-btn";
    confirmClose.title = i18n("designer.git.detail.close");
    confirmClose.setAttribute("aria-label", i18n("designer.git.detail.close"));
    confirmClose.innerHTML = CLOSE_ICON_SVG;
    confirmClose.addEventListener("click", () => {
      this.closeConfirmPopup();
    });
    confirmHeader.append(confirmMaximize, confirmClose);
    const confirmBody = document.createElement("div");
    confirmBody.className = "codbi-git-sync__dialog-body";
    this.confirmBody = confirmBody;
    const confirmActions = document.createElement("div");
    confirmActions.className = "codbi-git-sync__confirm-actions";
    const confirmCancel = document.createElement("button");
    confirmCancel.type = "button";
    confirmCancel.className = "codbi-git-sync__confirm-btn";
    confirmCancel.textContent = i18n("designer.git.pull.confirmCancel");
    confirmCancel.addEventListener("click", () => {
      this.closeConfirmPopup();
    });
    const confirmOk = document.createElement("button");
    confirmOk.type = "button";
    confirmOk.className = "codbi-git-sync__confirm-btn codbi-git-sync__confirm-btn--primary";
    confirmOk.textContent = i18n("designer.git.pull.confirmOk");
    confirmOk.addEventListener("click", () => {
      const removeNames = this.checkedRemoveNames();
      const ref = this.pendingRef;
      this.pendingRef = null;
      this.closeConfirmPopup();
      // Show the reload overlay the moment the user confirms the pull (the actual reload happens
      // after the pull request below).
      this.showReloadOverlay();
      void this.doPull(removeNames, ref);
    });
    this.confirmOk = confirmOk;
    confirmActions.append(confirmCancel, confirmOk);
    confirmDialog.append(confirmHeader, confirmBody, confirmActions);
    for (const [dir, edges] of gripEdges) {
      const grip = document.createElement("div");
      grip.className = `codbi-git-sync__grip codbi-git-sync__grip--${dir}`;
      grip.title = i18n("designer.git.detail.resize");
      grip.addEventListener("pointerdown", (event) => {
        this.startConfirmResize(event, edges as { n?: boolean; s?: boolean; e?: boolean; w?: boolean });
      });
      confirmDialog.append(grip);
    }
    confirmHeader.addEventListener("pointerdown", (event) => {
      this.startConfirmDrag(event);
    });
    confirmDialog.addEventListener("pointerdown", (event) => {
      event.stopPropagation();
    });
    confirmOverlay.addEventListener("pointerdown", (event) => {
      if (event.target === confirmOverlay) {
        this.closeConfirmPopup();
      }
    });
    this.confirmOverlay = confirmOverlay;
    this.confirmDialog = confirmDialog;
    confirmOverlay.appendChild(confirmDialog);
    document.body?.appendChild(confirmOverlay);

    // Previous-versions picker popup: lists recent commits; selecting one pulls that version.
    const versionsOverlay = document.createElement("div");
    versionsOverlay.className = "codbi-git-sync__overlay";
    const versionsDialog = document.createElement("div");
    versionsDialog.className = "codbi-git-sync__dialog codbi-git-sync__dialog--versions";
    versionsDialog.setAttribute("role", "dialog");
    versionsDialog.setAttribute("aria-modal", "true");
    versionsDialog.setAttribute("aria-label", i18n("designer.git.versionsTitle"));
    const versionsHeader = document.createElement("div");
    versionsHeader.className = "codbi-git-sync__dialog-header";
    versionsHeader.title = i18n("designer.git.detail.drag");
    const versionsTitle = document.createElement("span");
    versionsTitle.className = "codbi-git-sync__dialog-title";
    versionsTitle.textContent = i18n("designer.git.versionsTitle");
    versionsHeader.append(versionsTitle);
    const versionsMaximize = document.createElement("button");
    versionsMaximize.type = "button";
    versionsMaximize.className = "codbi-git-sync__dialog-btn";
    versionsMaximize.title = i18n("designer.git.detail.maximize");
    versionsMaximize.setAttribute("aria-label", i18n("designer.git.detail.maximize"));
    versionsMaximize.innerHTML = MAXIMIZE_ICON_SVG;
    versionsMaximize.addEventListener("click", () => {
      this.toggleVersionsMaximize();
    });
    this.versionsMaximize = versionsMaximize;
    const versionsClose = document.createElement("button");
    versionsClose.type = "button";
    versionsClose.className = "codbi-git-sync__dialog-btn";
    versionsClose.title = i18n("designer.git.detail.close");
    versionsClose.setAttribute("aria-label", i18n("designer.git.detail.close"));
    versionsClose.innerHTML = CLOSE_ICON_SVG;
    versionsClose.addEventListener("click", () => {
      this.closeVersions();
    });
    versionsHeader.append(versionsMaximize, versionsClose);
    const versionsBody = document.createElement("div");
    versionsBody.className = "codbi-git-sync__dialog-body";
    this.versionsBody = versionsBody;
    versionsDialog.append(versionsHeader, versionsBody);
    for (const [dir, edges] of gripEdges) {
      const grip = document.createElement("div");
      grip.className = `codbi-git-sync__grip codbi-git-sync__grip--${dir}`;
      grip.title = i18n("designer.git.detail.resize");
      grip.addEventListener("pointerdown", (event) => {
        this.startVersionsResize(event, edges as { n?: boolean; s?: boolean; e?: boolean; w?: boolean });
      });
      versionsDialog.append(grip);
    }
    versionsHeader.addEventListener("pointerdown", (event) => {
      this.startVersionsDrag(event);
    });
    versionsDialog.addEventListener("pointerdown", (event) => {
      event.stopPropagation();
    });
    versionsOverlay.appendChild(versionsDialog);
    versionsOverlay.addEventListener("pointerdown", (event) => {
      if (event.target === versionsOverlay) {
        this.closeVersions();
      }
    });
    document.body?.appendChild(versionsOverlay);
    this.versionsOverlay = versionsOverlay;
    this.versionsDialog = versionsDialog;

    // Faint centered CodBi watermark behind the content of every git popup.
    const logoUrl = codbiLogoUrl();
    for (const popupDialog of [dialog, confirmDialog, versionsDialog]) {
      popupDialog.style.setProperty("--codbi-git-logo", `url("${logoUrl}")`);
    }

    this.renderMaximizeButton();
    this.bindPopupKeys();
  }

  /** Filters typed/pasted input down to URL-legal characters (keeps the caret at the end). */
  private onInput(): void {
    const raw = this.input.value;
    let sanitized = "";
    for (const ch of Array.from(raw)) {
      if (URL_CHAR_PATTERN.test(ch)) {
        sanitized += ch;
      }
    }
    if (sanitized !== raw) {
      this.input.value = sanitized;
      try {
        this.input.setSelectionRange(sanitized.length, sanitized.length);
      } catch {
        /* ignore */
      }
    }
    this.error.hidden = true;
    this.input.classList.remove("codbi-git-sync__input--invalid");
  }

  /** Whether [value] is a valid http(s) URL (empty = "not configured" and therefore accepted). */
  private static isValidUrl(value: string): boolean {
    const text = value.trim();
    if (!text) {
      return true;
    }
    try {
      const url = new URL(text);
      return url.protocol === "http:" || url.protocol === "https:";
    } catch {
      return false;
    }
  }

  /** Validates the input on blur and shows (or clears) the inline error. */
  private validate(): void {
    if (CodbiGitSyncEditor.isValidUrl(this.input.value)) {
      this.error.hidden = true;
      this.input.classList.remove("codbi-git-sync__input--invalid");
    } else {
      this.error.textContent = i18n("designer.git.error.invalid_url");
      this.error.hidden = false;
      this.input.classList.add("codbi-git-sync__input--invalid");
    }
  }

  /** Persists the URL form property, best effort. */
  private persist(property: string, value: string): void {
    gitDebug("persist propertyKey=", property, "value=", JSON.stringify(value));
    try {
      Callbacks["set-property"].fire(property, value, this);
      gitDebug("persist fired set-property callback for ", property);
    } catch (x) {
      console.error(`[CodBi] Failed to persist the '${property}' form property`, x);
    }
  }

  /** The form key of the form currently being edited (`project-<id>`). */
  private static currentFormKey(): string {
    try {
      const meta = (
        window as unknown as {
          XFC_METADATA?: {
            currentProject?: { id?: number | string; currentForm?: { id?: number | string } };
            currentForm?: { id?: number | string };
          };
        }
      ).XFC_METADATA;
      const projectId =
        meta?.currentProject?.id ?? meta?.currentProject?.currentForm?.id ?? meta?.currentForm?.id;
      if (projectId !== undefined && projectId !== null && String(projectId).trim() !== "") {
        return `project-${String(projectId).trim()}`;
      }
    } catch {
      /* fall through to the empty key */
    }
    return "";
  }

  /** Plugin servlet URL for one action of the `CodBi_GitSync` endpoint. */
  private actionUrl(action: string): string {
    const baseURL = `${window.location.href.split("/").slice(0, 4).join("/")}/`;
    const actionName = encodeURIComponent(String(Constants["git.servlet_action.name"]));
    return `${baseURL}plugin?name=${actionName}&action=${action}&form=${encodeURIComponent(
      CodbiGitSyncEditor.currentFormKey(),
    )}`;
  }

  /** Sets the visible status badge. */
  private setStatus(kind: "checking" | "pulling" | "ok" | "behind" | "error" | "idle", text: string): void {
    const colors: Record<typeof kind, string> = {
      checking: "#b26a00",
      pulling: "#b26a00",
      ok: "#1a7f37",
      behind: "#b26a00",
      error: "#c62828",
      idle: "#666",
    };
    const color = colors[kind];
    this.status.textContent = text;
    this.status.hidden = text.length === 0;
    this.status.style.color = color;
    this.status.style.borderColor = color;
    this.status.style.boxShadow = `0 1px 3px rgba(15,23,42,.2), 0 0 0 1px ${color}`;
  }

  /** Hides the per-file detail box and closes the popup if it is open. */
  private clearDetail(): void {
    this.detail.hidden = true;
    this.detail.textContent = "";
    this.lastDetail = null;
    this.closePopup();
  }

  /**
   * Renders a compact per-file detail box: a short summary of which repository files are **behind**
   * (veraltet) / **missing** from the form, the git version (head commit) date, plus an "enlarge
   * details" button that opens the full status in a movable, resizable, maximizable popup.
   */
  private renderDetail(data: Record<string, unknown>): void {
    const files = Array.isArray(data.files) ? (data.files as Record<string, unknown>[]) : [];
    const behind = files.filter((f) => f.status === "behind");
    const missing = files.filter((f) => f.status === "missing");

    const hasDetail = behind.length + missing.length > 0;
    this.detail.hidden = !hasDetail;
    if (!hasDetail) {
      this.detail.textContent = "";
      this.lastDetail = null;
      this.closePopup();
      return;
    }

    const behindNames = behind.map((f) => String(f.path ?? ""));
    const missingNames = missing.map((f) => String(f.path ?? ""));
    const date = CodbiGitSyncEditor.formatDate(data.headDate as string | undefined);
    const formDate = CodbiGitSyncEditor.formatDate(data.formDate as string | undefined);
    this.lastDetail = { behind: behindNames, missing: missingNames, date, formDate };

    this.detail.classList.toggle("codbi-git-sync__detail--missing", missing.length > 0);

    const nodes: Node[] = [];

    const head = document.createElement("div");
    head.className = "codbi-git-sync__detail-head";
    const title = document.createElement("div");
    title.className = "codbi-git-sync__detail-title";
    title.textContent = i18n("designer.git.detail.headline");
    const expand = document.createElement("button");
    expand.type = "button";
    expand.className = "codbi-git-sync__detail-expand";
    expand.title = i18n("designer.git.detail.expand");
    expand.innerHTML = `${EXPAND_ICON_SVG}<span>${i18n("designer.git.detail.expand")}</span>`;
    expand.addEventListener("click", () => {
      this.openPopup();
    });
    head.append(title, expand);
    nodes.push(head);

    const summary = document.createElement("div");
    summary.className = "codbi-git-sync__detail-summary";
    summary.textContent = this.buildCompactSummary(behindNames, missingNames);
    nodes.push(summary);

    if (date) {
      const dateEl = document.createElement("div");
      dateEl.className = "codbi-git-sync__detail-date";
      dateEl.textContent = `${i18n("designer.git.detail.versionDate")} ${date}`;
      nodes.push(dateEl);
    }
    if (formDate) {
      const formDateEl = document.createElement("div");
      formDateEl.className = "codbi-git-sync__detail-date";
      formDateEl.textContent = `${i18n("designer.git.detail.formDate")} ${formDate}`;
      nodes.push(formDateEl);
    }

    this.detail.replaceChildren(...nodes);

    // Keep the popup body in sync with the freshest data while it is open.
    if (this.popupOpen) {
      this.buildFullBody();
    }
  }

  /** Builds the short one-line summary shown inline in the compact detail box. */
  private buildCompactSummary(behind: string[], missing: string[]): string {
    const parts: string[] = [];
    if (behind.length > 0) {
      parts.push(`${i18n("designer.git.detail.behind")} ${behind.length}`);
    }
    if (missing.length > 0) {
      parts.push(`${i18n("designer.git.detail.missing")} ${missing.length}`);
    }
    return parts.join("  ");
  }

  /** Renders the full behind/missing file lists plus the git and form version dates into the popup body. */
  private buildFullBody(): void {
    const last = this.lastDetail;
    if (!last || !this.popupBody) {
      this.popupBody.textContent = "";
      return;
    }
    const group = (label: string, entries: string[], iconSvg: string): HTMLElement | null => {
      if (entries.length === 0) {
        return null;
      }
      const container = document.createElement("div");
      container.className = "codbi-git-sync__detail-group";
      const groupLabel = document.createElement("div");
      groupLabel.className = "codbi-git-sync__detail-group-label";
      const icon = document.createElement("span");
      icon.className = "codbi-git-sync__detail-group-icon";
      icon.innerHTML = iconSvg;
      const text = document.createElement("span");
      text.textContent = label;
      groupLabel.append(icon, text);
      container.append(groupLabel);
      const list = document.createElement("ul");
      list.className = "codbi-git-sync__detail-list";
      for (const path of entries) {
        const li = document.createElement("li");
        li.className = "codbi-git-sync__detail-file";
        li.append(CodbiGitSyncEditor.fileTypeBadge(path));
        const name = document.createElement("span");
        name.className = "codbi-git-sync__detail-file-name";
        name.textContent = path;
        li.append(name);
        list.append(li);
      }
      container.append(list);
      return container;
    };
    const nodes: Node[] = [];
    const behindGroup = group(i18n("designer.git.detail.behind"), last.behind, GROUP_CHANGED_ICON);
    if (behindGroup) {
      nodes.push(behindGroup);
    }
    const missingGroup = group(i18n("designer.git.detail.missing"), last.missing, GROUP_ADDED_ICON);
    if (missingGroup) {
      nodes.push(missingGroup);
    }
    if (last.date || last.formDate) {
      const meta = document.createElement("div");
      meta.className = "codbi-git-sync__detail-meta";
      if (last.date) {
        const dateEl = document.createElement("div");
        dateEl.className = "codbi-git-sync__detail-date";
        dateEl.textContent = `${i18n("designer.git.detail.versionDate")} ${last.date}`;
        meta.append(dateEl);
      }
      if (last.formDate) {
        const formDateEl = document.createElement("div");
        formDateEl.className = "codbi-git-sync__detail-date";
        formDateEl.textContent = `${i18n("designer.git.detail.formDate")} ${last.formDate}`;
        meta.append(formDateEl);
      }
      nodes.push(meta);
    }
    if (nodes.length > 0) {
      this.popupBody.replaceChildren(...nodes);
    }
  }

  /** Opens the popup centered in the viewport at 50% size and fills it with the current detail. */
  private openPopup(): void {
    if (!this.lastDetail) {
      return;
    }
    this.popupOpen = true;
    if (this.maximized) {
      this.dialog.classList.remove("codbi-git-sync__dialog--docked");
      this.dialog.classList.add("codbi-git-sync__dialog--maximized");
    } else {
      this.dialog.classList.remove("codbi-git-sync__dialog--maximized");
      if (this.snapped) {
        this.applyDock(this.snapped);
      } else {
        this.centerDialog();
      }
    }
    this.overlay.classList.add("codbi-git-sync__overlay--open");
    this.buildFullBody();
    this.renderMaximizeButton();
  }

  /** Positions the dialog in the center of the viewport at 50% width/height of the screen. */
  private centerDialog(): void {
    const vw = window.innerWidth;
    const vh = window.innerHeight;
    const w = Math.max(MIN_DIALOG_W, Math.round(vw * 0.5));
    const h = Math.max(MIN_DIALOG_H, Math.round(vh * 0.5));
    this.dialog.style.width = `${w}px`;
    this.dialog.style.height = `${h}px`;
    this.dialog.style.left = `${Math.round((vw - w) / 2)}px`;
    this.dialog.style.top = `${Math.round((vh - h) / 2)}px`;
  }

  /** Docks the dialog to the left or right half of the viewport (full height). */
  private applyDock(side: "left" | "right"): void {
    const vw = window.innerWidth;
    const vh = window.innerHeight;
    const half = Math.max(MIN_DIALOG_W, Math.round(vw / 2));
    this.snapped = side;
    this.dialog.classList.remove("codbi-git-sync__dialog--maximized");
    this.dialog.classList.add("codbi-git-sync__dialog--docked");
    this.dialog.style.width = `${half}px`;
    this.dialog.style.height = `${vh}px`;
    this.dialog.style.top = "0px";
    this.dialog.style.left = `${side === "left" ? 0 : vw - half}px`;
  }

  /** Hides the popup. */
  private closePopup(): void {
    this.popupOpen = false;
    this.overlay.classList.remove("codbi-git-sync__overlay--open");
  }

  /** Toggles the popup between its windowed 50% size and the full designer window. */
  private toggleMaximize(): void {
    if (!this.popupOpen) {
      return;
    }
    this.maximized = !this.maximized;
    if (this.maximized) {
      this.snapped = null;
      this.dialog.classList.remove("codbi-git-sync__dialog--docked");
    }
    this.dialog.classList.toggle("codbi-git-sync__dialog--maximized", this.maximized);
    if (!this.maximized) {
      this.centerDialog();
    }
    this.renderMaximizeButton();
  }

  /** Swaps the maximize/restore icon and tooltip to reflect the current state. */
  private renderMaximizeButton(): void {
    if (this.maximized) {
      this.popupMaximize.innerHTML = RESTORE_ICON_SVG;
      this.popupMaximize.title = i18n("designer.git.detail.restore");
      this.popupMaximize.setAttribute("aria-label", i18n("designer.git.detail.restore"));
    } else {
      this.popupMaximize.innerHTML = MAXIMIZE_ICON_SVG;
      this.popupMaximize.title = i18n("designer.git.detail.maximize");
      this.popupMaximize.setAttribute("aria-label", i18n("designer.git.detail.maximize"));
    }
  }

  /** Closes the open popup when pressing Escape. */
  private bindPopupKeys(): void {
    document.addEventListener("keydown", (event) => {
      if (event.key !== "Escape") {
        return;
      }
      if (this.confirmOpen) {
        this.closeConfirmPopup();
      } else if (this.versionsOpen) {
        this.closeVersions();
      } else if (this.popupOpen) {
        this.closePopup();
      }
    });
  }

  // region Pull-confirmation popup

  /** Opens the pull-confirmation popup and fills it with the computed plan. */
  private openConfirmPull(plan: { changed: string[]; added: string[]; removed: string[] }): void {
    this.renderConfirmBody(plan);
    this.confirmOpen = true;
    this.confirmDialog.classList.toggle("codbi-git-sync__dialog--maximized", this.confirmMaximized);
    if (!this.confirmMaximized) {
      this.centerConfirmDialog();
    }
    this.confirmOverlay.classList.add("codbi-git-sync__overlay--open");
  }

  /** Closes the pull-confirmation popup. */
  private closeConfirmPopup(): void {
    this.confirmOpen = false;
    this.confirmOverlay.classList.remove("codbi-git-sync__overlay--open");
  }

  /** Renders the changed / added / removed file groups into the confirmation body. */
  private renderConfirmBody(plan: { changed: string[]; added: string[]; removed: string[] }): void {
    const nodes: Node[] = [];
    const group = (
      label: string,
      entries: string[],
      checkable: boolean,
      iconSvg: string,
    ): HTMLElement | null => {
      if (entries.length === 0) {
        return null;
      }
      const container = document.createElement("div");
      container.className = "codbi-git-sync__confirm-group";
      const groupLabel = document.createElement("div");
      groupLabel.className = "codbi-git-sync__confirm-group-label";
      const icon = document.createElement("span");
      icon.className = "codbi-git-sync__confirm-group-icon";
      icon.innerHTML = iconSvg;
      const text = document.createElement("span");
      text.textContent = label;
      groupLabel.append(icon, text);
      container.append(groupLabel);
      const list = document.createElement("ul");
      list.className = "codbi-git-sync__confirm-list";
      for (const path of entries) {
        const li = document.createElement("li");
        if (checkable) {
          const checkbox = document.createElement("input");
          checkbox.type = "checkbox";
          checkbox.checked = true;
          checkbox.dataset.name = path;
          li.append(checkbox);
        }
        li.append(CodbiGitSyncEditor.fileTypeBadge(path));
        const name = document.createElement("span");
        name.className = "codbi-git-sync__confirm-file";
        name.textContent = path;
        li.append(name);
        list.append(li);
      }
      container.append(list);
      return container;
    };
    const changed = group(i18n("designer.git.pull.confirmChanged"), plan.changed, false, GROUP_CHANGED_ICON);
    if (changed) {
      nodes.push(changed);
    }
    const added = group(i18n("designer.git.pull.confirmAdded"), plan.added, false, GROUP_ADDED_ICON);
    if (added) {
      nodes.push(added);
    }
    const removed = group(i18n("designer.git.pull.confirmRemoved"), plan.removed, true, GROUP_REMOVED_ICON);
    if (removed) {
      nodes.push(removed);
    }
    if (nodes.length === 0) {
      const empty = document.createElement("div");
      empty.className = "codbi-git-sync__confirm-empty";
      empty.textContent = i18n("designer.git.pull.confirmNone");
      nodes.push(empty);
    }
    this.confirmBody.replaceChildren(...nodes);
  }

  /** Collects the names of the to-be-deleted files whose checkbox is currently checked. */
  private checkedRemoveNames(): string[] {
    return Array.from(
      this.confirmBody.querySelectorAll<HTMLInputElement>('input[type="checkbox"][data-name]'),
    )
      .filter((checkbox) => checkbox.checked)
      .map((checkbox) => String(checkbox.dataset.name ?? ""))
      .filter((name) => name.length > 0);
  }

  // region Previous-versions picker

  /** Loads the recent commits and opens the version picker popup. */
  private async loadVersions(): Promise<void> {
    if (this.busy) {
      return;
    }
    this.setBusy(true);
    try {
      const commits = await this.fetchVersions();
      this.setBusy(false);
      if (commits === null) {
        this.setStatus("error", i18n("designer.git.status.error"));
        return;
      }
      this.renderVersions(commits);
      this.openVersions();
    } catch (x) {
      gitDebug("versions -> request rejected: ", x);
      this.setBusy(false);
      this.setStatus("error", i18n("designer.git.status.error"));
    }
  }

  /** Fetches the recent commit list from the backend (`action=history`). */
  private async fetchVersions(): Promise<{ sha: string; date: string; message: string }[] | null> {
    const data = await this.request("history");
    if (data?.ok !== true || !Array.isArray(data.commits)) {
      return null;
    }
    return (data.commits as Record<string, unknown>[]).map((commit) => ({
      sha: String(commit.sha ?? ""),
      date: String(commit.date ?? ""),
      message: String(commit.message ?? ""),
    }));
  }

  /** Opens the version picker popup centered in the viewport. */
  private openVersions(): void {
    this.versionsOpen = true;
    this.versionsDialog.classList.toggle("codbi-git-sync__dialog--maximized", this.versionsMaximized);
    if (!this.versionsMaximized) {
      this.centerVersionsDialog();
    }
    this.versionsOverlay.classList.add("codbi-git-sync__overlay--open");
  }

  /** Closes the version picker popup. */
  private closeVersions(): void {
    this.versionsOpen = false;
    this.versionsOverlay.classList.remove("codbi-git-sync__overlay--open");
  }

  /** Renders the commit list into the version picker body. */
  private renderVersions(commits: { sha: string; date: string; message: string }[]): void {
    const nodes: Node[] = [];
    if (commits.length === 0) {
      const empty = document.createElement("div");
      empty.className = "codbi-git-sync__confirm-empty";
      empty.textContent = i18n("designer.git.pull.confirmNone");
      nodes.push(empty);
    } else {
      const list = document.createElement("div");
      list.className = "codbi-git-sync__version-list";
      for (const commit of commits) {
        const item = document.createElement("button");
        item.type = "button";
        item.className = "codbi-git-sync__version-item";
        const sha = document.createElement("span");
        sha.className = "codbi-git-sync__version-sha";
        sha.textContent = commit.sha.slice(0, 10);
        item.append(sha);
        if (commit.message) {
          const msg = document.createElement("span");
          msg.className = "codbi-git-sync__version-msg";
          msg.textContent = commit.message;
          item.append(msg);
        }
        const date = CodbiGitSyncEditor.formatDate(commit.date);
        if (date) {
          const dateEl = document.createElement("span");
          dateEl.className = "codbi-git-sync__version-date";
          dateEl.textContent = date;
          item.append(dateEl);
        }
        item.addEventListener("click", () => {
          this.closeVersions();
          void this.pullVersion(commit.sha);
        });
        list.append(item);
      }
      nodes.push(list);
    }
    this.versionsBody.replaceChildren(...nodes);
  }

  /** Starts a pull of the chosen commit: computes the plan at that ref and asks for confirmation. */
  private async pullVersion(sha: string): Promise<void> {
    this.setStatus("checking", i18n("designer.git.status.checking"));
    this.setBusy(true);
    try {
      const plan = await this.fetchPullPlan(sha);
      this.setBusy(false);
      if (plan === null) {
        this.setStatus("error", i18n("designer.git.status.error"));
        return;
      }
      this.pendingRef = sha;
      this.openConfirmPull(plan);
    } catch (x) {
      gitDebug("pullVersion -> plan request rejected: ", x);
      this.setBusy(false);
      this.setStatus("error", i18n("designer.git.status.error"));
    }
  }

  /** Positions the version picker dialog in the center of the viewport. */
  private centerVersionsDialog(): void {
    const vw = window.innerWidth;
    const vh = window.innerHeight;
    const w = Math.max(MIN_DIALOG_W, Math.round(vw * 0.6));
    const h = Math.max(MIN_DIALOG_H, Math.round(vh * 0.7));
    this.versionsDialog.style.width = `${w}px`;
    this.versionsDialog.style.height = `${h}px`;
    this.versionsDialog.style.left = `${Math.round((vw - w) / 2)}px`;
    this.versionsDialog.style.top = `${Math.round((vh - h) / 2)}px`;
  }

  /** Toggles the version picker between windowed and full designer window. */
  private toggleVersionsMaximize(): void {
    this.versionsMaximized = !this.versionsMaximized;
    this.versionsDialog.classList.toggle("codbi-git-sync__dialog--maximized", this.versionsMaximized);
    if (!this.versionsMaximized) {
      this.centerVersionsDialog();
    }
    this.versionsMaximize.innerHTML = this.versionsMaximized ? RESTORE_ICON_SVG : MAXIMIZE_ICON_SVG;
    this.versionsMaximize.title = i18n(
      this.versionsMaximized ? "designer.git.detail.restore" : "designer.git.detail.maximize",
    );
    this.versionsMaximize.setAttribute(
      "aria-label",
      this.versionsMaximize.title,
    );
  }

  /** Starts dragging the version picker (clamped to the viewport, no docking). */
  private startVersionsDrag(event: PointerEvent): void {
    if (this.versionsMaximized) {
      return;
    }
    const target = event.target as HTMLElement | null;
    if (target?.closest("button")) {
      return;
    }
    const dialog = this.versionsDialog;
    const rect = dialog.getBoundingClientRect();
    const startX = event.clientX;
    const startY = event.clientY;
    const left = rect.left;
    const top = rect.top;
    const move = (moveEvent: PointerEvent): void => {
      const vw = window.innerWidth;
      const vh = window.innerHeight;
      const w = dialog.offsetWidth;
      const h = dialog.offsetHeight;
      const nextLeft = Math.max(0, Math.min(left + (moveEvent.clientX - startX), vw - w));
      let nextTop = Math.max(0, Math.min(top + (moveEvent.clientY - startY), vh - h));
      if (nextTop < SNAP_DISTANCE) {
        nextTop = 0;
      } else if (nextTop + h > vh - SNAP_DISTANCE) {
        nextTop = vh - h;
      }
      dialog.style.left = `${nextLeft}px`;
      dialog.style.top = `${nextTop}px`;
    };
    const finish = (): void => {
      dialog.removeEventListener("pointermove", move);
      dialog.removeEventListener("pointerup", finish);
      dialog.removeEventListener("pointercancel", finish);
    };
    dialog.setPointerCapture(event.pointerId);
    dialog.addEventListener("pointermove", move);
    dialog.addEventListener("pointerup", finish);
    dialog.addEventListener("pointercancel", finish);
  }

  /** Starts resizing the version picker from the given edge/corner. */
  private startVersionsResize(
    event: PointerEvent,
    edges: { n?: boolean; s?: boolean; e?: boolean; w?: boolean },
  ): void {
    if (this.versionsMaximized) {
      return;
    }
    const dialog = this.versionsDialog;
    const startX = event.clientX;
    const startY = event.clientY;
    const rect = dialog.getBoundingClientRect();
    const startLeft = rect.left;
    const startTop = rect.top;
    const startW = rect.width;
    const startH = rect.height;
    const vw = window.innerWidth;
    const vh = window.innerHeight;
    const move = (moveEvent: PointerEvent): void => {
      let left = startLeft;
      let top = startTop;
      let w = startW;
      let h = startH;
      const dx = moveEvent.clientX - startX;
      const dy = moveEvent.clientY - startY;
      if (edges.w) {
        w = startW - dx;
        left = startLeft + dx;
      } else if (edges.e) {
        w = startW + dx;
      }
      if (edges.n) {
        h = startH - dy;
        top = startTop + dy;
      } else if (edges.s) {
        h = startH + dy;
      }
      if (w < MIN_DIALOG_W) {
        if (edges.w) {
          left = startLeft + (startW - MIN_DIALOG_W);
        }
        w = MIN_DIALOG_W;
      }
      if (h < MIN_DIALOG_H) {
        if (edges.n) {
          top = startTop + (startH - MIN_DIALOG_H);
        }
        h = MIN_DIALOG_H;
      }
      if (edges.w) {
        left = Math.max(0, Math.min(left, vw - MIN_DIALOG_W));
        w = startLeft + startW - left;
      }
      if (edges.n) {
        top = Math.max(0, Math.min(top, vh - MIN_DIALOG_H));
        h = startTop + startH - top;
      }
      if (edges.e) {
        w = Math.min(w, vw - left);
      }
      if (edges.s) {
        h = Math.min(h, vh - top);
      }
      dialog.style.left = `${Math.round(left)}px`;
      dialog.style.top = `${Math.round(top)}px`;
      dialog.style.width = `${Math.round(w)}px`;
      dialog.style.height = `${Math.round(h)}px`;
    };
    const finish = (): void => {
      dialog.removeEventListener("pointermove", move);
      dialog.removeEventListener("pointerup", finish);
      dialog.removeEventListener("pointercancel", finish);
    };
    dialog.setPointerCapture(event.pointerId);
    dialog.addEventListener("pointermove", move);
    dialog.addEventListener("pointerup", finish);
    dialog.addEventListener("pointercancel", finish);
  }

  // endregion Previous-versions picker

  /** Positions the confirmation dialog in the center of the viewport at 50% size. */
  private centerConfirmDialog(): void {
    const vw = window.innerWidth;
    const vh = window.innerHeight;
    const w = Math.max(MIN_DIALOG_W, Math.round(vw * 0.5));
    const h = Math.max(MIN_DIALOG_H, Math.round(vh * 0.5));
    this.confirmDialog.style.width = `${w}px`;
    this.confirmDialog.style.height = `${h}px`;
    this.confirmDialog.style.left = `${Math.round((vw - w) / 2)}px`;
    this.confirmDialog.style.top = `${Math.round((vh - h) / 2)}px`;
  }

  /** Toggles the confirmation dialog between windowed and full designer window. */
  private toggleConfirmMaximize(): void {
    this.confirmMaximized = !this.confirmMaximized;
    this.confirmDialog.classList.toggle("codbi-git-sync__dialog--maximized", this.confirmMaximized);
    if (!this.confirmMaximized) {
      this.centerConfirmDialog();
    }
    this.confirmMaximize.innerHTML = this.confirmMaximized ? RESTORE_ICON_SVG : MAXIMIZE_ICON_SVG;
    this.confirmMaximize.title = i18n(
      this.confirmMaximized ? "designer.git.detail.restore" : "designer.git.detail.maximize",
    );
    this.confirmMaximize.setAttribute(
      "aria-label",
      this.confirmMaximize.title,
    );
  }

  /** Starts dragging the confirmation dialog (clamped to the viewport, no docking). */
  private startConfirmDrag(event: PointerEvent): void {
    if (this.confirmMaximized) {
      return;
    }
    const target = event.target as HTMLElement | null;
    if (target?.closest("button")) {
      return;
    }
    const dialog = this.confirmDialog;
    const rect = dialog.getBoundingClientRect();
    const startX = event.clientX;
    const startY = event.clientY;
    const left = rect.left;
    const top = rect.top;
    const move = (moveEvent: PointerEvent): void => {
      const vw = window.innerWidth;
      const vh = window.innerHeight;
      const w = dialog.offsetWidth;
      const h = dialog.offsetHeight;
      const nextLeft = Math.max(0, Math.min(left + (moveEvent.clientX - startX), vw - w));
      let nextTop = Math.max(0, Math.min(top + (moveEvent.clientY - startY), vh - h));
      if (nextTop < SNAP_DISTANCE) {
        nextTop = 0;
      } else if (nextTop + h > vh - SNAP_DISTANCE) {
        nextTop = vh - h;
      }
      dialog.style.left = `${nextLeft}px`;
      dialog.style.top = `${nextTop}px`;
    };
    const finish = (): void => {
      dialog.removeEventListener("pointermove", move);
      dialog.removeEventListener("pointerup", finish);
      dialog.removeEventListener("pointercancel", finish);
    };
    dialog.setPointerCapture(event.pointerId);
    dialog.addEventListener("pointermove", move);
    dialog.addEventListener("pointerup", finish);
    dialog.addEventListener("pointercancel", finish);
  }

  /** Starts resizing the confirmation dialog from the given edge/corner. */
  private startConfirmResize(
    event: PointerEvent,
    edges: { n?: boolean; s?: boolean; e?: boolean; w?: boolean },
  ): void {
    if (this.confirmMaximized) {
      return;
    }
    const dialog = this.confirmDialog;
    const startX = event.clientX;
    const startY = event.clientY;
    const rect = dialog.getBoundingClientRect();
    const startLeft = rect.left;
    const startTop = rect.top;
    const startW = rect.width;
    const startH = rect.height;
    const vw = window.innerWidth;
    const vh = window.innerHeight;
    const move = (moveEvent: PointerEvent): void => {
      let left = startLeft;
      let top = startTop;
      let w = startW;
      let h = startH;
      const dx = moveEvent.clientX - startX;
      const dy = moveEvent.clientY - startY;
      if (edges.w) {
        w = startW - dx;
        left = startLeft + dx;
      } else if (edges.e) {
        w = startW + dx;
      }
      if (edges.n) {
        h = startH - dy;
        top = startTop + dy;
      } else if (edges.s) {
        h = startH + dy;
      }
      if (w < MIN_DIALOG_W) {
        if (edges.w) {
          left = startLeft + (startW - MIN_DIALOG_W);
        }
        w = MIN_DIALOG_W;
      }
      if (h < MIN_DIALOG_H) {
        if (edges.n) {
          top = startTop + (startH - MIN_DIALOG_H);
        }
        h = MIN_DIALOG_H;
      }
      if (edges.w) {
        left = Math.max(0, Math.min(left, vw - MIN_DIALOG_W));
        w = startLeft + startW - left;
      }
      if (edges.n) {
        top = Math.max(0, Math.min(top, vh - MIN_DIALOG_H));
        h = startTop + startH - top;
      }
      if (edges.e) {
        w = Math.min(w, vw - left);
      }
      if (edges.s) {
        h = Math.min(h, vh - top);
      }
      dialog.style.left = `${Math.round(left)}px`;
      dialog.style.top = `${Math.round(top)}px`;
      dialog.style.width = `${Math.round(w)}px`;
      dialog.style.height = `${Math.round(h)}px`;
    };
    const finish = (): void => {
      dialog.removeEventListener("pointermove", move);
      dialog.removeEventListener("pointerup", finish);
      dialog.removeEventListener("pointercancel", finish);
    };
    dialog.setPointerCapture(event.pointerId);
    dialog.addEventListener("pointermove", move);
    dialog.addEventListener("pointerup", finish);
    dialog.addEventListener("pointercancel", finish);
  }

  // endregion Pull-confirmation popup

  /**
   * Starts dragging the dialog with the pointer. Dragging the dialog onto the left/right viewport
   * border docks it to that half of the screen (like the other CodBi dialogs); dragging it off the
   * border restores its floating size. The top/bottom edges snap when the window comes within
   * SNAP_DISTANCE px. Releases the capture on pointerup/pointercancel. Clicking the header buttons
   * does not start a drag.
   */
  private startDrag(event: PointerEvent): void {
    if (this.maximized) {
      return;
    }
    const target = event.target as HTMLElement | null;
    if (target?.closest("button")) {
      return;
    }
    const dialog = this.dialog;
    const rect = dialog.getBoundingClientRect();
    const dragDX = event.clientX - rect.left;
    const dragDY = event.clientY - rect.top;
    if (!this.snapped) {
      this.floating = { left: rect.left, top: rect.top, width: rect.width, height: rect.height };
    }
    const move = (moveEvent: PointerEvent): void => {
      const vw = window.innerWidth;
      const vh = window.innerHeight;
      const current = dialog.getBoundingClientRect();
      const rawLeft = moveEvent.clientX - dragDX;
      const rawTop = moveEvent.clientY - dragDY;
      const clampedLeft = Math.max(0, Math.min(rawLeft, vw - current.width));

      // Dock to the left/right viewport half when the dialog reaches that border.
      let side: "left" | "right" | null = null;
      if (clampedLeft <= SNAP_DISTANCE) {
        side = "left";
      } else if (clampedLeft + current.width >= vw - SNAP_DISTANCE) {
        side = "right";
      }
      if (side) {
        if (!this.snapped) {
          this.floating = {
            left: clampedLeft,
            top: Math.max(0, Math.min(rawTop, vh - current.height)),
            width: current.width,
            height: current.height,
          };
        }
        this.applyDock(side);
        return;
      }

      if (this.snapped) {
        this.snapped = null;
        dialog.classList.remove("codbi-git-sync__dialog--docked");
        const f = this.floating;
        if (f) {
          dialog.style.width = `${f.width}px`;
          dialog.style.height = `${f.height}px`;
        }
      }

      const w = dialog.offsetWidth;
      const h = dialog.offsetHeight;
      const left = Math.max(0, Math.min(rawLeft, vw - w));
      let top = Math.max(0, Math.min(rawTop, vh - h));
      if (top < SNAP_DISTANCE) {
        top = 0;
      } else if (top + h > vh - SNAP_DISTANCE) {
        top = vh - h;
      }
      dialog.style.left = `${left}px`;
      dialog.style.top = `${top}px`;
    };
    const finish = (): void => {
      dialog.removeEventListener("pointermove", move);
      dialog.removeEventListener("pointerup", finish);
      dialog.removeEventListener("pointercancel", finish);
    };
    dialog.setPointerCapture(event.pointerId);
    dialog.addEventListener("pointermove", move);
    dialog.addEventListener("pointerup", finish);
    dialog.addEventListener("pointercancel", finish);
  }

  /**
   * Starts resizing the dialog from the given edge/corner (n/e/s/w flags). Clamps the result to
   * MIN_DIALOG_W / MIN_DIALOG_H and keeps the dialog fully on the viewport.
   */
  private startResize(event: PointerEvent, edges: { n?: boolean; s?: boolean; e?: boolean; w?: boolean }): void {
    if (this.maximized || this.snapped) {
      return;
    }
    const dialog = this.dialog;
    const startX = event.clientX;
    const startY = event.clientY;
    const rect = dialog.getBoundingClientRect();
    const startLeft = rect.left;
    const startTop = rect.top;
    const startW = rect.width;
    const startH = rect.height;
    const vw = window.innerWidth;
    const vh = window.innerHeight;
    const move = (moveEvent: PointerEvent): void => {
      let left = startLeft;
      let top = startTop;
      let w = startW;
      let h = startH;
      const dx = moveEvent.clientX - startX;
      const dy = moveEvent.clientY - startY;
      if (edges.w) {
        w = startW - dx;
        left = startLeft + dx;
      } else if (edges.e) {
        w = startW + dx;
      }
      if (edges.n) {
        h = startH - dy;
        top = startTop + dy;
      } else if (edges.s) {
        h = startH + dy;
      }
      if (w < MIN_DIALOG_W) {
        if (edges.w) {
          left = startLeft + (startW - MIN_DIALOG_W);
        }
        w = MIN_DIALOG_W;
      }
      if (h < MIN_DIALOG_H) {
        if (edges.n) {
          top = startTop + (startH - MIN_DIALOG_H);
        }
        h = MIN_DIALOG_H;
      }
      if (edges.w) {
        left = Math.max(0, Math.min(left, vw - MIN_DIALOG_W));
        w = startLeft + startW - left;
      }
      if (edges.n) {
        top = Math.max(0, Math.min(top, vh - MIN_DIALOG_H));
        h = startTop + startH - top;
      }
      if (edges.e) {
        w = Math.min(w, vw - left);
      }
      if (edges.s) {
        h = Math.min(h, vh - top);
      }
      dialog.style.left = `${Math.round(left)}px`;
      dialog.style.top = `${Math.round(top)}px`;
      dialog.style.width = `${Math.round(w)}px`;
      dialog.style.height = `${Math.round(h)}px`;
    };
    const finish = (): void => {
      dialog.removeEventListener("pointermove", move);
      dialog.removeEventListener("pointerup", finish);
      dialog.removeEventListener("pointercancel", finish);
    };
    dialog.setPointerCapture(event.pointerId);
    dialog.addEventListener("pointermove", move);
    dialog.addEventListener("pointerup", finish);
    dialog.addEventListener("pointercancel", finish);
  }

  /** Formats an ISO-8601 date string into a locale-aware, human-readable date. Returns "" when absent/invalid. */
  private static formatDate(iso: unknown): string {
    if (typeof iso !== "string" || iso.trim() === "") {
      return "";
    }
    const parsed = new Date(iso);
    if (Number.isNaN(parsed.getTime())) {
      return "";
    }
    try {
      return parsed.toLocaleString();
    } catch {
      return parsed.toISOString();
    }
  }

  /** Returns a small colored badge with the file-extension label for one repo path. */
  private static fileTypeBadge(path: string): HTMLElement {
    const ext = path.slice(path.lastIndexOf(".") + 1).toLowerCase();
    const label = ext === "" ? "FILE" : ext.toUpperCase().slice(0, 4);
    const badge = document.createElement("span");
    badge.className = `codbi-git-sync__file-badge codbi-git-sync__file-badge--${CodbiGitSyncEditor.fileBadgeKind(ext)}`;
    badge.textContent = label;
    return badge;
  }

  /** Maps a file extension to the badge color class suffix. */
  private static fileBadgeKind(ext: string): string {
    switch (ext) {
      case "js":
      case "ts":
      case "jsx":
      case "tsx":
        return "js";
      case "css":
      case "scss":
      case "less":
        return "css";
      case "xml":
      case "xsd":
      case "xsl":
        return "xml";
      case "html":
      case "htm":
        return "html";
      case "json":
        return "json";
      case "png":
      case "jpg":
      case "jpeg":
      case "gif":
      case "svg":
      case "webp":
      case "ico":
      case "bmp":
        return "img";
      default:
        return "file";
    }
  }

  /** Asks the backend whether the form content matches the repository. */
  private async checkStatus(): Promise<void> {
    gitDebug("checkStatus called, currentValue=", JSON.stringify(this.value));
    if (this.busy) {
      gitDebug("checkStatus skipped: busy");
      return;
    }
    if (!this.value.trim()) {
      gitDebug("checkStatus -> not_configured because this.value is empty; input.value=", JSON.stringify(this.input.value));
      this.clearDetail();
      this.setStatus("idle", i18n("designer.git.status.not_configured"));
      return;
    }
    if (!CodbiGitSyncEditor.isValidUrl(this.value)) {
      gitDebug("checkStatus -> invalid URL: ", JSON.stringify(this.value));
      this.clearDetail();
      this.validate();
      return;
    }
    this.clearDetail();
    this.setStatus("checking", i18n("designer.git.status.checking"));
    this.setBusy(true);
    try {
      const data = await this.request("status");
      this.setBusy(false);
      gitDebug("checkStatus response=", JSON.stringify(data));
      if (data?.ok === true) {
        this.setStatus(
          data.upToDate ? "ok" : "behind",
          i18n(data.upToDate ? "designer.git.status.up_to_date" : "designer.git.status.behind"),
        );
        this.renderDetail(data);
      } else {
        gitDebug("checkStatus -> backend error=", String(data?.error ?? "unknown"));
        this.clearDetail();
        this.setStatus("error", String(data?.error ?? i18n("designer.git.status.error")));
      }
    } catch (x) {
      gitDebug("checkStatus -> request rejected: ", x);
      this.setBusy(false);
      this.clearDetail();
      this.setStatus("error", i18n("designer.git.status.error"));
    }
  }

  /** Pulls the repository files into the form and reloads the designer. */
  private async pull(): Promise<void> {
    gitDebug("pull called, currentValue=", JSON.stringify(this.value));
    if (this.busy) {
      gitDebug("pull skipped: busy");
      return;
    }
    if (!this.value.trim()) {
      gitDebug("pull -> not_configured because this.value is empty; input.value=", JSON.stringify(this.input.value));
      this.clearDetail();
      this.setStatus("error", i18n("designer.git.status.not_configured"));
      return;
    }
    if (!CodbiGitSyncEditor.isValidUrl(this.value)) {
      this.clearDetail();
      this.validate();
      return;
    }
    // Compute the pull PLAN (changed / added / removed files) first and ask for confirmation in the
    // animated popup. The actual pull only runs after the user clicks OK in that popup.
    this.pendingRef = null;
    this.setStatus("checking", i18n("designer.git.status.checking"));
    this.setBusy(true);
    try {
      const plan = await this.fetchPullPlan();
      this.setBusy(false);
      if (plan === null) {
        this.setStatus("error", i18n("designer.git.status.error"));
        return;
      }
      this.openConfirmPull(plan);
    } catch (x) {
      gitDebug("pull -> plan request rejected: ", x);
      this.setBusy(false);
      this.setStatus("error", i18n("designer.git.status.error"));
    }
  }

  /** Pushes the form's designer JS/CSS and file-management files back into the repository. */
  private async push(): Promise<void> {
    gitDebug("push called, currentValue=", JSON.stringify(this.value));
    if (this.busy) {
      return;
    }
    if (!this.value.trim()) {
      this.clearDetail();
      this.setStatus("error", i18n("designer.git.status.not_configured"));
      return;
    }
    if (!CodbiGitSyncEditor.isValidUrl(this.value)) {
      this.clearDetail();
      this.validate();
      return;
    }
    this.clearDetail();
    this.setStatus("pulling", i18n("designer.git.status.pushing"));
    this.setBusy(true);
    try {
      const data = await this.request("push");
      this.setBusy(false);
      gitDebug("push response=", JSON.stringify(data));
      if (data?.ok === true) {
        this.setStatus("ok", i18n("designer.git.status.pushed"));
        // Refresh the detail view so the status reflects the just-published content.
        void this.checkStatus();
      } else {
        gitDebug("push -> backend error=", String(data?.error ?? "unknown"));
        this.clearDetail();
        this.setStatus("error", String(data?.error ?? i18n("designer.git.status.error")));
      }
    } catch (x) {
      gitDebug("push -> request rejected: ", x);
      this.setBusy(false);
      this.clearDetail();
      this.setStatus("error", i18n("designer.git.status.error"));
    }
  }

  /**
   * Computes the pull plan from the current status: files that will be CHANGED (`behind`), ADDED
   * (`missing`) and REMOVED from the form (`stale`). Returns `null` when the status cannot be read.
   */
  private async fetchPullPlan(
    ref?: string,
  ): Promise<{ changed: string[]; added: string[]; removed: string[] } | null> {
    const data = await this.request("status", ref ? { ref } : undefined);
    if (data?.ok !== true) {
      return null;
    }
    const files = Array.isArray(data.files) ? (data.files as Record<string, unknown>[]) : [];
    const changed = files.filter((f) => f.status === "behind").map((f) => String(f.path ?? ""));
    const added = files.filter((f) => f.status === "missing").map((f) => String(f.path ?? ""));
    const removed = Array.isArray(data.stale) ? (data.stale as unknown[]).map((entry) => String(entry)) : [];
    return { changed, added, removed };
  }

  /**
   * Executes the actual pull request (after the user confirmed the plan). [removeNames] are the
   * checked to-be-deleted form files; every other stale file is left untouched.
   */
  private async doPull(removeNames: string[], ref?: string | null): Promise<void> {
    this.clearDetail();
    this.setStatus("pulling", i18n("designer.git.status.pulling"));
    this.setBusy(true);
    try {
      const data = await this.request("pull", {
        remove: removeNames.join(","),
        ...(ref ? { ref } : {}),
      });
      this.setBusy(false);
      gitDebug("pull response=", JSON.stringify(data));
      if (data?.ok === true) {
        this.setStatus("ok", i18n("designer.git.status.pulled"));
        // The backend wrote the files into the form version; reload the designer so the edited form
        // picks up the new JS/CSS and file-management entries. The reload overlay was already shown
        // when the user confirmed the pull.
        window.setTimeout(() => window.location.reload(), 900);
      } else {
        gitDebug("pull -> backend error=", String(data?.error ?? "unknown"));
        this.clearDetail();
        this.setStatus("error", i18n("designer.git.status.error"));
      }
    } catch (x) {
      gitDebug("pull -> request rejected: ", x);
      this.setBusy(false);
      this.clearDetail();
      this.setStatus("error", i18n("designer.git.status.error"));
    }
  }

  /** Shows the shared CodBi "designer is reloading" overlay (best-effort, cosmetic only). */
  private showReloadOverlay(): void {
    try {
      (
        window as unknown as {
          CodbiReloadOverlay?: { show: (message?: string) => void };
        }
      ).CodbiReloadOverlay?.show();
    } catch {
      /* The overlay is cosmetic — never block the reload. */
    }
  }

  /** Performs a GET request against the plugin servlet and parses the JSON response. */
  private request(
    action: string,
    extraParams?: Record<string, string>,
  ): Promise<Record<string, unknown> | undefined> {
    let url = this.actionUrl(action);
    if (extraParams) {
      const query = Object.entries(extraParams)
        .map(([key, value]) => `${encodeURIComponent(key)}=${encodeURIComponent(value)}`)
        .join("&");
      if (query) {
        url += `${url.includes("?") ? "&" : "?"}${query}`;
      }
    }
    gitDebug("request action=", action, "url=", url);
    return new Promise((resolve, reject) => {
      getJQuery()
        .ajax({
          url,
          type: "GET",
          dataType: "json",
        })
        .done((data: unknown) => {
          gitDebug("request OK action=", action, "data=", JSON.stringify(data));
          resolve(typeof data === "object" && data !== null ? (data as Record<string, unknown>) : undefined);
        })
        .fail((xhr: unknown, statusText: unknown, error: unknown) => {
          const status = statusText as string;
          const httpStatus =
            typeof xhr === "object" && xhr !== null && "status" in xhr
              ? String((xhr as { status: unknown }).status)
              : "unknown";
          gitDebug("request FAIL action=", action, "httpStatus=", httpStatus, "statusText=", status, "error=", error);
          reject(new Error("request failed"));
        });
    });
  }

  private setBusy(busy: boolean): void {
    this.busy = busy;
    this.checkButton.disabled = busy;
    this.pullButton.disabled = busy;
    this.pushButton.disabled = busy;
    this.versionsButton.disabled = busy;
    this.input.disabled = busy;
  }

  getElement(): JQuery {
    return $(this.root);
  }

  getValue(): string {
    return this.value;
  }

  setValue(value: unknown): void {
    this.value = value == null ? "" : String(value);
    this.input.value = this.value;
    gitDebug("setValue (editor loaded/populated) received=", JSON.stringify(value), "-> this.value=", JSON.stringify(this.value));
    if (this.value.trim()) {
      void this.checkStatus();
    } else {
      gitDebug("setValue -> not_configured because received value is empty");
      this.clearDetail();
      this.setStatus("idle", i18n("designer.git.status.not_configured"));
    }
  }
}
