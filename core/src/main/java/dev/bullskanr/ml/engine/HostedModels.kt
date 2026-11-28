package dev.bullskanr.ml.engine

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonPrimitive
import okhttp3.OkHttpClient
import okhttp3.Request

/** Lists a provider's chat models so the user can pick one instead of typing an id. Needs only the base URL and key. */
object HostedModels {
    private val json = Json { ignoreUnknownKeys = true }
    private const val CF_PER_PAGE = 100
    private const val CF_MAX_PAGES = 10

    /** Ids of models that can't chat (embeddings, speech, images, video, moderation, guards, legacy completions). */
    private val nonChat =
        Regex(
            "embed|tts|whisper|transcri|dall-e|imagen|veo-|sora|moderation|realtime|audio|speech|rerank|guard|orpheus|" +
                "playai|lyria|\\baqa\\b|davinci|babbage|gpt-image|-image\\b|-image-",
        )

    /** Sorted chat-model ids. Throws [HostedException] (with the provider's message) when the request fails. */
    suspend fun list(
        style: ModelListStyle,
        baseUrl: String,
        apiKey: String,
        client: OkHttpClient = OpenAiCompatEngine.defaultClient,
    ): List<String> =
        withContext(Dispatchers.IO) {
            val base = baseUrl.trimEnd('/')
            when (style) {
                ModelListStyle.OPENAI -> {
                    parseOpenAi(get(client, "$base/models", apiKey))
                }

                ModelListStyle.OPENROUTER -> {
                    parseOpenAi(get(client, "$base/models?output_modalities=text", apiKey))
                }

                ModelListStyle.CLOUDFLARE -> {
                    val ids = mutableListOf<String>()
                    for (page in 1..CF_MAX_PAGES) {
                        val (pageIds, count) = parseCloudflare(get(client, cloudflareSearchUrl(base, page), apiKey))
                        ids += pageIds
                        if (count < CF_PER_PAGE) break
                    }
                    ids.distinct().sorted()
                }
            }
        }

    /** Workers AI's OpenAI-compatible base ends in /ai/v1, which has no GET /models; the model search lives at /ai/models/search. */
    fun cloudflareSearchUrl(
        baseUrl: String,
        page: Int,
    ): String = baseUrl.trimEnd('/').removeSuffix("/v1") + "/models/search?per_page=$CF_PER_PAGE&page=$page"

    fun isChatModel(id: String) = !nonChat.containsMatchIn(id.lowercase())

    /** `{"data":[{"id":…}]}` as returned by OpenAI, Groq, Gemini, OpenRouter, Mistral and most self-hosted servers. */
    fun parseOpenAi(body: String): List<String> {
        val data = (json.parseToJsonElement(body) as? JsonObject)?.get("data") as? JsonArray ?: return emptyList()
        return data
            .mapNotNull { el ->
                val m = el as? JsonObject ?: return@mapNotNull null
                if (m["active"]?.jsonPrimitive?.booleanOrNull == false) return@mapNotNull null // Groq: retired
                val chat = (m["capabilities"] as? JsonObject)?.get("completion_chat")?.jsonPrimitive?.booleanOrNull
                if (chat == false) return@mapNotNull null // Mistral: embed/OCR/moderation
                m["id"]?.jsonPrimitive?.contentOrNull?.removePrefix("models/") // Gemini lists "models/<id>"
            }.filter(::isChatModel)
            .distinct()
            .sorted()
    }

    /** Cloudflare model search: `{"result":[{"name":"@cf/…","task":{"name":"Text Generation"}}]}`. Returns (ids, raw count). */
    fun parseCloudflare(body: String): Pair<List<String>, Int> {
        val result = (json.parseToJsonElement(body) as? JsonObject)?.get("result") as? JsonArray ?: return emptyList<String>() to 0
        val ids =
            result.mapNotNull { el ->
                val m = el as? JsonObject ?: return@mapNotNull null
                val task = (m["task"] as? JsonObject)?.get("name")?.jsonPrimitive?.contentOrNull
                if (task != null && !task.contains("text generation", ignoreCase = true)) return@mapNotNull null
                m["name"]?.jsonPrimitive?.contentOrNull
            }
        return ids.distinct().sorted() to result.size
    }

    private suspend fun get(
        client: OkHttpClient,
        url: String,
        apiKey: String,
    ): String =
        HostedErrors.execute(
            client,
            Request
                .Builder()
                .url(url)
                .header("Authorization", "Bearer $apiKey")
                .get()
                .build(),
        )
}
