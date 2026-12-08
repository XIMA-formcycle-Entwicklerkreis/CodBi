// #region Imports
// (This module intentionally has no dependency on the editor framework: it is a tiny, framework
// agnostic coordinator that lets the Guardian "Schutzfunktion" section-header editor and the four
// widget-override launcher editors share one folded/collapsed state without reaching into the
// designer's property-row DOM.)
// #endregion Imports

/**
 * The DOM event fired on `document` whenever the Guardian styling section is collapsed or expanded.
 * The launcher editors subscribe to it and show/hide their own property row accordingly.
 */
export const GUARD_FOLD_EVENT = "codbi:guard-styling-fold";

/**
 * Marker attribute written onto `document.body`. The value is `"1"` while the Guardian styling
 * section is collapsed and absent otherwise. Persisting it on the body survives panel re-renders, so
 * newly mounted override editors know the state without waiting for a (possibly missed) event.
 */
const BODY_COLLAPSED_MARKER = "data-codbi-guard-styling-collapsed";

/**
 * localStorage key that persists the Guardian styling section's folded state across page visits and
 * form changes. The same value the body marker carries is mirrored here, so when the user navigates
 * to another form (or reloads) the last folded/unfolded choice is remembered and re-applied. `"1"`
 * = collapsed, `"0"` = expanded, absent = not chosen yet (falls back to the initial folded state).
 */
const STORAGE_COLLAPSED_KEY = "codbi-guard-styling-collapsed";

/**
 * The number of property rows the Guardian section header folds below itself, in registration order
 * (see `register-custom-form-properties.ts`):
 *
 * 1 `guard_switch` · 2 `guard_sitekey` · 3 `guard_secret` ·
 * 4–7 the four widget overrides (css/animation, light/dark) · 8 `guard_corner` ·
 * 9 `guard_honeypot_section` (ruler) · 10 `guard_honeypot_switch` · 11 `guard_honeypot_count` ·
 * 12 `guard_honeypot_random` · 13 `guard_honeypot_min` · 14 `guard_honeypot_max`
 *
 * Every row in this range receives the `.codbi-guard-group-row` class while the section is expanded,
 * which is what tints its FORMCYCLE property LABEL shield-blue; a row that is NOT in the range keeps
 * the default (black) label. Adding or removing a Guardian property therefore requires updating this
 * number.
 */
export const GUARD_SECTION_ROW_COUNT = 14;

/**
 * Reads the Guardian styling section's collapsed state.
 *
 * The initially-folded default applies only the very first time (no persisted choice yet). Once the
 * user folded or expanded the section, the last choice is remembered in localStorage and re-applied
 * even when a different form is opened. Within a page, the body marker mirrors the same value so
 * editors that mount on a panel re-render stay in sync.
 *
 * @returns `true` while the Guardian styling section is collapsed.
 */
export function readGuardStylingCollapsed(): boolean {
  try {
    const stored = localStorage.getItem(STORAGE_COLLAPSED_KEY);
    if (stored === "0") {
      return false;
    }
    if (stored === "1") {
      return true;
    }
  } catch {
    /* localStorage unavailable — fall through to the in-page body marker. */
  }
  try {
    return document.body?.getAttribute(BODY_COLLAPSED_MARKER) === "1";
  } catch {
    return true;
  }
}

/**
 * Dispatches {@link GUARD_FOLD_EVENT} carrying the new collapsed state. The state is ALSO written to
 * `document.body` (so editors that mount later, e.g. after a panel re-render, can pick it up) and to
 * localStorage (so the choice is remembered across page visits / form changes).
 *
 * @param collapsed - The new state (`true` = folded, `false` = expanded).
 */
export function setGuardStylingCollapsed(collapsed: boolean): void {
  try {
    localStorage.setItem(STORAGE_COLLAPSED_KEY, collapsed ? "1" : "0");
  } catch {
    /* Non-fatal: the body marker + in-memory event below still drive live editors. */
  }
  try {
    document.body?.setAttribute(BODY_COLLAPSED_MARKER, collapsed ? "1" : "0");
  } catch {
    /* Non-fatal: the in-memory event below still drives live editors. */
  }
  try {
    document.dispatchEvent(
      new CustomEvent(GUARD_FOLD_EVENT, {
        detail: { collapsed },
      }),
    );
  } catch {
    /* Non-fatal: editors re-read the body marker on the next property re-render. */
  }
}

/**
 * Subscribes a listener to the {@link GUARD_FOLD_EVENT}. The listener is invoked with the new
 * collapsed state.
 *
 * @param listener - The callback receiving `true` when folded, `false` when expanded.
 * @returns An unsubscribe function to remove the listener.
 */
export function onGuardStylingFold(listener: (collapsed: boolean) => void): () => void {
  const handler = (event: Event): void => {
    const collapsed = (event as CustomEvent<{ collapsed: boolean }>).detail?.collapsed;
    if (typeof collapsed === "boolean") {
      listener(collapsed);
    }
  };
  document.addEventListener(GUARD_FOLD_EVENT, handler);
  return () => document.removeEventListener(GUARD_FOLD_EVENT, handler);
}

/**
 * Finds the property-row DOM node that contains the editor's rendered element, so the editor can
 * hide/show the whole row when the Guardian styling section folds.
 *
 * FORMCYCLE lays each property out as a row that contains a label cell and the editor cell. We do
 * not depend on the exact internal class names: we climb up the single-child wrapper chain (spacers /
 * padding) until we reach the ancestor whose children count is greater than one — that ancestor is
 * the real property row holding both the LABEL cell and the editor cell — and then, when the editor
 * cell was reached directly, step one level further up. This mirrors the same layout contract the
 * CodBi switch editor's quick-links placement relies on and guarantees that collapsing folds the
 * whole row (label and button together) instead of only the editor cell. When nothing is mounted yet,
 * the editor's own element is returned so callers can re-apply the state once the element appears.
 *
 * @param element - The element the editor attached to (`getElement()`).
 * @returns The best-effort row element to toggle.
 */
export function findGuardRow(element: HTMLElement | undefined): HTMLElement {
  const editorCell = element?.parentElement;
  if (!editorCell) {
    // Not yet mounted (FC inserts the editor after construction) — fall back to the element itself so
    // hiding still hides *something*; callers re-apply the state once mounted.
    return element ?? (document.createElement("span"));
  }
  let row: HTMLElement = editorCell;
  let depth = 0;
  // Climb through single-child wrappers (spacers / padding that only wrap the cell), then step one
  // level up into the real property row (which holds the LABEL cell + the editor cell as children).
  // This mirrors the same layout contract the CodBi switch editor's quick-links placement relies on
  // and guarantees that collapsing folds the whole row — label and button together — instead of only
  // the editor cell (which left the labels visible while the buttons disappeared).
  while (
    depth < 6 &&
    row.parentElement &&
    row.parentElement !== document.body &&
    row.parentElement.children.length === 1
  ) {
    row = row.parentElement;
    depth += 1;
  }
  if (row === editorCell && row.parentElement && row.parentElement !== document.body) {
    row = row.parentElement;
  }
  return row;
}

/**
 * Shows/hides the rows that immediately follow the given anchor row.
 *
 * The section-header editor owns a DOM row directly above the rows it must fold (the Guardian
 * "Schutzfunktion" dropdown + the four override rows). Because `guard_switch` uses the stock select
 * editor and does not subscribe to the fold event, the header folds it by walking the *following*
 * DOM siblings of its own row. This is belt-and-suspenders on top of the override editors' own
 * event-based self-hiding: both toggles are idempotent (`display`), so they never conflict.
 *
 * While the section is expanded, each revealed row carries the `.codbi-guard-group-row` class, which
 * the Guardian section's injected stylesheet uses to tint the row's FORMCYCLE property label
 * shield-blue (the visual cue used instead of a box border; see GuardCustomizationGroupEditor's
 * styles).
 *
 * @param origin    - The element rendered by the section-header editor (its button).
 * @param count     - How many following rows to fold (the dropdown + the four overrides -> 5).
 * @param collapsed - `true` to hide them, `false` to show them.
 * @returns How many following rows were actually reached. Fewer than `count` means the remaining
 *   rows were not mounted yet (FORMCYCLE renders them after the header); callers retry then.
 */
export function setFollowingRowsCollapsed(
  origin: HTMLElement | undefined,
  count: number,
  collapsed: boolean,
): number {
  try {
    const ownRow = findGuardRow(origin);
    // Collapsing: the rows disappear, so drop the `.codbi-guard-group-row` class we applied on a
    // previous expand (it is what colors the label shield-blue).
    if (collapsed) {
      for (const el of ownRow.parentElement?.querySelectorAll(".codbi-guard-group-row") ?? []) {
        el.classList.remove("codbi-guard-group-row");
      }
    }
    let row: HTMLElement | null = ownRow.nextElementSibling as HTMLElement | null;
    let touched = 0;
    // Skip empty/padding wrappers (e.g. a zero-height spacer) while hiding real rows, bounded by a
    // generous walk so we never drift into unrelated sections.
    let guard = 0;
    while (row && touched < count && guard < count * 3) {
      guard += 1;
      const text = (row.textContent || "").trim();
      const hasControls = row.querySelector("input, button, select, textarea, label, a") !== null;
      if (hasControls || text.length > 0) {
        row.style.display = collapsed ? "none" : "";
        row.classList.toggle("codbi-guard-group-row", !collapsed);
        touched += 1;
      }
      row = row.nextElementSibling as HTMLElement | null;
    }
    return touched;
  } catch (x) {
    console.error("[CodBi] Failed to fold the Guardian styling section rows", x);
    return 0;
  }
}