package com.github.xima_formcycle_entwicklerkreis.fc.plugin.codbi.logic.guard

import com.github.xima_formcycle_entwicklerkreis.fc.plugin.codbi.logic.mirror.MirrorFormAccess
import java.util.concurrent.ConcurrentHashMap
import org.slf4j.LoggerFactory

/**
 * Caching front-end of [GuardianPublicationService] for the **servlet** and **submit** paths.
 *
 * The publication state is answered by FORMCYCLE's own data — active version **and** its release
 * status **and** the project's online state ([MirrorFormAccess.PublicationState]) — never by the
 * render mode: `IXFormRenderConfig.isPublish()` only says *how the page was requested*, and an active
 * version exists for drafts as well. See [GuardianPublicationService] for the full reasoning.
 *
 * A failure to determine the state is treated as *published* (fail-safe: a public form must never
 * silently lose its protection). The render callback cannot answer the question at all — it has no
 * usable user context — so it delegates to [GuardianPublicConfigServletAction], which calls this class
 * on the instance that owns the database.
 *
 * @since 1.1.0
 */
object GuardianPublication {

  private val log = LoggerFactory.getLogger(GuardianPublication::class.java)

  /** How long a project's published state is cached while serving/validating. */
  private const val CACHE_TTL_MS: Long = 30_000L

  private val projectCache = ConcurrentHashMap<Long, CachedState>()

  private data class CachedState(val checkedAt: Long, val published: Boolean)

  /**
   * Whether the project with [projectId] is published (active version + released + online).
   *
   * Uses [GuardianPublicationService]; a failure of the lookup is fail-safe *published*. The result is
   * cached for [CACHE_TTL_MS] and every change is logged with all inputs of the decision.
   */
  fun isPublished(projectId: Long?): Boolean {
    if (projectId == null || projectId <= 0L) return false
    val now = System.currentTimeMillis()
    projectCache[projectId]?.let { cached ->
      if (now - cached.checkedAt <= CACHE_TTL_MS) {
        return cached.published
      }
    }
    val state = GuardianPublicationService.resolve(projectId)
    val published = state?.published ?: true
    val previous = projectCache.put(projectId, CachedState(now, published))?.published
    if (previous == null || previous != published) {
      if (state != null) {
        log.info(
            "[Guardian][diag] published state for project {} = {} " +
                "(activeVersion={}, freigabeStatus={}, online={}, assignedToActiveFrontend={})",
            projectId,
            published,
            state.hasActiveVersion,
            state.freigabeStatus.ifBlank { "-" },
            state.online,
            state.assignedToActiveFrontendServer)
      } else {
        log.info(
            "[Guardian][diag] published state for project {} = true " +
                "(project/FORMVERSION lookup unavailable -> fail-safe: published)",
            projectId)
      }
    }
    return published
  }
}
