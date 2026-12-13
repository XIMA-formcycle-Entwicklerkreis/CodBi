package com.github.xima_formcycle_entwicklerkreis.fc.plugin.codbi.logic.cb

import com.github.xima_formcycle_entwicklerkreis.fc.plugin.codbi.localize
import com.github.xima_formcycle_entwicklerkreis.fc.plugin.codbi.logic.cb.ai.llama.Standard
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
 * Four sections: **Form Assistant** behaviour, **Auxiliary models**, **Workflow** limits and
 * **Sensitive elements**. The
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
        "saveforbiddenuser" -> {
          saveForbiddenUser(params)
          redirectPage(params, embedded)
        }
        "deleteforbiddenuser" -> {
          deleteForbiddenUser(params)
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
    row.auxModelClassify = normalizeModelId(param("auxModelClassify"))
    row.auxModelClarify = normalizeModelId(param("auxModelClarify"))
    row.auxModelRepair = normalizeModelId(param("auxModelRepair"))
    row.auxModelTranslate = normalizeModelId(param("auxModelTranslate"))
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

    // AI_FormAssistant_ForbiddenElements_NonSyncUsers: empty clears the override and restores the
    // deployment plugin property. The per-user list is edited outside this form.
    val nonSync = param("nonSyncUsers")?.trim().orEmpty()
    if (nonSync.isEmpty()) {
      CodbiSettingsStore.delete(mandantId, NON_SYNC_KEY)
    } else {
      CodbiSettingsStore.put(mandantId, NON_SYNC_KEY, nonSync)
    }
  }

  /** Saves one per-user forbidden-elements entry (`AI_FormAssistant_ForbiddenElements_<username>`). */
  private fun saveForbiddenUser(params: IPluginServletActionParams) {
    val requestParams = params.requestParameters
    val username =
        requestParams["username"]?.firstOrNull()?.trim()?.lowercase()?.takeIf { it.isNotEmpty() }
            ?: return
    if (username == NON_SYNC_SUFFIX.lowercase()) return
    val elements = requestParams["elements"]?.firstOrNull()?.trim().orEmpty()
    val mandantId = resolveMandantId(params)
    CodbiSettingsStore.put(mandantId, PER_USER_PREFIX + username, elements)
  }

  /** Removes one per-user override, restoring the deployment plugin property for that user. */
  private fun deleteForbiddenUser(params: IPluginServletActionParams) {
    val username =
        params.requestParameters["username"]
            ?.firstOrNull()
            ?.trim()
            ?.lowercase()
            ?.takeIf { it.isNotEmpty() }
            ?: return
    val mandantId = resolveMandantId(params)
    CodbiSettingsStore.delete(mandantId, PER_USER_PREFIX + username)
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
    val auxModelOptions = auxModelOptions(mandantId)
    val auxInherit = localize("codbi.ai.formAssistant.aux.inherit", locale)
    /**
     * The value a role dropdown shows: the explicit page override when one exists, otherwise the
     * currently effective inherited value (system row or plugin property). This makes the inherited
     * model visible as the selection instead of only in a hint.
     */
    fun auxSelected(ownValue: String?, role: String): String =
        ownValue?.trim()?.takeIf { it.isNotEmpty() }
            ?: AiSystemConfigProvider.auxModelForRole(mandantId, role)
            ?: AiSystemConfigProvider.auxModelFor(mandantId).orEmpty()
    fun auxOptions(current: String?): List<Pair<String, String>> {
      val all = listOf("" to auxInherit) + auxModelOptions
      val value = current?.trim().orEmpty()
      return if (value.isEmpty() || all.any { it.first == value }) all
      else all + (value to value)
    }
    val selectedClassify = auxSelected(own?.auxModelClassify, "classify")
    val selectedClarify = auxSelected(own?.auxModelClarify, "clarify")
    val selectedRepair = auxSelected(own?.auxModelRepair, "repair")
    val selectedTranslate = auxSelected(own?.auxModelTranslate, "translate")
    val effPromptCaching = AiSystemConfigProvider.promptCachingFor(mandantId)
    val effWfCap = AiSystemConfigProvider.workflowExistingStructureCapFor(mandantId)
    val effWfPreview = AiSystemConfigProvider.workflowExistingStructurePreviewFor(mandantId)
    val effWfFromEmail = AiSystemConfigProvider.workflowDefaultFromEmailFor(mandantId).orEmpty()
    val effSensitive = AiSystemConfigProvider.logSensitiveElementsFor(mandantId).joinToString(", ")
    val nonSyncStored = CodbiSettingsStore.get(mandantId, NON_SYNC_KEY)
    val nonSyncSystem =
        if (mandantId > 0L) {
          CodbiSettingsStore.get(CodbiSettingsStore.SYSTEM_MANDANT_ID, NON_SYNC_KEY)
        } else {
          null
        }
    val nonSyncEffective =
        nonSyncStored
            ?: nonSyncSystem
            ?: CodBiElementAccess.pluginNonSyncForbiddenElements().orEmpty()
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

      // region Auxiliary models section
      section(localize("codbi.ai.formAssistant.aux.section", locale))
      hint(localize("codbi.ai.formAssistant.aux.hint", locale))
      selectField(
          "auxModelClassify",
          selectedClassify,
          auxOptions(selectedClassify),
          localize("codbi.ai.formAssistant.aux.classify", locale))
      selectField(
          "auxModelClarify",
          selectedClarify,
          auxOptions(selectedClarify),
          localize("codbi.ai.formAssistant.aux.clarify", locale))
      selectField(
          "auxModelRepair",
          selectedRepair,
          auxOptions(selectedRepair),
          localize("codbi.ai.formAssistant.aux.repair", locale))
      selectField(
          "auxModelTranslate",
          selectedTranslate,
          auxOptions(selectedTranslate),
          localize("codbi.ai.formAssistant.aux.translate", locale))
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

      // region Element visibility section
      section(localize("codbi.ai.formAssistant.section.visibility", locale))
      textField(
          "nonSyncUsers",
          nonSyncStored.orEmpty(),
          nonSyncEffective,
          localize("codbi.ai.formAssistant.nonSyncUsers.label", locale))
      hint(localize("codbi.ai.formAssistant.nonSyncUsers.hint", locale))
      // endregion

      append("<div class=\"actions anim-row\" style=\"--i:3\">")
      append("<button type=\"submit\" class=\"save\">")
          .append(escapeHtml(localize("codbi.ai.save", locale)))
          .append("</button>")
      append("</div>")
      append("</form>")
      append(renderForbiddenUsers(locale, embedded, mandantId))
      append("</div>")
      append("</body>")
      append("</html>")
    }

    val response = ServletResponse(EResponseType.HTML, html)
    response.encoding = StandardCharsets.UTF_8.name()
    return PluginServletActionRetVal(response)
  }

  /**
   * Renders the per-user forbidden-element list (`AI_FormAssistant_ForbiddenElements_<username>`).
   * Config-page rows are editable; plugin-property users are shown read-only until an override row
   * is saved for them.
   */
  private fun renderForbiddenUsers(
      locale: Locale,
      embedded: Boolean,
      mandantId: Long
  ): String {
    val tenantRows = CodbiSettingsStore.withPrefix(mandantId, PER_USER_PREFIX)
    val systemRows =
        if (mandantId > 0L) {
          CodbiSettingsStore.withPrefix(CodbiSettingsStore.SYSTEM_MANDANT_ID, PER_USER_PREFIX)
        } else {
          emptyMap()
        }
    val pluginRows = CodBiElementAccess.pluginPerUserForbiddenElements()
    val usernames =
        (tenantRows.keys.map { it.removePrefix(PER_USER_PREFIX) } +
                systemRows.keys.map { it.removePrefix(PER_USER_PREFIX) } +
                pluginRows.keys)
            .filter { it.isNotBlank() && !it.equals(NON_SYNC_SUFFIX, ignoreCase = true) }
            .distinct()
            .sorted()

    fun field(labelKey: String, name: String, value: String, hidden: Boolean = false): String =
        buildString {
          append("<div class=\"field\"><label>")
              .append(escapeHtml(localize(labelKey, locale)))
              .append("<input type=\"")
              .append(if (hidden) "hidden" else "text")
              .append("\" name=\"")
              .append(escapeHtml(name))
              .append("\" value=\"")
              .append(escapeHtml(value))
              .append("\"></label></div>")
        }

    return buildString {
      append("<div class=\"section anim-row\"><h2 class=\"section-title\">")
          .append(escapeHtml(localize("codbi.ai.formAssistant.forbiddenUsers.title", locale)))
          .append("</h2></div>")
      append("<p class=\"hint\">")
          .append(escapeHtml(localize("codbi.ai.formAssistant.forbiddenUsers.hint", locale)))
          .append("</p>")

      // Add-user form.
      append("<form method=\"post\" action=\"")
          .append(escapeHtml(SERVLET_URL))
          .append("\" class=\"user-row\">")
      if (embedded) append("<input type=\"hidden\" name=\"embed\" value=\"1\">")
      append(field("codbi.ai.formAssistant.forbiddenUsers.username", "username", ""))
      append(field("codbi.ai.formAssistant.forbiddenUsers.elements", "elements", ""))
      append("<button type=\"submit\" name=\"action\" value=\"saveforbiddenuser\" class=\"save\">")
          .append(escapeHtml(localize("codbi.ai.formAssistant.forbiddenUsers.add", locale)))
          .append("</button></form>")

      if (usernames.isEmpty()) {
        append("<p class=\"hint\">")
            .append(escapeHtml(localize("codbi.ai.formAssistant.forbiddenUsers.empty", locale)))
            .append("</p>")
      } else {
        for (name in usernames) {
          val key = PER_USER_PREFIX + name
          val hasTenantRow = tenantRows.containsKey(key)
          val hasSystemRow = systemRows.containsKey(key)
          val value =
              when {
                hasTenantRow -> tenantRows[key].orEmpty()
                hasSystemRow -> systemRows[key].orEmpty()
                else -> pluginRows[name].orEmpty()
              }
          val sourceKey =
              when {
                hasTenantRow -> "codbi.ai.formAssistant.forbiddenUsers.source.config"
                hasSystemRow -> "codbi.ai.formAssistant.forbiddenUsers.source.system"
                else -> "codbi.ai.formAssistant.forbiddenUsers.source.plugin"
              }
          append("<form method=\"post\" action=\"")
              .append(escapeHtml(SERVLET_URL))
              .append("\" class=\"user-row\">")
          if (embedded) append("<input type=\"hidden\" name=\"embed\" value=\"1\">")
          append(field("codbi.ai.formAssistant.forbiddenUsers.username", "username", name, true))
          append("<div class=\"user-name\">")
              .append(escapeHtml(name))
              .append("<span class=\"badge\">")
              .append(escapeHtml(localize(sourceKey, locale)))
              .append("</span></div>")
          append(field("codbi.ai.formAssistant.forbiddenUsers.elements", "elements", value))
          append("<button type=\"submit\" name=\"action\" value=\"saveforbiddenuser\" class=\"save\">")
              .append(escapeHtml(localize("codbi.ai.formAssistant.forbiddenUsers.save", locale)))
              .append("</button>")
          if (hasTenantRow) {
            append(
                    "<button type=\"submit\" name=\"action\" value=\"deleteforbiddenuser\" class=\"danger\">")
                .append(
                    escapeHtml(localize("codbi.ai.formAssistant.forbiddenUsers.delete", locale)))
                .append("</button>")
          }
          append("</form>")
        }
      }
    }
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

  /** Model choices for the auxiliary-model dropdowns (standard/thinking + enabled specialists). */
  private fun auxModelOptions(mandantId: Long): List<Pair<String, String>> {
    val models = runCatching { Standard.instance?.effectiveModels(mandantId) }.getOrNull().orEmpty()
    if (models.isNotEmpty()) return models.map { it.id to "${it.label} (${it.id})" }
    val fallback = mutableListOf<Pair<String, String>>()
    fallback += "standard" to "Standard (standard)"
    for (p in AiSystemConfigProvider.configuredSpecialists) {
      val id =
          if (p.external) "ext-specialist:${p.name.lowercase()}"
          else "specialist:${p.name.lowercase()}"
      fallback += id to "${p.name} ($id)"
    }
    return fallback
  }

  /** Normalizes a model id from the auxiliary-model dropdown (blank = inherit). */
  private fun normalizeModelId(raw: String?): String? {
    val value = raw?.trim()?.takeIf { it.isNotEmpty() } ?: return null
    return when {
      value.startsWith("ext-specialist:", ignoreCase = true) ->
          "ext-specialist:" + value.substringAfter(':').trim().lowercase()
      value.startsWith("specialist:", ignoreCase = true) ->
          "specialist:" + value.substringAfter(':').trim().lowercase()
      else -> value.lowercase()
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

  private fun urlEncode(value: String): String =
      java.net.URLEncoder.encode(value, StandardCharsets.UTF_8.name()).replace("+", "%20")

  companion object {
    /** Action name used to reach this servlet from the backend page. */
    const val SERVLET_ACTION_NAME: String = "CodBi_AiFormAssistantConfig"

    private const val SERVLET_URL: String = "plugin?name=CodBi_AiFormAssistantConfig"

    /** Reserved non-sync property/setting key. */
    private const val NON_SYNC_KEY: String = "AI_FormAssistant_ForbiddenElements_NonSyncUsers"

    /** Reserved suffix of [NON_SYNC_KEY]. */
    private const val NON_SYNC_SUFFIX: String = "NonSyncUsers"

    /** Prefix of the per-user forbidden-element properties/settings. */
    private const val PER_USER_PREFIX: String = "AI_FormAssistant_ForbiddenElements_"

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
        .codbi-config .user-row { display:flex; gap:10px; align-items:flex-end; flex-wrap:wrap; border-top:1px solid #e4e7eb; padding:10px 0; }
        .codbi-config .user-row .field { flex:1 1 220px; margin:0; }
        .codbi-config .user-row .field label { margin:0 0 4px; }
        .codbi-config .user-name { flex:1 1 150px; font-weight:700; display:flex; gap:8px; align-items:center; min-width:0; }
        .codbi-config .badge { font-size:11px; padding:1px 8px; border-radius:10px; background:#e3f2fd; color:#1565c0; white-space:nowrap; }
        .codbi-config .danger { background:#fff; color:#c0392b; border:2px solid #e74c3c; border-radius:6px; padding:8px 12px; font:inherit; cursor:pointer; }
        .codbi-config .danger:hover { background:#fdecea; }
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
