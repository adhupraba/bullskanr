package dev.bullskanr.ui.detail

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import dev.bullskanr.data.StockRow
import dev.bullskanr.data.db.SignalEntity
import dev.bullskanr.domain.Action
import dev.bullskanr.domain.engine.Horizon
import dev.bullskanr.domain.engine.ScoringConfig
import dev.bullskanr.ui.components.Hint
import dev.bullskanr.ui.format.actionSentence
import dev.bullskanr.ui.format.componentLabel
import dev.bullskanr.ui.format.formatAgo
import dev.bullskanr.ui.format.formatDate
import dev.bullskanr.ui.theme.TabularNumbers
import dev.bullskanr.ui.theme.gainColor
import dev.bullskanr.ui.theme.lossColor
import dev.bullskanr.ui.theme.rememberReveal
import dev.bullskanr.ui.theme.signColor
import dev.bullskanr.ui.theme.verdictColor
import kotlin.math.abs

// ───────────────────────── verdict ─────────────────────────

/** Pre-computed driver bar row for [VerdictCard]. */
data class DriverUi(
    val key: String,
    val label: String,
    val value: Double,
    val scale: Double,
    val hasData: Boolean,
    val reasons: List<String>,
)

/** Pre-parsed verdict card model computed off the main thread in [StockDetailViewModel]. */
data class VerdictUi(
    val signalId: Long,
    val action: String,
    val label: String,
    val sentence: String,
    val outlook: String,
    val confidencePct: String,
    val newsCoveragePct: String?,
    val why: List<String>,
    val score: Double,
    val thresholds: Pair<Double, Double>,
    val drivers: List<DriverUi>,
    val notes: List<String>,
    val createdAt: Long,
    val previousLabel: String?,
    val sinceDate: String,
)

internal fun buildVerdictUi(
    row: StockRow,
    history: List<SignalEntity>,
    config: ScoringConfig,
): VerdictUi? {
    val signal = row.signal ?: return null
    val held = row.holding != null
    val d = parseDetails(signal.reasonsJson)
    val label = Action.labelFor(signal.action) ?: signal.action
    val why = VerdictExplainer.explain(d.contributions, d.reasons, signal.confidence, signal.newsCoverage)
    val horizon = runCatching { Horizon.valueOf(row.stock.horizon) }.getOrDefault(Horizon.LONG)
    val profile = config.profile(horizon)
    val weights = profile.weights
    val fallback =
        mapOf(
            "fundamentals" to signal.fundScore * weights.fundamentals,
            "news" to signal.newsScore * weights.news,
            "insider" to signal.insiderScore * weights.insider,
            "ownership" to signal.ownershipScore * weights.ownership,
            "macro" to signal.macroScore * weights.macro,
            "regime" to signal.regimeScore * weights.regime,
        )
    val contrib = d.contributions ?: fallback
    val scale = maxOf(0.25, contrib.values.maxOfOrNull { abs(it) } ?: 0.0)
    val drivers =
        componentOrder
            .sortedWith(compareByDescending<String> { (d.evidence?.get(it) ?: 1.0) > 0 }.thenByDescending { abs(contrib[it] ?: 0.0) })
            .map { k ->
                DriverUi(
                    key = k,
                    label = componentLabel(k),
                    value = contrib[k] ?: 0.0,
                    scale = scale,
                    hasData = (d.evidence?.get(k) ?: 1.0) > 0,
                    reasons = d.reasons[k].orEmpty(),
                )
            }
    // Only a change of the same kind: Watch → Hold just means the user entered a holding.
    val previous = history.drop(1).firstOrNull { it.action != signal.action && Action.sameFamily(it.action, signal.action) }
    val since = history.takeWhile { it.action == signal.action }.lastOrNull()?.createdAt ?: signal.createdAt
    return VerdictUi(
        signalId = signal.id,
        action = signal.action,
        label = label,
        sentence = actionSentence(signal.action) + if (held) " · you hold this stock" else "",
        outlook = signal.outlook.lowercase(),
        confidencePct = "%.0f%%".format(signal.confidence * 100),
        newsCoveragePct = if (signal.newsCoverage < 0.995) "%.0f%%".format(signal.newsCoverage * 100) else null,
        why = why,
        score = signal.score,
        thresholds = profile.thresholds.let { it.trim to it.buy },
        drivers = drivers,
        notes = d.notes,
        createdAt = signal.createdAt,
        previousLabel = previous?.let { Action.labelFor(it.action) },
        sinceDate = formatDate(since),
    )
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun VerdictCard(
    verdict: VerdictUi?,
    modifier: Modifier = Modifier,
    verdictModifier: Modifier = Modifier,
) {
    // Score marker and driver bars grow into place when the card appears, and again when a new verdict arrives.
    val reveal = rememberReveal(verdict?.signalId)
    Card(modifier.fillMaxWidth(), colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerHigh)) {
        Column(Modifier.padding(20.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            if (verdict == null) {
                Text("No analysis yet", style = MaterialTheme.typography.headlineSmall)
                Hint("Tap Analyse now on the Stocks screen. The first run reads results, filings, insider trades and news.")
                return@Column
            }
            Text(
                verdict.label,
                style = MaterialTheme.typography.displaySmall,
                fontWeight = FontWeight.Medium,
                color = verdictColor(verdict.action),
                modifier = verdictModifier,
            )
            Text(verdict.sentence, style = MaterialTheme.typography.bodyLarge)
            FlowRow(horizontalArrangement = Arrangement.spacedBy(16.dp), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Fact("Outlook", verdict.outlook)
                Fact("Confidence", verdict.confidencePct)
                verdict.newsCoveragePct?.let { Fact("News read", it) }
            }

            if (verdict.why.isNotEmpty()) {
                Column(Modifier.padding(top = 4.dp, bottom = 4.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Text("Why ${verdict.label}?", style = MaterialTheme.typography.titleSmall)
                    Text(verdict.why.joinToString(" "), style = MaterialTheme.typography.bodyMedium)
                }
            }

            ScoreScale(verdict.score, verdict.thresholds, reveal)

            Text("What's moving the score", style = MaterialTheme.typography.titleSmall, modifier = Modifier.padding(top = 6.dp))
            verdict.drivers.forEach { d -> DriverRow(d, reveal = reveal) }

            if (verdict.notes.isNotEmpty()) {
                HorizontalDivider(Modifier.padding(vertical = 4.dp))
                verdict.notes.forEach { n -> Text(n, style = MaterialTheme.typography.bodyMedium) }
            }

            Hint(
                buildString {
                    append("Updated ${formatAgo(verdict.createdAt)}")
                    verdict.previousLabel?.let { prev ->
                        append(". ${verdict.label} since ${verdict.sinceDate}, was $prev before")
                    }
                    append(".")
                },
            )
        }
    }
}

@Composable
internal fun Fact(
    label: String,
    value: String,
) = Row(verticalAlignment = Alignment.Bottom) {
    Text(label, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
    Spacer(Modifier.width(6.dp))
    Text(value, style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.Medium)
}

/** −1 … +1 track: sell side (left of the trim line), neutral middle, buy side (right of the buy line), with a marker at the score. */
@Composable
internal fun ScoreScale(
    score: Double,
    cuts: Pair<Double, Double>,
    reveal: () -> Float = { 1f },
) {
    val loss = lossColor()
    val gain = gainColor()
    val track = MaterialTheme.colorScheme.surfaceVariant
    val marker = MaterialTheme.colorScheme.onSurface
    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Canvas(Modifier.fillMaxWidth().height(18.dp)) {
            fun x(v: Double) = (size.width * (v.coerceIn(-1.0, 1.0) + 1) / 2).toFloat()
            val h = 6.dp.toPx()
            val top = (size.height - h) / 2
            val r = CornerRadius(h / 2, h / 2)
            drawRoundRect(track, Offset(0f, top), Size(size.width, h), r)
            drawRoundRect(loss.copy(alpha = 0.55f), Offset(0f, top), Size(x(cuts.first), h), r)
            drawRoundRect(gain.copy(alpha = 0.55f), Offset(x(cuts.second), top), Size(size.width - x(cuts.second), h), r)
            // The marker travels from the neutral middle to the score as the card appears.
            val at = Offset(x(score * reveal()), size.height / 2)
            drawCircle(marker, radius = 7.dp.toPx(), center = at)
            drawCircle(track, radius = 4.dp.toPx(), center = at)
        }
        Row {
            Hint("Sell side", Modifier.weight(1f))
            Text(
                "Score %+.2f".format(score),
                style = MaterialTheme.typography.bodySmall.merge(TabularNumbers),
                fontWeight = FontWeight.Medium,
            )
            Hint("Buy side", Modifier.weight(1f).fillMaxWidth(), align = TextAlign.End)
        }
    }
}

@Composable
internal fun DriverRow(
    d: DriverUi,
    reveal: () -> Float,
    modifier: Modifier = Modifier,
) {
    var open by rememberSaveable(d.key) { mutableStateOf(false) }
    val color = signColor(d.value, 0.005)
    val axis = MaterialTheme.colorScheme.outline
    Column(
        modifier
            .fillMaxWidth()
            .clickable(enabled = d.reasons.isNotEmpty()) { open = !open }
            .padding(vertical = 4.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.alpha(if (d.hasData) 1f else 0.5f)) {
            Text(d.label, style = MaterialTheme.typography.bodyMedium, modifier = Modifier.width(112.dp), maxLines = 1)
            Canvas(Modifier.weight(1f).height(16.dp)) {
                val mid = size.width / 2
                drawLine(axis, Offset(mid, 0f), Offset(mid, size.height), strokeWidth = 1.dp.toPx())
                val len = (mid * (abs(d.value) / d.scale).coerceAtMost(1.0)).toFloat() * reveal()
                if (len > 0.5f) {
                    val left = if (d.value >= 0) mid else mid - len
                    drawRoundRect(color, Offset(left, size.height * 0.2f), Size(len, size.height * 0.6f), CornerRadius(3.dp.toPx()))
                }
            }
            Text(
                if (d.hasData) "%+.2f".format(d.value) else "no data",
                style = MaterialTheme.typography.bodySmall.merge(TabularNumbers),
                color = if (d.hasData) color else MaterialTheme.colorScheme.onSurfaceVariant,
                textAlign = TextAlign.End,
                modifier = Modifier.width(60.dp),
            )
        }
        AnimatedVisibility(open) {
            Column(Modifier.padding(start = 12.dp, top = 6.dp, bottom = 4.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                d.reasons.forEach {
                    Text(
                        it,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
        }
    }
}
