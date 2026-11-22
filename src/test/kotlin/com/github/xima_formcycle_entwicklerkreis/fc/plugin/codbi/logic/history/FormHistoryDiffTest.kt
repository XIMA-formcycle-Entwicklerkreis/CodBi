package com.github.xima_formcycle_entwicklerkreis.fc.plugin.codbi.logic.history

import com.alibaba.fastjson.JSON
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

/** Tests the pure form-version diff used by the VERSION HISTORY chat report. */
class FormHistoryDiffTest {

  private val before =
      JSON.parseObject(
          """
          {"items":[
            {"className":"XPage","properties":{"id":"p1","name":"seite1","label":"Seite 1","elements":["c1"]}},
            {"className":"XContainer","properties":{"id":"c1","name":"kontakt","label":"Kontakt","parentid":"p1","elements":["i1","i2"]}},
            {"className":"XInput","properties":{"id":"i1","name":"email","label":"E-Mail","required":"0"}},
            {"className":"XSpan","properties":{"id":"i2","name":"hinweis","label":"Hinweis","rtevalue":"<p>Alt</p>"}}
          ]}
          """
              .trimIndent())

  @Test
  fun `added removed and attribute changes are classified`() {
    val after =
        JSON.parseObject(
            """
            {"items":[
              {"className":"XPage","properties":{"id":"p1","name":"seite1","label":"Seite 1","elements":["c1"]}},
              {"className":"XContainer","properties":{"id":"c1","name":"kontakt","label":"Kontakt","parentid":"p1","elements":["i1","i3"]}},
              {"className":"XInput","properties":{"id":"i1","name":"email","label":"E-Mail-Adresse","required":"1"}},
              {"className":"XInput","properties":{"id":"i3","name":"telefon","label":"Telefon"}}
            ]}
            """
                .trimIndent())

    val diff = FormHistoryDiff.diff(before, after)

    assertEquals(1, diff.added.size)
    assertEquals("telefon", diff.added.single().name)
    assertEquals(1, diff.removed.size)
    assertEquals("hinweis", diff.removed.single().name)
    assertEquals(1, diff.changed.size)
    val changed = diff.changed.single()
    assertEquals("email", changed.name)
    assertEquals(setOf("label", "required"), changed.fields.map { it.attr }.toSet())
    val label = changed.fields.first { it.attr == "label" }
    assertEquals("E-Mail", label.from)
    assertEquals("E-Mail-Adresse", label.to)
  }

  @Test
  fun `the path contains page container and element labels`() {
    val nodes = FormHistoryDiff.flatten(before)
    val email = nodes.first { it.name == "email" }
    assertEquals("Seite 1 / Kontakt / E-Mail", email.path)
    assertEquals(2, email.depth)
  }

  @Test
  fun `a changed parent is reported as moved`() {
    val after =
        JSON.parseObject(
            """
            {"items":[
              {"className":"XPage","properties":{"id":"p1","name":"seite1","label":"Seite 1","elements":["c1","c2"]}},
              {"className":"XContainer","properties":{"id":"c1","name":"kontakt","label":"Kontakt","parentid":"p1","elements":["i2"]}},
              {"className":"XContainer","properties":{"id":"c2","name":"zahlung","label":"Zahlung","parentid":"p1","elements":["i1"]}},
              {"className":"XInput","properties":{"id":"i1","name":"email","label":"E-Mail","required":"0"}},
              {"className":"XSpan","properties":{"id":"i2","name":"hinweis","label":"Hinweis","rtevalue":"<p>Alt</p>"}}
            ]}
            """
                .trimIndent())

    val diff = FormHistoryDiff.diff(before, after)
    assertEquals(1, diff.moved.size)
    assertEquals("email", diff.moved.single().name)
    assertTrue(diff.moved.single().to.endsWith("E-Mail"))
    assertTrue(diff.changed.isEmpty(), "a pure move must not be reported as an attribute change")
  }

  @Test
  fun `rich text changes are reduced to plain text`() {
    val after =
        JSON.parseObject(
            """
            {"items":[
              {"className":"XPage","properties":{"id":"p1","name":"seite1","label":"Seite 1","elements":["c1"]}},
              {"className":"XContainer","properties":{"id":"c1","name":"kontakt","label":"Kontakt","parentid":"p1","elements":["i1","i2"]}},
              {"className":"XInput","properties":{"id":"i1","name":"email","label":"E-Mail","required":"0"}},
              {"className":"XSpan","properties":{"id":"i2","name":"hinweis","label":"Hinweis","rtevalue":"<p>Neu <b>formatiert</b></p>"}}
            ]}
            """
                .trimIndent())

    val diff = FormHistoryDiff.diff(before, after)
    val change = diff.changed.single { it.name == "hinweis" }
    val rte = change.fields.single { it.attr == "rtevalue" }
    assertEquals("Alt", rte.from)
    assertEquals("Neu formatiert", rte.to)
  }

  @Test
  fun `tree lines are depth-first and carry labels`() {
    val lines = FormHistoryDiff.treeLines(before)
    assertEquals(listOf("Seite 1", "Kontakt", "E-Mail", "Hinweis"), lines.map { it.label })
    assertEquals(listOf(0, 1, 2, 2), lines.map { it.depth })
  }

  @Test
  fun `button lists become a readable value instead of JSON`() {
    val raw =
        """[{"name":"btnWOW","action":{"displayName":"absenden + prüfen","check":true,"page":"submit"},"value":"WOW"}]"""
    val display = FormHistoryDiff.displayValue("buttons", raw).orEmpty()
    assertTrue(display.contains("btnWOW"))
    assertTrue(display.contains("absenden + prüfen"))
    assertTrue(display.contains("Prüfung an"))
    assertTrue(display.contains("submit"))
    assertTrue(!display.contains("{"))
  }

  @Test
  fun `boolean visibility flags become aktiv or inaktiv`() {
    assertEquals("aktiv", FormHistoryDiff.displayValue("statusdependent", "1"))
    assertEquals("inaktiv", FormHistoryDiff.displayValue("statusdependent", "0"))
  }

  @Test
  fun `option lists are described as label value pairs`() {
    val display =
        FormHistoryDiff.displayValue(
                "options", """[{"label":"Ja","value":"ja"},{"label":"Nein","value":"nein"}]""")
            .orEmpty()
    assertEquals("Ja = ja; Nein = nein", display)
  }

  @Test
  fun `a missing side reports every element as added or removed`() {
    assertNotNull(FormHistoryDiff.diff(null, before))
    assertEquals(4, FormHistoryDiff.diff(null, before).added.size)
    assertEquals(4, FormHistoryDiff.diff(before, null).removed.size)
  }
}
