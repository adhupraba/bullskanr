package dev.bullskanr.data.db

import androidx.room.Dao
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

    @Query("SELECT EXISTS(SELECT 1 FROM fetched_filings WHERE url = :url)")
    suspend fun isFetched(url: String): Boolean

    @Upsert
    suspend fun markFetched(row: FetchedFilingEntity)
}

@Dao
interface OwnershipDao {
    @Upsert
    suspend fun upsertAll(rows: List<OwnershipEntity>)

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
