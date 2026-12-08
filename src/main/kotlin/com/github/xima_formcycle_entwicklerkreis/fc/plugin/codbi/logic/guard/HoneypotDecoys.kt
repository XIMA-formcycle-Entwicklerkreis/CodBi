package com.github.xima_formcycle_entwicklerkreis.fc.plugin.codbi.logic.guard

import java.security.MessageDigest
import java.util.Locale
import kotlin.random.Random

/**
 * Names of the honeypot decoy fields and the signed self-description ("manifest") that tells the
 * server which posted fields were decoys.
 *
 * **Why random names.** The decoys used to be called `codbi-hp-1`, `codbi-hp-2`, … A bot vendor could
 * hard-code that prefix and simply never fill those fields. The names are now drawn per render
 * (`f_` + 12 hex characters), so the markup contains no naming pattern at all.
 *
 * **How the server still recognises them.** Every render also emits one extra **hidden** input that
 * carries the manifest — the comma-separated list of the generated names plus a short signature. Its
 * own field name is random as well, and [GuardianFormValidation] locates it by scanning the posted
 * values for a manifest whose signature validates, so there is neither a decoy-name pattern nor a
 * fixed manifest-field name to match against.
 *
 * Nothing is stored between render and submit: both sides derive everything from the two values, so
 * the trap works for every form the honeypot scope covers — no per-form configuration and no form
 * designer changes. A native (no-JavaScript) submission carries the hidden input automatically; the
 * injected bridge appends it to AJAX payloads it has to patch anyway (only when a decoy was filled).
 *
 * **What the signature does and does not do.** It is not a secret: the manifest is readable by anyone
 * who fetches the page. It only stops a client from forging a manifest that declares *genuine* form
 * fields to be decoys and thereby provoking a block of somebody else's submission.
 *
 * @since 1.2.0
 */
object HoneypotDecoys {

  /** Manifest format version; part of the signed payload so the format can be migrated. */
  const val VERSION: String = "v1"

  /** Character used to separate the manifest sections (never appears in a generated name). */
  private const val SEPARATOR = '.'

  /** Hex characters of the random part of a decoy name (`f_` + [NAME_HEX_LENGTH]). */
  private const val NAME_HEX_LENGTH = 6

  /** Hex characters of the random manifest field name. */
  private const val MANIFEST_FIELD_HEX_LENGTH = 5

  /** Characters of the SHA-256 signature carried in the manifest. */
  private const val SIGNATURE_LENGTH = 16

  /** Fixed pepper; see the note on the signature in the class documentation. */
  private const val PEPPER = "codbi-honeypot-manifest-v1"

  /** Shape of a generated decoy name, used to reject tampered manifests. */
  private val NAME_PATTERN = Regex("^f_[0-9a-f]{${NAME_HEX_LENGTH * 2}}$")

  /**
   * Draws [count] distinct decoy names, e.g. `f_3f9a1c0b7d42`.
   *
   * @param count Number of names to generate (callers clamp it to
   *   [GuardianSettings.MAX_HONEYPOT_FIELDS]).
   */
  fun generateNames(count: Int, random: Random = Random.Default): List<String> {
    val names = LinkedHashSet<String>(count)
    while (names.size < count.coerceAtLeast(1)) {
      names.add("f_" + hex(random, NAME_HEX_LENGTH))
    }
    return names.toList()
  }

  /**
   * Random, harmless DOM identifier, e.g. `h91c4a0bd2`.
   *
   * Used for the hidden manifest field *and* for the injected bridge `<script>`: both used to carry a
   * `codbi-hp…` name, which was the last string in the page a bot could pattern-match. The server finds
   * the manifest by validating its value, so nothing depends on a stable name here.
   */
  fun randomIdentifier(random: Random = Random.Default): String =
      "h" + hex(random, MANIFEST_FIELD_HEX_LENGTH)

  /** Random field name for the hidden manifest input (same shape as [randomIdentifier]). */
  fun manifestFieldName(random: Random = Random.Default): String = randomIdentifier(random)

  /** Builds the manifest value carrying [names]: `v1.<name>,<name>,….<signature>`. */
  fun manifestFor(names: List<String>): String {
    val body = names.joinToString(",")
    return "$VERSION$SEPARATOR$body$SEPARATOR${signature(body)}"
  }

  /**
   * @return The decoy names carried by [value], or `null` when [value] is not a well-formed manifest
   *   with a valid signature (which is how the server finds the manifest among all posted values).
   */
  fun parseManifest(value: String): List<String>? {
    val text = value.trim()
    if (!text.startsWith("$VERSION$SEPARATOR")) {
      return null
    }
    val parts = text.split(SEPARATOR)
    if (parts.size != 3) {
      return null
    }
    val body = parts[1]
    if (!signature(body).equals(parts[2], ignoreCase = true)) {
      return null
    }
    val names = body.split(',').filter { it.isNotEmpty() }
    if (names.isEmpty() || names.size > GuardianSettings.MAX_HONEYPOT_FIELDS) {
      return null
    }
    if (names.any { !NAME_PATTERN.matches(it) }) {
      return null
    }
    return names
  }

  /**
   * Random hex string of `2 * length` characters.
   *
   * `Locale.ROOT` is mandatory: `String.format` would otherwise use the JVM default locale, which
   * can render `%02x` with non-ASCII digits in some locales and break [NAME_PATTERN] on submit.
   */
  private fun hex(random: Random, length: Int): String {
    val builder = StringBuilder(length * 2)
    repeat(length) { builder.append(String.format(Locale.ROOT, "%02x", random.nextInt(256))) }
    return builder.toString()
  }

  /** First [SIGNATURE_LENGTH] hex characters of SHA-256 over the pepper, version and name body. */
  private fun signature(body: String): String {
    val digest = MessageDigest.getInstance("SHA-256")
    val hash = digest.digest("$PEPPER|$VERSION|$body".toByteArray(Charsets.UTF_8))
    val hex = StringBuilder(hash.size * 2)
    for (byte in hash) {
      hex.append(String.format(Locale.ROOT, "%02x", byte))
    }
    return hex.substring(0, SIGNATURE_LENGTH)
  }
}
