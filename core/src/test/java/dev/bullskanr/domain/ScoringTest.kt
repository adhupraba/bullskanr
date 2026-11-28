package dev.bullskanr.domain

import dev.bullskanr.domain.engine.Horizon
import java.time.LocalDate
import java.time.LocalTime
import java.time.ZoneId
import java.time.ZonedDateTime
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class ScoringTest {
    private val today = LocalDate.of(2026, 11, 26)
    private val now = today.atStartOfDay(Dates.IST).toInstant().toEpochMilli()
    private val day = 86_400_000L

    private fun q(
        end: LocalDate,
        rev: Double,
        profit: Double,
        eps: Double,
    ) = QuarterFacts(end.minusMonths(3).plusDays(1), end, true, rev, profit, eps)

    private val ends =
        listOf(
            LocalDate.of(2026, 9, 30),
            LocalDate.of(2026, 6, 30),
            LocalDate.of(2026, 3, 31),
            LocalDate.of(2025, 12, 31),
            LocalDate.of(2025, 9, 30),
        )

    @Test fun `growing company scores positive with YoY reasons and PE`() {
        val qs =
            listOf(
                q(ends[0], 120.0, 18.0, 5.0),
                q(ends[1], 115.0, 16.0, 4.5),
                q(ends[2], 110.0, 15.0, 4.2),
                q(ends[3], 105.0, 13.0, 4.0),
                q(ends[4], 100.0, 12.0, 3.8),
            )
        val r = FundamentalsScorer.score(qs, price = 177.0, today = today)
        assertEquals(0.20, r.revYoY!!, 1e-9)
        assertEquals(0.50, r.profitYoY!!, 1e-9)
        assertEquals(300.0, r.marginBpsYoY!!, 1e-6) // 15% vs 12%
        assertEquals(17.7, r.ttmEps!!, 1e-9)
        assertEquals(10.0, r.pe!!, 1e-9)
        assertTrue(r.component.score > 0.9)
        assertTrue(
            r.component.reasons
                .first()
                .startsWith("Q2 FY27: revenue"),
        )
    }

    @Test fun `loss making shrinking company scores negative`() {
        val qs = listOf(q(ends[0], 80.0, -10.0, -1.0), q(ends[4], 100.0, 10.0, 1.0))
        val r = FundamentalsScorer.score(qs, price = 50.0, today = today)
        assertTrue(r.component.score < -0.8)
        assertNull(r.pe)
        assertTrue(r.component.reasons.any { "Loss-making" in it })
    }

    @Test fun `no financials gives zero evidence`() {
        assertEquals(0.0, FundamentalsScorer.score(emptyList(), null, today).component.evidence)
    }

    @Test fun `news decays and weights by materiality and credibility`() {
        val fresh = TaggedNews(now - 1 * day, 0.9, 0.9, 0.95, "Big order", "ET")
        val rumor = TaggedNews(now - 1 * day, -1.0, 0.9, 0.1, "Rumor dump", "Telegram")
        val old = TaggedNews(now - 25 * day, -1.0, 0.9, 0.95, "Old bad news", "Mint")
        val c = NewsScorer.score(listOf(fresh, rumor, old), now)
        assertTrue(c.score > 0.3, "score=${c.score}")
        assertTrue(c.reasons.first().contains("Big order"))
    }

    @Test fun `insider open market promoter buying is positive, ESOP ignored`() {
        val trades =
            listOf(
                InsiderTrade(now - 10 * day, "A Promoter", "Promoters", "Market Purchase", "Equity Shares", 5e8, 0.0),
                InsiderTrade(now - 10 * day, "B Employee", "Director", "ESOP", "Equity Shares", 0.0, 9e9),
            )
        val c = InsiderScorer.score(trades, now)
        assertTrue(c.score > 0.8, "score=${c.score}")
        assertTrue(c.reasons.any { "Largest promoter buy" in it })
    }

    @Test fun `high pledge and falling promoter holding is negative`() {
        val c =
            OwnershipScorer.score(
                listOf(
                    OwnershipPoint(LocalDate.of(2026, 9, 30), 48.0, 55.0),
                    OwnershipPoint(LocalDate.of(2026, 3, 31), 51.0, null),
                ),
            )
        assertTrue(c.score <= -1.0 + 1e-9, "score=${c.score}")
    }

    private val config = TestConfig.load()

    private fun outlook(
        score: Double,
        conf: Double = 0.8,
    ) = StockOutlook(score, conf, outlookOf(score))

    @Test fun `decisions for watchlist vs holdings`() {
        fun d(
            score: Double,
            h: Holding? = null,
            w: Double? = null,
            conf: Double = 0.8,
        ) = DecisionEngine.decide(DecisionInput(outlook(score, conf), h, 110.0, w, today), config).action
        val h = Holding(10.0, 100.0, LocalDate.of(2026, 1, 1))
        assertEquals(Action.BUY, d(0.5))
        assertEquals(Action.WATCH, d(0.5, conf = 0.2))
        assertEquals(Action.AVOID, d(-0.3))
        assertEquals(Action.ADD, d(0.5, h, 0.05))
        assertEquals(Action.HOLD, d(0.5, h, 0.20)) // over cap
        assertEquals(Action.HOLD, d(0.1, h, 0.30)) // big position, positive outlook: a note, not a trim
        assertEquals(Action.TRIM, d(-0.1, h, 0.30)) // big position, weakening outlook
        assertEquals(Action.TRIM, d(-0.3, h))
        assertEquals(Action.SELL, d(-0.6, h))
    }

    @Test fun `risk-off market raises the bar for buying`() {
        val calm = DecisionEngine.decide(DecisionInput(outlook(0.38), null, 100.0, null, today, regime = 0.0), config)
        val fear = DecisionEngine.decide(DecisionInput(outlook(0.38), null, 100.0, null, today, regime = -1.0), config)
        assertEquals(Action.BUY, calm.action)
        assertEquals(Action.WATCH, fear.action)
        assertTrue(fear.notes.any { "risk-off" in it })
    }

    @Test fun `long-term holder does not sell into a drop that is already priced in`() {
        val h = Holding(10.0, 100.0, null)
        val r = Reaction(move = -0.12, sigmaMove = 0.04, eventTitle = "US raises visa fees", direction = -1)
        val long = DecisionEngine.decide(DecisionInput(outlook(-0.6), h, 88.0, null, today, reaction = r), config)
        val swing = DecisionEngine.decide(DecisionInput(outlook(-0.6), h, 88.0, null, today, Horizon.SWING, reaction = r), config)
        assertEquals(Action.TRIM, long.action)
        assertEquals(Action.SELL, swing.action)
        assertTrue(long.notes.any { "priced in" in it })
    }

    @Test fun `tax note flags upcoming LTCG`() {
        val note = DecisionEngine.taxNote(Holding(1.0, 100.0, LocalDate.of(2025, 12, 20)), 0.2, today)
        assertTrue(note!!.contains("long-term in 25 days"), note)
    }

    @Test fun `company matcher uses short name with word boundaries`() {
        val m = CompanyMatcher("INFY", "Infosys Limited")
        assertTrue(m.matches("Infosys Q2 results beat estimates"))
        assertFalse(m.matches("InfosysBPM unit"))
        assertEquals("Coal India", CompanyMatcher.shortName("Coal India Limited"))
        assertEquals("Indian Oil", CompanyMatcher.shortName("Indian Oil Corporation Limited"))
        assertEquals("Foo Bar", CompanyMatcher.shortName("Foo Bar (India) Pvt. Ltd."))
        assertTrue(CompanyMatcher("HDFCBANK", "HDFC Bank Limited").matches("HDFCBANK shares rise"))
        val ril = CompanyMatcher("RELIANCE", "Reliance Industries Limited")
        assertFalse(ril.matches("Can India reduce its reliance on Chinese machinery?"))
        assertTrue(ril.matches("Reliance Industries Q2 profit jumps"))
        assertTrue(ril.matches("RELIANCE, INFY lead Nifty gains"))
        assertTrue(CompanyMatcher("RELIANCE", "Reliance Industries Limited", listOf("RIL")).matches("RIL shares rally"))
    }

    @Test fun `schedule picks next time and skips weekends`() {
        val tz = ZoneId.of("Asia/Kolkata")
        val s = RunSchedule(listOf(LocalTime.of(19, 0), LocalTime.of(8, 30)), weekdaysOnly = true)
        val fri = ZonedDateTime.of(2026, 11, 27, 20, 0, 0, 0, tz) // Friday after last slot
        assertEquals(ZonedDateTime.of(2026, 11, 30, 8, 30, 0, 0, tz), s.next(fri)) // Monday
        val thuMorning = ZonedDateTime.of(2026, 11, 26, 9, 0, 0, 0, tz)
        assertEquals(ZonedDateTime.of(2026, 11, 26, 19, 0, 0, 0, tz), s.next(thuMorning))
        assertNull(RunSchedule(emptyList(), false).next(fri))
        assertEquals(listOf(LocalTime.of(8, 30), LocalTime.of(19, 0)), RunSchedule.decode("19:00, 08:30,bad,25:00"))
    }

    @Test fun `dates parse NSE formats`() {
        assertNotNull(Dates.parseDateTime("25-Nov-2026 15:00:58"))
        assertNotNull(Dates.parseDateTime("06-Apr-2026 16:07"))
        assertEquals(LocalDate.of(2026, 9, 30), Dates.parseDate("30-SEP-2026"))
        assertEquals("Q3 FY25", Dates.fiscalQuarter(LocalDate.of(2024, 12, 31)))
        assertEquals("Q4 FY26", Dates.fiscalQuarter(LocalDate.of(2026, 3, 31)))
        assertNotNull(Dates.parseRss("Wed, 25 Nov 2026 09:30:00 GMT"))
        assertNotNull(Dates.parseRss("Wed, 25 Nov 2026 09:30:00 +0530"))
    }

    @Test fun `routine announcements are filtered, results are not`() {
        assertTrue(AnnouncementRules.isRoutine("Trading Window", "Closure of trading window"))
        assertFalse(AnnouncementRules.isRoutine("Outcome of Board Meeting", "Financial Results for the quarter"))
    }
}
