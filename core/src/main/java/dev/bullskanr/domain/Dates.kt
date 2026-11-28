package dev.bullskanr.domain

import java.time.LocalDate
import java.time.LocalDateTime
import java.time.OffsetDateTime
import java.time.ZoneId
import java.time.ZonedDateTime
import java.time.format.DateTimeFormatter
import java.time.format.DateTimeFormatterBuilder
import java.util.Locale

/** Date helpers for the formats NSE and RSS feeds use. All times are treated as IST. */
object Dates {
    val IST: ZoneId = ZoneId.of("Asia/Kolkata")

    private fun ci(pattern: String): DateTimeFormatter =
        DateTimeFormatterBuilder().parseCaseInsensitive().appendPattern(pattern).toFormatter(Locale.US)

    private val dateTimeFormats =
        listOf(
            ci("dd-MMM-yyyy HH:mm:ss"),
            ci("dd-MMM-yyyy HH:mm"),
            ci("yyyy-MM-dd HH:mm:ss"),
        )
    private val dateFormats = listOf(ci("dd-MMM-yyyy"), ci("yyyy-MM-dd"), ci("dd-MM-yyyy"))

    /** Parses "25-Nov-2026 15:00:58", "06-Apr-2026 16:07", "2026-11-25 15:00:58" → epoch millis (IST). */
    fun parseDateTime(s: String?): Long? {
        val t = s?.trim()?.takeIf { it.isNotEmpty() && it != "-" } ?: return null
        for (f in dateTimeFormats) {
            runCatching {
                return LocalDateTime
                    .parse(t, f)
                    .atZone(IST)
                    .toInstant()
                    .toEpochMilli()
            }
        }
        return parseDate(t)?.atStartOfDay(IST)?.toInstant()?.toEpochMilli()
    }

    /** Parses "30-SEP-2026", "2026-09-30", "30-09-2026". */
    fun parseDate(s: String?): LocalDate? {
        val t = s?.trim()?.takeIf { it.isNotEmpty() && it != "-" } ?: return null
        for (f in dateFormats) {
            runCatching { return LocalDate.parse(t, f) }
        }
        return null
    }

    /** RFC 822 dates used by RSS ("Tue, 25 Nov 2026 09:30:00 GMT" / "+0530"). */
    fun parseRss(s: String?): Long? {
        val t = s?.trim()?.takeIf { it.isNotEmpty() } ?: return null
        return runCatching {
            ZonedDateTime
                .parse(t, DateTimeFormatter.RFC_1123_DATE_TIME)
                .toInstant()
                .toEpochMilli()
        }.getOrNull() ?: runCatching {
            OffsetDateTime
                .parse(t)
                .toInstant()
                .toEpochMilli()
        }.getOrNull() ?: parseDateTime(t)
    }

    /** Indian fiscal label: quarter ending 2026-09-30 → "Q2 FY27". */
    fun fiscalQuarter(periodEnd: LocalDate): String {
        val m = periodEnd.monthValue
        val q = ((m - 4 + 12) % 12) / 3 + 1
        val fy = if (m >= 4) periodEnd.year + 1 else periodEnd.year
        return "Q$q FY${fy % 100}"
    }

    val nseQuery: DateTimeFormatter = DateTimeFormatter.ofPattern("dd-MM-yyyy", Locale.US)
}
