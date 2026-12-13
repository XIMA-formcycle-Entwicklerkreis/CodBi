package com.github.xima_formcycle_entwicklerkreis.fc.plugin.codbi.logic.LocalAPIDoc

import com.github.xima_formcycle_entwicklerkreis.fc.plugin.codbi.logic.CodbiEntities
import com.github.xima_formcycle_entwicklerkreis.fc.plugin.codbi.logic.cb.CodbiSettingsStore
import com.github.xima_formcycle_entwicklerkreis.fc.plugin.codbi.plugin.CodbiFormResourcesPlugin
import com.google.gson.Gson
import com.google.gson.GsonBuilder
import com.google.gson.JsonObject
import com.google.gson.JsonSyntaxException
import de.xima.fc.interfaces.plugin.lifecycle.IPluginInitializeData
import de.xima.fc.interfaces.plugin.lifecycle.IPluginInitializeValidationResult
import de.xima.fc.interfaces.plugin.lifecycle.IPluginValidationData
import de.xima.fc.interfaces.plugin.param.servlet.IPluginServletActionParams
import de.xima.fc.interfaces.plugin.retval.servlet.IPluginServletActionRetVal
import de.xima.fc.mdl.fdv.EResponseType
import de.xima.fc.mdl.response.ServletResponse
import de.xima.fc.plugin.interfaces.servlet.IPluginServletAction
import de.xima.fc.plugin.models.retval.servlet.PluginServletActionRetVal
import java.io.IOException
import java.net.HttpURLConnection
import java.nio.charset.StandardCharsets
import java.util.concurrent.locks.ReentrantReadWriteLock
import kotlin.concurrent.read
import kotlin.concurrent.write
import org.slf4j.LoggerFactory

/**
 * A servlet action plugin that provides an endpoint for storing and retrieving structured JSON
 * data. Data is persisted to the database via [CodbiEntities].
 */
class StructuredDataStoreAction : IPluginServletAction {
  /** Deployment plugin property `APIDoc_UsersAllowedToSYNC` (lower-cased usernames). */
  @Volatile private var propertySyncUsers: List<String> = emptyList()
  /** Stores the local API documentation. */
  private var documentation: String = ""
  /** Stores the retrieved functionality code. */
  private var code: String = ""
  /** The database key for the main documentation JSON. */
  private val documentationKey = "documentation"
  /** Serializer / Deserializer. */
  private val gson: Gson = GsonBuilder().setPrettyPrinting().create()
  /** Read / Write locker. */
  private val lock = ReentrantReadWriteLock()

  companion object {
    /**
     * The element sections of the documentation JSON whose entries carry a JavaScript `Code` body.
     * An entry of one of these sections is a REAL element exactly when its `Code` is non-blank.
     */
    private val DOCUMENTATION_SECTIONS =
        listOf("detFunctionalities", "detElementplaceholder", "detStandards")

    /**
     * Serializes the code payload of the `CODE` action as the JSON the clients expect.
     *
     * The stored value is a whole JavaScript FILE, so its **line breaks are structure** and must
     * never be removed. They used to be stripped (`.replace("\n", "")`), which turned every script
     * into ONE line — and because a `//` comment then swallows everything that follows it, the
     * runtime's `importRemoteModule()` failed with a `SyntaxError`. The functionality was never
     * registered and the element stayed empty although the stored code was complete: the reported
     * "the dialog shows a complete calculator but the form shows nothing". It is also why the code
     * appeared as a single line wherever it was read back.
     *
     * Quotes still travel as the `<|>` placeholder the clients replace back (see
     * `LocalDocInterface`), backslashes stay escaped and `\n` / `\t` are emitted as JSON escapes.
     *
     * @param result The stored code (or the `NONE` marker).
     * @return A JSON object `{"result": "<code>"}`.
     */
    internal fun codeResponseJson(result: String): String {
      val escaped =
          result
              .replace("\\", "\\\\")
              .replace("\"", "<|>")
              .replace("\r\n", "\\n")
              .replace("\n", "\\n")
              .replace("\r", "")
              .replace("\t", "\\t")

      return "{\"result\": \"$escaped\"}"
    }
  }

  /**
   * Initializes the plugin by loading configuration.
   *
   * @param configData The initialization data provided by Formcycle.
   */
  override fun initialize(configData: IPluginInitializeData) {
    setSyncUsers(configData.properties.getProperty("APIDoc_UsersAllowedToSYNC"))
  }

  /**
   * Configuration validation
   *
   * @param configData The validation data.
   * @return [null]
   */
  override fun validateConfigurationData(
      configData: IPluginValidationData
  ): IPluginInitializeValidationResult? {
    setSyncUsers(configData.properties.getProperty("APIDoc_UsersAllowedToSYNC"))

    return null
  }

  /**
   * The name of this plugin servlet action.
   *
   * @return The name string "CodBi_LocalAPIDoc".
   */
  override fun getName(): String {
    return "CodBi_LocalAPIDoc"
  }

  /**
   * Retrieves or updates the API-Documentation depending on the provided "X-Action" set within the
   * [params] headerMap (either "Retrieve" or "Update"). An "Update" overwrites existing data.
   * *
   *
   * @param params Parameters provided by Formcycle for the servlet action.
   * @return An IPluginServletActionRetVal containing the response.
   */
  public override fun execute(params: IPluginServletActionParams): IPluginServletActionRetVal {
    val mode = params.headerMap["X-Action"]
    val servletResponse = ServletResponse(EResponseType.JSON)

    servletResponse.encoding = StandardCharsets.UTF_8.name()
    val currentUser = params.user.userName?.trim()?.lowercase()

    when (mode?.uppercase()) {
      "SYNC ALLOWED" ->
          if (!isSyncAllowed(currentUser)) {
            servletResponse.value = "{\"status\": \"error\", \"message\": \"FALSE\"}"
            servletResponse.httpStatusCode = HttpURLConnection.HTTP_OK

            return PluginServletActionRetVal(servletResponse)
          } else {
            servletResponse.value = "{\"status\": \"success\", \"message\": \"TRUE\"}"
            servletResponse.httpStatusCode = HttpURLConnection.HTTP_OK

            return PluginServletActionRetVal(servletResponse)
          }

      "RENAME CODE" -> {
        if (!isSyncAllowed(currentUser)) {
          servletResponse.value = "{\"status\": \"error\", \"message\": \"NOT ALLOWED TO SYNC.\"}"
          servletResponse.httpStatusCode = HttpURLConnection.HTTP_BAD_REQUEST

          return PluginServletActionRetVal(servletResponse)
        }

        LoggerFactory.getLogger(CodbiFormResourcesPlugin::class.java)
            .info(
                "[[ CodBi / LocalAPIDoc ] RENAME CODE by user '$currentUser': ${params.headerMap["X-Element"]} → ${params.headerMap["X-NewElement"]} (${params.headerMap["X-ActionDetail"]}) ]")
        renameCodeFile(
            params.headerMap["X-Element"]?.lowercase(),
            params.headerMap["X-ActionDetail"],
            params.headerMap["X-NewElement"]?.lowercase())
        LoggerFactory.getLogger(CodbiFormResourcesPlugin::class.java)
            .info("[[ CodBi / LocalAPIDoc ] RENAME CODE by user '$currentUser': completed ]")
      }

      "UPDATE CODE" -> {
        if (!isSyncAllowed(currentUser)) {
          servletResponse.value = "{\"status\": \"error\", \"message\": \"NOT ALLOWED TO SYNC.\"}"
          servletResponse.httpStatusCode = HttpURLConnection.HTTP_BAD_REQUEST

          return PluginServletActionRetVal(servletResponse)
        }

        val toWrite = params.requestParameters["ToWrite"]?.first()
        val detail = params.headerMap["X-ActionDetail"]

        if (toWrite == null) {
          servletResponse.value =
              "{\"status\": \"error\", \"message\": \"ToWrite header is missing.\"}"
          servletResponse.httpStatusCode = HttpURLConnection.HTTP_BAD_REQUEST

          return PluginServletActionRetVal(servletResponse)
        }

        if (detail == null) {
          servletResponse.value =
              "{\"status\": \"error\", \"message\": \"Type of CodBi-Element not specified.\"}"
          servletResponse.httpStatusCode = HttpURLConnection.HTTP_BAD_REQUEST

          return PluginServletActionRetVal(servletResponse)
        }

        val element = params.headerMap["X-Element"]?.lowercase()

        if (element == null) {
          servletResponse.value =
              "{\"status\": \"error\", \"message\": \"Functionality header is missing.\"}"
          servletResponse.httpStatusCode = HttpURLConnection.HTTP_BAD_REQUEST

          return PluginServletActionRetVal(servletResponse)
        }

        if (toWrite === "") {
          LoggerFactory.getLogger(CodbiFormResourcesPlugin::class.java)
              .info(
                  "[[ CodBi / LocalAPIDoc ] DELETE CODE by user '$currentUser': $element ($detail) ]")
          deleteCodeFile(element, detail)
        } else {
          lock.write {
            val result = saveCodeToFile(element, detail, toWrite)

            if (result) {
              servletResponse.value =
                  "{\"status\": \"success\", \"message\": \"Code stored successfully.\"}"
              LoggerFactory.getLogger(CodbiFormResourcesPlugin::class.java)
                  .info(
                      "[[ CodBi / LocalAPIDoc ] UPDATE CODE by user '$currentUser': $element ($detail) stored successfully ]")
            } else {
              servletResponse.value =
                  "{\"status\": \"error\", \"message\": \"Failed storing Code — database may not be ready.\"}"
              servletResponse.httpStatusCode = HttpURLConnection.HTTP_INTERNAL_ERROR
            }
          }
        }
      }

      "CODE" -> {
        val element = params.headerMap["X-Element"]?.lowercase()
        val detail = params.headerMap["X-ActionDetail"]

        if (element == null) {
          servletResponse.value =
              "{\"status\": \"error\", \"message\": \"The CodBi-Element was not specified.\"}"
          servletResponse.httpStatusCode = HttpURLConnection.HTTP_BAD_REQUEST

          return PluginServletActionRetVal(servletResponse)
        }

        if (detail == null) {
          servletResponse.value =
              "{\"status\": \"error\", \"message\": \"Type of CodBi-Element was not specified.\"}"
          servletResponse.httpStatusCode = HttpURLConnection.HTTP_BAD_REQUEST

          return PluginServletActionRetVal(servletResponse)
        }

        val result = loadCodeFromFile(element, detail)

        lock.read { servletResponse.value = codeResponseJson(result) }
      }

      "RETRIEVE" -> {
        loadDataFromFile()

        lock.read {
          if (documentation.isEmpty()) {
            LoggerFactory.getLogger(CodbiFormResourcesPlugin::class.java)
                .warn(
                    "[[ CodBi / LocalAPIDoc ] Retrieve: NO documentation stored under '{}' — the manager and every CodBi element list stay EMPTY. ]",
                    documentationKey)
          } else {
            logDocumentationSummary(documentation)
          }

          servletResponse.value =
              if (documentation.isEmpty())
                  "{\"fslFunctionalities\":\"\",\"detFunctionalities\":{},\"fslElementplaceholder\":\"\",\"detElementplaceholder\":{},\"fileListing\":\"\",\"detStandards\":{}}"
              else documentation
        }
      }
      "UPDATE" -> {
        if (!isSyncAllowed(currentUser)) {
          servletResponse.value =
              "{\"status\": \"error for ${params.user.userName}. Not in ${effectiveSyncUsers()}\", \"message\": \"NOT ALLOWED TO SYNC.\"}"
          servletResponse.httpStatusCode = HttpURLConnection.HTTP_BAD_REQUEST

          return PluginServletActionRetVal(servletResponse)
        }

        try {
          val toWrite = params.requestParameters["ToWrite"]?.first()

          if (toWrite == null) {
            servletResponse.value =
                "{\"status\": \"error\", \"message\": \"X-ToWrite header is missing.\"}"
            servletResponse.httpStatusCode = HttpURLConnection.HTTP_BAD_REQUEST

            return PluginServletActionRetVal(servletResponse)
          }

          try {
            gson.fromJson(toWrite, Any::class.java)
          } catch (X: JsonSyntaxException) {
            servletResponse.value =
                "{\"status\": \"error\", \"message\": \"Invalid JSON format in X-ToWrite header: ${ X.message }\"}"
            servletResponse.httpStatusCode = HttpURLConnection.HTTP_BAD_REQUEST

            LoggerFactory.getLogger(CodbiFormResourcesPlugin::class.java)
                .error(
                    "[[ CodBi / LocalAPIDoc ] UPDATE (sync) by user '$currentUser': Invalid JSON — ${ X.message }")

            return PluginServletActionRetVal(servletResponse)
          }

          // #region Wipe guard
          // `Update` replaces the COMPLETE, installation-wide documentation in one shot, built from
          // whatever a single browser holds in memory. A client whose state got lost - a failed
          // `Retrieve` answers with the valid EMPTY document, after which the client prunes its
          // registry and pushes the pruned result back - would therefore delete every local element
          // for every installation sharing this database. Refuse a TOTAL wipe unless it is
          // confirmed
          // explicitly (`ForceEmpty=true`).
          val storedElements = countDocumentedElements(dbLoad(documentationKey))
          val incomingElements = countDocumentedElements(toWrite)
          val forceEmpty =
              params.requestParameters["ForceEmpty"]?.firstOrNull()?.equals("true", true) == true

          if (storedElements > 0 && incomingElements == 0 && !forceEmpty) {
            LoggerFactory.getLogger(CodbiFormResourcesPlugin::class.java)
                .error(
                    "[[ CodBi / LocalAPIDoc ] UPDATE (sync) by user '{}': REFUSED by the wipe guard - the incoming documentation carries no element with a code body while {} element(s) are stored. Resend with ForceEmpty=true to overwrite anyway. ]",
                    currentUser,
                    storedElements)

            servletResponse.value =
                "{\"status\": \"error\", \"reason\": \"EMPTY_OVERWRITE\", \"storedElements\": $storedElements, \"incomingElements\": $incomingElements, \"message\": \"Refused to overwrite the local API documentation: the incoming document contains no element with a code body, but $storedElements element(s) are currently stored. This usually means a failed read or a broken synchronization. Resend with ForceEmpty=true to overwrite anyway.\"}"
            servletResponse.httpStatusCode = HttpURLConnection.HTTP_CONFLICT

            return PluginServletActionRetVal(servletResponse)
          }
          // #endregion

          lock.write {
            documentation = toWrite

            if (saveDataToFile()) {
              servletResponse.value =
                  "{\"status\": \"success\", \"message\": \"Data stored successfully.\"}"

              LoggerFactory.getLogger(CodbiFormResourcesPlugin::class.java)
                  .info(
                      "[[ CodBi / LocalAPIDoc ] UPDATE (sync) by user '$currentUser': documentation stored successfully ]")
            } else {
              servletResponse.value =
                  "{\"status\": \"error\", \"message\": \"Database write failed — EntityManagerFactory may not be available yet.\"}"
              servletResponse.httpStatusCode = HttpURLConnection.HTTP_INTERNAL_ERROR
            }
          }
        } catch (X: IOException) {
          servletResponse.value =
              "{\"status\": \"error\", \"message\": \"Following error occured during file operation: ${ X.message }\"}"
          servletResponse.httpStatusCode = HttpURLConnection.HTTP_INTERNAL_ERROR

          LoggerFactory.getLogger(CodbiFormResourcesPlugin::class.java)
              .error(
                  "[[ CodBi / LocalAPIDoc ] UPDATE (sync) by user '$currentUser': IO error — ${ X.message }")
        } catch (X: Exception) {
          servletResponse.value =
              "{\"status\": \"error\", \"message\": \"Following unexpected error occurred during UPDATE: ${ X.message }\"}"
          servletResponse.httpStatusCode = HttpURLConnection.HTTP_INTERNAL_ERROR

          LoggerFactory.getLogger(CodbiFormResourcesPlugin::class.java)
              .error(
                  "[[ CodBi / LocalAPIDoc ] UPDATE (sync) by user '$currentUser': Unexpected error — ${ X.message }")
        }
      }
      else -> {
        servletResponse.value =
            "{\"status\": \"error\", \"message\": \"Action '${mode}' not supported or X-Action header missing.\"}"
        servletResponse.httpStatusCode = HttpURLConnection.HTTP_BAD_METHOD

        LoggerFactory.getLogger(CodbiFormResourcesPlugin::class.java)
            .error("[[ CodBi / LocalAPIDoc ] UNKNOWN ACTION by user '$currentUser': $mode")
      }
    }
    return PluginServletActionRetVal(servletResponse)
  }

  /** Normalizes and stores the deployment plugin-property sync-user list. */
  private fun setSyncUsers(csv: String?) {
    propertySyncUsers =
        csv?.split(",")?.map { it.trim().lowercase() }?.filter { it.isNotEmpty() } ?: emptyList()
  }

  /**
   * The effective allowed sync users: the system-wide config-page row
   * ([CodbiSettingsStore.APIDOC_SYNC_USERS_KEY]) when present, otherwise the deployment property.
   */
  private fun effectiveSyncUsers(): List<String> {
    val csv =
        CodbiSettingsStore.get(
            CodbiSettingsStore.SYSTEM_MANDANT_ID, CodbiSettingsStore.APIDOC_SYNC_USERS_KEY)
            ?: return propertySyncUsers
    return csv.split(",").map { it.trim().lowercase() }.filter { it.isNotEmpty() }
  }

  /** Checks whether the current user is allowed to sync. */
  private fun isSyncAllowed(userName: String?): Boolean {
    return userName != null && effectiveSyncUsers().contains(userName)
  }

  /**
   * Builds the database key for a code entry.
   *
   * @param element The CodBi element name.
   * @param detail The CodBi element type.
   * @return The composite key string.
   */
  private fun codeKey(element: String, detail: String): String = "${detail}_${element}"

  /** Loads the documentation JSON from the database into [documentation]. */
  private fun loadDataFromFile() {
    val content = dbLoad(documentationKey)

    lock.write { documentation = content ?: "" }
  }

  /**
   * Logs what the stored documentation actually contains — per section and, most importantly, per
   * STANDARD CONFIGURATION.
   *
   * The form-level CodBi panel builds its "standard configurations" tree from `fileListing` alone
   * and the designer DROPS every entry of it that the stored `detStandards` does not define with a
   * non-empty `Description` (see `LocalDocInterface`). When one local configuration shows up there
   * and another does not, the answer is exactly these numbers per entry, so print them:
   * - `description` empty → the designer hides the configuration (it is treated as a tree path
   *   segment)
   * - `fileListing` missing the `<id>.js` entry → the configuration can never be listed
   * - `code` empty → the JavaScript lives in the separate `<detail>_<element>` code row
   *
   * @param json The stored documentation JSON.
   */
  private fun logDocumentationSummary(json: String) {
    try {
      val root = gson.fromJson(json, JsonObject::class.java) ?: return
      val logger = LoggerFactory.getLogger(CodbiFormResourcesPlugin::class.java)
      val counts =
          DOCUMENTATION_SECTIONS.joinToString(", ") { section ->
            "$section=${root.getAsJsonObject(section)?.size() ?: 0}"
          }
      val fileListing = root.get("fileListing")?.takeIf { it.isJsonPrimitive }?.asString ?: ""

      logger.info(
          "[[ CodBi / LocalAPIDoc ] Retrieve: documentation={} char(s) | {} | fileListing={} ]",
          json.length,
          counts,
          if (fileListing.isBlank()) "<empty>" else fileListing)

      val standards = root.getAsJsonObject("detStandards") ?: return

      if (standards.size() == 0) {
        logger.warn(
            "[[ CodBi / LocalAPIDoc ] Retrieve: detStandards is EMPTY — every local standard configuration is invisible in the form panel. ]")
      }

      for (entry in standards.entrySet()) {
        val def = entry.value as? JsonObject
        val description = def?.get("Description")?.takeIf { it.isJsonPrimitive }?.asString ?: ""
        val code = def?.get("Code")?.takeIf { it.isJsonPrimitive }?.asString ?: ""

        logger.info(
            "[[ CodBi / LocalAPIDoc ] Retrieve: detStandards['{}'] description={} char(s){} | code={} char(s){} | properties=[{}] ]",
            entry.key,
            description.length,
            if (description.isBlank()) " <-- EMPTY: the designer HIDES this configuration" else "",
            code.length,
            if (code.isBlank()) " <-- empty (JavaScript likely in the code row)" else "",
            def?.keySet()?.joinToString(", ") ?: "")
      }
    } catch (X: Exception) {
      LoggerFactory.getLogger(CodbiFormResourcesPlugin::class.java)
          .warn(
              "[[ CodBi / LocalAPIDoc ] Could not summarise the stored documentation ({}: {}) ]",
              X.javaClass.name,
              X.message)
    }
  }

  /**
   * Renames a code entry's key in the database.
   *
   * @param element The current element name.
   * @param detail The CodBi element type.
   * @param newElementname The new element name.
   */
  private fun renameCodeFile(element: String?, detail: String?, newElementname: String?) {
    if (element == null || detail == null || newElementname == null) {
      LoggerFactory.getLogger(CodbiFormResourcesPlugin::class.java)
          .error("[[ CodBi ] Cannot rename code entry — missing element, detail, or new name.]")

      return
    }

    val oldKey = codeKey(element, detail)
    val newKey = codeKey(newElementname, detail)

    dbRename(oldKey, newKey)

    // Update code content to reflect the new element path.
    val code = dbLoad(newKey)

    if (code != null) {
      val updated =
          code.replace(
              Regex(
                  """(window\.codbi\.(?:registerFunctionality|registerEP|extendFunctionality|extendEP))\(\s*(["'`])(?:(?!\2).)*\2"""),
              "$1($2${newElementname}$2")

      if (updated != code) {
        dbSave(newKey, updated)
      }
    }
  }

  /**
   * Loads code content from the database.
   *
   * @param element The CodBi element name.
   * @param detail The CodBi element type.
   * @return The code content, or "NONE" if not found.
   */
  private fun loadCodeFromFile(element: String, detail: String): String {
    val content = dbLoad(codeKey(element, detail))

    if (content == null) {
      code = "NONE"

      return "NONE"
    }

    return content
  }

  /** Saves the [documentation] to the database. */
  private fun saveDataToFile(): Boolean {
    return dbSave(documentationKey, documentation)
  }

  /**
   * Saves code for the specified CodBi element to the database.
   *
   * @param element The CodBi element name.
   * @param detail The CodBi element type.
   * @param code The code content to save.
   * @return true if the save succeeded.
   */
  private fun saveCodeToFile(element: String, detail: String, code: String): Boolean {
    return dbSave(codeKey(element, detail), code)
  }

  /**
   * Deletes the code entry for the specified CodBi element from the database.
   *
   * @param element The CodBi element name.
   * @param detail The CodBi element type.
   */
  private fun deleteCodeFile(element: String, detail: String) {
    dbDelete(codeKey(element, detail))
  }

  // region Database Operations

  /**
   * Counts the elements of a documentation JSON that actually carry a code body.
   *
   * The count is what the `UPDATE` wipe guard compares: `storedElements > 0` and `incomingElements
   * == 0` means "the caller is about to delete the whole library", which is only allowed after an
   * explicit confirmation.
   *
   * A parsing accident must never block a legitimate save, so any failure yields `0` (the guard
   * stays silent) and is only logged.
   *
   * @param json The documentation JSON, or `null`/blank when nothing is stored yet.
   * @return The number of entries with a non-blank `Code` across all element sections.
   */
  private fun countDocumentedElements(json: String?): Int {
    if (json.isNullOrBlank()) {
      return 0
    }

    return try {
      val root = gson.fromJson(json, JsonObject::class.java) ?: return 0
      var count = 0

      for (sectionName in DOCUMENTATION_SECTIONS) {
        val section = root.getAsJsonObject(sectionName) ?: continue

        for (entry in section.entrySet()) {
          val element = entry.value as? JsonObject ?: continue
          val code = element.get("Code")?.takeIf { it.isJsonPrimitive }?.asString

          if (!code.isNullOrBlank()) {
            count++
          }
        }
      }

      count
    } catch (X: Exception) {
      LoggerFactory.getLogger(CodbiFormResourcesPlugin::class.java)
          .warn(
              "[[ CodBi / LocalAPIDoc ] Could not count the documented elements ({}: {}), the wipe guard is skipped. ]",
              X.javaClass.name,
              X.message)

      0
    }
  }

  /**
   * Loads a value from the `codbi_local_apidoc` table by key.
   *
   * @param key The data_key to look up.
   * @return The content string, or null if not found or DB is unavailable.
   */
  private fun dbLoad(key: String): String? {
    val emf = CodbiEntities.entityManagerFactory

    if (emf == null) {
      LoggerFactory.getLogger(CodbiFormResourcesPlugin::class.java)
          .error("[[ CodBi / LocalAPIDoc ] Database not ready — cannot load key '$key' ]")

      return null
    }

    val em = emf.createEntityManager()

    try {
      val results =
          em.createQuery(
                  "SELECT e.content FROM CodbiLocalApidoc e WHERE e.dataKey = :key",
                  String::class.java)
              .setParameter("key", key)
              .resultList

      if (results.isEmpty()) return null

      val value = results[0]

      return value
    } catch (X: Exception) {
      // Log the throwable ITSELF, not only its message: a failing persistence unit (e.g. a
      // Liquibase checksum validation error that aborted the plugin's migration run, leaving
      // the EMF unusable) can only be diagnosed from the class name + stack trace. Dropping it
      // turned a hard storage failure into an empty Local API-Doc manager with no trace at all.
      LoggerFactory.getLogger(CodbiFormResourcesPlugin::class.java)
          .error(
              "[[ CodBi / LocalAPIDoc ] Error loading key '{}': {}: {} ]",
              key,
              X.javaClass.name,
              X.message,
              X)

      return null
    } finally {
      try {
        em.close()
      } catch (_: Exception) {}
    }
  }

  /**
   * Saves a value to the `codbi_local_apidoc` table (upsert).
   *
   * @param key The data_key to store under.
   * @param content The content to store.
   * @return true if the operation succeeded.
   */
  private fun dbSave(key: String, content: String): Boolean {
    val emf = CodbiEntities.entityManagerFactory

    if (emf == null) {
      LoggerFactory.getLogger(CodbiFormResourcesPlugin::class.java)
          .error("[[ CodBi / LocalAPIDoc ] Database not ready — cannot save key '$key' ]")

      return false
    }

    val em = emf.createEntityManager()

    try {
      em.transaction.begin()

      val existing =
          em.createQuery(
                  "SELECT e FROM CodbiLocalApidoc e WHERE e.dataKey = :key",
                  CodbiLocalApidoc::class.java)
              .setParameter("key", key)
              .resultList

      if (existing.isEmpty()) {
        em.persist(CodbiLocalApidoc(dataKey = key, content = content))
      } else {
        existing[0].content = content
        existing[0].updatedAt = java.sql.Timestamp(System.currentTimeMillis())
      }

      em.transaction.commit()

      return true
    } catch (X: Exception) {
      if (em.transaction.isActive) {
        try {
          em.transaction.rollback()
        } catch (_: Exception) {}
      }

      LoggerFactory.getLogger(CodbiFormResourcesPlugin::class.java)
          .error(
              "[[ CodBi / LocalAPIDoc ] Error saving key '{}': {}: {} ]",
              key,
              X.javaClass.name,
              X.message,
              X)

      return false
    } finally {
      try {
        em.close()
      } catch (_: Exception) {}
    }
  }

  /**
   * Deletes a row from the `codbi_local_apidoc` table by key.
   *
   * @param key The data_key to delete.
   */
  private fun dbDelete(key: String) {
    val emf = CodbiEntities.entityManagerFactory

    if (emf == null) {
      LoggerFactory.getLogger(CodbiFormResourcesPlugin::class.java)
          .error("[[ CodBi / LocalAPIDoc ] Database not ready — cannot delete key '$key' ]")

      return
    }

    val em = emf.createEntityManager()

    try {
      em.transaction.begin()
      em.createQuery("DELETE FROM CodbiLocalApidoc e WHERE e.dataKey = :key")
          .setParameter("key", key)
          .executeUpdate()
      em.transaction.commit()

      LoggerFactory.getLogger(CodbiFormResourcesPlugin::class.java)
          .info("[[ CodBi / LocalAPIDoc ] Deleted entry with key '$key' ]")
    } catch (X: Exception) {
      if (em.transaction.isActive) {
        try {
          em.transaction.rollback()
        } catch (_: Exception) {}
      }

      LoggerFactory.getLogger(CodbiFormResourcesPlugin::class.java)
          .error(
              "[[ CodBi / LocalAPIDoc ] Error deleting key '{}': {}: {} ]",
              key,
              X.javaClass.name,
              X.message,
              X)
    } finally {
      try {
        em.close()
      } catch (_: Exception) {}
    }
  }

  /**
   * Renames a key in the `codbi_local_apidoc` table.
   *
   * @param oldKey The current data_key.
   * @param newKey The new data_key.
   */
  private fun dbRename(oldKey: String, newKey: String) {
    val emf = CodbiEntities.entityManagerFactory

    if (emf == null) {
      LoggerFactory.getLogger(CodbiFormResourcesPlugin::class.java)
          .error(
              "[[ CodBi / LocalAPIDoc ] Database not ready — cannot rename key '$oldKey' to '$newKey' ]")

      return
    }

    val em = emf.createEntityManager()

    try {
      em.transaction.begin()
      em.createQuery(
              "UPDATE CodbiLocalApidoc e SET e.dataKey = :newKey, e.updatedAt = CURRENT_TIMESTAMP WHERE e.dataKey = :oldKey")
          .setParameter("newKey", newKey)
          .setParameter("oldKey", oldKey)
          .executeUpdate()
      em.transaction.commit()
    } catch (X: Exception) {
      if (em.transaction.isActive) {
        try {
          em.transaction.rollback()
        } catch (_: Exception) {}
      }

      LoggerFactory.getLogger(CodbiFormResourcesPlugin::class.java)
          .error(
              "[[ CodBi / LocalAPIDoc ] Error renaming key '{}' to '{}': {}: {} ]",
              oldKey,
              newKey,
              X.javaClass.name,
              X.message,
              X)
    } finally {
      try {
        em.close()
      } catch (_: Exception) {}
    }
  }

  // endregion Database Operations
}
