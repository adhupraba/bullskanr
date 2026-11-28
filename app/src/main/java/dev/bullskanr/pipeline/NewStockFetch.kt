package dev.bullskanr.pipeline

import dev.bullskanr.data.db.AppDatabase
import dev.bullskanr.domain.Dates
import java.time.LocalDate

/** The [RunMode.FETCH] run of [AnalysisPipeline], kept apart from the analysis modes. */
internal class NewStockFetch(
    private val db: AppDatabase,
    private val market: MarketData,
    private val news: NewsFetcher,
    private val company: CompanyFilings,
    private val log: RunLog,
) {
    /**
     * Right after a stock is added: prices, its filings, results, insider trades, shareholding and news, so its page
     * fills in within a minute or two. No model and no scoring: the next full run reads the news and scores every
     * stock together, so verdicts stay comparable.
     */
    suspend fun fetch(
        symbol: String?,
        progress: suspend (String) -> Unit,
    ): RunReport {
        val stock = symbol?.let { db.stocks().get(it) }
        if (stock == null) {
            log.note("Nothing to fetch: ${symbol ?: "no stock"} is no longer tracked")
            return RunReport.empty(RunMode.FETCH, log.warnings)
        }
        val sym = stock.symbol
        val now = System.currentTimeMillis()
        val today = LocalDate.now(Dates.IST)
        progress("$sym: prices")
        val tracked = db.stocks().all().map { it.symbol }
        log.attempt("Prices") { market.refreshPrices(tracked, today, maxDays = FETCH_PRICE_DAYS).forEach(log::note) }
        val fetched = news.fetch(listOf(stock), now, today, progress, includeFilings = true, includeMarket = false)
        progress("$sym: results, insiders, ownership")
        var newFilings = 0
        log.attempt("$sym insider trades") { company.refreshInsiderTrades(sym) }
        log.attempt("$sym shareholding") { company.refreshOwnership(sym) }
        log.attempt("$sym financials") { newFilings += company.refreshResults(sym) }
        log.note("Fetched $sym; its news is read and it is scored in the next full analysis")
        return RunReport
            .empty(RunMode.FETCH, log.warnings)
            .copy(stocks = 1, newItems = fetched.newItems, newStories = fetched.newStoryIds.size, newFilings = newFilings)
    }

    private companion object {
        /** Days of the daily price file a new stock's fetch may download: enough for its 1M chart on a new phone. */
        const val FETCH_PRICE_DAYS = 40
    }
}
