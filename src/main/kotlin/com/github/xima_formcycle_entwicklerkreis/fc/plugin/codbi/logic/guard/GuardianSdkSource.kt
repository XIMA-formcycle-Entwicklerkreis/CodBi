package com.github.xima_formcycle_entwicklerkreis.fc.plugin.codbi.logic.guard

/**
 * A single challenge-SDK file as injected onto the rendered form: the source [url] plus an optional
 * `integrity` value (an SRI `sha384-…` digest).
 *
 * The [url] and [hash] are deployment-configurable (see [GuardianCredentialResolver]) so an
 * administrator can pin a newer Friendly Captcha CDN release — and the matching SRI digest — without
 * shipping a CodBi update. When [hash] is blank the browser receives the script WITHOUT an `integrity`
 * attribute (SRI disabled), which keeps the feature safe to off entirely for a deployment that cannot
 * or will not track hashes.
 *
 * @param url The absolute script URL, e.g. a pinned jsDelivr path.
 * @param hash The SRI digest `sha384-…` for [url], or `""` to disable SRI for this file.
 * @since 1.1.0
 */
data class GuardianSdkSource(
    val url: String,
    val hash: String = "",
) {
  /** Whether [url] is usable (non-blank). A blank [url] means "do not inject this SDK file". */
  val isUsable: Boolean
    get() = url.isNotBlank()

  companion object {
    /**
     * Bound to the currently pinned jsDelivr release and its SHA-384 SRI digest. When the Friendly
     * Captcha SDK is bumped, update these constants AND the matching deployment property defaults so
     * the integrity guarantee follows the new bytes.
     */
    val DEFAULT_V2: GuardianSdkSource =
        GuardianSdkSource(
            url = "https://cdn.jsdelivr.net/npm/@friendlycaptcha/sdk@1.1.1/site.min.js",
            hash =
                "sha384-RIhFfbtmpxvwFrmR7gzJAMsqkEUafch7jzB2xJb9/EMqKDruC1YsORfOG1CR3iEJ",
        )

    val DEFAULT_V1_MODULE: GuardianSdkSource =
        GuardianSdkSource(
            url = "https://cdn.jsdelivr.net/npm/friendly-challenge@0.9.16/widget.module.min.js",
            hash =
                "sha384-zwCjT2j+P84qrlZIW2VRO9uTFLxlfnbcPNGgkHFoe7BGoWxfqia66Eg8wVwxi0FK",
        )

    val DEFAULT_V1_LEGACY: GuardianSdkSource =
        GuardianSdkSource(
            url = "https://cdn.jsdelivr.net/npm/friendly-challenge@0.9.16/widget.min.js",
            hash =
                "sha384-2tPl+Mwg28gQS+/gJ8dHdIgQFqEBdHqF6T8Zmqvx22+qLfhqBQOGVgSvXMYpqPDD",
        )
  }
}