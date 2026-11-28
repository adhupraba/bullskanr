package dev.bullskanr.ml.tagger

import kotlinx.serialization.json.Json

sealed interface TagParse {
    data class Ok(
        val tag: NewsTag,
    ) : TagParse

    data class Failed(
        val reason: String,
    ) : TagParse
}

/** Tolerant parser: strips code fences / chatter, clamps ranges, validates the enum. */
object TagParser {
    private val json =
        Json {
            ignoreUnknownKeys = true
            isLenient = true
        }

    /**
     * LiteRT-LM's constrained decoding on Gemma 4 sometimes wraps or prefixes the object
     * ("{{...}}", "{\"{...}}"), so try every '{' as a start and keep the first valid tag.
     */
    fun parse(raw: String): TagParse {
        var firstFailure: TagParse.Failed? = null
        var from = raw.indexOf('{')
        if (from < 0) return TagParse.Failed("no JSON object in output")
        while (from >= 0) {
            val obj = extractJsonObject(raw, from)
            if (obj != null) {
                when (val r = parseObject(obj)) {
                    is TagParse.Ok -> return r
                    is TagParse.Failed -> if (firstFailure == null) firstFailure = r
                }
            }
            from = raw.indexOf('{', from + 1)
        }
        return firstFailure ?: TagParse.Failed("no JSON object in output")
    }

    private fun parseObject(obj: String): TagParse {
        val wire =
            try {
                json.decodeFromString(NewsTagWire.serializer(), obj)
            } catch (e: Exception) {
                return TagParse.Failed("invalid JSON: ${e.message?.take(80)}")
            }
        val sentiment = wire.sentiment ?: return TagParse.Failed("missing sentiment")
        val materiality = wire.materiality ?: return TagParse.Failed("missing materiality")
        val credibility = wire.credibility ?: return TagParse.Failed("missing credibility")
        val eventRaw = wire.event_type ?: return TagParse.Failed("missing event_type")
        val event = EventType.fromWire(eventRaw) ?: return TagParse.Failed("unknown event_type '$eventRaw'")
        if (!sentiment.isFinite() || !materiality.isFinite() || !credibility.isFinite()) {
            return TagParse.Failed("non-finite number")
        }
        return TagParse.Ok(
            NewsTag(
                sentiment = sentiment.coerceIn(-1.0, 1.0),
                materiality = materiality.coerceIn(0.0, 1.0),
                eventType = event,
                credibility = credibility.coerceIn(0.0, 1.0),
                summary =
                    wire.summary
                        .orEmpty()
                        .trim()
                        .take(240),
            ),
        )
    }

    /** Returns the balanced {...} block starting at [start] (a '{'), respecting string literals. */
    internal fun extractJsonObject(
        raw: String,
        start: Int = raw.indexOf('{'),
    ): String? {
        if (start < 0 || start >= raw.length || raw[start] != '{') return null
        var depth = 0
        var inString = false
        var escaped = false
        for (i in start until raw.length) {
            val c = raw[i]
            if (inString) {
                when {
                    escaped -> escaped = false
                    c == '\\' -> escaped = true
                    c == '"' -> inString = false
                }
                continue
            }
            when (c) {
                '"' -> {
                    inString = true
                }

                '{' -> {
                    depth++
                }

                '}' -> {
                    depth--
                    if (depth == 0) return raw.substring(start, i + 1)
                }
            }
        }
        return null
    }
}
