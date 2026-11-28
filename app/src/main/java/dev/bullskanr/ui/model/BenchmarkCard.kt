package dev.bullskanr.ui.model

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import dev.bullskanr.lab.LabMetrics
import dev.bullskanr.lab.LabRow
import dev.bullskanr.lab.LabSummary
import dev.bullskanr.ui.components.Hint
import dev.bullskanr.ui.components.SectionCard
import dev.bullskanr.ui.theme.Dimens

@Composable
internal fun RunCard(
    s: OnDeviceState,
    actions: BenchmarkActions,
) = SectionCard(title = "Benchmark (optional)") {
    var company by remember { mutableStateOf(s.liveCompany) }
    var symbol by remember { mutableStateOf(s.liveSymbol) }
    run {
        Hint("Load the selected model here to test speed and accuracy. Scheduled runs load it on their own.")
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Button(
                onClick = actions::loadEngine,
                enabled = s.engine != EngineStatus.Loading && !s.running && s.selectedModel != null,
            ) { Text("Load") }
            OutlinedButton(onClick = actions::unloadEngine, enabled = s.engine is EngineStatus.Ready && !s.running) { Text("Unload") }
        }
        when (val e = s.engine) {
            EngineStatus.Unloaded -> {
                Text("Not loaded", style = MaterialTheme.typography.bodySmall)
            }

            EngineStatus.Loading -> {
                Text("Loading… (first GPU load compiles kernels, can take a while)")
                LinearProgressIndicator(Modifier.fillMaxWidth())
            }

            is EngineStatus.Ready -> {
                Text("Ready: ${e.description} · init %.1fs".format(e.initSeconds), color = Color(0xFF2E7D32))
            }

            is EngineStatus.Failed -> {
                Text("Failed: ${e.message}", color = MaterialTheme.colorScheme.error)
            }
        }
        s.device?.let { Text(it.toString(), style = MaterialTheme.typography.bodySmall) }
        ToggleRow("Constrained JSON (schema-guided decoding)", s.constrainedJson, actions::setConstrained)
        ToggleRow("Reuse pre-filled system prompt", s.reusePrefix, actions::setReusePrefix)
        val ready = s.engine is EngineStatus.Ready && !s.running
        Button(onClick = actions::runGold5Min, enabled = ready, modifier = Modifier.fillMaxWidth()) {
            Text("Run 5-min gold news benchmark")
        }
        Button(onClick = actions::runGold, enabled = ready, modifier = Modifier.fillMaxWidth()) {
            Text("Run gold set (real labelled news)")
        }
        Button(onClick = actions::runFixtures, enabled = ready, modifier = Modifier.fillMaxWidth()) {
            Text("Run 20 synthetic fixtures (scored)")
        }
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            OutlinedTextField(
                company,
                {
                    company = it
                    actions.setLive(company, symbol)
                },
                label = { Text("Company") },
                singleLine = true,
                modifier = Modifier.weight(1.6f),
            )
            OutlinedTextField(
                symbol,
                {
                    symbol = it.uppercase()
                    actions.setLive(company, symbol)
                },
                label = { Text("Symbol") },
                singleLine = true,
                modifier = Modifier.weight(1f),
            )
        }
        OutlinedButton(onClick = actions::runLive, enabled = ready, modifier = Modifier.fillMaxWidth()) {
            Text("Run live Google News (unscored)")
        }
        if (s.running) {
            val (i, n) = s.progress ?: (0 to 0)
            Text("${s.runLabel}: ${i + 1}/$n")
            LinearProgressIndicator(progress = { if (n == 0) 0f else i.toFloat() / n }, modifier = Modifier.fillMaxWidth())
            OutlinedButton(onClick = actions::cancel) { Text("Cancel") }
        }
    }
}

@Composable
internal fun ToggleRow(
    label: String,
    value: Boolean,
    onChange: (Boolean) -> Unit,
) = Row(verticalAlignment = Alignment.CenterVertically) {
    Text(label, Modifier.weight(1f), style = MaterialTheme.typography.bodyMedium)
    Switch(value, onChange)
}

@Composable
internal fun SummaryCard(
    s: OnDeviceState,
    m: LabSummary,
) = SectionCard(
    title = "Benchmark results: ${s.runLabel}",
    colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.secondaryContainer),
) {
    run {
        Text("Valid JSON: ${m.jsonOk}/${m.items}   retries: ${m.retries}")
        if (m.signScored > 0) Text("Sentiment direction correct: ${m.signCorrect}/${m.signScored}")
        if (m.eventScored > 0) Text("Event type correct: ${m.eventCorrect}/${m.eventScored}")
        Text("Latency/item: mean %.1fs · p50 %.1fs · p90 %.1fs".format(m.meanMs / 1000, m.p50Ms / 1000.0, m.p90Ms / 1000.0))
        Text("Prefill %s tok/s · decode %s tok/s".format(m.meanPrefillTps.fmt(), m.meanDecodeTps.fmt()))
        Text("≈ %.0f min compute for 200 items/day".format(m.minutesPer200), fontWeight = FontWeight.Bold)
        s.totalSeconds?.let { Text("Total run: %.0fs".format(it)) }
        s.deviceAtStart?.let { Text("Start: $it", style = MaterialTheme.typography.bodySmall) }
        s.device?.let { Text("Now:   $it", style = MaterialTheme.typography.bodySmall) }
    }
}

@Composable
internal fun RowCard(r: LabRow) =
    Card(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(Dimens.cardPadding), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Text(r.title, style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.Medium)
            Text(
                "${r.source} · %.1fs".format(r.wallMillis / 1000.0) + if (r.attempts > 1) " · retried" else "",
                style = MaterialTheme.typography.bodySmall,
            )
            val t = r.tag
            if (t == null) {
                Text("✗ ${r.failure}", color = MaterialTheme.colorScheme.error)
                if (r.raw.isNotBlank()) Text(r.raw.take(300), fontFamily = FontFamily.Monospace, style = MaterialTheme.typography.bodySmall)
            } else {
                val signOk = r.expectedSign?.let { LabMetrics.signOf(t.sentiment) == it }
                val eventOk = r.expectedEvent?.let { t.eventType == it }
                Row {
                    Text(
                        "sent %+.2f".format(t.sentiment) + mark(signOk),
                        Modifier.width(110.dp),
                        style = MaterialTheme.typography.bodySmall,
                    )
                    Text("mat %.2f".format(t.materiality), Modifier.width(70.dp), style = MaterialTheme.typography.bodySmall)
                    Text("cred %.2f".format(t.credibility), style = MaterialTheme.typography.bodySmall)
                }
                Text(
                    t.eventType.wire + mark(eventOk) +
                        (r.expectedEvent?.takeIf { eventOk == false }?.let { " (want ${it.wire})" } ?: ""),
                    style = MaterialTheme.typography.bodySmall,
                )
                Text(t.summary, style = MaterialTheme.typography.bodySmall)
            }
        }
    }

internal fun mark(ok: Boolean?) =
    when (ok) {
        true -> " ✓"
        false -> " ✗"
        null -> ""
    }

internal fun Double?.fmt() = this?.let { "%.1f".format(it) } ?: "?"
