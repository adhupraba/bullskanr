package dev.bullskanr.ui.stocks

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.Button
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.ExtendedFloatingActionButton
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import dev.bullskanr.R
import dev.bullskanr.ui.components.Hint
import dev.bullskanr.ui.components.ScreenList
import dev.bullskanr.ui.components.SectionCard
import dev.bullskanr.work.RunStatus
import kotlinx.coroutines.flow.StateFlow

/** Stocks tab: portfolio header, run status, holdings, watchlist and market context. */
@Composable
fun StocksScreen(
    listState: LazyListState,
    onOpen: (String) -> Unit,
    onOpenModel: () -> Unit,
    modifier: Modifier = Modifier,
    vm: StocksViewModel = viewModel(),
) {
    LifecycleResumeEffect(Unit) {
        vm.refreshDay()
        onPauseOrDispose { }
    }
    val rows by vm.rows.collectAsStateWithLifecycle()
    val lists by vm.lists.collectAsStateWithLifecycle()
    val held = lists.held
    val watch = lists.watch
    val hasModel by vm.hasModel.collectAsStateWithLifecycle()
    val sparks by vm.sparks.collectAsStateWithLifecycle()
    val previous by vm.previousActions.collectAsStateWithLifecycle()
    val unread by vm.unread.collectAsStateWithLifecycle()
    val market by vm.market.collectAsStateWithLifecycle()
    var adding by rememberSaveable { mutableStateOf(false) }

    Box(modifier.fillMaxSize()) {
        ScreenList(state = listState) {
            item(key = "header", contentType = "header") { PortfolioHeader(rows) }

            if (!hasModel) {
                item(key = "model", contentType = "banner") {
                    SectionCard(colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.errorContainer)) {
                        Text("Set up the on-device model", style = MaterialTheme.typography.titleMedium)
                        Text(
                            "Results, insider trades and ownership are analysed without it, but news can't be read until it's downloaded (one time, about 3 GB).",
                            style = MaterialTheme.typography.bodySmall,
                        )
                        Button(onClick = onOpenModel) { Text("Set up model") }
                    }
                }
            }

            // Collect status flows locally so live run progress only recomposes StatusStrip.
            item(key = "status", contentType = "status") {
                StocksStatusItem(
                    statusFlow = vm.runStatus,
                    lastRunAtFlow = vm.lastRunAt,
                    problemFlow = vm.lastRunProblem,
                    nextRunAtFlow = vm.nextRunAt,
                    canRun = rows.isNotEmpty(),
                    onRun = vm::runNow,
                    onStop = vm::cancelRun,
                )
            }

            if (rows.isEmpty()) {
                item(key = "empty", contentType = "empty") {
                    SectionCard {
                        Text("Start with the stocks you own or follow", style = MaterialTheme.typography.titleMedium)
                        Text(
                            "Each analysis reads NSE filings, quarterly results, insider trades, shareholding, news and world events, then suggests whether to buy, hold or sell.",
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                        FilledTonalButton(onClick = { adding = true }) { Text("Add your first stock") }
                    }
                }
            }

            if (held.isNotEmpty()) {
                item(key = "held-label", contentType = "label") { SectionLabel("Your holdings", held.size) }
                items(held, key = { it.stock.symbol }, contentType = { "stock" }) { r ->
                    StockRowCard(
                        r,
                        sparks[r.stock.symbol].orEmpty(),
                        previous[r.stock.symbol],
                        unread[r.stock.symbol],
                        { onOpen(r.stock.symbol) },
                        Modifier.animateItem(),
                    )
                }
            }
            if (watch.isNotEmpty()) {
                item(key = "watch-label", contentType = "label") { SectionLabel("Watchlist", watch.size) }
                items(watch, key = { it.stock.symbol }, contentType = { "stock" }) { r ->
                    StockRowCard(
                        r,
                        sparks[r.stock.symbol].orEmpty(),
                        previous[r.stock.symbol],
                        unread[r.stock.symbol],
                        { onOpen(r.stock.symbol) },
                        Modifier.animateItem(),
                    )
                }
            }

            item(key = "market", contentType = "market") { MarketCard(market) }
            item(key = "footer", contentType = "footer") {
                Hint(
                    "Suggestions come from public data scored by rules plus an on-device model. They are not investment advice.",
                    Modifier.padding(top = 8.dp, bottom = 72.dp),
                )
            }
        }

        if (rows.isNotEmpty()) {
            ExtendedFloatingActionButton(
                onClick = { adding = true },
                icon = { Icon(painterResource(R.drawable.ic_add), contentDescription = null) },
                text = { Text("Add stock") },
                modifier = Modifier.align(Alignment.BottomEnd).padding(16.dp),
            )
        }
    }
    if (adding) {
        val results by vm.searchResults.collectAsStateWithLifecycle()
        val symbolStatus by vm.symbolStatus.collectAsStateWithLifecycle()
        AddStockSheet(
            results = results,
            status = symbolStatus,
            tracked = remember(rows) { rows.mapTo(HashSet()) { it.stock.symbol } },
            onOpen = vm::openSearch,
            onSearch = vm::search,
            onAdd = vm::addStock,
            onDismiss = { adding = false },
        )
    }
}

@Composable
private fun StocksStatusItem(
    statusFlow: StateFlow<RunStatus>,
    lastRunAtFlow: StateFlow<Long?>,
    problemFlow: StateFlow<String?>,
    nextRunAtFlow: StateFlow<Long>,
    canRun: Boolean,
    onRun: () -> Unit,
    onStop: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val status by statusFlow.collectAsStateWithLifecycle()
    val lastRunAt by lastRunAtFlow.collectAsStateWithLifecycle()
    val problem by problemFlow.collectAsStateWithLifecycle()
    val nextRunAt by nextRunAtFlow.collectAsStateWithLifecycle()
    StatusStrip(status, lastRunAt, nextRunAt, canRun = canRun, onRun = onRun, onStop = onStop, problem = problem, modifier = modifier)
}

@Composable
internal fun SectionLabel(
    text: String,
    n: Int,
) = Row(Modifier.padding(top = 8.dp), verticalAlignment = Alignment.CenterVertically) {
    Text(text, style = MaterialTheme.typography.titleMedium)
    Spacer(Modifier.width(8.dp))
    Text("$n", style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.onSurfaceVariant)
}
