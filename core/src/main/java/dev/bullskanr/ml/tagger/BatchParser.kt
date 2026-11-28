package dev.bullskanr.ml.tagger

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonObject
import kotlin.random.Random

/** JSON schemas for batch replies: the single-item schema plus "id" and "ref", wrapped in {"items": [...]}. */
object BatchSchemas {
    private val json = Json

    private fun withId(itemSchema: String): JsonObject {
        val o = json.parseToJsonElement(itemSchema).jsonObject
        val props = o["properties"]!!.jsonObject
        val required = (o["required"] as JsonArray).toMutableList()
        val keys =
            mapOf(
                "id" to buildJsonObject { put("type", JsonPrimitive("integer")) },
                "ref" to buildJsonObject { put("type", JsonPrimitive("string")) },
            )
        return JsonObject(
            o +
                mapOf(
                    "properties" to JsonObject(keys + props),
                    "required" to JsonArray(keys.keys.map(::JsonPrimitive) + required),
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

/** Reads batch replies and checks each answer belongs to the item it claims. */
object BatchParser {
    private val json =
        Json {
            isLenient = true
            ignoreUnknownKeys = true
        }

    /** Ref characters: lowercase letters and digits that can't be mistaken for each other (no i, l, o, 0, 1). */
    private const val REF_ALPHABET = "abcdefghjkmnpqrstuvwxyz23456789"
    private const val REF_LENGTH = 3

    /** A model's answer for one item, or why it was rejected. */
    sealed interface Answer {
        data class Given(
            val item: JsonObject,
        ) : Answer

        data class Rejected(
            val reason: String,
        ) : Answer
    }

    /** [count] distinct random refs, one per item. Random per request, so news text can't predict another item's ref. */
    fun refs(
        count: Int,
        random: Random,
    ): List<String> {
        val seen = HashSet<String>()
        return List(count) {
            generateSequence { String(CharArray(REF_LENGTH) { REF_ALPHABET[random.nextInt(REF_ALPHABET.length)] }) }
                .first { seen.add(it) }
        }
    }

    /**
     * (id, item object) pairs from a reply like {"items":[{"id":0,...},...]}, tolerating junk around the JSON, a bare
     * array, and a reply cut off part-way (every complete item object is kept). Items without a whole-number id are skipped.
     */
    fun items(raw: String): List<Pair<Int, JsonObject>> = wrapped(raw) ?: bareArray(raw)?.takeIf { it.isNotEmpty() } ?: salvage(raw)

    /**
     * Checks [replies] against the items [asked] for. Ids not asked for are dropped. An id answered twice is rejected:
     * which answer is its own can't be known. An answer whose "ref" isn't that item's ref is rejected: the model mixed
     * items up. A missing ref is accepted on the id alone (loose JSON modes may leave it out).
     */
    fun match(
        replies: List<Pair<Int, JsonObject>>,
        asked: Collection<Int>,
        refs: List<String>,
    ): Map<Int, Answer> {
        val askedSet = asked.toSet()
        val relevant = replies.filter { it.first in askedSet }
        val times = relevant.groupingBy { it.first }.eachCount()
        return relevant.associate { (id, item) ->
            val ref = (item["ref"] as? JsonPrimitive)?.contentOrNull?.trim()?.takeIf { it.isNotEmpty() }
            id to
                when {
                    times.getValue(id) > 1 -> Answer.Rejected("id answered twice in batch reply")

                    ref != null &&
                        !ref.equals(
                            refs.getOrNull(id),
                            ignoreCase = true,
                        )
                    -> Answer.Rejected("answer for another item (ref mismatch)")

                    else -> Answer.Given(item)
                }
        }
    }

    private fun wrapped(raw: String): List<Pair<Int, JsonObject>>? {
        var from = raw.indexOf('{')
        while (from >= 0) {
            val arr = parseObject(TagParser.extractJsonObject(raw, from))?.get("items") as? JsonArray
            if (arr != null) return arr.mapNotNull(::withId)
            from = raw.indexOf('{', from + 1)
        }
        return null
    }

    /** Some models return a bare array. */
    private fun bareArray(raw: String): List<Pair<Int, JsonObject>>? {
        val start = raw.indexOf('[')
        val end = raw.lastIndexOf(']')
        if (start < 0 || end <= start) return null
        val arr = runCatching { json.parseToJsonElement(raw.substring(start, end + 1)) as? JsonArray }.getOrNull()
        return arr?.mapNotNull(::withId)
    }

    /** A reply cut off by the output limit: keep every complete object that has an id, in order. */
    private fun salvage(raw: String): List<Pair<Int, JsonObject>> {
        val out = mutableListOf<Pair<Int, JsonObject>>()
        var from = raw.indexOf('{')
        while (from >= 0) {
            val text = TagParser.extractJsonObject(raw, from)
            val item = parseObject(text)?.let(::withId)
            if (text != null && item != null) {
                out += item
                from = raw.indexOf('{', from + text.length)
            } else {
                from = raw.indexOf('{', from + 1)
            }
        }
        return out
    }

    private fun parseObject(text: String?): JsonObject? =
        text?.let { runCatching { json.parseToJsonElement(it) as? JsonObject }.getOrNull() }

    private fun withId(el: JsonElement): Pair<Int, JsonObject>? {
        val o = el as? JsonObject ?: return null
        val id = (o["id"] as? JsonPrimitive)?.intOrNull ?: return null
        return id to o
    }
}
