// #region Imports
// #region XDBC
import { DBC } from "xdbc/src/DBC";
import { TYPE } from "xdbc/src/DBC/TYPE";
// #endregion XDBC
import { ParameterTypes, SupportedFormelementtype } from "codbi-common";
// #endregion Imports

/**
 * Provides the {@link HTML_Button_Popup_Confirmation.functionality }.
 *
 * Intercepts the configured Formcycle button and shows a modal confirmation-dialog instead of
 * immediately triggering the button's original click. When the user confirms, the button's
 * click is re-fired; when the user aborts, nothing happens.
 *
 * @remarks
 * Initial Author: Callari, Salvatore (Callari@WaXCode.net)
 * Maintainer: Callari, Salvatore (Callari@WaXCode.net) */
// biome-ignore lint/complexity/noStaticOnlyClass: Proactive Design.
export class HTML_Button_Popup_Confirmation {
  /** The default content shown inside the dialog when none is configured. */
  public static readonly defaultContent: string = "Möchten Sie wirklich fortfahren?";
  /** The default label used for the abort-button when neither {@link abortlabel} nor {@link aborthtml} is configured. */
  public static readonly defaultAbortLabel: string = "Abbrechen";
  /** The default label used for the confirm-button when neither {@link confirmlabel} nor {@link confirmhtml} is configured. */
  public static readonly defaultConfirmLabel: string = "OK";
  /** Transition duration (in seconds) used by the dialog and its overlay. */
  public static readonly transitionSeconds: number = 0.5;
  /** z-Index of the dimmed {@link overlay}. One below the {@link dialog} so the dialog always stays on top. */
  public static readonly overlayZIndex: number = 2147483646;
  /** z-Index of the {@link dialog}. Highest available to ensure the dialog is rendered above everything else. */
  public static readonly dialogZIndex: number = 2147483647;

  /**
   * This functionality turns the tagged {@link Element } (a Formcycle **XButton** or **XButtonList**)
   * into a "confirmation-button". Instead of firing its original click-behaviour straight away a modal
   * dialog is shown asking the user to either confirm or abort.
   *
   * ### Config Parameter:
   *  - content:     The {@link string } (HTML) that is displayed inside the dialog. If omitted a default
   *                 German text is shown.
   *  - abortlabel:  The {@link string } (plain-text) shown inside the abort-button. Ignored if
   *                 "aborthtml" is configured.
   *  - aborthtml:   The {@link string } (HTML) shown inside the abort-button. Takes precedence over
   *                 "abortlabel".
   *  - abortcss:    The {@link string } (CSS) applied to the abort-button.
   *  - confirmlabel: The {@link string } (plain-text) shown inside the confirm-button. Ignored if
   *                 "confirmhtml" is configured.
   *  - confirmhtml: The {@link string } (HTML) shown inside the confirm-button. Takes precedence over
   *                 "confirmlabel".
   *  - confirmcss:  The {@link string } (CSS) applied to the confirm-button.
   *  - dialogcss:   The {@link string } (CSS) applied to the dialog element itself.
   *
   * @param toLoad    Provided by the CodBi.
   * @param toProcess Provided by the CodBi. */
  @DBC.ParamvalueProvider
  @SupportedFormelementtype(["XButton", "XButtonList"])
  @ParameterTypes({
    content: {
      type: "string",
      default: "The HTML that is displayed inside the confirmation-dialog. Default: a generic confirmation text.",
    },
    abortlabel: {
      type: "string",
      default:
        "The plain-text shown inside the abort-button. Ignored when 'aborthtml' is configured. Default: 'Abbrechen'.",
    },
    aborthtml: {
      type: "string",
      default: "The HTML shown inside the abort-button. Takes precedence over 'abortlabel'.",
    },
    abortcss: { type: "css", default: "The CSS applied to the abort-button.", cssKind: "declarations" },
    confirmlabel: {
      type: "string",
      default:
        "The plain-text shown inside the confirm-button. Ignored when 'confirmhtml' is configured. Default: 'OK'.",
    },
    confirmhtml: {
      type: "string",
      default: "The HTML shown inside the confirm-button. Takes precedence over 'confirmlabel'.",
    },
    confirmcss: { type: "css", default: "The CSS applied to the confirm-button.", cssKind: "declarations" },
    dialogcss: { type: "css", default: "The CSS applied to the dialog element itself.", cssKind: "declarations" },
  })
  public static functionality(toLoad: { [key: string]: unknown }, toProcess: Element): void {
    // #region Normalize parameters (handle array-wrapped single values).
    const readString = (key: string): string | undefined => {
      const value = toLoad[key];
      if (Array.isArray(value)) {
        return TYPE.tsCheck<string>(value[0] ?? "", "string");
      }
      if (value === undefined || value === null) {
        return undefined;
      }
      return TYPE.tsCheck<string>(value, "string");
    };

    const content = readString("content") ?? HTML_Button_Popup_Confirmation.defaultContent;
    const abortHtml = readString("aborthtml");
    const confirmHtml = readString("confirmhtml");
    const abortLabel = readString("abortlabel") ?? HTML_Button_Popup_Confirmation.defaultAbortLabel;
    const confirmLabel = readString("confirmlabel") ?? HTML_Button_Popup_Confirmation.defaultConfirmLabel;
    const abortCss = readString("abortcss") ?? "";
    const confirmCss = readString("confirmcss") ?? "";
    const dialogCss = readString("dialogcss") ?? "";
    // #endregion Normalize parameters.

    // Track whether the confirmation was accepted so that the re-fired click from the confirm-button
    // does not open the dialog a second time.
    let suppressPopup = false;

    // #region Build the overlay.
    const overlay = document.createElement("div");
    overlay.style.position = "fixed";
    overlay.style.top = "0";
    overlay.style.left = "0";
    overlay.style.width = "100%";
    overlay.style.height = "100%";
    overlay.style.backgroundColor = "rgba(0,0,0,0.4)";
    overlay.style.zIndex = String(HTML_Button_Popup_Confirmation.overlayZIndex);
    overlay.style.opacity = "0";
    overlay.style.transition = `opacity ${HTML_Button_Popup_Confirmation.transitionSeconds}s ease`;
    // #endregion Build the overlay.

    // #region Build the dialog.
    const dialog = document.createElement("div");
    dialog.innerHTML = content;
    dialog.style.position = "fixed";
    dialog.style.top = "50%";
    dialog.style.left = "50%";
    dialog.style.transform = "translate(-50%, -50%) scale(0)";
    dialog.style.zIndex = String(HTML_Button_Popup_Confirmation.dialogZIndex);
    dialog.style.opacity = "0";
    dialog.style.transition = `transform ${HTML_Button_Popup_Confirmation.transitionSeconds}s ease, opacity ${HTML_Button_Popup_Confirmation.transitionSeconds}s ease`;
    if (dialogCss) {
      dialog.style.cssText = `${dialog.style.cssText};${dialogCss}`;
    } else {
      dialog.style.backgroundColor = "#ffffff";
      dialog.style.border = "3px solid darkorange";
      dialog.style.borderRadius = "8px";
      dialog.style.padding = "1em";
      dialog.style.boxShadow = "0 0 10em red";
    }

    // #region Build the button container.
    const btnContainer = document.createElement("div");
    btnContainer.style.marginTop = "1em";
    btnContainer.style.display = "flex";
    btnContainer.style.gap = "0.5em";
    btnContainer.style.justifyContent = "flex-end";

    // #region Build the abort-button.
    const abortBtn = document.createElement("button");
    if (abortHtml) {
      abortBtn.innerHTML = abortHtml;
    } else {
      abortBtn.textContent = abortLabel;
    }
    if (abortCss) {
      abortBtn.style.cssText = abortCss;
    } else {
      abortBtn.style.background = "transparent";
      abortBtn.style.border = "none";
      abortBtn.style.cursor = "pointer";
    }
    // #endregion Build the abort-button.

    // #region Build the confirm-button.
    const confirmBtn = document.createElement("button");
    if (confirmHtml) {
      confirmBtn.innerHTML = confirmHtml;
    } else {
      confirmBtn.textContent = confirmLabel;
    }
    if (confirmCss) {
      confirmBtn.style.cssText = confirmCss;
    } else {
      confirmBtn.style.background = "transparent";
      confirmBtn.style.border = "none";
      confirmBtn.style.cursor = "pointer";
    }
    // #endregion Build the confirm-button.

    btnContainer.appendChild(abortBtn);
    btnContainer.appendChild(confirmBtn);
    dialog.appendChild(btnContainer);
    // #endregion Build the button container.
    // #endregion Build the dialog.

    // #region Show / hide helpers.
    const show = (): void => {
      overlay.style.opacity = "1";
      dialog.style.opacity = "1";
      dialog.style.transform = "translate(-50%, -50%) scale(1)";
    };

    const hide = (): void => {
      overlay.style.opacity = "0";
      dialog.style.opacity = "0";
      dialog.style.transform = "translate(-50%, -50%) scale(0)";
      window.setTimeout(() => {
        overlay.remove();
        dialog.remove();
      }, HTML_Button_Popup_Confirmation.transitionSeconds * 1000);
    };
    // #endregion Show / hide helpers.

    // #region Wire up events.
    abortBtn.addEventListener("click", (event) => {
      event.preventDefault();
      event.stopPropagation();
      hide();
    });

    confirmBtn.addEventListener("click", (event) => {
      event.preventDefault();
      event.stopPropagation();
      suppressPopup = true;
      hide();
      toProcess.dispatchEvent(new MouseEvent("click", { bubbles: true, cancelable: true }));
    });

    toProcess.addEventListener("click", (event) => {
      if (suppressPopup) {
        // Re-fired click that originates from the confirm-button: allow it to pass through.
        suppressPopup = false;
        return;
      }
      event.preventDefault();
      event.stopPropagation();
      document.body.appendChild(overlay);
      document.body.appendChild(dialog);
      show();
    });
    // #endregion Wire up events.

    // #region Cleanup when the tagged element is removed from the page.
    const observer = new MutationObserver(() => {
      if (!toProcess.isConnected) {
        overlay.remove();
        dialog.remove();
        observer.disconnect();
      }
    });
    observer.observe(document.body, { childList: true, subtree: true });
    // #endregion Cleanup when the tagged element is removed from the page.
  }
}

window.codbi.registerFunctionality(
  "HTML.Button.Popup.Confirmation",
  HTML_Button_Popup_Confirmation.functionality.bind(HTML_Button_Popup_Confirmation),
); // Initialization
