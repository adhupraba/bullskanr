package dev.bullskanr.ui.detail

import android.app.Application
import androidx.activity.compose.PredictiveBackHandler
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.SeekableTransitionState
import androidx.compose.animation.core.rememberTransition
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.RectangleShape
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import dev.bullskanr.data.db.PriceEntity
import dev.bullskanr.data.db.StorySummary
import dev.bullskanr.data.db.latestPriceFrom
import dev.bullskanr.domain.SafeUrls
import dev.bullskanr.ui.components.HeroKeys
import dev.bullskanr.ui.components.ScreenList
import dev.bullskanr.ui.components.heroContainer
import dev.bullskanr.ui.components.heroText
import dev.bullskanr.ui.format.formatRupees
import dev.bullskanr.ui.theme.Motion
import dev.bullskanr.ui.theme.TabularNumbers
import dev.bullskanr.ui.theme.animationsOff
import dev.bullskanr.ui.theme.signColor
import kotlin.coroutines.cancellation.CancellationException

/**
 * One stock: a pinned bar (back, symbol, company; the price joins it once you scroll), then price, verdict,
 * position, key news, results, ownership and the stock's settings. All news opens as its own page.
 */
@Composable
fun StockDetailScreen(
    symbol: String,
    onBack: () -> Unit,
    modifier: Modifier = Modifier,
    vm: StockDetailViewModel = detailViewModel(symbol),
) {
    LifecycleResumeEffect(Unit) {
        vm.refreshDay()
        onPauseOrDispose { }
    }
    val page by vm.page.collectAsStateWithLifecycle()
    val row = page?.row
    val portfolioValue by vm.portfolioValue.collectAsStateWithLifecycle()
    val financialTable by vm.financialTable.collectAsStateWithLifecycle()
    val ownershipUi by vm.ownershipUi.collectAsStateWithLifecycle()
    val prices by vm.prices.collectAsStateWithLifecycle()
    val chartEvents by vm.chartEvents.collectAsStateWithLifecycle()
    val newsPage by vm.newsPage.collectAsStateWithLifecycle()
    val highlights by vm.newsHighlights.collectAsStateWithLifecycle()
    val uri = LocalUriHandler.current
    val openStory: (StorySummary) -> Unit =
        remember(uri) { { s -> if (SafeUrls.isHttpUrl(s.url)) runCatching { uri.openUri(s.url.trim()) } } }

    var showNews by rememberSaveable(symbol) { mutableStateOf(false) }
    var editing by rememberSaveable { mutableStateOf(false) }
    // Kept outside the branches so the page keeps its scroll position while the news page is open.
    val listState = rememberLazyListState()

    val off = animationsOff()
    // The news page slides in over the stock page; the back gesture pulls it back out live (predictive back).
    val pageState = remember { SeekableTransitionState(showNews) }
    LaunchedEffect(showNews) { pageState.animateTo(showNews) }
    PredictiveBackHandler(enabled = showNews) { progress ->
        try {
            progress.collect { event -> pageState.seekTo(event.progress, targetState = false) }
            showNews = false
        } catch (e: CancellationException) {
            pageState.animateTo(pageState.currentState)
            throw e
        }
    }
    rememberTransition(pageState, label = "stockPage").AnimatedContent(
        transitionSpec = { if (off) Motion.None else Motion.sharedAxisX(forward = targetState) },
    ) { newsOpen ->
        if (newsOpen) {
            val filter by vm.newsFilter.collectAsStateWithLifecycle()
            val sort by vm.newsSort.collectAsStateWithLifecycle()
            StockNewsScreen(
                symbol = symbol,
                page = newsPage,
                filter = filter,
                sort = sort,
                onFilter = vm::setNewsFilter,
                onSort = vm::setNewsSort,
                onOpenStory = openStory,
                onBack = { showNews = false },
                modifier = modifier,
            )
        } else {
            // Back is handled by AppScaffold (predictive back scrubs the hero transition).
            val scrolled = remember(listState) { derivedStateOf { listState.canScrollBackward } }
            val priceOffScreen = remember(listState) { derivedStateOf { listState.firstVisibleItemIndex > 0 } }
            Column(
                modifier.heroContainer(HeroKeys.card(symbol), RectangleShape).background(MaterialTheme.colorScheme.surface).fillMaxSize(),
            ) {
                val compactPrice = row?.price ?: remember(symbol, prices) { latestPriceFrom(symbol, prices) }
                StockTopBar(
                    title = symbol,
                    subtitle = row?.stock?.name,
                    scrolled = { scrolled.value },
                    onBack = onBack,
                    titleModifier = Modifier.heroText(HeroKeys.symbol(symbol)),
                    actions = { CompactPrice(compactPrice, visible = { priceOffScreen.value }) },
                )
                ScreenList(state = listState) {
                    item(
                        key = "price",
                    ) { PriceHero(row?.price, prices, chartEvents, priceModifier = Modifier.heroText(HeroKeys.price(symbol))) }
                    val row = row ?: return@ScreenList
                    item(
                        key = "verdict",
                    ) { VerdictCard(page?.verdict, verdictModifier = Modifier.heroText(HeroKeys.verdict(symbol))) }
                    item(key = "position") { PositionCard(row, portfolioValue) { editing = true } }
                    item(key = "news") {
                        KeyNewsCard(
                            highlights = highlights,
                            total = newsPage.counts[NewsFilter.ALL] ?: 0,
                            waiting = newsPage.counts[NewsFilter.WAITING] ?: 0,
                            onOpenStory = openStory,
                            onSeeAll = { showNews = true },
                        )
                    }
                    item(key = "results") { ResultsCard(financialTable) }
                    item(key = "ownership") { OwnershipCard(ownershipUi, analysed = row.signal != null) }
                    item(key = "settings") {
                        StockSettingsCard(
                            stock = row.stock,
                            onSetHorizon = { vm.setHorizon(row.stock, it) },
                            onSetSector = { vm.setSector(row.stock, it) },
                            onSaveAliases = { vm.saveAliases(row.stock, it) },
                            onRemove = {
                                vm.removeStock()
                                onBack()
                            },
                        )
                    }
                }
            }
        }
    }

    val editingRow = row
    if (editing && editingRow != null) {
        PositionSheet(symbol, editingRow.holding, onDismiss = { editing = false }) { qty, avg, date ->
            vm.saveHolding(qty, avg, date)
            editing = false
        }
    }
}

/** Price and day change in the top bar, shown once the price block has scrolled away. */
@Composable
private fun RowScope.CompactPrice(
    price: PriceEntity?,
    visible: () -> Boolean,
) {
    AnimatedVisibility(visible = visible() && price != null, enter = fadeIn(), exit = fadeOut()) {
        price?.let { p ->
            Column(horizontalAlignment = Alignment.End, modifier = Modifier.padding(end = 16.dp)) {
                Text(formatRupees(p.close), style = MaterialTheme.typography.titleSmall.merge(TabularNumbers))
                p.dayChange()?.let {
                    Text(
                        "%+.2f%%".format(it * 100),
                        style = MaterialTheme.typography.labelMedium.merge(TabularNumbers),
                        color = signColor(it),
                    )
                }
            }
        }
    }
}

/** One ViewModel per symbol, created with the symbol it shows. */
@Composable
private fun detailViewModel(symbol: String): StockDetailViewModel {
    val app = LocalContext.current.applicationContext as Application
    return viewModel(key = "detail:$symbol") { StockDetailViewModel(app, symbol) }
}
