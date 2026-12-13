package com.github.xima_formcycle_entwicklerkreis.fc.plugin.codbi.logic.cb

import com.github.xima_formcycle_entwicklerkreis.fc.plugin.codbi.localize
import com.github.xima_formcycle_entwicklerkreis.fc.plugin.codbi.logic.bayVIS.auskunft.BayVisSettings
import de.xima.fc.interfaces.plugin.param.servlet.IPluginServletActionParams
import de.xima.fc.interfaces.plugin.retval.servlet.IPluginServletActionRetVal
import de.xima.fc.mdl.fdv.EResponseType
import de.xima.fc.mdl.response.ServletResponse
import de.xima.fc.plugin.interfaces.servlet.IPluginServletAction
import de.xima.fc.plugin.models.retval.servlet.PluginServletActionRetVal
import java.nio.charset.StandardCharsets
import java.util.Locale

/**
 * Serves the **CodBi → Verzeichnisse → BayVIS** configuration page.
 *
 * Edits the ten installation-wide BayVIS settings that used to be deployment plugin properties
 * only:
 *
 * Credentials
 * - `BayVIS_Benutzername` — username for the BayernPortal REST v3 login,
 * - `BayVIS_Passwort` — password for the same login.
 *
 * Caching
 * - `BayVIS_UpdateCycle` — hours after which a cached response is re-requested (also honoured by
 *   the `CodBi_Holidays_FeiertageDE` endpoint),
 * - `BayVIS_CacheSize` — ceiling of the bounded LRU response cache of the resource servlet.
 *
 * Endpoint overrides (each optional; unset keeps the built-in BayernPortal URL)
 * - `BayVIS_EP_Ansprechpartnerdetails`, `BayVIS_EP_Ansprechpartnerverzeichnis`,
 *   `BayVIS_EP_Behoerdendetails`, `BayVIS_EP_Behoerdenverzeichnis`, `BayVIS_EP_Gebaeudedetails`,
 *   `BayVIS_EP_Ressourcen`.
 *
 * Values are stored system-wide in the generic [CodbiSetting] table (`mandant_id = 0`). A missing
 * row inherits the deployment plugin property; an empty field removes the row. The runtime
 * ([BayVisSettings]) re-resolves these rows at the start of every BayVIS servlet request, so saved
 * changes apply without a plugin restart.
 *
 * @since 1.4.0
 */
class BayVisConfigServletAction : IPluginServletAction {

  /** Input type of a rendered field. */
  private enum class Kind {
    TEXT,
    PASSWORD,
    NUMBER
  }

  /**
   * One editable setting.
   *
   * @property parameter Name of the POST parameter carrying the value.
   * @property key `codbi_setting` / plugin-property key the value is stored under.
   * @property labelKey i18n key of the field label.
   * @property hintKey i18n key of the hint below the field.
   * @property kind Input type to render.
   * @property defaultValue Built-in default shown as the placeholder when nothing is configured.
   * @property maskInherited Whether an *inherited* (plugin property) value must be masked with dots
   *   instead of being rendered as the placeholder — used for credentials, which must never be
   *   readable on the page.
   */
  private data class Field(
      val parameter: String,
      val key: String,
      val labelKey: String,
      val hintKey: String,
      val kind: Kind = Kind.TEXT,
      val defaultValue: String? = null,
      val maskInherited: Boolean = false
  )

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
              escapeHtml(localize("codbi.bayvis.error.title", locale)) +
              "</title></head><body><h1>" +
              escapeHtml(localize("codbi.bayvis.error.title", locale)) +
              "</h1><p>" + escapeHtml(x.message ?: x.javaClass.simpleName) + "</p></body></html>")
    }
  }

  /**
   * Saves all ten settings for [mandantId]; an empty field deletes the row and inherits the next
   * layer (system row, then plugin property).
   */
  private fun save(params: IPluginServletActionParams, mandantId: Long) {
    val requestParams = params.requestParameters
    for (field in ALL_FIELDS) {
      val raw = requestParams[field.parameter]?.firstOrNull()
      // Passwords are stored verbatim: leading/trailing spaces may be significant.
      val value = if (field.kind == Kind.PASSWORD) raw.orEmpty() else raw?.trim().orEmpty()
      if (value.isEmpty()) {
        CodbiSettingsStore.delete(mandantId, field.key)
      } else {
        CodbiSettingsStore.put(mandantId, field.key, value)
      }
    }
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
    val stored = BayVisSettings.storedRows(mandantId)
    val systemRows =
        if (mandantId > 0L) BayVisSettings.storedRows(CodbiSettingsStore.SYSTEM_MANDANT_ID)
        else emptyMap()
    val scopeKey =
        when {
          mandantId <= 0L -> "codbi.bayvis.scope.system"
          stored.isNotEmpty() -> "codbi.bayvis.scope.mandant"
          else -> "codbi.bayvis.scope.inherited"
        }
    val configClass = if (embedded) "codbi-config codbi-config--embedded" else "codbi-config"

    val html = buildString {
      append("<!doctype html>")
      append("<html lang=\"").append(locale.language).append("\">")
      append("<head>")
      append("<meta charset=\"utf-8\">")
      append("<meta name=\"viewport\" content=\"width=device-width, initial-scale=1\">")
      append("<title>").append(escapeHtml(localize("codbi.bayvis.title", locale))).append("</title>")
      append(STYLE)
      append("</head>")
      append("<body>")
      append("<div class=\"").append(configClass).append("\">")
      append("<div class=\"brand\"><div class=\"brand-text\">")
      append("<span class=\"brand-title\">")
          .append(escapeHtml(localize("codbi.bayvis.brandTitle", locale)))
          .append("</span>")
      append("<p class=\"scope\">")
          .append(escapeHtml(localize(scopeKey, locale)))
          .append("</p></div>")
      append("<img src=\"").append(escapeHtml(logoUrl)).append("\" alt=\"CodBi\" title=\"CodBi\">")
      append("</div>")
      append("<h1 class=\"anim-row\" style=\"--i:0\">")
          .append(escapeHtml(localize("codbi.bayvis.title", locale)))
          .append("</h1>")
      append("<p class=\"sub anim-row\" style=\"--i:1\">")
          .append(escapeHtml(localize("codbi.bayvis.subtitle", locale)))
          .append("</p>")

      append("<form method=\"post\" action=\"").append(escapeHtml(SERVLET_URL)).append("\" autocomplete=\"off\">")
      append("<input type=\"hidden\" name=\"action\" value=\"save\">")
      if (embedded) append("<input type=\"hidden\" name=\"embed\" value=\"1\">")

      SECTIONS.forEachIndexed { index, section ->
        val sectionKey = section.first
        val sectionFields = section.second
        append("<div class=\"section anim-row\" style=\"--i:")
            .append(index + 2)
            .append("\"><h2 class=\"section-title\">")
            .append(escapeHtml(localize(sectionKey, locale)))
            .append("</h2></div>")
        if (index == 0) {
          append("<p class=\"hint\">")
              .append(escapeHtml(localize("codbi.bayvis.hint", locale)))
              .append("</p>")
        }
        for (field in sectionFields) {
          appendField(field, stored[field.key], systemRows, locale)
        }
      }

      append("<div class=\"actions\"><button type=\"submit\" class=\"save\">")
          .append(escapeHtml(localize("codbi.bayvis.save", locale)))
          .append("</button></div>")
      append("</form>")
      append("</div></body></html>")
    }

    val response = ServletResponse(EResponseType.HTML, html)
    response.encoding = StandardCharsets.UTF_8.name()
    return PluginServletActionRetVal(response)
  }

  /**
   * Appends one labelled input plus its hint. The placeholder shows the value that would apply — or
   * a row of dots for an inherited credential, whose value must never be readable on the page.
   */
  private fun StringBuilder.appendField(
      field: Field,
      storedValue: String?,
      systemRows: Map<String, String?>,
      locale: Locale
  ) {
    val inherited = storedValue.isNullOrBlank()
    val effective =
        if (inherited) {
          systemRows[field.key]?.takeIf { it.isNotBlank() }
              ?: BayVisSettings.pluginValue(field.key)
              ?: field.defaultValue.orEmpty()
        } else {
          storedValue.orEmpty()
        }
    val masked = inherited && field.maskInherited && effective.isNotBlank()
    val inputType =
        when (field.kind) {
          Kind.PASSWORD -> "password"
          Kind.NUMBER -> "number"
          Kind.TEXT -> "text"
        }

    append("<label for=\"").append(field.parameter).append("\">")
        .append(escapeHtml(localize(field.labelKey, locale)))
        .append("</label>")
    append("<input type=\"").append(inputType).append("\" id=\"").append(field.parameter)
        .append("\" name=\"").append(field.parameter).append("\" value=\"")
        .append(escapeHtml(storedValue.orEmpty()))
        .append("\"")
    if (masked) {
      append(" placeholder=\"").append(MASKED_PLACEHOLDER).append("\"")
    } else if (effective.isNotBlank()) {
      append(" placeholder=\"").append(escapeHtml(effective)).append("\"")
    }
    if (field.kind == Kind.NUMBER) {
      append(" min=\"1\"")
    }
    if (field.kind == Kind.PASSWORD) {
      append(" autocomplete=\"new-password\"")
    }
    append(">")
    append("<p class=\"hint\">")
        .append(escapeHtml(localize(field.hintKey, locale)))
        .append("</p>")
    if (masked) {
      append("<p class=\"hint\">")
          .append(escapeHtml(localize("codbi.bayvis.inherited.hidden", locale)))
          .append("</p>")
    }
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
    /** Servlet action name (`plugin?name=CodBi_BayVISConfig`). */
    const val SERVLET_ACTION_NAME: String = "CodBi_BayVISConfig"

    /** Portal page rendered inside the backend frame (shared Directories tab page). */
    const val PAGE_TARGET_URL: String = "protected/directories-config.xhtml"

    private const val SERVLET_URL: String = "plugin?name=CodBi_BayVISConfig"

    /**
     * Dots rendered instead of an inherited credential. Written as HTML entities so the actual
     * plugin-property value never appears anywhere in the page source.
     */
    private const val MASKED_PLACEHOLDER: String =
        "&#8226;&#8226;&#8226;&#8226;&#8226;&#8226;&#8226;&#8226;"

    /** Credentials section. */
    private val CREDENTIAL_FIELDS: List<Field> =
        listOf(
            Field(
                parameter = "bayvisUsername",
                key = BayVisSettings.USERNAME_KEY,
                labelKey = "codbi.bayvis.username.label",
                hintKey = "codbi.bayvis.username.hint",
                maskInherited = true),
            Field(
                parameter = "bayvisPassword",
                key = BayVisSettings.PASSWORD_KEY,
                labelKey = "codbi.bayvis.password.label",
                hintKey = "codbi.bayvis.password.hint",
                kind = Kind.PASSWORD,
                maskInherited = true))

    /** Caching section. */
    private val CACHE_FIELDS: List<Field> =
        listOf(
            Field(
                parameter = "bayvisUpdateCycle",
                key = BayVisSettings.UPDATE_CYCLE_KEY,
                labelKey = "codbi.bayvis.updateCycle.label",
                hintKey = "codbi.bayvis.updateCycle.hint",
                kind = Kind.NUMBER,
                defaultValue = BayVisSettings.DEFAULT_UPDATE_CYCLE_HOURS.toString()),
            Field(
                parameter = "bayvisCacheSize",
                key = BayVisSettings.CACHE_SIZE_KEY,
                labelKey = "codbi.bayvis.cacheSize.label",
                hintKey = "codbi.bayvis.cacheSize.hint",
                kind = Kind.NUMBER,
                defaultValue = BayVisSettings.DEFAULT_CACHE_SIZE.toString()))

    /** Endpoint override section. */
    private val ENDPOINT_FIELDS: List<Field> =
        listOf(
            Field(
                parameter = "bayvisEpAnsprechpartnerdetails",
                key = BayVisSettings.ENDPOINT_ANSPRECHPARTNERDETAILS,
                labelKey = "codbi.bayvis.epAnsprechpartnerdetails.label",
                hintKey = "codbi.bayvis.ep.hint",
                defaultValue = BayVisSettings.DEFAULT_URL_ANSPRECHPARTNERDETAILS),
            Field(
                parameter = "bayvisEpAnsprechpartnerverzeichnis",
                key = BayVisSettings.ENDPOINT_ANSPRECHPARTNERVERZEICHNIS,
                labelKey = "codbi.bayvis.epAnsprechpartnerverzeichnis.label",
                hintKey = "codbi.bayvis.ep.hint",
                defaultValue = BayVisSettings.DEFAULT_URL_ANSPRECHPARTNERVERZEICHNIS),
            Field(
                parameter = "bayvisEpBehoerdendetails",
                key = BayVisSettings.ENDPOINT_BEHOERDENDETAILS,
                labelKey = "codbi.bayvis.epBehoerdendetails.label",
                hintKey = "codbi.bayvis.ep.hint",
                defaultValue = BayVisSettings.DEFAULT_URL_BEHOERDENDETAILS),
            Field(
                parameter = "bayvisEpBehoerdenverzeichnis",
                key = BayVisSettings.ENDPOINT_BEHOERDENVERZEICHNIS,
                labelKey = "codbi.bayvis.epBehoerdenverzeichnis.label",
                hintKey = "codbi.bayvis.ep.hint",
                defaultValue = BayVisSettings.DEFAULT_URL_BEHOERDENVERZEICHNIS),
            Field(
                parameter = "bayvisEpGebaeudedetails",
                key = BayVisSettings.ENDPOINT_GEBAEUDEDETAILS,
                labelKey = "codbi.bayvis.epGebaeudedetails.label",
                hintKey = "codbi.bayvis.ep.hint",
                defaultValue = BayVisSettings.DEFAULT_URL_GEBAEUDEDETAILS),
            Field(
                parameter = "bayvisEpRessourcen",
                key = BayVisSettings.ENDPOINT_RESSOURCEN,
                labelKey = "codbi.bayvis.epRessourcen.label",
                hintKey = "codbi.bayvis.ep.hint",
                defaultValue = BayVisSettings.DEFAULT_URL_RESSOURCEN))

    /** All editable fields, in form order. */
    private val ALL_FIELDS: List<Field> = CREDENTIAL_FIELDS + CACHE_FIELDS + ENDPOINT_FIELDS

    /** Sections rendered on the page: i18n section key to its fields. */
    private val SECTIONS: List<Pair<String, List<Field>>> =
        listOf(
            "codbi.bayvis.section.credentials" to CREDENTIAL_FIELDS,
            "codbi.bayvis.section.cache" to CACHE_FIELDS,
            "codbi.bayvis.section.endpoints" to ENDPOINT_FIELDS)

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
        .codbi-config input[type=text], .codbi-config input[type=number], .codbi-config input[type=password] { width:100%; box-sizing:border-box; padding:8px 10px; border:2px solid darkorange; border-radius:6px; font:inherit; }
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
