package dev.bullskanr.ui.detail

import dev.bullskanr.domain.engine.Thresholds
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

/** UI-08: the score bar draws the cut-offs the verdict used. */
class ScoreCutsTest {
    private val profile = Thresholds(buy = 0.35, trim = -0.25, sell = -0.45, minConfidence = 0.35)

    @Test fun `stored cut-offs win over the profile's`() {
        // A Buy kept by the hysteresis band at 0.31: the buy line is at 0.30, not 0.35.
        val c = scoreCuts(mapOf("buy" to 0.30, "trim" to -0.25, "sell" to -0.45), profile, held = false)
        assertEquals(0.30, c.buy)
        assertNull(c.sell, "no Sell line for a stock you don't hold")
        assertEquals(-0.45, scoreCuts(null, profile, held = true).sell)
        assertEquals(0.35, scoreCuts(null, profile, held = true).buy)
    }
}
