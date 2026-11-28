package dev.bullskanr.data.db

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import androidx.room.Upsert
import kotlinx.coroutines.flow.Flow

@Dao
interface ItemDao {
    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun insertIgnore(items: List<ItemEntity>): List<Long>

    /** Returns items that were persisted without a linked story (e.g., from an interrupted run), oldest first. */
    @Query("SELECT * FROM items WHERE symbol = :symbol AND kind = :kind AND storyId IS NULL ORDER BY publishedAt ASC")
    suspend fun unassigned(
        symbol: String,
        kind: String,
    ): List<ItemEntity>

    @Query("UPDATE items SET storyId = :storyId WHERE id = :id")
    suspend fun setStory(
        id: String,
        storyId: String,
    )

    @Query("DELETE FROM items WHERE publishedAt < :before")
    suspend fun deleteOlderThan(before: Long)
}

@Dao
interface StoryDao {
    /** Per stock: stories seen since [since] and how many of them the model hasn't read yet (market-wide excluded). */
    @Query(
        "SELECT symbol, SUM(CASE WHEN taggedAt IS NULL THEN 1 ELSE 0 END) AS unread, COUNT(*) AS total " +
            "FROM stories WHERE symbol != 'MACRO' AND lastSeen >= :since GROUP BY symbol",
    )
    fun observeUnreadCounts(since: Long): Flow<List<UnreadCount>>

    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun insert(s: StoryEntity): Long

    @Upsert
    suspend fun upsert(s: StoryEntity)

    @Query("SELECT * FROM stories WHERE id = :id")
    suspend fun get(id: String): StoryEntity?

    /** Candidates for clustering a new headline. */
    @Query("SELECT * FROM stories WHERE symbol = :symbol AND kind = :kind AND lastSeen >= :since")
    suspend fun recent(
        symbol: String,
        kind: String,
        since: Long,
    ): List<StoryEntity>

    /** Everything that still needs the model (ordering is done in code by TagPriority). */
    @Query(
        """SELECT * FROM stories WHERE taggedAt IS NULL AND
           ((symbol != 'MACRO' AND symbol IN (:symbols) AND lastSeen >= :stockSince) OR (symbol = 'MACRO' AND lastSeen >= :macroSince))""",
    )
    suspend fun untagged(
        symbols: List<String>,
        stockSince: Long,
        macroSince: Long,
    ): List<StoryEntity>

    @Query("SELECT * FROM stories WHERE symbol = :symbol AND lastSeen >= :since")
    suspend fun forSymbolSince(
        symbol: String,
        since: Long,
    ): List<StoryEntity>

    @Query("SELECT * FROM stories WHERE symbol = 'MACRO' AND taggedAt IS NOT NULL AND lastSeen >= :since")
    suspend fun macroTaggedSince(since: Long): List<StoryEntity>

    @Query(
        "SELECT id, symbol, kind, title, url, source, sourceTier, firstSeen, lastSeen, coverage, sentiment, materiality, " +
            "eventType, credibility, factorsJson, persistence, indiaRelevance, taggedAt, taggedBy, tagError " +
            "FROM stories WHERE symbol = :symbol ORDER BY lastSeen DESC LIMIT :limit",
    )
    fun observeForSymbolSummary(
        symbol: String,
        limit: Int = 80,
    ): Flow<List<StorySummary>>

    @Query(
        "SELECT id, symbol, kind, title, url, source, sourceTier, firstSeen, lastSeen, coverage, sentiment, materiality, " +
            "eventType, credibility, factorsJson, persistence, indiaRelevance, taggedAt, taggedBy, tagError " +
            "FROM stories WHERE symbol = 'MACRO' AND taggedAt IS NOT NULL AND indiaRelevance >= 0.3 AND lastSeen >= :since " +
            "ORDER BY lastSeen DESC LIMIT 30",
    )
    fun observeMacroSummary(since: Long): Flow<List<StorySummary>>

    @Query("DELETE FROM stories WHERE lastSeen < :before")
    suspend fun deleteOlderThan(before: Long)
}

/** UI projection of [StoryEntity] omitting large unused text columns (`body`, `tokens`, `sources`). */
data class StorySummary(
    val id: String,
    val symbol: String,
    val kind: String,
    override val title: String,
    val url: String,
    override val source: String,
    val sourceTier: Double,
    override val firstSeen: Long,
    override val lastSeen: Long,
    val coverage: Int,
    val sentiment: Double?,
    val materiality: Double?,
    val eventType: String?,
    override val credibility: Double?,
    override val factorsJson: String?,
    override val persistence: String?,
    override val indiaRelevance: Double?,
    val taggedAt: Long?,
    val taggedBy: String?,
    val tagError: String?,
) : MacroStoryFields

/** Result row of [StoryDao.observeUnreadCounts]. */
data class UnreadCount(
    val symbol: String,
    val unread: Int,
    val total: Int,
) {
    /** Worth mentioning: more than a tenth of the recent stories are still unread. */
    val notable: Boolean get() = unread > 0 && unread * 10 > total
}
