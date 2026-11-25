package com.github.xima_formcycle_entwicklerkreis.fc.plugin.codbi.logic.history

import com.alibaba.fastjson.JSON
import com.alibaba.fastjson.JSONObject
import com.github.xima_formcycle_entwicklerkreis.fc.plugin.codbi.logic.CodbiEntities
import com.github.xima_formcycle_entwicklerkreis.fc.plugin.codbi.logic.cb.AiAssistantLog
import com.github.xima_formcycle_entwicklerkreis.fc.plugin.codbi.logic.mirror.MirrorFormAccess
import com.google.gson.JsonArray
import com.google.gson.JsonNull
import com.google.gson.JsonObject
import com.google.gson.JsonParser
import org.slf4j.LoggerFactory

/**
 * Builds the VERSION HISTORY context for the chat assistant from FORMCYCLE's real version data.
 *
 * **Why save backups are the primary form history:** FORMCYCLE updates the ACTIVE `FormVersion` in
 * place on publish (`[Publish] Updating form version …`), exactly like a workflow version. The
 * version ROWS are therefore only the explicitly created versions. The per-SAVE history lives in
 * `file_form_version_bak` (`FormVersionBackup`), whose payload is a byte-for-byte copy of the form
 * file data — the same UTF-8 JSON that `FormVersionAPI.getFormAsString` parses. The report
 * therefore combines, in time order:
 * - every save backup of the active version ("Speicherung", author + timestamp), and
 * - every explicit `FormVersion` ("Version N", author/editor + timestamp),
 *
 * de-duplicates identical payloads and diffs adjacent snapshots. This is what makes "the save
 * before the last one" answerable.
 *
 * Two outputs are produced in one pass:
 * - [Payload.contextJson] — a compact JSON document injected into the chat system prompt (no full
 *   element payloads, no full HTML, bounded by [MAX_CONTEXT_CHARS]);
 * - [Payload.payload] — the same information as a Gson tree for the report table, timeline chart
 *   and structure diagram.
 *
 * @since 1.1.0
 */
object FormHistoryReport {

  private val logger = LoggerFactory.getLogger(FormHistoryReport::class.java)

  /** Maximum characters of the generated prompt context. */
  private const val MAX_CONTEXT_CHARS = 26_000

  /** Maximum snapshots diffed by default (each pair costs form JSON reads). */
  private const val DEFAULT_LIMIT = 10

  private const val MAX_ADDED = 25
  private const val MAX_REMOVED = 25
  private const val MAX_CHANGED = 25
  private const val MAX_MOVED = 10
  private const val MAX_FIELDS = 8
  /** Maximum characters of a property value echoed into a workflow property snapshot. */
  private const val MAX_VALUE_CHARS = 300

  /** The AI's history-request signal. */
  data class Request(
      val scope: String = "form",
      val from: String? = null,
      val to: String? = null,
      val fromVersion: Long? = null,
      val toVersion: Long? = null,
      val compare: String? = null,
      val limit: Int = DEFAULT_LIMIT
  )

  data class Payload(val contextJson: String, val payload: JsonObject)

  /** One diffable form state (a save backup or an explicit version). */
  private data class Snapshot(
      val label: String,
      val versionNumber: Long?,
      val at: String?,
      val author: String?,
      val editor: String?,
      val source: String,
      val json: JSONObject
  )

  private data class Collection(
      val snapshots: List<Snapshot>,
      val versionCount: Int,
      val backupCount: Int
  )

  // region Request parsing

  /**
   * Parses `{"status":"need_form_history", …}`. Returns null for every other response, so a regular
   * answer envelope is never mistaken for a signal.
   */
  fun parseRequest(cleaned: String): Request? {
    return try {
      val obj = JsonParser.parseString(cleaned).asJsonObject
      if (obj.string("status") != "need_form_history") return null
      Request(
          scope =
              obj.string("scope")?.lowercase()?.takeIf { it in setOf("form", "workflow", "both") }
                  ?: "form",
          from = obj.string("from")?.trim()?.takeIf { it.isNotBlank() },
          to = obj.string("to")?.trim()?.takeIf { it.isNotBlank() },
          fromVersion = obj.long("fromVersion"),
          toVersion = obj.long("toVersion"),
          compare = obj.string("compare")?.lowercase(),
          limit = (obj.long("limit")?.toInt() ?: DEFAULT_LIMIT).coerceIn(1, 20))
    } catch (_: Exception) {
      null
    }
  }

  // endregion Request parsing

  // region Build

  /**
   * Loads the requested history. Never throws: an unavailable form/snapshots yields a payload whose
   * context explains the situation, so the assistant can answer honestly instead of inventing.
   */
  fun build(request: Request, formKey: String?, formName: String?, userContext: Any?): Payload {
    val warnings = JsonArray()
    val collection = collectSnapshots(formKey, formName, userContext, warnings)
    val snapshots = collection.snapshots
    if (snapshots.isEmpty()) {
      warnings.add(
          "No form snapshots could be read (no explicit version and no readable save backup).")
      return payloadWithWarnings(warnings, request, formKey, formName, userContext, collection)
    }

    val selected = selectSnapshots(snapshots, request)
    val indices = selected.mapNotNull { s -> snapshots.indexOfFirst { it === s } }
    // Every selected snapshot is compared with its predecessor (which may lie just outside the
    // window) — the newest pairs win when more snapshots are in range than `limit` allows.
    val pairIndices = indices.filter { it > 0 }.distinct().takeLast(request.limit)

    if (pairIndices.isEmpty()) {
      warnings.add(
          "Only ${snapshots.size} form snapshot(s) exist " +
              "(${collection.versionCount} explicit version(s), ${collection.backupCount} save backup(s)) " +
              "— a comparison needs at least two.")
    }

    val versionsJson = JsonArray()
    val timeline = JsonArray()
    var totalAdded = 0
    var totalRemoved = 0
    var totalChanged = 0
    var totalMoved = 0
    val changeCounter = HashMap<String, Int>()
    // Per-element event history, keyed by the element's technical NAME (stable across versions).
    // Feeds the interactive graph: click a node to see who changed/created it and when.
    val eventsByName = HashMap<String, JsonArray>()
    // Removed elements as faded "ghost" nodes (name/path -> node JSON).
    val ghosts = LinkedHashMap<String, JsonObject>()

    for (idx in pairIndices) {
      val current = snapshots[idx]
      val previous = snapshots[idx - 1]
      val diff = FormHistoryDiff.diff(previous.json, current.json)

      // Keep the top-N details; the remainder is aggregated so the prompt cannot blow up.
      val added = diff.added.take(MAX_ADDED)
      val removed = diff.removed.take(MAX_REMOVED)
      val changed = diff.changed.take(MAX_CHANGED)
      val moved = diff.moved.take(MAX_MOVED)
      totalAdded += diff.added.size
      totalRemoved += diff.removed.size
      totalChanged += diff.changed.size
      totalMoved += diff.moved.size
      for (c in diff.changed) changeCounter[c.name] = (changeCounter[c.name] ?: 0) + 1

      fun event(
          action: String,
          fields: JsonArray? = null,
          from: String? = null,
          to: String? = null
      ) =
          JsonObject().apply {
            addProperty("snapshot", current.label)
            addProperty("at", current.at)
            addProperty("author", enrichSystemAuthor(current.author, formKey, current.at))
            addProperty("action", action)
            if (fields != null) add("fields", fields)
            if (from != null) addProperty("from", from)
            if (to != null) addProperty("to", to)
          }
      fun record(name: String, event: JsonObject) {
        if (name.isBlank()) return
        eventsByName.getOrPut(name) { JsonArray() }.add(event)
      }
      for (node in diff.added) record(node.name, event("added"))
      for (move in diff.moved) record(move.name, event("moved", from = move.from, to = move.to))
      for (change in diff.changed) {
        val fields =
            JsonArray().also { arr ->
              change.fields.take(MAX_FIELDS).forEach { f ->
                arr.add(
                    JsonObject().apply {
                      addProperty("attr", f.attr)
                      addProperty("from", f.from)
                      addProperty("to", f.to)
                      addProperty("fromDisplay", f.fromDisplay ?: f.from)
                      addProperty("toDisplay", f.toDisplay ?: f.to)
                    })
              }
            }
        record(change.name, event("changed", fields = fields))
      }

      // REMOVED elements no longer exist in the newest snapshot, but the user must see them in the
      // graphic: collect "ghost" nodes (faded) with their removal event and restore their position
      // under the parent label from the path they had before removal.
      for (node in diff.removed.take(MAX_REMOVED)) {
        val key = node.name.ifBlank { node.path }
        if (key.isBlank() || ghosts.containsKey(key)) continue
        val parentLabel = node.path.substringBeforeLast(" / ", "").substringAfterLast(" / ").trim()
        ghosts[key] =
            JsonObject().apply {
              addProperty("depth", node.depth)
              addProperty("label", node.label)
              addProperty("kind", node.kind)
              addProperty("name", node.name)
              addProperty("path", node.path)
              addProperty("parentLabel", parentLabel)
              addProperty("removed", true)
              add("events", JsonArray().also { it.add(event("removed")) })
              add("created", JsonNull.INSTANCE)
            }
      }

      val changes =
          JsonObject().apply {
            add("added", JsonArray().also { arr -> added.forEach { arr.add(it.toJson()) } })
            add("removed", JsonArray().also { arr -> removed.forEach { arr.add(it.toJson()) } })
            add("moved", JsonArray().also { arr -> moved.forEach { arr.add(it.toJson()) } })
            add("changed", JsonArray().also { arr -> changed.forEach { arr.add(it.toJson()) } })
            addProperty("totalAdded", diff.added.size)
            addProperty("totalRemoved", diff.removed.size)
            addProperty("totalMoved", diff.moved.size)
            addProperty("totalChanged", diff.changed.size)
            addProperty(
                "truncated",
                diff.changeCount > added.size + removed.size + changed.size + moved.size)
          }

      val entry =
          JsonObject().apply {
            addProperty("label", current.label)
            addProperty("source", current.source)
            addProperty("version", current.versionNumber)
            addProperty("previousLabel", previous.label)
            addProperty("publishedAt", current.at)
            addProperty("author", enrichSystemAuthor(current.author, formKey, current.at))
            addProperty("editor", current.editor)
            add("changes", changes)
          }
      versionsJson.add(entry)
      timeline.add(
          JsonObject().apply {
            addProperty("label", current.label)
            addProperty("source", current.source)
            addProperty("version", current.versionNumber)
            addProperty("date", current.at)
            addProperty("author", enrichSystemAuthor(current.author, formKey, current.at))
            addProperty("added", diff.added.size)
            addProperty("removed", diff.removed.size)
            addProperty("moved", diff.moved.size)
            addProperty("changed", diff.changed.size)
          })
    }

    // The COMPLETE, limit-independent list of every saved state of the form (all save backups plus
    // all explicit versions). This drives the time-slice slider so the user sees every Speicherung
    // —
    // not just the `limit`-bounded diffed subset. It stays small (one line per state), while the
    // AI-facing `versions` array keeps only the diffed pairs for the prompt budget.
    val snapshotsJson = JsonArray()
    collection.snapshots.forEach { s ->
      snapshotsJson.add(
          JsonObject().apply {
            addProperty("label", s.label)
            addProperty("version", s.versionNumber)
            addProperty("at", s.at)
            addProperty("author", enrichSystemAuthor(s.author, formKey, s.at))
            addProperty("source", s.source)
          })
    }

    // The workflow graph is always populated when a workflow exists (>= 2 backups), independent of
    // `scope`. It is shown in the chat/popup graphic and carries its own timeline.
    val workflow = JsonObject()
    addWorkflowHistory(request, formKey, formName, userContext, workflow, warnings)

    // Structure diagram of the newest snapshot in range (or the newest overall).
    val diagramSource = selected.lastOrNull() ?: snapshots.last()
    val diagramLines = FormHistoryDiff.treeLines(diagramSource.json, 80)
    val diagramNodes = JsonArray()
    diagramLines.forEach { line ->
      val key = line.name ?: line.path
      val events = eventsByName[key]
      val created =
          events?.firstOrNull { it.isJsonObject && it.asJsonObject.string("action") == "added" }
      diagramNodes.add(
          JsonObject().apply {
            addProperty("depth", line.depth)
            addProperty("label", line.label)
            addProperty("kind", line.kind)
            addProperty("name", line.name)
            addProperty("path", line.path)
            addProperty("parent", line.parentIndex)
            if (events != null) add("events", events)
            add("created", created ?: JsonNull.INSTANCE)
            add(
                "currentProps",
                JsonObject().apply { line.props.forEach { (k, v) -> addProperty(k, v) } })
          })
    }
    // Append removed "ghost" elements, attached to the closest existing parent by label. An element
    // that was removed and later re-added exists as a real node again — never duplicate it.
    val existingNames =
        (0 until diagramNodes.size())
            .mapNotNull { i ->
              diagramNodes.get(i).takeIf { it.isJsonObject }?.asJsonObject?.string("name")
            }
            .filter { it.isNotBlank() }
            .toSet()
    for (ghost in ghosts.values.take(40)) {
      val ghostName = ghost.string("name")
      if (!ghostName.isNullOrBlank() && ghostName in existingNames) continue
      val parentLabel = ghost.get("parentLabel")?.takeIf { it.isJsonPrimitive }?.asString
      var parentIndex: Int? = null
      if (!parentLabel.isNullOrBlank()) {
        for (i in 0 until diagramNodes.size()) {
          val candidate = diagramNodes.get(i).takeIf { it.isJsonObject }?.asJsonObject ?: continue
          if (candidate.string("label") == parentLabel || candidate.string("name") == parentLabel) {
            parentIndex = i
            break
          }
        }
      }
      val depth =
          parentIndex?.let {
            (diagramNodes.get(it).asJsonObject.int("depth") ?: ghost.int("depth") ?: 0) + 1
          } ?: (ghost.int("depth") ?: 0)
      ghost.addProperty("depth", depth)
      ghost.addProperty("parent", parentIndex)
      diagramNodes.add(ghost)
    }
    val diagram =
        JsonObject().apply {
          addProperty("type", "tree")
          addProperty("title", "Form structure — ${diagramSource.label}")
          add("nodes", diagramNodes)
        }

    val summary =
        JsonObject().apply {
          addProperty("versionsInRange", pairIndices.size + 1)
          addProperty("added", totalAdded)
          addProperty("removed", totalRemoved)
          addProperty("moved", totalMoved)
          addProperty("changed", totalChanged)
          add(
              "mostChanged",
              JsonArray().also { arr ->
                changeCounter.entries
                    .sortedByDescending { it.value }
                    .take(8)
                    .forEach {
                      arr.add(
                          JsonObject().apply {
                            addProperty("name", it.key)
                            addProperty("changes", it.value)
                          })
                    }
              })
        }

    val meta =
        JsonObject().apply {
          addProperty("formVersions", collection.versionCount)
          addProperty("saveBackups", collection.backupCount)
          addProperty("snapshots", snapshots.size)
          addProperty("comparisonPossible", pairIndices.isNotEmpty())
        }

    val root =
        JsonObject().apply {
          addProperty("scope", request.scope)
          add("snapshotCounts", meta)
          add("snapshots", snapshotsJson)
          add("versions", versionsJson)
          add("summary", summary)
          add("diagram", diagram)
          if (workflow.size() > 0) add("workflow", workflow)
          add("warnings", warnings)
        }

    val trimmed = trimToBudget(root)
    val payload =
        JsonObject().apply {
          addProperty("kind", "version_history")
          add("snapshotCounts", meta.deepCopy())
          add("snapshots", snapshotsJson.deepCopy())
          add("timeline", timeline)
          add("versions", versionsJson.deepCopy())
          add("summary", summary)
          add("diagram", diagram)
          if (workflow.size() > 0) add("workflow", workflow.deepCopy())
          add("warnings", warnings.deepCopy())
        }
    return Payload(trimmed.toString(), payload)
  }

  private fun payloadWithWarnings(
      warnings: JsonArray,
      request: Request,
      formKey: String?,
      formName: String?,
      userContext: Any?,
      collection: Collection
  ): Payload {
    val workflow = JsonObject()
    addWorkflowHistory(request, formKey, formName, userContext, workflow, warnings)

    val snapshotsJson = JsonArray()
    collection.snapshots.forEach { s ->
      snapshotsJson.add(
          JsonObject().apply {
            addProperty("label", s.label)
            addProperty("version", s.versionNumber)
            addProperty("at", s.at)
            addProperty("author", s.author)
            addProperty("source", s.source)
          })
    }

    val root =
        JsonObject().apply {
          addProperty("scope", request.scope)
          addProperty("formKey", formKey)
          add("snapshots", snapshotsJson)
          add("versions", JsonArray())
          add(
              "snapshotCounts",
              JsonObject().apply {
                addProperty("formVersions", collection.versionCount)
                addProperty("saveBackups", collection.backupCount)
                addProperty("snapshots", collection.snapshots.size)
                addProperty("comparisonPossible", false)
              })
          if (workflow.size() > 0) add("workflow", workflow)
          add("warnings", warnings)
        }
    return Payload(root.toString(), root.deepCopy())
  }

  /**
   * Collects the diffable form states: save backups of the active version first, then the explicit
   * versions, de-duplicated by payload and sorted by timestamp (stable for equal timestamps, so a
   * backup made at the same instant as its publish stays BEFORE that published state).
   */
  private fun collectSnapshots(
      formKey: String?,
      formName: String?,
      userContext: Any?,
      warnings: JsonArray
  ): Collection {
    val versions = MirrorFormAccess.formVersions(userContext, formKey, formName)
    if (versions.isEmpty()) return Collection(emptyList(), 0, 0)

    val out = ArrayList<Snapshot>()
    val seen = HashSet<String>()
    fun add(snapshot: Snapshot) {
      if (seen.add(snapshot.json.toJSONString())) out.add(snapshot)
    }

    var backupCount = 0
    // Save backups belong to the ACTIVE version (the one FORMCYCLE overwrites in place). Fall back
    // to the newest row when no row reports itself as active (e.g. the form was never published).
    val latest = versions.firstOrNull { it.active } ?: versions.last()
    val backups = MirrorFormAccess.formVersionBackups(userContext, latest.id)
    for (backup in backups) {
      val text = MirrorFormAccess.formVersionBackupJson(userContext, backup.id)
      if (text.isNullOrBlank()) {
        warnings.add("Save backup ${backup.id} could not be read.")
        continue
      }
      val json =
          try {
            JSON.parseObject(text)
          } catch (x: Exception) {
            logger.warn("[FormHistoryReport] Backup {} is not JSON: {}", backup.id, x.message)
            warnings.add("Save backup ${backup.id} does not contain readable form JSON.")
            null
          } ?: continue
      backupCount++
      add(
          Snapshot(
              label = "Speicherung",
              versionNumber = latest.versionNumber,
              at = backup.createdAt,
              author = enrichSystemAuthor(formKey, backup.createdBy, backup.createdAt),
              editor = null,
              source = "backup",
              json = json))
    }

    for (version in versions) {
      val json = MirrorFormAccess.formJsonForVersion(userContext, formKey, version.id, formName)
      if (json == null) {
        warnings.add("Version ${version.versionNumber} could not be read.")
        continue
      }
      add(
          Snapshot(
              label = "Version ${version.versionNumber}",
              versionNumber = version.versionNumber,
              at = version.modifiedAt ?: version.createdAt,
              author =
                  enrichSystemAuthor(
                      version.createdBy, formKey, version.modifiedAt ?: version.createdAt),
              editor = version.modifiedBy,
              source = "publish",
              json = json))
    }

    val sorted = out.sortedWith(compareBy<Snapshot> { it.at ?: "" })
    return Collection(sorted, versions.size, backupCount)
  }

  /** Chooses the snapshots the report covers (by number, by date or the newest N). */
  private fun selectSnapshots(all: List<Snapshot>, request: Request): List<Snapshot> {
    if (request.compare == "last_two") return all.takeLast(2)
    val byNumber =
        if (request.fromVersion != null || request.toVersion != null) {
          val lo = request.fromVersion ?: Long.MIN_VALUE
          val hi = request.toVersion ?: Long.MAX_VALUE
          all.filter { it.versionNumber != null && it.versionNumber in lo..hi }
        } else {
          emptyList()
        }
    if (byNumber.size >= 2) return byNumber

    val from = request.from?.take(10)
    val to = request.to?.take(10)
    if (from != null || to != null) {
      val byDate =
          all.filter { s ->
            val day = s.at?.take(10) ?: return@filter false
            (from == null || day >= from) && (to == null || day <= to)
          }
      if (byDate.size >= 2) return byDate
    }
    return all.takeLast((request.limit + 1).coerceAtLeast(2))
  }

  /**
   * A per-backup property snapshot of one workflow element. The details panel reads these
   * serialised snapshots (each with the backup timestamp `at`) so it can display the node's
   * properties exactly as they were at the time selected in the timeline.
   */
  private fun workflowElementProps(e: WorkflowHistoryDiff.Element, at: String?): JsonObject {
    val props = JsonObject()
    props.addProperty("Name", e.label)
    props.addProperty("Type", e.type)
    for ((k, v) in e.params) props.addProperty(k, v.take(MAX_VALUE_CHARS))
    return JsonObject().apply {
      addProperty("at", at)
      add("props", props)
    }
  }

  /** Workflow history from the rotated backups of the active workflow version. */
  private fun addWorkflowHistory(
      request: Request,
      formKey: String?,
      formName: String?,
      userContext: Any?,
      target: JsonObject,
      warnings: JsonArray
  ) {
    val versionId = MirrorFormAccess.activeWorkflowVersionId(userContext, formKey, formName)
    if (versionId == null) {
      target.addProperty("available", false)
      target.addProperty("note", "The form has no active workflow.")
      return
    }
    val backups = MirrorFormAccess.workflowVersionBackups(userContext, versionId)
    target.addProperty("available", backups.size >= 2)
    target.addProperty("backupsAvailable", backups.size)
    if (backups.size < 2) {
      target.addProperty(
          "note",
          "Fewer than two workflow backups exist — the workflow history cannot be compared. " +
              "FORMCYCLE keeps at most max_backups (default 10) per workflow version.")
      return
    }
    // Compare every workflow save backup so the time-slice slider shows each saved state. FORMCYCLE
    // keeps at most max_backups (default 10) per version, so this stays cheap.
    val pairs = backups
    val history = JsonArray()
    // Per-workflow-element events keyed by uuid, so the graph nodes become switches too.
    val eventMap = HashMap<String, JsonArray>()
    // Removed workflow elements (by snapshot uuid) so the graph can render them stroke-through as
    // ghost nodes even though they no longer exist in the live structure. Keyed by uuid,
    // de-duplicated
    // across every compared backup.
    val removedByUuid = LinkedHashMap<String, WorkflowHistoryDiff.Element>()
    // Per-workflow-element property snapshots keyed by uuid: one entry per backup the element was
    // present in, carrying the backup time so the frontend can pick the state at the selected
    // timeline position.
    val propsByUuid = HashMap<String, MutableList<JsonObject>>()
    var previousJson = MirrorFormAccess.workflowBackupJson(userContext, pairs.first().id)
    for (i in 1 until pairs.size) {
      val current = pairs[i]
      val currentJson = MirrorFormAccess.workflowBackupJson(userContext, current.id)
      val diff = WorkflowHistoryDiff.diff(previousJson, currentJson)
      diff.warning?.let { warnings.add("Workflow backup ${current.id}: $it") }

      fun record(uuid: String, action: String, fields: JsonArray? = null) {
        if (uuid.isBlank()) return
        eventMap
            .getOrPut(uuid) { JsonArray() }
            .add(
                JsonObject().apply {
                  addProperty("snapshot", "Workflow-Sicherung")
                  addProperty("at", current.createdAt)
                  addProperty(
                      "author", enrichSystemAuthor(current.createdBy, formKey, current.createdAt))
                  addProperty("action", action)
                  if (fields != null) add("fields", fields)
                })
      }
      for (e in diff.added) record(e.uuid, "added")
      // Removed elements leave the live structure entirely, so without recording here their only
      // trace would vanish from both the timeline events and the graph ghost nodes.
      for (e in diff.removed) {
        record(e.uuid, "removed")
        removedByUuid.putIfAbsent(e.uuid, e)
      }
      // Capture a full property snapshot of every element present in this backup, so the details
      // panel can show the node's properties at the selected time by replaying these snapshots.
      for (e in WorkflowHistoryDiff.elements(currentJson)) {
        propsByUuid.getOrPut(e.uuid) { ArrayList() }.add(workflowElementProps(e, current.createdAt))
      }
      for (c in diff.changed) {
        val fields =
            JsonArray().also { arr ->
              c.fields.take(MAX_FIELDS).forEach { f ->
                arr.add(
                    JsonObject().apply {
                      addProperty("attr", f.attr)
                      addProperty("from", f.from)
                      addProperty("to", f.to)
                    })
              }
            }
        record(c.uuid, "changed", fields)
      }
      history.add(
          JsonObject().apply {
            addProperty("backupId", current.id)
            addProperty("at", current.createdAt)
            addProperty("author", enrichSystemAuthor(current.createdBy, formKey, current.createdAt))
            addProperty("name", current.name)
            addProperty("added", diff.added.size)
            addProperty("removed", diff.removed.size)
            addProperty("changed", diff.changed.size)
            add(
                "addedNodes",
                JsonArray().also { arr ->
                  diff.added.take(MAX_ADDED).forEach { e ->
                    arr.add(
                        JsonObject().apply {
                          addProperty("name", e.label)
                          addProperty("type", e.type)
                        })
                  }
                })
            add(
                "removedNodes",
                JsonArray().also { arr ->
                  diff.removed.take(MAX_REMOVED).forEach { e ->
                    arr.add(
                        JsonObject().apply {
                          addProperty("name", e.label)
                          addProperty("type", e.type)
                        })
                  }
                })
            add(
                "changedNodes",
                JsonArray().also { arr ->
                  diff.changed.take(MAX_CHANGED).forEach { c ->
                    arr.add(
                        JsonObject().apply {
                          addProperty("name", c.label)
                          addProperty("type", c.type)
                          add(
                              "fields",
                              JsonArray().also { fields ->
                                c.fields.take(MAX_FIELDS).forEach { f ->
                                  fields.add(
                                      JsonObject().apply {
                                        addProperty("attr", f.attr)
                                        addProperty("from", f.from)
                                        addProperty("to", f.to)
                                      })
                                }
                              })
                        })
                  }
                })
          })
      previousJson = currentJson
    }
    target.add("history", history)
    // Structure comes from the LIVE workflow model (tasks via the process, nodes nested under each
    // task's rootNode), so the graph matches the designer's left-to-right execution paths. The
    // change badges are still taken from the opaque snapshot diff (eventMap is keyed by uuid), so
    // we
    // bridge the two via the snapshot's id→uuid map on the last backup.
    val liveStructure =
        MirrorFormAccess.workflowStructureJson(userContext, versionId)
            ?: MirrorFormAccess.workflowBackupJson(userContext, pairs.last().id)
    // The node set and the edge set must come from the SAME tolerant walk so the frontend graph
    // keeps
    // every backbone path: rendering only `FC_*`/parameter-carrying nodes (as the textual diff
    // does)
    // would drop structural containers like a task's SEQUENCE root, and with them every edge that
    // runs through them — collapsing the flow to a single vertical stack. Using graphNodes() (keyed
    // by the same identity as links()) makes the two sets consistent and the paths visible.
    val graphNodes = WorkflowHistoryDiff.graphNodes(liveStructure, 60)
    val links = WorkflowHistoryDiff.links(liveStructure, 80)
    val snapshotJson = MirrorFormAccess.workflowBackupJson(userContext, pairs.last().id)
    val uuidById = WorkflowHistoryDiff.identityMap(snapshotJson)
    // Current (latest-state) properties of every workflow graph node, so the details panel of every
    // node shows its "Aktuelle Eigenschaften" even when it never changed in the compared range. The
    // map is keyed by the SAME graph identity (uuid or `id:N`) that graphNodes() renders with, so
    // every drawn node — live or ghost — is matched without relying on the snapshot uuid mapping.
    val currentPropsByGraphId =
        WorkflowHistoryDiff.graphNodeCurrentProps(liveStructure).mapValues { (_, kv) ->
          JsonObject().apply { kv.forEach { (k, v) -> addProperty(k, v) } }
        }
    // Ghost nodes reference their snapshot uuid; bridge it to a matching graph identity so they too
    // get their current properties when an entry survives in the live structure.
    val snapshotPropByUuid =
        HashMap<String, JsonObject>().apply {
          for (e in WorkflowHistoryDiff.elements(snapshotJson)) {
            val j = JsonObject()
            j.addProperty("Name", e.label)
            j.addProperty("Type", e.type)
            for ((k, v) in e.params) j.addProperty(k, v.take(MAX_VALUE_CHARS))
            put(e.uuid, j)
          }
        }
    // Workflow ghost nodes are keyed by their snapshot uuid (the removed-diff identity). Mark every
    // uuid already present among the live nodes so a removed-but-re-added element is never
    // duplicated
    // and the stroke-through overlay only applies to genuinely absent nodes.
    val liveUuids =
        graphNodes
            .mapNotNull { node ->
              val liveId = node.uuid.removePrefix("id:")
              if (node.uuid.startsWith("id:")) uuidById[liveId] ?: node.uuid else node.uuid
            }
            .toSet()
    target.add(
        "diagram",
        JsonObject().apply {
          addProperty("type", "workflow")
          add(
              "nodes",
              JsonArray().also { arr ->
                graphNodes.forEach { node ->
                  // Live nodes are keyed `id:N`; resolve that numeric id to the snapshot's uuid so
                  // the change events recorded against it still attach.
                  val liveId = node.uuid.removePrefix("id:")
                  val snapshotUuid =
                      liveId.takeIf { node.uuid.startsWith("id:") }?.let { uuidById[it] }
                  val events =
                      snapshotUuid?.let { eventMap[it] }
                          ?: uuidById[node.uuid]?.let { eventMap[it] }
                          ?: eventMap[node.uuid]
                  val created =
                      events?.firstOrNull {
                        it.isJsonObject && it.asJsonObject.string("action") == "added"
                      }
                  val props = snapshotUuid?.let { propsByUuid[it] }
                  arr.add(
                      JsonObject().apply {
                        addProperty("label", node.label)
                        addProperty("type", node.type)
                        addProperty("kind", node.type)
                        addProperty("name", node.label)
                        addProperty("uuid", node.uuid)
                        add("events", events ?: JsonArray())
                        add("created", created ?: JsonNull.INSTANCE)
                        add(
                            "props",
                            props?.let { JsonArray().also { a -> it.forEach { a.add(it) } } }
                                ?: JsonArray())
                        add(
                            "currentProps",
                            currentPropsByGraphId[node.uuid]
                                ?: snapshotUuid?.let { snapshotPropByUuid[it] }
                                ?: JsonObject())
                      })
                }
                // Append the removed "ghost" workflow providers: they no longer exist in the live
                // structure, but the user must still see them stroke-through in the graph and in
                // the
                // timeline. The frontend reads `removed: true` to apply its line-through style.
                removedByUuid.values.take(60).forEach { e ->
                  if (e.uuid in liveUuids) return@forEach
                  val events = eventMap[e.uuid]
                  val created =
                      events?.firstOrNull {
                        it.isJsonObject && it.asJsonObject.string("action") == "added"
                      }
                  val props = propsByUuid[e.uuid]
                  arr.add(
                      JsonObject().apply {
                        addProperty("label", e.label)
                        addProperty("type", e.type)
                        addProperty("kind", e.type)
                        addProperty("name", e.label)
                        addProperty("uuid", e.uuid)
                        addProperty("removed", true)
                        add("events", events ?: JsonArray())
                        add("created", created ?: JsonNull.INSTANCE)
                        add(
                            "props",
                            props?.let { JsonArray().also { a -> it.forEach { a.add(it) } } }
                                ?: JsonArray())
                        add(
                            "currentProps",
                            snapshotPropByUuid[e.uuid]
                                ?: currentPropsByGraphId[e.uuid]
                                ?: JsonObject())
                      })
                }
              })
          add(
              "links",
              JsonArray().also { arr ->
                links.forEach { link ->
                  // Only keep edges whose endpoints are among the rendered nodes, so the frontend
                  // graph stays consistent with the visible node set.
                  if (graphNodes.any { it.uuid == link.fromUuid } &&
                      graphNodes.any { it.uuid == link.toUuid }) {
                    arr.add(
                        JsonObject().apply {
                          addProperty("from", link.fromUuid)
                          addProperty("to", link.toUuid)
                        })
                  }
                }
              })
        })
  }

  /**
   * Keeps the injected context below [MAX_CONTEXT_CHARS]. Oldest entries lose their detail arrays
   * first (their counts and attribution stay), and a truncation flag is added.
   */
  private fun trimToBudget(root: JsonObject): JsonObject {
    if (root.toString().length <= MAX_CONTEXT_CHARS) return root
    val versions = root.getAsJsonArray("versions") ?: return root
    var i = 0
    while (root.toString().length > MAX_CONTEXT_CHARS && i < versions.size() - 1) {
      val entry = versions.get(i).takeIf { it.isJsonObject }?.asJsonObject ?: break
      val changes = entry.getAsJsonObject("changes")
      if (changes != null && !changes.has("detailDropped")) {
        val counts =
            JsonObject().apply {
              addProperty("totalAdded", changes.int("totalAdded"))
              addProperty("totalRemoved", changes.int("totalRemoved"))
              addProperty("totalMoved", changes.int("totalMoved"))
              addProperty("totalChanged", changes.int("totalChanged"))
              addProperty("detailDropped", true)
            }
        entry.add("changes", counts)
      }
      i++
    }
    root.addProperty("contextTruncated", true)
    return root
  }

  // endregion Build

  // region Author resolution

  /**
   * Turns a `[System]` author into `[System(USER)]`: for save backups that FORMCYCLE wrote under
   * its SYSTEM context (which carries no user ID), the probable causing user is looked up in
   * CodBi's AI change log — the entry for the same form whose inference ended just before the
   * backup was saved. This is the sequence when the editor was the AI assistant (the assistant
   * returns the new form state and the frontend then saves it under the SYSTEM context). Falls back
   * to the original `[System]` when no candidate is found, so the value always stays recognisable.
   */
  private fun enrichSystemAuthor(author: String?, formKey: String?, at: String?): String? {
    val raw = author?.trim().orEmpty()
    val username =
        AiAssistantLog.resolveSystemAuthor(CodbiEntities.entityManagerFactory, formKey, at)
    // [System] / System -> attribute the probable causing user, keep [System(...)] shape.
    if (raw.equals("[system]", ignoreCase = true) || raw == "System") {
      return if (username.isNullOrBlank()) raw else "[System($username)]"
    }
    // Bare form-key, e.g. "project-1010": FORMCYCLE stored the project key instead of a user name
    // (save performed outside a real user session). Resolve the probable causing user the same way
    // and return the real user's name so the graph never shows a non-user like "project-1010".
    if (raw.matches(FORM_KEY_ONLY) && username?.isNotBlank() == true) return username
    return raw
  }

  /** A bare CodBi form key like `project-123` (no human display name added). */
  private val FORM_KEY_ONLY = Regex("^project-\\d+$")

  // endregion Author resolution

  // region JSON helpers

  private fun JsonObject.string(key: String): String? =
      get(key)?.takeIf { it.isJsonPrimitive }?.asString

  private fun JsonObject.long(key: String): Long? = get(key)?.takeIf { it.isJsonPrimitive }?.asLong

  private fun JsonObject.int(key: String): Int? = get(key)?.takeIf { it.isJsonPrimitive }?.asInt

  private fun FormHistoryDiff.Node.toJson(): JsonObject =
      JsonObject().apply {
        addProperty("path", path)
        addProperty("name", name)
        addProperty("label", label)
        addProperty("type", kind)
      }

  private fun FormHistoryDiff.Move.toJson(): JsonObject =
      JsonObject().apply {
        addProperty("name", name)
        addProperty("type", kind)
        addProperty("from", from)
        addProperty("to", to)
      }

  private fun FormHistoryDiff.ElementChange.toJson(): JsonObject =
      JsonObject().apply {
        addProperty("path", path)
        addProperty("name", name)
        addProperty("type", kind)
        add(
            "fields",
            JsonArray().also { arr ->
              fields.take(MAX_FIELDS).forEach { f ->
                arr.add(
                    JsonObject().apply {
                      addProperty("attr", f.attr)
                      addProperty("from", f.from)
                      addProperty("to", f.to)
                      addProperty("fromDisplay", f.fromDisplay ?: f.from)
                      addProperty("toDisplay", f.toDisplay ?: f.to)
                    })
              }
            })
      }

  // endregion JSON helpers
}
