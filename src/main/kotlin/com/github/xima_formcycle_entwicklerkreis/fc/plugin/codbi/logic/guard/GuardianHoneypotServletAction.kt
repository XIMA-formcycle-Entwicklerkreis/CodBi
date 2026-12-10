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
 * Serves the **Guardian → Honeypot** configuration form in the mandant's backend navigation.
 *
 * It edits the same per-mandant [CodbiGuardianSettings] row as the Friendly Captcha page, but only
 * the honeypot columns: the module switch and its scope (all forms / only forms made public / only
 * forms not made public). The other columns are left untouched on save.
 *
 * Below the settings the page shows the module's own dashboard (read-only aggregates of
 * `HONEYPOT` blocks from [CodbiGuardianFailure], loaded once per render).
 *
 * Endpoints (reachable as `plugin?name=CodBi_GuardianHoneypotConfig`):
 * - default / `GET` → renders the HTML form, prefilled from the stored row;
 * - `action=save` (`POST`) → upserts the honeypot columns, then redirects back (PRG).
 *
 * @since 1.2.0
 */
class GuardianHoneypotServletAction : IPluginServletAction {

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
        else -> htmlResponse(
            "<!doctype html><html lang=\"en\"><head><meta charset=\"utf-8\">" +
                "<title>Unknown action</title></head><body><h1>Unknown action '$action'</h1>" +
                "</body></html>")
      }
    } catch (x: Exception) {
      htmlResponse(
          "<!doctype html><html><head><meta charset=\"utf-8\"><title>" +
              escapeHtml(localize("codbi.config.error.title", locale)) +
              "</title></head><body><h1>" +
              escapeHtml(localize("codbi.config.error.title", locale)) +
              "</h1><p>" + escapeHtml(x.message ?: x.javaClass.simpleName) + "</p></body></html>")
    }
  }

  /** Updates only the honeypot columns of the mandant's settings row. */
  private fun save(params: IPluginServletActionParams) {
    val mandantId = resolveMandantId(params)
    val row = GuardianSettingsStore.load(mandantId).settings
    val requestParams = params.requestParameters
    fun param(name: String): String? = requestParams[name]?.firstOrNull()
    // An unchecked checkbox is never submitted, so the hidden `honeypotSection` marker is what
    // distinguishes "switched off" from "this page did not render the control" (the captcha page
    // shares the row and never posts these fields).
    val honeypotSectionPosted =
        requestParams.containsKey("honeypotSection") ||
            requestParams.containsKey("honeypotEnabled") ||
            requestParams.containsKey("honeypotRandom")
    if (honeypotSectionPosted) {
      row.honeypotEnabled = param("honeypotEnabled") == "on"
      row.honeypotRandom = param("honeypotRandom") == "on"
      // "Do not secure forms on master server" - same checkbox semantics as the module switch.
      row.honeypotSkipMaster = param("honeypotSkipMaster") == "on"
      // The honeypot's own alert switch shares the checkbox semantics of the module switch: the
      // hidden `honeypotSection` marker makes "unchecked" persist as off.
      row.honeypotAlertEnabled = param("honeypotAlertEnabled") == "on"
    }
    param("honeypotScope")?.trim()?.takeIf { it.isNotBlank() }?.let { row.honeypotScope = it }
    param("honeypotFieldCount")?.trim()?.toIntOrNull()?.let {
      row.honeypotFieldCount = it.coerceIn(1, GuardianSettings.MAX_HONEYPOT_FIELDS)
    }
    param("honeypotMin")?.trim()?.toIntOrNull()?.let {
      row.honeypotMin = it.coerceIn(1, GuardianSettings.MAX_HONEYPOT_FIELDS)
    }
    param("honeypotMax")?.trim()?.toIntOrNull()?.let {
      row.honeypotMax = it.coerceIn(1, GuardianSettings.MAX_HONEYPOT_FIELDS)
    }
    // Independent honeypot alert configuration (mirrors the Friendly Captcha alert fields).
    param("honeypotAlertThreshold")?.trim()?.toIntOrNull()?.let {
      row.honeypotAlertThreshold = it
    }
    param("honeypotAlertWindowMinutes")?.trim()?.toIntOrNull()?.let {
      row.honeypotAlertWindowMinutes = it
    }
    param("honeypotAlertTo")?.trim()?.let { row.honeypotAlertTo = it }
    param("honeypotAlertFrom")?.trim()?.let { row.honeypotAlertFrom = it }
    param("honeypotAlertSubject")?.trim()?.let { row.honeypotAlertSubject = it }
    param("honeypotAlertBody")?.let { row.honeypotAlertBody = it }
    GuardianSettingsStore.persist(row)
    // Drop the short-lived DB read cache so the change is visible on the next form render.
    GuardianSettingsDbFallback.invalidate(row.mandantId)
  }

  /**
   * Resolves the request's mandant id. `getPluginClient()` is often null on GET requests, so it is
   * additionally resolved by `getClientId()` and, as a last resort, via reflection from the
   * benutzer (same proven order as the Friendly Captcha page).
   */
  private fun resolveMandantId(params: IPluginServletActionParams): Long {
    val direct = runCatching { params.pluginClient }.getOrNull()
    val directId =
        direct?.let { m -> runCatching { m.javaClass.getMethod("getId").invoke(m) as? Number }?.getOrNull()?.toLong() }
    if (directId != null && directId > 0L) {
      return directId
    }
    val clientId = runCatching { params.clientId }.getOrNull()
    if (clientId != null && clientId > 0L) {
      return clientId
    }
    val benutzerMandant = runCatching {
      val benutzer = params.benutzer
      val m = benutzer.javaClass.getMethod("getMandant").invoke(benutzer)
      m.javaClass.getMethod("getId").invoke(m) as? Number
    }.getOrNull()?.toLong()
    if (benutzerMandant != null && benutzerMandant > 0L) {
      return benutzerMandant
    }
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

  private fun renderPage(
      params: IPluginServletActionParams,
      locale: Locale,
      saved: Boolean,
      embedded: Boolean
  ): IPluginServletActionRetVal {
    val mandantId = resolveMandantId(params)
    val loaded = GuardianSettingsStore.load(mandantId)
    val settings = loaded.settings
    val fieldsDisabled = if (settings.honeypotEnabled) "" else " disabled"
    // Mail fields are editable only when the module AND its own alert switch are on. The client
    // script keeps this in sync live; these attributes are the no-JS fallback. The alert fields are
    // nullable on the entity (old rows can carry NULL after the column migration) — treat NULL as off.
    val mailFieldsEnabled = settings.honeypotEnabled && settings.honeypotAlertEnabled == true
    val mailDisabled = if (mailFieldsEnabled) "" else " disabled"
    val mailReadonly = if (mailFieldsEnabled) "" else " readonly"
    val scopeKey = GuardianSettingsStore.scopeKey(mandantId, loaded.inheritedFromSystem)
    val dashboard = GuardianDashboard.load(source = CodbiGuardianFailure.SOURCE_HONEYPOT)
    val contextPath = runCatching { params.contextPath }.getOrNull().orEmpty()
    val logoUrl =
        "$contextPath/plugin?name=Resource&Path=" +
            urlEncode("/com/github/xima_formcycle_entwicklerkreis/fc/plugin/codbi/Symbol_CodBi.svg")
    // TinyMCE lives in the plugin's Resource servlet (same bundle the Friendly Captcha page uses).
    val tinymceBase =
        "$contextPath/plugin?name=Resource&Path=" +
            urlEncode("/com/github/xima_formcycle_entwicklerkreis/fc/plugin/codbi/tinymce")
    val enabledChecked = if (settings.honeypotEnabled) " checked" else ""
    val alertChecked = if (settings.honeypotAlertEnabled == true) " checked" else ""
    val mailStateText =
        localize(
            if (settings.honeypotAlertEnabled == true) "codbi.config.mailSection.on"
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
      append("<title>").append(escapeHtml(localize("codbi.honeypot.title", locale))).append("</title>")
      append(STYLE)
      append("</head>")
      append("<body>")
      append("<div class=\"").append(configClass).append("\">")
      append("<div class=\"brand\">")
      append("<div class=\"brand-text\">")
      append("<span class=\"brand-title\">")
          .append(escapeHtml(localize("codbi.honeypot.brandTitle", locale)))
          .append("</span>")
      append("<p class=\"scope\">").append(escapeHtml(localize(scopeKey, locale))).append("</p>")
      append("</div>")
      append("<img src=\"").append(escapeHtml(logoUrl)).append("\" alt=\"CodBi\" title=\"CodBi\">")
      append("</div>")
      if (!embedded) {
        append("<h1>").append(escapeHtml(localize("codbi.honeypot.title", locale))).append("</h1>")
        append("<p class=\"sub\">").append(escapeHtml(localize("codbi.honeypot.subtitle", locale))).append("</p>")
      }
      append(savedFlash)
      append("<form method=\"post\" action=\"").append(escapeHtml(SERVLET_URL)).append("\">")
      append("<input type=\"hidden\" name=\"action\" value=\"save\">")
      // See GuardianConfigServletAction: marks that this page rendered the honeypot controls, so an
      // unchecked checkbox can be persisted as "off".
      append("<input type=\"hidden\" name=\"honeypotSection\" value=\"1\">")
      if (embedded) {
        append("<input type=\"hidden\" name=\"embed\" value=\"1\">")
      }

      // Module switch.
      append("<div class=\"check anim-row\" style=\"--i:0\">")
      append("<input type=\"checkbox\" id=\"honeypotEnabled\" name=\"honeypotEnabled\"")
      append(enabledChecked).append("> ")
      append("<label for=\"honeypotEnabled\">")
          .append(escapeHtml(localize("codbi.honeypot.enabled", locale)))
          .append("</label>")
      append("</div>")
      append("<p class=\"hint anim-row\" style=\"--i:1\">")
          .append(escapeHtml(localize("codbi.honeypot.enabled.hint", locale)))
          .append("</p>")

      // Scope dropdown.
      append("<div class=\"anim-row\" style=\"--i:2\">")
      append("<label for=\"honeypotScope\">")
          .append(escapeHtml(localize("codbi.config.scopeField", locale)))
          .append("</label>")
      appendScopeSelect(settings.honeypotScope, fieldsDisabled, locale)
      append("<p class=\"hint\">")
          .append(escapeHtml(localize("codbi.honeypot.scope.hint", locale)))
          .append("</p>")
      append("</div>")

      // "Do not secure forms on master server" - directly below the scope dropdown. Default ON: a
      // form opened on the master (editing/test/vorschau) gets no decoys and is not blocked, even
      // when it is published and the scope above would protect it.
      append("<div class=\"check\" style=\"margin-top:14px;\">")
      // Not disabled with the module switch on purpose: the control must always be posted, so
      // unchecking it can persist as OFF instead of being re-enabled by the next save.
      append("<input type=\"checkbox\" id=\"honeypotSkipMaster\" name=\"honeypotSkipMaster\"")
      append(if (settings.honeypotSkipMaster ?: true) " checked" else "")
      append("> ")
      append("<label for=\"honeypotSkipMaster\">")
          .append(escapeHtml(localize("codbi.config.skipMaster", locale)))
          .append("</label>")
      append("</div>")
      append("<p class=\"hint\">")
          .append(escapeHtml(localize("codbi.config.skipMaster.hint", locale)))
          .append("</p>")

      // Number of decoy fields: fixed count or a random count between min and max.
      append("<div class=\"anim-row count-block\" style=\"--i:3\">")
      append("<label for=\"honeypotFieldCount\">")
          .append(escapeHtml(localize("codbi.honeypot.fieldCount", locale)))
          .append("</label>")
      append("<input class=\"mail-field\" type=\"number\" id=\"honeypotFieldCount\" name=\"honeypotFieldCount\" min=\"1\" max=\"")
          .append(GuardianSettings.MAX_HONEYPOT_FIELDS)
          .append("\" step=\"1\"")
          .append(fieldsDisabled)
          .append(" value=\"").append(settings.honeypotFieldCount).append("\">")

      append("<div class=\"check\" style=\"margin-top:14px;\">")
      append("<input type=\"checkbox\" id=\"honeypotRandom\" name=\"honeypotRandom\"")
      append(if (settings.honeypotRandom) " checked" else "")
      append(fieldsDisabled)
      append("> ")
      append("<label for=\"honeypotRandom\">")
          .append(escapeHtml(localize("codbi.honeypot.random", locale)))
          .append("</label>")
      append("</div>")

      append("<div class=\"row\" style=\"margin-top:10px;\">")
      append("<div>")
      append("<label for=\"honeypotMin\">")
          .append(escapeHtml(localize("codbi.honeypot.random.min", locale)))
          .append("</label>")
      append("<input class=\"mail-field\" type=\"number\" id=\"honeypotMin\" name=\"honeypotMin\" min=\"1\" max=\"")
          .append(GuardianSettings.MAX_HONEYPOT_FIELDS)
          .append("\" step=\"1\"")
          .append(fieldsDisabled)
          .append(" value=\"").append(settings.honeypotMin).append("\">")
      append("</div>")
      append("<div>")
      append("<label for=\"honeypotMax\">")
          .append(escapeHtml(localize("codbi.honeypot.random.max", locale)))
          .append("</label>")
      append("<input class=\"mail-field\" type=\"number\" id=\"honeypotMax\" name=\"honeypotMax\" min=\"1\" max=\"")
          .append(GuardianSettings.MAX_HONEYPOT_FIELDS)
          .append("\" step=\"1\"")
          .append(fieldsDisabled)
          .append(" value=\"").append(settings.honeypotMax).append("\">")
      append("</div>")
      append("</div>")
      append("<p class=\"hint\">")
          .append(escapeHtml(localize("codbi.honeypot.fieldCount.hint", locale)))
          .append("</p>")
      append("</div>")

      // Independent mail notification (foldable, collapsed by default). Its switch, threshold,
      // window, recipients, sender and body are SEPARATE from the Friendly Captcha alert on the
      // captcha page; this channel is only evaluated for HONEYPOT blocks.
      append("<details class=\"mail anim-row\" style=\"--i:4\" data-state-on=\"")
          .append(escapeHtml(localize("codbi.config.mailSection.on", locale)))
          .append("\" data-state-off=\"")
          .append(escapeHtml(localize("codbi.config.mailSection.off", locale)))
          .append("\">")
      append("<summary>")
      append("<span>")
          .append(escapeHtml(localize("codbi.honeypot.mailSection", locale)))
          .append("</span>")
      append("<span class=\"badge")
          .append(if (settings.honeypotAlertEnabled == true) " on" else "")
          .append("\" id=\"mailState\">")
          .append(escapeHtml(mailStateText))
          .append("</span>")
      append("</summary>")

      // Alert switch.
      append("<div class=\"check\">")
      append("<input type=\"checkbox\" id=\"honeypotAlertEnabled\" name=\"honeypotAlertEnabled\"")
      append(alertChecked)
      if (!settings.honeypotEnabled) append(" disabled")
      append("> ")
      append("<label for=\"honeypotAlertEnabled\">")
          .append(escapeHtml(localize("codbi.honeypot.alertEnabled", locale)))
          .append("</label>")
      append("</div>")
      append("<p class=\"hint\">")
          .append(escapeHtml(localize("codbi.honeypot.alertEnabled.hint", locale)))
          .append("</p>")

      // Threshold + window side by side.
      append("<div class=\"row\">")
      append("<div>")
      append("<label for=\"honeypotAlertThreshold\">")
          .append(escapeHtml(localize("codbi.config.alertThreshold", locale)))
          .append("</label>")
      append("<input class=\"mail-field\" type=\"number\" id=\"honeypotAlertThreshold\" name=\"honeypotAlertThreshold\" min=\"1\" max=\"10000\" step=\"1\"")
          .append(mailDisabled)
          .append(" value=\"").append(settings.honeypotAlertThreshold ?: 0).append("\">")
      append("</div>")
      append("<div>")
      append("<label for=\"honeypotAlertWindowMinutes\">")
          .append(escapeHtml(localize("codbi.config.alertWindowMinutes", locale)))
          .append("</label>")
      append("<input class=\"mail-field\" type=\"number\" id=\"honeypotAlertWindowMinutes\" name=\"honeypotAlertWindowMinutes\" min=\"1\" max=\"10080\" step=\"1\"")
          .append(mailDisabled)
          .append(" value=\"").append(settings.honeypotAlertWindowMinutes ?: 60).append("\">")
      append("</div>")
      append("</div>")

      // To / From side by side.
      append("<div class=\"row\">")
      append("<div>")
      append("<label for=\"honeypotAlertTo\">")
          .append(escapeHtml(localize("codbi.config.alertTo", locale)))
          .append("<span class=\"req\">*</span></label>")
      append("<input class=\"mail-field\" type=\"text\" id=\"honeypotAlertTo\" name=\"honeypotAlertTo\" required")
          .append(mailDisabled)
          .append(" value=\"").append(escapeHtml(settings.honeypotAlertTo.orEmpty())).append("\">")
      append("</div>")
      append("<div>")
      append("<label for=\"honeypotAlertFrom\">")
          .append(escapeHtml(localize("codbi.config.alertFrom", locale)))
          .append("<span class=\"req\">*</span></label>")
      append("<input class=\"mail-field\" type=\"text\" id=\"honeypotAlertFrom\" name=\"honeypotAlertFrom\" required")
          .append(mailDisabled)
          .append(" value=\"").append(escapeHtml(settings.honeypotAlertFrom.orEmpty())).append("\">")
      append("</div>")
      append("</div>")

      // Subject.
      append("<div>")
      append("<label for=\"honeypotAlertSubject\">")
          .append(escapeHtml(localize("codbi.config.alertSubject", locale)))
          .append("<span class=\"req\">*</span></label>")
      append("<input class=\"mail-field\" type=\"text\" id=\"honeypotAlertSubject\" name=\"honeypotAlertSubject\" required")
          .append(mailDisabled)
          .append(" value=\"").append(escapeHtml(settings.honeypotAlertSubject.orEmpty())).append("\">")
      append("</div>")

      // Body (TinyMCE).
      append("<div>")
      append("<label for=\"honeypotAlertBody\">")
          .append(escapeHtml(localize("codbi.config.alertBody", locale)))
          .append("</label>")
      append("<textarea class=\"mail-field codbi-guardian-node__editor\" id=\"honeypotAlertBody\" name=\"honeypotAlertBody\" rows=\"10\"")
          .append(mailReadonly)
          .append(">")
          .append(escapeHtml(settings.honeypotAlertBody.orEmpty()))
          .append("</textarea>")
      append("<p class=\"hint\">")
          .append(escapeHtml(localize("codbi.config.alertBody.hint", locale)))
          .append("</p>")
      append("</div>")
      append("</details>")

      // Dashboard (read-only; the honeypot card belongs here).
      append("<div class=\"dashboard anim-row\" style=\"--i:5\">")
      renderDashboard(dashboard, locale, showHoneypotCard = true)
      append("</div>")

      append("<div class=\"actions anim-row\" style=\"--i:6\">")
      append("<button type=\"submit\" class=\"save\">")
          .append(escapeHtml(localize("codbi.config.save", locale)))
          .append("</button>")
      append("</div>")
      append("</form>")
      append("</div>")

      // The module switch gates every field; the random switch decides whether the fixed count or
      // the min/max range is editable; the alert switch gates the mail fields and the TinyMCE
      // editor. The dashboard stays read-only.
      append("<script>")
      append("(function(){")
      append("var tinymceBase = ").append(jsStringLiteral(tinymceBase)).append(";")
      append("var ready = { flag:false, loading:false, queue:[] };")
      append("var checkbox = document.getElementById('honeypotEnabled');")
      append("var scope = document.getElementById('honeypotScope');")
      append("var count = document.getElementById('honeypotFieldCount');")
      append("var random = document.getElementById('honeypotRandom');")
      append("var min = document.getElementById('honeypotMin');")
      append("var max = document.getElementById('honeypotMax');")
      append("var alertCheckbox = document.getElementById('honeypotAlertEnabled');")
      append("var mailDetails = document.querySelector('details.mail');")
      append("var mailState = document.getElementById('mailState');")
      append("var editorArea = document.querySelector('textarea.codbi-guardian-node__editor');")
      append("function mailEnabled(){ return !!(checkbox && checkbox.checked && alertCheckbox && alertCheckbox.checked); }")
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
      append("function apply(){")
      append("  var on = !!(checkbox && checkbox.checked);")
      append("  var useRandom = on && !!(random && random.checked);")
      append("  var mailOn = mailEnabled();")
      append("  if (scope) { scope.disabled = !on; }")
      append("  if (random) { random.disabled = !on; }")
      append("  if (count) { count.disabled = !on || useRandom; }")
      append("  if (min) { min.disabled = !useRandom; }")
      append("  if (max) { max.disabled = !useRandom; }")
      append("  if (alertCheckbox) { alertCheckbox.disabled = !on; }")
      // Scoped to the foldable mail section: the decoy-count inputs also carry `mail-field` for the
      // shared styling, but they are governed by the module/random switches above.
      append("  var fields = document.querySelectorAll('.codbi-config details.mail .mail-field');")
      append("  for (var i=0;i<fields.length;i++){ fields[i].disabled = !mailOn; }")
      append("  if (editorArea) { editorArea.readOnly = !mailOn; }")
      append("  if (window.tinymce && editorArea) { var ed = window.tinymce.get(editorArea.id); if (ed) { setEditorReadonly(ed, !mailOn); } }")
      append("  if (mailState && mailDetails) {")
      append("    var stateOn = !!(alertCheckbox && alertCheckbox.checked);")
      append("    mailState.textContent = stateOn ? mailDetails.getAttribute('data-state-on') : mailDetails.getAttribute('data-state-off');")
      append("    if (stateOn) { mailState.classList.add('on'); } else { mailState.classList.remove('on'); }")
      append("  }")
      append("}")
      append("if (checkbox) { checkbox.addEventListener('change', apply); }")
      append("if (random) { random.addEventListener('change', apply); }")
      append("if (alertCheckbox) { alertCheckbox.addEventListener('change', apply); }")
      append("apply();")
      // TinyMCE for the mail body, loaded lazily from the plugin Resource servlet (same bundle the
      // Friendly Captcha page uses).
      append("function initEditor(attempt) {")
      append("  if (!window.tinymce || !ready.flag) { if (attempt<20) { setTimeout(function(){initEditor(attempt+1);},250); } return; }")
      append("  if (!editorArea || editorArea.getAttribute('data-codbi-tinymce')) return;")
      append("  try { var existing = window.tinymce.get(); if (existing) { existing.forEach(function(e){ var el=e.getElement(); if(!el||!document.body.contains(el)) e.remove(); }); } } catch(e){}")
      append("  editorArea.setAttribute('data-codbi-tinymce','true');")
      append("  try {")
      append("    var r = window.tinymce.init({")
      append("      target: editorArea,")
      append("      license_key:'gpl', promotion:false, branding:false,")
      append("      readonly: !mailEnabled(),")
      append("      menubar:'edit view insert format tools table help', height:320, min_height:240, width:'100%',")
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
      append("ensure(function(){}); if (editorArea) { initEditor(0); }")
      append("})();")
      append("</script>")
      append("</body>")
      append("</html>")
    }

    val response = ServletResponse(EResponseType.HTML, html)
    response.encoding = StandardCharsets.UTF_8.name()
    return PluginServletActionRetVal(response)
  }

  private fun StringBuilder.appendScopeSelect(value: String?, disabledAttr: String, locale: Locale) {
    val selected =
        CodbiFormProtectionScope.fromWire(value).takeIf { it != CodbiFormProtectionScope.OFF }
            ?: CodbiFormProtectionScope.ALL_FORMS
    append("<select id=\"honeypotScope\" name=\"honeypotScope\"").append(disabledAttr).append(">")
    for ((wire, key) in SCOPE_OPTIONS) {
      append("<option value=\"").append(wire).append("\"")
      if (wire == selected.wireValue) append(" selected")
      append(">").append(escapeHtml(localize(key, locale))).append("</option>")
    }
    append("</select>")
  }

  private fun StringBuilder.renderDashboard(
      stats: GuardianDashboardStats,
      locale: Locale,
      showHoneypotCard: Boolean,
  ) {
    append("<h2>").append(escapeHtml(localize("codbi.honeypot.dashboard.title", locale))).append("</h2>")
    append("<p class=\"hint\">")
        .append(escapeHtml(localize("codbi.config.dashboard.hint", locale)))
        .append("</p>")
    if (stats.isEmpty) {
      append("<p class=\"hint\">")
          .append(escapeHtml(localize("codbi.config.dashboard.empty", locale)))
          .append("</p>")
      return
    }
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
    if (showHoneypotCard) {
      card(stats.honeypot24h, "codbi.config.dashboard.honeypot", "codbi.config.dashboard.honeypot.tip")
    }
    append("</div>")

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

  private fun redirectPage(
      params: IPluginServletActionParams,
      embedded: Boolean
  ): IPluginServletActionRetVal {
    val contextPath = runCatching { params.contextPath }.getOrNull().orEmpty()
    val location =
        contextPath + "/" + SERVLET_URL + if (embedded) "&embed=1" else ""
    val response = ServletResponse(EResponseType.HTML, "")
    response.httpStatusCode = 302
    response.addHttpHeader("Location", location)
    return PluginServletActionRetVal(response)
  }

  private fun isEmbedded(params: IPluginServletActionParams): Boolean {
    val raw = params.requestParameters["embed"]?.firstOrNull()?.trim().orEmpty()
    return raw == "1" || raw.equals("true", ignoreCase = true)
  }

  private fun htmlResponse(html: String): IPluginServletActionRetVal {
    val response = ServletResponse(EResponseType.HTML, html)
    response.encoding = StandardCharsets.UTF_8.name()
    return PluginServletActionRetVal(response)
  }

  private fun escapeHtml(value: String): String =
      value
          .replace("&", "&" + "amp;")
          .replace("<", "&" + "lt;")
          .replace(">", "&" + "gt;")
          .replace("\"", "&" + "quot;")
          .replace("'", "&" + "#" + "39;")

  /** Quotes a value as a JavaScript string literal (for the inline config script). */
  private fun jsStringLiteral(value: String): String =
      "\"" + value.replace("\\", "\\\\").replace("\"", "\\\"").replace("'", "\\'") + "\""

  private fun urlEncode(value: String): String =
      java.net.URLEncoder.encode(value, StandardCharsets.UTF_8.name()).replace("+", "%20")

  companion object {
    /** Action name used to reach this servlet (and its form/iframe) from the backend page. */
    const val SERVLET_ACTION_NAME: String = "CodBi_GuardianHoneypotConfig"

    /**
     * Portal page rendered inside the backend frame. FORMCYCLE registers only one portal page per
     * menu folder, so both module leaves share `guardian-config.xhtml`, which switches between the
     * two configuration servlets with a tab bar.
     */
    const val PAGE_TARGET_URL: String = GuardianConfigServletAction.PAGE_TARGET_URL

    /** Relative URL of the servlet action. */
    const val MENU_TARGET_URL: String = "plugin?name=CodBi_GuardianHoneypotConfig"

    private const val SERVLET_URL: String = MENU_TARGET_URL

    private val SCOPE_OPTIONS: List<Pair<String, String>> =
        listOf(
            CodbiFormProtectionScope.ALL_FORMS.wireValue to "codbi.config.scope.all",
            CodbiFormProtectionScope.PUBLISHED_ONLY.wireValue to "codbi.config.scope.published",
            CodbiFormProtectionScope.INTERNAL_ONLY.wireValue to "codbi.config.scope.internal")

    /** Shared page styling (mirrors the Friendly Captcha page, without the TinyMCE rules). */
    private val STYLE: String =
        """
        <style>
        .codbi-config { max-width: 860px; margin: 24px auto; font: 14px/1.5 system-ui,-apple-system,'Segoe UI',sans-serif; color:#1f2933; padding:0 16px; }
        .codbi-config--embedded { max-width: none; margin: 0; padding: 12px 16px 24px; }
        .codbi-config h1 { font-size: 22px; margin: 8px 0 4px; }
        .codbi-config .sub { color:#616e7c; margin-bottom: 24px; }
        .codbi-config .flash { background:#d1fae5; border:1px solid #34d399; color:#065f46; padding:10px 14px; border-radius:6px; margin-bottom:16px; }
        .codbi-config .brand { display:flex; align-items:center; justify-content:space-between; gap:16px; margin:0; position:sticky; top:0; z-index:10; background:#fff; padding:8px 0; }
        .codbi-config .brand::after { content:""; position:absolute; left:0; right:0; bottom:-18px; height:18px; background:linear-gradient(to bottom, #fff 0%, rgba(255,255,255,0) 100%); pointer-events:none; }
        .codbi-config .brand-text { min-width:0; }
        .codbi-config .brand-title { display:block; font-size:30px; font-weight:600; color:#1f2933; line-height:1.2; animation:codbiHeaderIn 1s ease-out both; }
        .codbi-config .brand img { display:block; width:140px; height:auto; flex:0 0 auto; animation:codbiLogoIn .5s ease-out both; }
        .codbi-config .scope { color:#616e7c; margin:1em 0 0; }
        .codbi-config .anim-row { opacity:0; animation:codbiRise .5s ease-out forwards; animation-delay:calc(var(--i, 0) * .25s); }
        @keyframes codbiHeaderIn { from { opacity:0; transform:translateX(-24px); } to { opacity:1; transform:translateX(0); } }
        @keyframes codbiLogoIn { from { opacity:0; transform:scale(1.1); } to { opacity:1; transform:scale(1); } }
        @keyframes codbiRise { from { opacity:0; transform:translateY(14px); } to { opacity:1; transform:translateY(0); } }
        @media (prefers-reduced-motion: reduce) { .codbi-config .anim-row, .codbi-config .brand-title, .codbi-config .brand img { animation:none; opacity:1; transform:none; } }
        .codbi-config label { display:block; font-weight:600; margin:18px 0 6px; }
        .codbi-config .req { color:darkorange; }
        .codbi-config .check label { display:inline; margin:0; }
        .codbi-config select, .codbi-config input[type=text], .codbi-config input[type=number] { width:100%; box-sizing:border-box; padding:8px 10px; border:2px solid darkorange; border-radius:6px; font:inherit; }
        .codbi-config select:disabled, .codbi-config input:disabled { background:#f5f7fa; color:#9aa5b1; cursor:not-allowed; }
        .codbi-config .row { display:flex; gap:24px; }
        .codbi-config .row > div { flex:1; }
        .codbi-config input[type=checkbox] { appearance:none; -webkit-appearance:none; width:18px; height:18px; margin:0 6px 0 0; border:2px solid darkorange; border-radius:4px; background:#fff; vertical-align:middle; cursor:pointer; }
        .codbi-config input[type=checkbox]:checked { background:darkorange; box-shadow:inset 0 0 0 3px #fff; }
        .codbi-config .hint { font-size:12px; color:#7b8794; margin-top:-4px; }
        .codbi-config .actions { margin-top:24px; }
        .codbi-config .save { background:#1976d2; color:#fff; border:0; border-radius:6px; padding:10px 22px; font-size:14px; cursor:pointer; }
        .codbi-config .save:hover { background:#1565c0; }
        .codbi-config textarea { width:100%; box-sizing:border-box; padding:8px 10px; border:2px solid darkorange; border-radius:6px; font:inherit; }
        .codbi-config textarea[readonly] { background:#f5f7fa; color:#9aa5b1; cursor:not-allowed; }
        .codbi-config .tox-tinymce { border:2px solid darkorange !important; border-radius:6px; }
        .codbi-config .tox-tinymce.codbi-editor-locked { opacity:.65; }
        .codbi-config .tox-tinymce.codbi-editor-locked, .codbi-config .tox-tinymce.codbi-editor-locked .tox-edit-area__iframe { pointer-events:none; }
        .codbi-config details.mail { margin-top:22px; border:1px solid #d9e2ec; border-radius:8px; padding:0 16px 16px; background:#fbfcfe; }
        .codbi-config details.mail > summary { cursor:pointer; font-weight:600; padding:14px 0; list-style:none; display:flex; align-items:center; gap:10px; }
        .codbi-config details.mail > summary::-webkit-details-marker { display:none; }
        .codbi-config details.mail > summary::before { content:'\25B8'; color:#1976d2; transition:transform .15s ease; }
        .codbi-config details.mail[open] > summary::before { transform:rotate(90deg); }
        .codbi-config .badge { font-size:11px; font-weight:600; padding:2px 8px; border-radius:10px; background:#e4e7eb; color:#52606d; }
        .codbi-config .badge.on { background:#d1fae5; color:#065f46; }
        .codbi-config .dashboard { margin-top:28px; padding-top:8px; border-top:1px solid #e4e7eb; }
        .codbi-config .dashboard h2 { font-size:16px; margin:12px 0 4px; }
        .codbi-config .dash-grid { display:flex; flex-wrap:wrap; gap:12px; margin:14px 0; }
        .codbi-config .dash-card { flex:1 1 130px; background:#fff; border:1px solid #d9e2ec; border-radius:8px; padding:10px 12px; box-shadow:0 1px 3px rgba(16,24,40,.12), 0 1px 2px rgba(16,24,40,.08); cursor:help; }
        .codbi-config details.topforms { margin:18px 0 0; border:1px solid #d9e2ec; border-radius:8px; padding:0 14px 12px; background:#fbfcfe; }
        .codbi-config details.topforms > summary { cursor:pointer; font-weight:600; padding:10px 0; list-style:none; }
        .codbi-config details.topforms > summary::-webkit-details-marker { display:none; }
        .codbi-config details.topforms > summary::before { content:'\25B8'; color:#1976d2; margin-right:8px; display:inline-block; transition:transform .15s ease; }
        .codbi-config details.topforms[open] > summary::before { transform:rotate(90deg); }
        .codbi-config .dash-value { display:block; font-size:22px; font-weight:700; color:#1f2933; }
        .codbi-config .dash-label { display:block; font-size:12px; color:#7b8794; }
        .codbi-config table.dash { width:100%; border-collapse:collapse; font-size:13px; }
        .codbi-config table.dash th, .codbi-config table.dash td { text-align:left; padding:4px 6px; border-bottom:1px solid #eef2f6; }
        .codbi-config .spark { display:flex; align-items:flex-end; gap:3px; height:56px; margin-top:8px; }
        .codbi-config .spark span { flex:1; background:#bfdbfe; border-radius:2px 2px 0 0; min-height:2px; }
        /* Hour captions under the bars: same flex/gap as the bars, so every caption sits exactly
           beneath its column, centred. */
        .codbi-config .spark-hours { display:flex; gap:3px; margin-top:2px; }
        .codbi-config .spark-hours span { flex:1; text-align:center; font-size:9px; line-height:1.2; color:#6b7280; }
        </style>
        """.trimIndent()
  }
}
