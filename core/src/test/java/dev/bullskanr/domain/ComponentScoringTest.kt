package dev.bullskanr.domain

import java.time.LocalDate
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** Batch 6: ownership year on year, results freshness by due date, open-market insider trades only. */
class ComponentScoringTest {
    private val now =
        LocalDate
            .of(2026, 11, 26)
            .atStartOfDay(Dates.IST)
            .toInstant()
            .toEpochMilli()
    private val day = 86_400_000L

    @Test fun `SCORE-02 promoter change is measured over two years, not against the oldest row ever stored`() {
        val c =
            OwnershipScorer.score(
                listOf(
                    OwnershipPoint(LocalDate.of(2026, 9, 30), 50.0, 0.0),
                    OwnershipPoint(LocalDate.of(2026, 6, 30), 50.5, null),
                    OwnershipPoint(LocalDate.of(2024, 9, 30), 52.0, null),
                    OwnershipPoint(LocalDate.of(2022, 6, 30), 70.0, null),
                ),
            )
        assertTrue(c.reasons.any { "-2.00 pp since 2024-09-30" in it }, c.reasons.toString())
        // A sale more than 27 months back no longer counts at all.
        val old =
            OwnershipScorer.score(
                listOf(OwnershipPoint(LocalDate.of(2026, 9, 30), 50.0, 0.0), OwnershipPoint(LocalDate.of(2023, 12, 31), 60.0, null)),
            )
        assertEquals(0.0, old.score)
        assertEquals("Promoter holding 50.00%", old.reasons.first())
    }

    @Test fun `SCORE-02 only a current pledge counts`() {
        val stale =
            OwnershipScorer.score(
                listOf(
                    OwnershipPoint(LocalDate.of(2026, 9, 30), 50.0, null),
                    OwnershipPoint(LocalDate.of(2025, 12, 31), 50.0, 55.0),
                ),
            )
        assertFalse(stale.reasons.any { "pledge" in it.lowercase() }, stale.reasons.toString())
        val current = OwnershipScorer.score(listOf(OwnershipPoint(LocalDate.of(2026, 9, 30), 50.0, 55.0)))
        assertTrue(current.reasons.any { "High promoter pledge" in it }, current.reasons.toString())
    }

    private fun quarters(end: LocalDate) =
        listOf(
            QuarterFacts(end.minusMonths(3).plusDays(1), end, true, 110.0, 11.0, 1.0),
            QuarterFacts(end.minusYears(1).minusMonths(3).plusDays(1), end.minusYears(1), true, 100.0, 10.0, 1.0),
        )

    @Test fun `SCORE-06 results stay fresh until the next ones are due`() {
        val december = LocalDate.of(2025, 12, 31) // Q3: the next (March) results get 60 days
        val march = LocalDate.of(2026, 3, 31) // Q4: the next (June) results get 45 days
        assertEquals(155L, FundamentalsScorer.freshDays(december))
        assertEquals(141L, FundamentalsScorer.freshDays(march))
        for (end in listOf(december, march)) {
            fun evidence(ageDays: Long) = FundamentalsScorer.score(quarters(end), null, end.plusDays(ageDays)).component.evidence
            assertEquals(1.0, evidence(125), 1e-9, "$end at day 125")
            assertEquals(0.6, evidence(160), 1e-9, "$end at day 160")
        }
    }

    @Test fun `SCORE-08 only open-market trades count`() {
        fun scoreFor(mode: String) =
            InsiderScorer.score(listOf(InsiderTrade(now - 5 * day, "A", "Promoters", mode, "Equity Shares", 3e9, 0.0)), now).score
        assertTrue(scoreFor("Market Purchase") > 0.8)
        // NSE leaves some market trades' mode unspecified; the backtest shows they carry the insider signal.
        assertTrue(scoreFor("Others") > 0.8)
        assertTrue(scoreFor("-") > 0.8)
        assertTrue(
            InsiderScorer.score(listOf(InsiderTrade(now - 5 * day, "A", "Director", "Market Sale", "Equity Shares", 0.0, 3e9)), now).score <
                0,
        )
        listOf(
            "Preferential Offer",
            "Conversion of security",
            "Scheme of Amalgamation/Merger/Demerger/Arrangement",
            "Buy Back",
            "Transmission",
            "Invocation of pledge",
            "Off Market",
            "ESOP",
        ).forEach { assertEquals(0.0, scoreFor(it), it) }
    }
}
