package com.github.xima_formcycle_entwicklerkreis.fc.plugin.codbi.logic.guard

import com.github.xima_formcycle_entwicklerkreis.fc.plugin.codbi.logic.mirror.MirrorFormAccess
import com.github.xima_formcycle_entwicklerkreis.fc.plugin.codbi.logic.mirror.WorkflowMirrorAccess

/**
 * Detects whether a form's **active workflow version** contains a `CodeGuardian` node.
 *
 * This drives the split of responsibilities between the two protection layers:
 *
 * - **With a local node** the form-level pre-process check steps aside
 *   ([GuardianFormValidation.evaluate] returns `true`), because the node verifies the single-use
 *   proof itself and then executes the error branch the administrator configured. Verifying in the
 *   pre-process as well would consume the token before the node sees it.
 * - **Without a local node** the form-level check is the authoritative verifier; a missing or
 *   invalid proof stops the submission before any record is created.
 *
 * The lookup is deliberately read-only and defensive: any introspection problem is logged and
 * reported as "no node", which keeps the form-level check in charge (fail-closed).
 *
 * @since 1.1.0
 */
class GuardianLocalNodeDetector(
    /** Node type to scan for; must match the registered type of [GuardianNodePlugin]. */
    private val nodeType: String = DEFAULT_NODE_TYPE,
) {

  /**
   * @param userContext any FORMCYCLE user/entity context accepted by [WorkflowMirrorAccess]
   *   ([MirrorFormAccess.systemContext] works when no request user is available).
   * @param formKey project/form key (see [MirrorFormAccess.formKey]).
   * @return `true` when the active workflow version of that project contains a `CodeGuardian` node.
   */
  fun hasLocalNode(userContext: Any?, formKey: String?, formName: String? = null): Boolean {
    if (userContext == null || formKey.isNullOrBlank()) return false
    val em = WorkflowMirrorAccess.entityManager(userContext) ?: return false
    return try {
      val projectId = MirrorFormAccess.resolveProjectId(userContext, formKey, formName) ?: return false
      val versionId = activeVersionId(em, projectId) ?: return false
      val rows =
          WorkflowMirrorAccess.query(
              em,
              "SELECT COUNT(n) FROM de.xima.fc.entities.WorkflowNode n " +
                  "JOIN n.task t JOIN t.process wp JOIN wp.version wv " +
                  "WHERE wv.id = :vid AND n.type = :type",
              mapOf("vid" to versionId, "type" to nodeType))
      (rows.firstOrNull() as? Number)?.toInt().let { (it ?: 0) > 0 }
    } catch (_: Exception) {
      false
    } finally {
      WorkflowMirrorAccess.closeQuietly(em)
    }
  }

  /** The project's active `WorkflowVersion` id, falling back to the newest version. */
  private fun activeVersionId(em: Any?, projectId: Long): Long? {
    val activeRows =
        WorkflowMirrorAccess.query(
            em,
            "SELECT p.activeWorkflowVersion.id FROM de.xima.fc.entities.Projekt p " +
                "WHERE p.id = :pid",
            mapOf("pid" to projectId))
    (activeRows.firstOrNull() as? Number)
        ?.toLong()
        ?.takeIf { it > 0L }
        ?.let {
          return it
        }
    // Fallback: newest version (WorkflowVersion.project does not exist on 8.5.3).
    val versionRows =
        WorkflowMirrorAccess.query(
            em,
            "SELECT wv.id FROM de.xima.fc.entities.Projekt p " +
                "JOIN p.workflowVersions wv WHERE p.id = :pid ORDER BY wv.versionNumber DESC",
            mapOf("pid" to projectId))
    return (versionRows.firstOrNull() as? Number)?.toLong()?.takeIf { it > 0L }
  }

  private companion object {
    /** `CodeGuardian` node type to scan for (must match the registered Guardian node plugin). */
    const val DEFAULT_NODE_TYPE = "CodeGuardian"
  }
}
