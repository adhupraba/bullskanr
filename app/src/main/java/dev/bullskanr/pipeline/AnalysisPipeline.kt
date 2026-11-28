package dev.bullskanr.pipeline

import android.content.Context
import dev.bullskanr.BullSkanrApp
import dev.bullskanr.data.SecretStore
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
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.withContext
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
    secrets: SecretStore = BullSkanrApp.graph(context).secrets,
) {
    private val log = RunLog()
    private val market = MarketData(db, settings, nse)
    private val news = NewsFetcher(db, secrets, nse, log)
    private val company = CompanyFilings(db, nse, log)
    private val tagging = TaggingService(context, db, settings, BullSkanrApp.graph(context).engines)
    private val scoring = ScoringService(db, market, config)

    /** Reports which model is reading news right now (set per run). */
    private var onModel: suspend (ActiveModel?) -> Unit = {}

    suspend fun run(
        mode: RunMode,
        trigger: String,
        /** The stock a [RunMode.FETCH] run is for. */
        symbol: String? = null,
        onModel: suspend (ActiveModel?) -> Unit = {},
        progress: suspend (String) -> Unit,
    ): RunReport {
        this.onModel = onModel
        // FULL waits for a running job; background modes simply skip if something else is running.
        if (mode == RunMode.FULL) {
            PipelineLock.enterFullWait()
            try {
                PipelineLock.mutex.lock()
            } finally {
                PipelineLock.exitFullWait()
            }
        } else if (!PipelineLock.mutex.tryLock()) {
            return RunReport.empty(mode, skipped = true)
        }
        try {
            PipelineLock.activeMode.set(mode)
            val runId =
                db.runs().insert(
                    RunEntity(startedAt = System.currentTimeMillis(), trigger = "$trigger · ${mode.name.lowercase()}", status = "RUNNING"),
                )
            return executeTrackedRun(
                runId = runId,
                prune = { db.runs().prune() },
                finish = { id, finishedAt, status, logText -> db.runs().finish(id, finishedAt, status, logText) },
                delete = { id -> db.runs().delete(id) },
                recordNote = log::note,
                logText = log::text,
                summaryOf = ::summary,
                shouldDelete = { report ->
                    // Quiet hourly checks would push real runs out of the 15-entry log; keep them only if they did something.
                    mode == RunMode.WATCH && report.tagged == 0 && report.alerts.isEmpty() && report.errors.isEmpty()
                },
            ) {
                when (mode) {
                    RunMode.FULL -> full(progress)
                    RunMode.CATCH_UP -> catchUp(progress)
                    RunMode.WATCH -> watch(progress)
                    RunMode.FETCH -> NewStockFetch(db, market, news, company, log).fetch(symbol, progress)
                }
            }
        } finally {
            PipelineLock.activeMode.set(null)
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
        val symbols = stocks.map { it.symbol }
        progress("Market data")
        log.attempt("Market data") { market.refresh(symbols, today, maxDays = FULL_PRICE_DAYS).forEach(log::note) }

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
        val tag = readNews(stocks, now, System.currentTimeMillis() + budget, progress = progress)
        if (tag.skippedNoModel) log.warning("On-device model not installed, so news isn't read yet")

        progress("Scoring")
        val scored = scoring.scoreAll(today, System.currentTimeMillis(), onlySymbols = symbols.toSet())
        val alerts = scoring.alertsFor((tag.taggedIds + fetched.nowCountingIds).distinct(), System.currentTimeMillis())
        return report(RunMode.FULL, stocks, fetched, tag, newFilings, scored, alerts)
    }

    /** While charging and idle: read the whole backlog and extend price history. */
    private suspend fun catchUp(progress: suspend (String) -> Unit): RunReport {
        val now = System.currentTimeMillis()
        val today = LocalDate.now(Dates.IST)
        val stocks = db.stocks().all()
        if (stocks.isEmpty()) return RunReport.empty(RunMode.CATCH_UP)
        val symbols = stocks.map { it.symbol }
        progress("Extending price history")
        log.attempt("Market history") { market.refresh(symbols, today, maxDays = 60).forEach(log::note) }
        val deadline = System.currentTimeMillis() + CATCH_UP_BUDGET_MS
        val tag = readNews(stocks, now, deadline, shouldYield = { PipelineLock.isFullWaiting }, progress = progress)
        val scored =
            if (tag.tagged + tag.fallback > 0) {
                scoring.scoreAll(today, System.currentTimeMillis(), onlySymbols = symbols.toSet())
            } else {
                emptyList()
            }
        val alerts = scoring.alertsFor(tag.taggedIds, System.currentTimeMillis())
        return report(RunMode.CATCH_UP, stocks, Fetched.None, tag, 0, scored, alerts)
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
        // Stories a second outlet now confirms change the score and may alert, even with nothing new to read.
        val nowCounting = fetched.nowCountingIds
        if (breaking.isEmpty() && nowCounting.isEmpty()) {
            return RunReport.empty(RunMode.WATCH, log.warnings).copy(
                stocks = stocks.size,
                newItems = fetched.newItems,
                newStories = fetched.newStoryIds.size,
            )
        }
        val deadline = System.currentTimeMillis() + WATCH_BUDGET_MS
        val tag =
            if (breaking.isEmpty()) {
                TaggingService.Result(0, 0, 0, emptyList())
            } else {
                readNews(stocks, now, deadline, onlyIds = breaking, progress = progress)
            }
        val scored =
            if (tag.tagged > 0 || nowCounting.isNotEmpty()) {
                scoring.scoreAll(today, System.currentTimeMillis(), onlySymbols = stocks.map { it.symbol }.toSet())
            } else {
                emptyList()
            }
        val alerts = scoring.alertsFor((tag.taggedIds + nowCounting).distinct(), System.currentTimeMillis())
        return report(RunMode.WATCH, stocks, fetched, tag, 0, scored, alerts)
    }

    private suspend fun readNews(
        stocks: List<StockEntity>,
        now: Long,
        deadline: Long,
        onlyIds: Set<String>? = null,
        shouldYield: () -> Boolean = { false },
        progress: suspend (String) -> Unit,
    ): TaggingService.Result {
        val result =
            log.attempt("News reading") {
                tagging.run(
                    stocks,
                    now,
                    deadline,
                    onlyIds = onlyIds,
                    shouldYield = shouldYield,
                    progress = progress,
                    note = log::note,
                    onModel = onModel,
                )
            }
        if (result == null) onModel(null)
        val tag = result ?: TaggingService.Result(0, 0, 0, emptyList())
        if (tag.loadError != null) log.warning("News not read: ${tag.loadError}")
        return tag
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
        // New scoring rules change verdicts by themselves; say so, so the changes in this run make sense.
        scored
            .firstNotNullOfOrNull { s ->
                s.previousConfig?.takeIf { it.isNotEmpty() && it != s.signal.configVersion }?.let {
                    it to
                        s.signal.configVersion
                }
            }?.let { (old, new) ->
                log.note("Scoring rules updated ($old → $new): some verdict changes in this run come from the new rules")
            }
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
            taggedHosted = tag.taggedHosted,
            taggedOnDevice = tag.taggedOnDevice,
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
        private const val FULL_PRICE_DAYS = 25
        private const val CATCH_UP_BUDGET_MS = 90 * 60_000L
        private const val WATCH_BUDGET_MS = 5 * 60_000L
        private const val MAX_STACKTRACE_CHARS = 2000
        private const val MAX_ERROR_CHARS = 100

        /**
         * Prunes old run logs and executes [execute], always persisting the final status (`OK`, `CANCELLED`,
         * or `FAILED`) and log under [NonCancellable] so coroutine cancellation cannot leave a row stuck as `RUNNING`.
         */
        internal suspend fun <T> executeTrackedRun(
            runId: Long,
            prune: suspend () -> Unit,
            finish: suspend (id: Long, finishedAt: Long, status: String, logText: String) -> Unit,
            delete: suspend (id: Long) -> Unit,
            recordNote: (String) -> Unit,
            logText: () -> String,
            summaryOf: (T) -> String,
            shouldDelete: (T) -> Boolean,
            nowMs: () -> Long = System::currentTimeMillis,
            execute: suspend () -> T,
        ): T {
            try {
                prune() // keep only the newest 15 run logs
                val report = execute()
                withContext(NonCancellable) {
                    finish(runId, nowMs(), summaryOf(report), logText())
                    if (shouldDelete(report)) delete(runId)
                }
                return report
            } catch (e: CancellationException) {
                withContext(NonCancellable) {
                    finish(runId, nowMs(), "CANCELLED", logText())
                }
                throw e
            } catch (e: Exception) {
                recordNote("✗ ${e.stackTraceToString().take(MAX_STACKTRACE_CHARS)}")
                withContext(NonCancellable) {
                    finish(runId, nowMs(), "FAILED: ${e.message?.take(MAX_ERROR_CHARS)}", logText())
                }
                throw e
            }
        }

        /** "BUY" → "Buy"; unknown names pass through. */
        fun actionLabel(name: String?) = name?.let { runCatching { Action.valueOf(it).label }.getOrDefault(it) } ?: "-"
    }
}
