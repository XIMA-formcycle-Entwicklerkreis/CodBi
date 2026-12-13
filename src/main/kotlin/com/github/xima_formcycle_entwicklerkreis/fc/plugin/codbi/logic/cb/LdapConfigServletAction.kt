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
 * Serves the **CodBi → LDAP** configuration page.
 *
 * Edits the two installation-wide LDAP query URLs used by the LDAP functionalities:
 * - `LDAP_URL` — the Formcycle LDAP query for the frontend/portal domain,
 * - `LDAP_URL_BACKEND` — the same query as reachable through the backend/admin domain.
 *
 * Values are stored system-wide in the generic [CodbiSetting] table (`mandant_id = 0`). A missing row
 * inherits the deployment plugin property; an empty field removes the row. The form runtime resolves
 * the matching URL per browser hostname (`resolveLdapUrl()`), and
 * [CodbiFormResourcesPlugin.getResources] reads these rows fresh on every form-resources request.
 *
 * @since 1.4.0
 */
class LdapConfigServletAction : IPluginServletAction {

  override fun getName(): String = SERVLET_ACTION_NAME

  override fun execute(params: IPluginServletActionParams): IPluginServletActionRetVal {
    val locale = runCatching { params.locale }.getOrNull() ?: Locale.ENGLISH
    val action = params.requestParameters["action"]?.firstOrNull()?.trim()?.lowercase().orEmpty()
    val embedded = isEmbedded(params)
    val mandantId = resolveMandantId(params)
    val contextPath = runCatching { params.contextPath }.getOrNull().orEmpty()
    return try {
      when (action) {
        "",
        "show" -> renderPage(locale, embedded, mandantId, contextPath)
        "save" -> {
          save(params, mandantId)
          redirectPage(params, embedded)
        }
        else ->
            htmlResponse(
                "<!doctype html><html lang=\"en\"><head><meta charset=\"utf-8\">" +
                    "<title>Unknown action</title></head><body><h1>Unknown action '" +
                    escapeHtml(action) +
                    "'</h1></body></html>")
      }
    } catch (x: Exception) {
      htmlResponse(
          "<!doctype html><html><head><meta charset=\"utf-8\"><title>" +
              escapeHtml(localize("codbi.ldap.error.title", locale)) +
              "</title></head><body><h1>" +
              escapeHtml(localize("codbi.ldap.error.title", locale)) +
              "</h1><p>" + escapeHtml(x.message ?: x.javaClass.simpleName) + "</p></body></html>")
    }
  }

  /**
   * Saves both URLs for [mandantId]; an empty field deletes the row and inherits the next layer
   * (system row, then plugin property).
   */
  private fun save(params: IPluginServletActionParams, mandantId: Long) {
    val requestParams = params.requestParameters
    fun param(name: String): String? = requestParams[name]?.firstOrNull()
    fun store(key: String, value: String?) {
      val trimmed = value?.trim().orEmpty()
      if (trimmed.isEmpty()) {
        CodbiSettingsStore.delete(mandantId, key)
      } else {
        CodbiSettingsStore.put(mandantId, key, trimmed)
      }
    }
    store(LDAP_URL_KEY, param("ldapUrl"))
    store(LDAP_URL_BACKEND_KEY, param("ldapUrlBackend"))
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

  private fun urlEncode(value: String): String =
      java.net.URLEncoder.encode(value, StandardCharsets.UTF_8.name()).replace("+", "%20")

  private fun renderPage(
      locale: Locale,
      embedded: Boolean,
      mandantId: Long,
      contextPath: String
  ): IPluginServletActionRetVal {
    val logoUrl =
        "$contextPath/plugin?name=Resource&Path=" +
            urlEncode("/com/github/xima_formcycle_entwicklerkreis/fc/plugin/codbi/Symbol_CodBi.svg")
    val storedUrl = CodbiSettingsStore.get(mandantId, LDAP_URL_KEY)
    val storedBackend = CodbiSettingsStore.get(mandantId, LDAP_URL_BACKEND_KEY)
    val effectiveUrl = LdapSettings.effectiveUrl(mandantId)
    val effectiveBackend = LdapSettings.effectiveUrlBackend(mandantId)
    val scopeKey =
        when {
          mandantId <= 0L -> "codbi.ldap.scope.system"
          storedUrl != null || storedBackend != null -> "codbi.ldap.scope.mandant"
          else -> "codbi.ldap.scope.inherited"
        }
    val configClass = if (embedded) "codbi-config codbi-config--embedded" else "codbi-config"

    val html = buildString {
      append("<!doctype html>")
      append("<html lang=\"").append(locale.language).append("\">")
      append("<head>")
      append("<meta charset=\"utf-8\">")
      append("<meta name=\"viewport\" content=\"width=device-width, initial-scale=1\">")
      append("<title>").append(escapeHtml(localize("codbi.ldap.title", locale))).append("</title>")
      append(STYLE)
      append("</head>")
      append("<body>")
      append("<div class=\"").append(configClass).append("\">")
      append("<div class=\"brand\"><div class=\"brand-text\">")
      append("<span class=\"brand-title\">")
          .append(escapeHtml(localize("codbi.ldap.brandTitle", locale)))
          .append("</span>")
      append("<p class=\"scope\">")
          .append(escapeHtml(localize(scopeKey, locale)))
          .append("</p></div>")
      append("<img src=\"").append(escapeHtml(logoUrl)).append("\" alt=\"CodBi\" title=\"CodBi\">")
      append("</div>")
      append("<h1 class=\"anim-row\" style=\"--i:0\">")
          .append(escapeHtml(localize("codbi.ldap.title", locale)))
          .append("</h1>")
      append("<p class=\"sub anim-row\" style=\"--i:1\">")
          .append(escapeHtml(localize("codbi.ldap.subtitle", locale)))
          .append("</p>")

      append("<form method=\"post\" action=\"").append(escapeHtml(SERVLET_URL)).append("\">")
      append("<input type=\"hidden\" name=\"action\" value=\"save\">")
      if (embedded) append("<input type=\"hidden\" name=\"embed\" value=\"1\">")

      append("<div class=\"section anim-row\" style=\"--i:2\"><h2 class=\"section-title\">")
          .append(escapeHtml(localize("codbi.ldap.section", locale)))
          .append("</h2></div>")
      append("<p class=\"hint\">")
          .append(escapeHtml(localize("codbi.ldap.hint", locale)))
          .append("</p>")

      append("<label for=\"ldapUrl\">")
          .append(escapeHtml(localize("codbi.ldap.url.label", locale)))
          .append("</label><input type=\"text\" id=\"ldapUrl\" name=\"ldapUrl\" value=\"")
          .append(escapeHtml(storedUrl.orEmpty()))
          .append("\"")
      if (effectiveUrl.isNotBlank()) {
        append(" placeholder=\"").append(escapeHtml(effectiveUrl)).append("\"")
      }
      append(">")
      append("<p class=\"hint\">").append(escapeHtml(localize("codbi.ldap.url.hint", locale))).append("</p>")

      append("<label for=\"ldapUrlBackend\">")
          .append(escapeHtml(localize("codbi.ldap.backend.label", locale)))
          .append("</label><input type=\"text\" id=\"ldapUrlBackend\" name=\"ldapUrlBackend\" value=\"")
          .append(escapeHtml(storedBackend.orEmpty()))
          .append("\"")
      if (effectiveBackend.isNotBlank()) {
        append(" placeholder=\"").append(escapeHtml(effectiveBackend)).append("\"")
      }
      append(">")
      append("<p class=\"hint\">").append(escapeHtml(localize("codbi.ldap.backend.hint", locale))).append("</p>")

      append("<div class=\"actions\"><button type=\"submit\" class=\"save\">")
          .append(escapeHtml(localize("codbi.ldap.save", locale)))
          .append("</button></div>")
      append("</form>")
      append("</div></body></html>")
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

  companion object {
    /** Servlet action name (`plugin?name=CodBi_LDAP`). */
    const val SERVLET_ACTION_NAME: String = "CodBi_LDAP"

    /** Portal page rendered inside the backend frame (shared Directories tab page). */
    const val PAGE_TARGET_URL: String = "protected/directories-config.xhtml"

    /** System-wide setting key for the frontend-domain LDAP URL. */
    private const val LDAP_URL_KEY: String = "LDAP_URL"

    /** System-wide setting key for the backend-domain LDAP URL. */
    private const val LDAP_URL_BACKEND_KEY: String = "LDAP_URL_BACKEND"

    private const val SERVLET_URL: String = "plugin?name=CodBi_LDAP"

    private val STYLE: String =
        """
        <style>
        .codbi-config { max-width: 760px; margin: 24px auto; font: 14px/1.5 system-ui,-apple-system,'Segoe UI',sans-serif; color:#1f2933; padding:0 16px; }
        .codbi-config--embedded { max-width: none; margin: 0; padding: 12px 16px 24px; }
        .codbi-config h1 { font-size: 22px; margin: 8px 0 4px; }
        .codbi-config .sub { color:#616e7c; margin-bottom: 24px; }
        .codbi-config .brand { display:flex; align-items:center; justify-content:space-between; gap:16px; margin:0; position:sticky; top:0; z-index:10; background:#fff; padding:8px 0; }
        .codbi-config .brand::after { content:""; position:absolute; left:0; right:0; bottom:-18px; height:18px; background:linear-gradient(to bottom, #fff 0%, rgba(255,255,255,0) 100%); pointer-events:none; }
        .codbi-config .brand-text { min-width:0; }
        .codbi-config::after { content:""; position:fixed; left:0; right:0; bottom:0; height:32px; background:linear-gradient(to top, #fff 0%, rgba(255,255,255,0) 100%); pointer-events:none; z-index:9; }
        .codbi-config .brand-title { display:block; font-size:30px; font-weight:600; color:#1f2933; line-height:1.2; animation:codbiHeaderIn 1s ease-out both; }
        .codbi-config .brand img { display:block; width:140px; height:auto; flex:0 0 auto; animation:codbiLogoIn .5s ease-out both; }
        .codbi-config .scope { color:#616e7c; margin:1em 0 0; }
        .codbi-config .anim-row { opacity:0; animation:codbiRise .5s ease-out forwards; animation-delay:calc(var(--i, 0) * .25s); }
        @keyframes codbiHeaderIn { from { opacity:0; transform:translateX(-24px); } to { opacity:1; transform:translateX(0); } }
        @keyframes codbiLogoIn { from { opacity:0; transform:scale(1.1); } to { opacity:1; transform:scale(1); } }
        @keyframes codbiRise { from { opacity:0; transform:translateY(14px); } to { opacity:1; transform:translateY(0); } }
        @media (prefers-reduced-motion: reduce) { .codbi-config .anim-row, .codbi-config .brand-title, .codbi-config .brand img { animation:none; opacity:1; transform:none; } }
        .codbi-config label { display:block; font-weight:600; margin:18px 0 6px; }
        .codbi-config input[type=text] { width:100%; box-sizing:border-box; padding:8px 10px; border:2px solid darkorange; border-radius:6px; font:inherit; }
        .codbi-config .hint { font-size:12px; color:#7b8794; margin:4px 0 10px; }
        .codbi-config .section { border-top:1px solid #e4e7eb; margin-top:24px; padding-top:16px; }
        .codbi-config .section-title { font-size:16px; font-weight:700; color:#1f2933; margin:0 0 4px; }
        .codbi-config .actions { margin-top:24px; }
        .codbi-config .save { background:#1976d2; color:#fff; border:0; border-radius:6px; padding:10px 22px; font:inherit; cursor:pointer; }
        .codbi-config .save:hover { background:#1565c0; }
        html::-webkit-scrollbar, body::-webkit-scrollbar { width:10px; height:10px; }
        html::-webkit-scrollbar-thumb, body::-webkit-scrollbar-thumb { background:darkorange; border-radius:5px; }
        html::-webkit-scrollbar-track, body::-webkit-scrollbar-track { background:#f0f0f0; }
        html { scrollbar-width:thin; scrollbar-color:darkorange #f0f0f0; }
        </style>
        """.trimIndent()
  }
}
