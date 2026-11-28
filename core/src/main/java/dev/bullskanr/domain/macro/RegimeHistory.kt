package dev.bullskanr.domain.macro

import java.time.LocalDate

/**
 * Builds [RegimeInputs] from stored history, using only recent data (SCORE-13): after a gap (phone off, NSE down) a
 * "5-day" FII figure would otherwise span weeks and an old VIX would pass for today's. A stale input is left out,
 * which lowers the regime's evidence instead of feeding it old numbers.
 */
object RegimeHistory {
    /** The latest point of an input must be at most this old. */
    const val MAX_AGE_DAYS = 7L

    private const val FII_DAYS = 5
    private const val VIX_CHANGE_SESSIONS = 5
    private const val NIFTY_RETURN_SESSIONS = 20
    private const val DRAWDOWN_MIN_SESSIONS = 20
    private const val DRAWDOWN_SESSIONS = 250

    /** [vix], [nifty] and [fii] are (date, value) in any order; [fii] values are net crore per day. */
    fun inputs(
        today: LocalDate,
        vix: List<Pair<LocalDate, Double>>,
        nifty: List<Pair<LocalDate, Double>>,
        fii: List<Pair<LocalDate, Double>>,
    ): RegimeInputs {
        val since = today.minusDays(MAX_AGE_DAYS)
        val v = vix.sortedBy { it.first }.takeIf { it.lastOrNull()?.first?.isBefore(since) == false }.orEmpty()
        val n = nifty.sortedBy { it.first }.takeIf { it.lastOrNull()?.first?.isBefore(since) == false }.orEmpty()
        val flows = fii.filter { !it.first.isBefore(since) }.sortedByDescending { it.first }.take(FII_DAYS)
        return RegimeInputs(
            vix = v.lastOrNull()?.second,
            vixChange5d = if (v.size > VIX_CHANGE_SESSIONS) v.last().second / v[v.size - 1 - VIX_CHANGE_SESSIONS].second - 1 else null,
            nifty20dReturn =
                if (n.size >
                    NIFTY_RETURN_SESSIONS
                ) {
                    n.last().second / n[n.size - 1 - NIFTY_RETURN_SESSIONS].second - 1
                } else {
                    null
                },
            niftyDrawdown =
                if (n.size >=
                    DRAWDOWN_MIN_SESSIONS
                ) {
                    1 - n.last().second / n.takeLast(DRAWDOWN_SESSIONS).maxOf { it.second }
                } else {
                    null
                },
            fiiNet5dCrore = flows.takeIf { it.isNotEmpty() }?.sumOf { it.second },
        )
    }
}
