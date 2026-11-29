// #region Imports
import { $, Callbacks, Editors, type IPropertyDescriptor, type TEditorCfg } from "@de-xima/fc-form-designer";
import { attachCssValueTooltip, openCssEditor, type ICssParameterSpec } from "./CssEditor.js";
import { i18n } from "./i18n.js";
// #endregion Imports

/**
 * Custom **CSS editor button** for a form element's "designer CSS" option in the CodBi per-element
 * config panel.
 *
 * The value is a full **stylesheet** (CSS rules), edited with the shared CodBi CSS editor
 * (`openCssEditor`). It is applied to the source element - and to every Mirror widget that reflects
 * it - ONLY while it is rendered inside the form designer (the server emits it wrapped in the
 * designer-only `form.xm-form.xm-context-designer` scope from `XMirror.renderItemPreview`) and is
 * never shipped to the published form.
 *
 * The property panel lives in the designer's main window, so the editor renders a compact launcher
 * button (instead of a text area) and opens the CSS editor on click. The current value is shown in a
 * rich hover tooltip via {@link attachCssValueTooltip}.
 */
export const ElementDesignerCssEditorType =
  "com.github.xima_formcycle_entwicklerkreis.fc.plugin:fc-plugin-codbi:ElementDesignerCssEditor";

/** Describes {@link ElementDesignerCssEditorType}. */
export interface IElementDesignerCssEditorDescriptor extends IPropertyDescriptor<typeof ElementDesignerCssEditorType> {}

/** Augments **@de-xima/fc-form-designer** so the editor is known to the {@link IEditorMap}. */
declare module "@de-xima/fc-form-designer" {
  export interface IEditorMap {
    [ElementDesignerCssEditorType]: {
      descriptor: IElementDesignerCssEditorDescriptor;
      editor: ElementDesignerCssEditor;
      value: string;
    };
  }
}

/** The minimal item shape this editor reads (persisted property bag). */
interface IElementDesignerCssEditorItem {
  properties?: Record<string, unknown>;
  getPersist?: () => { properties?: Record<string, unknown> } | undefined;
}

/** @returns the selected item's persisted property bag (empty when unavailable). */
function selectedProperties(designer: unknown): Record<string, unknown> {
  try {
    const item = (
      designer as { getSelectedMasterItem?: () => IElementDesignerCssEditorItem | undefined }
    )?.getSelectedMasterItem?.();
    return item?.getPersist?.()?.properties ?? item?.properties ?? {};
  } catch {
    return {};
  }
}

/**
 * The (encoded) CSS value stored on the form element property CONSTANT
 * (`codbi_mirror_designer_css`).
 */
function storedCssValue(designer: unknown, property: string): string {
  const raw = selectedProperties(designer)[property];
  return raw == null ? "" : String(raw);
}

/**
 * Id of the injected stylesheet that styles the CSS launcher button in the property panel.
 */
const CSS_BUTTON_STYLE_ID = "codbi-element-css-editor-style";

/**
 * Installs the stylesheet for the CSS launcher button once (keyed by [CSS_BUTTON_STYLE_ID], so
 * repeated registrations and re-renders do not stack it).
 */
export function ensureElementDesignerCssEditorStyle(): void {
  try {
    if (typeof document === "undefined" || document.getElementById(CSS_BUTTON_STYLE_ID)) {
      return;
    }
    const style = document.createElement("style");
    style.id = CSS_BUTTON_STYLE_ID;
    style.textContent = `
.codbi-element-css-button {
  display: inline-flex;
  align-items: center;
  justify-content: center;
  gap: 6px;
  width: 100%;
  padding: 4px 12px;
  border: 1px solid darkorange;
  border-radius: 999px;
  background: transparent;
  color: #925400;
  font-size: 11px;
  font-weight: 600;
  cursor: pointer;
  box-shadow: 0 0 .25em rgba(0, 0, 0, .25);
  transition: background-color .15s ease, color .15s ease;
}
.codbi-element-css-button:hover {
  background: rgba(255, 140, 0, .18);
  color: #7a4600;
}
.codbi-element-css-button:focus-visible {
  outline: 2px solid #ff8c00;
  outline-offset: 2px;
}
.codbi-element-css-button--has-value {
  border-color: #2f8f46;
  color: #1e6b30;
}
.codbi-element-css-button--has-value:hover {
  background: rgba(47, 143, 70, .16);
  color: #175422;
}
`;
    document.head.appendChild(style);
  } catch (x) {
    console.error("[CodBi] Failed to install the element designer-CSS editor style", x);
  }
}

/** CSS editor button for a form element's designer-only stylesheet. */
export class ElementDesignerCssEditor extends Editors.BaseEditor<typeof ElementDesignerCssEditorType> {
  private readonly button: HTMLButtonElement;
  private _value = "";

  constructor(config: TEditorCfg<IElementDesignerCssEditorDescriptor>) {
    super(config, "", "text");
    this._value = storedCssValue(config.designer, config.property);

    this.button = document.createElement("button");
    this.button.type = "button";
    this.button.className = "codbi-element-css-button";
    this.button.title = String(config.label ?? "");
    this.button.setAttribute("aria-label", String(config.label ?? ""));
    this.renderButtonState();

    // Rich hover tooltip: the summary plus the first lines of the current value (re-read live so it
    // always reflects the last applied value).
    attachCssValueTooltip(this.button, () => this._value, i18n("designer.element.property.designerCss"));

    this.button.addEventListener("click", (event) => {
      event.preventDefault();
      event.stopPropagation();
      const spec: ICssParameterSpec = { type: "css", cssKind: "stylesheet" };
      openCssEditor({
        document: window.document,
        anchor: this.button,
        parameterName: i18n("designer.element.property.designerCss"),
        value: this._value,
        spec,
        onApply: (applied: string): void => {
          this._value = applied;
          this.renderButtonState();
          Callbacks["set-property"].fire(config.property, applied, this);
        },
      });
    });
  }

  /** Reflects whether a stylesheet value is currently stored (green fill vs. orange outline). */
  private renderButtonState(): void {
    const hasValue = this._value.trim().length > 0;
    this.button.classList.toggle("codbi-element-css-button--has-value", hasValue);
    this.button.textContent = hasValue ? "✎ Edit designer CSS" : "✎ Add designer CSS";
  }

  getElement(): JQuery {
    return $(this.button);
  }

  getValue(): string {
    return this._value;
  }

  setValue(value: unknown): void {
    this._value = value == null ? "" : String(value);
    this.renderButtonState();
  }
}
