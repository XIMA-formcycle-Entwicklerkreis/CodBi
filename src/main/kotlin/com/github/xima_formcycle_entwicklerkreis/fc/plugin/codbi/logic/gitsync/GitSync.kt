package com.github.xima_formcycle_entwicklerkreis.fc.plugin.codbi.logic.gitsync

import com.alibaba.fastjson.JSONArray
import com.alibaba.fastjson.JSONObject
import java.net.HttpURLConnection
import java.net.URI
import java.nio.charset.StandardCharsets.UTF_8
import java.security.MessageDigest
import java.util.Base64
import javax.net.ssl.HttpsURLConnection
import javax.net.ssl.SSLContext
import org.slf4j.LoggerFactory

/**
 * Forgejo/Gitea (and GitHub/GitLab-compatible) REST client used by the repository sync.
 *
 * Forgejo and Gitea share the same REST API surface; GitHub and GitLab expose the two endpoints used
 * here (`/repos/{owner}/{repo}/git/trees/{sha}` and `/repos/{owner}/{repo}/contents/{path}`) under the
 * same path layout, so the client is kept provider-agnostic for those calls. Private repositories are
 * accessed with a `Authorization: token <token>` header; when a username AND password are both set, an
 * HTTP Basic `Authorization: Basic <base64(user:pass)>` header is sent instead (e.g. for an internal
 * Forgejo that requires a signed-in user).
 *
 * @since 1.1.0
 */
object GitSync {

  /** HTTP basic-auth credentials (only sent when both fields are non-blank). */
  data class Auth(val username: String, val password: String) {
    companion object {
      val NONE = Auth("", "")
    }

    /** True when a basic-auth header should be emitted. */
    val active: Boolean
      get() = username.isNotBlank() && password.isNotBlank()
  }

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

  /** One commit of a branch (used by the "previous versions" picker). */
  data class CommitInfo(val sha: String, val date: String, val message: String)

  /** Raw HTTP response of a write request. */
  data class SendResult(val code: Int, val body: String)

  /** Parses a browser URL such as `https://host/owner/repo(.git)` into a [Repo], or `null`. */
  fun parseRepo(rawUrl: String?): Repo? {
    val url = rawUrl?.trim().orEmpty()
    if (url.isEmpty()) {
      logger.info("[GitSync] parseRepo: empty url")
      return null
    }
    val parsed = runCatching { URI(url) }.getOrNull()
    if (parsed == null) {
      logger.info("[GitSync] parseRepo: invalid URI for '{}'", url)
      return null
    }
    val scheme = parsed.scheme?.lowercase()
    if (scheme != "http" && scheme != "https") {
      logger.info("[GitSync] parseRepo: unsupported scheme '{}' for '{}'", scheme, url)
      return null
    }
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
    if (normalized.size < 2) {
      logger.info("[GitSync] parseRepo: path has < 2 segments for '{}' (segments={})", url, normalized)
      return null
    }
    val owner = normalized[normalized.size - 2]
    val repo = normalized[normalized.size - 1]
    if (owner.isBlank() || repo.isBlank()) {
      logger.info("[GitSync] parseRepo: blank owner/repo for '{}'", url)
      return null
    }
    logger.info("[GitSync] parseRepo: '{}' -> base='{}' owner='{}' repo='{}' apiBase='{}'",
        url, base, owner, repo, "$base/api/v1")
    return Repo(base, owner, repo)
  }

  /** Resolves the current head commit SHA of [branch], or `null` on failure. */
  fun headSha(repo: Repo, branch: String, token: String, auth: Auth = Auth.NONE): String? {
    val url = "${repo.apiBase}/repos/${repo.owner}/${repo.repo}/branches/${urlEncode(branch)}"
    val json = httpGet(url, token, auth)
    if (json == null) {
      logger.info("[GitSync] headSha: no/error response from '{}'", url)
      return null
    }
    val sha = json.getJSONObject("commit")?.getString("id")?.takeIf { it.isNotBlank() }
    logger.info("[GitSync] headSha: branch='{}' -> sha={}", branch, if (sha == null) "null (commit.id missing)" else sha)
    return sha
  }

  /**
   * Resolves the timestamp (ISO-8601) of the **head commit** of [branch], or `null` on failure.
   *
   * Forgejo/Gitea expose the commit creation date under `commit.timestamp` on the branch payload
   * (the same endpoint that [headSha] uses); GitHub uses `commit.committer.date`. Both are tried so
   * the same call works across providers.
   */
  fun headCommitDate(repo: Repo, branch: String, token: String, auth: Auth = Auth.NONE): String? {
    val url = "${repo.apiBase}/repos/${repo.owner}/${repo.repo}/branches/${urlEncode(branch)}"
    val json = httpGet(url, token, auth)
    if (json == null) {
      logger.info("[GitSync] headCommitDate: no/error response from '{}'", url)
      return null
    }
    val commit = json.getJSONObject("commit") ?: return null
    val date =
        commit.getString("timestamp")
            ?.takeIf { it.isNotBlank() }
            ?: commit.getJSONObject("committer")?.getString("date")?.takeIf { it.isNotBlank() }
    logger.info("[GitSync] headCommitDate: branch='{}' -> date={}", branch, date ?: "null")
    return date
  }

  /** Lists all blob files of the repository at the branch head (`sha` = the tree id of the commit). */
  fun listFiles(repo: Repo, branch: String, token: String, auth: Auth = Auth.NONE): List<RepoFile> {
    val head = headSha(repo, branch, token, auth) ?: return emptyList()
    // Fall back to the branch itself as ref for providers whose branch object lacks `commit.id`.
    val treeUrlHead =
        "${repo.apiBase}/repos/${repo.owner}/${repo.repo}/git/trees/${urlEncode(head)}?recursive=1"
    val treeUrlBranch =
        "${repo.apiBase}/repos/${repo.owner}/${repo.repo}/git/trees/${urlEncode(branch)}?recursive=1"
    val treeRef = (httpGet(treeUrlHead, token, auth) ?: httpGet(treeUrlBranch, token, auth)) ?: return emptyList()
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
    logger.info("[GitSync] listFiles: branch='{}' head='{}' blobCount={} for repo={}/{}",
        branch, head, files.size, repo.owner, repo.repo)
    return files
  }

  /** Lists all blob files at an arbitrary [ref] (commit SHA or branch) — used to pull past commits. */
  fun listFilesAt(repo: Repo, ref: String, token: String, auth: Auth = Auth.NONE): List<RepoFile> {
    val treeUrl =
        "${repo.apiBase}/repos/${repo.owner}/${repo.repo}/git/trees/${urlEncode(ref)}?recursive=1"
    val treeRef = httpGet(treeUrl, token, auth) ?: return emptyList()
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
    logger.info("[GitSync] listFilesAt: ref='{}' blobCount={} for repo={}/{}",
        ref, files.size, repo.owner, repo.repo)
    return files
  }

  /** Lists the most recent commits of [branch] (newest first). */
  fun listCommits(
      repo: Repo,
      branch: String,
      token: String,
      auth: Auth = Auth.NONE,
      limit: Int = 50,
  ): List<CommitInfo> {
    val url =
        "${repo.apiBase}/repos/${repo.owner}/${repo.repo}/commits?sha=${urlEncode(branch)}&limit=$limit"
    val arr = httpGetArray(url, token, auth) ?: return emptyList()
    val out = ArrayList<CommitInfo>(arr.size)
    for (i in 0 until arr.size) {
      val entry = arr.getJSONObject(i) ?: continue
      val sha = entry.getString("sha")?.takeIf { it.isNotBlank() } ?: continue
      val commit = entry.getJSONObject("commit")
      val date =
          commit?.getJSONObject("committer")?.getString("date")
              ?.takeIf { it.isNotBlank() }
              ?: commit?.getJSONObject("author")?.getString("date")?.takeIf { it.isNotBlank() }
              .orEmpty()
      val message = commit?.getString("message")?.lineSequence()?.firstOrNull()?.trim().orEmpty()
      out.add(CommitInfo(sha, date, message))
    }
    logger.info("[GitSync] listCommits: branch='{}' count={} for repo={}/{}",
        branch, out.size, repo.owner, repo.repo)
    return out
  }

  /** Reads one file of the repository at [branch] (the response `content` is base64-decoded). */
  fun readFile(repo: Repo, branch: String, token: String, path: String, auth: Auth = Auth.NONE): String? {
    val json =
        httpGet(
            "${repo.apiBase}/repos/${repo.owner}/${repo.repo}/contents/${urlEncode(path)}?ref=${urlEncode(branch)}",
            token,
            auth)
            ?: return null
    val encoded = json.getString("content")?.trim().orEmpty()
    if (encoded.isBlank()) return null
    return runCatching {
          String(Base64.getDecoder().decode(encoded.replace("\\n", "").replace("\n", "")), UTF_8)
        }
        .getOrNull()
  }

  /** Reads every [RepoFile] of [files] and returns it keyed by path; failures are skipped. */
  fun readFiles(
      repo: Repo,
      branch: String,
      token: String,
      files: List<RepoFile>,
      auth: Auth = Auth.NONE,
  ): Map<String, String> {
    val out = LinkedHashMap<String, String>()
    for (file in files) {
      val content = readFile(repo, branch, token, file.path, auth) ?: continue
      out[file.path] = content
    }
    return out
  }

  /** Returns the current blob SHA of one repository file (contents API), or `null` when it is missing. */
  fun fileSha(repo: Repo, branch: String, token: String, path: String, auth: Auth = Auth.NONE): String? {
    val json =
        httpGet(
            "${repo.apiBase}/repos/${repo.owner}/${repo.repo}/contents/${urlEncode(path)}?ref=${urlEncode(branch)}",
            token,
            auth)
            ?: return null
    return json.getString("sha")?.takeIf { it.isNotBlank() }
  }

  /**
   * Creates or updates one file of the repository. Updates require the blob [sha] of the file that is
   * being replaced (the Gitea/GitHub contents API rejects a write without it); omit [sha] to create a
   * new file. Returns `null` on success, or the server's error message when the write was rejected.
   */
  fun writeFile(
      repo: Repo,
      branch: String,
      token: String,
      path: String,
      content: String,
      message: String,
      auth: Auth = Auth.NONE,
      sha: String? = null,
  ): String? {
    val url = "${repo.apiBase}/repos/${repo.owner}/${repo.repo}/contents/${urlEncode(path)}"
    val payload = JSONObject()
    payload.put("branch", branch)
    payload.put("message", message)
    payload.put("content", Base64.getEncoder().encodeToString(content.toByteArray(UTF_8)))
    if (!sha.isNullOrBlank()) {
      payload.put("sha", sha)
    }
    val result = httpSendFull("PUT", url, token, auth, payload.toJSONString())
    if (result == null) {
      logger.info("[GitSync] writeFile: path='{}' -> request failed", path)
      return "Request failed"
    }
    val json = runCatching { JSONObject.parseObject(result.body) }.getOrNull()
    if (result.code !in 200..299) {
      val msg = json?.getString("message")?.takeIf { it.isNotBlank() } ?: "HTTP ${result.code}"
      logger.info("[GitSync] writeFile: path='{}' -> {} {}", path, result.code, msg)
      return msg
    }
    logger.info("[GitSync] writeFile: path='{}' -> ok", path)
    return null
  }

  // region HTTP

  private fun httpGet(url: String, token: String, auth: Auth = Auth.NONE): JSONObject? =
      runCatching {
        logger.info(
            "[GitSync] HTTP GET {} (tokenSet={}, basicAuth={})",
            url, token.isNotBlank(), auth.active)
        val connection = URI(url).toURL().openConnection() as HttpURLConnection
        try {
          applyFcCertificateTrust(connection)
          connection.requestMethod = "GET"
          connection.connectTimeout = 10_000
          connection.readTimeout = 15_000
          connection.setRequestProperty("Accept", "application/json")
          // HTTP basic auth takes precedence over the token header: providing both would send the
          // `Authorization` header twice, which some servers reject.
          if (auth.active) {
            val encoded = Base64.getEncoder().encodeToString("${auth.username}:${auth.password}".toByteArray(UTF_8))
            connection.setRequestProperty("Authorization", "Basic $encoded")
          } else if (token.isNotBlank()) {
            connection.setRequestProperty("Authorization", "token $token")
          }
          val code = connection.responseCode
          val stream = if (code in 200..299) connection.inputStream else connection.errorStream
          val body = stream?.bufferedReader(UTF_8)?.use { it.readText() }.orEmpty()
          logger.info("[GitSync] HTTP GET {} -> {}", url, code)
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

  /** Like [httpGet], but parses a top-level JSON array (used by the commits endpoint). */
  private fun httpGetArray(url: String, token: String, auth: Auth = Auth.NONE): JSONArray? =
      runCatching {
        val connection = URI(url).toURL().openConnection() as HttpURLConnection
        try {
          applyFcCertificateTrust(connection)
          connection.requestMethod = "GET"
          connection.connectTimeout = 10_000
          connection.readTimeout = 15_000
          connection.setRequestProperty("Accept", "application/json")
          if (auth.active) {
            val encoded = Base64.getEncoder().encodeToString("${auth.username}:${auth.password}".toByteArray(UTF_8))
            connection.setRequestProperty("Authorization", "Basic $encoded")
          } else if (token.isNotBlank()) {
            connection.setRequestProperty("Authorization", "token $token")
          }
          val code = connection.responseCode
          val stream = if (code in 200..299) connection.inputStream else connection.errorStream
          val body = stream?.bufferedReader(UTF_8)?.use { it.readText() }.orEmpty()
          logger.info("[GitSync] HTTP GET (array) {} -> {}", url, code)
          if (code !in 200..299) {
            logger.warn("[GitSync] GET (array) {} -> {} {}", url, code, body.take(300))
            return@runCatching null
          }
          JSONArray.parseArray(body)
        } finally {
          connection.disconnect()
        }
      }
          .getOrElse {
            logger.warn("[GitSync] GET (array) {} failed: {}", url, it.message)
            null
          }

  /** Sends a JSON request body with [method] (PUT/POST) and returns the HTTP status + response body. */
  private fun httpSendFull(
      method: String,
      url: String,
      token: String,
      auth: Auth = Auth.NONE,
      body: String,
  ): SendResult? =
      runCatching {
        logger.info(
            "[GitSync] HTTP {} {} (tokenSet={}, basicAuth={})",
            method, url, token.isNotBlank(), auth.active)
        val connection = URI(url).toURL().openConnection() as HttpURLConnection
        try {
          applyFcCertificateTrust(connection)
          connection.requestMethod = method
          connection.connectTimeout = 15_000
          connection.readTimeout = 20_000
          connection.doOutput = true
          connection.setRequestProperty("Accept", "application/json")
          connection.setRequestProperty("Content-Type", "application/json")
          if (auth.active) {
            val encoded = Base64.getEncoder().encodeToString("${auth.username}:${auth.password}".toByteArray(UTF_8))
            connection.setRequestProperty("Authorization", "Basic $encoded")
          } else if (token.isNotBlank()) {
            connection.setRequestProperty("Authorization", "token $token")
          }
          connection.outputStream.use { it.write(body.toByteArray(UTF_8)) }
          val code = connection.responseCode
          val stream = if (code in 200..299) connection.inputStream else connection.errorStream
          val responseBody = stream?.bufferedReader(UTF_8)?.use { it.readText() }.orEmpty()
          logger.info("[GitSync] HTTP {} {} -> {}", method, url, code)
          if (code !in 200..299) {
            logger.warn("[GitSync] {} {} -> {} {}", method, url, code, responseBody.take(300))
          }
          SendResult(code, responseBody)
        } finally {
          connection.disconnect()
        }
      }
          .getOrElse {
            logger.warn("[GitSync] {} {} failed: {}", method, url, it.message)
            null
          }

  /**
   * Makes an HTTPS connection trust the certificates that the formcycle administrator has uploaded
   * into formcycle's built-in certificate store.
   *
   * formcycle ships a TLS service ([de.xima.fc.certificate.provider.tls.TlsService]) whose
   * [getSSLContext] returns a JSSE [SSLContext] seeded with the trusted/uploaded certificates from the
   * certificate store (the same store that the "Allow invalid certificates"/request proxy features use
   * server-side). That context is not available on the plugin's own compile classpath, so it is reached
   * reflectively here (`Class.forName`), mirroring how the rest of the codebase reaches other
   * formcycle-server-only APIs (e.g. `MirrorFormAccess`).
   *
   * Only HTTPS connections are affected; plain HTTP keeps the JVM default behaviour. If the TLS service
   * cannot be reached the connection is left untouched so the standard PKIX trust chain still applies.
   *
   * @param connection the connection to apply the trust to, when it is an [HttpsURLConnection].
   */
  private fun applyFcCertificateTrust(connection: HttpURLConnection) {
    if (connection !is HttpsURLConnection) return
    val originalFactory = connection.sslSocketFactory
    val context = fcTrustedSslContext()
    if (context == null) {
      logger.warn("[GitSync] formcycle TlsService unreachable; falling back to default JVM trust")
      return
    }
    try {
      connection.sslSocketFactory = context.socketFactory
      logger.info("[GitSync] HTTPS connection will use formcycle certificate store")
    } catch (failed: Exception) {
      logger.warn("[GitSync] failed to apply formcycle SSL context: {}", failed.message)
      connection.sslSocketFactory = originalFactory
    }
  }

  /**
   * Returns a JSSE [SSLContext] backed by formcycle's certificate store, or `null` when the TLS service
   * is not available at runtime (older formcycle versions / restricted classloader).
   *
   * Uses `TlsScope.system()` so the system-wide certificate store (admin-uploaded trusted certificates)
   * is consulted.
   */
  private fun fcTrustedSslContext(): SSLContext? =
      runCatching {
        val tlsServiceClass = Class.forName("de.xima.fc.certificate.provider.tls.TlsService")
        val tlsService = tlsServiceClass.getMethod("getInstance").invoke(null)
        val scopeClass = Class.forName("de.xima.fc.certificate.provider.tls.TlsScope")
        val systemScope = scopeClass.getMethod("system").invoke(null)
        tlsService.javaClass.getMethod("getSSLContext", scopeClass).invoke(tlsService, systemScope) as SSLContext
      }
          .onSuccess {
            logger.info("[GitSync] obtained SSLContext from formcycle certificate store")
          }
          .getOrElse { err ->
            logger.warn("[GitSync] could not obtain formcycle SSLContext: {}", err.message)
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
