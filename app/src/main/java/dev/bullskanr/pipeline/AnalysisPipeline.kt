package dev.bullskanr.pipeline

import android.content.Context
import dev.bullskanr.BullSkanrApp
import dev.bullskanr.data.Settings
import dev.bullskanr.data.db.AppDatabase
import dev.bullskanr.data.db.RunEntity
import dev.bullskanr.data.db.StockEntity
import dev.bullskanr.data.sources.nse.NseClient
import dev.bullskanr.domain.Action
import dev.bullskanr.domain.Dates
import dev.bullskanr.domain.engine.ScoringConfig
import dev.bullskanr.domain.news.WatchWords
import kotlinx.coroutines.CancellationException
import java.time.LocalDate

/**
 * One analysis run, in three modes ([RunMode]): fetch public data, read news with a model, score every stock.
 * Only one run at a time ([PipelineLock]). Each run is logged in the runs table (Schedule → Recent runs).
 */
class AnalysisPipeline(
    context: Context,
    private val db: AppDatabase,
    private val settings: Settings,
    config: ScoringConfig,
    private val nse: NseClient = NseClient(),
) {
    private val log = RunLog()
    private val market = MarketData(db, settings, nse)
    private val news = NewsFetcher(db, settings, nse, log)
    private val company = CompanyFilings(db, nse, log)
    private val tagging = TaggingService(context, db, settings, BullSkanrApp.graph(context).engines)
    private val scoring = ScoringService(db, market, config)

    /** Reports which model is reading news right now (set per run). */
    private var onModel: suspend (ActiveModel?) -> Unit = {}

    suspend fun run(
        mode: RunMode,
        trigger: String,
        onModel: suspend (ActiveModel?) -> Unit = {},
        progress: suspend (String) -> Unit,
    ): RunReport {
        this.onModel = onModel
        // FULL waits for a running job; background modes simply skip if something else is running.
        if (mode == RunMode.FULL) {
            PipelineLock.mutex.lock()
        } else if (!PipelineLock.mutex.tryLock()) {
            return RunReport.empty(mode, skipped = true)
        }
        try {
            val runId =
                db.runs().insert(
                    RunEntity(startedAt = System.currentTimeMillis(), trigger = "$trigger · ${mode.name.lowercase()}", status = "RUNNING"),
                )
            db.runs().prune() // keep only the newest 15 run logs
            try {
                val report =
                    when (mode) {
                        RunMode.FULL -> full(progress)
                        RunMode.CATCH_UP -> catchUp(progress)
                        RunMode.WATCH -> watch(progress)
                    }
                db.runs().finish(runId, System.currentTimeMillis(), summary(report), log.text())
                // Quiet hourly checks would push real runs out of the 15-entry log; keep them only if they did something.
                val quiet = report.tagged == 0 && report.alerts.isEmpty() && report.errors.isEmpty()
                if (mode == RunMode.WATCH && quiet) db.runs().delete(runId)
                return report
            } catch (e: CancellationException) {
                db.runs().finish(runId, System.currentTimeMillis(), "CANCELLED", log.text())
                throw e
            } catch (e: Exception) {
                log.note("✗ ${e.stackTraceToString().take(2000)}")
                db.runs().finish(runId, System.currentTimeMillis(), "FAILED: ${e.message?.take(100)}", log.text())
                throw e
            }
        } finally {
            PipelineLock.mutex.unlock()
        }
    }

    // ───────────── modes ─────────────

    /** Scheduled or manual: everything, news read within the user's time budget. */
    private suspend fun full(progress: suspend (String) -> Unit): RunReport {
        val now = System.currentTimeMillis()
        val today = LocalDate.now(Dates.IST)
        val stocks = db.stocks().all()
        if (stocks.isEmpty()) {
            log.note("No stocks in watchlist")
            return RunReport.empty(RunMode.FULL, log.warnings)
        }
        progress("Market data")
        log.attempt("Market data") { market.refresh(stocks.map { it.symbol }, today, maxDays = 15).forEach(log::note) }

        val fetched = news.fetch(stocks, now, today, progress, includeFilings = true)
        var newFilings = 0
        for ((i, stock) in stocks.withIndex()) {
            val sym = stock.symbol
            progress("[${i + 1}/${stocks.size}] $sym: results, insiders, ownership")
            log.attempt("$sym insider trades") { company.refreshInsiderTrades(sym) }
            log.attempt("$sym shareholding") { company.refreshOwnership(sym) }
            log.attempt("$sym financials") { newFilings += company.refreshResults(sym) }
        }
        cleanup(now)

        val budget = settings.tagBudgetMinutes * 60_000L
        val tag = tagging.run(stocks, now, System.currentTimeMillis() + budget, progress = progress, note = log::note, onModel = onModel)
        if (tag.skippedNoModel) log.warning("On-device model not installed, so news isn't read yet")

        progress("Scoring")
        val scored = scoring.scoreAll(today, System.currentTimeMillis())
        return report(RunMode.FULL, stocks, fetched, tag, newFilings, scored, scoring.alertsFor(tag.taggedIds))
    }

    /** While charging and idle: read the whole backlog and extend price history. */
    private suspend fun catchUp(progress: suspend (String) -> Unit): RunReport {
        val now = System.currentTimeMillis()
        val today = LocalDate.now(Dates.IST)
        val stocks = db.stocks().all()
        if (stocks.isEmpty()) return RunReport.empty(RunMode.CATCH_UP)
        progress("Extending price history")
        log.attempt("Market history") { market.refresh(stocks.map { it.symbol }, today, maxDays = 60).forEach(log::note) }
        val deadline = System.currentTimeMillis() + CATCH_UP_BUDGET_MS
        val tag = tagging.run(stocks, now, deadline, progress = progress, note = log::note, onModel = onModel)
        val scored = if (tag.tagged + tag.fallback > 0) scoring.scoreAll(today, System.currentTimeMillis()) else emptyList()
        return report(RunMode.CATCH_UP, stocks, Fetched.None, tag, 0, scored, scoring.alertsFor(tag.taggedIds))
    }

    /** Hourly: headlines only; reads breaking stories at once so alerts are timely. */
    private suspend fun watch(progress: suspend (String) -> Unit): RunReport {
        val now = System.currentTimeMillis()
        val today = LocalDate.now(Dates.IST)
        val stocks = db.stocks().all()
        if (stocks.isEmpty()) return RunReport.empty(RunMode.WATCH)
        val fetched = news.fetch(stocks, now, today, progress, includeFilings = false)
        val breaking =
            fetched.newStoryIds
                .mapNotNull { db.stories().get(it) }
                .filter { it.taggedAt == null && WatchWords.matches(it.title) }
                .map { it.id }
                .toSet()
        log.note("Watch: ${fetched.newStoryIds.size} new stories, ${breaking.size} breaking")
        if (breaking.isEmpty()) {
            return RunReport.empty(RunMode.WATCH, log.warnings).copy(
                stocks = stocks.size,
                newItems = fetched.newItems,
                newStories = fetched.newStoryIds.size,
            )
        }
        val deadline = System.currentTimeMillis() + WATCH_BUDGET_MS
        val tag = tagging.run(stocks, now, deadline, onlyIds = breaking, progress = progress, note = log::note, onModel = onModel)
        val scored = if (tag.tagged > 0) scoring.scoreAll(today, System.currentTimeMillis()) else emptyList()
        return report(RunMode.WATCH, stocks, fetched, tag, 0, scored, scoring.alertsFor(tag.taggedIds))
    }

    private fun report(
        mode: RunMode,
        stocks: List<StockEntity>,
        f: Fetched,
        tag: TaggingService.Result,
        newFilings: Int,
        scored: List<ScoredStock>,
        alerts: List<Alert>,
    ): RunReport {
        val changes =
            scored
                // A switch between held and not-held verdicts comes from the user's own edit, not the market.
                .filter {
                    it.previousAction != it.signal.action &&
                        (it.previousAction == null || Action.sameFamily(it.previousAction, it.signal.action))
                }.map { SignalChange(it.signal.symbol, it.previousAction, it.signal.action) }
        val signals = scored.associate { it.signal.symbol to it.signal.action }
        log.note("Signals: $signals")
        return RunReport(
            mode = mode,
            stocks = stocks.size,
            newItems = f.newItems,
            newStories = f.newStoryIds.size,
            tagged = tag.tagged,
            untaggedLeft = tag.remaining,
            newFilings = newFilings,
            changes = changes,
            signals = signals,
            alerts = alerts,
            errors = log.warnings,
        )
    }

    /** "OK · 7 stocks · 13 new stories · 108 read · 0 waiting · …" for the run list. */
    private fun summary(r: RunReport) =
        "OK · ${r.stocks} stocks · ${r.newStories} new stories · ${r.tagged} read · " +
            "${r.untaggedLeft} waiting · ${r.newFilings} new results · ${r.changes.size} changes" +
            (if (r.alerts.isNotEmpty()) " · ${r.alerts.size} alerts" else "") +
            (if (r.errors.isNotEmpty()) " · ${r.errors.size} warnings" else "")

    /** Drops news older than four months and price history older than needed. */
    private suspend fun cleanup(now: Long) {
        db.items().deleteOlderThan(now - RETENTION_MS)
        db.stories().deleteOlderThan(now - RETENTION_MS)
        db.market().deletePricesBefore(LocalDate.now(Dates.IST).minusDays(MarketData.PRICE_HISTORY_DAYS + 30).toString())
    }

    companion object {
        private const val RETENTION_MS = 120 * 86_400_000L
        private const val CATCH_UP_BUDGET_MS = 90 * 60_000L
        private const val WATCH_BUDGET_MS = 5 * 60_000L

        /** "BUY" → "Buy"; unknown names pass through. */
        fun actionLabel(name: String?) = name?.let { runCatching { Action.valueOf(it).label }.getOrDefault(it) } ?: "-"
    }
}
