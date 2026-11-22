// biome-ignore lint/style/useImportType: <explanation>
import { ComponentFixture, TestBed } from "@angular/core/testing";

import { Manager } from "./manager";

describe("Manager", () => {
  let component: Manager;
  let fixture: ComponentFixture<Manager>;

  beforeEach(async () => {
    await TestBed.configureTestingModule({
      imports: [Manager],
    }).compileComponents();

    fixture = TestBed.createComponent(Manager);
    component = fixture.componentInstance;
    fixture.detectChanges();
  });

  it("should create", () => {
    expect(component).toBeTruthy();
  });
});

describe("Manager.dropCodeLess", () => {
  let component: Manager;
  let dropCodeLess: (doc: {
    detFunctionalities: object;
    detElementplaceholder: object;
    detStandards: object;
  }) => void;

  beforeEach(async () => {
    await TestBed.configureTestingModule({
      imports: [Manager],
    }).compileComponents();

    component = TestBed.createComponent(Manager).componentInstance;
    // The method under test is private; exercise it through the component instance.
    dropCodeLess = (
      component as unknown as {
        dropCodeLess: (doc: {
          detFunctionalities: object;
          detElementplaceholder: object;
          detStandards: object;
        }) => void;
      }
    ).dropCodeLess;
  });

  it("keeps a leaf that carries a code body", () => {
    const doc = {
      detFunctionalities: { "Lokaler.Rechner": { Description: "A calculator", Code: "window.codbi.register..." } },
      detElementplaceholder: {},
      detStandards: {},
    };

    dropCodeLess(doc);

    expect(doc.detFunctionalities).toEqual({
      "Lokaler.Rechner": { Description: "A calculator", Code: "window.codbi.register..." },
    });
  });

  it("drops a pure path segment (no code, no description)", () => {
    const doc = {
      detFunctionalities: {
        Lokaler: { Description: "" },
        "Lokaler.Rechner": { Description: "A calculator", Code: "window.codbi.register..." },
      },
      detElementplaceholder: {},
      detStandards: {},
    };

    dropCodeLess(doc);

    // The registrar is an index-signature map; widen it so Jasmine's `Expected<T>` matcher accepts the
    // partial object and so `Lokaler` can be read with bracket access (TS4111).
    const det = doc.detFunctionalities as Record<string, unknown>;
    expect(det).toEqual({
      "Lokaler.Rechner": { Description: "A calculator", Code: "window.codbi.register..." },
    });
    expect(det["Lokaler"]).toBeUndefined();
  });

  it("KEEPS a described entry whose code is only stored in the code rows", () => {
    // Regression guard for the field incident: the JavaScript of an element may live in its
    // `<detail>_<element>` code row and be missing from the documentation JSON (`Code` is only merged
    // in by `preserveCodeInSync`). Dropping such an entry treated a REAL element as garbage and - via
    // the full-overwrite `Update` - destroyed it for every installation sharing the database.
    const doc = {
      detFunctionalities: { "Lokaler.Rechner": { Description: "A calculator" } },
      detElementplaceholder: {},
      detStandards: {},
    };

    dropCodeLess(doc);

    expect(doc.detFunctionalities).toEqual({ "Lokaler.Rechner": { Description: "A calculator" } });
  });

  it("drops white-space-only code without a description", () => {
    const doc = {
      detFunctionalities: { "Lokaler.Empty": { Description: "", Code: "   " } },
      detElementplaceholder: {},
      detStandards: {},
    };

    dropCodeLess(doc);

    // Widen to an index-signature map so Jasmine's `Expected<T>` accepts the empty matcher.
    expect(doc.detFunctionalities as Record<string, unknown>).toEqual({});
  });

  it("drops pure path segments from all three registries", () => {
    const doc = {
      detFunctionalities: { Parent: { Description: "" } },
      detElementplaceholder: { Placeholder: { Description: "" } },
      detStandards: { Holistic: { Description: "" } },
    };

    dropCodeLess(doc);

    // Widen to index-signature maps so Jasmine's `Expected<T>` accepts the empty matchers.
    expect(doc.detFunctionalities as Record<string, unknown>).toEqual({});
    expect(doc.detElementplaceholder as Record<string, unknown>).toEqual({});
    expect(doc.detStandards as Record<string, unknown>).toEqual({});
  });
});
