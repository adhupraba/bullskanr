package dev.bullskanr.data

import dev.bullskanr.data.db.AppDatabase
import dev.bullskanr.data.db.HoldingEntity
import dev.bullskanr.data.db.PriceEntity
import dev.bullskanr.data.db.SignalEntity
import dev.bullskanr.data.db.StockEntity
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flowOn

/** Everything the app shows about one tracked stock: the stock, the user's position, today's price and the latest verdict. */
data class StockRow(
    val stock: StockEntity,
    val holding: HoldingEntity?,
    val price: PriceEntity?,
    val signal: SignalEntity?,
) {
    /** Market value of the position, or null when not held or not priced yet. */
    val positionValue: Double? get() = holding?.let { h -> price?.close?.let { it * h.qty } }
}

/** Tracked stocks joined with holdings, prices and latest signals; holdings first, then by symbol. */
fun AppDatabase.observeStockRows(): Flow<List<StockRow>> =
    combine(
        stocks().observeAll(),
        holdings().observeAll(),
        prices().observeAll(),
        signals().observeLatest(),
    ) { stocks, holdings, prices, signals ->
        val h = holdings.associateBy { it.symbol }
        val p = prices.associateBy { it.symbol }
        val s = signals.associateBy { it.symbol }
        stocks
            .map { StockRow(it, h[it.symbol], p[it.symbol], s[it.symbol]) }
            .sortedWith(compareByDescending<StockRow> { it.holding != null }.thenBy { it.stock.symbol })
    }.flowOn(Dispatchers.Default).distinctUntilChanged()

/** Total market value of priced holdings without joining stocks or signals. */
fun AppDatabase.observePortfolioValue(): Flow<Double> =
    combine(holdings().observeAll(), prices().observeAll()) { holdings, prices ->
        val p = prices.associateBy { it.symbol }
        holdings.sumOf { h -> p[h.symbol]?.close?.let { it * h.qty } ?: 0.0 }
    }.flowOn(Dispatchers.Default).distinctUntilChanged()

/** Value of every priced holding. */
fun List<StockRow>.portfolioValue(): Double = sumOf { it.positionValue ?: 0.0 }
