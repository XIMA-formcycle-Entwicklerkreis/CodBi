package com.github.xima_formcycle_entwicklerkreis.fc.plugin.codbi.logic.history

import com.google.gson.JsonElement
import com.google.gson.JsonObject
import com.google.gson.JsonParser
import java.util.TreeMap

/**
 * Tolerant diff of FORMCYCLE workflow snapshots.
 *
 * The exact shape of a `WorkflowVersionBackup.getPersistJson()` payload is not part of the public
 * API contract, so [elements] does not assume a fixed schema: it walks the JSON tree and collects
 * every object that LOOKS like a workflow element (a `uuid` plus a `FC_*`/dotted `type`, or a
 * `customParameters`/`customParams` object). References such as `{"uuid":"…","entityClass":"…"}`
 * are ignored because they carry neither marker.
 *
 * Elements are matched by `uuid` first and by `type + label` second; `customParameters` are
 * compared as a flattened, order-insensitive key/value map so only real property changes are
 * reported.
 *
 * @since 1.1.0
 */
object WorkflowHistoryDiff {

  data class Element(
      val uuid: String,
      val label: String,
      val type: String,
      val path: String,
      val params: Map<String, String>
  )

  data class FieldDelta(val attr: String, val from: String?, val to: String?)

  data class ElementChange(
      val label: String,
      val type: String,
      val uuid: String,
      val fields: List<FieldDelta>
  )

  data class Result(
      val added: List<Element>,
      val removed: List<Element>,
      val changed: List<ElementChange>,
      val unchanged: Int,
      val warning: String? = null
  ) {
    val changeCount: Int
      get() = added.size + removed.size + changed.size
  }

  /** One line of the workflow diagram handed to the frontend. */
  data class DiagramLine(val depth: Int, val label: String, val type: String, val uuid: String)

  /** A parent→child edge of the workflow node tree, referenced by the nodes' `uuid`s. */
  data class Link(val fromUuid: String, val toUuid: String)

  private const val MAX_VALUE_CHARS = 220

  // region Extraction

  /** Collects every workflow element contained in [json], de-duplicated by uuid. */
  fun elements(json: String?): List<Element> {
    if (json.isNullOrBlank()) return emptyList()
    val root =
        try {
          JsonParser.parseString(json)
        } catch (_: Exception) {
          return emptyList()
        }
    val byUuid = LinkedHashMap<String, Element>()
    fun walk(node: JsonElement?, path: String, depth: Int) {
      if (node == null || depth > 40) return
      when {
        node.isJsonArray -> {
          val arr = node.asJsonArray
          for (i in 0 until arr.size()) walk(arr.get(i), path, depth + 1)
        }
        node.isJsonObject -> {
          val obj = node.asJsonObject
          val asElement = elementOf(obj, path)
          if (asElement != null) {
            val existing = byUuid[asElement.uuid]
            // Keep the occurrence that actually carries parameters (definitions beat references).
            if (existing == null || (existing.params.isEmpty() && asElement.params.isNotEmpty())) {
              byUuid[asElement.uuid] = asElement
            }
            return
          }
          for ((key, value) in obj.entrySet()) {
            walk(value, if (path.isBlank()) key else "$path / $key", depth + 1)
          }
        }
      }
    }
    walk(root, "", 0)
    return byUuid.values.toList()
  }

  private fun elementOf(obj: JsonObject, path: String): Element? {
    val uuid = obj.string("uuid") ?: return null
    val type = obj.string("type").orEmpty()
    val hasParams = obj.has("customParameters") || obj.has("customParams")
    val looksLikeType = type.startsWith("FC_") || type.contains(".")
    if (!hasParams && !looksLikeType) return null
    if (type.isBlank() && !hasParams) return null
    val params =
        obj.getAsJsonObject("customParameters")
            ?: obj.getAsJsonObject("customParams")
            ?: JsonObject()
    return Element(
        uuid = uuid,
        label = obj.string("name") ?: obj.string("description") ?: obj.string("label") ?: type,
        type = type,
        path = path,
        params = flattenParams(params))
  }

  /** Flattens a custom-parameters object to `path -> canonical value`. */
  private fun flattenParams(params: JsonObject): Map<String, String> {
    val out = TreeMap<String, String>()
    fun walk(node: JsonElement?, path: String, depth: Int) {
      if (node == null || depth > 6) return
      when {
        node.isJsonObject -> {
          for ((k, v) in node.asJsonObject.entrySet()) {
            walk(v, if (path.isBlank()) k else "$path.$k", depth + 1)
          }
        }
        node.isJsonArray -> out[path] = canonical(node)
        node.isJsonPrimitive -> out[path] = canonical(node)
        else -> {}
      }
    }
    walk(params, "", 0)
    return out
  }

  private fun canonical(value: JsonElement?): String {
    if (value == null || value.isJsonNull) return "null"
    return if (value.isJsonPrimitive) {
      if (value.asJsonPrimitive.isString) value.asString else value.toString()
    } else {
      // Order-insensitive for arrays/objects.
      value.toString()
    }
  }

  // endregion Extraction

  // region Diff

  fun diff(beforeJson: String?, afterJson: String?): Result {
    if (beforeJson.isNullOrBlank() || afterJson.isNullOrBlank()) {
      return Result(
          added = emptyList(),
          removed = emptyList(),
          changed = emptyList(),
          unchanged = 0,
          warning = "workflow snapshot for the compared state is missing")
    }
    val before = elements(beforeJson)
    val after = elements(afterJson)
    if (before.isEmpty() && after.isEmpty()) {
      return Result(
          added = emptyList(),
          removed = emptyList(),
          changed = emptyList(),
          unchanged = 0,
          warning = "workflow snapshots contained no recognisable elements")
    }
    val oldByUuid = before.associateBy { it.uuid }
    val used = HashSet<String>()
    val added = ArrayList<Element>()
    val changed = ArrayList<ElementChange>()
    var unchanged = 0

    for (new in after) {
      val old = oldByUuid[new.uuid]
      if (old == null) {
        added.add(new)
        continue
      }
      used.add(old.uuid)
      val fields = fieldDeltas(old, new)
      if (fields.isEmpty()) unchanged++
      else changed.add(ElementChange(new.label, new.type, new.uuid, fields))
    }
    val removed = before.filter { it.uuid !in used }
    return Result(added = added, removed = removed, changed = changed, unchanged = unchanged)
  }

  private fun fieldDeltas(old: Element, new: Element): List<FieldDelta> {
    val out = ArrayList<FieldDelta>()
    if (old.type != new.type)
        out.add(FieldDelta("type", old.type.ifBlank { null }, new.type.ifBlank { null }))
    if (old.label != new.label) {
      out.add(FieldDelta("name", old.label.ifBlank { null }, new.label.ifBlank { null }))
    }
    val keys = LinkedHashSet<String>()
    keys.addAll(old.params.keys)
    keys.addAll(new.params.keys)
    for (key in keys) {
      val from = old.params[key]
      val to = new.params[key]
      if (from == to) continue
      out.add(FieldDelta("customParameters.$key", truncate(from), truncate(to)))
    }
    return out
  }

  private fun truncate(value: String?): String? {
    if (value == null) return null
    return value.replace(Regex("\\s+"), " ").trim().take(MAX_VALUE_CHARS).ifBlank { null }
  }

  // endregion Diff

  // region Diagram

  /** A flat, readable preview of the workflow elements (type + label) for the report diagram. */
  fun diagramLines(json: String?, maxNodes: Int = 40): List<DiagramLine> {
    return elements(json).take(maxNodes).map { e ->
      DiagramLine(depth = 0, label = e.label, type = e.type, uuid = e.uuid)
    }
  }

  /**
   * Extracts the parent→child edges of the workflow node tree from a persisted `getPersistJson()`
   * payload, returned as uuid pairs.
   *
   * The persist format is not an API contract, so the walker is tolerant: any object that carries a
   * `uuid` is treated as a node; a node's ordered children live in its `children` array (nested
   * node objects) and each task's node tree hangs off that task's `rootNode` object. The walker
   * descends into both regardless of the surrounding wrapper objects, and de-duplicates the
   * resulting edges. It deliberately does NOT reuse [elements] (which short-circuits once an object
   * looks like an element), because the workflow nodes are nested and must be traversed to the
   * leaves.
   */
  fun links(json: String?, maxNodes: Int = 40): List<Link> {
    if (json.isNullOrBlank()) return emptyList()
    val root =
        try {
          JsonParser.parseString(json)
        } catch (_: Exception) {
          return emptyList()
        }
    val out = LinkedHashSet<Link>()
    val seenNodes = HashSet<String>()

    fun walk(node: JsonElement?, depth: Int) {
      if (node == null || depth > 60) return
      when {
        node.isJsonArray -> {
          val arr = node.asJsonArray
          for (i in 0 until arr.size()) walk(arr.get(i), depth + 1)
        }
        node.isJsonObject -> {
          val obj = node.asJsonObject
          val uuid = obj.string("uuid")
          val children = obj.get("children")?.takeIf { it.isJsonArray }?.asJsonArray
          if (uuid != null && !seenNodes.contains(uuid)) {
            seenNodes.add(uuid)
            children?.forEach { child ->
              if (child.isJsonObject) {
                val childUuid = child.asJsonObject.string("uuid")
                if (childUuid != null && childUuid != uuid) {
                  out.add(Link(uuid, childUuid))
                }
                walk(child, depth + 1)
              }
            }
          } else {
            // Non-node container (e.g. a workflow task) — descend into its node tree and the
            // node tree of any nested wrapper.
            obj.get("rootNode")?.takeIf { it.isJsonObject }?.let { walk(it, depth + 1) }
            children?.forEach { walk(it, depth + 1) }
            for ((_, value) in obj.entrySet()) {
              if (value.isJsonObject || value.isJsonArray) walk(value, depth + 1)
            }
          }
        }
      }
    }
    walk(root, 0)
    return out.take(maxNodes).toList()
  }

  // endregion Diagram

  // region JSON helpers

  private fun JsonObject.string(key: String): String? =
      get(key)?.takeIf { it.isJsonPrimitive }?.asString

  private fun JsonObject.long(key: String): Long? = get(key)?.takeIf { it.isJsonPrimitive }?.asLong

  // endregion JSON helpers
}
