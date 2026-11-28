@file:Suppress("ktlint:standard:max-line-length") // provider JSON fixtures read best on one line

package dev.bullskanr.ml.engine

import kotlinx.coroutines.runBlocking
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue

/** Each provider's model list: endpoint, filtering, errors. Split from HostedEngineTest (MISC-01). */
class HostedModelsTest {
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
}
