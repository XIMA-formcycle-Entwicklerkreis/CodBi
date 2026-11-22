package com.github.xima_formcycle_entwicklerkreis.fc.plugin.codbi.logic.history

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Test

/** Tests the tolerant workflow-snapshot diff used by the VERSION HISTORY chat report. */
class WorkflowHistoryDiffTest {

  private val before =
      """
      {"mainProcess":{"tasks":[{"uuid":"t1","name":"Task","nodes":[
        {"uuid":"n1","type":"FC_HTTP_REQUEST","name":"HTTP","customParameters":{"url":"https://a","method":"GET"}},
        {"uuid":"n2","type":"FC_MAIL","name":"Mail","customParameters":{"to":"a@b"}}
      ]}]}}
      """
          .trimIndent()

  @Test
  fun `workflow elements are extracted by uuid and type`() {
    val elements = WorkflowHistoryDiff.elements(before)
    assertEquals(2, elements.size)
    assertNotNull(elements.firstOrNull { it.uuid == "n1" })
    assertEquals("https://a", elements.first { it.uuid == "n1" }.params["url"])
  }

  @Test
  fun `references without a type or parameters are ignored`() {
    val json =
        """{"node":{"uuid":"n1","type":"FC_MAIL"},"targetState":{"uuid":"s1","entityClass":"WorkflowState"}}"""
    val elements = WorkflowHistoryDiff.elements(json)
    assertEquals(1, elements.size)
    assertEquals("n1", elements.single().uuid)
  }

  @Test
  fun `added removed and parameter changes are classified`() {
    val after =
        """
        {"mainProcess":{"tasks":[{"uuid":"t1","name":"Task","nodes":[
          {"uuid":"n1","type":"FC_HTTP_REQUEST","name":"HTTP","customParameters":{"url":"https://b","method":"GET"}},
          {"uuid":"n3","type":"FC_SQL_QUERY","name":"SQL","customParameters":{"query":"select 1"}}
        ]}]}}
        """
            .trimIndent()

    val diff = WorkflowHistoryDiff.diff(before, after)
    assertEquals(1, diff.added.size)
    assertEquals("n3", diff.added.single().uuid)
    assertEquals(1, diff.removed.size)
    assertEquals("n2", diff.removed.single().uuid)
    assertEquals(1, diff.changed.size)
    val change = diff.changed.single()
    assertEquals("n1", change.uuid)
    assertEquals("https://b", change.fields.first { it.attr == "customParameters.url" }.to)
  }

  @Test
  fun `a missing snapshot yields a warning instead of a bogus diff`() {
    val diff = WorkflowHistoryDiff.diff(null, before)
    assertEquals(0, diff.changeCount)
    assertNotNull(diff.warning)
  }

  @Test
  fun `identical snapshots produce no changes`() {
    val diff = WorkflowHistoryDiff.diff(before, before)
    assertEquals(0, diff.changeCount)
    assertNull(diff.warning)
    assertEquals(2, diff.unchanged)
  }
}
