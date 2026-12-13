package com.github.xima_formcycle_entwicklerkreis.fc.plugin.codbi.logic.gitsync

import com.alibaba.fastjson.JSONObject
import java.net.HttpURLConnection
import java.net.URI
import java.nio.charset.StandardCharsets.UTF_8
import java.security.MessageDigest
import java.util.Base64
import org.slf4j.LoggerFactory

/**
 * Forgejo/Gitea (and GitHub/GitLab-compatible) REST client used by the repository sync.
 *
 * Forgejo and Gitea share the same REST API surface; GitHub and GitLab expose the two endpoints used
 * here (`/repos/{owner}/{repo}/git/trees/{sha}` and `/repos/{owner}/{repo}/contents/{path}`) under the
 * same path layout, so the client is kept provider-agnostic for those calls. Private repositories are
 * accessed with a `Authorization: token <token>` header.
 *
 * @since 1.1.0
 */
object GitSync {

  private val logger = LoggerFactory.getLogger(GitSync::class.java)

  /** Normalized repository reference parsed from a browser URL. */
  data class Repo(
      /** e.g. `https://forgejo.example.com` (no trailing slash, no `/api/v1`). */
      val base: String,
      val owner: String,
      val repo: String
  ) {
    /** API base URL, e.g. `https://forgejo.example.com/api/v1`. */
    val apiBase: String
      get() = "$base/api/v1"
  }

  /** One blob of the repository tree relevant to the sync. */
  data class RepoFile(val path: String, val sha: String, val size: Long)

  /** The resolved state of the repository at the requested branch head. */
  data class RepoState(val headSha: String, val files: List<RepoFile>)

  /** Parses a browser URL such as `https://host/owner/repo(.git)` into a [Repo], or `null`. */
  fun parseRepo(rawUrl: String?): Repo? {
    val url = rawUrl?.trim().orEmpty()
    if (url.isEmpty()) return null
    val parsed = runCatching { URI(url) }.getOrNull() ?: return null
    val scheme = parsed.scheme?.lowercase()
    if (scheme != "http" && scheme != "https") return null
    val host = parsed.host ?: return null
    val port = if (parsed.port > 0) ":${parsed.port}" else ""
    val base = "$scheme://$host$port"
    val segments =
        parsed.path
            ?.split("/")
            ?.mapNotNull { it.trim().takeIf(String::isNotEmpty) }
            .orEmpty()
    // Strip a trailing ".git" from the repository segment (GitHub/Forgejo accept both).
    val normalized = segments.map { it.removeSuffix(".git") }
    if (normalized.size < 2) return null
    val owner = normalized[normalized.size - 2]
    val repo = normalized[normalized.size - 1]
    if (owner.isBlank() || repo.isBlank()) return null
    return Repo(base, owner, repo)
  }

  /** Resolves the current head commit SHA of [branch], or `null` on failure. */
  fun headSha(repo: Repo, branch: String, token: String): String? {
    val json =
        httpGet("${repo.apiBase}/repos/${repo.owner}/${repo.repo}/branches/${urlEncode(branch)}", token)
            ?: return null
    return json.getJSONObject("commit")?.getString("id")?.takeIf { it.isNotBlank() }
  }

  /** Lists all blob files of the repository at the branch head (`sha` = the tree id of the commit). */
  fun listFiles(repo: Repo, branch: String, token: String): List<RepoFile> {
    val head = headSha(repo, branch, token) ?: return emptyList()
    // Fall back to the branch itself as ref for providers whose branch object lacks `commit.id`.
    val treeRef =
        httpGet(
                "${repo.apiBase}/repos/${repo.owner}/${repo.repo}/git/trees/${urlEncode(head)}?recursive=1",
                token)
            ?: httpGet(
                "${repo.apiBase}/repos/${repo.owner}/${repo.repo}/git/trees/${urlEncode(branch)}?recursive=1",
                token)
            ?: return emptyList()
    val entries = treeRef.getJSONArray("tree") ?: return emptyList()
    val files = ArrayList<RepoFile>(entries.size)
    for (i in 0 until entries.size) {
      val entry = entries.getJSONObject(i) ?: continue
      if (entry.getString("type") != "blob") continue
      val path = entry.getString("path")?.takeIf { it.isNotBlank() } ?: continue
      files.add(
          RepoFile(
              path = path,
              sha = entry.getString("sha").orEmpty(),
              size = entry.getLongValue("size")))
    }
    return files
  }

  /** Reads one file of the repository at [branch] (the response `content` is base64-decoded). */
  fun readFile(repo: Repo, branch: String, token: String, path: String): String? {
    val json =
        httpGet(
            "${repo.apiBase}/repos/${repo.owner}/${repo.repo}/contents/${urlEncode(path)}?ref=${urlEncode(branch)}",
            token)
            ?: return null
    val encoded = json.getString("content")?.trim().orEmpty()
    if (encoded.isBlank()) return null
    return runCatching {
          String(Base64.getDecoder().decode(encoded.replace("\\n", "").replace("\n", "")), UTF_8)
        }
        .getOrNull()
  }

  /** Reads every [RepoFile] of [files] and returns it keyed by path; failures are skipped. */
  fun readFiles(repo: Repo, branch: String, token: String, files: List<RepoFile>): Map<String, String> {
    val out = LinkedHashMap<String, String>()
    for (file in files) {
      val content = readFile(repo, branch, token, file.path) ?: continue
      out[file.path] = content
    }
    return out
  }

  // region HTTP

  private fun httpGet(url: String, token: String): JSONObject? =
      runCatching {
        val connection = URI(url).toURL().openConnection() as HttpURLConnection
        try {
          connection.requestMethod = "GET"
          connection.connectTimeout = 10_000
          connection.readTimeout = 15_000
          connection.setRequestProperty("Accept", "application/json")
          if (token.isNotBlank()) {
            connection.setRequestProperty("Authorization", "token $token")
          }
          val code = connection.responseCode
          val stream = if (code in 200..299) connection.inputStream else connection.errorStream
          val body = stream?.bufferedReader(UTF_8)?.use { it.readText() }.orEmpty()
          if (code !in 200..299) {
            logger.warn("[GitSync] GET {} -> {} {}", url, code, body.take(300))
            return@runCatching null
          }
          JSONObject.parseObject(body)
        } finally {
          connection.disconnect()
        }
      }
          .getOrElse {
            logger.warn("[GitSync] GET {} failed: {}", url, it.message)
            null
          }

  // endregion HTTP

  /** SHA-256 of a string, hex encoded (used to compare repo content with form content). */
  fun sha256(value: String): String =
      MessageDigest.getInstance("SHA-256").digest(value.toByteArray(UTF_8)).joinToString("") {
        "%02x".format(it)
      }

  /** URL-encodes a single path/ref segment (keeps `/` intact inside the segment). */
  private fun urlEncode(value: String): String =
      java.net.URLEncoder.encode(value, UTF_8.name()).replace("+", "%20")
}
