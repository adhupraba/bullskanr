package dev.bullskanr.data.db

import androidx.room.Entity
import androidx.room.Index
import androidx.room.PrimaryKey

@Entity(tableName = "insider_trades", indices = [Index("symbol", "date")])
data class InsiderTradeEntity(
    @PrimaryKey val id: String,
    val symbol: String,
    val date: Long,
    val person: String,
    val category: String,
    val mode: String,
    val securityType: String,
    val buyValue: Double,
    val sellValue: Double,
    val xbrlUrl: String?,
)

@Entity(tableName = "financials", primaryKeys = ["symbol", "periodEnd", "consolidated"])
data class FinancialEntity(
    val symbol: String,
    /** ISO date. */
    val periodEnd: String,
    val consolidated: Boolean,
    val periodStart: String,
    val revenue: Double?,
    val profit: Double?,
    val eps: Double?,
    val sourceUrl: String,
    val filedAt: Long?,
)

/** XBRL URLs already processed (including ones that failed to parse), so we never refetch. */
@Entity(tableName = "fetched_filings")
data class FetchedFilingEntity(
    @PrimaryKey val url: String,
    val fetchedAt: Long,
    val ok: Boolean,
)

@Entity(tableName = "ownership", primaryKeys = ["symbol", "date"])
data class OwnershipEntity(
    val symbol: String,
    /** ISO date (quarter end). */
    val date: String,
    val promoterPct: Double?,
    val pledgedPctOfPromoter: Double?,
)
