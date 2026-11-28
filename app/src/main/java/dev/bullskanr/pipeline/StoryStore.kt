package dev.bullskanr.pipeline

import androidx.room.withTransaction
import dev.bullskanr.data.db.AppDatabase
import dev.bullskanr.data.db.ItemEntity
import dev.bullskanr.data.db.ItemKind
import dev.bullskanr.data.db.StoryEntity
import dev.bullskanr.data.db.countsInAnalysis
import dev.bullskanr.domain.AnnouncementRules
import dev.bullskanr.domain.SafeUrls
import dev.bullskanr.domain.news.SourceTier
import dev.bullskanr.domain.news.StoryClusterer
import dev.bullskanr.domain.news.TagPriority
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

/** Persistence operations required by [StoryStore], extracted so unit tests can run without Room/SQLite. */
internal interface StoryStoreOps {
    suspend fun <T> withTransaction(block: suspend () -> T): T

    suspend fun insertIgnore(items: List<ItemEntity>): List<Long>

    suspend fun unassigned(
        symbol: String,
        kind: String,
    ): List<ItemEntity>

    suspend fun recentStories(
        symbol: String,
        kind: String,
        since: Long,
    ): List<StoryEntity>

    suspend fun insertStory(story: StoryEntity): Long

    suspend fun upsertStory(story: StoryEntity)

    suspend fun setStory(
        itemId: String,
        storyId: String,
    )
}

private class RoomStoryStoreOps(
    private val db: AppDatabase,
) : StoryStoreOps {
    override suspend fun <T> withTransaction(block: suspend () -> T): T = db.withTransaction { block() }

    override suspend fun insertIgnore(items: List<ItemEntity>): List<Long> = db.items().insertIgnore(items)

    override suspend fun unassigned(
        symbol: String,
        kind: String,
    ): List<ItemEntity> = db.items().unassigned(symbol, kind)

    override suspend fun recentStories(
        symbol: String,
        kind: String,
        since: Long,
    ): List<StoryEntity> = db.stories().recent(symbol, kind, since)

    override suspend fun insertStory(story: StoryEntity): Long = db.stories().insert(story)

    override suspend fun upsertStory(story: StoryEntity) = db.stories().upsert(story)

    override suspend fun setStory(
        itemId: String,
        storyId: String,
    ) = db.items().setStory(itemId, storyId)
}

/**
 * Stores raw items and clusters them into stories (same story across outlets → one story with coverage).
 * Filings are never merged: each filing is its own story.
 *
 * Item insertion and story clustering execute inside one transaction so an interrupted run never leaves
 * unclustered items stranded; any pre-existing unassigned items are also rescued on the next run.
 */
class StoryStore internal constructor(
    private val ops: StoryStoreOps,
    private val clock: () -> Long = System::currentTimeMillis,
) {
    constructor(db: AppDatabase) : this(RoomStoryStoreOps(db))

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
                .take(ITEM_ID_TITLE_CHARS)
        return sha1("$symbol|$norm|$key")
    }

    private fun toItemEntity(
        symbol: String,
        kind: String,
        entry: RawEntry,
        now: Long,
    ): ItemEntity =
        ItemEntity(
            id = itemId(symbol, entry.title, entry.key),
            symbol = symbol,
            kind = kind,
            source = entry.source,
            title = entry.title.take(MAX_TITLE_CHARS),
            body = entry.body.take(MAX_BODY_CHARS),
            url = SafeUrls.sanitizeHttpUrl(entry.url),
            publishedAt = entry.publishedAt,
            fetchedAt = now,
        )

    /**
     * Persists [entries] and clusters both newly inserted items and any pre-existing orphaned items
     * (`storyId IS NULL`) for ([symbol], [kind]) inside a single transaction.
     *
     * @param excludeTokens the company's own name tokens (ignored when comparing headlines).
     * @param namesCompany whether a title mentions the company (used for priority; Google results may not).
     * @return count of newly inserted items and ids of stories created by this call.
     */
    suspend fun ingest(
        symbol: String,
        kind: String,
        entries: List<RawEntry>,
        excludeTokens: Set<String>,
        namesCompany: (String) -> Boolean,
        now: Long,
    ): IngestResult {
        val items = entries.map { e -> toItemEntity(symbol, kind, e, now) }
        val entryById =
            buildMap {
                for (i in entries.indices) {
                    putIfAbsent(items[i].id, entries[i])
                }
            }

        return ops.withTransaction {
            val inserted = if (items.isEmpty()) emptyList() else ops.insertIgnore(items)
            val fresh = items.indices.filter { inserted[it] != -1L }.map { items[it] }

            // Rescue orphaned items (storyId IS NULL) alongside freshly inserted ones without duplicating by id.
            val pendingById = LinkedHashMap<String, ItemEntity>()
            for (item in ops.unassigned(symbol, kind)) {
                pendingById.putIfAbsent(item.id, item)
            }
            for (item in fresh) {
                pendingById.putIfAbsent(item.id, item)
            }
            if (pendingById.isEmpty()) {
                return@withTransaction IngestResult(0, emptyList())
            }

            val isFiling = kind == ItemKind.ANNOUNCEMENT
            val oldestPending = pendingById.values.minOf { it.publishedAt }
            val candidateSince = minOf(now, oldestPending) - StoryClusterer.WINDOW_MS - CANDIDATE_LOOKBACK_PADDING_MS
            val candidates =
                if (isFiling) {
                    mutableListOf()
                } else {
                    ops.recentStories(symbol, kind, candidateSince).toMutableList()
                }
            val created = mutableListOf<String>()
            val nowCounting = mutableListOf<String>()

            for (item in pendingById.values) {
                val entry = entryById[item.id]
                val matchTitle = entry?.title ?: item.title
                val routine = entry?.routine ?: (isFiling && AnnouncementRules.isRoutine(item.body, item.title))
                val safeUrl = SafeUrls.sanitizeHttpUrl(item.url)
                val tokens = StoryClusterer.tokens(matchTitle, excludeTokens)
                val tier = SourceTier.of(item.source, isFiling)
                val match = if (isFiling) null else findMatchingStory(candidates, item.publishedAt, tokens)

                if (match != null) {
                    val updated = mergeIntoStory(match, item, safeUrl, tokens, tier, namesCompany(matchTitle))
                    ops.upsertStory(updated)
                    // Already read, and a second outlet now carries it: from now on it counts, so its alert is due now.
                    if (updated.taggedAt != null && !match.countsInAnalysis() && updated.countsInAnalysis()) nowCounting += match.id
                    ops.setStory(item.id, match.id)
                    candidates[candidates.indexOf(match)] = updated
                } else {
                    val story = buildNewStory(item, safeUrl, tokens, tier, namesCompany(matchTitle), routine)
                    if (ops.insertStory(story) != -1L) {
                        created += story.id
                        if (!isFiling) {
                            candidates += story
                        }
                    }
                    ops.setStory(item.id, story.id)
                }
            }
            IngestResult(fresh.size, created, nowCounting)
        }
    }

    private fun findMatchingStory(
        candidates: List<StoryEntity>,
        publishedAt: Long,
        tokens: Set<String>,
    ): StoryEntity? =
        candidates.firstOrNull { c ->
            (
                abs(c.lastSeen - publishedAt) <= StoryClusterer.WINDOW_MS ||
                    abs(c.firstSeen - publishedAt) <= StoryClusterer.WINDOW_MS
            ) &&
                StoryClusterer.similar(
                    tokens,
                    c.tokens
                        .split(' ')
                        .filter { it.isNotBlank() }
                        .toSet(),
                )
        }

    private fun mergeIntoStory(
        match: StoryEntity,
        item: ItemEntity,
        safeUrl: String,
        tokens: Set<String>,
        tier: Double,
        mentionsCompany: Boolean,
    ): StoryEntity {
        val outlet = outletName(item.source)
        val known =
            match.sources
                .split(SOURCE_SEPARATOR)
                .map { it.trim() }
                .toSet()
        val newSource = outlet !in known
        val merged =
            match.copy(
                firstSeen = minOf(match.firstSeen, item.publishedAt),
                lastSeen = maxOf(match.lastSeen, item.publishedAt),
                coverage = if (newSource) match.coverage + 1 else match.coverage,
                sources = if (newSource) (match.sources + SOURCE_SEPARATOR + outlet) else match.sources,
                namesCompany = match.namesCompany || mentionsCompany,
            )
        // A story already read as chatter ("shares jump 12%") that now gets an item naming the event itself ("Q2
        // profit rises 20%") is read again from that item; otherwise the event never reaches the score (SCORE-03).
        if (match.taggedAt != null && TagPriority.namesEvent(item.title) && !TagPriority.namesEvent(match.title)) {
            return unread(
                merged.copy(
                    title = item.title,
                    body = item.body,
                    url = safeUrl,
                    source = item.source,
                    sourceTier = tier,
                    tokens = tokens.joinToString(" "),
                ),
            )
        }
        // Prefer the best source as the representative, but never swap text after it has been read.
        return if (tier > match.sourceTier && match.taggedAt == null) {
            merged.copy(
                title = item.title,
                body = item.body,
                url = safeUrl,
                source = item.source,
                sourceTier = tier,
                tokens = tokens.joinToString(" "),
            )
        } else {
            merged
        }
    }

    /** [s] with its model reading cleared, so the next run reads it again. */
    private fun unread(s: StoryEntity) =
        s.copy(
            sentiment = null,
            materiality = null,
            eventType = null,
            credibility = null,
            factorsJson = null,
            persistence = null,
            indiaRelevance = null,
            taggedAt = null,
            taggedBy = null,
            tagError = null,
            tagAttempts = 0,
            taggedModel = null,
        )

    private fun buildNewStory(
        item: ItemEntity,
        safeUrl: String,
        tokens: Set<String>,
        tier: Double,
        mentionsCompany: Boolean,
        routine: Boolean,
    ): StoryEntity {
        val story =
            StoryEntity(
                id = item.id,
                symbol = item.symbol,
                kind = item.kind,
                title = item.title,
                body = item.body,
                url = safeUrl,
                source = item.source,
                sourceTier = tier,
                firstSeen = item.publishedAt,
                lastSeen = item.publishedAt,
                coverage = 1,
                sources = outletName(item.source),
                tokens = tokens.joinToString(" "),
                namesCompany = mentionsCompany,
            )
        return if (routine) {
            story.copy(
                sentiment = ROUTINE_SENTIMENT,
                materiality = ROUTINE_MATERIALITY,
                eventType = ROUTINE_EVENT_TYPE,
                credibility = ROUTINE_CREDIBILITY,
                taggedAt = clock(),
                taggedBy = TAGGED_BY_RULE,
            )
        } else {
            story
        }
    }

    /** Outcome of a single [ingest] call. */
    data class IngestResult(
        val newItems: Int,
        val newStoryIds: List<String>,
        /** Stories already read that only now count, because a second outlet carries them ([countsInAnalysis]). */
        val nowCountingIds: List<String> = emptyList(),
    )

    companion object {
        private const val ITEM_ID_TITLE_CHARS = 140
        private const val MAX_TITLE_CHARS = 400
        private const val MAX_BODY_CHARS = 1500
        private const val CANDIDATE_LOOKBACK_PADDING_MS = 7 * 86_400_000L
        private const val SOURCE_SEPARATOR = " · "
        private const val ROUTINE_SENTIMENT = 0.0
        private const val ROUTINE_MATERIALITY = 0.05
        private const val ROUTINE_EVENT_TYPE = "other"
        private const val ROUTINE_CREDIBILITY = 0.95
        private const val TAGGED_BY_RULE = "rule"

        /** "Google News · Business Standard" → "Business Standard". */
        fun outletName(source: String) = source.substringAfterLast(SOURCE_SEPARATOR).trim().ifEmpty { source }
    }
}
