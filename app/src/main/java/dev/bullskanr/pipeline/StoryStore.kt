package dev.bullskanr.pipeline

import androidx.room.withTransaction
import dev.bullskanr.data.db.AppDatabase
import dev.bullskanr.data.db.ItemEntity
import dev.bullskanr.data.db.ItemKind
import dev.bullskanr.data.db.StoryEntity
import dev.bullskanr.domain.news.SourceTier
import dev.bullskanr.domain.news.StoryClusterer
import java.security.MessageDigest
import kotlin.math.abs

/** A fetched headline/filing before it is stored. */
data class RawEntry(
    val title: String,
    val body: String,
    val url: String,
    val source: String,
    val publishedAt: Long,
    /** Extra id material for filings (NSE seq id) so identical boilerplate titles stay distinct. */
    val key: String = "",
    /** Routine exchange paperwork: stored already tagged as neutral by rule. */
    val routine: Boolean = false,
)

/**
 * Stores raw items and clusters them into stories (same story across outlets → one story with coverage).
 * Filings are never merged: each filing is its own story.
 */
class StoryStore(
    private val db: AppDatabase,
) {
    private fun sha1(s: String) = MessageDigest.getInstance("SHA-1").digest(s.toByteArray()).joinToString("") { "%02x".format(it) }

    private fun itemId(
        symbol: String,
        title: String,
        key: String,
    ): String {
        val norm =
            title
                .lowercase()
                .replace(Regex("[^a-z0-9]+"), " ")
                .trim()
                .take(140)
        return sha1("$symbol|$norm|$key")
    }

    /**
     * @param excludeTokens the company's own name tokens (ignored when comparing headlines).
     * @param namesCompany whether a title mentions the company (used for priority; Google results may not).
     * @return ids of stories created by this call (new stories only).
     */
    suspend fun ingest(
        symbol: String,
        kind: String,
        entries: List<RawEntry>,
        excludeTokens: Set<String>,
        namesCompany: (String) -> Boolean,
        now: Long,
    ): IngestResult {
        if (entries.isEmpty()) return IngestResult(0, emptyList())
        val items =
            entries.map { e ->
                ItemEntity(
                    id = itemId(symbol, e.title, e.key),
                    symbol = symbol,
                    kind = kind,
                    source = e.source,
                    title = e.title.take(400),
                    body = e.body.take(1500),
                    url = e.url,
                    publishedAt = e.publishedAt,
                    fetchedAt = now,
                )
            }
        val inserted = db.items().insertIgnore(items)
        val fresh = items.indices.filter { inserted[it] != -1L }
        if (fresh.isEmpty()) return IngestResult(0, emptyList())

        val isFiling = kind == ItemKind.ANNOUNCEMENT
        val candidates =
            if (isFiling) {
                mutableListOf()
            } else {
                db.stories().recent(symbol, kind, now - StoryClusterer.WINDOW_MS - 7 * 86_400_000L).toMutableList()
            }
        val created = mutableListOf<String>()

        db.withTransaction {
            for (i in fresh) {
                val item = items[i]
                val e = entries[i]
                val tokens = StoryClusterer.tokens(e.title, excludeTokens)
                val tier = SourceTier.of(e.source, isFiling)
                val match =
                    if (isFiling) {
                        null
                    } else {
                        candidates.firstOrNull { c ->
                            (
                                abs(
                                    c.lastSeen - e.publishedAt,
                                ) <= StoryClusterer.WINDOW_MS || abs(c.firstSeen - e.publishedAt) <= StoryClusterer.WINDOW_MS
                            ) &&
                                StoryClusterer.similar(
                                    tokens,
                                    c.tokens
                                        .split(' ')
                                        .filter { it.isNotBlank() }
                                        .toSet(),
                                )
                        }
                    }

                if (match != null) {
                    val outlet = outletName(e.source)
                    val known =
                        match.sources
                            .split(" · ")
                            .map { it.trim() }
                            .toSet()
                    val newSource = outlet !in known
                    var updated =
                        match.copy(
                            firstSeen = minOf(match.firstSeen, e.publishedAt),
                            lastSeen = maxOf(match.lastSeen, e.publishedAt),
                            coverage = if (newSource) match.coverage + 1 else match.coverage,
                            sources = if (newSource) (match.sources + " · " + outlet) else match.sources,
                            namesCompany = match.namesCompany || namesCompany(e.title),
                        )
                    // Prefer the best source as the representative, but never swap text after it has been read.
                    if (tier > match.sourceTier && match.taggedAt == null) {
                        updated =
                            updated.copy(
                                title = item.title,
                                body = item.body,
                                url = item.url,
                                source = e.source,
                                sourceTier = tier,
                                tokens = tokens.joinToString(" "),
                            )
                    }
                    db.stories().upsert(updated)
                    db.items().setStory(item.id, match.id)
                    candidates[candidates.indexOf(match)] = updated
                } else {
                    val now2 = System.currentTimeMillis()
                    val story =
                        StoryEntity(
                            id = item.id,
                            symbol = symbol,
                            kind = kind,
                            title = item.title,
                            body = item.body,
                            url = item.url,
                            source = e.source,
                            sourceTier = tier,
                            firstSeen = e.publishedAt,
                            lastSeen = e.publishedAt,
                            coverage = 1,
                            sources = outletName(e.source),
                            tokens = tokens.joinToString(" "),
                            namesCompany = namesCompany(e.title),
                        ).let { s ->
                            if (e.routine) {
                                s.copy(
                                    sentiment = 0.0,
                                    materiality = 0.05,
                                    eventType = "other",
                                    credibility = 0.95,
                                    taggedAt = now2,
                                    taggedBy = "rule",
                                )
                            } else {
                                s
                            }
                        }
                    db.stories().insert(story)
                    db.items().setStory(item.id, story.id)
                    candidates += story
                    created += story.id
                }
            }
        }
        return IngestResult(fresh.size, created)
    }

    data class IngestResult(
        val newItems: Int,
        val newStoryIds: List<String>,
    )

    companion object {
        /** "Google News · Business Standard" → "Business Standard". */
        fun outletName(source: String) = source.substringAfterLast(" · ").trim().ifEmpty { source }
    }
}
