package dev.bullskanr.ui.stocks

import android.app.Application
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import androidx.work.WorkManager
import dev.bullskanr.BullSkanrApp
import dev.bullskanr.data.StockRow
import dev.bullskanr.data.db.IndexHistoryEntity
import dev.bullskanr.data.db.StockEntity
import dev.bullskanr.data.db.StorySummary
import dev.bullskanr.data.db.SymbolEntity
import dev.bullskanr.data.db.UnreadCount
import dev.bullskanr.data.db.countsInAnalysis
import dev.bullskanr.data.observeStockRows
import dev.bullskanr.data.sources.nse.NseClient
import dev.bullskanr.domain.Action
import dev.bullskanr.domain.Dates
import dev.bullskanr.pipeline.MarketData
import dev.bullskanr.pipeline.RunMode
import dev.bullskanr.pipeline.ScoringService
import dev.bullskanr.work.CATCHUP_WORK
import dev.bullskanr.work.RunScheduler
import dev.bullskanr.work.RunStatus
import dev.bullskanr.work.WATCH_WORK
import dev.bullskanr.work.observeRunStatus
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.time.LocalDate
import kotlin.math.abs

/** Pre-parsed world event ready for [MarketCard] without JSON work during composition. */
data class MacroEventUi(
    val id: String,
    val title: String,
    val shocksText: String,
    val lastSeen: Long,
)

/** The two stock lists of the Stocks tab, always from the same rows. */
data class StockLists(
    val held: List<StockRow> = emptyList(),
    val watch: List<StockRow> = emptyList(),
)

/** Market context shown under the stock list. */
data class MarketSnapshot(
    /** Newest two Nifty 50 closes (newest first), for the level and the day's change. */
    val niftyRecent: List<IndexHistoryEntity> = emptyList(),
    val vix: IndexHistoryEntity? = null,
    val regimeScore: Double? = null,
    /** Recent world events the model linked to a market force. */
    val events: List<MacroEventUi> = emptyList(),
)

/** Stocks tab: tracked stocks with verdicts, the run status strip, market context and adding stocks. */
@OptIn(ExperimentalCoroutinesApi::class)
class StocksViewModel(
    app: Application,
) : AndroidViewModel(app) {
    private val graph = BullSkanrApp.graph(app)
    private val db = graph.db
    private val settings = graph.settings
    private val marketData by lazy { MarketData(db, settings, NseClient()) }

    private val todayFlow = MutableStateFlow(LocalDate.now())

    /** Call on screen resume so day-window queries stay accurate across midnight. */
    fun refreshDay() {
        val today = LocalDate.now()
        if (todayFlow.value != today) todayFlow.value = today
    }

    val rows: StateFlow<List<StockRow>> = db.observeStockRows().stateIn(viewModelScope, WHILE_SUBSCRIBED, emptyList())

    /**
     * Holdings and watchlist from one emission, so a stock never sits in both lists for a frame after a holding is
     * added or removed (the shared LazyColumn would crash on the duplicate key; UI-01).
     */
    val lists: StateFlow<StockLists> =
        rows
            .map(::split)
            .flowOn(Dispatchers.Default)
            .stateIn(viewModelScope, WHILE_SUBSCRIBED, StockLists())

    val runStatus: StateFlow<RunStatus> =
        WorkManager.getInstance(app).observeRunStatus().stateIn(viewModelScope, WHILE_SUBSCRIBED, RunStatus.Idle)

    /** When the latest full analysis finished without an error (a failed or stopped run doesn't count; UI-07). */
    val lastRunAt: StateFlow<Long?> =
        db
            .runs()
            .observeLatestFullOkAt()
            .stateIn(viewModelScope, WHILE_SUBSCRIBED, null)

    /** Why the latest full analysis didn't finish ("The last analysis failed"), or null when it did. */
    val lastRunProblem: StateFlow<String?> =
        db
            .runs()
            .observeLatestFullStatus()
            .map(::runProblem)
            .stateIn(viewModelScope, WHILE_SUBSCRIBED, null)

    val nextRunAt: StateFlow<Long> =
        settings.version.map { settings.nextRunAt }.stateIn(
            viewModelScope,
            WHILE_SUBSCRIBED,
            settings.nextRunAt,
        )

    /** False until a model that can read news exists (on-device file, or a configured hosted model). Disk checks run off the main thread. */
    val hasModel: StateFlow<Boolean> =
        settings.version
            .map {
                withContext(Dispatchers.IO) {
                    settings.resolveModel() != null ||
                        (settings.useHosted && graph.engines.hostedConfig() != null)
                }
            }.stateIn(viewModelScope, WHILE_SUBSCRIBED, true)

    /** About one month of closes per tracked stock, for the mini price lines. */
    val sparks: StateFlow<Map<String, List<Double>>> =
        combine(
            db
                .stocks()
                .observeAll()
                .map { list -> list.map { it.symbol } }
                .distinctUntilChanged(),
            todayFlow,
        ) { symbols, today -> symbols to today }
            .flatMapLatest { (symbols, today) ->
                if (symbols.isEmpty()) {
                    flowOf(emptyList())
                } else {
                    db.market().observePricesFor(symbols, today.minusDays(SPARK_DAYS).toString())
                }
            }.map { prices -> prices.groupBy({ it.symbol }, { it.close }) }
            .flowOn(Dispatchers.Default)
            .stateIn(viewModelScope, WHILE_SUBSCRIBED, emptyMap())

    /** Unread recent stories per stock (same 30-day window the score uses), for "3 stories not read yet". */
    val unread: StateFlow<Map<String, UnreadCount>> =
        todayFlow
            .flatMapLatest { db.stories().observeUnreadCounts(System.currentTimeMillis() - NEWS_WINDOW_DAYS * DAY_MS) }
            .map { rows -> rows.associateBy { it.symbol } }
            .flowOn(Dispatchers.Default)
            .stateIn(viewModelScope, WHILE_SUBSCRIBED, emptyMap())

    /** Previous different action per stock within the last 3 days, for "was Watch". */
    val previousActions: StateFlow<Map<String, String>> =
        todayFlow
            .flatMapLatest { db.signals().observeSince(System.currentTimeMillis() - RECENT_DAYS * DAY_MS) }
            .map { signals ->
                signals
                    .groupBy { it.symbol }
                    .mapNotNull { (symbol, history) ->
                        val latest = history.first().action
                        // Same kind only: Watch → Hold just means the user entered a holding.
                        history.firstOrNull { it.action != latest && Action.sameFamily(it.action, latest) }?.let { symbol to it.action }
                    }.toMap()
            }.flowOn(Dispatchers.Default)
            .stateIn(viewModelScope, WHILE_SUBSCRIBED, emptyMap())

    private val regimeScore =
        rows
            .map { all -> all.mapNotNull { it.signal }.maxByOrNull { it.createdAt }?.regimeScore }
            .distinctUntilChanged()

    val market: StateFlow<MarketSnapshot> =
        combine(
            db.market().observeRecentIndex("NIFTY 50", 2),
            db.market().observeLatestIndex("INDIA VIX"),
            regimeScore,
            todayFlow.flatMapLatest {
                db.stories().observeMacroSummary(System.currentTimeMillis() - RECENT_DAYS * DAY_MS)
            },
        ) { nifty, vix, regime, macro ->
            MarketSnapshot(nifty, vix, regime, marketEvents(macro))
        }.flowOn(Dispatchers.Default)
            .stateIn(viewModelScope, WHILE_SUBSCRIBED, MarketSnapshot())

    // ── adding stocks ──

    private val _searchResults = MutableStateFlow<List<SymbolEntity>>(emptyList())
    val searchResults: StateFlow<List<SymbolEntity>> = _searchResults.asStateFlow()

    /** Progress or error text while the NSE symbol list downloads; null when ready. */
    private val _symbolStatus = MutableStateFlow<String?>(null)
    val symbolStatus: StateFlow<String?> = _symbolStatus.asStateFlow()
    private var searchJob: Job? = null
    private var lastQuery = ""

    /** The add-stock sheet opened: start from an empty search, and make sure the symbol list is there (UI-03). */
    fun openSearch() {
        searchJob?.cancel()
        lastQuery = ""
        _searchResults.value = emptyList()
        ensureSymbols()
    }

    /** Downloads the NSE symbol list when missing or older than a week. */
    fun ensureSymbols(force: Boolean = false) =
        viewModelScope.launch {
            val stale = System.currentTimeMillis() - settings.symbolsLoadedAt > SYMBOLS_STALE_DAYS * DAY_MS
            if (!force && db.symbols().count() > 0 && !stale) return@launch
            _symbolStatus.value = "Downloading NSE symbol list…"
            runCatching { NseClient().symbolMaster() }
                .onSuccess { list ->
                    db.symbols().upsertAll(list.map { SymbolEntity(it.symbol, it.name, it.isin, it.series) })
                    settings.symbolsLoadedAt = System.currentTimeMillis()
                    _symbolStatus.value = null
                    // What was typed while the list downloaded found nothing; search it again now.
                    if (lastQuery.isNotEmpty()) search(lastQuery)
                }.onFailure { _symbolStatus.value = "Could not load symbol list: ${it.message}" }
        }

    /** Symbol prefix or name search; debounced and cancelled on new input so queries stay off the fast path. */
    fun search(query: String) {
        searchJob?.cancel()
        val q = query.trim()
        lastQuery = q
        if (q.length < MIN_QUERY_LEN) {
            _searchResults.value = emptyList()
            return
        }
        searchJob =
            viewModelScope.launch {
                delay(SEARCH_DEBOUNCE_MS)
                _searchResults.value = withContext(Dispatchers.IO) { db.symbols().search(q) }
            }
    }

    /**
     * Adds the stock, shows its price and chart at once from stored daily closes (no network, no model), and fetches
     * its own data in the background (prices, filings, results, insider trades, news) without waiting for a run.
     */
    fun addStock(symbol: SymbolEntity) =
        viewModelScope.launch {
            db.stocks().upsert(StockEntity(symbol.symbol, symbol.name, symbol.isin))
            withContext(Dispatchers.IO) { marketData.seedLatest(listOf(symbol.symbol), LocalDate.now(Dates.IST)) }
            RunScheduler.fetchStock(getApplication(), symbol.symbol)
        }

    // ── runs ──

    fun runNow() = RunScheduler.runNow(getApplication(), "manual")

    /** Stops whatever is running (plus any queued full run); background jobs stay scheduled for their next turn. */
    fun cancelRun() {
        val status = runStatus.value
        when (status.mode) {
            RunMode.FULL -> RunScheduler.cancel(getApplication())
            RunMode.CATCH_UP -> RunScheduler.stopBackground(getApplication(), CATCHUP_WORK)
            RunMode.WATCH -> RunScheduler.stopBackground(getApplication(), WATCH_WORK)
            RunMode.FETCH -> Unit // a new stock's short fetch isn't shown as a run
        }
        if (status.mode != RunMode.FULL && status.hasQueuedFull) {
            RunScheduler.cancel(getApplication())
        }
    }

    internal companion object {
        /** Holdings, most urgent verdict first (sell, trim, add, hold) then by score strength; watchlist buys first. */
        internal fun split(all: List<StockRow>): StockLists {
            val (held, watch) = all.partition { it.holding != null }
            return StockLists(
                held = held.sortedWith(byUrgency(HELD_URGENCY).thenByDescending { abs(it.signal?.score ?: 0.0) }),
                watch = watch.sortedWith(byUrgency(WATCH_URGENCY).thenByDescending { it.signal?.score ?: -9.0 }),
            )
        }

        /** A short line when the latest full run didn't finish; null when it did, is running, or none ran yet. */
        internal fun runProblem(status: String?): String? =
            when {
                status == null || status.startsWith("OK") || status == "RUNNING" -> null
                status.startsWith("CANCELLED") -> "The last analysis was stopped before it finished"
                status.startsWith("FAILED") -> "The last analysis failed; see Schedule → Recent runs"
                else -> "The last analysis didn't finish (the app was closed or updated)"
            }

        private val WHILE_SUBSCRIBED = SharingStarted.WhileSubscribed(5_000)
        private const val DAY_MS = 86_400_000L
        private const val SPARK_DAYS = 35L
        private const val NEWS_WINDOW_DAYS = 30L
        private const val RECENT_DAYS = 3L
        private const val SYMBOLS_STALE_DAYS = 7L
        private const val SEARCH_DEBOUNCE_MS = 150L
        private const val MIN_QUERY_LEN = 2
        private val HELD_URGENCY = listOf(Action.SELL, Action.TRIM, Action.ADD, Action.HOLD).map { it.name }
        private val WATCH_URGENCY = listOf(Action.BUY, Action.AVOID, Action.WATCH).map { it.name }

        /** Orders rows by the position of their action in [order]; unknown actions last. */
        private fun byUrgency(order: List<String>): Comparator<StockRow> =
            compareBy { row -> order.indexOf(row.signal?.action).takeIf { it >= 0 } ?: order.size }

        /**
         * Only events the model linked to a market force and that count in the analysis (a single unknown outlet
         * doesn't), pre-formatted for [MarketCard].
         */
        internal fun marketEvents(stories: List<StorySummary>): List<MacroEventUi> =
            stories.mapNotNull { s ->
                val shocks = if (s.countsInAnalysis()) ScoringService.parseMacroShocks(s) else emptyList()
                if (shocks.isEmpty()) {
                    null
                } else {
                    MacroEventUi(
                        id = s.id,
                        title = s.title,
                        shocksText = shocks.joinToString(", ") { "${it.factor.label} ${if (it.direction > 0) "up" else "down"}" },
                        lastSeen = s.lastSeen,
                    )
                }
            }
    }
}
