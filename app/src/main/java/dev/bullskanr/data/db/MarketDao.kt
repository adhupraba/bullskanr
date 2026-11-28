package dev.bullskanr.data.db

import androidx.room.Dao
import androidx.room.Query
import androidx.room.Upsert
import kotlinx.coroutines.flow.Flow

@Dao
interface MarketDao {
    @Upsert
    suspend fun upsertPrices(rows: List<PriceHistoryEntity>)

    @Query("SELECT * FROM price_history WHERE symbol = :symbol AND date >= :since ORDER BY date")
    suspend fun prices(
        symbol: String,
        since: String,
    ): List<PriceHistoryEntity>

    @Query("SELECT * FROM price_history WHERE symbol = :symbol AND date >= :since ORDER BY date")
    fun observePrices(
        symbol: String,
        since: String,
    ): Flow<List<PriceHistoryEntity>>

    @Query("SELECT * FROM price_history WHERE symbol IN (:symbols) AND date >= :since ORDER BY date")
    fun observePricesFor(
        symbols: List<String>,
        since: String,
    ): Flow<List<PriceHistoryEntity>>

    @Query("SELECT * FROM index_history WHERE indexName = :name ORDER BY date DESC LIMIT :n")
    fun observeRecentIndex(
        name: String,
        n: Int,
    ): Flow<List<IndexHistoryEntity>>

    @Query("SELECT DISTINCT date FROM price_history WHERE date >= :since")
    suspend fun priceDates(since: String): List<String>

    @Upsert
    suspend fun upsertIndices(rows: List<IndexHistoryEntity>)

    @Query("SELECT * FROM index_history WHERE indexName = :name AND date >= :since ORDER BY date")
    suspend fun index(
        name: String,
        since: String,
    ): List<IndexHistoryEntity>

    @Query("SELECT * FROM index_history WHERE indexName = :name ORDER BY date DESC LIMIT 1")
    fun observeLatestIndex(name: String): Flow<IndexHistoryEntity?>

    @Query("SELECT DISTINCT date FROM index_history WHERE indexName = 'NIFTY 50' AND date >= :since")
    suspend fun indexDates(since: String): List<String>

    @Upsert
    suspend fun upsertFlows(rows: List<FlowEntity>)

    @Query("SELECT * FROM flows WHERE category = :category ORDER BY date DESC LIMIT :limit")
    suspend fun recentFlows(
        category: String,
        limit: Int,
    ): List<FlowEntity>

    @Query("DELETE FROM price_history WHERE date < :before")
    suspend fun deletePricesBefore(before: String)
}
