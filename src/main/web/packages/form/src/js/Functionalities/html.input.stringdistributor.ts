// #region Imports
// #region XDBC
import { DBC } from "xdbc/src/DBC";
import { INSTANCE } from "xdbc/src/DBC/INSTANCE";
import { ParameterTypes, SupportedFormelementtype } from "codbi-common";
// #endregion XDBC
// #endregion Imports
/** One 1-based, inclusive character range a target field receives. */
interface ICharacterRange {
  start: number;
  end: number;
  raw: string;
  /** Whether a single position was given as the last range, meaning "up to the end of the string". */
  openEnded: boolean;
}
/**
 * Provides the {@link HTML_Input_StringDistributor.functionality }.
 *
 * @remarks
 * Initial Author: Callari, Salvatore (Callari@WaXCode.net)
 * Maintainer: Callari, Salvatore (Callari@WaXCode.net) */
// biome-ignore lint/complexity/noStaticOnlyClass: Proactive Design.
export class HTML_Input_StringDistributor {
  /**
   * Splits a parameter value into its trimmed, non-empty CSV entries. The value may arrive as a
   * {@link string } (`"1-2,3-10"`) or, because the runtime splits comma-carrying attributes, as an
   * {@link Array } of {@link string }s. Every entry is split on `,` again, so both shapes behave
   * identically.
   *
   * @param toSplit The raw parameter value.
   *
   * @returns The trimmed, non-empty entries. */
  protected static entries(toSplit: unknown): Array<string> {
    const raw: Array<unknown> = Array.isArray(toSplit) ? (toSplit as Array<unknown>) : [toSplit];
    const result: Array<string> = new Array<string>();

    for (const entry of raw) {
      if (entry === undefined || entry === null) {
        continue;
      }

      for (const part of String(entry).split(",")) {
        const trimmed = part.trim();

        if (trimmed.length > 0) {
          result.push(trimmed);
        }
      }
    }

    return result;
  }
  /**
   * Parses one 1-based, inclusive character range. `3-10` selects the 3rd up to the 10th character;
   * a single `4` selects the 4th character only. When {@link openEnded } is set (the last range), a
   * single `4` selects the 4th character up to the end of the string instead.
   *
   * @param toParse   The raw range entry.
   * @param openEnded Whether a single position means "up to the end of the string".
   *
   * @returns The parsed {@link ICharacterRange }, or `null` (with a console warning) if invalid. */
  protected static range(toParse: string, openEnded: boolean): ICharacterRange | null {
    const match: RegExpExecArray | null = /^(\d+)(?:\s*-\s*(\d+))?$/.exec(toParse);

    if (match === null) {
      console.warn(
        `[HTML.Input.StringDistributor] The range "${toParse}" is invalid and is ignored. Expected "From-To" (e.g. "1-2,3-10") or a single position (e.g. "4").`,
      );

      return null;
    }

    const start: number = Number.parseInt(match[1], 10);
    // The LAST range may be open-ended: a single position then means "from here to the end".
    const end: number =
      match[2] !== undefined ? Number.parseInt(match[2], 10) : openEnded ? Number.POSITIVE_INFINITY : start;

    if (start < 1 || end < start) {
      console.warn(
        `[HTML.Input.StringDistributor] The range "${toParse}" is invalid and is ignored. Positions are 1-based and the start must not be greater than the end.`,
      );

      return null;
    }

    return { start, end, raw: toParse, openEnded: openEnded && match[2] === undefined };
  }
  /**
   * Resolves the writable input field a matched {@link Element } stands for. The matched element
   * itself is used when it is an {@link HTMLInputElement } or {@link HTMLTextAreaElement }; a widget
   * wrapper is descended into to find its nested input/textarea.
   *
   * @param toResolve The element matched by a target selector.
   *
   * @returns The writable field, or `null` if none could be found. */
  protected static field(toResolve: Element): HTMLInputElement | HTMLTextAreaElement | null {
    if (toResolve instanceof HTMLInputElement || toResolve instanceof HTMLTextAreaElement) {
      return toResolve;
    }

    const nested: Element | null = toResolve.querySelector("input, textarea");

    if (nested instanceof HTMLInputElement || nested instanceof HTMLTextAreaElement) {
      return nested;
    }

    return null;
  }
  /**
   * Splits the value of the tagged {@link HTMLInputElement } and distributes the parts to other input
   * fields. The tagged field is updated as soon as its value changes (`input` and `change` are
   * listened to).
   *
   * Both parameters are CSVs whose entries are **positionally paired**: the substring selected by
   * the n-th **Ranges** entry is written into every input field matched by the n-th **Targets**
   * selector.
   *
   * ### Config Parameter:
   *  - Ranges : CSV of 1-based, inclusive character ranges (e.g. `1-2,3-10`). A single position (e.g.
   *             `4`) selects one character; as the **last** range a single position means "up to the
   *             end of the string". The first character is position `1`.
   *  - Targets: CSV of CSS selectors of the input fields that receive the respective substring. A
   *             selector may match multiple fields; all of them receive the same substring.
   *
   * Neither a too short source value nor a selector that matches nothing is treated as an error:
   * only the available characters are distributed and a warning is printed to the console.
   *
   * @param toLoad    Provided by the CodBi.
   * @param toProcess Provided by the CodBi. */
  @DBC.ParamvalueProvider
  @SupportedFormelementtype("XTextField")
  @ParameterTypes({
    Ranges: {
      type: "string",
      default:
        'CSV of 1-based character ranges, e.g. "1-2,3-10". A single position (e.g. "4") selects one character; as the last range it means "up to the end of the string".',
    },
    Targets: {
      type: "string",
      default:
        "CSV of CSS selectors of the input fields that receive the respective substring, positionally paired with Ranges.",
    },
  })
  public static functionality(
    toLoad: { [key: string]: unknown },

    @INSTANCE.PRE(HTMLInputElement, undefined, "Is it not an <input/> that is tagged with this functionality?")
    toProcess: Element,
  ): void {
    /** @funcElement XTextField */
    const source: HTMLInputElement = toProcess as HTMLInputElement;
    // Repeated containers are supported: the targets are searched within the closest XContainer /
    // XFieldSet first, falling back to the whole page when nothing matched there.
    const scope: ParentNode = (toProcess as HTMLElement).closest(".XContainer, .XFieldSet") ?? document;
    let lastSourceValue: string | undefined;
    let distributing = false;
    /**
     * Distributes the current value of the tagged field. Re-entrant calls (e.g. when a target field
     * is itself tagged with this functionality) are ignored. */
    const distribute = (): void => {
      if (distributing) {
        return;
      }
      distributing = true;

      try {
        const characters: Array<string> = Array.from(source.value ?? "");
        const rawRanges: Array<string> = HTML_Input_StringDistributor.entries(toLoad.ranges);
        const targets: Array<string> = HTML_Input_StringDistributor.entries(toLoad.targets);

        if (rawRanges.length === 0) {
          console.warn('[HTML.Input.StringDistributor] No "Ranges" were specified; nothing is distributed.');

          return;
        }

        if (targets.length === 0) {
          console.warn('[HTML.Input.StringDistributor] No "Targets" were specified; nothing is distributed.');

          return;
        }

        if (rawRanges.length !== targets.length) {
          console.warn(
            `[HTML.Input.StringDistributor] There are ${rawRanges.length} range(s) but ${targets.length} target selector(s); only the first ${Math.min(rawRanges.length, targets.length)} pair(s) are processed.`,
          );
        }

        const updates: Array<{ field: HTMLInputElement | HTMLTextAreaElement; value: string }> = new Array<{
          field: HTMLInputElement | HTMLTextAreaElement;
          value: string;
        }>();
        const pairs: number = Math.min(rawRanges.length, targets.length);

        for (let index = 0; index < pairs; index++) {
          const range: ICharacterRange | null = HTML_Input_StringDistributor.range(
            rawRanges[index],
            index === rawRanges.length - 1,
          );

          if (range === null) {
            continue;
          }

          if (!range.openEnded && range.end > characters.length) {
            console.warn(
              `[HTML.Input.StringDistributor] The value of the tagged field is too short for the range "${range.raw}" (${characters.length} character(s) available); only the available characters are distributed.`,
            );
          }

          const part: string = characters
            .slice(range.start - 1, range.openEnded ? undefined : range.end)
            .join("");
          const selector: string = targets[index];
          let matches: Array<Element>;

          try {
            matches = Array.from(scope.querySelectorAll(selector));

            if (matches.length === 0 && scope !== document) {
              matches = Array.from(document.querySelectorAll(selector));
            }
          } catch {
            console.warn(
              `[HTML.Input.StringDistributor] The selector "${selector}" is not a valid CSS selector and is ignored.`,
            );

            continue;
          }

          if (matches.length === 0) {
            console.warn(
              `[HTML.Input.StringDistributor] The selector "${selector}" did not match any element and is ignored.`,
            );

            continue;
          }

          const fields: Array<HTMLInputElement | HTMLTextAreaElement> = matches
            .map((match) => HTML_Input_StringDistributor.field(match))
            .filter((field): field is HTMLInputElement | HTMLTextAreaElement => field !== null);

          if (fields.length === 0) {
            console.warn(
              `[HTML.Input.StringDistributor] The selector "${selector}" did not match any writable input field and is ignored.`,
            );

            continue;
          }

          for (const field of fields) {
            updates.push({ field, value: part });
          }
        }

        // Apply every value first, then notify listeners, so no handler observes a partially
        // distributed state.
        for (const update of updates) {
          update.field.value = update.value;
        }

        for (const update of updates) {
          update.field.dispatchEvent(new Event("input", { bubbles: true }));
          update.field.dispatchEvent(new Event("change", { bubbles: true }));
        }
      } finally {
        distributing = false;
        lastSourceValue = source.value;
      }
    };
    const onSourceChanged = (): void => {
      if (source.value === lastSourceValue) {
        return;
      }

      distribute();
    };

    source.addEventListener("input", onSourceChanged);
    source.addEventListener("change", onSourceChanged);
    // Distribute an already present value on initialization; an empty source stays untouched so
    // prefilled target fields are not wiped.
    lastSourceValue = source.value;

    if (source.value !== "") {
      distribute();
    }
  }
}

window.codbi.registerFunctionality(
  "HTML.Input.StringDistributor",
  HTML_Input_StringDistributor.functionality.bind(HTML_Input_StringDistributor),
); // Initialization
