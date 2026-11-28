package dev.bullskanr.domain

import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import java.net.URI

/**
 * URL validation and secret-stripping helpers shared across `:core` and `:app`.
 *
 * Keeps API tokens and credentials out of logs and exceptions, prevents unsafe non-HTTP URI schemes from
 * launching via story links, and restricts XBRL downloads to trusted NSE hosts over HTTPS.
 */
object SafeUrls {
    private val TRUSTED_NSE_DOMAINS = listOf("nseindia.com", "nseindia.in")
    private const val XBRL_EXTENSION = ".xml"

    /**
     * Strips `?query`, `#fragment`, and any `userinfo@` from [url], returning `scheme://host[:port]/path`.
     * Falls back to truncating before `?`/`#` and stripping authority userinfo if [url] is unparseable.
     */
    fun stripQuery(url: String): String {
        val trimmed = url.trim()
        if (trimmed.isEmpty()) return ""
        val parsed = runCatching { URI(trimmed) }.getOrNull()
        if (parsed != null && !parsed.isOpaque && parsed.scheme != null) {
            val host = parsed.host
            if (!host.isNullOrBlank()) {
                val port = if (parsed.port != -1) ":${parsed.port}" else ""
                val path = parsed.rawPath.orEmpty()
                return "${parsed.scheme}://$host$port$path"
            }
            val authority = parsed.rawAuthority
            if (!authority.isNullOrBlank()) {
                val cleanAuthority = authority.substringAfterLast('@')
                val path = parsed.rawPath.orEmpty()
                return "${parsed.scheme}://$cleanAuthority$path"
            }
        }
        return stripFallback(trimmed)
    }

    private fun stripFallback(trimmed: String): String {
        val withoutQuery = trimmed.substringBefore('?').substringBefore('#')
        val schemeIdx = withoutQuery.indexOf("://")
        if (schemeIdx < 0) return withoutQuery
        val prefix = withoutQuery.substring(0, schemeIdx + 3)
        val rest = withoutQuery.substring(schemeIdx + 3)
        val delimIdx = rest.indexOfAny(charArrayOf('/', '\\'))
        val authority = if (delimIdx >= 0) rest.substring(0, delimIdx) else rest
        val path = if (delimIdx >= 0) rest.substring(delimIdx) else ""
        return prefix + authority.substringAfterLast('@') + path
    }

    /** Returns `true` only if [url] is an `http` or `https` URL (case-insensitive) with a non-blank host. */
    fun isHttpUrl(url: String): Boolean = parseHttpUrl(url) != null

    /** Returns the trimmed [url] when [isHttpUrl] is `true`, or `""` otherwise. */
    fun sanitizeHttpUrl(url: String): String {
        val trimmed = url.trim()
        return if (parseHttpUrl(trimmed) != null) trimmed else ""
    }

    /**
     * Returns `true` only when [url] uses `https` (case-insensitive), carries no embedded credentials,
     * targets `nseindia.com` or `nseindia.in` (or a subdomain of either), and has a path ending in `.xml`
     * (case-insensitive).
     */
    fun isTrustedNseXbrlUrl(url: String): Boolean {
        val parsed = parseHttpUrl(url) ?: return false
        if (!parsed.isHttps) return false
        if (parsed.username.isNotEmpty() || parsed.password.isNotEmpty()) return false
        val host = parsed.host.lowercase()
        val trustedHost = TRUSTED_NSE_DOMAINS.any { domain -> host == domain || host.endsWith(".$domain") }
        return trustedHost && parsed.encodedPath.endsWith(XBRL_EXTENSION, ignoreCase = true)
    }

    /** Returns the parsed [HttpUrl] only if [url] is an `http`/`https` URL with a strict non-empty RFC 3986 host. */
    fun parseHttpUrl(url: String): HttpUrl? {
        if (url.any { it.isISOControl() }) return null
        val trimmed = url.trim()
        if (trimmed.isEmpty()) return null
        // OkHttp treats `http:///path` as `http://path`, so verify the authority host with java.net.URI first.
        val uri = runCatching { URI(trimmed) }.getOrNull() ?: return null
        if (uri.isOpaque || uri.host.isNullOrBlank()) return null
        val parsed = trimmed.toHttpUrlOrNull() ?: return null
        return parsed.takeIf { it.host.isNotBlank() }
    }
}
