package com.github.xima_formcycle_entwicklerkreis.fc.plugin.codbi.logic.gitsync

import com.github.xima_formcycle_entwicklerkreis.fc.plugin.codbi.logic.CodbiFormProperties
import com.github.xima_formcycle_entwicklerkreis.fc.plugin.codbi.model.Constants.GIT_MAP_DESIGNER_CSS
import com.github.xima_formcycle_entwicklerkreis.fc.plugin.codbi.model.Constants.GIT_MAP_DESIGNER_JS
import com.github.xima_formcycle_entwicklerkreis.fc.plugin.codbi.model.Constants.GIT_MAP_FILES_DIR

/**
 * Shared sync-status computation for one form bound to a repository.
 *
 * Compares the repository's mapped files (`Form/designer.css`, `Form/designer.js` and every file
 * under `Form/files/`) against the form's current content and reports, per file, whether it is up to
 * date, behind, missing
 * or no longer present in the repo. It is used by both the designer panel endpoint
 * ([CodbiGitSyncServletAction]) and the backend **CodBi → Code → Git** dashboard.
 *
 * @since 1.1.0
 */
internal object GitSyncStatus {

  /** Per-file comparison result. */
  data class FileStatus(val path: String, val repoSha: String, val currentSha: String, val status: String)

  /** Overall comparison result for one form. */
  data class Result(
      val ok: Boolean,
      val error: String = "",
      val upToDate: Boolean = false,
      val headSha: String = "",
      /** ISO-8601 timestamp of the head commit on the repository (may be empty when unavailable). */
      val headDate: String = "",
      /** ISO-8601 timestamp of the form's latest version (last change; empty when unavailable). */
      val formDate: String = "",
      val branch: String = "",
      val files: List<FileStatus> = emptyList(),
      /** Form file-management entries that no longer exist in the repository (removed on pull). */
      val stale: List<String> = emptyList(),
  )

  /**
   * Computes the sync status of the form described by [props].
   *
   * @param formKey the `project-<id>` key of the form (may be `null`; the content reads then return
   *   empty values and every repo file reports as `missing`).
   */
  fun compute(
      userContext: Any?,
      formKey: String?,
      props: CodbiFormProperties,
      mandantId: Long = 0L,
      ref: String? = null,
  ): Result {
    val repo = GitSync.parseRepo(props.gitRepoUrl)
    if (repo == null) return Result(false, error = "Invalid repository URL")
    val branch = props.gitBranch.trim().ifBlank { "main" }
    // Per-form credentials take precedence; blank per-form values fall back to the general
    // credentials configured under CodBi > Code > Git.
    val perForm = GitSync.Auth(props.gitUsername.trim(), props.gitPassword.trim())
    val auth = if (perForm.active) perForm else GitCredentials.effectiveAuth(mandantId)
    val repoFiles =
        if (ref.isNullOrBlank()) GitSync.listFiles(repo, branch, props.gitToken.trim(), auth)
        else GitSync.listFilesAt(repo, ref, props.gitToken.trim(), auth)
    if (repoFiles.isEmpty()) return Result(false, error = "Repository not reachable or empty")
    val headSha = ref?.takeIf { it.isNotBlank() } ?: GitSync.headSha(repo, branch, props.gitToken.trim(), auth).orEmpty()
    val headDate =
        if (ref.isNullOrBlank()) GitSync.headCommitDate(repo, branch, props.gitToken.trim(), auth).orEmpty()
        else ""
    val formDate = FormGitContent.formVersionDate(userContext, formKey)
    val repoByPath = repoFiles.associateBy { it.path }

    val cssSha = GitSync.sha256(FormGitContent.readDesignerCss(userContext, formKey))
    val jsSha = GitSync.sha256(FormGitContent.readDesignerJs(userContext, formKey))
    val formFiles =
        FormGitContent.listFormFiles(userContext, formKey).mapValues { (_, content) -> GitSync.sha256(content) }

    val files = ArrayList<FileStatus>()
    var upToDate = true
    val stale = ArrayList<String>()

    fun addStatus(path: String, currentSha: String?): String {
      val repoFile = repoByPath[path]
      val repoSha = repoFile?.sha.orEmpty()
      val fileStatus =
          when {
            repoFile == null -> "not_in_repo"
            currentSha == null -> "missing"
            currentSha == repoSha -> "up_to_date"
            else -> "behind"
          }
      if (fileStatus != "up_to_date") upToDate = false
      files.add(FileStatus(path, repoSha, currentSha ?: "", fileStatus))
      return fileStatus
    }

    addStatus(GIT_MAP_DESIGNER_CSS, cssSha)
    addStatus(GIT_MAP_DESIGNER_JS, jsSha)

    val filesDir = GIT_MAP_FILES_DIR
    val handled = HashSet<String>()
    // Repo files map to form file-management NAMES either as `Form/files/<name>` or as a direct
    // `Form/<name>` child (everything except designer.css / designer.js).
    for (repoFile in repoFiles) {
      val path = repoFile.path
      val name =
          when {
            path.startsWith(filesDir) -> path.removePrefix(filesDir).takeIf { it.isNotEmpty() }
            path.startsWith("Form/") && path != GIT_MAP_DESIGNER_CSS && path != GIT_MAP_DESIGNER_JS ->
                path.removePrefix("Form/").takeIf { it.isNotEmpty() && !it.contains("/") }
            else -> null
          } ?: continue
      addStatus(path, formFiles[name])
      handled.add(name)
    }
    // Form files that no longer exist in the repo are reported as `not_in_repo` AND listed as stale.
    for ((name, sha) in formFiles) {
      if (handled.add(name)) {
        addStatus(filesDir + name, sha)
        stale.add(name)
      }
    }

    return Result(
        ok = true,
        upToDate = upToDate,
        headSha = headSha,
        headDate = headDate,
        formDate = formDate,
        branch = branch,
        files = files,
        stale = stale)
  }
}
