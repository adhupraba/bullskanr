package dev.bullskanr.tools

import okhttp3.Cookie
import okhttp3.CookieJar
import okhttp3.HttpUrl
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.File
import java.io.IOException
import java.util.concurrent.TimeUnit

/** Polite HTTP with an on-disk cache (data/cache): re-runs never refetch, interrupted downloads resume. */
object Net {
    private const val UA = "Mozilla/5.0 (X11; Linux x86_64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/142.0 Safari/537.36"
    private val cookies = mutableMapOf<String, MutableList<Cookie>>()
    private val client =
        OkHttpClient
            .Builder()
            .cookieJar(
                object : CookieJar {
                    override fun saveFromResponse(
                        url: HttpUrl,
                        cookies: List<Cookie>,
                    ) {
                        val l = Net.cookies.getOrPut(url.topPrivateDomain() ?: url.host) { mutableListOf() }
                        cookies.forEach { c ->
                            l.removeAll { it.name == c.name }
                            l += c
                        }
                    }

                    override fun loadForRequest(url: HttpUrl) = Net.cookies[url.topPrivateDomain() ?: url.host].orEmpty()
                },
            ).followRedirects(true)
            .connectTimeout(20, TimeUnit.SECONDS)
            .readTimeout(60, TimeUnit.SECONDS)
            .build()

    private var lastCall = 0L
    private var nseWarm = false

    class Missing(
        url: String,
    ) : IOException("404 $url")

    private fun pace(gapMs: Long) {
        val wait = lastCall + gapMs - System.currentTimeMillis()
        if (wait > 0) Thread.sleep(wait)
        lastCall = System.currentTimeMillis()
    }

    private fun fetch(
        url: String,
        headers: Map<String, String>,
        gapMs: Long,
    ): ByteArray {
        var last: Exception? = null
        repeat(4) { attempt ->
            pace(gapMs)
            try {
                val req =
                    Request
                        .Builder()
                        .url(url)
                        .header("User-Agent", UA)
                        .apply { headers.forEach { (k, v) -> header(k, v) } }
                        .build()
                client.newCall(req).execute().use { r ->
                    if (r.code == 404) throw Missing(url)
                    if (r.isSuccessful) return r.body.bytes()
                    last = IOException("HTTP ${r.code} $url")
                    if (r.code == 401 || r.code == 403) nseWarm = false
                }
            } catch (e: Missing) {
                throw e
            } catch (e: Exception) {
                last = e
            }
            Thread.sleep(2000L * (attempt + 1))
        }
        throw last ?: IOException("failed $url")
    }

    /**
     * Cached GET. A cached "404" marker avoids re-asking for files that don't exist (holidays), but only when
     * [finalMissing]: a file for a recent day may just not be published yet, so its 404 is neither saved nor trusted.
     */
    fun cached(
        cacheFile: File,
        url: String,
        headers: Map<String, String> = emptyMap(),
        gapMs: Long = 400,
        finalMissing: Boolean = true,
    ): ByteArray? {
        val miss = File(cacheFile.path + ".404")
        if (cacheFile.exists()) return cacheFile.readBytes()
        if (miss.exists()) {
            if (finalMissing) return null
            miss.delete() // saved by an older version for a day that is recent: ask again
        }
        cacheFile.parentFile.mkdirs()
        return try {
            val b = fetch(url, headers, gapMs)
            cacheFile.writeBytes(b)
            b
        } catch (e: Missing) {
            if (finalMissing) miss.writeText("")
            null
        }
    }

    fun nseApi(
        cacheFile: File,
        path: String,
    ): ByteArray? {
        if (!cacheFile.exists() && !nseWarm) {
            runCatching { fetch("https://www.nseindia.com/", mapOf("Accept" to "text/html"), 800) }
            nseWarm = true
        }
        return cached(
            cacheFile,
            "https://www.nseindia.com/api/$path",
            mapOf("Referer" to "https://www.nseindia.com/", "Accept" to "application/json"),
            gapMs = 800,
        )
    }
}
