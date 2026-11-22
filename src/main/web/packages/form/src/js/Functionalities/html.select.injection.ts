// #region Imports
// #region XDBC
import { DBC } from "xdbc/src/DBC";
import { INSTANCE } from "xdbc/src/DBC/INSTANCE";
import { TYPE } from "xdbc/src/DBC/TYPE";
import { ParameterTypes, SupportedFormelementtype } from "codbi-common";
// #endregion XDBC
// #endregion Imports

/**
 * Normalizes ONE parameter value into the entries it stands for.
 *
 * A CodBi attribute holding several comma-separated elements arrives as an {@link Array } (the attribute
 * processor splits it), while a SINGLE element arrives as a plain {@link string } — and an element
 * placeholder may return anything. All of those are accepted here, so a single `Values` (or `Titles`)
 * entry never breaks the functionality.
 *
 * @param value The raw parameter value.
 * @returns The entries (empty for "not set" / blank values). */
function toEntries(value: unknown): unknown[] {
  if (Array.isArray(value)) {
    return value.filter((entry) => entry !== undefined && entry !== null);
  }
  if (value === undefined || value === null) {
    return [];
  }
  if (typeof value === "string") {
    return value.trim() === "" ? [] : [value];
  }

  return [value];
}

/**
 * Retrieves the first {@link string }-valued property of an object entry (used when no
 * `ValueProperty` is configured).
 *
 * @param entry The entry to inspect.
 * @returns The first string property, or **undefined** when the entry holds none. */
function firstStringOf(entry: unknown): string | undefined {
  if (entry === null || typeof entry !== "object") {
    return undefined;
  }
  return Object.values(entry as Record<string, unknown>).find((value) => typeof value === "string") as
    | string
    | undefined;
}

/**
 * Renders a value for use INSIDE an HTML attribute, so a quote or ampersand in a title/value cannot
 * break the generated {@link HTMLOptionElement } markup.
 *
 * @param value The raw value.
 * @returns The attribute-safe {@link string }. */
function attributeText(value: unknown): string {
  // The entities are spelled with a `\u0026` (the `&` itself) so this helper stays readable next to the
  // regular expressions it escapes for.
  return String(value ?? "")
    .replace(/&/g, "\u0026amp;")
    .replace(/"/g, "\u0026quot;")
    .replace(/</g, "\u0026lt;")
    .replace(/>/g, "\u0026gt;");
}

/**
 * Provides the {@link HTML_Select_Injection.functionality }.
 *
 * @remarks
 * Initial Author: Callari, Salvatore (Callari@WaXCode.net)
 * Maintainer: Callari, Salvatore (Callari@WaXCode.net) */
// biome-ignore lint/complexity/noStaticOnlyClass: Proactive Design.
export class HTML_Select_Injection {
  /**
   * This functionality populates a {@link HTMLSelectElement } by generating {@link HTMLOptionElement } for each
   * entry found in "Titles", if available. If "Titles" isn't available the "Values" will be treated as the "Titles"
   * also — and vice versa: when only "Titles" is set, its entries are used as the values as well. The one with the
   * least entries determines the amount of {@link HTMLOptionElement }s that'll be generated.
   *
   * Both parameters are OPTIONAL and may be given as a single entry or as a list; the functionality only rejects
   * values it cannot render at all (see the decorators below).
   *
   * ### Config Parameter:
   *  - Titles:         The optional "title"-attributes that shall be set on the {@link HTMLOptionElement }s.
   *  - TitleProperty:  The optional property to retrieve from the {@link Array } passed to the **Values** to use it as
   *                    the actual title.
   *  - Values:         The {@link HTMLElement.innerHTML }s the generated {@link HTMLOptionElement } shall have.
   *  - ValueProperty:  The optional property to retrieve from the {@link Array } passed to the **Values** to use it as
   *                    the actual value.
   *  - TextProperty    The optional property to retrieve from the {@link Array } passed to the **Values** to use it as
   *                    the actual seen text in the selection (if not specified but **ValueProperty** is, the
   *                    **ValueProperty** will be used for the text).
   *  - ReClean:        An optional {@link boolean } specifying whether to clean the {@link HTMLSelectElement } prior to
   *                    populate it.
   *
   * @param toLoad    Provided by {@link CodBi.checkAttributes } / {@link CodBi.loadConfig }.
   * @param toProcess Provided by {@link CodBi.checkAttributes } / {@link CodBi.loadConfig }. */
  @DBC.ParamvalueProvider
  @SupportedFormelementtype("XSelect")
  @ParameterTypes({
    Titles: {
      type: "string",
      default: "The optional title-attributes that shall be set on the generated option elements.",
    },
    Values: { type: "string", default: "The innerHTMLs of the generated option elements shall have." },
    ReClean: {
      type: "boolean",
      default: "an optional boolean specifying whether to clean the select element prior to populating it.",
    },
    TitleProperty: {
      type: "string",
      default: "The optional property to retrieve from the array passed to the Values to use it as the actual title.",
    },
    ValueProperty: {
      type: "string",
      default: "The optional property to retrieve from the array passed to the Values to use it as the actual value.",
    },
    TextProperty: {
      type: "string",
      default:
        "The optional property to retrieve from the array passed to the Values to use it as the actual seen text in the selection (if not specified but ValueProperty is, the ValueProperty will be used for the text).",
    },
  })
  public static functionality(
    @TYPE.PRE("string", "textproperty")
    @TYPE.PRE("string | boolean", "reclean")
    // "Titles" and "Values" are BOTH optional and are just as valid as a single entry as they are as a
    // list — a "string" covers one entry, "object" covers an array/record returned by an EP, and a
    // scalar EP result stays a number/boolean. Neither parameter is required: whichever one is missing
    // falls back to the other one (see below), so a single one of them is always enough.
    @TYPE.PRE("string | object | number | boolean", "titles::values")
    toLoad: { [key: string]: unknown },

    @INSTANCE.PRE(HTMLSelectElement, undefined, "Is it not a <select/> that is tagged with this functionality?")
    toProcess: Element,
  ): undefined {
    /** @funcElement XSelect */
    const valueProperty = typeof toLoad.valueproperty === "string" ? toLoad.valueproperty : "";
    const textProperty = typeof toLoad.textproperty === "string" ? toLoad.textproperty : "";
    const titleProperty = typeof toLoad.titleproperty === "string" ? toLoad.titleproperty : "";

    // #region Delete the "HTMLSelectElement"'s "innerHTML" if "ReClean" is TRUE.
    if (
      toLoad.reclean === true ||
      (typeof toLoad.reclean === "string" && toLoad.reclean.toLocaleLowerCase() === "true")
    ) {
      toProcess.innerHTML = "";
    }
    // #endregion Delete the "HTMLSelectElement"'s "innerHTML" if "ReClean" is TRUE.
    // #region Populate the "HTMLSelectElement".
    // Both parameters are OPTIONAL: the entries of the one that IS set serve as BOTH the title and the
    // value, so a single "Values" (or a single "Titles") parameter is enough. The list with the FEWER
    // entries determines the amount of generated <option/>s.
    const values = toEntries(toLoad.values);
    const titles = toEntries(toLoad.titles);
    const effectiveValues = values.length > 0 ? values : titles;
    const effectiveTitles = titles.length > 0 ? titles : values;
    const amount = Math.min(effectiveValues.length, effectiveTitles.length);

    for (let i = 0; i < amount; i++) {
      // The properties are always read from the VALUES entry (as documented by the parameter specs).
      const entry = effectiveValues[i];
      const record = (entry ?? {}) as Record<string, unknown>;

      let value: unknown = entry;
      let text: unknown = entry;
      let title: unknown = effectiveTitles[i];

      if (typeof value !== "string") {
        if (valueProperty !== "") {
          value = record[valueProperty];
        } else {
          const firstString = firstStringOf(entry);

          value = firstString !== undefined ? firstString : String(entry ?? "");
        }
        text = textProperty !== "" ? record[textProperty] : value;
      }

      if (typeof title !== "string") {
        title = titleProperty !== "" ? record[titleProperty] : text;
      }

      toProcess.innerHTML += `<option title = "${attributeText(title)}" value = "${attributeText(value)}">${text}</option>`;
    }
    // #endregion Populate the "HTMLSelectElement".
  }
}

window.codbi.registerFunctionality(
  "HTML.Select.Injection",
  HTML_Select_Injection.functionality.bind(HTML_Select_Injection),
); // Initialization
