package com.github.xima_formcycle_entwicklerkreis.fc.plugin.codbi.logic.cb

import com.google.gson.Gson
import com.google.gson.GsonBuilder
import com.google.gson.JsonArray
import com.google.gson.JsonElement
import com.google.gson.JsonObject
import com.google.gson.JsonParser
import java.net.HttpURLConnection
import java.net.URI
import java.net.URLEncoder
import java.time.LocalDate
import java.time.format.TextStyle
import java.util.Locale
import org.slf4j.LoggerFactory

/**
 * Backend helper that queries the Matomo server configured via the plugin properties
 * `AI_FormAssistant_Matomo_URL` and `AI_FormAssistant_Matomo_APIKey` and builds a compact
 * statistics summary of the current form for the AI assistant.
 *
 * The Matomo instance is expected to run the **FormAnalytics** plugin — the same one the "XIMA
 * Formular-Matomo Tracking" dashboard uses. The methods queried here follow the official Matomo
 * Reporting API reference (developer.matomo.org/guides/reporting-api):
 * - `Actions.getPageTitles` — per-page (per-form) metrics (nb_hits, nb_visits, bounce/exit rates,
 *   average time on page, ...) used to rank the forms and to match the current form;
 * - `SitesManager.getAllSites` — the sites the token can access;
 * - `FormAnalytics.getForms` / `getMostUsedFields` / `getFieldTimings` / `getFieldCorrections` /
 *   `getDropOffFields` / `getEntryFields` / `getUneededFields` — per-form field analytics
 *   (corrections, interactions, per-field timings/hesitation, where users abandon, which fields are
 *   skipped);
 * - `FormAnalytics.getSummary` / `getCurrentMostPopularForms` / `getCounters` — per-form overview
 *   (conversion/abandonment), the currently most popular forms and live counters.
 *
 * Every call is best-effort: when the plugin is not installed, a method is missing, or a query
 * fails, that section is simply omitted from the summary — the remaining statistics still reach the
 * AI. When either plugin property is missing the assistant tells the user that the administrator
 * has to configure them; the Matomo calls are never attempted then.
 */
object MatomoStats {
  private val logger = LoggerFactory.getLogger(MatomoStats::class.java)
  private val gson: Gson = GsonBuilder().create()

  /**
   * Per-thread collector of the sanitized Matomo API requests made during the current statistics
   * query — lets the assistant show "what was sent to Matomo" alongside the received response. The
   * auth token is never recorded.
   */
  private val activeRequests = ThreadLocal<MutableList<JsonObject>>()

  /** True when both the Matomo URL and the API key are configured. */
  @JvmStatic
  fun isConfigured(): Boolean {
    val mandantId = AiSystemConfigProvider.currentMandantId()
    return !AiSystemConfigProvider.matomoUrlFor(mandantId).isNullOrBlank() &&
        !AiSystemConfigProvider.matomoApiKeyFor(mandantId).isNullOrBlank()
  }

  /**
   * The Matomo idSite to query: the configured `AI_FormAssistant_Matomo_SiteID` when set, otherwise
   * "all" (every site the token can access). A configured site makes the statistics line up with
   * the dashboard's single-site view ("XIMA Formular-Matomo Tracking" is hard-coded to `idSite=7`).
   */
  private fun resolvedSiteId(): String =
      AiSystemConfigProvider.matomoSiteIdFor(AiSystemConfigProvider.currentMandantId())
          ?.trim()
          ?.takeIf { it.isNotBlank() }
          ?: "all"

  /**
   * Queries the Matomo server for the statistics of the form whose title matches [formTitle],
   * restricted to the requested [period] ("day" / "week" / "range" / "month", default "month") and
   * [date]/[dateTo] ("yesterday", "today", ISO dates — for "range", two ISO dates mark start and
   * end), and returns a compact JSON summary for the AI. [focus] ("current_form" / "all_forms")
   * controls whether the per-field analytics of the current form are included for month queries.
   * Returns `null` when the plugin properties are not configured, when the form cannot be
   * identified, or when the query fails.
   */
  @JvmStatic
  fun queryFormStats(
      formTitle: String?,
      period: String? = null,
      date: String? = null,
      dateTo: String? = null,
      focus: String? = null
  ): String? {
    val baseUrl = AiSystemConfigProvider.matomoUrlFor(AiSystemConfigProvider.currentMandantId())?.trim()?.trimEnd('/')
    val token = AiSystemConfigProvider.matomoApiKeyFor(AiSystemConfigProvider.currentMandantId())?.trim()
    if (baseUrl.isNullOrBlank() || token.isNullOrBlank()) return null
    if (formTitle.isNullOrBlank()) return null
    val resolvedPeriod =
        when (period?.trim()?.lowercase()) {
          "day" -> "day"
          "week" -> "week"
          "range" -> "range"
          else -> "month"
        }
    val resolvedDate =
        date?.trim()?.takeIf { it.isNotBlank() }
            ?: if (resolvedPeriod == "day") "yesterday" else "today"
    val resolvedDateTo = dateTo?.trim()?.takeIf { it.isNotBlank() }
    val resolvedFocus = focus?.trim()?.lowercase()
    return try {
      activeRequests.set(mutableListOf())
      val root = JsonObject()
      root.addProperty("formTitle", formTitle)
      root.addProperty("period", resolvedPeriod)
      root.addProperty(
          "note",
          "Statistics come from the Matomo server configured via the plugin properties AI_FormAssistant_Matomo_URL and AI_FormAssistant_Matomo_APIKey.")
      val normalizedTitle = normalize(formTitle)
      when (resolvedPeriod) {
        "day" -> addDayStats(root, baseUrl, token, normalizedTitle, resolvedDate)
        "week" -> addWeekStats(root, baseUrl, token, normalizedTitle)
        "range" ->
            addRangeStats(root, baseUrl, token, normalizedTitle, resolvedDate, resolvedDateTo)
        else -> addMonthStats(root, baseUrl, token, normalizedTitle, resolvedFocus)
      }
      // The exact (sanitized) requests sent to Matomo, for the assistant's raw-data view.
      val recorded = activeRequests.get()
      if (!recorded.isNullOrEmpty()) {
        root.add("matomoRequests", JsonArray().also { arr -> for (r in recorded) arr.add(r) })
      }
      gson.toJson(root)
    } catch (e: Exception) {
      logger.warn("[MatomoStats] queryFormStats failed: {}", e.message)
      null
    } finally {
      activeRequests.remove()
    }
  }

  /**
   * Fast, per-form-only statistics for the Matomo dashboard dialog. Unlike [queryFormStats] (which
   * ranks ALL tracked forms and exposes aggregate/other-form data), this method deliberately
   * queries ONLY the current form:
   * - the FormAnalytics `idForm`/`siteId` of the current form is resolved once (lightweight
   *   lookup),
   * - a single `Actions.getPageTitles` call (`period=day&date=<from>,<to>`) yields the per-day page
   *   views of the current form (`dailyTrend`) and their totals,
   * - one `Actions.getPageTitles` call with the resolved period/date yields the KPI metrics (avg.
   *   time on page, avg. page load time, bounce/exit rate) of the current form,
   * - the per-field FormAnalytics of the current form (most used fields, field timings, field
   *   corrections) are queried for the field-analysis panel.
   *
   * Supported [period] values: "day" / "yesterday" / "week" / "last_week" / "month" / "last_month"
   * / "year" / "range" (with [date]..[dateTo] marking the custom start/end). Returns `null` when
   * the properties are not configured, the form cannot be identified, or a query fails.
   */
  @JvmStatic
  fun queryFormDashboard(
      formTitle: String?,
      period: String? = null,
      date: String? = null,
      dateTo: String? = null,
      siteIdOverride: String? = null,
      part: String? = null
  ): String? {
    val baseUrl = AiSystemConfigProvider.matomoUrlFor(AiSystemConfigProvider.currentMandantId())?.trim()?.trimEnd('/')
    val token = AiSystemConfigProvider.matomoApiKeyFor(AiSystemConfigProvider.currentMandantId())?.trim()
    if (baseUrl.isNullOrBlank() || token.isNullOrBlank()) return null
    if (formTitle.isNullOrBlank()) return null
    return try {
      activeRequests.set(mutableListOf())
      val normalizedTitle = normalize(formTitle)
      // [part] limits the query to a single dashboard section so the frontend can request each part
      // separately, abort a slow load and later re-fetch ONLY the still-missing parts:
      //   "trend"  -> daily page-view/visitor trend + totals
      //   "kpis"   -> the KPI metrics (hits, visits, bounce/exit, avg time/load, success rate)
      //   "fields" -> per-field FormatAnalytics (most used fields, timings, corrections)
      //   ""/null/"all" -> all sections (backwards-compatible single-shot behaviour).
      val requested = part?.trim()?.lowercase()
      val all = requested.isNullOrBlank() || requested == "all"

      // Effective date range for the selected period (the dashboard defaults to the current month).
      val now = LocalDate.now()
      val (from, to) = resolveRange(period, date, dateTo, now)

      val root = JsonObject()
      root.addProperty("formTitle", formTitle)
      root.addProperty("period", resolvedPeriodKey(period))
      root.addProperty("periodLabel", "$from to $to")

      // Only the "fields" section needs the per-form FormAnalytics reference (siteId + idForm). The
      // "trend" and "kpis" sections run against the configured/effective site directly, so they
      // stay
      // fast even when the form reference cannot be resolved. When the whole dashboard (or just the
      // fields) is requested and the form reference is missing, we bail out early — the form is not
      // tracked, and nothing should be shown.
      var ref: Pair<String, String>? = null
      if (all || requested == "fields") {
        ref = resolveCurrentFormRef(baseUrl, token, normalizedTitle, siteIdOverride)
        if (ref == null) {
          root.addProperty("thisFormFound", false)
          root.addProperty(
              "hint",
              "The current form could not be matched to any tracked form in Matomo (no tracking " +
                  "data, or the tracked form name differs from the form title).")
          return gson.toJson(root)
        }
      }

      // --- Per-day trend + totals (single day-period call, filtered to the current form) ---
      if (all || requested == "trend") {
        if (buildDashboardTrend(root, baseUrl, token, normalizedTitle, from, to)) {
          root.addProperty("thisFormFound", true)
        }
      }

      // --- KPI metrics of the current form (single page-title call for the resolved period) ---
      if (all || requested == "kpis") {
        val kpis =
            buildDashboardKpis(baseUrl, token, normalizedTitle, period, date, dateTo, from, to)
        if (kpis != null) root.add("kpis", kpis)
      }

      // --- Per-field analytics of the current form ---
      if (all || requested == "fields") {
        val fieldAnalytics =
            queryCurrentFormFieldAnalytics(baseUrl, token, ref!!, period, date, dateTo, from, to)
        if (fieldAnalytics != null) root.add("fieldAnalytics", fieldAnalytics)
      }

      val recorded = activeRequests.get()
      if (!recorded.isNullOrEmpty()) {
        root.add("matomoRequests", JsonArray().also { arr -> for (r in recorded) arr.add(r) })
      }
      gson.toJson(root)
    } catch (e: Exception) {
      logger.warn("[MatomoStats] queryFormDashboard failed: {}", e.message)
      null
    } finally {
      activeRequests.remove()
    }
  }

  /**
   * Resolves the FormAnalytics `siteId` and `idForm` of the current form. When [siteIdOverride] is
   * given only that site is scanned; otherwise every site the token can access is walked until a
   * form whose tracked name matches [normalizedTitle] is found. Returns a two-element ref or
   * `null`.
   */
  private fun resolveCurrentFormRef(
      baseUrl: String,
      token: String,
      normalizedTitle: String,
      siteIdOverride: String?
  ): Pair<String, String>? {
    val resolvedSite = siteIdOverride?.trim()?.takeIf { it.isNotBlank() } ?: resolvedSiteId()
    val siteIds =
        if (resolvedSite == "all") {
          (apiCall(baseUrl, token, "SitesManager.getAllSites", null) as? JsonArray)?.mapNotNull {
              site ->
            if (!site.isJsonObject) return@mapNotNull null
            site.asJsonObject.get("idsite")?.takeIf { it.isJsonPrimitive }?.asString
          } ?: return null
        } else {
          listOf(resolvedSite)
        }
    for (siteId in siteIds) {
      val forms =
          apiCall(baseUrl, token, "FormAnalytics.getForms", siteId) as? JsonArray ?: continue
      for (f in forms) {
        if (!f.isJsonObject) continue
        val name = f.asJsonObject.get("name")?.takeIf { it.isJsonPrimitive }?.asString ?: continue
        if (!matches(name, normalizedTitle)) continue
        val idForm =
            f.asJsonObject.get("idsiteform")?.takeIf { it.isJsonPrimitive }?.asString
                ?: f.asJsonObject.get("idform")?.takeIf { it.isJsonPrimitive }?.asString
                ?: continue
        return siteId to idForm
      }
    }
    return null
  }

  /** Maps a dashboard period label to its canonical Matomo/root key ("range" by default). */
  private fun resolvedPeriodKey(period: String?): String =
      when (period?.trim()?.lowercase()) {
        "day" -> "day"
        "yesterday" -> "yesterday"
        "week" -> "week"
        "last_week" -> "week"
        "month" -> "month"
        "last_month" -> "month"
        "year" -> "year"
        "range" -> "range"
        // Relative "last N <unit>" ranges are queried as an explicit from..to date range.
        "last_days",
        "last_weeks",
        "last_months",
        "last_years" -> "range"
        else -> "range"
      }

  /**
   * Parses a relative period like "last_days:14" into (kind, count). The kind is one of
   * "days"/"weeks"/"months"/"years"; count defaults to 1. Returns null for non-relative periods.
   */
  private fun relativePeriod(period: String?): Pair<String, Int>? {
    val p = period?.trim()?.lowercase() ?: return null
    val idx = p.indexOf(':')
    if (idx <= 0) return null
    val kind =
        when (p.substring(0, idx)) {
          "last_days" -> "days"
          "last_weeks" -> "weeks"
          "last_months" -> "months"
          "last_years" -> "years"
          else -> return null
        }
    val count = p.substring(idx + 1).toIntOrNull()?.coerceAtLeast(1) ?: 1
    return kind to count
  }

  /** Resolves the effective [from]..[to] ISO date range for the requested [period]. */
  private fun resolveRange(
      period: String?,
      date: String?,
      dateTo: String?,
      now: LocalDate
  ): Pair<LocalDate, LocalDate> {
    val yyyyMMdd = Regex("^\\d{4}-\\d{2}-\\d{2}$")
    // Relative "last N days/weeks/months/years" ranges: the last full N units, ending yesterday so
    // the view answers "last N days" rather than "today plus N-1 previous days".
    relativePeriod(period)?.let { (kind, count) ->
      return when (kind) {
        "days" -> now.minusDays(count.toLong()) to now.minusDays(1)
        "weeks" -> now.minusWeeks(count.toLong()) to now.minusDays(1)
        "months" -> now.minusMonths(count.toLong()) to now.minusDays(1)
        else -> now.minusYears(count.toLong()) to now.minusDays(1)
      }
    }
    when (period?.trim()?.lowercase()) {
      "day" ->
          return runCatching { LocalDate.parse(date ?: now.toString()) }.getOrElse { now } to now
      "yesterday" -> return now.minusDays(1) to now.minusDays(1)
      "week" -> return now.minusDays(6) to now
      "last_week" -> return now.minusDays(13) to now.minusDays(7)
      "month" -> return now.withDayOfMonth(1) to now
      "last_month" ->
          return now.minusMonths(1).withDayOfMonth(1) to now.withDayOfMonth(1).minusDays(1)
      "year" -> return now.withDayOfYear(1) to now
      "range" -> {
        val from =
            date
                ?.trim()
                ?.takeIf { yyyyMMdd.matches(it) }
                ?.let { runCatching { LocalDate.parse(it) }.getOrNull() }
        val to =
            dateTo
                ?.trim()
                ?.takeIf { yyyyMMdd.matches(it) }
                ?.let { runCatching { LocalDate.parse(it) }.getOrNull() }
        if (from != null && to != null && !to.isBefore(from)) return from to to
        return now.minusDays(6) to now
      }
      else -> return now.withDayOfMonth(1) to now
    }
  }

  /**
   * Builds the per-day `dailyTrend` of the current form (zero-filled) from a single day-period
   * `Actions.getPageTitles` call, plus the aggregated `totals` (hits/visits). Returns true when at
   * least one tracked day was found.
   */
  private fun buildDashboardTrend(
      root: JsonObject,
      baseUrl: String,
      token: String,
      normalizedTitle: String,
      from: LocalDate,
      to: LocalDate
  ): Boolean {
    val dailyRaw =
        apiCall(baseUrl, token, "Actions.getPageTitles", resolvedSiteId(), "day", "$from,$to")
    var anyHit = false
    if (dailyRaw != null) {
      val dailyByDate = flattenDaily(dailyRaw)
      val trend = JsonArray()
      var date = from
      var totalHits = 0.0
      var totalVisits = 0.0
      while (!date.isAfter(to)) {
        val iso = date.toString()
        val row =
            dailyByDate[iso]?.firstOrNull { obj ->
              matches(
                  obj.get("label")?.takeIf { it.isJsonPrimitive }?.asString ?: "", normalizedTitle)
            }
        val hits = row?.let { pageValue(it, "nb_hits") } ?: 0.0
        val visits = row?.let { pageValue(it, "nb_visits") } ?: 0.0
        if (hits > 0) anyHit = true
        val o = JsonObject()
        o.addProperty("date", iso)
        o.addProperty("weekday", date.dayOfWeek.getDisplayName(TextStyle.SHORT, Locale.ENGLISH))
        o.addProperty("weekdayDe", date.dayOfWeek.getDisplayName(TextStyle.SHORT, Locale.GERMAN))
        o.addProperty("nb_hits", hits)
        o.addProperty("nb_visits", visits)
        trend.add(o)
        totalHits += hits
        totalVisits += visits
        date = date.plusDays(1)
      }
      root.add("dailyTrend", trend)
      root.add(
          "totals",
          JsonObject().also { t ->
            t.addProperty("days", trend.size())
            t.addProperty("nb_hits", totalHits)
            t.addProperty("nb_visits", totalVisits)
          })
    }
    return anyHit
  }

  /**
   * Builds the KPI metrics of the current form (avg. time on page, avg. page load time, bounce/exit
   * rate) from a single `Actions.getPageTitles` call for the resolved period/date, filtered to the
   * current form. Returns null when the row cannot be found.
   */
  private fun buildDashboardKpis(
      baseUrl: String,
      token: String,
      normalizedTitle: String,
      period: String?,
      date: String?,
      dateTo: String?,
      from: LocalDate,
      to: LocalDate
  ): JsonObject? {
    val (apiPeriod, apiDate) =
        when (period?.trim()?.lowercase()) {
          "day" -> "day" to (date ?: to.toString())
          "yesterday" -> "day" to to.minusDays(0).toString()
          "week",
          "last_week",
          "month",
          "last_month",
          "year",
          "range" -> "range" to "$from,$to"
          else -> "range" to "$from,$to"
        }
    val rows =
        flattenEntries(
            apiCall(baseUrl, token, "Actions.getPageTitles", resolvedSiteId(), apiPeriod, apiDate))
    val row =
        rows.firstOrNull { r ->
          matches(r.get("label")?.takeIf { it.isJsonPrimitive }?.asString ?: "", normalizedTitle)
        } ?: return null
    val out = JsonObject()
    out.addProperty("nb_hits", pageValue(row, "nb_hits"))
    out.addProperty("nb_visits", pageValue(row, "nb_visits"))
    out.addProperty("bounce_rate", pageValue(row, "bounce_rate"))
    out.addProperty("exit_rate", pageValue(row, "exit_rate"))
    out.addProperty("avg_time_on_page_seconds", pageValue(row, "avg_time_on_page"))
    out.addProperty("avg_page_load_time_seconds", pageValue(row, "avg_page_load_time"))
    // Success rate: the average of the (site-level) form conversion when available, else the
    // inverse
    // of the bounce rate. Best-effort — never allowed to break the dashboard.
    val formSummary =
        flattenEntries(
            apiCall(
                baseUrl,
                token,
                "FormAnalytics.getSummary",
                resolvedSiteId(),
                apiPeriod,
                apiDate,
                null,
                mapOf("flat" to "1")))
    val formRow =
        formSummary.firstOrNull { f ->
          matches(f.get("label")?.takeIf { it.isJsonPrimitive }?.asString ?: "", normalizedTitle)
        }
    if (formRow != null) {
      val conversions = pageValue(formRow, "nb_form_conversions")
      val starters = pageValue(formRow, "nb_form_starters")
      if (starters > 0) out.addProperty("success_rate", (conversions / starters) * 100.0)
    }
    if (!out.has("success_rate")) {
      val bounce = out.get("bounce_rate")?.takeIf { it.isJsonPrimitive }?.asDouble ?: 0.0
      out.addProperty("success_rate", (100.0 - bounce).coerceAtLeast(0.0))
    }
    return out
  }

  /**
   * Queries the per-field FormAnalytics of the current form for the field-analysis panel: most used
   * fields, field timings (average time per field) and field corrections. Returns null when no data
   * is available.
   */
  private fun queryCurrentFormFieldAnalytics(
      baseUrl: String,
      token: String,
      ref: Pair<String, String>,
      period: String?,
      date: String?,
      dateTo: String?,
      from: LocalDate,
      to: LocalDate
  ): JsonObject? {
    val (siteId, idForm) = ref
    val (apiPeriod, apiDate) =
        when (period?.trim()?.lowercase()) {
          "day" -> "day" to (date ?: to.toString())
          "yesterday",
          "week",
          "last_week",
          "month",
          "last_month",
          "year",
          "range",
          null -> "range" to "$from,$to"
          else -> "range" to "$from,$to"
        }
    val out = JsonObject()
    addCompactReport(
        out,
        "mostUsedFields",
        apiCall(
            baseUrl, token, "FormAnalytics.getMostUsedFields", siteId, apiPeriod, apiDate, idForm))
    addCompactReport(
        out,
        "fieldTimings",
        apiCall(
            baseUrl, token, "FormAnalytics.getFieldTimings", siteId, apiPeriod, apiDate, idForm))
    addCompactReport(
        out,
        "fieldCorrections",
        apiCall(
            baseUrl,
            token,
            "FormAnalytics.getFieldCorrections",
            siteId,
            apiPeriod,
            apiDate,
            idForm))
    return if (out.size() > 0) out else null
  }

  /**
   * Month statistics (default): ranks the tracked forms by their monthly page views — the same
   * `nb_hits` metric that the "XIMA Formular-Matomo Tracking" dashboard shows as "Aufrufe" from
   * `Actions.getPageTitles` (restricted to the configured `AI_FormAssistant_Matomo_SiteID`, falling
   * back to "all"). FormAnalytics data is merged into each row (nb_form_starters / nb_form_viewers
   * etc.) for enrichment. When no standard page titles exist, the FormAnalytics
   * `getSummary.nb_form_viewers` is used as the ranking fallback. Exposes the top 10, aggregates
   * the totals (`allFormsTotal`), matches the current form, and — unless [focus] is "all_forms" —
   * adds the FormAnalytics per-field/site-level data of the current form.
   */
  private fun addMonthStats(
      root: JsonObject,
      baseUrl: String,
      token: String,
      normalizedTitle: String,
      focus: String?
  ) {
    root.addProperty("periodLabel", "last 30 days")
    // Page-title metrics: the dashboard's view counter ("Aufrufe") lives here as nb_hits, so this
    // is the primary ranking source, enriched with the FormAnalytics data below.
    val pageEntries =
        flattenEntries(
            apiCall(baseUrl, token, "Actions.getPageTitles", resolvedSiteId(), "month", "today"))
    val pageByTitle = HashMap<String, JsonObject>()
    for (p in pageEntries) {
      val label = p.get("label")?.takeIf { it.isJsonPrimitive }?.asString ?: continue
      pageByTitle[normalize(label)] = p
    }
    // All tracked forms (FormAnalytics.getSummary) — used to enrich the page-title ranking and as
    // the ranking fallback when no standard page titles are tracked.
    val allForms = collectAllForms(baseUrl, token)
    val formByTitle = HashMap<String, JsonObject>()
    for (f in allForms) {
      val label = f.get("label")?.takeIf { it.isJsonPrimitive }?.asString ?: continue
      formByTitle[normalize(label)] = f
    }

    // Rank by the page-title nb_hits (the dashboard's "Aufrufe"), merging FormAnalytics into each
    // row; fall back to a FormAnalytics-only ranking when no page titles are tracked.
    val sources = if (pageEntries.isNotEmpty()) pageEntries else allForms
    val sortKey: (JsonObject) -> Double =
        if (pageEntries.isNotEmpty()) {
          { obj -> pageValue(obj, "nb_hits") }
        } else {
          { obj -> pageValue(obj, "nb_form_viewers") }
        }

    val ranked = JsonArray()
    var match: JsonObject? = null
    var totalViews = 0.0
    var totalStarters = 0.0
    var totalSubmitters = 0.0

    for ((i, obj) in sources.sortedByDescending(sortKey).withIndex()) {
      val label = obj.get("label")?.takeIf { it.isJsonPrimitive }?.asString ?: continue
      val keep = JsonObject()
      keep.addProperty("rank", i + 1)
      keep.addProperty("title", label)
      var views = pageValue(obj, "nb_hits")
      var starters = 0.0
      var submitters = 0.0
      if (pageEntries.isNotEmpty()) {
        // A page-title row: enrich with the FormAnalytics row of the same form when available.
        val form = formByTitle[normalize(label)]
        keep.addProperty("siteId", form?.get("siteId")?.takeIf { it.isJsonPrimitive }?.asString)
        keep.addProperty(
            "idsiteform", form?.get("idsiteform")?.takeIf { it.isJsonPrimitive }?.asString)
        keep.addProperty("nb_views", views)
        keep.addProperty("nb_starters", form?.let { pageValue(it, "nb_form_starters") } ?: 0.0)
        keep.addProperty("nb_submitters", form?.let { pageValue(it, "nb_form_submitters") } ?: 0.0)
        keep.addProperty(
            "nb_conversions", form?.let { pageValue(it, "nb_form_conversions") } ?: 0.0)
        keep.addProperty("nb_visits", pageValue(obj, "nb_visits"))
        keep.addProperty("bounce_rate", pageValue(obj, "bounce_rate"))
        keep.addProperty("exit_rate", pageValue(obj, "exit_rate"))
        starters = form?.let { pageValue(it, "nb_form_starters") } ?: 0.0
        submitters = form?.let { pageValue(it, "nb_form_submitters") } ?: 0.0
      } else {
        // FormAnalytics fallback row (no standard page titles).
        views = pageValue(obj, "nb_form_viewers")
        starters = pageValue(obj, "nb_form_starters")
        submitters = pageValue(obj, "nb_form_submitters")
        keep.addProperty("siteId", obj.get("siteId")?.takeIf { it.isJsonPrimitive }?.asString)
        keep.addProperty(
            "idsiteform", obj.get("idsiteform")?.takeIf { it.isJsonPrimitive }?.asString)
        keep.addProperty("nb_views", views)
        keep.addProperty("nb_starters", starters)
        keep.addProperty("nb_submitters", submitters)
        keep.addProperty("nb_conversions", pageValue(obj, "nb_form_conversions"))
      }
      ranked.add(keep)
      totalViews += views
      totalStarters += starters
      totalSubmitters += submitters
      if (match == null && matches(label, normalizedTitle)) {
        keep.addProperty("isCurrentForm", true)
        match = keep
      }
    }

    root.add("allFormsRanked", ranked)
    root.add(
        "top10MostCalledForms",
        JsonArray().also { arr ->
          for (el in ranked) {
            if (arr.size() >= 10) break
            arr.add(el)
          }
        })
    root.add(
        "allFormsTotal",
        JsonObject().also { t ->
          t.addProperty("forms", ranked.size())
          t.addProperty("nb_views", totalViews)
          t.addProperty("nb_starters", totalStarters)
          t.addProperty("nb_submitters", totalSubmitters)
        })

    if (match == null) {
      root.addProperty("thisFormFound", false)
      root.addProperty(
          "hint",
          "The current form could not be matched to any tracked form/page title in Matomo (no " +
              "tracking data, or the tracked page title differs from the form title).")
    } else {
      root.addProperty("thisFormFound", true)
      root.add("thisForm", match)
    }

    // Per-field analytics of the CURRENT form — only when the question targets the current form
    // (focus "all_forms" asks about all forms, so per-field data is irrelevant noise).
    if (focus != "all_forms") {
      val pluginData = queryFormAnalytics(baseUrl, token, normalizedTitle)
      if (pluginData != null) {
        for ((key, value) in pluginData.entrySet()) root.add(key, value)
      }
    }
  }

  /**
   * Collects every tracked form (with its monthly view/start/submit counts via
   * `FormAnalytics.getSummary`, flat=1). When a site is configured via
   * `AI_FormAssistant_Matomo_SiteID`, only that site's forms are collected (matching the
   * dashboard's single-site view); otherwise all accessible sites are queried. Each row is tagged
   * with its `siteId`. Best-effort: sites without the FormAnalytics plugin or failed calls are
   * skipped.
   */
  private fun collectAllForms(baseUrl: String, token: String): List<JsonObject> {
    val out = mutableListOf<JsonObject>()
    val resolvedSite = resolvedSiteId()
    val siteIds =
        if (resolvedSite == "all") {
          (apiCall(baseUrl, token, "SitesManager.getAllSites", null) as? JsonArray)?.mapNotNull {
              site ->
            if (!site.isJsonObject) return@mapNotNull null
            site.asJsonObject.get("idsite")?.takeIf { it.isJsonPrimitive }?.asString
          } ?: return out
        } else {
          listOf(resolvedSite)
        }
    for (siteId in siteIds) {
      val rows =
          flattenEntries(
              apiCall(
                  baseUrl,
                  token,
                  "FormAnalytics.getSummary",
                  siteId,
                  "month",
                  "today",
                  null,
                  mapOf("flat" to "1")))
      for (r in rows) {
        val label = r.get("label")?.takeIf { it.isJsonPrimitive }?.asString
        if (label.isNullOrBlank()) continue
        r.addProperty("siteId", siteId)
        out.add(r)
      }
    }
    return out
  }

  /**
   * Week statistics: the per-day page views of the current form over the last 7 days (`dailyTrend`,
   * days without tracked visits filled with 0), a derived `yesterday` entry, and a `weekSummary`
   * aggregate.
   */
  private fun addWeekStats(
      root: JsonObject,
      baseUrl: String,
      token: String,
      normalizedTitle: String
  ) {
    val todayDate = LocalDate.now()
    buildDailyTrend(
        root,
        baseUrl,
        token,
        normalizedTitle,
        todayDate.minusDays(6),
        todayDate,
        "last 7 days",
        includeYesterday = true)
  }

  /**
   * Custom date-range statistics (`period=range`): the per-day page views of the current form over
   * an arbitrary [fromIso]..[toIso] range (e.g. "Montag bis heute"). When the range is missing or
   * invalid, falls back to the last 7 days.
   */
  private fun addRangeStats(
      root: JsonObject,
      baseUrl: String,
      token: String,
      normalizedTitle: String,
      fromIso: String?,
      toIso: String?
  ) {
    val from = fromIso?.let { runCatching { LocalDate.parse(it) }.getOrNull() }
    val to = toIso?.let { runCatching { LocalDate.parse(it) }.getOrNull() }
    val today = LocalDate.now()
    val (effectiveFrom, effectiveTo) =
        when {
          from != null && to != null && !to.isBefore(from) -> from to to
          else -> (today.minusDays(6)) to today
        }
    buildDailyTrend(
        root,
        baseUrl,
        token,
        normalizedTitle,
        effectiveFrom,
        effectiveTo,
        "$effectiveFrom to $effectiveTo",
        includeYesterday =
            !effectiveFrom.isAfter(today.minusDays(1)) && !effectiveTo.isBefore(today.minusDays(1)))
  }

  /**
   * Builds a per-day `dailyTrend` for [from]..[to] (zero-filled, each entry with correct `weekday`
   * / `weekdayDe` labels), a `weekSummary` aggregate, and — when [includeYesterday] — a `yesterday`
   * entry. Queries Matomo with `period=day&date=<from>,<to>`.
   */
  private fun buildDailyTrend(
      root: JsonObject,
      baseUrl: String,
      token: String,
      normalizedTitle: String,
      from: LocalDate,
      to: LocalDate,
      periodLabel: String,
      includeYesterday: Boolean
  ) {
    root.addProperty("periodLabel", periodLabel)
    val dailyRaw =
        apiCall(baseUrl, token, "Actions.getPageTitles", resolvedSiteId(), "day", "$from,$to")
    if (dailyRaw == null) {
      root.addProperty("thisFormFound", false)
      root.addProperty(
          "hint",
          "The daily statistics for the requested period could not be retrieved from Matomo.")
      return
    }
    val dailyByDate = flattenDaily(dailyRaw)
    val trend = JsonArray()
    var totalHits = 0.0
    var totalVisits = 0.0
    var date = from
    while (!date.isAfter(to)) {
      val iso = date.toString()
      val row =
          dailyByDate[iso]?.firstOrNull { obj ->
            matches(
                obj.get("label")?.takeIf { it.isJsonPrimitive }?.asString ?: "", normalizedTitle)
          }
      val hits = row?.let { pageValue(it, "nb_hits") } ?: 0.0
      val visits = row?.let { pageValue(it, "nb_visits") } ?: 0.0
      val o = JsonObject()
      o.addProperty("date", iso)
      o.addProperty("weekday", date.dayOfWeek.getDisplayName(TextStyle.SHORT, Locale.ENGLISH))
      o.addProperty("weekdayDe", date.dayOfWeek.getDisplayName(TextStyle.SHORT, Locale.GERMAN))
      o.addProperty("nb_hits", hits)
      o.addProperty("nb_visits", visits)
      trend.add(o)
      totalHits += hits
      totalVisits += visits
      date = date.plusDays(1)
    }
    root.add("dailyTrend", trend)
    if (includeYesterday) {
      val yesterdayIso = LocalDate.now().minusDays(1).toString()
      val yesterdayRow =
          trend.firstOrNull {
            it.isJsonObject && it.asJsonObject.get("date")?.asString == yesterdayIso
          }
      if (yesterdayRow != null) root.add("yesterday", yesterdayRow.asJsonObject)
    }
    val summary = JsonObject()
    summary.addProperty("days", trend.size())
    summary.addProperty("nb_hits", totalHits)
    summary.addProperty("nb_visits", totalVisits)
    root.add("weekSummary", summary)
    val anyHit = trend.any { it.isJsonObject && pageValue(it.asJsonObject, "nb_hits") > 0 }
    root.addProperty("thisFormFound", anyHit)
    if (!anyHit) {
      root.addProperty(
          "hint",
          "The current form had no tracked visits in the requested period, or its tracked page " +
              "title differs from the form title.")
    }
  }

  /**
   * Single-day statistics: the current form's metrics on [date] ("yesterday", "today", or an ISO
   * date) plus a compact ranking of the most-called forms on that day (`topFormsDay`).
   */
  private fun addDayStats(
      root: JsonObject,
      baseUrl: String,
      token: String,
      normalizedTitle: String,
      date: String
  ) {
    val dayDate =
        if (date == "today" || date == "yesterday" || DATE_KEY.matches(date)) date else "yesterday"
    root.addProperty("periodLabel", dayDate)
    val pageTitles =
        apiCall(baseUrl, token, "Actions.getPageTitles", resolvedSiteId(), "day", dayDate)
    val entries = flattenEntries(pageTitles)
    val ranked = JsonArray()
    var match: JsonObject? = null
    for ((i, obj) in entries.sortedByDescending { pageValue(it, "nb_hits") }.withIndex()) {
      val label = obj.get("label")?.takeIf { it.isJsonPrimitive }?.asString ?: continue
      val keep = JsonObject()
      keep.addProperty("rank", i + 1)
      keep.addProperty("title", label)
      keep.addProperty("nb_hits", pageValue(obj, "nb_hits"))
      keep.addProperty("nb_visits", pageValue(obj, "nb_visits"))
      keep.addProperty("bounce_rate", pageValue(obj, "bounce_rate"))
      keep.addProperty("exit_rate", pageValue(obj, "exit_rate"))
      keep.addProperty("avg_time_on_page_seconds", pageValue(obj, "avg_time_on_page"))
      ranked.add(keep)
      if (match == null && matches(label, normalizedTitle)) {
        keep.addProperty("isCurrentForm", true)
        match = keep
      }
    }
    root.add(
        "topFormsDay",
        JsonArray().also { arr ->
          for (el in ranked) {
            if (arr.size() >= 10) break
            arr.add(el)
          }
        })
    if (match == null) {
      root.addProperty("thisFormFound", false)
      root.addProperty(
          "hint",
          "The current form could not be matched to any tracked form/page title in Matomo for " +
              "$dayDate (no tracking data that day, or the tracked page title differs from the form title).")
    } else {
      root.addProperty("thisFormFound", true)
      match.addProperty("date", dayDate)
      val resolvedIso =
          when (dayDate) {
            "today" -> LocalDate.now().toString()
            "yesterday" -> LocalDate.now().minusDays(1).toString()
            else -> dayDate
          }
      val actualDate = runCatching { LocalDate.parse(resolvedIso) }.getOrNull()
      if (actualDate != null) {
        match.addProperty(
            "weekday", actualDate.dayOfWeek.getDisplayName(TextStyle.SHORT, Locale.ENGLISH))
        match.addProperty(
            "weekdayDe", actualDate.dayOfWeek.getDisplayName(TextStyle.SHORT, Locale.GERMAN))
      }
      root.add("day", match)
    }
  }

  /**
   * Locates the current form inside the FormAnalytics plugin (by normalized name) and returns an
   * object with the per-field analytics and the site-level overview. All methods are best-effort —
   * a missing/unavailable method just omits its key. Returns `null` when no site/form could be
   * matched or every call failed.
   */
  private fun queryFormAnalytics(
      baseUrl: String,
      token: String,
      normalizedTitle: String
  ): JsonObject? {
    return try {
      // Scan the configured site when set; otherwise every site the token can access.
      val resolvedSite = resolvedSiteId()
      val siteIds =
          if (resolvedSite == "all") {
            (apiCall(baseUrl, token, "SitesManager.getAllSites", null) as? JsonArray)?.mapNotNull {
                site ->
              if (!site.isJsonObject) return@mapNotNull null
              site.asJsonObject.get("idsite")?.takeIf { it.isJsonPrimitive }?.asString
            } ?: return null
          } else {
            listOf(resolvedSite)
          }
      for (siteId in siteIds) {
        val forms =
            apiCall(baseUrl, token, "FormAnalytics.getForms", siteId) as? JsonArray ?: continue
        var idForm: String? = null
        for (f in forms) {
          if (!f.isJsonObject) continue
          val name = f.asJsonObject.get("name")?.takeIf { it.isJsonPrimitive }?.asString ?: continue
          if (matches(name, normalizedTitle)) {
            idForm =
                f.asJsonObject.get("idsiteform")?.takeIf { it.isJsonPrimitive }?.asString
                    ?: f.asJsonObject.get("idform")?.takeIf { it.isJsonPrimitive }?.asString
            break
          }
        }
        if (idForm == null) continue

        val out = JsonObject()

        // --- Per-field analytics of the current form (all best effort) ---
        val fieldAnalytics = JsonObject()
        addCompactReport(
            fieldAnalytics,
            "mostUsedFields",
            apiCall(
                baseUrl,
                token,
                "FormAnalytics.getMostUsedFields",
                siteId,
                "month",
                "today",
                idForm))
        addCompactReport(
            fieldAnalytics,
            "fieldCorrections",
            apiCall(
                baseUrl,
                token,
                "FormAnalytics.getFieldCorrections",
                siteId,
                "month",
                "today",
                idForm))
        addCompactReport(
            fieldAnalytics,
            "fieldTimings",
            apiCall(
                baseUrl, token, "FormAnalytics.getFieldTimings", siteId, "month", "today", idForm))
        addCompactReport(
            fieldAnalytics,
            "dropOffFields",
            apiCall(
                baseUrl, token, "FormAnalytics.getDropOffFields", siteId, "month", "today", idForm))
        addCompactReport(
            fieldAnalytics,
            "entryFields",
            apiCall(
                baseUrl, token, "FormAnalytics.getEntryFields", siteId, "month", "today", idForm))
        addCompactReport(
            fieldAnalytics,
            "unneededFields",
            apiCall(
                baseUrl, token, "FormAnalytics.getUneededFields", siteId, "month", "today", idForm))
        if (fieldAnalytics.size() > 0) {
          fieldAnalytics.addProperty(
              "interpretation",
              "fieldTimings = average time users spend in a field (high = hesitation / long " +
                  "fill-in). fieldCorrections = how often a field's value was corrected (high = " +
                  "error-prone input, e.g. wrong format). dropOffFields = fields where users give up " +
                  "and leave the form (abandonment). entryFields = the first field users interact " +
                  "with. unneededFields = fields users skip / do not fill (candidates for removal). " +
                  "mostUsedFields = fields with the most interactions.")
          out.add("fieldAnalytics", fieldAnalytics)
        }

        // --- Site-level overview & live reports (no idForm needed) ---
        addCompactReport(
            out,
            "siteSummary",
            apiCall(
                baseUrl,
                token,
                "FormAnalytics.getSummary",
                siteId,
                "month",
                "today",
                null,
                mapOf("flat" to "1")))
        addCompactReport(
            out,
            "currentMostPopularForms",
            apiCall(
                baseUrl,
                token,
                "FormAnalytics.getCurrentMostPopularForms",
                siteId,
                null,
                null,
                null,
                mapOf("lastMinutes" to "60", "filter_limit" to "10")))
        addCompactReport(
            out,
            "liveCounters",
            apiCall(
                baseUrl,
                token,
                "FormAnalytics.getCounters",
                siteId,
                null,
                null,
                null,
                mapOf("lastMinutes" to "60")))

        if (out.size() > 0) return out
      }
      null
    } catch (e: Exception) {
      logger.warn("[MatomoStats] queryFormAnalytics failed: {}", e.message)
      null
    }
  }

  /**
   * POSTs one Matomo API call to `<baseUrl>/index.php` and returns the parsed JSON (usually a
   * [JsonArray] for data methods, a [JsonObject] for single results or errors). Returns `null` on
   * transport/parse errors. [period]/[date] may be omitted for live reports
   * (`getCurrentMostPopularForms`, `getCounters`, ...); [extra] adds arbitrary extra parameters.
   */
  private fun apiCall(
      baseUrl: String,
      token: String,
      method: String,
      idSite: String?,
      period: String? = "month",
      date: String? = "today",
      idForm: String? = null,
      extra: Map<String, String> = emptyMap()
  ): Any? {
    return try {
      val params =
          mutableListOf(
              "module=API",
              "method=${urlEncode(method)}",
              "format=JSON",
              "token_auth=${urlEncode(token)}")
      if (!period.isNullOrBlank()) params.add("period=${urlEncode(period)}")
      if (!date.isNullOrBlank()) params.add("date=${urlEncode(date)}")
      if (!idSite.isNullOrBlank()) params.add("idSite=${urlEncode(idSite)}")
      if (!idForm.isNullOrBlank()) params.add("idForm=${urlEncode(idForm)}")
      for ((key, value) in extra) params.add("${urlEncode(key)}=${urlEncode(value)}")
      val body = params.joinToString("&")
      // Record the sanitized request (never the token) so the assistant can show what was sent.
      activeRequests
          .get()
          ?.add(
              JsonObject().also { req ->
                req.addProperty("endpoint", "$baseUrl/index.php")
                req.addProperty("method", method)
                req.addProperty("period", period)
                req.addProperty("date", date)
                req.addProperty("idSite", idSite)
                req.addProperty("idForm", idForm)
                if (extra.isNotEmpty()) {
                  req.add(
                      "extra",
                      JsonObject().also { e ->
                        for ((key, value) in extra) e.addProperty(key, value)
                      })
                }
              })
      val connection = URI("$baseUrl/index.php").toURL().openConnection() as HttpURLConnection
      connection.requestMethod = "POST"
      connection.doOutput = true
      connection.connectTimeout = 8_000
      connection.readTimeout = 30_000
      connection.setRequestProperty("Content-Type", "application/x-www-form-urlencoded")
      connection.setRequestProperty("Accept", "application/json")
      connection.outputStream.use { it.write(body.toByteArray(Charsets.UTF_8)) }
      val code = connection.responseCode
      val raw =
          if (code in 200..299) {
            connection.inputStream.bufferedReader(Charsets.UTF_8).use { it.readText() }
          } else {
            connection.errorStream?.bufferedReader(Charsets.UTF_8)?.use { it.readText() } ?: ""
          }
      try {
        JsonParser.parseString(raw)
      } catch (e: Exception) {
        logger.warn("[MatomoStats] Non-JSON response from {}: {}", method, raw.take(200))
        null
      }
    } catch (e: Exception) {
      logger.warn("[MatomoStats] apiCall '{}' failed: {}", method, e.message)
      null
    }
  }

  /**
   * Adds the top rows of a report as a compact array of the row's scalar fields (label/name plus
   * the numeric metrics) under [key]. Skips errors/empty results so a missing method or plugin
   * cannot break the summary.
   */
  private fun addCompactReport(target: JsonObject, key: String, data: Any?, maxRows: Int = 10) {
    val rows = flattenEntries(data)
    if (rows.isEmpty()) return
    val arr = JsonArray()
    for (row in rows) {
      if (arr.size() >= maxRows) break
      val o = JsonObject()
      for ((k, v) in row.entrySet()) {
        // Keep only scalar fields (label/name + numeric metrics); drop nested arrays/objects.
        if (v.isJsonPrimitive) o.add(k, v)
      }
      if (o.size() > 0) arr.add(o)
    }
    if (arr.size() > 0) target.add(key, arr)
  }

  /**
   * Normalizes a Matomo result into a flat list of row objects. Matomo returns several shapes: a
   * plain array, `{rows:[...]}` (DataTable), `{siteId: [...]}` (idSite=all), or an error object —
   * all are handled here.
   */
  private fun flattenEntries(parsed: Any?): List<JsonObject> {
    val out = mutableListOf<JsonObject>()
    when (parsed) {
      is JsonArray -> {
        for (el in parsed) if (el.isJsonObject) out.add(el.asJsonObject)
      }
      is JsonObject -> {
        // DataTable shape: {"rows": [...]}
        val rowsEl = parsed.get("rows")
        if (rowsEl is JsonArray) {
          for (el in rowsEl) if (el.isJsonObject) out.add(el.asJsonObject)
          return out
        }
        // idSite=all shape: {siteId: [...]}
        for ((_, v) in parsed.entrySet()) {
          if (v is JsonArray) {
            for (el in v) if (el.isJsonObject) out.add(el.asJsonObject)
          } else if (v.isJsonObject) {
            out.add(v.asJsonObject)
          }
        }
      }
    }
    return out
  }

  /**
   * Flattens a daily Matomo report (`period=day&date=last7`) into a map keyed by the ISO date. The
   * API returns several shapes: `{date: [...]}`, `{date: {"rows":[...]}}`, or — for `idSite=all` —
   * `{siteId: {date: [...]}}`. Only rows under an ISO date key (`YYYY-MM-DD`) are collected, so
   * numeric site ids never become dates. Returns an empty map when nothing can be parsed.
   */
  private fun flattenDaily(parsed: Any?): Map<String, List<JsonObject>> {
    val out = LinkedHashMap<String, MutableList<JsonObject>>()
    fun collect(el: JsonElement?, currentDate: String?) {
      when (el) {
        is JsonObject -> {
          val rows = el.get("rows")
          if (rows is JsonArray) {
            if (currentDate != null) {
              val list = out.getOrPut(currentDate) { mutableListOf() }
              for (r in rows) if (r.isJsonObject) list.add(r.asJsonObject)
            }
          } else {
            for ((key, value) in el.entrySet()) {
              val date = if (DATE_KEY.matches(key)) key else currentDate
              collect(value, date)
            }
          }
        }
        is JsonArray -> {
          if (currentDate != null) {
            val list = out.getOrPut(currentDate) { mutableListOf() }
            for (r in el) if (r.isJsonObject) list.add(r.asJsonObject)
          }
        }
        else -> {}
      }
    }
    collect(parsed as? JsonElement, null)
    return out
  }

  /** Matches Matomo's ISO date keys (`YYYY-MM-DD`) inside daily reports. */
  private val DATE_KEY = Regex("^\\d{4}-\\d{2}-\\d{2}$")

  /** Lowercases and strips umlauts/punctuation so "Straße" matches "strasse". */
  private fun normalize(str: String): String =
      str.lowercase()
          .replace("ä", "ae")
          .replace("ö", "oe")
          .replace("ü", "ue")
          .replace("ß", "ss")
          .replace(Regex("[^a-z0-9]"), "")

  private fun matches(label: String, normalized: String): Boolean {
    if (normalized.isBlank()) return false
    val n = normalize(label)
    return n == normalized || (n.isNotBlank() && (n.contains(normalized) || normalized.contains(n)))
  }

  /** Numeric value of a page metric (handles "%" and German comma decimals). */
  private fun pageValue(obj: JsonObject, key: String): Double {
    val v = obj.get(key) ?: return 0.0
    if (!v.isJsonPrimitive) return 0.0
    return v.asString.removeSuffix("%").replace(",", ".").toDoubleOrNull() ?: 0.0
  }

  private fun urlEncode(s: String): String = URLEncoder.encode(s, "UTF-8")
}
