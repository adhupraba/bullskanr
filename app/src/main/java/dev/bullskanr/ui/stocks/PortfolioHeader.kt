package dev.bullskanr.ui.stocks

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import dev.bullskanr.data.StockRow
import dev.bullskanr.ui.components.Hint
import dev.bullskanr.ui.format.formatDayLabel
import dev.bullskanr.ui.format.formatInr
import dev.bullskanr.ui.format.formatWholeRupees
import dev.bullskanr.ui.theme.TabularNumbers
import dev.bullskanr.ui.theme.signColor
import kotlin.math.abs

// ───────────────────────── header & status ─────────────────────────

@Composable
internal fun PortfolioHeader(rows: List<StockRow>) {
    val held = rows.filter { it.holding != null && it.price != null }
    Column(Modifier.padding(top = 12.dp, bottom = 4.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Text("My stocks", style = MaterialTheme.typography.headlineMedium)
        if (held.isEmpty()) {
            Hint(
                when (rows.size) {
                    0 -> "Nothing tracked yet"
                    1 -> "1 stock on your watchlist"
                    else -> "${rows.size} stocks on your watchlist"
                },
            )
            return@Column
        }
        val value = held.sumOf { it.holding!!.qty * it.price!!.close }
        val cost = held.sumOf { it.holding!!.qty * it.holding.avgPrice }
        val today = held.sumOf { r -> r.price!!.prevClose?.let { (r.price.close - it) * r.holding!!.qty } ?: 0.0 }
        val gain = value - cost
        // The day's move is from the newest close; on a weekend or holiday that is Friday's, so say so (UI-06).
        val asOf = held.maxOf { it.price!!.date }
        Text(
            formatWholeRupees(value),
            style = MaterialTheme.typography.displaySmall.merge(TabularNumbers),
            modifier = Modifier.padding(top = 4.dp),
        )
        Row(horizontalArrangement = Arrangement.spacedBy(16.dp)) {
            Text(
                "%s%s (%+.1f%%) overall".format(if (gain >= 0) "+" else "−", formatInr(abs(gain)), gain / cost * 100),
                style = MaterialTheme.typography.bodyMedium.merge(TabularNumbers),
                color = signColor(gain),
            )
            Text(
                "%s%s %s".format(if (today >= 0) "+" else "−", formatInr(abs(today)), formatDayLabel(asOf)),
                style = MaterialTheme.typography.bodyMedium.merge(TabularNumbers),
                color = signColor(today),
            )
        }
    }
}
