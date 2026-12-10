package com.github.xima_formcycle_entwicklerkreis.fc.plugin.codbi.logic.guard

import com.github.xima_formcycle_entwicklerkreis.fc.plugin.codbi.localize
import de.xima.fc.interfaces.plugin.param.servlet.IPluginServletActionParams
import de.xima.fc.interfaces.plugin.retval.servlet.IPluginServletActionRetVal
import de.xima.fc.mdl.fdv.EResponseType
import de.xima.fc.mdl.response.ServletResponse
import de.xima.fc.plugin.interfaces.servlet.IPluginServletAction
import de.xima.fc.plugin.models.retval.servlet.PluginServletActionRetVal
import java.nio.charset.StandardCharsets
import java.time.LocalDateTime
import java.util.Locale

/**
 * Serves the **Guardian → Friendly Captcha** configuration form in the mandant's backend navigation.
 *
 * The menu leaf opens the protected portal page `protected/guardian-config.xhtml`, which renders
 * inside the backend frame and embeds this servlet in an iframe (`embed=1`). The servlet therefore
 * renders two variants: a full standalone page (direct/bookmarked access) and a chromeless variant
 * for the frame.
 *
 * The page edits the per-mandant [CodbiGuardianSettings] row:
 *
 * 1. **Module switch** — whether Friendly Captcha is active at all.
 * 2. **Scope dropdown** — all forms, only forms made public, or only forms not made public. This
 *    replaces the deployment-wide plugin property, which survives only as a fallback for deployments
 *    that have no settings row yet.
 * 3. **Foldable e-mail alert section** — collapsed by default; contains the alert switch and the
 *    threshold/window/recipient/subject/body fields (TinyMCE).
 * 4. **Protection dashboard** — aggregate counters read once per render from
 *    [CodbiGuardianFailure]; read-only, therefore never disabled by the module switch.
 *
 * Endpoints (all reachable as `plugin?name=CodBi_GuardianConfig`):
 * - default / `GET` → renders the HTML form, prefilled from the stored row;
 * - `action=save` (`POST`) → upserts the row for the resolved mandant, then redirects back (PRG);
 * - `action=diag` → troubleshooting JSON.
 *
 * @since 1.2.0
 */
class GuardianConfigServletAction : IPluginServletAction {

  override fun getName(): String = SERVLET_ACTION_NAME

  override fun execute(params: IPluginServletActionParams): IPluginServletActionRetVal {
    val locale = runCatching { params.locale }.getOrNull() ?: Locale.ENGLISH
    val action = params.requestParameters["action"]?.firstOrNull()?.trim()?.lowercase().orEmpty()
    val embedded = isEmbedded(params)
    return try {
      when (action) {
        "",
        "show" -> renderPage(params, locale, saved = action == "", embedded = embedded)
        "save" -> {
          save(params)
          redirectPage(params, embedded)
        }
        "diag" -> diagResponse()
        else -> htmlResponse(
            "<!doctype html><html lang=\"en\"><head><meta charset=\"utf-8\">" +
                "<title>Unknown action</title></head><body><h1>Unknown action '$action'</h1>" +
                "</body></html>")
      }
    } catch (x: Exception) {
      htmlResponse(
          "<!doctype html><html><head><meta charset=\"utf-8\"><title>" +
              headline("codbi.config.error.title", locale) +
              "</title></head><body><h1>" + escapeHtml(localize("codbi.config.error.title", locale)) +
              "</h1><p>" + escapeHtml(x.message ?: x.javaClass.simpleName) + "</p></body></html>")
    }
  }

  // ---------------------------------------------------------------------------------------------
  // Persistence
  // ---------------------------------------------------------------------------------------------

  /** Creates-or-updates the settings row for the resolved mandant. */
  private fun save(params: IPluginServletActionParams) {
    val mandantId = resolveMandantId(params)
    val row = GuardianSettingsStore.load(mandantId).settings
    val requestParams = params.requestParameters
    fun param(name: String): String? = requestParams[name]?.firstOrNull()
    fun posted(name: String): Boolean = requestParams.containsKey(name)

    // Only overwrite values the page actually posted: the honeypot page shares this row and does not
    // render the captcha/alert fields. A browser never submits an UNCHECKED checkbox, so "parameter
    // absent" alone cannot mean "off" — the hidden `captchaSection` marker proves this page rendered
    // these fields, which is what makes unchecking + save actually disable the module.
    val captchaSectionPosted =
        posted("captchaSection") || posted("captchaEnabled") || posted("alertEnabled")
    if (captchaSectionPosted) {
      row.captchaEnabled = param("captchaEnabled") == "on"
      // "Do not secure forms on master server" — an unchecked box must persist as OFF, hence the
      // section marker check above.
      row.captchaSkipMaster = param("captchaSkipMaster") == "on"
    }
    param("captchaScope")?.trim()?.takeIf { it.isNotBlank() }?.let { row.captchaScope = it }
    // Credentials: an empty posted value clears the override, so the system row / plugin property
    // applies again (per-field inheritance).
    param("captchaSitekey")?.let { row.captchaSitekey = it.trim() }
    param("captchaSecret")?.let { row.captchaSecret = it.trim() }
    param("captchaCorner")?.trim()?.takeIf { it.isNotBlank() }?.let { row.captchaCorner = it }
    // The four style overrides arrive from the hidden inputs the CSS editor writes into. They are
    // stored verbatim (CodBi CSS dialect) because `cbGuardInit.js` decodes them at render time.
    param("captchaWidgetCss")?.let { row.captchaWidgetCss = it.trim() }
    param("captchaWidgetAnimation")?.let { row.captchaWidgetAnimation = it.trim() }
    param("captchaWidgetDarkCss")?.let { row.captchaWidgetDarkCss = it.trim() }
    param("captchaWidgetDarkAnimation")?.let { row.captchaWidgetDarkAnimation = it.trim() }
    if (captchaSectionPosted) {
      row.alertEnabled = param("alertEnabled") == "on"
    }
    param("alertThreshold")?.trim()?.toIntOrNull()?.let { row.alertThreshold = it }
    param("alertWindowMinutes")?.trim()?.toIntOrNull()?.let { row.alertWindowMinutes = it }
    param("alertTo")?.trim()?.let { row.alertTo = it }
    param("alertFrom")?.trim()?.let { row.alertFrom = it }
    param("alertSubject")?.trim()?.let { row.alertSubject = it }
    param("alertBody")?.let { row.alertBody = it }

    GuardianSettingsStore.persist(row)
    // Drop the short-lived DB read cache so the change is visible on the next form render.
    GuardianSettingsDbFallback.invalidate(row.mandantId)
  }

  // ---------------------------------------------------------------------------------------------
  // Mandant resolution
  // ---------------------------------------------------------------------------------------------

  /**
   * Resolves the request's mandant id. `getPluginClient()` is often null on GET requests, so it is
   * additionally resolved by `getClientId()` and, as a last resort, via reflection from the
   * benutzer.
   */
  private fun resolveMandantId(params: IPluginServletActionParams): Long {
    // 1) Direct accessor.
    val direct = runCatching { params.pluginClient }.getOrNull()
    val directId =
        direct?.let { m -> runCatching { m.javaClass.getMethod("getId").invoke(m) as? Number }?.getOrNull()?.toLong() }
    if (directId != null && directId > 0L) {
      return directId
    }
    // 2) By client id.
    val clientId = runCatching { params.clientId }.getOrNull()
    if (clientId != null && clientId > 0L) {
      return clientId
    }
    // 3) Reflective fallback from the benutzer.
    val benutzerMandant = runCatching {
      val benutzer = params.benutzer
      val m = benutzer.javaClass.getMethod("getMandant").invoke(benutzer)
      m.javaClass.getMethod("getId").invoke(m) as? Number
    }.getOrNull()?.toLong()
    if (benutzerMandant != null && benutzerMandant > 0L) {
      return benutzerMandant
    }
    // 4) Reflective fallback from the params object directly.
    val paramsMandant = runCatching {
      params.javaClass.getMethod("getMandant")
          .let { it.invoke(params) }
          ?.let { m -> m.javaClass.getMethod("getId").invoke(m) as? Number }
    }.getOrNull()?.toLong()
    if (paramsMandant != null && paramsMandant > 0L) {
      return paramsMandant
    }
    return 0L
  }

  // ---------------------------------------------------------------------------------------------
  // HTML rendering
  // ---------------------------------------------------------------------------------------------

  private fun renderPage(
      params: IPluginServletActionParams,
      locale: Locale,
      saved: Boolean,
      embedded: Boolean
  ): IPluginServletActionRetVal {
    val mandantId = resolveMandantId(params)
    val loaded = GuardianSettingsStore.load(mandantId)
    val settings = loaded.settings
    val captchaOff = !settings.captchaEnabled
    val mailOff = captchaOff || !settings.alertEnabled
    val scopeDisabled = if (captchaOff) " disabled" else ""
    val mailDisabled = if (mailOff) " disabled" else ""
    val mailReadonly = if (mailOff) " readonly" else ""
    val scopeKey = GuardianSettingsStore.scopeKey(mandantId, loaded.inheritedFromSystem)
    val dashboard = GuardianDashboard.load()
    val contextPath = runCatching { params.contextPath }.getOrNull().orEmpty()
    val pluginBase = "$contextPath/plugin?name=Resource&Path="
    val tinymceBase =
        pluginBase + urlEncode("/com/github/xima_formcycle_entwicklerkreis/fc/plugin/codbi/tinymce")
    val logoUrl =
        pluginBase +
            urlEncode("/com/github/xima_formcycle_entwicklerkreis/fc/plugin/codbi/Symbol_CodBi.svg")
    // Standalone build of the shared CodBi CSS editor (`window.CodBiCssEditor`), produced by the
    // designer package's esbuild run (`codbi-css-editor.js`) and served by the plugin Resource
    // servlet. Loaded lazily on the first launcher click.
    val cssEditorUrl =
        pluginBase +
            urlEncode("/com/github/xima_formcycle_entwicklerkreis/fc/plugin/codbi/codbi-css-editor.js")

    val captchaChecked = if (settings.captchaEnabled) " checked" else ""
    val alertChecked = if (settings.alertEnabled) " checked" else ""
    val mailStateText =
        localize(
            if (settings.alertEnabled) "codbi.config.mailSection.on"
            else "codbi.config.mailSection.off",
            locale)
    val savedFlash = if (saved) {
      "<div class=\"codbi-config-flash\">${escapeHtml(localize("codbi.config.saved", locale))}</div>\n"
    } else {
      ""
    }
    val configClass = if (embedded) "codbi-config codbi-config--embedded" else "codbi-config"

    val html = buildString {
      append("<!doctype html>")
      append("<html lang=\"").append(locale.language).append("\">")
      append("<head>")
      append("<meta charset=\"utf-8\">")
      append("<meta name=\"viewport\" content=\"width=device-width, initial-scale=1\">")
      append("<title>").append(escapeHtml(localize("codbi.config.title", locale))).append("</title>")
      append("<style>")
      append(".codbi-config { max-width: 860px; margin: 24px auto; font: 14px/1.5 system-ui,-apple-system,'Segoe UI',sans-serif; color:#1f2933; padding:0 16px; }")
      // Embedded inside the backend portal frame: no centered column/margins and no own page chrome.
      append(".codbi-config--embedded { max-width: none; margin: 0; padding: 12px 16px 24px; }")
      append(".codbi-config h1 { font-size: 22px; margin: 8px 0 4px; }")
      append(".codbi-config .sub { color:#616e7c; margin-bottom: 24px; }")
      append(".codbi-config .flash { background:#d1fae5; border:1px solid #34d399; color:#065f46; padding:10px 14px; border-radius:6px; margin-bottom:16px; }")
      // Brand row: title (scope hint 1em below it) on the left, CodBi logo on the right.
      append(".codbi-config .brand { display:flex; align-items:center; justify-content:space-between; gap:16px; margin:0; position:sticky; top:0; z-index:10; background:#fff; padding:8px 0; }")
      append(".codbi-config .brand::after { content:\"\"; position:absolute; left:0; right:0; bottom:-18px; height:18px; background:linear-gradient(to bottom, #fff 0%, rgba(255,255,255,0) 100%); pointer-events:none; }")
      append(".codbi-config .brand-text { min-width:0; }")
      append(".codbi-config .brand-title { display:block; font-size:30px; font-weight:600; color:#1f2933; line-height:1.2; animation:codbiHeaderIn 1s ease-out both; }")
      append(".codbi-config .brand img { display:block; width:140px; height:auto; flex:0 0 auto; animation:codbiLogoIn .5s ease-out both; }")
      // Scope hint sits exactly 1em below the header text, independent of the logo height.
      append(".codbi-config .scope { color:#616e7c; margin:1em 0 0; }")
      // Entrance animations: staggered rows, each .5s long and .25s after the previous one.
      append(".codbi-config .anim-row { opacity:0; animation:codbiRise .5s ease-out forwards; animation-delay:calc(var(--i, 0) * .25s); }")
      append("@keyframes codbiHeaderIn { from { opacity:0; transform:translateX(-24px); } to { opacity:1; transform:translateX(0); } }")
      append("@keyframes codbiLogoIn { from { opacity:0; transform:scale(1.1); } to { opacity:1; transform:scale(1); } }")
      append("@keyframes codbiRise { from { opacity:0; transform:translateY(14px); } to { opacity:1; transform:translateY(0); } }")
      append("@media (prefers-reduced-motion: reduce) { .codbi-config .anim-row, .codbi-config .brand-title, .codbi-config .brand img { animation:none; opacity:1; transform:none; } }")
      append(".codbi-config label { display:block; font-weight:600; margin:18px 0 6px; }")
      append(".codbi-config .req { color:darkorange; }")
      append(".codbi-config .check label { display:inline; margin:0; }")
      // All editable fields use a dark-orange border (incl. the TinyMCE wrapper).
      append(".codbi-config input[type=text], .codbi-config input[type=number], .codbi-config textarea, .codbi-config select { width:100%; box-sizing:border-box; padding:8px 10px; border:2px solid darkorange; border-radius:6px; font:inherit; }")
      append(".codbi-config input[type=text]:focus, .codbi-config input[type=number]:focus, .codbi-config textarea:focus, .codbi-config select:focus { border-color:#ff8c00; outline:2px solid rgba(255,140,0,.25); outline-offset:0; }")
      append(".codbi-config input[type=checkbox] { appearance:none; -webkit-appearance:none; width:18px; height:18px; margin:0 6px 0 0; border:2px solid darkorange; border-radius:4px; background:#fff; vertical-align:middle; cursor:pointer; }")
      append(".codbi-config input[type=checkbox]:checked { background:darkorange; box-shadow:inset 0 0 0 3px #fff; }")
      append(".codbi-config input:disabled, .codbi-config textarea:disabled, .codbi-config select:disabled { background:#f5f7fa; color:#9aa5b1; cursor:not-allowed; }")
      append(".codbi-config textarea[readonly] { background:#f5f7fa; color:#9aa5b1; cursor:not-allowed; }")
      append(".codbi-config .tox-tinymce { border:2px solid darkorange !important; border-radius:6px; }")
      // Hard lock while mail alerting is off: no clicks/focus and reduced opacity.
      append(".codbi-config .tox-tinymce.codbi-editor-locked { opacity:.65; }")
      append(".codbi-config .tox-tinymce.codbi-editor-locked, .codbi-config .tox-tinymce.codbi-editor-locked .tox-edit-area__iframe { pointer-events:none; }")
      append(".codbi-config .row { display:flex; gap:24px; }")
      append(".codbi-config .row > div { flex:1; }")
      // Two related dropdowns ("apply to" + "widget position") share one row.
      append(".codbi-config .pair-row { display:flex; flex-wrap:wrap; gap:24px; }")
      append(".codbi-config .pair-cell { flex:1 1 240px; min-width:200px; }")
      // The four widget style overrides share one row; each cell holds a launcher button that opens
      // the CSS editor (same affordance as the form designer's CodBi panel).
      append(".codbi-config .widget-row { display:flex; flex-wrap:wrap; gap:12px; margin-top:6px; }")
      append(".codbi-config .widget-cell { flex:1 1 180px; min-width:160px; }")
      append(".codbi-config .widget-cell label { margin:6px 0 6px; font-size:12px; color:#52606d; text-align:center; }")
      append(".codbi-config button.css-edit { display:inline-flex; align-items:center; justify-content:center; width:100%; padding:5px 12px; border:1px solid darkorange; border-radius:999px; background:transparent; color:#925400; font-size:12px; font-weight:600; cursor:pointer; box-shadow:0 0 .25em rgba(0,0,0,.25); transition:background-color .15s ease, color .15s ease; }")
      append(".codbi-config button.css-edit:hover:not(:disabled) { background:rgba(255,140,0,.18); color:#7a4600; }")
      append(".codbi-config button.css-edit:focus-visible { outline:2px solid #ff8c00; outline-offset:2px; }")
      append(".codbi-config button.css-edit:disabled { border-color:#d9e2ec; color:#9aa5b1; box-shadow:none; cursor:not-allowed; }")
      // CSS editor overlay (opened by the launcher buttons above).
      append(".codbi-css-modal { position:fixed; inset:0; z-index:100000; display:none; align-items:center; justify-content:center; background:rgba(31,41,51,.45); padding:24px; }")
      append(".codbi-css-modal.open { display:flex; }")
      append(".codbi-css-modal__dialog { width:min(860px,100%); max-height:100%; display:flex; flex-direction:column; background:#fff; border:2px solid darkorange; border-radius:10px; box-shadow:0 18px 50px rgba(16,24,40,.35); font:13px/1.45 system-ui,-apple-system,'Segoe UI',sans-serif; }")
      append(".codbi-css-modal__head { padding:14px 18px 8px; border-bottom:1px solid #eef2f6; }")
      append(".codbi-css-modal__head h3 { margin:0; font-size:15px; }")
      append(".codbi-css-modal__head p { margin:6px 0 0; font-size:12px; color:#7b8794; }")
      append(".codbi-css-modal__body { padding:12px 18px; overflow:auto; }")
      append(".codbi-css-modal__body textarea { width:100%; min-height:280px; box-sizing:border-box; padding:10px 12px; border:2px solid darkorange; border-radius:6px; font:12px/1.5 ui-monospace,Consolas,monospace; resize:vertical; }")
      append(".codbi-css-modal__foot { display:flex; justify-content:flex-end; gap:10px; padding:10px 18px 16px; }")
      append(".codbi-css-modal__foot button { border:0; border-radius:6px; padding:8px 18px; font-size:13px; cursor:pointer; }")
      append(".codbi-css-modal__foot button.primary { background:#1976d2; color:#fff; }")
      append(".codbi-css-modal__foot button.primary:hover { background:#1565c0; }")
      append(".codbi-css-modal__foot button.ghost { background:#e4e7eb; color:#3e4c59; }")
      append(".codbi-css-modal__foot button.ghost:hover { background:#d3d9e0; }")
      append(".codbi-config .hint { font-size:12px; color:#7b8794; margin-top:-4px; }")
      append(".codbi-config .actions { margin-top:24px; }")
      append(".codbi-config .save { background:#1976d2; color:#fff; border:0; border-radius:6px; padding:10px 22px; font-size:14px; cursor:pointer; }")
      append(".codbi-config .save:hover { background:#1565c0; }")
      // Foldable e-mail section: collapsed by default, state badge in the summary.
      append(".codbi-config details.mail { margin-top:22px; border:1px solid #d9e2ec; border-radius:8px; padding:0 16px 16px; background:#fbfcfe; }")
      append(".codbi-config details.mail > summary { cursor:pointer; font-weight:600; padding:14px 0; list-style:none; display:flex; align-items:center; gap:10px; }")
      append(".codbi-config details.mail > summary::-webkit-details-marker { display:none; }")
      append(".codbi-config details.mail > summary::before { content:'\\25B8'; color:#1976d2; transition:transform .15s ease; }")
      append(".codbi-config details.mail[open] > summary::before { transform:rotate(90deg); }")
      append(".codbi-config .badge { font-size:11px; font-weight:600; padding:2px 8px; border-radius:10px; background:#e4e7eb; color:#52606d; }")
      append(".codbi-config .badge.on { background:#d1fae5; color:#065f46; }")
      // Dashboard (read-only, never disabled by the module switch).
      append(".codbi-config .dashboard { margin-top:28px; padding-top:8px; border-top:1px solid #e4e7eb; }")
      append(".codbi-config .dashboard h2 { font-size:16px; margin:12px 0 4px; }")
      append(".codbi-config .dash-grid { display:flex; flex-wrap:wrap; gap:12px; margin:14px 0; }")
      append(".codbi-config .dash-card { flex:1 1 130px; background:#fff; border:1px solid #d9e2ec; border-radius:8px; padding:10px 12px; box-shadow:0 1px 3px rgba(16,24,40,.12), 0 1px 2px rgba(16,24,40,.08); cursor:help; }")
      append(".codbi-config details.topforms { margin:18px 0 0; border:1px solid #d9e2ec; border-radius:8px; padding:0 14px 12px; background:#fbfcfe; }")
      append(".codbi-config details.topforms > summary { cursor:pointer; font-weight:600; padding:10px 0; list-style:none; }")
      append(".codbi-config details.topforms > summary::-webkit-details-marker { display:none; }")
      append(".codbi-config details.topforms > summary::before { content:'\\25B8'; color:#1976d2; margin-right:8px; display:inline-block; transition:transform .15s ease; }")
      append(".codbi-config details.topforms[open] > summary::before { transform:rotate(90deg); }")
      append(".codbi-config .dash-value { display:block; font-size:22px; font-weight:700; color:#1f2933; }")
      append(".codbi-config .dash-label { display:block; font-size:12px; color:#7b8794; }")
      append(".codbi-config table.dash { width:100%; border-collapse:collapse; font-size:13px; }")
      append(".codbi-config table.dash th, .codbi-config table.dash td { text-align:left; padding:4px 6px; border-bottom:1px solid #eef2f6; }")
      append(".codbi-config .spark { display:flex; align-items:flex-end; gap:3px; height:56px; margin-top:8px; }")
      append(".codbi-config .spark span { flex:1; background:#bfdbfe; border-radius:2px 2px 0 0; min-height:2px; }")
      // Hour captions under the bars: same flex/gap as the bars, so every caption sits exactly
      // beneath its column, centred.
      append(".codbi-config .spark-hours { display:flex; gap:3px; margin-top:2px; }")
      append(".codbi-config .spark-hours span { flex:1; text-align:center; font-size:9px; line-height:1.2; color:#6b7280; }")
      append("</style>")
      append("</head>")
      append("<body>")
      append("<div class=\"").append(configClass).append("\">")
      append("<div class=\"brand\">")
      append("<div class=\"brand-text\">")
      append("<span class=\"brand-title\">")
          .append(escapeHtml(localize("codbi.config.brandTitle", locale)))
          .append("</span>")
      // Tells the operator whether these values are system defaults, a mandant override, or inherited.
      append("<p class=\"scope\">").append(escapeHtml(localize(scopeKey, locale))).append("</p>")
      append("</div>")
      append("<img src=\"").append(escapeHtml(logoUrl))
          .append("\" alt=\"CodBi\" title=\"CodBi\">")
      append("</div>")
      if (!embedded) {
        append("<h1>").append(escapeHtml(localize("codbi.config.title", locale))).append("</h1>")
        append("<p class=\"sub\">").append(escapeHtml(localize("codbi.config.subtitle", locale))).append("</p>")
      }
      append(savedFlash)
      append("<form method=\"post\" action=\"").append(escapeHtml(SERVLET_URL)).append("\">")
      // The action parameter drives routing; kept as a hidden field for the form POST.
      append("<input type=\"hidden\" name=\"action\" value=\"save\">")
      // Marks that THIS page rendered the captcha/alert controls. Without it an unchecked checkbox
      // cannot be distinguished from a field the (shared-row) honeypot page never rendered.
      append("<input type=\"hidden\" name=\"captchaSection\" value=\"1\">")
      // Keep the chromeless (portal-embedded) rendering after the PRG redirect.
      if (embedded) {
        append("<input type=\"hidden\" name=\"embed\" value=\"1\">")
      }

      // 1) Module switch.
      append("<div class=\"check anim-row\" style=\"--i:0\">")
      append("<input type=\"checkbox\" id=\"captchaEnabled\" name=\"captchaEnabled\"")
      append(captchaChecked).append("> ")
      append("<label for=\"captchaEnabled\">")
          .append(escapeHtml(localize("codbi.config.captchaEnabled", locale)))
          .append("</label>")
      append("</div>")
      append("<p class=\"hint anim-row\" style=\"--i:1\">")
          .append(escapeHtml(localize("codbi.config.captchaEnabled.hint", locale)))
          .append("</p>")

      // 2) "Apply to" and the widget position side by side — both answer "which forms, and where".
      append("<div class=\"pair-row anim-row\" style=\"--i:2\">")
      append("<div class=\"pair-cell\">")
      append("<label for=\"captchaScope\">")
          .append(escapeHtml(localize("codbi.config.scopeField", locale)))
          .append("</label>")
      appendScopeSelect("captchaScope", settings.captchaScope, scopeDisabled, locale)
      append("</div>")
      append("<div class=\"pair-cell\">")
      append("<label for=\"captchaCorner\">")
          .append(escapeHtml(localize("codbi.config.captchaCorner", locale)))
          .append("</label>")
      appendCornerSelect(settings.captchaCorner, scopeDisabled, locale)
      append("</div>")
      append("</div>")

      // 2b) "Do not secure forms on master server" - directly below the scope dropdown. Default ON:
      // forms opened on the master (editing/test/vorschau) are not secured, even when they are
      // published and the scope above would protect them. Frontend requests are unaffected.
      append("<div class=\"check anim-row\" style=\"--i:2\">")
      // Deliberately NOT disabled with the module switch: the control must always be posted, so
      // unchecking it can persist as OFF (a disabled checkbox would silently re-enable it on save).
      append("<input type=\"checkbox\" id=\"captchaSkipMaster\" name=\"captchaSkipMaster\"")
      append(if (settings.captchaSkipMaster ?: true) " checked" else "")
      append("> ")
      append("<label for=\"captchaSkipMaster\">")
          .append(escapeHtml(localize("codbi.config.skipMaster", locale)))
          .append("</label>")
      append("</div>")
      append("<p class=\"hint anim-row\" style=\"--i:2\">")
          .append(escapeHtml(localize("codbi.config.skipMaster.hint", locale)))
          .append("</p>")

      // 3) Friendly Captcha credentials. Both fields are optional: an empty value inherits the
      // system-wide row, which in turn inherits the deployment plugin property.
      append("<div class=\"pair-row anim-row\" style=\"--i:3\">")
      append("<div class=\"pair-cell\">")
      append("<label for=\"captchaSitekey\">")
          .append(escapeHtml(localize("codbi.config.captchaSitekey", locale)))
          .append("</label>")
      append("<input class=\"cred-field\" type=\"text\" id=\"captchaSitekey\" name=\"captchaSitekey\"")
          .append(" autocomplete=\"off\" spellcheck=\"false\"")
          .append(scopeDisabled)
          .append(" value=\"").append(escapeHtml(settings.captchaSitekey)).append("\">")
      append("</div>")
      append("<div class=\"pair-cell\">")
      append("<label for=\"captchaSecret\">")
          .append(escapeHtml(localize("codbi.config.captchaSecret", locale)))
          .append("</label>")
      // Same input type and styling as the sitekey field: the shared `.codbi-config input[type=text]`
      // rule (darkorange border, padding, font) then applies to both, so the two credentials look
      // identical. `autocomplete`/`spellcheck` stay off; the value is readable for comparison.
      append("<input class=\"cred-field\" type=\"text\" id=\"captchaSecret\" name=\"captchaSecret\"")
          .append(" autocomplete=\"off\" spellcheck=\"false\"")
          .append(scopeDisabled)
          .append(" value=\"").append(escapeHtml(settings.captchaSecret)).append("\">")
      append("</div>")
      append("</div>")
      append("<p class=\"hint anim-row\" style=\"--i:3\">")
          .append(escapeHtml(localize("codbi.config.credentials.hint", locale)))
          .append("</p>")

      // 4) Widget style overrides: custom CSS and entrance animation, each for light and dark mode.
      // Every override is a launcher button that opens the SAME CodBi CSS editor the form designer's
      // CodBi panel opens (`window.CodBiCssEditor`, see `standalone-css-editor.ts`); all four launchers
      // sit in ONE row. The hidden input next to each launcher carries the persisted
      // (dialect-encoded) value, so the plain form POST stays untouched.
      append("<div class=\"anim-row\" style=\"--i:4\">")
      append("<div class=\"widget-row\">")
      appendWidgetOverride(
          field = "captchaWidgetCss",
          labelKey = "codbi.config.captchaCss",
          value = settings.captchaWidgetCss,
          animation = false,
          disabledAttr = scopeDisabled,
          locale = locale)
      appendWidgetOverride(
          field = "captchaWidgetAnimation",
          labelKey = "codbi.config.captchaAnimation",
          value = settings.captchaWidgetAnimation,
          animation = true,
          disabledAttr = scopeDisabled,
          locale = locale)
      appendWidgetOverride(
          field = "captchaWidgetDarkCss",
          labelKey = "codbi.config.captchaCssDark",
          value = settings.captchaWidgetDarkCss,
          animation = false,
          disabledAttr = scopeDisabled,
          locale = locale)
      appendWidgetOverride(
          field = "captchaWidgetDarkAnimation",
          labelKey = "codbi.config.captchaAnimationDark",
          value = settings.captchaWidgetDarkAnimation,
          animation = true,
          disabledAttr = scopeDisabled,
          locale = locale)
      append("</div>")
      append("</div>")

      // 5) Foldable e-mail settings, collapsed by default.
      append("<details class=\"mail anim-row\" style=\"--i:5\" data-state-on=\"")
          .append(escapeHtml(localize("codbi.config.mailSection.on", locale)))
          .append("\" data-state-off=\"")
          .append(escapeHtml(localize("codbi.config.mailSection.off", locale)))
          .append("\">")
      append("<summary>")
      append("<span>").append(escapeHtml(localize("codbi.config.mailSection", locale))).append("</span>")
      append("<span class=\"badge")
          .append(if (settings.alertEnabled) " on" else "")
          .append("\" id=\"mailState\">")
          .append(escapeHtml(mailStateText))
          .append("</span>")
      append("</summary>")

      // Alert switch.
      append("<div class=\"check\">")
      append("<input type=\"checkbox\" id=\"alertEnabled\" name=\"alertEnabled\"")
      append(alertChecked)
      if (captchaOff) append(" disabled")
      append("> ")
      append("<label for=\"alertEnabled\">")
          .append(escapeHtml(localize("codbi.config.alertEnabled", locale)))
          .append("</label>")
      append("</div>")
      append("<p class=\"hint\">")
          .append(escapeHtml(localize("codbi.config.alertEnabled.hint", locale)))
          .append("</p>")

      // Threshold + window side by side
      append("<div class=\"row\">")
      append("<div>")
      append("<label for=\"alertThreshold\">").append(escapeHtml(localize("codbi.config.alertThreshold", locale))).append("</label>")
      append("<input class=\"mail-field\" type=\"number\" id=\"alertThreshold\" name=\"alertThreshold\" min=\"1\" max=\"10000\" step=\"1\"")
          .append(mailDisabled)
          .append(" value=\"").append(settings.alertThreshold).append("\">")
      append("</div>")
      append("<div>")
      append("<label for=\"alertWindowMinutes\">").append(escapeHtml(localize("codbi.config.alertWindowMinutes", locale))).append("</label>")
      append("<input class=\"mail-field\" type=\"number\" id=\"alertWindowMinutes\" name=\"alertWindowMinutes\" min=\"1\" max=\"10080\" step=\"1\"")
          .append(mailDisabled)
          .append(" value=\"").append(settings.alertWindowMinutes).append("\">")
      append("</div>")
      append("</div>")

      // To / From side by side
      append("<div class=\"row\">")
      append("<div>")
      append("<label for=\"alertTo\">").append(escapeHtml(localize("codbi.config.alertTo", locale))).append("<span class=\"req\">*</span></label>")
      append("<input class=\"mail-field\" type=\"text\" id=\"alertTo\" name=\"alertTo\" required")
          .append(mailDisabled)
          .append(" value=\"").append(escapeHtml(settings.alertTo)).append("\">")
      append("</div>")
      append("<div>")
      append("<label for=\"alertFrom\">").append(escapeHtml(localize("codbi.config.alertFrom", locale))).append("<span class=\"req\">*</span></label>")
      append("<input class=\"mail-field\" type=\"text\" id=\"alertFrom\" name=\"alertFrom\" required")
          .append(mailDisabled)
          .append(" value=\"").append(escapeHtml(settings.alertFrom)).append("\">")
      append("</div>")
      append("</div>")

      // Subject
      append("<div>")
      append("<label for=\"alertSubject\">").append(escapeHtml(localize("codbi.config.alertSubject", locale))).append("<span class=\"req\">*</span></label>")
      append("<input class=\"mail-field\" type=\"text\" id=\"alertSubject\" name=\"alertSubject\" required")
          .append(mailDisabled)
          .append(" value=\"").append(escapeHtml(settings.alertSubject)).append("\">")
      append("</div>")

      // Body (TinyMCE)
      append("<div>")
      append("<label for=\"alertBody\">").append(escapeHtml(localize("codbi.config.alertBody", locale))).append("</label>")
      append("<textarea class=\"mail-field codbi-guardian-node__editor\" id=\"alertBody\" name=\"alertBody\" rows=\"10\"")
          .append(mailReadonly)
          .append(">")
          .append(escapeHtml(settings.alertBody))
          .append("</textarea>")
      append("<p class=\"hint\">").append(escapeHtml(localize("codbi.config.alertBody.hint", locale))).append("</p>")
      append("</div>")
      append("</details>")

      // 6) Dashboard — below the mail settings, read-only. The honeypot card belongs to the
      // honeypot dashboard, not to the Friendly Captcha one.
      append("<div class=\"dashboard anim-row\" style=\"--i:6\">")
      renderDashboard(dashboard, locale, showHoneypotCard = false)
      append("</div>")

      // Actions
      append("<div class=\"actions anim-row\" style=\"--i:7\">")
      append("<button type=\"submit\" class=\"save\">").append(escapeHtml(localize("codbi.config.save", locale))).append("</button>")
      append("</div>")
      append("</form>")
      append("</div>")

      append("<script>")
      append("(function(){")
      append("var tinymceBase = ").append(jsStringLiteral(tinymceBase)).append(";")
      append("var ready = { flag:false, loading:false, queue:[] };")
      append("var captchaCheckbox = document.getElementById('captchaEnabled');")
      append("var alertCheckbox = document.getElementById('alertEnabled');")
      append("var scopeSelect = document.getElementById('captchaScope');")
      append("var mailDetails = document.querySelector('details.mail');")
      append("var mailState = document.getElementById('mailState');")
      append("var editorArea = document.querySelector('textarea.codbi-guardian-node__editor');")

      // --- Widget style overrides -----------------------------------------------------------------
      // The launcher buttons open the SAME CodBi CSS editor the form designer's CodBi panel opens
      // (`window.CodBiCssEditor`, built from `src/js/CssEditor.ts` into `codbi-css-editor.js`). It is
      // loaded lazily on the first click and hands back the value already encoded in the CodBi CSS
      // dialect (leading `^`, `{`/`}`/`,` as `<`/`>`/section-sign), exactly like the designer's
      // property callback, so `cbGuardInit.js` decodes it unchanged.
      append("var CSS_EDITOR_URL = ").append(jsStringLiteral(cssEditorUrl)).append(";")
      // Keyframe starter offered by the two animation editors when the override is still empty.
      append("var CSS_ANIMATION_TEMPLATE = [")
      append("  '@keyframes codbi-guard-custom {',")
      append("  '  0%   { opacity: 0; transform: scale(0)   rotateY(0deg); }',")
      append("  '  60%  { opacity: 1; transform: scale(1.2) rotateY(720deg); }',")
      append("  '  100% { opacity: 1; transform: scale(1)   rotateY(720deg); }',")
      append("  '}',")
      append("  '[data-cb-guard=\"true\"] { animation: codbi-guard-custom 1s ease-out both; }'")
      append("].join('\\n');")
      append("var SECTION_SIGN = String.fromCharCode(167);")
      append("function cssButtonFor(input){ return (input && input.parentNode) ? input.parentNode.querySelector('button.css-edit') : null; }")
      append("function refreshCssLabel(input){ var btn=cssButtonFor(input); if(!btn){ return; } var has=!!(input.value && String(input.value).length); btn.textContent = has ? btn.getAttribute('data-label-edit') : btn.getAttribute('data-label-add'); }")
      append("var cssEditorPromise = null;")
      append("function ensureCssEditor(){")
      append("  if (window.CodBiCssEditor) { return Promise.resolve(true); }")
      append("  if (cssEditorPromise) { return cssEditorPromise; }")
      append("  cssEditorPromise = new Promise(function(resolve){")
      append("    var s=document.createElement('script'); s.src=CSS_EDITOR_URL; s.async=true;")
      append("    s.onload=function(){ resolve(!!window.CodBiCssEditor); };")
      append("    s.onerror=function(){ resolve(false); };")
      append("    (document.head || document.documentElement).appendChild(s);")
      append("  });")
      append("  return cssEditorPromise;")
      append("}")
      append("function openCssOverride(input){")
      append("  if(!input){ return; }")
      append("  var btn=cssButtonFor(input);")
      append("  var title=btn ? (btn.getAttribute('data-editor-label') || '') : '';")
      append("  var language=document.documentElement.lang || 'de';")
      append("  var initial=input.value || (input.getAttribute('data-animation')==='1' ? CSS_ANIMATION_TEMPLATE : '');")
      append("  ensureCssEditor().then(function(ok){")
      append("    if (ok && window.CodBiCssEditor && typeof window.CodBiCssEditor.open === 'function') {")
      append("      try {")
      append("        window.CodBiCssEditor.open({ value: initial, title: title, language: language, anchorElement: btn || input, onApply: function(next){ input.value = next || ''; refreshCssLabel(input); } });")
      append("        return;")
      append("      } catch(e) { if (window.console) { console.error('[CodBi] CSS editor failed', e); } }")
      append("    }")
      append("    openFallbackCssEditor(input, title, initial);")
      append("  });")
      append("}")
      // --- Fallback overlay: only used when codbi-css-editor.js cannot be loaded -------------------
      append("var cssModal = null, cssTextarea = null, cssTarget = null, cssTitle = null;")
      append("var CSS_MODAL_HINT = ").append(jsStringLiteral(localize("codbi.config.widgetEditor.hint", locale))).append(";")
      append("var CSS_APPLY = ").append(jsStringLiteral(localize("codbi.config.widgetEditor.apply", locale))).append(";")
      append("var CSS_CANCEL = ").append(jsStringLiteral(localize("codbi.config.widgetEditor.cancel", locale))).append(";")
      append("function decodeCss(raw){ if(raw==null){ return ''; } var s=String(raw); if(s.charAt(0)==='^'){ s=s.slice(1); } return s.replace(/</g,'{').replace(/>/g,'}').split(SECTION_SIGN).join(','); }")
      append("function encodeCss(css){ var s=(css==null)?'':String(css).replace(/^\\s+|\\s+$/g,''); if(!s){ return ''; } return '^'+s.replace(/\\{/g,'<').replace(/\\}/g,'>').split(',').join(SECTION_SIGN); }")
      append("function buildCssModal(){")
      append("  var overlay=document.createElement('div'); overlay.className='codbi-css-modal';")
      append("  var dialog=document.createElement('div'); dialog.className='codbi-css-modal__dialog';")
      append("  var head=document.createElement('div'); head.className='codbi-css-modal__head';")
      append("  var title=document.createElement('h3'); head.appendChild(title);")
      append("  var hint=document.createElement('p'); hint.textContent=CSS_MODAL_HINT; head.appendChild(hint);")
      append("  var body=document.createElement('div'); body.className='codbi-css-modal__body';")
      append("  var area=document.createElement('textarea'); area.spellcheck=false; body.appendChild(area);")
      append("  var foot=document.createElement('div'); foot.className='codbi-css-modal__foot';")
      append("  var cancel=document.createElement('button'); cancel.type='button'; cancel.className='ghost'; cancel.textContent=CSS_CANCEL;")
      append("  var apply=document.createElement('button'); apply.type='button'; apply.className='primary'; apply.textContent=CSS_APPLY;")
      append("  foot.appendChild(cancel); foot.appendChild(apply);")
      append("  dialog.appendChild(head); dialog.appendChild(body); dialog.appendChild(foot);")
      append("  overlay.appendChild(dialog); document.body.appendChild(overlay);")
      append("  cancel.addEventListener('click', closeCssModal);")
      append("  overlay.addEventListener('click', function(e){ if(e.target===overlay){ closeCssModal(); } });")
      append("  apply.addEventListener('click', function(){ if(cssTarget){ cssTarget.value = encodeCss(cssTextarea.value); refreshCssLabel(cssTarget); } closeCssModal(); });")
      append("  document.addEventListener('keydown', function(e){ if(e.key==='Escape' && overlay.classList.contains('open')){ closeCssModal(); } });")
      append("  cssModal=overlay; cssTextarea=area; cssTitle=title;")
      append("}")
      append("function openFallbackCssEditor(input, title, initial){")
      append("  if(!cssModal){ buildCssModal(); }")
      append("  cssTarget=input;")
      append("  cssTitle.textContent = title || '';")
      append("  cssTextarea.value = input.value ? decodeCss(input.value) : (initial || '');")
      append("  cssModal.classList.add('open');")
      append("  setTimeout(function(){ try{ cssTextarea.focus(); }catch(e){} }, 0);")
      append("}")
      append("function closeCssModal(){ if(cssModal){ cssModal.classList.remove('open'); } cssTarget=null; }")
      append("var cssButtons=document.querySelectorAll('.codbi-config button.css-edit');")
      append("for (var cb=0; cb<cssButtons.length; cb++){")
      append("  (function(btn){ btn.addEventListener('click', function(){ openCssOverride(document.getElementById(btn.getAttribute('data-target'))); }); })(cssButtons[cb]);")
      append("}")

      append("function mailEnabled(){ return !!(captchaCheckbox && captchaCheckbox.checked && alertCheckbox && alertCheckbox.checked); }")
      // Locks/unlocks a TinyMCE editor in several defensive layers, so the content area really
      // becomes read-only (mode switch, deprecated setMode, contenteditable, designMode, CSS lock).
      append("function setEditorReadonly(ed, readonly){")
      append("  if (!ed) return;")
      append("  try { ed.mode.set(readonly ? 'readonly' : 'design'); } catch(e){}")
      append("  try { if (typeof ed.setMode === 'function') { ed.setMode(readonly ? 'readonly' : 'design'); } } catch(e){}")
      append("  try { var body = ed.getBody && ed.getBody(); if (body) { body.setAttribute('contenteditable', readonly ? 'false' : 'true'); } } catch(e){}")
      append("  try { var doc = ed.getDoc && ed.getDoc(); if (doc) { doc.designMode = readonly ? 'off' : 'on'; } } catch(e){}")
      append("  try { var container = ed.getContainer && ed.getContainer(); if (container) { if (readonly) { container.classList.add('codbi-editor-locked'); } else { container.classList.remove('codbi-editor-locked'); } } } catch(e){}")
      append("}")
      // Enables/disables the scope dropdown and the mail fields; the dashboard stays read-only and is
      // not part of this field set.
      append("function applyState(){")
      append("  var captchaOn = !!(captchaCheckbox && captchaCheckbox.checked);")
      append("  var editorOn = mailEnabled();")
      append("  if (scopeSelect) { scopeSelect.disabled = !captchaOn; }")
      append("  if (alertCheckbox) { alertCheckbox.disabled = !captchaOn; }")
      append("  var widgetFields = document.querySelectorAll('.codbi-config .widget-field');")
      append("  for (var w=0;w<widgetFields.length;w++){ widgetFields[w].disabled = !captchaOn; }")
      append("  var credFields = document.querySelectorAll('.codbi-config .cred-field');")
      append("  for (var cf=0;cf<credFields.length;cf++){ credFields[cf].disabled = !captchaOn; }")
      append("  var fields = document.querySelectorAll('.codbi-config .mail-field');")
      append("  for (var i=0;i<fields.length;i++){ fields[i].disabled = !editorOn; }")
      append("  if (editorArea) { editorArea.readOnly = !editorOn; }")
      append("  if (window.tinymce && editorArea) { var ed = window.tinymce.get(editorArea.id); if (ed) { setEditorReadonly(ed, !editorOn); } }")
      append("  if (mailState && mailDetails) {")
      append("    var on = !!(alertCheckbox && alertCheckbox.checked);")
      append("    mailState.textContent = on ? mailDetails.getAttribute('data-state-on') : mailDetails.getAttribute('data-state-off');")
      append("    if (on) { mailState.classList.add('on'); } else { mailState.classList.remove('on'); }")
      append("  }")
      append("}")
      append("if (captchaCheckbox) { captchaCheckbox.addEventListener('change', applyState); }")
      append("if (alertCheckbox) { alertCheckbox.addEventListener('change', applyState); }")
      append("applyState();")
      append("function init(attempt) {")
      append("  if (!window.tinymce || !ready.flag) { if (attempt<20) { setTimeout(function(){init(attempt+1);},250); } return; }")
      append("  if (!editorArea || editorArea.getAttribute('data-codbi-tinymce')) return;")
      append("  try { var existing = window.tinymce.get(); if (existing) { existing.forEach(function(e){ var el=e.getElement(); if(!el||!document.body.contains(el)) e.remove(); }); } } catch(e){}")
      append("  editorArea.setAttribute('data-codbi-tinymce','true');")
      append("  try {")
      append("    var r = window.tinymce.init({")
      append("      target: editorArea,")
      append("      license_key:'gpl', promotion:false, branding:false,")
      append("      readonly: !mailEnabled(),")
      append("      menubar:'edit view insert format tools table help', height:480, min_height:360, width:'100%',")
      append("      content_css:false, icons:'default', model:'dom',")
      append("      model_url: tinymceBase + '/models/dom/model.min.js',")
      append("      theme_url: tinymceBase + '/themes/silver/theme.min.js',")
      append("      content_style:'body{font-family:system-ui,-apple-system,\\'Segoe UI\\',sans-serif;font-size:14px;padding:8px;}',")
      append("      plugins:'advlist anchor autolink charmap code codesample directionality emoticons fullscreen help image insertdatetime link lists media nonbreaking pagebreak preview quickbars searchreplace table visualblocks visualchars wordcount',")
      append("      toolbar:'undo redo | blocks fontfamily fontsize | bold italic underline strikethrough forecolor backcolor | alignleft aligncenter alignright alignjustify | bullist numlist outdent indent | link image media table | charmap emoticons codesample insertdatetime | nonbreaking pagebreak | visualblocks visualchars | ltr rtl | removeformat searchreplace | code fullscreen preview | help',")
      append("      toolbar_mode:'wrap', statusbar:true,")
      append("      setup:function(editor){")
      append("        editor.on('change',function(){editor.save();});")
      append("        editor.on('blur',function(){editor.save();});")
      append("        editor.on('init',function(){ setEditorReadonly(editor, !mailEnabled()); });")
      append("      }")
      append("    });")
      append("    if (r && r.then) { r.then(null, function(){ editorArea.removeAttribute('data-codbi-tinymce'); }); }")
      append("  } catch (error) { editorArea.removeAttribute('data-codbi-tinymce'); }")
      append("}")
      append("function ensure(cb){")
      append("  if (window.tinymce) { ready.flag=true; cb(); return; }")
      append("  ready.queue.push(cb); if (ready.loading) return; ready.loading=true;")
      append("  function done(){ try{window.tinymce.baseURL=tinymceBase;}catch(e){} ready.flag=true; ready.loading=false; var q=ready.queue; ready.queue=[]; q.forEach(function(c){try{c();}catch(e){}}); }")
      append("  function loadScript(url,next){ var s=document.createElement('script'); s.src=url; s.addEventListener('load',next); document.head.appendChild(s); }")
      append("  if (!document.querySelector('link[data-codbi-guardian-tinymce-skin]')) { var l=document.createElement('link'); l.rel='stylesheet'; l.setAttribute('data-codbi-guardian-tinymce-skin','true'); l.href=tinymceBase+'/skins/ui/oxide/skin.min.css'; document.head.appendChild(l); }")
      append("  loadScript(tinymceBase + '/tinymce.min.js', done);")
      append("}")
      append("ensure(function(){}); if (editorArea) { init(0); }")
      append("})();")
      append("</script>")
      append("</body>")
      append("</html>")
    }

    val response = ServletResponse(EResponseType.HTML, html)
    response.encoding = StandardCharsets.UTF_8.name()
    return PluginServletActionRetVal(response)
  }

  /**
   * Renders the scope dropdown. `value` may be any wire value; unknown values fall back to `ALL`
   * through [CodbiFormProtectionScope.fromWire].
   */
  private fun StringBuilder.appendScopeSelect(
      name: String,
      value: String?,
      disabledAttr: String,
      locale: Locale
  ) {
    val selected =
        CodbiFormProtectionScope.fromWire(value).takeIf { it != CodbiFormProtectionScope.OFF }
            ?: CodbiFormProtectionScope.ALL_FORMS
    append("<select id=\"").append(escapeHtml(name)).append("\" name=\"").append(escapeHtml(name))
        .append("\"").append(disabledAttr).append(">")
    for ((wire, key) in SCOPE_OPTIONS) {
      append("<option value=\"").append(wire).append("\"")
      if (wire == selected.wireValue) append(" selected")
      append(">").append(escapeHtml(localize(key, locale))).append("</option>")
    }
    append("</select>")
  }

  /** Renders the widget-corner dropdown (top-left / top-right / bottom-left / bottom-right). */
  private fun StringBuilder.appendCornerSelect(
      value: String?,
      disabledAttr: String,
      locale: Locale,
  ) {
    val selected = GuardianCorner.fromWire(value)
    append("<select id=\"captchaCorner\" name=\"captchaCorner\" class=\"widget-field\"")
        .append(disabledAttr)
        .append(">")
    for ((wire, key) in CORNER_OPTIONS) {
      append("<option value=\"").append(wire).append("\"")
      if (wire == selected.wireValue) append(" selected")
      append(">").append(escapeHtml(localize(key, locale))).append("</option>")
    }
    append("</select>")
  }

  /**
   * Renders one widget style override as a launcher button plus the hidden input that carries the
   * persisted value.
   *
   * This mirrors the form designer's CodBi panel ("Schutzfunktion" section): the operator does not
   * type a one-line value but opens a CSS editor. The value is stored in the CodBi CSS dialect
   * (leading `^`, `{`/`}`/`,` written as `<`/`>`/`§`) because the renderer emits it verbatim into a
   * `data-guard-*` attribute and `cbGuardInit.js` decodes it back into a stylesheet.
   *
   * @param field Name/id of the hidden input, which is also the POST field name.
   * @param labelKey i18n key of the cell label (also used as the editor's title).
   * @param value The stored (already encoded) value.
   * @param animation `true` for the animation editors, which offer a keyframe template when empty.
   */
  private fun StringBuilder.appendWidgetOverride(
      field: String,
      labelKey: String,
      value: String,
      animation: Boolean,
      disabledAttr: String,
      locale: Locale,
  ) {
    val label = localize(labelKey, locale)
    val hasValue = value.isNotBlank()
    append("<div class=\"widget-cell\">")
    append("<label for=\"").append(escapeHtml(field)).append("\">")
        .append(escapeHtml(label))
        .append("</label>")
    append("<input type=\"hidden\" id=\"").append(escapeHtml(field)).append("\" name=\"")
        .append(escapeHtml(field)).append("\" class=\"widget-field\" data-codbi-widget-value=\"true\"")
        .append(" data-animation=\"").append(if (animation) "1" else "0").append("\"")
        .append(" value=\"").append(escapeHtml(value)).append("\">")
    append("<button type=\"button\" class=\"css-edit widget-field\"")
        .append(disabledAttr)
        .append(" data-target=\"").append(escapeHtml(field)).append("\"")
        .append(" data-editor-label=\"").append(escapeHtml(label)).append("\"")
        .append(" data-label-edit=\"").append(escapeHtml(localize("codbi.config.widgetEdit.edit", locale)))
        .append("\" data-label-add=\"").append(escapeHtml(localize("codbi.config.widgetEdit.add", locale)))
        .append("\"")
        .append(" title=\"").append(escapeHtml(localize("codbi.config.widgetEdit.tooltip", locale)))
        .append("\">")
        .append(escapeHtml(localize(if (hasValue) "codbi.config.widgetEdit.edit" else "codbi.config.widgetEdit.add", locale)))
        .append("</button>")
    append("</div>")
  }

  /**
   * Renders the read-only dashboard: headline cards, the top blocked forms and an hourly sparkline.
   * All values are aggregates loaded once per page render — no polling, no raw payloads.
   */
  private fun StringBuilder.renderDashboard(
      stats: GuardianDashboardStats,
      locale: Locale,
      showHoneypotCard: Boolean,
  ) {
    append("<h2>").append(escapeHtml(localize("codbi.config.dashboard.title", locale))).append("</h2>")
    append("<p class=\"hint\">")
        .append(escapeHtml(localize("codbi.config.dashboard.hint", locale)))
        .append("</p>")
    if (stats.isEmpty) {
      append("<p class=\"hint\">")
          .append(escapeHtml(localize("codbi.config.dashboard.empty", locale)))
          .append("</p>")
      return
    }
    // Each card carries a short tooltip explaining what the number counts.
    fun card(value: Int, key: String, tipKey: String) {
      append("<div class=\"dash-card\" title=\"")
          .append(escapeHtml(localize(tipKey, locale)))
          .append("\"><span class=\"dash-value\">")
          .append(value)
          .append("</span><span class=\"dash-label\">")
          .append(escapeHtml(localize(key, locale)))
          .append("</span></div>")
    }
    append("<div class=\"dash-grid\">")
    card(stats.blocked24h, "codbi.config.dashboard.total24h", "codbi.config.dashboard.total24h.tip")
    card(stats.blocked7d, "codbi.config.dashboard.total7d", "codbi.config.dashboard.total7d.tip")
    card(stats.captcha24h, "codbi.config.dashboard.captcha", "codbi.config.dashboard.captcha.tip")
    if (showHoneypotCard) {
      card(stats.honeypot24h, "codbi.config.dashboard.honeypot", "codbi.config.dashboard.honeypot.tip")
    }
    card(stats.missing24h, "codbi.config.dashboard.missing", "codbi.config.dashboard.missing.tip")
    card(stats.faulty24h, "codbi.config.dashboard.faulty", "codbi.config.dashboard.faulty.tip")
    append("</div>")

    // Foldable (initially folded) table of the most frequently blocked forms.
    if (stats.topForms.isNotEmpty()) {
      append("<details class=\"topforms\"><summary>")
          .append(escapeHtml(localize("codbi.config.dashboard.topForms", locale)))
          .append("</summary>")
      append("<table class=\"dash\"><thead><tr><th>")
          .append(escapeHtml(localize("codbi.config.dashboard.form", locale)))
          .append("</th><th>")
          .append(escapeHtml(localize("codbi.config.dashboard.count", locale)))
          .append("</th></tr></thead><tbody>")
      for (block in stats.topForms) {
        append("<tr><td>").append(escapeHtml(block.name)).append("</td><td>")
            .append(block.count).append("</td></tr>")
      }
      append("</tbody></table></details>")
    }

    append("<h3>").append(escapeHtml(localize("codbi.config.dashboard.hourly", locale))).append("</h3>")
    val max = stats.last12Hours.maxOrNull() ?: 0
    if (max <= 0) {
      // An all-zero bucket list would only paint a misleading flat line.
      append("<p class=\"hint\">")
          .append(escapeHtml(localize("codbi.config.dashboard.nodata", locale)))
          .append("</p>")
      return
    }
    append("<div class=\"spark\">")
    for (count in stats.last12Hours) {
      val height = 2 + (count * 54 / max)
      append("<span title=\"").append(count).append("\" style=\"height:").append(height).append("px\"></span>")
    }
    append("</div>")
    // Hour captions for the columns. Index `last` is the CURRENT hour (see GuardianDashboard), so the
    // left-most column is 11 hours back; modulo keeps the wrap past midnight correct.
    val hours = stats.last12Hours.size
    val currentHour = LocalDateTime.now().hour
    append("<div class=\"spark-hours\">")
    for (index in 0 until hours) {
      val hour = ((currentHour - (hours - 1 - index)) % 24 + 24) % 24
      append("<span title=\"")
          .append(String.format(Locale.ROOT, "%02d:00", hour))
          .append("\">")
          .append(String.format(Locale.ROOT, "%02d", hour))
          .append("</span>")
    }
    append("</div>")
  }

  /** "Post / Redirect / Get" — after a save the browser is sent back to the form. */
  private fun redirectPage(
      params: IPluginServletActionParams,
      embedded: Boolean
  ): IPluginServletActionRetVal {
    val contextPath = runCatching { params.contextPath }.getOrNull().orEmpty()
    val location =
        contextPath +
            "/" +
            SERVLET_URL +
            if (embedded) {
              "&embed=1"
            } else {
              ""
            }
    val response = ServletResponse(EResponseType.HTML, "")
    response.httpStatusCode = 302
    response.addHttpHeader("Location", location)
    return PluginServletActionRetVal(response)
  }

  /** `true` when the page is loaded inside the backend portal frame (`?embed=1`). */
  private fun isEmbedded(params: IPluginServletActionParams): Boolean {
    val raw = params.requestParameters["embed"]?.firstOrNull()?.trim().orEmpty()
    return raw == "1" || raw.equals("true", ignoreCase = true)
  }

  private fun htmlResponse(html: String): IPluginServletActionRetVal {
    val response = ServletResponse(EResponseType.HTML, html)
    response.encoding = StandardCharsets.UTF_8.name()
    return PluginServletActionRetVal(response)
  }

  /**
   * Small troubleshooting endpoint (`action=diag`): reports whether the portal plugin page and the
   * backend layout template are visible to the classloaders involved in portal view resolution.
   */
  private fun diagResponse(): IPluginServletActionRetVal {
    fun resource(loader: ClassLoader?, path: String): String =
        runCatching { loader?.getResource(path)?.toString() }.getOrNull() ?: "null"

    val pluginLoader = javaClass.classLoader
    val contextLoader = runCatching { Thread.currentThread().contextClassLoader }.getOrNull()
    val portalInfo =
        runCatching {
          val portalManager = Class.forName("de.xima.fc.portal.PortalManager")
          val portal =
              portalManager.getMethod("getPortal", String::class.java).invoke(null, "codbi")
                  ?: return@runCatching "portal=null"
          val plugin = portal.javaClass.getMethod("getPlugin").invoke(portal)
          val loader = plugin.javaClass.classLoader
          "portalClass=${plugin.javaClass.name}, portalLoader=${loader.javaClass.name}, " +
              "portalPage=${resource(loader, PAGE_TARGET_URL)}"
        }.getOrElse { "portalError=${it.javaClass.simpleName}:${it.message}" }

    val json =
        buildString {
          append("{")
          append("\"pluginPage\":").append(jsStringLiteral(resource(pluginLoader, PAGE_TARGET_URL))).append(",")
          append("\"contextPage\":").append(jsStringLiteral(resource(contextLoader, PAGE_TARGET_URL))).append(",")
          append("\"pluginPortalTemplate\":")
              .append(jsStringLiteral(resource(pluginLoader, "WEB-INF/xfc/layout/portal.xhtml")))
              .append(",")
          append("\"contextPortalTemplate\":")
              .append(jsStringLiteral(resource(contextLoader, "WEB-INF/xfc/layout/portal.xhtml")))
              .append(",")
          append("\"pluginMenuTemplate\":")
              .append(jsStringLiteral(resource(pluginLoader, "META-INF/resources/WEB-INF/xfc/templates/menu.xhtml")))
              .append(",")
          append("\"contextMenuTemplate\":")
              .append(jsStringLiteral(resource(contextLoader, "META-INF/resources/WEB-INF/xfc/templates/menu.xhtml")))
              .append(",")
          append("\"portal\":").append(jsStringLiteral(portalInfo))
          append("}")
        }

    val response = ServletResponse(EResponseType.JSON, json)
    response.encoding = StandardCharsets.UTF_8.name()
    return PluginServletActionRetVal(response)
  }

  /** The fieldset headline, shown both as `<h1>` fallback and page title. */
  private fun headline(key: String, locale: Locale): String = escapeHtml(localize(key, locale))

  private fun escapeHtml(value: String): String =
      value
          .replace("&", "&" + "amp;")
          .replace("<", "&" + "lt;")
          .replace(">", "&" + "gt;")
          .replace("\"", "&" + "quot;")
          .replace("'", "&" + "#" + "39;")

  private fun jsStringLiteral(value: String): String =
      "\"" + value.replace("\\", "\\\\").replace("\"", "\\\"").replace("'", "\\'") + "\""

  private fun urlEncode(value: String): String =
      java.net.URLEncoder.encode(value, StandardCharsets.UTF_8.name()).replace("+", "%20")

  companion object {
    /** Action name used to reach this servlet (and its form/iframe) from the backend page. */
    const val SERVLET_ACTION_NAME: String = "CodBi_GuardianConfig"

    /**
     * Protected portal XHTML page that FORMCYCLE renders inside the backend frame. Path is relative
     * to the plugin jar (`src/main/resources`) and is resolved under
     * `/ui/portal/<CodBiMenuEntries.CONTEXT_NAME>/` thanks to the portal registration on
     * [CodBiMenuEntries].
     */
    const val PAGE_TARGET_URL: String = "protected/guardian-config.xhtml"

    /** Relative URL of the servlet action, used by the portal page and the form POST. */
    const val MENU_TARGET_URL: String = "plugin?name=CodBi_GuardianConfig"

    /** The servlet URL without context path, used for the form action and the PRG redirect. */
    private const val SERVLET_URL: String = MENU_TARGET_URL

    /** Dropdown options: wire value -> i18n label. */
    private val SCOPE_OPTIONS: List<Pair<String, String>> =
        listOf(
            CodbiFormProtectionScope.ALL_FORMS.wireValue to "codbi.config.scope.all",
            CodbiFormProtectionScope.PUBLISHED_ONLY.wireValue to "codbi.config.scope.published",
            CodbiFormProtectionScope.INTERNAL_ONLY.wireValue to "codbi.config.scope.internal")

    /** Widget-position dropdown options: wire value -> i18n label. */
    private val CORNER_OPTIONS: List<Pair<String, String>> =
        listOf(
            GuardianCorner.TOP_LEFT.wireValue to "codbi.config.corner.topLeft",
            GuardianCorner.TOP_RIGHT.wireValue to "codbi.config.corner.topRight",
            GuardianCorner.BOTTOM_LEFT.wireValue to "codbi.config.corner.bottomLeft",
            GuardianCorner.BOTTOM_RIGHT.wireValue to "codbi.config.corner.bottomRight")
  }
}
