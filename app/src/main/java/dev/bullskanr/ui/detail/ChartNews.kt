package dev.bullskanr.ui.detail

import dev.bullskanr.data.db.PriceHistoryEntity
import java.time.LocalDate

/**
 * The closes from [range] before the latest one, oldest first. Dates are ISO (yyyy-MM-dd), so text order is date
 * order and no close needs parsing.
 */
internal fun closesInRange(
    history: List<PriceHistoryEntity>,
    range: ChartRange,
): List<PriceHistoryEntity> {
    val latest = history.lastOrNull() ?: return history
    val from = LocalDate.parse(latest.date).minusDays(range.days).toString()
    return history.filter { it.date >= from }
}

/**
 * Where high-impact stories land on the plotted closes: the first trading day on or after the story (news over a
 * weekend moves Monday's price). Worked out once per range, so scrubbing the chart only looks a day up.
 */
internal class ChartNews(
    shown: List<PriceHistoryEntity>,
    events: List<ChartEvent>,
) {
    private val landed: List<Pair<Int, ChartEvent>> =
        events.mapNotNull { e ->
            val date = e.date.toString()
            shown.indexOfFirst { it.date >= date }.takeIf { it >= 0 }?.let { it to e }
        }

    /** One dot per story, at the day it landed. */
    val markers: List<ChartMarker> = landed.map { (day, e) -> ChartMarker(day, e.positive) }

    // Later stories overwrite earlier ones on the same day.
    private val byDay: Map<Int, ChartEvent> = landed.toMap()

    /** The story that landed on plotted day [index] (the last one in the list when several did), or null. */
    fun headlineAt(index: Int): ChartEvent? = byDay[index]
}
