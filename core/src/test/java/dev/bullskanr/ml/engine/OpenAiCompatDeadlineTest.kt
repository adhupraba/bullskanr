package dev.bullskanr.ml.engine

import dev.bullskanr.ml.tagger.BatchTagger
import dev.bullskanr.ml.tagger.MacroInput
import dev.bullskanr.ml.tagger.TagInput
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import java.net.InetAddress
import java.net.ServerSocket
import java.util.concurrent.atomic.AtomicInteger
import kotlin.concurrent.thread
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue

class OpenAiCompatDeadlineTest {
    private val cfg = HostedConfig("https://api.example.com/v1", "k", "m", "Example")
    private val okBody =
        """{"choices":[{"message":{"content":"{\"a\":1}"},"finish_reason":"stop"}],"usage":{"prompt_tokens":10,"completion_tokens":5}}"""

    private fun baseReq(deadlineMs: Long?) =
        GenRequest(
            systemPrompt = "sys",
            userPrompt = "user",
            jsonSchema = """{"type":"object","properties":{"a":{"type":"number"}},"required":["a"]}""",
            maxOutputTokens = 50,
            deadlineMs = deadlineMs,
        )

    private fun fakeClient(
        calls: AtomicInteger,
        vararg replies: Pair<Int, String>,
    ): OkHttpClient {
        val queue = ArrayDeque(replies.toList())
        return OkHttpClient
            .Builder()
            .addInterceptor { chain ->
                calls.incrementAndGet()
                val (code, text) = queue.removeFirst()
                Response
                    .Builder()
                    .request(chain.request())
                    .protocol(Protocol.HTTP_1_1)
                    .code(code)
                    .message("status")
                    .body(text.toResponseBody("application/json".toMediaType()))
                    .build()
            }.build()
    }

    @Test fun `already expired deadline throws before making any HTTP call`(): Unit =
        runBlocking {
            val calls = AtomicInteger(0)
            val engine = OpenAiCompatEngine(cfg, WireCaps(), fakeClient(calls, 200 to okBody))
            val ex =
                assertFailsWith<HostedException> {
                    engine.generate(baseReq(System.currentTimeMillis() - 500L))
                }
            assertEquals(HostedException.Kind.RATE_LIMIT, ex.kind)
            assertEquals(0, calls.get())
        }

    @Test fun `429 Retry-After exceeding remaining budget aborts promptly without sleeping`(): Unit =
        runBlocking {
            val calls = AtomicInteger(0)
            val errBody = """{"error":{"message":"Rate limit reached on tokens per min (TPM). Please try again in 30s."}}"""
            val engine = OpenAiCompatEngine(cfg, WireCaps(), fakeClient(calls, 429 to errBody, 200 to okBody))
            val t0 = System.nanoTime()
            val ex =
                assertFailsWith<HostedException> {
                    engine.generate(baseReq(System.currentTimeMillis() + 250L))
                }
            val elapsedMs = (System.nanoTime() - t0) / 1_000_000
            assertEquals(HostedException.Kind.RATE_LIMIT, ex.kind)
            assertEquals(1, calls.get())
            assertTrue(elapsedMs < 1_000L, "Expected prompt abort before 30s backoff, took ${elapsedMs}ms")
        }

    @Test fun `429 default backoff exceeding remaining budget aborts promptly without sleeping`(): Unit =
        runBlocking {
            val calls = AtomicInteger(0)
            val errBody = """{"error":{"message":"Requests rate limit exceeded"}}"""
            val engine = OpenAiCompatEngine(cfg, WireCaps(), fakeClient(calls, 429 to errBody, 200 to okBody))
            val t0 = System.nanoTime()
            val ex =
                assertFailsWith<HostedException> {
                    engine.generate(baseReq(System.currentTimeMillis() + 200L))
                }
            val elapsedMs = (System.nanoTime() - t0) / 1_000_000
            assertEquals(HostedException.Kind.RATE_LIMIT, ex.kind)
            assertEquals(1, calls.get())
            assertTrue(elapsedMs < 1_000L, "Expected prompt abort before 2s backoff, took ${elapsedMs}ms")
        }

    @Test fun `retry succeeds when wait fits inside deadline budget`(): Unit =
        runBlocking {
            val calls = AtomicInteger(0)
            val engine = OpenAiCompatEngine(cfg, WireCaps(), fakeClient(calls, 500 to "server error", 200 to okBody))
            val result = engine.generate(baseReq(System.currentTimeMillis() + 5_000L))
            assertEquals("{\"a\":1}", result.text)
            assertEquals(2, calls.get())
        }

    @Test fun `slow endpoint uses derived per-call callTimeout from deadline`(): Unit =
        runBlocking(Dispatchers.IO) {
            ServerSocket(0, 1, InetAddress.getByName("127.0.0.1")).use { server ->
                val accepted =
                    thread(isDaemon = true) {
                        runCatching {
                            server.accept().use { sock ->
                                Thread.sleep(10_000L)
                                sock.close()
                            }
                        }
                    }
                val localCfg = cfg.copy(baseUrl = "http://127.0.0.1:${server.localPort}/v1")
                val engine = OpenAiCompatEngine(localCfg, WireCaps(), OpenAiCompatEngine.defaultClient)
                try {
                    val t0 = System.nanoTime()
                    val ex =
                        assertFailsWith<HostedException> {
                            engine.generate(baseReq(System.currentTimeMillis() + 300L))
                        }
                    val elapsedMs = (System.nanoTime() - t0) / 1_000_000
                    assertEquals(HostedException.Kind.RATE_LIMIT, ex.kind)
                    assertTrue(elapsedMs < 4_000L, "Expected derived 1s callTimeout abort, took ${elapsedMs}ms")
                } finally {
                    accepted.interrupt()
                }
            }
        }

    @Test fun `BatchTagger forwards deadlineMs onto GenRequest`(): Unit =
        runBlocking {
            val seenDeadlines = mutableListOf<Long?>()
            val fakeEngine =
                object : LlmEngine {
                    override val description = "fake"
                    override val initSeconds = 0.0

                    override suspend fun generate(request: GenRequest): GenResult {
                        seenDeadlines += request.deadlineMs
                        return GenResult("""{"items":[]}""", 1, null, 10, 5, null, null)
                    }

                    override fun close() {}
                }
            val tagger = BatchTagger(fakeEngine)
            tagger.company(listOf(TagInput("Infosys", "INFY", "NSE", "Earnings")), deadlineMs = 123_456L)
            tagger.macro(listOf(MacroInput("Oil jumps", "", "Reuters")), deadlineMs = 789_012L)
            assertEquals(listOf<Long?>(123_456L, 789_012L), seenDeadlines)
        }
}
