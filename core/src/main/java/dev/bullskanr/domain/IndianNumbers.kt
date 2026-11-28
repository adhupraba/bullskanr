package dev.bullskanr.domain

import java.util.Locale
import kotlin.math.abs
import kotlin.math.roundToLong

/**
 * Indian digit grouping (12,34,567: the last three digits, then pairs), used for every rupee amount and share count
 * the app shows. `String.format("%,")` groups in threes only, so it printed ₹1,234,567 next to "lakh" and "crore".
 */
object IndianNumbers {
    private const val MINUS = '−'

    /** Groups a whole number: 1234567 → "12,34,567", -1234 → "−1,234". */
    fun group(n: Long): String {
        val digits = abs(n).toString()
        val grouped =
            if (digits.length <= 3) {
                digits
            } else {
                val head = digits.dropLast(3)
                head
                    .reversed()
                    .chunked(2)
                    .joinToString(",")
                    .reversed() + "," + digits.takeLast(3)
            }
        return if (n < 0) "$MINUS$grouped" else grouped
    }

    /** [x] rounded to [decimals] places, grouped: 1234567.891 with 2 → "12,34,567.89". */
    fun format(
        x: Double,
        decimals: Int = 0,
    ): String {
        val fixed = String.format(Locale.ROOT, "%.${decimals}f", abs(x))
        val whole = fixed.substringBefore('.')
        val frac = fixed.substringAfter('.', "")
        val body = group(whole.toLong()) + if (frac.isNotEmpty()) ".$frac" else ""
        return if (x < 0 && fixed.any { it in '1'..'9' }) "$MINUS$body" else body
    }

    /** Whole rupees: "₹12,34,567". */
    fun rupees(x: Double): String = (if (x < 0 && abs(x).roundToLong() > 0) "$MINUS" else "") + "₹" + group(abs(x).roundToLong())
}
