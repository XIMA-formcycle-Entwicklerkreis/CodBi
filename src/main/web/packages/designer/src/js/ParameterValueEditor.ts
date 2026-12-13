// #region Imports
import { i18n as i18nTyped } from "./i18n.js";
// #endregion Imports

/**
 * The **ALT+X large value editor** for the single-line parameter inputs of the CodBi config panels.
 *
 * A CodBi parameter value is often far longer than the narrow input field of the property panel can
 * show (a long CSS declaration list, an EP expression, a template snippet, a comma separated list…).
 * The value therefore cannot be read or edited comfortably in place. This module renders a modal
 * dialog with ONE big, WRAPPING editor for exactly that value:
 *
 * - the header names the **functionality** the parameter belongs to plus the **parameter** name;
 * - the content is wrapped, so the whole value is readable at a glance;
 * - when the dialog closes, the content is folded back into a **single line** (the parameter inputs
 *   are single-line controls and cannot store line breaks) — see {@link toSingleLine };
 * - **Tab / Shift+Tab** do NOT close the dialog: they jump to the next / previous parameter field of
 *   the panel, apply the current edit and re-title the dialog. Only when the Tab would leave the
 *   panel's parameter fields does the dialog close (focus returns to the panel, so the user can keep
 *   tabbing through the property panel as usual).
 *
 * The caller describes the navigable fields via {@link IParameterValueField }, so this module stays
 * independent of the (two) config panels that host parameter rows.
 */

/** Loosened `i18n` accessor (see `FunctionalityConfigEditor` for the rationale). */
const i18n = i18nTyped as unknown as (key: string) => string;

/** CodBi brand accent used for the dialog chrome (matches the other CodBi popups). */
const PVE_ACCENT = "darkorange";

/** The dialog's self-contained stylesheet (injected once per target document). */
const PVE_CSS = `
.codbi-pve{--pve-accent:${PVE_ACCENT};font-family:system-ui,-apple-system,"Segoe UI",Roboto,sans-serif;font-size:12px;color:#172b4d}
.codbi-pve-overlay{position:fixed;inset:0;z-index:100010;background:rgba(9,30,66,.38)}
.codbi-pve-popup{position:fixed;left:50%;top:50%;transform:translate(-50%,-50%);display:flex;flex-direction:column;width:min(920px,88vw);height:min(560px,78vh);min-width:380px;min-height:220px;background:#fff;border:2px solid var(--pve-accent);border-radius:8px;box-shadow:0 12px 36px rgba(0,0,0,.45);overflow:hidden}
.codbi-pve-head{display:flex;flex-direction:column;gap:3px;padding:10px 14px 8px;border-bottom:1px solid #f0d3a4;background:rgba(255,165,0,.10)}
.codbi-pve-title{display:flex;align-items:baseline;gap:6px;font-weight:700;font-size:13px;line-height:1.3;color:#7a4600}
.codbi-pve-func{flex:0 1 auto;min-width:0;overflow-wrap:anywhere;word-break:break-word}
.codbi-pve-sep{flex:0 0 auto;color:#b07d1a;font-weight:700}
.codbi-pve-param{flex:0 1 auto;min-width:0;color:#172b4d;overflow-wrap:anywhere;word-break:break-word}
.codbi-pve-hint{color:#6b778c;font-size:11px;line-height:1.35;overflow-wrap:anywhere}
.codbi-pve-body{position:relative;flex:1 1 auto;min-height:0;display:flex;padding:10px 14px}
.codbi-pve-input{flex:1 1 auto;min-width:0;min-height:0;box-sizing:border-box;border:1px solid #e6cf9a;border-radius:4px;background:#fffdf7;color:inherit;font:12px/1.5 ui-monospace,SFMono-Regular,Consolas,"Liberation Mono",monospace;padding:8px 10px;resize:none;white-space:pre-wrap;overflow-wrap:anywhere;word-break:break-word;tab-size:4}
.codbi-pve-input:focus{outline:2px solid var(--pve-accent);outline-offset:-1px;border-color:var(--pve-accent);background:#fff}
.codbi-pve-foot{display:flex;align-items:center;gap:8px;padding:10px 14px;border-top:1px solid #f0d3a4}
.codbi-pve-count{margin-right:auto;color:#6b778c;font-size:11px}
.codbi-pve-btn{border:1px solid transparent;border-radius:4px;padding:6px 16px;font:inherit;font-weight:600;cursor:pointer}
.codbi-pve-btn--ghost{background:#fff;border-color:#c1c7d0;color:#172b4d}
.codbi-pve-btn--ghost:hover{background:#f4f5f7}
.codbi-pve-btn--primary{background:var(--pve-accent);color:#fff;font-weight:700;box-shadow:0 1px 3px rgba(0,0,0,.25)}
.codbi-pve-btn--primary:hover{background:#ff8c00}
`;

/**
 * Folds an arbitrary text into the SINGLE LINE the parameter inputs can store.
 *
 * Every line break (plus the whitespace around it) becomes ONE space, so a wrapped/pasted multi-line
 * text survives as one readable line instead of being silently truncated by the browser. Leading and
 * trailing whitespace is removed — it carries no meaning in a CodBi parameter value.
 *
 * @param value The (possibly multi-line) editor content.
 * @returns The single-line value written back to the parameter.
 */
export function toSingleLine(value: unknown): string {
  return String(value ?? "")
    .replace(/\s*(?:\r\n|\r|\n)+\s*/g, " ")
    .trim();
}

/** One parameter value field the dialog can display and navigate through. */
export interface IParameterValueField {
  /** The functionality the parameter belongs to — shown in the dialog's header. */
  functionality: string;
  /** The parameter's name — shown in the dialog's header. */
  parameter: string;
  /** Reads the field's CURRENT value (live from the panel). */
  read: () => string;
  /** Persists a (single-line) value back into the panel/attribute table. */
  write: (value: string) => void;
  /** Restores the keyboard focus to the originating control when the dialog closes (optional). */
  focus?: () => void;
}

/** Options accepted by {@link openParameterValueEditor }. */
export interface IParameterValueEditorOptions {
  /** The document the dialog is rendered into (usually the designer canvas document). */
  document: Document;
  /** The fields the dialog can show, in the visual order of the panel. */
  fields: IParameterValueField[];
  /** The index of the field to show first (defaults to `0`). */
  index?: number;
}

/** The attribute carrying a parameter's (bare) name on a parameter value input. */
export const PARAM_ATTRIBUTE = "data-codbi-param";
/** The attribute carrying the functionality a parameter value input belongs to. */
export const FUNC_ATTRIBUTE = "data-codbi-func";
/**
 * The optional attribute selecting which shortcut hints a value field's tooltip shows (`|`-separated
 * i18n keys). Absent = both shortcuts (ALT+X / ALT+E); the EP builder sets just `altX` because
 * ALT+E has no meaning inside its own popup.
 */
export const VALUE_HINTS_ATTRIBUTE = "data-codbi-value-hints";

/** The two shortcut hints a value tooltip shows by default. */
const DEFAULT_VALUE_HINTS = ["designer.widget.functionality.altX", "designer.widget.functionality.altE"];

/**
 * Turns a (possibly empty) value into the native tooltip of a parameter input field.
 *
 * The tooltip carries the WHOLE value (the input itself only shows its visible part) plus the hints
 * for the keyboard shortcuts the field supports.
 *
 * @param name      The parameter's name (the tooltip's caption).
 * @param value     The complete parameter value.
 * @param hintKeys  The i18n keys of the shortcut hints to append (defaults to ALT+X / ALT+E).
 * @returns The tooltip text.
 */
export function valueFieldTitle(name: string, value: string, hintKeys?: string[]): string {
  const text = String(value ?? "");
  const keys = hintKeys && hintKeys.length > 0 ? hintKeys : DEFAULT_VALUE_HINTS;
  const hints = keys.map((key) => i18n(key));

  return [`${text === "" ? name : `${name}: ${text}`}`, ...hints].join("\n");
}

/**
 * Whether the ALT+X value editor is offered for one parameter control.
 *
 * A `<input type="date">` (or `datetime-local`) cannot hold arbitrary text — the browser silently
 * blanks any value that is not a date — so those keep their picker and get no large editor.
 *
 * @param input The rendered parameter control.
 * @returns **true** when the control may be edited through the large dialog.
 */
export function supportsParameterValueEditor(input: HTMLInputElement): boolean {
  const type = String(input?.type ?? "text").toLowerCase();

  return type !== "date" && type !== "datetime-local" && type !== "time" && type !== "month" && type !== "week";
}

/** Replaces `{0}` / `{1}` placeholders of a localized message. */
function formatCount(key: string, chars: number, lines: number): string {
  return i18n(key).replace("{0}", String(chars)).replace("{1}", String(lines));
}

/**
 * Opens the ALT+X large value editor as a modal dialog and handles the Tab navigation between the
 * given parameter fields.
 *
 * Only ONE dialog exists at a time: opening a new one removes a stale predecessor.
 *
 * @param options The editor options (see {@link IParameterValueEditorOptions }). */
export function openParameterValueEditor(options: IParameterValueEditorOptions): void {
  const doc = options.document;
  const fields = (options.fields ?? []).filter((field): field is IParameterValueField => Boolean(field));

  if (!doc || fields.length === 0) {
    return;
  }

  // A second ALT+X replaces the open dialog instead of stacking another one on top of it.
  for (const stale of Array.from(doc.querySelectorAll<HTMLElement>(".codbi-pve-overlay"))) {
    stale.remove();
  }

  // A reusable style element (created lazily, shared across reopenings in the same document).
  let styleEl = doc.head?.querySelector<HTMLStyleElement>("style[data-codbi-pve]");
  if (!styleEl) {
    styleEl = doc.createElement("style");
    styleEl.setAttribute("data-codbi-pve", "");
    styleEl.textContent = PVE_CSS;
    doc.head?.appendChild(styleEl);
  }

  let index = Math.max(0, Math.min(Number(options.index ?? 0) || 0, fields.length - 1));
  /** The value the currently shown field had when it was loaded (used to skip no-op writes). */
  let loaded = "";
  let closed = false;

  const overlay = doc.createElement("div");
  // The base `codbi-pve` class defines the `--pve-accent` custom property (and the base font) that every
  // descendant (popup, inputs, buttons) reads via `var(--pve-accent)`.
  overlay.className = "codbi-pve codbi-pve-overlay";

  const popup = doc.createElement("div");
  popup.className = "codbi-pve-popup";
  popup.setAttribute("role", "dialog");
  popup.setAttribute("aria-modal", "true");

  const head = doc.createElement("div");
  head.className = "codbi-pve-head";
  const title = doc.createElement("div");
  title.className = "codbi-pve-title";
  const funcLabel = doc.createElement("span");
  funcLabel.className = "codbi-pve-func";
  const separator = doc.createElement("span");
  separator.className = "codbi-pve-sep";
  separator.textContent = "›";
  separator.setAttribute("aria-hidden", "true");
  const paramLabel = doc.createElement("span");
  paramLabel.className = "codbi-pve-param";
  title.append(funcLabel, separator, paramLabel);
  const hint = doc.createElement("div");
  hint.className = "codbi-pve-hint";
  hint.textContent = i18n("designer.valueEditor.hint");
  head.append(title, hint);

  const body = doc.createElement("div");
  body.className = "codbi-pve-body";
  const area = doc.createElement("textarea");
  area.className = "codbi-pve-input";
  area.spellcheck = false;
  // `soft` wrapping: the dialog shows the value wrapped, while the STORED value stays single-line.
  area.setAttribute("wrap", "soft");
  area.setAttribute("aria-label", i18n("designer.valueEditor.title"));
  body.appendChild(area);

  const foot = doc.createElement("div");
  foot.className = "codbi-pve-foot";
  const counter = doc.createElement("span");
  counter.className = "codbi-pve-count";
  const cancelButton = doc.createElement("button");
  cancelButton.type = "button";
  cancelButton.className = "codbi-pve-btn codbi-pve-btn--ghost";
  cancelButton.textContent = i18n("designer.valueEditor.cancel");
  const applyButton = doc.createElement("button");
  applyButton.type = "button";
  applyButton.className = "codbi-pve-btn codbi-pve-btn--primary";
  applyButton.textContent = i18n("designer.valueEditor.apply");
  foot.append(counter, cancelButton, applyButton);

  popup.append(head, body, foot);
  overlay.appendChild(popup);

  /** Updates the "characters / lines" counter below the editor. */
  const updateCounter = (): void => {
    const chars = area.value.length;
    const lines = area.value.split("\n").length;
    counter.textContent = formatCount("designer.valueEditor.count", chars, Math.max(1, lines));
  };

  /** Persists the editor content into the field it belongs to (skipping an unchanged value). */
  const applyCurrent = (): void => {
    const field = fields[index];
    if (!field) {
      return;
    }
    const next = toSingleLine(area.value);
    if (next !== loaded) {
      loaded = next;
      try {
        field.write(next);
      } catch (x) {
        console.error("[CodBi] Value editor: could not write the parameter value", x);
      }
    }
  };

  /** Shows one field: header, content and counter; the caret starts at the end of the value. */
  const show = (nextIndex: number): void => {
    index = Math.max(0, Math.min(nextIndex, fields.length - 1));
    const field = fields[index];
    loaded = String(field.read() ?? "");
    area.value = loaded;
    funcLabel.textContent = field.functionality || i18n("designer.widget.functionality.parameters");
    paramLabel.textContent = field.parameter;
    popup.title = `${funcLabel.textContent} › ${field.parameter}`;
    updateCounter();
    // Long values are usually edited at their end — show that end, not the (identical) beginning.
    area.scrollTop = 0;
    area.scrollLeft = 0;
    area.setSelectionRange(loaded.length, loaded.length);
    try {
      area.focus();
    } catch {
      /* ignore */
    }
  };

  /** Removes the dialog and (by default) restores the focus to the panel's parameter control. */
  const close = (returnFocus: boolean): void => {
    if (closed) {
      return;
    }
    closed = true;
    doc.removeEventListener("keydown", onDocumentKeyDown, true);
    overlay.remove();
    if (returnFocus) {
      try {
        fields[index]?.focus?.();
      } catch {
        /* ignore */
      }
    }
  };

  /** Applies the edit and closes, returning the caret to the originating field. */
  const applyAndClose = (): void => {
    applyCurrent();
    close(true);
  };

  // Keys are handled at the POPUP (not only on the textarea), so Tab works the same while focus is on
  // one of the footer buttons.
  const onPopupKeyDown = (event: KeyboardEvent): void => {
    if (event.key === "Tab") {
      event.preventDefault();
      event.stopPropagation();
      const target = index + (event.shiftKey ? -1 : 1);
      applyCurrent();
      if (target < 0 || target >= fields.length) {
        // The Tab leaves the panel's parameter fields — close, focus the boundary field and let the
        // designer continue with its own tab order.
        close(true);
        return;
      }
      show(target);
      return;
    }
    if (event.key === "Escape") {
      event.preventDefault();
      event.stopPropagation();
      close(true);
      return;
    }
    if (event.key === "Enter" && (event.ctrlKey || event.metaKey)) {
      event.preventDefault();
      event.stopPropagation();
      applyAndClose();
      return;
    }
    if (event.altKey && !event.ctrlKey && !event.metaKey && event.key.length === 1) {
      // ALT shortcuts belong to the dialog while it is open: ALT+X applies and closes, every other ALT
      // combination is swallowed so the designer cannot open ANOTHER dialog on top of this one.
      event.stopPropagation();
      if (event.key.toLowerCase() === "x") {
        event.preventDefault();
        applyAndClose();
      }
    }
  };

  /** Keeps ESC/ALT+X working even when the focus escaped the popup (e.g. to the designer chrome). */
  const onDocumentKeyDown = (event: KeyboardEvent): void => {
    if (event.key === "Escape") {
      event.preventDefault();
      event.stopPropagation();
      close(true);
    }
  };

  area.addEventListener("input", updateCounter);
  popup.addEventListener("keydown", onPopupKeyDown);
  overlay.addEventListener("mousedown", (event) => {
    if (event.target === overlay) {
      applyAndClose();
    }
  });
  cancelButton.addEventListener("click", () => close(true));
  applyButton.addEventListener("click", applyAndClose);

  doc.body.appendChild(overlay);
  doc.addEventListener("keydown", onDocumentKeyDown, true);

  show(index);
}

/**
 * Collects the parameter value inputs of one panel scope (`paramsHost`), in VISUAL order.
 *
 * The panels tag every text-like parameter input with {@link PARAM_ATTRIBUTE}, so the dialog's Tab
 * navigation follows exactly the order the user sees — including branch parameters and the rows a
 * standard configuration contributed.
 *
 * @param scope The parameter table container of a config panel.
 * @returns The navigable inputs (never `null`).
 */
function parameterValueInputs(scope: HTMLElement): HTMLInputElement[] {
  try {
    // No `isConnected` check: a re-render replaces the rows (`replaceChildren`), so the query already
    // excludes stale inputs — and a DETACHED panel (e.g. in a unit test) must work just the same.
    return Array.from(scope.querySelectorAll<HTMLInputElement>(`input[${PARAM_ATTRIBUTE}]`)).filter(
      (input) => !input.disabled && supportsParameterValueEditor(input),
    );
  } catch {
    return [];
  }
}

/** Reads the tooltip hint keys an input requested via {@link VALUE_HINTS_ATTRIBUTE } (optional). */
function hintKeysFor(input: HTMLInputElement): string[] | undefined {
  const raw = input.getAttribute(VALUE_HINTS_ATTRIBUTE);
  if (!raw) {
    return undefined;
  }
  const keys = raw
    .split("|")
    .map((key) => key.trim())
    .filter(Boolean);
  return keys.length > 0 ? keys : undefined;
}

/**
 * Adapts one tagged parameter input to the {@link IParameterValueField} contract.
 *
 * Writing goes through the input's OWN `change` handling (the row's listener persists the attribute and
 * reverts an emptied control), so the dialog behaves exactly like typing into the field.
 *
 * @param input The tagged parameter input.
 * @returns The field descriptor.
 */
function fieldForInput(input: HTMLInputElement): IParameterValueField {
  const name = input.dataset.codbiParam ?? "";
  const hintKeys = hintKeysFor(input);

  return {
    functionality: input.dataset.codbiFunc ?? "",
    parameter: name,
    read: () => input.value,
    write: (value: string) => {
      input.value = value;
      input.title = valueFieldTitle(name, value, hintKeys);
      input.dispatchEvent(new Event("change", { bubbles: true }));
    },
    focus: () => {
      try {
        input.focus();
      } catch {
        /* ignore */
      }
    },
  };
}

/**
 * Opens the ALT+X large value editor for one tagged parameter input of `scope`.
 *
 * The dialog starts at `input` and can Tab through every OTHER parameter input of the same panel.
 *
 * @param input The parameter input the dialog starts at.
 * @param scope The panel's parameter table container (e.g. its `paramsHost`).
 * @returns **true** when the dialog was opened.
 */
export function openParameterValueEditorFor(input: HTMLInputElement, scope: HTMLElement): boolean {
  const inputs = parameterValueInputs(scope);
  const start = inputs.indexOf(input);

  if (start < 0 || inputs.length === 0) {
    return false;
  }

  try {
    openParameterValueEditor({
      document: input.ownerDocument ?? window.document,
      fields: inputs.map((candidate) => fieldForInput(candidate)),
      index: start,
    });
    return true;
  } catch (x) {
    console.error("[CodBi] Value editor: could not open the large value editor", x);
    return false;
  }
}
