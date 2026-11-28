package dev.bullskanr.data.db

import androidx.room.Dao
import androidx.room.Query
import androidx.room.Upsert
import kotlinx.coroutines.flow.Flow

@Dao
interface SymbolDao {
    @Query("SELECT COUNT(*) FROM symbols")
    suspend fun count(): Int

    @Upsert
    suspend fun upsertAll(rows: List<SymbolEntity>)

    @Query(
        // LIKE ignores case in SQLite already; "=" does not, so the exact-match rank compares with NOCASE ("infy" → INFY first).
        """SELECT * FROM symbols WHERE symbol LIKE :q || '%' OR name LIKE '%' || :q || '%'
           ORDER BY CASE WHEN symbol = :q COLLATE NOCASE THEN 0 WHEN symbol LIKE :q || '%' THEN 1 ELSE 2 END, symbol LIMIT 30""",
    )
    suspend fun search(q: String): List<SymbolEntity>

    @Query("SELECT * FROM symbols WHERE symbol = :symbol")
    suspend fun get(symbol: String): SymbolEntity?
}

@Dao
interface StockDao {
    @Query("SELECT * FROM stocks ORDER BY symbol")
    fun observeAll(): Flow<List<StockEntity>>

    @Query("SELECT * FROM stocks ORDER BY symbol")
    suspend fun all(): List<StockEntity>

    @Query("SELECT * FROM stocks WHERE symbol = :symbol")
    suspend fun get(symbol: String): StockEntity?

    @Query("SELECT * FROM stocks WHERE symbol = :symbol")
    fun observe(symbol: String): Flow<StockEntity?>

    @Upsert
    suspend fun upsert(stock: StockEntity)

    @Query("UPDATE stocks SET horizon = :horizon WHERE symbol = :symbol")
    suspend fun updateHorizon(
        symbol: String,
        horizon: String,
    )

    @Query("UPDATE stocks SET sector = :sector, sectorUserChosen = 1 WHERE symbol = :symbol")
    suspend fun setUserSector(
        symbol: String,
        sector: String,
    )

    @Query("UPDATE stocks SET aliases = :aliases WHERE symbol = :symbol")
    suspend fun updateAliases(
        symbol: String,
        aliases: String,
    )

    @Query(
        "UPDATE stocks SET industry = :industry, " +
            "sector = CASE WHEN sectorUserChosen = 0 AND sector = 'OTHER' THEN :sector ELSE sector END " +
            "WHERE symbol = :symbol AND industry = ''",
    )
    suspend fun updateIndustryAndSectorIfUnknown(
        symbol: String,
        industry: String,
        sector: String,
    )

    @Query("UPDATE stocks SET sector = :sector WHERE symbol = :symbol AND sectorUserChosen = 0 AND sector = 'OTHER'")
    suspend fun updateAutoSectorIfOther(
        symbol: String,
        sector: String,
    )

    @Query("DELETE FROM stocks WHERE symbol = :symbol")
    suspend fun delete(symbol: String)
}

@Dao
interface HoldingDao {
    @Query("SELECT * FROM holdings")
    fun observeAll(): Flow<List<HoldingEntity>>

    @Query("SELECT * FROM holdings WHERE symbol = :symbol")
    fun observe(symbol: String): Flow<HoldingEntity?>

    @Query("SELECT * FROM holdings")
    suspend fun all(): List<HoldingEntity>

    @Upsert
    suspend fun upsert(h: HoldingEntity)

    @Query("DELETE FROM holdings WHERE symbol = :symbol")
    suspend fun delete(symbol: String)
}

@Dao
interface PriceDao {
    @Upsert
    suspend fun upsertAll(rows: List<PriceEntity>)

    @Query("SELECT * FROM prices")
    fun observeAll(): Flow<List<PriceEntity>>

    @Query("SELECT * FROM prices WHERE symbol = :symbol")
    fun observe(symbol: String): Flow<PriceEntity?>

    @Query("SELECT * FROM prices")
    suspend fun all(): List<PriceEntity>
}
