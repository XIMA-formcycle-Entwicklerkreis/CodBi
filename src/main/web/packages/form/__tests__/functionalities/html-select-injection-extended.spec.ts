import { describe, it, expect, beforeEach, afterEach } from "@jest/globals";

describe("HTML.Select.Injection — extended", () => {
  let HTML_Select_Injection: any;

  beforeEach(async () => {
    (globalThis as any).XFC_METADATA = { requestType: "provide" };
    document.body.innerHTML = "";
    const mod = await import("../../src/js/Functionalities/html.select.injection.js");
    HTML_Select_Injection = mod.HTML_Select_Injection;
  });

  afterEach(() => {
    delete (globalThis as any).XFC_METADATA;
    document.body.innerHTML = "";
  });

  it("populates select with string values when titles not provided", () => {
    const select = document.createElement("select");
    document.body.appendChild(select);

    HTML_Select_Injection.functionality({ values: ["val1", "val2", "val3"], titles: undefined }, select);

    expect(select.options.length).toBe(3);
    expect(select.options[0]!.value).toBe("val1");
    expect(select.options[0]!.textContent).toBe("val1");
  });

  it("populates select with separate titles and values", () => {
    const select = document.createElement("select");
    document.body.appendChild(select);

    HTML_Select_Injection.functionality({ values: ["a", "b"], titles: ["Title A", "Title B"] }, select);

    expect(select.options.length).toBe(2);
    expect(select.options[0]!.getAttribute("title")).toBe("Title A");
    expect(select.options[0]!.value).toBe("a");
  });

  it("reclean=true clears existing options", () => {
    const select = document.createElement("select");
    select.innerHTML = '<option value="old">Old</option>';
    document.body.appendChild(select);

    HTML_Select_Injection.functionality({ values: ["new"], titles: undefined, reclean: "true" }, select);

    expect(select.options.length).toBe(1);
    expect(select.options[0]!.value).toBe("new");
  });

  it("reclean=false preserves existing options", () => {
    const select = document.createElement("select");
    select.innerHTML = '<option value="old">Old</option>';
    document.body.appendChild(select);

    HTML_Select_Injection.functionality({ values: ["new"], titles: undefined, reclean: "false" }, select);

    expect(select.options.length).toBe(2);
  });

  it("reclean=true as boolean clears existing options", () => {
    const select = document.createElement("select");
    select.innerHTML = '<option value="old">Old</option>';
    document.body.appendChild(select);

    HTML_Select_Injection.functionality({ values: ["new"], titles: undefined, reclean: true }, select);

    expect(select.options.length).toBe(1);
  });

  it("uses valueproperty and titleproperty for object values", () => {
    const select = document.createElement("select");
    document.body.appendChild(select);

    const items = [
      { id: "1", label: "Apple", desc: "A fruit" },
      { id: "2", label: "Banana", desc: "Another fruit" },
    ];

    HTML_Select_Injection.functionality(
      {
        values: items,
        titles: items,
        valueproperty: "id",
        titleproperty: "label",
        textproperty: undefined,
      },
      select,
    );

    expect(select.options.length).toBe(2);
    expect(select.options[0]!.value).toBe("1");
    expect(select.options[0]!.getAttribute("title")).toBe("Apple");
  });

  it("uses textproperty for display text", () => {
    const select = document.createElement("select");
    document.body.appendChild(select);

    const items = [{ val: "x", display: "Shown X" }];

    HTML_Select_Injection.functionality(
      {
        values: items,
        titles: items,
        valueproperty: "val",
        textproperty: "display",
        titleproperty: undefined,
      },
      select,
    );

    expect(select.options[0]!.textContent).toBe("Shown X");
  });

  // #region A single missing "Titles"/"Values" parameter must not throw.
  // A CodBi attribute holding ONE element arrives as a plain STRING (only a comma-separated list is
  // split into an array), so the old `INSTANCE.PRE(Array<string>, "values"/"titles")` contracts threw
  // an infringement although the value was perfectly usable.
  it("accepts a SINGLE string value without a title (no array expected)", () => {
    const select = document.createElement("select");
    document.body.appendChild(select);

    HTML_Select_Injection.functionality({ values: "Only one" }, select);

    expect(select.options.length).toBe(1);
    expect(select.options[0]!.value).toBe("Only one");
    expect(select.options[0]!.getAttribute("title")).toBe("Only one");
    expect(select.options[0]!.textContent).toBe("Only one");
  });

  it("uses the TITLES as the values when the values are absent", () => {
    const select = document.createElement("select");
    document.body.appendChild(select);

    HTML_Select_Injection.functionality({ titles: ["First", "Second"] }, select);

    expect(select.options.length).toBe(2);
    expect(select.options[0]!.value).toBe("First");
    expect(select.options[0]!.getAttribute("title")).toBe("First");
    expect(select.options[0]!.textContent).toBe("First");
    expect(select.options[1]!.value).toBe("Second");
  });

  it("uses the TITLES when the values attribute is present but EMPTY (reported payload)", () => {
    // The exact parameter object the runtime reported: `data-cb-Values=""` next to a filled `Titles`
    // list, plus the element-class attribute. It used to fail with
    // `Value has to be an instance of "Array" but is of type "string"`.
    const select = document.createElement("select");
    document.body.appendChild(select);

    HTML_Select_Injection.functionality(
      {
        titles: ["Fabian", "Salvatore", "Thomas", "Gertrud", "Valentina", "", "Irene", "Katja", "Nino"],
        values: "",
        checked: "html.select.injection",
      },
      select,
    );

    expect(select.options.length).toBe(9);
    expect(select.options[0]!.value).toBe("Fabian");
    expect(select.options[0]!.getAttribute("title")).toBe("Fabian");
    // The intentionally empty entry stays an (empty) option instead of shifting the list.
    expect(select.options[5]!.value).toBe("");
  });

  it("accepts a SINGLE string title without values", () => {
    const select = document.createElement("select");
    document.body.appendChild(select);

    HTML_Select_Injection.functionality({ titles: "Only a title" }, select);

    expect(select.options.length).toBe(1);
    expect(select.options[0]!.value).toBe("Only a title");
    expect(select.options[0]!.getAttribute("title")).toBe("Only a title");
  });

  it("renders nothing (instead of throwing) when neither parameter is set", () => {
    const select = document.createElement("select");
    document.body.appendChild(select);

    HTML_Select_Injection.functionality({}, select);

    expect(select.options.length).toBe(0);
  });

  it("ignores blank parameter values", () => {
    const select = document.createElement("select");
    document.body.appendChild(select);

    HTML_Select_Injection.functionality({ values: "", titles: "  " }, select);

    expect(select.options.length).toBe(0);
  });

  it("generates only as many options as the SHORTER list has", () => {
    const select = document.createElement("select");
    document.body.appendChild(select);

    HTML_Select_Injection.functionality({ values: ["a", "b", "c"], titles: ["A", "B"] }, select);

    expect(select.options.length).toBe(2);
    expect(select.options[1]!.value).toBe("b");
    expect(select.options[1]!.getAttribute("title")).toBe("B");
  });

  it("accepts a SCALAR (numeric) value from an element placeholder", () => {
    const select = document.createElement("select");
    document.body.appendChild(select);

    HTML_Select_Injection.functionality({ values: 5 }, select);

    expect(select.options.length).toBe(1);
    expect(select.options[0]!.value).toBe("5");
    expect(select.options[0]!.getAttribute("title")).toBe("5");
  });

  it("keeps quotes and ampersands of a title out of the option markup", () => {
    const select = document.createElement("select");
    document.body.appendChild(select);

    HTML_Select_Injection.functionality({ values: ['say "hi" & bye'] }, select);

    expect(select.options.length).toBe(1);
    expect(select.options[0]!.value).toBe('say "hi" & bye');
    expect(select.options[0]!.getAttribute("title")).toBe('say "hi" & bye');
  });
  // #endregion A single missing "Titles"/"Values" parameter must not throw.
});
