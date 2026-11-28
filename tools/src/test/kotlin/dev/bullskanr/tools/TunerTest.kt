package dev.bullskanr.tools

import java.time.LocalDate
import java.time.temporal.ChronoUnit
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** TOOLS-01: training never overlaps the test window's forward returns. */
class TunerTest {
    private val dates = (0 until 36).map { LocalDate.of(2023, 12, 1).plusMonths(it.toLong()) }

    @Test fun `training stops a gap of months before each test window`() {
        val windows = Tuner.walkForwardWindows(dates, gap = 3)
        assertTrue(windows.isNotEmpty())
        for ((train, test) in windows) {
            val gapMonths =
                java.time.temporal.ChronoUnit.MONTHS
                    .between(train.max(), test.min())
            assertTrue(gapMonths > 3, "train ends ${train.max()}, test starts ${test.min()}")
            assertTrue(train.none { it in test })
        }
        assertEquals(dates.take(9).toSet(), windows.first().first)
        assertEquals(dates.drop(12).take(6).toSet(), windows.first().second)
    }
}
