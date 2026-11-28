package dev.bullskanr.tools

import dev.bullskanr.domain.Component
import dev.bullskanr.domain.engine.Horizon
import dev.bullskanr.domain.engine.MarketSnapshot
import dev.bullskanr.domain.engine.PricePoint
import dev.bullskanr.domain.engine.ScoringConfig
import dev.bullskanr.domain.engine.SignalEngine
import dev.bullskanr.domain.engine.StockSnapshot
import dev.bullskanr.domain.macro.RegimeInputs
import java.time.LocalDate
import java.time.ZoneId
import java.time.temporal.ChronoUnit
import java.util.SortedMap
import kotlin.math.abs
import kotlin.math.ln
import kotlin.math.sqrt

/** One stock on one rebalance date: what the engine said and what happened next. */
data class Obs(
    val date: LocalDate,
    val symbol: String,
    val sector: String,
    val components: Map<String, Component>,
    val score: Double,
    val action: String,
    /** horizon (trading days) → stock return minus Nifty 50 return. */
    val excess: Map<Int, Double>,
    /** Candidate Phase-5 features (computed point-in-time), for standalone IC. */
    val features: Map<String, Double>,
)

class Backtest(
    private val h: History,
    private val config: ScoringConfig,
) {
    private val ist = ZoneId.of("Asia/Kolkata")
    val horizons = listOf(21, 63, 126)

    fun build(
        universe: List<UniverseRow>,
        from: LocalDate,
        to: LocalDate,
    ): List<Obs> {
        val prices = h.loadPrices(universe.map { it.symbol }.toSet(), from.minusDays(400), LocalDate.now(ist))
        h.log("Loading filings for ${universe.size} stocks")
        val q = universe.associate { it.symbol to runCatching { h.quarters(it.symbol, from.minusYears(2)) }.getOrDefault(emptyList()) }
        val ins =
            universe.associate {
                it.symbol to
                    runCatching {
                        h.insider(
                            it.symbol,
                            from.minusDays(200),
                            to,
                        )
                    }.getOrDefault(emptyList())
            }
        val own = universe.associate { it.symbol to runCatching { h.ownership(it.symbol) }.getOrDefault(emptyList()) }

        val days = prices.tradingDays
        val rebalance =
            days
                .filter { !it.isBefore(from) && !it.isAfter(to) }
                .groupBy { it.withDayOfMonth(1) }
                .values
                .map { it.first() }
        h.log("Rebalance dates: ${rebalance.size} (${rebalance.firstOrNull()} … ${rebalance.lastOrNull()})")
        val out = mutableListOf<Obs>()
        for (t in rebalance) {
            val cutoff =
                t
                    .atTime(9, 15)
                    .atZone(ist)
                    .toInstant()
                    .toEpochMilli() // only what was public before market open
            val regime = regimeAt(prices, t)
            val market = MarketSnapshot(emptyList(), regime, 0.0)
            for (u in universe) {
                val series = prices.closes[u.symbol] ?: continue
                val before = series.headMap(t, false)
                if (before.size < 130) continue
                val last = before.lastEntry()
                val hist = before.tailMap(t.minusDays(180), true).map { (d, c) -> PricePoint(d, c) }
                val snap =
                    StockSnapshot(
                        symbol = u.symbol,
                        sector = u.sector,
                        horizon = Horizon.LONG,
                        holding = null,
                        price = last.value,
                        priceHistory = hist,
                        quarters = q[u.symbol].orEmpty().filter { it.publishedAt < cutoff }.map { it.facts },
                        stories = emptyList(),
                        insider = ins[u.symbol].orEmpty().filter { it.publishedAt < cutoff }.map { it.trade },
                        ownership = own[u.symbol].orEmpty().filter { it.publishedAt < cutoff }.map { it.point },
                    )
                val r = SignalEngine.compute(snap, market, config, t, cutoff)
                val excess = horizons.mapNotNull { hz -> forwardExcess(prices, u.symbol, t, hz)?.let { hz to it } }.toMap()
                if (excess.isEmpty()) continue
                out +=
                    Obs(
                        t,
                        u.symbol,
                        u.sector,
                        r.components,
                        r.outlook.score,
                        r.decision.action.name,
                        excess,
                        features(before, prices, t, snap),
                    )
            }
            h.log("  $t: ${out.count { it.date == t }} stocks scored")
        }
        return out
    }

    private fun regimeAt(
        p: PriceTable,
        t: LocalDate,
    ): RegimeInputs {
        val vix =
            p.indices["INDIA VIX"]
                ?.headMap(t, false)
                ?.values
                ?.toList()
                .orEmpty()
        val nifty =
            p.indices["NIFTY 50"]
                ?.headMap(t, false)
                ?.values
                ?.toList()
                .orEmpty()
        return RegimeInputs(
            vix = vix.lastOrNull(),
            vixChange5d = if (vix.size >= 6) vix.last() / vix[vix.size - 6] - 1 else null,
            nifty20dReturn = if (nifty.size >= 21) nifty.last() / nifty[nifty.size - 21] - 1 else null,
            niftyDrawdown = if (nifty.size >= 20) 1 - nifty.last() / nifty.takeLast(250).max() else null,
            fiiNet5dCrore = null, // no free FII history; live app uses it
        )
    }

    /** Enter at the rebalance day's close, exit hz trading days later; minus the Nifty 50 over the same days. */
    private fun forwardExcess(
        p: PriceTable,
        s: String,
        t: LocalDate,
        hz: Int,
    ): Double? {
        val series = p.closes[s] ?: return null
        val nifty = p.indices["NIFTY 50"] ?: return null
        val entry = series[t] ?: return null
        val after = series.tailMap(t, false).entries.take(hz)
        if (after.size < hz) return null
        val exitDay = after.last().key
        val n0 = nifty[t] ?: return null
        val n1 = nifty.floorEntry(exitDay)?.value ?: return null
        return (after.last().value / entry - 1) - (n1 / n0 - 1)
    }

    private fun features(
        before: SortedMap<LocalDate, Double>,
        p: PriceTable,
        t: LocalDate,
        snap: StockSnapshot,
    ): Map<String, Double> {
        val c = before.values.toList()
        val f = linkedMapOf<String, Double>()

        fun ret(
            back: Int,
            skip: Int = 0,
        ) = if (c.size > back) c[c.size - 1 - skip] / c[c.size - 1 - back] - 1 else null
        ret(252, 21)?.let { f["mom_12_1"] = it }
        ret(126, 21)?.let { f["mom_6_1"] = it }
        ret(63)?.let { f["mom_3"] = it }
        ret(21)?.let { f["rev_1m"] = -it }
        if (c.size >= 60) {
            val rets = c.takeLast(61).zipWithNext { a, b -> ln(b / a) }
            val m = rets.average()
            f["low_vol_60"] = -sqrt(rets.sumOf { (it - m) * (it - m) } / (rets.size - 1))
        }
        if (c.size >= 200) f["near_52w_high"] = c.last() / c.takeLast(252).max()
        val qs = snap.quarters.sortedByDescending { it.periodEnd }
        val q0 = qs.firstOrNull()
        if (q0 != null) {
            fun near(d: LocalDate) =
                qs.firstOrNull {
                    abs(
                        ChronoUnit.DAYS
                            .between(it.periodEnd, d),
                    ) <= 20
                }
            val qy = near(q0.periodEnd.minusYears(1))
            val q1 = near(q0.periodEnd.minusMonths(3))
            val q1y = q1?.let { near(it.periodEnd.minusYears(1)) }

            fun g(
                a: Double?,
                b: Double?,
            ) = if (a != null && b != null && b != 0.0) (a - b) / abs(b) else null
            g(q0.profit, qy?.profit)?.let { f["profit_yoy"] = it.coerceIn(-2.0, 2.0) }
            g(q0.revenue, qy?.revenue)?.let { f["revenue_yoy"] = it.coerceIn(-2.0, 2.0) }
            val acc = g(q0.profit, qy?.profit)?.let { now -> g(q1?.profit, q1y?.profit)?.let { prev -> now - prev } }
            acc?.let { f["profit_growth_accel"] = it.coerceIn(-3.0, 3.0) }
            val ttm = (0 until 4).mapNotNull { i -> near(q0.periodEnd.minusMonths(3L * i))?.profit }
            if (ttm.size == 4 && snap.price != null) f["earnings_trend_pos"] = if (ttm.sum() > 0) 1.0 else -1.0
        }
        return f
    }
}
