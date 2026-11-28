package dev.bullskanr.pipeline

import dev.bullskanr.data.db.ItemKind
import dev.bullskanr.data.db.MACRO_SYMBOL
import dev.bullskanr.data.db.StoryEntity
import dev.bullskanr.domain.news.NewsTrust
import dev.bullskanr.domain.news.TagPriority
import dev.bullskanr.ml.tagger.MacroParse
import dev.bullskanr.ml.tagger.MacroTag
import dev.bullskanr.ml.tagger.TagParse
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject

/**
 * Pure functions that turn a model's answer into the story row to store, and decide the reading order.
 * No I/O, so they are easy to test and reason about.
 */
internal object StoryTagUpdates {
    fun applyStock(
        s: StoryEntity,
        parse: TagParse?,
        raw: String,
        model: String,
    ): StoryEntity {
        val t = (parse as? TagParse.Ok)?.tag
        val now = System.currentTimeMillis()
        if (t != null) {
            return s.copy(
                sentiment = t.sentiment,
                materiality = t.materiality,
                eventType = t.eventType.wire,
                // The model's credibility can be talked up by the story's own text; its source caps it.
                credibility = NewsTrust.cappedCredibility(t.credibility, s.sourceTier),
                taggedAt = now,
                taggedBy = "llm",
                tagError = null,
                taggedModel = model,
            )
        }
        return failed(s, (parse as? TagParse.Failed)?.reason ?: "missing from batch reply", raw, now) {
            it.copy(sentiment = 0.0, materiality = 0.05, eventType = "other", credibility = 0.5, taggedModel = model)
        }
    }

    fun applyMacro(
        s: StoryEntity,
        parse: MacroParse?,
        raw: String,
        model: String,
    ): StoryEntity {
        val t = (parse as? MacroParse.Ok)?.tag
        val now = System.currentTimeMillis()
        if (t != null) return macroTagged(s, t, now, model)
        return failed(s, (parse as? MacroParse.Failed)?.reason ?: "missing from batch reply", raw, now) {
            it.copy(factorsJson = "[]", indiaRelevance = 0.0, credibility = 0.5, taggedModel = model)
        }
    }

    fun macroTagged(
        s: StoryEntity,
        t: MacroTag,
        now: Long,
        model: String,
    ): StoryEntity {
        val factors =
            JsonArray(
                t.factors.map { f ->
                    buildJsonObject {
                        put("factor", JsonPrimitive(f.factor.wire))
                        put("direction", JsonPrimitive(f.direction))
                        put("magnitude", JsonPrimitive(f.magnitude))
                        put("sectors", JsonArray(f.sectors.map(::JsonPrimitive)))
                    }
                },
            )
        return s.copy(
            factorsJson = factors.toString(),
            persistence = t.persistence.name,
            credibility = NewsTrust.cappedCredibility(t.credibility, s.sourceTier),
            indiaRelevance = t.indiaRelevance,
            materiality = (t.factors.maxOfOrNull { it.magnitude } ?: 0.0) * t.indiaRelevance,
            taggedAt = now,
            taggedBy = "llm",
            tagError = null,
            taggedModel = model,
        )
    }

    /**
     * Important filings first; then round-robin: each stock's best remaining story, then one market-wide story.
     * Every stock gets its top news read early, and macro can't crowd company news out (or vice versa).
     */
    fun fairOrder(
        stories: List<StoryEntity>,
        now: Long,
    ): List<StoryEntity> {
        fun prio(s: StoryEntity) =
            TagPriority.priority(
                title = s.title,
                tier = s.sourceTier,
                coverage = s.coverage,
                publishedAt = s.lastSeen,
                nowMillis = now,
                namesCompany = s.namesCompany,
                isFiling = s.kind == ItemKind.ANNOUNCEMENT,
                isMacro = s.symbol == MACRO_SYMBOL,
            )
        val (filings, rest) = stories.partition { it.kind == ItemKind.ANNOUNCEMENT }
        val lanes = rest.groupBy { it.symbol }.mapValues { (_, v) -> ArrayDeque(v.sortedByDescending(::prio)) }
        val stockLanes = lanes.filterKeys { it != MACRO_SYMBOL }.values.sortedByDescending { prio(it.first()) }
        val macro = lanes[MACRO_SYMBOL] ?: ArrayDeque()
        val out = ArrayList<StoryEntity>(stories.size)
        out += filings.sortedByDescending(::prio)
        while (stockLanes.any { it.isNotEmpty() } || macro.isNotEmpty()) {
            stockLanes.forEach { lane -> lane.removeFirstOrNull()?.let(out::add) }
            macro.removeFirstOrNull()?.let(out::add)
        }
        return out
    }

    /** Records a failure; after TaggingService.MAX_ATTEMPTS runs the story counts as neutral so it never blocks the queue. */
    fun failed(
        s: StoryEntity,
        reason: String?,
        raw: String,
        now: Long,
        neutral: (StoryEntity) -> StoryEntity,
    ): StoryEntity {
        val attempts = s.tagAttempts + 1
        val err = (reason ?: "unknown") + " · raw=" + raw.take(160).replace('\n', ' ')
        return if (attempts >= TaggingService.MAX_ATTEMPTS) {
            neutral(s).copy(taggedAt = now, taggedBy = "fallback", tagError = err, tagAttempts = attempts)
        } else {
            s.copy(tagError = err, tagAttempts = attempts)
        }
    }
}
