package dev.bullskanr.pipeline

import dev.bullskanr.work.Notifier
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class PipelineRulesTest {
    private val now = 1_764_320_000_000L

    private fun fullReport(
        newStories: Int,
        tagged: Int,
        taggedHosted: Int,
        taggedOnDevice: Int,
    ) = RunReport(
        mode = RunMode.FULL,
        stocks = 5,
        newItems = newStories * 2,
        newStories = newStories,
        tagged = tagged,
        untaggedLeft = 0,
        newFilings = 0,
        changes = emptyList(),
        signals = emptyMap(),
        alerts = emptyList(),
        errors = emptyList(),
        taggedHosted = taggedHosted,
        taggedOnDevice = taggedOnDevice,
    )

    @Test
    fun `isAlertFresh excludes 12-day-old story and includes 24h-old story based on firstSeen`() {
        val twelveDaysAgo = now - 12 * 86_400_000L
        val oneDayAgo = now - 24 * 3_600_000L

        assertFalse(ScoringService.isAlertFresh(twelveDaysAgo, now))
        assertTrue(ScoringService.isAlertFresh(oneDayAgo, now))
        assertTrue(ScoringService.isAlertFresh(now, now))
        assertTrue(ScoringService.isAlertFresh(now - ScoringService.ALERT_MAX_AGE_MS, now))
        assertFalse(ScoringService.isAlertFresh(now - ScoringService.ALERT_MAX_AGE_MS - 1L, now))
        assertFalse(ScoringService.isAlertFresh(now + 1_000L, now))
    }

    @Test
    fun `Notifier readSummaryLine formats hosted-only, on-device-only, and mixed runs`() {
        assertEquals(
            "12 new stories, 9 read via hosted model",
            Notifier.readSummaryLine(fullReport(newStories = 12, tagged = 9, taggedHosted = 9, taggedOnDevice = 0)),
        )
        assertEquals(
            "8 new stories, 5 read on-device",
            Notifier.readSummaryLine(fullReport(newStories = 8, tagged = 5, taggedHosted = 0, taggedOnDevice = 5)),
        )
        assertEquals(
            "15 new stories, 7 via hosted, 4 on-device",
            Notifier.readSummaryLine(fullReport(newStories = 15, tagged = 11, taggedHosted = 7, taggedOnDevice = 4)),
        )
        assertEquals(
            "3 new stories, 0 read on-device",
            Notifier.readSummaryLine(fullReport(newStories = 3, tagged = 0, taggedHosted = 0, taggedOnDevice = 0)),
        )
    }

    @Test
    fun `PipelineLock enterFullWait and exitFullWait balance cleanly`() {
        assertFalse(PipelineLock.isFullWaiting)
        var enters = 0
        try {
            PipelineLock.enterFullWait()
            enters++
            assertTrue(PipelineLock.isFullWaiting)

            PipelineLock.enterFullWait()
            enters++
            assertTrue(PipelineLock.isFullWaiting)

            PipelineLock.exitFullWait()
            enters--
            assertTrue(PipelineLock.isFullWaiting)

            PipelineLock.exitFullWait()
            enters--
            assertFalse(PipelineLock.isFullWaiting)
        } finally {
            repeat(enters) { PipelineLock.exitFullWait() }
        }
    }

    @Test
    fun `PipelineLock activeMode tracks and clears active run mode`() {
        assertNull(PipelineLock.activeMode.get())
        try {
            PipelineLock.activeMode.set(RunMode.CATCH_UP)
            assertEquals(RunMode.CATCH_UP, PipelineLock.activeMode.get())
        } finally {
            PipelineLock.activeMode.set(null)
        }
        assertNull(PipelineLock.activeMode.get())
    }
}
