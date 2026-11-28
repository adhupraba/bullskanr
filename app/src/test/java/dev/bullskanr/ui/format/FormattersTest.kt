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

    @Test fun `UI-05 amounts use Indian grouping, and lakh or crore is chosen after rounding`() {
        assertEquals("₹12,34,567.00", formatRupees(1234567.0))
        assertEquals("₹1,593.40", formatRupees(1593.4))
        assertEquals("₹12,34,567", formatWholeRupees(1234567.4))
        assertEquals("−₹12,34,567", formatWholeRupees(-1234567.0))
        assertEquals("₹1.0 cr", formatInr(9_996_000.0))
        assertEquals("₹38.0 lakh", formatInr(3_800_000.0))
        assertEquals("₹1.0 lakh", formatInr(99_999.6))
        assertEquals("₹45,200", formatInr(45_200.0))
        assertEquals("₹1,234 cr", formatInr(12_340_000_000.0))
        assertEquals("−₹1.2 cr", formatInr(-12_000_000.0))
        assertEquals("1,25,000", formatQty(125_000.0))
        assertEquals("10.5", formatQty(10.5))
    }

    @Test fun `UI-06 a price from an earlier day says which day`() {
        val today = java.time.LocalDate.of(2026, 11, 30)
        assertEquals("today", formatDayLabel("2026-11-30", today))
        assertEquals("on 27 Nov", formatDayLabel("2026-11-27", today))
    }
}
