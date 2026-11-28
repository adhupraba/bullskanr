package dev.bullskanr.data.db

import androidx.room.ColumnInfo
import androidx.room.Entity
import androidx.room.Index
import androidx.room.PrimaryKey

/** NSE symbol master (EQUITY_L.csv). */
@Entity(tableName = "symbols", indices = [Index("name")])
data class SymbolEntity(
    @PrimaryKey val symbol: String,
    val name: String,
    val isin: String,
    val series: String,
)

/** A stock the user tracks (watchlist and/or holding). */
@Entity(tableName = "stocks")
data class StockEntity(
    @PrimaryKey val symbol: String,
    val name: String,
    val isin: String,
    /** Comma-separated extra names to match in news ("Infy", "Infosys BPM"...). */
    val aliases: String = "",
    val addedAt: Long = System.currentTimeMillis(),
    /** NSE industry text, e.g. "Computers - Software". */
    val industry: String = "",
    /** Macro-exposure bucket (see domain.Sectors), user-editable. */
    val sector: String = "OTHER",
    /** LONG or SWING (domain.engine.Horizon). */
    val horizon: String = "LONG",
    /** True once the user explicitly chooses a sector, so auto-detection never overrides "OTHER". */
    @ColumnInfo(defaultValue = "0")
    val sectorUserChosen: Boolean = false,
)

/** User's position. One aggregated lot per stock (qty, average price, first buy date). */
@Entity(tableName = "holdings")
data class HoldingEntity(
    @PrimaryKey val symbol: String,
    val qty: Double,
    val avgPrice: Double,
    /** ISO yyyy-MM-dd, nullable when unknown. */
    val buyDate: String?,
)

@Entity(tableName = "prices")
data class PriceEntity(
    @PrimaryKey val symbol: String,
    val date: String,
    val close: Double,
    val prevClose: Double?,
)
