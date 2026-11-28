package dev.bullskanr.data.db

/**
 * The latest price of [symbol] taken from its stored daily closes: the newest close, with the one before it as the
 * previous close for the day's change. Null when there are none. Prices don't need the model or an analysis: every
 * stored day holds the close of every NSE stock, so a newly added stock usually has them already.
 */
fun latestPriceFrom(
    symbol: String,
    closes: List<PriceHistoryEntity>,
): PriceEntity? {
    val sorted = closes.sortedBy { it.date }
    val last = sorted.lastOrNull() ?: return null
    return PriceEntity(symbol, last.date, last.close, sorted.getOrNull(sorted.size - 2)?.close)
}
