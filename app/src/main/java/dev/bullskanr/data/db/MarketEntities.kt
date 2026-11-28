package dev.bullskanr.data.db

import androidx.room.Entity
import androidx.room.Index

/** Daily close for every NSE equity (from bhavcopy), kept for momentum, volatility and reaction checks. */
@Entity(tableName = "price_history", primaryKeys = ["symbol", "date"], indices = [Index("date")])
data class PriceHistoryEntity(
    val symbol: String,
    val date: String,
    val close: Double,
)

/** Daily index closes (Nifty 50, sector indices, India VIX) from NSE ind_close_all files / live snapshot. */
@Entity(tableName = "index_history", primaryKeys = ["indexName", "date"])
data class IndexHistoryEntity(
    val indexName: String,
    val date: String,
    val close: Double,
    val pe: Double?,
)

/** Daily FII/FPI and DII net cash-market flows (₹ crore). */
@Entity(tableName = "flows", primaryKeys = ["date", "category"])
data class FlowEntity(
    val date: String,
    val category: String,
    val netCrore: Double,
)
