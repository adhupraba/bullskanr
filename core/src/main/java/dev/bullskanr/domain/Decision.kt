package dev.bullskanr.domain

import dev.bullskanr.domain.engine.Horizon
import dev.bullskanr.domain.engine.ScoringConfig
import dev.bullskanr.domain.engine.Thresholds
import java.time.LocalDate
import java.time.temporal.ChronoUnit

/** Final suggestion. BUY/WATCH/AVOID when not held; ADD/HOLD/TRIM/SELL when held. */
enum class Action(
    val label: String,
    val held: Boolean,
) {
    BUY("Buy", false),
    WATCH("Watch", false),
    AVOID("Avoid", false),
    ADD("Add", true),
    HOLD("Hold", true),
    TRIM("Trim", true),
    SELL("Sell", true),
    ;

    companion object {
        private val byName = entries.associateBy { it.name }

        /** Plain label for a stored [Action.name], falling back to the raw string if unknown. */
        fun labelFor(name: String?): String? = name?.let { byName[it]?.label ?: it }

        /** The action stored as [name], or null when unknown. */
        fun of(name: String?): Action? = name?.let(byName::get)

        /**
         * True when both stored actions are the same kind: both for a stock you hold (Add/Hold/Trim/Sell) or both for
         * one you don't (Buy/Watch/Avoid). A switch between kinds comes from the user adding or removing a holding,
         * not from the market, so it is not a "change" worth comparing or announcing.
         */
        fun sameFamily(
            a: String?,
            b: String?,
        ): Boolean {
            val x = of(a) ?: return false
            val y = of(b) ?: return false
            return x.held == y.held
        }
    }
}

data class Holding(
    val qty: Double,
    val avgPrice: Double,
    val buyDate: LocalDate?,
)

/** Result of the "has the market already reacted?" check. */
data class Reaction(
    val move: Double,
    val sigmaMove: Double,
    val eventTitle: String,
    val direction: Int,
)

data class DecisionInput(
    val outlook: StockOutlook,
    val holding: Holding?,
    val price: Double?,
    /** This stock's share of the portfolio's market value (0..1), if known. */
    val portfolioWeight: Double?,
    val today: LocalDate,
    val horizon: Horizon = Horizon.LONG,
    /** Market regime score (−1 risk-off … +1 risk-on). */
    val regime: Double = 0.0,
    /** Set when the price already moved > reactionSigma·σ in the event's direction. */
    val reaction: Reaction? = null,
    /** This stock's previous verdict, for hysteresis (ignored when it is of the other kind, see [Action.sameFamily]). */
    val previousAction: Action? = null,
)

data class Decision(
    val action: Action,
    val notes: List<String>,
    /** The score cut-offs this decision used (hysteresis and the risk-off bar included), for the UI's score bar. */
    val cutoffs: Cutoffs? = null,
)

/**
 * Score cut-offs for one decision. A verdict already in place keeps its cut-off loosened by the hysteresis band,
 * so a score hovering at a threshold doesn't flip the verdict (and send a notification) on every run.
 */
data class Cutoffs(
    val buy: Double,
    val trim: Double,
    val sell: Double,
) {
    internal companion object {
        fun of(
            t: Thresholds,
            buyBar: Double,
            band: Double,
            previous: Action?,
        ) = Cutoffs(
            buy = if (previous == Action.BUY || previous == Action.ADD) buyBar - band else buyBar,
            trim = if (previous == Action.AVOID || previous == Action.TRIM || previous == Action.SELL) t.trim + band else t.trim,
            sell = if (previous == Action.SELL) t.sell + band else t.sell,
        )
    }
}

object DecisionEngine {
    fun decide(
        input: DecisionInput,
        config: ScoringConfig,
    ): Decision {
        val t = config.profile(input.horizon).thresholds
        val o = input.outlook
        val notes = mutableListOf<String>()
        if (o.confidence < t.minConfidence) notes += "Low confidence (%.0f%%): limited data".format(o.confidence * 100)

        // In a risk-off market, demand a stronger case before buying.
        val buyBar = t.buy + config.riskOffBuyPenalty * maxOf(0.0, -input.regime)

        val h = input.holding
        val held = h != null && h.qty > 0
        val previous = input.previousAction?.takeIf { it.held == held }
        val cut = Cutoffs.of(t, buyBar, config.hysteresis, previous)

        // Every verdict other than Watch/Hold needs enough data behind it, in both directions. The verdict already in
        // place keeps a band below the bar, so a run that ends with a few stories unread doesn't flip it (SCORE-05).
        fun confidentFor(a: Action) =
            o.confidence >= t.minConfidence || (a == previous && o.confidence >= t.minConfidence - config.confidenceHysteresis)
        var action =
            if (!held) {
                when {
                    o.score >= cut.buy && confidentFor(Action.BUY) -> Action.BUY
                    o.score <= cut.trim && confidentFor(Action.AVOID) -> Action.AVOID
                    else -> Action.WATCH
                }
            } else {
                when {
                    o.score <= cut.sell && confidentFor(Action.SELL) -> Action.SELL
                    o.score <= cut.trim && confidentFor(Action.TRIM) -> Action.TRIM
                    o.score >= cut.buy && confidentFor(Action.ADD) -> Action.ADD
                    else -> Action.HOLD
                }
            }
        if (buyBar > t.buy + 1e-9 && o.score >= t.buy && o.score < cut.buy) {
            notes += "Market is risk-off: waiting for a stronger case before buying"
        }
        if ((action == Action.HOLD || action == Action.WATCH) && o.score <= cut.trim) {
            notes += "Leaning negative (score %+.2f), but there is too little data to act on yet".format(o.score)
        }

        // Don't chase or panic after the market has already priced an event in (long-term holders).
        var damped = false
        val r = input.reaction
        if (r != null) {
            val what =
                "Price already %s %.1f%% since “%s”".format(
                    if (r.move <
                        0
                    ) {
                        "fell"
                    } else {
                        "rose"
                    },
                    kotlin.math.abs(r.move) * 100,
                    r.eventTitle.take(70),
                )
            if (input.horizon == Horizon.LONG) {
                val calmer =
                    when {
                        r.direction < 0 && action == Action.SELL -> Action.TRIM
                        r.direction < 0 && action == Action.TRIM -> Action.HOLD
                        r.direction > 0 && action == Action.BUY -> Action.WATCH
                        r.direction > 0 && action == Action.ADD -> Action.HOLD
                        else -> action
                    }
                if (calmer != action) {
                    notes += "$what: likely priced in, so not reacting further (long-term horizon)"
                    action = calmer
                    damped = true
                } else {
                    notes += what
                }
            } else {
                notes += what
            }
        }

        if (h != null && held) {
            val w = input.portfolioWeight
            if (w != null) {
                if (action == Action.ADD && w >= config.maxWeight) {
                    action = Action.HOLD
                    notes += "Already %.0f%% of your holdings (cap %.0f%%), so not adding".format(w * 100, config.maxWeight * 100)
                }
                // A big position is a risk to point out, but only a reason to sell when the stock itself is weakening:
                // the weight is measured against the holdings entered in this app, often only part of someone's savings.
                // Like any Trim it needs enough data and keeps a band (SCORE-07), and it never undoes "priced in".
                if (w >= config.concentrationTrim && action == Action.HOLD) {
                    val weakening = o.score < (if (previous == Action.TRIM) config.hysteresis else 0.0)
                    when {
                        weakening && !damped && confidentFor(Action.TRIM) -> {
                            action = Action.TRIM
                            notes += "Concentration: %.0f%% of your holdings, and the outlook is weakening".format(w * 100)
                        }

                        weakening -> {
                            notes +=
                                "Large position: %.0f%% of your holdings (guideline %.0f%%)".format(w * 100, config.concentrationTrim * 100)
                        }

                        else -> {
                            notes +=
                                "Large position: %.0f%% of your holdings (guideline %.0f%%); not trimming while the outlook isn't negative"
                                    .format(w * 100, config.concentrationTrim * 100)
                        }
                    }
                }
            }
            if (input.price != null && h.avgPrice > 0) {
                val gain = (input.price - h.avgPrice) / h.avgPrice
                notes += "P&L %+.1f%% (avg ₹%.2f → ₹%.2f)".format(gain * 100, h.avgPrice, input.price)
                if (action == Action.SELL || action == Action.TRIM) taxNote(h, gain, input.today)?.let { notes += it }
            }
        }
        return Decision(action, notes, cut)
    }

    /** One buy date is stored per holding; shares added later have their own (SCORE-14; lots are in PORTFOLIO_PLAN). */
    private const val LOTS_CAVEAT = "Based on the first buy date: shares bought later may still be short-term"

    /** Listed equity (FY25+ rules): STCG 20% under 12 months, LTCG 12.5% above ₹1.25L/yr. */
    internal fun taxNote(
        h: Holding,
        gain: Double,
        today: LocalDate,
    ): String? {
        val bought = h.buyDate ?: return null
        if (gain <= 0) return "Selling at a loss: can offset other capital gains"
        val held = ChronoUnit.DAYS.between(bought, today)
        val ltcgOn = bought.plusYears(1).plusDays(1)
        val daysToLtcg = ChronoUnit.DAYS.between(today, ltcgOn)
        return when {
            daysToLtcg <= 0 -> "Long-term (held $held days): LTCG 12.5% above ₹1.25L exemption. $LOTS_CAVEAT"
            daysToLtcg <= 60 -> "Short-term now (STCG 20%); becomes long-term in $daysToLtcg days, so consider waiting. $LOTS_CAVEAT"
            else -> "Short-term (held $held days): STCG 20%"
        }
    }
}
