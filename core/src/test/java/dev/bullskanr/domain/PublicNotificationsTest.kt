package dev.bullskanr.domain

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotEquals
import kotlin.test.assertTrue

class PublicNotificationsTest {
    @Test fun `progress copy is generic`() {
        val copy = PublicNotifications.progress()
        assertEquals(PublicNotifications.TITLE, copy.title)
        assertEquals(PublicNotifications.TEXT_PROGRESS, copy.text)
        assertNoSensitiveTerms(copy)
    }

    @Test fun `result copy distinguishes alert from finished without exposing counts or symbols`() {
        val alertCopy = PublicNotifications.result(hasAlerts = true)
        assertEquals(PublicNotifications.TITLE, alertCopy.title)
        assertEquals(PublicNotifications.TEXT_ALERT, alertCopy.text)
        assertNoSensitiveTerms(alertCopy)

        val finishedCopy = PublicNotifications.result(hasAlerts = false)
        assertEquals(PublicNotifications.TITLE, finishedCopy.title)
        assertEquals(PublicNotifications.TEXT_FINISHED, finishedCopy.text)
        assertNoSensitiveTerms(finishedCopy)
    }

    @Test fun `failure copy hides error details`() {
        val copy = PublicNotifications.failure()
        assertEquals(PublicNotifications.TITLE, copy.title)
        assertEquals(PublicNotifications.TEXT_FAILED, copy.text)
        assertNoSensitiveTerms(copy)
    }

    @Test fun `notification slots are distinct and alert ids never collide with fixed status ids`() {
        val fixedIds =
            listOf(
                NotificationSlots.PROGRESS_ID,
                NotificationSlots.RESULT_ID,
                NotificationSlots.MODEL_DOWNLOAD_ID,
                NotificationSlots.FAILURE_ID,
            )
        assertEquals(fixedIds.distinct().size, fixedIds.size)
        assertEquals(2001, NotificationSlots.PROGRESS_ID)
        assertEquals(2002, NotificationSlots.RESULT_ID)
        assertEquals(2004, NotificationSlots.FAILURE_ID)

        // Include "polygenelubricants" whose hashCode is Int.MIN_VALUE to test negative hash masking.
        val symbols = listOf("INFY", "TCS", "RELIANCE", "HDFCBANK", "polygenelubricants")
        for (symbol in symbols) {
            val id = NotificationSlots.alertId(symbol)
            assertTrue(id >= NotificationSlots.ALERT_ID_BASE, "Alert ID $id for $symbol must be >= ${NotificationSlots.ALERT_ID_BASE}")
            assertFalse(id in fixedIds, "Alert ID $id for $symbol collided with fixed IDs")
            assertEquals(id, NotificationSlots.alertId(symbol))
        }
        assertNotEquals(NotificationSlots.alertId("INFY"), NotificationSlots.alertId("TCS"))
    }

    @Test fun `shouldPostSummary only updates RESULT_ID for full runs or runs with verdict changes`() {
        assertTrue(NotificationSlots.shouldPostSummary(isFullRun = true, hasChanges = false))
        assertTrue(NotificationSlots.shouldPostSummary(isFullRun = true, hasChanges = true))
        assertTrue(NotificationSlots.shouldPostSummary(isFullRun = false, hasChanges = true))
        assertFalse(NotificationSlots.shouldPostSummary(isFullRun = false, hasChanges = false))
    }

    @Test fun `groupAlerts groups per symbol with distinct IDs and alert lock-screen copy`() {
        val grouped =
            NotificationSlots.groupAlerts(
                listOf(
                    "INFY" to "▲ INFY: Q2 profit beats estimates",
                    "TCS" to "⚠ TCS: US visa fee hike (IT · Policy)",
                    "INFY" to "⚠ INFY: US visa fee hike (IT · Policy)",
                    "INFY" to "▲ INFY: Q2 profit beats estimates",
                ),
            )
        assertEquals(2, grouped.size)

        val infy = grouped[0]
        assertEquals("INFY", infy.symbol)
        assertEquals(NotificationSlots.alertId("INFY"), infy.notificationId)
        assertEquals("Event alert: INFY (2)", infy.title)
        assertEquals("▲ INFY: Q2 profit beats estimates", infy.previewText)
        assertEquals("▲ INFY: Q2 profit beats estimates\n⚠ INFY: US visa fee hike (IT · Policy)", infy.fullText)
        assertEquals(PublicNotifications.result(hasAlerts = true), infy.publicCopy)
        assertNoSensitiveTerms(infy.publicCopy)

        val tcs = grouped[1]
        assertEquals("TCS", tcs.symbol)
        assertEquals(NotificationSlots.alertId("TCS"), tcs.notificationId)
        assertEquals("Event alert: TCS", tcs.title)
        assertEquals("⚠ TCS: US visa fee hike (IT · Policy)", tcs.previewText)
        assertEquals("⚠ TCS: US visa fee hike (IT · Policy)", tcs.fullText)
        assertNotEquals(infy.notificationId, tcs.notificationId)
        assertNoSensitiveTerms(tcs.publicCopy)
    }

    private fun assertNoSensitiveTerms(copy: PublicNotificationCopy) {
        val combined = "${copy.title} ${copy.text}".lowercase()
        assertFalse(combined.any { it.isDigit() }, "Public notification must not include counts: $combined")
        for (action in Action.entries) {
            assertFalse(action.label.lowercase() in combined, "Must not include verdict ${action.label}: $combined")
        }
        assertFalse("holding" in combined, "Must not mention holdings: $combined")
        assertFalse("advice" in combined, "Must not use 'advice': $combined")
    }
}
