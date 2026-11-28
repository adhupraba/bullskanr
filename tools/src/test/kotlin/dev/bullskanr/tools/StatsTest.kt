package dev.bullskanr.tools

import kotlin.math.sqrt
import kotlin.random.Random
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** TOOLS-04: significance on overlapping monthly samples. */
class StatsTest {
    @Test fun `overlap lags follow the horizon`() {
        assertEquals(0, Stats.overlapLags(21))
        assertEquals(2, Stats.overlapLags(63))
        assertEquals(5, Stats.overlapLags(126))
    }

    private fun naiveT(xs: List<Double>): Double {
        val m = xs.average()
        val sd = sqrt(xs.sumOf { (it - m) * (it - m) } / (xs.size - 1))
        return m / sd * sqrt(xs.size.toDouble())
    }

    @Test fun `with no overlap it matches the plain t-stat closely`() {
        val r = Random(7)
        val xs = List(200) { 0.02 + r.nextDouble(-0.1, 0.1) }
        val nw = Stats.neweyWestT(xs, 0)
        assertEquals(naiveT(xs), nw, naiveT(xs) * 0.01)
    }

    @Test fun `overlapping samples get a smaller t-stat`() {
        // A 3-month return sampled monthly: each value shares two months with its neighbours.
        val r = Random(11)
        val monthly = List(203) { 0.01 + r.nextDouble(-0.1, 0.1) }
        val overlapping = (0 until 201).map { monthly[it] + monthly[it + 1] + monthly[it + 2] }
        val nw = Stats.neweyWestT(overlapping, Stats.overlapLags(63))
        assertTrue(nw < naiveT(overlapping) * 0.8, "Newey-West $nw vs naive ${naiveT(overlapping)}")
    }
}
