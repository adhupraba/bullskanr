package dev.bullskanr.data.net

import dev.bullskanr.domain.SafeUrls
import dev.bullskanr.ml.engine.awaitResponse
import dev.bullskanr.ml.engine.readBytesBounded
import dev.bullskanr.ml.engine.readTextBounded
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.Cookie
import okhttp3.CookieJar
import okhttp3.HttpUrl
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.IOException
import java.util.concurrent.TimeUnit

private const val MAX_ERROR_URL_CHARS = 120
private const val CONNECT_TIMEOUT_SECONDS = 20L
private const val READ_TIMEOUT_SECONDS = 40L
private const val CALL_TIMEOUT_SECONDS = 90L

/** Shared HTTP client. Only public data is fetched; nothing about the user is sent anywhere. */
object Http {
    const val BROWSER_UA =
        "Mozilla/5.0 (Linux; Android 17; Pixel 7 Pro) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/142.0 Mobile Safari/537.36"

    private data class CookieKey(
        val name: String,
        val domain: String,
        val path: String,
    )

    /**
     * In-memory cookie jar enforcing RFC 6265 domain, path, `Secure`, and expiration semantics via
     * [Cookie.matches], preventing cross-domain leakage across shared suffixes (e.g. `.org.in`).
     */
    internal class MemoryCookieJar(
        private val nowMs: () -> Long = System::currentTimeMillis,
    ) : CookieJar {
        private val store = LinkedHashMap<CookieKey, Cookie>()

        override fun saveFromResponse(
            url: HttpUrl,
            cookies: List<Cookie>,
        ) {
            val now = nowMs()
            synchronized(store) {
                store.values.removeAll { it.expiresAt <= now }
                for (cookie in cookies) {
                    val key = CookieKey(cookie.name, cookie.domain, cookie.path)
                    if (cookie.expiresAt <= now) {
                        store.remove(key)
                    } else {
                        store[key] = cookie
                    }
                }
            }
        }

        override fun loadForRequest(url: HttpUrl): List<Cookie> {
            val now = nowMs()
            synchronized(store) {
                store.values.removeAll { it.expiresAt <= now }
                return store.values
                    .filter { it.expiresAt > now && it.matches(url) }
                    .sortedByDescending { it.path.length }
            }
        }
    }

    const val DEFAULT_MAX_STRING_BYTES = 5L * 1024 * 1024
    const val DEFAULT_MAX_BYTES = 50L * 1024 * 1024

    val client: OkHttpClient =
        OkHttpClient
            .Builder()
            .cookieJar(MemoryCookieJar())
            .followRedirects(true)
            .followSslRedirects(true)
            .connectTimeout(CONNECT_TIMEOUT_SECONDS, TimeUnit.SECONDS)
            .readTimeout(READ_TIMEOUT_SECONDS, TimeUnit.SECONDS)
            .callTimeout(CALL_TIMEOUT_SECONDS, TimeUnit.SECONDS)
            .build()

    suspend fun getString(
        url: String,
        headers: Map<String, String> = emptyMap(),
        maxBytes: Long = DEFAULT_MAX_STRING_BYTES,
    ): String = fetchString(client, url, headers, maxBytes)

    internal suspend fun fetchString(
        httpClient: OkHttpClient,
        url: String,
        headers: Map<String, String> = emptyMap(),
        maxBytes: Long = DEFAULT_MAX_STRING_BYTES,
    ): String =
        withContext(Dispatchers.IO) {
            val req = buildRequest(url, headers)
            httpClient.newCall(req).awaitResponse().use { resp ->
                if (!resp.isSuccessful) throw HttpStatusException(resp.code, url)
                readTextBounded(resp.body, maxBytes)
            }
        }

    suspend fun getBytes(
        url: String,
        headers: Map<String, String> = emptyMap(),
        maxBytes: Long = DEFAULT_MAX_BYTES,
    ): ByteArray = fetchBytes(client, url, headers, maxBytes)

    internal suspend fun fetchBytes(
        httpClient: OkHttpClient,
        url: String,
        headers: Map<String, String> = emptyMap(),
        maxBytes: Long = DEFAULT_MAX_BYTES,
    ): ByteArray =
        withContext(Dispatchers.IO) {
            val req = buildRequest(url, headers)
            httpClient.newCall(req).awaitResponse().use { resp ->
                if (!resp.isSuccessful) throw HttpStatusException(resp.code, url)
                readBytesBounded(resp.body, maxBytes)
            }
        }

    private fun buildRequest(
        url: String,
        headers: Map<String, String>,
    ): Request =
        Request
            .Builder()
            .url(url)
            .header("User-Agent", BROWSER_UA)
            .apply {
                headers.forEach { (k, v) -> header(k, v) }
            }.build()
}

/** HTTP non-2xx failure with query parameters, fragments, and userinfo stripped from the URL. */
class HttpStatusException(
    val code: Int,
    url: String,
) : IOException("HTTP $code for ${SafeUrls.stripQuery(url).take(MAX_ERROR_URL_CHARS)}") {
    val url: String = SafeUrls.stripQuery(url)
}
