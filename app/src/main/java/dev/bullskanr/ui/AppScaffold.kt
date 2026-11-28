package dev.bullskanr.ui

import android.Manifest
import android.content.pm.PackageManager
import androidx.activity.compose.PredictiveBackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.annotation.DrawableRes
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.ExperimentalSharedTransitionApi
import androidx.compose.animation.SharedTransitionLayout
import androidx.compose.animation.core.SeekableTransitionState
import androidx.compose.animation.core.rememberTransition
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material3.Icon
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.core.content.ContextCompat
import dev.bullskanr.BullSkanrApp
import dev.bullskanr.R
import dev.bullskanr.ui.components.LocalNavAnimatedScope
import dev.bullskanr.ui.components.LocalSharedTransitionScope
import dev.bullskanr.ui.detail.StockDetailScreen
import dev.bullskanr.ui.model.ModelScreen
import dev.bullskanr.ui.schedule.ScheduleScreen
import dev.bullskanr.ui.stocks.StocksScreen
import dev.bullskanr.ui.theme.Motion
import dev.bullskanr.ui.theme.animationsOff
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlin.coroutines.cancellation.CancellationException

/** Bottom-bar tabs. The stock detail page opens on top of the Stocks tab. */
private enum class Tab(
    val label: String,
    @param:DrawableRes val icon: Int,
) {
    STOCKS("Stocks", R.drawable.ic_tab_stocks),
    SCHEDULE("Schedule", R.drawable.ic_tab_schedule),
    MODEL("Model", R.drawable.ic_tab_model),
}

/**
 * The whole app UI: three tabs with their own scroll positions, plus the stock page on top of the Stocks tab.
 * Opening a stock is a hero transition (the row's card grows into the page); the system back gesture scrubs it
 * back live (predictive back) and settles or cancels when the finger lifts.
 */
@OptIn(ExperimentalSharedTransitionApi::class)
@Composable
fun AppScaffold(modifier: Modifier = Modifier) {
    RequestNotificationPermissionOnce()
    var tab by rememberSaveable { mutableStateOf(Tab.STOCKS) }
    var openSymbol by rememberSaveable { mutableStateOf<String?>(null) }
    // Scroll positions survive tab switches, and the list is where the card grows back into.
    val stocksList = rememberLazyListState()
    val scheduleList = rememberLazyListState()
    val modelList = rememberLazyListState()

    val destination = Destination(tab, openSymbol)
    val navState = remember { SeekableTransitionState(destination) }
    LaunchedEffect(destination) { navState.animateTo(destination) }
    PredictiveBackHandler(enabled = openSymbol != null) { progress ->
        val back = Destination(Tab.STOCKS, null)
        try {
            progress.collect { event -> navState.seekTo(event.progress, targetState = back) }
            openSymbol = null
        } catch (e: CancellationException) {
            // Gesture cancelled: settle back on the stock page.
            navState.animateTo(navState.currentState)
            throw e
        }
    }

    Scaffold(
        modifier = modifier,
        bottomBar = {
            NavigationBar {
                Tab.entries.forEach { t ->
                    NavigationBarItem(
                        selected = tab == t,
                        onClick = {
                            tab = t
                            openSymbol = null
                        },
                        icon = { Icon(painterResource(t.icon), contentDescription = null) },
                        label = { Text(t.label) },
                    )
                }
            }
        },
    ) { padding ->
        val content = Modifier.padding(padding)
        val off = animationsOff()
        SharedTransitionLayout {
            CompositionLocalProvider(LocalSharedTransitionScope provides this) {
                rememberTransition(navState, label = "screen").AnimatedContent(
                    transitionSpec = {
                        when {
                            off -> {
                                Motion.None
                            }

                            initialState.tab != targetState.tab -> {
                                Motion.tabSlide(
                                    toRight =
                                        targetState.tab.ordinal > initialState.tab.ordinal,
                                )
                            }

                            else -> {
                                Motion.containerTransform()
                            }
                        }
                    },
                ) { (t, symbol) ->
                    CompositionLocalProvider(LocalNavAnimatedScope provides this) {
                        when {
                            t == Tab.STOCKS && symbol != null -> {
                                StockDetailScreen(
                                    symbol,
                                    onBack = { openSymbol = null },
                                    modifier = content,
                                )
                            }

                            t == Tab.STOCKS -> {
                                StocksScreen(
                                    stocksList,
                                    onOpen = { openSymbol = it },
                                    onOpenModel = { tab = Tab.MODEL },
                                    modifier = content,
                                )
                            }

                            t == Tab.SCHEDULE -> {
                                ScheduleScreen(scheduleList, modifier = content)
                            }

                            else -> {
                                ModelScreen(modelList, modifier = content)
                            }
                        }
                    }
                }
            }
        }
    }
}

/** What fills the screen: a tab, or a stock's page on top of the Stocks tab. */
private data class Destination(
    val tab: Tab,
    val symbol: String?,
)

/**
 * Asks for the notification permission once, on first launch. The answer is remembered in settings, so rotating the
 * screen or starting the app again doesn't ask again (it can still be turned on in system settings).
 */
@Composable
private fun RequestNotificationPermissionOnce() {
    val context = LocalContext.current
    val launcher = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) {}
    LaunchedEffect(Unit) {
        val settings = BullSkanrApp.graph(context).settings
        val granted =
            ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED
        val asked = withContext(Dispatchers.IO) { settings.askedNotificationPermission }
        if (!granted && !asked) {
            withContext(Dispatchers.IO) { settings.askedNotificationPermission = true }
            launcher.launch(Manifest.permission.POST_NOTIFICATIONS)
        }
    }
}
