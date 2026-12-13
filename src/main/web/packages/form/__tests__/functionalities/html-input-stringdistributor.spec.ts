import { afterEach, describe, expect, it, jest } from "@jest/globals";

import { HTML_Input_StringDistributor } from "../../src/js/Functionalities/html.input.stringdistributor.js";

/** Creates a source input plus two target inputs inside a container. */
function createSetup(sourceValue: string): {
  source: HTMLInputElement;
  first: HTMLInputElement;
  second: HTMLInputElement;
} {
  document.body.innerHTML = `
    <div class="XContainer">
      <input id="source" type="text" />
      <input id="first" type="text" />
      <input id="second" type="text" />
    </div>`;

  const source = document.getElementById("source") as HTMLInputElement;
  const first = document.getElementById("first") as HTMLInputElement;
  const second = document.getElementById("second") as HTMLInputElement;

  source.value = sourceValue;

  return { source, first, second };
}

describe("HTML_Input_StringDistributor.functionality", () => {
  afterEach(() => {
    document.body.innerHTML = "";
    jest.restoreAllMocks();
  });

  it("distributes 1-based inclusive ranges on initialization", () => {
    const { source, first, second } = createSetup("ABCDEFGHIJK");

    HTML_Input_StringDistributor.functionality(
      { ranges: ["1-2", "3-10"], targets: ["#first", "#second"] },
      source,
    );

    expect(first.value).toBe("AB");
    expect(second.value).toBe("CDEFGHIJ");
  });

  it("updates the targets when the tagged field's value changes", () => {
    const { source, first, second } = createSetup("ABCDEFGHIJK");

    HTML_Input_StringDistributor.functionality(
      { ranges: ["1-2", "3-10"], targets: ["#first", "#second"] },
      source,
    );

    source.value = "1234567890";
    source.dispatchEvent(new Event("input"));

    expect(first.value).toBe("12");
    expect(second.value).toBe("34567890");
  });

  it("distributes only the available characters and warns when the value is too short", () => {
    const warn = jest.spyOn(console, "warn").mockImplementation(() => {});
    const { source, first, second } = createSetup("ABC");

    HTML_Input_StringDistributor.functionality(
      { ranges: ["1-2", "3-10"], targets: ["#first", "#second"] },
      source,
    );

    expect(first.value).toBe("AB");
    expect(second.value).toBe("C");
    expect(warn).toHaveBeenCalled();
  });

  it("warns and continues when a target selector matches nothing", () => {
    const warn = jest.spyOn(console, "warn").mockImplementation(() => {});
    const { source, first } = createSetup("ABCD");

    expect(() =>
      HTML_Input_StringDistributor.functionality(
        { ranges: ["1-2", "3-4"], targets: ["#first", "#does-not-exist"] },
        source,
      ),
    ).not.toThrow();

    expect(first.value).toBe("AB");
    expect(warn).toHaveBeenCalledWith(expect.stringContaining("#does-not-exist"));
  });

  it("warns and continues for an invalid CSS selector", () => {
    const warn = jest.spyOn(console, "warn").mockImplementation(() => {});
    const { source, first } = createSetup("ABCDEFGHIJK");

    HTML_Input_StringDistributor.functionality(
      { ranges: ["1-2", "3-4"], targets: ["#first", "input["] },
      source,
    );

    expect(first.value).toBe("AB");
    expect(warn).toHaveBeenCalledWith(expect.stringContaining("not a valid CSS selector"));
  });

  it("supports a single (non-last) position and array-shaped parameters", () => {
    const { source, first, second } = createSetup("ABCDEFGHIJK");

    HTML_Input_StringDistributor.functionality({ ranges: ["1", "3-4"], targets: ["#first", "#second"] }, source);

    expect(first.value).toBe("A");
    expect(second.value).toBe("CD");
  });

  it("treats a single-digit last range as 'up to the end of the string'", () => {
    const { source, first, second } = createSetup("ABCDEFGHIJK");

    HTML_Input_StringDistributor.functionality({ ranges: ["1-2", "3"], targets: ["#first", "#second"] }, source);

    expect(first.value).toBe("AB");
    expect(second.value).toBe("CDEFGHIJK");
  });

  it("handles the reported parameters '1-4,5' with '[class*=2],[class*=3]' selectors", () => {
    document.body.innerHTML = `
      <div class="XContainer">
        <input class="field1" type="text" value="ABCDEFGHIJ" />
        <input class="field2" type="text" />
        <input class="field3" type="text" />
      </div>`;

    const source = document.querySelector(".field1") as HTMLInputElement;
    const second = document.querySelector(".field2") as HTMLInputElement;
    const third = document.querySelector(".field3") as HTMLInputElement;

    // The runtime splits comma-carrying attributes into arrays before invoking the functionality.
    HTML_Input_StringDistributor.functionality(
      { ranges: ["1-4", "5"], targets: ['[class*="2"]', '[class*="3"]'] },
      source,
    );

    // Positional pairing: range "1-4" → first selector ([class*="2"]), range "5" → second selector ([class*="3"]).
    expect(second.value).toBe("ABCD");
    expect(third.value).toBe("EFGHIJ");
  });

  it("descends into a wrapper to find its nested input", () => {
    const { source } = createSetup("ABCDEFGHIJK");
    const wrapper = document.createElement("div");
    const nested = document.createElement("input");
    wrapper.id = "wrapper";
    wrapper.appendChild(nested);
    document.body.appendChild(wrapper);

    HTML_Input_StringDistributor.functionality({ ranges: ["1-3"], targets: ["#wrapper"] }, source);

    expect(nested.value).toBe("ABC");
  });

  it("warns when ranges and targets differ in count", () => {
    const warn = jest.spyOn(console, "warn").mockImplementation(() => {});
    const { source, first } = createSetup("ABCDEFGHIJK");

    HTML_Input_StringDistributor.functionality({ ranges: ["1-2", "3-4"], targets: ["#first"] }, source);

    expect(first.value).toBe("AB");
    expect(warn).toHaveBeenCalledWith(expect.stringContaining("range(s) but 1 target selector(s)"));
  });

  it("keeps the positional alignment when a range is invalid", () => {
    const warn = jest.spyOn(console, "warn").mockImplementation(() => {});
    const { source, first, second } = createSetup("ABCDEFGHIJK");

    HTML_Input_StringDistributor.functionality(
      { ranges: ["bogus", "3-4"], targets: ["#first", "#second"] },
      source,
    );

    expect(first.value).toBe("");
    expect(second.value).toBe("CD");
    expect(warn).toHaveBeenCalledWith(expect.stringContaining("bogus"));
  });

  it("does nothing (and does not throw) when no ranges are specified", () => {
    const warn = jest.spyOn(console, "warn").mockImplementation(() => {});
    const { source, first } = createSetup("ABCDEFGHIJK");

    expect(() => HTML_Input_StringDistributor.functionality({ targets: ["#first"] }, source)).not.toThrow();

    expect(first.value).toBe("");
    expect(warn).toHaveBeenCalledWith(expect.stringContaining("No \"Ranges\""));
  });
});
