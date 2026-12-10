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
 * Serves the **CodBi → AI → Form Assistant** configuration form (embedded in the backend frame via
 * `protected/ai-system-config.xhtml`).
 *
 * Three sections: **Form Assistant** behaviour, **Workflow** limits and **Sensitive elements**. The
 * page edits a per-mandant [CodbiAiFormAssistantSettings] row; the deployment plugin properties
 * survive only as a fallback (mandant row > system-wide row > plugin property > default).
 *
 * @since 1.2.0
 */
class AiFormAssistantConfigServletAction : IPluginServletAction {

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
              escapeHtml(localize("codbi.ai.formAssistant.error.title", locale)) +
              "</title></head><body><h1>" +
              escapeHtml(localize("codbi.ai.formAssistant.error.title", locale)) +
              "</h1><p>" + escapeHtml(x.message ?: x.javaClass.simpleName) + "</p></body></html>")
    }
  }

  /** Creates-or-updates the settings row for the resolved mandant. */
  private fun save(params: IPluginServletActionParams) {
    val mandantId = resolveMandantId(params)
    val row =
        AiFormAssistantSettingsStore.find(mandantId)
            ?: CodbiAiFormAssistantSettings(mandantId = mandantId)
    val requestParams = params.requestParameters
    fun param(name: String): String? = requestParams[name]?.firstOrNull()
    fun blankToNull(value: String?): String? = value?.trim()?.takeIf { it.isNotEmpty() }
    fun intOrNull(value: String?): Int? = value?.trim()?.toIntOrNull()

    row.maxFormReruns = intOrNull(param("maxFormReruns"))
    row.reasoningEffort = blankToNull(param("reasoningEffort"))
    row.auxModel = blankToNull(param("auxModel"))
    row.promptCaching = blankToNull(param("promptCaching"))
    row.workflowExistingStructureCap = intOrNull(param("workflowExistingStructureCap"))
    row.workflowExistingStructurePreview = intOrNull(param("workflowExistingStructurePreview"))
    row.workflowDefaultFromEmail = blankToNull(param("workflowDefaultFromEmail"))
    // Sensitive elements: a non-empty CSV is an explicit list; an empty CSV with the empty-override
    // checkbox enforces an empty list; an empty CSV without the checkbox means "inherit".
    val logSensitiveCsv = param("logSensitiveElements")?.trim().orEmpty()
    if (logSensitiveCsv.isNotEmpty()) {
      row.logSensitiveElements = logSensitiveCsv
      row.logSensitiveElementsEmpty = null
    } else if (param("logSensitiveElementsEmpty") == "on") {
      row.logSensitiveElements = null
      row.logSensitiveElementsEmpty = true
    } else {
      row.logSensitiveElements = null
      row.logSensitiveElementsEmpty = null
    }

    AiFormAssistantSettingsStore.persist(row)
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
    val own = AiFormAssistantSettingsStore.find(mandantId)
    val scopeKey = AiFormAssistantSettingsStore.scopeKey(mandantId, own == null && mandantId > 0L)
    val contextPath = runCatching { params.contextPath }.getOrNull().orEmpty()
    val logoUrl =
        "$contextPath/plugin?name=Resource&Path=" +
            urlEncode("/com/github/xima_formcycle_entwicklerkreis/fc/plugin/codbi/Symbol_CodBi.svg")

    // Effective values (for placeholders / current state).
    val effMaxReruns = AiSystemConfigProvider.maxFormRerunsFor(mandantId)
    val effReasoning = AiSystemConfigProvider.reasoningEffortFor(mandantId).orEmpty()
    val effAuxModel = AiSystemConfigProvider.auxModelFor(mandantId).orEmpty()
    val effPromptCaching = AiSystemConfigProvider.promptCachingFor(mandantId)
    val effWfCap = AiSystemConfigProvider.workflowExistingStructureCapFor(mandantId)
    val effWfPreview = AiSystemConfigProvider.workflowExistingStructurePreviewFor(mandantId)
    val effWfFromEmail = AiSystemConfigProvider.workflowDefaultFromEmailFor(mandantId).orEmpty()
    val effSensitive = AiSystemConfigProvider.logSensitiveElementsFor(mandantId).joinToString(", ")
    fun str(selector: (CodbiAiFormAssistantSettings) -> String?): String =
        own?.let(selector).orEmpty()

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
      append("<title>").append(escapeHtml(localize("codbi.ai.formAssistant.title", locale))).append("</title>")
      append(STYLE)
      append("</head>")
      append("<body>")
      append("<div class=\"").append(configClass).append("\">")
      append("<div class=\"brand\">")
      append("<div class=\"brand-text\">")
      append("<span class=\"brand-title\">")
          .append(escapeHtml(localize("codbi.ai.formAssistant.brandTitle", locale)))
          .append("</span>")
      append("<p class=\"scope\">").append(escapeHtml(localize(scopeKey, locale))).append("</p>")
      append("</div>")
      append("<img src=\"").append(escapeHtml(logoUrl)).append("\" alt=\"CodBi\" title=\"CodBi\">")
      append("</div>")
      if (!embedded) {
        append("<h1>").append(escapeHtml(localize("codbi.ai.formAssistant.title", locale))).append("</h1>")
        append("<p class=\"sub\">").append(escapeHtml(localize("codbi.ai.formAssistant.subtitle", locale))).append("</p>")
      }
      append(savedFlash)
      append("<form method=\"post\" action=\"").append(escapeHtml(SERVLET_URL)).append("\">")
      append("<input type=\"hidden\" name=\"action\" value=\"save\">")
      if (embedded) {
        append("<input type=\"hidden\" name=\"embed\" value=\"1\">")
      }

      // region Form Assistant section
      section(localize("codbi.ai.formAssistant.section.assistant", locale))
      numberField(
          "maxFormReruns",
          str { it.maxFormReruns?.toString() ?: "" },
          effMaxReruns.toString(),
          localize("codbi.ai.formAssistant.maxFormReruns.label", locale))
      hint(localize("codbi.ai.formAssistant.maxFormReruns.hint", locale))
      textField(
          "reasoningEffort",
          str { it.reasoningEffort ?: "" },
          effReasoning,
          localize("codbi.ai.formAssistant.reasoningEffort.label", locale))
      hint(localize("codbi.ai.formAssistant.reasoningEffort.hint", locale))
      textField(
          "auxModel",
          str { it.auxModel ?: "" },
          effAuxModel,
          localize("codbi.ai.formAssistant.auxModel.label", locale))
      hint(localize("codbi.ai.formAssistant.auxModel.hint", locale))
      selectField(
          "promptCaching",
          str { it.promptCaching ?: "" },
          listOf("" to localize("codbi.ai.formAssistant.promptCaching.inherit", locale),
              "false" to "false",
              "true" to "true",
              "auto" to "auto"),
          localize("codbi.ai.formAssistant.promptCaching.label", locale))
      hint(localize("codbi.ai.formAssistant.promptCaching.hint", locale))
      // endregion

      // region Workflow section
      section(localize("codbi.ai.formAssistant.section.workflow", locale))
      numberField(
          "workflowExistingStructureCap",
          str { it.workflowExistingStructureCap?.toString() ?: "" },
          effWfCap.toString(),
          localize("codbi.ai.formAssistant.workflowExistingStructureCap.label", locale))
      hint(localize("codbi.ai.formAssistant.workflowExistingStructureCap.hint", locale))
      numberField(
          "workflowExistingStructurePreview",
          str { it.workflowExistingStructurePreview?.toString() ?: "" },
          effWfPreview.toString(),
          localize("codbi.ai.formAssistant.workflowExistingStructurePreview.label", locale))
      hint(localize("codbi.ai.formAssistant.workflowExistingStructurePreview.hint", locale))
      textField(
          "workflowDefaultFromEmail",
          str { it.workflowDefaultFromEmail ?: "" },
          effWfFromEmail,
          localize("codbi.ai.formAssistant.workflowDefaultFromEmail.label", locale))
      hint(localize("codbi.ai.formAssistant.workflowDefaultFromEmail.hint", locale))
      // endregion

      // region Sensitive elements section
      section(localize("codbi.ai.formAssistant.section.sensitive", locale))
      append("<label for=\"logSensitiveElements\">")
          .append(escapeHtml(localize("codbi.ai.formAssistant.logSensitiveElements.label", locale)))
          .append("</label>")
      append("<input type=\"text\" id=\"logSensitiveElements\" name=\"logSensitiveElements\" value=\"")
          .append(escapeHtml(str { it.logSensitiveElements ?: "" })).append("\"")
      if (effSensitive.isNotEmpty()) {
        append(" placeholder=\"").append(escapeHtml(effSensitive)).append("\"")
      }
      if (own?.logSensitiveElementsEmpty == true) append(" disabled")
      append(">")
      hint(localize("codbi.ai.formAssistant.logSensitiveElements.hint", locale))
      append("<div class=\"check\">")
      append("<input type=\"checkbox\" id=\"logSensitiveElementsEmpty\" "
          + "name=\"logSensitiveElementsEmpty\"")
      if (own?.logSensitiveElementsEmpty == true) append(" checked")
      if (!own?.logSensitiveElements.isNullOrBlank()) append(" disabled")
      append("> ")
      append("<label for=\"logSensitiveElementsEmpty\">")
          .append(
              escapeHtml(localize("codbi.ai.formAssistant.logSensitiveElements.empty.label", locale)))
          .append("</label>")
      append("</div>")
      hint(localize("codbi.ai.formAssistant.logSensitiveElements.empty.hint", locale))
      append("<script>")
      append(
          "(function(){var input=document.getElementById('logSensitiveElements');" +
              "var cb=document.getElementById('logSensitiveElementsEmpty');" +
              "function sync(){if(!cb||!input)return;" +
              "cb.disabled=(input.value.trim().length>0);input.disabled=cb.checked;}" +
              "if(input&&cb){input.addEventListener('input',sync);" +
              "cb.addEventListener('change',sync);}})();")
      append("</script>")
      // endregion

      append("<div class=\"actions anim-row\" style=\"--i:3\">")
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

  private fun StringBuilder.section(title: String) {
    append("<div class=\"section anim-row\"><h2 class=\"section-title\">")
        .append(escapeHtml(title))
        .append("</h2></div>")
  }

  private fun StringBuilder.hint(text: String) {
    append("<p class=\"hint\">").append(escapeHtml(text)).append("</p>")
  }

  private fun StringBuilder.check(name: String, checked: Boolean, label: String) {
    append("<div class=\"check anim-row\">")
    append("<input type=\"checkbox\" id=\"").append(name).append("\" name=\"").append(name).append("\"")
    if (checked) append(" checked")
    append("> ")
    append("<label for=\"").append(name).append("\">").append(escapeHtml(label)).append("</label>")
    append("</div>")
  }

  private fun StringBuilder.textField(name: String, value: String, placeholder: String, label: String) {
    append("<label for=\"").append(name).append("\">").append(escapeHtml(label)).append("</label>")
    append("<input type=\"text\" id=\"").append(name).append("\" name=\"").append(name).append("\"")
    append(" value=\"").append(escapeHtml(value)).append("\"")
    if (placeholder.isNotEmpty()) append(" placeholder=\"").append(escapeHtml(placeholder)).append("\"")
    append(">")
  }

  private fun StringBuilder.numberField(name: String, value: String, placeholder: String, label: String) {
    append("<label for=\"").append(name).append("\">").append(escapeHtml(label)).append("</label>")
    append("<input type=\"number\" id=\"").append(name).append("\" name=\"").append(name).append("\"")
    append(" value=\"").append(escapeHtml(value)).append("\"")
    if (placeholder.isNotEmpty()) append(" placeholder=\"").append(escapeHtml(placeholder)).append("\"")
    append(">")
  }

  private fun StringBuilder.selectField(
      name: String,
      selected: String,
      options: List<Pair<String, String>>,
      label: String
  ) {
    append("<label for=\"").append(name).append("\">").append(escapeHtml(label)).append("</label>")
    append("<select id=\"").append(name).append("\" name=\"").append(name).append("\">")
    for ((value, text) in options) {
      append("<option value=\"").append(escapeHtml(value)).append("\"")
      if (value == selected) append(" selected")
      append(">").append(escapeHtml(text)).append("</option>")
    }
    append("</select>")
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
    const val SERVLET_ACTION_NAME: String = "CodBi_AiFormAssistantConfig"

    private const val SERVLET_URL: String = "plugin?name=CodBi_AiFormAssistantConfig"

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
        .codbi-config select, .codbi-config input[type=text], .codbi-config input[type=number] { width:100%; box-sizing:border-box; padding:8px 10px; border:2px solid darkorange; border-radius:6px; font:inherit; }
        .codbi-config input[type=checkbox] { appearance:none; -webkit-appearance:none; width:18px; height:18px; margin:0 6px 0 0; border:2px solid darkorange; border-radius:4px; background:#fff; vertical-align:middle; cursor:pointer; }
        .codbi-config input[type=checkbox]:checked { background:darkorange; box-shadow:inset 0 0 0 3px #fff; }
        .codbi-config .hint { font-size:12px; color:#7b8794; margin-top:-4px; }
        .codbi-config .section { border-top:1px solid #e4e7eb; margin-top:24px; padding-top:16px; }
        .codbi-config .section-title { font-size:16px; font-weight:700; color:#1f2933; margin:0 0 4px; }
        .codbi-config .actions { margin-top:24px; }
        .codbi-config .save { background:#1976d2; color:#fff; border:0; border-radius:6px; padding:10px 22px; font-size:14px; cursor:pointer; }
        .codbi-config .save:hover { background:#1565c0; }
        .codbi-config::after { content:""; position:fixed; left:0; right:0; bottom:0; height:32px; background:linear-gradient(to top, #fff 0%, rgba(255,255,255,0) 100%); pointer-events:none; z-index:9; }
        html::-webkit-scrollbar, body::-webkit-scrollbar { width:10px; height:10px; }
        html::-webkit-scrollbar-thumb, body::-webkit-scrollbar-thumb { background:darkorange; border-radius:5px; }
        html::-webkit-scrollbar-track, body::-webkit-scrollbar-track { background:#f0f0f0; }
        html { scrollbar-width:thin; scrollbar-color:darkorange #f0f0f0; }
        </style>
        """.trimIndent()
  }
}
