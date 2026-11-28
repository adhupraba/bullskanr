package dev.bullskanr.pipeline

import dev.bullskanr.data.db.PriceHistoryEntity
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.runBlocking
import java.io.IOException
import java.time.DayOfWeek
import java.time.LocalDate
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class MarketDataTest {
    private val sunday = LocalDate.of(2026, 11, 29)

    private fun candidates(
        to: LocalDate,
        daysBack: Long,
    ): List<LocalDate> =
        generateSequence(to) { it.minusDays(1) }
            .takeWhile { !it.isBefore(to.minusDays(daysBack)) }
            .toList()

    @Test
    fun `backfillDays fetches target trading days across weekends and holidays`() =
        runBlocking {
            val holiday = LocalDate.of(2026, 11, 24)
            val holidays = mutableSetOf<String>()
            val fetchedDates = mutableListOf<LocalDate>()

            val count =
                MarketData.backfillDays(
                    candidates = candidates(sunday, 40),
                    today = sunday,
                    targetDays = 15,
                    holidays = holidays,
                    fetch = { d ->
                        when {
                            d.dayOfWeek == DayOfWeek.SATURDAY || d.dayOfWeek == DayOfWeek.SUNDAY -> null
                            d == holiday -> null
                            else -> listOf(PriceHistoryEntity("INFY", d.toString(), 1500.0))
                        }
                    },
                    onSuccess = { d, _ -> fetchedDates += d },
                    onError = { d, e -> error("Unexpected error on $d: $e") },
                )

            assertEquals(15, count)
            assertEquals(15, fetchedDates.size)
            assertFalse(sunday.toString() in holidays, "today must not be cached as a holiday")
            assertTrue(holiday.toString() in holidays)
            assertTrue("2026-11-28" in holidays)
            assertTrue("2026-11-22" in holidays)
        }

    @Test
    fun `backfillDays caps total probes when every date returns 404`() =
        runBlocking {
            var probes = 0
            val holidays = mutableSetOf<String>()

            val count =
                MarketData.backfillDays(
                    candidates = candidates(sunday, 400),
                    today = sunday,
                    targetDays = 10,
                    maxProbes = 14,
                    holidays = holidays,
                    fetch = {
                        probes++
                        null
                    },
                    onSuccess = { _, _: Unit -> },
                    onError = { _, _ -> },
                )

            assertEquals(0, count)
            assertEquals(14, probes)
        }

    @Test
    fun `backfillDays stops after 5 consecutive errors and resets streak on 404 or success`() =
        runBlocking {
            val errors = mutableListOf<LocalDate>()
            val fetched = mutableListOf<LocalDate>()
            val holidays = mutableSetOf<String>()
            val list = candidates(sunday, 20)
            // 0..1 fail, 2 succeeds (resets streak), 3 is 404 (resets streak), 4..8 fail (5 in a row -> stop).
            val count =
                MarketData.backfillDays(
                    candidates = list,
                    today = sunday,
                    targetDays = 15,
                    holidays = holidays,
                    fetch = { d ->
                        when (list.indexOf(d)) {
                            0, 1 -> throw IOException("timeout")
                            2 -> "ok"
                            3 -> null
                            else -> throw IOException("down")
                        }
                    },
                    onSuccess = { d, _ -> fetched += d },
                    onError = { d, _ -> errors += d },
                )

            assertEquals(1, count)
            assertEquals(listOf(list[2]), fetched)
            assertEquals(7, errors.size)
        }

    @Test
    fun `backfillDays rethrows CancellationException`() =
        runBlocking {
            assertFailsWith<CancellationException> {
                MarketData.backfillDays(
                    candidates = listOf(sunday),
                    today = sunday,
                    targetDays = 5,
                    holidays = mutableSetOf(),
                    fetch = { throw CancellationException("cancelled") },
                    onSuccess = { _, _: Unit -> },
                    onError = { _, _ -> error("cancellation must not be swallowed") },
                )
            }
            Unit
        }
}
