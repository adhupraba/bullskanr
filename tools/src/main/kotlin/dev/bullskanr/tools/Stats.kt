package dev.bullskanr.tools

import kotlin.math.ceil
import kotlin.math.sqrt

/** Statistics for the backtest that the plain formulas get wrong on overlapping monthly samples. */
object Stats {
    /** Trading days per monthly rebalance step. */
    private const val TRADING_DAYS_PER_MONTH = 21.0

    /**
     * How many neighbouring monthly samples share forward returns at horizon [hz] (trading days): 0 for one month,
     * 2 for three months, 5 for six.
     */
    fun overlapLags(hz: Int): Int = (ceil(hz / TRADING_DAYS_PER_MONTH).toInt() - 1).coerceAtLeast(0)

    /**
     * t-stat of the mean of [xs] (in time order) with Newey-West standard errors over [lags] lags (Bartlett weights),
     * so autocorrelated samples aren't counted as independent. NaN when there is too little data or no variance.
     */
    fun neweyWestT(
        xs: List<Double>,
        lags: Int,
    ): Double {
        val n = xs.size
        if (n < 2) return Double.NaN
        val m = xs.average()
        val d = xs.map { it - m }

        fun gamma(l: Int) = (l until n).sumOf { d[it] * d[it - l] } / n
        var v = gamma(0)
        for (l in 1..minOf(lags, n - 1)) v += 2 * (1 - l.toDouble() / (lags + 1)) * gamma(l)
        return if (v > 0) m / sqrt(v / n) else Double.NaN
    }
}
