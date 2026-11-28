@file:Suppress("ktlint:standard:max-line-length") // provider JSON fixtures read best on one line

package dev.bullskanr.ml.engine

import dev.bullskanr.ml.engine.HostedException.Kind
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.jsonPrimitive
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** Batch 4 (LLM-01, 02, 04, 07, 08, 09): what the hosted engine makes of odd replies and errors. */
class HostedRepliesTest {
    private val req = GenRequest("sys", "user", """{"type":"object","properties":{"a":{"type":"number"}},"required":["a"]}""", 50)
    private val cfg = HostedConfig("https://api.openai.com/v1", "k", "m", "OpenAI", reasoningEffort = "low", reasoningHeadroom = 0)

    private fun kindOf(raw: String) = assertFailsWith<HostedException> { ChatCompletions.parseResponse(raw) }.kind

    @Test fun `LLM-02 a 200 without an answer is an error, not a blank answer`() {
        assertEquals(Kind.SERVER, kindOf("""{"id":"x","object":"chat.completion","choices":[]}"""))
        assertEquals(Kind.SERVER, kindOf("""{"id":"x"}"""))
        // OpenRouter upstream failures: an error object at the top level or inside the choice, classified by its code.
        assertEquals(Kind.SERVER, kindOf("""{"error":{"code":502,"message":"Upstream provider returned an error"}}"""))
        assertEquals(
            Kind.SERVER,
            kindOf(
                """{"choices":[{"error":{"code":502,"message":"Provider returned error"},"finish_reason":"error","message":{"role":"assistant","content":""}}]}""",
            ),
        )
        assertEquals(Kind.QUOTA, kindOf("""{"error":{"code":429,"message":"Rate limit exceeded: free-models-per-day"}}"""))
        assertEquals(Kind.SERVER, kindOf("""{"error":"overloaded"}"""))
        // A filtered answer parses (blank) and keeps its finish reason; the engine decides what it means.
        val filtered = ChatCompletions.parseResponse("""{"choices":[{"message":{"content":null},"finish_reason":"content_filter"}]}""")
        assertEquals("", filtered.content)
        assertEquals("content_filter", filtered.finishReason)
        // "error": null is no error.
        assertEquals(
            "{}",
            ChatCompletions.parseResponse("""{"error":null,"choices":[{"message":{"content":"{}"},"finish_reason":"stop"}]}""").content,
        )
    }

    @Test fun `LLM-07 an HTML page or an odd shape becomes a classified error`() {
        assertEquals(Kind.SERVER, kindOf("<html><body>502 Bad Gateway</body></html>"))
        assertEquals(Kind.SERVER, kindOf("""[{"choices":[]}]"""))
        assertEquals(Kind.SERVER, kindOf("""{"choices":[{"message":{"content":[{"type":{"odd":1},"text":"x"}]}}]}"""))
        // An error with "message": null falls back to the body instead of throwing.
        val nullMessage = """{"error":{"message":null,"code":500}}"""
        assertEquals(nullMessage, HostedErrors.errorMessage(nullMessage))
    }

    @Test fun `LLM-02 an empty answer is retried, a filtered one is reported at once`(): Unit =
        runBlocking {
            val http = FakeHttp(200 to """{"choices":[]}""", 200 to replyBody("{\"a\":1}"))
            assertEquals("{\"a\":1}", OpenAiCompatEngine(cfg, WireCaps(), http.client).generate(req).text)
            assertEquals(2, http.sent.size)
            val filtered = FakeHttp(200 to """{"choices":[{"message":{"content":null},"finish_reason":"content_filter"}]}""")
            val e = assertFailsWith<HostedException> { OpenAiCompatEngine(cfg, WireCaps(), filtered.client).generate(req) }
            assertEquals(Kind.BLOCKED, e.kind)
            assertEquals(1, filtered.sent.size)
        }

    @Test fun `LLM-01 a cut-off answer comes back with its finish reason`(): Unit =
        runBlocking {
            val partial = """{"items":[{"id":0,"a":1},{"id":1,"""
            val http = FakeHttp(200 to replyBody(partial, finish = "length"))
            val r = OpenAiCompatEngine(cfg, WireCaps(), http.client).generate(req)
            assertTrue(r.cutOff)
            assertEquals(partial, r.text)
            assertEquals(1, http.sent.size)
        }

    @Test fun `LLM-04 a random 400 followed by success saves no lesson`(): Unit =
        runBlocking {
            // Groq's json_validate_failed is a failed sample: retried as it was, the effort never comes into it.
            val groq =
                FakeHttp(
                    400 to errorBody("Failed to generate JSON. Please adjust your prompt. See 'failed_generation' for more details."),
                    200 to replyBody("{\"a\":1}"),
                )
            val learned = mutableListOf<WireCaps>()
            val engine = OpenAiCompatEngine(cfg, WireCaps(), groq.client) { learned += it }
            assertEquals("{\"a\":1}", engine.generate(req).text)
            assertEquals("low", groq.sent[1]["reasoning_effort"]!!.jsonPrimitive.content)
            assertTrue(learned.isEmpty())
            assertTrue(engine.reasoningAccepted)
            // An unnamed 400 the probe gets past, but the original then passes too: it was random, so the effort stays on.
            val random = FakeHttp(400 to errorBody("Something went wrong"), 200 to replyBody("{\"a\":2}"), 200 to replyBody("{\"a\":3}"))
            val learnedRandom = mutableListOf<WireCaps>()
            val second = OpenAiCompatEngine(cfg, WireCaps(), random.client) { learnedRandom += it }
            assertEquals("{\"a\":3}", second.generate(req).text)
            assertNull(random.sent[1]["reasoning_effort"])
            assertEquals("low", random.sent[2]["reasoning_effort"]!!.jsonPrimitive.content)
            assertTrue(learnedRandom.isEmpty())
            assertTrue(second.reasoningAccepted)
        }

    @Test fun `LLM-08 and LLM-09 the status decides first, and too-large requests are named`() {
        assertEquals(Kind.SERVER, HostedErrors.classify(503, "insufficient capacity, please try again later"))
        assertEquals(Kind.SERVER, HostedErrors.classify(500, "quota service unavailable"))
        assertEquals(
            Kind.TOO_LARGE,
            HostedErrors.classify(
                413,
                "Request too large for model `llama-3.1-8b-instant` in organization `org_x` service tier `on_demand` on tokens per minute (TPM): Limit 6000, Requested 7363, please reduce your message size and try again.",
            ),
        )
        assertEquals(
            Kind.TOO_LARGE,
            HostedErrors.classify(
                400,
                "This model's maximum context length is 8192 tokens. However, your messages resulted in 9000 tokens. Please reduce the length of the messages.",
            ),
        )
        assertEquals(
            Kind.SERVER,
            HostedErrors.classify(400, "Failed to generate JSON. Please adjust your prompt. See 'failed_generation' for more details."),
        )
        assertEquals(Kind.BAD_REQUEST, HostedErrors.classify(400, "max_tokens must be less than or equal to 32768"))
        assertEquals(Kind.RATE_LIMIT, HostedErrors.classify(429, "Rate limit reached on tokens per minute (TPM). Please try again in 2s."))
    }

    @Test fun `LLM-09 a too-large request is not retried as it is`(): Unit =
        runBlocking {
            val http = FakeHttp(413 to errorBody("Request too large for model on tokens per minute (TPM): Limit 6000, Requested 7363"))
            val e = assertFailsWith<HostedException> { OpenAiCompatEngine(cfg, WireCaps(), http.client).generate(req) }
            assertEquals(Kind.TOO_LARGE, e.kind)
            assertEquals(1, http.sent.size)
        }
}
