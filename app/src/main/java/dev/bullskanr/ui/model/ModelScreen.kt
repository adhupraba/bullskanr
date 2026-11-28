package dev.bullskanr.ui.model

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.text.font.FontFamily
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import dev.bullskanr.ui.components.ScreenHeader
import dev.bullskanr.ui.components.ScreenList
import dev.bullskanr.ui.components.SectionCard
import dev.bullskanr.ui.theme.Dimens

/** Model tab: where news is read (phone or a hosted provider), the on-device model, and optional benchmarks. */
@Composable
fun ModelScreen(
    listState: LazyListState,
    modifier: Modifier = Modifier,
    hostedVm: HostedModelViewModel = viewModel(),
    deviceVm: OnDeviceModelViewModel = viewModel(),
) {
    val s by deviceVm.state.collectAsStateWithLifecycle()
    val hosted by hostedVm.state.collectAsStateWithLifecycle()
    // Cards depend only on the actions they use.
    val hostedActions: HostedModelActions = hostedVm
    val deviceActions: OnDeviceModelActions = deviceVm
    val benchmarkActions: BenchmarkActions = deviceVm
    var advanced by rememberSaveable { mutableStateOf(false) }
    // A running benchmark or fresh results stay visible.
    val showAdvanced = advanced || s.running || s.rows.isNotEmpty() || s.goldSummary != null
    val picker =
        rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
            uri?.let(deviceVm::importModel)
        }
    // Keep the screen on only while a benchmark runs (scoped to this screen, so other tabs don't recompose).
    val view = LocalView.current
    DisposableEffect(s.running) {
        view.keepScreenOn = s.running
        onDispose { view.keepScreenOn = false }
    }

    ScreenList(modifier, state = listState) {
        item(key = "header") {
            ScreenHeader(
                "Model",
                subtitle = "Choose what reads the news for your stocks. Scoring and buy/sell decisions always run on this phone.",
            )
        }
        s.message?.let { msg ->
            item(key = "msg") {
                Card(
                    onClick = deviceVm::dismissMessage,
                    modifier = Modifier.fillMaxWidth(),
                ) { Text(msg, Modifier.padding(Dimens.cardPadding)) }
            }
        }
        item(key = "where") { WhereCard(hosted, hostedActions) }
        if (hosted.mode == "HOSTED") item(key = "hosted") { HostedCard(hosted, hostedActions) }
        item(key = "model") {
            ModelCard(s, isFallback = hosted.mode == "HOSTED", actions = deviceActions, onPick = { picker.launch(arrayOf("*/*")) })
        }
        // Basics above; tuning and benchmarks behind one row so the tab stays short.
        item(key = "advanced-toggle") { AdvancedToggle(showAdvanced, onToggle = { advanced = !advanced }) }
        if (!showAdvanced) return@ScreenList
        item(key = "advanced") { AdvancedSettingsCard(hosted, s, hostedActions, deviceActions) }
        item(key = "bench") { RunCard(s, benchmarkActions) }
        s.goldSummary?.let { g ->
            item(key = "gold") {
                SectionCard(
                    title = "Gold set results",
                    colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.secondaryContainer),
                ) {
                    Text(g, fontFamily = FontFamily.Monospace, style = MaterialTheme.typography.bodySmall)
                }
            }
        }
        s.summary?.let { sum -> item(key = "summary") { SummaryCard(s, sum) } }
        items(s.rows, contentType = { "row" }) { RowCard(it) }
    }
}
