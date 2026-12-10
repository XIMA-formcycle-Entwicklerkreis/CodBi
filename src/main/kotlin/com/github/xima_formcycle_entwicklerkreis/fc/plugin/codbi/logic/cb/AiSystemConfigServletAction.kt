package com.github.xima_formcycle_entwicklerkreis.fc.plugin.codbi.logic.cb

import com.github.xima_formcycle_entwicklerkreis.fc.plugin.codbi.localize
import de.xima.fc.interfaces.plugin.param.servlet.IPluginServletActionParams
import de.xima.fc.interfaces.plugin.retval.servlet.IPluginServletActionRetVal
import de.xima.fc.mdl.fdv.EResponseType
import de.xima.fc.mdl.response.ServletResponse
import de.xima.fc.plugin.interfaces.servlet.IPluginServletAction
import de.xima.fc.plugin.models.retval.servlet.PluginServletActionRetVal
import java.nio.charset.StandardCharsets
import java.util.Locale

/**
 * Serves the **CodBi → AI → System** configuration form in the mandant's backend navigation.
 *
 * The menu leaf opens the protected portal page `protected/ai-system-config.xhtml`, which renders
 * inside the backend frame and embeds this servlet in an iframe (`embed=1`). The servlet therefore
 * renders two variants: a full standalone page (direct/bookmarked access) and a chromeless variant
 * for the frame.
 *
 * The page maps the **`external`** keyword of the deployment `Active_AI` plugin property onto a
 * per-mandant switch ([CodbiAiSystemSettings.externalEnabled], default ON) persisted through
 * [AiSystemSettingsStore]. Exactly like the Guardian pages, the deployment plugin property is never
 * rewritten — it survives only as the lowest-precedence fallback.
 *
 * **Logic for the switch:**
 * - When the local AI stack is **not** configured (no `AI_LLAMA_STD_ModelUrl` and no `llama_std`
 *   keyword in `Active_AI`), the switch is enabled and controls whether external AI should be used.
 * - When the local AI stack **is** configured ([AiSystemConfigProvider.localStackConfigured]), the
 *   `external` keyword (external-only mode) is unnecessary — the config page **disables the switch**
 *   and shows a hint explaining that turning it on is not necessary.
 *
 * Endpoints (all reachable as `plugin?name=CodBi_AiSystemConfig`):
 * - default / `GET` → renders the HTML form, prefilled from the stored row;
 * - `action=save` (`POST`) → upserts the row for the resolved mandant, then redirects back (PRG).
 *
 * @since 1.2.0
 */
class AiSystemConfigServletAction : IPluginServletAction {

  override fun getName(): String = SERVLET_ACTION_NAME

  override fun execute(params: IPluginServletActionParams): IPluginServletActionRetVal {
    val locale = runCatching { params.locale }.getOrNull() ?: Locale.ENGLISH
    val action = params.requestParameters["action"]?.firstOrNull()?.trim()?.lowercase().orEmpty()
    val embedded = isEmbedded(params)
    return try {
      when (action) {
        "",
        "show" -> renderPage(params, locale, saved = action == "", embedded = embedded)
        "save" -> {
          save(params)
          redirectPage(params, embedded)
        }
        else -> htmlResponse(
            "<!doctype html><html lang=\"en\"><head><meta charset=\"utf-8\">" +
                "<title>Unknown action</title></head><body><h1>Unknown action '$action'</h1>" +
                "</body></html>")
      }
    } catch (x: Exception) {
      htmlResponse(
          "<!doctype html><html><head><meta charset=\"utf-8\"><title>" +
              escapeHtml(localize("codbi.ai.error.title", locale)) +
              "</title></head><body><h1>" +
              escapeHtml(localize("codbi.ai.error.title", locale)) +
              "</h1><p>" + escapeHtml(x.message ?: x.javaClass.simpleName) + "</p></body></html>")
    }
  }

  /** Creates-or-updates the settings row for the resolved mandant. */
  private fun save(params: IPluginServletActionParams) {
    val mandantId = resolveMandantId(params)
    val row = AiSystemSettingsStore.find(mandantId) ?: CodbiAiSystemSettings(mandantId = mandantId)
    val requestParams = params.requestParameters
    fun param(name: String): String? = requestParams[name]?.firstOrNull()
    fun blankToNull(value: String?): String? = value?.trim()?.takeIf { it.isNotEmpty() }
    fun intOrNull(value: String?): Int? = value?.trim()?.toIntOrNull()

    // The hidden `aiSystemSection` marker is what distinguishes "switched off" from "this page did
    // not render the control" (mirrors the Guardian checkbox semantics). When the local AI stack is
    // configured the switch is disabled on the page, so it never posts — the existing value is kept.
    val sectionPosted =
        requestParams.containsKey("aiSystemSection") ||
            requestParams.containsKey("externalEnabled")
    if (sectionPosted && !AiSystemConfigProvider.localStackConfigured) {
      row.externalEnabled = param("externalEnabled") == "on"
    }

    // Mail Bridge section (always rendered, so always posted).
    row.mailEnabled = param("mailEnabled") == "on"
    row.mailAllowedRecipients = blankToNull(param("mailAllowedRecipients"))
    row.mailMaxPerHour = intOrNull(param("mailMaxPerHour"))
    row.mailMaxPerSession = intOrNull(param("mailMaxPerSession"))
    row.mailDisclaimer = blankToNull(param("mailDisclaimer"))

    // Brave Search section (system-wide defaults).
    row.braveSearchEnabled = param("braveSearchEnabled") == "on"
    // Max results is only assigned when the number field is actually posted (i.e. the section is
    // editable); otherwise a disabled/absent control would wipe the stored value.
    if (requestParams.containsKey("braveSearchMaxResults")) {
      row.braveSearchMaxResults = intOrNull(param("braveSearchMaxResults"))
    }
    // The filter flag is persisted whenever the form rendered the control (hidden sentinel), EXCEPT
    // it cannot override the plugin property when the plugin forces it on. An unchecked checkbox
    // submits as "off" (the sentinel disambiguates this from a control that was not present because
    // it is locked).
    if (requestParams.containsKey("braveSearchFilterPresent") &&
        !AiSystemConfigProvider.braveSearchPluginFilterEnabled()) {
      row.braveSearchFilterResults = param("braveSearchFilterResults") == "on"
    }
    // Secret API-key override (system-wide): a non-empty value overrides; it is only CLEARED when the
    // dedicated clear-checkbox is ticked and the field stays empty. It is never echoed in the form.
    val braveKeyInput = param("braveSearchApiKey")?.trim().orEmpty()
    if (braveKeyInput.isNotEmpty()) {
      row.braveSearchApiKey = braveKeyInput
    } else if (param("clearBraveSearchApiKey") == "on") {
      row.braveSearchApiKey = null
    }
    AiSystemSettingsStore.persist(row)
  }

  /**
   * Resolves the request's mandant id. `getPluginClient()` is often null on GET requests, so it is
   * additionally resolved by `getClientId()` and, as a last resort, via reflection from the benutzer
   * (same proven order as the Guardian pages).
   */
  private fun resolveMandantId(params: IPluginServletActionParams): Long {
    val direct = runCatching { params.pluginClient }.getOrNull()
    val directId =
        direct?.let { m ->
          runCatching { m.javaClass.getMethod("getId").invoke(m) as? Number }?.getOrNull()?.toLong()
        }
    if (directId != null && directId > 0L) {
      return directId
    }
    val clientId = runCatching { params.clientId }.getOrNull()
    if (clientId != null && clientId > 0L) {
      return clientId
    }
    val benutzerMandant = runCatching {
      val benutzer = params.benutzer
      val m = benutzer.javaClass.getMethod("getMandant").invoke(benutzer)
      m.javaClass.getMethod("getId").invoke(m) as? Number
    }.getOrNull()?.toLong()
    if (benutzerMandant != null && benutzerMandant > 0L) {
      return benutzerMandant
    }
    val paramsMandant = runCatching {
      params.javaClass.getMethod("getMandant")
          .let { it.invoke(params) }
          ?.let { m -> m.javaClass.getMethod("getId").invoke(m) as? Number }
    }.getOrNull()?.toLong()
    if (paramsMandant != null && paramsMandant > 0L) {
      return paramsMandant
    }
    return 0L
  }

  private fun renderPage(
      params: IPluginServletActionParams,
      locale: Locale,
      saved: Boolean,
      embedded: Boolean
  ): IPluginServletActionRetVal {
    val mandantId = resolveMandantId(params)
    val loaded = AiSystemSettingsStore.load(mandantId)
    val settings = loaded.settings
    val scopeKey = AiSystemSettingsStore.scopeKey(mandantId, loaded.inheritedFromSystem)
    val own = AiSystemSettingsStore.find(mandantId)
    val mail = AiSystemConfigProvider.mailConfigFor(mandantId)
    // When the mail bridge is disabled, its four fields are not editable (server-side initial state).
    val mailDisabledAttr = if (mail.enabled) "" else " disabled"

    // Brave Search effective values (system-wide section): on when a system/plugin key is present
    // (auto) or when explicitly turned on; the API key is never echoed. The enabled checkbox is
    // activatable only when a system/plugin key is configured.
    val braveEnabled = AiSystemConfigProvider.braveSearchSystemEnabledFor()
    val braveMaxResults = AiSystemConfigProvider.braveSearchMaxResultsFor(mandantId)
    val braveFilterResults = AiSystemConfigProvider.braveSearchSystemFilterResults()
    val braveFilterLocked = AiSystemConfigProvider.braveSearchPluginFilterEnabled()
    val braveSystemHasKey = !AiSystemConfigProvider.braveSearchSystemApiKey().isNullOrBlank()

    val contextPath = runCatching { params.contextPath }.getOrNull().orEmpty()
    val logoUrl =
        "$contextPath/plugin?name=Resource&Path=" +
            urlEncode("/com/github/xima_formcycle_entwicklerkreis/fc/plugin/codbi/Symbol_CodBi.svg")

    // When the local AI stack is configured, the external keyword (external-only mode) is not needed.
    val localStackConfigured = AiSystemConfigProvider.localStackConfigured
    val switchDisabled = localStackConfigured
    val disabledAttr = if (switchDisabled) " disabled" else ""
    val effectiveChecked =
        !switchDisabled && settings.externalEnabled
    val externalChecked = if (effectiveChecked) " checked" else ""

    val savedFlash = if (saved) {
      "<div class=\"codbi-config-flash\">${escapeHtml(localize("codbi.ai.saved", locale))}</div>\n"
    } else {
      ""
    }
    val configClass = if (embedded) "codbi-config codbi-config--embedded" else "codbi-config"

    // The hint shown when the local AI stack is configured: turning external on is unnecessary.
    val lockHint = if (localStackConfigured) {
      "<p class=\"hint anim-row\" style=\"--i:2\">" +
          escapeHtml(localize("codbi.ai.external.locked.hint", locale)) +
          "</p>"
    } else {
      "<p class=\"hint anim-row\" style=\"--i:2\">" +
          escapeHtml(localize("codbi.ai.external.hint", locale)) +
          "</p>"
    }

    val html = buildString {
      append("<!doctype html>")
      append("<html lang=\"").append(locale.language).append("\">")
      append("<head>")
      append("<meta charset=\"utf-8\">")
      append("<meta name=\"viewport\" content=\"width=device-width, initial-scale=1\">")
      append("<title>").append(escapeHtml(localize("codbi.ai.title", locale))).append("</title>")
      // Shared page styling: fade-in animations, brand row with the CodBi logo, config card. Mirrors
      // the Guardian config pages so the AI System page looks and behaves identically.
      append(STYLE)
      append("</head>")
      append("<body>")
      append("<div class=\"").append(configClass).append("\">")
      append("<div class=\"brand\">")
      append("<div class=\"brand-text\">")
      append("<span class=\"brand-title\">")
          .append(escapeHtml(localize("codbi.ai.brandTitle", locale)))
          .append("</span>")
      append("<p class=\"scope\">").append(escapeHtml(localize(scopeKey, locale))).append("</p>")
      append("</div>")
      append("<img src=\"").append(escapeHtml(logoUrl)).append("\" alt=\"CodBi\" title=\"CodBi\">")
      append("</div>")
      if (!embedded) {
        append("<h1>").append(escapeHtml(localize("codbi.ai.title", locale))).append("</h1>")
        append("<p class=\"sub\">").append(escapeHtml(localize("codbi.ai.subtitle", locale))).append("</p>")
      }
      append(savedFlash)
      append("<form method=\"post\" action=\"").append(escapeHtml(SERVLET_URL)).append("\">")
      append("<input type=\"hidden\" name=\"action\" value=\"save\">")
      // See AiSystemSettingsStore: marks that this page rendered the external switch, so an
      // unchecked checkbox can be persisted as "off".
      append("<input type=\"hidden\" name=\"aiSystemSection\" value=\"1\">")
      if (embedded) {
        append("<input type=\"hidden\" name=\"embed\" value=\"1\">")
      }

      // External AI switch.
      append("<div class=\"check anim-row\" style=\"--i:0\">")
      append("<input type=\"checkbox\" id=\"externalEnabled\" name=\"externalEnabled\"")
      append(externalChecked).append(disabledAttr).append("> ")
      append("<label for=\"externalEnabled\">")
          .append(escapeHtml(localize("codbi.ai.external.label", locale)))
          .append("</label>")
      append("</div>")
      append(lockHint)

      // Mail Bridge section.
      append("<div class=\"section anim-row\" style=\"--i:3\">")
      append("<h2 class=\"section-title\">")
          .append(escapeHtml(localize("codbi.ai.mail.section", locale)))
          .append("</h2>")
      append("</div>")
      append("<div class=\"check anim-row\" style=\"--i:4\">")
      append("<input type=\"checkbox\" id=\"mailEnabled\" name=\"mailEnabled\"")
      if (mail.enabled) append(" checked")
      append("> ")
      append("<label for=\"mailEnabled\">")
          .append(escapeHtml(localize("codbi.ai.mail.enabled.label", locale)))
          .append("</label>")
      append("</div>")
      append("<p class=\"hint\">")
          .append(escapeHtml(localize("codbi.ai.mail.enabled.hint", locale)))
          .append("</p>")
      // The four mail-bridge fields are usable only while the mail bridge is enabled: they are
      // disabled in the markup when `mail.enabled` is false (server-side initial state) and toggled
      // live by the small script below when the user flips the checkbox.
      append("<div id=\"mailBridgeFields\" class=\"anim-row\" style=\"--i:5\">")
      append("<label for=\"mailAllowedRecipients\">")
          .append(escapeHtml(localize("codbi.ai.mail.allowedRecipients.label", locale)))
          .append("</label>")
      append("<input type=\"text\" id=\"mailAllowedRecipients\" name=\"mailAllowedRecipients\" value=\"")
          .append(escapeHtml(own?.mailAllowedRecipients.orEmpty())).append("\"")
      if (!mail.allowedRecipients.isNullOrBlank()) {
        append(" placeholder=\"").append(escapeHtml(mail.allowedRecipients)).append("\"")
      }
      append(mailDisabledAttr).append(">")
      append("<p class=\"hint\">")
          .append(escapeHtml(localize("codbi.ai.mail.allowedRecipients.hint", locale)))
          .append("</p>")
      append("<label for=\"mailMaxPerHour\">")
          .append(escapeHtml(localize("codbi.ai.mail.maxPerHour.label", locale)))
          .append("</label>")
      append("<input type=\"number\" id=\"mailMaxPerHour\" name=\"mailMaxPerHour\" value=\"")
          .append(escapeHtml(own?.mailMaxPerHour?.toString().orEmpty())).append("\"")
      append(" placeholder=\"").append(mail.maxPerHour).append("\"")
      append(mailDisabledAttr).append(">")
      append("<p class=\"hint\">")
          .append(escapeHtml(localize("codbi.ai.mail.maxPerHour.hint", locale)))
          .append("</p>")
      append("<label for=\"mailMaxPerSession\">")
          .append(escapeHtml(localize("codbi.ai.mail.maxPerSession.label", locale)))
          .append("</label>")
      append("<input type=\"number\" id=\"mailMaxPerSession\" name=\"mailMaxPerSession\" value=\"")
          .append(escapeHtml(own?.mailMaxPerSession?.toString().orEmpty())).append("\"")
      append(" placeholder=\"").append(mail.maxPerSession).append("\"")
      append(mailDisabledAttr).append(">")
      append("<p class=\"hint\">")
          .append(escapeHtml(localize("codbi.ai.mail.maxPerSession.hint", locale)))
          .append("</p>")
      append("<label for=\"mailDisclaimer\">")
          .append(escapeHtml(localize("codbi.ai.mail.disclaimer.label", locale)))
          .append("</label>")
      append("<input type=\"text\" id=\"mailDisclaimer\" name=\"mailDisclaimer\" minlength=\"")
          .append(MailBridge.MIN_DISCLAIMER_LENGTH).append("\" value=\"")
          .append(escapeHtml(own?.mailDisclaimer.orEmpty())).append("\"")
      if (mail.disclaimer.isNotEmpty()) {
        append(" placeholder=\"").append(escapeHtml(mail.disclaimer)).append("\"")
      }
      append(mailDisabledAttr).append(">")
      append("<p class=\"hint\">")
          .append(escapeHtml(localize("codbi.ai.mail.disclaimer.hint", locale)))
          .append("</p>")
      append("</div>")
      append("<script>")
      append(
          "(function(){var cb=document.getElementById('mailEnabled');" +
              "var fields=document.getElementById('mailBridgeFields');" +
              "function sync(){var on=cb.checked;if(on){fields.removeAttribute('disabled');" +
              "[].forEach.call(fields.querySelectorAll('input'),function(i){i.disabled=false;});}" +
              "else{fields.setAttribute('disabled','disabled');" +
              "[].forEach.call(fields.querySelectorAll('input'),function(i){i.disabled=true;});}}" +
              "if(cb){sync();cb.addEventListener('change',sync);}})();")
      append("</script>")

      // Brave Search section (system-wide defaults). The API key is a secret: it is never echoed,
      // only typed to override or cleared via the checkbox.
      append("<div class=\"section anim-row\" style=\"--i:6\">")
      append("<h2 class=\"section-title\">")
          .append(escapeHtml(localize("codbi.ai.brave.section", locale)))
          .append("</h2>")
      append("</div>")
      append("<div class=\"check anim-row\" style=\"--i:7\">")
      append("<input type=\"checkbox\" id=\"braveSearchEnabled\" name=\"braveSearchEnabled\"")
      if (braveEnabled) append(" checked")
      if (!braveSystemHasKey) append(" disabled")
      append("> ")
      append("<label for=\"braveSearchEnabled\">")
          .append(escapeHtml(localize("codbi.ai.brave.enabled.label", locale)))
          .append("</label>")
      append("</div>")
      append("<p class=\"hint anim-row\" style=\"--i:7\">")
          .append(escapeHtml(localize("codbi.ai.brave.enabled.hint", locale)))
          .append("</p>")
      append("<div id=\"braveSearchFields\" class=\"anim-row\" style=\"--i:8\">")
      append("<label for=\"braveSearchApiKey\">")
          .append(escapeHtml(localize("codbi.ai.brave.apiKey.label", locale)))
          .append("</label>")
      append("<input type=\"password\" id=\"braveSearchApiKey\" name=\"braveSearchApiKey\" "
          + "autocomplete=\"off\" placeholder=\"")
          .append(escapeHtml(localize("codbi.ai.brave.apiKey.placeholder", locale)))
          .append("\"")
      if (!braveEnabled) append(" disabled")
      append(">")
      append("<p class=\"hint\">")
          .append(escapeHtml(localize("codbi.ai.brave.apiKey.hint", locale)))
          .append("</p>")
      append("<div class=\"check\">")
      append("<input type=\"checkbox\" id=\"clearBraveSearchApiKey\" name=\"clearBraveSearchApiKey\"> ")
      append("<label for=\"clearBraveSearchApiKey\">")
          .append(escapeHtml(localize("codbi.ai.brave.clear.label", locale)))
          .append("</label>")
      append("</div>")
      append("<p class=\"hint\">")
          .append(escapeHtml(localize("codbi.ai.brave.clear.hint", locale)))
          .append("</p>")
      append("<label for=\"braveSearchMaxResults\">")
          .append(escapeHtml(localize("codbi.ai.brave.maxResults.label", locale)))
          .append("</label>")
      append("<input type=\"number\" id=\"braveSearchMaxResults\" name=\"braveSearchMaxResults\" "
          + "value=\"")
          .append(escapeHtml(own?.braveSearchMaxResults?.toString().orEmpty())).append("\"")
      append(" placeholder=\"").append(braveMaxResults).append("\"")
      if (!braveEnabled) append(" disabled")
      append(">")
      append("<p class=\"hint\">")
          .append(escapeHtml(localize("codbi.ai.brave.maxResults.hint", locale)))
          .append("</p>")
      append("<div class=\"check\">")
      append("<input type=\"hidden\" name=\"braveSearchFilterPresent\" value=\"1\">")
      append("<input type=\"checkbox\" id=\"braveSearchFilterResults\" "
          + "name=\"braveSearchFilterResults\"")
      if (braveFilterResults) append(" checked")
      if (braveFilterLocked) {
        append(" data-locked=\"1\" disabled")
      } else {
        append(" data-independent=\"1\"")
      }
      append("> ")
      append("<label for=\"braveSearchFilterResults\">")
          .append(escapeHtml(localize("codbi.ai.brave.filterResults.label", locale)))
          .append("</label>")
      append("</div>")
      append("<p class=\"hint\">")
          .append(escapeHtml(localize("codbi.ai.brave.filterResults.hint", locale)))
          .append("</p>")
      if (braveFilterLocked) {
        append("<p class=\"hint\">")
            .append(escapeHtml(localize("codbi.ai.brave.filterResults.locked.hint", locale)))
            .append("</p>")
      }
      append("</div>")
      append("<script>")
      append(
          "(function(){var cb=document.getElementById('braveSearchEnabled');" +
              "var fields=document.getElementById('braveSearchFields');" +
              "function sync(){var on=cb.checked;" +
              "[].forEach.call(fields.querySelectorAll('input'),function(i){" +
              "if(i.getAttribute('data-locked')==='1'){i.disabled=true;}" +
              "else if(i.getAttribute('data-independent')==='1'){/*keep as rendered*/}" +
              "else{i.disabled=!on;}});}" +
              "if(cb){sync();cb.addEventListener('change',sync);}})();")
      append("</script>")

      append("<div class=\"actions anim-row\" style=\"--i:10\">")
      append("<button type=\"submit\" class=\"save\">")
          .append(escapeHtml(localize("codbi.ai.save", locale)))
          .append("</button>")
      append("</div>")
      append("</form>")
      append("</div>")
      append("</body>")
      append("</html>")
    }

    val response = ServletResponse(EResponseType.HTML, html)
    response.encoding = StandardCharsets.UTF_8.name()
    return PluginServletActionRetVal(response)
  }

  private fun redirectPage(
      params: IPluginServletActionParams,
      embedded: Boolean
  ): IPluginServletActionRetVal {
    val contextPath = runCatching { params.contextPath }.getOrNull().orEmpty()
    val location = contextPath + "/" + SERVLET_URL + if (embedded) "&embed=1" else ""
    val response = ServletResponse(EResponseType.HTML, "")
    response.httpStatusCode = 302
    response.addHttpHeader("Location", location)
    return PluginServletActionRetVal(response)
  }

  private fun isEmbedded(params: IPluginServletActionParams): Boolean {
    val raw = params.requestParameters["embed"]?.firstOrNull()?.trim().orEmpty()
    return raw == "1" || raw.equals("true", ignoreCase = true)
  }

  private fun htmlResponse(html: String): IPluginServletActionRetVal {
    val response = ServletResponse(EResponseType.HTML, html)
    response.encoding = StandardCharsets.UTF_8.name()
    return PluginServletActionRetVal(response)
  }

  private fun escapeHtml(value: String): String =
      value
          .replace("&", "&" + "amp;")
          .replace("<", "&" + "lt;")
          .replace(">", "&" + "gt;")
          .replace("\"", "&" + "quot;")
          .replace("'", "&" + "#" + "39;")

  private fun urlEncode(value: String): String =
      java.net.URLEncoder.encode(value, StandardCharsets.UTF_8.name()).replace("+", "%20")

  companion object {
    /** Action name used to reach this servlet (and its form/iframe) from the backend page. */
    const val SERVLET_ACTION_NAME: String = "CodBi_AiSystemConfig"

    /** Portal page rendered inside the backend frame for the CodBi → AI → System leaf. */
    const val PAGE_TARGET_URL: String = "protected/ai-system-config.xhtml"

    /** Relative URL of the servlet action. */
    const val MENU_TARGET_URL: String = "plugin?name=CodBi_AiSystemConfig"

    private const val SERVLET_URL: String = "plugin?name=CodBi_AiSystemConfig"

    /** Shared page styling (mirrors the Guardian config pages). */
    private val STYLE: String =
        """
        <style>
        .codbi-config { max-width: 860px; margin: 24px auto; font: 14px/1.5 system-ui,-apple-system,'Segoe UI',sans-serif; color:#1f2933; padding:0 16px; }
        .codbi-config--embedded { max-width: none; margin: 0; padding: 12px 16px 24px; }
        .codbi-config h1 { font-size: 22px; margin: 8px 0 4px; }
        .codbi-config .sub { color:#616e7c; margin-bottom: 24px; }
        .codbi-config .flash { background:#d1fae5; border:1px solid #34d399; color:#065f46; padding:10px 14px; border-radius:6px; margin-bottom:16px; }
        .codbi-config .brand { display:flex; align-items:center; justify-content:space-between; gap:16px; margin:0; position:sticky; top:0; z-index:10; background:#fff; padding:8px 0; }
        .codbi-config .brand::after { content:""; position:absolute; left:0; right:0; bottom:-18px; height:18px; background:linear-gradient(to bottom, #fff 0%, rgba(255,255,255,0) 100%); pointer-events:none; }
        .codbi-config .brand-text { min-width:0; }
        .codbi-config .brand-title { display:block; font-size:30px; font-weight:600; color:#1f2933; line-height:1.2; animation:codbiHeaderIn 1s ease-out both; }
        .codbi-config .brand img { display:block; width:140px; height:auto; flex:0 0 auto; animation:codbiLogoIn .5s ease-out both; }
        .codbi-config .scope { color:#616e7c; margin:1em 0 0; }
        .codbi-config .anim-row { opacity:0; animation:codbiRise .5s ease-out forwards; animation-delay:calc(var(--i, 0) * .25s); }
        @keyframes codbiHeaderIn { from { opacity:0; transform:translateX(-24px); } to { opacity:1; transform:translateX(0); } }
        @keyframes codbiLogoIn { from { opacity:0; transform:scale(1.1); } to { opacity:1; transform:scale(1); } }
        @keyframes codbiRise { from { opacity:0; transform:translateY(14px); } to { opacity:1; transform:translateY(0); } }
        @media (prefers-reduced-motion: reduce) { .codbi-config .anim-row, .codbi-config .brand-title, .codbi-config .brand img { animation:none; opacity:1; transform:none; } }
        .codbi-config label { display:block; font-weight:600; margin:18px 0 6px; }
        .codbi-config .check label { display:inline; margin:0; }
        .codbi-config select, .codbi-config input[type=text], .codbi-config input[type=number] { width:100%; box-sizing:border-box; padding:8px 10px; border:2px solid darkorange; border-radius:6px; font:inherit; }
        .codbi-config select:disabled, .codbi-config input:disabled { background:#f5f7fa; color:#9aa5b1; cursor:not-allowed; }
        .codbi-config input[type=checkbox] { appearance:none; -webkit-appearance:none; width:18px; height:18px; margin:0 6px 0 0; border:2px solid darkorange; border-radius:4px; background:#fff; vertical-align:middle; cursor:pointer; }
        .codbi-config input[type=checkbox]:checked { background:darkorange; box-shadow:inset 0 0 0 3px #fff; }
        .codbi-config input[type=checkbox]:disabled { background:#f5f7fa; cursor:not-allowed; }
        .codbi-config .section { border-top:1px solid #e4e7eb; margin-top:24px; padding-top:16px; }
        .codbi-config .section-title { font-size:16px; font-weight:700; color:#1f2933; margin:0 0 4px; }
        .codbi-config .hint { font-size:12px; color:#7b8794; margin-top:-4px; }
        .codbi-config #mailBridgeFields[disabled] label { color:#9aa5b1; cursor:not-allowed; }
        .codbi-config #mailBridgeFields[disabled] .hint { color:#9aa5b1; }
        .codbi-config .actions { margin-top:24px; }
        .codbi-config .save { background:#1976d2; color:#fff; border:0; border-radius:6px; padding:10px 22px; font-size:14px; cursor:pointer; }
        .codbi-config .save:hover { background:#1565c0; }
        .codbi-config::after { content:""; position:fixed; left:0; right:0; bottom:0; height:32px; background:linear-gradient(to top, #fff 0%, rgba(255,255,255,0) 100%); pointer-events:none; z-index:9; }
        html::-webkit-scrollbar, body::-webkit-scrollbar { width:10px; height:10px; }
        html::-webkit-scrollbar-thumb, body::-webkit-scrollbar-thumb { background:darkorange; border-radius:5px; }
        html::-webkit-scrollbar-track, body::-webkit-scrollbar-track { background:#f0f0f0; }
        html { scrollbar-width:thin; scrollbar-color:darkorange #f0f0f0; }
        </style>
        """.trimIndent()
  }
}