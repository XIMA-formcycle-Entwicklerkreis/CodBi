package com.github.xima_formcycle_entwicklerkreis.fc.plugin.codbi.logic.guard

import com.github.xima_formcycle_entwicklerkreis.fc.plugin.codbi.logic.mirror.MirrorFormAccess
import org.slf4j.LoggerFactory

/**
 * The single place that answers **"is this form publicly available?"** for the protection scopes
 * ([CodbiFormProtectionScope.PUBLISHED_ONLY] / [CodbiFormProtectionScope.INTERNAL_ONLY]).
 *
 * ## The agreed definition
 *
 * ```
 * published = hasActiveVersion               // an active form version exists
 *          && freigabeStatus == FREIGEGEBEN  // that version is released
 *          && online                          // project aktiv + inside its availability window
 *          && assignedToActiveFrontendServer   // published to at least one ACTIVE frontend server
 * ```
 *
 * Every part is required ([MirrorFormAccess.PublicationState]). Render flags such as
 * `IXFormRenderConfig.isPublish()` are deliberately NOT used: they only describe *how the page was
 * requested*, not whether the form has a public link.
 *
 * ## Three data sources, in order
 *
 * 1. **[resolve] (project id)** — the FORMCYCLE `PROJEKT`/`FORMVERSION` API (servlet path, where the
 *    calling user may not have project rights, so a plain `getById` is tried as well).
 * 2. **[resolve] (project entity)** — the submit path already has `IFormRequestContext.projekt`;
 *    the release status is read from the initialized version list, because `getActiveVersion()` is
 *    often an uninitialized proxy whose `getFreigabeStatus()` throws and would silently look
 *    released.
 * 3. **[resolveViaFormcycleEm]** — direct JPQL through FORMCYCLE's own `EntityContextFactory`
 *    (same pattern as [GuardianSettingsDbFallback]). Everything is read **inside** the session, so
 *    lazy proxies resolve; this is what makes the servlet path work on a master.
 *
 * `null` = "cannot be determined here".
 *
 * @since 1.2.0
 */
object GuardianPublicationService {

  private val log = LoggerFactory.getLogger(GuardianPublicationService::class.java)

  /** Publication state through the FORMCYCLE API, then through FORMCYCLE's EM. */
  fun resolve(projectId: Long?): MirrorFormAccess.PublicationState? =
      apiLookup(projectId) ?: resolveViaFormcycleEm(projectId)

  /** Publication state from an already loaded `Projekt` entity, else via the id (API/EM). */
  fun resolve(project: Any?, projectId: Long? = null): MirrorFormAccess.PublicationState? =
      projectLookup(project) ?: resolveViaFormcycleEm(projectId)

  /** Convenience: `true`/`false` from [resolve], or `null` when unknown. */
  fun isPublished(projectId: Long?): Boolean? = resolve(projectId)?.published

  private fun apiLookup(projectId: Long?): MirrorFormAccess.PublicationState? {
    val context =
        runCatching { MirrorFormAccess.systemContext() }
            .onFailure { log.info("[Guardian][diag] publication: no system context: {}", it.message) }
            .getOrNull()
            ?: return null
    return runCatching { MirrorFormAccess.projectPublicationState(context, projectId) }
        .onFailure {
          log.info(
              "[Guardian][diag] publication API lookup failed for project {}: {}",
              projectId,
              it.toString())
        }
        .getOrNull()
  }

  private fun projectLookup(project: Any?): MirrorFormAccess.PublicationState? {
    if (project == null) return null
    val context = runCatching { MirrorFormAccess.systemContext() }.getOrNull()
    return runCatching { MirrorFormAccess.publicationState(context, project) }
        .onFailure {
          log.info("[Guardian][diag] publication (project) lookup failed: {}", it.toString())
        }
        .getOrNull()
  }

  /**
   * JPQL lookup through FORMCYCLE's own entity manager. Unlike the API this needs no project rights,
   * and because the entity stays managed while it is inspected, the lazy `activeVersion` proxy (and
   * with it `getFreigabeStatus()`) resolves — reading it after the context was closed silently
   * produced a blank status, i.e. "looks released".
   */
  fun resolveViaFormcycleEm(projectId: Long?): MirrorFormAccess.PublicationState? {
    if (projectId == null || projectId <= 0L) return null
    return runCatching {
          val userContext = MirrorFormAccess.systemContext() ?: return null
          val factory = Class.forName("de.xima.fc.jpa.context.EntityContextFactory")
          val userContextClass = Class.forName("de.xima.fc.user.UserContext")
          val entityContext =
              factory.getMethod("newEntityContext", userContextClass)
                  .invoke(null, userContext) ?: return null
          try {
            val em = entityContext.javaClass.getMethod("getEm").invoke(entityContext) ?: return null
            val query =
                em.javaClass
                    .getMethod("createQuery", String::class.java)
                    .invoke(em, "SELECT p FROM Projekt p WHERE p.id = $projectId")
            val project =
                (query.javaClass.getMethod("getResultList").invoke(query) as? List<*>)
                    ?.firstOrNull() ?: return null
            val online = invoke(project, "isOnline") as? Boolean ?: return null
            val activeVersion = invoke(project, "getActiveVersion")
            val status =
                activeVersion?.let { runCatching { invoke(it, "getFreigabeStatus") }.getOrNull() }
                    ?.toString()
                    .orEmpty()
            val links =
                runCatching {
                      MirrorFormAccess.mandantFrontendServersOfProject(
                          MirrorFormAccess.systemContext(), project)
                    }
                    .getOrNull() ?: linksViaEm(em, project)
            MirrorFormAccess.PublicationState(
                hasActiveVersion = activeVersion != null,
                freigabeStatus = status,
                online = online,
                assignedToActiveFrontendServer =
                    links?.let { MirrorFormAccess.isProvidedByActiveLink(project, it) } ?: false)
          } finally {
            runCatching { entityContext.javaClass.getMethod("close").invoke(entityContext) }
          }
        }
        .onFailure {
          log.info(
              "[Guardian][diag] publication EM lookup failed for project {}: {}",
              projectId,
              it.toString())
        }
        .getOrNull()
  }

  /**
   * The project's frontend-server **links** read inside the open EM session, used only when the
   * `MANDANT_FRONTEND_SERVER` API is not available. JPQL uses the entity name, so no table names are
   * needed; `allowAllForms` links are honoured by `isProvidedByActiveLink`.
   */
  private fun linksViaEm(em: Any, project: Any): List<Any>? =
      runCatching {
            val mandant = invoke(project, "getMandant") ?: return null
            val mandantId = invoke(mandant, "getId") ?: return null
            val query =
                em.javaClass
                    .getMethod("createQuery", String::class.java)
                    .invoke(
                        em,
                        "SELECT m FROM MandantFrontendServer m WHERE m.mandant.id = $mandantId")
            (query.javaClass.getMethod("getResultList").invoke(query) as? List<*>)
                ?.filterNotNull()
          }
          .getOrNull()

  private fun invoke(target: Any, method: String): Any? =
      runCatching { target.javaClass.getMethod(method).invoke(target) }.getOrNull()
}
