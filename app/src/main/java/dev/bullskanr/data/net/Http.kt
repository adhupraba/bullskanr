package dev.bullskanr.data.net

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.Cookie
import okhttp3.CookieJar
import okhttp3.HttpUrl
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.IOException
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit

/** Shared HTTP client. Only public data is fetched; nothing about the user is sent anywhere. */
object Http {
    const val BROWSER_UA =
        "Mozilla/5.0 (Linux; Android 17; Pixel 7 Pro) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/142.0 Mobile Safari/537.36"

    private class MemoryCookieJar : CookieJar {
        private val store = ConcurrentHashMap<String, MutableList<Cookie>>()

        override fun saveFromResponse(
            url: HttpUrl,
            cookies: List<Cookie>,
        ) {
            val list = store.getOrPut(url.host) { mutableListOf() }
            synchronized(list) {
                cookies.forEach { c ->
                    list.removeAll { it.name == c.name }
                    list.add(c)
                }
            }
        }

        override fun loadForRequest(url: HttpUrl): List<Cookie> {
            val now = System.currentTimeMillis()
            return store.entries
                .filter { (host, _) ->
                    url.host == host || url.host.endsWith(".$host") ||
                        host.endsWith(baseDomain(url.host))
                }.flatMap { (_, list) -> synchronized(list) { list.filter { it.expiresAt > now } } }
        }

        private fun baseDomain(host: String) = host.split('.').takeLast(2).joinToString(".")
    }

    val client: OkHttpClient =
        OkHttpClient
            .Builder()
            .cookieJar(MemoryCookieJar())
            .followRedirects(true)
            .followSslRedirects(true)
            .connectTimeout(20, TimeUnit.SECONDS)
            .readTimeout(40, TimeUnit.SECONDS)
            .build()

    suspend fun getString(
        url: String,
        headers: Map<String, String> = emptyMap(),
    ): String =
        withContext(Dispatchers.IO) {
            val req =
                Request
                    .Builder()
                    .url(url)
                    .header("User-Agent", BROWSER_UA)
                    .apply {
                        headers.forEach { (k, v) -> header(k, v) }
                    }.build()
            client.newCall(req).execute().use { resp ->
                if (!resp.isSuccessful) throw HttpStatusException(resp.code, url)
                resp.body.string()
            }
        }

    suspend fun getBytes(
        url: String,
        headers: Map<String, String> = emptyMap(),
    ): ByteArray =
        withContext(Dispatchers.IO) {
            val req =
                Request
                    .Builder()
                    .url(url)
                    .header("User-Agent", BROWSER_UA)
                    .apply {
                        headers.forEach { (k, v) -> header(k, v) }
                    }.build()
            client.newCall(req).execute().use { resp ->
                if (!resp.isSuccessful) throw HttpStatusException(resp.code, url)
                resp.body.bytes()
            }
        }
}

class HttpStatusException(
    val code: Int,
    val url: String,
) : IOException("HTTP $code for ${url.take(120)}")
