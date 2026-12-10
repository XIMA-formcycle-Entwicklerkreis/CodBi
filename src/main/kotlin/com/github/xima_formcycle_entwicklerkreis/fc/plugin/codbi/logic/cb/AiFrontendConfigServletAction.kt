package com.github.xima_formcycle_entwicklerkreis.fc.plugin.codbi.logic.cb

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
 * Serves the **CodBi → AI → Frontend** configuration form (embedded in the backend frame via
 * `protected/ai-system-config.xhtml`).
 *
 * Edits a per-mandant [CodbiAiFrontendSettings] row — currently only the queue-position badge switch
 * (`AI_QueueBadge`). The deployment plugin property survives only as a fallback (mandant row >
 * system-wide row > plugin property > default).
 *
 * @since 1.2.0
 */
class AiFrontendConfigServletAction : IPluginServletAction {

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
              escapeHtml(localize("codbi.ai.frontend.error.title", locale)) +
              "</title></head><body><h1>" +
              escapeHtml(localize("codbi.ai.frontend.error.title", locale)) +
              "</h1><p>" + escapeHtml(x.message ?: x.javaClass.simpleName) + "</p></body></html>")
    }
  }

  /** Creates-or-updates the settings row for the resolved mandant. */
  private fun save(params: IPluginServletActionParams) {
    val mandantId = resolveMandantId(params)
    val row = AiFrontendSettingsStore.find(mandantId) ?: CodbiAiFrontendSettings(mandantId = mandantId)
    val requestParams = params.requestParameters
    fun param(name: String): String? = requestParams[name]?.firstOrNull()
    fun intOrNull(value: String?): Int? = value?.trim()?.toIntOrNull()

    row.queueBadgeEnabled = param("queueBadgeEnabled") == "on"

    // Brave Search section (tenant overrides). The API key is a secret: only typed to override, or
    // cleared via the checkbox; never echoed.
    row.braveSearchEnabled = param("braveSearchEnabled") == "on"
    if (requestParams.containsKey("braveSearchMaxResults")) {
      row.braveSearchMaxResults = intOrNull(param("braveSearchMaxResults"))
    }
    if (requestParams.containsKey("braveSearchFilterPresent") &&
        !AiSystemConfigProvider.braveSearchSystemFilterResults()) {
      row.braveSearchFilterResults = param("braveSearchFilterResults") == "on"
    }
    val braveKeyInput = param("braveSearchApiKey")?.trim().orEmpty()
    if (braveKeyInput.isNotEmpty()) {
      row.braveSearchApiKey = braveKeyInput
    } else if (param("clearBraveSearchApiKey") == "on") {
      row.braveSearchApiKey = null
    }
    AiFrontendSettingsStore.persist(row)
  }

  /** Resolves the request's mandant id (same proven order as the other AI config pages). */
  private fun resolveMandantId(params: IPluginServletActionParams): Long {
    val direct = runCatching { params.pluginClient }.getOrNull()
    val directId =
        direct?.let { m ->
          runCatching { m.javaClass.getMethod("getId").invoke(m) as? Number }?.getOrNull()?.toLong()
        }
    if (directId != null && directId > 0L) return directId
    val clientId = runCatching { params.clientId }.getOrNull()
    if (clientId != null && clientId > 0L) return clientId
    val benutzerMandant = runCatching {
      val benutzer = params.benutzer
      val m = benutzer.javaClass.getMethod("getMandant").invoke(benutzer)
      m.javaClass.getMethod("getId").invoke(m) as? Number
    }.getOrNull()?.toLong()
    if (benutzerMandant != null && benutzerMandant > 0L) return benutzerMandant
    val paramsMandant = runCatching {
      params.javaClass.getMethod("getMandant")
          .let { it.invoke(params) }
          ?.let { m -> m.javaClass.getMethod("getId").invoke(m) as? Number }
    }.getOrNull()?.toLong()
    if (paramsMandant != null && paramsMandant > 0L) return paramsMandant
    return 0L
  }

  private fun renderPage(
      params: IPluginServletActionParams,
      locale: Locale,
      saved: Boolean,
      embedded: Boolean
  ): IPluginServletActionRetVal {
    val mandantId = resolveMandantId(params)
    val own = AiFrontendSettingsStore.find(mandantId)
    val scopeKey = AiFrontendSettingsStore.scopeKey(mandantId, own == null && mandantId > 0L)
    val contextPath = runCatching { params.contextPath }.getOrNull().orEmpty()
    val logoUrl =
        "$contextPath/plugin?name=Resource&Path=" +
            urlEncode("/com/github/xima_formcycle_entwicklerkreis/fc/plugin/codbi/Symbol_CodBi.svg")

    val effectiveChecked = AiSystemConfigProvider.queueBadgeEnabledFor(mandantId)
    val checked = if (effectiveChecked) " checked" else ""
    // Brave Search effective values (tenant override on the Frontend page; the key is never echoed).
    val braveEnabled = AiSystemConfigProvider.braveSearchEnabledFor(mandantId)
    val braveSystemEnabled = AiSystemConfigProvider.braveSearchSystemEnabledFor()
    val braveMaxResults = AiSystemConfigProvider.braveSearchMaxResultsFor(mandantId)
    val braveFilterResults = AiSystemConfigProvider.braveSearchFilterResultsFor(mandantId)
    val braveFilterLocked = AiSystemConfigProvider.braveSearchSystemFilterResults()

    val savedFlash = if (saved) {
      "<div class=\"codbi-config-flash\">${escapeHtml(localize("codbi.ai.saved", locale))}</div>\n"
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
      append("<title>").append(escapeHtml(localize("codbi.ai.frontend.title", locale))).append("</title>")
      append(STYLE)
      append("</head>")
      append("<body>")
      append("<div class=\"").append(configClass).append("\">")
      append("<div class=\"brand\">")
      append("<div class=\"brand-text\">")
      append("<span class=\"brand-title\">")
          .append(escapeHtml(localize("codbi.ai.frontend.brandTitle", locale)))
          .append("</span>")
      append("<p class=\"scope\">").append(escapeHtml(localize(scopeKey, locale))).append("</p>")
      append("</div>")
      append("<img src=\"").append(escapeHtml(logoUrl)).append("\" alt=\"CodBi\" title=\"CodBi\">")
      append("</div>")
      if (!embedded) {
        append("<h1>").append(escapeHtml(localize("codbi.ai.frontend.title", locale))).append("</h1>")
        append("<p class=\"sub\">").append(escapeHtml(localize("codbi.ai.frontend.subtitle", locale))).append("</p>")
      }
      append(savedFlash)
      append("<form method=\"post\" action=\"").append(escapeHtml(SERVLET_URL)).append("\">")
      append("<input type=\"hidden\" name=\"action\" value=\"save\">")
      if (embedded) {
        append("<input type=\"hidden\" name=\"embed\" value=\"1\">")
      }

      append("<div class=\"check anim-row\" style=\"--i:0\">")
      append("<input type=\"checkbox\" id=\"queueBadgeEnabled\" name=\"queueBadgeEnabled\"")
      append(checked).append("> ")
      append("<label for=\"queueBadgeEnabled\">")
          .append(escapeHtml(localize("codbi.ai.frontend.queueBadge.label", locale)))
          .append("</label>")
      append("</div>")
      append("<p class=\"hint anim-row\" style=\"--i:1\">")
          .append(escapeHtml(localize("codbi.ai.frontend.queueBadge.hint", locale)))
          .append("</p>")

      // Brave Search section (per-tenant web-access configuration).
      append("<div class=\"section anim-row\" style=\"--i:2\">")
      append("<h2 class=\"section-title\">")
          .append(escapeHtml(localize("codbi.ai.brave.section", locale)))
          .append("</h2>")
      append("</div>")
      append("<div class=\"check anim-row\" style=\"--i:2\">")
      append("<input type=\"checkbox\" id=\"braveSearchEnabled\" name=\"braveSearchEnabled\"")
      if (braveEnabled) append(" checked")
      if (!braveSystemEnabled) append(" disabled")
      append("> ")
      append("<label for=\"braveSearchEnabled\">")
          .append(escapeHtml(localize("codbi.ai.brave.enabled.label", locale)))
          .append("</label>")
      append("</div>")
      append("<p class=\"hint anim-row\" style=\"--i:2\">")
          .append(escapeHtml(localize("codbi.ai.brave.enabled.hint", locale)))
          .append("</p>")
      append("<div id=\"braveSearchFields\" class=\"anim-row\" style=\"--i:3\">")
      append("<label for=\"braveSearchApiKey\">")
          .append(escapeHtml(localize("codbi.ai.brave.apiKey.label", locale)))
          .append("</label>")
      append("<input type=\"password\" id=\"braveSearchApiKey\" name=\"braveSearchApiKey\" "
          + "autocomplete=\"off\" placeholder=\"")
          .append(escapeHtml(localize("codbi.ai.brave.apiKey.placeholder", locale)))
          .append("\"")
      if (!braveEnabled) append(" disabled")
      append(">")
      append("<p class=\"hint\">")
          .append(escapeHtml(localize("codbi.ai.brave.apiKey.hint", locale)))
          .append("</p>")
      append("<div class=\"check\">")
      append("<input type=\"checkbox\" id=\"clearBraveSearchApiKey\" name=\"clearBraveSearchApiKey\"> ")
      append("<label for=\"clearBraveSearchApiKey\">")
          .append(escapeHtml(localize("codbi.ai.brave.clear.label", locale)))
          .append("</label>")
      append("</div>")
      append("<p class=\"hint\">")
          .append(escapeHtml(localize("codbi.ai.brave.clear.hint", locale)))
          .append("</p>")
      append("<label for=\"braveSearchMaxResults\">")
          .append(escapeHtml(localize("codbi.ai.brave.maxResults.label", locale)))
          .append("</label>")
      append("<input type=\"number\" id=\"braveSearchMaxResults\" name=\"braveSearchMaxResults\" "
          + "value=\"")
          .append(escapeHtml(own?.braveSearchMaxResults?.toString().orEmpty())).append("\"")
      append(" placeholder=\"").append(braveMaxResults).append("\"")
      if (!braveEnabled) append(" disabled")
      append(">")
      append("<p class=\"hint\">")
          .append(escapeHtml(localize("codbi.ai.brave.maxResults.hint", locale)))
          .append("</p>")
      append("<div class=\"check\">")
      append("<input type=\"hidden\" name=\"braveSearchFilterPresent\" value=\"1\">")
      append("<input type=\"checkbox\" id=\"braveSearchFilterResults\" "
          + "name=\"braveSearchFilterResults\"")
      if (braveFilterResults) append(" checked")
      if (braveFilterLocked) {
        append(" data-locked=\"1\" disabled")
      } else {
        append(" data-independent=\"1\"")
      }
      append("> ")
      append("<label for=\"braveSearchFilterResults\">")
          .append(escapeHtml(localize("codbi.ai.brave.filterResults.label", locale)))
          .append("</label>")
      append("</div>")
      append("<p class=\"hint\">")
          .append(escapeHtml(localize("codbi.ai.brave.filterResults.hint", locale)))
          .append("</p>")
      if (braveFilterLocked) {
        append("<p class=\"hint\">")
            .append(escapeHtml(localize("codbi.ai.brave.filterResults.locked.hint", locale)))
            .append("</p>")
      }
      append("</div>")
      append("<script>")
      append(
          "(function(){var cb=document.getElementById('braveSearchEnabled');" +
              "var fields=document.getElementById('braveSearchFields');" +
              "function sync(){var on=cb.checked;" +
              "[].forEach.call(fields.querySelectorAll('input'),function(i){" +
              "if(i.getAttribute('data-locked')==='1'){i.disabled=true;}" +
              "else if(i.getAttribute('data-independent')==='1'){/*keep as rendered*/}" +
              "else{i.disabled=!on;}});}" +
              "if(cb){sync();cb.addEventListener('change',sync);}})();")
      append("</script>")

      append("<div class=\"actions anim-row\" style=\"--i:2\">")
      append("<button type=\"submit\" class=\"save\">")
          .append(escapeHtml(localize("codbi.ai.save", locale)))
          .append("</button>")
      append("</div>")
      append("</form>")
      append("</div>")
      append("</body>")
      append("</html>")
    }

    val response = ServletResponse(EResponseType.HTML, html)
    response.encoding = StandardCharsets.UTF_8.name()
    return PluginServletActionRetVal(response)
  }

  private fun redirectPage(
      params: IPluginServletActionParams,
      embedded: Boolean
  ): IPluginServletActionRetVal {
    val contextPath = runCatching { params.contextPath }.getOrNull().orEmpty()
    val location = contextPath + "/" + SERVLET_URL + if (embedded) "&embed=1" else ""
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
    /** Action name used to reach this servlet from the backend page. */
    const val SERVLET_ACTION_NAME: String = "CodBi_AiFrontendConfig"

    private const val SERVLET_URL: String = "plugin?name=CodBi_AiFrontendConfig"

    /** Shared page styling (mirrors the other CodBi AI config pages). */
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
        .codbi-config .check label { display:inline; margin:0; }
        .codbi-config input[type=text] { width:100%; box-sizing:border-box; padding:8px 10px; border:2px solid darkorange; border-radius:6px; font:inherit; }
        .codbi-config input[type=checkbox] { appearance:none; -webkit-appearance:none; width:18px; height:18px; margin:0 6px 0 0; border:2px solid darkorange; border-radius:4px; background:#fff; vertical-align:middle; cursor:pointer; }
        .codbi-config input[type=checkbox]:checked { background:darkorange; box-shadow:inset 0 0 0 3px #fff; }
        .codbi-config .hint { font-size:12px; color:#7b8794; margin-top:-4px; }
        .codbi-config .actions { margin-top:24px; }
        .codbi-config .save { background:#1976d2; color:#fff; border:0; border-radius:6px; padding:10px 22px; font-size:14px; cursor:pointer; }
        .codbi-config .save:hover { background:#1565c0; }
        .codbi-config .section { border-top:1px solid #e4e7eb; margin-top:24px; padding-top:16px; }
        .codbi-config .section-title { font-size:16px; font-weight:700; color:#1f2933; margin:0 0 4px; }
        .codbi-config input[type=number], .codbi-config input[type=password] { width:100%; box-sizing:border-box; padding:8px 10px; border:2px solid darkorange; border-radius:6px; font:inherit; }
        .codbi-config input:disabled { background:#f5f7fa; color:#9aa5b1; cursor:not-allowed; }
        .codbi-config::after { content:""; position:fixed; left:0; right:0; bottom:0; height:32px; background:linear-gradient(to top, #fff 0%, rgba(255,255,255,0) 100%); pointer-events:none; z-index:9; }
        html::-webkit-scrollbar, body::-webkit-scrollbar { width:10px; height:10px; }
        html::-webkit-scrollbar-thumb, body::-webkit-scrollbar-thumb { background:darkorange; border-radius:5px; }
        html::-webkit-scrollbar-track, body::-webkit-scrollbar-track { background:#f0f0f0; }
        html { scrollbar-width:thin; scrollbar-color:darkorange #f0f0f0; }
        </style>
        """.trimIndent()
  }
}
