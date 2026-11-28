package dev.bullskanr.domain

import java.time.LocalDate
import java.time.temporal.ChronoUnit
import kotlin.math.abs
import kotlin.math.exp
import kotlin.math.ln
import kotlin.math.min

/** A component score in −1..1 plus how much evidence backs it (0..1) and human-readable reasons. */
data class Component(
    val score: Double,
    val evidence: Double,
    val reasons: List<String>,
)

internal fun clamp(
    x: Double,
    lo: Double = -1.0,
    hi: Double = 1.0,
) = x.coerceIn(lo, hi)

internal fun crore(rupees: Double) = rupees / 1e7

internal fun fmtCr(rupees: Double): String = "₹" + IndianNumbers.format(crore(rupees)) + " cr"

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
        // Fresh until the next results are due; only then is a company late (SCORE-06).
        val freshUntil = freshDays(q0.periodEnd)
        val freshness =
            when {
                ageDays <= freshUntil -> 1.0
                ageDays <= freshUntil + QUARTER_DAYS -> 0.6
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
                if (ageDays > freshUntil) add("Latest results are $ageDays days old")
            }
        return FundamentalsResult(Component(score, evidence, reasons), q0, ttmEps, pe, revYoY, profitYoY, marginBps)
    }

    /** Grace after the due date for filing delays and our own fetch. */
    private const val RESULTS_GRACE_DAYS = 5L
    private const val QUARTER_DAYS = 91L

    /**
     * Days after [periodEnd] that its results stay the latest a company may have published: until the next quarter's
     * results are due under SEBI LODR (45 days after quarter end; 60 for the March year-end results) plus a few days.
     * About 142 days normally, 155 for the December quarter (its successor is the March results).
     */
    internal fun freshDays(periodEnd: LocalDate): Long {
        val next = periodEnd.plusMonths(3).let { it.withDayOfMonth(it.lengthOfMonth()) }
        val due = next.plusDays(if (next.monthValue == MARCH) ANNUAL_RESULTS_DAYS else QUARTERLY_RESULTS_DAYS)
        return ChronoUnit.DAYS.between(periodEnd, due) + RESULTS_GRACE_DAYS
    }

    private const val MARCH = 3
    private const val QUARTERLY_RESULTS_DAYS = 45L
    private const val ANNUAL_RESULTS_DAYS = 60L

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
