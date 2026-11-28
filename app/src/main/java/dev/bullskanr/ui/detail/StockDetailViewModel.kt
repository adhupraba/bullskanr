package dev.bullskanr.ui.detail

import android.app.Application
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import androidx.room.withTransaction
import dev.bullskanr.BullSkanrApp
import dev.bullskanr.data.StockRow
import dev.bullskanr.data.db.HoldingEntity
import dev.bullskanr.data.db.PriceHistoryEntity
import dev.bullskanr.data.db.StockEntity
import dev.bullskanr.data.db.StorySummary
import dev.bullskanr.data.observePortfolioValue
import dev.bullskanr.domain.engine.ScoringConfig
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.shareIn
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import java.time.LocalDate

/** A tracked stock with its verdict card content; [verdict] is null until the stock has been analysed. */
data class StockPage(
    val row: StockRow,
    val verdict: VerdictUi?,
)

/** One stock's detail page: verdict, position, results, ownership, news, and the stock's settings. */
@OptIn(ExperimentalCoroutinesApi::class)
class StockDetailViewModel(
    app: Application,
    val symbol: String,
) : AndroidViewModel(app) {
    private val graph = BullSkanrApp.graph(app)
    private val db = graph.db

    /** Versioned scoring parameters, for the verdict thresholds and weights. */
    private val config: ScoringConfig get() = graph.config

    private val todayFlow = MutableStateFlow(LocalDate.now())

    /** Call on screen resume so day-window queries stay accurate across midnight. */
    fun refreshDay() {
        val today = LocalDate.now()
        if (todayFlow.value != today) todayFlow.value = today
    }

    /**
     * The stock and its verdict card, built together off the main thread and published as one value, so the page
     * never shows the stock without its verdict ("No analysis yet" flash) and the verdict is there for the hero.
     */
    val page: StateFlow<StockPage?> =
        combine(
            db.stocks().observe(symbol),
            db.holdings().observe(symbol),
            db.prices().observe(symbol),
            db.signals().observeLatestFor(symbol),
            db.signals().observeHistory(symbol),
        ) { stock, holding, price, signal, history ->
            stock?.let {
                val row = StockRow(it, holding, price, signal)
                StockPage(row, buildVerdictUi(row, history, config))
            }
        }.flowOn(Dispatchers.Default)
            .state(null)

    /** Value of all priced holdings, for this stock's share of the portfolio. */
    val portfolioValue: StateFlow<Double> = db.observePortfolioValue().state(0.0)

    val financialTable: StateFlow<FinancialTableUi> =
        db
            .financials()
            .observeForSymbol(symbol)
            .map(::buildFinancialTableUi)
            .flowOn(Dispatchers.Default)
            .state(FinancialTableUi())

    val ownershipUi: StateFlow<OwnershipUi> =
        combine(
            db.ownership().observeForSymbol(symbol),
            db.insider().observeForSymbol(symbol),
            todayFlow,
        ) { own, insider, _ ->
            buildOwnershipUi(own, insider, System.currentTimeMillis())
        }.flowOn(Dispatchers.Default)
            .state(OwnershipUi())

    // One query shared by the news page, the key-news card and the chart markers.
    private val stories: Flow<List<StorySummary>> =
        db.stories().observeForSymbolSummary(symbol, STORY_LIMIT).shareIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), replay = 1)

    private val _newsFilter = MutableStateFlow(NewsFilter.ALL)
    val newsFilter: StateFlow<NewsFilter> = _newsFilter.asStateFlow()
    private val _newsSort = MutableStateFlow(NewsSort.LATEST)
    val newsSort: StateFlow<NewsSort> = _newsSort.asStateFlow()

    /** The news page for the chosen filter and sort, with per-filter counts. */
    val newsPage: StateFlow<NewsPage> =
        combine(stories, _newsFilter, _newsSort, todayFlow) { all, filter, sort, _ ->
            NewsSelection.page(all, filter, sort, System.currentTimeMillis())
        }.flowOn(Dispatchers.Default)
            .state(NewsPage())

    /** The few stories shown on the stock page itself. */
    val newsHighlights: StateFlow<List<NewsRowUi>> =
        combine(stories, todayFlow) { all, _ ->
            NewsSelection.highlightsUi(all, System.currentTimeMillis())
        }.flowOn(Dispatchers.Default)
            .state(emptyList())

    fun setNewsFilter(filter: NewsFilter) {
        _newsFilter.value = filter
    }

    fun setNewsSort(sort: NewsSort) {
        _newsSort.value = sort
    }

    /** High-impact stories to mark on the price chart. */
    val chartEvents: StateFlow<List<ChartEvent>> =
        stories
            .map { NewsSelection.chartEvents(it) }
            .flowOn(Dispatchers.Default)
            .state(emptyList())

    /** About a year of closes for the price chart (1M / 3M / 1Y). */
    val prices: StateFlow<List<PriceHistoryEntity>> =
        todayFlow
            .flatMapLatest { today ->
                db.market().observePrices(symbol, today.minusDays(CHART_DAYS).toString())
            }.state(emptyList())

    /** Saves the position; a missing or non-positive quantity or price removes it. */
    fun saveHolding(
        qty: Double?,
        avgPrice: Double?,
        buyDate: LocalDate?,
    ) = viewModelScope.launch {
        if (qty == null || qty <= 0 || avgPrice == null || avgPrice <= 0) {
            db.holdings().delete(symbol)
        } else {
            db.holdings().upsert(HoldingEntity(symbol, qty, avgPrice, buyDate?.toString()))
        }
        // Held and not-held stocks get different verdicts, and every holding's portfolio share changes.
        graph.rescorer.request()
    }

    fun setHorizon(
        stock: StockEntity,
        horizon: String,
    ) = viewModelScope.launch {
        db.stocks().upsert(stock.copy(horizon = horizon))
        graph.rescorer.request() // horizon picks the weights and thresholds
    }

    fun setSector(
        stock: StockEntity,
        sector: String,
    ) = viewModelScope.launch {
        db.stocks().upsert(stock.copy(sector = sector))
        graph.rescorer.request() // sector decides how macro news affects the stock
    }

    fun saveAliases(
        stock: StockEntity,
        aliases: String,
    ) = viewModelScope.launch { db.stocks().upsert(stock.copy(aliases = aliases)) }

    /**
     * Stops tracking the stock and forgets the position and its verdict history, so re-adding it later starts fresh.
     * Public data already fetched (news, results, filings) stays and is reused; old news ages out on its own.
     */
    fun removeStock() =
        viewModelScope.launch {
            db.withTransaction {
                db.holdings().delete(symbol)
                db.stocks().delete(symbol)
                db.signals().deleteFor(symbol)
            }
            graph.rescorer.request() // the other holdings' portfolio shares changed
        }

    private fun <T> Flow<T>.state(initial: T): StateFlow<T> = stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), initial)

    private companion object {
        const val STORY_LIMIT = 150
        const val CHART_DAYS = 370L
    }
}
