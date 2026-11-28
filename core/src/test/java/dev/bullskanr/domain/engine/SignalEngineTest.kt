package dev.bullskanr.domain.engine

import dev.bullskanr.domain.Action
import dev.bullskanr.domain.DecisionEngine
import dev.bullskanr.domain.DecisionInput
import dev.bullskanr.domain.Holding
import dev.bullskanr.domain.InsiderTrade
import dev.bullskanr.domain.OwnershipPoint
import dev.bullskanr.domain.QuarterFacts
import dev.bullskanr.domain.Reaction
import dev.bullskanr.domain.TaggedNews
import dev.bullskanr.domain.TestConfig
import dev.bullskanr.domain.macro.MacroFactor
import dev.bullskanr.domain.macro.MacroShock
import dev.bullskanr.domain.macro.Persistence
import dev.bullskanr.domain.macro.RegimeInputs
import java.io.File
import java.time.LocalDate
import java.time.ZoneId
import kotlin.math.sin
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.test.fail

/**
 * Pins the full scoring path. Any change that alters a signal must be intentional:
 * regenerate with `./gradlew :core:test -Dsnapshots.update=true` and review the diff.
 */
class SignalEngineTest {
    private val config = TestConfig.load()
    private val today = LocalDate.of(2026, 11, 26)
    private val now =
        today
            .atTime(9, 0)
            .atZone(ZoneId.of("Asia/Kolkata"))
            .toInstant()
            .toEpochMilli()
    private val day = 86_400_000L

    private fun q(
        end: String,
        rev: Double,
        pat: Double,
        eps: Double,
    ) = LocalDate.parse(end).let { QuarterFacts(it.minusMonths(3).plusDays(1), it, true, rev * 1e7, pat * 1e7, eps) }

    // Real reported figures (₹ cr) from NSE XBRL for INFY / RELIANCE / HDFCBANK, Q1 FY26 – Q2 FY27.
    private val infyQ =
        listOf(
            q("2026-09-30", 49244.0, 7838.0, 19.32),
            q("2026-06-30", 48211.0, 7775.0, 19.19),
            q("2026-03-31", 46402.0, 8509.0, 21.01),
            q("2025-12-31", 45479.0, 6666.0, 16.17),
            q("2025-09-30", 44490.0, 7375.0, 17.76),
        )
    private val relQ =
        listOf(
            q("2026-09-30", 332861.0, 29550.0, 18.88),
            q("2026-06-30", 311850.0, 23196.0, 15.48),
            q("2026-03-31", 298621.0, 20589.0, 12.54),
            q("2025-12-31", 269496.0, 22290.0, 13.78),
            q("2025-09-30", 258898.0, 22092.0, 13.42),
        )
    private val hdfcQ =
        listOf(
            q("2026-09-30", 95131.63, 20700.03, 13.43),
            q("2026-06-30", 90575.33, 20382.69, 12.5),
            q("2026-03-31", 87182.5, 20350.76, 13.22),
            q("2025-12-31", 87066.94, 20691.04, 12.88),
            q("2025-09-30", 86993.84, 19610.67, 12.78),
        )

    private fun prices(
        base: Double,
        drift: Double,
        lastMove: Double = 0.0,
    ): List<PricePoint> {
        val pts =
            (0 until 70).map { i ->
                val d = today.minusDays(70L - i)
                PricePoint(d, base * (1 + drift * i / 70.0 + 0.01 * sin(i * 1.7)))
            }
        return if (lastMove == 0.0) pts else pts.dropLast(1) + PricePoint(today.minusDays(1), pts[pts.size - 2].close * (1 + lastMove))
    }

    private fun story(
        hAgo: Long,
        title: String,
        sent: Double,
        mat: Double,
        cred: Double = 0.8,
        cov: Int = 1,
        tagged: Boolean = true,
    ) = StoryInput(
        now - hAgo * 3_600_000L,
        title,
        "Reuters",
        cov,
        tagged,
        if (tagged) sent else null,
        if (tagged) mat else null,
        if (tagged) cred else null,
    )

    private val market =
        MarketSnapshot(
            macroShocks =
                listOf(
                    MacroShock(
                        now - 20 * 3_600_000L,
                        MacroFactor.US_VISA_RESTRICTION,
                        1.0,
                        0.7,
                        0.9,
                        0.9,
                        Persistence.LASTING,
                        emptyList(),
                        "US doubles H-1B fee",
                        "Reuters",
                    ),
                    MacroShock(
                        now - 30 * 3_600_000L,
                        MacroFactor.CRUDE_OIL,
                        1.0,
                        0.6,
                        0.9,
                        1.0,
                        Persistence.TRANSIENT,
                        emptyList(),
                        "Brent jumps 7% on Gulf strikes",
                        "Mint",
                    ),
                ),
            regime = RegimeInputs(vix = 17.7, vixChange5d = 0.05, nifty20dReturn = 0.019, niftyDrawdown = 0.03, fiiNet5dCrore = 4479.0),
            portfolioValue = 10 * 1130.0 + 20 * 1373.9,
        )

    private fun stocks() =
        listOf(
            StockSnapshot(
                "INFY",
                "IT",
                Horizon.LONG,
                Holding(10.0, 1300.0, LocalDate.of(2025, 12, 20)),
                1130.0,
                prices(1180.0, -0.04, -0.035),
                infyQ,
                listOf(
                    story(30, "Infosys first to reach CMMI AI Level 5", 0.6, 0.4, cov = 8),
                    story(50, "Infosys H-1B approvals jump", 0.2, 0.3),
                    story(5, "Infosys wins $1.2 bn deal", 0.0, 0.0, tagged = false),
                ),
                listOf(InsiderTrade(now - 40 * day, "A", "Director", "Market Sale", "Equity Shares", 0.0, 1.6e8)),
                listOf(OwnershipPoint(LocalDate.of(2026, 9, 30), 13.9, 0.0), OwnershipPoint(LocalDate.of(2025, 12, 31), 14.52, null)),
            ),
            StockSnapshot(
                "RELIANCE",
                "REFINING_OMC",
                Horizon.LONG,
                Holding(20.0, 1250.0, LocalDate.of(2024, 5, 2)),
                1373.9,
                prices(1320.0, 0.03),
                relQ,
                listOf(story(26, "Reliance retail arm posts record festive sales", 0.6, 0.5, 0.8, 3)),
                emptyList(),
                listOf(OwnershipPoint(LocalDate.of(2026, 9, 30), 50.44, 0.0), OwnershipPoint(LocalDate.of(2024, 12, 31), 50.13, null)),
            ),
            StockSnapshot(
                "HDFCBANK",
                "BANK",
                Horizon.SWING,
                null,
                846.2,
                prices(800.0, 0.05),
                hdfcQ,
                listOf(story(12, "Banking index zooms 18% in a month", 0.5, 0.4)),
                emptyList(),
                listOf(OwnershipPoint(LocalDate.of(2026, 9, 30), 0.0, 0.0)),
            ),
        )

    private fun render(r: SignalResult): String =
        buildString {
            append(
                "${r.symbol} ${r.decision.action} ${r.outlook.outlook} score=%.4f conf=%.4f cov=%.3f".format(
                    r.outlook.score,
                    r.outlook.confidence,
                    r.newsCoverage,
                ),
            )
            append(" cfg=${r.configVersion}\n")
            r.components.forEach { (k, c) ->
                append("  $k %.4f ev=%.3f | ".format(c.score, c.evidence)).append(c.reasons.joinToString(" | ")).append('\n')
            }
            r.decision.notes.forEach { append("  note: $it\n") }
            r.reaction?.let {
                append(
                    "  reaction: move=%.4f sigma=%.4f '".format(it.move, it.sigmaMove),
                ).append(it.eventTitle).append("'\n")
            }
        }

    private fun runAll() = stocks().joinToString("") { render(SignalEngine.compute(it, market, config, today, now)) }

    @Test fun `deterministic`() = assertEquals(runAll(), runAll())

    @Test fun `contributions add up to the score`() {
        stocks().forEach { st ->
            val r = SignalEngine.compute(st, market, config, today, now)
            assertEquals(r.outlook.score, r.contributions.values.sum(), 1e-9)
        }
    }

    @Test fun `snapshot`() {
        val actual = runAll()
        val f = File("src/test/resources/snapshots/signal_engine.txt")
        if (System.getProperty("snapshots.update") == "true" || !f.exists()) {
            f.parentFile.mkdirs()
            f.writeText(actual)
            if (System.getProperty("snapshots.update") != "true") fail("Snapshot created at ${f.path}; review it and re-run")
            return
        }
        assertEquals(f.readText(), actual, "Signal output changed. If intended, re-run with -Dsnapshots.update=true and review the diff.")
    }

    @Test fun `SCORE-01 market-wide data alone never makes a swing holding a Sell`() {
        val selloff =
            MarketSnapshot(
                macroShocks =
                    listOf(
                        MacroShock(
                            now - 3_600_000L,
                            MacroFactor.GLOBAL_RISK_OFF,
                            1.0,
                            0.9,
                            0.9,
                            1.0,
                            Persistence.LASTING,
                            emptyList(),
                            "Global sell-off",
                            "Reuters",
                        ),
                    ),
                regime =
                    RegimeInputs(
                        vix = 26.0,
                        vixChange5d = 0.3,
                        nifty20dReturn = -0.08,
                        niftyDrawdown = 0.12,
                        fiiNet5dCrore = -18_000.0,
                    ),
                portfolioValue = 100_000.0,
            )
        val bare =
            StockSnapshot(
                "XYZ",
                "BANK",
                Horizon.SWING,
                Holding(10.0, 1000.0, null),
                900.0,
                prices(900.0, 0.0),
                emptyList(),
                emptyList(),
                emptyList(),
                emptyList(),
            )
        val r = SignalEngine.compute(bare, selloff, config, today, now)
        assertTrue(r.outlook.score < config.swing.thresholds.sell, "the market alone does point down: ${r.outlook.score}")
        assertEquals(0.0, r.outlook.confidence)
        assertEquals(Action.HOLD, r.decision.action)
    }

    @Test fun `SCORE-04 news after the close is measured from that day's close`() {
        val newsDay = today.minusDays(2)
        // Flat, then the price jumps on the news day itself, before the news came out after the close.
        val history =
            (0 until 70).map { i ->
                val d = newsDay.plusDays(1).minusDays(69L - i)
                PricePoint(d, if (d.isBefore(newsDay)) 100.0 else 108.0)
            }
        val snap = StockSnapshot("XYZ", "IT", Horizon.LONG, null, 108.0, history, emptyList(), emptyList(), emptyList(), emptyList())
        val quiet = MarketSnapshot(emptyList(), RegimeInputs(), 0.0)

        fun reactionAt(hour: Int): Reaction? {
            val at =
                newsDay
                    .atTime(hour, 0)
                    .atZone(ZoneId.of("Asia/Kolkata"))
                    .toInstant()
                    .toEpochMilli()
            return SignalEngine.reactionCheck(snap, quiet, config, listOf(TaggedNews(at, 1.0, 0.9, 0.9, "Q2 beat", "Reuters")), now)
        }
        assertNotNull(reactionAt(10), "during the session, the day's jump is the reaction")
        assertNull(reactionAt(16), "after the close, the jump came before the news")
    }

    @Test fun `a story that doesn't count yet moves neither the score nor news coverage`() {
        val s = stocks()[0]
        val lone = story(3, "Infosys faces SEBI ban, says unknown site", -1.0, 1.0, cred = 0.6).copy(counts = false)
        val a = SignalEngine.compute(s, market, config, today, now)
        val b = SignalEngine.compute(s.copy(stories = s.stories + lone), market, config, today, now)
        assertEquals(a.outlook.score, b.outlook.score, 1e-12)
        assertEquals(a.newsCoverage, b.newsCoverage, 1e-12)
        // Once a second outlet carries it, it counts.
        val c = SignalEngine.compute(s.copy(stories = s.stories + lone.copy(counts = true, coverage = 2)), market, config, today, now)
        assertTrue(c.outlook.score < a.outlook.score)
    }

    @Test fun `unread news lowers confidence, never the score`() {
        val s = stocks()[0]
        val allRead = s.copy(stories = s.stories.filter { it.tagged })
        val a = SignalEngine.compute(allRead, market, config, today, now)
        val b = SignalEngine.compute(s, market, config, today, now)
        assertEquals(a.outlook.score, b.outlook.score, 1e-12)
        assertTrue(b.outlook.confidence < a.outlook.confidence)
        assertEquals(2.0 / 3, b.newsCoverage, 1e-9)
    }

    @Test fun `stories the model gave up on count as unread for confidence, not as read`() {
        val s = stocks()[0]
        val read = s.copy(stories = s.stories.filter { it.tagged })
        val gaveUp = read.copy(stories = read.stories.mapIndexed { i, st -> if (i == 0) st.copy(read = false) else st })
        val a = SignalEngine.compute(read, market, config, today, now)
        val b = SignalEngine.compute(gaveUp, market, config, today, now)
        assertEquals(1.0, a.newsCoverage, 1e-9)
        assertEquals(0.5, b.newsCoverage, 1e-9)
        assertEquals(a.outlook.score, b.outlook.score, 1e-12)
        assertTrue(b.outlook.confidence < a.outlook.confidence)
    }

    @Test fun `the previous verdict reaches the decision`() {
        val hdfc = stocks()[2].copy(previousAction = Action.BUY) // not held
        val r = SignalEngine.compute(hdfc, market, config, today, now)
        val expected =
            DecisionEngine.decide(
                DecisionInput(
                    r.outlook,
                    null,
                    hdfc.price,
                    null,
                    today,
                    hdfc.horizon,
                    r.components.getValue("regime").score,
                    r.reaction,
                    previousAction = Action.BUY,
                ),
                config,
            )
        assertEquals(expected, r.decision)
    }

    @Test fun `oil shock flows into refiners via macro, visa shock into IT`() {
        val r = stocks().map { SignalEngine.compute(it, market, config, today, now) }.associateBy { it.symbol }
        assertTrue(
            r
                .getValue("INFY")
                .components
                .getValue("macro")
                .score < -0.2,
        )
        assertTrue(
            r
                .getValue("RELIANCE")
                .components
                .getValue("macro")
                .score < 0,
        )
        assertTrue(
            r
                .getValue("INFY")
                .components
                .getValue("macro")
                .reasons
                .first()
                .contains("visa"),
        )
    }

    @Test fun `price already reacted to the shock is detected`() {
        val r = SignalEngine.compute(stocks()[0], market, config, today, now)
        val reaction = assertNotNull(r.reaction)
        assertTrue(reaction.move < 0)
    }

    @Test fun `no data gives a cautious watch`() {
        val empty = StockSnapshot("X", "OTHER", Horizon.LONG, null, null, emptyList(), emptyList(), emptyList(), emptyList(), emptyList())
        val r = SignalEngine.compute(empty, MarketSnapshot(emptyList(), RegimeInputs(), 0.0), config, today, now)
        assertEquals(Action.WATCH, r.decision.action)
        assertEquals(0.0, r.outlook.confidence)
    }
}
