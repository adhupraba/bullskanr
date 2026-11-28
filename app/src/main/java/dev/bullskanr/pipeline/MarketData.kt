package dev.bullskanr.pipeline

import androidx.room.withTransaction
import dev.bullskanr.data.Settings
import dev.bullskanr.data.db.AppDatabase
import dev.bullskanr.data.db.FlowEntity
import dev.bullskanr.data.db.IndexHistoryEntity
import dev.bullskanr.data.db.PriceEntity
import dev.bullskanr.data.db.PriceHistoryEntity
import dev.bullskanr.data.db.latestPriceFrom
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

        /** How far back a stored close may be to serve as a stock's latest price; its date is shown with it. */
        private const val SEED_LOOKBACK_DAYS = 30L
        private const val MIN_PROBE_BUFFER = 10
        private const val MAX_CONSECUTIVE_ERRORS = 5

        /**
         * Backfills up to [targetDays] actual trading days from [candidates] (stopping after [maxProbes] network
         * attempts or [MAX_CONSECUTIVE_ERRORS] non-404 failures so unreachable endpoints don't spin across a year).
         * HTTP 404 responses for dates before [today] are recorded in [holidays].
         */
        internal suspend fun <T> backfillDays(
            candidates: List<LocalDate>,
            today: LocalDate,
            targetDays: Int,
            holidays: MutableSet<String>,
            maxProbes: Int = maxOf(targetDays * 2, targetDays + MIN_PROBE_BUFFER),
            fetch: suspend (LocalDate) -> T?,
            onSuccess: suspend (LocalDate, T) -> Unit,
            onError: (LocalDate, Throwable) -> Unit,
        ): Int {
            var fetched = 0
            var probes = 0
            var consecutiveErrors = 0
            for (d in candidates) {
                if (fetched >= targetDays || probes >= maxProbes) break
                probes++
                val result = runCatchingCancellable { fetch(d) }
                val rows =
                    result.getOrElse { e ->
                        onError(d, e)
                        consecutiveErrors++
                        if (consecutiveErrors >= MAX_CONSECUTIVE_ERRORS) break
                        continue
                    }
                consecutiveErrors = 0
                if (rows == null) {
                    // Only HTTP 404 returns null; non-404 errors and HTML challenge pages throw instead.
                    if (d.isBefore(today)) holidays += d.toString()
                    continue
                }
                onSuccess(d, rows)
                fetched++
            }
            return fetched
        }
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

        log += fetchPriceDays(symbols, today, maxDays, holidays)

        // Index history (Nifty 50, India VIX, sector indices).
        val haveIdx = db.market().indexDates(today.minusDays(INDEX_HISTORY_DAYS).toString()).toSet()
        val missingIdx =
            candidateDates(today.minusDays(INDEX_HISTORY_DAYS), today).filter {
                it.toString() !in haveIdx &&
                    it.toString() !in holidays
            }
        val idxFetched =
            backfillDays(
                candidates = missingIdx,
                today = today,
                targetDays = maxDays * 2, // files are small (~18 KB)
                holidays = holidays,
                fetch = nse::indexCloses,
                onSuccess = { d, rows ->
                    db.market().upsertIndices(rows.map { IndexHistoryEntity(it.name, d.toString(), it.close, it.pe) })
                },
                onError = { d, e -> log += "indices $d: ${e.message}" },
            )
        val idxRemaining = (missingIdx.count { it.toString() !in holidays } - idxFetched).coerceAtLeast(0)
        log += "Index history: +$idxFetched days ($idxRemaining still missing)"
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

    /**
     * Prices only (no index history or fund flows), for a stock just added: fetches up to [maxDays] missing days of
     * NSE's daily price file (every stock's close) and makes sure each of [symbols] has a latest price. Returns log lines.
     */
    suspend fun refreshPrices(
        symbols: List<String>,
        today: LocalDate,
        maxDays: Int,
    ): List<String> {
        val holidays = settings.noDataDates.toMutableSet()
        val log = fetchPriceDays(symbols, today, maxDays, holidays)
        settings.noDataDates = holidays.filter { LocalDate.parse(it).isAfter(today.minusDays(INDEX_HISTORY_DAYS + 5)) }.toSet()
        return log
    }

    /**
     * Each of [symbols] gets a latest price from its stored daily closes when it has none or an older one. No network,
     * so a stock shows its price, day change and chart the moment it is added, before any run (see [latestPriceFrom]).
     */
    suspend fun seedLatest(
        symbols: Collection<String>,
        today: LocalDate,
    ) {
        if (symbols.isEmpty()) return
        val current = db.prices().all().associateBy { it.symbol }
        val rows =
            symbols.mapNotNull { s ->
                val latest =
                    latestPriceFrom(s, db.market().prices(s, today.minusDays(SEED_LOOKBACK_DAYS).toString())) ?: return@mapNotNull null
                val existing = current[s]
                latest.takeIf { p ->
                    existing == null ||
                        existing.date < p.date ||
                        (existing.date == p.date && existing.prevClose == null && p.prevClose != null)
                }
            }
        if (rows.isNotEmpty()) db.prices().upsertAll(rows)
    }

    /** Fetches missing days of the daily price file, newest first, updating [holidays] with dates that have none. */
    private suspend fun fetchPriceDays(
        symbols: List<String>,
        today: LocalDate,
        maxDays: Int,
        holidays: MutableSet<String>,
    ): List<String> {
        val log = mutableListOf<String>()
        // Price history (all symbols per day, so newly added stocks already have history).
        val have = db.market().priceDates(today.minusDays(PRICE_HISTORY_DAYS).toString()).toSet()
        val missing =
            candidateDates(today.minusDays(PRICE_HISTORY_DAYS), today).filter {
                it.toString() !in have && it.toString() !in holidays
            }
        var latestDay: LocalDate? = have.maxOrNull()?.let(LocalDate::parse)
        val fetched =
            backfillDays(
                candidates = missing,
                today = today,
                targetDays = maxDays,
                holidays = holidays,
                fetch = nse::bhavcopy,
                onSuccess = { d, rows ->
                    db.withTransaction {
                        db.market().upsertPrices(rows.map { (sym, r) -> PriceHistoryEntity(sym, d.toString(), r.close) })
                        if (latestDay == null || d.isAfter(latestDay)) {
                            latestDay = d
                            db.prices().upsertAll(
                                symbols.mapNotNull { s -> rows[s]?.let { PriceEntity(s, d.toString(), it.close, it.prevClose) } },
                            )
                        }
                    }
                },
                onError = { d, e -> log += "bhavcopy $d: ${e.message}" },
            )
        // Stocks added since the last fetched day's file was stored get their latest price from history.
        seedLatest(symbols, today)
        val remaining = (missing.count { it.toString() !in holidays } - fetched).coerceAtLeast(0)
        log += "Price history: +$fetched days ($remaining still missing)"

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
