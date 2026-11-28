package dev.bullskanr.domain

import java.time.LocalDate
import java.time.temporal.ChronoUnit
import kotlin.math.abs
import kotlin.math.log10
import kotlin.math.min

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
    /** Modes NSE leaves unspecified; in its PIT data these behave like market trades (see docs/backtest/FINDINGS.md). */
    private val UNSPECIFIED_MODES = setOf("", "-", "others", "other", "na")

    private fun isInsider(category: String): Boolean {
        val c = category.lowercase()
        return "promoter" in c || "director" in c || "key managerial" in c || "kmp" in c
    }

    /**
     * Open-market trades only (NSE PIT modes "Market Purchase" and "Market Sale", plus trades NSE files with no mode).
     * ESOPs, conversions, preferential allotments, pledges, gifts, mergers and transfers say nothing about what an
     * insider thinks the shares are worth, and the reasons call these trades "open-market" (SCORE-08).
     */
    private fun counts(t: InsiderTrade): Boolean {
        val m = t.mode.lowercase().trim()
        val openMarket = ("market purchase" in m || "market sale" in m) && "off market" !in m
        return (openMarket || m in UNSPECIFIED_MODES) && t.securityType.contains("equity", ignoreCase = true)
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
    /** A pledge figure older than this, measured from the latest shareholding row, is stale. */
    private const val PLEDGE_MAX_LAG_DAYS = 100L

    /** How far back the promoter holding is compared: about 8 quarters, the history the app keeps. */
    private const val BASELINE_MONTHS = 24L

    /** A baseline this much older than [BASELINE_MONTHS] is too old: a sale long ago must stop counting. */
    private const val BASELINE_SLACK_MONTHS = 3L

    /** The newest point that can serve as a baseline: at least a quarter-ish before the latest. */
    private const val MIN_BASELINE_GAP_MONTHS = 2L

    /**
     * The holding to compare the latest with: the point closest to two years earlier, at most 27 months back (SCORE-02).
     * Not the oldest row ever stored, which would score a sale from years ago for ever. Not one year: in the backtest a
     * year-on-year change lost the signal (126-day rank IC -0.04, against +0.02 for two years).
     */
    private fun baseline(prom: List<Pair<LocalDate, Double>>): Pair<LocalDate, Double>? {
        val latest = prom.first().first
        val target = latest.minusMonths(BASELINE_MONTHS)
        return prom
            .drop(1)
            .filter {
                !it.first.isBefore(latest.minusMonths(BASELINE_MONTHS + BASELINE_SLACK_MONTHS)) &&
                    !it.first.isAfter(latest.minusMonths(MIN_BASELINE_GAP_MONTHS))
            }.minByOrNull { abs(ChronoUnit.DAYS.between(it.first, target)) }
    }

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
        val base = if (prom.isEmpty()) null else baseline(prom)
        if (base != null) {
            val now = prom.first().second
            val (dOld, old) = base
            val delta = now - old
            score += clamp(delta / 2.0) * 0.6
            evidence = maxOf(evidence, min(0.7, abs(delta) / 1.0))
            reasons += "Promoter holding %.2f%% (%+.2f pp since %s)".format(now, delta, dOld)
        } else if (prom.isNotEmpty()) {
            reasons += "Promoter holding %.2f%%".format(prom.first().second)
        }
        // Only a current pledge counts: an older figure is stale once newer quarters exist (SCORE-02).
        val latest = ps.first().date
        val pledge =
            ps
                .firstOrNull { it.pledgedPctOfPromoter != null }
                ?.takeIf { !it.date.isBefore(latest.minusDays(PLEDGE_MAX_LAG_DAYS)) }
                ?.pledgedPctOfPromoter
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
