package com.github.xima_formcycle_entwicklerkreis.fc.plugin.codbi.logic.gitsync

import com.alibaba.fastjson.JSONObject
import com.github.xima_formcycle_entwicklerkreis.fc.plugin.codbi.logic.CodbiEntities
import com.github.xima_formcycle_entwicklerkreis.fc.plugin.codbi.logic.mirror.MirrorFormAccess
import de.xima.fc.form.common.models.XForm
import java.nio.charset.StandardCharsets.UTF_8
import org.slf4j.LoggerFactory

/**
 * Read/write access to the syncable form content of one form:
 *
 * - the form designer's custom **CSS** (`XForm#getUserCSS`) and **JS** (`XForm#getUserJS`),
 * - the form's file-management entries (**ProjektRessource**), one per `files/<name>` repo path.
 *
 * FORMCYCLE's `APIProvider` and JPA entities are used through reflection (exactly like
 * [com.github.xima_formcycle_entwicklerkreis.fc.plugin.codbi.logic.mirror.WorkflowMirrorAccess]) so the
 * plugin keeps working across patch releases. Every write is best-effort: on failure the method
 * returns a descriptive error instead of throwing.
 *
 * @since 1.1.0
 */
object FormGitContent {

  private val logger = LoggerFactory.getLogger(FormGitContent::class.java)

  /**
   * The persist-JSON top-level keys that carry the designer CSS/JS (standard XIMA form schema).
   * `XForm` reads the user CSS from `css` and the user JS from `script` (`XForm#getUserCSS` /
   * `XForm#getUserJS`), so the JS key MUST be `script`.
   */
  private const val JSON_KEY_CSS = "css"
  private const val JSON_KEY_JS = "script"

  // region Read

  /** The form designer's current custom CSS, or `""`. */
  fun readDesignerCss(userContext: Any?, formKey: String?): String =
      readFromForm(userContext, formKey) { form -> form.getUserCSS().orEmpty() }

  /** The form designer's current custom JS, or `""`. */
  fun readDesignerJs(userContext: Any?, formKey: String?): String =
      readFromForm(userContext, formKey) { form -> form.getUserJS().orEmpty() }

  /**
   * ISO-8601 timestamp of the form's latest version (last change, falling back to creation), or `""`
   * when no version/date can be read. The designer panel displays this "date of the file in the
   * form" next to the git version date.
   */
  fun formVersionDate(userContext: Any?, formKey: String?): String {
    val projectId = MirrorFormAccess.resolveProjectId(userContext, formKey) ?: return ""
    val version = latestVersion(userContext, projectId) ?: return ""
    val raw =
        invoke(version, "getLetzteAenderungAm") ?: invoke(version, "getAngelegtAm") ?: return ""
    return when (raw) {
      is java.util.Date -> java.time.format.DateTimeFormatter.ISO_INSTANT.format(raw.toInstant())
      is java.time.Instant -> java.time.format.DateTimeFormatter.ISO_INSTANT.format(raw)
      else -> raw.toString()
    }
  }

  private fun readFromForm(userContext: Any?, formKey: String?, read: (XForm) -> String): String {
    val json = MirrorFormAccess.loadFormJson(userContext, formKey) ?: return ""
    return runCatching { read(XForm(json)) }.getOrElse {
      logger.warn("[FormGitContent] reading designer content failed: {}", it.message)
      ""
    }
  }

  /**
   * Lists the form's file-management entries as `name -> content` (text files only). Binary resources
   * are skipped. Uses the same `ProjektRessource` JPQL as
   * [com.github.xima_formcycle_entwicklerkreis.fc.plugin.codbi.logic.workflow.XmlImportOptions].
   */
  fun listFormFiles(userContext: Any?, formKey: String?): Map<String, String> {
    val projectId = MirrorFormAccess.resolveProjectId(userContext, formKey) ?: return emptyMap()
    // Preferred: FORMCYCLE's own ProjektRessourcenAPI. It does not depend on whether
    // `de.xima.fc.entities.ProjektRessource` is mapped in the plugin's persistence unit.
    val project = api("PROJEKT")?.let { invoke(it, "getInitializedById", userContext, projectId) }
    val resApi = api("PROJEKTRESSOURCE")
    if (project != null && resApi != null) {
      val rows = invoke(resApi, "getAllByProjekt", userContext, project) as? List<*>
      if (rows != null) {
        val out = LinkedHashMap<String, String>()
        for (row in rows) {
          if (row == null) continue
          val name = resourceName(row) ?: continue
          val content = resourceContentViaApi(userContext, row) ?: resourceContent(row) ?: continue
          out[name] = content
        }
        if (out.isNotEmpty()) return out
      }
    }
    // Fallback: JPQL against the mapped entity (try every known association name).
    val em = entityManager(userContext)
    if (em != null) {
      try {
        for (jpql in RESOURCE_QUERIES) {
          try {
            val out = rowsToContent(query(em, jpql, mapOf("pid" to projectId)))
            if (out.isNotEmpty()) return out
          } catch (x: Exception) {
            logger.debug("[FormGitContent] JPQL form '{}' failed for '{}': {}", jpql, formKey, x.message)
          }
        }
      } catch (x: Exception) {
        logger.warn("[FormGitContent] listFormFiles failed for '{}': {}", formKey, x.message)
      } finally {
        closeQuietly(em)
      }
    }
    return emptyMap()
  }

  /** Reads a resource's content through `APIProvider.FILE` (handles lazy file/data entities). */
  private fun resourceContentViaApi(userContext: Any?, row: Any): String? {
    val fileApi = api("FILE") ?: return null
    val bytes = invoke(fileApi, "getFileData", userContext, row) as? ByteArray ?: return null
    return if (bytes.isNotEmpty()) textOf(bytes) else null
  }

  /** Converts `ProjektRessource` rows into a `name -> content` map (text files only). */
  private fun rowsToContent(rows: List<*>): Map<String, String> {
    val out = LinkedHashMap<String, String>()
    for (row in rows) {
      if (row == null) continue
      val name = resourceName(row) ?: continue
      val content = resourceContent(row) ?: continue
      out[name] = content
    }
    return out
  }

  // endregion Read

  // region Write

  /** Result of a single write operation. */
  data class WriteResult(val path: String, val ok: Boolean, val error: String)

  /**
   * Writes the designer CSS and JS back into the form's latest version via `FormVersionAPI`. The
   * returned list contains one entry per written key (css/js). When the FORMCYCLE write API cannot be
   * reached the entries are `ok = false` with a descriptive error.
   */
  fun writeDesignerContent(
      userContext: Any?,
      formKey: String?,
      css: String?,
      js: String?
  ): List<WriteResult> {
    if (css == null && js == null) return emptyList()
    val json = MirrorFormAccess.loadFormJson(userContext, formKey)
    if (json == null) {
      return listOf(WriteResult("form.css", false, "Form not found or no version available"))
    }
    if (css != null) json[JSON_KEY_CSS] = css
    if (js != null) json[JSON_KEY_JS] = js
    val saved = saveFormJson(userContext, formKey, json)
    logger.info("[FormGitContent] writeDesignerContent saved={} cssWritten={} jsWritten={} for form='{}'",
        saved, css != null, js != null, formKey)
    return buildList {
      if (css != null) add(WriteResult("form.css", saved, if (saved) "" else "Could not save the form version"))
      if (js != null) add(WriteResult("form.js", saved, if (saved) "" else "Could not save the form version"))
    }
  }

  /**
   * Creates or updates one file-management entry (`ProjektRessource`) of the form. Best-effort: the
   * write is attempted through several known `ProjektRessourcenAPI` method shapes.
   */
  fun writeFormFile(userContext: Any?, formKey: String?, name: String, content: String): WriteResult {
    val projectId = MirrorFormAccess.resolveProjectId(userContext, formKey)
    if (projectId == null) return WriteResult(name, false, "Form not found")
    val saved = saveResource(userContext, projectId, name, content.toByteArray(UTF_8))
    return WriteResult(name, saved, if (saved) "" else "Could not write the form file")
  }

  // endregion Write

  // region Reflection helpers

  /** Returns the static API object of `de.xima.fc.api.APIProvider` by its field name. */
  private fun api(field: String): Any? =
      runCatching { Class.forName("de.xima.fc.api.APIProvider").getField(field).get(null) }.getOrNull()

  /** Invokes [method] on [target], selecting a compatible overload (mirrors MirrorFormAccess). */
  private fun invoke(target: Any?, method: String, vararg args: Any?): Any? {
    if (target == null) return null
    val candidates =
        target.javaClass.methods.filter { it.name == method && it.parameterCount == args.size }
    val match =
        candidates.firstOrNull { m ->
          args.indices.all { index ->
            val arg = args[index]
            val param = m.parameterTypes[index]
            arg == null || boxed(param).isAssignableFrom(boxed(arg.javaClass))
          }
        } ?: candidates.firstOrNull()
    return runCatching { match?.invoke(target, *args) }.getOrElse {
      logger.warn("[FormGitContent] invoke {}.{} failed: {}", target.javaClass.simpleName, method, it.message)
      null
    }
  }

  private fun boxed(type: Class<*>): Class<*> =
      when (type) {
        java.lang.Boolean.TYPE -> java.lang.Boolean::class.java
        java.lang.Byte.TYPE -> java.lang.Byte::class.java
        java.lang.Character.TYPE -> java.lang.Character::class.java
        java.lang.Short.TYPE -> java.lang.Short::class.java
        java.lang.Integer.TYPE -> java.lang.Integer::class.java
        java.lang.Long.TYPE -> java.lang.Long::class.java
        java.lang.Float.TYPE -> java.lang.Float::class.java
        java.lang.Double.TYPE -> java.lang.Double::class.java
        else -> type
      }

  /** Resolves the latest `FormVersion` entity of the form. */
  private fun latestVersion(userContext: Any?, projectId: Long): Any? {
    val project = api("PROJEKT")?.let { invoke(it, "getInitializedById", userContext, projectId) } ?: return null
    val versions = api("FORMVERSION")?.let { invoke(it, "getByProjekt", userContext, project) } as? List<*>
    return versions.orEmpty().filterNotNull().maxByOrNull { (invoke(it, "getId") as? Number)?.toLong() ?: 0L }
  }

  /**
   * Persists [json] into the form's latest version. Returns `true` on success.
   *
   * FORMCYCLE stores the form persist JSON as the data of the version's `FormVersionDatei`
   * (`FormVersion#getFileEntity()`), so the bytes are written through `APIProvider.FILE`'s
   * `updateFileData`. The version entity itself carries no JSON setter — calling `FORMVERSION.update`
   * on an unmodified version would silently write nothing and still look successful.
   */
  private fun saveFormJson(userContext: Any?, formKey: String?, json: JSONObject): Boolean {
    val projectId = MirrorFormAccess.resolveProjectId(userContext, formKey) ?: return false
    val version = latestVersion(userContext, projectId) ?: return false
    val bytes = json.toJSONString().toByteArray(UTF_8)
    val fileEntity = invoke(version, "getFileEntity")
    val fileApi = api("FILE")
    if (fileEntity != null && fileApi != null) {
      // Preferred: the public FileAPI replaces the stored JSON bytes (and maintains the file cache).
      if (hasMethod(fileApi, "updateFileData", 3)) {
        val updated = invoke(fileApi, "updateFileData", userContext, fileEntity, bytes)
        if (updated != null && persistedEquals(userContext, fileApi, version, bytes)) {
          evictXFormCache(version)
          refreshFileCache(userContext, version)
          return true
        }
      }
      // Fallback: stage the bytes on the file entity, then persist the version entity.
      if (hasMethod(fileEntity, "setNewData", 1)) {
        invoke(fileEntity, "setNewData", bytes)
        val versionApi = api("FORMVERSION")
        if (versionApi != null && hasMethod(versionApi, "update", 2)) {
          invoke(versionApi, "update", userContext, version)
          if (persistedEquals(userContext, fileApi, version, bytes)) {
            evictXFormCache(version)
            refreshFileCache(userContext, version)
            return true
          }
        }
      }
    }
    logger.warn("[FormGitContent] saveFormJson could not persist the form JSON for '{}' (bytes={})", formKey, bytes.size)
    return false
  }

  /** Whether [target] exposes a method named [method] with exactly [paramCount] parameters. */
  private fun hasMethod(target: Any, method: String, paramCount: Int): Boolean =
      target.javaClass.methods.any { it.name == method && it.parameterCount == paramCount }

  /**
   * Re-caches the version's file data after a write. The write path persists the new bytes, but the
   * FORMCYCLE `FileCache` may still serve the previous bytes until its modification-timestamp check
   * notices the change — refreshing it here makes the immediately following status/designer read see
   * the new JSON. Best-effort, reached reflectively like [evictXFormCache].
   */
  private fun refreshFileCache(userContext: Any?, version: Any) {
    runCatching {
      val cacheClass = Class.forName("de.xima.fc.api.cache.FileCache")
      val ucClass = Class.forName("de.xima.fc.user.UserContext")
      val ifpClass = Class.forName("de.xima.fc.entities.interfaces.IFileProviding")
      cacheClass.getMethod("cacheFileData", ucClass, ifpClass).invoke(null, userContext, version)
    }
  }

  /** Reads the version's stored JSON bytes from the database (uncached) and compares them to [expected]. */
  private fun persistedEquals(userContext: Any?, fileApi: Any, version: Any, expected: ByteArray): Boolean {
    val readBack = invoke(fileApi, "getUncachedFileData", userContext, version) as? ByteArray ?: return false
    return readBack.contentEquals(expected)
  }

  /**
   * Removes the version's cached parsed form (`XFormCache`, keyed by the version id only) so the next
   * read reflects the JSON bytes written by [saveFormJson]. Best-effort — the cache classes are
   * server-only, hence reached reflectively.
   */
  private fun evictXFormCache(version: Any) {
    runCatching {
      val cacheClass = Class.forName("de.xima.fc.api.cache.XFormCache")
      val formVersionClass = Class.forName("de.xima.fc.entities.FormVersion")
      val key = cacheClass.getMethod("getEntryKey", formVersionClass).invoke(null, version)
      val cache = cacheClass.getMethod("getInstance").invoke(null) ?: return
      val cacheInterface = Class.forName("org.ehcache.Cache")
      cacheInterface.getMethod("remove", Any::class.java).invoke(cache, key)
    }
  }

  /** Creates/updates one `ProjektRessource` row; returns `true` on success. */
  private fun saveResource(userContext: Any?, projectId: Long, name: String, bytes: ByteArray): Boolean {
    val resApi = api("PROJEKTRESSOURCE") ?: return false
    val project = api("PROJEKT")?.let { invoke(it, "getInitializedById", userContext, projectId) } ?: return false
    // Existing resource -> update its data; missing -> create it under the current mandant.
    val existing = invoke(resApi, "getByName", userContext, project, name)
    if (existing != null) {
      val updated = invoke(resApi, "update", userContext, bytes, name, "", existing)
      return updated != null
    }
    val mandant = invoke(project, "getMandant") ?: return false
    val created = invoke(resApi, "create", userContext, name, bytes, "", name, mandant, project)
    return created != null
  }

  /**
   * Deletes one file-management entry (`ProjektRessource`) of the form. Best-effort and reflection-
   * based, like [writeFormFile]: the removal is attempted through the entity manager first and then
   * through FORMCYCLE's `ProjektRessourcenAPI`.
   */
  fun deleteFormFile(userContext: Any?, formKey: String?, name: String): WriteResult {
    val projectId = MirrorFormAccess.resolveProjectId(userContext, formKey)
    if (projectId == null) return WriteResult(name, false, "Form not found")
    val deleted = deleteResource(userContext, projectId, name)
    return WriteResult(name, deleted, if (deleted) "" else "Could not delete the form file")
  }

  /** Removes one `ProjektRessource` row by name; returns `true` on success (best-effort). */
  private fun deleteResource(userContext: Any?, projectId: Long, name: String): Boolean {
    if (removeResourceByJpa(userContext, projectId, name) == true) return true
    val api = api("PROJEKTRESSOURCE") ?: return false
    val project = api("PROJEKT")?.let { invoke(it, "getInitializedById", userContext, projectId) }
    if (project == null) return false
    val resource =
        invoke(api, "getByName", userContext, project, name)
            ?: (invoke(api, "getAllByProjekt", userContext, project) as? List<*>)
                ?.filterNotNull()
                ?.firstOrNull { resourceName(it) == name }
    if (resource == null) return false
    return (invoke(api, "delete", userContext, resource) as? Boolean) == true
  }

  /** Removes the `ProjektRessource` with the given name via JPA; `null` when not applicable. */
  private fun removeResourceByJpa(userContext: Any?, projectId: Long, name: String): Boolean? {
    val em = entityManager(userContext) ?: return null
    try {
      for (jpql in RESOURCE_QUERIES) {
        var removed = false
        for (row in query(em, jpql, mapOf("pid" to projectId))) {
          if (row == null || resourceName(row) != name) continue
          em.javaClass.getMethod("remove", Any::class.java).invoke(em, row)
          removed = true
        }
        if (removed) {
          runCatching { em.javaClass.getMethod("flush").invoke(em) }
          return true
        }
      }
      return false
    } catch (x: Exception) {
      logger.warn("[FormGitContent] removeResourceByJpa failed: {}", x.message)
      return null
    } finally {
      closeQuietly(em)
    }
  }

  // endregion Reflection helpers

  // region JPA helpers

  private fun entityManager(userContext: Any?): Any? =
      CodbiEntities.entityManagerFactory?.createEntityManager()

  private fun query(em: Any, jpql: String, params: Map<String, Any>): List<*> {
    val query = em.javaClass.getMethod("createQuery", String::class.java).invoke(em, jpql)
    for ((name, value) in params) {
      query.javaClass
          .getMethod("setParameter", String::class.java, Any::class.java)
          .invoke(query, name, value)
    }
    return (query.javaClass.getMethod("getResultList").invoke(query) as? List<*>) ?: emptyList<Any>()
  }

  private fun closeQuietly(em: Any) {
    runCatching { em.javaClass.getMethod("close").invoke(em) }
  }

  /** Human readable resource name (getter names differ between FORMCYCLE versions). */
  private fun resourceName(row: Any): String? {
    for (getter in listOf("getName", "getUploadFileName", "getFilename", "getDateiname", "getBezeichnung")) {
      val value = runCatching { row.javaClass.getMethod(getter).invoke(row) as? String }.getOrNull()
      if (!value.isNullOrBlank()) return value
    }
    return null
  }

  /** Raw bytes of a file resource; `null` when it is not a text resource. */
  private fun resourceContent(row: Any): String? {
    // The data may sit directly on the resource, on its file entity (AFileEntity#getDaten), or on
    // the file entity's data entity (AFileDataEntity#getData) — all differ across FORMCYCLE releases.
    readResourceBytes(row)?.let { return textOf(it) }
    val fileEntity = readResourceObject(row, "getFileEntity")
    if (fileEntity != null) {
      readResourceBytes(fileEntity)?.let { return textOf(it) }
      val dataEntity = readResourceObject(fileEntity, "getDataEntity")
      if (dataEntity != null) {
        readResourceBytes(dataEntity)?.let { return textOf(it) }
      }
    }
    return null
  }

  private fun readResourceObject(target: Any, getter: String): Any? =
      runCatching { target.javaClass.getMethod(getter).invoke(target) }.getOrNull()

  private fun readResourceBytes(target: Any): ByteArray? =
      listOf("getDaten", "getData", "getContent", "getFileData", "getBytes", "getDatei")
          .firstNotNullOfOrNull { getter ->
            runCatching { target.javaClass.getMethod(getter).invoke(target) as? ByteArray }.getOrNull()
          }
          ?.takeIf { it.isNotEmpty() }

  private fun textOf(bytes: ByteArray): String? =
      runCatching { String(bytes, UTF_8) }.getOrNull()

  // endregion JPA helpers

  /** `ProjektRessource` queries — the owning association is named differently across versions. */
  private val RESOURCE_QUERIES =
      listOf(
          "SELECT r FROM de.xima.fc.entities.ProjektRessource r WHERE r.projekt.id = :pid",
          "SELECT r FROM de.xima.fc.entities.ProjektRessource r WHERE r.project.id = :pid")
}
