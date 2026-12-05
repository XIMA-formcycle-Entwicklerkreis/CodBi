package com.github.xima_formcycle_entwicklerkreis.fc.plugin.codbi.logic.guard

import com.github.xima_formcycle_entwicklerkreis.fc.plugin.codbi.logic.CodbiEntities
import java.util.Date

/**
 * Persists the audit trail of **blocked** guardian submissions ([CodbiGuardianFailure]).
 *
 * The write is best-effort and never throws: a captcha rejection must not turn into a processing
 * error just because the audit table is unavailable (e.g. during migration). Failures of the write
 * itself are logged at warn level and otherwise ignored.
 *
 * @since 1.1.0
 */
object GuardianFailureLog {

  /**
   * Records one blocked submission.
   *
   * @param projectId numeric project/form id, when resolvable.
   * @param formKey project/form key, used for per-form counters.
   * @param outcome `MISSING` or `FAULTY` (captcha) / `HONEYPOT` (decoy field filled).
   * @param errorCode neutral vendor error code (`GUA-2`, `GUA-6`, …) when one was mapped.
   * @param tokenLength length of the submitted token — never the token itself.
   * @param source protection module that blocked the submission (`CAPTCHA` or `HONEYPOT`).
   */
  fun record(
      projectId: Long?,
      formKey: String?,
      outcome: String,
      errorCode: String?,
      tokenLength: Int,
      source: String = CodbiGuardianFailure.SOURCE_CAPTCHA,
  ) {
    val emf = CodbiEntities.entityManagerFactory
    if (emf == null) {
      return
    }
    runCatching {
          val em = emf.createEntityManager()
          try {
            em.transaction.begin()
            em.persist(
                CodbiGuardianFailure(
                    ts = Date(),
                    projectId = projectId,
                    formKey = formKey,
                    outcome = outcome,
                    errorCode = errorCode,
                    tokenLength = tokenLength,
                    source = source))
            em.transaction.commit()
          } finally {
            if (em.transaction.isActive) {
              runCatching { em.transaction.rollback() }
            }
            em.close()
          }
        }
  }
}
