package com.github.xima_formcycle_entwicklerkreis.fc.plugin.codbi.logic.cb

import com.github.xima_formcycle_entwicklerkreis.fc.plugin.codbi.logic.CodbiEntities
import java.util.Date
import javax.persistence.NoResultException

/**
 * Shared persistence helper for the per-mandant CodBi AI / System settings row
 * ([CodbiAiSystemSettings]).
 *
 * Mirrors [`GuardianSettingsStore`] (in the `guard` package) — exactly like the Guardian pages, the
 * AI System configuration page edits a per-mandant row and the deployment plugin property survives
 * only as a fallback:
 *
 * - a mandant id > 0 reads its own row, falling back to the system-wide row (`mandant_id = 0`) and
 *   reporting that as [Loaded.inheritedFromSystem];
 * - mandant id 0 / system context reads the system-wide row directly;
 * - the deployment `Active_AI` keyword is read through [AiSystemConfigProvider] and, when no explicit
 *   per-mandant choice exists, decides the effective `external` flag.
 *
 * Every method is defensive: a missing database simply yields an empty default row so the page still
 * renders.
 */
object AiSystemSettingsStore {

  /** System-wide (no mandant) row id. */
  const val SYSTEM_ROW_ID: Long = 0L

  /** A loaded row plus whether its values came from the system-wide default. */
  data class Loaded(val settings: CodbiAiSystemSettings, val inheritedFromSystem: Boolean)

  /**
   * Loads the effective row for [mandantId] (never `null`). Field-level inheritance: mandant row >
   * system-wide row > deployment `Active_AI` plugin property (see [AiSystemConfigProvider]).
   */
  /**
   * Loads the RAW row for [mandantId], or `null` when none exists. No system fallback: the caller
   * (e.g. [AiSystemConfigProvider]) uses this to apply field-level `mandant > system > property`
   * inheritance itself.
   */
  fun find(mandantId: Long): CodbiAiSystemSettings? {
    val emf = CodbiEntities.entityManagerFactory ?: return null
    val em = emf.createEntityManager()
    try {
      return em.find(CodbiAiSystemSettings::class.java, mandantId)
    } finally {
      em.close()
    }
  }

  fun load(mandantId: Long): Loaded {
    val emf = CodbiEntities.entityManagerFactory
    if (emf == null) {
      return Loaded(CodbiAiSystemSettings(mandantId = mandantId), false)
    }
    val em = emf.createEntityManager()
    try {
      return try {
        val own = em.find(CodbiAiSystemSettings::class.java, mandantId)
        val system =
            if (mandantId > 0L) {
              em.find(CodbiAiSystemSettings::class.java, SYSTEM_ROW_ID)
            } else {
              null
            }
        if (own != null) {
          // The tenant's own row is authoritative for its external switch (it is never overridden by
          // the system-wide default), so turning the switch off on this tenant actually persists.
          val effective = own.copyForMandant(mandantId).also { it.updatedAt = own.updatedAt }
          Loaded(effective, false)
        } else if (mandantId > 0L && system != null) {
          Loaded(system.copyForMandant(mandantId), true)
        } else {
          // No row at all (neither mandant nor system): fall back on the entity default. The switch
          // is "on" by default unless the saved per-mandant row / system row says otherwise, and it
          // is further gated at render time when the local AI stack is configured.
          Loaded(CodbiAiSystemSettings(mandantId = mandantId), false)
        }
      } catch (_: NoResultException) {
        Loaded(CodbiAiSystemSettings(mandantId = mandantId), false)
      }
    } finally {
      em.close()
    }
  }

  /** Creates-or-updates [row] and stamps [CodbiAiSystemSettings.updatedAt]. */
  fun persist(row: CodbiAiSystemSettings) {
    row.updatedAt = Date()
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

  /**
   * i18n key describing where the displayed value comes from: system defaults, a mandant override or
   * the inherited system defaults.
   */
  fun scopeKey(mandantId: Long, inheritedFromSystem: Boolean): String =
      when {
        mandantId <= 0L -> "codbi.ai.scope.system"
        inheritedFromSystem -> "codbi.ai.scope.inherited"
        else -> "codbi.ai.scope.mandant"
      }
}