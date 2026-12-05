package com.github.xima_formcycle_entwicklerkreis.fc.plugin.codbi.logic.guard

import com.github.xima_formcycle_entwicklerkreis.fc.plugin.codbi.logic.mirror.MirrorFormAccess
import java.util.concurrent.ConcurrentHashMap

/**
 * Answers the "is this form made public?" question the protection scopes need
 * ([CodbiFormProtectionScope.PUBLISHED_ONLY] / [CodbiFormProtectionScope.INTERNAL_ONLY]).
 *
 * FORMCYCLE considers a form published once it has an **active** form version
 * (`FormVersion.isActiveVersion()`); a form that was never published has none. Two entry points exist
 * because the two call sites see different data:
 *
 * - **Submission** — the request context exposes the rendered `FormVersion` entity, so the flag can be
 *   read directly ([isPublished] with an entity argument).
 * - **Render** — only the numeric project id is available, so the active version is looked up through
 *   [MirrorFormAccess.formVersions] and cached briefly (rendering happens per page view).
 *
 * Both paths are defensive: any reflection/API problem is treated as *published*, which means the
 * conservative choice for public forms (protect rather than skip).
 */
object GuardianPublication {

  /** How long a project's published state is cached while rendering. */
  private const val CACHE_TTL_MS: Long = 30_000L

  private val projectCache = ConcurrentHashMap<Long, CachedState>()

  private data class CachedState(val checkedAt: Long, val published: Boolean)

  /**
   * Reads `FormVersion.isActiveVersion()` reflectively. Returns `true` when the value cannot be read,
   * so an unexpected API change cannot silently unprotect public forms.
   */
  fun isPublished(formVersion: Any?): Boolean {
    if (formVersion == null) return true
    return runCatching {
          formVersion.javaClass.getMethod("isActiveVersion").invoke(formVersion) as? Boolean
        }
        .getOrNull()
        ?: true
  }

  /**
   * Whether the project with [projectId] currently has an active (published) form version.
   *
   * The lookup is cached for [CACHE_TTL_MS]; a failure (no database, deleted form, API problem) is
   * cached as `false` only for the same short interval.
   */
  fun isPublished(projectId: Long?): Boolean {
    if (projectId == null || projectId <= 0L) return false
    val now = System.currentTimeMillis()
    projectCache[projectId]?.let { cached ->
      if (now - cached.checkedAt <= CACHE_TTL_MS) {
        return cached.published
      }
    }
    val published =
        runCatching {
              MirrorFormAccess.formVersions(
                  MirrorFormAccess.systemContext(), MirrorFormAccess.formKey(projectId))
                  .any { it.active }
            }
            .getOrDefault(false)
    projectCache[projectId] = CachedState(now, published)
    return published
  }
}
