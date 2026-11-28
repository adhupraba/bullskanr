package dev.bullskanr.tools

import dev.bullskanr.domain.Component
import dev.bullskanr.domain.engine.Horizon
import dev.bullskanr.domain.engine.MarketSnapshot
import dev.bullskanr.domain.engine.PricePoint
import dev.bullskanr.domain.engine.ScoringConfig
import dev.bullskanr.domain.engine.SignalEngine
import dev.bullskanr.domain.engine.StockSnapshot
import dev.bullskanr.domain.macro.RegimeInputs
import dev.bullskanr.eval.GoldMetrics
import java.io.File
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

/** Cross-sectional rank IC per date, aggregated, plus quintile spreads and action hit rates. */
object BacktestReport {
    data class IcStats(
        val mean: Double,
        val t: Double,
        val n: Int,
        val positiveShare: Double,
    )

    fun ic(
        obs: List<Obs>,
        hz: Int,
        value: (Obs) -> Double?,
    ): IcStats {
        val perDate =
            obs.groupBy { it.date }.values.mapNotNull { xs ->
                val pairs =
                    xs.mapNotNull { o ->
                        val v = value(o)
                        val e = o.excess[hz]
                        if (v != null && e != null &&
                            v.isFinite()
                        ) {
                            v to e
                        } else {
                            null
                        }
                    }
                if (pairs.size <
                    20
                ) {
                    null
                } else {
                    GoldMetrics.spearman(pairs.map { it.first }, pairs.map { it.second }).takeIf { it.isFinite() }
                }
            }
        if (perDate.isEmpty()) return IcStats(Double.NaN, Double.NaN, 0, Double.NaN)
        val m = perDate.average()
        val sd = sqrt(perDate.sumOf { (it - m) * (it - m) } / (perDate.size - 1).coerceAtLeast(1))
        return IcStats(
            m,
            if (sd >
                0
            ) {
                m / sd * sqrt(perDate.size.toDouble())
            } else {
                Double.NaN
            },
            perDate.size,
            perDate.count { it > 0 }.toDouble() / perDate.size,
        )
    }

    fun quintileSpread(
        obs: List<Obs>,
        hz: Int,
        value: (Obs) -> Double,
    ): Double {
        val spreads =
            obs.groupBy { it.date }.values.mapNotNull { xs ->
                val v = xs.filter { it.excess[hz] != null }.sortedBy(value)
                if (v.size < 25) return@mapNotNull null
                val k = v.size / 5
                v.takeLast(k).map { it.excess[hz]!! }.average() - v.take(k).map { it.excess[hz]!! }.average()
            }
        return if (spreads.isEmpty()) Double.NaN else spreads.average()
    }

    /** Mean excess return per combined-score quintile (Q1 lowest), averaged over dates: is the ranking monotonic? */
    private fun quintileTable(
        sb: StringBuilder,
        obs: List<Obs>,
        hz: Int,
    ) {
        val perQ = List(5) { mutableListOf<Double>() }
        obs.groupBy { it.date }.values.forEach { xs ->
            val v = xs.filter { it.excess[hz] != null }.sortedBy { it.score }
            if (v.size < 25) return@forEach
            v.chunked((v.size + 4) / 5).forEachIndexed { i, q -> if (i < 5) perQ[i] += q.map { it.excess[hz]!! }.average() }
        }
        sb.append("\n| Score quintile | Q1 (lowest) | Q2 | Q3 | Q4 | Q5 (highest) |\n|---|---|---|---|---|---|\n| mean excess |")
        perQ.forEach { sb.append(" %+.2f%% |".format(if (it.isEmpty()) Double.NaN else it.average() * 100)) }
        sb.append("\n")
    }

    /** Which negative evidence put a stock on Avoid, and how each group actually did. */
    private fun avoidBreakdown(
        sb: StringBuilder,
        obs: List<Obs>,
        hz: Int,
    ) {
        val avoid = obs.filter { it.action == "AVOID" && it.excess[hz] != null }
        if (avoid.isEmpty()) return

        fun row(
            name: String,
            pick: (Obs) -> Boolean,
        ) {
            val xs = avoid.filter(pick).map { it.excess[hz]!! }
            if (xs.isEmpty()) return
            sb.append("| $name | ${xs.size} | %+.2f%% | %.0f%% |\n".format(xs.average() * 100, xs.count { it > 0 } * 100.0 / xs.size))
        }
        sb.append("\n| Avoid driven by | n | mean excess | hit rate |\n|---|---|---|---|\n")
        row("loss-making latest quarter") { o -> o.components["fundamentals"]?.reasons?.any { "Loss-making" in it } == true }
        row("weak growth, profitable (fundamentals < -0.25)") { o ->
            val f = o.components["fundamentals"]
            f != null && f.score < -0.25 && f.reasons.none { "Loss-making" in it }
        }
        row("promoter pledge (ownership <= -0.4)") { o -> (o.components["ownership"]?.score ?: 0.0) <= -0.4 }
        row("insider net selling") { o -> o.components["insider"]?.let { it.evidence > 0 && it.score < 0 } == true }
        row("falling promoter holding") { o -> o.components["ownership"]?.let { it.score < 0 && it.score > -0.4 } == true }

        // How many independent components point down (score < -0.1 with real evidence behind it).
        fun negatives(o: Obs) = o.components.values.count { it.evidence >= 0.3 && it.score < -0.1 }
        row("one negative source only") { negatives(it) <= 1 }
        row("two or more negative sources") { negatives(it) >= 2 }
    }

    fun write(
        obs: List<Obs>,
        file: File,
        extra: String = "",
    ) {
        val sb = StringBuilder()
        sb
            .append(
                "# Backtest report\n\n",
            ).append("Observations: ${obs.size} stock-months, ${obs.map { it.date }.distinct().size} rebalance dates, ")
            .append("${obs.map { it.symbol }.distinct().size} stocks.\n\n")
        sb
            .append(
                "Rank IC = Spearman correlation between the signal and the next-period return in excess of the Nifty 50, per date, averaged. ",
            ).append("|t| > 2 ≈ statistically meaningful.\n\n")
        for (hz in listOf(21, 63, 126)) {
            sb.append(
                "## Horizon $hz trading days\n\n| Signal | mean IC | t-stat | dates | % dates IC>0 | top-minus-bottom quintile |\n|---|---|---|---|---|---|\n",
            )

            fun row(
                name: String,
                f: (Obs) -> Double?,
            ) {
                val s = ic(obs, hz, f)
                val q = quintileSpread(obs.filter { f(it) != null }, hz) { f(it)!! }
                sb.append("| $name | %.3f | %.2f | %d | %.0f%% | %+.2f%% |\n".format(s.mean, s.t, s.n, s.positiveShare * 100, q * 100))
            }
            row("**combined score**") { it.score }
            listOf("fundamentals", "insider", "ownership", "regime").forEach { k ->
                row("component: $k") { o ->
                    o.components[k]
                        ?.takeIf {
                            it.evidence >
                                0
                        }?.score
                }
            }
            obs
                .flatMap { it.features.keys }
                .distinct()
                .sorted()
                .forEach { k -> row("feature: $k") { it.features[k] } }
            quintileTable(sb, obs, hz)
            avoidBreakdown(sb, obs, hz)
            sb.append("\n| Action | n | mean excess return | hit rate (excess > 0) |\n|---|---|---|---|\n")
            obs.filter { it.excess[hz] != null }.groupBy { it.action }.toSortedMap().forEach { (a, xs) ->
                val e = xs.map { it.excess[hz]!! }
                sb.append("| $a | ${xs.size} | %+.2f%% | %.0f%% |\n".format(e.average() * 100, e.count { it > 0 } * 100.0 / e.size))
            }
            sb.append("\n")
        }
        sb.append(extra)
        file.parentFile.mkdirs()
        file.writeText(sb.toString())
    }
}
