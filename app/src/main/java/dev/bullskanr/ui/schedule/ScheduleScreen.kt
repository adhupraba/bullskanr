package dev.bullskanr.ui.schedule

import android.content.Intent
import android.net.Uri
import android.os.PowerManager
import android.provider.Settings
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.InputChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TimePicker
import androidx.compose.material3.rememberTimePickerState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import dev.bullskanr.data.sources.news.OutletFeeds
import dev.bullskanr.ui.components.Hint
import dev.bullskanr.ui.components.ScreenHeader
import dev.bullskanr.ui.components.ScreenList
import dev.bullskanr.ui.components.SectionCard
import dev.bullskanr.ui.format.formatDateTime
import java.time.LocalTime

@Composable
internal fun SourceLine(
    name: String,
    detail: String,
) = Column {
    Text("✓ $name", style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.Medium)
    Hint(detail, Modifier.padding(start = 18.dp))
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ScheduleScreen(
    listState: LazyListState,
    modifier: Modifier = Modifier,
    vm: ScheduleViewModel = viewModel(),
) {
    val s by vm.state.collectAsStateWithLifecycle()
    val runs by vm.runs.collectAsStateWithLifecycle()
    val catchUpJob by vm.catchUpJob.collectAsStateWithLifecycle()
    val watchJob by vm.watchJob.collectAsStateWithLifecycle()
    val lastCatchUp by vm.lastCatchUp.collectAsStateWithLifecycle()
    val lastWatch by vm.lastWatch.collectAsStateWithLifecycle()
    val nextRunAt by vm.nextRunAt.collectAsStateWithLifecycle()
    val ctx = LocalContext.current
    var picking by remember { mutableStateOf(false) }
    var expandedRun by remember { mutableStateOf<Long?>(null) }
    val schedule = s.schedule

    // System setting: read up front so the warning never pops in late, and re-check when the screen resumes (the user
    // may have changed it in system settings). A quick system-service call, fine on the main thread.
    fun batteryExemptNow() = ctx.getSystemService(PowerManager::class.java).isIgnoringBatteryOptimizations(ctx.packageName)
    var batteryExempt by remember { mutableStateOf(batteryExemptNow()) }
    LifecycleResumeEffect(Unit) {
        batteryExempt = batteryExemptNow()
        onPauseOrDispose { }
    }

    ScreenList(modifier, state = listState) {
        item(key = "header") { ScreenHeader("Schedule", subtitle = "Next run: ${formatDateTime(nextRunAt)}") }

        item(key = "times") {
            SectionCard(title = "Run times (IST)") {
                Hint("Each run analyses your watchlist and holdings, then notifies you of buy / sell / hold changes.")
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    schedule.times.forEach { t ->
                        InputChip(
                            selected = false,
                            onClick = { vm.removeTime(t) },
                            label = { Text("%02d:%02d  ✕".format(t.hour, t.minute)) },
                        )
                    }
                }
                if (schedule.times.isEmpty()) {
                    Text(
                        "No times set: runs only when you tap “Analyse now”.",
                        color = MaterialTheme.colorScheme.error,
                        style = MaterialTheme.typography.bodySmall,
                    )
                }
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text("Weekdays only", Modifier.weight(1f), style = MaterialTheme.typography.bodyMedium)
                    Switch(schedule.weekdaysOnly, vm::setWeekdaysOnly)
                }
                FilledTonalButton(onClick = { picking = true }) { Text("Add time") }
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        Text("Read backlog while charging", style = MaterialTheme.typography.bodyMedium)
                        Hint("Makes sure every news story gets read, usually overnight")
                    }
                    Switch(s.catchUpEnabled, { vm.setBackgroundJobs(it, s.watchEnabled) })
                }
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        Text("Hourly breaking-news check", style = MaterialTheme.typography.bodyMedium)
                        Hint("Headlines only; reads wars, sanctions, rate moves, fraud etc. immediately and alerts you")
                    }
                    Switch(s.watchEnabled, { vm.setBackgroundJobs(s.catchUpEnabled, it) })
                }
                if (!batteryExempt) {
                    OutlinedButton(onClick = {
                        ctx.startActivity(
                            Intent(
                                Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS,
                                Uri.parse("package:${ctx.packageName}"),
                            ),
                        )
                    }) { Text("Allow running in background (recommended)") }
                }
            }
        }

        item(key = "jobs") {
            BackgroundJobsCard(
                catchUpJob,
                watchJob,
                lastCatchUp,
                lastWatch,
                catchUpEnabled = s.catchUpEnabled,
                watchEnabled = s.watchEnabled,
            )
        }

        item(key = "sources") {
            SectionCard(title = "Data sources") {
                Hint("All free, no sign-up.")
                SourceLine("NSE exchange filings", "announcements, board outcomes, orders: per stock")
                SourceLine("NSE quarterly results", "revenue, profit, EPS from XBRL filings")
                SourceLine("NSE insider trades", "SEBI PIT disclosures by promoters / directors")
                SourceLine("NSE shareholding & pledge", "promoter holding trend, pledged shares")
                SourceLine("NSE bhavcopy", "daily closing prices (P/E, P&L, portfolio weight)")
                SourceLine("Google News", "search per company; covers Moneycontrol, ET, Mint, Reuters and more")
                val outletList =
                    remember {
                        OutletFeeds.all
                            .map { it.name }
                            .distinct()
                            .joinToString(", ") + ": headlines matched to your stocks by name"
                    }
                SourceLine("Outlet RSS feeds", outletList)
                SourceLine(
                    "Market & geopolitical news",
                    "Google News searches (RBI, crude, rupee, tariffs, war, sanctions, budget, monsoon, FII) + RBI press releases + outlet headlines",
                )
                SourceLine("Market mood", "India VIX, Nifty 50 trend & drawdown, sector indices, FII/DII daily flows")

                var showKeys by remember { mutableStateOf(s.hasMarketauxKey || s.hasNewsDataKey || s.newsKeyLostMessage != null) }
                var autoExpandedKeys by remember { mutableStateOf(showKeys) }
                LaunchedEffect(s.hasMarketauxKey, s.hasNewsDataKey, s.newsKeyLostMessage) {
                    if (!autoExpandedKeys && (s.hasMarketauxKey || s.hasNewsDataKey || s.newsKeyLostMessage != null)) {
                        showKeys = true
                        autoExpandedKeys = true
                    }
                }
                TextButton(onClick = {
                    autoExpandedKeys = true
                    showKeys = !showKeys
                }) {
                    Text(if (showKeys) "Hide optional extra sources" else "Optional: add more news APIs")
                }
                if (showKeys) {
                    Hint(
                        "Not needed. These are extra aggregators that require a free personal key (sign up at marketaux.com / newsdata.io). Keys are stored encrypted on this phone.",
                    )
                    s.newsKeyLostMessage?.let { lostMsg ->
                        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            Text(
                                lostMsg,
                                color = MaterialTheme.colorScheme.error,
                                style = MaterialTheme.typography.bodySmall,
                                modifier = Modifier.weight(1f),
                            )
                            TextButton(onClick = vm::dismissNewsKeyLost) { Text("Dismiss") }
                        }
                    }
                    NewsKeySection(
                        providerLabel = "Marketaux",
                        hasKey = s.hasMarketauxKey,
                        onSave = vm::saveMarketauxKey,
                        onRemove = vm::removeMarketauxKey,
                    )
                    NewsKeySection(
                        providerLabel = "NewsData.io",
                        hasKey = s.hasNewsDataKey,
                        onSave = vm::saveNewsDataKey,
                        onRemove = vm::removeNewsDataKey,
                    )
                }
            }
        }

        item(
            key = "runs-title",
        ) { Text("Recent runs", style = MaterialTheme.typography.titleMedium, modifier = Modifier.padding(top = 4.dp)) }
        if (runs.isEmpty()) item(key = "no-runs") { Hint("No runs yet.") }
        items(runs, key = { it.id }, contentType = { "run" }) { r ->
            SectionCard {
                val dur = r.finishedAt?.let { " · %.0fs".format((it - r.startedAt) / 1000.0) } ?: ""
                Hint("${formatDateTime(r.startedAt)} · ${r.trigger}$dur")
                Text(r.status, style = MaterialTheme.typography.bodyMedium)
                TextButton(onClick = { expandedRun = if (expandedRun == r.id) null else r.id }) {
                    Text(if (expandedRun == r.id) "Hide steps" else "Show steps")
                }
                if (expandedRun == r.id) RunStepsList(r.log)
            }
        }
    }

    if (picking) {
        val state = rememberTimePickerState(initialHour = 19, initialMinute = 0, is24Hour = true)
        AlertDialog(
            onDismissRequest = { picking = false },
            confirmButton = {
                TextButton(onClick = {
                    vm.addTime(LocalTime.of(state.hour, state.minute))
                    picking = false
                }) { Text("Add") }
            },
            dismissButton = { TextButton(onClick = { picking = false }) { Text("Cancel") } },
            text = { TimePicker(state) },
        )
    }
}

@Composable
private fun NewsKeySection(
    providerLabel: String,
    hasKey: Boolean,
    onSave: (String) -> Unit,
    onRemove: () -> Unit,
    modifier: Modifier = Modifier,
) {
    var editing by remember { mutableStateOf(false) }
    var draft by remember { mutableStateOf("") }
    var confirmingRemove by remember { mutableStateOf(false) }

    LaunchedEffect(hasKey) {
        if (!hasKey) editing = false
    }

    Column(modifier = modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(6.dp)) {
        if (hasKey && !editing) {
            Text("$providerLabel key", style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.Medium)
            Hint("Saved (encrypted on this phone)")
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedButton(onClick = {
                    draft = ""
                    editing = true
                }) { Text("Replace") }
                TextButton(onClick = { confirmingRemove = true }) {
                    Text("Remove", color = MaterialTheme.colorScheme.error)
                }
            }
        } else {
            OutlinedTextField(
                value = draft,
                onValueChange = { draft = it },
                label = { Text(if (editing) "New $providerLabel key" else "$providerLabel key (optional)") },
                singleLine = true,
                keyboardOptions =
                    KeyboardOptions(
                        autoCorrectEnabled = false,
                        keyboardType = KeyboardType.Password,
                    ),
                visualTransformation = PasswordVisualTransformation(),
                supportingText = {
                    Text("Stored encrypted with the phone's secure hardware; never shown again or backed up")
                },
                modifier = Modifier.fillMaxWidth(),
            )
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Button(
                    onClick = {
                        onSave(draft)
                        draft = ""
                        editing = false
                    },
                    enabled = draft.isNotBlank(),
                ) { Text("Save") }
                if (editing) {
                    TextButton(onClick = {
                        draft = ""
                        editing = false
                    }) { Text("Cancel") }
                }
            }
        }
    }

    if (confirmingRemove) {
        AlertDialog(
            onDismissRequest = { confirmingRemove = false },
            title = { Text("Remove $providerLabel key?") },
            text = { Text("BullSkanr will stop fetching news from $providerLabel until you enter a key again.") },
            confirmButton = {
                TextButton(onClick = {
                    confirmingRemove = false
                    draft = ""
                    editing = false
                    onRemove()
                }) { Text("Remove", color = MaterialTheme.colorScheme.error) }
            },
            dismissButton = {
                TextButton(onClick = { confirmingRemove = false }) { Text("Cancel") }
            },
        )
    }
}
