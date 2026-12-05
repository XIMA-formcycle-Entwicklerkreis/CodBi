package com.github.xima_formcycle_entwicklerkreis.fc.plugin.codbi.logic.guard

import java.util.Properties
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

/**
 * Tests [GuardianCredentialResolver] source precedence: the flat CodBi plugin-config keys
 * (`Guardian_*`, entered via the Formcycle customization / plugin-config form) win over the dotted
 * system-property keys, and the lenient defaults still apply.
 *
 * @since 1.1.0
 */
class GuardianCredentialResolverTest {

  private fun resolverWith(vararg entries: Pair<String, String>): GuardianCredentialResolver {
    val properties = Properties()
    entries.forEach { (k, v) -> properties.setProperty(k, v) }
    return GuardianCredentialResolver.fromProperties(properties)
  }

  @Test
  fun `flat CodBi keys configure the deployment`() {
    val resolved =
        resolverWith(
                "Guardian_Sitekey" to "flat-site",
                "Guardian_Secret" to "flat-secret",
                "Guardian_Endpoint" to "EU",
                "Guardian_Version" to "V1",
                "Guardian_Scope" to "PUBLISHED_ONLY")
            .resolve()

    assertTrue(resolved.isConfigured)
    assertEquals("flat-site", resolved.siteKey)
    assertEquals("flat-secret", resolved.secret)
    assertEquals(GuardianEndpoint.EU, resolved.endpoint)
    assertEquals(GuardianVersion.V1, resolved.version)
    assertEquals(CodbiFormProtectionScope.PUBLISHED_ONLY, resolved.scope)
  }

  @Test
  fun `flat CodBi key wins over the dotted system-property key`() {
    val resolved =
        resolverWith(
                "de.xima.fc.plugin.codbi.guardian.sitekey" to "dotted-site",
                "de.xima.fc.plugin.codbi.guardian.secret" to "dotted-secret",
                "Guardian_Sitekey" to "flat-site",
                "Guardian_Secret" to "flat-secret")
            .resolve()

    assertEquals("flat-site", resolved.siteKey)
    assertEquals("flat-secret", resolved.secret)
  }

  @Test
  fun `dotted system-property keys still work when flat keys are absent`() {
    val resolved =
        resolverWith(
                "de.xima.fc.plugin.codbi.guardian.sitekey" to "dotted-site",
                "de.xima.fc.plugin.codbi.guardian.secret" to "dotted-secret",
                "de.xima.fc.plugin.codbi.guardian.scope" to "ALL")
            .resolve()

    assertTrue(resolved.isConfigured)
    assertEquals("dotted-site", resolved.siteKey)
    assertEquals("dotted-secret", resolved.secret)
    assertEquals(CodbiFormProtectionScope.ALL_FORMS, resolved.scope)
  }

  @Test
  fun `unconfigured deployment keeps the safe defaults`() {
    val resolved = resolverWith().resolve()

    assertFalse(resolved.isConfigured)
    assertEquals("", resolved.siteKey)
    assertEquals("", resolved.secret)
    assertEquals(GuardianEndpoint.GLOBAL, resolved.endpoint)
    assertEquals(GuardianVersion.V2, resolved.version)
    assertEquals(CodbiFormProtectionScope.ALL_FORMS, resolved.scope)
  }

  @Test
  fun `SDK sources default to the pinned jsDelivr release with its SRI digest`() {
    val resolved = resolverWith().resolve()

    assertEquals("https://cdn.jsdelivr.net/npm/@friendlycaptcha/sdk@1.1.1/site.min.js", resolved.sdkV2.url)
    assertEquals("sha384-RIhFfbtmpxvwFrmR7gzJAMsqkEUafch7jzB2xJb9/EMqKDruC1YsORfOG1CR3iEJ", resolved.sdkV2.hash)
    assertEquals(
        GuardianSdkSource.DEFAULT_V2,
        resolved.sdkV2,
        "default V2 source must match the hardcoded pinned default")
    assertEquals(
        GuardianSdkSource.DEFAULT_V1_MODULE,
        resolved.sdkV1Module,
        "default V1 module source must match the hardcoded pinned default")
    assertEquals(
        GuardianSdkSource.DEFAULT_V1_LEGACY,
        resolved.sdkV1Legacy,
        "default V1 legacy source must match the hardcoded pinned default")
  }

  @Test
  fun `flat SDK URL and SRI keys override the defaults`() {
    val resolved =
        resolverWith(
                "Guardian_SdkUrlV2" to "https://cdn.example/sdk-v2.js",
                "Guardian_SdkSriV2" to "sha384-custom-2",
                "Guardian_SdkUrlV1Module" to "https://cdn.example/module.js",
                "Guardian_SdkSriV1Module" to "sha384-custom-m",
                "Guardian_SdkUrlV1Legacy" to "https://cdn.example/legacy.js",
                "Guardian_SdkSriV1Legacy" to "sha384-custom-l")
            .resolve()

    assertEquals("https://cdn.example/sdk-v2.js", resolved.sdkV2.url)
    assertEquals("sha384-custom-2", resolved.sdkV2.hash)
    assertEquals("https://cdn.example/module.js", resolved.sdkV1Module.url)
    assertEquals("sha384-custom-m", resolved.sdkV1Module.hash)
    assertEquals("https://cdn.example/legacy.js", resolved.sdkV1Legacy.url)
    assertEquals("sha384-custom-l", resolved.sdkV1Legacy.hash)
  }

  @Test
  fun `blank SDK property keeps the hardcoded pinned default (cannot accidentally drop integrity)`() {
    val resolved = resolverWith("Guardian_SdkSriV2" to " ", "Guardian_SdkUrlV2" to " ").resolve()

    // A blank entry is treated as "not configured" and therefore falls back to the pinned default —
    // blanking a value must NOT silently remove the integrity guarantee.
    assertEquals(GuardianSdkSource.DEFAULT_V2, resolved.sdkV2)
  }

  @Test
  fun `flat SDK URL wins over the dotted system-property key`() {
    val resolved =
        resolverWith(
                "de.xima.fc.plugin.codbi.guardian.sdk_url_v2" to "https://cdn.example/dotted.js",
                "Guardian_SdkUrlV2" to "https://cdn.example/flat.js")
            .resolve()

    assertEquals("https://cdn.example/flat.js", resolved.sdkV2.url)
  }
}