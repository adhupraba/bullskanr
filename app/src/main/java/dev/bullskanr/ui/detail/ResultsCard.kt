package dev.bullskanr.ui.detail

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import dev.bullskanr.data.db.FinancialEntity
import dev.bullskanr.domain.Dates
import dev.bullskanr.domain.IndianNumbers
import dev.bullskanr.ui.components.Hint
import dev.bullskanr.ui.components.SectionCard
import dev.bullskanr.ui.theme.TabularNumbers
import dev.bullskanr.ui.theme.signColor
import java.time.LocalDate
import java.time.temporal.ChronoUnit
import kotlin.math.abs

// ───────────────────────── results & ownership ─────────────────────────

private const val MAX_QUARTERS_SHOWN = 6
private const val YOY_TOLERANCE_DAYS = 20L
private const val CRORE = 1e7

/** Pre-formatted row for [ResultsCard], computed off the main thread. */
data class FinancialRowUi(
    val quarter: String,
    val revenue: String,
    val profit: String,
    val yoy: String,
    val yoyValue: Double?,
    val margin: String,
)

/** Pre-formatted quarterly financials table for [ResultsCard], computed off the main thread. */
data class FinancialTableUi(
    val isConsolidated: Boolean = false,
    val rows: List<FinancialRowUi> = emptyList(),
)

internal fun buildFinancialTableUi(fin: List<FinancialEntity>): FinancialTableUi {
    val basis = if (fin.any { it.consolidated }) fin.filter { it.consolidated } else fin
    if (basis.isEmpty()) return FinancialTableUi()
    val parsedDates = basis.map { it to LocalDate.parse(it.periodEnd) }
    val rows =
        parsedDates.take(MAX_QUARTERS_SHOWN).map { (f, end) ->
            val target = end.minusYears(1)
            val prev = parsedDates.firstOrNull { (_, d) -> abs(ChronoUnit.DAYS.between(d, target)) <= YOY_TOLERANCE_DAYS }?.first
            val yoy =
                if (f.profit != null && prev?.profit != null && prev.profit != 0.0) {
                    (f.profit - prev.profit) / abs(prev.profit)
                } else {
                    null
                }
            val margin =
                if (f.revenue != null && f.profit != null && f.revenue > 0) {
                    "%.1f%%".format(f.profit / f.revenue * 100)
                } else {
                    "—"
                }
            FinancialRowUi(
                quarter = Dates.fiscalQuarter(end),
                revenue = f.revenue?.let { IndianNumbers.format(it / CRORE) } ?: "—",
                profit = f.profit?.let { IndianNumbers.format(it / CRORE) } ?: "—",
                yoy = yoy?.let { "%+.0f%%".format(it * 100) } ?: "—",
                yoyValue = yoy,
                margin = margin,
            )
        }
    return FinancialTableUi(isConsolidated = basis.first().consolidated, rows = rows)
}

@Composable
internal fun ResultsCard(
    table: FinancialTableUi,
    modifier: Modifier = Modifier,
) = SectionCard(modifier = modifier, title = "Quarterly results") {
    if (table.rows.isEmpty()) {
        Hint("Not fetched yet. Results come from NSE filings on the next analysis.")
        return@SectionCard
    }
    Hint((if (table.isConsolidated) "Consolidated" else "Standalone") + " figures from NSE filings, in ₹ crore")
    Column {
        ResultRow("Quarter", "Revenue", "Profit", "Profit YoY", "Margin", header = true)
        HorizontalDivider(Modifier.padding(vertical = 4.dp))
        table.rows.forEach { row ->
            ResultRow(
                row.quarter,
                row.revenue,
                row.profit,
                row.yoy,
                row.margin,
                yoyColor = row.yoyValue?.let { signColor(it) },
            )
        }
    }
}

@Composable
internal fun ResultRow(
    a: String,
    b: String,
    c: String,
    d: String,
    e: String,
    header: Boolean = false,
    yoyColor: Color? = null,
) {
    val style = (if (header) MaterialTheme.typography.labelMedium else MaterialTheme.typography.bodyMedium).merge(TabularNumbers)
    val dim = MaterialTheme.colorScheme.onSurfaceVariant
    Row(Modifier.fillMaxWidth().padding(vertical = 3.dp)) {
        Text(a, Modifier.weight(1.0f), style = style, color = if (header) dim else MaterialTheme.colorScheme.onSurface)
        Text(
            b,
            Modifier.weight(1.1f),
            style = style,
            textAlign = TextAlign.End,
            color = if (header) dim else MaterialTheme.colorScheme.onSurface,
        )
        Text(
            c,
            Modifier.weight(1.0f),
            style = style,
            textAlign = TextAlign.End,
            color = if (header) dim else MaterialTheme.colorScheme.onSurface,
        )
        Text(d, Modifier.weight(1.0f), style = style, textAlign = TextAlign.End, color = if (header) dim else (yoyColor ?: dim))
        Text(
            e,
            Modifier.weight(0.9f),
            style = style,
            textAlign = TextAlign.End,
            color = if (header) dim else MaterialTheme.colorScheme.onSurface,
        )
    }
}
