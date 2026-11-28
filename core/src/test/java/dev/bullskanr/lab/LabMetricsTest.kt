package dev.bullskanr.lab

import dev.bullskanr.ml.tagger.EventType
import dev.bullskanr.ml.tagger.NewsTag
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class LabMetricsTest {
    private fun row(
        ms: Long,
        sent: Double?,
        expSign: Int?,
        ev: EventType? = null,
        expEv: EventType? = null,
    ) = LabRow(
        title = "t",
        source = "s",
        expectedSign = expSign,
        expectedEvent = expEv,
        tag = sent?.let { NewsTag(it, 0.5, ev ?: EventType.OTHER, 0.9, "x") },
        failure = if (sent == null) "bad" else null,
        wallMillis = ms,
        attempts = 1,
        prefillTps = 100.0,
        decodeTps = 10.0,
        ttftSec = 0.5,
        raw = "",
    )

    @Test fun `sign uses neutral band`() {
        assertEquals(1, LabMetrics.signOf(0.21))
        assertEquals(0, LabMetrics.signOf(0.2))
        assertEquals(0, LabMetrics.signOf(-0.1))
        assertEquals(-1, LabMetrics.signOf(-0.5))
    }

    @Test fun `percentile nearest rank`() {
        val xs = (1L..10L).toList()
        assertEquals(5, LabMetrics.percentile(xs, 0.5))
        assertEquals(9, LabMetrics.percentile(xs, 0.9))
        assertEquals(10, LabMetrics.percentile(xs, 1.0))
        assertEquals(0, LabMetrics.percentile(emptyList(), 0.5))
    }

    @Test fun `summary counts only parsed rows for accuracy`() {
        val rows =
            listOf(
                row(1000, 0.8, 1, EventType.RESULTS, EventType.RESULTS),
                row(2000, -0.6, 1, EventType.RESULTS, EventType.GUIDANCE),
                row(3000, null, -1),
                row(4000, 0.0, null),
            )
        val s = LabMetrics.summarize(rows)!!
        assertEquals(4, s.items)
        assertEquals(3, s.jsonOk)
        assertEquals(1, s.signCorrect)
        assertEquals(2, s.signScored)
        assertEquals(1, s.eventCorrect)
        assertEquals(2, s.eventScored)
        assertEquals(2500.0, s.meanMs)
        assertEquals(2500.0 * 200 / 60000, s.minutesPer200)
    }

    @Test fun `empty summary is null`() = assertNull(LabMetrics.summarize(emptyList()))
}
