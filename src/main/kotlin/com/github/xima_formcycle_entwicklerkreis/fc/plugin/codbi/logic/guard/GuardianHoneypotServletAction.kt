package com.github.xima_formcycle_entwicklerkreis.fc.plugin.codbi.logic.guard

import com.github.xima_formcycle_entwicklerkreis.fc.plugin.codbi.localize
import de.xima.fc.interfaces.plugin.param.servlet.IPluginServletActionParams
import de.xima.fc.interfaces.plugin.retval.servlet.IPluginServletActionRetVal
import de.xima.fc.mdl.fdv.EResponseType
import de.xima.fc.mdl.response.ServletResponse
import de.xima.fc.plugin.interfaces.servlet.IPluginServletAction
import de.xima.fc.plugin.models.retval.servlet.PluginServletActionRetVal
import java.nio.charset.StandardCharsets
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
    if (requestParams.containsKey("honeypotEnabled")) {
      row.honeypotEnabled = param("honeypotEnabled") == "on"
    }
    param("honeypotScope")?.trim()?.takeIf { it.isNotBlank() }?.let { row.honeypotScope = it }
    param("honeypotFieldCount")?.trim()?.toIntOrNull()?.let {
      row.honeypotFieldCount = it.coerceIn(1, GuardianSettings.MAX_HONEYPOT_FIELDS)
    }
    if (requestParams.containsKey("honeypotRandom")) {
      row.honeypotRandom = param("honeypotRandom") == "on"
    }
    param("honeypotMin")?.trim()?.toIntOrNull()?.let {
      row.honeypotMin = it.coerceIn(1, GuardianSettings.MAX_HONEYPOT_FIELDS)
    }
    param("honeypotMax")?.trim()?.toIntOrNull()?.let {
      row.honeypotMax = it.coerceIn(1, GuardianSettings.MAX_HONEYPOT_FIELDS)
    }
    GuardianSettingsStore.persist(row)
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
    val scopeKey = GuardianSettingsStore.scopeKey(mandantId, loaded.inheritedFromSystem)
    val dashboard = GuardianDashboard.load(source = CodbiGuardianFailure.SOURCE_HONEYPOT)
    val contextPath = runCatching { params.contextPath }.getOrNull().orEmpty()
    val logoUrl =
        "$contextPath/plugin?name=Resource&Path=" +
            urlEncode("/com/github/xima_formcycle_entwicklerkreis/fc/plugin/codbi/Symbol_CodBi.svg")
    val enabledChecked = if (settings.honeypotEnabled) " checked" else ""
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

      // Dashboard (read-only; the honeypot card belongs here).
      append("<div class=\"dashboard anim-row\" style=\"--i:4\">")
      renderDashboard(dashboard, locale, showHoneypotCard = true)
      append("</div>")

      append("<div class=\"actions anim-row\" style=\"--i:5\">")
      append("<button type=\"submit\" class=\"save\">")
          .append(escapeHtml(localize("codbi.config.save", locale)))
          .append("</button>")
      append("</div>")
      append("</form>")
      append("</div>")

      // The module switch gates every field; the random switch decides whether the fixed count or
      // the min/max range is editable. The dashboard stays read-only.
      append("<script>")
      append("(function(){")
      append("var checkbox = document.getElementById('honeypotEnabled');")
      append("var scope = document.getElementById('honeypotScope');")
      append("var count = document.getElementById('honeypotFieldCount');")
      append("var random = document.getElementById('honeypotRandom');")
      append("var min = document.getElementById('honeypotMin');")
      append("var max = document.getElementById('honeypotMax');")
      append("function apply(){")
      append("  var on = !!(checkbox && checkbox.checked);")
      append("  var useRandom = on && !!(random && random.checked);")
      append("  if (scope) { scope.disabled = !on; }")
      append("  if (random) { random.disabled = !on; }")
      append("  if (count) { count.disabled = !on || useRandom; }")
      append("  if (min) { min.disabled = !useRandom; }")
      append("  if (max) { max.disabled = !useRandom; }")
      append("}")
      append("if (checkbox) { checkbox.addEventListener('change', apply); }")
      append("if (random) { random.addEventListener('change', apply); }")
      append("apply();")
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
        .codbi-config .brand { display:flex; align-items:center; justify-content:space-between; gap:16px; margin:0; }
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
        </style>
        """.trimIndent()
  }
}
