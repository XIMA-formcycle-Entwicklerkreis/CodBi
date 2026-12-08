// #region Imports
import { $, Editors, type IPropertyDescriptor, type TEditorCfg } from "@de-xima/fc-form-designer";
import {
  findGuardRow,
  GUARD_SECTION_ROW_COUNT,
  onGuardStylingFold,
  readGuardStylingCollapsed,
  setFollowingRowsCollapsed,
  setGuardStylingCollapsed,
} from "./guardFold.js";
// #endregion Imports

/**
 * The foldable section-header editor for the Guardian widget-presentation overrides.
 *
 * The feature requires the "Schutzfunktion" dropdown and the four corresponding override properties
 * to live in a foldable section that is **initially folded** (Option B: four separate property rows
 * below a collapsed section-header row).
 *
 * This editor renders the section-header row. It does not store a value — its only job is to toggle
 * the collapsed/expanded state of the following four override rows (widget CSS, widget animation,
 * dark CSS, dark animation). The actual show/hide of each override row is handled by each override
 * editor itself (`CodbiGuardCssEditor` / `CodbiGuardAnimationEditor`) through a shared, framework
 * agnostic channel (`guardFold.ts`): this header dispatches the state, the override editors apply it
 * to their own row. On mount the header ensures the section is folded (the initial state).
 *
 * The section-header row is intentionally label-free (no visible section title) so the fold/unfold
 * button can span the full panel width. The button itself stays clean: it only carries the chevron
 * and the white vertical ("gewölbt") gradient — the Guardian workflow-node icon does **not** live
 * inside the button. Instead, {@link GuardCustomizationGroupEditor#mountLabelIcon} replaces the
 * visible FORMCYCLE property label ("Guardian-Anpassung") with the blue verified-shield
 * `guardian-icon.svg` the CodeGuardian node uses, so the icon is shown in place of the label while the
 * original label text is retained only as an accessible tooltip/`aria-label`. When unfolded, the
 * guard_switch dropdown and the four override rows are revealed and their FORMCYCLE property labels
 * are tinted shield-blue (that is the visual cue used instead of a box border), so the whole
 * "Guardian-Anpassung" block reads as one unit.
 */
export const GuardCustomizationGroupEditorType =
  "com.github.xima_formcycle_entwicklerkreis.fc.plugin:fc-plugin-codbi:GuardCustomizationGroupEditor";

/** Describes {@link GuardCustomizationGroupEditorType}. */
export interface IGuardCustomizationGroupEditorDescriptor
  extends IPropertyDescriptor<typeof GuardCustomizationGroupEditorType> {
  /**
   * Whether to hide the framework-generated companion row next to this section-header row (defaults to
   * `true`, i.e. the section header must not render a companion). Mirrors the same knob used by the
   * other CodBi panel editors.
   */
  showCompanion?: boolean;
}

/** Augments **@de-xima/fc-form-designer** so the editor is known to the {@link IEditorMap}. */
declare module "@de-xima/fc-form-designer" {
  export interface IEditorMap {
    [GuardCustomizationGroupEditorType]: {
      descriptor: IGuardCustomizationGroupEditorDescriptor;
      editor: GuardCustomizationGroupEditor;
      value: string;
    };
  }
}

/** Id of the injected stylesheet for the section header. */
const GUARD_GROUP_STYLE_ID = "codbi-guard-group-editor-style";

/** Absolute URL of the Guardian workflow-node icon (`guardian-icon.svg`) served by the plugin's
 *  `Resource` servlet — the same blue verified-shield the CodeGuardian node uses on the canvas. */
const GUARDIAN_ICON_URL = (() => {
  const baseURL = `${window.location.href.split("/").slice(0, 4).join("/")}/`;
  const path = encodeURIComponent("/com/github/xima_formcycle_entwicklerkreis/fc/plugin/codbi/guardian-icon.svg");
  return `${baseURL}plugin?name=Resource&Path=${path}`;
})();

/** Installs the stylesheet for the section-header toggle once. */
export function ensureGuardGroupEditorStyle(): void {
  try {
    if (typeof document === "undefined" || document.getElementById(GUARD_GROUP_STYLE_ID)) {
      return;
    }
    const style = document.createElement("style");
    style.id = GUARD_GROUP_STYLE_ID;
    style.textContent = `
/* The designer theme styles property-panel buttons and labels with strong, high-specificity
   selectors. Our injected stylesheet must beat them, so the Guardian section keeps its darkorange
   border, darkorange arrow, shield-blue label tint and transparent toggle fill in every FC skin.
   The selectors are prefixed with html to raise their specificity and the user-visible
   properties carry !important so no later or more specific theme rule can undo them. */
html .codbi-guard-group-toggle {
 display: inline-flex !important;
 align-items: center !important;
 justify-content: center !important;
 gap: 8px !important;
 width: 100% !important;
 padding: 6px 12px !important;
 border: 1px solid darkorange !important;
 border-radius: 6px !important;
 /* Gewoelbter (convex) button look: a white vertical gradient running light at the top to a shade
    darker at the bottom, replacing the flat transparent fill. */
 background: linear-gradient(to bottom, #ffffff 0%, #f4f4f4 100%) !important;
 color: darkorange !important;
 font-size: 11px !important;
 font-weight: 700 !important;
 text-transform: uppercase !important;
 letter-spacing: .4px !important;
 cursor: pointer !important;
 transition: background-color .15s ease, border-color .15s ease !important;
}
html .codbi-guard-group-toggle:hover {
 background: rgba(255, 140, 0, .10) !important;
 border-color: darkorange !important;
}
html .codbi-guard-group-toggle:focus-visible {
 outline: 2px solid #ff8c00 !important;
 outline-offset: 2px !important;
}
html .codbi-guard-group-toggle .codbi-guard-group-chevron {
 font-size: 10px !important;
 color: darkorange !important;
}
/* The Guardian workflow-icon that replaces the section's property LABEL ("Guardian-Anpassung").
   These rules mirror the CodeGuardian node icon EXACTLY (see GuardianNodePlugin.buildPrototypeIcon):
   the FontAwesome fa fa-shield glyph is kept but rendered TRANSPARENT (color: transparent), so only
   the guardian-icon.svg shows — the blue shield WITH its white check mark and the soft blue glow.
   The em-based sizing (1.4em background inside a 1.5em box) reproduces the node's proportions and
   guarantees the fill is never clipped. The SVG URL is applied to the element's inline style. */
html .codbi-guard-group-label-icon {
 color: transparent !important;
 background-repeat: no-repeat !important;
 background-position: center !important;
 background-size: 1.4em 1.4em !important;
 display: inline-block !important;
 width: 1.5em !important;
 height: 1.5em !important;
 vertical-align: middle !important;
 filter: drop-shadow(0 0 .18em rgba(37, 99, 235, .55)) !important;
}
/* Centers the replacement icon inside its property label both horizontally and vertically. The class
   below is added by mountLabelIcon to the label element hosting the icon. */
html .codbi-guard-group-label {
 display: flex !important;
 align-items: center !important;
 justify-content: center !important;
 min-height: 1.5em !important;
}
/* Expanded state: the toggle keeps its darkorange frame + the white convex gradient fill; the group
   is indicated by the shield-blue property labels of the revealed rows below. */
html .codbi-guard-group-toggle.codbi-guard-group-open {
 border-color: darkorange !important;
 background: linear-gradient(to bottom, #ffffff 0%, #f4f4f4 100%) !important;
}
html .codbi-guard-group-toggle.codbi-guard-group-open:hover {
 border-color: darkorange !important;
 background: linear-gradient(to bottom, #ffffff 0%, #f4f4f4 100%) !important;
}
/* Each property row unfolded inside the Guardian section (the guard_switch dropdown and the four
   override rows) has its FORMCYCLE property LABEL tinted shield-blue. The row itself carries the
   codbi-guard-group-row class (added/removed by guardFold.ts); the label is matched with a
   tolerant descendant selector so we do not depend on the designer's internal label class name.
   The html prefix plus !important likewise beat the theme's label rules. */
html .codbi-guard-group-row label,
html .codbi-guard-group-row [class*="label"] {
	color: #2563eb !important;
	font-weight: 600 !important;
}
`;
    document.head.appendChild(style);
  } catch (x) {
    console.error("[CodBi] Failed to install the Guardian section-header style", x);
  }
}

/** Foldable section-header row that toggles the four Guardian widget-override rows below it. */
export class GuardCustomizationGroupEditor extends Editors.BaseEditor<typeof GuardCustomizationGroupEditorType> {
  private readonly button: HTMLButtonElement;
  private readonly chevron: HTMLSpanElement;
  private _collapsed = true;
  private unsubscribeFold: (() => void) | null = null;
  /** Cancels retry chains that belong to a superseded fold state (user toggled in between). */
  private foldGeneration = 0;

  constructor(config: TEditorCfg<IGuardCustomizationGroupEditorDescriptor>) {
    super(config, "", "text");

    this._collapsed = readGuardStylingCollapsed();

    this.button = document.createElement("button");
    this.button.type = "button";
    this.button.className = "codbi-guard-group-toggle";
    this.button.setAttribute("aria-expanded", String(!this._collapsed));
    // No visible section label: the fold/unfold button spans the full panel width. The registration
    // label is kept only as an accessible tooltip / aria-label.
    this.button.title = String(config.label ?? "");
    this.button.setAttribute("aria-label", String(config.label ?? ""));

    // The Guardian workflow-node icon replaces the section's property LABEL ("Guardian-Anpassung")
    // instead of sitting inside the toggle (see mountLabelIcon). The registration label stays only as
    // the accessible tooltip/aria-label on the button (and later on the label element itself).
    this.mountLabelIcon();

    this.chevron = document.createElement("span");
    this.chevron.className = "codbi-guard-group-chevron";
    this.chevron.textContent = "▲";
    this.button.appendChild(this.chevron);

    this.button.addEventListener("click", (event) => {
      event.preventDefault();
      event.stopPropagation();
      this.toggle();
    });

    // Keep this header's chevron + the section rows in sync if another header instance (or a
    // re-render) toggles.
    this.unsubscribeFold = onGuardStylingFold((collapsed) => this.switchTo(collapsed));

    // The section starts (and stays) folded: fold the following rows (the Guardian "Schutzfunktion"
    // dropdown + the four override rows) and persist the state to the shared channel so override
    // editors that mount later collapse their own rows too.
    this.applyRows(this._collapsed);
    setGuardStylingCollapsed(this._collapsed);
  }

  /**
   * The number of rows this header folds below itself — every Guardian property row, including the
   * credentials, the four widget overrides, the corner and the whole honeypot block. Also the range
   * that gets the shield-blue label tint while expanded (see [GUARD_SECTION_ROW_COUNT]).
   */
  private get rowCount(): number {
    return GUARD_SECTION_ROW_COUNT;
  }

  /** Folds/expands the DOM rows that follow this header's row. */
  private applyRows(collapsed: boolean): void {
    const generation = ++this.foldGeneration;
    this.applyRowsWithRetry(collapsed, generation, 0);
  }

  /**
   * Applies the fold state and retries while the following rows are still mounting.
   *
   * FORMCYCLE renders the property rows AFTER this header's editor. On a page load whose persisted
   * state is **expanded** (`localStorage` = `"0"`), the constructor runs before those rows exist, so
   * the first pass reaches none of them and no row receives `.codbi-guard-group-row` — the labels
   * stayed black until the section was folded and unfolded once. Each retry is idempotent; the chain
   * stops as soon as every row was reached (or after ~2 s) and is cancelled by a newer fold state.
   */
  private applyRowsWithRetry(collapsed: boolean, generation: number, attempt: number): void {
    if (generation !== this.foldGeneration) {
      return;
    }
    const touched = setFollowingRowsCollapsed(this.button, this.rowCount, collapsed);
    if (touched < this.rowCount && attempt < 40) {
      setTimeout(() => this.applyRowsWithRetry(collapsed, generation, attempt + 1), 50);
    }
  }

  /** Applies the given collapsed state locally (rows + chevron). */
  private switchTo(collapsed: boolean): void {
    // Always propagate to the DOM, even if the local state happens to match, because rows may have
    // been re-rendered in a different order.
    this._collapsed = collapsed;
    this.button.setAttribute("aria-expanded", String(!collapsed));
    this.button.classList.toggle("codbi-guard-group-open", !collapsed);
    this.chevron.textContent = collapsed ? "▲" : "▼";
    this.applyRows(collapsed);
  }

  /** Toggles the section between folded and expanded and broadcasts the new state. */
  private toggle(): void {
    const next = !this._collapsed;
    this.switchTo(next);
    setGuardStylingCollapsed(next);
  }

  /**
   * Replaces the section's property LABEL ("Guardian-Anpassung") with the Guardian workflow-node
   * icon. FORMCYCLE inserts the editor element asynchronously after construction, so we retry until
   * the header row (and its label) is present in the DOM, then swap the label's visible text for the
   * icon. The tooltip stays "Guardian-Anpassung" (carried on the button and mirrored onto the label).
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
      const row = findGuardRow(this.button);
      const editorCell = this.button.parentElement;
      // The property label is the label-like element inside the row that is NOT part of the editor
      // cell (the row holds the LABEL cell + the editor cell as its two children).
      const label = Array.from(
        row.querySelectorAll<HTMLElement>("label, [class*='label'], [class*='header']"),
      ).find((el) => el !== editorCell && !(editorCell?.contains(el) ?? false));
      if (!label) {
        if (attempts++ < 40) {
          setTimeout(place, 50);
        }
        return;
      }
      // Replace the visible label text ("Guardian-Anpassung") with the workflow icon.
      label.textContent = "";
      const icon = document.createElement("span");
      icon.className = "codbi-guard-group-label-icon fa fa-shield";
      icon.style.backgroundImage = `url("${GUARDIAN_ICON_URL}")`;
      icon.setAttribute("aria-hidden", "true");
      // Mark the host label so the injected style centers the icon (see .codbi-guard-group-label rule).
      label.classList.add("codbi-guard-group-label");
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