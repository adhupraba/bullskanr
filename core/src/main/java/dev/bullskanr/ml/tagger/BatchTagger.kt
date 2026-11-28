package dev.bullskanr.ml.tagger

import dev.bullskanr.ml.engine.GenRequest
import dev.bullskanr.ml.engine.GenResult
import dev.bullskanr.ml.engine.LlmEngine
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive

data class MacroInput(
    val title: String,
    val body: String,
    val source: String,
)

/** Results keyed by the item's index in the request; missing keys = the model skipped that item. */
data class BatchResult<T>(
    val byIndex: Map<Int, T>,
    val gen: GenResult?,
)

/**
 * Tags many stories per request (for hosted models). Same prompts, schemas and parsers as single-item tagging,
 * so a story's tag means the same thing whichever way it was read.
 */
class BatchTagger(
    private val engine: LlmEngine,
) {
    private val batchNote =
        """

You will receive several numbered items. Judge each one independently.
Reply with one JSON object {"items": [...]} containing exactly one entry per item, each with its "id".""".trimEnd()

    suspend fun company(
        inputs: List<TagInput>,
        deadlineMs: Long? = null,
    ): BatchResult<TagParse> {
        val user = inputs.withIndex().joinToString("\n\n") { (i, it) -> "Item id: $i\n" + TagPrompt.user(it) }
        val gen =
            engine.generate(
                GenRequest(
                    TagPrompt.system + batchNote,
                    user,
                    BatchSchemas.company,
                    maxOutputTokens = 70 * inputs.size + 60,
                    temperature = 0.0,
                    reusePrefix = false,
                    deadlineMs = deadlineMs,
                ),
            )
        return BatchResult(
            BatchParser
                .items(gen.text)
                .mapNotNull { (id, obj) ->
                    if (id !in inputs.indices) null else id to TagParser.parse(obj.toString())
                }.toMap(),
            gen,
        )
    }

    suspend fun macro(
        inputs: List<MacroInput>,
        deadlineMs: Long? = null,
    ): BatchResult<MacroParse> {
        val user = inputs.withIndex().joinToString("\n\n") { (i, it) -> "Item id: $i\n" + MacroPrompt.user(it.title, it.body, it.source) }
        val gen =
            engine.generate(
                GenRequest(
                    MacroPrompt.system + batchNote,
                    user,
                    BatchSchemas.macro,
                    maxOutputTokens = 140 * inputs.size + 60,
                    temperature = 0.0,
                    reusePrefix = false,
                    deadlineMs = deadlineMs,
                ),
            )
        return BatchResult(
            BatchParser
                .items(gen.text)
                .mapNotNull { (id, obj) ->
                    if (id !in inputs.indices) null else id to MacroParser.parse(obj.toString())
                }.toMap(),
            gen,
        )
    }
}

object BatchSchemas {
    private val json = Json

    private fun withId(itemSchema: String): JsonObject {
        val o = json.parseToJsonElement(itemSchema).jsonObject
        val props = o["properties"]!!.jsonObject
        val required = (o["required"] as JsonArray).toMutableList()
        return JsonObject(
            o +
                mapOf(
                    "properties" to JsonObject(mapOf("id" to buildJsonObject { put("type", JsonPrimitive("integer")) }) + props),
                    "required" to JsonArray(listOf(JsonPrimitive("id")) + required),
                ),
        )
    }

    private fun wrap(item: JsonObject) =
        buildJsonObject {
            put("type", JsonPrimitive("object"))
            put(
                "properties",
                buildJsonObject {
                    put(
                        "items",
                        buildJsonObject {
                            put("type", JsonPrimitive("array"))
                            put("items", item)
                        },
                    )
                },
            )
            put("required", JsonArray(listOf(JsonPrimitive("items"))))
            put("additionalProperties", JsonPrimitive(false))
        }.toString()

    val company: String = wrap(withId(TagSchema.json))
    val macro: String = wrap(withId(MacroSchema.json))
}

object BatchParser {
    private val json =
        Json {
            isLenient = true
            ignoreUnknownKeys = true
        }

    /** (id, item object) pairs from a reply like {"items":[{"id":0,...},...]}, tolerating junk around the JSON. */
    fun items(raw: String): List<Pair<Int, JsonObject>> {
        var from = raw.indexOf('{')
        while (from >= 0) {
            val obj = TagParser.extractJsonObject(raw, from)
            val parsed = obj?.let { runCatching { json.parseToJsonElement(it) as? JsonObject }.getOrNull() }
            val arr = parsed?.get("items") as? JsonArray
            if (arr != null) {
                return arr.mapNotNull { el ->
                    val o = el as? JsonObject ?: return@mapNotNull null
                    val id = o["id"]?.jsonPrimitive?.intOrNull ?: return@mapNotNull null
                    id to o
                }
            }
            from = raw.indexOf('{', from + 1)
        }
        // Some models return a bare array.
        val start = raw.indexOf('[')
        if (start >= 0) {
            runCatching {
                val arr = json.parseToJsonElement(raw.substring(start, raw.lastIndexOf(']') + 1)) as JsonArray
                return arr.mapNotNull { el -> (el as? JsonObject)?.let { o -> o["id"]?.jsonPrimitive?.intOrNull?.let { it to o } } }
            }
        }
        return emptyList()
    }
}
