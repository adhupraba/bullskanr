package dev.bullskanr.pipeline

import androidx.room.withTransaction
import dev.bullskanr.data.Settings
import dev.bullskanr.data.db.AppDatabase
import dev.bullskanr.data.db.FlowEntity
import dev.bullskanr.data.db.IndexHistoryEntity
import dev.bullskanr.data.db.PriceEntity
import dev.bullskanr.data.db.PriceHistoryEntity
import dev.bullskanr.data.sources.nse.NseClient
import dev.bullskanr.domain.engine.PricePoint
import dev.bullskanr.domain.macro.RegimeHistory
import dev.bullskanr.domain.macro.RegimeInputs
import dev.bullskanr.domain.runCatchingCancellable
import java.time.LocalDate

/**
 * Prices, index history (Nifty, sector indices, India VIX) and FII/DII flows.
 * History is backfilled gradually from NSE's daily archive files (a few files per run; more while charging).
 */
class MarketData(
    private val db: AppDatabase,
    private val settings: Settings,
    private val nse: NseClient,
) {
    companion object {
        const val NIFTY = "NIFTY 50"
        const val VIX = "INDIA VIX"

        /** Enough FII rows to find five recent trading days; older ones are dropped by [RegimeHistory]. */
        private const val RECENT_FLOW_ROWS = 10
        const val PRICE_HISTORY_DAYS = 400L
        const val INDEX_HISTORY_DAYS = 400L
    }

    /**
     * Generates candidate calendar dates from [to] back to [from], including weekends so special
     * weekend sessions (e.g. Muhurat trading, Budget-day Saturdays) are discovered; non-trading days
     * 404 once and are cached in [Settings.noDataDates].
     */
    internal fun candidateDates(
        from: LocalDate,
        to: LocalDate,
    ): List<LocalDate> =
        generateSequence(to) { it.minusDays(1) }
            .takeWhile { !it.isBefore(from) }
            .toList()

    /**
     * Updates latest prices for [symbols], backfills up to [maxDays] missing trading days of price and index history,
     * and records today's FII/DII flows. Returns log lines.
     */
    suspend fun refresh(
        symbols: List<String>,
        today: LocalDate,
        maxDays: Int,
    ): List<String> {
        val log = mutableListOf<String>()
        val holidays = settings.noDataDates.toMutableSet()

        // Price history (all symbols per day, so newly added stocks already have history).
        val have = db.market().priceDates(today.minusDays(PRICE_HISTORY_DAYS).toString()).toSet()
        val missing =
            candidateDates(today.minusDays(PRICE_HISTORY_DAYS), today).filter {
                it.toString() !in have && it.toString() !in holidays
            }
        var fetched = 0
        var latestDay: LocalDate? = have.maxOrNull()?.let(LocalDate::parse)
        for (d in missing.take(maxDays)) {
            val rows =
                runCatchingCancellable { nse.bhavcopy(d) }.getOrElse {
                    log += "bhavcopy $d: ${it.message}"
                    continue
                }
            if (rows == null) {
                // Only HTTP 404 returns null; past dates without an archive are market holidays.
                if (d.isBefore(today)) holidays += d.toString()
                continue
            }
            db.withTransaction {
                db.market().upsertPrices(rows.map { (sym, r) -> PriceHistoryEntity(sym, d.toString(), r.close) })
                if (latestDay == null || d.isAfter(latestDay)) {
                    latestDay = d
                    db.prices().upsertAll(symbols.mapNotNull { s -> rows[s]?.let { PriceEntity(s, d.toString(), it.close, it.prevClose) } })
                }
            }
            fetched++
        }
        // Latest prices for stocks added after the last fetched day's file was stored.
        latestDay?.let { ld ->
            val current =
                db
                    .prices()
                    .all()
                    .filter { it.date == ld.toString() }
                    .map { it.symbol }
                    .toSet()
            val missingLatest = symbols.filter { it !in current }
            if (missingLatest.isNotEmpty()) {
                val hist =
                    missingLatest.mapNotNull { s ->
                        db.market().prices(s, ld.minusDays(10).toString()).takeLast(2).takeIf { it.isNotEmpty() }?.let {
                            s to
                                it
                        }
                    }
                db.prices().upsertAll(hist.map { (s, h) -> PriceEntity(s, h.last().date, h.last().close, h.getOrNull(h.size - 2)?.close) })
            }
        }
        log += "Price history: +$fetched days (${missing.size - fetched} still missing)"

        // Index history (Nifty 50, India VIX, sector indices).
        val haveIdx = db.market().indexDates(today.minusDays(INDEX_HISTORY_DAYS).toString()).toSet()
        val missingIdx =
            candidateDates(today.minusDays(INDEX_HISTORY_DAYS), today).filter {
                it.toString() !in haveIdx &&
                    it.toString() !in holidays
            }
        var idxFetched = 0
        for (d in missingIdx.take(maxDays * 2)) { // files are small (~18 KB)
            val rows =
                runCatchingCancellable { nse.indexCloses(d) }.getOrElse {
                    log += "indices $d: ${it.message}"
                    continue
                }
            if (rows == null) {
                // Only HTTP 404 returns null; non-404 errors and HTML challenge pages throw instead.
                if (d.isBefore(today)) holidays += d.toString()
                continue
            }
            db.market().upsertIndices(rows.map { IndexHistoryEntity(it.name, d.toString(), it.close, it.pe) })
            idxFetched++
        }
        log += "Index history: +$idxFetched days (${missingIdx.size - idxFetched} still missing)"
        settings.noDataDates = holidays.filter { LocalDate.parse(it).isAfter(today.minusDays(INDEX_HISTORY_DAYS + 5)) }.toSet()

        runCatchingCancellable { nse.fiiDii() }
            .onSuccess { rows ->
                db.market().upsertFlows(rows.map { FlowEntity(it.date.toString(), it.category, it.netCrore) })
                log +=
                    "FII/DII flows: ${rows.size} rows"
            }.onFailure {
                log += "FII/DII flows: ${it.message}"
            }
        return log
    }

    suspend fun priceHistory(
        symbol: String,
        today: LocalDate,
        days: Long = 120,
    ): List<PricePoint> =
        db.market().prices(symbol, today.minusDays(days).toString()).map { PricePoint(LocalDate.parse(it.date), it.close) }

    /** Market mood inputs from stored history; only recent data counts ([RegimeHistory]). */
    suspend fun regimeInputs(today: LocalDate): RegimeInputs {
        val vix = db.market().index(VIX, today.minusDays(30).toString())
        val nifty = db.market().index(NIFTY, today.minusDays(INDEX_HISTORY_DAYS).toString())
        val fii = db.market().recentFlows("FII", RECENT_FLOW_ROWS)
        return RegimeHistory.inputs(
            today,
            vix = vix.map { LocalDate.parse(it.date) to it.close },
            nifty = nifty.map { LocalDate.parse(it.date) to it.close },
            fii = fii.map { LocalDate.parse(it.date) to it.netCrore },
        )
    }
}
