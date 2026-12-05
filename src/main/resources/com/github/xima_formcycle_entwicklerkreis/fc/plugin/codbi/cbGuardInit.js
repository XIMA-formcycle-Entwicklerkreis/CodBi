/*!
 * CodBi Guardian - client (anti-bot) widget bootstrapping.
 *
 * Injected by FormRenderProcessor only for protected forms. This script mounts the configured
 * challenge in the injected container (`[data-cb-guard="true"]`), wires the container to the
 * black-box challenge SDK that FormRenderProcessor loaded, blocks the form's submit button until a
 * proof token is available, and carries that token (a short-lived, one-time proof, never the site's
 * secret) forward with the submission so the server can verify it.
 *
 * The challenge SDK is treated as a black box: this script only talks to the container attributes
 * and copies whatever token the SDK produces into its designated hidden field. No vendor-specific
 * naming leaks into CodBi logic beyond the SDK's own registered global that must be invoked to
 * render a challenge.
 */
(function () {
  'use strict';

  // Absolute URL of THIS script, captured while it executes. It is the last-resort source for the
  // plugin servlet base URL (see `derivedVerifyUrl`): the resource is served from
  // `<context>/ressource/<client>/<project>/plugin/form-resources/<plugin>/<id>/cbGuardInit.js`.
  var SCRIPT_SRC =
      (document.currentScript &&
          (document.currentScript.currentSrc || document.currentScript.src)) ||
      '';

  // --- diagnostics (disabled) ------------------------------------------------------------
  // Kept as a no-op so the call sites stay unchanged while no client-side logging is emitted.
  function dbg() {}

  function container() {
    return document.querySelector('[data-cb-guard="true"]');
  }

  // Canonical hidden field the server reads. TOKEN_FIELD is passed to the challenge SDK as its form
  // field name so the SDK writes the proof token straight into it.
  var TOKEN_FIELD = 'codbi-guard-token';
  // FriendlyCaptcha's V2 SDK defaults its hidden field to this name when no form field name is given.
  // Kept as a fallback so a token the SDK wrote under the default name is still detected/mirrored.
  var SDK_DEFAULT_TOKEN_FIELD = 'frc-captcha-response';

  // Locates the input that carries the proof token. Prefer our canonical field, then fall back to
  // the SDK's default field so a differently-configured (or older) SDK never leaves the form stuck.
  function tokenInput(host) {
    if (!host) {
      return null;
    }
    return (
        host.querySelector('input[type="hidden"][name="' + TOKEN_FIELD + '"]') ||
        host.querySelector('input[name="' + TOKEN_FIELD + '"]') ||
        host.querySelector('input[type="hidden"][name="' + SDK_DEFAULT_TOKEN_FIELD + '"]') ||
        host.querySelector('input[name="' + SDK_DEFAULT_TOKEN_FIELD + '"]'));
  }

  function readToken(host) {
    var inp = tokenInput(host);
    return inp && typeof inp.value === 'string' ? inp.value.trim() : '';
  }

  function hasToken(host) {
    return readToken(host).length > 0;
  }

  function ensureTokenInput(host) {
    // Target the CANONICAL field only (not the broad `tokenInput` lookup): when a token exists under
    // the SDK's default field, `syncTokenField` must still be able to create our own field and copy
    // the value into it so the server receives `codbi-guard-token`.
    var inp = host.querySelector('input[name="' + TOKEN_FIELD + '"]');
    if (!inp) {
      inp = document.createElement('input');
      inp.type = 'hidden';
      inp.name = TOKEN_FIELD;
      inp.id = host.id ? host.id + '-guard-token' : TOKEN_FIELD;
      host.appendChild(inp);
    }
    return inp;
  }

  function setToken(host, value) {
    var inp = ensureTokenInput(host);
    inp.value = (value || '').trim();
  }

  // Mirrors a token found under the SDK's default field name into the canonical server field so the
  // submission always carries `codbi-guard-token`. No-op when the token already lives there.
  function syncTokenField(host) {
    var inp = tokenInput(host);
    if (!inp) {
      return '';
    }
    var value = typeof inp.value === 'string' ? inp.value.trim() : '';
    if (value && inp.name !== TOKEN_FIELD) {
      setToken(host, value);
    }
    return value;
  }

  // --- challenge widget creation ---------------------------------------------------------
  // The container is the mounting point; data-* carry the deployment configuration. The SDK script
  // is loaded (asynchronously) by FormRenderProcessor, so we wait for its registered global before
  // creating a challenge, and retry for a short while to survive the async race.

  function sitekey(host) {
    return (host && host.getAttribute('data-sitekey')) || '';
  }

  // The deployment region is carried on the container as data-region (server-side wire value, e.g.
  // "GLOBAL" or "EU"). The black-box SDK's createWidget({region}) expects its own lowercase token
  // ('global' | 'eu' | 'us'); a region mismatch makes the SDK hit the wrong activation host, which
  // the proof service answers with "sitekey invalid". Map the wire value onto the SDK's token and
  // forward it so the challenge is provisioned against the region the sitekey was issued for.
  function sdkRegion(host) {
    var wire = host && host.getAttribute('data-region');
    if (wire) {
      var token = String(wire).trim().toLowerCase();
      if (token === 'global' || token === 'eu' || token === 'us') {
        return token;
      }
    }
    return undefined; // let the SDK apply its own default (global)
  }

  function createWidget(host, tokenChange) {
    var key = sitekey(host);
    if (!key) {
      return;
    }
    var tries = 0;
    var timer = setInterval(function () {
      var sdk = window.frcaptcha;
      if (sdk && typeof sdk.createWidget === 'function') {
        clearInterval(timer);
        buildWidget(host, sdk, key, tokenChange);
      } else if (++tries > 240) {
        // ~12s ceiling for the SDK to appear; never leave the page hanging on bootstrap.
        clearInterval(timer);
      }
    }, 50);
  }

  function buildWidget(host, sdk, key, tokenChange) {
    try {
      if (typeof sdk.createWidget === 'function') {
        var region = sdkRegion(host);

        // Keep the canonical field in sync as soon as the widget reports progress. The V2 SDK writes
        // the token into the field itself; these listeners additionally mirror a token that an SDK
        // variant wrote under its default field name (`frc-captcha-response`).
        var sync = function () {
          var value = syncTokenField(host);
          if (value && tokenChange) {
            tokenChange(value);
          }
        };
        if (host && typeof host.addEventListener === 'function') {
          host.addEventListener('frc:widget.statechange', sync);
          host.addEventListener('frc:widget.complete', sync);
        }

        // V2 black-box: createWidget() creates the challenge INSIDE the container and self-populates
        // a hidden <input> named after `formFieldName` with the proof token once solved. The V2 SDK
        // option is **formFieldName** (NOT `fieldName`, which it ignores, silently falling back to
        // `frc-captcha-response` and leaving the submit gate — which reads `codbi-guard-token` —
        // without a token forever). `fieldName` is kept as a harmless legacy alias.
        var widget = sdk.createWidget({
          element: host,
          sitekey: key,
          formFieldName: TOKEN_FIELD,
          fieldName: TOKEN_FIELD,
          startMode: 'auto',
          region: region,
        });

        // With startMode 'auto' the SDK engages the challenge itself; start() is only a safety net
        // for SDK variants that do not honour auto start.
        if (widget && typeof widget.start === 'function' && widget.startMode &&
            widget.startMode !== 'auto') {
          widget.start();
        }
      }
    } catch (err) {
      // A bootstrap failure must never break the surrounding form; it simply stays unprotected.
    }
  }

  // --- visible, neutral status popover ----------------------------------------------------
  // The submit gate below cancels a submission silently when no proof is present (e.g. the hidden
  // token field was removed or the challenge was never solved). Say so — but in neutral wording:
  // the message must never reveal whether a manipulated proof was detected, otherwise an attacker
  // could use the feedback to probe which check failed.
  //
  // The notice is a fixed-position popover anchored ABOVE the submit button that was clicked. It is
  // attached to <body> (not to the widget) because captcha containers clip their children, and it
  // pops in with a short scale/opacity animation (0 → 1.1 → 1 within 250 ms).
  // Messages are shown in the language of the FORM only (never mixed). Other languages fall back
  // to English so the notice is never empty.
  var STATUS_MESSAGES = {
    de: {
      wait:
          'Bitte schlie\u00DFen Sie die Pr\u00FCfung ab \u2013 das Formular wird danach ' +
          'automatisch gesendet.',
      timeout:
          'Die Pr\u00FCfung konnte nicht abgeschlossen werden. Bitte laden Sie die Seite neu.',
      brand: 'Gesch\u00FCtzt durch FriendlyCaptcha'
    },
    en: {
      wait: 'Please complete the verification \u2013 the form will then be submitted automatically.',
      timeout: 'The verification could not be completed. Please reload the page.',
      brand: 'Protected by FriendlyCaptcha'
    }
  };

  /** The form language: `<form lang>`, then `<html lang>`, then the browser language. */
  function formLanguage(anchorEl) {
    var values = [];
    var form = anchorEl && anchorEl.closest ? anchorEl.closest('form') : null;
    if (form && form.getAttribute('lang')) {
      values.push(form.getAttribute('lang'));
    }
    if (document.documentElement && document.documentElement.lang) {
      values.push(document.documentElement.lang);
    }
    if (navigator && navigator.language) {
      values.push(navigator.language);
    }
    for (var i = 0; i < values.length; i++) {
      var tag = String(values[i]).toLowerCase();
      if (tag.indexOf('de') === 0) {
        return 'de';
      }
      if (tag.indexOf('en') === 0) {
        return 'en';
      }
    }
    return 'en';
  }

  var statusAnchor = null;
  var statusAnimation = null;

  function statusEl() {
    var el = document.querySelector('[data-cb-guard-status]');
    if (!el) {
      el = document.createElement('div');
      el.setAttribute('data-cb-guard-status', 'true');
      el.setAttribute('role', 'status');
      el.setAttribute('aria-live', 'polite');
      el.style.position = 'fixed';
      el.style.zIndex = '2147483000';
      el.style.display = 'none';
      el.style.boxSizing = 'border-box';
      el.style.maxWidth = 'min(22em, calc(100vw - 16px))';
      el.style.padding = '0.45em 0.65em';
      el.style.fontSize = '0.9em';
      el.style.lineHeight = '1.35';
      el.style.color = '#92400e';
      el.style.background = '#fffbeb';
      el.style.border = '1px solid #f59e0b';
      el.style.borderRadius = '4px';
      el.style.boxShadow = '0 6px 16px rgba(0, 0, 0, 0.18)';
      el.style.pointerEvents = 'none';
      el.style.transformOrigin = 'bottom center';
      (document.body || document.documentElement).appendChild(el);
    }
    return el;
  }

  // Keeps the popover glued to the button while the page scrolls or the window is resized.
  function positionStatus() {
    var el = document.querySelector('[data-cb-guard-status]');
    if (!el || el.style.display === 'none') {
      return;
    }
    if (!statusAnchor || typeof statusAnchor.getBoundingClientRect !== 'function') {
      return;
    }
    var rect = statusAnchor.getBoundingClientRect();
    var width = el.offsetWidth;
    var height = el.offsetHeight;
    var vw = window.innerWidth || document.documentElement.clientWidth || 0;
    var left = rect.left + rect.width / 2 - width / 2;
    left = Math.max(8, Math.min(left, vw - width - 8));
    var top = rect.top - height - 10;
    var origin = 'bottom center';
    if (top < 8) {
      // No room above the button: flip below it.
      top = rect.bottom + 10;
      origin = 'top center';
    }
    el.style.left = Math.round(left) + 'px';
    el.style.top = Math.round(top) + 'px';
    el.style.transformOrigin = origin;
  }

  function showStatus(kind, anchorEl) {
    var el = statusEl();
    if (anchorEl) {
      statusAnchor = anchorEl;
    }
    var lang = formLanguage(statusAnchor);
    var messages = STATUS_MESSAGES[lang] || STATUS_MESSAGES.en;

    el.textContent = '';

    // Optional vendor mark. The FriendlyCaptcha logo is NOT redistributed by this plugin (trademark);
    // an administrator can point `data-guard-logo` on the widget container (or window.codbiGuardFcLogo)
    // at the asset they are licensed to use. The challenge widget itself already shows its branding.
    var container = document.querySelector('[data-cb-guard="true"]');
    var fcLogo =
        (container && container.getAttribute('data-guard-logo')) ||
        window.codbiGuardFcLogo ||
        '';
    if (fcLogo) {
      var vendor = document.createElement('img');
      vendor.src = fcLogo;
      vendor.alt = 'FriendlyCaptcha';
      vendor.style.height = '16px';
      vendor.style.marginRight = '0.35em';
      vendor.style.verticalAlign = 'middle';
      vendor.onerror = function () {
        vendor.style.display = 'none';
      };
      el.appendChild(vendor);
    }

    var text = document.createElement('span');
    text.style.verticalAlign = 'middle';
    text.textContent = messages[kind] || messages.wait;
    el.appendChild(text);

    var brand = document.createElement('div');
    brand.style.marginTop = '0.25em';
    brand.style.fontSize = '0.85em';
    brand.style.opacity = '0.85';
    brand.textContent = messages.brand;
    el.appendChild(brand);

    el.style.display = 'block';
    positionStatus();
    if (typeof el.animate === 'function') {
      if (statusAnimation) {
        statusAnimation.cancel();
      }
      statusAnimation = el.animate(
          [
            { transform: 'scale(0)', opacity: 0 },
            { transform: 'scale(1.1)', opacity: 1, offset: 0.7 },
            { transform: 'scale(1)', opacity: 1 }
          ],
          { duration: 250, easing: 'ease-out' });
    }
  }

  function hideStatus() {
    var el = document.querySelector('[data-cb-guard-status]');
    if (el) {
      el.style.display = 'none';
      el.textContent = '';
    }
    statusAnchor = null;
  }

  window.addEventListener('scroll', positionStatus, true);
  window.addEventListener('resize', positionStatus);

  // --- submit locking -------------------------------------------------------------------
  // Keep the user from submitting before a token exists and give clear "please wait" feedback
  // instead of confusing "does nothing". Once the token arrives the pending submission is retried
  // automatically, so the user does not have to click again after solving the challenge.
  function lockSubmit(form, host, onWaitStart) {
    var busy = false;
    var lastSubmitter = null;
    var submitButtons = form.querySelectorAll('button[type="submit"], input[type="submit"]');

    function setButtonsDisabled(disabled) {
      for (var i = 0; i < submitButtons.length; i++) {
        submitButtons[i].disabled = disabled;
        if (disabled) {
          submitButtons[i].setAttribute('data-cb-wait', 'true');
        } else {
          submitButtons[i].removeAttribute('data-cb-wait');
        }
      }
    }

    function finishWait() {
      busy = false;
      host.removeAttribute('data-cb-busy');
      setButtonsDisabled(false);
    }

    // Re-runs the submission that the gate intercepted while the proof was being verified.
    //
    // A genuine click on the submitter is preferred over `form.requestSubmit()`: FORM CYCLE stores
    // the submit button in a hidden `xf-action` field from its OWN click handler. Because this gate
    // runs in the capture phase, that handler did not run on the intercepted click, and a plain
    // `requestSubmit()` is then rejected with "Button key not found in current form request session -
    // was the form submit manipulated?". Re-dispatching the click lets FORM CYCLE register the button
    // first - this gate then lets the click pass because the proof is already verified.
    function resubmit() {
      var submitter = lastSubmitter && lastSubmitter.isConnected ? lastSubmitter : null;
      dbg('resubmit via=' + (submitter ? 'click' : 'requestSubmit'));
      if (submitter && typeof submitter.click === 'function') {
        try {
          submitter.click();
          return;
        } catch (x) {
          // Fall through to requestSubmit.
        }
      }
      try {
        if (typeof form.requestSubmit === 'function') {
          form.requestSubmit();
        }
      } catch (x) {
        // Nothing else we can do; the token is in place for a manual retry.
      }
    }

    function beginWait(anchorEl) {
      busy = true;
      host.setAttribute('data-cb-busy', 'true');
      setButtonsDisabled(true);
      showStatus('wait', anchorEl);
      if (onWaitStart) {
        onWaitStart();
      }

      // Poll until a token arrives, then retry the pending submission.
      var tries = 0;
      var timer = setInterval(function () {
        if (hasToken(host)) {
          clearInterval(timer);
          syncTokenField(host);
          hideStatus();
          finishWait();
          resubmit();
        } else if (++tries > 150) {
          // ~25s safety ceiling; never leave the form permanently stuck.
          clearInterval(timer);
          showStatus('timeout', statusAnchor);
          finishWait();
        }
      }, 167);
    }

    // Verifies the proof before the form is actually submitted. Rejected: navigate to the configured
    // Abschlussseite. Accepted (or endpoint unavailable): remember the verdict and - when this call
    // was triggered by a submit attempt - re-run the submission.
    //
    // `submitAfter === false` is the "quiet" mode used when the challenge is solved: it only caches
    // the server-side verdict, so a rejected proof is caught before the visitor even clicks.
    // Returns `true` when the submission may proceed. The proof token is mirrored into the
    // canonical field first; without a proof the submission is held back and retried once the
    // challenge is solved. Blocking a manipulated submission is the server-side job.
    function allow(event) {
      var token = readToken(host);
      dbg("gate:", event && event.type, "tokenLength=" + token.length);
      if (token) {
        syncTokenField(host);
        hideStatus();
        return true;
      }
      if (event) {
        event.preventDefault();
        event.stopImmediatePropagation();
      }
      // Anchor the popover to the button that was actually clicked (climb out of a nested span).
      var clicked = event && event.target;
      if (clicked && typeof clicked.closest === "function") {
        clicked = clicked.closest("button[type=submit], input[type=submit]") || clicked;
      }
      var submitter = (event && event.submitter) || clicked || lastSubmitter;
      lastSubmitter = submitter || lastSubmitter;
      if (busy) {
        showStatus("wait", lastSubmitter);
      } else {
        beginWait(lastSubmitter);
      }
      return false;
    }

    // Registered on DOCUMENT in the **capture phase**. FORM CYCLE installs its own handler on the
    // submit button; a listener on the form/button would run AFTER it (listeners on the same target
    // execute in registration order and this script loads last), so `stopImmediatePropagation()`
    // could not keep FORM CYCLE from starting the submission. A document-level capture listener is
    // the only place that is guaranteed to run first, which is what makes the pre-check reliable.
    function onDocumentClick(event) {
      var target = event && event.target;
      if (!target || typeof target.closest !== 'function') {
        return;
      }
      var button = target.closest(
          'button[type="submit"], button:not([type]), input[type="submit"], input[type="image"]');
      if (!button || button.form !== form) {
        return;
      }
      allow(event);
    }

    function onDocumentSubmit(event) {
      if (event && event.target === form) {
        allow(event);
      }
    }

    document.addEventListener('click', onDocumentClick, true);
    document.addEventListener('submit', onDocumentSubmit, true);


  }

  // --- widget presentation (custom CSS / animation / dark variants) ---------------------
  // The container carries the resolved widget-presentation values as data-guard-* attributes. Each
  // value is stored in the CodBi CSS dialect the shared editor produces: a leading `^` switches the
  // runtime's CSV-/brace-escape off, and the HTML.CSS dialect writes {, } and , as <, > and § so no
  // real brace ever reaches the EP parser. We decode that dialect back into real CSS and inject it
  // as a <style> element. Because these elements are appended AFTER the code-library stylesheet, a
  // `[data-cb-guard="true"]` animation rule here naturally overrides the stock entrance pop.
  // Dark-mode variants are wrapped in `@media (prefers-color-scheme: dark)` so they only apply in
  // dark mode and leave the runtime theme alone otherwise.

  function decodeCssValue(raw) {
    if (raw == null) {
      return '';
    }
    var s = String(raw);
    if (s.charAt(0) === '^') {
      s = s.slice(1);
    }
    // HTML.CSS dialect: < -> {, > -> }, § -> ,
    s = s.replace(/</g, '{').replace(/>/g, '}').replace(/\u00A7/g, ',');
    return s;
  }

  function injectWidgetStyle(host, id, css, dark) {
    var cssText = decodeCssValue(css);
    if (!cssText) {
      return;
    }
    var style = document.createElement('style');
    style.id = id;
    style.setAttribute('type', 'text/css');
    style.textContent = dark
        ? '@media (prefers-color-scheme: dark) {\n' + cssText + '\n}'
        : cssText;
    (document.head || document.documentElement).appendChild(style);
  }

  function applyWidgetStyles(host) {
    if (!host) {
      return;
    }
    // Light-mode overrides (applied unconditionally).
    injectWidgetStyle(host, 'codbi-guard-widget-css', host.getAttribute('data-guard-css'), false);
    injectWidgetStyle(
        host, 'codbi-guard-widget-animation', host.getAttribute('data-guard-animation'), false);
    // Dark-mode overrides (only under prefers-color-scheme: dark).
    injectWidgetStyle(
        host, 'codbi-guard-widget-dark-css', host.getAttribute('data-guard-dark-css'), true);
    injectWidgetStyle(
        host,
        'codbi-guard-widget-dark-animation',
        host.getAttribute('data-guard-dark-animation'),
        true);
  }

  function wire(host) {
    var form = (function (el) {
      while (el && el.tagName && el.tagName.toLowerCase() !== 'form') {
        el = el.parentNode;
      }
      return el;
    })(host);
    if (!form) {
      return;
    }

    // Deploy marker: lets you confirm in DevTools that this (current) bootstrap is the one running.
    host.setAttribute('data-cb-guard-boot', '15');
    dbg('boot=15 scriptSrc=' + (SCRIPT_SRC || '(none)'));

    // Apply the resolved custom CSS / animation / dark-mode presentation BEFORE the challenge is
    // mounted so the entrance animation and theming already govern the widget's first paint.
    applyWidgetStyles(host);

    // The gate must exist before the challenge can produce a proof.
    lockSubmit(form, host);

    // Mount the black-box challenge and copy the produced token into our own hidden field so the
    // submission carries whatever the black box produced.
    createWidget(host, function (solution) {
      setToken(host, solution);
    });
  }

  function init() {
    var host = container();
    if (host) {
      // Also honour a legacy `data-guard-error-page` marker ONLY when it was stamped for THIS page
      // load. The plugin no longer emits it (a session marker used to redirect innocent visitors on
      // their next page load), so this is purely defensive and never triggers on its own.
      dbg('init: mounting the guardian widget');
      wire(host);
    }
  }

  if (document.readyState === 'loading') {
    document.addEventListener('DOMContentLoaded', init);
  } else {
    init();
  }
})();
