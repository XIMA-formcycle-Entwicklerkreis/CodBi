package com.github.xima_formcycle_entwicklerkreis.fc.plugin.codbi.logic

import com.github.xima_formcycle_entwicklerkreis.fc.plugin.codbi.logic.guard.GuardianCredentials
import com.github.xima_formcycle_entwicklerkreis.fc.plugin.codbi.logic.guard.GuardianEndpoint
import com.github.xima_formcycle_entwicklerkreis.fc.plugin.codbi.logic.guard.GuardianFormValidation
import com.github.xima_formcycle_entwicklerkreis.fc.plugin.codbi.logic.guard.GuardianSettings
import com.github.xima_formcycle_entwicklerkreis.fc.plugin.codbi.logic.guard.GuardianVersion
import com.github.xima_formcycle_entwicklerkreis.fc.plugin.codbi.logic.guard.HoneypotDecoys
import com.github.xima_formcycle_entwicklerkreis.fc.plugin.codbi.model.Constants.MIRROR_CONDITION_MODEL_CSS_CLASS
import com.github.xima_formcycle_entwicklerkreis.fc.plugin.codbi.model.Constants.MIRROR_COPIES_CSS_CLASS
import com.github.xima_formcycle_entwicklerkreis.fc.plugin.codbi.model.Constants.PLUGIN_FORM_RESOURCES_ID
import com.github.xima_formcycle_entwicklerkreis.fc.plugin.codbi.model.Constants.PLUGIN_KEY
import com.github.xima_formcycle_entwicklerkreis.fc.plugin.codbi.plugin.CodbiFormResourcesPlugin
import com.hp.gagawa.java.FertileNode
import com.hp.gagawa.java.Node
import com.hp.gagawa.java.elements.Div
import com.hp.gagawa.java.elements.Input
import com.hp.gagawa.java.elements.Link
import com.hp.gagawa.java.elements.Script
import de.xima.cmn.utils.XPathUtils.joinPath
import de.xima.fc.common.dom.Gagawa.*
import de.xima.fc.form.common.models.IXFormRenderConfig
import de.xima.fc.interfaces.plugin.param.form.IPluginFormRenderCallbackOnAfterRenderFormParams
import de.xima.fc.plugin.interfaces.form.IPluginFormRenderCallback
import de.xima.fc.utils.URLUtils.encodePathSegment
import org.apache.commons.lang3.StringUtils.splitPreserveAllTokens
import org.slf4j.LoggerFactory

/**
 * Version marker appended to the guardian bootstrap script URL (`cbGuardInit.js?v=…`).
 *
 * The plugin resource servlet is cached aggressively by the browser, so without a changing query a
 * deployed fix would keep being ignored until the visitor clears the cache. Bump this whenever
 * `cbGuardInit.js` changes.
 */
private const val GUARDIAN_SCRIPT_VERSION = "21"

/**
 * Helper class for modifying a rendered formcycle form.
 *
 * @since 1.0.0
 */
internal class FormRenderProcessor {
  private val form: Node
  private val html: Node?
  val renderConfig: IXFormRenderConfig

  /** Whether the Guardian container stylesheet was already emitted for this render. */
  private var guardStyleInserted = false

  private val log = LoggerFactory.getLogger(FormRenderProcessor::class.java)

  /**
   * Constructs a new instance with a certain renderConfig, `<html>` and `<form>` element. Used
   * internally by other constructors, and by tests. Prefer other constructors for normal usage.
   *
   * @param renderConfig The render configuration of the form.
   * @param html The `<html>` element of the form, or `null` if only the form is rendered.
   * @param form The `<form>` element of the form.
   */
  internal constructor(renderConfig: IXFormRenderConfig, html: Node?, form: Node) {
    this.renderConfig = renderConfig
    this.html = html
    this.form = form
  }

  /**
   * Constructs a new instance from the `onAfterRender` parameters of a [IPluginFormRenderCallback].
   */
  internal constructor(
      params: IPluginFormRenderCallbackOnAfterRenderFormParams
  ) : this(params.formRenderConfig, params.html, params.form)

  /**
   * Inserts an additional JavaScript resource into the form, which is provided by the
   * [CodbiFormResourcesPlugin]. Either inserts an external `<script src="...">` or an inline
   * `<script>...</script>` element, depending on the [form configuration][IXFormRenderConfig].
   *
   * @param id The ID of the element to insert. Used to set the name and ID attributes of the
   *   inserted DOM element.
   * @param filePath The path to the resource, must be one of the keys as returned by the
   *   [CodbiFormResourcesPlugin.getResources].
   */
  fun insertFormResourcePluginScript(
      id: String,
      filePath: String,
      isModule: Boolean = true,
      prepend: Boolean = false
  ) {
    // The lookup key may be the BARE element id (e.g. `Appointments.js`), while the descriptor is
    // served under its folder-prefixed fileName (`Configurations/Appointments.js`). The URL must
    // use
    // the descriptor's own fileName, otherwise the resource servlet cannot resolve it.
    val servedName = CodbiFormResourcesPlugin.formResources[filePath]?.fileName ?: filePath
    val node =
        if (renderConfig.isForceInline) {
          createScriptInline(id, readFormResourcePluginContent(filePath))
        } else {
          createScriptExternal(id, createFormResourcesPluginUrl(servedName) + cacheBust(filePath), isModule)
        }
    if (prepend) {
      prependChild(form, node)
    } else {
      appendChild(form, node)
    }
  }

  /**
   * Inserts an inline script that directly calls [window.codbi.nncHandler] to load code from the
   * database, bypassing the file-based resource path (avoiding 404 errors for DB-stored code).
   *
   * @param id The ID of the script element.
   * @param elementName The name of the standard/functionality/EP to load.
   */
  fun insertNncHandlerScript(id: String, elementName: String) {
    val script = createScriptInline(id, "window.codbi.nncHandler('$elementName');")
    appendChild(form, script)
  }

  /**
   * Escapes a value into a single-quoted JavaScript string literal (used for the injected honeypot
   * report URL and form key). `</` is escaped as well so a value can never terminate the script tag.
   */
  private fun jsLiteral(value: String): String {
    val escaped =
        value
            .replace("\\", "\\\\")
            .replace("'", "\\'")
            .replace("\r", "")
            .replace("\n", "\\n")
            .replace("</", "<\\/")
    return "'$escaped'"
  }

  /**
   * Injects an inline script that replaces `window.codbiSettings.LDAP` with a tenant's effective
   * LDAP URLs. The base `LDAPSettings.js` (served by [CodbiFormResourcesPlugin]) carries the
   * system/plugin values; this script runs later in the same document and overrides them, so a
   * mandant that configured its own LDAP URLs on **CodBi → Verzeichnisse → LDAP** resolves them
   * without any other tenant seeing them.
   */
  fun insertLdapOverrideScript(url: String?, urlBackend: String?) {
    if (url.isNullOrBlank() && urlBackend.isNullOrBlank()) return
    val code =
        StringBuilder(
            "window.codbiSettings = window.codbiSettings || {};" +
                " window.codbiSettings.LDAP = window.codbiSettings.LDAP || {};")
    if (!url.isNullOrBlank()) {
      code.append(" window.codbiSettings.LDAP.URL = ").append(jsLiteral(url)).append(";")
    }
    if (!urlBackend.isNullOrBlank()) {
      code.append(" window.codbiSettings.LDAP.URL_BACKEND = ")
          .append(jsLiteral(urlBackend))
          .append(";")
    }
    appendChild(form, createScriptInline("codbi-ldap-override", code.toString()))
  }

  /**
   * Inserts an inline script that removes the Mirror widget's persisted "registration" copies from
   * the published form.
   *
   * The Mirror renders the referenced source element LIVE, so those persisted copies must not be
   * part of the page at all: their markup is a DUPLICATE item tree (item wrapper, label, error
   * container), and the `codbi-mirror-copy` class that marks the fields themselves does not cover
   * those wrappers. `XMirror.renderItem` therefore nests the copies into a HIDDEN host, which this
   * script removes from the DOM (and keeps removed, should the form be re-rendered on the client).
   * Copies written by older plugin versions have no host yet — those are hidden by class instead.
   * Removing/ hiding with an inline script is more reliable than widget CSS, which is not
   * guaranteed to be included on the published form.
   */
  fun insertHideMirrorCopiesScript(id: String = "codbi-mirror-hide-copies") {
    val code =
        "(function(){var H='.$MIRROR_COPIES_CSS_CLASS';var f=function(){" +
            "var h=document.querySelectorAll(H);" +
            "for(var i=0;i<h.length;i++){if(h[i].parentNode){h[i].parentNode.removeChild(h[i]);}}" +
            "var n=document.querySelectorAll('.codbi-mirror-copy');" +
            "for(var j=0;j<n.length;j++){n[j].style.display='none';}};" +
            "if(document.readyState!=='loading'){f();}" +
            "else{document.addEventListener('DOMContentLoaded',f);}" +
            "try{new MutationObserver(f).observe(document.documentElement," +
            "{childList:true,subtree:true});}catch(e){}})();"
    appendChild(form, createScriptInline(id, code))
  }

  /**
   * Inserts an inline script that merges the **mirrored elements' validation models** into
   * FORMCYCLE's form model.
   *
   * `XMirror.renderItem` renders the referenced source element OUTSIDE the target form's item loop,
   * so FORMCYCLE never registers its element conditions (`hiddenif`, `readonlyif`, `requiredif`,
   * `equals`, groups, …) in `XM_FORM_MODEL`. It therefore emits the model of the mirrored subtree —
   * with every element id namespaced to the id used in the mirrored markup — as inert
   * `script.codbi-mirror-model` JSON blobs (see `XMirror.conditionModelBlob`).
   *
   * This script is appended at the END of the form, i.e. after the page assigned `XM_FORM_MODEL`
   * and before `$(document).ready` lets FORMCYCLE's form runtime initialize, so the conditions are
   * known when the runtime binds them. The merge is idempotent (ids are only ever added).
   */
  fun insertMirrorConditionModelScript(id: String = "codbi-mirror-model-merge") {
    val code =
        "(function(){var SEL='.$MIRROR_CONDITION_MODEL_CSS_CLASS';" +
            "function union(a,b){a=a||[];for(var i=0;i<b.length;i++){if(a.indexOf(b[i])<0){a.push(b[i]);}}return a;}" +
            "function merge(){var M=window.XM_FORM_MODEL;if(!M||!M.validation){return false;}" +
            "var V=M.validation,F=V.fields||(V.fields={}),R=V.revids||(V.revids={});" +
            "var b=document.querySelectorAll(SEL);" +
            "for(var i=0;i<b.length;i++){var d=null;" +
            "try{d=JSON.parse(b[i].textContent||b[i].innerHTML||'{}');}catch(e){continue;}" +
            "if(!d||typeof d!=='object'){continue;}" +
            // Tolerate both shapes: the blob normally carries `{fields, revids}` directly; a nested
            // `{validation:{fields, revids}}` (older/foreign producers) is unwrapped as well.
            "d=d.validation||d;" +
            "var k,p,df,o,f=d.fields||{};" +
            "for(k in f){if(!Object.prototype.hasOwnProperty.call(f,k)){continue;}" +
            "df=F[k]||(F[k]={});o=f[k]||{};" +
            "for(p in o){if(Object.prototype.hasOwnProperty.call(o,p)){df[p]=o[p];}}}" +
            "var r=d.revids||{},c,bk,tb,tg,id;" +
            "for(c in r){if(!Object.prototype.hasOwnProperty.call(r,c)){continue;}" +
            "bk=r[c];if(!bk){continue;}" +
            "if(c==='formula'){tg=R.formula||(R.formula={});" +
            "for(p in bk){if(!Object.prototype.hasOwnProperty.call(bk,p)){continue;}" +
            "tg[p]=union(tg[p]||[],bk[p]||[]);}}" +
            "else{tb=R[c]||(R[c]={});" +
            "for(id in bk){if(!Object.prototype.hasOwnProperty.call(bk,id)){continue;}" +
            "tb[id]=union(tb[id]||[],bk[id]||[]);}}}}" +
            "return true;}" +
            "if(!merge()){document.addEventListener('DOMContentLoaded',merge);}})();"
    insertInlineScript(id, code)
  }

  /**
   * Injects the guardian (anti-bot) client widget into the rendered form.
   *
   * This is the client half of the anti-bot protection: it injects a generic challenge container
   * (`data-cb-guard="true"` + the vendor-neutral `data-*` attributes carrying the resolved [GuardianCredentials]), the
   * version-appropriate **black-box** challenge SDK, and `cbGuardInit.js` (which blocks the submit
   * button until a proof token is produced and copies that token into the form field the SDK
   * populates).
   *
   * The SDK URLs are pinned to fixed known-good versions. CodBi treats the SDK strictly as a black
   * box: no CodBi code depends on its internal API beyond the standard injected element.
   * `cbGuardInit.js` is loaded via [insertFormResourcePluginScript] (no module, matching a classic
   * browser script) so it runs after the surrounding HTML and after the SDK.
   *
   * @param credentials The resolved deployment credentials. Only called when
   *   [GuardianCredentials.isConfigured] is true - see [GuardianClientSupport].
   * @param lazy When true the container is marked `data-guard-lazy="1"`: `cbGuardInit.js` then defers
   *   creating (and therefore solving) the challenge until the first submit attempt, so page views
   *   that never submit consume no challenge quota. Set only when the honeypot module is active on the
   *   form (see [GuardianClientSupport.apply]).
   */
  fun insertGuardianWidget(
      credentials: GuardianCredentials,
      lazy: Boolean = false,
      configUrl: String = "",
      captchaHitReportUrl: String = "",
      projectId: Long? = null,
      formKey: String = "",
  ) {
    // The container's chrome, corner pinning and entrance animation ship WITH the widget
    // (`guardian-widget.css`), NOT with the code library. `codbi.css` is only injected when the
    // form's CodBi switch is ON (see FormRenderCallback.processCodeLib), while the Guardian is
    // deliberately independent of it - without this stylesheet the container stayed unstyled in
    // the normal document flow and the widget looked "missing" on forms with CodBi switched off.
    if (!guardStyleInserted) {
      guardStyleInserted = true
      runCatching { insertFormResourcePluginStyle("codbi-guard-style", "guardian-widget.css") }
          .onFailure { log.warn("[Guardian] could not inject guardian-widget.css: {}", it.message) }
    }
    val container = Div()
    attr(container, "data-cb-guard", "true")
    // Lazy mode: the client bootstrap defers the challenge solve until the form is actually submitted.
    if (lazy) {
      attr(container, "data-guard-lazy", "1")
    }
    // Remote-config mode: this server could not resolve the settings (frontend without DB access), so
    // the browser fetches the public widget configuration from the plugin servlet, which runs where
    // the database lives. The sitekey below stays empty until that answer arrives.
    if (configUrl.isNotBlank()) {
      attr(container, "data-guard-config", configUrl)
    }
    // Client-side block reporting (identical in spirit to the honeypot bridge's report beacon): each
    // time the submit gate intercepts a submission (`preventDefault`), the browser posts a lightweight
    // hit to [GuardianCaptchaHitServletAction] so the captcha dashboard counter and the captcha alert
    // mail can react to waves of browser-side blocks that never reach the server-side `check()`.
    if (captchaHitReportUrl.isNotBlank()) {
      attr(container, "data-guard-chreport", captchaHitReportUrl)
    }
    if (projectId != null && projectId > 0L) {
      attr(container, "data-guard-project", projectId.toString())
    }
    if (formKey.isNotBlank()) {
      attr(container, "data-guard-form", formKey)
    }
    // NOTE: deliberately NO redirect-on-render here. A session marker used to be emitted as
    // `data-guard-error-page`, which made the NEXT page load of the form jump to an error page even
    // though the visitor had done nothing (a stale marker from an earlier attempt). A blocked
    // submission is now simply cancelled by the form-level validation.
    attr(container, "data-sitekey", credentials.siteKey)
    attr(container, "data-version", credentials.version.wireValue)
    attr(container, "data-region", credentials.endpoint.wireValue)
    attr(container, "data-guard-corner", credentials.corner.wireValue)
    // The resolved (form-override-wins) widget-presentation values. They travel in the CodBi CSS
    // dialect the shared CSS editor produces (a leading `^` escapes the CSV-splitter; `<`/`>`/`§`
    // stand for `{`/`}`/`,`), so they are emitted VERBATIM - `cbGuardInit.js` decodes the dialect
    // before injecting the real stylesheet.
    attr(container, "data-guard-css", credentials.widgetCss)
    attr(container, "data-guard-animation", credentials.widgetAnimation)
    attr(container, "data-guard-dark-css", credentials.widgetDarkCss)
    attr(container, "data-guard-dark-animation", credentials.widgetDarkAnimation)
    appendChild(form, container)

    // The challenge SDK ("black-box") is loaded from the deployment-configured CDN sources
    // (Guardian_SdkUrlV2 / _V1Module / _V1Legacy, each with an optional Guardian_SdkSri* hash). The
    // URLs and SRI digests are pinned jsDelivr defaults out of the box (see
    // [GuardianSdkSource.DEFAULT_*]); an administrator can pin a newer release without a CodBi
    // update. Each script carries `integrity` (when a hash is configured) + `crossorigin="anonymous"`
    // so the browser verifies the bytes before executing them. V2 is a single classic script; V1
    // needs the module/nomodule pair (modern browsers take the module build, legacy take the nomodule
    // fallback).
    when (credentials.version) {
      GuardianVersion.V2 ->
          appendChild(
              form,
              createScriptExternal(
                  "codbi-guard-sdk",
                  credentials.sdkV2.url,
                  isModule = false,
                  integrity = credentials.sdkV2.hash))
      GuardianVersion.V1 -> {
        appendChild(
            form,
            createScriptExternal(
                "codbi-guard-sdk-module",
                credentials.sdkV1Module.url,
                isModule = true,
                integrity = credentials.sdkV1Module.hash))
        val noModule = Script(null)
        attr(noModule, "id", "codbi-guard-sdk-nomodule")
        attr(noModule, "name", "codbi-guard-sdk-nomodule")
        attr(noModule, "src", credentials.sdkV1Legacy.url)
        attr(noModule, "nomodule", "")
        if (credentials.sdkV1Legacy.hash.isNotBlank()) {
          attr(noModule, "integrity", credentials.sdkV1Legacy.hash)
        }
        attr(noModule, "crossorigin", "anonymous")
        appendChild(form, noModule)
      }
    }

    insertFormResourcePluginScript("codbi-guard-init", "cbGuardInit.js", isModule = false)
  }

  /**
   * Injects the honeypot decoy fields into the rendered form.
   *
   * The decoys are ordinary text inputs inside an off-screen wrapper, deliberately **not**
   * `type="hidden"`, `display:none` or `visibility:hidden`: naive bots skip anything that is hidden,
   * and the whole point is that a filler *does* find them. Being positioned outside the viewport
   * (`left:-10000px`, 1x1 px, clipped) keeps them technically visible/fillable while a human never
   * sees them, which is the accepted honeypot pattern.
   *
   * Accessibility/hardening: the wrapper is `aria-hidden` and `inert` (no tab stop, no pointer
   * events, not exposed to assistive technology), every input additionally carries
   * `tabindex="-1"` and `aria-hidden="true"`, and `autocomplete="new-password"` plus the
   * `data-lpignore` / `data-1p-ignore` / `data-form-type="other"` markers stop browser and password
   * manager autofill from filling a decoy (which would block a real visitor). `autocomplete="off"`
   * is ignored by Chrome/Firefox heuristics and is therefore not used.
   *
   * They are not FORMCYCLE form elements, so they carry no label, never appear in the submission
   * data built by the XForm renderer and never reach the workflow;
   * [com.github.xima_formcycle_entwicklerkreis.fc.plugin.codbi.logic.guard.GuardianFormValidation]
   * only inspects the raw posted request parameters.
   */
  fun insertHoneypotFields(
      count: Int = GuardianFormValidation.DEFAULT_HONEYPOT_FIELDS,
      reportUrl: String = "",
      projectId: Long? = null,
      formKey: String = "",
  ) {
    val fieldCount = count.coerceIn(1, GuardianSettings.MAX_HONEYPOT_FIELDS)
    // Random names per render instead of `codbi-hp-1..N`: a bot cannot hard-code a prefix and skip
    // the trap. The signed manifest below is what lets the server recognise the names again.
    val decoyNames = HoneypotDecoys.generateNames(fieldCount)
    val manifestName = HoneypotDecoys.manifestFieldName()
    val manifestValue = HoneypotDecoys.manifestFor(decoyNames)
    // No class and no id on the wrapper: after the decoy names became random, a stable local name
    // such as `codbi-hp` was the only remaining string a bot vendor could hard-code. The bridge does
    // not need it either — it addresses the fields by the generated names it embeds. (Structural
    // detection by position/size/aria stays possible by design; that is what makes the trap catch
    // fillers without hurting humans.)
    val wrapper = Div()
    // `aria-hidden` + `inert`: never announced, never tabbable, no pointer events — but the fields
    // stay in the DOM (and fillable), which is exactly what the trap needs.
    attr(wrapper, "aria-hidden", "true")
    attr(wrapper, "inert", "inert")
    attr(wrapper, "role", "presentation")
    attr(
        wrapper,
        "style",
        "position:absolute;left:-10000px;top:auto;width:1px;height:1px;overflow:hidden;")
    for (field in decoyNames) {
      val input = Input()
      attr(input, "type", "text")
      attr(input, "name", field)
      attr(input, "id", field)
      attr(input, "tabindex", "-1")
      attr(input, "aria-hidden", "true")
      // Only `new-password` reliably disables autofill (`off` is ignored by Chrome/Firefox
      // heuristics); the data-* markers cover the common password managers, so a human's autofill
      // can never fill a decoy and trigger a false block.
      attr(input, "autocomplete", "new-password")
      attr(input, "autocapitalize", "off")
      attr(input, "autocorrect", "off")
      attr(input, "spellcheck", "false")
      attr(input, "data-lpignore", "true")
      attr(input, "data-1p-ignore", "true")
      attr(input, "data-form-type", "other")
      attr(input, "value", "")
      appendChild(wrapper, input)
    }
    // Signed list of the generated names. Unlike the decoys this field is genuinely hidden: it is not
    // a trap but the only way the server can attribute a randomised name after the submission. Its
    // own name is random too, so there is nothing to pattern-match (the server finds it by validating
    // the value). A bot cannot forge it to have genuine fields treated as decoys.
    val manifest = Input()
    attr(manifest, "type", "hidden")
    attr(manifest, "name", manifestName)
    attr(manifest, "id", manifestName)
    attr(manifest, "autocomplete", "off")
    attr(manifest, "value", manifestValue)
    appendChild(wrapper, manifest)
    appendChild(form, wrapper)
    insertHoneypotSubmitBridge(reportUrl, projectId, formKey, decoyNames, manifestName, manifestValue)
  }

  /**
   * Client-side half of the honeypot, injected together with the decoys.
   *
   * The decoys are plain `<input>`s that are **not** FORMCYCLE form elements. The XForm renderer
   * serialises the submission from its own element model, so those inputs may never reach the
   * server — the server-side check in
   * [com.github.xima_formcycle_entwicklerkreis.fc.plugin.codbi.logic.guard.GuardianFormValidation]
   * alone is not sufficient. This bridge therefore does two things:
   *
   * 1. **Blocks the submission in the browser** as soon as a decoy carries a value. Both the `submit`
   *    event and submit-button clicks are intercepted in the *capture* phase, so the guard runs before
   *    FORMCYCLE's own handlers (which are attached to the form/button and would otherwise already
   *    have started the request).
   * 2. **Appends the filled decoys (and the signed manifest naming them) to outgoing payloads**
   *    (`FormData` / `URLSearchParams` via `append`, urlencoded strings via `&name=value`; JSON, Blob
   *    and `null` bodies stay untouched) so a submission that happens anyway still carries the
   *    evidence the server-side check needs.
   *
   * The decoy names are random per render ([HoneypotDecoys]), so they are embedded as a literal list
   * here rather than looked up through a name prefix.
   *
   * Nothing happens while all decoys are empty, so a human visitor sees no difference at all. A bot
   * that posts without JavaScript still sends the inputs natively, which the server reads directly.
   */
  private fun insertHoneypotSubmitBridge(
      reportUrl: String,
      projectId: Long?,
      formKey: String,
      decoyNames: List<String>,
      manifestName: String,
      manifestValue: String,
  ) {
    val code =
        "(function(){" +
            // Comma-separated on purpose: a comma can never occur inside a generated name.
            "var N='" +
            decoyNames.joinToString(",") +
            "'.split(',');" +
            // Field name and value of the signed manifest, appended next to the decoys.
            "var MN=" +
            jsLiteral(manifestName) +
            ";var MV=" +
            jsLiteral(manifestValue) +
            ";" +
            // Server endpoint that records a CLIENT-side block in the audit trail (dashboard).
            "var REPORT=" +
            jsLiteral(reportUrl) +
            ";var PID='project-" +
            (projectId ?: 0L) +
            "';var FK=" +
            jsLiteral(formKey) +
            ";var reported=false,active=false,activeTimer=null;" +
            // A genuine form submission is in progress only until the timer fires. The decoys (and
            // their signed manifest) must ride along on THAT submission's payload and on nothing else:
            // appending them to every XHR/fetch body corrupted a deeper workflow stage's request on the
            // master server (rejected -> Fehler Abschlussseite) while the server-side check still saw an
            // empty `filled` set because those requests never run the honeypot check.
            "function begin(){active=true;if(activeTimer){window.clearTimeout(activeTimer);}activeTimer=window.setTimeout(function(){active=false;},1500);}" +
            "function el(n){var a=document.getElementsByName(n);return a.length?a[0]:null;}" +
            "function filled(){var o=[];for(var i=0;i<N.length;i++){var e=el(N[i]);if(e&&e.value){o.push([N[i],e.value]);}}return o;}" +
            // Reports the block once per page view so client-side blocks show up in the dashboard.
            "function report(){if(reported||!REPORT){return;}reported=true;try{" +
            "var body='action=hit&project='+encodeURIComponent(PID)+'&form='+encodeURIComponent(FK)" +
            "+'&fields='+filled().length;" +
            "if(navigator.sendBeacon){navigator.sendBeacon(REPORT,new Blob([body]," +
            "{type:'application/x-www-form-urlencoded'}));return;}" +
            "var x=new XMLHttpRequest();x.open('POST',REPORT,true);" +
            "x.setRequestHeader('Content-Type','application/x-www-form-urlencoded');x.send(body);}catch(e){}}" +
            // 1) Block the submission in the browser while a decoy is filled.
            "function block(e){if(filled().length){try{e.preventDefault();}catch(x){}" +
            "try{e.stopImmediatePropagation();}catch(x){}try{e.stopPropagation();}catch(x){}report();}}" +
            // Only a real submit (form submit event, or a submit-button click) opens the injection window.
            "document.addEventListener('submit',function(e){begin();block(e);},true);" +
            "document.addEventListener('click',function(e){var t=e.target;" +
            "while(t&&t!==document){var g=(t.tagName||'').toLowerCase();" +
            "if(g==='button'||g==='input'){var y=(t.getAttribute('type')||'').toLowerCase();" +
            "if(y==='submit'||(g==='button'&&!y)){begin();block(e);}break;}t=t.parentNode;}},true);" +
            // 2) Attach the decoys and their manifest to the request that a genuine submit then sends.
            "function add(body){var v=filled();if(!v.length||!active){return body;}try{" +
            "if(typeof FormData!=='undefined'&&body instanceof FormData){for(var a=0;a<v.length;a++){body.append(v[a][0],v[a][1]);}body.append(MN,MV);return body;}" +
            "if(typeof URLSearchParams!=='undefined'&&body instanceof URLSearchParams){for(var b=0;b<v.length;b++){body.append(v[b][0],v[b][1]);}body.append(MN,MV);return body;}" +
            "if(typeof body==='string'&&body.charAt(0)!=='{'){var x='';for(var c=0;c<v.length;c++){x+='&'+encodeURIComponent(v[c][0])+'='+encodeURIComponent(v[c][1]);}return body+x+'&'+encodeURIComponent(MN)+'='+encodeURIComponent(MV);}" +
            "}catch(e){}return body;}" +
            "try{var p=window.XMLHttpRequest&&window.XMLHttpRequest.prototype;" +
            "if(p&&p.send&&!p.__codbiHp){var s=p.send;p.send=function(b){return s.call(this,add(b));};p.__codbiHp=true;}}catch(e){}" +
            "try{if(typeof window.fetch==='function'&&!window.__codbiHpFetch){var f=window.fetch;" +
            "window.fetch=function(i,init){try{if(init&&init.body){var c={};for(var k in init){c[k]=init[k];}c.body=add(init.body);init=c;}}catch(e){}" +
            "return f.call(window,i,init);};window.__codbiHpFetch=true;}}catch(e){}" +
            "})();"
    // Random id as well: a fixed `codbi-hp-bridge` id was one of the last strings a bot could match to
    // locate the trap. Nothing references this id.
    appendChild(form, createScriptInline(HoneypotDecoys.randomIdentifier(), code))
  }

  /**
   * Serialises the rendered `<form>` markup.
   *
   * Used to find out which elements the form ACTUALLY contains — in particular which
   * standard-configuration CSS classes are in use (see [FormRenderCallback]) — because those are
   * rendered onto the widgets and are not part of the persisted item attributes.
   *
   * @return The form's HTML markup, or an empty string when it cannot be serialised (a render must
   *   never fail because of this inspection).
   */
  fun renderedFormMarkup(): String =
      try {
        form.write()
      } catch (x: Exception) {
        ""
      }

  /** Inserts a child node before all existing children of the given parent. */
  private fun prependChild(parent: Node, child: Node) {
    (parent as FertileNode).children.add(0, child)
    child.setParent(parent)
  }

  /**
   * Inserts an additional CSS resource into the form, which is provided by the
   * [CodbiFormResourcesPlugin]. Either inserts an external `<link rel="stylesheet" href="...">` or
   * an inline `<style>...</style>` element, depending on the
   * [form configuration][IXFormRenderConfig].
   *
   * @param id The ID of the element to insert. Used to set the name and ID attributes of the
   *   inserted DOM element.
   * @param filePath The path to the resource, must be one of the keys as returned by
   *   [CodbiFormResourcesPlugin.getResources].
   */
  fun insertFormResourcePluginStyle(id: String, filePath: String) {
    val target = resolveStyleInsertionTarget()
    // See insertFormResourcePluginScript: serve the descriptor's folder-prefixed fileName.
    val servedName = CodbiFormResourcesPlugin.formResources[filePath]?.fileName ?: filePath
    if (renderConfig.isForceInline) {
      val content = readFormResourcePluginContent(filePath)
      appendChild(target, createStyle(id, content))
    } else {
      val url = createFormResourcesPluginUrl(servedName)
      appendChild(target, createStylesheetLink(id, url))
    }
  }

  /**
   * Resolves the DOM node where we should append a `<link rel="stylesheet">` or `<style>` tag. When
   * the form is rendered normally, this returns the `<head>` element. In case only the form without
   * the surrounding html is rendered, returns the `<form>` element.
   */
  private fun resolveStyleInsertionTarget(): Node {
    return if (renderConfig.isFormOnly) form else byTagName(html, "head")
  }

  /**
   * Inserts an inline script into the form.
   *
   * @param id See [createScriptInline].
   * @param content See [createScriptInline].
   */
  fun insertInlineScript(id: String, content: String) {
    appendChild(form, createScriptInline(id, content))
  }

  /**
   * Creates an inline script element with the given content and ID.
   *
   * ```html
   * <script id="ID" name="ID">content</script>
   * ```
   *
   * @param id The value for the ID and name attributes of the script element.
   * @param content The content of the script element.
   * @return The newly created script element.
   */
  private fun createScriptInline(id: String, content: String): Node {
    val style = newInlineScript(content, id)

    attr(style, "id", id)

    return style
  }

  /**
   * Creates an external script element of type module with the given URL and ID.
   *
   * ```html
   * <script id="id" name="id" src="url" type = "module"></script>
   * ```
   *
   * @param id The value for the ID and name attributes of the script element.
   * @param url The URL pointing to the JavaScript file.
   * @param integrity An optional SRI digest (`sha384-…`) emitted as an `integrity` attribute. When
   *   non-blank the script is loaded with `crossorigin="anonymous"` (a requirement of SRI); when
   *   blank `integrity` is omitted but `crossorigin="anonymous"` is still set so the attribute stays
   *   consistent regardless of configuration.
   * @return The newly created script element.
   */
  private fun createScriptExternal(
      id: String,
      url: String,
      isModule: Boolean = true,
      integrity: String = "",
  ): Node {
    val script = Script(null)
    attr(script, "id", id)
    attr(script, "name", id)
    attr(script, "src", url)
    if (isModule) {
      attr(script, "type", "module")
    }
    if (integrity.isNotBlank()) {
      attr(script, "integrity", integrity)
    }
    attr(script, "crossorigin", "anonymous")
    // Null-safe on purpose: `window.codbi` is only defined by `codbi.js`, which is NOT injected
    // when the form's CodBi switch is OFF. An unconditional call made the onerror handler itself
    // throw for the Guardian SDK script (the one external CodBi script that also loads on
    // CodBi-disabled forms), so a blocked/failed CDN load produced a second, unrelated error
    // instead of the intended DB-based fallback.
    attr(
        script,
        "onerror",
        "if(window.codbi&&window.codbi.nncHandler){" +
            "window.codbi.nncHandler('${url.substring(url.lastIndexOf('/')+1).replace(".js","")}');" +
            "}")

    return script
  }

  /**
   * Creates a style element with the given CSS content and with the given ID.
   *
   * ```html
   * <style id="id" name="id">content</style>
   * ```
   *
   * @param id The value for the ID and name attributes of the style element.
   * @param content The CSS content of the style element.
   * @return The newly created style element.
   */
  private fun createStyle(id: String, content: String): Node {
    val style = newInlineStyle(content, id)
    attr(style, "id", id)
    return style
  }

  /**
   * Creates a link element referencing a CSS stylesheet, with the given ID.
   *
   * ```html
   * <link id="ID" name="ID" rel="stylesheet" href="URL">
   * ```
   *
   * @param id The value for the ID and name attributes of the link element.
   * @param url The URL pointing to the CSS file.
   * @return The newly created link element.
   */
  private fun createStylesheetLink(id: String, url: String): Node {
    val link = Link()
    attr(link, "id", id)
    attr(link, "name", id)
    attr(link, "href", url)
    attr(link, "rel", "stylesheet")
    return link
  }

  /**
   * Reads the content of a resource provided by the [CodbiFormResourcesPlugin].
   *
   * @param filePath The path to the resource, must be one of the keys as returned by
   *   [CodbiFormResourcesPlugin.getResources].
   * @return The contents of the resource.
   */
  private fun readFormResourcePluginContent(filePath: String): String {
    val resource = CodbiFormResourcesPlugin.formResources[filePath]?.resource ?: return ""
    return resource.open().use { String(it.readAllBytes(), resource.charset) }
  }

  /**
   * Cache-busting query for resources that change between plugin builds.
   *
   * The plugin resource servlet is cached aggressively by the browser; without a version marker a
   * deployed fix (e.g. the guardian submit gate) can keep serving the previous script from the local
   * cache and appear to do nothing. Bump [GUARDIAN_SCRIPT_VERSION] whenever that script changes.
   */
  private fun cacheBust(filePath: String): String =
      if (filePath.contains("cbGuardInit")) "?v=$GUARDIAN_SCRIPT_VERSION" else ""

  /**
   * Creates the URL for a resource provided by the [CodbiFormResourcesPlugin].
   *
   * @param filePath The path to the resource, must be one of the keys as returned by
   *   [CodbiFormResourcesPlugin.getResources].
   * @return The URL to the resource.
   */
  private fun createFormResourcesPluginUrl(filePath: String): String {
    // Pass each path segment through the URL encoder, e.g. foo%bar/baz => foo%25bar/baz
    val encodedPath =
        splitPreserveAllTokens(filePath, '/').joinToString("/") { encodePathSegment(it) }
    return joinPath(
        '/',
        renderConfig.baseIncludeUrl,
        "ressource",
        renderConfig.clientId,
        renderConfig.projektID,
        "plugin/form-resources",
        encodePathSegment(PLUGIN_KEY),
        encodePathSegment(PLUGIN_FORM_RESOURCES_ID),
        encodedPath)
  }
}
