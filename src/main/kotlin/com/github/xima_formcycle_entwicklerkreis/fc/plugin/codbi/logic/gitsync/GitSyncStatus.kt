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
  fun compute(userContext: Any?, formKey: String?, props: CodbiFormProperties): Result {
    val repo = GitSync.parseRepo(props.gitRepoUrl)
    if (repo == null) return Result(false, error = "Invalid repository URL")
    val branch = props.gitBranch.trim().ifBlank { "main" }
    val repoFiles = GitSync.listFiles(repo, branch, props.gitToken.trim())
    if (repoFiles.isEmpty()) return Result(false, error = "Repository not reachable or empty")
    val headSha = GitSync.headSha(repo, branch, props.gitToken.trim()).orEmpty()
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
    for (repoFile in repoFiles) {
      if (!repoFile.path.startsWith(filesDir)) continue
      val name = repoFile.path.removePrefix(filesDir)
      if (name.isEmpty()) continue
      addStatus(repoFile.path, formFiles[name])
      handled.add(repoFile.path)
    }
    // Form files that no longer exist in the repo are reported as `not_in_repo` AND listed as stale.
    for ((name, sha) in formFiles) {
      val path = filesDir + name
      if (handled.add(path)) {
        addStatus(path, sha)
        stale.add(name)
      }
    }

    return Result(
        ok = true,
        upToDate = upToDate,
        headSha = headSha,
        branch = branch,
        files = files,
        stale = stale)
  }
}
