package com.github.xima_formcycle_entwicklerkreis.fc.plugin.codbi.logic.history

import com.alibaba.fastjson.JSON
import com.alibaba.fastjson.JSONArray
import com.alibaba.fastjson.JSONObject

/**
 * Pure, side-effect-free diff of two FORMCYCLE form persist documents (the JSON returned by
 * `FormVersionAPI.getFormAsJSON`).
 *
 * The form JSON is a flat `items` array; nesting is expressed twice (a child's
 * `properties.parentid` and a container's `properties.elements` list). [flatten] rebuilds the tree
 * from both sources and computes a human-readable `path` ("Seite 1 / Container / Feld E-Mail"),
 * which is what the report and the AI talk about.
 *
 * Matching is by technical element `name` first (unique per form version via the `(form_version_id,
 * alias)` constraint), then by `uuid`, then by internal `id`. A match with a changed name is
 * reported as a `name` field delta, so a rename does not degenerate into remove+add.
 *
 * @since 1.1.0
 */
object FormHistoryDiff {

  /** One element of a form version, enriched with its tree position. */
  data class Node(
      val ref: String,
      val name: String,
      val label: String,
      val kind: String,
      val parentRef: String?,
      val depth: Int,
      val path: String,
      val props: JSONObject
  )

  /**
   * One changed attribute of a matched element. [from]/[to] are the raw (truncated) values;
   * [fromDisplay]/[toDisplay] are human-readable summaries — the UI shows them in a diff table and
   * the assistant must use them instead of dumping JSON.
   */
  data class FieldDelta(
      val attr: String,
      val from: String?,
      val to: String?,
      val fromDisplay: String? = null,
      val toDisplay: String? = null
  )

  /** A matched element whose attributes changed. */
  data class ElementChange(
      val path: String,
      val name: String,
      val kind: String,
      val fields: List<FieldDelta>
  )

  /** A matched element that moved to a different parent. */
  data class Move(val name: String, val kind: String, val from: String, val to: String)

  data class Result(
      val added: List<Node>,
      val removed: List<Node>,
      val moved: List<Move>,
      val changed: List<ElementChange>,
      val unchanged: Int
  ) {
    val changeCount: Int
      get() = added.size + removed.size + moved.size + changed.size
  }

  /**
   * One line of the tree diagram handed to the frontend. [parentIndex] is the INDEX of the parent
   * in the returned list (null for a root), which lets the frontend draw real edges in an SVG tree.
   */
  data class TreeLine(
      val depth: Int,
      val label: String,
      val kind: String,
      val name: String?,
      /**
       * Full tree path ("Seite 1 / Container / Feld"), used as the event key when name is blank.
       */
      val path: String,
      val parentIndex: Int? = null,
      /** Displayable current properties (attribute → human-readable value) of the node. */
      val props: Map<String, String> = emptyMap()
  )

  /**
   * Attributes that never count as a user-visible change: internal ids, the nesting declarations
   * (handled structurally) and the element's technical name (reported as its own delta).
   */
  private val STRUCTURAL_KEYS =
      setOf(
          "id",
          "uuid",
          "parentid",
          "elements",
          "name",
          "itemid",
          "itemId",
          "baseid",
          "baseId",
          // Volatile bookkeeping written by the designer on every save.
          "changed",
          "dirty",
          "isexpanded",
          "expanded",
          "collapsed")

  /** Maximum characters of a value echoed into a delta (long HTML is reduced to text/excerpt). */
  private const val MAX_VALUE_CHARS = 300

  /** Maximum plain-text excerpt of a rich-text (`rtevalue`) change. */
  private const val MAX_TEXT_EXCERPT = 200

  // region Flatten

  /** Rebuilds every element of [formJson] in document order, with parent path and depth. */
  fun flatten(formJson: JSONObject?): List<Node> {
    val items = formJson?.getJSONArray("items") ?: return emptyList()
    val byId = HashMap<String, JSONObject>()
    val byName = HashMap<String, JSONObject>()
    val all = ArrayList<JSONObject>(items.size)
    for (i in 0 until items.size) {
      val item = items.getJSONObject(i) ?: continue
      val props = item.getJSONObject("properties") ?: continue
      all.add(item)
      props.getString("id")?.takeIf { it.isNotBlank() }?.let { byId[it] = item }
      props.getString("name")?.takeIf { it.isNotBlank() }?.let { byName.putIfAbsent(it, item) }
    }

    // parentRef per element ref: explicit parentid wins, otherwise the enclosing elements list.
    val parentOf = HashMap<String, String>()
    for (item in all) {
      val props = item.getJSONObject("properties") ?: continue
      val self = refOf(props) ?: continue
      props
          .getString("parentid")
          ?.takeIf { it.isNotBlank() }
          ?.let { parentOf.putIfAbsent(self, it) }
    }
    for (item in all) {
      val props = item.getJSONObject("properties") ?: continue
      val container = refOf(props) ?: continue
      val children = props.getJSONArray("elements") ?: continue
      for (i in 0 until children.size) {
        val childRef = children.getString(i) ?: continue
        val childItem = byId[childRef] ?: byName[childRef] ?: continue
        val childProps = childItem.getJSONObject("properties") ?: continue
        val child = refOf(childProps) ?: continue
        parentOf.putIfAbsent(child, container)
      }
    }

    val refToItem = HashMap<String, JSONObject>()
    for (item in all) {
      val props = item.getJSONObject("properties") ?: continue
      refOf(props)?.let { refToItem[it] = item }
    }

    val out = ArrayList<Node>(all.size)
    for (item in all) {
      val props = item.getJSONObject("properties") ?: continue
      val ref = refOf(props) ?: continue
      val (path, depth) = pathOf(ref, parentOf, refToItem)
      out.add(
          Node(
              ref = ref,
              name = props.getString("name").orEmpty(),
              label = labelOf(props),
              kind =
                  item.getString("className").orEmpty().ifBlank {
                    props.getString("type").orEmpty()
                  },
              parentRef = parentOf[ref],
              depth = depth,
              path = path,
              props = props))
    }
    return out
  }

  private fun refOf(props: JSONObject): String? {
    val id = props.getString("id").orEmpty()
    if (id.isNotBlank()) return id
    val name = props.getString("name").orEmpty()
    return name.ifBlank { null }
  }

  /** Resolves the ancestor chain (cycle-safe) to `"Page / Container / Element"` + depth. */
  private fun pathOf(
      ref: String,
      parentOf: Map<String, String>,
      refToItem: Map<String, JSONObject>
  ): Pair<String, Int> {
    val names = ArrayList<String>()
    var current: String? = ref
    val seen = HashSet<String>()
    while (current != null && seen.add(current)) {
      val props = refToItem[current]?.getJSONObject("properties")
      if (props != null) names.add(0, labelOf(props))
      current = parentOf[current]
    }
    if (names.isEmpty()) return ref to 0
    return names.joinToString(" / ") to (names.size - 1)
  }

  /** The most meaningful display label of an element, with HTML reduced to text. */
  fun labelOf(props: JSONObject): String {
    for (key in LABEL_KEYS) {
      val value = props.get(key) ?: continue
      val text = textOf(value)
      if (text.isNotBlank()) return text
    }
    return props.getString("name").orEmpty()
  }

  private val LABEL_KEYS =
      listOf("label", "legend", "caption", "title", "text", "rtevalue", "name", "id")

  // endregion Flatten

  // region Diff

  /**
   * Computes the delta from [before] to [after]. Either side may be `null` (the first version, or a
   * version whose JSON could not be loaded) — then every element is reported as added/removed.
   */
  fun diff(before: JSONObject?, after: JSONObject?): Result {
    val oldNodes = flatten(before)
    val newNodes = flatten(after)

    val used = HashSet<String>()
    val matched = ArrayList<Pair<Node, Node>>()
    val added = ArrayList<Node>()
    val removed = ArrayList<Node>()

    // Pass 1 — technical name (unique per version, the most reliable identity).
    val byName = HashMap<String, MutableList<Node>>()
    for (n in oldNodes) if (n.name.isNotBlank()) byName.getOrPut(n.name) { ArrayList() }.add(n)
    val unmatchedNew = ArrayList<Node>()
    for (n in newNodes) {
      val candidates = byName[n.name].orEmpty()
      val old = candidates.firstOrNull { it.ref !in used }
      if (n.name.isNotBlank() && old != null) {
        used.add(old.ref)
        matched.add(old to n)
      } else {
        unmatchedNew.add(n)
      }
    }

    // Pass 2 — uuid / id (catches renames; the element keeps its identity).
    val remainingOld = oldNodes.filter { it.ref !in used }
    val byUuid = remainingOld.groupBy { uuidOf(it.props) }.filterKeys { it.isNotBlank() }
    val byRef = remainingOld.associateBy { it.ref }
    val stillNew = ArrayList<Node>()
    for (n in unmatchedNew) {
      val uuid = uuidOf(n.props)
      val old = byUuid[uuid].orEmpty().firstOrNull { it.ref !in used } ?: byRef[n.ref]
      if (old != null && old.ref !in used) {
        used.add(old.ref)
        matched.add(old to n)
      } else {
        stillNew.add(n)
      }
    }
    added.addAll(stillNew)
    removed.addAll(oldNodes.filter { it.ref !in used })

    // Pass 3 — attribute comparison on the matched pairs.
    val changed = ArrayList<ElementChange>()
    val moved = ArrayList<Move>()
    var unchanged = 0
    for ((old, new) in matched) {
      val fields = fieldDeltas(old, new)
      if (old.path != new.path) {
        moved.add(Move(new.name.ifBlank { new.label }, new.kind, old.path, new.path))
      }
      if (fields.isNotEmpty()) {
        changed.add(
            ElementChange(path = new.path, name = new.name, kind = new.kind, fields = fields))
      } else {
        unchanged++
      }
    }
    return Result(
        added = added, removed = removed, moved = moved, changed = changed, unchanged = unchanged)
  }

  /** Attribute-level deltas between two matched elements (name and tree position excluded). */
  private fun fieldDeltas(old: Node, new: Node): List<FieldDelta> {
    val out = ArrayList<FieldDelta>()
    if (old.name != new.name) {
      out.add(
          FieldDelta(
              "name",
              old.name.ifBlank { null },
              new.name.ifBlank { null },
              old.name.ifBlank { null },
              new.name.ifBlank { null }))
    }
    if (old.kind != new.kind) {
      out.add(
          FieldDelta(
              "className",
              old.kind.ifBlank { null },
              new.kind.ifBlank { null },
              old.kind.ifBlank { null },
              new.kind.ifBlank { null }))
    }

    val keys = LinkedHashSet<String>()
    keys.addAll(old.props.keys)
    keys.addAll(new.props.keys)
    for (key in keys) {
      if (key in STRUCTURAL_KEYS) continue
      val from = old.props.get(key)
      val to = new.props.get(key)
      if (sameValue(from, to)) continue
      if (key == "rtevalue") {
        val fromText = textOf(from).take(MAX_TEXT_EXCERPT).ifBlank { null }
        val toText = textOf(to).take(MAX_TEXT_EXCERPT).ifBlank { null }
        out.add(FieldDelta("rtevalue", fromText, toText, fromText, toText))
      } else {
        out.add(
            FieldDelta(
                key,
                compactValue(from),
                compactValue(to),
                displayValue(key, from),
                displayValue(key, to)))
      }
    }
    return out
  }

  private fun sameValue(a: Any?, b: Any?): Boolean {
    if (a == null && b == null) return true
    if (a == null || b == null) return false
    return canonical(a) == canonical(b)
  }

  /** Order-insensitive canonical form, so map/array ordering noise is not reported as a change. */
  private fun canonical(value: Any?): String =
      when (value) {
        null -> "null"
        is JSONObject -> {
          val keys = value.keys.sorted()
          keys.joinToString(",", "{", "}") { k ->
            "${JSON.toJSONString(k)}:${canonical(value.get(k))}"
          }
        }
        is JSONArray -> {
          // Order matters (option lists, validation order, …) — only object keys are normalized.
          val parts = (0 until value.size).map { canonical(value.get(it)) }
          parts.joinToString(",", "[", "]")
        }
        else -> JSON.toJSONString(value)
      }

  private fun compactValue(value: Any?): String? {
    if (value == null) return null
    val raw =
        when (value) {
          is JSONObject,
          is JSONArray -> JSON.toJSONString(value)
          is String -> value
          else -> value.toString()
        }
    if (raw.isBlank()) return null
    return raw.replace(Regex("\\s+"), " ").trim().take(MAX_VALUE_CHARS)
  }

  /**
   * Plain text of a rich-text/HTML value. Uses jsoup when present (it is part of the plugin's
   * provided dependencies); a regex fallback keeps the diff engine usable in unit tests.
   */
  fun textOf(value: Any?): String {
    if (value == null) return ""
    val raw =
        when (value) {
          is String -> value
          is JSONObject,
          is JSONArray -> JSON.toJSONString(value)
          else -> value.toString()
        }
    if (raw.isBlank()) return ""
    val text =
        try {
          org.jsoup.Jsoup.parse(raw).text()
        } catch (_: Throwable) {
          raw.replace(Regex("<[^>]+>"), " ")
        }
    return text.replace(Regex("\\s+"), " ").trim()
  }

  private fun uuidOf(props: JSONObject): String =
      (props.getString("uuid") ?: props.getString("UUID") ?: "").trim()

  /**
   * Human-readable summary of one attribute value. Complex lists are described semantically instead
   * of dumped as JSON: a `buttons` list names each button with its label/check/page, an options
   * list names label/value pairs, and flags become "aktiv"/"inaktiv".
   */
  fun displayValue(attr: String, value: Any?): String? {
    if (value == null) return null
    return when (attr) {
      "buttons" -> describeButtons(value)
      "options" -> describeOptions(value)
      "statusdependent",
      "usergrouppendent",
      "readonly_statusdependent",
      "readonly_usergrouppendant",
      "isdisabled" ->
          when (value.toString().trim().lowercase()) {
            "1",
            "true" -> "aktiv"
            else -> "inaktiv"
          }
      else -> compactValue(value)
    }
  }

  private fun describeButtons(value: Any?): String {
    return try {
      val text = if (value is String) value else JSON.toJSONString(value)
      val array = JSON.parseArray(text) ?: return compactValue(value) ?: ""
      val described =
          array.mapNotNull { element ->
            val obj = element as? JSONObject ?: return@mapNotNull null
            val name = obj.getString("name").orEmpty()
            val action = obj.getJSONObject("action")
            val label =
                action?.getString("displayName").orEmpty().ifBlank {
                  obj.getString("value").orEmpty()
                }
            val check = action?.getBoolean("check") == true
            val page = action?.getString("page").orEmpty()
            listOf(
                    name.ifBlank { "Button" },
                    label.ifBlank { "—" },
                    if (check) "Prüfung an" else "Prüfung aus",
                    page)
                .filter { it.isNotBlank() }
                .joinToString(" · ")
          }
      described.joinToString("; ").ifBlank { compactValue(value).orEmpty() }.take(MAX_VALUE_CHARS)
    } catch (_: Exception) {
      compactValue(value) ?: ""
    }
  }

  private fun describeOptions(value: Any?): String {
    return try {
      val text = if (value is String) value else JSON.toJSONString(value)
      val array = JSON.parseArray(text) ?: return compactValue(value) ?: ""
      val described =
          array.mapNotNull { element ->
            val obj = element as? JSONObject ?: return@mapNotNull null
            val label = obj.getString("label").orEmpty()
            val optionValue = obj.getString("value").orEmpty()
            if (label.isBlank() && optionValue.isBlank()) null
            else if (label.isBlank()) optionValue
            else if (optionValue.isBlank() || optionValue == label) label
            else "$label = $optionValue"
          }
      described.joinToString("; ").ifBlank { compactValue(value).orEmpty() }.take(MAX_VALUE_CHARS)
    } catch (_: Exception) {
      compactValue(value) ?: ""
    }
  }

  // endregion Diff

  // region Diagram

  /**
   * Displayable current properties (attribute → human-readable value) of a form element, so the
   * details panel of EVERY node shows its current state rather than only nodes that changed.
   */
  fun currentProps(node: Node): Map<String, String> {
    val out = LinkedHashMap<String, String>()
    if (node.name.isNotBlank()) out["Name"] = node.name
    if (node.kind.isNotBlank()) out["Type"] = node.kind
    for (key in node.props.keys.sorted()) {
      if (key in STRUCTURAL_KEYS || key == "name") continue
      val value = node.props.get(key) ?: continue
      val text = displayValue(key, value)?.take(MAX_VALUE_CHARS) ?: continue
      if (text.isBlank()) continue
      out[key] = text
    }
    return out
  }

  /** A depth-first preview of the form tree, capped so a huge form cannot flood the prompt. */
  fun treeLines(formJson: JSONObject?, maxNodes: Int = 80): List<TreeLine> {
    val nodes = flatten(formJson)
    if (nodes.isEmpty()) return emptyList()
    val children = LinkedHashMap<String?, MutableList<Node>>()
    val known = nodes.map { it.ref }.toHashSet()
    for (n in nodes) {
      val parent = n.parentRef?.takeIf { it in known }
      children.getOrPut(parent) { ArrayList() }.add(n)
    }
    val out = ArrayList<TreeLine>()
    fun walk(parentRef: String?, parentIndex: Int?, depth: Int, seen: HashSet<String>) {
      if (out.size >= maxNodes) return
      for (child in children[parentRef].orEmpty()) {
        if (!seen.add(child.ref)) continue
        val index = out.size
        out.add(
            TreeLine(
                depth = depth,
                label = child.label,
                kind = child.kind,
                name = child.name.ifBlank { null },
                path = child.path,
                parentIndex = parentIndex,
                props = currentProps(child)))
        if (out.size >= maxNodes) return
        walk(child.ref, index, depth + 1, seen)
      }
    }
    walk(null, null, 0, HashSet())
    return out
  }

  // endregion Diagram
}
