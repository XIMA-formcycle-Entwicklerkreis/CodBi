// #region Banner
/**
 * The CodBi console banner.
 *
 * The form bundle is loaded ONCE PER DOCUMENT: in a normal form page that is the page itself, but the
 * designer renders every element preview in its OWN iframe, each of which loads the form bundle. A
 * plain `console.log` at import time therefore printed the banner once per preview iframe, flooding
 * the console.
 *
 * The "already announced" flag is deliberately stored ON A WINDOW OBJECT instead of in a module
 * variable: every preview iframe has its own module scope, so a module variable would not suppress
 * anything. `window.top` is shared by all SAME-ORIGIN preview frames, which is exactly the scope in
 * which the banner should appear once.
 */
const BANNER_MARKER = "__codbiBannerAnnounced";

const BANNER_ART =
  "%c   ___         _  ___  _ \n" +
  "  / __|___   _| || _ )(_)\n" +
  " | (_ / _ \\/ _` || _ \\| |\n" +
  "  \\___\\___/\\__,_||___/|_|\n" +
  "%c           Code Library v1\n" +
  "         for XIMA FORMCYCLE\n";

const BANNER_ART_STYLE = "color:#4A90D9;font-weight:bold;font-size:14px;font-family:monospace;line-height:1.3;";
const BANNER_NOTE_STYLE = "color:#8896A7;font-size:11px;font-family:monospace;line-height:1.3;";

/**
 * The line printed INSIDE the CodBi signature block when the form is protected by the guardian
 * (anti-bot) widget. It is shown ONLY for protected forms, so a visitor sees that the protection
 * is actually active.
 */
const GUARD_NOTE = "%c   Secured by Friendly Captcha\n\n";
const GUARD_NOTE_STYLE = "color:#3A9D5D;font-weight:bold;font-size:11px;font-family:monospace;line-height:1.3;";

/** Attribute the render processor writes onto the injected guardian container for protected forms. */
const GUARD_CONTAINER_ATTR = "data-cb-guard";

export type TBannerPrinter = (message: string, ...styles: string[]) => void;
export type TGuardDetector = () => boolean;

/**
 * Default guardian detection: the form is protected exactly when the render processor injected a
 * container carrying `data-cb-guard="true"` (see FormRenderProcessor.insertGuardianWidget). The
 * container only exists for protected forms, so this is a reliable "is the guardian active?"
 * signal and needs no server round-trip.
 */
const detectGuardInDocument: TGuardDetector = () => {
  const container = document.querySelector(`[${GUARD_CONTAINER_ATTR}="true"]`);
  return !!(container && container.getAttribute(GUARD_CONTAINER_ATTR) === "true");
};

const printToConsole: TBannerPrinter = (message, ...styles) => {
  console.log(message, ...styles);
};

/**
 * Reads the marker from a window that may be cross-origin (property access then throws).
 *
 * @param win - The window to inspect, optionally `undefined` when the top window is unavailable.
 * @returns `true` only when the marker is definitely set on that window.
 */
function isMarked(win: unknown): boolean {
  if (win === undefined || win === null) {
    return false;
  }

  try {
    return (win as Record<string, unknown>)[BANNER_MARKER] === true;
  } catch {
    // Cross-origin window → its properties are not readable.
    return false;
  }
}

/**
 * Sets the marker on a window that may be cross-origin (property assignment then throws).
 *
 * @param win - The window to mark, optionally `undefined` when the top window is unavailable.
 */
function mark(win: unknown): void {
  if (win === undefined || win === null) {
    return;
  }

  try {
    (win as Record<string, unknown>)[BANNER_MARKER] = true;
  } catch {
    // Cross-origin window → nothing to share, the own document marker still applies.
  }
}

/**
 * Resolves the top window of a document without throwing for cross-origin embeds.
 *
 * @param target - The window whose top window shall be resolved.
 * @returns The top window, or `undefined` when it cannot be reached.
 */
function topWindowOf(target: Window): Window | undefined {
  try {
    return target.top ?? undefined;
  } catch {
    return undefined;
  }
}

/**
 * Prints the CodBi banner, but at most ONCE per top-level page.
 *
 * @param target - The window that loads the bundle (the document's own window).
 * @param print - The printer to use, injectable for tests.
 * @param isGuardActive - Detects whether the form is protected by the guardian (anti-bot) widget.
 *   Injectable for tests; defaults to a DOM query for the injected guardian container.
 * @returns `true` when the banner has been printed by this call.
 */
export function announceCodbiBanner(
  target: Window = window,
  print: TBannerPrinter = printToConsole,
  isGuardActive: TGuardDetector = detectGuardInDocument,
): boolean {
  const top = topWindowOf(target);
  const announced = isMarked(top) || isMarked(target);

  mark(top);
  mark(target);

  if (announced) {
    return false;
  }

  // When the form is already protected (guardian active), the "Secured by Friendly Captcha"
  // notice is printed as a centered line INSIDE the same console.log call as the CodBi signature,
  // so it reads as part of the logo. When the container is injected later, the guard note is
  // deferred (see below).
  const guardActive = isGuardActive();

  if (guardActive) {
    print(BANNER_ART + GUARD_NOTE, BANNER_ART_STYLE, BANNER_NOTE_STYLE, GUARD_NOTE_STYLE);
  } else {
    print(BANNER_ART, BANNER_ART_STYLE, BANNER_NOTE_STYLE);
  }

  // For protected forms also show the security notice so a visitor can see at a glance that the
  // anti-bot protection is active on this form.
  //
  // The notice is deferred in the common case: the guardian container is injected into the form
  // markup server-side and can appear AFTER this module evaluates (the module runs before the
  // injected container is parsed). When the container is not yet present at banner time, keep
  // re-checking for a short bounded window so the notice still appears once the container shows up.
  const note = (): boolean => {
    if (!isGuardActive()) {
      return false;
    }
    print(GUARD_NOTE, GUARD_NOTE_STYLE);
    return true;
  };

  if (!guardActive && !note()) {
    // ~40 tries x 50ms = up to ~2s window for the late-injected guardian container.
    let tries = 0;
    const tick = (): void => {
      if (tries++ >= 40 || note()) {
        return;
      }
      window.setTimeout(tick, 50);
    };
    window.setTimeout(tick, 0);
  }

  return true;
}
// #endregion
