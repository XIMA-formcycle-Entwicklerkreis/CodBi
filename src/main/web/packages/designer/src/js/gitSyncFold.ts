// #region Imports
// (Framework-agnostic coordinator for the repository-sync section of the CodBi form panel. It keeps
// the "Repository Sync" section-header editor and the rows it folds in one shared state without
// reaching into the designer's property-row DOM.)
// #endregion Imports

/**
 * The DOM event fired on `document` whenever the repository-sync section is collapsed or expanded.
 */
export const GIT_FOLD_EVENT = "codbi:git-sync-fold";

/**
 * Marker attribute written onto `document.body`. The value is `"1"` while the repository-sync
 * section is collapsed and absent otherwise, so newly mounted editors can read the state on a panel
 * re-render.
 */
const BODY_COLLAPSED_MARKER = "data-codbi-git-sync-collapsed";

/**
 * localStorage key that persists the repository-sync section's folded state across page visits and
 * form changes (`"1"` = collapsed, `"0"` = expanded, absent = initial folded state).
 */
const STORAGE_COLLAPSED_KEY = "codbi-git-sync-collapsed";

/**
 * The number of property rows the repository-sync section header folds below itself, in registration
 * order (see `register-custom-form-properties.ts`):
 *
 * 1 `git_repo_url` (repository-sync editor) · 2 `git_branch` · 3 `git_token` ·
 * 4 `git_username` · 5 `git_password`
 */
export const GIT_SECTION_ROW_COUNT = 5;

/** Reads the repository-sync section's collapsed state (defaults to collapsed). */
export function readGitSyncCollapsed(): boolean {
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

/** Dispatches {@link GIT_FOLD_EVENT} and persists the new collapsed state. */
export function setGitSyncCollapsed(collapsed: boolean): void {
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
      new CustomEvent(GIT_FOLD_EVENT, {
        detail: { collapsed },
      }),
    );
  } catch {
    /* Non-fatal: editors re-read the body marker on the next property re-render. */
  }
}

/** Subscribes a listener to the {@link GIT_FOLD_EVENT}. Returns an unsubscribe function. */
export function onGitSyncFold(listener: (collapsed: boolean) => void): () => void {
  const handler = (event: Event): void => {
    const collapsed = (event as CustomEvent<{ collapsed: boolean }>).detail?.collapsed;
    if (typeof collapsed === "boolean") {
      listener(collapsed);
    }
  };
  document.addEventListener(GIT_FOLD_EVENT, handler);
  return () => document.removeEventListener(GIT_FOLD_EVENT, handler);
}

/**
 * Finds the property-row DOM node that contains the editor's rendered element. Mirrors
 * {@link findGuardRow}: climb single-child wrappers, then step into the row holding LABEL + editor.
 */
export function findGitSyncRow(element: HTMLElement | undefined): HTMLElement {
  const editorCell = element?.parentElement;
  if (!editorCell) {
    return element ?? document.createElement("span");
  }
  let row: HTMLElement = editorCell;
  let depth = 0;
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
 * Shows/hides the rows that immediately follow the section header's own row. Rows that are revealed
 * get `.codbi-git-sync-group-row` (used by the injected stylesheet to tint their labels darkorange).
 */
export function setFollowingGitSyncRowsCollapsed(
  origin: HTMLElement | undefined,
  count: number,
  collapsed: boolean,
): number {
  try {
    const ownRow = findGitSyncRow(origin);
    if (collapsed) {
      for (const el of ownRow.parentElement?.querySelectorAll(".codbi-git-sync-group-row") ?? []) {
        el.classList.remove("codbi-git-sync-group-row");
      }
    }
    let row: HTMLElement | null = ownRow.nextElementSibling as HTMLElement | null;
    let touched = 0;
    let guard = 0;
    while (row && touched < count && guard < count * 3) {
      guard += 1;
      const text = (row.textContent || "").trim();
      const hasControls = row.querySelector("input, button, select, textarea, label, a") !== null;
      if (hasControls || text.length > 0) {
        row.style.display = collapsed ? "none" : "";
        row.classList.toggle("codbi-git-sync-group-row", !collapsed);
        touched += 1;
      }
      row = row.nextElementSibling as HTMLElement | null;
    }
    return touched;
  } catch (x) {
    console.error("[CodBi] Failed to fold the repository-sync section rows", x);
    return 0;
  }
}
