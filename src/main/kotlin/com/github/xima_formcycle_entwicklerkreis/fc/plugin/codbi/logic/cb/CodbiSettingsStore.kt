package com.github.xima_formcycle_entwicklerkreis.fc.plugin.codbi.logic.cb

import com.github.xima_formcycle_entwicklerkreis.fc.plugin.codbi.logic.CodbiEntities
import java.util.Date
import org.slf4j.LoggerFactory

/**
 * Persistence helper for the generic [CodbiSetting] key/value rows.
 *
 * Every method is defensive: a missing database yields `null` / an empty map instead of an
 * exception, so the runtime always falls back to the deployment plugin properties.
 *
 * Precedence is deliberately row-presence based:
 * - no row -> the caller falls back to the plugin property,
 * - a row with an empty value -> the scope explicitly overrides it with "empty".
 *
 * @since 1.4.0
 */
object CodbiSettingsStore {

  /** The system-wide (no mandant) owner id, mirroring the other CodBi settings stores. */
  const val SYSTEM_MANDANT_ID: Long = 0L

  /** The system-wide API-doc sync-user list (`APIDoc_UsersAllowedToSYNC`). */
  const val APIDOC_SYNC_USERS_KEY: String = "APIDoc_UsersAllowedToSYNC"

  private val logger = LoggerFactory.getLogger(CodbiSettingsStore::class.java)

  /** Finds one row, or `null` when it does not exist (or the database is unavailable). */
  fun find(mandantId: Long, settingKey: String): CodbiSetting? {
    val emf = CodbiEntities.entityManagerFactory ?: return null
    val em = emf.createEntityManager()
    try {
      return em.find(CodbiSetting::class.java, CodbiSettingId(mandantId, settingKey))
    } catch (x: Exception) {
      logger.warn("[CodBi] Failed to load setting '{}' (mandant {}): {}", settingKey, mandantId, x.message)
      return null
    } finally {
      em.close()
    }
  }

  /**
   * Returns the stored value, or `null` when there is **no row** (i.e. "inherit the plugin
   * property"). An existing row with an empty value returns `""`.
   */
  fun get(mandantId: Long, settingKey: String): String? = find(mandantId, settingKey)?.value

  /** Whether a row exists for [mandantId]/[settingKey]. */
  fun contains(mandantId: Long, settingKey: String): Boolean = find(mandantId, settingKey) != null

  /** Creates-or-updates the row. Empty [value] is stored as an explicit override. */
  fun put(mandantId: Long, settingKey: String, value: String?) {
    val emf = CodbiEntities.entityManagerFactory ?: return
    val em = emf.createEntityManager()
    try {
      em.transaction.begin()
      em.merge(
          CodbiSetting(
              mandantId = mandantId, settingKey = settingKey, value = value, updatedAt = Date()))
      em.transaction.commit()
    } catch (x: Exception) {
      if (em.transaction.isActive) em.transaction.rollback()
      logger.warn("[CodBi] Failed to save setting '{}' (mandant {}): {}", settingKey, mandantId, x.message)
      throw x
    } finally {
      em.close()
    }
  }

  /** Deletes the row, restoring inheritance from the plugin property. */
  fun delete(mandantId: Long, settingKey: String) {
    val emf = CodbiEntities.entityManagerFactory ?: return
    val em = emf.createEntityManager()
    try {
      val existing = em.find(CodbiSetting::class.java, CodbiSettingId(mandantId, settingKey))
          ?: return
      em.transaction.begin()
      val managed = if (em.contains(existing)) existing else em.merge(existing)
      em.remove(managed)
      em.transaction.commit()
    } catch (x: Exception) {
      if (em.transaction.isActive) em.transaction.rollback()
      logger.warn(
          "[CodBi] Failed to delete setting '{}' (mandant {}): {}", settingKey, mandantId, x.message)
      throw x
    } finally {
      em.close()
    }
  }

  /** All rows of [mandantId] whose key starts with [prefix], keyed by the full setting key. */
  fun withPrefix(mandantId: Long, prefix: String): Map<String, String?> {
    val emf = CodbiEntities.entityManagerFactory ?: return emptyMap()
    val em = emf.createEntityManager()
    try {
      return em
          .createQuery(
              "SELECT s FROM CodbiSetting s WHERE s.mandantId = :m", CodbiSetting::class.java)
          .setParameter("m", mandantId)
          .resultList
          .orEmpty()
          .filter { it.settingKey.startsWith(prefix) }
          .associate { it.settingKey to it.value }
    } catch (x: Exception) {
      logger.warn(
          "[CodBi] Failed to load settings '{}*' (mandant {}): {}", prefix, mandantId, x.message)
      return emptyMap()
    } finally {
      em.close()
    }
  }

  /** All rows of [mandantId], keyed by setting key. */
  fun all(mandantId: Long): Map<String, String?> = withPrefix(mandantId, "")
}
