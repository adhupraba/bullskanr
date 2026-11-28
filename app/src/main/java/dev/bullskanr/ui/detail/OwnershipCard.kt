package dev.bullskanr.ui.detail

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import dev.bullskanr.data.db.InsiderTradeEntity
import dev.bullskanr.data.db.OwnershipEntity
import dev.bullskanr.ui.components.Hint
import dev.bullskanr.ui.components.SectionCard
import dev.bullskanr.ui.format.formatDate
import dev.bullskanr.ui.format.formatInr
import dev.bullskanr.ui.theme.TabularNumbers
import dev.bullskanr.ui.theme.gainColor
import dev.bullskanr.ui.theme.lossColor
import dev.bullskanr.ui.theme.signColor
import java.time.LocalDate
import java.time.format.DateTimeFormatter

private val monthYearFormatter = DateTimeFormatter.ofPattern("MMM yyyy")

private const val INSIDER_WINDOW_DAYS = 365L
private const val DAY_MS = 86_400_000L
private const val MAX_TRADES_SHOWN = 6
private const val PLEDGE_WARNING_PCT = 20.0

/** Pre-formatted insider trade row for [OwnershipCard], computed off the main thread. */
data class InsiderTradeUi(
    val id: String,
    val person: String,
    val subtitle: String,
    val bought: Boolean,
    val amountLabel: String,
    val dateLabel: String,
)

/** Pre-formatted shareholding summary and recent insider trades for [OwnershipCard]. */
data class OwnershipUi(
    val hasData: Boolean = false,
    val promoterPct: Double? = null,
    val promoterPctText: String = "",
    val delta: Double? = null,
    val deltaText: String? = null,
    val pledgedPct: Double? = null,
    val recentTrades: List<InsiderTradeUi> = emptyList(),
)

/** Matches OwnershipScorer: a pledge figure older than this, measured from the latest row, is stale. */
private const val PLEDGE_MAX_LAG_DAYS = 100L

internal fun buildOwnershipUi(
    own: List<OwnershipEntity>,
    insider: List<InsiderTradeEntity>,
    now: Long,
): OwnershipUi {
    val latest = own.firstOrNull()
    val oldest = own.lastOrNull()
    val pct = latest?.promoterPct
    val delta =
        if (pct != null && pct != 0.0 && oldest != null && oldest !== latest && oldest.promoterPct != null) {
            pct - oldest.promoterPct
        } else {
            null
        }
    val deltaText =
        delta?.let {
            "%+.2f points since %s".format(it, LocalDate.parse(oldest!!.date).format(monthYearFormatter))
        }
    val yearAgo = now - INSIDER_WINDOW_DAYS * DAY_MS
    val recent =
        insider
            .filter { (it.buyValue > 0 || it.sellValue > 0) && it.date >= yearAgo }
            .take(MAX_TRADES_SHOWN)
            .map { t ->
                val bought = t.buyValue > 0
                InsiderTradeUi(
                    id = t.id,
                    person = t.person,
                    subtitle = t.category + if (t.mode.isNotBlank()) ", " + t.mode.lowercase() else "",
                    bought = bought,
                    amountLabel = (if (bought) "Bought " else "Sold ") + formatInr(if (bought) t.buyValue else t.sellValue),
                    dateLabel = formatDate(t.date),
                )
            }
    return OwnershipUi(
        hasData = latest != null,
        promoterPct = pct,
        promoterPctText = pct?.let { "%.2f%%".format(it) }.orEmpty(),
        delta = delta,
        deltaText = deltaText,
        // Same rule as the score: an old pledge figure is stale once newer quarters exist.
        pledgedPct =
            own
                .firstOrNull { it.pledgedPctOfPromoter != null }
                ?.takeIf { p ->
                    latest != null &&
                        !LocalDate.parse(p.date).isBefore(LocalDate.parse(latest.date).minusDays(PLEDGE_MAX_LAG_DAYS))
                }?.pledgedPctOfPromoter,
        recentTrades = recent,
    )
}

@Composable
internal fun OwnershipCard(
    ui: OwnershipUi,
    analysed: Boolean,
    modifier: Modifier = Modifier,
) = SectionCard(modifier = modifier, title = "Ownership") {
    when {
        !ui.hasData -> {
            Hint("No shareholding data yet.")
        }

        (ui.promoterPct ?: 0.0) == 0.0 -> {
            Text("No promoter group. The company is widely held.", style = MaterialTheme.typography.bodyMedium)
        }

        else -> {
            Row(verticalAlignment = Alignment.Bottom) {
                Text(ui.promoterPctText, style = MaterialTheme.typography.headlineSmall.merge(TabularNumbers))
                Spacer(Modifier.width(8.dp))
                Column(Modifier.padding(bottom = 3.dp)) {
                    Text("held by promoters", style = MaterialTheme.typography.bodyMedium)
                    ui.deltaText?.let { text ->
                        Text(
                            text,
                            style = MaterialTheme.typography.bodySmall.merge(TabularNumbers),
                            color = signColor(ui.delta, 0.05),
                        )
                    }
                }
            }
        }
    }
    ui.pledgedPct?.let { p ->
        Text(
            if (p == 0.0) "No promoter shares pledged" else "%.1f%% of promoter shares pledged".format(p),
            style = MaterialTheme.typography.bodyMedium,
            color = if (p >= PLEDGE_WARNING_PCT) lossColor() else MaterialTheme.colorScheme.onSurface,
        )
    }
    HorizontalDivider(Modifier.padding(vertical = 6.dp))
    Text("Insider trades", style = MaterialTheme.typography.titleSmall)
    if (ui.recentTrades.isEmpty()) {
        // Before the first analysis nothing was fetched, so "no trades" would be a claim the app can't make (UI-13).
        Hint(
            if (analysed) {
                "No buying or selling by promoters, directors or their relatives in the last 12 months."
            } else {
                "Insider trades appear after the first analysis."
            },
        )
    }
    ui.recentTrades.forEach { t ->
        Row(Modifier.fillMaxWidth().padding(vertical = 2.dp), verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text(t.person, style = MaterialTheme.typography.bodyMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
                Hint(t.subtitle)
            }
            Column(horizontalAlignment = Alignment.End) {
                Text(
                    t.amountLabel,
                    style = MaterialTheme.typography.bodyMedium.merge(TabularNumbers),
                    color = if (t.bought) gainColor() else lossColor(),
                )
                Hint(t.dateLabel)
            }
        }
    }
}
