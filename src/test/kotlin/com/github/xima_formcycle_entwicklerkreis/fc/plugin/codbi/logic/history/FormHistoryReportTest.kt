package com.github.xima_formcycle_entwicklerkreis.fc.plugin.codbi.logic.history

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Test

/** Tests the `need_form_history` signal parser (the only pure part of the report builder). */
class FormHistoryReportTest {

  @Test
  fun `a scope form history signal is parsed`() {
    val request = FormHistoryReport.parseRequest("""{"status":"need_form_history"}""")
    assertEquals("form", request?.scope)
    assertEquals(FormHistoryReport.Request().limit, request?.limit)
  }

  @Test
  fun `all optional fields are read and limit is clamped`() {
    val request =
        FormHistoryReport.parseRequest(
            """
            {"status":"need_form_history","scope":"both","from":"2026-07-01","to":"2026-08-01",
             "fromVersion":7,"toVersion":12,"compare":"last_two","limit":99}
            """
                .trimIndent())
    assertEquals("both", request?.scope)
    assertEquals("2026-07-01", request?.from)
    assertEquals("2026-08-01", request?.to)
    assertEquals(7L, request?.fromVersion)
    assertEquals(12L, request?.toVersion)
    assertEquals("last_two", request?.compare)
    assertEquals(20, request?.limit)
  }

  @Test
  fun `an unknown scope falls back to form`() {
    val request =
        FormHistoryReport.parseRequest("""{"status":"need_form_history","scope":"everything"}""")
    assertEquals("form", request?.scope)
  }

  @Test
  fun `regular envelopes and other signals are not history requests`() {
    assertNull(FormHistoryReport.parseRequest("""{"hasQuestion":true,"answer":"hi"}"""))
    assertNull(FormHistoryReport.parseRequest("""{"status":"need_matomo_stats"}"""))
    assertNull(FormHistoryReport.parseRequest("not json"))
  }
}
