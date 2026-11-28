package dev.bullskanr.domain

import java.time.LocalTime
import java.time.ZonedDateTime
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class RunScheduleTest {
    private val zone = Dates.IST
    private val schedule = RunSchedule(listOf(LocalTime.of(8, 30), LocalTime.of(19, 0)), weekdaysOnly = false)

    private fun ist(
        year: Int,
        month: Int,
        day: Int,
        hour: Int,
        minute: Int,
    ): ZonedDateTime = ZonedDateTime.of(year, month, day, hour, minute, 0, 0, zone)

    private fun ZonedDateTime.millis(): Long = toInstant().toEpochMilli()

    @Test fun `next picks later slot on the same day`() {
        // 2026-11-26 is a Thursday.
        val now = ist(2026, 11, 26, 10, 0)
        assertEquals(ist(2026, 11, 26, 19, 0), schedule.next(now))
    }

    @Test fun `next advances to next day after last slot`() {
        val now = ist(2026, 11, 26, 19, 0)
        assertEquals(ist(2026, 11, 27, 8, 30), schedule.next(now))
    }

    @Test fun `next skips Saturday and Sunday when weekdaysOnly is true`() {
        val weekdaySchedule = schedule.copy(weekdaysOnly = true)
        // 2026-11-27 is Friday; after 19:00 next must jump to Monday 2026-11-30 08:30.
        val fridayEvening = ist(2026, 11, 27, 19, 30)
        assertEquals(ist(2026, 11, 30, 8, 30), weekdaySchedule.next(fridayEvening))
    }

    @Test fun `next returns null when no times are configured`() {
        val empty = RunSchedule(emptyList(), weekdaysOnly = false)
        assertNull(empty.next(ist(2026, 11, 26, 10, 0)))
    }

    @Test fun `missedToday returns true when today's armed run passed and no run happened since`() {
        val now = ist(2026, 11, 26, 10, 15)
        val armedForMorning = ist(2026, 11, 26, 8, 30).millis()
        val ranYesterday = ist(2026, 11, 25, 19, 0).millis()

        assertTrue(schedule.missedToday(now, armedForMorning, ranYesterday))
        assertTrue(schedule.missedToday(now, armedForMorning, lastRunAtMillis = null))
    }

    @Test fun `missedToday returns false when a run already happened at or after the missed slot`() {
        val now = ist(2026, 11, 26, 10, 15)
        val armedForMorning = ist(2026, 11, 26, 8, 30).millis()

        assertFalse(schedule.missedToday(now, armedForMorning, lastRunAtMillis = ist(2026, 11, 26, 8, 30).millis()))
        assertFalse(schedule.missedToday(now, armedForMorning, lastRunAtMillis = ist(2026, 11, 26, 9, 5).millis()))
    }

    @Test fun `missedToday returns false on weekend when weekdaysOnly is true`() {
        val weekdaySchedule = schedule.copy(weekdaysOnly = true)
        // 2026-11-28 is Saturday, 2026-11-29 is Sunday.
        val saturdayMorning = ist(2026, 11, 28, 10, 0)
        val armedSaturday = ist(2026, 11, 28, 8, 30).millis()
        val fridayRun = ist(2026, 11, 27, 19, 0).millis()

        assertFalse(weekdaySchedule.missedToday(saturdayMorning, armedSaturday, fridayRun))
        assertFalse(weekdaySchedule.missedToday(ist(2026, 11, 29, 10, 0), ist(2026, 11, 29, 8, 30).millis(), fridayRun))
        assertTrue(schedule.missedToday(saturdayMorning, armedSaturday, fridayRun))
    }

    @Test fun `missedToday returns false for yesterday's stale nextRunAt`() {
        val nowBeforeFirstSlot = ist(2026, 11, 26, 7, 0)
        val nowAfterFirstSlot = ist(2026, 11, 26, 10, 0)
        val staleYesterday = ist(2026, 11, 25, 19, 0).millis()
        val olderRun = ist(2026, 11, 25, 8, 30).millis()

        assertFalse(schedule.missedToday(nowBeforeFirstSlot, staleYesterday, olderRun))
        assertFalse(schedule.missedToday(nowAfterFirstSlot, staleYesterday, olderRun))
    }

    @Test fun `missedToday returns false when nextRunAt is in the future`() {
        val now = ist(2026, 11, 26, 10, 15)
        val futureSlot = ist(2026, 11, 26, 19, 0).millis()
        val ranYesterday = ist(2026, 11, 25, 19, 0).millis()

        assertFalse(schedule.missedToday(now, futureSlot, ranYesterday))
        assertFalse(schedule.missedToday(now, futureSlot, lastRunAtMillis = null))
    }

    @Test fun `missedToday returns false past end-of-day cutoff and when fresh install has no nextRunAt`() {
        val lateNight = ist(2026, 11, 26, 23, 35)
        val armedEvening = ist(2026, 11, 26, 19, 0).millis()
        val ranMorning = ist(2026, 11, 26, 8, 30).millis()

        assertFalse(schedule.missedToday(lateNight, armedEvening, ranMorning))
        assertFalse(schedule.missedToday(ist(2026, 11, 26, 10, 15), nextRunAtMillis = 0L, lastRunAtMillis = null))
        assertTrue(
            schedule.missedToday(ist(2026, 11, 26, 10, 15), nextRunAtMillis = 0L, lastRunAtMillis = ist(2026, 11, 25, 19, 0).millis()),
        )
    }
}
