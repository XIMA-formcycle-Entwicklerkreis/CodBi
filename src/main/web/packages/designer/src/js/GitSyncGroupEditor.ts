// #region Imports
import { $, Editors, type IPropertyDescriptor, type TEditorCfg } from "@de-xima/fc-form-designer";
import {
  GIT_SECTION_ROW_COUNT,
  findGitSyncRow,
  onGitSyncFold,
  readGitSyncCollapsed,
  setFollowingGitSyncRowsCollapsed,
  setGitSyncCollapsed,
} from "./gitSyncFold.js";
// #endregion Imports

/**
 * The foldable section-header editor for the repository-sync configuration in the CodBi form panel.
 *
 * The repository URL, branch, token and the optional basic-auth credentials are rendered as five
 * property rows below a single section-header row. This editor renders that header: it carries no
 * persisted value, only a toggle that folds/expands the five rows below it (the same pattern as the
 * Guardian "Schutzfunktion" section, see `GuardCustomizationGroupEditor`). The section starts folded.
 *
 * The header row is intentionally label-free so the fold button spans the full panel width. The
 * FORMCYCLE property label ("Repository Sync") is replaced by a git-branch icon (kept as an
 * accessible tooltip), so the group reads as one unit with a proper icon exactly like the Guardian
 * section.
 */
export const GitSyncGroupEditorType =
  "com.github.xima_formcycle_entwicklerkreis.fc.plugin:fc-plugin-codbi:GitSyncGroupEditor";

/** Describes {@link GitSyncGroupEditorType}. */
export interface IGitSyncGroupEditorDescriptor
  extends IPropertyDescriptor<typeof GitSyncGroupEditorType> {
  /** Whether to hide the framework-generated companion row (defaults to `true`). */
  showCompanion?: boolean;
}

/** Augments **@de-xima/fc-form-designer** so the editor is known to the {@link IEditorMap}. */
declare module "@de-xima/fc-form-designer" {
  export interface IEditorMap {
    [GitSyncGroupEditorType]: {
      descriptor: IGitSyncGroupEditorDescriptor;
      editor: GitSyncGroupEditor;
      value: string;
    };
  }
}

/** Id of the injected stylesheet for the section header. */
const GIT_GROUP_STYLE_ID = "codbi-git-group-editor-style";

/** Git-branch icon (inline SVG, inherits `currentColor`). */
const GIT_ICON_SVG =
  '<svg viewBox="0 0 16 16" fill="none" stroke="currentColor" stroke-width="1.25" stroke-linecap="round" stroke-linejoin="round" aria-hidden="true"><circle cx="4" cy="3.5" r="1.8"/><circle cx="4" cy="12.5" r="1.8"/><circle cx="12" cy="6.5" r="1.8"/><path d="M4 5.3v5.4"/><path d="M12 8.3c-3.4 1.1-6 1.4-8 .3"/></svg>';

/** Installs the stylesheet for the section-header toggle once. */
export function ensureGitGroupEditorStyle(): void {
  try {
    if (typeof document === "undefined" || document.getElementById(GIT_GROUP_STYLE_ID)) {
      return;
    }
    const style = document.createElement("style");
    style.id = GIT_GROUP_STYLE_ID;
    style.textContent = `
/* The designer theme styles property-panel buttons and labels with strong, high-specificity
   selectors. Our injected stylesheet must beat them, so the repository-sync section keeps the
   darkorange CodBi frame, darkorange chevron and label tint in every FC skin. */
html .codbi-git-group-toggle {
  display: inline-flex !important;
  align-items: center !important;
  justify-content: center !important;
  gap: 8px !important;
  width: 100% !important;
  padding: 6px 12px !important;
  border: 1px solid darkorange !important;
  border-radius: 6px !important;
  background: linear-gradient(to bottom, #ffffff 0%, #f4f4f4 100%) !important;
  color: darkorange !important;
  font-size: 11px !important;
  font-weight: 700 !important;
  text-transform: uppercase !important;
  letter-spacing: .4px !important;
  cursor: pointer !important;
  transition: background-color .15s ease, border-color .15s ease !important;
}
html .codbi-git-group-toggle:hover {
  background: rgba(255, 140, 0, .10) !important;
  border-color: darkorange !important;
}
html .codbi-git-group-toggle:focus-visible {
  outline: 2px solid #ff8c00 !important;
  outline-offset: 2px !important;
}
html .codbi-git-group-toggle .codbi-git-group-chevron {
  font-size: 10px !important;
  color: darkorange !important;
}
/* The git-branch icon that replaces the section's property LABEL ("Repository Sync"). */
html .codbi-git-group-label {
  display: flex !important;
  align-items: center !important;
  justify-content: center !important;
  min-height: 1.5em !important;
}
html .codbi-git-group-label-icon {
  display: inline-block !important;
  width: 1.5em !important;
  height: 1.5em !important;
  color: #b45309 !important;
}
html .codbi-git-group-label-icon svg {
  display: block !important;
  width: 100% !important;
  height: 100% !important;
}
/* Each property row unfolded inside the repository-sync section has its property LABEL tinted
   darkorange, so the whole group reads as one unit (same visual cue as the Guardian section). */
html .codbi-git-sync-group-row label,
html .codbi-git-sync-group-row [class*="label"] {
  color: #b45309 !important;
  font-weight: 600 !important;
}
`;
    document.head.appendChild(style);
  } catch (x) {
    console.error("[CodBi] Failed to install the repository-sync section-header style", x);
  }
}

/** Foldable section-header row that toggles the five repository-sync rows below it. */
export class GitSyncGroupEditor extends Editors.BaseEditor<typeof GitSyncGroupEditorType> {
  private readonly button: HTMLButtonElement;
  private readonly chevron: HTMLSpanElement;
  private _collapsed = true;
  private unsubscribeFold: (() => void) | null = null;
  private foldGeneration = 0;

  constructor(config: TEditorCfg<IGitSyncGroupEditorDescriptor>) {
    super(config, "", "text");

    this._collapsed = readGitSyncCollapsed();

    this.button = document.createElement("button");
    this.button.type = "button";
    this.button.className = "codbi-git-group-toggle";
    this.button.setAttribute("aria-expanded", String(!this._collapsed));
    this.button.title = String(config.label ?? "");
    this.button.setAttribute("aria-label", String(config.label ?? ""));

    this.mountLabelIcon();

    this.chevron = document.createElement("span");
    this.chevron.className = "codbi-git-group-chevron";
    this.chevron.textContent = "▲";
    this.button.appendChild(this.chevron);

    this.button.addEventListener("click", (event) => {
      event.preventDefault();
      event.stopPropagation();
      this.toggle();
    });

    this.unsubscribeFold = onGitSyncFold((collapsed) => this.switchTo(collapsed));

    this.applyRows(this._collapsed);
    setGitSyncCollapsed(this._collapsed);
  }

  /** Applies the given collapsed state to the following rows and the chevron. */
  private applyRows(collapsed: boolean): void {
    const generation = ++this.foldGeneration;
    this.applyRowsWithRetry(collapsed, generation, 0);
  }

  /** Applies the fold state, retrying while the following rows are still mounting. */
  private applyRowsWithRetry(collapsed: boolean, generation: number, attempt: number): void {
    if (generation !== this.foldGeneration) {
      return;
    }
    const touched = setFollowingGitSyncRowsCollapsed(this.button, GIT_SECTION_ROW_COUNT, collapsed);
    if (touched < GIT_SECTION_ROW_COUNT && attempt < 40) {
      setTimeout(() => this.applyRowsWithRetry(collapsed, generation, attempt + 1), 50);
    }
  }

  /** Applies the given collapsed state locally (rows + chevron). */
  private switchTo(collapsed: boolean): void {
    this._collapsed = collapsed;
    this.button.setAttribute("aria-expanded", String(!collapsed));
    this.button.classList.toggle("codbi-git-group-open", !collapsed);
    this.chevron.textContent = collapsed ? "▲" : "▼";
    this.applyRows(collapsed);
  }

  /** Toggles the section between folded and expanded and broadcasts the new state. */
  private toggle(): void {
    const next = !this._collapsed;
    this.switchTo(next);
    setGitSyncCollapsed(next);
  }

  /**
   * Replaces the section's property LABEL ("Repository Sync") with the git-branch icon, retrying
   * until the header row (and its label) is mounted. The tooltip stays the original label text.
   */
  private mountLabelIcon(): void {
    let attempts = 0;
    const place = (): void => {
      if (!this.button.parentElement) {
        if (attempts++ < 40) {
          setTimeout(place, 50);
        }
        return;
      }
      const row = findGitSyncRow(this.button);
      const editorCell = this.button.parentElement;
      const label = Array.from(
        row.querySelectorAll<HTMLElement>("label, [class*='label'], [class*='header']"),
      ).find((el) => el !== editorCell && !(editorCell?.contains(el) ?? false));
      if (!label) {
        if (attempts++ < 40) {
          setTimeout(place, 50);
        }
        return;
      }
      label.textContent = "";
      const icon = document.createElement("span");
      icon.className = "codbi-git-group-label-icon";
      icon.innerHTML = GIT_ICON_SVG;
      icon.setAttribute("aria-hidden", "true");
      label.classList.add("codbi-git-group-label");
      label.appendChild(icon);
      label.title = this.button.title;
      label.setAttribute("aria-label", this.button.title);
    };
    setTimeout(place, 0);
  }

  getElement(): JQuery {
    return $(this.button);
  }

  getValue(): string {
    return "";
  }

  setValue(value: unknown): void {
    // The section header has no persisted value.
    void value;
  }
}
