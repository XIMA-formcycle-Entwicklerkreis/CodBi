/**
 * Minimal stand-in for `@de-xima/fc-form-designer`.
 *
 * The CodBi CSS editor (`src/js/CssEditor.ts`) is shared between the **form designer** and the
 * **backend Guardian configuration page** (`GuardianConfigServletAction`). Only two symbols of the
 * designer package are needed by its module graph:
 *
 * - `getLanguage()` — used by `i18n.ts` and `CodbiDocs.ts` to pick the localized strings. On a
 *   backend page there is no designer, so the language is taken from the host page instead (see
 *   {@link setLanguage}, called by `standalone-css-editor.ts`).
 * - `instance()` — the designer singleton, referenced by the EP builder. The backend page has no
 *   form canvas, so the EP insertion simply reports "not available" instead of failing.
 *
 * The standalone bundle (`codbi-css-editor.js`) is built with an esbuild alias that points
 * `@de-xima/fc-form-designer` at this file, so `designer.js` itself keeps using the real package.
 */
let currentLanguage = "de";

/** Sets the language the shared editor renders its strings in (`de`/`en`/`it`). */
export function setLanguage(language: string | null | undefined): void {
  const next = String(language ?? "")
    .trim()
    .toLowerCase();
  currentLanguage = next.length >= 2 ? next.substring(0, 2) : "de";
}

/** @returns the two-letter language code to localize the editor with. */
export function getLanguage(): string {
  return currentLanguage;
}

/**
 * The designer singleton is unavailable outside the form designer. Returning a proxy that answers
 * "nothing known" keeps the shared editor's optional designer integrations inert instead of
 * crashing the popup.
 */
export function instance(): Record<string, unknown> {
  return {
    getElement: () => undefined,
    getElementModel: () => undefined,
    getSignatures: () => [],
    isAvailable: () => false,
  };
}
