package dev.bullskanr.ui.detail

import java.time.LocalDate
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** UI-04: what the position sheet reads and shows. */
class PositionInputTest {
    @Test fun `a stored value is shown exactly, so re-saving doesn't round it`() {
        assertEquals("10.5", PositionInput.prefill(10.5))
        assertEquals("10", PositionInput.prefill(10.0))
        assertEquals("1593.45", PositionInput.prefill(1593.45))
        assertEquals("10000000", PositionInput.prefill(1e7))
    }

    @Test fun `amounts are read with the phone's decimal separator`() {
        assertEquals(1234.5, PositionInput.parseAmount("1,234.50", '.'))
        assertEquals(1234.5, PositionInput.parseAmount("1.234,50", ','))
        assertEquals(1234.5, PositionInput.parseAmount("1234,50", ','))
        assertEquals(1234567.0, PositionInput.parseAmount("12,34,567", '.'))
        // A decimal comma typed on a "." phone is refused, never read as 123450.
        assertNull(PositionInput.parseAmount("1234,50", '.'))
        assertNull(PositionInput.parseAmount("", '.'))
        assertNull(PositionInput.parseAmount("abc", '.'))
    }

    @Test fun `a buy date can't be in the future`() {
        val today = LocalDate.of(2026, 11, 28)
        assertTrue(PositionInput.isFuture("2026-12-01", today))
        assertFalse(PositionInput.isFuture("2026-11-28", today))
        assertFalse(PositionInput.isFuture(null, today))
    }
}
