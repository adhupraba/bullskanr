package dev.bullskanr.ui.detail

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SegmentedButton
import androidx.compose.material3.SegmentedButtonDefaults
import androidx.compose.material3.SingleChoiceSegmentedButtonRow
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import dev.bullskanr.data.db.PriceEntity
import dev.bullskanr.data.db.PriceHistoryEntity
import dev.bullskanr.data.db.latestPriceFrom
import dev.bullskanr.ui.components.Hint
import dev.bullskanr.ui.format.formatDayLabel
import dev.bullskanr.ui.format.formatRupees
import dev.bullskanr.ui.theme.TabularNumbers
import dev.bullskanr.ui.theme.rememberReveal
import dev.bullskanr.ui.theme.signColor
import java.time.LocalDate
import java.time.format.DateTimeFormatter

private val shortDate = DateTimeFormatter.ofPattern("d MMM")
private val dayDate = DateTimeFormatter.ofPattern("EEE, d MMM")

/** Chart ranges; [days] are calendar days back from the latest close. */
internal enum class ChartRange(
    val label: String,
    val days: Long,
    val caption: String,
) {
    M1("1M", 31, "Past month"),
    M3("3M", 92, "Past 3 months"),
    Y1("1Y", 366, "Past year"),
}

/** Day change of the latest close, or null before there are two closes. */
internal fun PriceEntity.dayChange(): Double? = prevClose?.let { (close - it) / it }

/** "today" for today's close, else "on 27 Nov", so a stale price never looks current. */
internal fun PriceEntity.dayLabel(): String = formatDayLabel(date)

/**
 * Latest close and day change above an interactive chart (1M / 3M / 1Y). Touching the chart shows that day's close
 * and date, and the headline when a high-impact story landed that day. Scrolls under the pinned top bar.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun PriceHero(
    price: PriceEntity?,
    history: List<PriceHistoryEntity>,
    events: List<ChartEvent>,
    modifier: Modifier = Modifier,
    priceModifier: Modifier = Modifier,
) = Column(modifier.fillMaxWidth().padding(top = 4.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
    // Prices need no analysis: without a latest-price row yet, the newest stored close stands in.
    val price = price ?: remember(history) { latestPriceFrom("", history) }
    if (price == null) {
        Hint("The price appears once the first prices are fetched.")
        return@Column
    }
    var range by rememberSaveable { mutableStateOf(ChartRange.M3) }
    var selected by remember(range) { mutableStateOf<Int?>(null) }
    val shown = remember(history, range) { closesInRange(history, range) }
    val news = remember(shown, events) { ChartNews(shown, events) }
    val pick = selected?.let { shown.getOrNull(it) }

    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        Text(
            formatRupees(pick?.close ?: price.close),
            style = MaterialTheme.typography.headlineLarge.merge(TabularNumbers),
            modifier = priceModifier,
        )
        if (pick != null) {
            DateChip(LocalDate.parse(pick.date).format(dayDate))
        } else {
            price.dayChange()?.let { ChangeChip(it, price.dayLabel()) }
        }
    }
    if (shown.size < MIN_CHART_POINTS) {
        Hint("The chart appears once at least two days of prices are in.")
        return@Column
    }
    val firstClose = shown.first().close
    val change = if (firstClose > 0) shown.last().close / firstClose - 1 else 0.0
    val caption = remember(shown, range) { rangeCaption(shown, range) }
    PriceChart(
        closes = shown,
        markers = news.markers,
        selected = { selected },
        lineColor = signColor(change),
        onSelect = { selected = it },
        description = "$caption: %+.1f%%".format(change * 100),
        modifier = Modifier.fillMaxWidth().height(120.dp),
        reveal = rememberReveal(range to shown.last().date),
    )
    ChartCaption(shown, pick, selected?.let(news::headlineAt), events.isNotEmpty(), caption, change)
    SingleChoiceSegmentedButtonRow(Modifier.fillMaxWidth()) {
        ChartRange.entries.forEachIndexed { i, r ->
            SegmentedButton(
                selected = range == r,
                onClick = { range = r },
                shape = SegmentedButtonDefaults.itemShape(i, ChartRange.entries.size),
            ) { Text(r.label) }
        }
    }
}

/** Under the chart: the range and its change, or for a touched day its change since the range start and its headline. */
@Composable
private fun ChartCaption(
    shown: List<PriceHistoryEntity>,
    pick: PriceHistoryEntity?,
    event: ChartEvent?,
    hasEvents: Boolean,
    caption: String,
    change: Double,
) {
    if (pick == null) {
        Row {
            Hint(if (hasEvents) "$caption. Dots mark high-impact news." else caption, Modifier.weight(1f))
            Text(
                "%+.1f%%".format(change * 100),
                style = MaterialTheme.typography.bodySmall.merge(TabularNumbers),
                color = signColor(change),
            )
        }
        return
    }
    if (event != null) {
        Text(
            event.title,
            style = MaterialTheme.typography.bodySmall,
            color = signColor(if (event.positive) 1.0 else -1.0),
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
        )
    } else {
        val firstClose = shown.first().close
        val since = if (firstClose > 0) pick.close / firstClose - 1 else 0.0
        Row {
            Hint("Since ${LocalDate.parse(shown.first().date).format(shortDate)}", Modifier.weight(1f))
            Text("%+.1f%%".format(since * 100), style = MaterialTheme.typography.bodySmall.merge(TabularNumbers), color = signColor(since))
        }
    }
}

/** "−1.09% on 27 Nov" on a faint tint of the gain/loss colour. */
@Composable
internal fun ChangeChip(
    change: Double,
    label: String,
    modifier: Modifier = Modifier,
) {
    val color = signColor(change)
    Surface(shape = RoundedCornerShape(8.dp), color = color.copy(alpha = 0.14f), modifier = modifier) {
        Text(
            "%+.2f%% %s".format(change * 100, label),
            style = MaterialTheme.typography.labelLarge.merge(TabularNumbers),
            color = color,
            modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp),
        )
    }
}

/** The touched day, in the same chip shape as the day change. */
@Composable
private fun DateChip(
    text: String,
    modifier: Modifier = Modifier,
) = Surface(shape = RoundedCornerShape(8.dp), color = MaterialTheme.colorScheme.surfaceContainerHigh, modifier = modifier) {
    Text(text, style = MaterialTheme.typography.labelLarge, modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp))
}

/**
 * Uses [ChartRange.caption] when [shown] reaches back to the start of [range], or "Since d MMM" when stored history
 * is still shorter (so 9 days of prices don't read as "Past 3 months").
 */
internal fun rangeCaption(
    shown: List<PriceHistoryEntity>,
    range: ChartRange,
): String {
    val first = shown.firstOrNull()?.date?.let(LocalDate::parse) ?: return range.caption
    val last = shown.lastOrNull()?.date?.let(LocalDate::parse) ?: return range.caption
    val cutoff = last.minusDays(range.days)
    return if (first.isAfter(cutoff.plusDays(RANGE_TOLERANCE_DAYS))) {
        "Since ${first.format(shortDate)}"
    } else {
        range.caption
    }
}

internal const val MIN_CHART_POINTS = 2
private const val RANGE_TOLERANCE_DAYS = 7L
