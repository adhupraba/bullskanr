package dev.bullskanr.ui.format

import dev.bullskanr.domain.Dates
import dev.bullskanr.domain.IndianNumbers
import java.time.Instant
import java.time.LocalDate
import java.time.format.DateTimeFormatter
import java.util.Locale
import kotlin.math.abs
import kotlin.math.roundToLong

// All times are shown in IST, the exchange's time zone. Formatters are immutable, so they're built once.
private val dateTime = DateTimeFormatter.ofPattern("dd MMM, HH:mm").withZone(Dates.IST)
private val date = DateTimeFormatter.ofPattern("dd MMM yyyy").withZone(Dates.IST)
private val dayMonth = DateTimeFormatter.ofPattern("d MMM").withZone(Dates.IST)
private val isoDayDate = DateTimeFormatter.ofPattern("d MMM yyyy")

/** "27 Nov, 18:04", or "—" when unknown (null or 0). */
fun formatDateTime(ms: Long?): String = ms?.takeIf { it > 0 }?.let { dateTime.format(Instant.ofEpochMilli(it)) } ?: "—"

/** "27 Nov 2026", or "—" when unknown (null or 0). */
fun formatDate(ms: Long?): String = ms?.takeIf { it > 0 }?.let { date.format(Instant.ofEpochMilli(it)) } ?: "—"

/** Formats an ISO yyyy-MM-dd date string as "5 Nov 2026". */
fun formatIsoDate(iso: String): String = LocalDate.parse(iso).format(isoDayDate)

/** Exact price: "₹1,593.40", "₹12,34,567.00", or "—" (Indian grouping). */
fun formatRupees(x: Double?): String = x?.let { "₹" + IndianNumbers.format(it, 2) } ?: "—"

/** Whole rupees in Indian grouping: "₹12,34,567". */
fun formatWholeRupees(x: Double): String = IndianNumbers.rupees(x)

/** A share count: "1,250", "10.5" (never rounded, Indian grouping). */
fun formatQty(x: Double): String =
    if (x == Math.rint(x)) IndianNumbers.group(x.toLong()) else IndianNumbers.format(x, QTY_DECIMALS).trimEnd('0').trimEnd('.')

/**
 * Indian-style rounded amount: "₹12.4 cr", "₹38.0 lakh", "₹45,200". The unit is chosen after rounding, so 99,96,000
 * shows as "₹1.0 cr", not "₹100.0 lakh" (UI-05). Negative amounts get a leading minus.
 */
fun formatInr(x: Double): String {
    val sign = if (x < 0) "−" else ""
    val r = abs(x)
    val crore = r / CRORE
    val lakh = r / LAKH
    return sign +
        when {
            roundTo1(crore) >= WHOLE_CRORE_FROM -> "₹" + IndianNumbers.format(crore) + " cr"
            roundTo1(lakh) >= LAKHS_PER_CRORE -> "₹%s cr".format(String.format(Locale.ROOT, "%.1f", crore))
            r.roundToLong() >= LAKH -> "₹%s lakh".format(String.format(Locale.ROOT, "%.1f", lakh))
            else -> IndianNumbers.rupees(r)
        }
}

/** "today" for [isoDate] today, else "on 27 Nov": a price from Friday must not read as today's (UI-06). */
fun formatDayLabel(
    isoDate: String,
    today: LocalDate = LocalDate.now(Dates.IST),
): String = LocalDate.parse(isoDate).let { if (it == today) "today" else "on " + it.format(shortDayMonth) }

private const val LAKH = 1e5
private const val CRORE = 1e7
private const val LAKHS_PER_CRORE = 100.0

/** From ₹100 crore up, whole crores ("₹1,234 cr") read better than one decimal. */
private const val WHOLE_CRORE_FROM = 100.0
private const val QTY_DECIMALS = 4
private val shortDayMonth = DateTimeFormatter.ofPattern("d MMM")

private fun roundTo1(x: Double) = Math.round(x * 10) / 10.0

/** "just now", "3h ago", "2d ago", else "12 Nov". */
fun formatAgo(
    ms: Long,
    now: Long = System.currentTimeMillis(),
): String {
    val minutes = (now - ms) / 60_000
    return when {
        minutes < 1 -> "just now"
        minutes < 60 -> "${minutes}m ago"
        minutes < 24 * 60 -> "${minutes / 60}h ago"
        minutes < 7 * 24 * 60 -> "${minutes / (24 * 60)}d ago"
        else -> dayMonth.format(Instant.ofEpochMilli(ms))
    }
}
