package com.github.xima_formcycle_entwicklerkreis.fc.plugin.codbi.logic.cb

import com.github.xima_formcycle_entwicklerkreis.fc.plugin.codbi.logic.CodbiEntities
import com.github.xima_formcycle_entwicklerkreis.fc.plugin.codbi.logic.cb.ai.llama.commons.StandardConfig
import java.util.Date
import javax.persistence.NoResultException
import org.slf4j.LoggerFactory

/**
 * Shared persistence and merge helper for CodBi AI **specialists** ([CodbiAiSpecialist]).
 *
 * The *CodBi → AI → Specialists* page lists the union of three sources:
 *
 * 1. **plugin properties** — [AiSystemConfigProvider.configuredSpecialists] (read-only definition;
 *    a per-mandant `ORIGIN_PLUGIN` row can persist the enabled switch and a reasoning override);
 * 2. **system-wide config-page specialists** — rows with `mandant_id = 0`, inherited by every
 *    mandant;
 * 3. **mandant-private config-page specialists** — rows with the current mandant id.
 *
 * A mandant-private row with the same name as a system-wide row **overrides** it (definition and
 * enabled state). The enabled switch is stored per mandant: a row with [CodbiAiSpecialist.ORIGIN_PLUGIN]
 * only persists that switch for an inherited specialist. Every method is defensive: a missing
 * database simply yields the plugin-only / system-only view or unchanged runtime configuration.
 *
 * @since 1.3.0
 */
object AiSpecialistsStore {

  /** The system-wide (no mandant) specialist owner id. */
  const val SYSTEM_MANDANT_ID: Long = 0L

  /** Short TTL of the per-inference reasoning-override lookup (page writes invalidate it). */
  private const val REASONING_CACHE_TTL_MS: Long = 2_000L

  private val logger = LoggerFactory.getLogger(AiSpecialistsStore::class.java)

  /** Cached specialist rows for [reasoningEffortFor]; `null` = reload on next lookup. */
  @Volatile private var reasoningCache: List<CodbiAiSpecialist>? = null

  /** Creation timestamp of [reasoningCache]. */
  @Volatile private var reasoningCacheAt: Long = 0L

  /**
   * A specialist ready for rendering on the config page. [editable] is `true` only for
   * config-page specialists of the current mandant (on the system page `mandant_id = 0`).
   */
  data class View(
      val name: String,
      val external: Boolean,
      val enabled: Boolean,
      val editable: Boolean,
      val origin: String,
      val model: String? = null,
      val url: String? = null,
      val mmprojUrl: String? = null,
      val sha256: String? = null,
      val mmprojSha256: String? = null,
      val apiKey: String? = null,
      val maxTokens: Int? = null,
      val extraParams: String? = null,
      /** Per-specialist reasoning budget override from the page, or `null` when it inherits. */
      val reasoningEffort: String? = null,
      /** For plugin-property specialists: the reasoning budget from the plugin property. */
      val propertyReasoningEffort: String? = null,
      val currency: String? = null,
      val pricePerMInput: Double? = null,
      val pricePerMOutput: Double? = null,
      val pricePerMCachedInput: Double? = null,
  )

  /** Loads all persisted specialist rows (any mandant, any origin). Empty when the database is down. */
  fun loadAll(): List<CodbiAiSpecialist> {
    val emf = CodbiEntities.entityManagerFactory
    if (emf == null) {
      logger.warn(
          "[CodBi] AI specialist store unavailable: no EntityManagerFactory — " +
              "using plugin-property specialists only")
      return emptyList()
    }
    val em = emf.createEntityManager()
    try {
      return em
          .createQuery("SELECT s FROM CodbiAiSpecialist s", CodbiAiSpecialist::class.java)
          .resultList
          .orEmpty()
    } catch (x: Exception) {
      logger.warn("[CodBi] Failed to load AI specialists: {}", x.message)
      return emptyList()
    } finally {
      em.close()
    }
  }

  /** Finds a row by mandant and name, case-insensitively, or `null` when none exists. */
  fun find(mandantId: Long, name: String): CodbiAiSpecialist? {
    val wanted = name.trim()
    if (wanted.isEmpty()) return null
    val emf = CodbiEntities.entityManagerFactory ?: return null
    val em = emf.createEntityManager()
    try {
      return em
          .createQuery(
              "SELECT s FROM CodbiAiSpecialist s WHERE s.mandantId = :m AND lower(s.name) = :n",
              CodbiAiSpecialist::class.java)
          .setParameter("m", mandantId)
          .setParameter("n", wanted.lowercase())
          .setMaxResults(1)
          .resultList
          .firstOrNull()
    } catch (_: NoResultException) {
      return null
    } catch (x: Exception) {
      logger.warn(
          "[CodBi] Failed to find AI specialist '{}' (mandant {}): {}", wanted, mandantId, x.message)
      return null
    } finally {
      em.close()
    }
  }

  /**
   * Creates-or-updates [row]. The `(mandantId, name)` pair is the primary key; callers that rename
   * an existing row must [delete] the old row first.
   */
  fun persist(row: CodbiAiSpecialist) {
    row.updatedAt = Date()
    reasoningCache = null
    val emf = CodbiEntities.entityManagerFactory ?: return
    val em = emf.createEntityManager()
    try {
      em.transaction.begin()
      em.merge(row)
      em.transaction.commit()
    } catch (x: Exception) {
      if (em.transaction.isActive) {
        em.transaction.rollback()
      }
      throw x
    } finally {
      em.close()
    }
  }

  /** Deletes the row for [mandantId]/[name]. Only config-page rows are meant to be deleted. */
  fun delete(mandantId: Long, name: String) {
    reasoningCache = null
    val emf = CodbiEntities.entityManagerFactory ?: return
    val em = emf.createEntityManager()
    try {
      val existing = find(mandantId, name) ?: return
      em.transaction.begin()
      val managed = if (em.contains(existing)) existing else em.merge(existing)
      em.remove(managed)
      em.transaction.commit()
    } catch (x: Exception) {
      if (em.transaction.isActive) {
        em.transaction.rollback()
      }
      throw x
    } finally {
      em.close()
    }
  }

  /**
   * Builds the effective listing for the config page of [mandantId]: plugin-property specialists
   * (read-only) plus system-wide config specialists (inherited) plus mandant-private config
   * specialists (editable). A mandant-private row overrides a same-named system-wide row; a
   * config-page row overrides a same-named plugin specialist. Sorted case-insensitively by name.
   *
   * @param propertySpecialists The deployment specialists cached by [AiSystemConfigProvider].
   * @param mandantId The current mandant (0 = system page).
   */
  fun effectiveListing(
      propertySpecialists: List<AiSystemConfigProvider.PropertySpecialist>,
      mandantId: Long
  ): List<View> {
    val rows = loadAll()
    logger.info("[CodBi] AI specialist rows (for mandant {}): {}", mandantId, describe(rows))
    val tenantByName = rows.filter { it.mandantId == mandantId }.associateBy { it.name.lowercase() }
    val systemByName =
        rows.filter { it.mandantId == SYSTEM_MANDANT_ID }.associateBy { it.name.lowercase() }

    fun configRow(name: String): CodbiAiSpecialist? =
        tenantByName[name.lowercase()]?.takeIf { it.origin == CodbiAiSpecialist.ORIGIN_CONFIG }
            ?: systemByName[name.lowercase()]?.takeIf { it.origin == CodbiAiSpecialist.ORIGIN_CONFIG }

    fun enabled(name: String): Boolean =
        tenantByName[name.lowercase()]?.enabled
            ?: systemByName[name.lowercase()]?.enabled
            ?: true

    /** The persisted reasoning override (mandant row > system row), if any. */
    fun reasoningOverride(name: String): String? =
        tenantByName[name.lowercase()]?.reasoningEffort?.trim()?.takeIf { it.isNotEmpty() }
            ?: systemByName[name.lowercase()]?.reasoningEffort?.trim()?.takeIf { it.isNotEmpty() }

    val result = LinkedHashMap<String, View>()

    // 1) Plugin-property specialists, unless a config-page specialist overrides the name.
    for (p in propertySpecialists) {
      val key = p.name.lowercase()
      if (configRow(p.name) != null) continue
      result[key] =
          View(
              name = p.name,
              external = p.external,
              enabled = enabled(p.name),
              editable = false,
              origin = CodbiAiSpecialist.ORIGIN_PLUGIN,
              model = p.model,
              url = p.url,
              mmprojUrl = p.mmprojUrl,
              maxTokens = p.maxTokens,
              reasoningEffort = reasoningOverride(p.name),
              propertyReasoningEffort = p.reasoningEffort,
              currency = p.currency,
              pricePerMInput = p.pricePerMInput,
              pricePerMOutput = p.pricePerMOutput,
              pricePerMCachedInput = p.pricePerMCachedInput)
    }

    // 2) System-wide config specialists (inherited; editable only on the system page).
    for (row in systemByName.values.filter { it.origin == CodbiAiSpecialist.ORIGIN_CONFIG }) {
      result[row.name.lowercase()] = viewOf(row, editable = mandantId == SYSTEM_MANDANT_ID)
    }

    // 3) Mandant-private config specialists (override the system-wide row with the same name).
    for (row in tenantByName.values.filter { it.origin == CodbiAiSpecialist.ORIGIN_CONFIG }) {
      result[row.name.lowercase()] = viewOf(row, editable = true)
    }

    return result.values.sortedBy { it.name.lowercase() }
  }

  /**
   * Applies the persisted specialists/switch states for [mandantId] to the runtime model maps parsed
   * from the plugin properties:
   *
   * - plugin-property specialists whose persisted switch is disabled are removed;
   * - enabled config-page specialists are added (local → [local], external → [external]);
   * - a mandant-private config row overrides a same-named system-wide row, and a config row overrides
   *   a same-named plugin specialist.
   *
   * Returns the original maps unchanged when the database is unavailable or nothing is persisted.
   * Invalid rows (missing required URLs) are skipped so the runtime can never be broken by page input.
   */
  internal fun mergeRuntimeSpecialists(
      local: Map<String, StandardConfig.SpecialistEntry>,
      external: Map<String, StandardConfig.ExternalSpecialistEntry>,
      mandantId: Long
  ): Pair<
      Map<String, StandardConfig.SpecialistEntry>,
      Map<String, StandardConfig.ExternalSpecialistEntry>> {
    val rows = loadAll()
    logger.info("[CodBi] AI specialist rows (merge for mandant {}): {}", mandantId, describe(rows))
    if (rows.isEmpty()) return local to external

    val tenantByName = rows.filter { it.mandantId == mandantId }.associateBy { it.name.lowercase() }
    val systemByName =
        rows.filter { it.mandantId == SYSTEM_MANDANT_ID }.associateBy { it.name.lowercase() }

    fun enabled(name: String): Boolean =
        tenantByName[name.lowercase()]?.enabled
            ?: systemByName[name.lowercase()]?.enabled
            ?: true

    val localOut = LinkedHashMap<String, StandardConfig.SpecialistEntry>()
    val externalOut = LinkedHashMap<String, StandardConfig.ExternalSpecialistEntry>()

    // Config-page definitions first: system-wide then mandant-private (the latter overrides).
    for (row in systemByName.values.filter { it.origin == CodbiAiSpecialist.ORIGIN_CONFIG }) {
      addConfigRow(row, localOut, externalOut)
    }
    for (row in tenantByName.values.filter { it.origin == CodbiAiSpecialist.ORIGIN_CONFIG }) {
      addConfigRow(row, localOut, externalOut)
    }

    // Plugin-property specialists only fill names that no config-page specialist claims.
    for ((name, entry) in local) localOut.putIfAbsent(name, entry)
    for ((name, entry) in external) externalOut.putIfAbsent(name, entry)

    // Apply the per-mandant enabled switches.
    localOut.keys.retainAll { enabled(it) }
    externalOut.keys.retainAll { enabled(it) }

    logger.info(
        "[CodBi] Runtime specialists merged (mandant {}): local={}, external={}",
        mandantId,
        localOut.keys,
        externalOut.keys)
    return localOut to externalOut
  }

  /**
   * Union of the plugin-property specialists and EVERY config-page specialist definition (across all
   * mandants). Used only to build the global external AI clients; per-request visibility/enforcement
   * is handled by [mergeRuntimeSpecialists] with the request mandant.
   */
  internal fun runtimeDefinitions(
      local: Map<String, StandardConfig.SpecialistEntry>,
      external: Map<String, StandardConfig.ExternalSpecialistEntry>
  ): Pair<
      Map<String, StandardConfig.SpecialistEntry>,
      Map<String, StandardConfig.ExternalSpecialistEntry>> {
    val localOut = LinkedHashMap(local)
    val externalOut = LinkedHashMap(external)
    for (row in loadAll()) {
      if (row.origin == CodbiAiSpecialist.ORIGIN_CONFIG) addConfigRow(row, localOut, externalOut)
    }
    return localOut to externalOut
  }

  /**
   * The per-specialist reasoning budget override for [specialistName], resolved per mandant:
   * mandant row > system-wide row (mandant 0), case-insensitively by name. `null` when neither row
   * sets one, i.e. the plugin property / global value applies.
   *
   * The rows are cached briefly (and invalidated by [persist]/[delete]) because this is called on
   * every inference path, while the page writes are rare.
   */
  fun reasoningEffortFor(mandantId: Long, specialistName: String): String? {
    val wanted = specialistName.trim()
    if (wanted.isEmpty()) return null
    val rows = rowsForReasoning()
    val tenant = rows.firstOrNull { it.mandantId == mandantId && it.name.equals(wanted, true) }
    val system =
        rows.firstOrNull { it.mandantId == SYSTEM_MANDANT_ID && it.name.equals(wanted, true) }
    return tenant?.reasoningEffort?.trim()?.takeIf { it.isNotEmpty() }
        ?: system?.reasoningEffort?.trim()?.takeIf { it.isNotEmpty() }
  }

  /** Drops the short-lived reasoning-override cache (called after page writes). */
  fun invalidateCache() {
    reasoningCache = null
  }

  private fun rowsForReasoning(): List<CodbiAiSpecialist> {
    val now = System.currentTimeMillis()
    val cached = reasoningCache
    if (cached != null && now - reasoningCacheAt < REASONING_CACHE_TTL_MS) return cached
    val rows = loadAll()
    reasoningCache = rows
    reasoningCacheAt = now
    return rows
  }

  // region Helpers

  private fun viewOf(row: CodbiAiSpecialist, editable: Boolean): View =
      View(
          name = row.name,
          external = row.external,
          enabled = row.enabled,
          editable = editable,
          origin = CodbiAiSpecialist.ORIGIN_CONFIG,
          model = row.model ?: row.modelUrl?.substringAfterLast('/')?.takeIf { it.isNotBlank() },
          url = if (row.external) row.url else row.modelUrl,
          mmprojUrl = row.mmprojUrl,
          sha256 = row.sha256,
          mmprojSha256 = row.mmprojSha256,
          apiKey = row.apiKey,
          maxTokens = row.maxTokens,
          extraParams = row.extraParams,
          reasoningEffort = row.reasoningEffort,
          currency = row.currency,
          pricePerMInput = row.pricePerMInput,
          pricePerMOutput = row.pricePerMOutput,
          pricePerMCachedInput = row.pricePerMCachedInput)

  private fun addConfigRow(
      row: CodbiAiSpecialist,
      localOut: MutableMap<String, StandardConfig.SpecialistEntry>,
      externalOut: MutableMap<String, StandardConfig.ExternalSpecialistEntry>
  ) {
    if (row.external) {
      val url = row.url?.trim()?.takeIf { it.isNotEmpty() }
      if (url == null) {
        logger.warn(
            "[CodBi] Skipping config specialist '{}' (mandant {}): the API base URL is empty",
            row.name,
            row.mandantId)
        return
      }
      externalOut[row.name] =
          StandardConfig.ExternalSpecialistEntry(
              url = url.trimEnd('/'),
              apiKey = row.apiKey?.trim()?.takeIf { it.isNotEmpty() },
              model = row.model?.trim()?.takeIf { it.isNotEmpty() },
              maxTokens = row.maxTokens?.takeIf { it > 0 },
              extraParams = row.extraParams?.trim()?.takeIf { it.isNotEmpty() },
              currency = row.currency?.trim()?.takeIf { it.isNotEmpty() },
              pricePerMInput = row.pricePerMInput?.takeIf { it >= 0.0 },
              pricePerMOutput = row.pricePerMOutput?.takeIf { it >= 0.0 },
              pricePerMCachedInput = row.pricePerMCachedInput?.takeIf { it >= 0.0 })
    } else {
      val modelUrl = row.modelUrl?.trim()?.takeIf { it.isNotEmpty() }
      if (modelUrl == null) {
        logger.warn(
            "[CodBi] Skipping config specialist '{}' (mandant {}): the GGUF model URL is empty",
            row.name,
            row.mandantId)
        return
      }
      localOut[row.name] =
          StandardConfig.SpecialistEntry(
              modelUrl = modelUrl,
              mmprojUrl = row.mmprojUrl?.trim()?.takeIf { it.isNotEmpty() },
              sha256 = row.sha256?.trim()?.lowercase()?.takeIf { it.isNotEmpty() },
              mmprojSha256 = row.mmprojSha256?.trim()?.lowercase()?.takeIf { it.isNotEmpty() },
              currency = row.currency?.trim()?.takeIf { it.isNotEmpty() },
              pricePerMInput = row.pricePerMInput?.takeIf { it >= 0.0 },
              pricePerMOutput = row.pricePerMOutput?.takeIf { it >= 0.0 },
              pricePerMCachedInput = row.pricePerMCachedInput?.takeIf { it >= 0.0 })
    }
  }

  private fun describe(rows: List<CodbiAiSpecialist>): String =
      rows.joinToString { row ->
        "${row.name}(mandant=${row.mandantId}, origin=${row.origin}, enabled=${row.enabled}, " +
            "external=${row.external}, url=${if (row.url.isNullOrBlank()) "<blank>" else "set"})"
      }

  // endregion Helpers
}
