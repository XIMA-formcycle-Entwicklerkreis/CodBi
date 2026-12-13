package com.github.xima_formcycle_entwicklerkreis.fc.plugin.codbi.logic.gitsync

import com.alibaba.fastjson.JSONObject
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

  /** The persist-JSON top-level keys that carry the designer CSS/JS (standard XIMA form schema). */
  private const val JSON_KEY_CSS = "css"
  private const val JSON_KEY_JS = "js"

  // region Read

  /** The form designer's current custom CSS, or `""`. */
  fun readDesignerCss(userContext: Any?, formKey: String?): String =
      readFromForm(userContext, formKey) { form -> form.getUserCSS().orEmpty() }

  /** The form designer's current custom JS, or `""`. */
  fun readDesignerJs(userContext: Any?, formKey: String?): String =
      readFromForm(userContext, formKey) { form -> form.getUserJS().orEmpty() }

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
    val em = entityManager(userContext) ?: return emptyMap()
    try {
      for (jpql in RESOURCE_QUERIES) {
        val rows = query(em, jpql, mapOf("pid" to projectId))
        if (rows.isEmpty()) continue
        val out = LinkedHashMap<String, String>()
        for (row in rows) {
          if (row == null) continue
          val name = resourceName(row) ?: continue
          val content = resourceContent(row) ?: continue
          out[name] = content
        }
        if (out.isNotEmpty()) return out
      }
      return emptyMap()
    } catch (x: Exception) {
      logger.warn("[FormGitContent] listFormFiles failed for '{}': {}", formKey, x.message)
      return emptyMap()
    } finally {
      closeQuietly(em)
    }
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

  /** Persists [json] into the form's latest version. Returns `true` on success. */
  private fun saveFormJson(userContext: Any?, formKey: String?, json: JSONObject): Boolean {
    val projectId = MirrorFormAccess.resolveProjectId(userContext, formKey) ?: return false
    val version = latestVersion(userContext, projectId) ?: return false
    val api = api("FORMVERSION") ?: return false
    // Candidate write methods across FORMCYCLE releases — first success wins.
    val attempts =
        listOf(
            { invoke(api, "setFormAsJSON", userContext, version, json) },
            { invoke(api, "setFormJSON", userContext, version, json) },
            { invoke(api, "updateFormAsJSON", userContext, version, json) },
            { invoke(api, "setFormAsJSON", userContext, version, json.toJSONString()) },
            { invoke(api, "update", userContext, version) })
    for (attempt in attempts) {
      if (runCatching { attempt() != null }.getOrDefault(false)) return true
    }
    // Some releases store the JSON on the version entity and persist through an explicit save.
    return runCatching {
          invoke(version, "setJson", json.toJSONString()) ?: invoke(version, "setFormJson", json.toJSONString())
          invoke(api, "save", userContext, version) ?: invoke(api, "update", userContext, version)
          true
        }
        .getOrDefault(false)
  }

  /** Creates/updates one `ProjektRessource` row; returns `true` on success. */
  private fun saveResource(userContext: Any?, projectId: Long, name: String, bytes: ByteArray): Boolean {
    val api = api("PROJEKT_RESSOURCEN") ?: api("PROJEKTRESSOURCEN") ?: return false
    // A successful call is enough; exceptions are treated as failures.
    return runCatching {
      invoke(api, "create", userContext, projectId, name, bytes) ?: return@runCatching false
      true
    }
        .getOrElse {
          runCatching {
            invoke(api, "update", userContext, projectId, name, bytes) ?: return@runCatching false
            true
          }
              .getOrElse { false }
        }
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
    removeResourceByJpa(userContext, projectId, name)?.let { return it }
    val api = api("PROJEKT_RESSOURCEN") ?: api("PROJEKTRESSOURCEN") ?: return false
    return runCatching {
      invoke(api, "delete", userContext, projectId, name)
          ?: invoke(api, "remove", userContext, projectId, name)
      true
    }
        .getOrElse { false }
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
      runCatching {
        val factoryClass = Class.forName("de.xima.fc.jpa.context.EntityContextFactory")
        val ucClass = Class.forName("de.xima.fc.user.UserContext")
        val entityContext =
            factoryClass.getMethod("newEntityContext", ucClass).invoke(null, userContext)
        entityContext.javaClass.getMethod("getEm").invoke(entityContext)
      }
          .getOrNull()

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
    for (getter in listOf("getName", "getUploadFileName", "getFilename", "getDateiname")) {
      val value = runCatching { row.javaClass.getMethod(getter).invoke(row) as? String }.getOrNull()
      if (!value.isNullOrBlank()) return value
    }
    return null
  }

  /** Raw bytes of a file resource; `null` when it is not a text resource. */
  private fun resourceContent(row: Any): String? {
    for (getter in listOf("getData", "getContent", "getFileData", "getBytes", "getDatei")) {
      val value = runCatching { row.javaClass.getMethod(getter).invoke(row) as? ByteArray }.getOrNull()
      if (value != null && value.isNotEmpty()) {
        return runCatching { String(value, UTF_8) }.getOrNull()
      }
    }
    return null
  }

  // endregion JPA helpers

  /** `ProjektRessource` queries — the owning association is named differently across versions. */
  private val RESOURCE_QUERIES =
      listOf(
          "SELECT r FROM de.xima.fc.entities.ProjektRessource r WHERE r.projekt.id = :pid",
          "SELECT r FROM de.xima.fc.entities.ProjektRessource r WHERE r.project.id = :pid")
}
