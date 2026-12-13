package com.github.xima_formcycle_entwicklerkreis.fc.plugin.codbi.plugin

import com.fasterxml.jackson.databind.ObjectMapper
import com.fasterxml.jackson.module.kotlin.registerKotlinModule
import com.github.xima_formcycle_entwicklerkreis.fc.plugin.codbi.localize
import com.github.xima_formcycle_entwicklerkreis.fc.plugin.codbi.logic.cb.CodbiSettingsStore
import com.github.xima_formcycle_entwicklerkreis.fc.plugin.codbi.model.Constants.PLUGIN_FORM_DESIGNER_RESOURCE_ID
import com.github.xima_formcycle_entwicklerkreis.fc.plugin.codbi.model.Constants.RESOURCE_PATH_DESIGNER_FRAME_CSS
import com.github.xima_formcycle_entwicklerkreis.fc.plugin.codbi.model.Constants.RESOURCE_PATH_DESIGNER_SCRIPT
import com.github.xima_formcycle_entwicklerkreis.fc.plugin.codbi.model.EMessageKey.PLUGIN_FORM_DESIGNER_RESOURCE_DESC
import com.github.xima_formcycle_entwicklerkreis.fc.plugin.codbi.model.EMessageKey.PLUGIN_FORM_DESIGNER_RESOURCE_NAME
import de.xima.fc.interfaces.plugin.lifecycle.IPluginInitializeData
import de.xima.fc.interfaces.plugin.lifecycle.helper.IPluginFileHelper
import de.xima.fc.interfaces.plugin.param.form.IPluginFormDesignerResourceGetResourceParams
import de.xima.fc.interfaces.workflow.IResourceDescriptor
import de.xima.fc.plugin.interfaces.form.IPluginFormDesignerResource
import de.xima.fc.workflow.ByteArrayResourceDescriptor
import de.xima.fc.workflow.UrlResourceDescriptor
import java.net.URI
import java.nio.charset.StandardCharsets.UTF_8
import java.util.*
import org.slf4j.LoggerFactory

/**
 * Plugin that includes an additional CSS and JavaScript resource in the form designer.
 *
 * @since 1.0.0
 */
class CodbiFormDesignerResourcePlugin : IPluginFormDesignerResource {

  internal companion object {
    /** Plugin-property / setting-key prefix of the per-language documentation roots. */
    const val DOCS_FRONTEND_PREFIX: String = "Docs_Frontend_"

    /** Built-in documentation roots per language, used when neither a row nor a property exists. */
    val DEFAULT_DOCS_API_URLS: Map<String, String> =
        linkedMapOf(
            "en" to "https://xima-formcycle-entwicklerkreis.github.io/CodBi/form/",
            "de" to "https://xima-formcycle-entwicklerkreis.github.io/CodBi/form/de/",
            "it" to "https://xima-formcycle-entwicklerkreis.github.io/CodBi/form/it/")

    /** Accepted language codes (two lower-case letters). */
    val DOCS_LANGUAGE: Regex = Regex("[a-z]{2}")

    /** Plugin-property `Docs_Frontend_<lang>` values captured during `initialize`. */
    @Volatile var propertyDocsApiUrls: Map<String, String> = emptyMap()

    /**
     * Effective documentation roots: built-in default → plugin property → system-wide config row
     * (as written by **CodBi → System → Dokumentation**).
     */
    fun effectiveDocsApiUrls(): Map<String, String> {
      val merged = LinkedHashMap(DEFAULT_DOCS_API_URLS)
      merged.putAll(propertyDocsApiUrls)
      for ((key, value) in
          CodbiSettingsStore.withPrefix(
              CodbiSettingsStore.SYSTEM_MANDANT_ID, DOCS_FRONTEND_PREFIX)) {
        val lang = key.removePrefix(DOCS_FRONTEND_PREFIX).lowercase()
        if (!DOCS_LANGUAGE.matches(lang)) continue
        val url = value?.trim().orEmpty()
        if (url.isNotEmpty()) merged[lang] = url
      }
      return merged
    }
  }

  /** Holds the stylesheet for this resource. */
  @Volatile private var cssResource: IResourceDescriptor? = null

  /** Holds the javascript resource for this plugin. */
  @Volatile private var jsResource: IResourceDescriptor? = null

  /** Build token used for the resource URLs and `window.CodbiPluginData.buildVersion`. */
  @Volatile private var versionToken: String = "1.0.0"

  /** Classpath listings captured once in `initialize` and reused when rebuilding the JS resource. */
  @Volatile private var fileListing: String = "[]"

  @Volatile private var fslFunctionalities: String = "[]"
  @Volatile private var detFunctionalities: String = "{}"
  @Volatile private var fslElementplaceholder: String = "[]"
  @Volatile private var detElementplaceholder: String = "{}"
  @Volatile private var detStandards: String = "{}"
  @Volatile private var localCode: String? = null

  /** Accessor to the plugin's file storage. */
  private var fileHelper: IPluginFileHelper? = null

  private val resourceRoot = "com/github/xima_formcycle_entwicklerkreis/fc/plugin/codbi"

  override fun getName(): String {
    return PLUGIN_FORM_DESIGNER_RESOURCE_ID
  }

  override fun getDisplayName(locale: Locale?): String {
    return localize(PLUGIN_FORM_DESIGNER_RESOURCE_NAME, locale ?: Locale.ENGLISH)
  }

  override fun getDescription(locale: Locale?): String {
    return localize(PLUGIN_FORM_DESIGNER_RESOURCE_DESC, locale ?: Locale.ENGLISH)
  }

  override fun initialize(initData: IPluginInitializeData?) {
    this.fileHelper = initData?.fileHelper

    val stable = initData?.manifest?.versionSemVer?.isStable ?: false
    val version =
        if (stable) initData?.manifest?.version ?: "1.0.0"
        else System.currentTimeMillis().toString()
    versionToken = version

    cssResource = createResource("designer-frame.css", RESOURCE_PATH_DESIGNER_FRAME_CSS, version)
    jsResource = createResource("designer.js", RESOURCE_PATH_DESIGNER_SCRIPT, version)

    // region Inject available standard configuration via JS defining a global variable for them.
    fileListing = getFileListingAsString("$resourceRoot/Configurations")
    fslFunctionalities = getFileListingAsString("$resourceRoot/Functionalities")
    fslElementplaceholder = getFileListingAsString("$resourceRoot/EPs")
    detFunctionalities = getDetails("$resourceRoot/Functionalities")
    detElementplaceholder = getDetails("$resourceRoot/EPs")
    detStandards = getDetails("$resourceRoot/Configurations")
    localCode = "ddd:" + fileHelper?.pluginFolder?.name

    // Collect Docs_Frontend_XX plugin properties → docsAPI language map. The system-wide config
    // rows are layered on top per request in getJavaScriptResource.
    val discoveredDocsApiUrls = mutableMapOf<String, String>()
    initData?.properties?.stringPropertyNames()?.forEach { key ->
      if (key.startsWith(DOCS_FRONTEND_PREFIX, ignoreCase = true) &&
          key.length > DOCS_FRONTEND_PREFIX.length) {
        val lang = key.substring(DOCS_FRONTEND_PREFIX.length).lowercase()
        val url = initData.properties.getProperty(key)?.trim()
        if (!url.isNullOrBlank() && DOCS_LANGUAGE.matches(lang)) {
          discoveredDocsApiUrls[lang] = url
        }
      }
    }
    propertyDocsApiUrls = discoveredDocsApiUrls
    val docsApiUrls = LinkedHashMap(DEFAULT_DOCS_API_URLS).apply { putAll(discoveredDocsApiUrls) }

    jsResource =
        createDynamicJsResource(
            "designer.js",
            RESOURCE_PATH_DESIGNER_SCRIPT,
            version,
            fileListing,
            fslFunctionalities,
            detFunctionalities,
            fslElementplaceholder,
            detElementplaceholder,
            detStandards,
            localCode,
            docsApiUrls)
    // endregion Inject available standard configuration via JS defining a global variable for them.
  }

  override fun getCssResource(
      params: IPluginFormDesignerResourceGetResourceParams?
  ): IResourceDescriptor {
    return cssResource ?: throw IllegalStateException("Plugin not initialized")
  }

  override fun getJavaScriptResource(
      params: IPluginFormDesignerResourceGetResourceParams?
  ): IResourceDescriptor {
    // Rebuild with the CURRENT documentation links so changes on CodBi > System apply without a
    // plugin restart. The classpath listings captured in initialize are unchanged, so this is a
    // pure string rebuild; on any failure the resource built in initialize is served instead.
    return runCatching {
          createDynamicJsResource(
              "designer.js",
              RESOURCE_PATH_DESIGNER_SCRIPT,
              versionToken,
              fileListing,
              fslFunctionalities,
              detFunctionalities,
              fslElementplaceholder,
              detElementplaceholder,
              detStandards,
              localCode,
              effectiveDocsApiUrls())
        }
        .getOrElse { jsResource ?: throw IllegalStateException("Plugin not initialized") }
  }

  private fun createResource(name: String, path: String, version: String): IResourceDescriptor {
    val uri = URI("plugin:${PLUGIN_FORM_DESIGNER_RESOURCE_ID}/${name}?v=${version}")
    val clazz = CodbiFormDesignerResourcePlugin::class.java
    return UrlResourceDescriptor.forClasspathResource(clazz, path, uri, UTF_8)
  }

  private fun createDynamicJsResource(
      name: String,
      path: String,
      version: String,
      fileListing: String,
      fslFunctionalities: String,
      detFunctionalities: String,
      fslElementplaceholder: String,
      detElementplaceholder: String,
      detStandards: String,
      detLocalCode: String?,
      docsApiUrls: Map<String, String> =
          mapOf("en" to "https://xima-formcycle-entwicklerkreis.github.io/CodBi/form/"),
  ): IResourceDescriptor {
    val uri = URI("plugin:${PLUGIN_FORM_DESIGNER_RESOURCE_ID}/${name}?v=${version}")
    val clazz = CodbiFormDesignerResourcePlugin::class.java

    val originalJsContentStream =
        clazz.getResourceAsStream(path)
            ?: throw IllegalStateException("Resource not found in classpath: $path")
    val originalJsContent = originalJsContentStream.bufferedReader(UTF_8).use { it.readText() }

    val escapedFileListing =
        fileListing
            .replace("\\", "\\\\")
            .replace("\"", "\\\"")
            .replace("\n", "\\n")
            .replace("\r", "\\r")
            .replace("'", "\\'")
    val escapedFslFunctionalities =
        fslFunctionalities
            .replace("\\", "\\\\")
            .replace("\"", "\\\"")
            .replace("\n", "\\n")
            .replace("\r", "\\r")
            .replace("'", "\\'")
    val escapedFslElementplaceholder =
        fslElementplaceholder
            .replace("\\", "\\\\")
            .replace("\"", "\\\"")
            .replace("\n", "\\n")
            .replace("\r", "\\r")
            .replace("'", "\\'")
    val escapedDetFunctionalities =
        detFunctionalities
            .replace("\\", "\\\\")
            .replace("\"", "\\\"")
            .replace("\n", "\\n")
            .replace("\r", "\\r")
            .replace("'", "\\'")
    val escapedDetElementplaceholder =
        detElementplaceholder
            .replace("\\", "\\\\")
            .replace("\"", "\\\"")
            .replace("\n", "\\n")
            .replace("\r", "\\r")
            .replace("'", "\\'")
    val escapedDetStandards =
        detStandards
            .replace("\\", "\\\\")
            .replace("\"", "\\\"")
            .replace("\n", "\\n")
            .replace("\r", "\\r")
            .replace("'", "\\'")

    val combinedJsContent =
        """
            window.CodbiPluginData                          = window.CodbiPluginData || {};
            window.CodbiPluginData.fileListing              = "$escapedFileListing";
            window.CodbiPluginData.fslFunctionalities       = "$escapedFslFunctionalities";
            window.CodbiPluginData.detFunctionalities       = JSON.parse("$escapedDetFunctionalities");
            window.CodbiPluginData.fslElementplaceholder    = "$escapedFslElementplaceholder";
            window.CodbiPluginData.detElementplaceholder    = JSON.parse("$escapedDetElementplaceholder");
            window.CodbiPluginData.detStandards             = JSON.parse("$escapedDetStandards");
            window.CodbiPluginData.docsAPI                  = window.CodbiPluginData.docsAPI || {};
${docsApiUrls.entries.joinToString("\n") { (lang, url) ->
    val safeUrl = url.replace("\\", "\\\\").replace("\"", "\\\"")
    "            window.CodbiPluginData.docsAPI.${lang}               = \"${safeUrl}\";"
}}
            window.CodbiPluginData.localCode                = "$detLocalCode";
            // The build token this plugin's OWN resources are versioned with (`designer.js?v=<version>`
            // above). Exposed so the hand-injected Angular manager bundle (`cb-manager.js`, whose URL
            // carries no version) can be cache-busted with the very same token — see
            // `codbiManagerCacheSuffix()` in the designer. Without it a browser keeps serving a CACHED
            // manager bundle and a rebuilt one never reaches the designer.
            window.CodbiPluginData.buildVersion             = "$version";

            $originalJsContent
        """
            .trimIndent()

    return ByteArrayResourceDescriptor(uri, combinedJsContent.toByteArray(UTF_8), UTF_8)
  }

  private fun getFileListingAsString(toGetFrom: String): String {
    val classLoader = CodbiFormDesignerResourcePlugin::class.java.classLoader
    val indexStream = classLoader.getResourceAsStream("$toGetFrom/index.json")
    if (indexStream != null) {
      return indexStream.bufferedReader(UTF_8).use { it.readText() }
    }
    LoggerFactory.getLogger(CodbiFormDesignerResourcePlugin::class.java)
        .warn("index.json not found in classpath at '$toGetFrom/index.json'")
    return "[]"
  }

  private fun getDetails(toExtractFrom: String): String {
    val log = LoggerFactory.getLogger(CodbiFormDesignerResourcePlugin::class.java)
    val objectMapper = ObjectMapper().registerKotlinModule()
    val combinedJsonContent = mutableMapOf<String, Any>()
    val classLoader = CodbiFormDesignerResourcePlugin::class.java.classLoader

    // Read file listing from build-generated index.json
    val indexStream = classLoader.getResourceAsStream("$toExtractFrom/index.json")
    if (indexStream == null) {
      log.warn("index.json not found at '$toExtractFrom/index.json'")
      return "{}"
    }
    val jsFileNames: List<String> =
        try {
          val indexContent = indexStream.bufferedReader(UTF_8).use { it.readText() }
          objectMapper.readValue(
              indexContent,
              objectMapper.typeFactory.constructCollectionType(
                  List::class.java, String::class.java))
        } catch (e: Exception) {
          log.warn("Error parsing index.json at '$toExtractFrom/index.json': ${e.message}")
          return "{}"
        }

    for (jsFileName in jsFileNames) {
      val jsonFileName = "${jsFileName.substringBeforeLast('.')}.json"
      val jsonResourcePath = "$toExtractFrom/$jsonFileName"
      val jsonStream = classLoader.getResourceAsStream(jsonResourcePath) ?: continue
      try {
        combinedJsonContent[jsFileName.substringBeforeLast('.')] =
            objectMapper.readValue(jsonStream, Any::class.java)
      } catch (x: Exception) {
        log.warn("Error parsing JSON from '$jsonResourcePath': ${x.message}")
      }
    }
    return objectMapper.writeValueAsString(combinedJsonContent)
  }
}
