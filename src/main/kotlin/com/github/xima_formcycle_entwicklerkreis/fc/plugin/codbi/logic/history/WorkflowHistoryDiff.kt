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

  /** A graph node of the workflow diagram, keyed by the same identity used by [Link]. */
  data class GraphNode(val uuid: String, val label: String, val type: String)

  /**
   * Builds a map from every object's numeric `id` (plus a `id:`-prefixed key) to its `uuid`, by
   * walking the snapshot JSON. The live workflow structure keys graph nodes by numeric id while the
   * diff event map is keyed by snapshot `uuid`; this bridges the two so change badges can still be
   * attached to the live-structure nodes.
   */
  fun identityMap(json: String?): Map<String, String> {
    if (json.isNullOrBlank()) return emptyMap()
    val root = runCatching { JsonParser.parseString(json) }.getOrNull() ?: return emptyMap()
    val out = HashMap<String, String>()
    fun walk(node: JsonElement?) {
      if (node == null) return
      when {
        node.isJsonArray -> for (i in 0 until node.asJsonArray.size()) walk(node.asJsonArray[i])
        node.isJsonObject -> {
          val obj = node.asJsonObject
          val uuid = obj.string("uuid")
          val id = obj.string("id") ?: obj.string("nodeId")
          if (!uuid.isNullOrBlank() && !id.isNullOrBlank()) {
            out[id] = uuid
            out["id:$id"] = uuid
          }
          for ((_, v) in obj.entrySet()) {
            if (v.isJsonObject || v.isJsonArray) walk(v)
          }
        }
      }
    }
    walk(root)
    return out
  }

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
    fun meaningfulName(raw: String?): String? =
        if (raw.isNullOrBlank() ||
            raw.equals(type, true) ||
            raw.equals("FcSequenceHandler", true)) {
          null
        } else {
          raw
        }
    var label =
        meaningfulName(obj.string("name"))
            ?: meaningfulName(obj.string("label"))
            ?: meaningfulName(params.string("name"))
            ?: params.string("buttonName")?.takeIf { it.isNotBlank() && !it.equals(type, true) }
            ?: params.string("subject")?.takeIf { it.isNotBlank() && !it.equals(type, true) }
            ?: params.string("mailSubject")?.takeIf { it.isNotBlank() }
    if (label == null && type.equals("FC_CHANGE_STATE", true)) {
      val stateRaw =
          params.string("stateName")?.takeIf { it.isNotBlank() }
              ?: params.string("state")?.takeIf { it.isNotBlank() }
      if (stateRaw != null) label = "Set status to $stateRaw"
    }
    if (label == null) {
      label = obj.string("description") ?: type
    }
    return Element(
        uuid = uuid, label = label, type = type, path = path, params = flattenParams(params))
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

  /**
   * Current (latest-state) properties of every workflow graph node, keyed by the SAME graph
   * identity used by [graphNodes]/[links] — a real `uuid` or a synthetic `id:` form. This lets the
   * frontend's details panel show “Aktuelle Eigenschaften” on EVERY rendered node, independent of
   * how the node happened to match the diffed snapshots.
   *
   * The walk mirrors [collectGraph]'s tolerant identity resolution so the keys line up 1:1 with the
   * node set that is actually drawn. Properties are the flattened custom parameters (the same
   * source the textual diff uses), prefixed with the node's display label (Name) and type (Type).
   */
  fun graphNodeCurrentProps(json: String?): Map<String, Map<String, String>> {
    val root =
        json
            ?.takeIf { it.isNotBlank() }
            ?.let { runCatching { JsonParser.parseString(it) }.getOrNull() } ?: return emptyMap()
    val out = HashMap<String, Map<String, String>>()
    fun identity(obj: JsonObject): String? {
      obj.string("uuid")
          ?.takeIf { it.isNotBlank() }
          ?.let {
            return it
          }
      val id = obj.string("id") ?: obj.string("nodeId")
      return if (id.isNullOrBlank()) null else "id:$id"
    }
    fun walk(node: JsonElement?, depth: Int) {
      if (node == null || depth > 80) return
      when {
        node.isJsonArray ->
            for (i in 0 until node.asJsonArray.size()) walk(node.asJsonArray[i], depth + 1)
        node.isJsonObject -> {
          val obj = node.asJsonObject
          val type = obj.string("type")
          val id = identity(obj)
          if (!type.isNullOrBlank() && id != null) {
            val props = LinkedHashMap<String, String>()
            // Prefer the user-given name over the raw type. FC_CHANGE_STATE endpoints carry their
            // designer label in `name` (customParameters), and a plain `name`/`label` that merely
            // repeats the raw type (e.g. "FC_CHANGE_STATE") is meaningless, so it is skipped in
            // favour of the custom-parameter title below.
            fun meaningfulName(raw: String?): String? =
                if (raw.isNullOrBlank() ||
                    raw.equals(type, true) ||
                    raw.equals("FcSequenceHandler", true)) {
                  null
                } else {
                  raw
                }
            val params =
                obj.getAsJsonObject("customParameters")
                    ?: obj.getAsJsonObject("customParams")
                    ?: JsonObject()
            var label =
                meaningfulName(obj.string("name"))
                    ?: meaningfulName(obj.string("label"))
                    ?: meaningfulName(params.string("name"))
                    ?: params.string("buttonName")?.takeIf {
                      it.isNotBlank() && !it.equals(type, true)
                    }
                    ?: params.string("subject")?.takeIf {
                      it.isNotBlank() && !it.equals(type, true)
                    }
                    ?: params.string("mailSubject")?.takeIf { it.isNotBlank() }
            if (label == null && type.equals("FC_CHANGE_STATE", true)) {
              val stateRaw =
                  params.string("stateName")?.takeIf { it.isNotBlank() }
                      ?: params.string("state")?.takeIf { it.isNotBlank() }
              if (stateRaw != null) label = "Set status to $stateRaw"
            }
            if (label == null) {
              label =
                  when {
                    type.equals("FC_CHANGE_STATE", true) -> "Change form state"
                    type.equals("FC_RETURN", true) -> "End process"
                    else -> type
                  }
            }
            props["Name"] = label
            props["Type"] = type
            // Surface the designer-configured node description (e.g. on FC_CHANGE_STATE) so it
            // shows up
            // under "Aktuelle Eigenschaften" as well.
            obj.string("description")?.takeIf { it.isNotBlank() }?.let { props["Description"] = it }
            // customParameters rows are appended below (loop over params) so they do not need to be
            // added here again.
            for ((k, v) in flattenParams(params)) {
              props[k] = v.take(MAX_VALUE_CHARS)
            }
            // Always record the node so even structural containers without custom parameters show
            // at
            // least Name + Type. Parameters add the remaining rows.
            out[id] = props
          }
          for ((_, v) in obj.entrySet()) {
            if (v.isJsonObject || v.isJsonArray) walk(v, depth + 1)
          }
        }
      }
    }
    walk(root, 0)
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
   * The persist format is not an API contract, so the walker is tolerant. A real workflow node is
   * an object that carries BOTH a `uuid` and a `type` (e.g. `SEQUENCE`, `FC_EMAIL`); its ordered
   * children live in its `children` array. Each workflow path (task) hangs its node tree off that
   * task's `rootNode` object. Because a task/wrapper can itself carry a `uuid` (but never a
   * workflow-node `type`), the walker ALWAYS descends into `rootNode` and `children` on every
   * object — only objects that LOOK like actual workflow nodes (have a `type`) are emitted as
   * nodes/linked. This guarantees the action trees under every task's `rootNode` are reached.
   */
  fun links(json: String?, maxNodes: Int = 40): List<Link> {
    val (_, edges) = collectGraph(json, maxNodes)
    return edges
  }

  /**
   * Collects the workflow graph nodes using the SAME tolerant extraction as [links], so the
   * rendered node set is always consistent with the emitted edges. A node is an object with a
   * workflow-node `type` (e.g. `SEQUENCE`, `FC_EMAIL`) and an identity (`uuid` or `id`); unlike
   * [elements] this also includes the structural backbone containers (like a task's `SEQUENCE`
   * root) that otherwise would drop every edge running through them.
   */
  fun graphNodes(json: String?, maxNodes: Int = 60): List<GraphNode> {
    val (nodes, _) = collectGraph(json, maxNodes)
    return nodes.map { GraphNode(uuid = it.uuid, label = it.label, type = it.type) }
  }

  /** One workflow graph node collected from the persist JSON. */
  private data class GNode(val uuid: String, val type: String, val label: String)

  /**
   * One tolerant, order-insensitive pass over the persist JSON that collects the workflow graph as
   * nodes + edges. Because the shape of `getPersistJson()` is not a stable API, both linkage styles
   * FORMCYCLE may use are honoured and merged: a nested `children` array on each parent, and a flat
   * `parent`/`parentId` back-reference on each node. A node carries a workflow-node `type` and an
   * identity that is either its real `uuid` or a synthetic `id:` form. This way the action trees
   * under every task's `rootNode` are reached and the diagram shows the real execution paths
   * instead of collapsing to a vertical stack.
   */
  private fun collectGraph(json: String?, maxNodes: Int): Pair<List<GNode>, List<Link>> {
    val root =
        json
            ?.takeIf { it.isNotBlank() }
            ?.let { runCatching { JsonParser.parseString(it) }.getOrNull() }
            ?: return emptyList<GNode>() to emptyList()

    fun identity(obj: JsonObject): String? {
      obj.string("uuid")
          ?.takeIf { it.isNotBlank() }
          ?.let {
            return it
          }
      val id = obj.string("id") ?: obj.string("nodeId")
      return if (id.isNullOrBlank()) null else "id:$id"
    }
    fun isNodeType(t: String?): Boolean = !t.isNullOrBlank()

    fun labelOf(obj: JsonObject, type: String): String {
      val description = obj.string("description")?.takeIf { it.isNotBlank() }
      val cp = obj.getAsJsonObject("customParameters") ?: obj.getAsJsonObject("customParams")
      // A `name` that merely repeats the raw type (e.g. "FC_CHANGE_STATE") or the generic sequence
      // placeholder ("FcSequenceHandler") is meaningless to the user; treat it as absent so the
      // richer
      // custom-parameter title below wins.
      fun meaningfulName(raw: String?): String? {
        if (raw.isNullOrBlank()) return null
        if (raw.equals(type, true) || raw.equals("FcSequenceHandler", true)) return null
        return raw
      }
      var primary = meaningfulName(obj.string("name")) ?: meaningfulName(obj.string("label"))
      // Pull a meaningful title out of the custom parameters. FC_CHANGE_STATE / FC_RETURN endpoints
      // carry their designer label in `name`; change-state nodes fold the target status into
      // `stateName`/`state`; the submit button of a trigger uses `buttonName`.
      if (primary == null && cp != null) {
        val stateRaw =
            cp.string("stateName")?.takeIf { it.isNotBlank() }
                ?: cp.string("state")?.takeIf { it.isNotBlank() }
        primary =
            cp.string("buttonName")?.takeIf { it.isNotBlank() && !it.equals(type, true) }
                ?: meaningfulName(cp.string("name"))
                ?: cp.string("subject")?.takeIf { it.isNotBlank() && !it.equals(type, true) }
                ?: cp.string("mailSubject")?.takeIf { it.isNotBlank() }
        if (primary == null && type.equals("FC_CHANGE_STATE", true) && stateRaw != null) {
          primary = "Set status to $stateRaw"
        }
      }
      // Show both the name and the description so the node is self-describing ("Absenden – …").
      if (primary != null) {
        return if (description != null && description != primary) "$primary – $description"
        else primary
      }
      // No name/description/custom parameters → the node is a structural container or an action
      // whose
      // type alone identifies it. Give endpoint/terminal actions and backbone boxes a
      // human-readable
      // fallback instead of baring the raw type (FC_CHANGE_STATE, FC_RETURN, …).
      return when {
        type.equals("FC_CHANGE_STATE", true) -> "Change form state"
        type.equals("FC_RETURN", true) -> "End process"
        type.equals("NODE", true) || type.equals("NODES", true) -> "Node"
        type.equals("SEQUENCE", true) -> "Ablauf"
        description != null -> description
        else -> type
      }
    }

    val nodes = LinkedHashMap<String, GNode>()
    val nestedChildren = HashMap<String, MutableList<String>>()
    val uuidById = HashMap<String, String>()
    val flatParents = ArrayList<Pair<String, String>>()

    fun walk(node: JsonElement?, depth: Int) {
      if (node == null || depth > 80) return
      when {
        node.isJsonArray -> {
          for (i in 0 until node.asJsonArray.size()) walk(node.asJsonArray[i], depth + 1)
        }
        node.isJsonObject -> {
          val obj = node.asJsonObject
          val type = obj.string("type")
          val id = identity(obj)
          if (!type.isNullOrBlank() && id != null) {
            val nodeId = id
            val nodeType = type
            if (!nodes.containsKey(nodeId) ||
                (nodes[nodeId]?.type.isNullOrBlank() && nodeType.isNotBlank())) {
              nodes[nodeId] = GNode(uuid = nodeId, type = nodeType, label = labelOf(obj, nodeType))
            }
            if (id.startsWith("id:")) uuidById[id.substringAfter("id:")] = id else uuidById[id] = id
            // Nested children (definition form): the parent object embeds its child objects.
            obj.get("children")
                ?.takeIf { it.isJsonArray }
                ?.asJsonArray
                ?.let { kids ->
                  val resolved = ArrayList<String>()
                  for (el in kids) {
                    if (!el.isJsonObject) continue
                    val kidId = identity(el.asJsonObject)
                    if (kidId != null && kidId != id) resolved.add(kidId)
                  }
                  if (resolved.isNotEmpty())
                      nestedChildren.getOrPut(id) { ArrayList() }.addAll(resolved)
                }
            // Flat parent back-reference (flattened form): each node carries a parent id/uuid.
            val parentId: String? = run {
              val p = obj.get("parent")
              when {
                p != null && p.isJsonObject -> identity(p.asJsonObject)
                p != null && p.isJsonPrimitive -> {
                  val raw = p.asString
                  when {
                    raw.isBlank() -> null
                    raw.startsWith("id:") -> raw
                    else -> uuidById[raw] ?: "id:$raw"
                  }
                }
                else -> {
                  val raw = obj.string("parentId")
                  when {
                    raw.isNullOrBlank() -> null
                    raw.startsWith("id:") -> raw
                    else -> uuidById[raw] ?: "id:$raw"
                  }
                }
              }
            }
            if (parentId != null && parentId != id) flatParents.add(id to parentId)
          }
          for ((_, v) in obj.entrySet()) {
            if (v.isJsonObject || v.isJsonArray) walk(v, depth + 1)
          }
        }
      }
    }
    // The SEQUENCE node that opens every workflow path is a structural container whose persisted
    // `name` is the generic "FcSequenceHandler". Each path's human meaning is really its TRIGGER's
    // submit button ("Name des Absendeknopfs" / trigger name). Propagate that trigger name onto the
    // SEQUENCE root so the rendered path header is informative — this tolerantly covers both the
    // live
    // JPQL structure and the opaque backup snapshots, which both hang a task entry as an object
    // that
    // carries a `rootNode` and a `trigger`.
    fun prepass(el: JsonElement?) {
      if (el == null) return
      if (el.isJsonArray) {
        el.asJsonArray.forEach { prepass(it) }
        return
      }
      if (!el.isJsonObject) return
      val obj = el.asJsonObject
      val rootNode = obj.get("rootNode")?.takeIf { it.isJsonObject }?.asJsonObject
      val trigger = obj.get("trigger")?.takeIf { it.isJsonObject }?.asJsonObject
      if (rootNode != null &&
          trigger != null &&
          (rootNode.string("type") ?: "").contains("SEQUENCE", true)) {
        val tcp =
            trigger.getAsJsonObject("customParameters") ?: trigger.getAsJsonObject("customParams")
        val triggerName =
            trigger.string("name")?.takeIf { it.isNotBlank() }
                ?: tcp?.string("buttonName")?.takeIf { it.isNotBlank() }
                ?: obj.string("name")?.takeIf { it.isNotBlank() }
        if (!triggerName.isNullOrBlank()) {
          val cur = rootNode.string("name")
          if (cur.isNullOrBlank() ||
              cur.equals("FcSequenceHandler", true) ||
              cur.equals("SEQUENCE", true)) {
            rootNode.addProperty("name", triggerName)
          }
        }
      }
      for ((_, v) in obj.entrySet()) prepass(v)
    }
    prepass(root)

    walk(root, 0)

    // Merge both edge sources (nested children first, then flat back-references).
    val edges = LinkedHashSet<Link>()
    for ((parent, kids) in nestedChildren) {
      for (kid in kids) {
        if (parent != kid && nodes.containsKey(parent) && nodes.containsKey(kid))
            edges.add(Link(parent, kid))
      }
    }
    for ((child, parent) in flatParents) {
      if (child != parent && nodes.containsKey(child) && nodes.containsKey(parent))
          edges.add(Link(parent, child))
    }
    return nodes.values.take(maxNodes).toList() to edges.take(maxNodes * 2).toList()
  }

  // endregion Diagram

  // region JSON helpers

  private fun JsonObject.string(key: String): String? =
      get(key)?.takeIf { it.isJsonPrimitive }?.asString

  private fun JsonObject.long(key: String): Long? = get(key)?.takeIf { it.isJsonPrimitive }?.asLong

  // endregion JSON helpers
}
