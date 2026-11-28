package dev.bullskanr.tools

import java.time.LocalDate
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** TOOLS-03: a missing price day must not look like a split. */
class PriceLoaderTest {
    private val mon = LocalDate.of(2026, 11, 2) // a Monday

    private fun day(
        offset: Long,
        close: Double,
        prevClose: Double?,
    ) = mon.plusDays(offset) to (close to prevClose)

    @Test fun `a 1-for-2 split on the next session is adjusted`() {
        val f = PriceLoader.splitFactors(listOf(day(0, 200.0, 198.0), day(1, 101.0, 100.0)), emptySet())
        assertEquals(0.5, f[1], 1e-9)
    }

    @Test fun `a drop across a missing trading day is not a split`() {
        // Tuesday's file is missing (not a holiday): Wednesday's previous close is Tuesday's, after a 5% fall.
        val f = PriceLoader.splitFactors(listOf(day(0, 200.0, 198.0), day(2, 189.0, 190.0)), emptySet())
        assertEquals(1.0, f[1])
    }

    @Test fun `a holiday or a weekend in between still counts as the next session`() {
        val tuesdayHoliday = setOf(mon.plusDays(1))
        assertTrue(PriceLoader.consecutive(mon, mon.plusDays(2), tuesdayHoliday))
        assertTrue(PriceLoader.consecutive(mon.plusDays(4), mon.plusDays(7), emptySet())) // Friday → Monday
        assertFalse(PriceLoader.consecutive(mon, mon.plusDays(2), emptySet()))
        val f = PriceLoader.splitFactors(listOf(day(0, 200.0, 198.0), day(2, 101.0, 100.0)), tuesdayHoliday)
        assertEquals(0.5, f[1], 1e-9)
    }
}
