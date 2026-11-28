package dev.bullskanr.domain.engine

import dev.bullskanr.domain.Action
import dev.bullskanr.domain.Component
import dev.bullskanr.domain.Decision
import dev.bullskanr.domain.DecisionEngine
import dev.bullskanr.domain.DecisionInput
import dev.bullskanr.domain.FundamentalsScorer
import dev.bullskanr.domain.Holding
import dev.bullskanr.domain.InsiderScorer
import dev.bullskanr.domain.InsiderTrade
import dev.bullskanr.domain.NewsScorer
import dev.bullskanr.domain.OwnershipPoint
import dev.bullskanr.domain.OwnershipScorer
import dev.bullskanr.domain.QuarterFacts
import dev.bullskanr.domain.Reaction
import dev.bullskanr.domain.StockOutlook
import dev.bullskanr.domain.TaggedNews
import dev.bullskanr.domain.macro.MacroScorer
import dev.bullskanr.domain.macro.MacroShock
import dev.bullskanr.domain.macro.Persistence
import dev.bullskanr.domain.macro.RegimeInputs
import dev.bullskanr.domain.macro.RegimeScorer
import dev.bullskanr.domain.outlookOf
import java.time.Instant
import java.time.LocalDate
import java.time.LocalTime
import java.time.ZoneId
import kotlin.math.abs
import kotlin.math.exp
import kotlin.math.ln
import kotlin.math.min
import kotlin.math.sqrt

data class PricePoint(
    val date: LocalDate,
    val close: Double,
)

/** A news/filing story for one stock. Untagged stories count toward coverage but not the score. */
data class StoryInput(
    val publishedAt: Long,
    val title: String,
    val source: String,
    val coverage: Int,
    val tagged: Boolean,
    val sentiment: Double? = null,
    val materiality: Double? = null,
    val credibility: Double? = null,
    /**
     * Read by the model or handled by a rule. False for stories the model gave up on: those count as neutral in the
     * score but not as read, so confidence and "news read" stay honest.
     */
    val read: Boolean = tagged,
    /**
     * False for a story only an unknown or low-tier outlet carries ([dev.bullskanr.domain.news.NewsTrust.counts]): it
     * is left out of the news score and of "news read" until a second outlet carries it.
     */
    val counts: Boolean = true,
)

data class StockSnapshot(
    val symbol: String,
    val sector: String,
    val horizon: Horizon,
    val holding: Holding?,
    val price: Double?,
    val priceHistory: List<PricePoint>,
    val quarters: List<QuarterFacts>,
    val stories: List<StoryInput>,
    val insider: List<InsiderTrade>,
    val ownership: List<OwnershipPoint>,
    /** The stock's previous verdict, so a score hovering at a threshold doesn't flip it every run. */
    val previousAction: Action? = null,
)

data class MarketSnapshot(
    val macroShocks: List<MacroShock>,
    val regime: RegimeInputs,
    /** Total market value of all holdings, for portfolio weights. */
    val portfolioValue: Double,
)

data class SignalResult(
    val symbol: String,
    val outlook: StockOutlook,
    val components: Map<String, Component>,
    val decision: Decision,
    /** Share of in-window stories the model has read (1.0 when there are none). */
    val newsCoverage: Double,
    val reaction: Reaction?,
    val configVersion: String,
    /** Each component's exact share of [outlook].score (they sum to the score). */
    val contributions: Map<String, Double> = emptyMap(),
)

/**
 * The single, pure scoring path used by the app, the snapshot tests and the backtest:
 * same inputs + same config ⇒ same signal.
 */
object SignalEngine {
    private val IST: ZoneId = ZoneId.of("Asia/Kolkata")
    private const val DAY_MS = 86_400_000L
    private val MARKET_CLOSE: LocalTime = LocalTime.of(15, 30)

    /** Components about the stock itself; macro and regime are market-wide. */
    private val STOCK_SPECIFIC = setOf("fundamentals", "news", "insider", "ownership")

    fun compute(
        stock: StockSnapshot,
        market: MarketSnapshot,
        config: ScoringConfig,
        today: LocalDate,
        nowMillis: Long,
    ): SignalResult {
        val p = config.profile(stock.horizon)
        val windowStart = nowMillis - config.newsWindowDays * DAY_MS

        val fund = FundamentalsScorer.score(stock.quarters, stock.price, today).component
        val inWindow = stock.stories.filter { it.counts && it.publishedAt in windowStart..nowMillis }
        val taggedNews =
            inWindow
                .filter { it.tagged && it.sentiment != null && it.materiality != null && it.credibility != null }
                .map { TaggedNews(it.publishedAt, it.sentiment!!, it.materiality!!, it.credibility!!, it.title, it.source, it.coverage) }
        val news = NewsScorer.score(taggedNews, nowMillis, p.newsHalfLifeDays, config.newsWindowDays, config.storyCoverageCap)
        val coverage = if (inWindow.isEmpty()) 1.0 else inWindow.count { it.read }.toDouble() / inWindow.size
        val insider = InsiderScorer.score(stock.insider, nowMillis)
        val ownership = OwnershipScorer.score(stock.ownership)
        val macro =
            MacroScorer.score(
                stock.sector,
                market.macroShocks,
                config::exposure,
                nowMillis,
                p.macroTransientHalfLifeDays,
                p.macroLastingHalfLifeDays,
                config.newsWindowDays,
            )
        val regime = RegimeScorer.score(market.regime)

        val w = p.weights
        val parts =
            linkedMapOf(
                "fundamentals" to (fund to w.fundamentals),
                "news" to (news to w.news),
                "insider" to (insider to w.insider),
                "ownership" to (ownership to w.ownership),
                "macro" to (macro to w.macro),
                "regime" to (regime to w.regime),
            )
        // Each component's weight is scaled by how much evidence backs it.
        val eff = parts.values.map { (c, wt) -> c to wt * c.evidence }
        val totalEff = eff.sumOf { it.second }
        val score = if (totalEff == 0.0) 0.0 else eff.sumOf { it.first.score * it.second } / totalEff
        // Confidence (the gate on acting) counts evidence about this stock only. Market-wide data shapes the score but
        // can't make a verdict confident by itself, or one broad sell-off would flip every holding at once (SCORE-01).
        val stockParts = parts.filterKeys { it in STOCK_SPECIFIC }.values
        val stockWeight = stockParts.sumOf { it.second }
        val dataConfidence = if (stockWeight == 0.0) 0.0 else min(1.0, stockParts.sumOf { (c, wt) -> wt * c.evidence } / stockWeight)
        val confidence = dataConfidence * (config.coverageConfidenceFloor + (1 - config.coverageConfidenceFloor) * coverage)
        val outlook = StockOutlook(score, confidence, outlookOf(score))

        val reaction = reactionCheck(stock, market, config, taggedNews, nowMillis)
        val weight =
            if (stock.holding != null && stock.price != null && market.portfolioValue > 0) {
                stock.holding.qty * stock.price / market.portfolioValue
            } else {
                null
            }
        val decision =
            DecisionEngine.decide(
                DecisionInput(
                    outlook,
                    stock.holding,
                    stock.price,
                    weight,
                    today,
                    stock.horizon,
                    regime.score,
                    reaction,
                    stock.previousAction,
                ),
                config,
            )
        val contributions =
            parts.mapValues { (_, v) ->
                if (totalEff ==
                    0.0
                ) {
                    0.0
                } else {
                    v.first.score * v.second * v.first.evidence / totalEff
                }
            }
        return SignalResult(
            stock.symbol,
            outlook,
            parts.mapValues { it.value.first },
            decision,
            coverage,
            reaction,
            config.version,
            contributions,
        )
    }

    /**
     * Finds the strongest event of the last 5 days (company story or macro shock, signed by its effect on this
     * stock) and checks whether the price has already moved beyond reactionSigma·σ in that direction.
     */
    internal fun reactionCheck(
        stock: StockSnapshot,
        market: MarketSnapshot,
        config: ScoringConfig,
        news: List<TaggedNews>,
        nowMillis: Long,
    ): Reaction? {
        val since = nowMillis - 5 * DAY_MS

        data class Ev(
            val at: Long,
            val signed: Double,
            val title: String,
        )
        val events = mutableListOf<Ev>()
        news.filter { it.publishedAt >= since }.forEach {
            events +=
                Ev(it.publishedAt, it.sentiment * it.materiality * it.credibility, it.title)
        }
        val p = config.profile(stock.horizon)
        market.macroShocks.filter { it.publishedAt >= since }.forEach { s ->
            val sens =
                if (s.sectors.isNotEmpty()) {
                    (
                        if (stock.sector in
                            s.sectors
                        ) {
                            1.0
                        } else {
                            0.0
                        }
                    )
                } else {
                    config.exposure(stock.sector, s.factor.wire)
                }
            val half = if (s.persistence == Persistence.LASTING) p.macroLastingHalfLifeDays else p.macroTransientHalfLifeDays
            val decay = exp(-ln(2.0) * ((nowMillis - s.publishedAt) / DAY_MS.toDouble()) / half)
            events += Ev(s.publishedAt, sens * s.direction * s.magnitude * s.credibility * s.indiaRelevance * decay, s.title)
        }
        val ev = events.filter { abs(it.signed) >= 0.3 }.maxByOrNull { abs(it.signed) } ?: return null

        val prices = stock.priceHistory.sortedBy { it.date }
        if (prices.size < 21) return null
        val evAt = Instant.ofEpochMilli(ev.at).atZone(IST)
        val evDate = evAt.toLocalDate()
        // News after the close can only move the next session, so that day's close is the baseline (SCORE-04).
        val afterClose = !evAt.toLocalTime().isBefore(MARKET_CLOSE)
        val base = prices.lastOrNull { if (afterClose) !it.date.isAfter(evDate) else it.date < evDate } ?: return null
        val last = prices.last()
        if (!last.date.isAfter(base.date)) return null
        val move = last.close / base.close - 1
        val days = prices.count { it.date > base.date && it.date <= last.date }.coerceAtLeast(1)
        val rets = prices.zipWithNext { a, b -> b.close / a.close - 1 }.takeLast(60)
        val mean = rets.average()
        val sd = sqrt(rets.sumOf { (it - mean) * (it - mean) } / (rets.size - 1).coerceAtLeast(1))
        val sigmaMove = sd * sqrt(days.toDouble())
        val dir = if (ev.signed > 0) 1 else -1
        return if (sigmaMove > 0 && move * dir > 0 && abs(move) >= config.reactionSigma * sigmaMove) {
            Reaction(move, sigmaMove, ev.title, dir)
        } else {
            null
        }
    }
}
