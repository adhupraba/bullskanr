package dev.bullskanr.ui.detail

import dev.bullskanr.data.db.PriceHistoryEntity
import java.time.LocalDate
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class ChartNewsTest {
    // Mon 2 Nov to Fri 6 Nov, then Mon 9 Nov after the weekend.
    private val week =
        listOf("2026-11-02", "2026-11-03", "2026-11-04", "2026-11-05", "2026-11-06", "2026-11-09")
            .mapIndexed { i, d -> PriceHistoryEntity("X", d, 100.0 + i) }

    private fun event(
        date: String,
        title: String = date,
        positive: Boolean = true,
    ) = ChartEvent(LocalDate.parse(date), positive, title)

    @Test fun `range keeps the closes from range start to the latest close`() {
        val history = (0..400).map { PriceHistoryEntity("X", LocalDate.of(2025, 10, 1).plusDays(it.toLong()).toString(), 1.0) }
        val shown = closesInRange(history, ChartRange.M1)
        assertEquals("2026-10-05", shown.first().date)
        assertEquals("2026-11-05", shown.last().date)
        assertEquals(32, shown.size)
    }

    @Test fun `range of an empty history is empty`() {
        assertEquals(emptyList(), closesInRange(emptyList(), ChartRange.Y1))
    }

    @Test fun `news lands on its own trading day, weekend news on Monday`() {
        val news = ChartNews(week, listOf(event("2026-11-03", positive = false), event("2026-11-07")))
        assertEquals(listOf(ChartMarker(1, false), ChartMarker(5, true)), news.markers)
        assertEquals("2026-11-07", news.headlineAt(5)?.title)
        assertNull(news.headlineAt(4))
    }

    @Test fun `news after the last close is not marked`() {
        assertEquals(emptyList(), ChartNews(week, listOf(event("2026-11-10"))).markers)
    }

    @Test fun `when several stories land on one day, the later one in the list is the headline`() {
        val news = ChartNews(week, listOf(event("2026-11-07", "first"), event("2026-11-08", "second")))
        assertEquals(2, news.markers.size)
        assertEquals("second", news.headlineAt(5)?.title)
    }

    @Test fun `chart requires at least two closes so newly fetched prices appear right away`() {
        assertEquals(2, MIN_CHART_POINTS)
    }

    @Test fun `rangeCaption says Since date until history reaches the chosen range`() {
        val nineDays =
            listOf("2026-11-16", "2026-11-18", "2026-11-20", "2026-11-25", "2026-11-27")
                .map { PriceHistoryEntity("X", it, 100.0) }
        assertEquals("Since 16 Nov", rangeCaption(nineDays, ChartRange.M1))
        assertEquals("Since 16 Nov", rangeCaption(nineDays, ChartRange.M3))

        val monthPlus =
            listOf(
                PriceHistoryEntity("X", "2026-10-28", 95.0),
                PriceHistoryEntity("X", "2026-11-27", 100.0),
            )
        assertEquals("Past month", rangeCaption(monthPlus, ChartRange.M1))
        assertEquals("Since 28 Oct", rangeCaption(monthPlus, ChartRange.M3))
    }
}
