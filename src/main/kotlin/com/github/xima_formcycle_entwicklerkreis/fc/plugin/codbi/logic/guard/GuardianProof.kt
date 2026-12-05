package com.github.xima_formcycle_entwicklerkreis.fc.plugin.codbi.logic.guard

/**
 * A single anti-bot proof submitted by a client (browser widget) together with the form.
 *
 * The proof carries only the fields required over the wire and for later diagnostics. It is
 * intentionally free of any provider-specific naming so the CodBi source does not reveal what proof
 * vendor is in use.
 *
 * @param response The opaque proof payload produced by the client widget.
 * @param siteKey The sitekey the widget was configured with. Used to detect mismatch
 *   (configuration drift between the rendered form and the verification service).
 *
 * @since 1.1.0
 */
data class GuardianProof(
    val response: String,
    val siteKey: String? = null,
) {
  /** Whether this proof has any payload at all (syntactic check only, NOT a verification). */
  val isEmpty: Boolean
    get() = response.isBlank()

  companion object {
    /** An empty proof, used when no widget payload was submitted. */
    @JvmStatic
    fun empty(): GuardianProof = GuardianProof(response = "", siteKey = null)
  }
}