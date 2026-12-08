package com.github.xima_formcycle_entwicklerkreis.fc.plugin.codbi.logic.guard

import com.google.gson.JsonObject

/**
 * Shared JSON (de)serialization of the [GuardianSettings] row used between the master and the
 * frontend(s) for the push/pull transport. Kept in one place so both directions stay in sync.
 *
 * @since 1.2.0
 */
object GuardianSettingsJson {

  fun toJson(settings: GuardianSettings): JsonObject =
      JsonObject().apply {
        // Friendly Captcha module.
        addProperty("captchaEnabled", settings.captchaEnabled)
        addProperty("captchaScope", settings.captchaScope)
        addProperty("captchaSkipMaster", settings.captchaSkipMaster)
        addProperty("captchaSitekey", settings.captchaSitekey)
        addProperty("captchaSecret", settings.captchaSecret)
        addProperty("captchaCorner", settings.captchaCorner)
        addProperty("captchaWidgetAnimation", settings.captchaWidgetAnimation)
        addProperty("captchaWidgetDarkAnimation", settings.captchaWidgetDarkAnimation)
        addProperty("captchaWidgetCss", settings.captchaWidgetCss)
        addProperty("captchaWidgetDarkCss", settings.captchaWidgetDarkCss)
        // Honeypot module.
        addProperty("honeypotEnabled", settings.honeypotEnabled)
        addProperty("honeypotScope", settings.honeypotScope)
        addProperty("honeypotSkipMaster", settings.honeypotSkipMaster)
        addProperty("honeypotFieldCount", settings.honeypotFieldCount)
        addProperty("honeypotRandom", settings.honeypotRandom)
        addProperty("honeypotMin", settings.honeypotMin)
        addProperty("honeypotMax", settings.honeypotMax)
        // Honeypot's own failure alert (independent of the Friendly Captcha alert).
        addProperty("honeypotAlertEnabled", settings.honeypotAlertEnabled)
        addProperty("honeypotAlertThreshold", settings.honeypotAlertThreshold)
        addProperty("honeypotAlertWindowMinutes", settings.honeypotAlertWindowMinutes)
        addProperty("honeypotAlertTo", settings.honeypotAlertTo)
        addProperty("honeypotAlertFrom", settings.honeypotAlertFrom)
        addProperty("honeypotAlertSubject", settings.honeypotAlertSubject)
        addProperty("honeypotAlertBody", settings.honeypotAlertBody)
      }

  fun parse(json: JsonObject): GuardianSettings =
      GuardianSettings(
          captchaEnabled = json.bool("captchaEnabled", true),
          captchaScope = json.str("captchaScope", "ALL"),
          captchaSkipMaster = json.bool("captchaSkipMaster", true),
          captchaSitekey = json.str("captchaSitekey"),
          captchaSecret = json.str("captchaSecret"),
          captchaCorner = json.str("captchaCorner", "BOTTOM_RIGHT"),
          captchaWidgetAnimation = json.str("captchaWidgetAnimation"),
          captchaWidgetDarkAnimation = json.str("captchaWidgetDarkAnimation"),
          captchaWidgetCss = json.str("captchaWidgetCss"),
          captchaWidgetDarkCss = json.str("captchaWidgetDarkCss"),
          honeypotEnabled = json.bool("honeypotEnabled", false),
          honeypotScope = json.str("honeypotScope", "ALL"),
          honeypotSkipMaster = json.bool("honeypotSkipMaster", true),
          honeypotFieldCount = json.int("honeypotFieldCount", 2),
          honeypotRandom = json.bool("honeypotRandom", false),
          honeypotMin = json.int("honeypotMin", 1),
          honeypotMax = json.int("honeypotMax", 4),
          honeypotAlertEnabled = json.bool("honeypotAlertEnabled", false),
          honeypotAlertThreshold = json.int("honeypotAlertThreshold", 0),
          honeypotAlertWindowMinutes = json.int("honeypotAlertWindowMinutes", 60),
          honeypotAlertTo = json.str("honeypotAlertTo"),
          honeypotAlertFrom = json.str("honeypotAlertFrom"),
          honeypotAlertSubject = json.str("honeypotAlertSubject"),
          honeypotAlertBody = json.str("honeypotAlertBody"))

  private fun JsonObject.str(name: String, default: String = ""): String =
      get(name)?.takeUnless { it.isJsonNull }?.asString ?: default

  private fun JsonObject.bool(name: String, default: Boolean = false): Boolean =
      get(name)?.takeUnless { it.isJsonNull }?.asBoolean ?: default

  private fun JsonObject.int(name: String, default: Int = 0): Int =
      get(name)?.takeUnless { it.isJsonNull }?.asInt ?: default
}
