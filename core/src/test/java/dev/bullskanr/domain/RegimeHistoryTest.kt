package dev.bullskanr.domain

import dev.bullskanr.domain.macro.RegimeHistory
import java.time.LocalDate
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull

/** SCORE-13: market mood comes from recent data only. */
class RegimeHistoryTest {
    private val today = LocalDate.of(2026, 11, 26)

    private fun daily(
        lastDay: LocalDate,
        count: Int,
        value: (Int) -> Double,
    ) = (0 until count).map { i -> lastDay.minusDays((count - 1 - i).toLong()) to value(i) }

    @Test fun `fresh inputs are used`() {
        val r =
            RegimeHistory.inputs(
                today,
                vix = daily(today.minusDays(1), 10) { 15.0 + it },
                nifty = daily(today.minusDays(1), 30) { 20_000.0 + it },
                fii = daily(today.minusDays(1), 8) { 1_000.0 },
            )
        assertEquals(24.0, r.vix)
        assertNotNull(r.vixChange5d)
        assertNotNull(r.nifty20dReturn)
        assertEquals(5_000.0, r.fiiNet5dCrore)
    }

    @Test fun `stale inputs are left out, and old FII days don't fill the five-day sum`() {
        val gapEnd = today.minusDays(20)
        val r =
            RegimeHistory.inputs(
                today,
                vix = daily(gapEnd, 10) { 30.0 },
                nifty = daily(gapEnd, 30) { 20_000.0 },
                fii = daily(gapEnd, 5) { -5_000.0 } + (today.minusDays(2) to 800.0),
            )
        assertNull(r.vix)
        assertNull(r.vixChange5d)
        assertNull(r.nifty20dReturn)
        assertNull(r.niftyDrawdown)
        assertEquals(800.0, r.fiiNet5dCrore)
    }
}
