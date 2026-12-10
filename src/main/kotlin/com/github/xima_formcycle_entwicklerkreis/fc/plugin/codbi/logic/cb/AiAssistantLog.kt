package com.github.xima_formcycle_entwicklerkreis.fc.plugin.codbi.logic.cb

import com.github.xima_formcycle_entwicklerkreis.fc.plugin.codbi.logic.cb.ai.llama.Standard
import com.google.gson.Gson
import com.google.gson.GsonBuilder
import com.google.gson.JsonArray
import com.google.gson.JsonElement
import com.google.gson.JsonNull
import com.google.gson.JsonObject
import com.google.gson.JsonParser
import com.google.gson.JsonPrimitive
import java.sql.Timestamp
import javax.persistence.EntityManager
import javax.persistence.EntityManagerFactory
import org.slf4j.LoggerFactory

/**
 * Persists and loads the change log of every CodBi AI assistant inference (form + workflow).
 *
 * Each successful `Run` of [AICodBiAssistant] records one row in the `codbi_ai_assistant_log` table
 * holding the timestamp, the user's prompt, the classified intent, the used model, and a structured
 * JSON description of the changes that were applied:
 * - **form** – `{ "widgetsCreated": [...], "widgetsRemoved": [...], "classesSet": [...],
 *   "attributesSet": [...] }`. The CodBi `data-cb-func` / `data-cb-*` attributes are marked with
 *   `kind: "func"` / `kind: "param"` so the UI can render them as special, unfoldable elements that
 *   reveal the CodBi parameters used by a functionality.
 * - **workflow** – `[ { "name": "...", "nodeType": "FC_EMAIL", "params": {...} }, ... ]` where each
 *   entry describes one workflow node and the parameters defined for it.
 *
 * The table schema is managed by [CodbiEntities] via
 * `db/changelog/codbi-ai-assistant-log-changelog.xml`.
 */
object AiAssistantLog {

  private val logger = LoggerFactory.getLogger(AiAssistantLog::class.java)

  /**
   * Change-log serializer. HTML escaping is disabled (see `AICodBiAssistant.gson`): the logged form
   * JSON, prompts and attribute values contain HTML/CSS/EP text, and `\u003c`-style escapes inflate
   * both the stored payload and the AI change-history prompt that is built from it — with no
   * information gained, since the consumer parses JSON.
   */
  private val gson: Gson = GsonBuilder().disableHtmlEscaping().create()

  /** Property keys that are identity / structural and never rendered as user-facing attributes. */
  private val SKIP_ATTRS =
      setOf("name", "elements", "buttons", "cssclasses", "cssclasseswrapper", "action")

  /** Maximum number of log entries returned per page by [loadLogs] (the change log's page size). */
  const val DEFAULT_LOG_LIMIT = 200

  /**
   * One selectable form in the change log's cross-form selector: the technical `formKey` used to
   * query its entries, the resolved display [name], whether the form no longer exists ([deleted])
   * and whether it is the form currently open in the designer ([current]).
   */
  private data class LogFormOption(
      val key: String,
      val name: String,
      val deleted: Boolean,
      val current: Boolean
  )

  /** Empty log response: no entries and zeroed totals (used when no DB / an error occurs). */
  private const val EMPTY_LOG_RESPONSE =
      """{"entries":[],"total":0,"loaded":0,"hasMore":false,"offset":0,"limit":0,"totals":{"tokensIn":0,"tokensOut":0,"costByCurrency":{}},"sensitiveElements":[],"sensitiveChecks":[]}"""

  // region Write

  /**
   * Inserts one inference record into `codbi_ai_assistant_log`. [formKey] is the technical name/key
   * of the form the inference was run on; [formChanges] and [workflowChanges] are stored as JSON
   * text (CLOB). [tokensIn] and [tokensOut] are the estimated input (prompt) and output
   * (completion) tokens; the total is stored in the `tokens` column. [trips] breaks that total down
   * per AI call (one JSON object per inference: phase, model, tokens in/out, cost, currency).
   * Returns `true` when the insert succeeded.
   */
  fun recordInference(
      emf: EntityManagerFactory?,
      prompt: String,
      intent: String,
      modelId: String,
      formKey: String?,
      workflowVersionId: Long?,
      formChanges: JsonObject?,
      workflowChanges: JsonArray?,
      tokensIn: Long? = null,
      tokensOut: Long? = null,
      cost: Double? = null,
      currency: String? = null,
      username: String? = null,
      clarification: JsonArray? = null,
      chatReply: String? = null,
      trips: JsonArray? = null,
      /**
       * Full resolved items/nodes of this run — see [computeAppliedItems] and the `items` column.
       */
      items: JsonObject? = null,
      /** Set when this row was re-applied from an earlier entry without an inference. */
      appliedFrom: Long? = null
  ): Boolean {
    if (emf == null) return false
    return try {
      val em = emf.createEntityManager()
      try {
        em.transaction.begin()
        em.persist(
            CodbiAiAssistantLog(
                formKey = formKey?.take(200)?.takeIf { it.isNotBlank() },
                username = username?.take(200)?.takeIf { it.isNotBlank() },
                prompt = prompt.take(4000),
                intent = intent.take(20),
                modelId = modelId.take(100),
                tokens = (tokensIn ?: 0L) + (tokensOut ?: 0L),
                tokensIn = tokensIn,
                tokensOut = tokensOut,
                cost = cost,
                currency = currency?.take(10)?.takeIf { it.isNotBlank() },
                workflowVersionId = workflowVersionId,
                formChanges = formChanges?.toString(),
                workflowChanges = workflowChanges?.toString(),
                clarification = clarification?.takeIf { it.size() > 0 }?.toString(),
                chatReply = chatReply,
                trips = trips?.takeIf { it.size() > 0 }?.toString(),
                items = items?.toString(),
                appliedFrom = appliedFrom))
        em.transaction.commit()
        true
      } catch (e: Exception) {
        if (em.transaction.isActive) {
          runCatching { em.transaction.rollback() }
        }
        logger.warn("[AiAssistantLog] Failed to record inference: {}", e.message)
        false
      } finally {
        em.close()
      }
    } catch (e: Exception) {
      logger.warn("[AiAssistantLog] Failed to record inference: {}", e.message)
      false
    }
  }

  /**
   * Inserts or removes the sensitive-element dismiss check for one log entry / element name / user.
   * When [checked] is `true` a row is added (the user ticked the checkbox); when `false` the
   * matching row is removed (the user unticked it). Returns `true` when the operation succeeded.
   */
  fun setSensitiveCheck(
      emf: EntityManagerFactory?,
      entryId: Long?,
      elementName: String?,
      username: String?,
      checked: Boolean
  ): Boolean {
    if (emf == null || entryId == null || elementName.isNullOrBlank() || username.isNullOrBlank()) {
      return false
    }
    return try {
      val em = emf.createEntityManager()
      try {
        em.transaction.begin()
        val q =
            em.createQuery(
                "SELECT c FROM CodbiAiLogSensitiveCheck c WHERE c.logEntryId = :id AND c.elementName = :name AND c.username = :user",
                CodbiAiLogSensitiveCheck::class.java)
        q.setParameter("id", entryId)
        q.setParameter("name", elementName)
        q.setParameter("user", username)
        val existing = (q.resultList as List<CodbiAiLogSensitiveCheck>).firstOrNull()
        logger.info(
            "[AiAssistantLog] setSensitiveCheck entry={} element='{}' user='{}' checked={} existingRow={}",
            entryId,
            elementName,
            username,
            checked,
            existing?.id)
        if (checked) {
          if (existing == null) {
            val row =
                CodbiAiLogSensitiveCheck(
                    logEntryId = entryId, elementName = elementName, username = username)
            em.persist(row)
            logger.info("[AiAssistantLog] setSensitiveCheck INSERTED (id={} after flush)", row.id)
          }
        } else if (existing != null) {
          em.remove(existing)
          logger.info("[AiAssistantLog] setSensitiveCheck REMOVED row {}", existing.id)
        }
        em.transaction.commit()
        logger.info(
            "[AiAssistantLog] setSensitiveCheck COMMITTED entry={} element='{}' checked={}",
            entryId,
            elementName,
            checked)
        true
      } catch (e: Exception) {
        if (em.transaction.isActive) {
          runCatching { em.transaction.rollback() }
        }
        // WITH the throwable, so the actual SQL/JPA cause (missing table, unknown entity,
        // constraint,
        // column mismatch, …) appears in the server log instead of only its message.
        logger.warn(
            "[AiAssistantLog] Failed to set sensitive check for entry {} / '{}' (user '{}'):",
            entryId,
            elementName,
            username,
            e)
        false
      } finally {
        em.close()
      }
    } catch (e: Exception) {
      logger.warn("[AiAssistantLog] Failed to open an EntityManager for the sensitive check:", e)
      false
    }
  }

  /** Loads the sensitive-check rows of [username] whose log entry is among [out]. */
  private fun loadSensitiveChecks(em: EntityManager, out: JsonArray, username: String?): JsonArray {
    val checks = JsonArray()
    if (username.isNullOrBlank()) return checks
    try {
      val entryIds =
          out.mapNotNull { el ->
            el.takeIf { it.isJsonObject }?.asJsonObject?.get("id")?.asString?.toLongOrNull()
          }
      if (entryIds.isEmpty()) return checks
      val q =
          em.createQuery(
              "SELECT c FROM CodbiAiLogSensitiveCheck c WHERE c.username = :username AND c.logEntryId IN :ids",
              CodbiAiLogSensitiveCheck::class.java)
      q.setParameter("username", username)
      q.setParameter("ids", entryIds)
      @Suppress("UNCHECKED_CAST") val rows = q.resultList as List<CodbiAiLogSensitiveCheck>
      logger.info(
          "[AiAssistantLog] loadSensitiveChecks user='{}': {} loaded entr(y/ies), {} stored check(s)",
          username,
          entryIds.size,
          rows.size)
      for (c in rows) {
        logger.info(
            "[AiAssistantLog]   check: entry={} element='{}' user='{}' at={}",
            c.logEntryId,
            c.elementName,
            c.username,
            c.checkedAt)
        val o = JsonObject()
        o.addProperty("entryId", c.logEntryId.toString())
        o.addProperty("elementName", c.elementName)
        o.addProperty("username", c.username ?: "")
        o.addProperty("checkedAt", c.checkedAt?.toString() ?: "")
        checks.add(o)
      }
    } catch (e: Exception) {
      // WITH the throwable: a broken check table must be visible, not silently "no checks yet".
      logger.warn("[AiAssistantLog] Failed to load sensitive checks:", e)
    }
    return checks
  }

  // endregion Write

  // region Read

  /**
   * Loads the most recent inference records ordered newest-first. When [formKey] is non-blank only
   * the entries of that form are returned (used by the designer change-log dialog to show the log
   * of the form currently being edited). Returns a JSON object string `{ "entries": [...], "total":
   * <all-matching-count>, "loaded": <entries-in-this-page>, "hasMore": <bool>, "offset":
   * <requested-offset>, "limit": <requested-limit>, "totals": { "tokensIn", "tokensOut",
   * "costByCurrency": { "<currency>": cost } } }`. Each entry has the shape `{ "id", "ts",
   * "formKey", "prompt", "intent", "modelId", "form": {...}, "workflow": [...] }`. [offset] pages
   * further back into older entries (infinite scroll): the response returns the [limit] newest
   * entries starting at [offset], while `total` is the OVERALL number of matching entries (used by
   * the caption so it shows the true inference count even when the current page is capped). The
   * token/cost `totals` are derived server-side over ALL matching entries (not just the current
   * page) from the summed input/output tokens per model × the configured price per 1,000,000 tokens
   * (grouped by currency), so the total cost does not depend on the requested page and stays stable
   * while paging.
   */
  fun loadLogs(
      emf: EntityManagerFactory?,
      formKey: String? = null,
      limit: Int = DEFAULT_LOG_LIMIT,
      offset: Int = 0,
      username: String? = null,
      /**
       * Whether the requesting user is allowed to sync the API-Documentation. Only those users get
       * the cross-form selector (`forms`), which lists every form that has a change log — including
       * forms that were deleted meanwhile.
       */
      isSyncUser: Boolean = false,
      /**
       * The live form list as returned by the assistant's `fetchAllForms` (`[{id,key,name,…}]`),
       * used to resolve the display names and the deleted state of the change-log forms. Ignored
       * unless [isSyncUser] is `true`.
       */
      allFormsJson: String? = null
  ): String {
    if (emf == null) return EMPTY_LOG_RESPONSE
    return try {
      val em = emf.createEntityManager()
      try {
        val filter = formKey?.trim()?.takeIf { it.isNotEmpty() }
        val hasFilter = filter != null
        // INSTALLATION-WIDE entries (form_key NULL) belong in every form's log: a local CodBi
        // element
        // is catalogue data that affects ALL forms, so filtering strictly by `l.formKey = :formKey`
        // hid every local-element commit — the reported "after the inference there is nothing in
        // the
        // change log".
        val scope = "l.formKey = :formKey OR l.formKey IS NULL"
        // Total number of matching entries — independent of the page, so the caption can show the
        // true inference count even when only a window of [limit] entries is loaded.
        val totalQuery =
            em.createQuery(
                if (hasFilter) {
                  "SELECT COUNT(l) FROM CodbiAiAssistantLog l WHERE $scope"
                } else {
                  "SELECT COUNT(l) FROM CodbiAiAssistantLog l"
                },
                // COUNT() returns the boxed java.lang.Long, so we must use the boxed type here;
                // Long::class.java would resolve to the primitive long.class and break the
                // TypedQuery.
                Long::class.javaObjectType)
        if (hasFilter) totalQuery.setParameter("formKey", filter)
        val totalCount = (totalQuery.singleResult as? Number)?.toLong() ?: 0L
        // Summed input/output tokens per model over ALL matching entries, used to derive the
        // total cost per currency — page-independent, so the totals never change while scrolling.
        val aggQuery =
            em.createQuery(
                if (hasFilter) {
                  "SELECT l.modelId, COALESCE(SUM(l.tokensIn), 0), COALESCE(SUM(l.tokensOut), 0) " +
                      "FROM CodbiAiAssistantLog l WHERE $scope GROUP BY l.modelId"
                } else {
                  "SELECT l.modelId, COALESCE(SUM(l.tokensIn), 0), COALESCE(SUM(l.tokensOut), 0) " +
                      "FROM CodbiAiAssistantLog l GROUP BY l.modelId"
                })
        if (hasFilter) aggQuery.setParameter("formKey", filter)
        @Suppress("UNCHECKED_CAST")
        val aggRows = (aggQuery.resultList as? List<*>) ?: emptyList<Any>()
        val tokensByModel = mutableMapOf<String, Pair<Long, Long>>()
        for (row in aggRows) {
          val cols = row as? Array<*> ?: continue
          val model = cols.getOrNull(0) as? String ?: ""
          val inTokens = (cols.getOrNull(1) as? Number)?.toLong() ?: 0L
          val outTokens = (cols.getOrNull(2) as? Number)?.toLong() ?: 0L
          tokensByModel[model] =
              (tokensByModel[model]?.first ?: 0L) + inTokens to
                  (tokensByModel[model]?.second ?: 0L) + outTokens
        }
        val jpql =
            if (hasFilter) {
              "SELECT l FROM CodbiAiAssistantLog l WHERE $scope ORDER BY l.id DESC"
            } else {
              "SELECT l FROM CodbiAiAssistantLog l ORDER BY l.id DESC"
            }
        val query = em.createQuery(jpql, CodbiAiAssistantLog::class.java)
        if (hasFilter) query.setParameter("formKey", filter)
        val safeLimit = limit.coerceIn(1, 500)
        val safeOffset = offset.coerceAtLeast(0)
        query.firstResult = safeOffset
        query.maxResults = safeLimit
        val rows = query.resultList as List<CodbiAiAssistantLog>
        val out = JsonArray()
        for (entry in rows) {
          val e = JsonObject()
          e.addProperty("id", entry.id?.toString() ?: "")
          e.addProperty("ts", entry.ts?.toString() ?: "")
          e.addProperty("formKey", entry.formKey ?: "")
          e.addProperty("prompt", entry.prompt ?: "")
          e.addProperty("intent", entry.intent ?: "")
          e.addProperty("modelId", entry.modelId ?: "")
          e.addProperty("tokens", entry.tokens ?: 0)
          e.addProperty("tokensIn", entry.tokensIn ?: 0)
          e.addProperty("tokensOut", entry.tokensOut ?: 0)
          e.addProperty("cost", entry.cost ?: 0)
          e.addProperty("currency", entry.currency ?: "")
          e.addProperty("username", entry.username ?: "")
          // Sensitive elements this entry actually used, recomputed from its stored FORM and
          // WORKFLOW changes against the current AI_Log_SensitiveElements configuration. The
          // configured list may hold CodBi elements, FORMCYCLE widgets (XTextField, ...) and
          // workflow node types (FC_EMAIL, FC_SQL_STATEMENT, ...). The frontend uses this to
          // auto-open the change log after a workflow-triggered reload (see
          // autoOpenIfRecentSensitive).
          runCatching {
                val used = LinkedHashSet<String>()
                entry.formChanges
                    ?.takeIf { it.isNotBlank() }
                    ?.let { text ->
                      val parsed = JsonParser.parseString(text)
                      if (parsed.isJsonObject) {
                        used.addAll(
                            usedSensitiveElements(
                                parsed.asJsonObject,
                                AiSystemConfigProvider.logSensitiveElementsFor(
                                    AiSystemConfigProvider.currentMandantId())))
                      }
                    }
                entry.workflowChanges
                    ?.takeIf { it.isNotBlank() }
                    ?.let { text ->
                      val parsed = JsonParser.parseString(text)
                      if (parsed.isJsonArray) {
                        used.addAll(
                            usedSensitiveWorkflowElements(
                                parsed.asJsonArray,
                                AiSystemConfigProvider.logSensitiveElementsFor(
                                    AiSystemConfigProvider.currentMandantId())))
                      }
                    }
                // HARDCODED review requirement: an entry of the intent
                // "codbi-local-element" DEFINED or CHANGED a local CodBi element — JavaScript that
                // runs in EVERY session of this installation. Such an entry is therefore ALWAYS
                // marked "to be checked" (the same red border + verification checkbox as a
                // configured sensitive element), INDEPENDENT of AI_Log_SensitiveElements and of
                // whether a name matches that configuration.
                if (entry.intent == LocalElementDrafts.INTENT) {
                  val elementName =
                      entry.formChanges
                          ?.takeIf { it.isNotBlank() }
                          ?.let { text ->
                            runCatching {
                                  val parsed = JsonParser.parseString(text)
                                  if (parsed.isJsonObject) {
                                    parsed.asJsonObject
                                        .get("localElement")
                                        ?.takeIf { it.isJsonObject }
                                        ?.asJsonObject
                                        ?.get("name")
                                        ?.takeIf { it.isJsonPrimitive }
                                        ?.asString
                                  } else null
                                }
                                .getOrNull()
                          }
                          ?.takeIf { it.isNotBlank() }
                  // A (legacy or malformed) entry without a readable name still has to be reviewed.
                  used.add(elementName ?: "CodBi local element")
                }
                used.sorted()
              }
              .getOrNull()
              ?.takeIf { it.isNotEmpty() }
              ?.let { used -> e.add("sensitiveUsed", gson.toJsonTree(used)) }
          // Hardcoded "must be reviewed" flag: the frontend renders every local-element entry as a
          // review item even when its name does not occur in AI_Log_SensitiveElements.
          if (entry.intent == LocalElementDrafts.INTENT) {
            e.addProperty("mustReview", true)
            // Whether this entry carries the COMPLETE payload (documentation entry + JavaScript),
            // so
            // the client may offer "restore into the API-doc" instead of a new inference. Entries
            // recorded before that payload existed stay restorable=false.
            val restorable =
                entry.formChanges
                    ?.takeIf { it.isNotBlank() }
                    ?.let { text ->
                      runCatching {
                            val parsed = JsonParser.parseString(text)
                            parsed.isJsonObject &&
                                parsed.asJsonObject
                                    .get("localElement")
                                    ?.takeIf { it.isJsonObject }
                                    ?.asJsonObject
                                    ?.get("restore")
                                    ?.isJsonObject == true
                          }
                          .getOrDefault(false)
                    } ?: false
            e.addProperty("apiDocRestorable", restorable)
          }
          // Destructive SQL statements blocked by the backend sanitizer in this entry's workflow
          // changes. The frontend uses this to auto-open the change log (with an error icon) after
          // a
          // workflow-triggered reload, exactly like sensitiveUsed does for sensitive elements.
          entry.workflowChanges
              ?.takeIf { it.isNotBlank() }
              ?.let { text ->
                runCatching {
                      val parsed = JsonParser.parseString(text)
                      if (parsed.isJsonArray) {
                        blockedSqlNodeLabels(parsed.asJsonArray)
                      } else {
                        emptyList()
                      }
                    }
                    .getOrNull()
              }
              ?.takeIf { it.isNotEmpty() }
              ?.let { used -> e.add("blockedSqlUsed", gson.toJsonTree(used)) }
          entry.formChanges
              ?.takeIf { it.isNotBlank() }
              ?.let { text ->
                try {
                  e.add("form", JsonParser.parseString(text))
                } catch (_: Exception) {
                  e.addProperty("form", text)
                }
              }
          entry.workflowChanges
              ?.takeIf { it.isNotBlank() }
              ?.let { text ->
                try {
                  e.add("workflow", JsonParser.parseString(text))
                } catch (_: Exception) {
                  e.addProperty("workflow", text)
                }
              }
          entry.clarification
              ?.takeIf { it.isNotBlank() }
              ?.let { text ->
                try {
                  e.add("clarification", JsonParser.parseString(text))
                } catch (_: Exception) {
                  e.addProperty("clarification", text)
                }
              }
          // Whether this entry can be re-applied to the CURRENT form WITHOUT an inference, and
          // which
          // elements the change-log tree may offer individually. The (potentially large) item JSON
          // itself stays in the database — the `applyLogEntry` action fetches it by entry id.
          entry.items
              ?.takeIf { it.isNotBlank() }
              ?.let { text ->
                runCatching { JsonParser.parseString(text).asJsonObject }
                    .getOrNull()
                    ?.let { obj ->
                      val names = JsonArray()
                      val form = obj.getAsJsonObject("form")
                      for (section in listOf("created", "changed")) {
                        form?.getAsJsonArray(section)?.forEach { el ->
                          val name =
                              el.takeIf { it.isJsonObject }
                                  ?.asJsonObject
                                  ?.get("item")
                                  ?.takeIf { it.isJsonObject }
                                  ?.asJsonObject
                                  ?.getAsJsonObject("properties")
                                  ?.get("name")
                                  ?.takeIf { it.isJsonPrimitive }
                                  ?.asString
                          if (!name.isNullOrBlank() && names.none { it.asString == name }) {
                            names.add(name)
                          }
                        }
                      }
                      // Container detection: an item is a CONTAINER when another logged item's
                      // recorded `parent` is its name. The tree adds the extra "element only"
                      // (without children) re-apply button for exactly these.
                      val parentNames = LinkedHashSet<String>()
                      for (section in listOf("created", "changed")) {
                        form?.getAsJsonArray(section)?.forEach { el ->
                          val parent =
                              el.takeIf { it.isJsonObject }
                                  ?.asJsonObject
                                  ?.get("parent")
                                  ?.takeIf { it.isJsonPrimitive }
                                  ?.asString
                          if (!parent.isNullOrBlank()) parentNames.add(parent)
                        }
                      }
                      val containerNames = JsonArray()
                      for (parent in parentNames) {
                        if (names.any { it.asString == parent }) containerNames.add(parent)
                      }
                      // The workflow paths this entry can re-create individually (each carries the
                      // full task spec in `items.workflow.nodes`). Only entries recorded with the
                      // richer payload have them; the tree offers the per-node button only for
                      // these
                      // names.
                      val workflowNames = JsonArray()
                      obj.getAsJsonObject("workflow")?.getAsJsonArray("nodes")?.forEach { el ->
                        val pwName =
                            el.takeIf { it.isJsonObject }
                                ?.asJsonObject
                                ?.get("name")
                                ?.takeIf { it.isJsonPrimitive }
                                ?.asString
                        if (!pwName.isNullOrBlank() &&
                            workflowNames.none { it.asString == pwName }) {
                          workflowNames.add(pwName)
                        }
                      }
                      e.addProperty("hasItems", true)
                      e.add("itemNames", names)
                      if (containerNames.size() > 0) e.add("containerItems", containerNames)
                      if (workflowNames.size() > 0) e.add("workflowItemNames", workflowNames)
                    }
              }
          entry.appliedFrom?.let { e.addProperty("appliedFrom", it) }
          // The AI's chat reply (only set for chat-only turns). Stored as JSON
          // {"text":"...","matomoStats":{...}} so the frontend can render the reply as Markdown
          // (and charts from the attached statistics) exactly like the chat reply buttons.
          entry.chatReply
              ?.takeIf { it.isNotBlank() }
              ?.let { text ->
                try {
                  val parsed = JsonParser.parseString(text)
                  if (parsed.isJsonObject) {
                    e.add("chatReply", parsed)
                  } else {
                    e.addProperty("chatReply", text)
                  }
                } catch (_: Exception) {
                  e.addProperty("chatReply", text)
                }
              }
          // Per-inference token usage of this run (one entry per AI call) so the change log can
          // show
          // WHERE the run's total input/output tokens and cost went (e.g. 2 clarification rounds +
          // pass-1 + pass-2 + a forced final pass) instead of only the run total.
          entry.trips
              ?.takeIf { it.isNotBlank() }
              ?.let { text ->
                try {
                  e.add("trips", JsonParser.parseString(text))
                } catch (_: Exception) {
                  e.addProperty("trips", text)
                }
              }
          out.add(e)
        }
        val totals = totalsFor(tokensByModel)
        val root = JsonObject()
        root.add("entries", out)
        // Pagination metadata: `total` is the OVERALL number of matching inferences (independent of
        // the page), so a caption can show the true inference count even when only a window of
        // [limit] entries is loaded. `loaded` is how many entries this page actually returned and
        // `hasMore` tells the frontend whether older entries still exist (infinite scroll).
        root.addProperty("total", totalCount)
        root.addProperty("loaded", out.size())
        root.addProperty("hasMore", safeOffset + out.size() < totalCount)
        root.addProperty("offset", safeOffset)
        root.addProperty("limit", safeLimit)
        root.add("totals", totals)
        // The change log has TWO views: the edited form's inferences and the API-DOC view (local
        // CodBi elements). The latter are INSTALLATION-WIDE rows (no form key) whose summary must
        // be
        // computed over their own scope — showing the form's token/cost totals there was reported
        // as
        // wrong. The second aggregate answers exactly that, page-independent like `totals`.
        root.add("totalsLocalElement", totalsFor(apiDocTokensByModel(em)))
        // The current set of configured sensitive elements (AI_Log_SensitiveElements). The frontend
        // uses this to mark every node that matches a sensitive element with an always-on red
        // border.
        // It is read fresh on every request so configuration changes take effect the next time the
        // change log is opened (the set is re-read from the plugin properties on
        // re-initialization).
        root.add(
            "sensitiveElements",
            gson.toJsonTree(
                AiSystemConfigProvider.logSensitiveElementsFor(AiSystemConfigProvider.currentMandantId())
                    .sorted()))
        // The sensitive-element dismiss checks made by the requesting user. The frontend uses them
        // to keep already-checked nodes unmarked for this user.
        root.add("sensitiveChecks", loadSensitiveChecks(em, out, username))
        // The requesting user's login name, so the frontend can attribute a freshly-ticked
        // sensitive
        // check to the right user immediately (without waiting for a reload).
        root.addProperty("currentUser", username ?: "")
        // Whether the requesting user may sync the API-Documentation. Only those users get the
        // cross-form selector below; everybody else keeps seeing exactly the requested form's log.
        root.addProperty("isSyncUser", isSyncUser)
        if (isSyncUser) {
          // Every form that has a change log — incl. forms that were deleted meanwhile (flagged
          // `deleted`). The requested/current form is always included and listed first.
          root.add("forms", loadLogFormList(em, allFormsJson, filter))
        }
        gson.toJson(root)
      } finally {
        em.close()
      }
    } catch (e: Exception) {
      logger.warn("[AiAssistantLog] Failed to load inference log: {}", e.message)
      EMPTY_LOG_RESPONSE
    }
  }

  /**
   * Resolves the probable **causing user** of a save-backup that FORMCYCLE wrote under its SYSTEM
   * context (recorded as `[System]` in `file_form_version_bak`). The form backup itself carries no
   * user ID — only the UserContext name — so the likely culprit is found by correlating timestamps
   * against the AI change log `codbi_ai_assistant_log`: the entry for the same form whose inference
   * ended just BEFORE the backup was created (the AI returns the new form state, then the frontend
   * saves it).
   *
   * Used by [FormHistoryReport] so a `[System]` author can be shown as `[System(USER)]` — naming
   * the probable editor instead of an opaque marker — in both the answer text and the graphic.
   *
   * @param emf The CodBi `EntityManagerFactory`, or `null` if the DB is not ready.
   * @param formKey The technical key of the form. `null`/blank entries are ignored
   *   (installation-wide log rows have no form key and cannot be tied to a form save).
   * @param around The backup's creation timestamp (ISO): the nearest AI inference to this instant
   *   is returned, preferring the most recent one that ended at or before it.
   * @return The `username` of the probable causing user, or `null` when no entry in the window
   *   matches.
   */
  fun resolveSystemAuthor(emf: EntityManagerFactory?, formKey: String?, around: String?): String? {
    val key = formKey?.trim()?.takeIf { it.isNotEmpty() } ?: return null
    val aroundText = around?.trim()?.takeIf { it.isNotEmpty() } ?: return null
    if (emf == null) return null
    val em = emf.createEntityManager()
    return try {
      // The AI finishes the inference and only afterwards the frontend PERSISTS the returned form
      // state, which triggers the SYSTEM save. So the backup timestamp lies at or a little AFTER
      // the
      // log row's ts. Look for the NEWEST entry at or before the backup instant; if a save uses a
      // context bigger than this, fall back to the closest entry within a 24h window.
      val query =
          em.createQuery(
              "SELECT l.username FROM CodbiAiAssistantLog l " +
                  "WHERE l.formKey = :formKey AND l.ts <= :around " +
                  "ORDER BY l.ts DESC",
              String::class.java)
      query.setParameter("formKey", key)
      query.setParameter("around", parseAround(aroundText))
      query.maxResults = 1
      query.resultList.firstOrNull()?.takeIf { it.isNotBlank() }
    } catch (e: Exception) {
      logger.warn("[AiAssistantLog] Failed to resolve SYSTEM author for {}: {}", key, e.message)
      null
    } finally {
      runCatching { em.close() }
    }
  }

  /** Parses an ISO timestamp into a type JPA can bind for `ts` (java.sql.Timestamp). */
  private fun parseAround(iso: String): Timestamp {
    // The backup's `createdAt` arrives as ISO_INSTANT (e.g. "2024-01-15T10:30:00Z"); the log's `ts`
    // is a java.sql.Timestamp. Normalise UTC instants to java.sql.Timestamp for the JPQL compare.
    try {
      val instant =
          java.time.Instant.parse(iso.trim().takeIf { it.endsWith("Z") } ?: iso.replace(" ", "T"))
      return Timestamp.from(instant)
    } catch (_: Exception) {
      return try {
        Timestamp.valueOf(iso.trim().replace("T", " "))
      } catch (_: Exception) {
        // Last resort: build a far-future stamp so the query returns a candidate window anyway.
        Timestamp.valueOf("2030-01-01 00:00:00")
      }
    }
  }

  /** The change-log intent of a local CodBi element inference (see `LocalElementDrafts.INTENT`). */
  private const val API_DOC_INTENT = "codbi-local-element"

  /**
   * `{ tokensIn, tokensOut, costByCurrency }` for the given per-model token sums.
   *
   * The cost is derived from summed tokens per model × the configured price per 1M (never from
   * per-entry cost sums). Entries whose model has no configured price contribute no cost.
   */
  private fun totalsFor(tokensByModel: Map<String, Pair<Long, Long>>): JsonObject {
    var tokensIn = 0L
    var tokensOut = 0L
    val costByCurrency = linkedMapOf<String, Double>()
    val standard = Standard.instance
    for ((model, tokens) in tokensByModel) {
      tokensIn += tokens.first
      tokensOut += tokens.second
      val price = standard?.priceForModel(model) ?: continue
      val cost = price.costFor(tokens.first, tokens.second) ?: continue
      val currency = price.currency ?: continue
      costByCurrency[currency] = (costByCurrency[currency] ?: 0.0) + cost
    }
    val totals = JsonObject()
    totals.addProperty("tokensIn", tokensIn)
    totals.addProperty("tokensOut", tokensOut)
    val costObj = JsonObject()
    for ((currency, cost) in costByCurrency) {
      costObj.addProperty(currency, cost)
    }
    totals.add("costByCurrency", costObj)
    return totals
  }

  /**
   * Per-model token sums of the **API-DOC** view: every inference that defined or changed a local
   * CodBi element (`intent = "codbi-local-element"`).
   *
   * Those rows are INSTALLATION-WIDE (they carry no form key) and the change log shows them in
   * their own view, so that view must summarise exactly them — showing the edited form's totals
   * there was reported as wrong. Page-independent, like the form totals.
   */
  private fun apiDocTokensByModel(em: EntityManager): Map<String, Pair<Long, Long>> {
    val sums = linkedMapOf<String, Pair<Long, Long>>()
    runCatching {
          val query =
              em.createQuery(
                  "SELECT l.modelId, COALESCE(SUM(l.tokensIn), 0), COALESCE(SUM(l.tokensOut), 0) " +
                      "FROM CodbiAiAssistantLog l WHERE l.intent = :intent GROUP BY l.modelId")
          query.setParameter("intent", API_DOC_INTENT)
          @Suppress("UNCHECKED_CAST") val rows = query.resultList as? List<*> ?: emptyList<Any>()
          for (row in rows) {
            val cols = row as? Array<*> ?: continue
            val model = cols.getOrNull(0) as? String ?: ""
            val inTokens = (cols.getOrNull(1) as? Number)?.toLong() ?: 0L
            val outTokens = (cols.getOrNull(2) as? Number)?.toLong() ?: 0L
            val known = sums[model]
            sums[model] = (known?.first ?: 0L) + inTokens to (known?.second ?: 0L) + outTokens
          }
        }
        .onFailure {
          logger.warn(
              "[AiAssistantLog] Failed to aggregate the API-doc token totals: {}", it.message)
        }
    return sums
  }

  /**
   * Builds the list of forms that have at least one change-log entry — the options of the change
   * log's cross-form selector, which is only offered to users allowed to sync.
   *
   * Every distinct `formKey` in `codbi_ai_assistant_log` is listed. The key is resolved to the
   * form's display TITLE via the live form list [allFormsJson] (the assistant's `fetchAllForms`). A
   * key that no longer resolves to an existing form is flagged `deleted = true`, so the change log
   * of a form that was removed meanwhile stays reachable. Legacy name-based keys are matched
   * against the live forms' titles as a fallback.
   *
   * [currentFormKey] (the form the designer currently edits / the log was requested for) is always
   * included and sorted first; the remaining forms follow alphabetically, existing forms before
   * deleted ones.
   */
  private fun loadLogFormList(
      em: EntityManager,
      allFormsJson: String?,
      currentFormKey: String?
  ): JsonArray {
    // Live forms: key → title, plus lower-cased title → key for legacy name-based form keys.
    val liveByKey = LinkedHashMap<String, String>()
    val liveByName = HashMap<String, String>()
    runCatching {
          val parsed = allFormsJson?.takeIf { it.isNotBlank() }?.let { JsonParser.parseString(it) }
          val forms = parsed?.takeIf { it.isJsonArray }?.asJsonArray ?: return@runCatching
          for (el in forms) {
            val obj = el.takeIf { it.isJsonObject }?.asJsonObject ?: continue
            val key = obj.get("key")?.takeIf { it.isJsonPrimitive }?.asString?.trim().orEmpty()
            val name = obj.get("name")?.takeIf { it.isJsonPrimitive }?.asString?.trim().orEmpty()
            if (key.isNotEmpty()) {
              liveByKey[key] = name.ifEmpty { key }
              if (name.isNotEmpty()) liveByName[name.lowercase()] = key
            }
          }
        }
        .onFailure { logger.debug("[AiAssistantLog] Could not parse form list: {}", it.message) }

    // The distinct form keys present in the log table.
    val keys = LinkedHashSet<String>()
    runCatching {
          val jpql =
              "SELECT DISTINCT l.formKey FROM CodbiAiAssistantLog l WHERE l.formKey IS NOT NULL"
          @Suppress("UNCHECKED_CAST") val rows = em.createQuery(jpql).resultList as List<Any?>
          rows.mapNotNullTo(keys) { (it as? String)?.trim()?.takeIf { k -> k.isNotEmpty() } }
        }
        .onFailure {
          logger.warn("[AiAssistantLog] Failed to list change-log forms: {}", it.message)
        }

    // Always offer the form currently being edited, even before it has any log entry.
    val normalizedCurrent = currentFormKey?.trim()?.takeIf { it.isNotEmpty() }
    normalizedCurrent?.let { keys.add(it) }

    // When the live form list could not be loaded, do NOT flag everything as deleted — the deleted
    // state is only trustworthy when the actual form list is available.
    val haveLiveForms = liveByKey.isNotEmpty()
    val options =
        keys.map { key ->
          val liveKey = if (liveByKey.containsKey(key)) key else liveByName[key.lowercase()]
          LogFormOption(
              key = key,
              name = liveKey?.let { liveByKey[it] } ?: key,
              deleted = haveLiveForms && liveKey == null,
              current = key == normalizedCurrent)
        }

    val sorted =
        options.sortedWith(
            compareBy<LogFormOption>(
                { if (it.current) 0 else 1 },
                { if (it.deleted) 1 else 0 },
                { it.name.lowercase() }))

    val arr = JsonArray()
    for (option in sorted) {
      val obj = JsonObject()
      obj.addProperty("key", option.key)
      obj.addProperty("name", option.name)
      obj.addProperty("deleted", option.deleted)
      obj.addProperty("current", option.current)
      arr.add(obj)
    }
    return arr
  }

  /**
   * Loads the recent change-log entries of the given form (across ALL users) as a compact JSON
   * array for AI context injection. Used only when the AI explicitly asks for the change history
   * because the user's request refers to earlier work (e.g. "apply the same as last week").
   */
  fun loadChangeHistoryForAi(
      emf: EntityManagerFactory?,
      formKey: String?,
      limit: Int = 20
  ): String? {
    // Only the entries of the current form are loaded. The frontend always resolves a non-empty
    // form key (from XFC_METADATA.currentProject.id), so a blank key means "no form context" and
    // the history is intentionally not returned (never fall back to other forms' entries).
    if (emf == null || formKey.isNullOrBlank()) return null
    return try {
      val em = emf.createEntityManager()
      try {
        val q =
            em.createQuery(
                "SELECT l FROM CodbiAiAssistantLog l WHERE l.formKey = :formKey ORDER BY l.id DESC",
                CodbiAiAssistantLog::class.java)
        q.setParameter("formKey", formKey.trim())
        q.maxResults = limit.coerceIn(1, 100)
        val rows = q.resultList as List<CodbiAiAssistantLog>
        if (rows.isEmpty()) return null
        // Deliver the change log as JSON — the AI interprets it itself, guided by a schema
        // description that is injected alongside it
        // (ts/username/prompt/form/workflow/clarification).
        val arr = JsonArray()
        for (entry in rows) {
          val o = JsonObject()
          o.addProperty("ts", entry.ts?.toString() ?: "")
          o.addProperty("username", entry.username ?: "")
          o.addProperty("intent", entry.intent ?: "")
          o.addProperty("modelId", entry.modelId ?: "")
          o.addProperty("prompt", (entry.prompt ?: "").take(2000))
          entry.formChanges
              ?.takeIf { it.isNotBlank() }
              ?.let { text ->
                try {
                  o.add("form", JsonParser.parseString(text))
                } catch (_: Exception) {
                  o.addProperty("form", text.take(800))
                }
              }
          entry.workflowChanges
              ?.takeIf { it.isNotBlank() }
              ?.let { text ->
                try {
                  o.add("workflow", JsonParser.parseString(text))
                } catch (_: Exception) {
                  o.addProperty("workflow", text.take(800))
                }
              }
          entry.clarification
              ?.takeIf { it.isNotBlank() }
              ?.let { text ->
                try {
                  o.add("clarification", JsonParser.parseString(text))
                } catch (_: Exception) {
                  o.addProperty("clarification", text.take(400))
                }
              }
          entry.chatReply
              ?.takeIf { it.isNotBlank() }
              ?.let { text ->
                try {
                  o.add("chatReply", JsonParser.parseString(text))
                } catch (_: Exception) {
                  o.addProperty("chatReply", text.take(400))
                }
              }
          arr.add(o)
        }
        gson.toJson(arr)
      } finally {
        em.close()
      }
    } catch (e: Exception) {
      logger.warn("[AiAssistantLog] Failed to load change history for AI: {}", e.message)
      null
    }
  }

  /**
   * Best-effort extraction of the form's technical name/key from a form persist JSON. Checks the
   * `metadata` object first (Formcycle stores the form identity there), then a few root-level
   * candidates. Returns `null` when nothing is found or the JSON cannot be parsed.
   */
  fun extractFormKey(persistJson: String?): String? {
    if (persistJson.isNullOrBlank()) return null
    return try {
      val root = JsonParser.parseString(persistJson).asJsonObject
      val candidates = mutableListOf<String>()
      // Guard against a non-object "metadata" value (some AI-emitted persist JSONs write it as a
      // plain string/primitive, which would make getAsJsonObject throw a ClassCastException).
      val meta = root.get("metadata")?.takeIf { it.isJsonObject }?.asJsonObject
      if (meta != null) {
        for (key in listOf("name", "key", "formKey", "technicalName")) {
          meta
              .get(key)
              ?.takeIf { it.isJsonPrimitive }
              ?.asString
              ?.takeIf { it.isNotBlank() }
              ?.let { candidates.add(it) }
        }
      }
      for (key in listOf("name", "key", "formKey")) {
        root
            .get(key)
            ?.takeIf { it.isJsonPrimitive }
            ?.asString
            ?.takeIf { it.isNotBlank() }
            ?.let { candidates.add(it) }
      }
      candidates.firstOrNull()?.take(200)
    } catch (e: Exception) {
      logger.warn("[AiAssistantLog] Failed to extract form key: {}", e.message)
      null
    }
  }

  // endregion Read

  // region Form diff

  /**
   * Computes a structured description of the changes between [beforeJson] (the persist JSON the
   * frontend sent before the AI ran) and [afterJson] (the modified form JSON returned by the AI).
   *
   * Result shape:
   * ```
   * {
   *   "widgetsCreated": [ { "name": "...", "className": "XTextField" } ],
   *   "widgetsRemoved": [ ... ],
   *   "classesSet": [ { "widget": "...", "className": "...", "classes": ["CodBi_..."] } ],
   *   "attributesSet": [
   *     {
   *       "widget": "...",
   *       "className": "...",
   *       "attributes": [
   *         { "name": "label", "value": "...", "kind": "attr", "codbi": false },
   *         { "name": "data-cb-func", "value": "HTML.CSS", "kind": "func", "codbi": true,
   *           "params": [ { "name": "data-cb-color", "value": "red", "kind": "param", "codbi": true } ] }
   *       ]
   *     }
   *   ]
   * }
   * ```
   */
  fun computeFormChanges(beforeJson: String, afterJson: String): JsonObject {
    val result = JsonObject()
    val widgetsCreated = JsonArray()
    val widgetsRemoved = JsonArray()
    val classesSet = JsonArray()
    val attributesSet = JsonArray()
    try {
      val before = JsonParser.parseString(beforeJson).asJsonObject
      val after = JsonParser.parseString(afterJson).asJsonObject
      val beforeWidgets = collectWidgets(before)
      val afterWidgets = collectWidgets(after)

      val beforeNames = beforeWidgets.keys
      val afterNames = afterWidgets.keys

      for (name in afterNames - beforeNames) {
        afterWidgets[name]?.let { widgetsCreated.add(widgetSummary(it)) }
      }
      for (name in beforeNames - afterNames) {
        beforeWidgets[name]?.let { widgetsRemoved.add(widgetSummary(it)) }
      }
      for (name in afterNames.intersect(beforeNames)) {
        val afterItem = afterWidgets[name] ?: continue
        val beforeItem = beforeWidgets[name] ?: continue
        val afterProps = propsOf(afterItem)
        val beforeProps = propsOf(beforeItem)

        val addedClasses = cssClassesOf(afterProps) - cssClassesOf(beforeProps)
        if (addedClasses.isNotEmpty()) {
          val entry = JsonObject()
          entry.addProperty("widget", name)
          entry.addProperty("className", classNameOf(afterItem))
          entry.add("classes", gson.toJsonTree(addedClasses.sorted()))
          classesSet.add(entry)
        }

        val changedKeys = mutableListOf<String>()
        for ((key, value) in afterProps.entrySet()) {
          if (key.lowercase() in SKIP_ATTRS) continue
          val beforeValue = beforeProps.get(key)
          if (beforeValue == null || beforeValue != value) {
            changedKeys.add(key)
          }
        }
        if (changedKeys.isNotEmpty()) {
          val entry = JsonObject()
          entry.addProperty("widget", name)
          entry.addProperty("className", classNameOf(afterItem))
          entry.add("attributes", buildAttributes(changedKeys, afterProps))
          attributesSet.add(entry)
        }
      }

      val base = after.get("base")?.takeIf { it.isJsonObject }?.asJsonObject
      // Newly created widgets also contribute their classes and attributes so the log is complete.
      for (name in afterNames - beforeNames) {
        val afterItem = afterWidgets[name] ?: continue
        val afterProps = propsOf(afterItem)
        val className = classNameOf(afterItem)
        val allClasses = cssClassesOf(afterProps)
        if (allClasses.isNotEmpty()) {
          val entry = JsonObject()
          entry.addProperty("widget", name)
          entry.addProperty("className", className)
          entry.add("classes", gson.toJsonTree(allClasses.sorted()))
          classesSet.add(entry)
        }
        // Only report the attributes the AI actually set: compare every property against the
        // widget class's base template defaults, so Formcycle's automatic defaults (maxwidth,
        // computedwidth, viewstatus, ...) are not shown as if the AI had set them.
        val baseTemplate = base?.get(className)?.takeIf { it.isJsonObject }?.asJsonObject
        val baseProps = baseTemplate?.get("properties")?.takeIf { it.isJsonObject }?.asJsonObject
        val aiSetKeys =
            afterProps
                .entrySet()
                .map { it.key }
                .filter { key ->
                  if (key.lowercase() in SKIP_ATTRS) return@filter false
                  val baseVal = baseProps?.get(key)
                  baseVal == null || baseVal != afterProps.get(key)
                }
        if (aiSetKeys.isNotEmpty()) {
          val entry = JsonObject()
          entry.addProperty("widget", name)
          entry.addProperty("className", className)
          entry.add("attributes", buildAttributes(aiSetKeys, afterProps))
          attributesSet.add(entry)
        }
      }
    } catch (e: Exception) {
      logger.warn("[AiAssistantLog] Failed to compute form changes: {}", e.message)
    }
    result.add("widgetsCreated", widgetsCreated)
    result.add("widgetsRemoved", widgetsRemoved)
    result.add("classesSet", classesSet)
    result.add("attributesSet", attributesSet)
    result.add("variablesSet", computeVariablesDiff(beforeJson, afterJson))
    return result
  }

  // region Apply-from-log

  /** One item's location inside a form: its JSON plus the container name and index it sits at. */
  private data class ItemLocation(val item: JsonObject, val parent: String?, val index: Int)

  /**
   * Builds the `items` payload stored with every change-log entry: the FULL resolved items a run
   * CREATED or CHANGED (each with the container it lives in) plus the items it REMOVED, so the
   * change log can re-apply them to the CURRENT form later **without another inference**.
   *
   * [computeFormChanges] cannot serve that purpose — it keeps only names and the changed attribute
   * values, which is not enough to rebuild an element. Returns `null` when the run changed no
   * element (there is then nothing to re-apply and the column stays empty).
   *
   * ```json
   * { "form": { "created": [ { "item": { … }, "parent": "fdPersonalData", "index": 3 } ],
   *             "changed": [ … ], "removed": [ … ] } }
   * ```
   */
  fun computeAppliedItems(beforeJson: String, afterJson: String): JsonObject? {
    return try {
      val before = collectItemLocations(JsonParser.parseString(beforeJson).asJsonObject)
      val after = collectItemLocations(JsonParser.parseString(afterJson).asJsonObject)
      val created = JsonArray()
      val changed = JsonArray()
      for ((name, loc) in after) {
        val prev = before[name]
        if (prev == null) {
          // CREATED: stored WITHOUT its nested `elements` — its children are new as well and are
          // stored as their own entries, so keeping them here would double the payload AND make a
          // re-apply insert them a second time (the container already carries them).
          created.add(locationJson(loc, stripChildren = true))
        } else if (ownStateOf(prev.item) != ownStateOf(loc.item)) {
          // CHANGED: compared WITHOUT `elements`, so a page/container does not count as changed
          // just
          // because a child was added or removed (that child carries the change itself). Such an
          // item
          // keeps its nested children — its own change must travel with them.
          changed.add(locationJson(loc, stripChildren = false))
        }
      }
      val removed = JsonArray()
      for ((name, loc) in before) {
        // REMOVED: the children are gone as well and are stored individually, so no subtree is
        // needed.
        if (!after.containsKey(name)) removed.add(locationJson(loc, stripChildren = true))
      }
      if (created.size() == 0 && changed.size() == 0 && removed.size() == 0) return null
      val form = JsonObject()
      form.add("created", created)
      form.add("changed", changed)
      form.add("removed", removed)
      val out = JsonObject()
      out.add("form", form)
      out
    } catch (e: Exception) {
      logger.warn("[AiAssistantLog] Failed to compute applied items: {}", e.message)
      null
    }
  }

  /**
   * Builds the WORKFLOW half of the `items` payload stored with a change-log entry: one restorable
   * workflow node per created workflow PATH (task), each carrying the FULL [WorkflowTaskSpec] the
   * AI generated, so the change log can re-create that path later **without another inference**.
   *
   * The specs are attached to the node-log paths by `AICodBiAssistant.runWorkflowCreation` under
   * the private key `_spec` (they are not part of the change DESCRIPTION — the description holds
   * only labels). This method EXTRACTS them into the payload shape `{ "workflow": { "nodes":
   * [ { "name": "<task name>", "spec": {…} } ] } }` and, in the same pass, REMOVES the private
   * `_spec` from every path so it is neither stored in `workflow_changes` (which is returned to the
   * client and used for the tree) nor duplicated.
   *
   * Remove/replace operations carry no `_spec` and are therefore not re-appliable (there is no
   * element to "re-generate"). Returns `null` when no path carries a spec.
   */
  fun computeAppliedWorkflowItems(nodeLog: JsonArray?): JsonObject? {
    if (nodeLog == null) return null
    return try {
      val nodes = JsonArray()
      for (el in nodeLog) {
        val path = el.takeIf { it.isJsonObject }?.asJsonObject ?: continue
        val spec = path.get("_spec")?.takeIf { it.isJsonObject } ?: continue
        val name =
            path.get("name")?.takeIf { it.isJsonPrimitive }?.asString?.takeIf { it.isNotBlank() }
                ?: continue
        val o = JsonObject()
        o.addProperty("name", name)
        o.add("spec", spec)
        nodes.add(o)
      }
      // The private `_spec` is an internal re-apply payload only — strip it from every path (also
      // when no spec was found) so `workflow_changes` stays the lean change DESCRIPTION.
      for (el in nodeLog) {
        el.takeIf { it.isJsonObject }?.asJsonObject?.remove("_spec")
      }
      if (nodes.size() == 0) return null
      val workflow = JsonObject()
      workflow.add("nodes", nodes)
      val out = JsonObject()
      out.add("workflow", workflow)
      out
    } catch (e: Exception) {
      logger.warn("[AiAssistantLog] Failed to compute applied workflow items: {}", e.message)
      null
    }
  }

  /**
   * Combines the FORM half ([computeAppliedItems]) and the WORKFLOW half
   * ([computeAppliedWorkflowItems]) into the single `items` payload stored with a change-log entry.
   * Either half may be missing (a form-only or workflow-only run); returns `null` when both are.
   */
  fun mergeAppliedItems(form: JsonObject?, workflow: JsonObject?): JsonObject? {
    if (form == null && workflow == null) return null
    val out = JsonObject()
    form?.getAsJsonObject("form")?.let { out.add("form", it) }
    workflow?.getAsJsonObject("workflow")?.let { out.add("workflow", it) }
    return out
  }

  /**
   * The `workflowVersionId` of a change-log entry, or `null` when the row does not exist / belongs
   * to another form. Needed to re-apply a logged WORKFLOW path without an inference (the node/task
   * API works on the workflow version).
   */
  fun loadEntryWorkflowVersionId(
      emf: EntityManagerFactory?,
      entryId: Long,
      formKey: String?
  ): Long? {
    val em = emf?.createEntityManager() ?: return null
    try {
      val row = em.find(CodbiAiAssistantLog::class.java, entryId) ?: return null
      if (!formKey.isNullOrBlank() && !row.formKey.isNullOrBlank() && row.formKey != formKey) {
        return null
      }
      return row.workflowVersionId
    } catch (e: Exception) {
      logger.warn("[AiAssistantLog] Failed to load entry workflow version: {}", e.message)
      return null
    } finally {
      em.close()
    }
  }

  /**
   * `{ "item": …item…, "parent": "<container name>"|null, "index": n }` — see [ItemLocation].
   * [stripChildren] drops the child references (see the callers for when that is correct).
   */
  private fun locationJson(loc: ItemLocation, stripChildren: Boolean): JsonObject {
    val o = JsonObject()
    val item = loc.item.deepCopy()
    if (stripChildren) stripChildrenRefs(item)
    o.add("item", item)
    if (loc.parent != null) o.addProperty("parent", loc.parent)
    o.addProperty("index", loc.index)
    return o
  }

  /**
   * Removes a container's child references from [item] — both persist shapes: the canonical
   * `properties.elements` NAME list (the flat shape the designer stores) and the nested item-level
   * `elements` array (the AI's intermediate shape). Used for CREATED / REMOVED items: their
   * children are stored as their own entries, so carrying the references here would let a re-apply
   * insert a stale reference to a child that is (or is not) restored separately.
   */
  private fun stripChildrenRefs(item: JsonObject) {
    item.remove("elements")
    item.getAsJsonObject("properties")?.remove("elements")
  }

  /**
   * The item's OWN state — everything except its child references (see [stripChildrenRefs]). Used
   * to decide whether an item itself changed: a container/page must not look changed merely because
   * one of its children was added, removed or reordered (its child list naturally differs then).
   */
  private fun ownStateOf(item: JsonObject): JsonObject {
    val copy = item.deepCopy()
    stripChildrenRefs(copy)
    return copy
  }

  /**
   * Walks a form root and maps every element NAME to its JSON plus the container it sits in (first
   * occurrence wins — names are unique in a form). Used to diff two form states.
   *
   * BOTH persist shapes are handled, because Formcycle's designer accepts both:
   * - NESTED — a container's `properties.elements` holds the child OBJECTS (recursed into below);
   * - FLAT — the shape the assistant emits ([AICodBiAssistant]'s `reorderItemsByTreeOrder`): every
   *   element lives in the root `items` array and a container references its children by NAME in
   *   `properties.elements`. The second pass below resolves those name references, so a recorded
   *   item knows its container (and its position inside it). Without it every item would look
   *   parent-less and a re-apply would splice the object into a name list — invisible in the
   *   designer.
   */
  private fun collectItemLocations(root: JsonObject): LinkedHashMap<String, ItemLocation> {
    val out = LinkedHashMap<String, ItemLocation>()
    val items = root.getAsJsonArray("items") ?: return out
    fun nameOf(obj: JsonObject): String? =
        obj.getAsJsonObject("properties")
            ?.get("name")
            ?.takeIf { it.isJsonPrimitive }
            ?.asString
            ?.takeIf { it.isNotBlank() }
    fun walk(list: JsonArray, parent: String?) {
      var index = 0
      for (el in list) {
        val obj = el.takeIf { it.isJsonObject }?.asJsonObject
        if (obj != null) {
          val name = nameOf(obj)
          if (name != null && !out.containsKey(name)) out[name] = ItemLocation(obj, parent, index)
          obj.getAsJsonArray("elements")?.let { walk(it, name) }
        }
        index++
      }
    }
    walk(items, null)
    // FLAT shape: resolve the name references (a top-level item found above has parent == null).
    val roots = items.mapNotNull { it.takeIf { it.isJsonObject }?.asJsonObject }
    val byName = LinkedHashMap<String, JsonObject>()
    for (obj in roots) nameOf(obj)?.let { byName.putIfAbsent(it, obj) }
    for (obj in roots) {
      val container = nameOf(obj) ?: continue
      val elements = obj.getAsJsonObject("properties")?.getAsJsonArray("elements") ?: continue
      var index = 0
      for (el in elements) {
        val child = el.takeIf { it.isJsonPrimitive }?.asString?.takeIf { it.isNotBlank() }
        if (child != null) {
          val childItem = byName[child]
          if (childItem != null && out[child]?.parent == null) {
            out[child] = ItemLocation(childItem, container, index)
          }
        }
        index++
      }
    }
    return out
  }

  /**
   * Loads the items a change-log entry can restore — the stored `items` payload when present, else
   * the items RECONSTRUCTED from the entry's change description ([reconstructItems]) so "repeat
   * onto form" works WITHOUT any inference for entries recorded before the column existed too.
   *
   * [formKey], when given, must match the entry's form — a restore is only ever offered for the
   * form the log panel is showing. Returns `null` for an unknown entry or one that changed no
   * element.
   */
  /**
   * Loads the stored `formChanges` JSON of one log entry, or `null` when the entry does not exist
   * or carries no change description.
   *
   * Used by the **restore into the local API-doc** action: it writes the RECORDED payload back into
   * `codbi_local_apidoc` instead of re-running an inference, so nothing is recomputed and no
   * manager synchronisation is needed.
   */
  fun loadFormChanges(emf: EntityManagerFactory?, entryId: Long): JsonObject? {
    val em = emf?.createEntityManager() ?: return null
    return try {
      val row = em.find(CodbiAiAssistantLog::class.java, entryId) ?: return null
      val raw = row.formChanges?.takeIf { it.isNotBlank() } ?: return null
      runCatching { JsonParser.parseString(raw) }
          .getOrNull()
          ?.takeIf { it.isJsonObject }
          ?.asJsonObject
    } catch (e: Exception) {
      LoggerFactory.getLogger(AiAssistantLog::class.java)
          .warn("[AiAssistantLog] Could not read the change log entry {}: {}", entryId, e.message)
      null
    } finally {
      try {
        em.close()
      } catch (_: Exception) {}
    }
  }

  fun loadEntryItems(emf: EntityManagerFactory?, entryId: Long, formKey: String?): JsonObject? {
    val em = emf?.createEntityManager() ?: return null
    try {
      val row = em.find(CodbiAiAssistantLog::class.java, entryId) ?: return null
      if (!formKey.isNullOrBlank() && !row.formKey.isNullOrBlank() && row.formKey != formKey) {
        return null
      }
      row.items
          ?.takeIf { it.isNotBlank() }
          ?.let { text ->
            val parsed = JsonParser.parseString(text)
            if (parsed.isJsonObject) return parsed.asJsonObject
          }
      val changes =
          row.formChanges
              ?.takeIf { it.isNotBlank() }
              ?.let { text ->
                runCatching { JsonParser.parseString(text) }
                    .getOrNull()
                    ?.takeIf { it.isJsonObject }
                    ?.asJsonObject
              }
      return reconstructItems(changes)
    } catch (e: Exception) {
      logger.warn("[AiAssistantLog] Failed to load entry items: {}", e.message)
      return null
    } finally {
      em.close()
    }
  }

  /**
   * Reconstructs restorable items from a change DESCRIPTION (`form_changes`) — the only element
   * data an entry recorded before the `items` column carries.
   *
   * `attributesSet` holds every property the AI actually SET on the element (name + value + kind)
   * and `classesSet` its standard-class CSS classes, so the element is rebuildable from
   * `className` + `name` + those properties. Only what the AI did NOT set (Formcycle defaults) and
   * the nesting (the caller falls back to the last page) are unknown.
   *
   * Returns the [computeAppliedItems] shape with each entry marked `"reconstructed":true`, or
   * `null` when the description holds no element at all (pure chat / variables-only entries).
   */
  fun reconstructItems(formChanges: JsonObject?): JsonObject? {
    if (formChanges == null) return null
    return try {
      // widget -> className, for the widgets this entry CREATED.
      val created = linkedMapOf<String, String>()
      formChanges.getAsJsonArray("widgetsCreated")?.forEach { el ->
        val o = el.takeIf { it.isJsonObject }?.asJsonObject ?: return@forEach
        val n = o.get("name")?.takeIf { it.isJsonPrimitive }?.asString?.takeIf { it.isNotBlank() }
        if (n != null) {
          created[n] = o.get("className")?.takeIf { it.isJsonPrimitive }?.asString ?: ""
        }
      }
      // widget -> the AI-set property entries ({name, value, kind, codbi[, params]}) and classes.
      val attrs = linkedMapOf<String, MutableList<JsonObject>>()
      val classes = linkedMapOf<String, MutableList<String>>()
      // widget -> className (both sets carry it; `widgetsCreated` is not the only source).
      val classNames = linkedMapOf<String, String>()
      val order = ArrayList<String>()
      fun track(widget: String) {
        if (!order.contains(widget)) order.add(widget)
      }
      formChanges.getAsJsonArray("attributesSet")?.forEach { el ->
        val o = el.takeIf { it.isJsonObject }?.asJsonObject ?: return@forEach
        val w =
            o.get("widget")?.takeIf { it.isJsonPrimitive }?.asString?.takeIf { it.isNotBlank() }
                ?: return@forEach
        track(w)
        o.get("className")
            ?.takeIf { it.isJsonPrimitive }
            ?.asString
            ?.takeIf { it.isNotBlank() }
            ?.let { classNames[w] = it }
        o.getAsJsonArray("attributes")?.forEach { a ->
          a.takeIf { it.isJsonObject }
              ?.asJsonObject
              ?.let { attrs.getOrPut(w) { mutableListOf() }.add(it) }
        }
      }
      formChanges.getAsJsonArray("classesSet")?.forEach { el ->
        val o = el.takeIf { it.isJsonObject }?.asJsonObject ?: return@forEach
        val w =
            o.get("widget")?.takeIf { it.isJsonPrimitive }?.asString?.takeIf { it.isNotBlank() }
                ?: return@forEach
        track(w)
        o.get("className")
            ?.takeIf { it.isJsonPrimitive }
            ?.asString
            ?.takeIf { it.isNotBlank() }
            ?.let { classNames[w] = it }
        o.getAsJsonArray("classes")?.forEach { c ->
          c.takeIf { it.isJsonPrimitive }
              ?.asString
              ?.takeIf { it.isNotBlank() }
              ?.let { classes.getOrPut(w) { mutableListOf() }.add(it) }
        }
      }
      if (order.isEmpty()) return null

      val createdOut = JsonArray()
      val changedOut = JsonArray()
      // Document order: the created widgets first (their own order), then the changed ones.
      val allWidgets = ArrayList<String>()
      allWidgets.addAll(created.keys)
      for (w in order) if (!allWidgets.contains(w)) allWidgets.add(w)

      for (w in allWidgets) {
        // Without a className the element cannot be rebuilt at all — skip it (the entry's
        // description
        // always carries one for a created/changed widget, so this is only a safety net).
        val className = created[w] ?: classNames[w] ?: continue
        val props = JsonObject()
        props.addProperty("name", w)
        val dataCb = JsonArray()
        val funcNames = ArrayList<String>()
        for (a in attrs[w].orEmpty()) {
          val key =
              a.get("name")?.takeIf { it.isJsonPrimitive }?.asString?.takeIf { it.isNotBlank() }
                  ?: continue
          val kind = a.get("kind")?.takeIf { it.isJsonPrimitive }?.asString ?: "attr"
          when (kind) {
            "func" -> {
              if (key.isNotBlank()) funcNames.add(key)
              // The functionality's own data-cb-* parameters are NESTED in its `params` array (see
              // buildAttributes) — they must be re-emitted, else the reconstructed element loses
              // e.g. its datasource/field mapping.
              a.getAsJsonArray("params")?.forEach paramLoop@{ p ->
                val po = p.takeIf { it.isJsonObject }?.asJsonObject ?: return@paramLoop
                val pn =
                    po.get("name")
                        ?.takeIf { it.isJsonPrimitive }
                        ?.asString
                        ?.takeIf { it.isNotBlank() } ?: return@paramLoop
                val o = JsonObject()
                o.addProperty("text", pn)
                o.addProperty(
                    "value", po.get("value")?.takeIf { it.isJsonPrimitive }?.asString ?: "")
                dataCb.add(o)
              }
            }
            "param" -> {
              val o = JsonObject()
              o.addProperty("text", key)
              o.addProperty("value", a.get("value")?.takeIf { it.isJsonPrimitive }?.asString ?: "")
              dataCb.add(o)
            }
            else -> {
              val v = a.get("value")
              props.add(
                  key,
                  when {
                    v == null || v.isJsonNull -> JsonPrimitive("")
                    // A boolean that the AI set stays a boolean; everything else is a string in the
                    // persist JSON (e.g. "required":"1", "maxwidth":"850px").
                    v.isJsonPrimitive && v.asJsonPrimitive.isString && v.asString == "true" ->
                        JsonPrimitive(true)
                    v.isJsonPrimitive && v.asJsonPrimitive.isString && v.asString == "false" ->
                        JsonPrimitive(false)
                    v.isJsonPrimitive -> JsonPrimitive(v.asString)
                    else -> JsonParser.parseString(v.toString())
                  })
            }
          }
        }
        if (funcNames.isNotEmpty()) {
          val o = JsonObject()
          o.addProperty("text", "data-cb-func")
          o.addProperty("value", funcNames.distinct().joinToString(","))
          dataCb.add(o)
        }
        classes[w]
            ?.takeIf { it.isNotEmpty() }
            ?.let { cls ->
              val arr = JsonArray()
              cls.distinct().forEach { arr.add(it) }
              props.add("cssclasses", arr)
            }
        val item = JsonObject()
        item.addProperty("className", className)
        item.add("properties", props)
        if (dataCb.size() > 0) item.add("attributes", dataCb)
        val loc = JsonObject()
        loc.add("item", item)
        loc.addProperty("index", -1)
        loc.addProperty("reconstructed", true)
        if (created.containsKey(w)) createdOut.add(loc) else changedOut.add(loc)
      }
      if (createdOut.size() == 0 && changedOut.size() == 0) return null
      val form = JsonObject()
      form.add("created", createdOut)
      form.add("changed", changedOut)
      form.add("removed", JsonArray())
      val out = JsonObject()
      out.add("form", form)
      out.addProperty("reconstructed", true)
      out
    } catch (e: Exception) {
      logger.warn("[AiAssistantLog] Failed to reconstruct items: {}", e.message)
      null
    }
  }

  // endregion Apply-from-log

  /**
   * Extracts the labels of all workflow nodes whose change-log entry was flagged as a blocked
   * destructive SQL statement (`params.blockedSql == true`). Used by the frontend to render an
   * error icon/message and to auto-open the change log after a run generated destructive SQL.
   *
   * @param workflowChanges The workflow change description (the `nodeLog` array produced by
   *   `AICodBiAssistant.runWorkflowCreation`), each entry `{ name, trigger, elements, status }`.
   * @return The node labels (`FC_SQL_STATEMENT "<name>"`), distinct and sorted.
   */
  fun blockedSqlNodeLabels(workflowChanges: JsonArray?): List<String> {
    if (workflowChanges == null) return emptyList()
    val out = mutableSetOf<String>()
    try {
      for (path in workflowChanges) {
        if (!path.isJsonObject) continue
        val elements =
            path.asJsonObject.get("elements")?.takeIf { it.isJsonArray }?.asJsonArray ?: continue
        for (el in elements) {
          if (!el.isJsonObject) continue
          val obj = el.asJsonObject
          val params = obj.get("params")?.takeIf { it.isJsonObject }?.asJsonObject ?: continue
          if (params.get("blockedSql")?.asBoolean != true) continue
          val type = obj.get("nodeType")?.asString ?: ""
          val name = obj.get("name")?.asString ?: ""
          out.add(if (name.isBlank()) type else "$type \"$name\"")
        }
      }
    } catch (e: Exception) {
      logger.warn("[AiAssistantLog] Failed to extract blocked SQL nodes: {}", e.message)
    }
    return out.sorted()
  }

  /**
   * Determines which of the configured **sensitive** element names ([sensitive], already
   * lowercased) were actually used in the given change description ([formChanges]). The configured
   * list may hold CodBi elements (functionalities, EPs, standard configurations/classes/globals)
   * **and FORMCYCLE widgets** (e.g. `XTextField`, `XTextArea`). Matching is case-insensitive and
   * covers:
   * - `widgetsCreated[].name` / `.className` and `widgetsRemoved[].name` / `.className`
   * - `classesSet[].widget` / `.className` and `attributesSet[].widget` / `.className` (so a
   *   configured FORMCYCLE widget matches even when the AI only wrote into an EXISTING element —
   *   e.g. potentially harmful HTML/code placed into an existing `XTextField`)
   * - `classesSet[].classes[]` (standard-configuration CSS classes)
   * - `attributesSet[].attributes[]` whose value contains the element name (e.g. a `data-cb-func`
   *   value, or a `data-cb-*` parameter value holding an EP placeholder like `{ pluto > ... }`)
   * - `variablesSet[].name` (global variables)
   *
   * @param formChanges The change description produced by [computeFormChanges].
   * @param sensitive The lowercased set of sensitive element names (from
   *   `AI.logSensitiveElements`).
   * @return The matched sensitive element names, sorted for stable output.
   */
  fun usedSensitiveElements(formChanges: JsonObject, sensitive: Set<String>): List<String> {
    if (sensitive.isEmpty()) return emptyList()
    val haystack = StringBuilder()
    try {
      formChanges.getAsJsonArray("widgetsCreated")?.forEach { el ->
        if (el.isJsonObject) {
          el.asJsonObject
              .get("name")
              ?.takeIf { it.isJsonPrimitive }
              ?.asString
              ?.let { haystack.append(' ').append(it) }
          el.asJsonObject
              .get("className")
              ?.takeIf { it.isJsonPrimitive }
              ?.asString
              ?.let { haystack.append(' ').append(it) }
        }
      }
      formChanges.getAsJsonArray("classesSet")?.forEach { el ->
        if (el.isJsonObject) {
          val obj = el.asJsonObject
          // The entry's widget name / className too, so a configured FORMCYCLE widget (e.g.
          // "XTextField") matches whenever the AI changed that element's classes.
          obj.get("widget")
              ?.takeIf { it.isJsonPrimitive }
              ?.asString
              ?.let { haystack.append(' ').append(it) }
          obj.get("className")
              ?.takeIf { it.isJsonPrimitive }
              ?.asString
              ?.let { haystack.append(' ').append(it) }
          obj.getAsJsonArray("classes")?.forEach { c ->
            if (c.isJsonPrimitive) haystack.append(' ').append(c.asString)
          }
        }
      }
      formChanges.getAsJsonArray("attributesSet")?.forEach { el ->
        if (el.isJsonObject) {
          val obj = el.asJsonObject
          // Same for attribute changes: this is what makes a configured FORMCYCLE widget such as
          // "XTextField" sensitive even when the AI only wrote into an EXISTING field.
          obj.get("widget")
              ?.takeIf { it.isJsonPrimitive }
              ?.asString
              ?.let { haystack.append(' ').append(it) }
          obj.get("className")
              ?.takeIf { it.isJsonPrimitive }
              ?.asString
              ?.let { haystack.append(' ').append(it) }
          obj.getAsJsonArray("attributes")?.forEach { a ->
            if (a.isJsonObject) {
              val attr = a.asJsonObject
              // The attribute's NAME carries the functionality / EP id (e.g. "Sys.Log.Console"),
              // while its VALUE carries the payload. Scan both (plus the kind), so a configured
              // sensitive element matches even when only the name is present (empty value funcs).
              for (key in listOf("name", "value", "kind")) {
                attr
                    .get(key)
                    ?.takeIf { it.isJsonPrimitive }
                    ?.asString
                    ?.let { haystack.append(' ').append(it) }
              }
              // The CodBi parameters of a functionality (data-cb-*) may themselves reference a
              // sensitive element (e.g. an EP id written into a param value).
              attr.getAsJsonArray("params")?.forEach { p ->
                if (p.isJsonObject) {
                  for (key in listOf("name", "value")) {
                    p.asJsonObject
                        .get(key)
                        ?.takeIf { it.isJsonPrimitive }
                        ?.asString
                        ?.let { haystack.append(' ').append(it) }
                  }
                }
              }
            }
          }
        }
      }
      formChanges.getAsJsonArray("variablesSet")?.forEach { el ->
        if (el.isJsonObject) {
          el.asJsonObject
              .get("name")
              ?.takeIf { it.isJsonPrimitive }
              ?.asString
              ?.let { haystack.append(' ').append(it) }
        }
      }
      // Removed widgets count too (removing a sensitive FORMCYCLE widget is a change as well).
      formChanges.getAsJsonArray("widgetsRemoved")?.forEach { el ->
        if (el.isJsonObject) {
          val obj = el.asJsonObject
          obj.get("name")
              ?.takeIf { it.isJsonPrimitive }
              ?.asString
              ?.let { haystack.append(' ').append(it) }
          obj.get("className")
              ?.takeIf { it.isJsonPrimitive }
              ?.asString
              ?.let { haystack.append(' ').append(it) }
        }
      }
    } catch (e: Exception) {
      logger.warn("[AiAssistantLog] Failed to compute used sensitive elements: {}", e.message)
    }
    return sensitiveMatches(haystack.toString(), sensitive)
  }

  /**
   * Determines which of the configured **sensitive** element names ([sensitive], already
   * lowercased) were used by the given WORKFLOW change description ([workflowChanges], the
   * `nodeLog` array produced by `AICodBiAssistant.runWorkflowCreation`).
   *
   * This is what brings **FORMCYCLE workflow nodes** under the sensitive mechanism: a configured
   * node type (e.g. `FC_EMAIL`, `FC_SQL_STATEMENT`, `FC_HTTP_REQUEST`), a custom trigger type or a
   * node name is detected by scanning every node's `nodeType` / `name` plus all nested parameter
   * names and values. The change log then marks the matching node with the same red border +
   * verification checkbox as a sensitive CodBi element.
   *
   * @param workflowChanges The parsed workflow change description, or `null`.
   * @param sensitive The lowercased set of sensitive element names (from
   *   `AI.logSensitiveElements`).
   * @return The matched sensitive element names, sorted for stable output.
   */
  fun usedSensitiveWorkflowElements(
      workflowChanges: JsonArray?,
      sensitive: Set<String>
  ): List<String> {
    if (workflowChanges == null || sensitive.isEmpty()) return emptyList()
    val haystack = StringBuilder()
    try {
      collectStrings(workflowChanges, haystack)
    } catch (e: Exception) {
      logger.warn(
          "[AiAssistantLog] Failed to compute used sensitive workflow elements: {}", e.message)
    }
    return sensitiveMatches(haystack.toString(), sensitive)
  }

  /**
   * Token-based match of the configured sensitive [names] inside [text], case-insensitive and with
   * word boundaries — so "HTML" does not match inside "HTML.CSS" and "XTextField" not inside
   * "XTextFieldAdvanced".
   */
  private fun sensitiveMatches(text: String, names: Set<String>): List<String> {
    if (text.isEmpty() || names.isEmpty()) return emptyList()
    val found = mutableSetOf<String>()
    for (name in names) {
      if (Regex("(?i)(?<![A-Za-z0-9_.])${Regex.escape(name)}(?![A-Za-z0-9_.])")
          .containsMatchIn(text)) {
        found.add(name)
      }
    }
    return found.sorted()
  }

  /** Recursively appends every object member NAME and primitive VALUE of [element] to [out]. */
  private fun collectStrings(element: JsonElement, out: StringBuilder) {
    when {
      element.isJsonObject ->
          element.asJsonObject.entrySet().forEach { (key, value) ->
            out.append(' ').append(key)
            collectStrings(value, out)
          }
      element.isJsonArray -> element.asJsonArray.forEach { collectStrings(it, out) }
      element.isJsonPrimitive -> out.append(' ').append(element.asString)
    }
  }

  /**
   * Computes the global-variable changes between [beforeJson] and [afterJson]. Global variables
   * live in the form's top-level `variables` array. The result is a JSON array of entries, each
   * either `{ "name": "...", "value": "..." }` for a set/updated variable, or `{ "name": "...",
   * "removed": true }` for one that was removed.
   */
  private fun computeVariablesDiff(beforeJson: String, afterJson: String): JsonArray {
    val result = JsonArray()
    try {
      val before = variablesByName(JsonParser.parseString(beforeJson).asJsonObject)
      val after = variablesByName(JsonParser.parseString(afterJson).asJsonObject)
      for ((name, value) in after) {
        if (before[name] != value) {
          val entry = JsonObject()
          entry.addProperty("name", name)
          entry.addProperty("value", value ?: "")
          result.add(entry)
        }
      }
      for (name in before.keys - after.keys) {
        val entry = JsonObject()
        entry.addProperty("name", name)
        entry.addProperty("removed", true)
        result.add(entry)
      }
    } catch (e: Exception) {
      logger.warn("[AiAssistantLog] Failed to compute variables diff: {}", e.message)
    }
    return result
  }

  /** Returns a map of the form's global variable name → its `value` (may be null). */
  private fun variablesByName(root: JsonObject): Map<String, String?> {
    val variables =
        root.get("variables")?.takeIf { it.isJsonArray }?.asJsonArray ?: return emptyMap()
    val result = mutableMapOf<String, String?>()
    for (el in variables) {
      if (!el.isJsonObject) continue
      val obj = el.asJsonObject
      val name = obj.get("name")?.takeIf { it.isJsonPrimitive }?.asString ?: continue
      val value = obj.get("value")?.takeIf { it.isJsonPrimitive }?.asString
      result[name] = value
    }
    return result
  }

  /**
   * Recursively collects every widget of a form persist JSON into a map keyed by its technical name
   * (`properties.name`, or the button `name` for [XButtonList] entries).
   */
  private fun collectWidgets(root: JsonObject): Map<String, JsonObject> {
    val map = linkedMapOf<String, JsonObject>()
    fun walk(items: JsonArray?) {
      if (items == null) return
      for (el in items) {
        if (!el.isJsonObject) continue
        val obj = el.asJsonObject
        val className = classNameOf(obj)
        val props = propsOf(obj)
        if (className == "XButtonList") {
          props.getAsJsonArray("buttons")?.forEach { btn ->
            if (btn.isJsonObject) {
              val btnObj = btn.asJsonObject
              val btnName =
                  btnObj.get("name")?.asString?.takeIf { it.isNotBlank() } ?: return@forEach
              map[btnName] = btnObj
            }
          }
        }
        val name = props.get("name")?.asString?.takeIf { it.isNotBlank() }
        if (name != null) map[name] = obj
        walk(props.getAsJsonArray("elements"))
      }
    }
    walk(root.getAsJsonArray("items"))
    return map
  }

  private fun widgetSummary(item: JsonObject): JsonObject {
    val props = propsOf(item)
    val summary = JsonObject()
    val name =
        props.get("name")?.asString?.takeIf { it.isNotBlank() }
            ?: item.get("name")?.asString
            ?: "unnamed"
    summary.addProperty("name", name)
    summary.addProperty("className", classNameOf(item))
    return summary
  }

  private fun propsOf(item: JsonObject): JsonObject {
    val nested = item.getAsJsonObject("properties")
    return nested ?: item
  }

  private fun classNameOf(item: JsonObject): String {
    val cls = item.get("className")?.asString
    if (!cls.isNullOrBlank()) return cls
    // XButtonList buttons are stored as bare objects without a className.
    return "BUTTON"
  }

  private fun cssClassesOf(props: JsonObject): Set<String> {
    val arr = props.getAsJsonArray("cssclasses") ?: return emptySet()
    return arr.mapNotNull { el ->
          el.takeIf { it.isJsonPrimitive }?.asString?.takeIf { it.isNotBlank() }
        }
        .toSet()
  }

  /**
   * Builds the `attributes` array for one widget. The CodBi attributes `data-cb-func` (kind `func`)
   * and `data-cb-*` (kind `param`) are flagged as special. Every functionality listed in
   * `data-cb-func` becomes its own `func` entry whose `params` contain only the `data-cb-*`
   * parameters that belong to that functionality (resolved via the CodBi details-index); a
   * parameter that belongs to several functionalities is repeated under each of them.
   *
   * The data-cb attributes are read from BOTH the widget's direct `data-cb-*` property keys and its
   * normalized `attributes` array (the `[{"text":"data-cb-*","value":"..."}]` form produced by
   * `restoreStrippedFields`), so the raw "attributes" array is never shown as a single opaque
   * entry.
   */
  private fun buildAttributes(changedKeys: List<String>, afterProps: JsonObject): JsonArray {
    val funcValues = mutableListOf<String>()
    val paramValues = LinkedHashMap<String, JsonElement>()
    val regularValues = LinkedHashMap<String, JsonElement>()
    val changed = changedKeys.map { it.lowercase() }.toSet()

    for ((key, value) in afterProps.entrySet()) {
      val lower = key.lowercase()
      if (lower == "attributes") {
        // The normalized data-cb attributes array: [{"text":"data-cb-*","value":"..."}, ...]
        if (value.isJsonArray) {
          for (el in value.asJsonArray) {
            if (!el.isJsonObject) continue
            val obj = el.asJsonObject
            val text = obj.get("text")?.asString ?: obj.get("name")?.asString ?: continue
            val v = obj.get("value") ?: JsonNull.INSTANCE
            val tl = text.lowercase()
            when {
              tl == "data-cb-func" -> funcValues.add(valueToString(v))
              tl.startsWith("data-cb-") -> paramValues.putIfAbsent(text, v)
              else -> regularValues.putIfAbsent(text, v)
            }
          }
        }
        continue
      }
      if (lower !in changed) continue
      if (lower == "data-cb-func") {
        funcValues.add(valueToString(value))
      } else if (lower.startsWith("data-cb-")) {
        paramValues.putIfAbsent(key, value)
      } else {
        regularValues.putIfAbsent(key, value)
      }
    }

    val attrs = JsonArray()

    // Functionality → allowed parameter-name index (from the CodBi details index). Each
    // functionality node lists ONLY the data-cb-* parameters that belong to it; a parameter that
    // belongs to several functionalities is repeated under each of them.
    val paramIndex = CodbiCapabilities.functionalityParamsIndex()
    val aliasIndex = CodbiCapabilities.functionalityAliases()

    val funcNames =
        funcValues.flatMap { it.split(",").map { it.trim() } }.filter { it.isNotEmpty() }.distinct()

    if (funcNames.isNotEmpty()) {
      // Resolve each applied functionality to its canonical parameter-name set (empty when the
      // functionality is not known to the index — then no filtering is applied).
      val funcAllowed = LinkedHashMap<String, Set<String>>()
      for (funcName in funcNames) {
        funcAllowed[funcName] =
            canonicalFunctionalityId(funcName, paramIndex, aliasIndex)?.let { paramIndex[it] }
                ?: emptySet()
      }
      val anyKnown = funcAllowed.values.any { it.isNotEmpty() }

      for ((funcName, allowed) in funcAllowed) {
        val entry = JsonObject()
        entry.addProperty("name", funcName)
        entry.addProperty("value", "")
        entry.addProperty("kind", "func")
        entry.addProperty("codbi", true)
        val funcParams = JsonArray()
        for ((name, value) in paramValues) {
          val pkey = name.removePrefix("data-cb-").lowercase()
          val owned = pkey in allowed
          // A parameter that belongs to NO applied functionality is still listed (fallback) so no
          // information is lost.
          val orphan = !anyKnown || funcAllowed.values.none { pkey in it }
          if (owned || orphan) funcParams.add(buildParamEntry(name, value))
        }
        if (funcParams.size() > 0) entry.add("params", funcParams)
        attrs.add(entry)
      }
    } else if (paramValues.isNotEmpty()) {
      // data-cb-* parameters without any data-cb-func — still show them.
      for ((name, value) in paramValues) attrs.add(buildParamEntry(name, value))
    }

    for ((name, value) in regularValues.toSortedMap()) {
      val entry = JsonObject()
      entry.addProperty("name", name)
      entry.addProperty("value", valueToString(value))
      entry.addProperty("kind", "attr")
      entry.addProperty("codbi", false)
      attrs.add(entry)
    }
    return attrs
  }

  /** Resolves a `data-cb-func` value (case-insensitive, alias-aware) to its canonical CodBi ID. */
  private fun canonicalFunctionalityId(
      funcName: String,
      paramIndex: Map<String, Set<String>>,
      aliasIndex: Map<String, String>
  ): String? {
    if (funcName in paramIndex) return funcName
    aliasIndex[funcName.lowercase()]?.let {
      return it
    }
    return paramIndex.keys.firstOrNull { it.equals(funcName, ignoreCase = true) }
  }

  /** Builds a single `data-cb-*` parameter entry (kind `param`, CodBi). */
  private fun buildParamEntry(name: String, value: JsonElement): JsonObject {
    val entry = JsonObject()
    entry.addProperty("name", name)
    entry.addProperty("value", valueToString(value))
    entry.addProperty("kind", "param")
    entry.addProperty("codbi", true)
    return entry
  }

  private fun valueToString(el: JsonElement?): String {
    if (el == null || el.isJsonNull) return ""
    return if (el.isJsonPrimitive) el.asString else el.toString()
  }

  // endregion Form diff
}
