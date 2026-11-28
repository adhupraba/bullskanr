package dev.bullskanr.domain.macro

import dev.bullskanr.domain.Component
import dev.bullskanr.domain.IndianNumbers
import kotlin.math.abs
import kotlin.math.exp
import kotlin.math.ln
import kotlin.math.min
import kotlin.math.tanh

/**
 * Macro/geopolitical forces the on-device model can attach to a market-wide story.
 * Direction +1 means the factor moves in the named direction (e.g. crude_oil +1 = oil price up,
 * inr_strength +1 = rupee stronger, war_conflict +1 = escalation, global_risk_off +1 = sell-off).
 */
enum class MacroFactor(
    val wire: String,
    val label: String,
) {
    CRUDE_OIL("crude_oil", "crude oil"),
    INR_STRENGTH("inr_strength", "rupee strength"),
    RATES_INDIA("rates_india", "Indian interest rates"),
    RATES_US("rates_us", "US interest rates"),
    US_TRADE_RESTRICTION("us_trade_restriction", "US trade restrictions"),
    US_VISA_RESTRICTION("us_visa_restriction", "US visa restrictions"),
    CHINA_DEMAND("china_demand", "China demand"),
    WAR_CONFLICT("war_conflict", "war / conflict"),
    GLOBAL_RISK_OFF("global_risk_off", "global risk-off"),
    FII_FLOWS("fii_flows", "foreign investor inflows"),
    COMMODITY_METALS("commodity_metals", "metal prices"),
    MONSOON_AGRI("monsoon_agri", "monsoon / farm output"),
    SECTOR_POLICY("sector_policy", "sector policy"),
    ;

    companion object {
        private val byWire = entries.associateBy { it.wire }

        fun fromWire(s: String): MacroFactor? = byWire[s.trim().lowercase()]
    }
}

enum class Persistence { TRANSIENT, LASTING }

/** One factor movement extracted from one macro story. */
data class MacroShock(
    val publishedAt: Long,
    val factor: MacroFactor,
    /** −1..1 in the factor's named direction. */
    val direction: Double,
    /** 0..1 how big the move is. */
    val magnitude: Double,
    val credibility: Double,
    val indiaRelevance: Double,
    val persistence: Persistence,
    /** For SECTOR_POLICY: sector buckets the policy targets (direction applies to them directly). */
    val sectors: List<String> = emptyList(),
    val title: String,
    val source: String,
)

object MacroScorer {
    private const val DAY_MS = 86_400_000.0

    /** One story's reliability today: credibility × India relevance × time decay. */
    private data class Report(
        val shock: MacroShock,
        val weight: Double,
    )

    /** One force (factor) acting on the sector, built from every report about it. */
    private data class Force(
        val factor: MacroFactor,
        /** Reliability-weighted average of direction × magnitude across the reports. */
        val move: Double,
        /** Signed effect on this stock: sensitivity × move × the best report's reliability. */
        val effect: Double,
        /** The most reliable report, quoted in the reasons. */
        val lead: MacroShock,
        val reports: Int,
    )

    /**
     * Macro component for one stock. Reports are grouped by force (crude oil, Indian rates, rupee, …) because several
     * articles about one RBI hike describe one move, not several: each force counts once, with its move averaged over
     * the reports (weighted by credibility, India relevance and recency, so conflicting reports offset) and its
     * strength taken from the most reliable report. The forces' effects (sector exposure × move × strength) are then
     * summed and squashed to −1..1. With one report per force this equals the former per-story sum; it only stops a
     * busy news day from stacking duplicates until every sector hits the limit.
     */
    fun score(
        sector: String,
        shocks: List<MacroShock>,
        exposure: (sector: String, factor: String) -> Double,
        nowMillis: Long,
        transientHalfLifeDays: Double,
        lastingHalfLifeDays: Double,
        windowDays: Int = 30,
    ): Component {
        val reports =
            shocks.mapNotNull { s ->
                val ageDays = (nowMillis - s.publishedAt) / DAY_MS
                if (ageDays < 0 || ageDays > windowDays) return@mapNotNull null
                if (sensitivity(sector, s, exposure) == 0.0) return@mapNotNull null
                val half = if (s.persistence == Persistence.LASTING) lastingHalfLifeDays else transientHalfLifeDays
                Report(s, s.credibility * s.indiaRelevance * exp(-ln(2.0) * ageDays / half))
            }
        val forces =
            reports.groupBy { it.shock.factor }.mapNotNull { (factor, group) ->
                val total = group.sumOf { it.weight }
                if (total <= 0.0) return@mapNotNull null
                val move = group.sumOf { it.weight * it.shock.direction * it.shock.magnitude } / total
                val lead = group.maxBy { it.weight }
                val effect = sensitivity(sector, lead.shock, exposure) * move * lead.weight
                if (abs(effect) < 1e-4) null else Force(factor, move, effect, lead.shock, group.size)
            }
        if (forces.isEmpty()) return Component(0.0, 0.0, listOf("No macro events affecting this sector recently"))
        val raw = forces.sumOf { it.effect }
        val evidence = min(1.0, forces.sumOf { abs(it.effect) } * 2)
        val reasons =
            forces.sortedByDescending { abs(it.effect) }.take(3).map { f ->
                val arrow = if (f.effect > 0) "▲" else "▼"
                // A policy has no up/down of its own: its effect on the sector is the arrow in front.
                val move = if (f.factor == MacroFactor.SECTOR_POLICY) "" else (if (f.move > 0) " ↑" else " ↓")
                val more = if (f.reports > 1) " · ${f.reports} stories" else ""
                "$arrow ${f.factor.label}$move: ${f.lead.title} (${f.lead.source})$more"
            }
        return Component(tanh(raw * 1.5), evidence, reasons)
    }

    /** How much this sector moves with the shock's factor; a sector policy applies only to the sectors it names. */
    private fun sensitivity(
        sector: String,
        s: MacroShock,
        exposure: (sector: String, factor: String) -> Double,
    ): Double =
        if (s.factor == MacroFactor.SECTOR_POLICY) {
            if (sector in s.sectors) 1.0 else 0.0
        } else {
            exposure(sector, s.factor.wire)
        }
}

/** Market-wide risk appetite from India VIX, Nifty trend/drawdown and foreign flows. −1 risk-off … +1 risk-on. */
data class RegimeInputs(
    val vix: Double? = null,
    val vixChange5d: Double? = null,
    val nifty20dReturn: Double? = null,
    val niftyDrawdown: Double? = null,
    val fiiNet5dCrore: Double? = null,
)

object RegimeScorer {
    private fun clamp(x: Double) = x.coerceIn(-1.0, 1.0)

    fun score(r: RegimeInputs): Component {
        val parts = mutableListOf<Pair<Double, Double>>()
        val reasons = mutableListOf<String>()
        r.vix?.let { v ->
            parts += clamp(-(v - 16.0) / 8.0) to 0.35
            reasons += "India VIX %.1f".format(v) + (r.vixChange5d?.let { " (%+.0f%% in 5d)".format(it * 100) } ?: "") +
                when {
                    v >= 22 -> ": high fear"
                    v >= 18 -> ": elevated"
                    v <= 13 -> ": calm"
                    else -> ""
                }
        }
        r.vixChange5d?.let { parts += clamp(-it / 0.25) to 0.15 }
        r.nifty20dReturn?.let {
            parts += clamp(it / 0.05) to 0.2
            reasons += "Nifty 20-day %+.1f%%".format(it * 100)
        }
        r.niftyDrawdown?.let { d ->
            parts += clamp(-(d - 0.05) / 0.10) to 0.15
            if (d > 0.05) reasons += "Nifty %.1f%% below recent high".format(d * 100)
        }
        r.fiiNet5dCrore?.let {
            parts += clamp(it / 15_000.0) to 0.15
            reasons += "Foreign investors net %s%s cr (5d)".format(if (it >= 0) "+" else "", IndianNumbers.format(it))
        }
        if (parts.isEmpty()) return Component(0.0, 0.0, listOf("Market data unavailable"))
        val w = parts.sumOf { it.second }
        val score = parts.sumOf { it.first * it.second } / w
        val label =
            when {
                score <= -0.4 -> "Market mood: risk-off"
                score >= 0.4 -> "Market mood: risk-on"
                else -> "Market mood: neutral"
            }
        // A neutral market carries no information, so it shouldn't dilute stock-specific evidence.
        return Component(score, min(1.0, w) * min(1.0, abs(score) * 2), listOf(label) + reasons)
    }
}
