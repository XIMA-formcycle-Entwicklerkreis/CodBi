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
`;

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
  private readonly checkButton: HTMLButtonElement;
  private readonly pullButton: HTMLButtonElement;
  private value = "";
  private busy = false;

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

    const status = document.createElement("span");
    status.className = "codbi-git-sync__status";
    status.hidden = true;
    this.status = status;

    const error = document.createElement("div");
    error.className = "codbi-git-sync__error";
    error.hidden = true;
    this.error = error;

    // The input and the two icon buttons share ONE non-wrapping row (buttons sit to the RIGHT of the
    // field, never below it). The status badge sits on its OWN line, the error line underneath it.
    const row = document.createElement("div");
    row.className = "codbi-git-sync__row";
    row.append(input, checkButton, pullButton);
    root.append(row, status, error);
    this.root = root;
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
    try {
      Callbacks["set-property"].fire(property, value, this);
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

  /** Asks the backend whether the form content matches the repository. */
  private async checkStatus(): Promise<void> {
    if (this.busy) {
      return;
    }
    if (!this.value.trim()) {
      this.setStatus("idle", i18n("designer.git.status.not_configured"));
      return;
    }
    if (!CodbiGitSyncEditor.isValidUrl(this.value)) {
      this.validate();
      return;
    }
    this.setStatus("checking", i18n("designer.git.status.checking"));
    this.setBusy(true);
    try {
      const data = await this.request("status");
      this.setBusy(false);
      if (data?.ok === true) {
        this.setStatus(
          data.upToDate ? "ok" : "behind",
          i18n(data.upToDate ? "designer.git.status.up_to_date" : "designer.git.status.behind"),
        );
      } else {
        this.setStatus("error", String(data?.error ?? i18n("designer.git.status.error")));
      }
    } catch {
      this.setBusy(false);
      this.setStatus("error", i18n("designer.git.status.error"));
    }
  }

  /** Pulls the repository files into the form and reloads the designer. */
  private async pull(): Promise<void> {
    if (this.busy) {
      return;
    }
    if (!this.value.trim()) {
      this.setStatus("error", i18n("designer.git.status.not_configured"));
      return;
    }
    if (!CodbiGitSyncEditor.isValidUrl(this.value)) {
      this.validate();
      return;
    }
    // Warn BEFORE pulling when the repository no longer contains files the form still has: those
    // form files will be removed by the pull. The user must confirm the removal first.
    try {
      const status = await this.request("status");
      const stale = Array.isArray(status?.stale) ? (status.stale as unknown[]) : [];
      if (stale.length > 0) {
        const names = stale.map((entry) => String(entry)).join("\n");
        const confirmed = window.confirm(i18n("designer.git.remove.confirm").replace("{0}", names));
        if (!confirmed) {
          this.setStatus("behind", i18n("designer.git.status.behind"));
          return;
        }
      }
    } catch {
      // The status pre-check failed; still attempt the pull (the backend re-checks the removals).
    }

    this.setStatus("pulling", i18n("designer.git.status.pulling"));
    this.setBusy(true);
    try {
      const data = await this.request("pull");
      this.setBusy(false);
      if (data?.ok === true) {
        this.setStatus("ok", i18n("designer.git.status.pulled"));
        // The backend wrote the files into the form version; reload the designer so the edited form
        // picks up the new JS/CSS and file-management entries.
        window.setTimeout(() => window.location.reload(), 900);
      } else {
        this.setStatus("error", String(data?.error ?? i18n("designer.git.status.error")));
      }
    } catch {
      this.setBusy(false);
      this.setStatus("error", i18n("designer.git.status.error"));
    }
  }

  /** Performs a GET request against the plugin servlet and parses the JSON response. */
  private request(action: string): Promise<Record<string, unknown> | undefined> {
    return new Promise((resolve, reject) => {
      getJQuery()
        .ajax({
          url: this.actionUrl(action),
          type: "GET",
          dataType: "json",
        })
        .done((data: unknown) =>
          resolve(typeof data === "object" && data !== null ? (data as Record<string, unknown>) : undefined),
        )
        .fail((_xhr: unknown, _status: unknown, _error: unknown) => reject(new Error("request failed")));
    });
  }

  private setBusy(busy: boolean): void {
    this.busy = busy;
    this.checkButton.disabled = busy;
    this.pullButton.disabled = busy;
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
    if (this.value.trim()) {
      void this.checkStatus();
    } else {
      this.setStatus("idle", i18n("designer.git.status.not_configured"));
    }
  }
}
