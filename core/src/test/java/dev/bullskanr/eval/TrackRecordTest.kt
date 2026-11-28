package dev.bullskanr.eval

import java.time.LocalDate
import java.util.TreeMap
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class TrackRecordTest {
    private val d0 = LocalDate.of(2026, 1, 1)

    private fun series(daily: Double) =
        TreeMap(
            (0 until 40).associate {
                d0.plusDays(it.toLong()) to
                    100.0 * Math.pow(1 + daily, it.toDouble())
            },
        )

    @Test fun `excess return and hit rates by action`() {
        val closes = mapOf("UP" to series(0.01), "DOWN" to series(-0.01))
        val nifty = series(0.0)
        val sigs = listOf(SignalPoint("UP", d0, "BUY", 0.6), SignalPoint("DOWN", d0, "SELL", -0.6))
        val out = TrackRecord.outcomes(sigs, closes, nifty, listOf(5))
        assertEquals(2, out.size)
        val s = TrackRecord.summarize(out).single()
        assertTrue(s.byAction.all { it.hitRate == 1.0 })
        assertTrue(TrackRecord.bullMinusBear(out, 5)!! > 0.09)
    }

    @Test fun `signals too recent have no outcome yet`() {
        val out =
            TrackRecord.outcomes(
                listOf(SignalPoint("UP", d0.plusDays(38), "BUY", 0.5)),
                mapOf("UP" to series(0.01)),
                series(0.0),
                listOf(5),
            )
        assertTrue(out.isEmpty())
    }

    @Test fun `EVAL-01 a signal enters at the next trading day's close, not its own`() {
        // A BUY stored the evening after results: the next day gaps up 10%, then the price is flat.
        val gap = TreeMap((0 until 20).associate { d0.plusDays(it.toLong()) to if (it == 0) 100.0 else 110.0 })
        val out = TrackRecord.outcomes(listOf(SignalPoint("X", d0, "BUY", 0.6)), mapOf("X" to gap), series(0.0), listOf(5))
        assertEquals(0.0, out.single().excess, 1e-9, "the overnight gap after the signal can't be credited to it")
    }
}
