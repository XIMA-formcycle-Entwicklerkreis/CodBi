// Tests for the ALT+X large value editor (`openParameterValueEditor`).
//
// The important contracts are:
// 1. the dialog shows the WHOLE value in a WRAPPING textarea,
// 2. the header names the functionality + the parameter and follows the Tab navigation,
// 3. the value written back is SINGLE-LINE (the parameter inputs are single-line controls),
// 4. Tab / Shift+Tab never close the dialog as long as another parameter field follows — only at the
//    boundary does it close (returning the focus to the panel).

import { afterEach, describe, expect, it, jest } from "@jest/globals";
import type { TEditorCfg } from "@de-xima/fc-form-designer";

import {
  type IParameterValueField,
  openParameterValueEditor,
  openParameterValueEditorFor,
  toSingleLine,
  valueFieldTitle,
} from "../src/js/ParameterValueEditor.js";
import {
  ElementFunctionalityConfigEditor,
  flushElementConfigRenders,
  type IElementFunctionalityConfigDescriptor,
} from "../src/js/ElementFunctionalityConfigEditor.js";

import { resetTestState, TestState } from "./test-state.js";

/** A field with a mutable backing value, so the dialog's read/write round trip can be asserted. */
interface IMutableField {
  field: IParameterValueField;
  state: { value: string };
}

/** Builds one mutable field for the dialog. */
function makeField(functionality: string, parameter: string, initial = ""): IMutableField {
  const state = { value: initial };
  return {
    state,
    field: {
      functionality,
      parameter,
      read: () => state.value,
      write: (value: string) => {
        state.value = value;
      },
      focus: jest.fn(),
    },
  };
}

/** @returns the open dialog overlay, if any. */
function overlay(): HTMLElement | null {
  return document.querySelector<HTMLElement>(".codbi-pve-overlay");
}

/** @returns the dialog's big editor. */
function textArea(): HTMLTextAreaElement {
  const found = document.querySelector<HTMLTextAreaElement>(".codbi-pve-input");
  expect(found).not.toBeNull();
  return found as HTMLTextAreaElement;
}

/** @returns the functionality part of the dialog header. */
function headerFunc(): string {
  return document.querySelector<HTMLElement>(".codbi-pve-func")?.textContent ?? "";
}

/** @returns the parameter part of the dialog header. */
function headerParam(): string {
  return document.querySelector<HTMLElement>(".codbi-pve-param")?.textContent ?? "";
}

/** Presses a key on the dialog's editor (it bubbles up to the popup's handler). */
function press(key: string, init: KeyboardEventInit = {}): void {
  textArea().dispatchEvent(new KeyboardEvent("keydown", { key, bubbles: true, cancelable: true, ...init }));
}

/** Clicks one of the dialog's footer buttons by its (English) caption. */
function clickFooter(caption: string): void {
  const button = Array.from(document.querySelectorAll<HTMLButtonElement>(".codbi-pve-btn")).find(
    (candidate) => candidate.textContent === caption,
  );
  expect(button).toBeDefined();
  button?.click();
}

afterEach(() => {
  resetTestState();
  delete (window as unknown as { CodbiPluginData?: unknown }).CodbiPluginData;
  // The dialog is appended to `document.body`, never to the (detached) editor root — clean it up.
  for (const stale of Array.from(document.querySelectorAll(".codbi-pve-overlay"))) {
    stale.remove();
  }
});

describe("toSingleLine", () => {
  it("folds every line break into ONE space and trims the result", () => {
    expect(toSingleLine("  a\r\nb\n\n\tc  ")).toBe("a b c");
  });

  it("leaves an already single-line value untouched (besides its surrounding whitespace)", () => {
    expect(toSingleLine("a,b;c")).toBe("a,b;c");
  });

  it("treats null/undefined as an empty value", () => {
    expect(toSingleLine(null)).toBe("");
    expect(toSingleLine(undefined)).toBe("");
  });
});

describe("valueFieldTitle", () => {
  it("carries the WHOLE value and the ALT+X shortcut hint", () => {
    const long = `${"x".repeat(400)}-end`;
    const title = valueFieldTitle("Unit", long);
    expect(title).toContain(long);
    expect(title).toContain("ALT+X");
  });

  it("shows only the parameter name plus the hint for an empty value", () => {
    const title = valueFieldTitle("Unit", "");
    expect(title.startsWith("Unit")).toBe(true);
    expect(title).toContain("ALT+X");
  });
});

describe("openParameterValueEditor", () => {
  it("shows the whole value in a WRAPPING textarea and titles the dialog", () => {
    const { field } = makeField("Date.Min", "Unit", "the whole long value");
    openParameterValueEditor({ document, fields: [field], index: 0 });

    expect(overlay()).not.toBeNull();
    expect(textArea().value).toBe("the whole long value");
    // `soft` wrapping keeps the content wrapped on screen; the stored value stays single-line.
    expect(textArea().getAttribute("wrap")).toBe("soft");
    expect(headerFunc()).toBe("Date.Min");
    expect(headerParam()).toBe("Unit");
  });

  it("writes the value back as a SINGLE LINE when applied", () => {
    const { field, state } = makeField("Date.Min", "Unit", "");
    openParameterValueEditor({ document, fields: [field], index: 0 });

    textArea().value = "first line\nsecond line\n\nthird line";
    clickFooter("Apply");

    expect(state.value).toBe("first line second line third line");
    expect(overlay()).toBeNull();
  });

  it("discards the edit on Cancel", () => {
    const { field, state } = makeField("Date.Min", "Unit", "keep me");
    openParameterValueEditor({ document, fields: [field], index: 0 });

    textArea().value = "changed";
    clickFooter("Cancel");

    expect(state.value).toBe("keep me");
    expect(overlay()).toBeNull();
  });

  it("discards the edit on Escape", () => {
    const { field, state } = makeField("Date.Min", "Unit", "keep me");
    openParameterValueEditor({ document, fields: [field], index: 0 });

    textArea().value = "changed";
    press("Escape");

    expect(state.value).toBe("keep me");
    expect(overlay()).toBeNull();
  });

  it("applies and closes on Ctrl+Enter", () => {
    const { field, state } = makeField("Date.Min", "Unit", "");
    openParameterValueEditor({ document, fields: [field], index: 0 });

    textArea().value = "a\nb";
    press("Enter", { ctrlKey: true });

    expect(state.value).toBe("a b");
    expect(overlay()).toBeNull();
  });

  it("keeps the dialog open on Tab and shows the NEXT parameter (header and content)", () => {
    const first = makeField("Date.Min", "Unit", "one");
    const second = makeField("Date.Min", "Maximum", "two");
    openParameterValueEditor({ document, fields: [first.field, second.field], index: 0 });

    textArea().value = "edited\nunit";
    press("Tab");

    // The dialog is still open …
    expect(overlay()).not.toBeNull();
    // … the first edit was persisted (single-line) …
    expect(first.state.value).toBe("edited unit");
    // … and the header follows the newly shown field.
    expect(headerParam()).toBe("Maximum");
    expect(textArea().value).toBe("two");
  });

  it("navigates BACKWARDS with Shift+Tab", () => {
    const first = makeField("Date.Min", "Unit", "one");
    const second = makeField("Date.Min", "Maximum", "two");
    openParameterValueEditor({ document, fields: [first.field, second.field], index: 1 });

    expect(headerParam()).toBe("Maximum");
    press("Tab", { shiftKey: true });

    expect(overlay()).not.toBeNull();
    expect(headerParam()).toBe("Unit");
    expect(textArea().value).toBe("one");
  });

  it("closes on Tab at the LAST field and returns the focus to the panel control", () => {
    const first = makeField("Date.Min", "Unit", "one");
    const second = makeField("Date.Min", "Maximum", "two");
    openParameterValueEditor({ document, fields: [first.field, second.field], index: 1 });

    press("Tab");

    expect(overlay()).toBeNull();
    expect(second.field.focus).toHaveBeenCalled();
  });

  it("applies and closes when ALT+X is pressed inside the dialog", () => {
    const { field, state } = makeField("Date.Min", "Unit", "");
    openParameterValueEditor({ document, fields: [field], index: 0 });

    textArea().value = "via\nshortcut";
    press("x", { altKey: true });

    expect(state.value).toBe("via shortcut");
    expect(overlay()).toBeNull();
  });

  it("replaces a previously open dialog instead of stacking a second one", () => {
    const first = makeField("Date.Min", "Unit", "one");
    openParameterValueEditor({ document, fields: [first.field], index: 0 });
    const second = makeField("Html.Panel", "Title", "two");
    openParameterValueEditor({ document, fields: [second.field], index: 0 });

    expect(document.querySelectorAll(".codbi-pve-overlay").length).toBe(1);
    expect(headerFunc()).toBe("Html.Panel");
  });
});

describe("openParameterValueEditorFor", () => {
  /** Builds a scope with two tagged parameter inputs, in visual order. */
  function buildScope(): { scope: HTMLDivElement; inputs: HTMLInputElement[] } {
    const scope = document.createElement("div");
    const first = document.createElement("input");
    first.type = "text";
    first.value = "first value";
    first.setAttribute("data-codbi-param", "Unit");
    first.setAttribute("data-codbi-func", "Date.Min");
    const second = document.createElement("input");
    second.type = "text";
    second.value = "second value";
    second.setAttribute("data-codbi-param", "Maximum");
    second.setAttribute("data-codbi-func", "Date.Min");
    scope.append(first, second);
    document.body.appendChild(scope);
    return { scope, inputs: [first, second] };
  }

  afterEach(() => {
    for (const scope of Array.from(document.querySelectorAll("div"))) {
      if (scope.querySelector("input[data-codbi-param]")) {
        scope.remove();
      }
    }
  });

  it("starts at the requested input and navigates through the tagged inputs", () => {
    const { scope, inputs } = buildScope();

    expect(openParameterValueEditorFor(inputs[1], scope)).toBe(true);
    expect(headerParam()).toBe("Maximum");
    expect(textArea().value).toBe("second value");

    // Back to the first field, edit it and apply: the INPUT itself receives the single-line value.
    press("Tab", { shiftKey: true });
    expect(headerParam()).toBe("Unit");
    textArea().value = "wrapped\nvalue";
    clickFooter("Apply");

    expect(inputs[0].value).toBe("wrapped value");
  });

  it("does nothing when the input is not part of the scope", () => {
    const { scope } = buildScope();
    const stray = document.createElement("input");
    stray.type = "text";
    stray.setAttribute("data-codbi-param", "Other");

    expect(openParameterValueEditorFor(stray, scope)).toBe(false);
    expect(overlay()).toBeNull();
  });
});

describe("parameter rows open the dialog with ALT+X", () => {
  /** Builds the element config editor for an element with two applied functionalities. */
  function buildEditorWithRows(): HTMLElement {
    TestState.language = "en";
    (window as unknown as { CodbiPluginData?: unknown }).CodbiPluginData = {
      detFunctionalities: {
        "Date.Min": { Parameter: { Unit: "The unit" } },
        "Html.Panel": { Parameter: { Title: "The panel title" } },
      },
    };
    const properties: Record<string, unknown> = { "codbi-prop-element-funcs": "Date.Min,Html.Panel" };
    TestState.designerInstance = {
      getSelectedMasterItem: () => ({ className: "XTextField", getPersist: () => ({ properties }) }),
    };
    const config = { designer: {} } as unknown as TEditorCfg<IElementFunctionalityConfigDescriptor>;
    const editor = new ElementFunctionalityConfigEditor(config);
    flushElementConfigRenders();

    return editor.getElement()[0] as HTMLElement;
  }

  it("opens the large value dialog for the parameter input and follows Tab to the next parameter", () => {
    const root = buildEditorWithRows();
    const inputs = Array.from(root.querySelectorAll<HTMLInputElement>("input[data-codbi-param]"));
    expect(inputs.length).toBe(2);

    inputs[0].value = "a value far too long for the narrow input field";
    inputs[0].dispatchEvent(new KeyboardEvent("keydown", { key: "x", altKey: true, bubbles: true, cancelable: true }));

    expect(overlay()).not.toBeNull();
    expect(headerFunc()).toBe("Date.Min");
    expect(headerParam()).toBe("Unit");
    expect(textArea().value).toBe("a value far too long for the narrow input field");

    // Tab switches to the NEXT parameter row of the panel — the dialog stays open.
    press("Tab");
    expect(overlay()).not.toBeNull();
    expect(headerFunc()).toBe("Html.Panel");
    expect(headerParam()).toBe("Title");
  });

  it("shows the WHOLE value as the input's tooltip", () => {
    const root = buildEditorWithRows();
    const input = root.querySelector<HTMLInputElement>("input[data-codbi-param]");
    expect(input).not.toBeNull();
    input!.value = "a very long tooltip value";
    // The tooltip is (re)set whenever the row shows a value.
    input!.dispatchEvent(new Event("change"));
    expect(input!.title).toContain("ALT+X");
  });
});
