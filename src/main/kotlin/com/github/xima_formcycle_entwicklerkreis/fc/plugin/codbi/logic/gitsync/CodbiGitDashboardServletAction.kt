package com.github.xima_formcycle_entwicklerkreis.fc.plugin.codbi.logic.gitsync

import com.github.xima_formcycle_entwicklerkreis.fc.plugin.codbi.localize
import com.github.xima_formcycle_entwicklerkreis.fc.plugin.codbi.logic.CodbiFormProperties
import com.github.xima_formcycle_entwicklerkreis.fc.plugin.codbi.logic.cb.AiSystemConfigProvider
import com.github.xima_formcycle_entwicklerkreis.fc.plugin.codbi.logic.mirror.MirrorFormAccess
import de.xima.fc.form.common.models.XForm
import de.xima.fc.interfaces.plugin.param.servlet.IPluginServletActionParams
import de.xima.fc.interfaces.plugin.retval.servlet.IPluginServletActionRetVal
import de.xima.fc.mdl.fdv.EResponseType
import de.xima.fc.mdl.response.ServletResponse
import de.xima.fc.plugin.interfaces.servlet.IPluginServletAction
import de.xima.fc.plugin.models.retval.servlet.PluginServletActionRetVal
import java.nio.charset.StandardCharsets
import java.util.Locale
import org.slf4j.LoggerFactory

/**
 * Serves the **CodBi → Code → Git** dashboard page.
 *
 * Lists every form of the current scope (mandant, or the whole server when opened from the system
 * settings) that is bound to a repository via its `codbi-prop-git-repo-url` form property, and shows
 * its sync status: up to date, behind or error (computed by [GitSyncStatus]).
 *
 * The page is embedded chromeless (`embed=1`) inside `protected/git-config.xhtml`, exactly like the
 * other CodBi config pages.
 *
 * @since 1.1.0
 */
class CodbiGitDashboardServletAction : IPluginServletAction {

  private val logger = LoggerFactory.getLogger(CodbiGitDashboardServletAction::class.java)

  override fun getName(): String = SERVLET_ACTION_NAME

  override fun execute(params: IPluginServletActionParams): IPluginServletActionRetVal {
    val locale = runCatching { params.locale }.getOrNull() ?: Locale.ENGLISH
    val embedded = isEmbedded(params)
    val mandantId = AiSystemConfigProvider.resolveMandantId(params)
    val contextPath = runCatching { params.contextPath }.getOrNull().orEmpty()
    return try {
      val userContext =
          if (mandantId > 0L) MirrorFormAccess.userContextFor(backendUser(params))
          else MirrorFormAccess.systemContext()
      val rows = buildRows(userContext)
      renderPage(locale, embedded, mandantId, contextPath, rows)
    } catch (x: Exception) {
      logger.warn("[GitDashboard] failed: {}", x.message, x)
      htmlResponse(
          "<!doctype html><html><head><meta charset=\"utf-8\"><title>" +
              escapeHtml(localize("codbi.git.error.title", locale)) +
              "</title></head><body><h1>" +
              escapeHtml(localize("codbi.git.error.title", locale)) +
              "</h1><p>" + escapeHtml(x.message ?: x.javaClass.simpleName) + "</p></body></html>")
    }
  }

  /** One dashboard row. */
  private data class Row(
      val formName: String,
      val repoUrl: String,
      val branch: String,
      val status: String,
      val headSha: String)

  /** Collects the rows for every form of [userContext] that is bound to a repository. */
  private fun buildRows(userContext: Any?): List<Row> {
    val rows = ArrayList<Row>()
    for (form in MirrorFormAccess.listForms(userContext)) {
      val json = MirrorFormAccess.loadFormJson(userContext, form.key) ?: continue
      val props =
          runCatching {
                val fp = XForm(json).formProperties ?: return@runCatching null
                CodbiFormProperties(fp)
              }
              .getOrNull()
              ?: continue
      if (props.gitRepoUrl.isBlank()) continue
      val result = GitSyncStatus.compute(userContext, form.key, props)
      val status =
          when {
            !result.ok -> "error"
            result.upToDate -> "up_to_date"
            else -> "behind"
          }
      rows.add(
          Row(
              formName = form.name,
              repoUrl = props.gitRepoUrl,
              branch = props.gitBranch.trim().ifBlank { "main" },
              status = status,
              headSha = result.headSha))
    }
    return rows
  }

  private fun renderPage(
      locale: Locale,
      embedded: Boolean,
      mandantId: Long,
      contextPath: String,
      rows: List<Row>
  ): IPluginServletActionRetVal {
    val logoUrl =
        "$contextPath/plugin?name=Resource&Path=" +
            urlEncode("/com/github/xima_formcycle_entwicklerkreis/fc/plugin/codbi/Symbol_CodBi.svg")
    val scopeKey = if (mandantId <= 0L) "codbi.git.scope.system" else "codbi.git.scope.mandant"
    val configClass = if (embedded) "codbi-config codbi-config--embedded" else "codbi-config"

    val html = buildString {
      append("<!doctype html>")
      append("<html lang=\"").append(locale.language).append("\">")
      append("<head>")
      append("<meta charset=\"utf-8\">")
      append("<meta name=\"viewport\" content=\"width=device-width, initial-scale=1\">")
      append("<title>").append(escapeHtml(localize("codbi.git.title", locale))).append("</title>")
      append(STYLE)
      append("</head>")
      append("<body>")
      append("<div class=\"").append(configClass).append("\">")
      append("<div class=\"brand\"><div class=\"brand-text\">")
      append("<span class=\"brand-title\">")
          .append(escapeHtml(localize("codbi.git.brandTitle", locale)))
          .append("</span>")
      append("<p class=\"scope\">").append(escapeHtml(localize(scopeKey, locale))).append("</p></div>")
      append("<img src=\"").append(escapeHtml(logoUrl)).append("\" alt=\"CodBi\" title=\"CodBi\">")
      append("</div>")
      append("<h1 class=\"anim-row\" style=\"--i:0\">")
          .append(escapeHtml(localize("codbi.git.title", locale))).append("</h1>")
      append("<p class=\"sub anim-row\" style=\"--i:1\">")
          .append(escapeHtml(localize("codbi.git.subtitle", locale))).append("</p>")

      if (rows.isEmpty()) {
        append("<p class=\"empty\">").append(escapeHtml(localize("codbi.git.empty", locale))).append("</p>")
      } else {
        append("<div class=\"table-wrap anim-row\" style=\"--i:2\"><table>")
        append("<thead><tr>")
        append("<th>").append(escapeHtml(localize("codbi.git.table.form", locale))).append("</th>")
        append("<th>").append(escapeHtml(localize("codbi.git.table.repo", locale))).append("</th>")
        append("<th>").append(escapeHtml(localize("codbi.git.table.branch", locale))).append("</th>")
        append("<th>").append(escapeHtml(localize("codbi.git.table.status", locale))).append("</th>")
        append("</tr></thead><tbody>")
        for (row in rows) {
          append("<tr>")
          append("<td>").append(escapeHtml(row.formName)).append("</td>")
          append("<td class=\"mono\">").append(escapeHtml(row.repoUrl)).append("</td>")
          append("<td class=\"mono\">").append(escapeHtml(row.branch)).append("</td>")
          append("<td class=\"status status--").append(row.status).append("\">")
              .append(escapeHtml(localize("codbi.git.status." + row.status, locale)))
              .append("</td>")
          append("</tr>")
        }
        append("</tbody></table></div>")
      }
      append("</div></body></html>")
    }

    val response = ServletResponse(EResponseType.HTML, html)
    response.encoding = StandardCharsets.UTF_8.name()
    return PluginServletActionRetVal(response)
  }

  private fun isEmbedded(params: IPluginServletActionParams): Boolean {
    val raw = params.requestParameters["embed"]?.firstOrNull()?.trim().orEmpty()
    return raw == "1" || raw.equals("true", ignoreCase = true)
  }

  private fun backendUser(params: IPluginServletActionParams): Any? =
      runCatching { params.javaClass.getMethod("getBenutzer").invoke(params) }.getOrNull()

  private fun urlEncode(value: String): String =
      java.net.URLEncoder.encode(value, StandardCharsets.UTF_8.name()).replace("+", "%20")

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
    /** Servlet action name (`plugin?name=CodBi_GitDashboard`). */
    const val SERVLET_ACTION_NAME: String = "CodBi_GitDashboard"

    /** Portal page rendered inside the backend frame (the Git dashboard). */
    const val PAGE_TARGET_URL: String = "protected/git-config.xhtml"

    private const val SERVLET_URL: String = "plugin?name=CodBi_GitDashboard"

    private val STYLE: String =
        """
        <style>
        .codbi-config { max-width: 960px; margin: 24px auto; font: 14px/1.5 system-ui,-apple-system,'Segoe UI',sans-serif; color:#1f2933; padding:0 16px; }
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
        .codbi-config .empty { color:#616e7c; border:1px dashed #cbd5e1; border-radius:6px; padding:18px; }
        .codbi-config .table-wrap { overflow-x:auto; border:1px solid #e4e7eb; border-radius:6px; }
        .codbi-config table { width:100%; border-collapse:collapse; font-size:13px; }
        .codbi-config th { text-align:left; background:#f6f8fa; border-bottom:1px solid #e4e7eb; padding:8px 10px; font-weight:600; white-space:nowrap; }
        .codbi-config td { border-bottom:1px solid #eef1f4; padding:8px 10px; vertical-align:top; }
        .codbi-config tr:last-child td { border-bottom:0; }
        .codbi-config .mono { font-family:ui-monospace,SFMono-Regular,Consolas,"Liberation Mono",monospace; font-size:12px; word-break:break-all; }
        .codbi-config .status { font-weight:700; white-space:nowrap; }
        .codbi-config .status--up_to_date { color:#1a7f37; }
        .codbi-config .status--behind { color:#b26a00; }
        .codbi-config .status--error { color:#c62828; }
        html::-webkit-scrollbar, body::-webkit-scrollbar { width:10px; height:10px; }
        html::-webkit-scrollbar-thumb, body::-webkit-scrollbar-thumb { background:darkorange; border-radius:5px; }
        html::-webkit-scrollbar-track, body::-webkit-scrollbar-track { background:#f0f0f0; }
        html { scrollbar-width:thin; scrollbar-color:darkorange #f0f0f0; }
        </style>
        """.trimIndent()
  }
}
