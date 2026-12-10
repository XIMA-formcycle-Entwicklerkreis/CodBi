package com.github.xima_formcycle_entwicklerkreis.fc.plugin.codbi.logic.cb

import com.github.xima_formcycle_entwicklerkreis.fc.plugin.codbi.logic.CodbiEntities
import java.util.Date

/**
 * Shared persistence helper for the per-mandant CodBi AI / Form Assistant settings row
 * ([CodbiAiFormAssistantSettings]).
 *
 * Mirrors [AiSystemSettingsStore]: a mandant id > 0 reads its own row, falling back to the system-wide
 * row (`mandant_id = 0`) and reporting that as [Loaded.inheritedFromSystem]; mandant id 0 reads the
 * system-wide row directly. The deployment plugin properties survive only as a fallback, resolved at
 * runtime by [AiSystemConfigProvider] (field-level: mandant row > system row > plugin property >
 * default).
 */
object AiFormAssistantSettingsStore {

  /** System-wide (no mandant) row id. */
  const val SYSTEM_ROW_ID: Long = 0L

  /** A loaded row plus whether its values came from the system-wide default. */
  data class Loaded(val settings: CodbiAiFormAssistantSettings, val inheritedFromSystem: Boolean)

  /** Loads the RAW row for [mandantId], or `null` when none exists (no system fallback). */
  fun find(mandantId: Long): CodbiAiFormAssistantSettings? {
    val emf = CodbiEntities.entityManagerFactory ?: return null
    val em = emf.createEntityManager()
    try {
      return em.find(CodbiAiFormAssistantSettings::class.java, mandantId)
    } finally {
      em.close()
    }
  }

  /** Loads the row for [mandantId] (never `null`), falling back to the system-wide row. */
  fun load(mandantId: Long): Loaded {
    val emf = CodbiEntities.entityManagerFactory
    if (emf == null) {
      return Loaded(CodbiAiFormAssistantSettings(mandantId = mandantId), false)
    }
    val em = emf.createEntityManager()
    try {
      val own = em.find(CodbiAiFormAssistantSettings::class.java, mandantId)
      val system =
          if (mandantId > 0L) {
            em.find(CodbiAiFormAssistantSettings::class.java, SYSTEM_ROW_ID)
          } else {
            null
          }
      return when {
        own != null -> Loaded(own, false)
        mandantId > 0L && system != null -> Loaded(system.copyForMandant(mandantId), true)
        else -> Loaded(CodbiAiFormAssistantSettings(mandantId = mandantId), false)
      }
    } finally {
      em.close()
    }
  }

  /** Creates-or-updates [row] and stamps [CodbiAiFormAssistantSettings.updatedAt]. */
  fun persist(row: CodbiAiFormAssistantSettings) {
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
