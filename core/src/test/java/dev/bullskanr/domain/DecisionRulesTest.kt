package dev.bullskanr.domain

import java.time.LocalDate
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** Decision rules beyond the plain thresholds: position size, confidence gates and hysteresis. */
class DecisionRulesTest {
    private val config = TestConfig.load()
    private val today = LocalDate.of(2026, 11, 26)
    private val held = Holding(10.0, 100.0, LocalDate.of(2024, 1, 1))
    private val t = config.long.thresholds
    private val band = config.hysteresis

    private fun decide(
        score: Double,
        conf: Double = 0.8,
        holding: Holding? = null,
        weight: Double? = null,
        previous: Action? = null,
        reaction: Reaction? = null,
    ) = DecisionEngine.decide(
        DecisionInput(
            StockOutlook(score, conf, outlookOf(score)),
            holding,
            110.0,
            weight,
            today,
            reaction = reaction,
            previousAction = previous,
        ),
        config,
    )

    @Test fun `a large position with a positive outlook is held with a size note, not trimmed`() {
        val d = decide(0.31, holding = held, weight = 0.42)
        assertEquals(Action.HOLD, d.action)
        assertTrue(d.notes.any { "42%" in it }, d.notes.toString())
    }

    @Test fun `a large position with a negative-leaning outlook is trimmed`() {
        val d = decide(-0.1, holding = held, weight = 0.30)
        assertEquals(Action.TRIM, d.action)
        assertTrue(d.notes.any { "30%" in it }, d.notes.toString())
    }

    @Test fun `a position over the cap is not added to`() {
        val d = decide(0.5, holding = held, weight = 0.20)
        assertEquals(Action.HOLD, d.action)
        assertTrue(d.notes.any { "not adding" in it }, d.notes.toString())
    }

    @Test fun `weak negative evidence does not trigger trim or avoid`() {
        val holding = decide(-0.3, conf = 0.2, holding = held)
        assertEquals(Action.HOLD, holding.action)
        assertTrue(holding.notes.any { "too little data" in it }, holding.notes.toString())
        assertEquals(Action.WATCH, decide(-0.3, conf = 0.2).action)
        // With enough data the same score does act.
        assertEquals(Action.TRIM, decide(-0.3, holding = held).action)
        assertEquals(Action.AVOID, decide(-0.3).action)
    }

    @Test fun `a verdict holds until the score clears its cut-off by the hysteresis band`() {
        assertTrue(band > 0)
        assertEquals(Action.BUY, decide(t.buy - band / 2, previous = Action.BUY).action)
        assertEquals(Action.WATCH, decide(t.buy - band / 2, previous = Action.WATCH).action)
        assertEquals(Action.WATCH, decide(t.buy - band * 1.5, previous = Action.BUY).action)
        assertEquals(Action.AVOID, decide(t.trim + band / 2, previous = Action.AVOID).action)
        assertEquals(Action.WATCH, decide(t.trim + band / 2, previous = Action.WATCH).action)
        assertEquals(Action.TRIM, decide(t.trim + band / 2, holding = held, previous = Action.TRIM).action)
        assertEquals(Action.HOLD, decide(t.trim + band / 2, holding = held, previous = Action.HOLD).action)
        assertEquals(Action.SELL, decide(t.sell + band / 2, holding = held, previous = Action.SELL).action)
        assertEquals(Action.TRIM, decide(t.sell + band / 2, holding = held, previous = Action.TRIM).action)
        assertEquals(Action.ADD, decide(t.buy - band / 2, holding = held, weight = 0.05, previous = Action.ADD).action)
    }

    @Test fun `hysteresis does not carry over between buying and holding`() {
        // A Buy from before the user entered the holding says nothing about adding more.
        assertEquals(Action.HOLD, decide(t.buy - band / 2, holding = held, weight = 0.05, previous = Action.BUY).action)
        assertEquals(Action.WATCH, decide(t.buy - band / 2, previous = Action.ADD).action)
    }

    @Test fun `hysteresis never bypasses the confidence gate`() {
        assertEquals(Action.WATCH, decide(t.buy + 0.1, conf = 0.2, previous = Action.BUY).action)
        assertEquals(Action.HOLD, decide(t.sell - 0.1, conf = 0.2, holding = held, previous = Action.SELL).action)
    }

    @Test fun `risk-off note only when the risk-off bar is what stops a buy`() {
        fun notes(
            score: Double,
            previous: Action? = null,
        ) = DecisionEngine
            .decide(
                DecisionInput(
                    StockOutlook(score, 0.8, outlookOf(score)),
                    null,
                    110.0,
                    null,
                    today,
                    regime = -1.0,
                    previousAction = previous,
                ),
                config,
            ).let { it.action to it.notes.any { n -> "risk-off" in n } }
        val bar = t.buy + config.riskOffBuyPenalty
        assertEquals(Action.WATCH to true, notes(t.buy + 0.01))
        assertEquals(Action.BUY to false, notes(bar - band / 2, previous = Action.BUY))
    }

    @Test fun `same family compares held and not-held verdicts`() {
        assertTrue(Action.sameFamily("BUY", "AVOID"))
        assertTrue(Action.sameFamily("HOLD", "SELL"))
        assertFalse(Action.sameFamily("WATCH", "HOLD"))
        assertFalse(Action.sameFamily(null, "HOLD"))
        assertFalse(Action.sameFamily("NOPE", "HOLD"))
    }

    @Test fun `SCORE-05 a verdict that needed confidence keeps a band below the bar`() {
        val justBelow = t.minConfidence - config.confidenceHysteresis / 2
        assertEquals(Action.BUY, decide(t.buy + 0.1, conf = justBelow, previous = Action.BUY).action)
        assertEquals(Action.WATCH, decide(t.buy + 0.1, conf = justBelow, previous = Action.WATCH).action)
        assertEquals(
            Action.WATCH,
            decide(t.buy + 0.1, conf = t.minConfidence - config.confidenceHysteresis * 1.5, previous = Action.BUY).action,
        )
        assertEquals(Action.TRIM, decide(t.trim - 0.05, conf = justBelow, holding = held, previous = Action.TRIM).action)
        // The band keeps the same verdict only: it can't escalate Trim to Sell, or move Hold to Trim, on weak data.
        assertEquals(Action.TRIM, decide(t.sell - 0.1, conf = justBelow, holding = held, previous = Action.TRIM).action)
        assertEquals(Action.HOLD, decide(t.trim - 0.05, conf = justBelow, holding = held, previous = Action.HOLD).action)
    }

    @Test fun `SCORE-07 the concentration Trim needs confidence`() {
        val d = decide(-0.01, conf = 0.1, holding = held, weight = 0.30)
        assertEquals(Action.HOLD, d.action)
        assertTrue(d.notes.any { "Large position: 30%" in it }, d.notes.toString())
    }

    @Test fun `SCORE-07 the concentration Trim keeps a band, so a score at zero doesn't flip it every run`() {
        assertEquals(Action.TRIM, decide(0.01, holding = held, weight = 0.30, previous = Action.TRIM).action)
        assertEquals(Action.HOLD, decide(0.01, holding = held, weight = 0.30, previous = Action.HOLD).action)
        assertEquals(Action.HOLD, decide(band + 0.01, holding = held, weight = 0.30, previous = Action.TRIM).action)
    }

    @Test fun `SCORE-07 the concentration check never undoes a priced-in damping`() {
        val drop = Reaction(move = -0.12, sigmaMove = 0.04, eventTitle = "Weak Q2", direction = -1)
        val d = decide(t.trim - 0.05, holding = held, weight = 0.30, reaction = drop)
        assertEquals(Action.HOLD, d.action)
        assertTrue(d.notes.any { "priced in" in it }, d.notes.toString())
        assertTrue(d.notes.any { it.startsWith("Large position: 30%") }, d.notes.toString())
        assertFalse(d.notes.any { "Concentration" in it }, d.notes.toString())
    }

    @Test fun `SCORE-14 the tax note says it goes by the first buy date`() {
        val longTerm = DecisionEngine.taxNote(Holding(1.0, 100.0, LocalDate.of(2024, 1, 1)), 0.2, today)!!
        assertTrue(longTerm.startsWith("Long-term") && "first buy date" in longTerm, longTerm)
    }

    @Test fun `UI-08 a decision reports the cut-offs it used`() {
        val kept = decide(t.buy - band / 2, previous = Action.BUY)
        assertEquals(Action.BUY, kept.action)
        assertEquals(t.buy - band, kept.cutoffs!!.buy, 1e-9)
        assertEquals(t.buy, decide(t.buy + 0.1).cutoffs!!.buy, 1e-9)
    }
}
