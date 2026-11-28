package dev.bullskanr.ml.engine

import dev.bullskanr.domain.SafeUrls

/**
 * Scopes `"custom"` OpenAI-compatible provider API keys to the normalized HTTPS host (and non-default port)
 * of the configured base URL, so changing the base URL to another host never reuses the previous host's key.
 */
object CustomProviderKeys {
    const val CUSTOM_PROVIDER_ID = "custom"
    private const val KEY_PREFIX = "hostedApiKey"
    private const val DEFAULT_HTTPS_PORT = 443

    /**
     * Extracts the normalized lowercase HTTPS host (with `:port` when [baseUrl] uses a port other than 443),
     * or returns `null` if [baseUrl] is blank, invalid, or not `https://`.
     */
    fun normalizedHttpsHost(baseUrl: String?): String? {
        val url = SafeUrls.parseHttpUrl(baseUrl.orEmpty()) ?: return null
        if (!url.isHttps) return null
        val host = if (':' in url.host) "[${url.host}]" else url.host
        return if (url.port == DEFAULT_HTTPS_PORT) host else "$host:${url.port}"
    }

    /**
     * Returns the secret storage slot name for [providerId]. For `"custom"`, the slot name includes the
     * normalized HTTPS host from [customBaseUrl], or returns `null` when [customBaseUrl] is not a valid HTTPS URL.
     */
    fun keyName(
        providerId: String,
        customBaseUrl: String?,
    ): String? {
        if (providerId != CUSTOM_PROVIDER_ID) return "$KEY_PREFIX:$providerId"
        val host = normalizedHttpsHost(customBaseUrl) ?: return null
        return "$KEY_PREFIX:$CUSTOM_PROVIDER_ID:$host"
    }

    /** Legacy un-scoped key slot name used for `"custom"` before host scoping. */
    fun legacyCustomKeyName(): String = "$KEY_PREFIX:$CUSTOM_PROVIDER_ID"
}
