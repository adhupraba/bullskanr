package dev.bullskanr.ui.detail

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import dev.bullskanr.data.StockRow
import dev.bullskanr.ui.components.Hint
import dev.bullskanr.ui.components.SectionCard
import dev.bullskanr.ui.format.formatIsoDate
import dev.bullskanr.ui.format.formatQty
import dev.bullskanr.ui.format.formatRupees
import dev.bullskanr.ui.format.formatWholeRupees
import dev.bullskanr.ui.theme.TabularNumbers
import dev.bullskanr.ui.theme.signColor
import kotlin.math.abs

// ───────────────────────── position ─────────────────────────

@Composable
internal fun PositionCard(
    row: StockRow,
    portfolioValue: Double,
    onEdit: () -> Unit,
) {
    val h = row.holding
    val price = row.price?.close
    SectionCard {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text("Your position", style = MaterialTheme.typography.titleMedium, modifier = Modifier.weight(1f))
            if (h != null) TextButton(onClick = onEdit) { Text("Edit") }
        }
        if (h == null) {
            Hint(
                "You don't hold ${row.stock.symbol}. Add your shares to get suggestions on adding, trimming or selling, including tax timing.",
            )
            FilledTonalButton(onClick = onEdit) { Text("Add my shares") }
            return@SectionCard
        }
        Text(
            "%s shares at %s".format(formatQty(h.qty), formatRupees(h.avgPrice)),
            style = MaterialTheme.typography.bodyLarge.merge(TabularNumbers),
        )
        h.buyDate?.let { d ->
            val label = remember(d) { "First bought on " + formatIsoDate(d) }
            Hint(label)
        }
        if (price != null) {
            val value = h.qty * price
            val gain = (price - h.avgPrice) * h.qty
            Row(Modifier.fillMaxWidth().padding(top = 4.dp), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                Stat("Worth now", formatWholeRupees(value), Modifier.weight(1f))
                Stat(
                    if (gain >= 0) "Gain" else "Loss",
                    (if (gain >= 0) "+" else "−") + formatWholeRupees(abs(gain)),
                    Modifier.weight(1f),
                    sub = "%+.1f%%".format((price / h.avgPrice - 1) * 100),
                    color = signColor(gain),
                )
                if (portfolioValue > 0) Stat("Of portfolio", "%.0f%%".format(value / portfolioValue * 100), Modifier.weight(1f))
            }
        }
    }
}

@Composable
internal fun Stat(
    label: String,
    value: String,
    modifier: Modifier = Modifier,
    sub: String? = null,
    color: Color = MaterialTheme.colorScheme.onSurface,
) = Column(modifier) {
    Hint(label)
    Text(value, style = MaterialTheme.typography.titleMedium.merge(TabularNumbers), color = color, maxLines = 1)
    sub?.let { Text(it, style = MaterialTheme.typography.bodySmall.merge(TabularNumbers), color = color) }
}
