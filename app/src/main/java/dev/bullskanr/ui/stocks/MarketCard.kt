package dev.bullskanr.ui.stocks

import androidx.compose.animation.animateContentSize
import androidx.compose.animation.core.tween
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import dev.bullskanr.domain.IndianNumbers
import dev.bullskanr.ui.components.Hint
import dev.bullskanr.ui.components.SectionCard
import dev.bullskanr.ui.format.formatAgo
import dev.bullskanr.ui.format.formatDayLabel
import dev.bullskanr.ui.theme.Dimens
import dev.bullskanr.ui.theme.Motion
import dev.bullskanr.ui.theme.TabularNumbers
import dev.bullskanr.ui.theme.animationsOff
import dev.bullskanr.ui.theme.lossColor
import dev.bullskanr.ui.theme.signColor

// ───────────────────────── market ─────────────────────────

@Composable
internal fun MarketCard(
    market: MarketSnapshot,
    modifier: Modifier = Modifier,
) {
    val nifty = market.niftyRecent
    val vix = market.vix
    val macro = market.events
    var expanded by rememberSaveable { mutableStateOf(false) }
    val regime = market.regimeScore
    // Named by the date of the latest close: on a weekend that is Friday's market, not today's (UI-06).
    val asOf = nifty.firstOrNull()?.date?.let(::formatDayLabel)
    SectionCard(title = if (asOf == null) "Market" else "Market $asOf", modifier = modifier.padding(top = 8.dp)) {
        if (nifty.isEmpty() && vix == null) {
            Hint("Appears after the first analysis.")
            return@SectionCard
        }
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            nifty.firstOrNull()?.let { n ->
                val chg = nifty.getOrNull(1)?.let { n.close / it.close - 1 }
                MarketStat(
                    "Nifty 50",
                    IndianNumbers.format(n.close),
                    chg?.let { "%+.2f%%".format(it * 100) },
                    signColor(chg),
                    Modifier.weight(1f),
                )
            }
            vix?.let { v ->
                MarketStat(
                    "India VIX",
                    "%.1f".format(v.close),
                    when {
                        v.close >= 22 -> "high fear"
                        v.close >= 18 -> "elevated"
                        v.close <= 13 -> "calm"
                        else -> "normal"
                    },
                    if (v.close >= 18) lossColor() else MaterialTheme.colorScheme.onSurfaceVariant,
                    Modifier.weight(1f),
                )
            }
            regime?.let { g ->
                MarketStat(
                    "Mood",
                    when {
                        g <= -0.4 -> "Nervous"
                        g >= 0.4 -> "Upbeat"
                        else -> "Steady"
                    },
                    null,
                    MaterialTheme.colorScheme.onSurfaceVariant,
                    Modifier.weight(1f),
                )
            }
        }
        HorizontalDivider(Modifier.padding(vertical = 4.dp))
        Text("World events", style = MaterialTheme.typography.titleSmall)
        if (macro.isEmpty()) Hint("No market-moving events read in the last 3 days.")
        if (macro.isNotEmpty()) {
            Column(
                Modifier.animateContentSize(tween(if (animationsOff()) 0 else Motion.MEDIUM, easing = Motion.EmphasizedDecelerate)),
                verticalArrangement = Arrangement.spacedBy(Dimens.cardGap),
            ) {
                (if (expanded) macro else macro.take(3)).forEach { MacroLine(it) }
            }
            if (macro.size >
                3
            ) {
                TextButton(onClick = { expanded = !expanded }) { Text(if (expanded) "Show fewer" else "Show all ${macro.size}") }
            }
        }
    }
}

@Composable
internal fun MarketStat(
    label: String,
    value: String,
    sub: String?,
    subColor: Color,
    modifier: Modifier = Modifier,
) = Column(modifier) {
    Hint(label)
    Text(value, style = MaterialTheme.typography.titleMedium.merge(TabularNumbers))
    sub?.let { Text(it, style = MaterialTheme.typography.bodySmall.merge(TabularNumbers), color = subColor) }
}

@Composable
internal fun MacroLine(s: MacroEventUi) {
    Column(Modifier.padding(vertical = 4.dp), verticalArrangement = Arrangement.spacedBy(2.dp)) {
        Text(s.title, style = MaterialTheme.typography.bodyMedium, maxLines = 2, overflow = TextOverflow.Ellipsis)
        Row {
            Text(
                s.shocksText,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.primary,
                modifier = Modifier.weight(1f, fill = false),
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Spacer(Modifier.width(10.dp))
            Hint(formatAgo(s.lastSeen))
        }
    }
}
