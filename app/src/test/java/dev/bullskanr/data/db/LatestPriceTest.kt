package dev.bullskanr.data.db

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

/** UI-15: a stock's latest price comes from stored daily closes, with no analysis needed. */
class LatestPriceTest {
    private fun close(
        date: String,
        close: Double,
    ) = PriceHistoryEntity("INFY", date, close)

    @Test fun `the newest close is the price and the one before it the previous close`() {
        val p = latestPriceFrom("INFY", listOf(close("2026-11-26", 101.0), close("2026-11-27", 103.0), close("2026-11-25", 100.0)))!!
        assertEquals("2026-11-27", p.date)
        assertEquals(103.0, p.close)
        assertEquals(101.0, p.prevClose)
        assertEquals("INFY", p.symbol)
    }

    @Test fun `one close has no day change, none has no price`() {
        val single = latestPriceFrom("INFY", listOf(close("2026-11-27", 103.0)))!!
        assertNull(single.prevClose)
        assertNull(latestPriceFrom("INFY", emptyList()))
    }
}
