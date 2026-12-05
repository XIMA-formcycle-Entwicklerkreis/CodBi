package com.github.xima_formcycle_entwicklerkreis.fc.plugin.codbi.logic.guard

import com.alibaba.fastjson.JSONArray
import com.alibaba.fastjson.JSONObject
import com.github.xima_formcycle_entwicklerkreis.fc.plugin.codbi.logic.CodbiEntities
import de.xima.fc.interfaces.plugin.param.servlet.IPluginServletActionParams
import de.xima.fc.interfaces.plugin.retval.servlet.IPluginServletActionRetVal
import de.xima.fc.mdl.fdv.EResponseType
import de.xima.fc.mdl.response.ServletResponse
import de.xima.fc.plugin.interfaces.servlet.IPluginServletAction
import de.xima.fc.plugin.models.retval.servlet.PluginServletActionRetVal
import java.text.SimpleDateFormat

/**
 * Read-only access to the blocked-submission audit trail ([CodbiGuardianFailure]) for the Guardian
 * node panel.
 *
 * Endpoint: `plugin?name=CodBi_GuardianAudit&action=failures&project=project-<id>&limit=<n>` →
 * `{status:"ok", rows:[{ts, outcome, errorCode, tokenLength, formKey}]}` (newest first). When
 * `project` cannot be resolved the newest rows across all projects are returned.
 *
 * @since 1.1.0
 */
class GuardianAuditServletAction : IPluginServletAction {

  override fun getName(): String = SERVLET_ACTION_NAME

  override fun execute(params: IPluginServletActionParams): IPluginServletActionRetVal {
    val action = params.requestParameters["action"]?.firstOrNull()?.trim()?.lowercase().orEmpty()
    val body = JSONObject()
    return try {
      when (action) {
        "",
        "failures" -> {
          body["status"] = "ok"
          body["rows"] = failures(params)
          jsonResponse(body.toJSONString())
        }
        else -> {
          body["status"] = "error"
          body["note"] = "Unknown action '$action'"
          jsonResponse(body.toJSONString())
        }
      }
    } catch (x: Exception) {
      body["status"] = "error"
      body["note"] = x.message ?: x.javaClass.simpleName
      jsonResponse(body.toJSONString())
    }
  }

  /** Reads the numeric project id from the `project=project-<id>` request parameter. */
  private fun projectId(params: IPluginServletActionParams): Long? =
      params.requestParameters["project"]?.firstOrNull()?.trim()?.let { raw ->
        raw.removePrefix("project-").removePrefix("project_").toLongOrNull()
      }

  private fun failures(params: IPluginServletActionParams): JSONArray {
    val rows = JSONArray()
    val emf = CodbiEntities.entityManagerFactory
    if (emf == null) {
      // No database yet: report an empty, well-formed result instead of an error page.
      return rows
    }
    val pid = projectId(params)
    val limit =
        params.requestParameters["limit"]?.firstOrNull()?.trim()?.toIntOrNull()?.coerceIn(1, 500)
            ?: 100
    val em = emf.createEntityManager()
    try {
      val query =
          em.createQuery(
              "SELECT f.ts, f.outcome, f.errorCode, f.tokenLength, f.formKey " +
                  "FROM CodbiGuardianFailure f" +
                  (if (pid != null && pid > 0L) " WHERE f.projectId = :pid" else "") +
                  " ORDER BY f.ts DESC")
      if (pid != null && pid > 0L) {
        query.setParameter("pid", pid)
      }
      query.maxResults = limit
      val format = SimpleDateFormat("yyyy-MM-dd HH:mm:ss")
      for (row in query.resultList) {
        val values = row as Array<*>
        val entry = JSONObject()
        entry["ts"] = (values.getOrNull(0) as? java.util.Date)?.let { format.format(it) }.orEmpty()
        entry["outcome"] = values.getOrNull(1)?.toString().orEmpty()
        entry["errorCode"] = values.getOrNull(2)?.toString().orEmpty()
        entry["tokenLength"] = (values.getOrNull(3) as? Number)?.toInt() ?: 0
        entry["formKey"] = values.getOrNull(4)?.toString().orEmpty()
        rows.add(entry)
      }
    } finally {
      em.close()
    }
    return rows
  }

  private fun jsonResponse(json: String): IPluginServletActionRetVal =
      PluginServletActionRetVal(ServletResponse(EResponseType.JSON, json))

  private companion object {
    /** Action name used to reach this servlet from the Guardian node panel. */
    const val SERVLET_ACTION_NAME: String = "CodBi_GuardianAudit"
  }
}
