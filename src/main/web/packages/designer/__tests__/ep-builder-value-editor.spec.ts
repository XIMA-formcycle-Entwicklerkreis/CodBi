// Tests for the ALT+X large value editor inside the EP builder's literal input fields (EPBuilder.ts).
//
// Requested: "The input fields in the ep-builder may get too small in width eventually. Could we add
// the same ALT+X like we got in the fields of the functionality parameters in the form element
// config's CodBi panel." The builder therefore reuses the shared ParameterValueEditor dialog for its
// literal inputs and must advertise the shortcut the same way.

import { afterEach, beforeEach, describe, expect, it } from "@jest/globals";

import { type EPBuilderController, openEPBuilder } from "../src/js/EPBuilder.js";

import { resetTestState, TestState } from "./test-state.js";

/** The literal value inputs the builder rendered (tagged for the shared value editor). */
function literalInputs(): HTMLInputElement[] {
  return Array.from(document.querySelectorAll<HTMLInputElement>(".codbi-epb__body input[data-codbi-param]"));
}

/** Presses ALT+X on one input (as the user would). */
function pressAltX(input: HTMLInputElement): void {
  input.dispatchEvent(new KeyboardEvent("keydown", { key: "x", altKey: true, bubbles: true, cancelable: true }));
}

describe("EP builder literal value editor (ALT+X)", () => {
  let controller: EPBuilderController | undefined;
  let anchor: HTMLElement;

  beforeEach(() => {
    TestState.language = "en";
    window.localStorage.clear();
    anchor = document.createElement("div");
    document.body.appendChild(anchor);
  });

  afterEach(() => {
    controller?.close();
    controller = undefined;
    anchor.remove();
    // A dialog (or a leftover builder) must never leak into the next test.
    for (const node of Array.from(document.querySelectorAll(".codbi-pve-overlay, .codbi-epb-overlay"))) {
      node.remove();
    }
    resetTestState();
  });

  /** Opens the builder for the given (untyped) value. */
  function open(value: string): void {
    controller = openEPBuilder({
      document,
      anchor,
      value,
      listEPs: () => [],
      onApply: () => undefined,
    });
  }

  it("advertises ALT+X (but not ALT+E) in the literal input's tooltip", () => {
    open("{ Sorted > alpha ; beta }");

    const inputs = literalInputs();
    expect(inputs).toHaveLength(2);
    expect(inputs[0].title).toContain("ALT+X");
    // ALT+E has no meaning inside the builder (it OPENS the builder), so it is not advertised here.
    expect(inputs[0].title).not.toContain("ALT+E");
  });

  it("opens the large value dialog on ALT+X and persists a single-line edit", () => {
    open("{ Sorted > alpha ; beta }");

    const inputs = literalInputs();
    inputs[0].value = "a value far too long for the narrow EP input";
    pressAltX(inputs[0]);

    const overlay = document.querySelector<HTMLElement>(".codbi-pve-overlay");
    expect(overlay).not.toBeNull();
    const area = overlay?.querySelector<HTMLTextAreaElement>("textarea.codbi-pve-input");
    expect(area?.value).toBe("a value far too long for the narrow EP input");

    // Editing and applying writes the (folded) value back into the EP builder's literal input.
    area!.value = "wrapped\nedit";
    overlay?.querySelector<HTMLButtonElement>(".codbi-pve-btn--primary")?.click();

    expect(document.querySelector(".codbi-pve-overlay")).toBeNull();
    expect(inputs[0].value).toBe("wrapped edit");
  });

  it("Tab navigates to the next literal value input of the builder", () => {
    open("{ Sorted > alpha ; beta }");

    const inputs = literalInputs();
    pressAltX(inputs[0]);

    const overlay = document.querySelector<HTMLElement>(".codbi-pve-overlay");
    expect(overlay).not.toBeNull();
    const area = overlay!.querySelector<HTMLTextAreaElement>("textarea.codbi-pve-input")!;
    expect(area.value).toBe("alpha");

    overlay!.querySelector(".codbi-pve-popup")!.dispatchEvent(
      new KeyboardEvent("keydown", { key: "Tab", bubbles: true, cancelable: true }),
    );

    expect(document.querySelector(".codbi-pve-overlay")).not.toBeNull();
    expect(area.value).toBe("beta");
  });

  it("closes only the value dialog on Escape, keeping the builder open", () => {
    open("{ Sorted > alpha }");

    const inputs = literalInputs();
    pressAltX(inputs[0]);
    expect(document.querySelector(".codbi-pve-overlay")).not.toBeNull();

    document.dispatchEvent(new KeyboardEvent("keydown", { key: "Escape", bubbles: true, cancelable: true }));

    expect(document.querySelector(".codbi-pve-overlay")).toBeNull();
    // The builder itself must survive — Escape belonged to the value dialog above it.
    expect(document.querySelector(".codbi-epb-overlay")).not.toBeNull();
  });
});
