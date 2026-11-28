package dev.bullskanr.domain

import java.time.LocalDate
import java.time.temporal.ChronoUnit
import kotlin.math.abs
import kotlin.math.exp
import kotlin.math.ln
import kotlin.math.log10
import kotlin.math.min

/** A component score in −1..1 plus how much evidence backs it (0..1) and human-readable reasons. */
data class Component(
    val score: Double,
    val evidence: Double,
    val reasons: List<String>,
)

private fun clamp(
    x: Double,
    lo: Double = -1.0,
    hi: Double = 1.0,
) = x.coerceIn(lo, hi)

private fun crore(rupees: Double) = rupees / 1e7

private fun fmtCr(rupees: Double): String = "₹%,.0f cr".format(crore(rupees))

private fun pct(x: Double) = "%+.1f%%".format(x * 100)

// ───────────────────────────── Fundamentals ─────────────────────────────

data class FundamentalsResult(
    val component: Component,
    val latest: QuarterFacts?,
    val ttmEps: Double?,
    val pe: Double?,
    val revYoY: Double?,
    val profitYoY: Double?,
    val marginBpsYoY: Double?,
)

object FundamentalsScorer {
    /**
     * @param quarters quarterly facts for ONE basis (prefer consolidated), any order.
     * @param price latest close, for P/E.
     */
    fun score(
        quarters: List<QuarterFacts>,
        price: Double?,
        today: LocalDate,
    ): FundamentalsResult {
        val qs = quarters.filter { it.revenue != null || it.profit != null }.sortedByDescending { it.periodEnd }
        val q0 =
            qs.firstOrNull()
                ?: return FundamentalsResult(
                    Component(0.0, 0.0, listOf("No financial results available yet")),
                    null,
                    null,
                    null,
                    null,
                    null,
                    null,
                )

        fun near(target: LocalDate) = qs.firstOrNull { abs(ChronoUnit.DAYS.between(it.periodEnd, target)) <= 20 }
        val qYoY = near(q0.periodEnd.minusYears(1))

        val revYoY = growth(q0.revenue, qYoY?.revenue)
        val profitYoY = growth(q0.profit, qYoY?.profit)
        val m0 = margin(q0)
        val mY = qYoY?.let(::margin)
        val marginBps = if (m0 != null && mY != null) (m0 - mY) * 10_000 else null

        // TTM EPS needs 4 consecutive quarters ending at q0.
        val last4 = (0 until 4).map { i -> near(q0.periodEnd.minusMonths(3L * i)) }
        val ttmEps = if (last4.all { it?.eps != null }) last4.sumOf { it!!.eps!! } else null
        val pe = if (price != null && ttmEps != null && ttmEps > 0) price / ttmEps else null

        val parts = mutableListOf<Pair<Double, Double>>() // (score, weight)
        revYoY?.let { parts += clamp(it / 0.20) to 0.3 }
        profitYoY?.let { parts += clamp(it / 0.25) to 0.4 }
        marginBps?.let { parts += clamp(it / 300.0) to 0.3 }
        var score = if (parts.isEmpty()) 0.0 else parts.sumOf { it.first * it.second } / parts.sumOf { it.second }
        if ((q0.profit ?: 0.0) < 0) score = clamp(score - 0.5)

        val ageDays = ChronoUnit.DAYS.between(q0.periodEnd, today)
        val freshness =
            when {
                ageDays <= 120 -> 1.0
                ageDays <= 200 -> 0.6
                else -> 0.3
            }
        val evidence = (parts.sumOf { it.second }) * freshness

        val label = Dates.fiscalQuarter(q0.periodEnd)
        val reasons =
            buildList {
                val head =
                    buildString {
                        append(label).append(": ")
                        q0.revenue?.let {
                            append("revenue ").append(fmtCr(it))
                            revYoY?.let { g -> append(" (").append(pct(g)).append(" YoY)") }
                        }
                        q0.profit?.let {
                            append(", profit ").append(fmtCr(it))
                            profitYoY?.let { g ->
                                append(" (").append(pct(g)).append(" YoY)")
                            }
                        }
                    }
                add(head)
                if (m0 != null) add("Net margin %.1f%%".format(m0 * 100) + (marginBps?.let { " (%+.0f bps YoY)".format(it) } ?: ""))
                if ((q0.profit ?: 0.0) < 0) add("Loss-making quarter")
                if (pe != null) add("P/E %.1f on TTM EPS ₹%.2f".format(pe, ttmEps))
                if (qYoY == null) add("No year-ago quarter to compare")
                if (ageDays > 120) add("Latest results are $ageDays days old")
            }
        return FundamentalsResult(Component(score, evidence, reasons), q0, ttmEps, pe, revYoY, profitYoY, marginBps)
    }

    private fun growth(
        now: Double?,
        before: Double?,
    ): Double? {
        if (now == null || before == null || before == 0.0) return null
        return (now - before) / abs(before)
    }

    private fun margin(q: QuarterFacts): Double? {
        val r = q.revenue ?: return null
        val p = q.profit ?: return null
        return if (r > 0) p / r else null
    }
}

// ───────────────────────────── News ─────────────────────────────

data class TaggedNews(
    val publishedAt: Long,
    val sentiment: Double,
    val materiality: Double,
    val credibility: Double,
    val title: String,
    val source: String,
    /** Number of outlets that carried this story (after clustering). */
    val coverage: Int = 1,
)

object NewsScorer {
    /**
     * Weighted average sentiment over stories, time-decayed; each story counted once, with a bounded boost
     * for wide coverage. Shrinks toward 0 when there is little evidence.
     */
    fun score(
        items: List<TaggedNews>,
        nowMillis: Long,
        halfLifeDays: Double = 10.0,
        windowDays: Int = 30,
        coverageCap: Double = 3.0,
    ): Component {
        val dayMs = 86_400_000.0
        val recent = items.filter { (nowMillis - it.publishedAt) / dayMs in 0.0..windowDays.toDouble() }
        if (recent.isEmpty()) return Component(0.0, 0.0, listOf("No recent news"))
        val weighted =
            recent.map { n ->
                val age = (nowMillis - n.publishedAt) / dayMs
                val coverageBoost = min(1.0 + ln(n.coverage.coerceAtLeast(1).toDouble()) / ln(2.0), coverageCap)
                val w = n.materiality * n.credibility * exp(-ln(2.0) * age / halfLifeDays) * coverageBoost
                n to w
            }
        val totalW = weighted.sumOf { it.second }
        val score = clamp(weighted.sumOf { it.first.sentiment * it.second } / maxOf(totalW, 1.0))
        val top = weighted.filter { it.second > 0.05 }.sortedByDescending { abs(it.first.sentiment) * it.second }.take(3)
        val reasons =
            top.map { (n, _) ->
                "%s %s (%s%s)".format(
                    if (n.sentiment > 0.2) {
                        "▲"
                    } else if (n.sentiment < -0.2) {
                        "▼"
                    } else {
                        "•"
                    },
                    n.title,
                    n.source,
                    if (n.coverage > 1) ", ${n.coverage} outlets" else "",
                )
            }
        return Component(score, min(1.0, totalW), reasons.ifEmpty { listOf("Only low-impact news recently") })
    }
}

// ───────────────────────────── Insider (SEBI PIT) ─────────────────────────────

data class InsiderTrade(
    val date: Long,
    val person: String,
    val category: String,
    val mode: String,
    val securityType: String,
    val buyValue: Double,
    val sellValue: Double,
)

object InsiderScorer {
    private fun isInsider(category: String): Boolean {
        val c = category.lowercase()
        return "promoter" in c || "director" in c || "key managerial" in c || "kmp" in c
    }

    private fun counts(t: InsiderTrade): Boolean {
        val m = t.mode.lowercase()
        if ("esop" in m || "esos" in m || "off market" in m || "inter-se" in m || "gift" in m) return false
        return t.securityType.contains("equity", ignoreCase = true)
    }

    fun score(
        trades: List<InsiderTrade>,
        nowMillis: Long,
        windowDays: Int = 180,
    ): Component {
        val from = nowMillis - windowDays * 86_400_000L
        val relevant = trades.filter { it.date >= from && isInsider(it.category) && counts(it) }
        if (relevant.isEmpty()) return Component(0.0, 0.0, listOf("No open-market insider trades in ${windowDays}d"))
        val bought = relevant.sumOf { it.buyValue }
        val sold = relevant.sumOf { it.sellValue }
        // Insider selling is often for personal liquidity, so it counts half.
        val net = bought - 0.5 * sold
        val magnitude = min(1.0, log10(1 + abs(net) / 1e6) / 3.0) // ₹1 cr ≈ 0.35, ₹10 cr ≈ 0.67, ₹100 cr ≈ 1
        val score = if (net >= 0) magnitude else -magnitude
        val reasons =
            buildList {
                if (bought > 0) add("Insiders bought %s in %dd".format(fmtCr(bought), windowDays))
                if (sold > 0) add("Insiders sold %s in %dd".format(fmtCr(sold), windowDays))
                relevant
                    .filter { "promoter" in it.category.lowercase() && it.buyValue > 0 }
                    .maxByOrNull { it.buyValue }
                    ?.let { add("Largest promoter buy: ${it.person} ${fmtCr(it.buyValue)}") }
            }
        return Component(score, min(1.0, relevant.size / 3.0), reasons)
    }
}

// ───────────────────────────── Ownership (shareholding + pledge) ─────────────────────────────

data class OwnershipPoint(
    val date: LocalDate,
    val promoterPct: Double?,
    val pledgedPctOfPromoter: Double?,
)

object OwnershipScorer {
    /**
     * Evidence only comes from information: a change in promoter holding or a non-zero pledge.
     * Companies without a promoter group (e.g. HDFC Bank) or with flat, unpledged holdings carry no signal here.
     */
    fun score(points: List<OwnershipPoint>): Component {
        val ps = points.sortedByDescending { it.date }
        if (ps.isEmpty()) return Component(0.0, 0.0, listOf("No shareholding data"))
        val prom = ps.mapNotNull { p -> p.promoterPct?.let { p.date to it } }
        if (prom.isNotEmpty() && prom.all { it.second == 0.0 }) {
            return Component(0.0, 0.0, listOf("No promoter group (widely held)"))
        }
        val reasons = mutableListOf<String>()
        var score = 0.0
        var evidence = 0.0
        if (prom.size >= 2) {
            val now = prom.first().second
            val (dOld, old) = prom.last()
            val delta = now - old
            score += clamp(delta / 2.0) * 0.6
            evidence = maxOf(evidence, kotlin.math.min(0.7, kotlin.math.abs(delta) / 1.0))
            reasons += "Promoter holding %.2f%% (%+.2f pp since %s)".format(now, delta, dOld)
        } else if (prom.size == 1) {
            reasons += "Promoter holding %.2f%%".format(prom.first().second)
        }
        val pledge = ps.firstNotNullOfOrNull { it.pledgedPctOfPromoter }
        when {
            pledge == null -> {}

            pledge >= 50 -> {
                score -= 0.8
                evidence = maxOf(evidence, 0.8)
                reasons +=
                    "High promoter pledge: %.1f%% of promoter shares".format(pledge)
            }

            pledge >= 20 -> {
                score -= 0.4
                evidence = maxOf(evidence, 0.6)
                reasons +=
                    "Promoter pledge %.1f%% of promoter shares".format(pledge)
            }

            pledge > 0 -> {
                evidence = maxOf(evidence, 0.2)
                reasons += "Promoter pledge %.1f%% (low)".format(pledge)
            }

            else -> {
                reasons += "No promoter shares pledged"
            }
        }
        return Component(clamp(score), evidence, reasons.ifEmpty { listOf("Ownership stable") })
    }
}

// ───────────────────────────── Combined outlook ─────────────────────────────

enum class Outlook { BULLISH, NEUTRAL, BEARISH }

data class StockOutlook(
    val score: Double,
    val confidence: Double,
    val outlook: Outlook,
)

/** Label from a combined score. */
fun outlookOf(score: Double): Outlook =
    when {
        score >= 0.25 -> Outlook.BULLISH
        score <= -0.25 -> Outlook.BEARISH
        else -> Outlook.NEUTRAL
    }
