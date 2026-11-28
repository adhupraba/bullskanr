package dev.bullskanr.data.db

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import androidx.room.Upsert
import kotlinx.coroutines.flow.Flow

@Dao
interface InsiderDao {
    @Upsert
    suspend fun upsertAll(rows: List<InsiderTradeEntity>)

    @Query("SELECT * FROM insider_trades WHERE symbol = :symbol ORDER BY date DESC")
    suspend fun forSymbol(symbol: String): List<InsiderTradeEntity>

    @Query("SELECT * FROM insider_trades WHERE symbol = :symbol ORDER BY date DESC LIMIT 30")
    fun observeForSymbol(symbol: String): Flow<List<InsiderTradeEntity>>
}

@Dao
interface FinancialDao {
    @Upsert
    suspend fun upsert(row: FinancialEntity)

    @Query("SELECT * FROM financials WHERE symbol = :symbol ORDER BY periodEnd DESC")
    suspend fun forSymbol(symbol: String): List<FinancialEntity>

    @Query("SELECT * FROM financials WHERE symbol = :symbol ORDER BY periodEnd DESC")
    fun observeForSymbol(symbol: String): Flow<List<FinancialEntity>>

    /**
     * True if [url] succeeded previously, or failed parsing more recently than [retryFailedBefore]
     * so broken XBRL XMLs are not re-downloaded every run.
     */
    @Query("SELECT EXISTS(SELECT 1 FROM fetched_filings WHERE url = :url AND (ok = 1 OR fetchedAt > :retryFailedBefore))")
    suspend fun isFetched(
        url: String,
        retryFailedBefore: Long,
    ): Boolean

    @Upsert
    suspend fun markFetched(row: FetchedFilingEntity)

    /** Clears recorded failed-parse entries (`ok = 0`) so a startup repair or parser upgrade can retry them. */
    @Query("DELETE FROM fetched_filings WHERE ok = 0")
    suspend fun deleteFailedFilings()
}

@Dao
interface OwnershipDao {
    @Upsert
    suspend fun upsertAll(rows: List<OwnershipEntity>)

    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun insertIgnore(rows: List<OwnershipEntity>)

    /** Updates only `promoterPct` on an existing quarter row so `pledgedPctOfPromoter` is preserved. */
    @Query("UPDATE ownership SET promoterPct = :promoterPct WHERE symbol = :symbol AND date = :date")
    suspend fun updatePromoterPct(
        symbol: String,
        date: String,
        promoterPct: Double?,
    )

    @Query("UPDATE ownership SET pledgedPctOfPromoter = :pledge WHERE symbol = :symbol AND date = :date")
    suspend fun setPledge(
        symbol: String,
        date: String,
        pledge: Double,
    ): Int

    @Query("SELECT * FROM ownership WHERE symbol = :symbol ORDER BY date DESC")
    suspend fun forSymbol(symbol: String): List<OwnershipEntity>

    @Query("SELECT * FROM ownership WHERE symbol = :symbol ORDER BY date DESC")
    fun observeForSymbol(symbol: String): Flow<List<OwnershipEntity>>
}
