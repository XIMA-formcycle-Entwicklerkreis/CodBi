package com.github.xima_formcycle_entwicklerkreis.fc.plugin.codbi.logic.gitsync

import com.alibaba.fastjson.JSONArray
import com.alibaba.fastjson.JSONObject
import com.github.xima_formcycle_entwicklerkreis.fc.plugin.codbi.logic.CodbiFormProperties
import com.github.xima_formcycle_entwicklerkreis.fc.plugin.codbi.logic.mirror.MirrorFormAccess
import com.github.xima_formcycle_entwicklerkreis.fc.plugin.codbi.model.Constants.DESIGNER_PROPERTY_GIT_REPO_URL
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
    val mandantId = GitCredentials.resolveMandantId(params)
    logger.info("[GitSync] execute action='{}' form='{}' backendUser='{}' userContext={}",
        action, formKey, describeBackendUser(backendUser(params)), userContext?.javaClass?.name)
    return try {
      when (action) {
        "resolve" -> resolve(params)
        "status" -> status(params, userContext, formKey, mandantId)
        "pull" -> pull(params, userContext, formKey, mandantId)
        "push" -> push(userContext, formKey, mandantId)
        "history" -> history(userContext, formKey, mandantId)
        else -> status(params, userContext, formKey, mandantId)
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
    if (repo == null) {
      logger.info("[GitSync] resolve: could not parse repoUrl='{}' -> invalid", repoUrl)
      return jsonResponse(body("ok" to false, "error" to "Invalid repository URL"))
    }
    logger.info("[GitSync] resolve: repoUrl='{}' -> base='{}' owner='{}' repo='{}' apiBase='{}'",
        repoUrl, repo.base, repo.owner, repo.repo, repo.apiBase)
    return jsonResponse(body("ok" to true, "base" to repo.base, "owner" to repo.owner, "repo" to repo.repo))
  }

  /**
   * `action=status&form=project-<id>` — compares the mapped repository files against the form's
   * current designer JS/CSS and file-management content.
   */
  private fun status(
      params: IPluginServletActionParams,
      userContext: Any?,
      formKey: String,
      mandantId: Long
  ): IPluginServletActionRetVal {
    val props = formProperties(userContext, formKey)
    if (props == null) {
      logger.info("[GitSync] status: formProperties is null (form json/formProperties block missing) for form='{}'", formKey)
      return unconfigured()
    }
    if (props.gitRepoUrl.isBlank()) {
      logger.info("[GitSync] status: gitRepoUrl is blank -> unconfigured. branch='{}' tokenSet={} for form='{}'",
          props.gitBranch, props.gitToken.isNotBlank(), formKey)
      return unconfigured()
    }
    val ref = params.requestParameters["ref"]?.firstOrNull()?.trim().orEmpty().ifBlank { null }
    logger.info("[GitSync] status: repoUrl='{}' branch='{}' ref='{}' tokenSet={} for form='{}'",
        props.gitRepoUrl, props.gitBranch, ref, props.gitToken.isNotBlank(), formKey)
    val result = GitSyncStatus.compute(userContext, formKey, props, mandantId, ref)
    if (!result.ok) {
      logger.info("[GitSync] status: compute failed for form='{}': {}", formKey, result.error)
      return jsonResponse(body("ok" to false, "error" to result.error))
    }
    logger.info("[GitSync] status: upToDate={} headSha='{}' files={} staleCount={} for form='{}'",
        result.upToDate, result.headSha, result.files.size, result.stale.size, formKey)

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
            "headDate" to result.headDate,
            "formDate" to result.formDate,
            "branch" to result.branch,
            "files" to files,
            "stale" to stale))
  }

  /**
   * `action=pull&form=project-<id>[&remove=<name>,<name>,…]` — writes the mapped repository files
   * into the form. Only the stale form files named in the `remove` parameter are deleted (the pull
   * confirmation dialog sends the checked file names).
   */
  private fun pull(
      params: IPluginServletActionParams,
      userContext: Any?,
      formKey: String,
      mandantId: Long
  ): IPluginServletActionRetVal {
    val cfg = config(userContext, formKey) ?: return unconfigured()
    val repo = GitSync.parseRepo(cfg.repoUrl)
    if (repo == null) return jsonResponse(body("ok" to false, "error" to "Invalid repository URL"))

    // Per-form credentials take precedence; blank per-form values fall back to the general
    // credentials configured under CodBi > Code > Git.
    val perForm = GitSync.Auth(cfg.username, cfg.password)
    val auth = if (perForm.active) perForm else GitCredentials.effectiveAuth(mandantId)
    val ref = params.requestParameters["ref"]?.firstOrNull()?.trim().orEmpty().ifBlank { null }
    val repoFiles =
        if (ref == null) GitSync.listFiles(repo, cfg.branch, cfg.token, auth)
        else GitSync.listFilesAt(repo, ref, cfg.token, auth)
    if (repoFiles.isEmpty()) {
      return jsonResponse(body("ok" to false, "error" to "Repository not reachable or empty"))
    }
    val contents = GitSync.readFiles(repo, ref ?: cfg.branch, cfg.token, repoFiles, auth)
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

    // File-management entries: repo files under `Form/files/<name>` AND direct `Form/<name>` children
    // (everything except designer.css / designer.js) both map to a form file named `<name>`.
    val filesDir = GIT_MAP_FILES_DIR
    fun fileManagementName(path: String): String? =
        when {
          path.startsWith(filesDir) -> path.removePrefix(filesDir)
          path.startsWith("Form/") && path != cssPath && path != jsPath ->
              path.removePrefix("Form/").takeIf { it.isNotEmpty() && !it.contains("/") }
          else -> null
        }?.takeIf { it.isNotBlank() }

    for ((path, content) in contents) {
      val name = fileManagementName(path) ?: continue
      val result = FormGitContent.writeFormFile(userContext, formKey, name, content)
      if (result.ok) updated.add(path) else errors.add("${path}: ${result.error}")
      if (!result.ok) ok = false
    }

    // Remove form files that no longer exist in the repository. The designer confirmation popup sends
    // the file names the user checked (`remove`), so unchecked files remain in the form.
    val removed = JSONArray()
    val requestedRemove =
        params.requestParameters["remove"]?.firstOrNull().orEmpty()
            .split(",")
            .map { it.trim() }
            .filter { it.isNotEmpty() }
            .toSet()
    val repoFileNames = contents.keys.mapNotNull { fileManagementName(it) }.toSet()
    for (name in FormGitContent.listFormFiles(userContext, formKey).keys) {
      if (name in repoFileNames) continue
      if (name !in requestedRemove) continue
      val result = FormGitContent.deleteFormFile(userContext, formKey, name)
      if (result.ok) removed.add(name) else errors.add("${name}: ${result.error}")
      if (!result.ok) ok = false
    }

    logger.info("[GitSync] pull: ok={} updated={} removed={} errors={} for form='{}'",
        ok, updated.size, removed.size, errors.size, formKey)
    return jsonResponse(
        body(
            "ok" to ok,
            "updated" to updated,
            "removed" to removed,
            "errors" to errors,
            "headSha" to (GitSync.headSha(repo, cfg.branch, cfg.token, auth).orEmpty())))
  }

  /**
   * `action=push&form=project-<id>` — writes the form's current designer JS/CSS and file-management
   * files back into the repository (creating missing files and updating existing ones). This is the
   * inverse of [pull]: it publishes the local form state to the configured repository.
   */
  private fun push(userContext: Any?, formKey: String, mandantId: Long): IPluginServletActionRetVal {
    val cfg = config(userContext, formKey) ?: return unconfigured()
    val repo = GitSync.parseRepo(cfg.repoUrl)
    if (repo == null) return jsonResponse(body("ok" to false, "error" to "Invalid repository URL"))
    val perForm = GitSync.Auth(cfg.username, cfg.password)
    val auth = if (perForm.active) perForm else GitCredentials.effectiveAuth(mandantId)

    val css = FormGitContent.readDesignerCss(userContext, formKey)
    val js = FormGitContent.readDesignerJs(userContext, formKey)
    val formFiles = FormGitContent.listFormFiles(userContext, formKey)

    // Current repo blobs supply the `sha` that the contents API requires when updating a file.
    val shaByPath = GitSync.listFiles(repo, cfg.branch, cfg.token, auth).associate { it.path to it.sha }

    // A form file may live at `Form/files/<name>` OR directly at `Form/<name>` in the repository.
    // Push back to whichever path already exists (falling back to `Form/files/<name>` for new files).
    fun repoPathFor(name: String): String {
      val filesPath = GIT_MAP_FILES_DIR + name
      val directPath = "Form/$name"
      return when {
        shaByPath.containsKey(filesPath) -> filesPath
        shaByPath.containsKey(directPath) -> directPath
        else -> filesPath
      }
    }

    // The sha of an existing file usually comes from the tree listing; if it is absent (the tree did
    // not surface the file) ask the contents API directly before treating the write as a create.
    fun shaFor(path: String): String? = shaByPath[path] ?: GitSync.fileSha(repo, cfg.branch, cfg.token, path, auth)

    val pushed = JSONArray()
    val errors = JSONArray()
    val errorMessages = mutableListOf<String>()
    var ok = true

    fun pushOne(path: String, content: String) {
      val error =
          GitSync.writeFile(
              repo,
              cfg.branch,
              cfg.token,
              path,
              content,
              "CodBi: push form designer content",
              auth,
              shaFor(path))
      if (error == null) pushed.add(path) else {
        errors.add(path)
        errorMessages.add("$path: $error")
        ok = false
      }
    }

    // Only push the designer CSS/JS when the form actually defines them (avoids blanking the repo).
    if (css.isNotBlank()) pushOne(GIT_MAP_DESIGNER_CSS, css)
    if (js.isNotBlank()) pushOne(GIT_MAP_DESIGNER_JS, js)
    for ((name, content) in formFiles) {
      pushOne(repoPathFor(name), content)
    }

    logger.info("[GitSync] push: ok={} pushed={} errors={} for form='{}'",
        ok, pushed.size, errors.size, formKey)
    return jsonResponse(
        body(
            "ok" to ok,
            "pushed" to pushed,
            "errors" to errors,
            "error" to if (errorMessages.isEmpty()) null else errorMessages.joinToString("; ")))
  }

  /** `action=history&form=project-<id>` — lists recent commits of the configured branch. */
  private fun history(userContext: Any?, formKey: String, mandantId: Long): IPluginServletActionRetVal {
    val cfg = config(userContext, formKey) ?: return unconfigured()
    val repo = GitSync.parseRepo(cfg.repoUrl)
    if (repo == null) return jsonResponse(body("ok" to false, "error" to "Invalid repository URL"))
    val perForm = GitSync.Auth(cfg.username, cfg.password)
    val auth = if (perForm.active) perForm else GitCredentials.effectiveAuth(mandantId)
    val commits = GitSync.listCommits(repo, cfg.branch, cfg.token, auth)
    val arr = JSONArray()
    for (commit in commits) {
      arr.add(
          JSONObject()
              .fluentPut("sha", commit.sha)
              .fluentPut("date", commit.date)
              .fluentPut("message", commit.message))
    }
    return jsonResponse(body("ok" to true, "branch" to cfg.branch, "commits" to arr))
  }

  // endregion Actions

  // region Helpers

  private data class Config(
      val repoUrl: String,
      val branch: String,
      val token: String,
      val username: String,
      val password: String,
  )

  /** Reads the form's repository-sync configuration, or `null` when no repo URL is configured. */
  private fun config(userContext: Any?, formKey: String): Config? {
    val props = formProperties(userContext, formKey) ?: return null
    val repoUrl = props.gitRepoUrl.trim()
    if (repoUrl.isEmpty()) return null
    return Config(
        repoUrl = repoUrl,
        branch = props.gitBranch.trim().ifBlank { "main" },
        token = props.gitToken.trim(),
        username = props.gitUsername.trim(),
        password = props.gitPassword.trim())
  }

  private fun formProperties(userContext: Any?, formKey: String): CodbiFormProperties? {
    val json = MirrorFormAccess.loadFormJson(userContext, formKey)
    if (json == null) {
      logger.info("[GitSync] formProperties: loadFormJson returned null for form='{}'", formKey)
      return null
    }
    // Log the raw form-JSON keys of interest so a mismatch between what the UI persists
    // (codbi-prop-git-*) and what the backend reads becomes visible.
    val raw = runCatching {
          val form = XForm(json)
          form.formProperties?.let { fp ->
            val present = listOf(
                    "codbi-prop-git-repo-url",
                    "codbi-prop-git-branch",
                    "codbi-prop-git-token",
                    DESIGNER_PROPERTY_GIT_REPO_URL)
                .filter { key ->
                  runCatching { fp.getProperty(key) != null }.getOrDefault(false)
                }
            "presentKeys=$present"
          } ?: "formPropertiesBlock=null"
        }
        .getOrElse { "rawReadFailed=${it.message}" }
    // Dump the RAW persisted values of the three git properties straight from the form JSON
    // (bypassing XFormProperties decrypt), so we can see whether they are plaintext, an
    // encrypted/`ENC(...)` wrapper, or empty.
    val rawGit = describeRawGitValues(json)
    logger.info("[GitSync] formProperties: form='{}' {}; {}", formKey, raw, rawGit)
    return runCatching {
          val form = XForm(json)
          val fp = form.formProperties ?: return null
          CodbiFormProperties(fp)
        }
        .getOrNull()
        ?.also { props ->
          logger.info("[GitSync] formProperties: resolved gitRepoUrl='{}' gitBranch='{}' gitTokenSet={} for form='{}'",
              props.gitRepoUrl, props.gitBranch, props.gitToken.isNotBlank(), formKey)
        }
  }

  /**
   * Best-effort dump of the *raw* persisted values of the three git properties straight from the
   * form JSON (bypassing `XFormProperties`, whose `getDefaultString` triggers FORMCYCLE decryption).
   *
   * Why this matters: when FORMCYCLE stores these custom properties as *encrypted* (or the UI wrote
   * them encrypted) and the backend cannot decrypt them, `getProperty(key).getDefaultString(...)`
   * silently falls back to the default (''/main) even though `getProperty(key) != null`. Comparing
   * the decrypted value against the raw JSON value shows whether encryption is the culprit.
   */
  private fun describeRawGitValues(json: JSONObject): String {
    val wanted = listOf(
        "codbi-prop-git-repo-url",
        "codbi-prop-git-branch",
        "codbi-prop-git-token",
        DESIGNER_PROPERTY_GIT_REPO_URL)
    return runCatching {
          val hits = mutableListOf<String>()
          collectGitValues(json, wanted, hits)
          val shape = describeJsonShape(json)
          val hitPart =
              if (hits.isEmpty()) "rawGitHits=none"
              else "rawGitHits=" + hits.joinToString(separator = "; ", prefix = "[", postfix = "]")
          "$shape; $hitPart"
        }
        .getOrElse { "rawGitHits=error:${it.message}" }
  }

  /** Dump the shape of the persisted JSON so a `rawGitHits=none` can be distinguished from "the
   *  properties are stored under an obfuscated/aliased key" vs. "my recursion never reached the
   *  properties container". Prints top-level keys and every nested map-like container (a JSONObject
   *  whose direct values are all scalars — the typical shape of a properties block). */
  private fun describeJsonShape(node: JSONObject): String {
    val parts = mutableListOf<String>()
    parts.add("topKeys=" + abbreviated(node.keys.toList()))
    describePropertyLikes(node, parts)
    return "shape(" + parts.joinToString("; ") + ")"
  }

  private fun describePropertyLikes(node: JSONObject, out: MutableList<String>) {
    for ((key, value) in node) {
      when (value) {
        is JSONObject -> {
          val valueKeys = value.keys
          if (valueKeys.all { k -> val v = value.get(k); v is String || v is Number || v is Boolean || v == null }) {
            // A map whose values are all scalars is a plausible "*properties*" block — dump its keys.
            out.add("$key{size=${value.size},keys=" + abbreviated(valueKeys.toList()) + "}")
          } else {
            describePropertyLikes(value, out)
          }
        }
        is JSONArray -> for (item in value) if (item is JSONObject) describePropertyLikes(item, out)
        else -> Unit
      }
    }
  }

  private fun abbreviated(items: List<Any>): String {
    if (items.size <= 40) return items.joinToString(",")
    return items.take(40).joinToString(",") + ",…(${items.size} total)"
  }

  private fun collectGitValues(node: Any?, wanted: List<String>, out: MutableList<String>) {
    when (node) {
      is JSONObject -> {
        for ((key, value) in node) {
          if (wanted.any { key == it || key.endsWith("/$it") }) {
            out.add(describeOneRaw(key, value))
          } else if (value is JSONObject || value is JSONArray) {
            collectGitValues(value, wanted, out)
          }
        }
      }
      is JSONArray -> for (item in node) collectGitValues(item, wanted, out)
      else -> Unit
    }
  }

  private fun describeOneRaw(key: String, value: Any?): String {
    val text = when (value) {
      is JSONObject -> value.toJSONString()
      is JSONArray -> value.toJSONString()
      null -> "null"
      else -> value.toString()
    }
    val trimmed = if (text.length > 120) text.take(120) + "…" else text
    val kind = when {
      text.isBlank() -> "empty"
      text.startsWith("ENC(") || text.startsWith("enc:") || text.startsWith("{cipher}") -> "encryptedWrapper"
      isLikelyBase64(text) -> "likelyEncryptedBase64"
      else -> "plaintext"
    }
    return "$key=$kind:'$trimmed'"
  }

  /** Loose heuristic: a base64-looking value (length >= 24, balanced base64 alphabet) is most
   *  likely an encrypted payload rather than the intended plaintext. */
  private fun isLikelyBase64(text: String): Boolean {
    if (text.length < 24) return false
    val body = text.trim().trimEnd('=', '=').removePrefix("ENC(").removeSuffix(")")
    if (body.isEmpty() || body.length % 4 == 1) return false
    return body.all { it.isLetterOrDigit() || it == '+' || it == '/' || it == '-' || it == '_' || it == '=' }
  }

  private fun unconfigured(): IPluginServletActionRetVal {
    logger.info("[GitSync] returning unconfigured (no repository configured for this form)")
    return jsonResponse(body("ok" to false, "error" to "No repository configured for this form"))
  }

  private fun backendUser(params: IPluginServletActionParams): Any? =
      runCatching { params.javaClass.getMethod("getBenutzer").invoke(params) }.getOrNull()

  /** Short, safe description of the resolved backend user for debug logs. */
  private fun describeBackendUser(user: Any?): String =
      user?.let { u ->
        runCatching {
              val id = u.javaClass.getMethod("getID").invoke(u) ?: u.javaClass.getMethod("getId").invoke(u)
              "$id"
            }
            .getOrElse { u.javaClass.simpleName }
      } ?: "null"

  private fun body(vararg pairs: Pair<String, Any?>): JSONObject =
      JSONObject().apply { for ((key, value) in pairs) put(key, value) }

  private fun jsonResponse(json: JSONObject): IPluginServletActionRetVal =
      PluginServletActionRetVal(ServletResponse(EResponseType.JSON, json.toJSONString()))

  // endregion Helpers
}
