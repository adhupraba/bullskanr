package dev.bullskanr.domain

import java.time.ZoneOffset
import java.time.ZonedDateTime
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotEquals
import kotlin.test.assertNull

class DatesTest {
    private val expectedNov28MorningIst =
        ZonedDateTime.of(2026, 11, 28, 9, 0, 0, 0, Dates.IST).toInstant().toEpochMilli()

    private val expectedNov28EarlyIst =
        ZonedDateTime.of(2026, 11, 28, 3, 30, 0, 0, Dates.IST).toInstant().toEpochMilli()

    @Test fun `parseRss handles IST timezone name and wrong weekday`() {
        // 28 Nov 2026 is a Saturday, not Friday.
        assertEquals(expectedNov28MorningIst, Dates.parseRss("Fri, 28 Nov 2026 09:00:00 IST"))
    }

    @Test fun `parseRss ignores wrong weekday with numeric offset`() {
        assertEquals(expectedNov28MorningIst, Dates.parseRss("Mon, 28 Nov 2026 09:00:00 +0530"))
    }

    @Test fun `parseRss honors numeric offset and GMT`() {
        val gmtMorning = ZonedDateTime.of(2026, 11, 28, 9, 0, 0, 0, ZoneOffset.UTC).toInstant().toEpochMilli()
        assertEquals(expectedNov28MorningIst, Dates.parseRss("Sat, 28 Nov 2026 09:00:00 +0530"))
        assertEquals(gmtMorning, Dates.parseRss("Sat, 28 Nov 2026 09:00:00 GMT"))
    }

    @Test fun `parseRss handles Marketaux ISO UTC timestamp`() {
        // 03:30:00Z == 09:00:00 IST
        assertEquals(expectedNov28MorningIst, Dates.parseRss("2026-11-28T03:30:00.000000Z"))
    }

    @Test fun `parseRss handles single-digit day, missing seconds, and named zones`() {
        val nov8MorningIst = ZonedDateTime.of(2026, 11, 8, 9, 0, 0, 0, Dates.IST).toInstant().toEpochMilli()
        assertEquals(nov8MorningIst, Dates.parseRss("Fri, 8 Nov 2026 09:00 IST"))

        val estInstant = ZonedDateTime.of(2026, 11, 28, 9, 0, 0, 0, ZoneOffset.ofHours(-5)).toInstant().toEpochMilli()
        assertEquals(estInstant, Dates.parseRss("28 Nov 2026 09:00:00 EST"))

        val sgtInstant = ZonedDateTime.of(2026, 11, 28, 9, 0, 0, 0, ZoneOffset.ofHours(8)).toInstant().toEpochMilli()
        assertEquals(sgtInstant, Dates.parseRss("Sat, 28 Nov 2026 09:00:00 SGT"))
    }

    @Test fun `parseUtcDateTime parses NewsData naive UTC timestamp as UTC rather than IST`() {
        val parsed = Dates.parseUtcDateTime("2026-11-28 03:30:00")
        assertEquals(expectedNov28MorningIst, parsed)
        assertNotEquals(expectedNov28EarlyIst, parsed)
    }

    @Test fun `parseUtcDateTime supports ISO local, dd-MMM-yyyy, date-only, and explicit offsets`() {
        assertEquals(expectedNov28MorningIst, Dates.parseUtcDateTime("2026-11-28T03:30:00"))
        assertEquals(expectedNov28MorningIst, Dates.parseUtcDateTime("28-Nov-2026 03:30:00"))
        assertEquals(expectedNov28MorningIst, Dates.parseUtcDateTime("2026-11-28T09:00:00+05:30"))

        val midnightUtc = ZonedDateTime.of(2026, 11, 28, 0, 0, 0, 0, ZoneOffset.UTC).toInstant().toEpochMilli()
        assertEquals(midnightUtc, Dates.parseUtcDateTime("2026-11-28"))
    }

    @Test fun `unparseable and blank dates return null`() {
        assertNull(Dates.parseRss("not-a-date"))
        assertNull(Dates.parseRss("soon"))
        assertNull(Dates.parseRss("28 Nov 2026 09:00:00"))
        assertNull(Dates.parseRss(""))
        assertNull(Dates.parseRss(null))

        assertNull(Dates.parseUtcDateTime("not-a-date"))
        assertNull(Dates.parseUtcDateTime("-"))
        assertNull(Dates.parseUtcDateTime(null))
    }
}
