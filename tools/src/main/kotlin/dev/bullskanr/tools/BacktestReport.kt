package dev.bullskanr.tools

import dev.bullskanr.eval.GoldMetrics
import java.io.File

/** Cross-sectional rank IC per date, aggregated, plus quintile spreads and action hit rates. */
object BacktestReport {
    /** Until historical index lists are used (REVIEW_ISSUES TOOLS-02), every report says what that does to it. */
    private const val SURVIVORSHIP_NOTE =
        "**Universe caveat:** today's Nifty 200 is applied to every past date, so stocks that left the index are " +
            "missing and those that joined by rising are in from the start (survivorship bias). This flatters " +
            "momentum and quality signals; read the ICs as upper bounds."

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
            obs.groupBy { it.date }.toSortedMap().values.mapNotNull { xs ->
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
        // Monthly ICs on a 3- or 6-month horizon overlap, so neighbours are correlated: a plain t-stat would be
        // too large by about √3 to √6. Newey-West standard errors over the overlap fix that (TOOLS-04).
        return IcStats(
            perDate.average(),
            Stats.neweyWestT(perDate, Stats.overlapLags(hz)),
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
            ).append("t-stats use Newey-West standard errors (overlapping horizons); |t| > 2 ≈ statistically meaningful.\n\n")
            .append(SURVIVORSHIP_NOTE)
            .append("\n\n")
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
