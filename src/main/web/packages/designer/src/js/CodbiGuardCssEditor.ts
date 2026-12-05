// #region Imports
import { $, Callbacks, Editors, type IPropertyDescriptor, type TEditorCfg } from "@de-xima/fc-form-designer";
import { attachCssValueTooltip, openCssEditor, type ICssParameterSpec } from "./CssEditor.js";
import { findGuardRow, onGuardStylingFold, readGuardStylingCollapsed } from "./guardFold.js";
import { i18n } from "./i18n.js";
// #endregion Imports

/**
 * Launcher editors for the Guardian widget-presentation overrides in the form's CodBi panel.
 *
 * Every override ("Schutzfunktion" → custom CSS / animation / dark CSS / dark animation) is stored as
 * an independent form property and rendered as a compact launcher button in the property panel's main
 * window. Clicking it opens the shared CodBi CSS editor (`openCssEditor` with `cssKind: "stylesheet"`),
 * which already supports full stylesheets including `@keyframes`. The current value is displayed in a
 * rich hover tooltip via {@link attachCssValueTooltip}; the persisted property value travels through
 * `Callbacks["set-property"]` exactly like the other custom editors.
 */

/**
 * Editor for the two plain stylesheet overrides:
 * - `codbi-prop-guard-widget-css` (light widget CSS)
 * - `codbi-prop-guard-widget-dark-css` (dark widget CSS)
 */
export const CodbiGuardCssEditorType =
  "com.github.xima_formcycle_entwicklerkreis.fc.plugin:fc-plugin-codbi:CodbiGuardCssEditor";

/**
 * Editor for the two animation overrides:
 * - `codbi-prop-guard-widget-animation` (light widget animation)
 * - `codbi-prop-guard-widget-dark-animation` (dark widget animation)
 *
 * This is the dedicated **CSS animation editor** requested with the feature: it opens the same CSS
 * editor (so `@keyframes` blocks are supported) but offers a ready-made keyframe template as a
 * starting point and is labelled/tooltipped as an animation editor.
 */
export const CodbiGuardAnimationEditorType =
  "com.github.xima_formcycle_entwicklerkreis.fc.plugin:fc-plugin-codbi:CodbiGuardAnimationEditor";

/** Describes {@link CodbiGuardCssEditorType}. */
export interface ICodbiGuardCssEditorDescriptor extends IPropertyDescriptor<typeof CodbiGuardCssEditorType> {
  /**
   * Whether to hide the framework-generated companion row next to this property (defaults to `true`,
   * i.e. an override row must not render a duplicate companion). Mirrors the same knob used by the
   * other CodBi panel editors.
   */
  showCompanion?: boolean;
}

/** Describes {@link CodbiGuardAnimationEditorType}. */
export interface ICodbiGuardAnimationEditorDescriptor
  extends IPropertyDescriptor<typeof CodbiGuardAnimationEditorType> {
  /**
   * Whether to hide the framework-generated companion row next to this property (defaults to `true`,
   * i.e. an override row must not render a duplicate companion). Mirrors the same knob used by the
   * other CodBi panel editors.
   */
  showCompanion?: boolean;
}

/** Augments **@de-xima/fc-form-designer** so both editors are known to the {@link IEditorMap}. */
declare module "@de-xima/fc-form-designer" {
  export interface IEditorMap {
    [CodbiGuardCssEditorType]: {
      descriptor: ICodbiGuardCssEditorDescriptor;
      editor: CodbiGuardCssEditor;
      value: string;
    };
    [CodbiGuardAnimationEditorType]: {
      descriptor: ICodbiGuardAnimationEditorDescriptor;
      editor: CodbiGuardAnimationEditor;
      value: string;
    };
  }
}

/** Id of the injected stylesheet shared by the Guardian override launcher buttons. */
const GUARD_CSS_BUTTON_STYLE_ID = "codbi-guard-css-editor-style";

/** i18n keys for the button texts (shared between both editor classes). */
const EDIT_KEY = "designer.property.guard_widget_css.edit" as const;
const ADD_KEY = "designer.property.guard_widget_css.add" as const;
const EDIT_ANIM_KEY = "designer.property.guard_widget_animation.edit" as const;
const ADD_ANIM_KEY = "designer.property.guard_widget_animation.add" as const;

/** Installs the stylesheet for the Guardian override launcher buttons once. */
export function ensureGuardCssEditorStyle(): void {
  try {
    if (typeof document === "undefined" || document.getElementById(GUARD_CSS_BUTTON_STYLE_ID)) {
      return;
    }
    const style = document.createElement("style");
    style.id = GUARD_CSS_BUTTON_STYLE_ID;
    // The designer theme styles property-panel buttons with strong, high-specificity selectors
    // (including a blue border). Our injected stylesheet must beat them so every Guardian override
    // launcher — including the Widget-Animation row — keeps the same darkorange outline as the
    // others in every FC skin. As in GuardCustomizationGroupEditor, the selectors are prefixed with
    // `html` to raise specificity and the user-visible properties carry !important so no later or
    // more specific theme rule can undo them.
    style.textContent = `
html .codbi-guard-css-button {
  display: inline-flex !important;
  align-items: center !important;
  justify-content: center !important;
  gap: 6px !important;
  width: 100% !important;
  padding: 4px 12px !important;
  border: 1px solid darkorange !important;
  border-radius: 999px !important;
  background: transparent !important;
  color: #925400 !important;
  font-size: 11px !important;
  font-weight: 600 !important;
  cursor: pointer !important;
  box-shadow: 0 0 .25em rgba(0, 0, 0, .25) !important;
  transition: background-color .15s ease, color .15s ease !important;
}
html .codbi-guard-css-button:hover {
  border-color: darkorange !important;
  background: rgba(255, 140, 0, .18) !important;
  color: #7a4600 !important;
}
html .codbi-guard-css-button:focus-visible {
  outline: 2px solid #ff8c00 !important;
  outline-offset: 2px !important;
}
/* A stored value keeps the SAME darkorange outline as the add-state buttons so every override
   launcher reads as one consistent row (the "bearbeiten" vs. "hinzufügen" label already signals
   whether a value exists). */
html .codbi-guard-css-button.codbi-guard-css-button--has-value {
  border-color: darkorange !important;
  color: #925400 !important;
}
html .codbi-guard-css-button.codbi-guard-css-button--has-value:hover {
  border-color: darkorange !important;
  background: rgba(255, 140, 0, .18) !important;
  color: #7a4600 !important;
}
`;
    document.head.appendChild(style);
  } catch (x) {
    console.error("[CodBi] Failed to install the Guardian override editor style", x);
  }
}

/** The keyframe template the animation editor pre-fills when the property has no value yet. */
export const GUARD_ANIMATION_TEMPLATE = `@keyframes codbi-guard-custom {
  0%   { opacity: 0; transform: scale(0)    rotateY(0deg); }
  60%  { opacity: 1; transform: scale(1.2)  rotateY(720deg); }
  100% { opacity: 1; transform: scale(1)    rotateY(720deg); }
}
[data-cb-guard="true"] {
  animation: codbi-guard-custom 1s ease-out both;
}`;

/**
 * Static widget representation rendered inside the CSS/animation editor's preview instead of the
 * generic sample markup. The real challenge is a black-box SDK (an `<iframe>`) that cannot run in the
 * designer, so this faithfully reproduces the mount point the overrides target — a `[data-cb-guard="true"]`
 * container with the placeholder and footer banner — and nothing else. The container carries NO inline
 * styling, so any override rule on `[data-cb-guard="true"]` (border, background, animation, …) is
 * visible; the decorative child boxes use inline styles only so the widget remains recognizable.
 */
const GUARD_WIDGET_PREVIEW_HTML =
  '<div data-cb-guard="true" data-guard-corner="BOTTOM_RIGHT">' +
  '  <div class="frc-widget-placeholder" style="display:flex;align-items:center;justify-content:center;gap:8px;padding:16px 18px;border:1px dashed #c1c7d0;border-radius:4px;background:#fafbfc;font:12px/1.4 system-ui,sans-serif;color:#6b778c;">' +
  '    <span aria-hidden="true">&#9675;</span><span>Guardian</span>' +
  '  </div>' +
  '  <div class="frc-banner" style="padding:4px 8px;font:11px/1.4 system-ui,sans-serif;color:#8a4b00;border-top:1px solid #f0d3a4;text-align:center;">Secured by CodBi</div>' +
  '</div>';

/** @returns the current property value handed to the editor (empty string when absent). */
function readStoredValue(value: unknown): string {
  if (value == null) {
    return "";
  }
  const v = String(value);
  // The framework passes the raw stored (already dialect-encoded) value; keep it verbatim so the CSS
  // editor round-trips it transparently.
  return v;
}

/**
 * Shared base for the four Guardian override launcher editors.
 *
 * Renders a launcher button; clicking it opens the CSS editor (`cssKind: "stylesheet"`). When mounted
 * inside the "Schutzfunktion" section it subscribes to the fold event and shows/hides its own
 * property row, so the collapsed section (initial state) works regardless of the designer's internal
 * property-row markup.
 */
abstract class GuardOverrideEditor<
  TType extends typeof CodbiGuardCssEditorType | typeof CodbiGuardAnimationEditorType,
> extends Editors.BaseEditor<TType> {
  /** The button's edit/add label shown when a value is / is not stored (localized). */
  protected abstract buttonText(hasValue: boolean): string;

  /** Optional keyframe template to pre-fill the editor when it has no value yet (animation editor). */
  protected abstract readonly template: string;

  /** Localized title used by the CSS editor popup (`parameterName`). */
  protected abstract readonly parameterName: string;

  private readonly button: HTMLButtonElement;
  private _value = "";
  private readonly tooltipKey: string;
  private unsubscribeFold: (() => void) | null = null;
  // Number of times the fold state was deferred because the editor element was not yet mounted.
  private foldRetries = 0;

  constructor(
    config: TEditorCfg<ICodbiGuardCssEditorDescriptor | ICodbiGuardAnimationEditorDescriptor>,
    tooltipKey: string,
  ) {
    super(config, "", "text");
    this.tooltipKey = tooltipKey;
    // The framework seeds the persisted value via `setValue` after construction (same as `CodbiSelect`),
    // so the initial value is empty here; `setValue` fills it in before the panel is interactive.
    this._value = "";

    this.button = document.createElement("button");
    this.button.type = "button";
    this.button.className = "codbi-guard-css-button";
    this.button.title = String(config.label ?? "");
    this.button.setAttribute("aria-label", String(config.label ?? ""));
    this.renderButtonState();

    attachCssValueTooltip(this.button, () => this._value, i18n(this.tooltipKey as never));

    this.button.addEventListener("click", (event) => {
      event.preventDefault();
      event.stopPropagation();
      this.openEditor();
    });

    // Fold-section integration: apply the current collapsed state immediately and react to later
    // toggles of the "Schutzfunktion" header.
    this.applyCollapsed(readGuardStylingCollapsed());
    this.unsubscribeFold = onGuardStylingFold((collapsed) => this.applyCollapsed(collapsed));
  }

  /** Opens the CSS editor for the override value and persists the applied result. */
  private openEditor(): void {
    const spec: ICssParameterSpec = { type: "css", cssKind: "stylesheet" };
    openCssEditor({
      document: window.document,
      anchor: this.button,
      parameterName: this.parameterName,
      // The animation editor pre-fills a ready @keyframes template when nothing is stored yet.
      value: this._value || this.template,
      // Render only the widget mount point (not the generic "lot of buttons" sample markup) so the
      // overrides are previewed against an accurate representation of the real widget container.
      previewHtml: GUARD_WIDGET_PREVIEW_HTML,
      spec,
      onApply: (applied: string): void => {
        this._value = applied;
        this.renderButtonState();
        this.persist(applied);
      },
    });
  }

  /** Persists the applied value via the designer's property callback. */
  private persist(value: string): void {
    try {
      const property = (this as unknown as { config: { property: string } }).config.property;
      Callbacks["set-property"].fire(property, value, this);
    } catch (x) {
      console.error("[CodBi] Failed to persist the Guardian override value", x);
    }
  }

  /** Shows/hides this editor's own property row based on the section's collapsed state. */
  private applyCollapsed(collapsed: boolean): void {
    // FORMCYCLE inserts the editor element asynchronously after construction. Until the button is
    // mounted, findGuardRow cannot see the property row — deferring (instead of hiding the lone
    // button) is what keeps the LABEL and its editor together when the section folds.
    if (!this.button.parentElement) {
      if (this.foldRetries < 40) {
        this.foldRetries += 1;
        setTimeout(() => this.applyCollapsed(collapsed), 50);
      }
      return;
    }
    const row = findGuardRow(this.button);
    row.style.display = collapsed ? "none" : "";
  }

  /** Reflects whether a value is currently stored (green fill vs. orange outline). */
  private renderButtonState(): void {
    const hasValue = this._value.trim().length > 0;
    this.button.classList.toggle("codbi-guard-css-button--has-value", hasValue);
    this.button.textContent = hasValue ? `✎ ${this.buttonText(true)}` : `✎ ${this.buttonText(false)}`;
  }

  getElement(): JQuery {
    return $(this.button);
  }

  getValue(): string {
    return this._value;
  }

  setValue(value: unknown): void {
    this._value = readStoredValue(value);
    this.renderButtonState();
  }
}

/**
 * The plain-style override editor: used for the widget CSS and the dark widget CSS property.
 */
export class CodbiGuardCssEditor extends GuardOverrideEditor<typeof CodbiGuardCssEditorType> {
  protected readonly template = "";

  constructor(config: TEditorCfg<ICodbiGuardCssEditorDescriptor>) {
    super(config, "designer.property.guard_widget_css.tooltip");
  }

  protected buttonText(hasValue: boolean): string {
    return i18n(hasValue ? EDIT_KEY : ADD_KEY);
  }

  protected get parameterName(): string {
    return i18n("designer.property.guard_widget_css");
  }
}

/**
 * The **CSS animation editor**: used for the widget animation and the dark widget animation property.
 * Opens the same stylesheet editor (so `@keyframes` are supported) but pre-fills a ready-made
 * keyframe template so the author can tweak the default CodBi pop animation instead of typing it.
 */
export class CodbiGuardAnimationEditor extends GuardOverrideEditor<typeof CodbiGuardAnimationEditorType> {
  protected readonly template = GUARD_ANIMATION_TEMPLATE;

  constructor(config: TEditorCfg<ICodbiGuardAnimationEditorDescriptor>) {
    super(config, "designer.property.guard_widget_animation.tooltip");
  }

  protected buttonText(hasValue: boolean): string {
    return i18n(hasValue ? EDIT_ANIM_KEY : ADD_ANIM_KEY);
  }

  protected get parameterName(): string {
    return i18n("designer.property.guard_widget_animation");
  }
}