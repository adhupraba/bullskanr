package dev.bullskanr.ui.format

import dev.bullskanr.domain.Dates
import java.time.Instant
import java.time.LocalDate
import java.time.format.DateTimeFormatter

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

/** Exact price: "₹1,593.40", or "—". */
fun formatRupees(x: Double?): String = x?.let { "₹%,.2f".format(it) } ?: "—"

/** Indian-style rounded amount: "₹12.4 cr", "₹38.0 lakh", "₹45,200". */
fun formatInr(x: Double): String =
    when {
        x >= 1e9 -> "₹%,.0f cr".format(x / 1e7)
        x >= 1e7 -> "₹%.1f cr".format(x / 1e7)
        x >= 1e5 -> "₹%.1f lakh".format(x / 1e5)
        else -> "₹%,.0f".format(x)
    }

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
