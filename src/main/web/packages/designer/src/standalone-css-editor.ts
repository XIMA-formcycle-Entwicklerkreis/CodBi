// #region Imports
import { openCssEditor, type ICssParameterSpec } from "./js/CssEditor.js";
import { setLanguage } from "./standalone/designer-shim.js";
// #endregion Imports

/**
 * Standalone build of the **CodBi CSS editor** for backend configuration pages.
 *
 * The very same popup the form designer opens from its CodBi panel (`openCssEditor` in
 * `src/js/CssEditor.ts`: rule grid, text editor with line gutter, live preview, linting,
 * autocompletion, colour tools) is exposed here as a tiny classic-script API, so server-rendered
 * plugin pages — e.g. *CodBi → Guardian → Friendly Captcha* — can offer the identical editing
 * experience instead of a plain textarea.
 *
 * Usage from a plain `<script>` (see `GuardianConfigServletAction`):
 *
 * ```js
 * window.CodBiCssEditor.open({
 *   value: storedDialectValue,
 *   title: "Widget-CSS (heller Modus)",
 *   language: "de",
 *   anchorElement: launcherButton,
 *   onApply: (encoded) => { hiddenInput.value = encoded; }
 * });
 * ```
 *
 * `onApply` receives the value **already encoded in the CodBi CSS dialect** (leading `^`, `{`/`}`/`,`
 * written as `<`/`>`/`§`), exactly like the designer's property callback does.
 *
 * The bundle is built by `esbuild.js` with `@de-xima/fc-form-designer` aliased to
 * `src/standalone/designer-shim.ts`, because none of that package is available on a backend page.
 */

/** Options accepted by {@link window.CodBiCssEditor.open}. */
interface IStandaloneEditorOptions {
  /** The current stored (dialect-encoded) value; empty for a fresh override. */
  value?: unknown;
  /** Header title, normally the localized parameter label. */
  title?: string;
  /** Two-letter language code for the editor's own strings. */
  language?: string;
  /** Element the popup is anchored to (its viewport decides the popup geometry). */
  anchorElement?: HTMLElement | null;
  /** Invoked with the encoded value when the user clicks "Übernehmen". */
  onApply: (value: string) => void;
}

/**
 * Preview markup rendered inside the editor's preview pane: the widget mount point the Guardian
 * overrides actually target (`[data-cb-guard="true"]` plus the placeholder), so
 * border/background/animation rules are visible against a faithful representation of the widget.
 * The footer/"Secured by CodBi" banner is deliberately omitted — the real widget has none.
 * Mirrors `GUARD_WIDGET_PREVIEW_HTML` in `CodbiGuardCssEditor.ts`; kept local so this bundle does not
 * pull in the designer's editor framework.
 */
const GUARD_WIDGET_PREVIEW_HTML =
  '<div data-cb-guard="true" data-guard-corner="BOTTOM_RIGHT">' +
  '  <div class="frc-widget-placeholder" style="display:flex;align-items:center;justify-content:center;gap:8px;padding:16px 18px;border:1px dashed #c1c7d0;border-radius:4px;background:#fafbfc;font:12px/1.4 system-ui,sans-serif;color:#6b778c;">' +
  '    <span aria-hidden="true">&#9675;</span><span>Guardian</span>' +
  "  </div>" +
  "</div>";

/** The API exposed on `window` for classic script hosts. */
interface IStandaloneCssEditorApi {
  open(options: IStandaloneEditorOptions): void;
}

const api: IStandaloneCssEditorApi = {
  open(options: IStandaloneEditorOptions): void {
    if (!options || typeof options.onApply !== "function") {
      return;
    }
    setLanguage(options.language ?? document.documentElement.lang);
    const spec: ICssParameterSpec = { type: "css", cssKind: "stylesheet" };
    openCssEditor({
      document: window.document,
      anchor: options.anchorElement ?? document.body,
      parameterName: options.title ?? "",
      value: options.value ?? "",
      previewHtml: GUARD_WIDGET_PREVIEW_HTML,
      spec,
      onApply: options.onApply,
    });
  },
};

(window as unknown as { CodBiCssEditor?: IStandaloneCssEditorApi }).CodBiCssEditor = api;
