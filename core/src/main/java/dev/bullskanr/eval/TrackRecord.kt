package dev.bullskanr.eval

import java.time.LocalDate
import java.util.TreeMap

/** One issued signal (the last one per stock per day); it is entered at the next trading day's close. */
data class SignalPoint(
    val symbol: String,
    val day: LocalDate,
    val action: String,
    val score: Double,
)

data class SignalOutcome(
    val signal: SignalPoint,
    val horizon: Int,
    val excess: Double,
)

data class ActionStats(
    val action: String,
    val n: Int,
    val meanExcess: Double,
    val hitRate: Double,
)

data class TrackSummary(
    val horizon: Int,
    val n: Int,
    val byAction: List<ActionStats>,
    val rankIc: Double,
)

/**
 * Live check of the app's own advice: for each past signal, the stock's return over the next N trading days
 * minus the Nifty 50's. "Hit" = BUY/ADD/HOLD/WATCH beat the index, SELL/TRIM/AVOID lagged it.
 */
object TrackRecord {
    private val bullish = setOf("BUY", "ADD")
    private val bearish = setOf("SELL", "TRIM", "AVOID")

    fun outcomes(
        signals: List<SignalPoint>,
        closes: Map<String, TreeMap<LocalDate, Double>>,
        nifty: TreeMap<LocalDate, Double>,
        horizons: List<Int> = listOf(5, 21, 63),
    ): List<SignalOutcome> =
        signals.flatMap { s ->
            val series = closes[s.symbol] ?: return@flatMap emptyList()
            // Enter on the next trading day's close: a verdict is stored after the run, often after the market closed, so
            // the signal day's own close (and any gap that followed news) was never really available (EVAL-01).
            val entry = series.higherEntry(s.day) ?: return@flatMap emptyList()
            val n0 = nifty.floorEntry(entry.key)?.value ?: return@flatMap emptyList()
            horizons.mapNotNull { hz ->
                val after = series.tailMap(entry.key, false).entries.take(hz)
                if (after.size < hz) return@mapNotNull null
                val n1 = nifty.floorEntry(after.last().key)?.value ?: return@mapNotNull null
                SignalOutcome(s, hz, (after.last().value / entry.value - 1) - (n1 / n0 - 1))
            }
        }

    fun summarize(outcomes: List<SignalOutcome>): List<TrackSummary> =
        outcomes.groupBy { it.horizon }.toSortedMap().map { (hz, xs) ->
            val byAction =
                xs
                    .groupBy { it.signal.action }
                    .map { (a, ys) ->
                        val e = ys.map { it.excess }
                        val hit =
                            when (a) {
                                in bearish -> e.count { it < 0 }
                                else -> e.count { it > 0 }
                            }
                        ActionStats(a, ys.size, e.average(), hit.toDouble() / ys.size)
                    }.sortedBy { listOf("BUY", "ADD", "HOLD", "WATCH", "TRIM", "SELL", "AVOID").indexOf(it.action) }
            TrackSummary(hz, xs.size, byAction, GoldMetrics.spearman(xs.map { it.signal.score }, xs.map { it.excess }))
        }

    /** Did bullish calls beat bearish calls? The simplest end-to-end test of the whole system. */
    fun bullMinusBear(
        outcomes: List<SignalOutcome>,
        horizon: Int,
    ): Double? {
        val xs = outcomes.filter { it.horizon == horizon }
        val b = xs.filter { it.signal.action in bullish }.map { it.excess }
        val s = xs.filter { it.signal.action in bearish }.map { it.excess }
        return if (b.isEmpty() || s.isEmpty()) null else b.average() - s.average()
    }
}
