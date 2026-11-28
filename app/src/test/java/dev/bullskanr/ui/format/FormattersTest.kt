package dev.bullskanr.ui.format

import dev.bullskanr.domain.Dates
import java.time.LocalDateTime
import java.time.format.DateTimeParseException
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith

class FormattersTest {
    @Test fun `formatIsoDate formats ISO dates without leading zero on day`() {
        assertEquals("5 Nov 2026", formatIsoDate("2026-11-05"))
        assertEquals("27 Jan 2026", formatIsoDate("2026-01-27"))
        assertEquals("31 Dec 2025", formatIsoDate("2025-12-31"))
        assertFailsWith<DateTimeParseException> { formatIsoDate("2026/11/05") }
    }

    @Test fun `formatAgo covers sub-minute, minutes, hours, days, and IST dates`() {
        val now =
            LocalDateTime
                .of(2026, 11, 27, 12, 0)
                .atZone(Dates.IST)
                .toInstant()
                .toEpochMilli()
        val minute = 60_000L
        val hour = 60 * minute
        val day = 24 * hour

        assertEquals("just now", formatAgo(now - 30_000L, now))
        assertEquals("just now", formatAgo(now, now))
        assertEquals("1m ago", formatAgo(now - minute, now))
        assertEquals("45m ago", formatAgo(now - 45 * minute, now))
        assertEquals("3h ago", formatAgo(now - 3 * hour, now))
        assertEquals("2d ago", formatAgo(now - 2 * day, now))
        assertEquals("6d ago", formatAgo(now - 6 * day, now))
        assertEquals("20 Nov", formatAgo(now - 7 * day, now))
        assertEquals("17 Nov", formatAgo(now - 10 * day, now))
    }
}
