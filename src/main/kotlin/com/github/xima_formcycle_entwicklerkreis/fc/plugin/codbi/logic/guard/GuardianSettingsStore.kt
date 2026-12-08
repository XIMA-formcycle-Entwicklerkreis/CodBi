package com.github.xima_formcycle_entwicklerkreis.fc.plugin.codbi.logic.guard

import com.github.xima_formcycle_entwicklerkreis.fc.plugin.codbi.logic.CodbiEntities
import java.util.Date
import javax.persistence.NoResultException

/**
 * Shared persistence helper for the per-mandant Guardian settings row ([CodbiGuardianSettings]).
 *
 * Both configuration pages (Friendly Captcha and Honeypot) edit the **same** row, so the
 * load-with-inheritance and upsert logic lives here instead of being duplicated per servlet:
 *
 * - a mandant id > 0 reads its own row, falling back to the system-wide row (`mandant_id = 0`) and
 *   reporting that as [Loaded.inheritedFromSystem];
 * - mandant id 0 / system context reads the system-wide row directly.
 *
 * Every method is defensive: a missing database simply yields an empty default row so the pages
 * still render.
 */
object GuardianSettingsStore {

  /** A loaded row plus whether its values came from the system-wide default. */
  data class Loaded(val settings: CodbiGuardianSettings, val inheritedFromSystem: Boolean)

  /** Loads the effective row for [mandantId] (never `null`). */
  fun load(mandantId: Long): Loaded {
    val emf = CodbiEntities.entityManagerFactory
    if (emf == null) {
      return Loaded(CodbiGuardianSettings(mandantId = mandantId), false)
    }
    val em = emf.createEntityManager()
    try {
      return try {
        val own = em.find(CodbiGuardianSettings::class.java, mandantId)
        val system =
            if (mandantId > 0L) {
              em.find(CodbiGuardianSettings::class.java, GuardianSettingsResolver.SYSTEM_ROW_ID)
            } else {
              null
            }
        if (own != null) {
          // The credentials are inherited FIELD BY FIELD (mandant > system > plugin property), which
          // mirrors the runtime resolution in [GuardianSettingsResolver]. Filling the blanks from the
          // system row on a detached copy keeps the page consistent with what is actually applied.
          val effective = own.copyForMandant(mandantId).also { it.updatedAt = own.updatedAt }
          if (system != null) {
            if (effective.captchaSitekey.isBlank()) {
              effective.captchaSitekey = system.captchaSitekey
            }
            if (effective.captchaSecret.isBlank()) {
              effective.captchaSecret = system.captchaSecret
            }
          }
          Loaded(effective, false)
        } else if (mandantId > 0L && system != null) {
          Loaded(system.copyForMandant(mandantId), true)
        } else {
          Loaded(CodbiGuardianSettings(mandantId = mandantId), false)
        }
      } catch (_: NoResultException) {
        Loaded(CodbiGuardianSettings(mandantId = mandantId), false)
      }
    } finally {
      em.close()
    }
  }

  /** Creates-or-updates [row] and stamps [CodbiGuardianSettings.updatedAt]. */
  fun persist(row: CodbiGuardianSettings) {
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
   * i18n key describing where the displayed values come from: system defaults, a mandant override or
   * the inherited system defaults.
   */
  fun scopeKey(mandantId: Long, inheritedFromSystem: Boolean): String =
      when {
        mandantId <= 0L -> "codbi.config.scope.system"
        inheritedFromSystem -> "codbi.config.scope.inherited"
        else -> "codbi.config.scope.mandant"
      }
}
