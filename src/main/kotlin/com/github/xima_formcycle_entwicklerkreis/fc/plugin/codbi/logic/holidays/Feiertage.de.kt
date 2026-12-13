package com.github.xima_formcycle_entwicklerkreis.fc.plugin.codbi.logic.holidays

import com.github.xima_formcycle_entwicklerkreis.fc.plugin.codbi.logic.bayVIS.auskunft.BayVisSettings
import com.github.xima_formcycle_entwicklerkreis.fc.plugin.codbi.logic.cb.HolidaysSettings
import com.github.xima_formcycle_entwicklerkreis.fc.plugin.codbi.plugin.CodbiFormResourcesPlugin
import de.xima.fc.interfaces.plugin.lifecycle.IPluginInitializeData
import de.xima.fc.interfaces.plugin.lifecycle.IPluginInitializeValidationResult
import de.xima.fc.interfaces.plugin.lifecycle.IPluginValidationData
import de.xima.fc.interfaces.plugin.param.servlet.IPluginServletActionParams
import de.xima.fc.interfaces.plugin.retval.servlet.IPluginServletActionRetVal
import de.xima.fc.mdl.fdv.EResponseType
import de.xima.fc.mdl.response.ServletResponse
import de.xima.fc.plugin.interfaces.servlet.IPluginServletAction
import de.xima.fc.plugin.models.retval.servlet.PluginServletActionRetVal
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URI
import java.net.URL
import java.nio.charset.StandardCharsets
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicLong

/**
 * This servlet retrieves german holidays from **get.api-feiertage.de** acting as a cache for
 * reoccurring data.
 */
class FeiertageDEAction : IPluginServletAction {
  /** Stores the data for a request. */
  protected data class HolidaysRequest(
      val years: String,
      val states: String,
      val augsburg: Boolean,
      val katholic: Boolean
  )

  /** Stores the result's of **get.api-feiertage.de**-Requests by [HolidaysRequest]. */
  protected val buffer: MutableMap<HolidaysRequest, String?> = ConcurrentHashMap()
  /** Stores the URL of the Holiday-API endpoint. */
  protected var url: String = "https://get.api-feiertage.de"
  /**
   * Stores the amount of hours that have to pass since a request to the Holdays-API was made in
   * order to perform a re-request on request.
   */
  protected var hrsTillUpdate: Int = 18
  /** Stores the time the BayVIS-API was lastly contacted. */
  protected val lastContact = AtomicLong(System.currentTimeMillis())
  /** Guards refresh decisions to avoid concurrent update races. */
  private val cacheLock = Any()

  /**
   * Retrieves the holidays from **get.api-feiertage.de**storing the result into the [buffer].
   *
   * @param years See **https://www.api-feiertage.de**.
   * @param states See **https://www.api-feiertage.de**.
   * @param augsburg See **https://www.api-feiertage.de**.
   * @param catholic See **https://www.api-feiertage.de**.
   * @return See **https://www.api-feiertage.de**.
   */
  protected fun retrieveData(
      years: String,
      states: String,
      augsburg: Boolean,
      catholic: Boolean
  ): Pair<Int, String?> {
    var statusCode: Int

    try {
      val url: URL =
          URI(
                  url +
                      "?years=" +
                      years +
                      "&states=" +
                      states +
                      "&augsburg=" +
                      if (augsburg) "1" else "0" + "&katholic=" + if (catholic) "1" else "0")
              .toURL()
      val connection = url.openConnection() as HttpURLConnection

      connection.setRequestMethod("GET")

      statusCode = connection.getResponseCode()
      buffer[HolidaysRequest(years, states, augsburg, catholic)] =
          if (statusCode in 200..299) {
            lastContact.set(System.currentTimeMillis())

            connection.inputStream.bufferedReader(StandardCharsets.UTF_8).use { it.readText() }
          } else {
            val errorResult =
                connection.errorStream?.bufferedReader(StandardCharsets.UTF_8)?.use {
                  it.readText()
                }

            val errorMessage =
                "{\"error\": \"Retrieval from https://get.api-feiertage.de failed. Statuscode: $statusCode, Response: $errorResult\"}"

            errorMessage
          }

      connection.disconnect()
    } catch (e: IOException) {
      buffer[HolidaysRequest(years, states, augsburg, catholic)] =
          "{\"error\": \"Error connecting to https://get.api-feiertage.de\"}"
      statusCode = 500
    }

    return Pair(statusCode, buffer[HolidaysRequest(years, states, augsburg, catholic)])
  }

  /**
   * Updates the [hrsTillUpdate] and re-retrieves all contact data for each key in [buffer] so that
   * the data can be updated manually.
   *
   * @return [null]
   */
  override fun validateConfigurationData(
      configData: IPluginValidationData
  ): IPluginInitializeValidationResult? {
    // #region Update
    BayVisSettings.remember(configData.properties)
    applyUpdateCycle(0L)
    applyEndpoint(0L)
    // #endregion Update
    for (key in buffer.keys) {
      retrieveData(key.years, key.states, key.augsburg, key.katholic)
    }

    return null
  }

  /** Returns "CodBi_Holidays_FeiertageDE" */
  override fun getName(): String {
    return "CodBi_Holidays_FeiertageDE"
  }

  /**
   * Re-reads the update cycle shared with BayVIS on every request, so a change on
   * **CodBi → Verzeichnisse → BayVIS** applies without a plugin restart.
   */
  private fun applyUpdateCycle(mandantId: Long) {
    hrsTillUpdate = BayVisSettings.updateCycleHours(mandantId)
  }

  /**
   * Re-reads the holiday-API endpoint resolved for [mandantId] (tenant → system → plugin →
   * default). A changed URL clears the buffer so no response from the previous endpoint is served.
   */
  private fun applyEndpoint(mandantId: Long) {
    val newUrl = HolidaysSettings.effectiveUrl(mandantId)
    if (newUrl == url) return
    url = newUrl
    synchronized(cacheLock) { buffer.clear() }
  }

  /** Sets the optional [url]. */
  override fun initialize(configData: IPluginInitializeData) {
    // Keep the plugin-property snapshot available to the config page. The form-resources plugin
    // normally records it at start-up too; this is the defensive fallback for init ordering.
    val configured = configData.properties.getProperty("CodBi_EP_FeiertageDEAction")?.trim()
    if (!configured.isNullOrEmpty() && CodbiFormResourcesPlugin.propertyHolidaysUrl.isEmpty()) {
      CodbiFormResourcesPlugin.propertyHolidaysUrl = configured
    }

    BayVisSettings.remember(configData.properties)
    applyUpdateCycle(0L)
    applyEndpoint(0L)
  }

  /**
   * Retrieves the days from the Holiday-API if it isn't already [buffer]ed or the [hrsTillUpdate]
   * have passed.
   */
  public override fun execute(p0: IPluginServletActionParams): IPluginServletActionRetVal {
    val mandantId = HolidaysSettings.resolveMandantId(p0)
    applyUpdateCycle(mandantId)
    applyEndpoint(mandantId)
    val request =
        HolidaysRequest(
            p0.headerMap["years"]!!,
            p0.headerMap["states"]!!,
            p0.headerMap["augsburg"]!!.toBoolean(),
            p0.headerMap["catholic"]!!.toBoolean())

    var needsFetch = false
    synchronized(cacheLock) {
      if (buffer[request] == null ||
          (System.currentTimeMillis() - lastContact.get()) / 3600000 >= hrsTillUpdate) {
        needsFetch = true
      }
    }
    if (needsFetch) {
      retrieveData(request.years, request.states, request.augsburg, request.katholic)
    }

    val servletResponse = ServletResponse(EResponseType.HTML)
    servletResponse.encoding = StandardCharsets.UTF_8.name()
    servletResponse.value = buffer[request]

    return PluginServletActionRetVal(servletResponse)
  }
}
