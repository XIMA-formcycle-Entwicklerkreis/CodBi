package com.github.xima_formcycle_entwicklerkreis.fc.plugin.codbi.logic.cb

import com.github.xima_formcycle_entwicklerkreis.fc.plugin.codbi.localize
import com.github.xima_formcycle_entwicklerkreis.fc.plugin.codbi.plugin.CodbiFormDesignerResourcePlugin
import com.github.xima_formcycle_entwicklerkreis.fc.plugin.codbi.plugin.CodbiFormResourcesPlugin
import de.xima.fc.interfaces.plugin.param.servlet.IPluginServletActionParams
import de.xima.fc.interfaces.plugin.retval.servlet.IPluginServletActionRetVal
import de.xima.fc.mdl.fdv.EResponseType
import de.xima.fc.mdl.response.ServletResponse
import de.xima.fc.plugin.interfaces.servlet.IPluginServletAction
import de.xima.fc.plugin.models.retval.servlet.PluginServletActionRetVal
import java.nio.charset.StandardCharsets
import java.util.Locale

/**
 * Serves the **CodBi → System** configuration page, which edits the deployment-wide list of users
 * allowed to sync the local API-Documentation (`APIDoc_UsersAllowedToSYNC`).
 *
 * The list is stored in the generic [CodbiSetting] table under
 * [CodbiSettingsStore.APIDOC_SYNC_USERS_KEY] at mandant `0`. When no row exists, the page shows the
 * inherited deployment plugin property; the first add/remove materialises the effective list into
 * the table, after which the page is authoritative.
 *
 * @since 1.4.0
 */
class ApiDocSyncUsersServletAction : IPluginServletAction {

  override fun getName(): String = SERVLET_ACTION_NAME

  override fun execute(params: IPluginServletActionParams): IPluginServletActionRetVal {
    val locale = runCatching { params.locale }.getOrNull() ?: Locale.ENGLISH
    val action = params.requestParameters["action"]?.firstOrNull()?.trim()?.lowercase().orEmpty()
    val embedded = isEmbedded(params)
    val error = params.requestParameters["err"]?.firstOrNull()?.trim()?.takeIf { it.isNotEmpty() }
    val contextPath = runCatching { params.contextPath }.getOrNull().orEmpty()
    return try {
      when (action) {
        "",
        "show" -> renderPage(locale, embedded, error, contextPath)
        "add" -> {
          addUser(params)
          redirectPage(params, embedded)
        }
        "delete" -> {
          deleteUser(params)
          redirectPage(params, embedded)
        }
        "addvar" -> {
          val added = addGlobalVariable(params)
          redirectPage(params, embedded, if (added) null else "name")
        }
        "deletevar" -> {
          deleteGlobalVariable(params)
          redirectPage(params, embedded)
        }
        "saveloader" -> {
          saveLoaderSetting(params)
          redirectPage(params, embedded)
        }
        "resetloader" -> {
          resetLoaderSetting()
          redirectPage(params, embedded)
        }
        "adddocslang" -> {
          val added = addDocsLanguage(params)
          redirectPage(params, embedded, if (added) null else "docs")
        }
        "deletedocslang" -> {
          deleteDocsLanguage(params)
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
              escapeHtml(localize("codbi.system.error.title", locale)) +
              "</title></head><body><h1>" +
              escapeHtml(localize("codbi.system.error.title", locale)) +
              "</h1><p>" + escapeHtml(x.message ?: x.javaClass.simpleName) + "</p></body></html>")
    }
  }

  /** Adds one user (case-insensitively, stored lowercase) to the effective list. */
  private fun addUser(params: IPluginServletActionParams) {
    val username =
        params.requestParameters["username"]
            ?.firstOrNull()
            ?.trim()
            ?.lowercase()
            ?.takeIf { it.isNotEmpty() }
            ?: return
    val users = loadUsers().toMutableList()
    if (users.none { it.equals(username, ignoreCase = true) }) users += username
    saveUsers(users)
  }

  /** Removes one user from the effective list. */
  private fun deleteUser(params: IPluginServletActionParams) {
    val username =
        params.requestParameters["username"]
            ?.firstOrNull()
            ?.trim()
            ?.lowercase()
            ?.takeIf { it.isNotEmpty() }
            ?: return
    saveUsers(loadUsers().filterNot { it.equals(username, ignoreCase = true) })
  }

  /**
   * The effective sync users: the config-page row when present (even empty), otherwise the
   * deployment plugin property.
   */
  private fun loadUsers(): List<String> {
    val stored = CodbiSettingsStore.get(SYSTEM_MANDANT_ID, CodbiSettingsStore.APIDOC_SYNC_USERS_KEY)
    val csv = stored ?: CodBiElementAccess.pluginSyncUsersCsv()
    return csv
        ?.split(",")
        ?.map { it.trim().lowercase() }
        ?.filter { it.isNotEmpty() }
        ?.distinct()
        ?.sorted()
        ?: emptyList()
  }

  private fun saveUsers(users: List<String>) {
    val csv = users.map { it.trim().lowercase() }.filter { it.isNotEmpty() }.distinct().sorted()
    CodbiSettingsStore.put(SYSTEM_MANDANT_ID, CodbiSettingsStore.APIDOC_SYNC_USERS_KEY, csv.joinToString(","))
  }

  /** One row of the global-variables list. */
  private data class GlobalVariable(val name: String, val value: String, val fromConfig: Boolean)

  /**
   * The effective global variables: the deployment plugin properties `GV_<name>` overlaid with the
   * config-page rows of the same prefix (a stored row always wins, so it can override a plugin
   * property).
   */
  private fun loadGlobalVariables(): List<GlobalVariable> {
    val merged = LinkedHashMap<String, GlobalVariable>()
    for ((name, value) in CodbiFormResourcesPlugin.propertyGlobalVariables) {
      merged[name] = GlobalVariable(name, value, fromConfig = false)
    }
    val prefix = CodbiFormResourcesPlugin.GLOBAL_VARIABLE_PREFIX
    for ((key, value) in CodbiSettingsStore.withPrefix(SYSTEM_MANDANT_ID, prefix)) {
      val name = key.removePrefix(prefix)
      if (name.isEmpty()) continue
      merged[name] = GlobalVariable(name, value.orEmpty(), fromConfig = true)
    }
    return merged.values.sortedBy { it.name.lowercase() }
  }

  /**
   * Adds or updates one global variable as the system-wide row `GV_<name>`. Returns `false` when
   * the name is not a valid JavaScript identifier (letters, digits, underscore).
   */
  private fun addGlobalVariable(params: IPluginServletActionParams): Boolean {
    val name = params.requestParameters["gvName"]?.firstOrNull()?.trim().orEmpty()
    val value = params.requestParameters["gvValue"]?.firstOrNull().orEmpty()
    if (!GLOBAL_VARIABLE_NAME.matches(name)) return false
    CodbiSettingsStore.put(
        SYSTEM_MANDANT_ID, CodbiFormResourcesPlugin.GLOBAL_VARIABLE_PREFIX + name, value)
    return true
  }

  /**
   * Deletes the config-page row of one global variable, restoring the deployment plugin property
   * (or removing the variable when no property of that name exists).
   */
  private fun deleteGlobalVariable(params: IPluginServletActionParams) {
    val name = params.requestParameters["gvName"]?.firstOrNull()?.trim().orEmpty()
    if (!GLOBAL_VARIABLE_NAME.matches(name)) return
    CodbiSettingsStore.delete(
        SYSTEM_MANDANT_ID, CodbiFormResourcesPlugin.GLOBAL_VARIABLE_PREFIX + name)
  }

  /** Stores the global loader switch as an explicit `true`/`false` row (unchecked = enabled). */
  private fun saveLoaderSetting(params: IPluginServletActionParams) {
    val disabled = params.requestParameters["loaderDisabled"]?.firstOrNull() != null
    CodbiSettingsStore.put(
        SYSTEM_MANDANT_ID,
        CodbiFormResourcesPlugin.DISABLE_LOADER_KEY,
        if (disabled) "true" else "false")
  }

  /** Deletes the loader row, restoring inheritance from the `DISABLE_LOADER` plugin property. */
  private fun resetLoaderSetting() {
    CodbiSettingsStore.delete(SYSTEM_MANDANT_ID, CodbiFormResourcesPlugin.DISABLE_LOADER_KEY)
  }

  /** The stored loader row, or `null` when the switch is inherited from the plugin property. */
  private fun storedLoaderValue(): String? =
      CodbiSettingsStore.get(SYSTEM_MANDANT_ID, CodbiFormResourcesPlugin.DISABLE_LOADER_KEY)

  /** Truthiness rule shared with `CodbiFormResourcesPlugin.createLoaderJsDescriptor`. */
  private fun isTruthy(raw: String?): Boolean =
      raw?.trim()?.lowercase() in setOf("true", "1", "yes", "on")

  /** Whether the loading animation is globally disabled (stored row first, then plugin property). */
  private fun loaderDisabledEffective(): Boolean {
    val stored = storedLoaderValue()
    return if (!stored.isNullOrBlank()) isTruthy(stored)
    else isTruthy(CodbiFormResourcesPlugin.propertyDisableLoader)
  }

  /** One row of the documentation-links list. */
  private data class DocsEntry(val lang: String, val url: String, val source: String)

  /** Effective documentation links: built-in default → plugin property → system config row. */
  private fun loadDocsEntries(): List<DocsEntry> {
    val prefix = CodbiFormDesignerResourcePlugin.DOCS_FRONTEND_PREFIX
    val merged = LinkedHashMap<String, DocsEntry>()
    for ((lang, url) in CodbiFormDesignerResourcePlugin.DEFAULT_DOCS_API_URLS) {
      merged[lang] = DocsEntry(lang, url, "default")
    }
    for ((lang, url) in CodbiFormDesignerResourcePlugin.propertyDocsApiUrls) {
      merged[lang] = DocsEntry(lang, url, "plugin")
    }
    for ((key, value) in CodbiSettingsStore.withPrefix(SYSTEM_MANDANT_ID, prefix)) {
      val lang = key.removePrefix(prefix).lowercase()
      if (!CodbiFormDesignerResourcePlugin.DOCS_LANGUAGE.matches(lang)) continue
      merged[lang] = DocsEntry(lang, value.orEmpty(), "config")
    }
    return merged.values.sortedBy { it.lang }
  }

  /** Adds or updates one language's documentation link. Returns `false` on invalid input. */
  private fun addDocsLanguage(params: IPluginServletActionParams): Boolean {
    val lang = params.requestParameters["docsLang"]?.firstOrNull()?.trim()?.lowercase().orEmpty()
    val url = params.requestParameters["docsUrl"]?.firstOrNull()?.trim().orEmpty()
    if (!CodbiFormDesignerResourcePlugin.DOCS_LANGUAGE.matches(lang) || url.isEmpty()) return false
    CodbiSettingsStore.put(
        SYSTEM_MANDANT_ID, CodbiFormDesignerResourcePlugin.DOCS_FRONTEND_PREFIX + lang, url)
    return true
  }

  /** Deletes the config row so the plugin property / built-in default applies again. */
  private fun deleteDocsLanguage(params: IPluginServletActionParams) {
    val lang = params.requestParameters["docsLang"]?.firstOrNull()?.trim()?.lowercase().orEmpty()
    if (!CodbiFormDesignerResourcePlugin.DOCS_LANGUAGE.matches(lang)) return
    CodbiSettingsStore.delete(
        SYSTEM_MANDANT_ID, CodbiFormDesignerResourcePlugin.DOCS_FRONTEND_PREFIX + lang)
  }

  private fun urlEncode(value: String): String =
      java.net.URLEncoder.encode(value, StandardCharsets.UTF_8.name()).replace("+", "%20")

  private fun renderPage(
      locale: Locale,
      embedded: Boolean,
      error: String?,
      contextPath: String
  ): IPluginServletActionRetVal {
    val logoUrl =
        "$contextPath/plugin?name=Resource&Path=" +
            urlEncode("/com/github/xima_formcycle_entwicklerkreis/fc/plugin/codbi/Symbol_CodBi.svg")
    val users = loadUsers()
    val stored =
        CodbiSettingsStore.get(SYSTEM_MANDANT_ID, CodbiSettingsStore.APIDOC_SYNC_USERS_KEY)
    val inherited = stored == null
    val configClass = if (embedded) "codbi-config codbi-config--embedded" else "codbi-config"

    val html = buildString {
      append("<!doctype html>")
      append("<html lang=\"").append(locale.language).append("\">")
      append("<head>")
      append("<meta charset=\"utf-8\">")
      append("<meta name=\"viewport\" content=\"width=device-width, initial-scale=1\">")
      append("<title>").append(escapeHtml(localize("codbi.system.title", locale))).append("</title>")
      append(STYLE)
      append("</head>")
      append("<body>")
      append("<div class=\"").append(configClass).append("\">")
      append("<div class=\"brand\"><div class=\"brand-text\">")
      append("<span class=\"brand-title\">")
          .append(escapeHtml(localize("codbi.system.brandTitle", locale)))
          .append("</span>")
      append("<p class=\"scope\">")
          .append(escapeHtml(localize("codbi.system.scope", locale)))
          .append("</p></div>")
      append("<img src=\"").append(escapeHtml(logoUrl)).append("\" alt=\"CodBi\" title=\"CodBi\">")
      append("</div>")
      append("<h1 class=\"anim-row\" style=\"--i:0\">")
          .append(escapeHtml(localize("codbi.system.title", locale)))
          .append("</h1>")
      append("<p class=\"sub anim-row\" style=\"--i:1\">")
          .append(escapeHtml(localize("codbi.system.subtitle", locale)))
          .append("</p>")

      append("<div class=\"section anim-row\" style=\"--i:2\"><h2 class=\"section-title\">")
          .append(escapeHtml(localize("codbi.system.syncUsers.title", locale)))
          .append("</h2></div>")
      append("<p class=\"hint\">")
          .append(escapeHtml(localize("codbi.system.syncUsers.hint", locale)))
          .append("</p>")
      if (inherited) {
        append("<p class=\"hint\">")
            .append(escapeHtml(localize("codbi.system.syncUsers.inherited", locale)))
            .append("</p>")
      }

      append("<form method=\"post\" action=\"").append(escapeHtml(SERVLET_URL)).append("\" class=\"user-row\">")
      append("<input type=\"hidden\" name=\"action\" value=\"add\">")
      if (embedded) append("<input type=\"hidden\" name=\"embed\" value=\"1\">")
      append("<div class=\"field\"><label>")
          .append(escapeHtml(localize("codbi.system.syncUsers.username", locale)))
          .append("<input type=\"text\" name=\"username\" value=\"\"></label></div>")
      append("<button type=\"submit\" class=\"save\">")
          .append(escapeHtml(localize("codbi.system.syncUsers.add", locale)))
          .append("</button></form>")

      if (users.isEmpty()) {
        append("<p class=\"hint\">")
            .append(escapeHtml(localize("codbi.system.syncUsers.empty", locale)))
            .append("</p>")
      } else {
        for (user in users) {
          append("<div class=\"user-row\"><span class=\"user-name\">")
              .append(escapeHtml(user))
              .append("</span><form method=\"post\" action=\"")
              .append(escapeHtml(SERVLET_URL))
              .append("\"><input type=\"hidden\" name=\"action\" value=\"delete\">")
          if (embedded) append("<input type=\"hidden\" name=\"embed\" value=\"1\">")
          append("<input type=\"hidden\" name=\"username\" value=\"")
              .append(escapeHtml(user))
              .append("\"><button type=\"submit\" class=\"danger\">")
              .append(escapeHtml(localize("codbi.system.syncUsers.delete", locale)))
              .append("</button></form></div>")
        }
      }
      append("<div class=\"section anim-row\" style=\"--i:3\"><h2 class=\"section-title\">")
          .append(escapeHtml(localize("codbi.system.loader.title", locale)))
          .append("</h2></div>")
      append("<p class=\"hint\">")
          .append(escapeHtml(localize("codbi.system.loader.hint", locale)))
          .append("</p>")
      val loaderStored = storedLoaderValue()
      append("<p class=\"hint\">")
          .append(
              escapeHtml(
                  localize(
                      if (loaderStored != null) "codbi.system.loader.source.config"
                      else "codbi.system.loader.source.plugin",
                      locale)))
          .append("</p>")
      append("<form method=\"post\" action=\"")
          .append(escapeHtml(SERVLET_URL))
          .append("\" class=\"user-row\">")
      append("<input type=\"hidden\" name=\"action\" value=\"saveloader\">")
      if (embedded) append("<input type=\"hidden\" name=\"embed\" value=\"1\">")
      append("<label class=\"check\"><input type=\"checkbox\" id=\"loaderDisabled\" ")
          .append("name=\"loaderDisabled\"")
      if (loaderDisabledEffective()) append(" checked")
      append("><span>")
          .append(escapeHtml(localize("codbi.system.loader.disable", locale)))
          .append("</span></label>")
      append("<button type=\"submit\" class=\"save\">")
          .append(escapeHtml(localize("codbi.system.loader.save", locale)))
          .append("</button></form>")
      if (loaderStored != null) {
        append("<form method=\"post\" action=\"")
            .append(escapeHtml(SERVLET_URL))
            .append("\" class=\"user-row\">")
        append("<input type=\"hidden\" name=\"action\" value=\"resetloader\">")
        if (embedded) append("<input type=\"hidden\" name=\"embed\" value=\"1\">")
        append("<button type=\"submit\" class=\"danger\">")
            .append(escapeHtml(localize("codbi.system.loader.reset", locale)))
            .append("</button></form>")
      }

      append("<div class=\"section anim-row\" style=\"--i:4\"><h2 class=\"section-title\">")
          .append(escapeHtml(localize("codbi.system.docs.title", locale)))
          .append("</h2></div>")
      append("<p class=\"hint\">")
          .append(escapeHtml(localize("codbi.system.docs.hint", locale)))
          .append("</p>")
      if (error == "docs") {
        append("<p class=\"hint error\">")
            .append(escapeHtml(localize("codbi.system.docs.invalid", locale)))
            .append("</p>")
      }
      append("<form method=\"post\" action=\"")
          .append(escapeHtml(SERVLET_URL))
          .append("\" class=\"user-row\">")
      append("<input type=\"hidden\" name=\"action\" value=\"adddocslang\">")
      if (embedded) append("<input type=\"hidden\" name=\"embed\" value=\"1\">")
      append("<div class=\"field\"><label>")
          .append(escapeHtml(localize("codbi.system.docs.lang", locale)))
          .append("<input type=\"text\" name=\"docsLang\" value=\"\" maxlength=\"2\"></label></div>")
      append("<div class=\"field\"><label>")
          .append(escapeHtml(localize("codbi.system.docs.url", locale)))
          .append("<input type=\"text\" name=\"docsUrl\" value=\"\"></label></div>")
      append("<button type=\"submit\" class=\"save\">")
          .append(escapeHtml(localize("codbi.system.docs.add", locale)))
          .append("</button></form>")
      for (entry in loadDocsEntries()) {
        append("<div class=\"docs-row\"><span class=\"docs-lang\">")
            .append(escapeHtml(entry.lang))
            .append("</span><span class=\"docs-url\">")
            .append(escapeHtml(entry.url))
            .append("</span><span class=\"badge\">")
            .append(escapeHtml(localize("codbi.system.docs.source." + entry.source, locale)))
            .append("</span>")
        // Every row ends in the same trailing cell so the URL column stays aligned; only a
        // config row actually carries the delete control.
        if (entry.source == "config") {
          val removeLabel = escapeHtml(localize("codbi.system.docs.remove", locale))
          append("<form method=\"post\" action=\"")
              .append(escapeHtml(SERVLET_URL))
              .append("\" class=\"row-action\"><input type=\"hidden\" name=\"action\" ")
              .append("value=\"deletedocslang\">")
          if (embedded) append("<input type=\"hidden\" name=\"embed\" value=\"1\">")
          append("<input type=\"hidden\" name=\"docsLang\" value=\"")
              .append(escapeHtml(entry.lang))
              .append("\"><button type=\"submit\" class=\"icon-danger\" title=\"")
              .append(removeLabel)
              .append("\" aria-label=\"")
              .append(removeLabel)
              .append("\">")
              .append(TRASH_ICON_SVG)
              .append("</button></form>")
        } else {
          append("<span class=\"row-action\"></span>")
        }
        append("</div>")
      }

      append("<div class=\"section anim-row\" style=\"--i:5\"><h2 class=\"section-title\">")
          .append(escapeHtml(localize("codbi.system.globalVars.title", locale)))
          .append("</h2></div>")
      append("<p class=\"hint\">")
          .append(escapeHtml(localize("codbi.system.globalVars.hint", locale)))
          .append("</p>")
      append("<p class=\"hint\">")
          .append(escapeHtml(localize("codbi.system.globalVars.pluginOnlyHint", locale)))
          .append("</p>")
      if (error == "name") {
        append("<p class=\"hint error\">")
            .append(escapeHtml(localize("codbi.system.globalVars.invalidName", locale)))
            .append("</p>")
      }

      append("<form method=\"post\" action=\"")
          .append(escapeHtml(SERVLET_URL))
          .append("\" class=\"user-row\">")
      append("<input type=\"hidden\" name=\"action\" value=\"addvar\">")
      if (embedded) append("<input type=\"hidden\" name=\"embed\" value=\"1\">")
      append("<div class=\"field\"><label>")
          .append(escapeHtml(localize("codbi.system.globalVars.name", locale)))
          .append("<input type=\"text\" name=\"gvName\" value=\"\"></label></div>")
      append("<div class=\"field\"><label>")
          .append(escapeHtml(localize("codbi.system.globalVars.value", locale)))
          .append("<input type=\"text\" name=\"gvValue\" value=\"\"></label></div>")
      append("<button type=\"submit\" class=\"save\">")
          .append(escapeHtml(localize("codbi.system.globalVars.add", locale)))
          .append("</button></form>")

      val variables = loadGlobalVariables()
      if (variables.isEmpty()) {
        append("<p class=\"hint\">")
            .append(escapeHtml(localize("codbi.system.globalVars.empty", locale)))
            .append("</p>")
      } else {
        for (variable in variables) {
          append("<div class=\"user-row\"><span class=\"user-name\">")
              .append(escapeHtml(variable.name))
              .append("</span><span class=\"var-value\">")
              .append(escapeHtml(variable.value))
              .append("</span><span class=\"badge\">")
              .append(
                  escapeHtml(
                      localize(
                          if (variable.fromConfig) "codbi.system.globalVars.source.config"
                          else "codbi.system.globalVars.source.plugin",
                          locale)))
              .append("</span>")
          if (variable.fromConfig) {
            append("<form method=\"post\" action=\"")
                .append(escapeHtml(SERVLET_URL))
                .append("\"><input type=\"hidden\" name=\"action\" value=\"deletevar\">")
            if (embedded) append("<input type=\"hidden\" name=\"embed\" value=\"1\">")
            append("<input type=\"hidden\" name=\"gvName\" value=\"")
                .append(escapeHtml(variable.name))
                .append("\"><button type=\"submit\" class=\"danger\">")
                .append(escapeHtml(localize("codbi.system.globalVars.delete", locale)))
                .append("</button></form>")
          }
          append("</div>")
        }
      }

      append("</div></body></html>")
    }

    val response = ServletResponse(EResponseType.HTML, html)
    response.encoding = StandardCharsets.UTF_8.name()
    return PluginServletActionRetVal(response)
  }

  private fun redirectPage(
      params: IPluginServletActionParams,
      embedded: Boolean,
      error: String? = null
  ): IPluginServletActionRetVal {
    val contextPath = runCatching { params.contextPath }.getOrNull().orEmpty()
    val location =
        buildString {
          append(contextPath).append("/").append(SERVLET_URL)
          if (embedded) append("&embed=1")
          if (!error.isNullOrBlank()) append("&err=").append(error)
        }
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
    /** Servlet action name (`plugin?name=CodBi_ApiDocSyncUsers`). */
    const val SERVLET_ACTION_NAME: String = "CodBi_ApiDocSyncUsers"

    /** Portal page rendered inside the backend frame. */
    const val PAGE_TARGET_URL: String = "protected/system-config.xhtml"

    /** System-wide owner id for the setting row. */
    private const val SYSTEM_MANDANT_ID: Long = CodbiSettingsStore.SYSTEM_MANDANT_ID

    /** Valid global-variable names: a JavaScript-friendly identifier (letters, digits, underscore). */
    private val GLOBAL_VARIABLE_NAME: Regex = Regex("[A-Za-z][A-Za-z0-9_]*")

    /** Red trashcan glyph for the "remove override" control of the documentation list. */
    private const val TRASH_ICON_SVG: String =
        "<svg viewBox=\"0 0 24 24\" aria-hidden=\"true\" focusable=\"false\">" +
            "<path d=\"M9 3h6l1 2h4v2H4V5h4l1-2zM6 9h12l-1 12H7L6 9z\"/>" +
            "</svg>"

    private const val SERVLET_URL: String = "plugin?name=CodBi_ApiDocSyncUsers"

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
        .codbi-config label { display:block; font-weight:600; margin:0 0 4px; }
        .codbi-config input[type=text] { width:100%; box-sizing:border-box; padding:8px 10px; border:2px solid darkorange; border-radius:6px; font:inherit; }
        .codbi-config .hint { font-size:12px; color:#7b8794; margin:4px 0 10px; }
        .codbi-config .section { border-top:1px solid #e4e7eb; margin-top:24px; padding-top:16px; }
        .codbi-config .section-title { font-size:16px; font-weight:700; color:#1f2933; margin:0 0 4px; }
        .codbi-config .user-row { display:flex; gap:10px; align-items:flex-end; flex-wrap:wrap; border-top:1px solid #e4e7eb; padding:10px 0; }
        .codbi-config .user-row .field { flex:1 1 220px; margin:0; }
        .codbi-config .user-name { flex:1 1 220px; font-weight:700; }
        .codbi-config .var-value { flex:1 1 220px; color:#3e4c59; word-break:break-all; }
        .codbi-config .docs-row { display:grid; grid-template-columns:64px minmax(0,1fr) 110px 36px; gap:10px; align-items:center; border-top:1px solid #e4e7eb; padding:10px 0; }
        .codbi-config .docs-lang { font-weight:700; }
        .codbi-config .docs-url { color:#3e4c59; word-break:break-all; }
        .codbi-config .docs-row .badge { justify-self:start; }
        .codbi-config .row-action { display:flex; align-items:center; justify-content:flex-end; margin:0; }
        .codbi-config .icon-danger { display:inline-flex; align-items:center; justify-content:center; width:32px; height:32px; padding:0; border:0; background:transparent; color:#c0392b; border-radius:6px; cursor:pointer; }
        .codbi-config .icon-danger:hover { background:#fdecea; }
        .codbi-config .icon-danger svg { width:18px; height:18px; fill:currentColor; }
        .codbi-config .check { display:flex; align-items:center; gap:8px; flex:1 1 320px; font-weight:600; margin:0; }
        .codbi-config .check input[type=checkbox] { width:18px; height:18px; margin:0; }
        .codbi-config .check span { font-weight:600; }
        .codbi-config .badge { font-size:11px; font-weight:700; text-transform:uppercase; letter-spacing:.04em; color:#52606d; background:#f0f4f8; border:1px solid #d9e2ec; border-radius:999px; padding:2px 8px; }
        .codbi-config .error { color:#c0392b; }
        .codbi-config .save { background:#1976d2; color:#fff; border:0; border-radius:6px; padding:9px 18px; font:inherit; cursor:pointer; }
        .codbi-config .save:hover { background:#1565c0; }
        .codbi-config .danger { background:#fff; color:#c0392b; border:2px solid #e74c3c; border-radius:6px; padding:8px 12px; font:inherit; cursor:pointer; }
        .codbi-config .danger:hover { background:#fdecea; }
        html::-webkit-scrollbar, body::-webkit-scrollbar { width:10px; height:10px; }
        html::-webkit-scrollbar-thumb, body::-webkit-scrollbar-thumb { background:darkorange; border-radius:5px; }
        html::-webkit-scrollbar-track, body::-webkit-scrollbar-track { background:#f0f0f0; }
        html { scrollbar-width:thin; scrollbar-color:darkorange #f0f0f0; }
        </style>
        """.trimIndent()
  }
}
