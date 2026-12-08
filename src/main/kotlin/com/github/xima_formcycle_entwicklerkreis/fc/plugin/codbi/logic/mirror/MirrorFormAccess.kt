package com.github.xima_formcycle_entwicklerkreis.fc.plugin.codbi.logic.mirror

import com.alibaba.fastjson.JSON
import com.alibaba.fastjson.JSONArray
import com.alibaba.fastjson.JSONObject
import com.github.xima_formcycle_entwicklerkreis.fc.plugin.codbi.model.Constants
import com.hp.gagawa.java.FertileNode
import com.hp.gagawa.java.Node
import com.hp.gagawa.java.elements.Div
import de.xima.fc.form.common.items.XItem
import de.xima.fc.form.common.models.IXFormRenderConfig
import de.xima.fc.form.common.models.IXFormRenderContext
import de.xima.fc.form.common.models.XButtonDescriptor
import de.xima.fc.form.common.models.XForm
import de.xima.fc.form.common.models.XItemRenderCtx
import java.util.UUID
import org.slf4j.LoggerFactory

/**
 * Shared access layer for reading the **content of another form** (a “foreign” form) so that a form
 * element stored there can be referenced (mirrored) from the currently edited form.
 *
 * This is the single backend entry point for cross-form element access and is intentionally
 * reusable by:
 * - the [XMirror] widget (renders the referenced element in the designer preview and the live
 *   form),
 * - the form assistant (the `need_form_elements` request command loads a form's elements here), and
 * - the designer servlet action that populates the Mirror widget's dependent dropdowns.
 *
 * Formcycle's plugin API is used through reflection (see [de.xima.fc.api.APIProvider]) so the
 * plugin keeps working across patch releases, exactly like [InstalledFormcycleElements] already
 * does. Only the form *model* types ([XForm], [XItem]) are used directly — they are part of the
 * stable form-renderer contract that every widget plugin already compiles against.
 *
 * @since 1.0.0
 */
object MirrorFormAccess {

  private val logger = LoggerFactory.getLogger(MirrorFormAccess::class.java)

  /** A form (Formcycle project) that can be referenced. */
  data class MirrorForm(val id: Long, val key: String, val name: String)

  /** One form element of a foreign form, as needed for the dropdown / the assistant digest. */
  data class MirrorElement(
      val id: String,
      val name: String,
      val label: String,
      val className: String,
      val parentName: String?,
      val parentId: String?,
      val depth: Int,
      /** The element's configured help text (FORMCYCLE `helptext`), rendered as HTML. */
      val helpText: String = ""
  ) {
    /** The stable identifier stored on the Mirror widget. */
    val reference: String
      get() = id.ifBlank { name }
  }

  /** Technical form-key prefix used across the plugin (mirrors the assistant's `project-<id>`). */
  private const val PROJECT_KEY_PREFIX = "project-"

  /**
   * Property the form designer stamps on every item the Mirror materialized (its value is the
   * Mirror item's id). Kept in sync with `MIRROR_OWNER_PROPERTY` in the designer module
   * (`MirrorChildItems.ts`), which is what writes it.
   */
  const val MIRRORED_CHILD_OWNER_PROPERTY = "codbi_mirror_owner"

  /** Builds the technical key used to reference a form by its project id. */
  fun formKey(projectId: Long): String = PROJECT_KEY_PREFIX + projectId

  /** Extracts the project id from a technical form key, or `null` when it is malformed. */
  fun projectIdOf(formKey: String?): Long? =
      formKey?.trim()?.removePrefix(PROJECT_KEY_PREFIX)?.toLongOrNull()

  // region UserContext

  /**
   * A `UserContext` usable outside a backend request (the widget renders during form rendering
   * where no authenticated backend user exists). Falls back to `null` when the class cannot be
   * reached.
   */
  fun systemContext(): Any? {
    val factory =
        runCatching { Class.forName("de.xima.fc.user.UserContextFactory") }.getOrNull()
            ?: return null
    // Prefer the SYSTEM field, fall back to the forSystem() factory method.
    runCatching { factory.getField("SYSTEM").get(null) }
        .getOrNull()
        ?.let {
          return it
        }
    val system = runCatching { factory.getMethod("forSystem").invoke(null) }.getOrNull()
    if (system == null) {
      logger.warn(
          "[MirrorFormAccess] Could not obtain a SYSTEM UserContext (field SYSTEM / forSystem)")
    }
    return system
  }

  /**
   * Builds a request-scoped `UserContext` for the given backend user (as provided by a servlet).
   */
  fun userContextFor(benutzer: Any?): Any? {
    if (benutzer == null) return systemContext()
    return runCatching {
          val factory = Class.forName("de.xima.fc.user.UserContextFactory")
          val method =
              factory.methods.firstOrNull {
                it.name == "forBenutzer" &&
                    it.parameterCount == 1 &&
                    it.parameterTypes[0].isAssignableFrom(benutzer.javaClass)
              } ?: return systemContext()
          method.invoke(null, benutzer) ?: systemContext()
        }
        .getOrElse {
          logger.warn("[MirrorFormAccess] forBenutzer failed: {}", it.message)
          systemContext()
        }
  }

  // endregion UserContext

  // region Forms

  /**
   * Lists every form (Formcycle project) the given client has access to, in the shape used by the
   * assistant (`{"id","key","name"}`). Returns an empty list when the API is unavailable.
   */
  fun listForms(userContext: Any?): List<MirrorForm> {
    if (userContext == null) return emptyList()
    // Uses the SAME JPQL access path as the assistant's form list (EntityContextFactory + a query
    // on
    // the Projekt entity); the Hibernate mandant filter scopes the result to the current client.
    return try {
      val factoryClass = Class.forName("de.xima.fc.jpa.context.EntityContextFactory")
      val ucClass = Class.forName("de.xima.fc.user.UserContext")
      val entityContext =
          factoryClass.getMethod("newEntityContext", ucClass).invoke(null, userContext)
      try {
        val em = entityContext.javaClass.getMethod("getEm").invoke(entityContext)
        val query =
            em.javaClass
                .getMethod("createQuery", String::class.java)
                .invoke(em, "SELECT p FROM de.xima.fc.entities.Projekt p ORDER BY p.id")
        @Suppress("UNCHECKED_CAST")
        val rows =
            query.javaClass.getMethod("getResultList").invoke(query) as? List<*> ?: emptyList<Any>()
        rows.mapNotNull { projekt ->
          if (projekt == null) return@mapNotNull null
          val id = (invoke(projekt, "getId") as? Number)?.toLong() ?: return@mapNotNull null
          MirrorForm(id, formKey(id), projectTitle(projekt) ?: "Form $id")
        }
      } finally {
        runCatching { entityContext.javaClass.getMethod("close").invoke(entityContext) }
      }
    } catch (x: Exception) {
      logger.warn("[MirrorFormAccess] listForms failed: {}", x.message)
      emptyList()
    }
  }

  /**
   * Best-effort human-readable project title (`getTitel`/`getName`), or `null` when unavailable.
   */
  private fun projectTitle(project: Any): String? {
    for (getter in listOf("getTitel", "getName")) {
      val value =
          runCatching { project.javaClass.getMethod(getter).invoke(project) as? String }.getOrNull()
      if (!value.isNullOrBlank()) return value
    }
    return null
  }

  // endregion Forms

  // region Elements

  /**
   * Lists the elements of the foreign form referenced by [formKey], depth-first, including a
   * human-readable label and the owning container's name so a dropdown can be grouped.
   *
   * [formName] is the cached display title of the form; it is used as a fallback when [formKey] no
   * longer resolves (see [resolveProject]).
   */
  fun listElements(
      userContext: Any?,
      formKey: String?,
      formName: String? = null
  ): List<MirrorElement> {
    val json = loadFormJson(userContext, formKey, formName) ?: return emptyList()
    val items = json.getJSONArray("items") ?: return emptyList()
    val byId = LinkedHashMap<String, JSONObject>()
    for (i in 0 until items.size) {
      val item = items.getJSONObject(i) ?: continue
      val props = item.getJSONObject("properties") ?: continue
      val id = props.getString("id").orEmpty()
      val name = props.getString("name").orEmpty()
      byId[id.ifBlank { name }] = item
    }
    // Resolve parent links (only to existing elements) so the client can rebuild the hierarchy.
    val parentOf = HashMap<String, String>()
    for ((key, item) in byId) {
      val parentId = item.getJSONObject("properties")?.getString("parentid").orEmpty()
      if (parentId.isNotBlank() && byId.containsKey(parentId)) parentOf[key] = parentId
    }
    val depthCache = HashMap<String, Int>()
    val visiting = HashSet<String>()
    fun depthOf(key: String): Int {
      depthCache[key]?.let {
        return it
      }
      if (!visiting.add(key)) return 0 // cycle guard
      val parent = parentOf[key]
      val depth = if (parent == null) 0 else (depthOf(parent) + 1).coerceAtMost(64)
      visiting.remove(key)
      depthCache[key] = depth
      return depth
    }

    val result = ArrayList<MirrorElement>(byId.size)
    for ((key, item) in byId) {
      val props = item.getJSONObject("properties") ?: continue
      val name = props.getString("name").orEmpty()
      val label =
          props.getString("label").orEmpty().ifBlank {
            props.getString("header").orEmpty().ifBlank { props.getString("legend").orEmpty() }
          }
      val className = item.getString("className").orEmpty()
      val helpText = props.getString("helptext").orEmpty()
      val parentId = parentOf[key]
      val parentName = parentId?.let { byId[it]?.getJSONObject("properties")?.getString("name") }
      result.add(
          MirrorElement(
              id = key,
              name = name,
              label = label.ifBlank { name },
              className = className,
              parentName = parentName,
              parentId = parentId,
              depth = depthOf(key),
              helpText = helpText))
    }
    return result
  }

  /** Class names of the FORMCYCLE widgets that submit a value (mirrors the designer's own list). */
  private val VALUE_ABLE_CLASSES =
      setOf("XTextField", "XTextArea", "XCheckbox", "XSelect", "XUpload", "XAppointment")

  /**
   * One value-able sub-field of a mirrored source element, as needed to materialize it as a real
   * child item in the target form.
   */
  data class MirrorField(
      val id: String,
      val name: String,
      val label: String,
      val className: String,
      /**
       * The source field's persisted `properties` (label, options, placeholder, required, …). The
       * child item is created from these so it looks and behaves like the source field — the `name`
       * is kept native, `id`/`parentid` are assigned by the designer and the `rowid` is namespaced
       * (so a copied row keeps its grouping without merging with the target form's rows).
       */
      val properties: JSONObject
  )

  /**
   * Collects the value-able descendants of the element referenced by [elementRef] in the foreign
   * form (the element itself when it is value-able). These are exactly the fields a Mirror of that
   * element contributes to the target form: each is materialized as a real child item carrying its
   * NATIVE [MirrorField.name], so it renders, submits under that name and — being a normal item —
   * appears in the placeholder dialog automatically.
   *
   * @return the value-able fields in document order (depth-first), or an empty list when the form /
   *   element cannot be resolved.
   */
  fun valueAbleFields(
      userContext: Any?,
      formKey: String?,
      elementRef: String?,
      formName: String? = null,
      elementKey: String? = null
  ): List<MirrorField> {
    val json = loadFormJson(userContext, formKey, formName) ?: return emptyList()
    val ref = resolveElementRef(json, elementRef, elementKey) ?: return emptyList()
    val root = itemJsonByRef(json, ref) ?: return emptyList()
    val index = childrenIndex(json)
    val out = ArrayList<MirrorField>()
    val seen = HashSet<String>()
    val queue = ArrayDeque<JSONObject>()
    queue.add(root)
    while (queue.isNotEmpty()) {
      val item = queue.removeFirst()
      val props = item.getJSONObject("properties") ?: continue
      val id = props.getString("id").orEmpty()
      val name = props.getString("name").orEmpty()
      val ref = id.ifBlank { name }
      if (ref.isNotEmpty() && !seen.add(ref)) continue
      val className = item.getString("className").orEmpty()
      if (className in VALUE_ABLE_CLASSES) {
        val label =
            props.getString("label").orEmpty().ifBlank {
              props.getString("header").orEmpty().ifBlank { name }
            }
        out.add(
            MirrorField(
                id = ref, name = name, label = label, className = className, properties = props))
      }
      // Enqueue the (already indexed) children so nested value-able fields are found as well.
      for (key in listOf(id, name)) {
        if (key.isNotEmpty()) queue.addAll(index[key].orEmpty())
      }
    }
    return out
  }

  /** One node of a mirrored subtree, ready to be materialized as a real item. */
  data class MirrorNode(
      /** Stable reference of the source item (its id, or its name when it has no id). */
      val ref: String,
      /**
       * The [ref] of this node's parent WITHIN the subtree, or `null` for a direct child of the
       * mirrored element (those attach to the Mirror container itself).
       */
      val parentRef: String?,
      val name: String,
      val className: String,
      /** The source item's raw `properties` (label, options, layout, …). */
      val properties: JSONObject
  )

  /** A source element's full subtree plus the source form version/revision it was read from. */
  data class MirrorSubtree(val version: Long, val revision: Int, val nodes: List<MirrorNode>)

  /**
   * A cheap content hash of the form's items. Used to detect that the SOURCE changed: a normal
   * FORMCYCLE "save" often keeps the same version id, so the version id alone cannot be compared.
   */
  fun formRevision(userContext: Any?, formKey: String?, formName: String? = null): Int {
    val json = loadFormJson(userContext, formKey, formName) ?: return 0
    val items = json.getJSONArray("items")
    return (items?.toJSONString() ?: json.toJSONString()).hashCode()
  }

  /** The latest (highest-id) form version id of the referenced form, or `0` when unknown. */
  fun latestVersionId(userContext: Any?, formKey: String?, formName: String? = null): Long {
    return try {
      val resolved = resolveForm(userContext, formKey, formName) ?: return 0L
      val versions =
          apiCall("FORMVERSION", "getByProjekt", userContext, resolved.project) as? List<*>
      val latest =
          versions.orEmpty().filterNotNull().maxByOrNull { (invoke(it, "getId") as? Long) ?: 0L }
      (latest?.let { invoke(it, "getId") as? Long }) ?: 0L
    } catch (x: Exception) {
      logger.warn("[MirrorFormAccess] latestVersionId failed for '{}': {}", formKey, x.message)
      0L
    }
  }

  /**
   * The FULL subtree (containers, fieldsets, value-able fields, texts, …) of the element referenced
   * by [elementRef], in document order (parents before children), together with the source form
   * version. Each node carries its raw `properties`, so a real item can be created with the
   * source's label/options/layout and the structure (`parentid`) preserved.
   *
   * The referenced element itself is NOT included — it is represented by the Mirror container; its
   * direct children become root-level nodes of the subtree.
   */
  fun mirrorSubtree(
      userContext: Any?,
      formKey: String?,
      elementRef: String?,
      formName: String? = null,
      elementKey: String? = null
  ): MirrorSubtree? {
    val json = loadFormJson(userContext, formKey, formName) ?: return null
    val ref = resolveElementRef(json, elementRef, elementKey) ?: return null
    val root = itemJsonByRef(json, ref) ?: return null
    val index = childrenIndex(json)
    val rootProps = root.getJSONObject("properties") ?: return null
    val nodes = ArrayList<MirrorNode>()
    val seen = HashSet<String>()
    val queue = ArrayDeque<Pair<JSONObject, String?>>()
    // Include the referenced element ITSELF (its own title/legend, layout and attributes), then its
    // whole subtree — the Mirror must reproduce the element, not merely its children.
    queue.add(root to null)
    while (queue.isNotEmpty()) {
      val (item, parentRef) = queue.removeFirst()
      val props = item.getJSONObject("properties") ?: continue
      val id = props.getString("id").orEmpty()
      val name = props.getString("name").orEmpty()
      val ref = id.ifBlank { name }
      if (ref.isEmpty() || !seen.add(ref)) continue
      nodes.add(
          MirrorNode(
              ref = ref,
              parentRef = parentRef,
              name = name,
              className = item.getString("className").orEmpty(),
              properties = props))
      for (child in childrenOf(index, props)) queue.add(child to ref)
    }
    return MirrorSubtree(
        latestVersionId(userContext, formKey, formName),
        formRevision(userContext, formKey, formName),
        nodes)
  }

  /** Direct children of [props] within [index] (the index is keyed by both id and name). */
  private fun childrenOf(
      index: Map<String, List<JSONObject>>,
      props: JSONObject
  ): List<JSONObject> {
    val out = LinkedHashSet<JSONObject>()
    for (key in listOf(props.getString("id").orEmpty(), props.getString("name").orEmpty())) {
      if (key.isNotEmpty()) out.addAll(index[key].orEmpty())
    }
    return out.toList()
  }

  // endregion Elements

  // region Form JSON

  /**
   * Normalizes a form title for name-based matching (trim, collapse whitespace, case-insensitive).
   */
  private fun normalizeFormName(value: String?): String =
      value.orEmpty().trim().replace(Regex("\\s+"), " ").lowercase()

  /** A resolved source form plus whether the stored key/title have to be rewritten. */
  private data class ResolvedForm(
      val project: Any,
      val id: Long,
      val key: String,
      val name: String,
      val keyChanged: Boolean,
      val nameChanged: Boolean
  )

  /**
   * Finds a form by its (normalized) title, ignoring the project [excludeId]. When several forms
   * share the title, the newest one (highest id — the row a re-import creates) wins.
   */
  private fun findFormByName(
      userContext: Any?,
      name: String?,
      excludeId: Long? = null
  ): MirrorForm? {
    val wanted = normalizeFormName(name)
    if (wanted.isEmpty()) return null
    val candidates =
        listForms(userContext).filter { it.id != excludeId && normalizeFormName(it.name) == wanted }
    if (candidates.isEmpty()) return null
    if (candidates.size > 1) {
      logger.warn(
          "[MirrorFormAccess] {} forms are named '{}' — using the newest ({})",
          candidates.size,
          name,
          candidates.maxByOrNull { it.id }?.key)
    }
    return candidates.maxByOrNull { it.id }
  }

  /**
   * Resolves the stored source form:
   * 1. the stored `project-<id>` exists and (when a title is cached) its title matches → use it;
   * 2. otherwise, a form carrying the STORED TITLE is used and its id replaces the stale stored id;
   * 3. if no such form exists either, the reference is invalid (`null`).
   *
   * There is NO element-based re-binding. A form that does not carry the stored title is never
   * silently accepted.
   */
  private fun resolveForm(userContext: Any?, formKey: String?, formName: String?): ResolvedForm? {
    if (userContext == null) return null
    val storedKey = formKey?.trim().orEmpty()
    val storedName = formName?.trim().orEmpty()
    return try {
      val storedId = projectIdOf(storedKey)
      if (storedId != null) {
        val project = apiCall("PROJEKT", "getInitializedById", userContext, storedId)
        if (project != null) {
          val actualName = projectTitle(project) ?: "Form $storedId"
          if (storedName.isEmpty() ||
              normalizeFormName(actualName) == normalizeFormName(storedName)) {
            return ResolvedForm(
                project = project,
                id = storedId,
                key = formKey(storedId),
                name = actualName,
                keyChanged = false,
                nameChanged = storedName.isEmpty())
          }
          // The id resolves, but its title changed. Use another form carrying the STORED title.
          val byName = findFormByName(userContext, storedName, storedId) ?: return null
          val byNameProject =
              apiCall("PROJEKT", "getInitializedById", userContext, byName.id) ?: return null
          logger.debug(
              "[MirrorFormAccess] stored key '{}' resolves to '{}' but the cached title '{}' " +
                  "belongs to '{}' — re-bound to '{}'",
              storedKey,
              actualName,
              storedName,
              byName.name,
              byName.key)
          return ResolvedForm(
              project = byNameProject,
              id = byName.id,
              key = byName.key,
              name = byName.name,
              keyChanged = byName.key != storedKey,
              nameChanged = false)
        }
      }
      // The stored id is gone: accept ONLY a form with the stored title (e.g. the re-imported one).
      val byName = findFormByName(userContext, storedName, null) ?: return null
      val byNameProject =
          apiCall("PROJEKT", "getInitializedById", userContext, byName.id) ?: return null
      logger.debug(
          "[MirrorFormAccess] re-bound source form '{}' (stale key '{}') to '{}'",
          storedName,
          formKey,
          byName.key)
      ResolvedForm(
          project = byNameProject,
          id = byName.id,
          key = byName.key,
          name = byName.name,
          keyChanged = byName.key != storedKey,
          nameChanged = false)
    } catch (x: Exception) {
      logger.warn("[MirrorFormAccess] resolveForm failed for '{}': {}", formKey, x.message)
      null
    }
  }

  /** Why a stored Mirror reference is (in)valid. Used by the designer hint. */
  data class MirrorReferenceStatus(
      val formKey: String,
      val storedFormName: String,
      val elementRef: String,
      val elementKey: String,
      val valid: Boolean,
      val formMissing: Boolean,
      val titleMismatch: Boolean,
      val elementMissing: Boolean,
      val actualFormName: String?
  )

  /**
   * Validates the stored reference for the designer: the form must resolve (id + cached title, with
   * the same-title re-import fallback), and the linked element must exist either by its stored id
   * or by its cached TECHNICAL name. The frontend renders nothing for an invalid reference; the
   * designer shows a hint with the stored form id, form title, element id and element name.
   */
  fun referenceStatus(
      userContext: Any?,
      formKey: String?,
      formName: String?,
      elementRef: String?,
      elementKey: String?
  ): MirrorReferenceStatus {
    val key = formKey?.trim().orEmpty()
    val storedName = formName?.trim().orEmpty()
    val element = elementRef?.trim().orEmpty()
    val storedElementKey = elementKey?.trim().orEmpty()
    // A form carrying the stored title (e.g. the re-imported one) makes the FORM valid even when
    // the
    // stored project id is stale. The element is validated separately below.
    resolveForm(userContext, key, storedName)?.let { resolved ->
      val json = loadFormJsonForProject(userContext, resolved.project)
      val resolvedElement =
          if (json != null) resolveElementRef(json, element, storedElementKey) else null
      return MirrorReferenceStatus(
          formKey = key,
          storedFormName = storedName,
          elementRef = element,
          elementKey = storedElementKey,
          valid = resolvedElement != null,
          formMissing = false,
          titleMismatch = false,
          elementMissing = resolvedElement == null,
          actualFormName = resolved.name)
    }
    val id = projectIdOf(key)
    if (userContext == null || id == null) {
      return MirrorReferenceStatus(
          key, storedName, element, storedElementKey, false, true, false, false, null)
    }
    val project =
        try {
          apiCall("PROJEKT", "getInitializedById", userContext, id)
        } catch (x: Exception) {
          logger.warn("[MirrorFormAccess] referenceStatus failed for '{}': {}", key, x.message)
          null
        }
    if (project == null) {
      return MirrorReferenceStatus(
          key, storedName, element, storedElementKey, false, true, false, false, null)
    }
    val actualName = projectTitle(project) ?: "Form $id"
    val mismatch =
        storedName.isNotEmpty() && normalizeFormName(actualName) != normalizeFormName(storedName)
    return MirrorReferenceStatus(
        formKey = key,
        storedFormName = storedName,
        elementRef = element,
        elementKey = storedElementKey,
        valid = false,
        formMissing = false,
        titleMismatch = mismatch,
        elementMissing = false,
        actualFormName = actualName)
  }

  /** Loads the latest form JSON for an already-resolved project entity. */
  private fun loadFormJsonForProject(userContext: Any?, project: Any): JSONObject? {
    return try {
      val versions = apiCall("FORMVERSION", "getByProjekt", userContext, project) as? List<*>
      val latest =
          versions.orEmpty().filterNotNull().maxByOrNull { (invoke(it, "getId") as? Long) ?: 0L }
              ?: return null
      apiCall("FORMVERSION", "getFormAsJSON", userContext, latest) as? JSONObject
    } catch (x: Exception) {
      logger.warn("[MirrorFormAccess] loadFormJsonForProject failed: {}", x.message)
      null
    }
  }

  /** Source form ENTITY for [formKey] — see [resolveForm] for the strict rules. */
  private fun resolveProject(userContext: Any?, formKey: String?, formName: String?): Any? =
      resolveForm(userContext, formKey, formName)?.project

  /** Resolves the project id of the referenced form, or `null` when invalid. */
  fun resolveProjectId(userContext: Any?, formKey: String?, formName: String? = null): Long? =
      resolveForm(userContext, formKey, formName)?.id

  /**
   * Loads the persisted JSON of the *latest* version of the form referenced by [formKey]. When the
   * key is stale, [formName] is used to re-find the form after an export/import cycle.
   */
  fun loadFormJson(userContext: Any?, formKey: String?, formName: String? = null): JSONObject? {
    val resolved = resolveForm(userContext, formKey, formName) ?: return null
    return loadFormJsonForProject(userContext, resolved.project)
  }

  /** Finds the raw persist JSON of a single element (by id or name) inside the foreign form. */
  fun findElementJson(
      userContext: Any?,
      formKey: String?,
      elementRef: String?,
      formName: String? = null,
      elementKey: String? = null
  ): JSONObject? {
    val json = loadFormJson(userContext, formKey, formName) ?: return null
    val ref = resolveElementRef(json, elementRef, elementKey) ?: return null
    return itemJsonByRef(json, ref)
  }

  /**
   * The CSS classes FORMCYCLE puts on the foreign form's root element (`<form class="xm-form …">`).
   * The frontend theme CSS scopes its element styling under these classes (e.g. `.xm-form.modern
   * input.XItem.XTextField`), so the designer preview must reuse them for the *source* form —
   * otherwise the form's own (user defined) CSS and the modern-theme rules do not apply and the
   * mirrored element looks bare.
   *
   * @return e.g. `"xm-form modern responsive"`, or `""` when the form cannot be loaded.
   */
  fun formRootClasses(userContext: Any?, formKey: String?, formName: String? = null): String {
    val json = loadFormJson(userContext, formKey, formName) ?: return ""
    return try {
      rootClassesOf(XForm(json))
    } catch (x: Exception) {
      logger.warn("[MirrorFormAccess] formRootClasses failed: {}", x.message)
      ""
    }
  }

  /**
   * The CSS classes FORMCYCLE puts on the form's root `<form>` element (`xm-form modern
   * responsive`) for an already-parsed [form]. Shared by the Mirror widget's element preview and
   * the per-element whole-form preview.
   *
   * IMPORTANT: NEVER use IXForm.isUseModernTheme()/XForm.isUseModernTheme() — that method is a
   * legacy stub whose body is literally `return false` (both the interface default and XForm's
   * override), so it can never report a modern form. The real flag lives on the parsed form
   * properties (`isModernTheme()`), the exact same source `isResponsive()` already reads
   * (`pageResponsive`).
   */
  fun rootClassesOf(form: XForm): String {
    val modern = form.formProperties?.isModernTheme == true
    return buildString {
      append("xm-form")
      if (modern) append(" modern")
      if (form.isResponsive()) append(" responsive")
    }
  }

  /** Whether [form] uses the modern theme (see [rootClassesOf] for why this cannot use IXForm). */
  fun isModernTheme(form: XForm): Boolean = form.formProperties?.isModernTheme == true

  // endregion Form JSON

  // region Rendering

  /**
   * The validation-model keys whose value is the technical ID of ANOTHER form element. FORMCYCLE's
   * client-side condition engine resolves those ids against the DOM, so they have to be namespaced
   * together with the ids themselves (see [namespaceValidationModel]).
   */
  private val CONDITION_ID_KEYS =
      setOf("hif", "hnotif", "roif", "ronotif", "vrif", "vrnotif", "veq", "vgr")

  /**
   * The `revids` buckets of the validation model that map a CONTROLLING element id to the ids of
   * the elements it controls. `formula` is handled separately: it holds plain id lists (one per
   * condition kind) because a formula has no controlling element.
   */
  private val REVIDS_ID_BUCKETS =
      setOf("groups", "equal", "required", "hidden", "readonly", "trigger")

  /**
   * The condition-related descriptors of one `fields` entry. A mirrored element only needs its
   * CONDITIONS in the target form's model — the VALUE validation rules (`vdt`, `vr`, `vmn`, …) must
   * not be activated, because the mirrored field is not part of the target form's item list and its
   * value is validated by the target form's own rules (if any).
   */
  private val CONDITION_MODEL_KEYS =
      CONDITION_ID_KEYS +
          setOf(
              "hif_c",
              "hif_v",
              "hif_cl",
              "roif_c",
              "roif_v",
              "roif_cl",
              "rom",
              "vrif_c",
              "vrif_v",
              "vrif_cl")

  /**
   * Reduces [model] to the CONDITION parts (hidden-if / read-only-if / required-if / equals /
   * groups), dropping the value-validation rules. See [CONDITION_MODEL_KEYS] for the rationale.
   *
   * @return a new model; [model] is left untouched.
   */
  fun conditionsOnly(model: JSONObject): JSONObject {
    val validation = model.getJSONObject("validation") ?: return newValidationModel()
    val fields = validation.getJSONObject("fields") ?: return newValidationModel()
    val kept = JSONObject()
    for (id in fields.jsonKeys()) {
      val descriptor = fields.getJSONObject(id) ?: continue
      val conditions = JSONObject()
      for (key in descriptor.jsonKeys()) {
        if (key in CONDITION_MODEL_KEYS) conditions.put(key, descriptor.get(key))
      }
      if (!conditions.isEmpty()) kept.put(id, conditions)
    }
    // A CONTROLLING element of a mirrored condition is usually not in the target form's model
    // either, so make sure it still has a (possibly empty) descriptor: the runtime resolves the
    // references through the model.
    val revids = validation.getJSONObject("revids")
    if (revids != null) {
      for (bucketName in REVIDS_ID_BUCKETS) {
        val bucket = revids.getJSONObject(bucketName) ?: continue
        for (controllerId in bucket.jsonKeys()) {
          if (!kept.containsKey(controllerId)) kept.put(controllerId, JSONObject())
        }
      }
    }
    val result = newValidationModel()
    result.getJSONObject("validation").put("fields", kept)
    // Deep copy: the caller namespaces (and therefore mutates) the returned model.
    result
        .getJSONObject("validation")
        .put("revids", revids?.let { JSON.parseObject(it.toJSONString()) })
    return result
  }

  /**
   * Creates the (empty) **validation model** FORMCYCLE's item renderer fills while an item renders:
   * ```json
   * { "validation": { "fields": {}, "revids": { "groups": {}, "equal": {}, … } } }
   * ```
   *
   * The shape mirrors what `XFormRenderer` builds for the target form (see `XM_FORM_MODEL` in the
   * rendered page). All buckets must exist because the renderer only registers a condition into a
   * bucket that is already present.
   */
  fun newValidationModel(): JSONObject {
    val revids =
        JSONObject().apply {
          for (bucket in listOf("groups", "equal", "required", "hidden", "readonly", "trigger")) {
            put(bucket, JSONObject())
          }
          // A formula condition has no controlling element: its dependent ids are collected per
          // condition kind.
          put(
              "formula",
              JSONObject().apply {
                put("hidden", JSONArray())
                put("readonly", JSONArray())
                put("required", JSONArray())
              })
        }
    val validation =
        JSONObject().apply {
          put("fields", JSONObject())
          put("revids", revids)
        }
    return JSONObject().apply { put("validation", validation) }
  }

  /**
   * Rewrites every ELEMENT ID of a validation model produced by [renderElementNode] to the
   * namespaced id used in the rendered markup.
   *
   * FORMCYCLE registers `fields[<sourceId>] = { hif: <sourceIdOfController>, … }` and
   * `revids.<bucket>[<sourceIdOfController>] = [<sourceId>, …]`. The mirrored markup, however,
   * renders every id with the Mirror's prefix (`<mirror id>_<sourceId>`, see
   * `XMirror.namespaceLinkedIds`), so without this rewrite the condition engine cannot resolve the
   * mirrored elements — the hide/show (and read-only/required) conditions silently do nothing.
   *
   * Only ids that belong to the rendered subtree are prefixed: a condition may reference an element
   * outside the mirrored element (or a form variable), which cannot be brought along by the mirror.
   *
   * @return the same [model] instance, for convenient chaining.
   */
  fun namespaceValidationModel(model: JSONObject, idPrefix: String): JSONObject {
    val validation = model.getJSONObject("validation") ?: return model
    val fields = validation.getJSONObject("fields") ?: return model
    val subtreeIds = fields.jsonKeys().toSet()
    fun namespaced(id: String?): String? =
        if (!id.isNullOrBlank() && id in subtreeIds) idPrefix + id else id

    val namespacedFields = JSONObject()
    for (id in subtreeIds) {
      val descriptor = fields.getJSONObject(id) ?: continue
      val copy = JSONObject()
      for (key in descriptor.jsonKeys()) {
        copy.put(key, descriptor.get(key))
      }
      for (key in CONDITION_ID_KEYS) {
        val value = copy.getString(key)
        if (!value.isNullOrBlank()) copy.put(key, namespaced(value))
      }
      namespacedFields.put(idPrefix + id, copy)
    }
    validation.put("fields", namespacedFields)

    val revids = validation.getJSONObject("revids") ?: return model
    for (bucketName in REVIDS_ID_BUCKETS) {
      val bucket = revids.getJSONObject(bucketName) ?: continue
      val copy = JSONObject()
      for (controllerId in bucket.jsonKeys()) {
        val dependents = bucket.getJSONArray(controllerId) ?: continue
        copy.put(namespaced(controllerId) ?: controllerId, namespacedIds(dependents, ::namespaced))
      }
      revids.put(bucketName, copy)
    }
    revids.getJSONObject("formula")?.let { formula ->
      for (kind in listOf("hidden", "readonly", "required")) {
        val ids = formula.getJSONArray(kind) ?: continue
        formula.put(kind, namespacedIds(ids, ::namespaced))
      }
    }
    return model
  }

  /**
   * The keys of a fastjson object, read as a `MutableMap` view. (Calling `keySet()` directly is not
   * resolvable from Kotlin for the `noneautotype` build of fastjson used by FORMCYCLE.)
   */
  @Suppress("UNCHECKED_CAST")
  private fun JSONObject.jsonKeys(): List<String> {
    val map = this as MutableMap<String, Any?>
    return map.keys.toList()
  }

  /**
   * The client payload of a (namespaced) validation model: the INNER `validation` object, i.e.
   * `{"fields": …, "revids": …}`.
   *
   * This is the exact shape the merge script injected by `FormRenderProcessor` consumes
   * (`data.fields` / `data.revids`). Emitting the outer model (`{"validation": …}`) silently
   * produces a merge that does nothing.
   *
   * @return the JSON, or `null` when the mirrored subtree declares no conditions at all.
   */
  fun conditionModelPayload(model: JSONObject): String? {
    val validation = model.getJSONObject("validation") ?: return null
    val fields = validation.getJSONObject("fields") ?: return null
    if (fields.isEmpty()) return null
    return validation.toJSONString()
  }

  /** Maps every entry of [ids] through [namespaced], keeping the original when it is unknown. */
  private fun namespacedIds(ids: JSONArray, namespaced: (String?) -> String?): JSONArray {
    val out = JSONArray()
    for (entry in ids) {
      val id = if (entry is String) entry else entry?.toString()
      out.add(namespaced(id) ?: id)
    }
    return out
  }

  /**
   * Renders the referenced element (and its children) of the foreign form to a gagawa node, using
   * the **current** render configuration/context so the mirrored markup behaves like it does in the
   * form it lives in. The returned node can be appended to the current form's DOM tree directly.
   *
   * @param validationModel optional sink that receives FORMCYCLE's **validation model** for the
   *   rendered subtree (see [newValidationModel]). FORMCYCLE registers the element conditions
   *   (`hiddenif`, `readonlyif`, `requiredif`, `equals`, groups, …) in that JSON object while an
   *   item renders — exactly like `XFormRenderer` does for the items of the target form. The ids
   *   recorded there are the SOURCE ids, so the caller has to run [namespaceValidationModel] before
   *   handing the model to the client.
   * @return the rendered node, or `null` when the form/element cannot be resolved.
   */
  fun renderElementNode(
      userContext: Any?,
      formKey: String?,
      elementRef: String?,
      renderConfig: IXFormRenderConfig?,
      renderContext: IXFormRenderContext?,
      formName: String? = null,
      elementKey: String? = null,
      validationModel: JSONObject? = null,
      namePrefix: String? = null,
      submitButtonTarget: XItemRenderCtx? = null
  ): Div? {
    if (renderConfig == null || renderContext == null) return null
    val json = loadFormJson(userContext, formKey, formName) ?: return null
    val ref = resolveElementRef(json, elementRef, elementKey) ?: return null
    // Rename the subtree's items BEFORE rendering, so the item widgets themselves use the mirrored
    // names (see `namespaceElementNames` for why the emitted markup alone is not enough).
    namespaceElementNames(json, ref, namePrefix)
    return try {
      val form = XForm(json)
      val item = findItem(form, formKey, ref) ?: return null
      val node =
          item.render(
              renderConfig,
              HashMap(),
              emptyMap(),
              false,
              renderContext,
              validationModel ?: JSONObject(),
              false,
              false) ?: return null
      // Rendering a single item only produces that item's own tag. FORMCYCLE's form renderer is
      // what
      // nests child items into their container, and we bypass it here — so append the element's
      // descendants ourselves, otherwise containers are previewed/rendered empty.
      itemJsonByRef(json, ref)?.let { elementJson ->
        appendDescendants(
            childrenIndex(json),
            xItemsByRef(form),
            elementJson,
            node,
            renderConfig,
            renderContext,
            0,
            HashSet(),
            validationModel)
      }
      registerMirroredSubmitButtons(form, namePrefix, submitButtonTarget, renderContext)
      node
    } catch (x: Exception) {
      logger.warn("[MirrorFormAccess] renderElementNode failed: {}", x.message)
      null
    }
  }

  /**
   * Registers the SUBMIT BUTTONS of the mirrored subtree in FORMCYCLE's form-request session map.
   *
   * FORMCYCLE accepts a submit only when the submitted key (`buttonListName` + `buttonName`) is in
   * the map the renderer built while rendering the form (`XItemRenderCtx.storeSubmitButton` →
   * `xfc-pp-buttonmap`, read back by `FormProcessUtil.decodeSubmittedXfAction`). Otherwise the
   * click is rejected with “Button key … not found in current form request session - was the form
   * submit manipulated?” and no workflow ever starts — which is exactly what happened to a button
   * that was added to the SOURCE element after the reflecting form was last saved: that button
   * exists only in this LIVE render (its persisted mirror COPY is what usually registers the key).
   *
   * The registration is idempotent (a key the renderer already stored is overwritten with the same
   * descriptor), so it can never weaken the manipulation check: it only adds the keys this widget
   * is RENDERING right now — the mirrored subtree's own buttons, identified by the namespace
   * prefix.
   */
  private fun registerMirroredSubmitButtons(
      form: XForm,
      namePrefix: String?,
      itemRenderCtx: XItemRenderCtx?,
      renderContext: IXFormRenderContext?
  ) {
    if (itemRenderCtx == null || renderContext == null) return
    val prefix = namePrefix?.trim().orEmpty()
    if (prefix.isEmpty()) return
    val session = runCatching { renderContext.getFRQSessionAttributes() }.getOrNull() ?: return
    val items = runCatching { form.getXItems() }.getOrNull()?.values ?: return
    var registered = 0
    for (item in items) {
      val descriptors = runCatching { XButtonDescriptor.eachButton(item) }.getOrNull() ?: continue
      for (descriptor in descriptors) {
        val listName = runCatching { descriptor.getButtonListName() }.getOrNull().orEmpty()
        if (!listName.startsWith(prefix)) continue
        val action = runCatching { descriptor.getAction() }.getOrNull() ?: continue
        if (runCatching { action.getType()?.isSubmitsForm() }.getOrNull() != true) continue
        runCatching { itemRenderCtx.storeSubmitButton(descriptor, action, session) }
            .onSuccess { registered++ }
      }
    }
    if (registered > 0) {
      logger.debug(
          "[MirrorFormAccess] registered {} mirrored submit button(s) of '{}' in the form request " +
              "session (prefix '{}')",
          registered,
          runCatching { form.getXItems()?.size }.getOrNull(),
          prefix)
    }
  }

  /** Convenience wrapper around [renderElementNode] that returns the rendered HTML string. */
  fun renderElementHtml(
      userContext: Any?,
      formKey: String?,
      elementRef: String?,
      renderConfig: IXFormRenderConfig?,
      renderContext: IXFormRenderContext?,
      formName: String? = null,
      elementKey: String? = null,
      namePrefix: String? = null
  ): String? =
      renderElementNode(
              userContext,
              formKey,
              elementRef,
              renderConfig,
              renderContext,
              formName,
              elementKey,
              namePrefix = namePrefix)
          ?.write()

  /**
   * Prefixes the **names** of one element subtree (the element itself and all of its descendants)
   * with [namePrefix] inside the parsed persist JSON — i.e. *before* the subtree is rendered.
   *
   * This is what makes the mirrored SUBMIT BUTTONS work. While an item renders, FORMCYCLE registers
   * its submit buttons in the form request session (`xfc-pp-buttonmap` keyed by
   * `Pair(buttonListName, buttonName)`, plus `xfc-pp-actionmap` when submit-action validation is
   * enabled) and a later submit is looked up in exactly those maps:
   * `FormProcessUtil.decodeSubmittedXfAction` → `null` → "Button key … not found in current form
   * request session - was the form submit manipulated?" → "Request not accepted."
   *
   * The registration uses the names of the item that is being rendered. Mirroring the SOURCE
   * element therefore registers the SOURCE names, and prefixing only the emitted markup (which is
   * what the client submits) leaves session and markup disagreeing — every mirrored click is
   * rejected. Renaming the model first makes model, markup and session agree, and it keeps two
   * mirrored button lists from colliding on identical keys.
   *
   * Ids are deliberately left untouched: the item's technical id is what the persisted copies, the
   * `data-xm-appendable` marker and the namespaced validation model refer to.
   *
   * @return `true` when at least one of the names of [namePrefix] was applied.
   */
  fun namespaceElementNames(json: JSONObject, rootRef: String?, namePrefix: String?): Boolean {
    val prefix = namePrefix?.trim().orEmpty()
    if (prefix.isEmpty()) return false
    val root = itemJsonByRef(json, rootRef) ?: return false
    // Build the child index BEFORE renaming: it resolves the parent links by id AND name, so
    // renaming an item first would cut it off from its children.
    val index = childrenIndex(json)
    val items = ArrayList<JSONObject>()
    val seen = HashSet<String>()
    val queue = ArrayDeque<JSONObject>()
    queue.add(root)
    while (queue.isNotEmpty()) {
      val item = queue.removeFirst()
      val props = item.getJSONObject("properties") ?: continue
      val ref = props.getString("id").orEmpty().ifBlank { props.getString("name").orEmpty() }
      if (ref.isNotEmpty() && !seen.add(ref)) continue
      items.add(item)
      for (child in childrenOf(index, props)) queue.add(child)
    }
    val renames = LinkedHashMap<String, String>()
    for (item in items) {
      val name = item.getJSONObject("properties")?.getString("name").orEmpty()
      if (name.isNotEmpty() && !name.startsWith(prefix)) renames[name] = prefix + name
    }
    if (renames.isEmpty()) return false
    for (item in items) {
      val props = item.getJSONObject("properties") ?: continue
      renames[props.getString("name").orEmpty()]?.let { props.put("name", it) }
      // The BUTTON ENTRIES of an `XButtonList` are part of the form MODEL: every `buttons[].name`
      // becomes a submit-button key. They are not items, so they need the prefix explicitly.
      for (key in listOf("buttons", "buttonEntries")) {
        val entries = props.getJSONArray(key) ?: continue
        for (i in 0 until entries.size) {
          val entry = entries.getJSONObject(i) ?: continue
          val name = entry.getString("name").orEmpty()
          if (name.isNotEmpty() && !name.startsWith(prefix)) entry.put("name", prefix + name)
        }
      }
    }
    // Follow the renames in the parent references INSIDE the subtree, so the structure survives
    // when
    // FORMCYCLE stores names (not ids) in `parentid` / `elements`.
    for (item in items) {
      val props = item.getJSONObject("properties") ?: continue
      for (key in listOf("parentid", "parent")) {
        renames[props.getString(key).orEmpty()]?.let { props.put(key, it) }
      }
      val elements = props.getJSONArray("elements") ?: continue
      for (i in 0 until elements.size) {
        renames[elements.getString(i).orEmpty()]?.let { elements.set(i, it) }
      }
    }
    logger.debug(
        "[MirrorFormAccess] namespaced {} element name(s) of '{}' with '{}'",
        renames.size,
        rootRef,
        prefix)
    return true
  }

  /**
   * Reference map from the **source** form's element references to their **reflected**
   * counterparts, used by the workflow materializer to re-point copied workflow-node parameters
   * (`customParameters`) at the mirrored copies.
   *
   * A reflected workflow path is a COPY of the source path, and many node types reference form
   * ELEMENTS by their technical id/name inside `customParameters` — e.g.
   * `FC_IMPORT_FORM_VALUE_FROM_XML` stores its “XML-Quelle” as
   * `{"resource":{"type":"UPLOAD","identifier":"<upload field>"}}` and its `xpathMapping` names the
   * target fields by id, `FC_RETURN_FILE`/`FC_EMAIL.attachments` name an upload field, and mail
   * bodies use `[%field%]` placeholders. Copied verbatim, those references keep naming the SOURCE
   * element, which does not exist in the reflecting form — the node then shows an EMPTY element
   * picker in its properties dialog and does nothing at execution time.
   *
   * The mapping is:
   * - source element NAME -> the copy's NAMESPACED name (`<mirrorName>_<sourceName>`, the name the
   *   design-time copies AND the live render register), and
   * - source element ID -> the copy's ID (the designer mints a new one).
   *
   * Copied items are recognized by the [MIRRORED_CHILD_OWNER_PROPERTY] the designer materialization
   * stamps on them; their namespaced name is stripped back to the source name using the owning
   * Mirror's own name (with a suffix match as fallback when that cannot be resolved).
   *
   * @return an empty map when either form cannot be read or the reflecting form holds no copies.
   */
  fun mirroredElementReferenceMap(
      userContext: Any?,
      sourceFormKey: String?,
      targetFormKey: String?
  ): Map<String, String> {
    if (sourceFormKey.isNullOrBlank() || targetFormKey.isNullOrBlank()) return emptyMap()
    val sourceJson = loadFormJson(userContext, sourceFormKey) ?: return emptyMap()
    val targetJson = loadFormJson(userContext, targetFormKey) ?: return emptyMap()
    val sourceIdByName = LinkedHashMap<String, String>()
    forEachItemProperties(sourceJson) { props ->
      val name = props.getString("name").orEmpty()
      val id = props.getString("id").orEmpty()
      if (name.isNotEmpty() && id.isNotEmpty()) sourceIdByName.putIfAbsent(name, id)
    }
    if (sourceIdByName.isEmpty()) return emptyMap()
    val targetNameById = LinkedHashMap<String, String>()
    forEachItemProperties(targetJson) { props ->
      val id = props.getString("id").orEmpty()
      val name = props.getString("name").orEmpty()
      if (id.isNotEmpty() && name.isNotEmpty()) targetNameById[id] = name
    }
    val out = LinkedHashMap<String, String>()
    forEachItemProperties(targetJson) { props ->
      val owner = props.getString(MIRRORED_CHILD_OWNER_PROPERTY)?.trim().orEmpty()
      if (owner.isEmpty()) return@forEachItemProperties
      val copyName = props.getString("name").orEmpty().trim()
      if (copyName.isEmpty()) return@forEachItemProperties
      val copyId = props.getString("id").orEmpty().trim()
      val ownerName = targetNameById[owner].orEmpty()
      val prefix = if (ownerName.isEmpty()) "" else "${ownerName}_"
      // The copy is named `<mirrorName>_<sourceName>`; strip that namespace. When the owning Mirror
      // cannot be resolved, fall back to matching a KNOWN source name as a suffix.
      val sourceName =
          when {
            prefix.isNotEmpty() && copyName.startsWith(prefix) -> copyName.removePrefix(prefix)
            else -> sourceIdByName.keys.firstOrNull { it == copyName || copyName.endsWith("_$it") }
          } ?: return@forEachItemProperties
      val sourceId = sourceIdByName[sourceName] ?: return@forEachItemProperties
      out[sourceName] = copyName
      if (copyId.isNotEmpty()) out[sourceId] = copyId
    }
    // -----------------------------------------------------------------------------------------
    // 2nd pass — the Mirror WIDGET configuration itself.
    //
    // The pass above can only map what the designer MATERIALIZED as child items. A reflecting form
    // that was never opened in the designer holds no such copies at all, while its published form
    // still submits the mirrored values under `<widgetName>_<sourceName>` (the live render of
    // `XMirror` prefixes the subtree in the MODEL — see [namespaceElementNames]). The widget is
    // therefore the authoritative source for the RUNTIME names, and it is also what covers an
    // element that is itself mirrored in the source form (a CHAIN of mirrors): its runtime name
    // there is already namespaced (`mir1_field`), and this widget's prefix is simply put in front
    // of
    // it again — exactly what the live render does (`mir2_mir1_field`).
    //
    // Only names INSIDE the mirrored element's subtree (the element itself included) are mapped, so
    // a placeholder that refers to a field of the REFLECTING form is never touched.
    // -----------------------------------------------------------------------------------------
    val sourceFormName =
        runCatching { resolveForm(userContext, sourceFormKey, null)?.name }.getOrNull()
    var widgetMappings = 0
    forEachItemProperties(targetJson) { props ->
      val storedForm = props.getString(Constants.MIRROR_PROPERTY_FORM)?.trim().orEmpty()
      if (!mirrorsForm(storedForm, sourceFormKey, sourceFormName)) return@forEachItemProperties
      val elementRef = props.getString(Constants.MIRROR_PROPERTY_ELEMENT)?.trim().orEmpty()
      val elementKey =
          props.getString(Constants.MIRROR_PROPERTY_ELEMENT_KEY)?.trim()?.takeIf { it.isNotEmpty() }
      if (elementRef.isEmpty() && elementKey == null) return@forEachItemProperties
      // The RUNTIME prefix comes from the widget's NAME, falling back to its element id — exactly
      // like `XMirror.mirrorNamePrefix` does when rendering.
      val widgetName =
          props.getString("name")?.trim().orEmpty().ifBlank {
            props.getString("id")?.trim().orEmpty()
          }
      if (widgetName.isEmpty()) return@forEachItemProperties
      val mirroredRoot =
          resolveElementRef(sourceJson, elementRef, elementKey) ?: return@forEachItemProperties
      val prefix = "${widgetName}_"
      for (sourceName in
          runtimeElementNames(userContext, sourceFormKey, sourceJson, mirroredRoot)) {
        // Overwrites the copy-based entry: the widget config is what the RUNTIME actually uses, so
        // a renamed Mirror widget re-points the reflected paths at the new namespace.
        out[sourceName] = prefix + sourceName
        widgetMappings++
      }
    }
    logger.debug(
        "[MirrorFormAccess] element reference map '{}' -> '{}': {} entr(ies) ({} from the Mirror " +
            "widget config) {}",
        sourceFormKey,
        targetFormKey,
        out.size,
        widgetMappings,
        out.entries.joinToString(", ") { "${it.key}=${it.value}" })
    return out
  }

  /**
   * Whether a Mirror widget's persisted `form` reference names [sourceFormKey].
   *
   * The designer stores the form KEY, but older copies (and forms mirrored from a foreign project)
   * may hold the form TITLE, so the normalized title is accepted as well.
   */
  private fun mirrorsForm(
      storedForm: String,
      sourceFormKey: String,
      sourceFormName: String?
  ): Boolean {
    if (storedForm.isEmpty()) return false
    if (storedForm == sourceFormKey) return true
    return sourceFormName != null &&
        normalizeFormName(storedForm) == normalizeFormName(sourceFormName)
  }

  /** How many nested Mirror levels are followed when resolving RUNTIME element names. */
  private const val MAX_MIRROR_CHAIN_DEPTH = 3

  /** Widget class name of the CodBi Mirror (an unconfigured one still is one). */
  private const val MIRROR_WIDGET_CLASS_NAME = "XMirror"

  /**
   * Every element NAME that [formKey] really SUBMITS at runtime, optionally restricted to the
   * subtree of [rootRef] (the element itself included).
   *
   * A form's own items submit their `properties.name`. In addition, every Mirror widget renders its
   * source element subtree LIVE and prefixes those names with `<widgetName>_`
   * ([namespaceElementNames], called from `XMirror.renderItem`) — so the name a workflow
   * placeholder has to use is the NAMESPACED one, even when the reflecting form was never opened in
   * the designer and therefore holds no persisted copies.
   *
   * Nested Mirrors (a mirrored container that itself contains a Mirror) are followed up to
   * [MAX_MIRROR_CHAIN_DEPTH] levels, and a (form, element) pair already expanded on the current
   * path is not expanded again — the [visited] guard also breaks A -> B -> A cycles between two
   * forms that mirror each other.
   *
   * @param json an already parsed form JSON of [formKey] (avoids a second read) — `null` loads it.
   * @param rootRef element id/name to restrict the walk to; `null` walks the whole form.
   * @return the runtime names in document order (empty when the form cannot be read).
   */
  fun runtimeElementNames(
      userContext: Any?,
      formKey: String?,
      json: JSONObject? = null,
      rootRef: String? = null,
      depth: Int = MAX_MIRROR_CHAIN_DEPTH,
      visited: MutableSet<String> = HashSet(),
  ): Set<String> {
    val formJson = json ?: loadFormJson(userContext, formKey) ?: return emptySet()
    if (!visited.add("${formKey ?: ""}#${rootRef ?: ""}")) return emptySet()
    val index = childrenIndex(formJson)
    val roots: List<JSONObject> =
        if (rootRef == null) {
          formJson.getJSONArray("items")?.let { items ->
            (0 until items.size).mapNotNull { items.getJSONObject(it) }
          } ?: emptyList()
        } else {
          itemJsonByRef(formJson, rootRef)?.let { listOf(it) } ?: emptyList()
        }
    val out = LinkedHashSet<String>()
    val seen = HashSet<String>()
    val queue = ArrayDeque<JSONObject>()
    roots.forEach { queue.add(it) }
    while (queue.isNotEmpty()) {
      val item = queue.removeFirst()
      val props = item.getJSONObject("properties") ?: continue
      val id = props.getString("id").orEmpty()
      val name = props.getString("name").orEmpty()
      val ref = id.ifBlank { name }
      if (ref.isEmpty() || !seen.add(ref)) continue
      val nestedForm = props.getString(Constants.MIRROR_PROPERTY_FORM)?.trim().orEmpty()
      val nestedElement = props.getString(Constants.MIRROR_PROPERTY_ELEMENT)?.trim().orEmpty()
      val nestedElementKey =
          props.getString(Constants.MIRROR_PROPERTY_ELEMENT_KEY)?.trim()?.takeIf { it.isNotEmpty() }
      val isMirrorWidget =
          nestedForm.isNotEmpty() ||
              nestedElement.isNotEmpty() ||
              nestedElementKey != null ||
              item.getString("className").orEmpty().trim() == MIRROR_WIDGET_CLASS_NAME
      if (isMirrorWidget) {
        // A Mirror widget submits no value of its own — it contributes its source subtree under
        // `<widgetName>_` (what the live render does). The read is best-effort: an unresolvable
        // nested form must not break the whole mapping.
        if (depth > 0 && name.isNotEmpty() && nestedForm.isNotEmpty()) {
          val nestedJson = runCatching { loadFormJson(userContext, nestedForm) }.getOrNull()
          val nestedRoot =
              nestedJson?.let { resolveElementRef(it, nestedElement, nestedElementKey) }
          if (nestedJson != null && nestedRoot != null) {
            for (nested in
                runtimeElementNames(
                    userContext, nestedForm, nestedJson, nestedRoot, depth - 1, visited)) {
              out.add("${name}_$nested")
            }
          }
        }
      } else if (name.isNotEmpty()) {
        out.add(name)
      }
      // Its materialized copies (if any) are ordinary items and carry their namespaced names, so
      // they are walked like every other child.
      for (child in childrenOf(index, props)) queue.add(child)
    }
    return out
  }

  /**
   * A Mirror widget of a SAVED form, as the server-side triggered-path sync needs it.
   *
   * @param namePrefix the namespace prefix of the mirrored child items (`<widgetName>_`), i.e. the
   *   namespace the live render registers and the reflected trigger must reference.
   * @param ownedRefsJson the widget's own reference to the paths it already created (JSON array).
   */
  data class MirrorWidgetRef(
      val name: String,
      val elementRef: String,
      val elementKey: String?,
      val namePrefix: String,
      val createTriggeredPaths: Boolean,
      val ownedRefsJson: String?,
  )

  /**
   * The Mirror widgets of [targetFormKey] that mirror [sourceFormKey], read from the SAVED form
   * JSON.
   *
   * This is what lets the server sync the opt-in triggered paths **without the reflecting form
   * being opened in the designer**: a save of the source form can add a new button plus its
   * workflow path, and only a scan of the reflecting form's widgets can tell which element that
   * form mirrors and under which name prefix (the designer's own `applytriggerpaths` only runs
   * while that form is being edited).
   *
   * @return every widget pointing at the source form — including the ones whose opt-in is OFF, so
   *   the caller decides. Empty when the form cannot be read or mirrors nothing from the source.
   */
  fun mirrorWidgets(
      userContext: Any?,
      targetFormKey: String?,
      sourceFormKey: String?
  ): List<MirrorWidgetRef> {
    if (sourceFormKey.isNullOrBlank() || targetFormKey.isNullOrBlank()) return emptyList()
    val json = loadFormJson(userContext, targetFormKey) ?: return emptyList()
    val out = ArrayList<MirrorWidgetRef>()
    forEachItemProperties(json) { props ->
      val form = props.getString(Constants.MIRROR_PROPERTY_FORM)?.trim().orEmpty()
      if (form != sourceFormKey) return@forEachItemProperties
      val element = props.getString(Constants.MIRROR_PROPERTY_ELEMENT)?.trim().orEmpty()
      if (element.isEmpty()) return@forEachItemProperties
      val name = props.getString("name")?.trim().orEmpty()
      out.add(
          MirrorWidgetRef(
              name = name,
              elementRef = element,
              elementKey =
                  props.getString(Constants.MIRROR_PROPERTY_ELEMENT_KEY)?.trim()?.takeIf {
                    it.isNotEmpty()
                  },
              namePrefix = if (name.isEmpty()) "" else "${name}_",
              createTriggeredPaths =
                  asBooleanFlag(props[Constants.MIRROR_PROPERTY_CREATE_TRIGGERED_PATHS]),
              ownedRefsJson = props.getString(Constants.MIRROR_PROPERTY_TRIGGERED_REFS)))
    }
    logger.debug(
        "[MirrorFormAccess] {} Mirror widget(s) of '{}' mirror '{}': {}",
        out.size,
        targetFormKey,
        sourceFormKey,
        out.joinToString(", ") {
          "[${it.name} -> ${it.elementRef}${if (it.createTriggeredPaths) " +paths" else ""}]"
        })
    return out
  }

  /** Reads a persisted flag the designer writes as `true` / `1` / `"true"`. */
  private fun asBooleanFlag(value: Any?): Boolean =
      when (value) {
        null -> false
        is Boolean -> value
        is Number -> value.toInt() != 0
        is String -> value.trim().equals("true", ignoreCase = true) || value.trim() == "1"
        else -> false
      }

  /**
   * Technical NAME of every form element of [formKey], keyed by the element's internal ID.
   *
   * A workflow node or trigger may reference a form element by its internal ID (`xi-btn-5`) instead
   * of its technical name. The mirrored COPIES are named `<mirrorName>_<sourceName>`, never
   * `<mirrorName>_<sourceId>`, so an ID reference has to be translated through this map — prefixing
   * the id itself produces a name that exists nowhere, which is exactly what made a reflected
   * trigger show no selected button and never fire.
   */
  fun elementNamesById(userContext: Any?, formKey: String?): Map<String, String> {
    if (formKey.isNullOrBlank()) return emptyMap()
    val json = loadFormJson(userContext, formKey) ?: return emptyMap()
    val out = LinkedHashMap<String, String>()
    forEachItemProperties(json) { props ->
      val id = props.getString("id").orEmpty().trim()
      val name = props.getString("name").orEmpty().trim()
      if (id.isNotEmpty() && name.isNotEmpty()) out.putIfAbsent(id, name)
    }
    return out
  }

  /** Visits the `properties` object of every item of a form JSON (flat array and nested items). */
  private fun forEachItemProperties(json: JSONObject, action: (JSONObject) -> Unit) {
    val seen = HashSet<String>()
    fun walk(items: JSONArray?) {
      if (items == null) return
      for (index in 0 until items.size) {
        val item = items.getJSONObject(index) ?: continue
        val props = item.getJSONObject("properties") ?: continue
        val ref = props.getString("id").orEmpty().ifBlank { props.getString("name").orEmpty() }
        // Guard against a re-visited item (a nested `items` array plus the flat array both naming
        // it).
        if (ref.isNotEmpty() && !seen.add(ref)) continue
        action(props)
        walk(item.getJSONArray("items"))
      }
    }
    walk(json.getJSONArray("items"))
  }

  /**
   * Renders a single element (and its children) of the CURRENT form from an already-parsed form
   * JSON — used by the per-element preview so the element renders exactly like the frontend (the
   * same server-side designer-preview path the Mirror's hover preview uses), without requiring the
   * form to be persisted under a project key first.
   *
   * @return the rendered node, or `null` when the element cannot be resolved/rendered.
   */
  fun renderElementFromJson(
      json: JSONObject?,
      elementRef: String?,
      renderConfig: IXFormRenderConfig?,
      renderContext: IXFormRenderContext?,
      validationModel: JSONObject? = null
  ): Div? {
    if (json == null || renderConfig == null || renderContext == null) return null
    return try {
      val form = XForm(json)
      val item = findItem(form, null, elementRef) ?: return null
      val node =
          item.render(
              renderConfig,
              HashMap(),
              emptyMap(),
              false,
              renderContext,
              validationModel ?: JSONObject(),
              false,
              false) ?: return null
      itemJsonByRef(json, elementRef)?.let { elementJson ->
        appendDescendants(
            childrenIndex(json),
            xItemsByRef(form),
            elementJson,
            node,
            renderConfig,
            renderContext,
            0,
            HashSet(),
            validationModel)
      }
      node
    } catch (x: Exception) {
      logger.warn("[MirrorFormAccess] renderElementFromJson failed: {}", x.message)
      null
    }
  }

  /** Convenience wrapper around [renderElementFromJson] that returns the rendered HTML string. */
  fun renderElementFromJsonHtml(
      json: JSONObject?,
      elementRef: String?,
      renderConfig: IXFormRenderConfig?,
      renderContext: IXFormRenderContext?
  ): String? = renderElementFromJson(json, elementRef, renderConfig, renderContext)?.write()

  /**
   * Renders the **entire** current form — every ROOT element plus all its descendants — from an
   * already-parsed form JSON, returning the concatenated inner `<form>` markup.
   *
   * This is the backend half of the per-element **whole-form preview**: the DOM is built here
   * exactly like the Mirror's element preview (item.render + [appendDescendants]), then loaded into
   * a hidden, same-origin iframe where the FORMCYCLE + CodBi runtime scripts initialize every
   * element/functionality like on a published form — giving full form-level fidelity (navigator,
   * conditional visibility, per-element functionalities) instead of patching a single element.
   *
   * We deliberately do NOT use `XFormRenderer.getRenderedForm`: that platform entry point requires
   * the server's provider stack (render-callback / meta-data / v-rules / replacer / language / item
   * providers) which a plugin servlet cannot supply.
   *
   * @return the inner form markup, or `null` when the form cannot be rendered.
   */
  fun renderWholeFormBody(
      json: JSONObject?,
      renderConfig: IXFormRenderConfig?,
      renderContext: IXFormRenderContext?
  ): String? {
    if (json == null || renderConfig == null || renderContext == null) return null
    return try {
      val form = XForm(json)
      val itemsByRef = xItemsByRef(form)
      val index = childrenIndex(json)
      // Every element that is referenced as somebody's child is NOT a root element.
      val childRefs = HashSet<String>()
      for (children in index.values) {
        for (child in children) {
          val props = child.getJSONObject("properties") ?: continue
          props.getString("id")?.takeIf { it.isNotBlank() }?.let { childRefs.add(it) }
          props.getString("name")?.takeIf { it.isNotBlank() }?.let { childRefs.add(it) }
        }
      }
      val container = Div()
      val seen = HashSet<String>()
      val items = json.getJSONArray("items") ?: return ""
      for (i in 0 until items.size) {
        val itemJson = items.getJSONObject(i) ?: continue
        val props = itemJson.getJSONObject("properties") ?: continue
        val id = props.getString("id").orEmpty()
        val name = props.getString("name").orEmpty()
        val ref = id.ifBlank { name }
        if (ref.isEmpty() || childRefs.contains(id) || childRefs.contains(name)) continue
        val item = itemsByRef[ref] ?: itemsByRef[name] ?: continue
        if (!seen.add(ref)) continue
        val node =
            item.render(
                renderConfig,
                HashMap(),
                emptyMap(),
                false,
                renderContext,
                JSONObject(),
                false,
                false) ?: continue
        container.children.add(node)
        node.setParent(container)
        appendDescendants(index, itemsByRef, itemJson, node, renderConfig, renderContext, 0, seen)
      }
      container.write()
    } catch (x: Exception) {
      logger.warn("[MirrorFormAccess] renderWholeFormBody failed: {}", x.message)
      null
    }
  }

  /** Extracts the form's own user CSS (`form.getUserCSS()`), or `""`. */
  fun userCssOf(form: XForm): String =
      try {
        form.getUserCSS().orEmpty()
      } catch (x: Exception) {
        logger.warn("[MirrorFormAccess] userCssOf failed: {}", x.message)
        ""
      }

  /** Locates an [XItem] inside the parsed foreign [XForm] by id or name. */
  fun findItem(form: XForm, formKey: String?, elementRef: String?): XItem? {
    val wanted = elementRef?.trim().orEmpty()
    if (wanted.isEmpty()) return null
    val items = form.getXItems() ?: return null
    return items.values.firstOrNull { it.getId() == wanted || it.getName() == wanted }
  }

  /**
   * Resolves the element reference to use inside [json]:
   * 1. the stored [elementRef] (id, or name as a legacy fallback) still exists → use its id;
   * 2. otherwise, an element whose TECHNICAL NAME equals [elementKey] (e.g. `txt6`) → use its id;
   * 3. otherwise `null` (the linked element is gone).
   *
   * This is what lets a Mirror recover when the source element was deleted and recreated under the
   * same designer name: the internal id changed, the technical name did not.
   */
  private fun resolveElementRef(
      json: JSONObject,
      elementRef: String?,
      elementKey: String?
  ): String? {
    val wantedName = elementKey?.trim().orEmpty()
    val byRef = itemJsonByRef(json, elementRef)
    if (byRef != null) {
      val props = byRef.getJSONObject("properties") ?: return null
      val id = props.getString("id").orEmpty()
      val actualName = props.getString("name").orEmpty()
      val ref = id.ifBlank { actualName }
      if (wantedName.isEmpty() || actualName == wantedName) {
        return ref
      }
      // The stored id still exists but now carries a DIFFERENT technical name. Prefer an element
      // that still has the stored name (the original was deleted and another element reused its
      // id).
      val items = json.getJSONArray("items") ?: return ref
      for (i in 0 until items.size) {
        val otherProps = items.getJSONObject(i)?.getJSONObject("properties") ?: continue
        val otherId = otherProps.getString("id").orEmpty()
        val otherName = otherProps.getString("name").orEmpty()
        if (otherName == wantedName && otherId.isNotBlank() && otherId != id) {
          return otherId
        }
      }
      // No element carries the stored name any more — the existing id is the renamed original.
      return ref
    }
    if (wantedName.isEmpty()) return null
    val items = json.getJSONArray("items") ?: return null
    for (i in 0 until items.size) {
      val props = items.getJSONObject(i)?.getJSONObject("properties") ?: continue
      if (props.getString("name").orEmpty() == wantedName) {
        return props.getString("id").orEmpty().ifBlank { wantedName }
      }
    }
    return null
  }

  /**
   * Finds the raw persist JSON of an element (by id or name) inside an already-parsed form JSON.
   */
  private fun itemJsonByRef(json: JSONObject, ref: String?): JSONObject? {
    val items = json.getJSONArray("items") ?: return null
    val wanted = ref?.trim().orEmpty()
    if (wanted.isEmpty()) return null
    for (i in 0 until items.size) {
      val item = items.getJSONObject(i) ?: continue
      val props = item.getJSONObject("properties") ?: continue
      if (wanted == props.getString("id") || wanted == props.getString("name")) return item
    }
    return null
  }

  /**
   * Maps a parent key (element id or name) to its child element JSONs. Children are declared either
   * via the child's `parentid` or via the container's `properties.elements` list.
   *
   * The `elements` list is resolved by BOTH id and name (FORMCYCLE stores ids in some versions and
   * names in others), and every child is registered under BOTH the parent's id and name, so a
   * lookup by either key always finds it. Missing the id case was why nested fields inside a
   * container were dropped (only the container's direct, `parentid`-based children were found).
   */
  private fun childrenIndex(json: JSONObject): Map<String, List<JSONObject>> {
    val items = json.getJSONArray("items") ?: return emptyMap()
    val byRef = HashMap<String, JSONObject>()
    for (i in 0 until items.size) {
      val item = items.getJSONObject(i) ?: continue
      val props = item.getJSONObject("properties") ?: continue
      val id = props.getString("id").orEmpty()
      val name = props.getString("name").orEmpty()
      if (id.isNotEmpty()) byRef[id] = item
      if (name.isNotEmpty()) byRef.putIfAbsent(name, item)
    }
    val out = HashMap<String, MutableList<JSONObject>>()
    fun add(parent: String, child: JSONObject) {
      if (parent.isEmpty()) return
      out.getOrPut(parent) { ArrayList() }.add(child)
    }
    for (i in 0 until items.size) {
      val item = items.getJSONObject(i) ?: continue
      val props = item.getJSONObject("properties") ?: continue
      val parentId = props.getString("parentid").orEmpty()
      if (parentId.isNotEmpty()) add(parentId, item)
      val elements = props.getJSONArray("elements")
      if (elements != null) {
        val selfId = props.getString("id").orEmpty()
        val selfName = props.getString("name").orEmpty()
        for (j in 0 until elements.size) {
          val childRef = elements.getString(j) ?: continue
          byRef[childRef]?.let { child ->
            add(selfId, child)
            add(selfName, child)
          }
        }
      }
    }
    return out
  }

  /** Indexes the parsed form's [XItem]s by both id and name. */
  private fun xItemsByRef(form: XForm): Map<String, XItem> {
    val all = form.getXItems() ?: return emptyMap()
    val map = HashMap<String, XItem>()
    for (item in all.values) {
      val id = item.getId()
      if (!id.isNullOrBlank()) map[id] = item
      val name = item.getName()
      if (!name.isNullOrBlank()) map.putIfAbsent(name, item)
    }
    return map
  }

  /**
   * Renders the direct children of [parentJson] into the container's CONTENT element and recurses,
   * so a mirrored container includes its child elements exactly once (guarding against cycles and
   * depth blow-ups).
   *
   * Rendering a single item via [XItem.render] produces the item's OWN markup, whose outer wrapper
   * already contains the item (e.g. `<div class="xm-item-div"><div class="XFieldSetWrapper">`
   * `<fieldset>…</fieldset></div>…</div>`). Appending children to the OUTER wrapper put them BESIDE
   * the fieldset instead of inside it (the frontend rendered them as siblings). The correct insert
   * point is the element FORMCYCLE marks with `data-xm-appendable="<ref>"` (the `<fieldset>` / the
   * container's `.XItem` div) — the same marker the designer uses.
   */
  private fun appendDescendants(
      index: Map<String, List<JSONObject>>,
      itemsByRef: Map<String, XItem>,
      parentJson: JSONObject,
      parentNode: FertileNode,
      renderConfig: IXFormRenderConfig,
      renderContext: IXFormRenderContext,
      depth: Int,
      seen: MutableSet<String>,
      validationModel: JSONObject? = null
  ) {
    if (depth > 64) return
    val props = parentJson.getJSONObject("properties") ?: return
    val parentId = props.getString("id").orEmpty()
    val parentName = props.getString("name").orEmpty()
    val parentRef = parentId.ifBlank { parentName }
    val target = findAppendTarget(parentNode, parentRef) ?: parentNode
    val children = LinkedHashSet<JSONObject>()
    for (key in listOf(parentId, parentName)) {
      if (key.isNotEmpty()) children.addAll(index[key].orEmpty())
    }
    for (childJson in children) {
      val childProps = childJson.getJSONObject("properties") ?: continue
      val childName = childProps.getString("name").orEmpty()
      val childId = childProps.getString("id").orEmpty()
      val childRef = childId.ifBlank { childName }
      if (childRef.isEmpty() || !seen.add(childRef)) continue
      val childItem = itemsByRef[childRef] ?: itemsByRef[childName] ?: continue
      // Passing the SHARED validation model makes FORMCYCLE register the child's conditions
      // (hiddenif & co.) exactly as it does for the items of a normally rendered form.
      val childNode =
          childItem.render(
              renderConfig,
              HashMap(),
              emptyMap(),
              false,
              renderContext,
              validationModel ?: JSONObject(),
              false,
              false) ?: continue
      target.children.add(childNode)
      childNode.setParent(target)
      appendDescendants(
          index,
          itemsByRef,
          childJson,
          childNode,
          renderConfig,
          renderContext,
          depth + 1,
          seen,
          validationModel)
    }
  }

  /**
   * Finds, within a rendered item's markup, the element its children must be appended to: the node
   * carrying `data-xm-appendable="<ref>"`. Returns `null` when the item has no such marker (a
   * leaf).
   */
  private fun findAppendTarget(node: Node, ref: String): FertileNode? {
    if (ref.isEmpty()) return null
    if (node is FertileNode) {
      if (node.getAttribute("data-xm-appendable") == ref) return node
      for (child in node.children) {
        findAppendTarget(child, ref)?.let {
          return it
        }
      }
    }
    return null
  }

  // endregion Rendering

  // region Version history

  /** One published form version with its attribution. */
  data class FormVersionInfo(
      val id: Long,
      val versionNumber: Long,
      val createdAt: String?,
      val createdBy: String?,
      val modifiedAt: String?,
      val modifiedBy: String?,
      /** Whether this is the currently active (published) version. */
      val active: Boolean = false
  )

  /** One backup row (`file_form_version_bak` / `file_wf_version_bak`) with its attribution. */
  data class VersionBackupInfo(
      val id: Long,
      val createdAt: String?,
      val createdBy: String?,
      val name: String?
  )

  /**
   * Every published version of the referenced form, oldest first. Author/editor/timestamps come
   * from the version's `FormVersionDatei` (the `AFileEntity` columns), which is where FORMCYCLE
   * stores them — `FormVersion` itself has no user columns.
   */
  fun formVersions(
      userContext: Any?,
      formKey: String?,
      formName: String? = null
  ): List<FormVersionInfo> {
    val resolved = resolveForm(userContext, formKey, formName) ?: return emptyList()
    return try {
      val versions =
          apiCall("FORMVERSION", "getByProjekt", userContext, resolved.project) as? List<*>
              ?: return emptyList()
      versions
          .filterNotNull()
          .mapNotNull { v ->
            val id = invoke(v, "getId") as? Long ?: return@mapNotNull null
            val number =
                ((invoke(v, "getVersionsNummer") as? Number)?.toLong()
                    ?: (invoke(v, "getVersionNumber") as? Number)?.toLong()
                    ?: id)
            FormVersionInfo(
                id = id,
                versionNumber = number,
                createdAt = isoOf(invoke(v, "getAngelegtAm")),
                createdBy = invoke(v, "getErsteller") as? String,
                modifiedAt = isoOf(invoke(v, "getLetzteAenderungAm")),
                modifiedBy = invoke(v, "getBearbeiter") as? String,
                active = invoke(v, "isActiveVersion") as? Boolean ?: false)
          }
          .sortedBy { it.id }
    } catch (x: Exception) {
      logger.warn("[MirrorFormAccess] formVersions failed for '{}': {}", formKey, x.message)
      emptyList()
    }
  }

  /**
   * Everything that decides whether a form is **publicly reachable** — the licence for a
   * `PUBLISHED_ONLY` scope. Requirement (agreed with the operator):
   *
   * ```
   * published = hasActiveVersion              // an active form version exists
   *          && freigabeStatus == FREIGEGEBEN // that version is released
   *          && online                       // project aktiv + inside its availability window
   *          && assignedToActiveFrontendServer // published to at least one ACTIVE frontend server
   * ```
   *
   * Each part is reported individually so the decision is explainable from the log.
   */
  data class PublicationState(
      /** An active form version exists (`Projekt.getActiveVersion() != null`). */
      val hasActiveVersion: Boolean,
      /** `FormVersion.getFreigabeStatus()` — must be `FREIGEGEBEN` to count as public. */
      val freigabeStatus: String,
      /** `Projekt.isOnline()` — `!ProjektUtils.isOffline(projekt)` (aktiv + availability window). */
      val online: Boolean,
      /** `Projekt.isActiveOnServer(frontendServer)` for at least one **active** frontend server. */
      val assignedToActiveFrontendServer: Boolean,
  ) {
    val published: Boolean
      get() =
          hasActiveVersion &&
              online &&
              assignedToActiveFrontendServer &&
              freigabeStatus.trim().equals(RELEASED_STATUS, ignoreCase = true)

    companion object {
      /** The only release state that makes a version publicly available. */
      const val RELEASED_STATUS: String = "FREIGEGEBEN"
    }
  }

  /**
   * Publication lookup for a **loaded** project entity (the submit path has it as
   * `IFormRequestContext.projekt`).
   *
   * The release status is read from the version list returned by `FORMVERSION.getByProjekt` — those
   * instances are initialized by the API, whereas `project.getActiveVersion()` is often an
   * uninitialized proxy whose `getFreigabeStatus()` throws and would silently look "released".
   *
   * @return the state, or `null` when the project cannot be inspected.
   */
  fun publicationState(userContext: Any?, project: Any?): PublicationState? {
    if (project == null) return null
    return runCatching {
          val online = invoke(project, "isOnline") as? Boolean ?: return null
          val versions =
              runCatching {
                    apiCall("FORMVERSION", "getByProjekt", userContext, project) as? List<*>
                  }
                  .getOrNull()
          val active =
              versions?.filterNotNull()?.firstOrNull {
                invoke(it, "isActiveVersion") as? Boolean ?: false
              }
          val activeVersionEntity = active ?: invoke(project, "getActiveVersion")
          val status =
              activeVersionEntity
                  ?.let { runCatching { invoke(it, "getFreigabeStatus") }.getOrNull() }
                  ?.toString()
                  .orEmpty()
          PublicationState(
              hasActiveVersion = activeVersionEntity != null,
              freigabeStatus = status,
              online = online,
              assignedToActiveFrontendServer =
                  assignedToActiveFrontendServer(userContext, project) ?: false)
        }
        .getOrNull()
  }

  /**
   * Publication lookup by project id (servlet path): loads the project through
   * `PROJEKT.getInitializedById` and delegates to [publicationState].
   *
   * @return the state, or `null` when the project/API cannot be read (the caller then fails safe).
   */
  fun projectPublicationState(userContext: Any?, projectId: Long?): PublicationState? {
    if (userContext == null || projectId == null || projectId <= 0L) return null
    // `getInitializedById` is the "designer" loader and can answer null for a context without
    // project rights (which is exactly what a servlet call has). The plain `getById` then still
    // resolves the row, so try both before giving up.
    val project =
        PROJECT_LOADERS.firstNotNullOfOrNull { loader ->
          runCatching { apiCall("PROJEKT", loader, userContext, projectId) }.getOrNull()
        } ?: return null
    return publicationState(userContext, project)
  }

  /** Project loaders tried in order (see [projectPublicationState]). */
  private val PROJECT_LOADERS: List<String> = listOf("getInitializedById", "getById")

  /**
   * The frontend-server **links** through which [project] is provided
   * (`MANDANT_FRONTEND_SERVER.getByProject`) — this is the entity that carries `isAllowAllForms`, so
   * it is the only correct source for "published to a frontend": a link with `allowAllForms=true`
   * serves every form although the project's own restriction list is empty (which made
   * `isActiveOnServer(FrontendServer)` return false for a genuinely public form).
   *
   * @return the links, or `null` when the API is unavailable.
   */
  fun mandantFrontendServersOfProject(userContext: Any?, project: Any?): List<Any>? {
    if (project == null) return null
    return runCatching {
          (apiCall("MANDANT_FRONTEND_SERVER", "getByProject", userContext, project) as? List<*>)
              ?.filterNotNull()
        }
        .getOrNull()
  }

  /**
   * `true` when at least one **active** frontend-server link provides this project.
   *
   * `Projekt.isActiveOnServer(MandantFrontendServer)` already honours `allowAllForms`, so a link that
   * serves all forms counts even when the project has no explicit entry.
   *
   * @return `true`/`false`, or `null` when the links cannot be read.
   */
  fun assignedToActiveFrontendServer(userContext: Any?, project: Any?): Boolean? {
    val links = mandantFrontendServersOfProject(userContext, project) ?: return null
    return isProvidedByActiveLink(project, links)
  }

  /** Evaluates "provided by at least one active frontend link" over already loaded [links]. */
  fun isProvidedByActiveLink(project: Any?, links: Collection<*>): Boolean {
    if (project == null) return false
    val method =
        project.javaClass.methods.firstOrNull {
          it.name == "isActiveOnServer" &&
              it.parameterCount == 1 &&
              it.parameterTypes[0].simpleName == "MandantFrontendServer"
        } ?: return false
    return links.filterNotNull().any { link ->
      val server = invoke(link, "getFrontendserver")
      val serverActive = invoke(server, "isAktiv") as? Boolean ?: false
      serverActive &&
          runCatching { method.invoke(project, link) as? Boolean ?: false }.getOrDefault(false)
    }
  }

  /**
   * Failure-aware "does this form have an active (published) version?" lookup for the *render-time*
   * protection decision ([com.github.xima_formcycle_entwicklerkreis.fc.plugin.codbi.logic.guard
   * .GuardianPublication]).
   *
   * Returning `null` for "could not determine" is the whole point: on a split master/frontend
   * deployment the frontend instance may be unable to reach the FORMCYCLE `FORMVERSION` (or `PROJEKT`)
   * API. That must NOT be confused with "the form is unpublished" — which would silently drop the
   * Guardian protection. The caller treats `null` fail-safe as *published*.
   *
   * @return `true` (has an active version), `false` (lookup succeeded, no active version) or `null`
   *   (lookup could not be performed).
   */
  fun hasActiveFormVersion(
      userContext: Any?,
      formKey: String?,
      formName: String? = null
  ): Boolean? {
    val resolved = resolveForm(userContext, formKey, formName) ?: return null
    return try {
      val versions =
          apiCall("FORMVERSION", "getByProjekt", userContext, resolved.project) as? List<*>
              ?: return null
      versions.filterNotNull().any { invoke(it, "isActiveVersion") as? Boolean ?: false }
    } catch (x: Exception) {
      logger.warn("[MirrorFormAccess] hasActiveFormVersion failed for '{}': {}", formKey, x.message)
      null
    }
  }

  /** The persist JSON (the `items` document) of one specific form version. */
  fun formJsonForVersion(
      userContext: Any?,
      formKey: String?,
      versionId: Long,
      formName: String? = null
  ): JSONObject? {
    val resolved = resolveForm(userContext, formKey, formName) ?: return null
    return try {
      val versions =
          apiCall("FORMVERSION", "getByProjekt", userContext, resolved.project) as? List<*>
              ?: return null
      val target =
          versions.filterNotNull().firstOrNull { (invoke(it, "getId") as? Long) == versionId }
              ?: return null
      apiCall("FORMVERSION", "getFormAsJSON", userContext, target) as? JSONObject
    } catch (x: Exception) {
      logger.warn(
          "[MirrorFormAccess] formJsonForVersion({}) failed for '{}': {}",
          versionId,
          formKey,
          x.message)
      null
    }
  }

  /**
   * The backup rows attached to one form version (the saves between two publishes). Metadata only —
   * the payload is the encrypted file data, which the version history does not diff.
   */
  fun formVersionBackups(userContext: Any?, versionId: Long): List<VersionBackupInfo> =
      nativeBackupRows(
          userContext,
          "SELECT id, date_created, user_name_created, name FROM file_form_version_bak " +
              "WHERE entity_id = ? ORDER BY id",
          versionId)

  /**
   * The persisted form JSON of one form-version backup.
   *
   * `FormVersionBackupDao.doBackup` copies the FormVersion's file data byte-for-byte (filename
   * `perstist.fcp`) and `FormVersionAPI.getFormAsString` proves that data is UTF-8 JSON — so a
   * backup can be diffed exactly like a published version. This is what gives the report a real
   * per-SAVE history: FORMCYCLE updates the same `FormVersion` in place on publish, so the version
   * rows alone cannot show "the save before the last one".
   */
  fun formVersionBackupJson(userContext: Any?, backupId: Long): String? =
      jpaSingle(
          userContext,
          "SELECT b FROM de.xima.fc.entities.FormVersionBackup b WHERE b.id = ?1",
          backupId) { backup ->
            runCatching { invoke(backup, "getDaten") as? ByteArray }
                .getOrNull()
                ?.toString(Charsets.UTF_8)
                ?.takeIf { it.isNotBlank() }
          }

  /** The project's ACTIVE workflow version id, or `null` when the form has no workflow. */
  fun activeWorkflowVersionId(
      userContext: Any?,
      formKey: String?,
      formName: String? = null
  ): Long? {
    val resolved = resolveForm(userContext, formKey, formName) ?: return null
    return try {
      val version =
          apiCall("WORKFLOW_VERSION_API", "getActiveByProject", userContext, resolved.project)
      (version?.let { invoke(it, "getId") as? Long })
    } catch (x: Exception) {
      logger.warn(
          "[MirrorFormAccess] activeWorkflowVersionId failed for '{}': {}", formKey, x.message)
      null
    }
  }

  /**
   * The rotated workflow backups of the active workflow version (`file_wf_version_bak`), oldest
   * first. FORMCYCLE caps them at `workflow_version.max_backups` (default 10).
   */
  fun workflowVersionBackups(userContext: Any?, workflowVersionId: Long): List<VersionBackupInfo> =
      nativeBackupRows(
          userContext,
          "SELECT id, date_created, user_name_created, name FROM file_wf_version_bak " +
              "WHERE entity_id = ? ORDER BY id",
          workflowVersionId)

  /** The persisted JSON of one workflow backup, or `null` when it cannot be read. */
  fun workflowBackupJson(userContext: Any?, backupId: Long): String? =
      jpaSingle(
          userContext,
          "SELECT b FROM de.xima.fc.entities.WorkflowVersionBackup b WHERE b.id = ?1",
          backupId) { backup ->
            runCatching { invoke(backup, "getPersistJson") as? String }
                .getOrElse {
                  logger.warn(
                      "[MirrorFormAccess] workflowBackupJson({}) failed: {}", backupId, it.message)
                  null
                }
          }

  /**
   * Builds the **live** workflow structure JSON for a workflow version directly from the relational
   * model (tasks via the process, nodes via their owning task), then assembles each task's
   * `trigger` + `rootNode` and nests every node's `children`. This is the same JPQL the designer /
   * assistant structure context uses — numeric ids, explicit `parent.id`/`rootNode.id`, nested
   * `children` — so the tolerant graph walker
   * ([com.github.xima_formcycle_entwicklerkreis.fc.plugin.codbi.logic.history.WorkflowHistoryDiff.collectGraph])
   * can render the designer-matching execution paths (instead of an opaque snapshot whose schema it
   * cannot reliably trace).
   *
   * @return the serialized JSON array string, or `null` when the version has no tasks / cannot be
   *   read.
   */
  fun workflowStructureJson(userContext: Any?, workflowVersionId: Long): String? {
    if (userContext == null || workflowVersionId <= 0) return null
    return try {
      val factoryClass = Class.forName("de.xima.fc.jpa.context.EntityContextFactory")
      val ucClass = Class.forName("de.xima.fc.user.UserContext")
      val entityContext =
          factoryClass.getMethod("newEntityContext", ucClass).invoke(null, userContext)
              ?: return null
      try {
        val em = entityContext.javaClass.getMethod("getEm").invoke(entityContext) ?: return null
        val taskRows = jpqlRows(em, workflowVersionId, TASK_JPQL)
        if (taskRows.isEmpty()) return null
        val nodeRows = jpqlRows(em, workflowVersionId, NODE_JPQL)

        val nodesById = HashMap<String, JSONObject>()
        val childrenByParent = HashMap<String, MutableList<String>>()
        for (row in nodeRows) {
          // jpqlRows wraps each non-array result as `arrayOf(it)`, so NODE_JPQL (which selects
          // whole
          // entities) yields a single-element row whose [0] is the WorkflowNode entity.
          if (row.isEmpty()) continue
          // NODE_JPQL returns whole entities; resolve the semantic type/name via the entity class's
          // getType()/getName()/getDescription() (same "IWorkflowNodeTypeProviding.getType()" that
          // WorkflowMirrorAccess.sourceLane reflects) so the real FC_* and SEQUENCE types surface
          // instead of the generic persisted `n.type` discriminator ("NODE"/"NODES").
          val fields = row[0]?.let { nodeReflect(it) } ?: continue
          if (fields.size < 6) continue
          val id = fields[0]?.toString() ?: continue
          val parentId = fields[5]?.toString()
          if (!parentId.isNullOrBlank()) {
            childrenByParent.getOrPut(parentId) { mutableListOf() }.add(id)
          }
          val node = JSONObject()
          node.put("id", id)
          node.put("type", fields[1]?.toString() ?: "")
          node.put("name", fields[2]?.toString() ?: "")
          fields[3]?.let { node.put("description", it.toString()) }
          putCustomParams(node, fields[4]?.toString())
          // FC_CHANGE_STATE carries only a `targetState: {uuid, entityClass}` reference; the real
          // state name/description live on the referenced WorkflowState entity. Resolve them so the
          // graph's "Aktuelle Eigenschaften" shows the actual target state instead of the raw node.
          if (node.getString("type") == "FC_CHANGE_STATE") resolveTargetState(em, node)
          nodesById[id] = node
        }
        for ((parentId, childIds) in childrenByParent) {
          val parent = nodesById[parentId] ?: continue
          val arr = JSONArray()
          for (cid in childIds) {
            nodesById[cid]?.let { arr.add(it) }
          }
          parent.put("children", arr)
        }

        val list = JSONArray()
        for (row in taskRows) {
          // jpqlRows returns each row as an `Array<*>` (TASK_JPQL projects concrete columns).
          if (row.size < 7) continue
          val t = JSONObject()
          val taskName = row[1]?.toString() ?: ""
          val taskDescription = row[2]?.toString() ?: ""
          t.put("name", taskName)
          t.put("description", taskDescription)
          val trigger = JSONObject()
          val triggerType = row[3]?.toString() ?: ""
          trigger.put("type", triggerType)
          putCustomParams(trigger, row[5]?.toString())
          // Make the trigger node self-describing in the graph: surface the trigger's submit-button
          // name as its `name` ("Name des Absendeknopfs"), the trigger's own name, or the step's
          // name, and carry the step's description so the label builder can show both. The raw
          // customParameters body is still kept for the change diff.
          trigger.put(
              "name",
              submitButtonNameOf(row[5]?.toString())
                  ?: (row[4]?.toString()?.takeIf { it.isNotBlank() } ?: taskName))
          if (taskDescription.isNotBlank()) trigger.put("description", taskDescription)
          t.put("trigger", trigger)
          val rootNodeId = row[6]?.toString()
          if (!rootNodeId.isNullOrBlank()) {
            nodesById[rootNodeId]?.let { t.put("rootNode", it) }
          }
          list.add(t)
        }
        JSON.toJSONString(list)
      } finally {
        runCatching { entityContext.javaClass.getMethod("close").invoke(entityContext) }
      }
    } catch (x: Exception) {
      logger.warn(
          "[MirrorFormAccess] workflowStructureJson failed for {}: {}",
          workflowVersionId,
          x.message)
      null
    }
  }

  private const val TASK_JPQL =
      "SELECT t.id, t.name, t.description, t.trigger.type, t.trigger.name, t.trigger.customParameters, " +
          "t.rootNode.id FROM de.xima.fc.entities.WorkflowTask t JOIN t.process wp " +
          "JOIN wp.version wv WHERE wv.id = ?1"

  private const val NODE_JPQL =
      "SELECT n FROM de.xima.fc.entities.WorkflowNode n JOIN n.task wta JOIN wta.process wp " +
          "JOIN wp.version wv WHERE wv.id = ?1 ORDER BY n.id"

  /**
   * JPQL that resolves a `WorkflowState` by its UUID (FC_CHANGE_STATE stores its target as a UUID
   * reference).
   */
  // The WorkflowState UUID is NOT a persistent JPQL property (neither `s.uuid` nor `s.uuidObject`
  // resolves) — it is only exposed through the Java getUUIDObject() method. So we load ALL states
  // (no WHERE clause, to avoid property resolution) and filter the entities in Kotlin by comparing
  // getUUIDObject() to the target uuid. This mirrors AIWorkflowAssistant.resolveStateUuid.
  private const val ALL_STATES_JPQL = "SELECT s FROM de.xima.fc.entities.WorkflowState s"

  /** Runs a positional-parameter JPQL query inside the open [em] and returns the raw rows. */
  private fun jpqlRows(em: Any, idParam: Long, jpql: String): List<Array<*>> {
    return try {
      val query =
          em.javaClass.getMethod("createQuery", String::class.java).invoke(em, jpql)
              ?: return emptyList()
      val setter =
          query.javaClass.methods.firstOrNull {
            it.name == "setParameter" &&
                it.parameterCount == 2 &&
                (it.parameterTypes[0] == Integer.TYPE ||
                    it.parameterTypes[0] == Integer::class.java)
          }
              ?: query.javaClass.methods.firstOrNull {
                it.name == "setParameter" && it.parameterCount == 2
              }
              ?: return emptyList()
      setter.invoke(query, 1, idParam)
      @Suppress("UNCHECKED_CAST")
      (query.javaClass.getMethod("getResultList").invoke(query) as? List<*>)?.mapNotNull {
        (it as? Array<*>) ?: arrayOf(it)
      } ?: emptyList()
    } catch (x: Exception) {
      logger.warn("[MirrorFormAccess] jpqlRows failed ({}): {}", jpql, x.message)
      emptyList()
    }
  }

  /**
   * Resolves the six node fields used by [workflowStructureJson] from a whole `WorkflowNode`
   * entity. The persisted `n.type` column is a generic discriminator ("NODE"/"NODES"); the semantic
   * type (FC_EMAIL, SEQUENCE, …) is exposed through the entity class's `getType()` — the same
   * "IWorkflowNodeTypeProviding" method `WorkflowMirrorAccess.sourceLane()` reflects for the mirror
   * feature. Reflection keeps this read-only path independent of the concrete FORMCYCLE subclasses.
   */
  private fun nodeReflect(node: Any): Array<Any?>? {
    return try {
      val cls = node.javaClass
      val id = runCatching { cls.getMethod("getId").invoke(node) }.getOrNull()
      val type = runCatching { cls.getMethod("getType").invoke(node) }.getOrNull()
      val name = runCatching { cls.getMethod("getName").invoke(node) }.getOrNull()
      val description = runCatching { cls.getMethod("getDescription").invoke(node) }.getOrNull()
      val custom = runCatching { cls.getMethod("getCustomParameters").invoke(node) }.getOrNull()
      val parentId =
          runCatching { cls.getMethod("getParent").invoke(node) }
              .getOrNull()
              ?.let { parent ->
                runCatching { parent.javaClass.getMethod("getId").invoke(parent) }.getOrNull()
              }
      arrayOf(id, type, name, description, custom, parentId)
    } catch (_: Exception) {
      null
    }
  }

  private fun putCustomParams(target: JSONObject, custom: String?) {
    if (custom.isNullOrBlank()) return
    try {
      val parsed = JSON.parse(custom)
      target.put("customParameters", parsed ?: custom)
    } catch (_: Exception) {
      // Unknown key: the graph label extractor reads string keys, so fall back to the raw body.
      target.put("customParameters", custom)
    }
  }

  /**
   * Resolves an FC_CHANGE_STATE node's `targetState` UUID reference to its `WorkflowState` entity
   * and surfaces the referenced state's name/description on the node JSON. An FC_CHANGE_STATE node
   * itself has no meaningful `name`/`description` — the designer configures those on the target
   * state — so without this the graph's "Aktuelle Eigenschaften" fell back to the generic "Change
   * form state" label and never showed the state description. Reflection keeps this read-only path
   * decoupled from the concrete FORMCYCLE entity API (mirrors [nodeReflect]).
   */
  private fun resolveTargetState(em: Any?, node: JSONObject) {
    if (em == null) return
    val custom = node.getJSONObject("customParameters") ?: return
    val target = custom.getJSONObject("targetState") ?: return
    val uuidRaw = target.getString("uuid")?.takeIf { it.isNotBlank() } ?: return
    val uuid = runCatching { UUID.fromString(uuidRaw) }.getOrNull() ?: return
    logger.debug("[MirrorFormAccess] resolveTargetState entering for uuid {}", uuid)
    try {
      val query =
          em.javaClass.getMethod("createQuery", String::class.java).invoke(em, ALL_STATES_JPQL)
              ?: return
      val rows = query.javaClass.getMethod("getResultList").invoke(query) as? List<*> ?: return
      // Filter the loaded entities in Kotlin: the UUID is only reachable through the Java
      // getUUIDObject() method (no persistent JPQL property), so compare that value to the target.
      val getUuidObject = rows.filterNotNull().firstOrNull()?.javaClass?.getMethod("getUUIDObject")
      if (getUuidObject == null) {
        logger.warn(
            "[MirrorFormAccess] resolveTargetState no getUUIDObject on {} for uuid {}",
            rows.filterNotNull().firstOrNull()?.javaClass?.name ?: "?",
            uuid)
        return
      }
      logger.debug(
          "[MirrorFormAccess] resolveTargetState loaded {} states for uuid {}", rows.size, uuid)
      val state =
          rows.filterNotNull().firstOrNull { s -> (getUuidObject.invoke(s)) == uuid }
              ?: run {
                logger.warn(
                    "[MirrorFormAccess] resolveTargetState no WorkflowState matches uuid {}", uuid)
                return
              }
      val cls = state.javaClass
      val name = runCatching { cls.getMethod("getName").invoke(state) as? String }.getOrNull()
      val description =
          runCatching { cls.getMethod("getDescription").invoke(state) as? String }.getOrNull()
      logger.debug(
          "[MirrorFormAccess] resolveTargetState state {} name='{}' desc='{}'",
          cls.name,
          name,
          description)
      // Override the node's own (generic) label with the actual target workflow state so the
      // graph's "Aktuelle Eigenschaften" shows the real target state instead of the raw node:
      // the FC_CHANGE_STATE node normally carries a non-blank default name ("Change form state"),
      // so we must replace it, not just fill it when blank.
      if (!name.isNullOrBlank()) {
        node.put("name", name)
      }
      if (!description.isNullOrBlank()) {
        node.put("description", description)
      }
    } catch (x: Exception) {
      val cause = x.cause
      logger.warn(
          "[MirrorFormAccess] resolveTargetState failed for {} ({}): {} cause={}",
          uuid,
          x.javaClass.name,
          x.message,
          cause?.javaClass?.name ?: "none")
      logger.warn("[MirrorFormAccess] resolveTargetState stack trace", x)
    }
  }

  /**
   * Extracts the submit-button name from a trigger's `customParameters` ("Name des Absendeknopfs").
   * FORMCYCLE's `FcFormSubmitButtonProps` schema stores it as a single `buttonName` string
   * (`{"buttonName":"<name>"}`); for a blank/absent value the button is never explicitly named, so
   * `null` is returned and the caller falls back to another label source.
   */
  private fun submitButtonNameOf(custom: String?): String? {
    if (custom.isNullOrBlank()) return null
    return try {
      val parsed = JSON.parse(custom)
      (parsed as? JSONObject)?.getString("buttonName")?.trim()?.takeIf { it.isNotBlank() }
    } catch (_: Exception) {
      null
    }
  }

  /**
   * Loads one entity by id and maps it to [T] **inside the open entity context**.
   *
   * The extraction MUST happen before the context is closed: `getDaten()` / `getPersistJson()`
   * traverse the entity's lazily loaded file-data collection, which a detached entity cannot
   * initialise ("could not initialize proxy – no Session").
   */
  private fun <T> jpaSingle(
      userContext: Any?,
      jpql: String,
      idParam: Long,
      extract: (Any) -> T?
  ): T? {
    if (userContext == null) return null
    return try {
      val factoryClass = Class.forName("de.xima.fc.jpa.context.EntityContextFactory")
      val ucClass = Class.forName("de.xima.fc.user.UserContext")
      val entityContext =
          factoryClass.getMethod("newEntityContext", ucClass).invoke(null, userContext)
              ?: return null
      try {
        val em = entityContext.javaClass.getMethod("getEm").invoke(entityContext) ?: return null
        val query =
            em.javaClass.getMethod("createQuery", String::class.java).invoke(em, jpql)
                ?: return null
        val setter =
            query.javaClass.methods.firstOrNull {
              it.name == "setParameter" &&
                  it.parameterCount == 2 &&
                  (it.parameterTypes[0] == Integer.TYPE ||
                      it.parameterTypes[0] == Integer::class.java)
            }
                ?: query.javaClass.methods.firstOrNull {
                  it.name == "setParameter" && it.parameterCount == 2
                }
                ?: return null
        setter.invoke(query, 1, idParam)
        @Suppress("UNCHECKED_CAST")
        val rows =
            query.javaClass.getMethod("getResultList").invoke(query) as? List<*> ?: emptyList<Any>()
        rows.filterNotNull().firstOrNull()?.let(extract)
      } finally {
        runCatching { entityContext.javaClass.getMethod("close").invoke(entityContext) }
      }
    } catch (x: Exception) {
      logger.warn("[MirrorFormAccess] history query failed ({}): {}", jpql, x.message)
      null
    }
  }

  /** Native query over a backup table (only simple, portable column types are selected). */
  private fun nativeBackupRows(
      userContext: Any?,
      sql: String,
      entityId: Long
  ): List<VersionBackupInfo> {
    if (userContext == null) return emptyList()
    return try {
      val factoryClass = Class.forName("de.xima.fc.jpa.context.EntityContextFactory")
      val ucClass = Class.forName("de.xima.fc.user.UserContext")
      val entityContext =
          factoryClass.getMethod("newEntityContext", ucClass).invoke(null, userContext)
              ?: return emptyList()
      try {
        val em =
            entityContext.javaClass.getMethod("getEm").invoke(entityContext) ?: return emptyList()
        val query =
            em.javaClass.getMethod("createNativeQuery", String::class.java).invoke(em, sql)
                ?: return emptyList()
        val setter =
            query.javaClass.methods.firstOrNull {
              it.name == "setParameter" &&
                  it.parameterCount == 2 &&
                  (it.parameterTypes[0] == Integer.TYPE ||
                      it.parameterTypes[0] == Integer::class.java)
            }
                ?: query.javaClass.methods.firstOrNull {
                  it.name == "setParameter" && it.parameterCount == 2
                }
                ?: return emptyList()
        setter.invoke(query, 1, entityId)
        @Suppress("UNCHECKED_CAST")
        val rows =
            query.javaClass.getMethod("getResultList").invoke(query) as? List<*> ?: emptyList<Any>()
        rows.filterNotNull().mapNotNull { row ->
          val values = if (row is Array<*>) row.toList() else listOf(row)
          val id = (values.getOrNull(0) as? Number)?.toLong() ?: return@mapNotNull null
          VersionBackupInfo(
              id = id,
              createdAt = isoOf(values.getOrNull(1)),
              createdBy = values.getOrNull(2)?.toString(),
              name = values.getOrNull(3)?.toString())
        }
      } finally {
        runCatching { entityContext.javaClass.getMethod("close").invoke(entityContext) }
      }
    } catch (x: Exception) {
      logger.warn("[MirrorFormAccess] backup query failed: {}", x.message)
      emptyList()
    }
  }

  private fun isoOf(value: Any?): String? =
      when (value) {
        null -> null
        is java.util.Date ->
            java.time.format.DateTimeFormatter.ISO_INSTANT.format(value.toInstant())
        is java.time.Instant -> java.time.format.DateTimeFormatter.ISO_INSTANT.format(value)
        else -> value.toString().ifBlank { null }
      }

  // endregion Version history

  // region Reflection helpers

  /** Returns the static API object of [de.xima.fc.api.APIProvider] by its field name. */
  private fun api(field: String): Any? =
      runCatching { Class.forName("de.xima.fc.api.APIProvider").getField(field).get(null) }
          .getOrNull()

  /** Invokes a method on an API object obtained via [api], tolerating overload ambiguity. */
  private fun apiCall(field: String, method: String, vararg args: Any?): Any? {
    val target = api(field) ?: throw IllegalStateException("APIProvider.$field unavailable")
    return invoke(target, method, *args)
  }

  /**
   * Invokes [method] on [target], selecting the overload whose parameter types are assignable from
   * the given arguments (so `Long`/`Integer` overloads and nulls do not break the call).
   */
  private fun invoke(target: Any?, method: String, vararg args: Any?): Any? {
    if (target == null) return null
    val candidates =
        target.javaClass.methods.filter { it.name == method && it.parameterCount == args.size }
    val match =
        candidates.firstOrNull { m ->
          args.allOfIndex { index, arg ->
            val param = m.parameterTypes[index]
            arg == null || boxed(param).isAssignableFrom(boxed(arg.javaClass))
          }
        } ?: candidates.firstOrNull()
    return match?.invoke(target, *args)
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

  private inline fun <T> Array<out T>.allOfIndex(predicate: (Int, T) -> Boolean): Boolean {
    for (i in indices) if (!predicate(i, this[i])) return false
    return true
  }

  /**
   * Serializes the element list for the designer's element dropdown, including the tree information
   * (`parentid`, `depth`) so the client can render it as a hierarchy that mirrors the source form.
   */
  fun elementsTreeAsJson(elements: List<MirrorElement>): String {
    val array = JSONArray()
    for (e in elements) {
      array.add(
          JSONObject().apply {
            put("id", e.id)
            put("name", e.name)
            put("label", e.label)
            put("className", e.className)
            e.parentName?.let { put("parent", it) }
            e.parentId?.let { put("parentid", it) }
            put("depth", e.depth)
            put("helptext", e.helpText)
          })
    }
    return array.toJSONString()
  }

  /** Serializes the element list to the JSON digest ingested into the assistant prompt. */
  fun elementsAsJson(elements: List<MirrorElement>): String {
    val array = JSONArray()
    for (e in elements) {
      array.add(
          JSONObject().apply {
            put("id", e.id)
            put("name", e.name)
            put("label", e.label)
            put("className", e.className)
            e.parentName?.let { put("parent", it) }
          })
    }
    return array.toJSONString()
  }

  // endregion Reflection helpers
}
