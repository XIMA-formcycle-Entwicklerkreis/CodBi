package com.github.xima_formcycle_entwicklerkreis.fc.plugin.codbi.logic.bayVIS.auskunft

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
import java.util.concurrent.atomic.AtomicLong

/**
 * This servlet acts as a nano server to pass request from a form using the CodBi along with the
 * BayVIS related functionalities to the BayVIS-API that way prevent the exposure of credentials.
 *
 * Configuration Keys:
 * - BayVIS_Benutzername: The username to use to log into the BayVIS-API.
 * - BayVIS_Passwort: The password to use to log into the BayVIS-API.
 * - BayVIS_EP_Ansprechpartnerverzeichnis: Optional specification of where the endpoint for
 *   retrieving the authority directory can be found.
 */
class CodBiBayVISAuskunftAnsprechpartnerverzeichnisAction : IPluginServletAction {
  /** Reflects the result of [CodBiBayVISAuskunftAnsprechpartnerverzeichnisAction]'s validation. */
  class ValidationResult : IPluginInitializeValidationResult {
    /**
     * Stores a [Boolean] specifying whether a [CodBiBayVISAuskunftAnsprechpartnerverzeichnisAction]
     * is valid.
     */
    protected var valid: Boolean = false
    /**
     * Stores the [List] of [String]s that were generated as error message in case a
     * [CodBiBayVISAuskunftAnsprechpartnerverzeichnisAction] is not valid.
     */
    protected var messages: List<String> = listOf("")

    /** @return If this [[CodBiBayVISAuskunftAnsprechpartnerverzeichnisAction]] [valid]. */
    public override fun isValid(): Boolean {
      return valid
    }

    /** @return The [messages]. */
    public override fun getErrorMessages(): List<String> {
      return messages
    }

    /**
     * Constructs this [IPluginServletAction] by setting it's [messages] and specifying whether it
     * is [valid] or not.
     *
     * @param isValid See [valid].
     * @param message The only member for the [messages].
     */
    public constructor(isValid: Boolean, message: String) {
      this.valid = isValid
      messages = listOf(message)
    }
  }

  /** Stores the username to use to log into the BayVIS-API. */
  protected var username: String? = ""
  /** Stores the password to use to log into the BayVIS-API. */
  protected var password: String? = ""
  /**
   * Stores the amount of hours that have to pass since a request to the BayVIS-API was made in
   * order to perform a re-request on request.
   */
  protected var hrsTillUpdate: Int = 18

  /** Stores the URL of the BayVIS-Endpoint */
  protected var url: String =
      "https://www.bayernportal-webservices.bayern.de/rest/allgemein/v3/ansprechpartner"
  /** Buffers the BayVIS-Request result to minimize re-requests. */
  @Volatile protected var buffer: String? = null
  /** Stores the time the BayVIS-API was lastly contacted. */
  protected val lastContact = AtomicLong(System.currentTimeMillis())
  /** Guards refresh decisions to avoid concurrent update races. */
  private val cacheLock = Any()
  /**
   * Fingerprint of the BayVIS settings last applied to this instance. When it changes, the buffer is
   * dropped so the new endpoint/credentials take effect immediately.
   */
  @Volatile private var settingsFingerprint: String? = null

  /**
   * Retrieves the contact directory from the BayVIS-API storing the result into the [buffer] and
   * updating the [lastContact].
   *
   * @return A [Pair] of [Int] & [String] stating the statuscode and the request's result (error
   *   message).
   */
  protected fun retrieveData(): Pair<Int, String?> {
    var statusCode: Int

    try {
      val url: URL = URI(url).toURL()
      val connection = url.openConnection() as HttpURLConnection
      // Never let a hanging/blocked endpoint stall the plugin start-up.
      connection.connectTimeout = 10_000
      connection.readTimeout = 20_000

      connection.setRequestMethod("GET")
      connection.setRequestProperty(
          "Authorization",
          "Basic " +
              java.util.Base64.getEncoder()
                  .encodeToString(("$username:$password").toByteArray(StandardCharsets.UTF_8)))

      statusCode = connection.getResponseCode()
      buffer =
          if (statusCode in 200..299) {
            lastContact.set(System.currentTimeMillis())

            connection.inputStream.bufferedReader(StandardCharsets.UTF_8).use { it.readText() }
          } else {
            val errorResult =
                connection.errorStream?.bufferedReader(StandardCharsets.UTF_8)?.use {
                  it.readText()
                }

            BayVISAuskunftErrors.describe(
                "Ansprechpartnerverzeichnis", url.toString(), statusCode, errorResult)
          }

      connection.disconnect()
    } catch (e: IOException) {
      buffer = BayVISAuskunftErrors.connectionFailure(url, e)
      statusCode = 500
    }

    return Pair(statusCode, buffer)
  }

  /**
   * Updates the [username], [password], [hrsTillUpdate] and the contact directory into the [buffer]
   * using the configuration-properties **BayVIS_Benutzername** && **BayVIS_Passwort**. Furthermore,
   * credential validity is checked.
   *
   * @return A proper [IPluginInitializeValidationResult] or [null] if everything is fine.
   */
  override fun validateConfigurationData(
      configData: IPluginValidationData
  ): IPluginInitializeValidationResult? {
    // region Don't check if there is either no username or no password available.
    BayVisSettings.remember(configData.properties)
    refreshSettings(0L)

    if (username == null || password == null) {
      return null
    }
    // endregion Don't check if there is either no username or no password available.
    // NEVER throw here: FC's PluginHelper turns an exception into "plugin invalid". A failed call
    // is
    // recorded as a WARNING (server log + FORMCYCLE protocol entry) instead, and the result stays
    // VALID — an invalid result would make FORMCYCLE refuse to ignite the whole CodBi plugin.
    BayVISAuskunftStartup.startupCheck("Ansprechpartnerverzeichnis", url, configData.client) {
      retrieveData().first
    }
    return null
  }

  /** Returns "CodBi_BayVIS_Auskunft_Ansprechpartnerverzeichnis" */
  override fun getName(): String {
    return "CodBi_BayVIS_Auskunft_Ansprechpartnerverzeichnis"
  }

  /**
   * Re-resolves the payload of **CodBi → Verzeichnisse → BayVIS** on every request, so a saved
   * configuration applies without a plugin restart. The buffer is dropped whenever the endpoint or
   * the credentials changed, which forces an immediate re-fetch with the new configuration.
   */
  private fun refreshSettings(mandantId: Long) {
    val resolved =
        BayVisSettings.resolve(
            BayVisSettings.ENDPOINT_ANSPRECHPARTNERVERZEICHNIS,
            BayVisSettings.DEFAULT_URL_ANSPRECHPARTNERVERZEICHNIS,
            mandantId)
    if (resolved.fingerprint == settingsFingerprint) return
    settingsFingerprint = resolved.fingerprint
    username = resolved.username
    password = resolved.password
    hrsTillUpdate = resolved.updateCycleHours
    url = resolved.endpoint
    synchronized(cacheLock) {
      buffer = null
      lastContact.set(0L)
    }
  }

  /**
   * Sets the [username], [password] (also retrieving the contact directory into [buffer] using the
   * provided credentials) & optionally [url].
   */
  override fun initialize(configData: IPluginInitializeData) {
    BayVisSettings.remember(configData.properties)
    refreshSettings(0L)

    BayVISAuskunftStartup.startupCheck("Ansprechpartnerverzeichnis", url, configData.client) {
      retrieveData().first
    }
  }

  /**
   * Retrieves the directory of authorities from the BayVIS-API. Missing implementation: Buffering
   * of data and re-requesting after a certain amounts of hours.
   */
  public override fun execute(p0: IPluginServletActionParams): IPluginServletActionRetVal {
    refreshSettings(BayVisSettings.resolveMandantId(p0))
    var needsFetch = false
    synchronized(cacheLock) {
      if (buffer == null ||
          (System.currentTimeMillis() - lastContact.get()) / 3600000 >= hrsTillUpdate) {
        needsFetch = true
      }
    }
    if (needsFetch) {
      retrieveData()
    }

    val servletResponse = ServletResponse(EResponseType.HTML)
    servletResponse.encoding = StandardCharsets.UTF_8.name()
    servletResponse.value = buffer

    return PluginServletActionRetVal(servletResponse)
  }
}
