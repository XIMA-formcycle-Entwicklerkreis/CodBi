package com.github.xima_formcycle_entwicklerkreis.fc.plugin.codbi.logic.gitsync

import com.alibaba.fastjson.JSONArray
import com.alibaba.fastjson.JSONObject
import com.github.xima_formcycle_entwicklerkreis.fc.plugin.codbi.logic.CodbiFormProperties
import com.github.xima_formcycle_entwicklerkreis.fc.plugin.codbi.logic.mirror.MirrorFormAccess
import com.github.xima_formcycle_entwicklerkreis.fc.plugin.codbi.model.Constants.GIT_MAP_DESIGNER_CSS
import com.github.xima_formcycle_entwicklerkreis.fc.plugin.codbi.model.Constants.GIT_MAP_DESIGNER_JS
import com.github.xima_formcycle_entwicklerkreis.fc.plugin.codbi.model.Constants.GIT_MAP_FILES_DIR
import com.github.xima_formcycle_entwicklerkreis.fc.plugin.codbi.model.Constants.GIT_SERVLET_ACTION_NAME
import de.xima.fc.form.common.models.XForm
import de.xima.fc.interfaces.plugin.param.servlet.IPluginServletActionParams
import de.xima.fc.interfaces.plugin.retval.servlet.IPluginServletActionRetVal
import de.xima.fc.mdl.fdv.EResponseType
import de.xima.fc.mdl.response.ServletResponse
import de.xima.fc.plugin.interfaces.servlet.IPluginServletAction
import de.xima.fc.plugin.models.retval.servlet.PluginServletActionRetVal
import org.slf4j.LoggerFactory

/**
 * Servlet action that pulls the form designer's JS/CSS and the form's file-management files from a
 * Forgejo/Gitea (or GitHub/GitLab-compatible) repository and reports whether the form content is up
 * to date with the repository.
 *
 * Endpoint: `plugin?name=CodBi_GitSync&action=…`.
 *
 * The repository URL, branch and access token are read from the form's CodBi properties
 * (`codbi-prop-git-repo-url` / `codbi-prop-git-branch` / `codbi-prop-git-token`), which the designer
 * panel persists. The token is therefore never sent by the browser and never leaves the backend.
 *
 * @since 1.1.0
 */
class CodbiGitSyncServletAction : IPluginServletAction {

  private val logger = LoggerFactory.getLogger(CodbiGitSyncServletAction::class.java)

  override fun getName(): String = GIT_SERVLET_ACTION_NAME

  override fun execute(params: IPluginServletActionParams): IPluginServletActionRetVal {
    val action = params.requestParameters["action"]?.firstOrNull()?.trim()?.lowercase().orEmpty()
    val userContext = MirrorFormAccess.userContextFor(backendUser(params))
    val formKey = params.requestParameters["form"]?.firstOrNull()?.trim().orEmpty()
    return try {
      when (action) {
        "resolve" -> resolve(params)
        "status" -> status(userContext, formKey)
        "pull" -> pull(userContext, formKey)
        else -> status(userContext, formKey)
      }
    } catch (x: Exception) {
      logger.warn("[GitSync] action '{}' failed: {}", action, x.message, x)
      jsonResponse(body("ok" to false, "error" to (x.message ?: "Unknown error")))
    }
  }

  // region Actions

  /** `action=resolve&repoUrl=…` — normalizes a repository URL for the UI. */
  private fun resolve(params: IPluginServletActionParams): IPluginServletActionRetVal {
    val repoUrl = params.requestParameters["repoUrl"]?.firstOrNull()
    val repo = GitSync.parseRepo(repoUrl)
    return if (repo == null) {
      jsonResponse(body("ok" to false, "error" to "Invalid repository URL"))
    } else {
      jsonResponse(body("ok" to true, "base" to repo.base, "owner" to repo.owner, "repo" to repo.repo))
    }
  }

  /**
   * `action=status&form=project-<id>` — compares the mapped repository files against the form's
   * current designer JS/CSS and file-management content.
   */
  private fun status(userContext: Any?, formKey: String): IPluginServletActionRetVal {
    val props = formProperties(userContext, formKey) ?: return unconfigured()
    if (props.gitRepoUrl.isBlank()) return unconfigured()
    val result = GitSyncStatus.compute(userContext, formKey, props)
    if (!result.ok) return jsonResponse(body("ok" to false, "error" to result.error))

    val files = JSONArray()
    for (file in result.files) {
      files.add(
          JSONObject().fluentPut("path", file.path).fluentPut("repoSha", file.repoSha)
              .fluentPut("currentSha", file.currentSha).fluentPut("status", file.status))
    }
    val stale = JSONArray()
    for (name in result.stale) stale.add(name)

    return jsonResponse(
        body(
            "ok" to true,
            "upToDate" to result.upToDate,
            "headSha" to result.headSha,
            "branch" to result.branch,
            "files" to files,
            "stale" to stale))
  }

  /** `action=pull&form=project-<id>` — writes the mapped repository files into the form. */
  private fun pull(userContext: Any?, formKey: String): IPluginServletActionRetVal {
    val cfg = config(userContext, formKey) ?: return unconfigured()
    val repo = GitSync.parseRepo(cfg.repoUrl)
    if (repo == null) return jsonResponse(body("ok" to false, "error" to "Invalid repository URL"))

    val repoFiles = GitSync.listFiles(repo, cfg.branch, cfg.token)
    if (repoFiles.isEmpty()) {
      return jsonResponse(body("ok" to false, "error" to "Repository not reachable or empty"))
    }
    val contents = GitSync.readFiles(repo, cfg.branch, cfg.token, repoFiles)
    if (contents.isEmpty()) {
      return jsonResponse(body("ok" to false, "error" to "No readable files in the repository"))
    }

    val updated = JSONArray()
    val errors = JSONArray()
    var ok = true

    // Designer CSS / JS.
    val cssPath = GIT_MAP_DESIGNER_CSS
    val jsPath = GIT_MAP_DESIGNER_JS
    val css = contents[cssPath]
    val js = contents[jsPath]
    if (css != null || js != null) {
      for (result in FormGitContent.writeDesignerContent(userContext, formKey, css, js)) {
        if (result.ok) updated.add(result.path) else errors.add("${result.path}: ${result.error}")
        if (!result.ok) ok = false
      }
    }

    // File-management entries.
    val filesDir = GIT_MAP_FILES_DIR
    for ((path, content) in contents) {
      if (!path.startsWith(filesDir)) continue
      val name = path.removePrefix(filesDir)
      if (name.isBlank()) continue
      val result = FormGitContent.writeFormFile(userContext, formKey, name, content)
      if (result.ok) updated.add(path) else errors.add("${path}: ${result.error}")
      if (!result.ok) ok = false
    }

    // Remove form files that no longer exist in the repository (the designer confirms this BEFORE
    // the pull begins, see CodbiGitSyncEditor.pull).
    val removed = JSONArray()
    val repoFileNames = contents.keys.filter { it.startsWith(filesDir) }.map { it.removePrefix(filesDir) }.toSet()
    for (name in FormGitContent.listFormFiles(userContext, formKey).keys) {
      if (name in repoFileNames) continue
      val result = FormGitContent.deleteFormFile(userContext, formKey, name)
      if (result.ok) removed.add(name) else errors.add("${name}: ${result.error}")
      if (!result.ok) ok = false
    }

    return jsonResponse(
        body(
            "ok" to ok,
            "updated" to updated,
            "removed" to removed,
            "errors" to errors,
            "headSha" to (GitSync.headSha(repo, cfg.branch, cfg.token).orEmpty())))
  }

  // endregion Actions

  // region Helpers

  private data class Config(val repoUrl: String, val branch: String, val token: String)

  /** Reads the form's repository-sync configuration, or `null` when no repo URL is configured. */
  private fun config(userContext: Any?, formKey: String): Config? {
    val props = formProperties(userContext, formKey) ?: return null
    val repoUrl = props.gitRepoUrl.trim()
    if (repoUrl.isEmpty()) return null
    return Config(
        repoUrl = repoUrl,
        branch = props.gitBranch.trim().ifBlank { "main" },
        token = props.gitToken.trim())
  }

  private fun formProperties(userContext: Any?, formKey: String): CodbiFormProperties? {
    val json = MirrorFormAccess.loadFormJson(userContext, formKey) ?: return null
    return runCatching {
          val form = XForm(json)
          val fp = form.formProperties ?: return null
          CodbiFormProperties(fp)
        }
        .getOrNull()
  }

  private fun unconfigured(): IPluginServletActionRetVal =
      jsonResponse(body("ok" to false, "error" to "No repository configured for this form"))

  private fun backendUser(params: IPluginServletActionParams): Any? =
      runCatching { params.javaClass.getMethod("getBenutzer").invoke(params) }.getOrNull()

  private fun body(vararg pairs: Pair<String, Any?>): JSONObject =
      JSONObject().apply { for ((key, value) in pairs) put(key, value) }

  private fun jsonResponse(json: JSONObject): IPluginServletActionRetVal =
      PluginServletActionRetVal(ServletResponse(EResponseType.JSON, json.toJSONString()))

  // endregion Helpers
}
