// #region Imports
import { $, Callbacks, Editors, type IPropertyDescriptor, type TEditorCfg } from "@de-xima/fc-form-designer";
// #endregion Imports

/**
 * Custom **select** editor used by the CodBi panel's form-config dropdowns.
 *
 * The plugin registers its form-config options (e.g. the anti-bot "Guardian" AUTO/ON/OFF switch and
 * the configuration-template select) with FORMCYCLE's standard `SelectEditor`, whose native dropdown
 * (grey gradient, system arrow, square corners) clashes with the CodBi design language. This editor
 * replaces it with a native `<select>` carrying the CodBi look: transparent/white surface, `darkorange`
 * border, a darkorange chevron and warm hover/focus feedback — the same tokens the element-functionality
 * dropdowns use (see `.codbi-func-config__select` in `frame.css`).
 *
 * For a native `<select>` the opened popup list is rendered by the browser, so the `darkorange` border
 * and chevron apply to the closed control while the popup entries are echoed with the same warm
 * `#fff1e0` selection tint (Chromium honours `option:checked`). Stored values are persisted exactly like
 * the designer's `SelectEditor` (the raw option value).
 */

/** Editor type for the CodBi form-config dropdowns. */
export const CodbiSelectType = "com.github.xima_formcycle_entwicklerkreis.fc.plugin:fc-plugin-codbi:CodbiSelect";

/** One option of a {@link CodbiSelect}. */
export interface ICodbiSelectOption {
  value: string;
  text: string;
}

/** Describes {@link CodbiSelectType}. */
export interface ICodbiSelectDescriptor extends IPropertyDescriptor<typeof CodbiSelectType> {
  /** The options shown in the dropdown (value + display text). */
  options?: ICodbiSelectOption[];

  /** When `true`, renders the dropdown with a fully transparent background (darkorange border stays). */
  transparent?: boolean;
}

/** Augments **@de-xima/fc-form-designer** so the editor is known to the {@link IEditorMap}. */
declare module "@de-xima/fc-form-designer" {
  export interface IEditorMap {
    [CodbiSelectType]: {
      descriptor: ICodbiSelectDescriptor;
      editor: CodbiSelect;
      value: string;
    };
  }
}

/**
 * The CodBi-styled `<select>` editor. Renders the {@link ICodbiSelectDescriptor.options} as a native
 * dropdown and persists the chosen value via `Callbacks["set-property"]`, exactly like the designer's
 * built-in `SelectEditor`.
 */
export class CodbiSelect extends Editors.BaseEditor<typeof CodbiSelectType> {
  private readonly select: HTMLSelectElement;
  private value = "";

  constructor(config: TEditorCfg<ICodbiSelectDescriptor>) {
    // Note: the second argument is deprecated, we pass the empty string.
    super(config, "", "text");

    const select = document.createElement("select");
    select.className =
      config.transparent ? "codbi-form-select codbi-form-select--transparent" : "codbi-form-select";
    select.title = config.label || "";

    for (const option of config.options ?? []) {
      const opt = document.createElement("option");
      opt.value = option.value;
      // Persisted values may arrive as booleans/numbers; `value` is already the stable string form.
      if (String(option.value) === this.value) {
        opt.selected = true;
      }
      opt.textContent = option.text;
      select.appendChild(opt);
    }

    select.addEventListener("change", () => {
      this.value = select.value;
      this.persist(this.config.property, this.value);
    });

    this.select = select;
  }

  /** Persists a form property, best effort (the designer is responsible for the actual write). */
  private persist(property: string, value: string): void {
    try {
      Callbacks["set-property"].fire(property, value, this);
    } catch (x) {
      console.error(`[CodBi] Failed to persist the '${property}' form property`, x);
    }
  }

  getElement(): JQuery {
    return $(this.select);
  }

  getValue(): string {
    return this.value;
  }

  setValue(value: unknown): void {
    const text = value == null ? "" : String(value);
    this.value = text;
    // Set the matching option (fall back to the first when the stored value is not in the list, so the
    // control always shows a meaningful selection).
    const options = Array.from(this.select.options);
    const match = options.find((option) => option.value === text);
    this.select.value = match ? text : (options[0]?.value ?? "");
    if (this.select.value !== "") {
      this.value = this.select.value;
    }
  }
}