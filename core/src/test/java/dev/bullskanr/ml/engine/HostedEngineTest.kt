@file:Suppress("ktlint:standard:max-line-length") // provider JSON fixtures read best on one line

package dev.bullskanr.ml.engine

import dev.bullskanr.ml.tagger.BatchParser
import dev.bullskanr.ml.tagger.BatchSchemas
import dev.bullskanr.ml.tagger.BatchTagger
import dev.bullskanr.ml.tagger.EventType
import dev.bullskanr.ml.tagger.MacroInput
import dev.bullskanr.ml.tagger.MacroParse
import dev.bullskanr.ml.tagger.TagInput
import dev.bullskanr.ml.tagger.TagParse
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import okio.Buffer
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNull
import kotlin.test.assertTrue

class HostedEngineTest {
    private val req = GenRequest("sys", "user", """{"type":"object","properties":{"a":{"type":"number"}},"required":["a"]}""", 50)

    private fun body(s: String) = Json.parseToJsonElement(s).jsonObject

    @Test fun `request body per json mode`() {
        val schema = body(ChatCompletions.requestBody(req, WireCaps(), model = "m", maxTokens = 1074, reasoningEffort = "low"))
        assertEquals("m", schema["model"]!!.jsonPrimitive.content)
        assertEquals(1074, schema["max_tokens"]!!.jsonPrimitive.content.toInt())
        assertEquals("json_schema", schema["response_format"]!!.jsonObject["type"]!!.jsonPrimitive.content)
        assertEquals("low", schema["reasoning_effort"]!!.jsonPrimitive.content)
        assertEquals(0.0, schema["temperature"]!!.jsonPrimitive.content.toDouble())
        val obj = body(ChatCompletions.requestBody(req, WireCaps(jsonMode = JsonMode.OBJECT)))
        assertEquals("json_object", obj["response_format"]!!.jsonObject["type"]!!.jsonPrimitive.content)
        val prompt = body(ChatCompletions.requestBody(req, WireCaps(jsonMode = JsonMode.PROMPT)))
        assertNull(prompt["response_format"])
        assertTrue(prompt.toString().contains("matching this schema"))
    }

    @Test fun `token limit, temperature and reasoning follow the wire caps`() {
        val b =
            body(
                ChatCompletions.requestBody(
                    req,
                    WireCaps(tokenParam = TokenParam.MAX_COMPLETION_TOKENS, temperature = false),
                    maxTokens = 900,
                    reasoningEffort = "low",
                ),
            )
        assertEquals(900, b["max_completion_tokens"]!!.jsonPrimitive.content.toInt())
        assertNull(b["max_tokens"])
        assertNull(b["temperature"])
        assertEquals("low", b["reasoning_effort"]!!.jsonPrimitive.content)
        val noReasoning = body(ChatCompletions.requestBody(req, WireCaps(reasoning = false), reasoningEffort = "low"))
        assertNull(noReasoning["reasoning_effort"])
        assertNull(noReasoning["reasoning"])
        val openRouter =
            body(ChatCompletions.requestBody(req, WireCaps(), reasoningEffort = "high", reasoningStyle = ReasoningStyle.OPENROUTER))
        assertNull(openRouter["reasoning_effort"])
        assertEquals("high", openRouter["reasoning"]!!.jsonObject["effort"]!!.jsonPrimitive.content)
        val notSet = body(ChatCompletions.requestBody(req, WireCaps()))
        assertNull(notSet["reasoning_effort"])
        assertNull(notSet["reasoning"])
    }

    @Test fun `strict schema requires every property and forbids extras, recursively`() {
        val loose = """{"type":"object","properties":{"a":{"type":"array","items":{"type":"object","properties":{"x":{"type":"number"},"opt":{"type":"array","items":{"type":"string"}}},"required":["x"]}},"b":{"type":"string"}},"required":["a"]}"""
        val s = ChatCompletions.strictSchema(Json.parseToJsonElement(loose)).jsonObject
        assertEquals(listOf("a", "b"), s["required"]!!.jsonArray.map { it.jsonPrimitive.content })
        assertEquals("false", s["additionalProperties"]!!.jsonPrimitive.content)
        val item = s["properties"]!!.jsonObject["a"]!!.jsonObject["items"]!!.jsonObject
        assertEquals(listOf("x", "opt"), item["required"]!!.jsonArray.map { it.jsonPrimitive.content })
        assertEquals("false", item["additionalProperties"]!!.jsonPrimitive.content)
        // The macro batch schema has an optional "sectors" field: strict mode must still accept it.
        val macro = ChatCompletions.strictSchema(Json.parseToJsonElement(BatchSchemas.macro)).toString()
        assertTrue(macro.contains("\"required\":[\"factor\",\"direction\",\"magnitude\",\"sectors\"]"), macro)
        val sent = body(ChatCompletions.requestBody(GenRequest("s", "u", BatchSchemas.macro), WireCaps()))
        assertTrue(sent.toString().contains("\"sectors\"]"))
    }

    @Test fun `reasoning effort levels`() {
        assertNull(ReasoningEffort.NOT_SET.wire) // nothing sent: provider default
        assertEquals("xhigh", ReasoningEffort.from("XHIGH").wire)
        assertEquals("none", ReasoningEffort.from("NONE").wire)
        assertEquals("max", ReasoningEffort.from("MAX").wire)
        assertEquals(ReasoningEffort.NOT_SET, ReasoningEffort.from("bogus"))
        val ordered =
            listOf(
                ReasoningEffort.NONE,
                ReasoningEffort.MINIMAL,
                ReasoningEffort.LOW,
                ReasoningEffort.MEDIUM,
                ReasoningEffort.HIGH,
                ReasoningEffort.XHIGH,
                ReasoningEffort.MAX,
            )
        assertEquals(ordered.map { it.headroom }.sorted(), ordered.map { it.headroom })
        assertTrue(Providers.all.none { it.extraParams.containsKey("reasoning_effort") }, "presets must not force a reasoning level")
    }

    @Test fun `presets follow each provider's documented token parameter and reasoning field`() {
        assertEquals(TokenParam.MAX_COMPLETION_TOKENS, Providers.byId("openai").tokenParam)
        assertEquals(TokenParam.MAX_COMPLETION_TOKENS, Providers.byId("groq").tokenParam)
        assertEquals(TokenParam.MAX_TOKENS, Providers.byId("mistral").tokenParam)
        assertEquals(TokenParam.MAX_TOKENS, Providers.byId("cloudflare").tokenParam)
        assertEquals(ReasoningStyle.OPENROUTER, Providers.byId("openrouter").reasoningStyle)
        assertEquals(ReasoningStyle.EFFORT, Providers.byId("openai").reasoningStyle)
        assertEquals(ModelListStyle.CLOUDFLARE, Providers.byId("cloudflare").modelList)
        assertEquals(ModelListStyle.OPENROUTER, Providers.byId("openrouter").modelList)
    }

    @Test fun `wire caps adapt to the parameter the provider names`() {
        val maxTokens = "Unsupported parameter: 'max_tokens' is not supported with this model. Use 'max_completion_tokens' instead."
        assertEquals(TokenParam.MAX_COMPLETION_TOKENS, WireCaps.adapt(WireCaps(), maxTokens, reasoningSent = true)!!.tokenParam)
        val mistralExtra = """{"detail":[{"type":"extra_forbidden","loc":["body","max_completion_tokens"],"msg":"Extra inputs are not permitted"}]}"""
        assertEquals(
            TokenParam.MAX_TOKENS,
            WireCaps.adapt(WireCaps(tokenParam = TokenParam.MAX_COMPLETION_TOKENS), mistralExtra, false)!!.tokenParam,
        )
        // A limit that is merely too large is not a reason to rename the parameter.
        assertNull(WireCaps.adapt(WireCaps(), "max_tokens must be less than or equal to 32768", false))
        val temp = "Unsupported value: 'temperature' does not support 0 with this model. Only the default (1) value is supported."
        assertFalse(WireCaps.adapt(WireCaps(), temp, true)!!.temperature)
        assertFalse(WireCaps.adapt(WireCaps(), "Unrecognized request argument supplied: reasoning_effort", true)!!.reasoning)
        assertNull(WireCaps.adapt(WireCaps(), "Unrecognized request argument supplied: reasoning_effort", reasoningSent = false))
        assertEquals(JsonMode.OBJECT, WireCaps.adapt(WireCaps(), "Invalid schema for response_format 'result'", false)!!.jsonMode)
        assertEquals(
            JsonMode.OBJECT,
            WireCaps
                .adapt(
                    WireCaps(),
                    "Invalid JSON payload received. Unknown name \"additionalProperties\" at 'generation_config.response_schema'",
                    false,
                )!!
                .jsonMode,
        )
        assertNull(WireCaps.adapt(WireCaps(), "model not found", true))
        val c = WireCaps(JsonMode.OBJECT, TokenParam.MAX_COMPLETION_TOKENS, temperature = false, reasoning = true)
        assertEquals(c, WireCaps.decode(c.encode()))
        assertNull(WireCaps.decode("garbage"))
    }

    /** Fake HTTP: answers each POST with the next canned (code, body) and records the request bodies. */
    private class FakeHttp(
        vararg replies: Pair<Int, String>,
    ) {
        val queue = ArrayDeque(replies.toList())
        val sent = mutableListOf<JsonObject>()
        val urls = mutableListOf<String>()
        val client: OkHttpClient =
            OkHttpClient
                .Builder()
                .addInterceptor { chain ->
                    val r = chain.request()
                    urls += r.url.toString()
                    r.body?.let { b ->
                        val buf = Buffer()
                        b.writeTo(buf)
                        sent += Json.parseToJsonElement(buf.readUtf8()).jsonObject
                    }
                    val (code, text) = queue.removeFirst()
                    Response
                        .Builder()
                        .request(r)
                        .protocol(Protocol.HTTP_1_1)
                        .code(code)
                        .message("x")
                        .body(text.toResponseBody("application/json".toMediaType()))
                        .build()
                }.build()
    }

    private val ok = """{"choices":[{"message":{"content":"{\"a\":1}"},"finish_reason":"stop"}],"usage":{"prompt_tokens":10,"completion_tokens":5}}"""

    private fun err(msg: String) = """{"error":{"message":${Json.encodeToString(kotlinx.serialization.json.JsonPrimitive(msg))}}}"""

    private val cfg =
        HostedConfig("https://api.openai.com/v1", "k", "gpt-6-luna", "OpenAI", reasoningEffort = "low", reasoningHeadroom = 768)

    @Test fun `gpt-6-luna style errors are fixed one parameter at a time and the effort is kept`(): Unit =
        runBlocking {
            val http =
                FakeHttp(
                    400 to
                        err(
                            "Unsupported parameter: 'max_tokens' is not supported with this model. Use 'max_completion_tokens' instead.",
                        ),
                    400 to
                        err(
                            "Unsupported value: 'temperature' does not support 0 with this model. Only the default (1) value is supported.",
                        ),
                    200 to ok,
                )
            val learned = mutableListOf<WireCaps>()
            val engine = OpenAiCompatEngine(cfg, WireCaps(), http.client) { learned += it }
            assertEquals("{\"a\":1}", engine.generate(req).text)
            val last = http.sent.last()
            assertEquals(50 + 768, last["max_completion_tokens"]!!.jsonPrimitive.content.toInt())
            assertNull(last["max_tokens"])
            assertNull(last["temperature"])
            assertEquals("low", last["reasoning_effort"]!!.jsonPrimitive.content, "the user's effort must survive unrelated errors")
            assertTrue(engine.reasoningAccepted)
            assertEquals(WireCaps(JsonMode.SCHEMA, TokenParam.MAX_COMPLETION_TOKENS, temperature = false, reasoning = true), learned.last())
        }

    @Test fun `unrelated 400 is reported, not hidden by dropping the reasoning effort`(): Unit =
        runBlocking {
            val http = FakeHttp(400 to err("The model `gpt-6-lunar` does not exist"), 400 to err("The model `gpt-6-lunar` does not exist"))
            val engine = OpenAiCompatEngine(cfg, WireCaps(), http.client)
            val e = assertFailsWith<HostedException> { engine.generate(req) }
            assertEquals(HostedException.Kind.BAD_REQUEST, e.kind)
            assertTrue(e.message!!.contains("does not exist"))
            assertNull(http.sent[1]["reasoning_effort"], "one probe without the effort")
            assertTrue(engine.reasoningAccepted, "effort wasn't the problem, so it stays on")
            val noEffort = FakeHttp(400 to err("The model `x` does not exist"))
            assertFailsWith<HostedException> {
                OpenAiCompatEngine(
                    cfg.copy(reasoningEffort = null),
                    WireCaps(),
                    noEffort.client,
                ).generate(req)
            }
            assertEquals(1, noEffort.sent.size, "no effort sent, nothing to probe")
        }

    @Test fun `effort rejected without being named is found by one probe`(): Unit =
        runBlocking {
            // Cloudflare-style input validation error that doesn't say which field is wrong.
            val http =
                FakeHttp(
                    400 to """{"errors":[{"code":5006,"message":"AiError: Bad input: oneOf at '/' not met"}],"success":false}""",
                    200 to ok,
                )
            val learned = mutableListOf<WireCaps>()
            val engine = OpenAiCompatEngine(cfg, WireCaps(), http.client) { learned += it }
            assertEquals("{\"a\":1}", engine.generate(req).text)
            assertNull(http.sent[1]["reasoning_effort"])
            assertFalse(engine.reasoningAccepted)
            assertFalse(learned.single().reasoning)
        }

    @Test fun `rejected reasoning effort falls back to the provider default`(): Unit =
        runBlocking {
            val http = FakeHttp(400 to err("reasoning_effort 'xhigh' is not supported by this model"), 200 to ok)
            val engine = OpenAiCompatEngine(cfg, WireCaps(), http.client)
            engine.generate(req)
            assertNull(http.sent.last()["reasoning_effort"])
            assertFalse(engine.reasoningAccepted)
        }

    @Test fun `alternating parameter errors stop instead of looping`(): Unit =
        runBlocking {
            val both = err("Unsupported parameter: 'max_tokens' or 'max_completion_tokens' is not supported")
            val http = FakeHttp(400 to both, 400 to both, 400 to both, 400 to both)
            assertFailsWith<HostedException> { OpenAiCompatEngine(cfg, WireCaps(), http.client).generate(req) }
            assertTrue(http.sent.size <= 3, "sent ${http.sent.size}")
        }

    @Test fun `reasoning that uses up the budget gets one retry with more room`(): Unit =
        runBlocking {
            val empty = """{"choices":[{"message":{"content":""},"finish_reason":"length"}]}"""
            val http = FakeHttp(200 to empty, 200 to ok)
            OpenAiCompatEngine(cfg, WireCaps(tokenParam = TokenParam.MAX_COMPLETION_TOKENS), http.client).generate(req)
            val first =
                http.sent[0]["max_completion_tokens"]!!
                    .jsonPrimitive.content
                    .toInt()
            assertEquals(
                first * 2,
                http.sent[1]["max_completion_tokens"]!!
                    .jsonPrimitive.content
                    .toInt(),
            )
            val stuck = FakeHttp(200 to empty, 200 to empty)
            assertFailsWith<HostedException> { OpenAiCompatEngine(cfg, WireCaps(), stuck.client).generate(req) }
        }

    @Test fun `parses content and usage, including content parts, thinking chunks and think tags`() {
        val p =
            ChatCompletions.parseResponse(
                """{"choices":[{"message":{"role":"assistant","content":"{\"a\":1}"},"finish_reason":"stop"}],"usage":{"prompt_tokens":120,"completion_tokens":30}}""",
            )
        assertEquals("{\"a\":1}", p.content)
        assertEquals(120, p.promptTokens)
        assertEquals(30, p.completionTokens)
        val parts =
            ChatCompletions.parseResponse(
                """{"choices":[{"message":{"content":[{"type":"text","text":"hi "},{"type":"text","text":"there"}]}}]}""",
            )
        assertEquals("hi there", parts.content)
        // Mistral reasoning models: content is a list with a "thinking" chunk first.
        val mistral =
            ChatCompletions.parseResponse(
                """{"choices":[{"message":{"content":[{"type":"thinking","thinking":[{"type":"text","text":"{\"no\":1}"}]},{"type":"text","text":"{\"a\":1}"}]}}]}""",
            )
        assertEquals("{\"a\":1}", mistral.content)
        // Groq "raw" reasoning format and self-hosted reasoning models put thinking in <think> tags.
        val think =
            ChatCompletions.parseResponse(
                """{"choices":[{"message":{"content":"<think>maybe {\"a\":0}</think>\n{\"a\":1}"}}]}""",
            )
        assertEquals("{\"a\":1}", think.content)
    }

    @Test fun `error classification`() {
        assertEquals(HostedException.Kind.AUTH, HostedErrors.classify(401, "Invalid API key"))
        assertEquals(
            HostedException.Kind.QUOTA,
            HostedErrors.classify(429, "you have used up your daily free allocation of 10,000 neurons"),
        )
        assertEquals(HostedException.Kind.RATE_LIMIT, HostedErrors.classify(429, "Rate limit reached, try again in 2s"))
        assertEquals(HostedException.Kind.BAD_REQUEST, HostedErrors.classify(400, "response_format json_schema not supported"))
        assertTrue(HostedErrors.mentionsJsonFormat("response_format json_schema not supported"))
        assertEquals("bad thing", HostedErrors.errorMessage("""{"error":{"message":"bad thing"}}"""))
        assertEquals("cf error", HostedErrors.errorMessage("""{"errors":[{"code":4006,"message":"cf error"}],"success":false}"""))
        assertEquals("Invalid API Key", HostedErrors.errorMessage("""{"detail":"Invalid API Key"}"""))
    }

    @Test fun `used-up usage is told apart from a short rate limit`() {
        fun kind(
            code: Int,
            msg: String,
        ) = HostedErrors.classify(code, msg)
        val q = HostedException.Kind.QUOTA
        val r = HostedException.Kind.RATE_LIMIT
        // OpenAI out of credits (429 insufficient_quota) vs. a per-minute limit.
        assertEquals(q, kind(429, "You exceeded your current quota, please check your plan and billing details."))
        assertEquals(
            r,
            kind(
                429,
                "Rate limit reached for gpt-6-luna in organization org-x on tokens per min (TPM): Limit 30000, Used 29000, Requested 2000. Please try again in 1.2s.",
            ),
        )
        // Groq: daily token cap vs. per-minute.
        assertEquals(
            q,
            kind(
                429,
                "Rate limit reached for model `llama-3.3-70b-versatile` on tokens per day (TPD): Limit 100000, Used 99785, Requested 1043. Please try again in 12m6.336s.",
            ),
        )
        assertEquals(
            r,
            kind(
                429,
                "Rate limit reached for model `llama-3.3-70b-versatile` on tokens per minute (TPM): Limit 12000, Used 11000, Requested 2000. Please try again in 7.66s.",
            ),
        )
        // OpenRouter free models: per-day vs. per-minute.
        assertEquals(q, kind(429, "Rate limit exceeded: free-models-per-day. Add 10 credits to unlock 1000 free model requests per day"))
        assertEquals(r, kind(429, "Rate limit exceeded: free-models-per-min."))
        // Gemini says "quota" for both; a short retry hint means per-minute.
        assertEquals(r, kind(429, "You exceeded your current quota, please check your plan and billing details. Please retry in 33.6s."))
        assertEquals(q, kind(429, "You exceeded your current quota, please check your plan and billing details."))
        // Cloudflare daily neurons, Mistral monthly tokens, payment required, plain 429 with a long wait.
        assertEquals(q, kind(429, "you have used up your daily free allocation of 10,000 neurons"))
        assertEquals(q, kind(429, "Tokens per month limit exceeded"))
        assertEquals(q, kind(402, "Insufficient credits"))
        assertEquals(q, HostedErrors.classify(429, "Too many requests", retryAfterMs = 3_600_000))
        assertEquals(r, kind(429, "Requests rate limit exceeded"))
    }

    @Test fun `retry hints are read from the message`() {
        assertEquals(1_200L, HostedErrors.retryHintMs("Please try again in 1.2s."))
        assertEquals(86_400L, HostedErrors.retryHintMs("Please try again in 1m26.4s"))
        assertEquals(20L, HostedErrors.retryHintMs("try again in 20ms"))
        assertEquals(7_200_000L + 180_000L, HostedErrors.retryHintMs("Retry in 2h3m"))
        assertEquals(30_000L, HostedErrors.retryHintMs("please retry after 30 seconds"))
        assertNull(HostedErrors.retryHintMs("Rate limit reached"))
    }

    @Test fun `used-up usage fails at once, a short rate limit is waited out`(): Unit =
        runBlocking {
            val out = FakeHttp(429 to err("You exceeded your current quota, please check your plan and billing details."))
            val e = assertFailsWith<HostedException> { OpenAiCompatEngine(cfg, WireCaps(), out.client).generate(req) }
            assertEquals(HostedException.Kind.QUOTA, e.kind)
            assertEquals(1, out.sent.size) // no retries burnt on an empty account
            val brief = FakeHttp(429 to err("Rate limit reached on tokens per min (TPM). Please try again in 10ms."), 200 to ok)
            assertEquals("{\"a\":1}", OpenAiCompatEngine(cfg, WireCaps(), brief.client).generate(req).text)
            assertEquals(2, brief.sent.size)
        }

    // ── model lists ──

    @Test fun `openai-style model lists keep only chat models`() {
        val openai = """{"object":"list","data":[{"id":"gpt-6-luna","object":"model"},{"id":"text-embedding-3-small"},{"id":"whisper-1"},{"id":"tts-1-hd"},{"id":"dall-e-3"},{"id":"gpt-image-1"},{"id":"omni-moderation-latest"},{"id":"gpt-4o-realtime-preview"},{"id":"gpt-4o-mini-transcribe"},{"id":"gpt-4.1"},{"id":"davinci-002"}]}"""
        assertEquals(listOf("gpt-4.1", "gpt-6-luna"), HostedModels.parseOpenAi(openai))
        // Groq marks retired models inactive and lists speech/guard models alongside chat ones.
        val groq = """{"object":"list","data":[{"id":"openai/gpt-oss-120b","active":true},{"id":"old-model","active":false},{"id":"whisper-large-v3"},{"id":"meta-llama/llama-guard-4-12b"},{"id":"canopylabs/orpheus-v1-english"}]}"""
        assertEquals(listOf("openai/gpt-oss-120b"), HostedModels.parseOpenAi(groq))
        // Gemini returns "models/…" ids; chat completions takes the bare id.
        val gemini = """{"object":"list","data":[{"id":"models/gemini-3.5-flash-lite"},{"id":"models/gemini-embedding-2"},{"id":"models/imagen-4.0-generate-001"},{"id":"models/veo-3.0-generate-001"},{"id":"models/gemini-2.5-flash-preview-tts"},{"id":"models/aqa"}]}"""
        assertEquals(listOf("gemini-3.5-flash-lite"), HostedModels.parseOpenAi(gemini))
        // Mistral says which models chat.
        val mistral = """{"object":"list","data":[{"id":"mistral-small-latest","capabilities":{"completion_chat":true}},{"id":"mistral-ocr-latest","capabilities":{"completion_chat":false,"ocr":true}},{"id":"mistral-embed","capabilities":{"completion_chat":false}}]}"""
        assertEquals(listOf("mistral-small-latest"), HostedModels.parseOpenAi(mistral))
    }

    @Test fun `cloudflare model search keeps text generation models`() {
        val page = """{"success":true,"result":[{"id":"u1","name":"@cf/openai/gpt-oss-120b","task":{"name":"Text Generation"}},{"id":"u2","name":"@cf/baai/bge-m3","task":{"name":"Text Embeddings"}},{"id":"u3","name":"@cf/meta/llama-3.3-70b-instruct-fp8-fast","task":{"name":"Text Generation"}}],"errors":[],"messages":[]}"""
        val (ids, count) = HostedModels.parseCloudflare(page)
        assertEquals(listOf("@cf/meta/llama-3.3-70b-instruct-fp8-fast", "@cf/openai/gpt-oss-120b"), ids)
        assertEquals(3, count)
        assertEquals(
            "https://api.cloudflare.com/client/v4/accounts/abc/ai/models/search?per_page=100&page=2",
            HostedModels.cloudflareSearchUrl("https://api.cloudflare.com/client/v4/accounts/abc/ai/v1", 2),
        )
    }

    @Test fun `model listing uses each provider's endpoint and surfaces errors`(): Unit =
        runBlocking {
            val cf = FakeHttp(200 to """{"success":true,"result":[{"name":"@cf/openai/gpt-oss-120b","task":{"name":"Text Generation"}}]}""")
            assertEquals(
                listOf("@cf/openai/gpt-oss-120b"),
                HostedModels.list(ModelListStyle.CLOUDFLARE, "https://api.cloudflare.com/client/v4/accounts/abc/ai/v1", "k", cf.client),
            )
            assertTrue(cf.urls.single().contains("/ai/models/search"), cf.urls.toString())
            val or = FakeHttp(200 to """{"data":[{"id":"openrouter/free"}]}""")
            HostedModels.list(ModelListStyle.OPENROUTER, "https://openrouter.ai/api/v1", "k", or.client)
            assertEquals("https://openrouter.ai/api/v1/models?output_modalities=text", or.urls.single())
            val bad = FakeHttp(401 to """{"error":{"message":"Incorrect API key provided"}}""")
            val e =
                assertFailsWith<HostedException> { HostedModels.list(ModelListStyle.OPENAI, "https://api.openai.com/v1", "k", bad.client) }
            assertEquals(HostedException.Kind.AUTH, e.kind)
            assertTrue(e.message!!.contains("Incorrect API key"))
        }

    // ── batching (unchanged) ──

    @Test fun `batch schema adds id and wraps items`() {
        val s = Json.parseToJsonElement(BatchSchemas.company).jsonObject
        val item = s["properties"]!!.jsonObject["items"]!!.jsonObject["items"]!!.jsonObject
        assertTrue(item["properties"]!!.jsonObject.containsKey("id"))
        assertTrue(item["required"].toString().contains("\"id\""))
        assertTrue(
            Json
                .parseToJsonElement(BatchSchemas.macro)
                .jsonObject
                .toString()
                .contains("factors"),
        )
        assertIs<JsonArray>(item["required"])
    }

    @Test fun `batch parser tolerates junk and bare arrays`() {
        val raw = "Sure!\n{\"items\":[{\"id\":0,\"sentiment\":0.5,\"materiality\":0.4,\"event_type\":\"order_win\",\"credibility\":0.8},{\"id\":1,\"sentiment\":-0.6,\"materiality\":0.7,\"event_type\":\"results\",\"credibility\":0.9}]}"
        assertEquals(listOf(0, 1), BatchParser.items(raw).map { it.first })
        assertEquals(listOf(3), BatchParser.items("""[{"id":3,"x":1}]""").map { it.first })
    }

    /** Fake engine that answers batches, skipping one item, to check index mapping. */
    private class Fake(
        private val reply: String,
    ) : LlmEngine {
        override val description = "fake"
        override val initSeconds = 0.0

        override suspend fun generate(request: GenRequest) = GenResult(reply, 1, null, 100, 20, null, null)

        override fun close() {}
    }

    @Test fun `batch tagger maps results by index and reports missing items`(): Unit =
        runBlocking {
            val reply = """{"items":[{"id":1,"sentiment":-0.7,"materiality":0.8,"event_type":"regulatory_action","credibility":0.95},{"id":9,"sentiment":1,"materiality":1,"event_type":"other","credibility":1}]}"""
            val r = BatchTagger(Fake(reply)).company(listOf(TagInput("A", "A", "x", "t0"), TagInput("B", "B", "x", "t1")))
            assertEquals(setOf(1), r.byIndex.keys) // id 0 missing, id 9 out of range ignored
            assertEquals(EventType.REGULATORY_ACTION, assertIs<TagParse.Ok>(r.byIndex.getValue(1)).tag.eventType)
            val m =
                BatchTagger(
                    Fake(
                        """{"items":[{"id":0,"factors":[{"factor":"crude_oil","direction":1,"magnitude":0.7,"sectors":[]}],"persistence":"transient","credibility":0.9,"india_relevance":0.8}]}""",
                    ),
                ).macro(listOf(MacroInput("Oil spikes", "", "Reuters")))
            assertIs<MacroParse.Ok>(m.byIndex.getValue(0))
        }
}
