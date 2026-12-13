package com.github.xima_formcycle_entwicklerkreis.fc.plugin.codbi.plugin

import com.github.xima_formcycle_entwicklerkreis.fc.plugin.codbi.localize
import com.github.xima_formcycle_entwicklerkreis.fc.plugin.codbi.logic.cb.CodbiSettingsStore
import com.github.xima_formcycle_entwicklerkreis.fc.plugin.codbi.logic.CodbiEntities
import com.github.xima_formcycle_entwicklerkreis.fc.plugin.codbi.logic.Resource
import com.github.xima_formcycle_entwicklerkreis.fc.plugin.codbi.logic.cb.AiSystemConfigProvider
import com.github.xima_formcycle_entwicklerkreis.fc.plugin.codbi.logic.cb.PromptLoader
import com.github.xima_formcycle_entwicklerkreis.fc.plugin.codbi.logic.cb.TinyMCEUpdater
import com.github.xima_formcycle_entwicklerkreis.fc.plugin.codbi.logic.guard.GuardianConfigProvider
import com.github.xima_formcycle_entwicklerkreis.fc.plugin.codbi.logic.mirror.MirrorAutoSync
import com.github.xima_formcycle_entwicklerkreis.fc.plugin.codbi.model.Constants.PLUGIN_FORM_RESOURCES_ID
import com.github.xima_formcycle_entwicklerkreis.fc.plugin.codbi.model.Constants.RESOURCE_PATH_CODBI_CSS
import com.github.xima_formcycle_entwicklerkreis.fc.plugin.codbi.model.Constants.RESOURCE_PATH_CODBI_SCRIPT
import com.github.xima_formcycle_entwicklerkreis.fc.plugin.codbi.model.EMessageKey.*
import de.xima.fc.interfaces.plugin.lifecycle.IPluginInitializeData
import de.xima.fc.interfaces.plugin.lifecycle.IPluginInitializeValidationResult
import de.xima.fc.interfaces.plugin.lifecycle.IPluginShutdownData
import de.xima.fc.interfaces.plugin.lifecycle.IPluginValidationData
import de.xima.fc.interfaces.plugin.param.form.IPluginFormResourcesParams
import de.xima.fc.interfaces.plugin.retval.form.IPluginFormResourceDescriptor
import de.xima.fc.plugin.PluginManager
import de.xima.fc.plugin.interfaces.IFCRemoteSyncPlugin
import de.xima.fc.plugin.interfaces.form.IPluginFormRenderCallback
import de.xima.fc.plugin.interfaces.form.IPluginFormResources
import org.slf4j.LoggerFactory
import de.xima.fc.plugin.models.retval.form.DefaultPluginFormResourceDescriptor
import de.xima.fc.workflow.ByteArrayResourceDescriptor
import de.xima.fc.workflow.UrlResourceDescriptor
import java.io.IOException
import java.net.URI
import java.nio.charset.StandardCharsets.UTF_8
import java.util.*
import java.util.Locale.ROOT
import java.util.jar.JarInputStream
import java.util.logging.Logger
import java.util.zip.ZipEntry

/**
 * Plugin that provides the frontend resources for the form designer to web forms.
 *
 * @since 1.0.0
 */
class CodbiFormResourcesPlugin : IPluginFormResources, IFCRemoteSyncPlugin {
  internal companion object {
    @Volatile var formResources: Map<String, IPluginFormResourceDescriptor> = emptyMap()

    /** Deployment plugin property `LDAP_URL` (frontend-domain LDAP query), used as fallback. */
    @Volatile var propertyLdapUrl: String = ""

    /** Deployment plugin property `LDAP_URL_BACKEND` (backend-domain LDAP query), used as fallback. */
    @Volatile var propertyLdapUrlBackend: String = ""

    /**
     * Deployment plugin property `CodBi_EP_FeiertageDEAction` (holiday-API endpoint), used as the
     * fallback below the system/tenant rows of **CodBi → Verzeichnisse → Feiertage**.
     */
    @Volatile var propertyHolidaysUrl: String = ""

    /**
     * Deployment plugin properties prefixed with [GLOBAL_VARIABLE_PREFIX], keyed by the part after
     * the prefix. Exposed to the frontend as `window.codbiSettings.gv`. Rows added on
     * **CodBi → System → Global variables** override these values.
     */
    @Volatile var propertyGlobalVariables: Map<String, String> = emptyMap()

    /** Prefix of the global-variable plugin properties / `codbi_setting` rows. */
    const val GLOBAL_VARIABLE_PREFIX: String = "GV_"

    /** Setting / plugin-property key that globally disables the CodBi loading animation. */
    const val DISABLE_LOADER_KEY: String = "DISABLE_LOADER"

    /**
     * Deployment plugin property `DISABLE_LOADER`, used as the fallback below the system-wide row of
     * **CodBi → System → Ladeanimation**.
     */
    @Volatile var propertyDisableLoader: String = ""
    private val LOG: Logger = Logger.getLogger(CodbiFormResourcesPlugin::class.java.name)
    /** Diagnostic logger (slf4j, so it lands in the same CodBi log config as the rest of the plugin). */
    private val diagLog = LoggerFactory.getLogger(CodbiFormResourcesPlugin::class.java)
    private val diagDone = java.util.concurrent.atomic.AtomicBoolean(false)
    private const val BASE_RESOURCE_PACKAGE =
        "com/github/xima_formcycle_entwicklerkreis/fc/plugin/codbi/"
  }

  override fun getName(): String {
    // We use a fixed string, not the name of this class via reflection
    // The class might be refactored, but the name must stay the same
    return PLUGIN_FORM_RESOURCES_ID
  }

  override fun getDisplayName(locale: Locale?): String {
    return localize(PLUGIN_FORM_RESOURCES_NAME, locale ?: Locale.ENGLISH)
  }

  override fun getDescription(locale: Locale?): String {
    return localize(PLUGIN_FORM_RESOURCES_DESC, locale ?: Locale.ENGLISH)
  }

  // region Tenant scope validation
  /**
   * Rejects tenant-level installation. CodBi must be installed as a **system plugin** because its
   * AI services bind local server ports that would conflict across tenants.
   */
  override fun validateConfigurationData(
      configData: IPluginValidationData
  ): IPluginInitializeValidationResult? {
    if (configData.client != null) {
      return object : IPluginInitializeValidationResult {
        override fun isValid() = false

        override fun getErrorMessages() =
            listOf("CodBi must be installed as a system plugin, not as a tenant plugin.")
      }
    }
    return null
  }

  // endregion Tenant scope validation

  /**
   * Registers all JS & CSS files from the **BASE_RESOURCE_PACKAGE** properly.
   *
   * @param initData As provided by the framework.
   */
  override fun initialize(initData: IPluginInitializeData?) {
    // Seed/update AI system prompts from classpath resources into the database.
    // This runs on every plugin startup (including hot deploy) to catch new prompts.
    try {
      val emf = CodbiEntities.entityManagerFactory
      if (emf != null) {
        PromptLoader.seedIfNeeded(emf, System.currentTimeMillis().toString())
      }
    } catch (e: Exception) {
      LOG.warning("Failed to seed AI prompts: ${e.message}")
    }

    // Automatic Mirror synchronisation: FORMCYCLE exposes no "workflow saved" event to plugins, so
    // a
    // background watcher pushes changed source paths into their reflecting paths (no user action).
    // The interval is configurable through the plugin property `Mirror_WatcherIntervalSeconds`.
    try {
      val configuredInterval =
          initData
              ?.properties
              ?.getProperty(MirrorAutoSync.INTERVAL_PROPERTY)
              ?.trim()
              ?.toLongOrNull()
      if (configuredInterval != null) {
        LOG.info(
            "Mirror auto-sync interval set to ${configuredInterval} s via ${MirrorAutoSync.INTERVAL_PROPERTY}")
      }
      MirrorAutoSync.start(configuredInterval ?: MirrorAutoSync.DEFAULT_INTERVAL_SECONDS)
    } catch (e: Exception) {
      LOG.warning("Failed to start the Mirror auto-sync watcher: ${e.message}")
    }

    val stable = initData?.manifest?.versionSemVer?.isStable ?: false
    val version =
        if (stable) initData?.manifest?.version ?: "1.0.0"
        else System.currentTimeMillis().toString()
    val gvProperties =
        buildMap<String, String> {
          initData?.properties?.stringPropertyNames()?.forEach { key ->
            if (key.startsWith(GLOBAL_VARIABLE_PREFIX) &&
                key.length > GLOBAL_VARIABLE_PREFIX.length) {
              val value = initData.properties.getProperty(key)?.trim() ?: ""
              put(key.substring(GLOBAL_VARIABLE_PREFIX.length), value)
            }
          }
        }
    propertyGlobalVariables = gvProperties
    propertyLdapUrl = initData?.properties?.getProperty("LDAP_URL")?.trim().orEmpty()
    propertyLdapUrlBackend =
        initData?.properties?.getProperty("LDAP_URL_BACKEND")?.trim().orEmpty()
    propertyHolidaysUrl =
        initData?.properties?.getProperty("CodBi_EP_FeiertageDEAction")?.trim().orEmpty()
    propertyDisableLoader =
        initData?.properties?.getProperty(DISABLE_LOADER_KEY)?.trim().orEmpty()
    val dynamicResources =
        mapOf(
                "LDAPSettings.js" to
                    createLDAPJsDescriptor(propertyLdapUrl, propertyLdapUrlBackend),
                "MatomoSettings.js" to
                    createMatomoJsDescriptor(
                        initData?.properties?.getProperty("Matomo_SiteID") ?: "",
                        initData?.properties?.getProperty("Matomo_URL") ?: ""),
                "GVSettings.js" to createGVJsDescriptor(gvProperties),
                "LoaderSettings.js" to createLoaderJsDescriptor(propertyDisableLoader),
                formResourceDescriptor("codbi.js", RESOURCE_PATH_CODBI_SCRIPT, version),
                formResourceDescriptor("codbi.css", RESOURCE_PATH_CODBI_CSS, version),
                formResourceDescriptor(
                    "config-template-default.js", RESOURCE_PATH_CODBI_SCRIPT, version),
                formResourceDescriptor(
                    "config-template-xtensible.js", RESOURCE_PATH_CODBI_SCRIPT, version))
            .toMutableMap()

    try {
      val classLoader = CodbiFormResourcesPlugin::class.java.classLoader
      val baseUrl = classLoader.getResource(BASE_RESOURCE_PACKAGE)

      if (baseUrl != null && baseUrl.protocol == "jar") { // If running from within a JAR...
        val jarPath = baseUrl.path.substring(5, baseUrl.path.indexOf("!"))
        val jarFile = java.io.File(jarPath)

        JarInputStream(jarFile.inputStream()).use { jarIs ->
          var entry: ZipEntry?

          while (jarIs.nextEntry.also { entry = it } != null) {
            val entryName = entry!!.name

            if (entryName.startsWith(BASE_RESOURCE_PACKAGE) && !entry!!.isDirectory) {
              val relativePath = entryName.substring(BASE_RESOURCE_PACKAGE.length)

              if (relativePath.endsWith(".js") || relativePath.endsWith(".css")) {
                val descriptor = formResourceDescriptor(relativePath, entryName, version).second

                registerResource(dynamicResources, relativePath, descriptor)
                LOG.info("Registered plugin resource: $relativePath")
              }
            }
          }
        }
      } else if (baseUrl != null && baseUrl.protocol == "file") { // If running on a filesystem...
        val baseDir = java.io.File(baseUrl.toURI())

        baseDir.walkTopDown().forEach { file ->
          if (file.isFile) {
            val relativePath =
                baseDir
                    .toPath()
                    .relativize(file.toPath())
                    .toString()
                    .replace("\\", "/") // Take windows path syntax into account.

            if (relativePath.endsWith(".js") || relativePath.endsWith(".css")) {
              val descriptor =
                  formResourceDescriptor(
                          relativePath, BASE_RESOURCE_PACKAGE + relativePath, version)
                      .second

              registerResource(dynamicResources, relativePath, descriptor)
              LOG.info("Registered plugin resource (dev): $relativePath")
            }
          }
        }
      } else {
        LOG.warning("Unable to determine resource base URL protocol for $BASE_RESOURCE_PACKAGE")
      }
    } catch (X: IOException) {
      LOG.severe("Failed to scan plugin resources due to: ${X.message}")
    }

    formResources = dynamicResources

    // Seed the guardian (anti-bot) configuration from the plugin properties. The render callback
    // has no access to the plugin-level properties, so the resolved credentials are cached here on
    // every plugin start/hot deploy and consumed by GuardianClientSupport at render time.
    try {
      GuardianConfigProvider.apply(initData?.properties ?: Properties())
    } catch (_: Exception) {
      // Ignore: an unreadable configuration simply leaves the guardian disabled.
    }

    // Seed the AI / System configuration (the `Active_AI` value and the "local AI stack configured"
    // marker) into a static holder. A request-time config-page servlet has no access to the plugin
    // properties, so this snapshot is cached here on every plugin start/hot deploy and consumed by
    // the CodBi → AI → System page (AiSystemConfigServletAction).
    try {
      AiSystemConfigProvider.apply(initData?.properties ?: Properties())
    } catch (_: Exception) {
      // Ignore: an unreadable configuration simply leaves the AI System page with its defaults.
    }

    // #region TinyMCE Auto-Update
    try {
      val autoUpdateRaw = initData?.properties?.getProperty("TinyMCE_AutoUpdate")?.trim() ?: "false"

      TinyMCEUpdater.mode = autoUpdateRaw
      TinyMCEUpdater.versionUrl =
          initData?.properties?.getProperty("TinyMCE_Update_VersionURL")?.trim()
              ?: "https://registry.npmjs.org/tinymce/latest"
      TinyMCEUpdater.downloadBaseUrl =
          initData?.properties?.getProperty("TinyMCE_Update_DownloadBaseURL")?.trim()
              ?: "https://cdn.jsdelivr.net/npm/tinymce@{version}"
      TinyMCEUpdater.externalDir =
          initData?.properties?.getProperty("TinyMCE_Update_ExternalDir")?.trim()
              ?: "${System.getProperty("user.home", "/tmp")}/.codbi/tinymce"

      // Also set the external resource directory for the Resource servlet
      Resource.setExternalResourceDir(TinyMCEUpdater.externalDir)

      TinyMCEUpdater.checkAndUpdate()
    } catch (e: Exception) {
      LOG.severe("TinyMCE auto-update failed: ${e.message}")
    }
    // #endregion TinyMCE Auto-Update
  }

  override fun shutdown(shutdownData: IPluginShutdownData?) {
    formResources = emptyMap()
    runCatching { MirrorAutoSync.stop() }
  }

  override fun getResources(
      params: IPluginFormResourcesParams?
  ): Map<String, IPluginFormResourceDescriptor> {
    logGuardianDiagnosticsOnce()
    val matomoSiteId = "10"
    val matomoUrl = "https://analytics.example.com/"

    // 2. Generate the dynamic resource descriptor for the Matomo settings variable
    val matomoSettingsDescriptor = createMatomoJsDescriptor(matomoSiteId, matomoUrl)

    // LDAP settings are read fresh on every form-resources resolution so a change on the new
    // CodBi > LDAP page applies without a plugin restart. A config-page row (even an empty one)
    // overrides the deployment plugin property; a missing row inherits it.
    val ldapUrl =
        CodbiSettingsStore.get(CodbiSettingsStore.SYSTEM_MANDANT_ID, "LDAP_URL") ?: propertyLdapUrl
    val ldapUrlBackend =
        CodbiSettingsStore.get(CodbiSettingsStore.SYSTEM_MANDANT_ID, "LDAP_URL_BACKEND")
            ?: propertyLdapUrlBackend
    // Global variables are resolved fresh on every form-resources request as well, so variables
    // added on CodBi > System apply without a restart. A stored GV_ row overrides the plugin
    // property of the same name; a missing row inherits it.
    val globalVariables = LinkedHashMap(propertyGlobalVariables)
    for ((key, value) in
        CodbiSettingsStore.withPrefix(CodbiSettingsStore.SYSTEM_MANDANT_ID, GLOBAL_VARIABLE_PREFIX)) {
      val name = key.removePrefix(GLOBAL_VARIABLE_PREFIX)
      if (name.isNotEmpty()) globalVariables[name] = value.orEmpty()
    }

    return formResources +
        mapOf(
            "LDAPSettings.js" to createLDAPJsDescriptor(ldapUrl, ldapUrlBackend),
            "GVSettings.js" to createGVJsDescriptor(globalVariables),
            "LoaderSettings.js" to createLoaderJsDescriptor(effectiveLoaderProperty()),
            "MatomoSetting.js" to
                matomoSettingsDescriptor /*createSiteIdJsDescriptor(params?.javaClass?.getResource("Matomo_SiteID").toString(),params?.javaClass?.getResource("Matomo_URL").toString())*/)
  }

  /**
   * One-shot diagnostic (INFO) that runs on the **form-resources** path. This path is executed where
   * `codbi.js`/`codbi.css` are resolved for a form - i.e. it demonstrably runs on the frontend server
   * too (that is how the code library reaches the browser). Unlike `IFormRenderPluginCallback`, this
   * hook always runs, so it reports the FORMCYCLE server type and whether the CodBi render-callback
   * plugin is even registered on this server - distinguishing "not registered" from "registered but
   * not invoked on the frontend".
   */
  private fun logGuardianDiagnosticsOnce() {
    if (!diagDone.compareAndSet(false, true)) {
      return
    }
    runCatching {
      val serverType =
          runCatching {
                val ctx =
                    Class.forName("de.xima.fc.app.WebAppContext")
                        .getMethod("getInstance")
                        .invoke(null)
                val desc = ctx.javaClass.getMethod("getWebAppDescriptor").invoke(ctx)
                desc.javaClass.getMethod("getServerType").invoke(desc)?.toString()
              }
              .getOrNull()
      // System-scoped render-callback plugins registered ON THIS SERVER (null mandant = system
      // scope). CodBi is a system plugin, so this is where it must show up on both server types.
      val callbacks =
          PluginManager.getAllPlugins(
              (null as de.xima.fc.entities.Mandant?), IPluginFormRenderCallback::class.java)
      val codbiCallback =
          callbacks.any { it.javaClass.name.contains("CodbiFormRenderCallbackPlugin") }
      diagLog.info(
          "[Guardian][diag] getResources on this server: serverType={}, " +
              "systemFormRenderCallbacks={}, codbiRenderCallbackPresent={}",
          serverType,
          callbacks.size,
          codbiCallback)
    }.onFailure { diagLog.warn("[Guardian][diag] getResources diagnostic failed: {}", it.message) }
  }

  /**
   * Creates the form resource descriptor for a CSS or JavaScript resource contained in this plugin
   * JAR file. This is one of the files that were created by the `src/main/web/packages/form`
   * frontend project build.
   *
   * @param name The file name of the resource (can be a path such as `subfolder/resource.js`). This
   *   is the name formcycle will use to create the URL to the resource.
   * @param path The internal path to the resource within the class path of this plugin JAR file.
   *   This is used to read and provide the contents of the resource.
   * @param version The version of the resource, i.e. the version of this plugin. This is used for
   *   caching purposes.
   * @return A pair with the name and the resource descriptor for the given resource.
   */
  private fun formResourceDescriptor(
      name: String,
      path: String,
      version: String
  ): Pair<String, IPluginFormResourceDescriptor> {
    val resource =
        UrlResourceDescriptor.forClasspathResource(
            CodbiFormResourcesPlugin::class.java,
            path,
            URI("plugin:${PLUGIN_FORM_RESOURCES_ID}/${name}?v=${version}"),
            UTF_8,
        )
    val mimeType =
        when {
          name.endsWith(".js") -> "text/javascript"
          name.endsWith(".css") -> "text/css"
          else -> "application/octet-stream"
        }
    val descriptor =
        DefaultPluginFormResourceDescriptor.builder()
            .fileName(name)
            .mimeType(mimeType)
            .resource(resource)
            .includeInForm(false)
            .build()
    return name to descriptor
  }

  /**
   * Creates a dynamic JS-Resource that writes the Matomo-Settings within the Plugin-Config
   * (**Matomo_SiteID** & **Matomo_URL**) into **window.codbi.Matomo.SiteID & -URL**.
   *
   * @param siteID The Matomo Site-ID to use for tracking.
   * @param url The URL to use for tracking.
   * @return The appropriate [IPluginFormResourceDescriptor].
   */
  private fun createMatomoJsDescriptor(siteID: String, url: String): IPluginFormResourceDescriptor {
    val safeSiteIdValue = siteID.replace("\"", "\\\"")
    val safeURLValue = url.replace("\"", "\\\"")
    val jsContent =
        "window.codbiSettings = window.codbiSettings || {}; window.codbiSettings.Matomo = window.codbiSettings.Matomo || {}; window.codbiSettings.Matomo.SiteID = \"${safeSiteIdValue}\"; window.codbiSettings.Matomo.URL = \"${safeURLValue}\";"
    val resource =
        ByteArrayResourceDescriptor(
            URI("plugin:${PLUGIN_FORM_RESOURCES_ID}/MatomoSettings.js?v=dynamic"),
            jsContent.toByteArray(UTF_8),
            UTF_8)

    return DefaultPluginFormResourceDescriptor.builder()
        .fileName("MatomoSettings.js")
        .mimeType("text/javascript")
        .resource(resource)
        .includeInForm(true)
        .build()
  }

  /**
   * Registers one scanned plugin resource under BOTH its folder-prefixed relative path (e.g.
   * `Configurations/Appointments.js`) and its BARE file name (`Appointments.js`).
   *
   * The form render callback resolves a functionality / element placeholder / standard
   * configuration by the element id, i.e. `<id>.js` (see `FormRenderCallback`), while the class
   * path scan yields folder-prefixed paths. Without the bare-name alias every one of those lookups
   * missed and the code was requested from the `codbi_local_apidoc` DB table instead — which is
   * only filled by an explicit API-doc sync. On a form whose standard configuration was never
   * synced that made class-based configurations (e.g. `CodBi_NoFutureDate`) silently do nothing,
   * because neither the configuration script nor the functionality it applies was ever loaded.
   * Registering the alias lets the shipped resource win (the DB stays a fallback via `nncHandler`).
   *
   * @param target The resource map to register the descriptor in.
   * @param relativePath The folder-prefixed path of the resource within the plugin package.
   * @param descriptor The descriptor to register.
   */
  private fun registerResource(
      target: MutableMap<String, IPluginFormResourceDescriptor>,
      relativePath: String,
      descriptor: IPluginFormResourceDescriptor
  ) {
    target[relativePath] = descriptor
    val bareName = relativePath.substringAfterLast('/')

    if (bareName.isNotEmpty() && bareName != relativePath) {
      target[bareName] = descriptor
    }
  }

  /**
   * Creates a dynamic JS-Resource that writes the LDAP-Settings within the Plugin-Config
   * (**LDAP_URL** & **LDAP_URL_BACKEND**) into **window.codbiSettings.LDAP.URL** &
   * **window.codbiSettings.LDAP.URL_BACKEND**.
   *
   * @param url The frontend URL of the Formcycle LDAP Request to use if no other has been
   *   specified.
   * @param urlBackend The backend URL of the Formcycle LDAP Request for backend-domain access.
   * @return The appropriate [IPluginFormResourceDescriptor].
   */
  private fun createLDAPJsDescriptor(
      url: String,
      urlBackend: String
  ): IPluginFormResourceDescriptor {
    val safeURLValue = url.replace("\"", "\\\"")
    val safeURLBackendValue = urlBackend.replace("\"", "\\\"")
    val jsBuilder =
        StringBuilder(
            "window.codbiSettings = window.codbiSettings || {}; window.codbiSettings.LDAP = window.codbiSettings.LDAP || {};")
    if (safeURLValue.isNotBlank()) {
      jsBuilder.append(" window.codbiSettings.LDAP.URL = \"${safeURLValue}\";")
    }
    if (safeURLBackendValue.isNotBlank()) {
      jsBuilder.append(" window.codbiSettings.LDAP.URL_BACKEND = \"${safeURLBackendValue}\";")
    }
    val jsContent = jsBuilder.toString()
    val resource =
        ByteArrayResourceDescriptor(
            URI("plugin:${PLUGIN_FORM_RESOURCES_ID}/LDAPSettings.js?v=dynamic"),
            jsContent.toByteArray(UTF_8),
            UTF_8)

    return DefaultPluginFormResourceDescriptor.builder()
        .fileName("LDAPSettings.js")
        .mimeType("text/javascript")
        .resource(resource)
        .includeInForm(true)
        .build()
  }

  /**
   * Creates a dynamic JS-Resource that writes all Plugin-Config properties prefixed with **GV_**
   * into **window.codbiSettings.gv** (keyed by the part after the prefix).
   *
   * @param gvProperties Map of property names (without the `GV_` prefix) to their values.
   * @return The appropriate [IPluginFormResourceDescriptor].
   */
  private fun createGVJsDescriptor(
      gvProperties: Map<String, String>
  ): IPluginFormResourceDescriptor {
    val jsBuilder =
        StringBuilder(
            "window.codbiSettings = window.codbiSettings || {}; window.codbiSettings.gv = window.codbiSettings.gv || {};")
    for ((name, value) in gvProperties) {
      val safeName = name.replace("\\", "\\\\").replace("\"", "\\\"")
      val safeValue = value.replace("\\", "\\\\").replace("\"", "\\\"")
      jsBuilder.append(" window.codbiSettings.gv[\"${safeName}\"] = \"${safeValue}\";")
    }
    val resource =
        ByteArrayResourceDescriptor(
            URI("plugin:${PLUGIN_FORM_RESOURCES_ID}/GVSettings.js?v=dynamic"),
            jsBuilder.toString().toByteArray(UTF_8),
            UTF_8)

    return DefaultPluginFormResourceDescriptor.builder()
        .fileName("GVSettings.js")
        .mimeType("text/javascript")
        .resource(resource)
        .includeInForm(true)
        .build()
  }

  /**
   * Effective `DISABLE_LOADER` value: the system-wide row written by **CodBi → System → Ladeanimation**
   * wins over the deployment plugin property. Read fresh on every form-resources request so the
   * switch applies without a restart.
   */
  private fun effectiveLoaderProperty(): String? {
    val stored = CodbiSettingsStore.get(CodbiSettingsStore.SYSTEM_MANDANT_ID, DISABLE_LOADER_KEY)
    return if (!stored.isNullOrBlank()) stored else propertyDisableLoader
  }

  /**
   * Creates a dynamic JS-Resource that writes the plugin-level "globally disable the CodBi loading
   * animation" setting into **window.codbiSettings.disableLoader**.
   *
   * The CodBi loading animation is shown in the frontend whenever a CodBi functionality is being
   * processed. This plugin property disables it GLOBALLY for all forms/elements. More specific
   * overrides (the form's CodBi panel switch and the per-element switch) take precedence at runtime
   * (see `loaderDisabledFor` in `global-scope.ts`).
   *
   * @param rawValue The raw plugin property value; `true`/`1`/`yes` disable the animation, anything
   *   else (including an absent/blank value) leaves it enabled.
   * @return The appropriate [IPluginFormResourceDescriptor].
   */
  private fun createLoaderJsDescriptor(rawValue: String?): IPluginFormResourceDescriptor {
    val disable = rawValue?.trim()?.lowercase(ROOT) in setOf("true", "1", "yes", "on")
    val jsContent =
        "window.codbiSettings = window.codbiSettings || {};" +
            " window.codbiSettings.disableLoader = ${disable};"
    val resource =
        ByteArrayResourceDescriptor(
            URI("plugin:${PLUGIN_FORM_RESOURCES_ID}/LoaderSettings.js?v=dynamic"),
            jsContent.toByteArray(UTF_8),
            UTF_8)

    return DefaultPluginFormResourceDescriptor.builder()
        .fileName("LoaderSettings.js")
        .mimeType("text/javascript")
        .resource(resource)
        .includeInForm(true)
        .build()
  }

  /**
   * Creates the form resource descriptor for a CSS or JavaScript resource contained in this plugin
   * JAR file. This is one of the files that were created by the `src/main/web/packages/form`
   * frontend project build.
   *
   * @param name The file name of the resource (can be a path such as `subfolder/resource.js`). This
   *   is the name formcycle will use to create the URL to the resource.
   * @param path The internal path to the resource within the class path of this plugin JAR file.
   *   This is used to read and provide the contents of the resource.
   * @param version The version of the resource, i.e. the version of this plugin. This is used for
   *   caching purposes.
   * @return A pair with the name and the resource descriptor for the given resource.
   */
  private fun templateFormResourceDescriptor(
      name: String,
      path: String,
      version: String
  ): Pair<String, IPluginFormResourceDescriptor> {
    val resource =
        UrlResourceDescriptor.forClasspathResource(
            CodbiFormResourcesPlugin::class.java,
            path,
            URI("plugin:${PLUGIN_FORM_RESOURCES_ID}/${name}?v=${version}"),
            UTF_8,
        )
    val mimeType =
        when {
          name.endsWith(".js") -> "text/javascript"
          name.endsWith(".css") -> "text/css"
          else -> "application/octet-stream"
        }
    val descriptor =
        DefaultPluginFormResourceDescriptor.builder()
            .fileName(name)
            .mimeType(mimeType)
            .resource(resource)
            .includeInForm(false)
            .build()
    return name to descriptor
  }
}
