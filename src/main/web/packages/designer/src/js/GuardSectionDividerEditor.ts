// #region Imports
import { $, Editors, type IPropertyDescriptor, type TEditorCfg } from "@de-xima/fc-form-designer";
import { findGuardRow } from "./guardFold";
// #endregion Imports

/**
 * A **stateless section divider** for the CodBi form panel.
 *
 * It renders a horizontal rule plus an optional caption and stores no value at all. Its only purpose
 * is to visually separate two blocks of Guardian properties (the Friendly Captcha block and the
 * Honeypot block) with a ruler, without introducing a second foldable section — the framework's
 * `GuardCustomizationGroupEditor` is bound to one fold channel and must not be instantiated twice.
 *
 * Usage (see `register-custom-form-properties.ts`):
 *
 * ```ts
 * registerCustomFormProperty({
 *   editor: GuardSectionDividerEditorType,
 *   property: Constants["designer.property.guard_honeypot_section"],
 *   label: i18n("designer.property.guard_honeypot_section"),
 * });
 * ```
 */
export const GuardSectionDividerEditorType =
  "com.github.xima_formcycle_entwicklerkreis.fc.plugin:fc-plugin-codbi:GuardSectionDividerEditor";

/** Describes {@link GuardSectionDividerEditorType}. */
export interface IGuardSectionDividerEditorDescriptor
  extends IPropertyDescriptor<typeof GuardSectionDividerEditorType> {
  /** Whether to hide the framework-generated companion row next to this row (defaults to `true`). */
  showCompanion?: boolean;
}

/** Augments **@de-xima/fc-form-designer** so the editor is known to the {@link IEditorMap}. */
declare module "@de-xima/fc-form-designer" {
  export interface IEditorMap {
    [GuardSectionDividerEditorType]: {
      descriptor: IGuardSectionDividerEditorDescriptor;
      editor: GuardSectionDividerEditor;
      value: string;
    };
  }
}

/** Id of the injected stylesheet for the divider. */
const DIVIDER_STYLE_ID = "codbi-guard-section-divider-style";

/** Absolute URL of the honeypot icon (`honeypot-icon.svg`) served by the plugin's `Resource` servlet —
 *  the amber pot with a bug that replaces the section's property label, mirroring how the Guardian
 *  section uses `guardian-icon.svg` (see `GuardCustomizationGroupEditor`). */
const HONEYPOT_ICON_URL = (() => {
  const baseURL = `${window.location.href.split("/").slice(0, 4).join("/")}/`;
  const path = encodeURIComponent("/com/github/xima_formcycle_entwicklerkreis/fc/plugin/codbi/honeypot-icon.svg");
  return `${baseURL}plugin?name=Resource&Path=${path}`;
})();

/** Installs the divider stylesheet once (darkorange ruler, uppercase caption). */
export function ensureGuardSectionDividerStyle(): void {
  try {
    if (typeof document === "undefined" || document.getElementById(DIVIDER_STYLE_ID)) {
      return;
    }
    const style = document.createElement("style");
    style.id = DIVIDER_STYLE_ID;
    style.textContent = `
html .codbi-guard-divider {
  display: flex !important;
  align-items: center !important;
  gap: 8px !important;
  width: 100% !important;
  margin: 10px 0 2px !important;
  user-select: none !important;
  pointer-events: none !important;
}
html .codbi-guard-divider::before {
  content: "" !important;
  flex: 1 1 auto !important;
  height: 2px !important;
  border-radius: 1px !important;
  background: linear-gradient(to right, darkorange, rgba(255, 140, 0, .15)) !important;
}
html .codbi-guard-divider::after {
  content: "" !important;
  flex: 1 1 auto !important;
  height: 2px !important;
  border-radius: 1px !important;
  background: linear-gradient(to left, darkorange, rgba(255, 140, 0, .15)) !important;
}
/* The section's FORMCYCLE property label ("Honeypot", rendered as .xm-pe-row-label) is replaced by
   the honeypot icon, centered exactly like the Guardian section's shield icon above. The selectors
   mirror GuardCustomizationGroupEditor's label/icon rules and carry !important so no designer theme
   rule can override the centering. */
html .codbi-guard-divider-label {
  display: flex !important;
  align-items: center !important;
  justify-content: center !important;
  min-height: 1.5em !important;
}
html .codbi-guard-divider-label-icon {
  color: transparent !important;
  background-repeat: no-repeat !important;
  background-position: center !important;
  background-size: 1.35em 1.35em !important;
  display: inline-block !important;
  width: 1.5em !important;
  height: 1.5em !important;
  vertical-align: middle !important;
  filter: drop-shadow(0 0 .18em rgba(217, 119, 6, .55)) !important;
}
`;
    document.head.appendChild(style);
  } catch (x) {
    console.error("[CodBi] Failed to install the Guardian divider style", x);
  }
}

/** Renders the ruler row; carries no value. */
export class GuardSectionDividerEditor extends Editors.BaseEditor<typeof GuardSectionDividerEditorType> {
  private readonly root: HTMLDivElement;

  constructor(config: TEditorCfg<IGuardSectionDividerEditorDescriptor>) {
    super(config, "", "text");
    ensureGuardSectionDividerStyle();
    const caption = String(config.label ?? "");
    // The caption is visually HIDDEN: the FORMCYCLE property label of this row already shows the
    // section title (tinted shield-blue like every other Guardian row), so rendering it twice looked
    // like a duplicate. The hidden span is still part of the row's `textContent`, which is what the
    // section header uses to recognise and fold this row (see `setFollowingRowsCollapsed`), so the
    // row must keep some text.
    this.root = document.createElement("div");
    this.root.className = "codbi-guard-divider";
    this.root.title = caption;
    const sr = document.createElement("span");
    sr.className = "codbi-guard-divider__sr";
    sr.hidden = true;
    sr.textContent = caption;
    this.root.appendChild(sr);
    this.mountLabelIcon(caption);
  }

  /**
   * Replaces the row's FORMCYCLE property label (`.xm-pe-row-label`, showing "Honeypot") with the
   * honeypot icon, centered exactly like the Guardian section's shield icon further above (see
   * `GuardCustomizationGroupEditor.mountLabelIcon`).
   *
   * FORMCYCLE inserts the editor element asynchronously after construction, so the row and its label
   * are located with a short retry loop instead of assuming they already exist. The hidden caption
   * span inside the editor keeps the row's `textContent` non-empty, which is what the section fold
   * (`setFollowingRowsCollapsed`) uses to recognise and hide this row — clearing the visible label
   * therefore does not break folding.
   */
  private mountLabelIcon(caption: string): void {
    let attempts = 0;
    const place = (): void => {
      const editorCell = this.root.parentElement;
      const row = findGuardRow(this.root);
      if (!editorCell || !row || row === this.root) {
        if (attempts++ < 40) {
          setTimeout(place, 50);
        }
        return;
      }
      // The property label is the label-like element inside the row that is NOT part of the editor
      // cell (the row holds the LABEL cell and the editor cell as its two children).
      const label = Array.from(
        row.querySelectorAll<HTMLElement>("label, [class*='label'], [class*='header']"),
      ).find((el) => el !== editorCell && !editorCell.contains(el));
      if (!label) {
        if (attempts++ < 40) {
          setTimeout(place, 50);
        }
        return;
      }
      label.textContent = "";
      const icon = document.createElement("span");
      icon.className = "codbi-guard-divider-label-icon fa fa-bug";
      icon.style.backgroundImage = `url("${HONEYPOT_ICON_URL}")`;
      icon.setAttribute("aria-hidden", "true");
      // Mark the host label so the injected style centers the icon (see .codbi-guard-divider-label).
      label.classList.add("codbi-guard-divider-label");
      label.appendChild(icon);
      label.title = caption;
      label.setAttribute("aria-label", caption);
    };
    setTimeout(place, 0);
  }

  getElement(): JQuery {
    return $(this.root);
  }

  /** The divider stores nothing; the empty value keeps the framework happy. */
  getValue(): string {
    return "";
  }

  setValue(): void {
    // No value to display.
  }
}
