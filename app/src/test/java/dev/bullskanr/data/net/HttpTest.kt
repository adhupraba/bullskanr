package dev.bullskanr.data.net

import dev.bullskanr.ml.engine.awaitResponse
import dev.bullskanr.ml.engine.readBytesBounded
import dev.bullskanr.ml.engine.readTextBounded
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import okhttp3.Cookie
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.ResponseBody
import okio.Buffer
import okio.BufferedSource
import java.io.IOException
import java.net.InetAddress
import java.net.ServerSocket
import java.util.concurrent.TimeUnit
import kotlin.concurrent.thread
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class HttpTest {
    // ── SEC-01: HttpStatusException ──

    @Test fun `HttpStatusException strips query parameters, fragments, and userinfo from message and url`() {
        val newsData = HttpStatusException(401, "https://newsdata.io/api/1/latest?apikey=secret&country=in")
        val msg = newsData.message.orEmpty()
        assertFalse(msg.contains("apikey"), "Message leaked param name: $msg")
        assertFalse(msg.contains("secret"), "Message leaked secret value: $msg")
        assertTrue(msg.contains("HTTP 401 for https://newsdata.io/api/1/latest"), msg)
        assertEquals("https://newsdata.io/api/1/latest", newsData.url)

        val marketaux =
            HttpStatusException(
                429,
                "https://user:topsecret@api.marketaux.com/v1/news/all?search=TCS&api_token=tok123#frag",
            )
        val mMsg = marketaux.message.orEmpty()
        assertFalse(mMsg.contains("user"), mMsg)
        assertFalse(mMsg.contains("topsecret"), mMsg)
        assertFalse(mMsg.contains("api_token"), mMsg)
        assertFalse(mMsg.contains("tok123"), mMsg)
        assertFalse(mMsg.contains("frag"), mMsg)
        assertEquals("https://api.marketaux.com/v1/news/all", marketaux.url)
    }

    @Test fun `HttpStatusException caps sanitized URL in message to 120 chars`() {
        val longPath = "a".repeat(150)
        val ex = HttpStatusException(500, "https://example.com/$longPath?apikey=secret")
        assertEquals("HTTP 500 for https://example.com/${"a".repeat(100)}", ex.message)
        assertFalse(ex.message.orEmpty().contains("secret"))
    }

    // ── SEC-11: MemoryCookieJar ──

    @Test fun `rbi org in cookies are not sent to other org in`() {
        val jar = Http.MemoryCookieJar()
        val rbiRoot = "https://rbi.org.in/".toHttpUrl()
        val rbiWww = "https://www.rbi.org.in/pressreleases_rss.xml".toHttpUrl()
        val other = "https://other.org.in/".toHttpUrl()
        val evil = "https://evilrbi.org.in/".toHttpUrl()

        val domainCookie =
            Cookie
                .Builder()
                .name("rbi_dom")
                .value("1")
                .domain("rbi.org.in")
                .path("/")
                .build()
        val hostCookie =
            Cookie
                .Builder()
                .name("rbi_host")
                .value("2")
                .hostOnlyDomain("rbi.org.in")
                .path("/")
                .build()
        jar.saveFromResponse(rbiWww, listOf(domainCookie))
        jar.saveFromResponse(rbiRoot, listOf(hostCookie))

        assertEquals(listOf("rbi_dom", "rbi_host"), jar.loadForRequest(rbiRoot).map { it.name })
        assertEquals(listOf("rbi_dom"), jar.loadForRequest(rbiWww).map { it.name })
        assertTrue(jar.loadForRequest(other).isEmpty())
        assertTrue(jar.loadForRequest(evil).isEmpty())
    }

    @Test fun `www nseindia com cookies are not sent to evilnseindia com`() {
        val jar = Http.MemoryCookieJar()
        val nseWww = "https://www.nseindia.com/".toHttpUrl()
        val nseArchives = "https://nsearchives.nseindia.com/corporate/xbrl/test.xml".toHttpUrl()
        val evilSuffix = "https://evilnseindia.com/".toHttpUrl()
        val evilSub = "https://nseindia.com.evil.com/".toHttpUrl()

        val domainCookie =
            Cookie
                .Builder()
                .name("nsit")
                .value("abc")
                .domain("nseindia.com")
                .path("/")
                .build()
        val hostCookie =
            Cookie
                .Builder()
                .name("bm_sv")
                .value("xyz")
                .hostOnlyDomain("www.nseindia.com")
                .path("/")
                .build()
        jar.saveFromResponse(nseWww, listOf(domainCookie, hostCookie))

        assertEquals(setOf("nsit", "bm_sv"), jar.loadForRequest(nseWww).map { it.name }.toSet())
        assertEquals(listOf("nsit"), jar.loadForRequest(nseArchives).map { it.name })
        assertTrue(jar.loadForRequest(evilSuffix).isEmpty())
        assertTrue(jar.loadForRequest(evilSub).isEmpty())
    }

    @Test fun `host-only cookies are only sent to the exact origin host`() {
        val jar = Http.MemoryCookieJar()
        val origin = "https://www.nseindia.com/".toHttpUrl()
        val parent = "https://nseindia.com/".toHttpUrl()
        val child = "https://sub.www.nseindia.com/".toHttpUrl()

        val cookie = Cookie.parse(origin, "sid=only-www; Path=/")!!
        jar.saveFromResponse(origin, listOf(cookie))

        assertEquals(listOf("sid"), jar.loadForRequest(origin).map { it.name })
        assertTrue(jar.loadForRequest(parent).isEmpty())
        assertTrue(jar.loadForRequest(child).isEmpty())
    }

    @Test fun `path attribute enforces path segment boundary and longest path wins ordering`() {
        val jar = Http.MemoryCookieJar()
        val apiUrl = "https://www.nseindia.com/api/corporate-announcements".toHttpUrl()
        val exactApi = "https://www.nseindia.com/api".toHttpUrl()
        val siblingPrefix = "https://www.nseindia.com/apiv2/test".toHttpUrl()
        val root = "https://www.nseindia.com/".toHttpUrl()

        val rootCookie = Cookie.parse(root, "root_c=1; Path=/")!!
        val apiCookie = Cookie.parse(apiUrl, "api_c=2; Path=/api")!!
        jar.saveFromResponse(root, listOf(rootCookie))
        jar.saveFromResponse(apiUrl, listOf(apiCookie))

        assertEquals(listOf("api_c", "root_c"), jar.loadForRequest(apiUrl).map { it.name })
        assertEquals(listOf("api_c", "root_c"), jar.loadForRequest(exactApi).map { it.name })
        assertEquals(listOf("root_c"), jar.loadForRequest(siblingPrefix).map { it.name })
        assertEquals(listOf("root_c"), jar.loadForRequest(root).map { it.name })
    }

    @Test fun `secure cookies are only sent over https`() {
        val jar = Http.MemoryCookieJar()
        val httpsUrl = "https://www.nseindia.com/api/test".toHttpUrl()
        val httpUrl = "http://www.nseindia.com/api/test".toHttpUrl()

        val secureCookie = Cookie.parse(httpsUrl, "sec=1; Path=/; Secure")!!
        val plainCookie = Cookie.parse(httpsUrl, "plain=2; Path=/")!!
        jar.saveFromResponse(httpsUrl, listOf(secureCookie, plainCookie))

        assertEquals(setOf("sec", "plain"), jar.loadForRequest(httpsUrl).map { it.name }.toSet())
        assertEquals(listOf("plain"), jar.loadForRequest(httpUrl).map { it.name })
    }

    @Test fun `cookies replace matching name-domain-path and prune expired entries`() {
        var now = 1_000_000L
        val jar = Http.MemoryCookieJar { now }
        val url = "https://www.nseindia.com/api/test".toHttpUrl()
        val otherPath = "https://www.nseindia.com/other".toHttpUrl()

        val c1 =
            Cookie
                .Builder()
                .name("sid")
                .value("v1")
                .hostOnlyDomain("www.nseindia.com")
                .path("/api")
                .expiresAt(now + 10_000L)
                .build()
        val cOtherPath =
            Cookie
                .Builder()
                .name("sid")
                .value("v_root")
                .hostOnlyDomain("www.nseindia.com")
                .path("/")
                .expiresAt(now + 20_000L)
                .build()
        jar.saveFromResponse(url, listOf(c1, cOtherPath))
        assertEquals(mapOf("/api" to "v1", "/" to "v_root"), jar.loadForRequest(url).associate { it.path to it.value })

        // Updating same (name, domain, path) replaces value without touching other paths.
        val c1Updated =
            Cookie
                .Builder()
                .name("sid")
                .value("v2")
                .hostOnlyDomain("www.nseindia.com")
                .path("/api")
                .expiresAt(now + 10_000L)
                .build()
        jar.saveFromResponse(url, listOf(c1Updated))
        assertEquals(mapOf("/api" to "v2", "/" to "v_root"), jar.loadForRequest(url).associate { it.path to it.value })

        // Advancing clock past c1Updated's expiry prunes it while keeping cOtherPath.
        now += 10_000L
        assertEquals(listOf("v_root"), jar.loadForRequest(url).map { it.value })
        assertEquals(listOf("v_root"), jar.loadForRequest(otherPath).map { it.value })

        // Max-Age=0 deletes the remaining matching cookie immediately.
        val deleteRoot = Cookie.parse(otherPath, "sid=; Path=/; Max-Age=0")!!
        jar.saveFromResponse(otherPath, listOf(deleteRoot))
        assertTrue(jar.loadForRequest(url).isEmpty())
    }

    // ── SEC-05 & RUN-13: bounded reads, callTimeout, cancellable awaitResponse ──

    private fun streamingBody(
        payload: ByteArray,
        declaredLength: Long = -1L,
        contentType: String = "text/plain; charset=utf-8",
    ): ResponseBody =
        object : ResponseBody() {
            override fun contentType() = contentType.toMediaType()

            override fun contentLength() = declaredLength

            override fun source(): BufferedSource = Buffer().write(payload)
        }

    @Test fun `Http client configures 90s overall callTimeout`() {
        assertEquals(90_000, Http.client.callTimeoutMillis)
    }

    @Test fun `readBytesBounded and readTextBounded allow exact limit and reject oversized chunked bodies`(): Unit =
        runBlocking {
            val exact = "hello-world".toByteArray(Charsets.UTF_8)
            assertContentEquals(exact, readBytesBounded(streamingBody(exact, -1L), exact.size.toLong()))
            assertEquals("hello-world", readTextBounded(streamingBody(exact, -1L), exact.size.toLong()))

            val overBytes = ByteArray(20_000) { 'a'.code.toByte() }
            val exBytes =
                assertFailsWith<IOException> {
                    readBytesBounded(streamingBody(overBytes, -1L), 10_000L)
                }
            assertTrue(exBytes.message.orEmpty().contains("exceeded 10000 bytes"))

            val exText =
                assertFailsWith<IOException> {
                    readTextBounded(streamingBody(overBytes, -1L), 10_000L)
                }
            assertTrue(exText.message.orEmpty().contains("exceeded 10000 bytes"))

            val exDeclared =
                assertFailsWith<IOException> {
                    readBytesBounded(streamingBody(byteArrayOf(1), declaredLength = 50_000L), 10_000L)
                }
            assertTrue(exDeclared.message.orEmpty().contains("exceeded 10000 bytes"))
        }

    @Test fun `Http fetchString and fetchBytes enforce maxBytes over HTTP`(): Unit =
        runBlocking(Dispatchers.IO) {
            val body = "x".repeat(2_048)
            ServerSocket(0, 4, InetAddress.getByName("127.0.0.1")).use { server ->
                val worker =
                    thread(isDaemon = true) {
                        repeat(2) {
                            runCatching {
                                server.accept().use { sock ->
                                    val header =
                                        "HTTP/1.1 200 OK\r\nContent-Length: ${body.length}\r\nConnection: close\r\n\r\n$body"
                                    sock.getOutputStream().write(header.toByteArray(Charsets.UTF_8))
                                    sock.getOutputStream().flush()
                                }
                            }
                        }
                    }
                try {
                    val url = "http://127.0.0.1:${server.localPort}/large"
                    val shortClient =
                        Http.client
                            .newBuilder()
                            .callTimeout(5, TimeUnit.SECONDS)
                            .build()
                    assertFailsWith<IOException> {
                        Http.fetchString(shortClient, url, maxBytes = 1_024L)
                    }
                    assertFailsWith<IOException> {
                        Http.fetchBytes(shortClient, url, maxBytes = 1_024L)
                    }
                } finally {
                    worker.interrupt()
                }
            }
        }

    @Test fun `callTimeout aborts slow trickle or stalled response with IOException`(): Unit =
        runBlocking(Dispatchers.IO) {
            ServerSocket(0, 1, InetAddress.getByName("127.0.0.1")).use { server ->
                val worker =
                    thread(isDaemon = true) {
                        runCatching {
                            server.accept().use { sock ->
                                Thread.sleep(10_000L)
                                sock.close()
                            }
                        }
                    }
                try {
                    val timedClient =
                        OkHttpClient
                            .Builder()
                            .callTimeout(300, TimeUnit.MILLISECONDS)
                            .readTimeout(30, TimeUnit.SECONDS)
                            .build()
                    val t0 = System.nanoTime()
                    assertFailsWith<IOException> {
                        Http.fetchString(timedClient, "http://127.0.0.1:${server.localPort}/slow")
                    }
                    val elapsedMs = (System.nanoTime() - t0) / 1_000_000
                    assertTrue(elapsedMs < 3_000L, "Expected callTimeout to abort promptly, took ${elapsedMs}ms")
                } finally {
                    worker.interrupt()
                }
            }
        }

    @Test fun `awaitResponse cancels in-flight call immediately on coroutine cancellation`(): Unit =
        runBlocking(Dispatchers.IO) {
            ServerSocket(0, 1, InetAddress.getByName("127.0.0.1")).use { server ->
                val worker =
                    thread(isDaemon = true) {
                        runCatching {
                            server.accept().use { sock ->
                                Thread.sleep(10_000L)
                                sock.close()
                            }
                        }
                    }
                try {
                    val longClient =
                        OkHttpClient
                            .Builder()
                            .callTimeout(30, TimeUnit.SECONDS)
                            .readTimeout(30, TimeUnit.SECONDS)
                            .build()
                    val call = longClient.newCall(Request.Builder().url("http://127.0.0.1:${server.localPort}/hang").build())
                    val job = async { call.awaitResponse().use { it.body.string() } }
                    delay(100L)
                    val t0 = System.nanoTime()
                    job.cancel()
                    assertFailsWith<CancellationException> { job.await() }
                    val elapsedMs = (System.nanoTime() - t0) / 1_000_000
                    assertTrue(elapsedMs < 1_000L, "Expected fast cancellation, took ${elapsedMs}ms")
                    assertTrue(call.isCanceled())
                } finally {
                    worker.interrupt()
                }
            }
        }
}
