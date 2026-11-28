package dev.bullskanr.domain

import kotlin.test.Test
import kotlin.test.assertEquals

/** UI-05: Indian digit grouping. */
class IndianNumbersTest {
    @Test fun `groups the last three digits, then pairs`() {
        assertEquals("0", IndianNumbers.group(0))
        assertEquals("999", IndianNumbers.group(999))
        assertEquals("1,000", IndianNumbers.group(1000))
        assertEquals("12,34,567", IndianNumbers.group(1234567))
        assertEquals("1,23,45,67,890", IndianNumbers.group(1234567890))
        assertEquals("−1,234", IndianNumbers.group(-1234))
        assertEquals("3,32,861", IndianNumbers.format(332_861.4))
        assertEquals("12,34,567.89", IndianNumbers.format(1234567.891, 2))
        assertEquals("0", IndianNumbers.format(-0.2))
    }
}
