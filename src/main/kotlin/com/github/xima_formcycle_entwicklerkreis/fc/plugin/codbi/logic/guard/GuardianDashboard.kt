package com.github.xima_formcycle_entwicklerkreis.fc.plugin.codbi.logic.guard

import com.github.xima_formcycle_entwicklerkreis.fc.plugin.codbi.logic.CodbiEntities
import com.github.xima_formcycle_entwicklerkreis.fc.plugin.codbi.logic.mirror.MirrorFormAccess
import java.util.Calendar
import java.util.Date

/** One entry of the "most frequently blocked forms" table: the form's own name plus its count. */
data class GuardianFormBlock(val name: String, val count: Int)

/**
 * Aggregated protection counters for the Guardian configuration pages.
 *
 * The numbers are computed from the audit table ([CodbiGuardianFailure]) over a bounded window, once
 * per page render — never polled from the client. Only aggregates are produced: no payloads, no token
 * values and no IP addresses leave the table.
 *
 * Two views exist:
 * - **all modules** (Friendly Captcha page) — totals plus the per-module split;
 * - **single module** ([source] = `HONEYPOT`) — the Honeypot page only counts its own blocks.
 */
data class GuardianDashboardStats(
    /** Blocked submissions in the last 24 hours. */
    val blocked24h: Int = 0,
    /** Blocked submissions in the last 7 days. */
    val blocked7d: Int = 0,
    /** Friendly Captcha blocks in the last 24 hours. */
    val captcha24h: Int = 0,
    /** Honeypot blocks in the last 24 hours. */
    val honeypot24h: Int = 0,
    /** Blocks classified `MISSING` in the last 24 hours. */
    val missing24h: Int = 0,
    /** Blocks classified `FAULTY` in the last 24 hours. */
    val faulty24h: Int = 0,
    /** Most frequently blocked forms (form name, count) in the last 7 days, highest first. */
    val topForms: List<GuardianFormBlock> = emptyList(),
    /** Blocks per hour for the last 12 hours, oldest first (index 11 = current hour). */
    val last12Hours: List<Int> = List(12) { 0 },
) {
  /** Whether anything was recorded at all. */
  val isEmpty: Boolean
    get() = blocked7d == 0
}

object GuardianDashboard {

  /** How far back the raw rows are read. */
  private const val WINDOW_DAYS: Int = 7

  /** Hard cap on the rows read per page render (aggregation happens in memory). */
  private const val MAX_ROWS: Int = 20_000

  /**
   * Loads the counters. [source] restricts the whole dashboard to one module (`CAPTCHA` /
   * `HONEYPOT`); `null` counts all modules.
   */
  fun load(source: String? = null): GuardianDashboardStats {
    val emf = CodbiEntities.entityManagerFactory ?: return GuardianDashboardStats()
    val now = System.currentTimeMillis()
    val since = Date(now - WINDOW_DAYS * 24L * 60L * 60L * 1000L)
    val dayAgo = now - 24L * 60L * 60L * 1000L

    val em = emf.createEntityManager()
    try {
      val query =
          em.createQuery(
              "SELECT f.ts, f.outcome, f.source, f.formKey FROM CodbiGuardianFailure f " +
                  (if (source != null) "WHERE f.ts >= :since AND f.source = :source "
                  else "WHERE f.ts >= :since ") +
                  "ORDER BY f.ts DESC")
      query.setParameter("since", since)
      if (source != null) {
        query.setParameter("source", source)
      }
      query.maxResults = MAX_ROWS

      val hourStart = startOfHour(now)
      val buckets = IntArray(12)
      val formCounts = HashMap<String, Int>()
      var blocked24h = 0
      var blocked7d = 0
      var captcha24h = 0
      var honeypot24h = 0
      var missing24h = 0
      var faulty24h = 0

      for (row in query.resultList) {
        val values = row as Array<*>
        val ts = (values.getOrNull(0) as? Date)?.time ?: continue
        val outcome = values.getOrNull(1)?.toString().orEmpty()
        val rowSource = values.getOrNull(2)?.toString().orEmpty()
        val formKey = values.getOrNull(3)?.toString().orEmpty()

        blocked7d++
        if (formKey.isNotBlank()) {
          formCounts[formKey] = (formCounts[formKey] ?: 0) + 1
        }
        val bucketIndex = 11 - ((hourStart - ts) / (60L * 60L * 1000L)).toInt()
        if (bucketIndex in 0..11) {
          buckets[bucketIndex]++
        }
        if (ts >= dayAgo) {
          blocked24h++
          when (rowSource) {
            CodbiGuardianFailure.SOURCE_HONEYPOT -> honeypot24h++
            else -> captcha24h++
          }
          when (outcome) {
            GuardianFormValidation.OUTCOME_MISSING -> missing24h++
            GuardianFormValidation.OUTCOME_FAULTY -> faulty24h++
          }
        }
      }

      // Resolve the stored form keys (`project-1052`) to the names the operator sees in the form
      // designer. A failed lookup keeps the key so the table never breaks.
      val formNames = runCatching {
        MirrorFormAccess.listForms(MirrorFormAccess.systemContext()).associate { it.key to it.name }
      }.getOrDefault(emptyMap())
      val topForms =
          formCounts.entries
              .sortedByDescending { it.value }
              .take(5)
              .map { (key, count) ->
                GuardianFormBlock(name = formNames[key]?.takeIf { it.isNotBlank() } ?: key, count = count)
              }

      return GuardianDashboardStats(
          blocked24h = blocked24h,
          blocked7d = blocked7d,
          captcha24h = captcha24h,
          honeypot24h = honeypot24h,
          missing24h = missing24h,
          faulty24h = faulty24h,
          topForms = topForms,
          last12Hours = buckets.toList())
    } catch (_: Exception) {
      // An unavailable/migrating table must never break the configuration page.
      return GuardianDashboardStats()
    } finally {
      em.close()
    }
  }

  private fun startOfHour(timeMs: Long): Long {
    val calendar = Calendar.getInstance()
    calendar.timeInMillis = timeMs
    calendar.set(Calendar.MINUTE, 0)
    calendar.set(Calendar.SECOND, 0)
    calendar.set(Calendar.MILLISECOND, 0)
    return calendar.timeInMillis
  }
}
