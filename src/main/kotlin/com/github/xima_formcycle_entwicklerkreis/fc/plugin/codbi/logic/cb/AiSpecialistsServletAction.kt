package com.github.xima_formcycle_entwicklerkreis.fc.plugin.codbi.logic.cb

import com.github.xima_formcycle_entwicklerkreis.fc.plugin.codbi.localize
import com.github.xima_formcycle_entwicklerkreis.fc.plugin.codbi.logic.cb.ai.llama.Standard
import de.xima.fc.interfaces.plugin.param.servlet.IPluginServletActionParams
import org.slf4j.LoggerFactory
import de.xima.fc.interfaces.plugin.retval.servlet.IPluginServletActionRetVal
import de.xima.fc.mdl.fdv.EResponseType
import de.xima.fc.mdl.response.ServletResponse
import de.xima.fc.plugin.interfaces.servlet.IPluginServletAction
import de.xima.fc.plugin.models.retval.servlet.PluginServletActionRetVal
import java.nio.charset.StandardCharsets
import java.util.Date
import java.util.Locale

/**
 * Serves the **CodBi → AI → Specialists** configuration page.
 *
 * The page is embedded (iframe, `embed=1`) in the same portal page as the AI / System page
 * (`protected/ai-system-config.xhtml`), which carries a "System"/"Specialists" tab bar — mirroring the
 * Guardian tabbed page. It lists the union of:
 * - specialists configured through the plugin properties ([AiSystemConfigProvider.configuredSpecialists])
 *   — shown read-only, with an enable switch whose state is persisted by [AiSpecialistsStore];
 * - specialists defined on this page ([CodbiAiSpecialist.ORIGIN_CONFIG]) — fully editable.
 *
 * The list shows the most useful details (model, cost, local/external) in each collapsed row; clicking
 * a row unfolds all remaining properties. Every specialist header carries an on/off switch (default
 * ON).
 *
 * Endpoints (all reachable as `plugin?name=CodBi_AiSpecialists`):
 * - default / `GET` → renders the page;
 * - `action=save` (`POST`) → upserts a config-page specialist;
 * - `action=toggle` (`POST`) → flips/enables a specialist (plugin or config);
 * - `action=delete` (`POST`) → deletes a config-page specialist;
 * then redirects back (PRG).
 *
 * The routing query parameter is itself called `name` (`plugin?name=CodBi_AiSpecialists`), so the
 * forms post the specialist name as `specName` — a field named `name` would collide with the routing
 * parameter and could be replaced by `CodBi_AiSpecialists` (see [requestedSpecialistName]).
 *
 * @since 1.3.0
 */
class AiSpecialistsServletAction : IPluginServletAction {

  override fun getName(): String = SERVLET_ACTION_NAME

  override fun execute(params: IPluginServletActionParams): IPluginServletActionRetVal {
    val locale = runCatching { params.locale }.getOrNull() ?: Locale.ENGLISH
    val action = params.requestParameters["action"]?.firstOrNull()?.trim()?.lowercase().orEmpty()
    val embedded = isEmbedded(params)
    return try {
      when (action) {
        "",
        "show" -> renderPage(params, locale, embedded)
        "save" -> {
          save(params)
          redirectPage(params, embedded)
        }
        "savereasoning" -> {
          saveReasoning(params)
          redirectPage(params, embedded)
        }
        "toggle" -> {
          toggle(params)
          redirectPage(params, embedded)
        }
        "delete" -> {
          delete(params)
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
              escapeHtml(localize("codbi.ai.specialists.error.title", locale)) +
              "</title></head><body><h1>" +
              escapeHtml(localize("codbi.ai.specialists.error.title", locale)) +
              "</h1><p>" + escapeHtml(x.message ?: x.javaClass.simpleName) + "</p></body></html>")
    }
  }

  /** Creates-or-updates a config-page specialist. */
  private fun save(params: IPluginServletActionParams) {
    val requestParams = params.requestParameters
    fun param(name: String): String? = requestParams[name]?.firstOrNull()

    val mandantId = AiSystemConfigProvider.resolveMandantId(params)
    val originalName = param("originalName")?.trim().orEmpty()
    val name = requestedSpecialistName(params).orEmpty()
    if (name.isEmpty()) return

    val existing =
        if (originalName.isNotEmpty()) AiSpecialistsStore.find(mandantId, originalName)
        else AiSpecialistsStore.find(mandantId, name)
    // Specialist names are globally unique across mandants (system and every tenant). A tenant may
    // enable/disable an inherited specialist via the switch, but may not define a private specialist
    // that reuses an existing name — model ids (ext-specialist:<name>) must stay unambiguous.
    val conflictingName =
        AiSpecialistsStore.loadAll().firstOrNull { candidate ->
          candidate.origin == CodbiAiSpecialist.ORIGIN_CONFIG &&
              candidate.name.equals(name, ignoreCase = true) &&
              !(candidate.mandantId == mandantId &&
                  (originalName.isEmpty() || candidate.name.equals(originalName, ignoreCase = true)))
        }
    if (conflictingName != null) {
      logger.warn(
          "[CodBi] Refusing to save specialist '{}' (mandant {}): name already exists for mandant {}",
          name,
          mandantId,
          conflictingName.mandantId)
      return
    }
    val row = existing ?: CodbiAiSpecialist(mandantId = mandantId, name = name)
    row.mandantId = mandantId
    row.name = name
    row.origin = CodbiAiSpecialist.ORIGIN_CONFIG
    // Tenants configure EXternal specialists only — a config-page specialist is always external.
    row.external = true
    // The enable switch lives in the header; keep an explicit value when posted, otherwise default ON.
    row.enabled = param("enabled")?.let { it == "on" } ?: existing?.enabled ?: true
    // Local (GGUF) properties are never configurable here.
    row.modelUrl = null
    row.mmprojUrl = null
    row.sha256 = null
    row.mmprojSha256 = null
    row.url = param("url")?.trim()?.trimEnd('/')?.takeIf { it.isNotEmpty() }
    row.apiKey = param("apiKey")?.trim()?.takeIf { it.isNotEmpty() }
    row.model = param("model")?.trim()?.takeIf { it.isNotEmpty() }
    row.maxTokens = param("maxTokens")?.trim()?.toIntOrNull()?.takeIf { it > 0 }
    row.extraParams = param("extraParams")?.trim()?.takeIf { it.isNotEmpty() }
    // Per-specialist reasoning budget (AI_Assistant_ReasoningEffort_<name>); empty = inherit.
    row.reasoningEffort = normalizeReasoningEffort(param("reasoningEffort"))
    row.currency = param("currency")?.trim()?.takeIf { it.isNotEmpty() }
    row.pricePerMInput =
        param("pricePerMInput")?.trim()?.toDoubleOrNull()?.takeIf { it >= 0.0 }
    row.pricePerMOutput =
        param("pricePerMOutput")?.trim()?.toDoubleOrNull()?.takeIf { it >= 0.0 }
    row.pricePerMCachedInput =
        param("pricePerMCachedInput")?.trim()?.toDoubleOrNull()?.takeIf { it >= 0.0 }
    row.updatedAt = Date()

    // Renaming changes the primary key: remove the old row first (also for case-only renames, so
    // databases with case-sensitive keys never end up with two rows for the same specialist).
    if (originalName.isNotEmpty() && originalName != name) {
      AiSpecialistsStore.delete(mandantId, originalName)
    }
    AiSpecialistsStore.persist(row)
    logger.info(
        "[CodBi] Specialist saved (mandant {}): name='{}' (was '{}'), enabled={}, url={}, " +
            "model='{}', reasoningEffort={}",
        mandantId,
        row.name,
        originalName,
        row.enabled,
        if (row.url.isNullOrBlank()) "<blank>" else row.url,
        row.model,
        row.reasoningEffort ?: "inherit")
    refreshRuntimeSpecialists()
  }

  /**
   * Saves ONLY the reasoning-effort override of a listed specialist. Used for plugin-property
   * specialists, whose definition stays read-only: the row persists the override, the model
   * definition still comes from the plugin options.
   */
  private fun saveReasoning(params: IPluginServletActionParams) {
    val requestParams = params.requestParameters
    val name = requestedSpecialistName(params).orEmpty()
    if (name.isEmpty()) return
    val mandantId = AiSystemConfigProvider.resolveMandantId(params)
    val existing = AiSpecialistsStore.find(mandantId, name)
    val value = normalizeReasoningEffort(requestParams["reasoningEffort"]?.firstOrNull())
    if (existing == null && value == null) return
    val row =
        existing
            ?: CodbiAiSpecialist(
                mandantId = mandantId,
                name = name,
                origin = CodbiAiSpecialist.ORIGIN_PLUGIN,
                external =
                    AiSystemConfigProvider.configuredSpecialists
                        .firstOrNull { it.name.equals(name, ignoreCase = true) }
                        ?.external
                        ?: true)
    row.reasoningEffort = value
    row.updatedAt = Date()
    AiSpecialistsStore.persist(row)
    logger.info(
        "[CodBi] Specialist reasoning effort saved (mandant {}): name='{}', reasoningEffort={}",
        mandantId,
        row.name,
        value ?: "inherit")
    refreshRuntimeSpecialists()
  }

  /** Enables/disables a specialist. Inherited specialists get a switch-only row for this mandant. */
  private fun toggle(params: IPluginServletActionParams) {
    val requestParams = params.requestParameters
    val name = requestedSpecialistName(params).orEmpty()
    if (name.isEmpty()) return
    val mandantId = AiSystemConfigProvider.resolveMandantId(params)
    val enabled = requestParams["enabled"]?.firstOrNull() == "on"
    val existing = AiSpecialistsStore.find(mandantId, name)
    val row =
        existing
            ?: CodbiAiSpecialist(
                mandantId = mandantId, name = name, origin = CodbiAiSpecialist.ORIGIN_PLUGIN)
    row.enabled = enabled
    row.updatedAt = Date()
    AiSpecialistsStore.persist(row)
    logger.info("[CodBi] Specialist '{}' toggled enabled={} (mandant {})", name, enabled, mandantId)
    refreshRuntimeSpecialists()
  }

  /** Deletes a config-page specialist (plugin-property specialists cannot be deleted, only disabled). */
  private fun delete(params: IPluginServletActionParams) {
    val requestParams = params.requestParameters
    val mandantId = AiSystemConfigProvider.resolveMandantId(params)
    val target =
        requestParams["originalName"]?.firstOrNull()?.trim()?.takeIf { it.isNotEmpty() }
            ?: requestedSpecialistName(params).orEmpty()
    if (target.isEmpty()) return
    val existing = AiSpecialistsStore.find(mandantId, target) ?: return
    if (existing.origin == CodbiAiSpecialist.ORIGIN_CONFIG) {
      AiSpecialistsStore.delete(mandantId, existing.name)
      logger.info("[CodBi] Specialist '{}' deleted (mandant {})", existing.name, mandantId)
      refreshRuntimeSpecialists()
    }
  }

  /**
   * Resolves the specialist name from a POST. The routing query parameter is *also* called `name`
   * (`plugin?name=CodBi_AiSpecialists`), so a form field named `name` collides with it and the query
   * value can win — the specialist would then be stored under `CodBi_AiSpecialists`. The forms
   * therefore post `specName` (authoritative); the `name` fallback keeps older cached forms working
   * but ignores the servlet action name, which is the routing value.
   */
  internal fun requestedSpecialistName(params: IPluginServletActionParams): String? {
    // `specName` comes from the form body only, so it is authoritative and never collides.
    params.requestParameters["specName"]
        ?.mapNotNull { it?.trim() }
        ?.firstOrNull { it.isNotEmpty() }
        ?.let {
          return it
        }
    // Legacy/cached forms posted `name`, which also carries the routing value — ignore that one.
    return params.requestParameters["name"]
        ?.mapNotNull { it?.trim() }
        ?.firstOrNull { it.isNotEmpty() && it != SERVLET_ACTION_NAME }
  }

  /**
   * Applies the change to the running [Standard] instance so the assistant's model list and the
   * runtime specialist maps reflect the saved/toggled/deleted specialist immediately, without a
   * plugin restart. Best-effort: the persisted row is the source of truth, so a failure here is
   * only logged by [Standard].
   */
  private fun refreshRuntimeSpecialists() {
    runCatching { Standard.refreshSpecialists() }
        .onFailure { logger.warn("[CodBi] Failed to refresh running specialists: {}", it.message) }
  }

  private fun renderPage(
      params: IPluginServletActionParams,
      locale: Locale,
      embedded: Boolean
  ): IPluginServletActionRetVal {
    val mandantId = AiSystemConfigProvider.resolveMandantId(params)
    val listing =
        AiSpecialistsStore.effectiveListing(
            AiSystemConfigProvider.configuredSpecialists, mandantId)
    val contextPath = runCatching { params.contextPath }.getOrNull().orEmpty()
    val logoUrl =
        "$contextPath/plugin?name=Resource&Path=" +
            urlEncode("/com/github/xima_formcycle_entwicklerkreis/fc/plugin/codbi/Symbol_CodBi.svg")
    val configClass = if (embedded) "codbi-config codbi-config--embedded" else "codbi-config"

    val html = buildString {
      append("<!doctype html>")
      append("<html lang=\"").append(locale.language).append("\">")
      append("<head>")
      append("<meta charset=\"utf-8\">")
      append("<meta name=\"viewport\" content=\"width=device-width, initial-scale=1\">")
      append("<title>")
          .append(escapeHtml(localize("codbi.ai.specialists.title", locale)))
          .append("</title>")
      append(STYLE)
      append("</head>")
      append("<body>")
      append("<div class=\"").append(configClass).append("\">")

      // Brand row: CodBi logo + localized "CodBi / AI / Specialists" header (fade-in like the other pages).
      append("<div class=\"brand\">")
      append("<div class=\"brand-text\">")
      append("<span class=\"brand-title\">")
          .append(escapeHtml(localize("codbi.ai.specialists.brandTitle", locale)))
          .append("</span>")
      append("<p class=\"scope\">")
          .append(escapeHtml(localize("codbi.ai.specialists.scope", locale)))
          .append("</p>")
      append("</div>")
      append("<img src=\"").append(escapeHtml(logoUrl)).append("\" alt=\"CodBi\" title=\"CodBi\">")
      append("</div>")
      if (!embedded) {
        append("<h1>")
            .append(escapeHtml(localize("codbi.ai.specialists.title", locale)))
            .append("</h1>")
        append("<p class=\"sub\">")
            .append(escapeHtml(localize("codbi.ai.specialists.subtitle", locale)))
            .append("</p>")
      }

      // Add-specialist form (collapsible). The specialist list below is always visible.
      append("<details class=\"add-specialist anim-row\" style=\"--i:0\">")
      append("<summary>")
          .append(escapeHtml(localize("codbi.ai.specialists.add", locale)))
          .append("</summary>")
      append(renderEditForm(locale, embedded, specialist = null))
      append("</details>")

      // List of specialists (always shown).
      if (listing.isEmpty()) {
        append("<p class=\"empty anim-row\" style=\"--i:1\">")
            .append(escapeHtml(localize("codbi.ai.specialists.empty", locale)))
            .append("</p>")
      } else {
        append("<div class=\"specialist-list\">")
        listing.forEachIndexed { index, view ->
          append(renderSpecialist(view, locale, embedded, index + 1))
        }
        append("</div>")
      }

      append("</div>")
      // Accordion expansion.
      append(SCRIPT)
      append("</body>")
      append("</html>")
    }

    val response = ServletResponse(EResponseType.HTML, html)
    response.encoding = StandardCharsets.UTF_8.name()
    return PluginServletActionRetVal(response)
  }

  /** Renders one collapsed list entry (header with switch) plus its unfoldable body. */
  private fun renderSpecialist(
      view: AiSpecialistsStore.View,
      locale: Locale,
      embedded: Boolean,
      index: Int
  ): String {
    val bodyId = "spec-body-${index}"
    val sourceLabel =
        escapeHtml(
            localize(
                if (view.editable) "codbi.ai.specialists.source.config"
                else "codbi.ai.specialists.source.plugin",
                locale))
    val metaParts = mutableListOf<String>()
    view.model?.takeIf { it.isNotBlank() }?.let { metaParts += it }
    priceSummary(view)?.let { metaParts += it }
    val meta = metaParts.joinToString(" · ")
    val checked = if (view.enabled) " checked" else ""
    val body =
        if (view.editable) {
          renderEditForm(locale, embedded, view)
        } else {
          renderReadonlyBody(view, locale, embedded)
        }

    return buildString {
      append("<div class=\"spec-item anim-row")
      if (!view.enabled) append(" is-disabled")
      append("\" style=\"--i:").append(index).append("\">")
      append("<div class=\"spec-header\">")
      append("<button type=\"button\" class=\"spec-expand\" aria-expanded=\"false\" data-target=\"")
          .append(bodyId)
          .append("\">")
      append("<span class=\"chevron\">\u25B8</span>")
      append("<span class=\"spec-name\">").append(escapeHtml(view.name)).append("</span>")
      append("<span class=\"badge src\">").append(sourceLabel).append("</span>")
      if (meta.isNotEmpty()) {
        append("<span class=\"spec-meta\">").append(escapeHtml(meta)).append("</span>")
      }
      append("</button>")

      // On/off switch (separate form so it never toggles the accordion).
      append("<form method=\"post\" action=\"").append(escapeHtml(SERVLET_URL)).append("\" ")
          .append("class=\"spec-toggle\">")
      append("<input type=\"hidden\" name=\"action\" value=\"toggle\">")
      // `specName`, not `name`: the query parameter `name` routes to this servlet.
      append("<input type=\"hidden\" name=\"specName\" value=\"")
          .append(escapeHtml(view.name))
          .append("\">")
      if (embedded) append("<input type=\"hidden\" name=\"embed\" value=\"1\">")
      append("<label class=\"switch\" title=\"")
          .append(
              escapeHtml(
                  localize(
                      if (view.enabled) "codbi.ai.specialists.toggle.on"
                      else "codbi.ai.specialists.toggle.off",
                      locale)))
          .append("\">")
      append("<input type=\"checkbox\" name=\"enabled\" value=\"on\"")
          .append(checked)
          .append(" onchange=\"this.form.submit()\">")
      append("<span class=\"slider\"></span>")
      append("</label>")
      append("</form>")

      append("</div>")
      append("<div class=\"spec-body\" id=\"").append(bodyId).append("\" style=\"display:none;\">")
      append(body)
      append("</div>")
      append("</div>")
    }
  }

  /** Renders the editable form for a config-page specialist, or the "new specialist" form. */
  private fun renderEditForm(
      locale: Locale,
      embedded: Boolean,
      specialist: AiSpecialistsStore.View?
  ): String {
    val isNew = specialist == null
    val name = specialist?.name.orEmpty()
    return buildString {
      append("<form method=\"post\" action=\"").append(escapeHtml(SERVLET_URL))
          .append("\" class=\"spec-edit-form\">")
      if (embedded) append("<input type=\"hidden\" name=\"embed\" value=\"1\">")
      if (!isNew) {
        append("<input type=\"hidden\" name=\"originalName\" value=\"")
            .append(escapeHtml(name))
            .append("\">")
      }
      // Tenants configure EXternal specialists only — the name already implies external, so there is
      // no local/external toggle and no Model-URL/Mmproj-URL fields.
      // `specName`, not `name`: the query parameter `name` routes to this servlet.
      append(
          textField(
              locale, "codbi.ai.specialists.field.name", "specName", name, required = true))
      append(
          "<p class=\"hint\">" +
              escapeHtml(localize("codbi.ai.specialists.field.external.hint", locale)) +
              "</p>")

      // External (OpenAI-compatible) properties.
      append("<div class=\"grid\">")
      append(
          textField(
              locale,
              "codbi.ai.specialists.field.url",
              "url",
              specialist?.url.orEmpty(),
              required = true))
      append(
          textField(
              locale,
              "codbi.ai.specialists.field.model",
              "model",
              specialist?.model.orEmpty()))
      append(
          textField(
              locale,
              "codbi.ai.specialists.field.apiKey",
              "apiKey",
              specialist?.apiKey.orEmpty()))
      append(
          textField(
              locale,
              "codbi.ai.specialists.field.maxTokens",
              "maxTokens",
              specialist?.maxTokens?.toString().orEmpty(),
              type = "number",
              step = "1"))
      append(
          textField(
              locale,
              "codbi.ai.specialists.field.extraParams",
              "extraParams",
              specialist?.extraParams.orEmpty()))
      append(
          selectField(
              locale,
              "codbi.ai.specialists.field.reasoningEffort",
              "reasoningEffort",
              specialist?.reasoningEffort.orEmpty(),
              reasoningOptions(locale)))
      append("</div>")
      append("<p class=\"hint\">")
          .append(escapeHtml(localize("codbi.ai.specialists.field.reasoningEffort.hint", locale)))
          .append("</p>")

      // Common pricing properties.
      append("<div class=\"grid\">")
      append(
          textField(
              locale,
              "codbi.ai.specialists.field.currency",
              "currency",
              specialist?.currency.orEmpty()))
      append(
          textField(
              locale,
              "codbi.ai.specialists.field.pricePerMInput",
              "pricePerMInput",
              numberValue(specialist?.pricePerMInput),
              type = "number",
              step = "any"))
      append(
          textField(
              locale,
              "codbi.ai.specialists.field.pricePerMOutput",
              "pricePerMOutput",
              numberValue(specialist?.pricePerMOutput),
              type = "number",
              step = "any"))
      append(
          textField(
              locale,
              "codbi.ai.specialists.field.pricePerMCachedInput",
              "pricePerMCachedInput",
              numberValue(specialist?.pricePerMCachedInput),
              type = "number",
              step = "any"))
      append("</div>")

      append("<div class=\"actions\">")
      append("<button type=\"submit\" name=\"action\" value=\"save\" class=\"save\">")
          .append(escapeHtml(localize("codbi.ai.specialists.save", locale)))
          .append("</button>")
      if (!isNew) {
        val confirm =
            escapeHtml(
                localize("codbi.ai.specialists.delete.confirm", locale))
                    .replace("\\", "\\\\")
                    .replace("'", "\\'")
        append("<button type=\"submit\" name=\"action\" value=\"delete\" class=\"danger\" ")
            .append("onclick=\"return confirm('").append(confirm).append("');\">")
            .append(escapeHtml(localize("codbi.ai.specialists.delete", locale)))
            .append("</button>")
      }
      append("</div>")
      append("</form>")
    }
  }

  /** Renders the read-only body of a plugin-property specialist. */
  private fun renderReadonlyBody(
      view: AiSpecialistsStore.View,
      locale: Locale,
      embedded: Boolean
  ): String =
      buildString {
        append("<p class=\"hint\">")
            .append(escapeHtml(localize("codbi.ai.specialists.plugin.readonly", locale)))
            .append("</p>")
        append("<div class=\"grid\">")
        if (view.external) {
          append(readonlyField(locale, "codbi.ai.specialists.field.url", view.url))
          append(readonlyField(locale, "codbi.ai.specialists.field.model", view.model))
          append(
              readonlyField(
                  locale,
                  "codbi.ai.specialists.field.apiKey",
                  if (view.apiKey.isNullOrBlank()) null else "********"))
          append(
              readonlyField(
                  locale,
                  "codbi.ai.specialists.field.maxTokens",
                  view.maxTokens?.toString()))
          append(
              readonlyField(
                  locale, "codbi.ai.specialists.field.extraParams", view.extraParams))
        } else {
          append(readonlyField(locale, "codbi.ai.specialists.field.modelUrl", view.url))
          append(readonlyField(locale, "codbi.ai.specialists.field.mmprojUrl", view.mmprojUrl))
        }
        append(
            readonlyField(
                locale,
                "codbi.ai.specialists.field.reasoningEffort",
                view.reasoningEffort ?: view.propertyReasoningEffort))
        append(readonlyField(locale, "codbi.ai.specialists.field.currency", view.currency))
        append(
            readonlyField(
                locale,
                "codbi.ai.specialists.field.pricePerMInput",
                numberValue(view.pricePerMInput)))
        append(
            readonlyField(
                locale,
                "codbi.ai.specialists.field.pricePerMOutput",
                numberValue(view.pricePerMOutput)))
        append(
            readonlyField(
                locale,
                "codbi.ai.specialists.field.pricePerMCachedInput",
                numberValue(view.pricePerMCachedInput)))
        append("</div>")

        // The model definition stays read-only; only the reasoning override can be persisted.
        append("<form method=\"post\" action=\"")
            .append(escapeHtml(SERVLET_URL))
            .append("\" class=\"spec-reasoning-form\">")
        append("<input type=\"hidden\" name=\"action\" value=\"savereasoning\">")
        append("<input type=\"hidden\" name=\"specName\" value=\"")
            .append(escapeHtml(view.name))
            .append("\">")
        if (embedded) append("<input type=\"hidden\" name=\"embed\" value=\"1\">")
        append(
            selectField(
                locale,
                "codbi.ai.specialists.field.reasoningEffortOverride",
                "reasoningEffort",
                view.reasoningEffort.orEmpty(),
                reasoningOptions(locale)))
        append("<p class=\"hint\">")
            .append(escapeHtml(localize("codbi.ai.specialists.plugin.reasoning.hint", locale)))
            .append("</p>")
        append("<div class=\"actions\"><button type=\"submit\" class=\"save\">")
            .append(escapeHtml(localize("codbi.ai.specialists.save", locale)))
            .append("</button></div>")
        append("</form>")
      }

  private fun textField(
      locale: Locale,
      labelKey: String,
      name: String,
      value: String,
      type: String = "text",
      step: String? = null,
      required: Boolean = false,
  ): String {
    val attrs = StringBuilder()
    attrs.append("type=\"").append(type).append("\" ")
    attrs.append("name=\"").append(escapeHtml(name)).append("\" ")
    attrs.append("value=\"").append(escapeHtml(value)).append("\" ")
    if (step != null) attrs.append("step=\"").append(step).append("\" ")
    if (type == "number") attrs.append("min=\"0\" ")
    if (required) attrs.append("required ")
    return buildString {
      append("<div class=\"field\"><label>")
          .append(escapeHtml(localize(labelKey, locale)))
          .append(if (required) "<span class=\"req\">*</span>" else "")
          .append("<input ")
          .append(attrs)
          .append("></label></div>")
    }
  }

  /** A labelled `<select>`; [options] are (value, label) pairs. */
  private fun selectField(
      locale: Locale,
      labelKey: String,
      name: String,
      selected: String,
      options: List<Pair<String, String>>,
  ): String =
      buildString {
        append("<div class=\"field\"><label>")
            .append(escapeHtml(localize(labelKey, locale)))
            .append("<select name=\"").append(escapeHtml(name)).append("\">")
        for ((value, label) in options) {
          append("<option value=\"")
              .append(escapeHtml(value))
              .append("\"")
          if (value == selected) append(" selected")
          append(">").append(escapeHtml(label)).append("</option>")
        }
        append("</select></label></div>")
      }

  /** The selectable reasoning budgets, with the empty value meaning "inherit". */
  private fun reasoningOptions(locale: Locale): List<Pair<String, String>> =
      listOf(
          "" to localize("codbi.ai.specialists.reasoning.inherit", locale),
          "low" to "low",
          "medium" to "medium",
          "high" to "high")

  /** Only low/medium/high are valid reasoning budgets; blank/anything else means inherit. */
  private fun normalizeReasoningEffort(raw: String?): String? =
      raw?.trim()?.lowercase()?.takeIf { it in setOf("low", "medium", "high") }

  private fun readonlyField(locale: Locale, labelKey: String, value: String?): String =
      buildString {
        append("<div class=\"ro-field\"><span class=\"ro-label\">")
            .append(escapeHtml(localize(labelKey, locale)))
            .append("</span><span class=\"ro-value\">")
            .append(escapeHtml(value?.takeIf { it.isNotBlank() } ?: "-"))
            .append("</span></div>")
      }

  /** Compact price summary shown in the collapsed header, or `null` when no price is set. */
  private fun priceSummary(view: AiSpecialistsStore.View): String? {
    if (view.pricePerMInput == null && view.pricePerMOutput == null) return null
    val currency = view.currency?.takeIf { it.isNotBlank() }.orEmpty()
    val inPrice = numberValue(view.pricePerMInput)
    val outPrice = numberValue(view.pricePerMOutput)
    return "$currency in $inPrice / out $outPrice per 1M".trim()
  }

  private fun numberValue(value: Double?): String =
      when {
        value == null -> ""
        value == value.toLong().toDouble() -> value.toLong().toString()
        else -> value.toString()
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
    /** Diagnostic logger for specialist save/toggle/delete and runtime-refresh diagnostics. */
    private val logger = LoggerFactory.getLogger(AiSpecialistsServletAction::class.java)

    /** Servlet action name (`plugin?name=CodBi_AiSpecialists`). */
    const val SERVLET_ACTION_NAME: String = "CodBi_AiSpecialists"

    /**
     * Portal page rendered inside the backend frame. Specialists share the AI System portal page,
     * which provides the "System"/"Specialists" tabs (only one portal page per menu folder is
     * routable).
     */
    const val PAGE_TARGET_URL: String = AiSystemConfigServletAction.PAGE_TARGET_URL

    /** Relative URL of the servlet action. */
    const val MENU_TARGET_URL: String = "plugin?name=CodBi_AiSpecialists"

    private const val SERVLET_URL: String = "plugin?name=CodBi_AiSpecialists"

    /** Shared page styling (mirrors the AI System page) plus the specialist list/accordion styles. */
    private val STYLE: String =
        """
        <style>
        .codbi-config { max-width: 860px; margin: 24px auto; font: 14px/1.5 system-ui,-apple-system,'Segoe UI',sans-serif; color:#1f2933; padding:0 16px; }
        .codbi-config--embedded { max-width: none; margin: 0; padding: 12px 16px 24px; }
        .codbi-config h1 { font-size: 22px; margin: 8px 0 4px; }
        .codbi-config .sub { color:#616e7c; margin-bottom: 24px; }
        .codbi-config .brand { display:flex; align-items:center; justify-content:space-between; gap:16px; margin:0; position:sticky; top:0; z-index:10; background:#fff; padding:8px 0; }
        .codbi-config .brand::after { content:""; position:absolute; left:0; right:0; bottom:-18px; height:18px; background:linear-gradient(to bottom, #fff 0%, rgba(255,255,255,0) 100%); pointer-events:none; }
        .codbi-config .brand-text { min-width:0; }
        .codbi-config .brand-title { display:block; font-size:30px; font-weight:600; color:#1f2933; line-height:1.2; animation:codbiHeaderIn 1s ease-out both; }
        .codbi-config .brand img { display:block; width:140px; height:auto; flex:0 0 auto; animation:codbiLogoIn .5s ease-out both; }
        .codbi-config .scope { color:#616e7c; margin:1em 0 0; }
        .codbi-config .anim-row { opacity:0; animation:codbiRise .5s ease-out forwards; animation-delay:calc(var(--i, 0) * .2s); }
        @keyframes codbiHeaderIn { from { opacity:0; transform:translateX(-24px); } to { opacity:1; transform:translateX(0); } }
        @keyframes codbiLogoIn { from { opacity:0; transform:scale(1.1); } to { opacity:1; transform:scale(1); } }
        @keyframes codbiRise { from { opacity:0; transform:translateY(14px); } to { opacity:1; transform:translateY(0); } }
        @media (prefers-reduced-motion: reduce) { .codbi-config .anim-row, .codbi-config .brand-title, .codbi-config .brand img { animation:none; opacity:1; transform:none; } }
        .codbi-config label { display:block; font-weight:600; margin:0 0 4px; }
        .codbi-config .check label { display:inline; font-weight:600; margin:0; }
        .codbi-config input[type=text], .codbi-config input[type=number], .codbi-config select { width:100%; box-sizing:border-box; padding:8px 10px; border:2px solid darkorange; border-radius:6px; font:inherit; background:#fff; }
        .codbi-config input[type=checkbox] { appearance:none; -webkit-appearance:none; width:18px; height:18px; margin:0 6px 0 0; border:2px solid darkorange; border-radius:4px; background:#fff; vertical-align:middle; cursor:pointer; }
        .codbi-config input[type=checkbox]:checked { background:darkorange; box-shadow:inset 0 0 0 3px #fff; }
        .codbi-config .hint { font-size:12px; color:#7b8794; margin:4px 0 10px; }
        .codbi-config .actions { margin-top:18px; display:flex; gap:10px; }
        .codbi-config .save { background:#1976d2; color:#fff; border:0; border-radius:6px; padding:9px 20px; font-size:14px; cursor:pointer; }
        .codbi-config .save:hover { background:#1565c0; }
        .codbi-config .danger { background:#fff; color:#c0392b; border:2px solid #e74c3c; border-radius:6px; padding:7px 16px; font-size:14px; cursor:pointer; }
        .codbi-config .danger:hover { background:#fdecea; }
        .codbi-config .grid { display:grid; grid-template-columns:1fr 1fr; gap:12px 16px; margin-top:10px; }
        @media (max-width:640px) { .codbi-config .grid { grid-template-columns:1fr; } }
        .codbi-config .add-specialist { margin:18px 0 10px; }
        .codbi-config .add-specialist > summary { cursor:pointer; font-weight:600; color:#1976d2; padding:10px 14px; border:2px dashed #c7d2fe; border-radius:8px; list-style:none; }
        .codbi-config .add-specialist > summary::-webkit-details-marker { display:none; }
        .codbi-config .add-specialist[open] > summary { border-style:solid; margin-bottom:8px; }
        .codbi-config .specialist-list { margin-top:10px; }
        .codbi-config .spec-item { border:1px solid #d9e2ec; border-radius:10px; margin:10px 0; background:#fff; overflow:hidden; }
        .codbi-config .spec-item.is-disabled { opacity:.72; }
        .codbi-config .spec-header { display:flex; align-items:center; gap:12px; padding:10px 14px; }
        .codbi-config .spec-expand { flex:1; display:flex; align-items:center; gap:10px; background:none; border:0; padding:0; text-align:left; cursor:pointer; font:inherit; color:inherit; min-width:0; flex-wrap:wrap; }
        .codbi-config .chevron { transition: transform .2s ease; color:#7b8794; font-size:12px; }
        .codbi-config .spec-item.open .chevron { transform: rotate(90deg); }
        .codbi-config .spec-name { font-weight:700; font-size:15px; }
        .codbi-config .badge { font-size:11px; padding:1px 8px; border-radius:10px; background:#e3f2fd; color:#1565c0; white-space:nowrap; }
        .codbi-config .badge.src { background:#eef2f6; color:#52606d; }
        .codbi-config .req { color:darkorange; }
        .codbi-config .spec-meta { font-size:12px; color:#616e7c; }
        .codbi-config .spec-body { border-top:1px solid #d9e2ec; padding:12px 14px; background:#fbfcfd; }
        .codbi-config .ro-field { display:flex; flex-direction:column; gap:2px; }
        .codbi-config .ro-label { font-size:11px; text-transform:uppercase; letter-spacing:.03em; color:#7b8794; }
        .codbi-config .ro-value { font-size:13px; word-break:break-all; }
        .codbi-config .empty { color:#7b8794; }
        .codbi-config .spec-toggle { margin:0; }
        .codbi-config .switch { position:relative; display:inline-block; width:44px; height:24px; flex:0 0 auto; }
        .codbi-config .switch input { opacity:0; width:0; height:0; position:absolute; }
        .codbi-config .slider { position:absolute; cursor:pointer; inset:0; background:#cbd2d9; border-radius:24px; transition:.2s; }
        .codbi-config .slider:before { content:""; position:absolute; height:18px; width:18px; left:3px; bottom:3px; background:#fff; border-radius:50%; transition:.2s; }
        .codbi-config .switch input:checked + .slider { background:darkorange; }
        .codbi-config .switch input:checked + .slider:before { transform:translateX(20px); }
        .codbi-config::after { content:""; position:fixed; left:0; right:0; bottom:0; height:32px; background:linear-gradient(to top, #fff 0%, rgba(255,255,255,0) 100%); pointer-events:none; z-index:9; }
        html::-webkit-scrollbar, body::-webkit-scrollbar { width:10px; height:10px; }
        html::-webkit-scrollbar-thumb, body::-webkit-scrollbar-thumb { background:darkorange; border-radius:5px; }
        html::-webkit-scrollbar-track, body::-webkit-scrollbar-track { background:#f0f0f0; }
        html { scrollbar-width:thin; scrollbar-color:darkorange #f0f0f0; }
        </style>
        """.trimIndent()

    /** Accordion expansion (each specialist row is always an external specialist). */
    private val SCRIPT: String =
        """
        <script type="text/javascript">
        //<![CDATA[
        (function () {
          var buttons = document.querySelectorAll('.spec-expand');
          for (var j = 0; j < buttons.length; j++) {
            (function (btn) {
              btn.addEventListener('click', function () {
                var body = document.getElementById(btn.getAttribute('data-target'));
                if (!body) { return; }
                var open = body.style.display !== 'none';
                body.style.display = open ? 'none' : 'block';
                btn.setAttribute('aria-expanded', open ? 'false' : 'true');
                var item = btn.closest('.spec-item');
                if (item) { item.classList.toggle('open', !open); }
              });
            })(buttons[j]);
          }
        })();
        //]]>
        </script>
        """.trimIndent()
  }
}
