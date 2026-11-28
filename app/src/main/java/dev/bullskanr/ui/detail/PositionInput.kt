package dev.bullskanr.ui.detail

import java.math.BigDecimal
import java.time.LocalDate

/** Pure parsing and prefill for the position sheet (UI-04), so they can be tested without a device. */
internal object PositionInput {
    /** No-break space, which some keyboards insert as a thousands separator. */
    private const val NO_BREAK_SPACE = 0xA0

    /**
     * A stored number as the user would type it: no rounding ("10.5" stays 10.5 shares, not 11) and no trailing ".0".
     */
    fun prefill(x: Double): String = BigDecimal(x.toString()).stripTrailingZeros().toPlainString()

    /**
     * A typed amount, read with the phone's [decimalSeparator]: with "," for decimals, "1.234,50" is 1234.5; with ".",
     * "1,234.50" is 1234.5. Under "." a lone comma followed by one or two digits ("1234,50") is a decimal comma typed
     * by habit, not a thousands separator, so it is refused (null) rather than read as 123450.
     */
    fun parseAmount(
        text: String,
        decimalSeparator: Char,
    ): Double? {
        val t = text.trim().replace(" ", "").replace(Char(NO_BREAK_SPACE).toString(), "")
        if (t.isEmpty()) return null
        val normal =
            if (decimalSeparator == ',') {
                t.replace(".", "").replace(',', '.')
            } else {
                if (!t.contains('.') && decimalComma.matches(t)) return null
                t.replace(",", "")
            }
        return normal.toDoubleOrNull()?.takeIf { it.isFinite() }
    }

    /** True for a buy date after [today]: a position can't have been bought in the future. */
    fun isFuture(
        isoDate: String?,
        today: LocalDate,
    ): Boolean = isoDate?.let { runCatching { LocalDate.parse(it).isAfter(today) }.getOrDefault(false) } ?: false

    private val decimalComma = Regex("""^\d+,\d{1,2}$""")
}
