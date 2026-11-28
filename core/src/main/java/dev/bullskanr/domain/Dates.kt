package dev.bullskanr.domain

import java.time.LocalDate
import java.time.LocalDateTime
import java.time.OffsetDateTime
import java.time.ZoneId
import java.time.ZoneOffset
import java.time.ZonedDateTime
import java.time.format.DateTimeFormatter
import java.time.format.DateTimeFormatterBuilder
import java.time.temporal.ChronoField
import java.util.Locale

/** Date helpers for NSE filings, RSS feeds, and news APIs. Naive NSE formats use IST; UTC helpers use UTC. */
object Dates {
    val IST: ZoneId = ZoneId.of("Asia/Kolkata")

    private fun ci(pattern: String): DateTimeFormatter =
        DateTimeFormatterBuilder().parseCaseInsensitive().appendPattern(pattern).toFormatter(Locale.US)

    private val whitespaceRun = Regex("\\s+")
    private val weekdayPrefix =
        Regex(
            "^(?:Monday|Tuesday|Wednesday|Thursday|Friday|Saturday|Sunday|" +
                "Mon|Tue|Tues|Wed|Thu|Thur|Thurs|Fri|Sat|Sun)\\s*,?\\s+",
            RegexOption.IGNORE_CASE,
        )

    private val tzOffsets =
        mapOf(
            "IST" to "+05:30",
            "GMT" to "+00:00",
            "UTC" to "+00:00",
            "UT" to "+00:00",
            "Z" to "+00:00",
            "EST" to "-05:00",
            "EDT" to "-04:00",
            "PST" to "-08:00",
            "PDT" to "-07:00",
            "CST" to "-06:00",
            "CDT" to "-05:00",
            "BST" to "+01:00",
            "CET" to "+01:00",
            "CEST" to "+02:00",
            "JST" to "+09:00",
            "SGT" to "+08:00",
        )

    private val dateTimeFormats =
        listOf(
            ci("dd-MMM-yyyy HH:mm:ss"),
            ci("dd-MMM-yyyy HH:mm"),
            ci("yyyy-MM-dd HH:mm:ss"),
        )
    private val dateFormats = listOf(ci("dd-MMM-yyyy"), ci("yyyy-MM-dd"), ci("dd-MM-yyyy"))

    private val isoOffsetNoColon: DateTimeFormatter =
        DateTimeFormatterBuilder()
            .parseCaseInsensitive()
            .append(DateTimeFormatter.ISO_LOCAL_DATE_TIME)
            .appendOffset("+HHMM", "Z")
            .toFormatter(Locale.US)

    private val explicitTzFormats =
        listOf(
            ci("dd MMM yyyy HH:mm:ss XXX"),
            ci("dd MMM yyyy HH:mm:ss Z"),
            ci("d MMM yyyy HH:mm:ss XXX"),
            ci("d MMM yyyy HH:mm:ss Z"),
            ci("dd MMM yyyy HH:mm XXX"),
            ci("dd MMM yyyy HH:mm Z"),
            ci("d MMM yyyy HH:mm XXX"),
            ci("d MMM yyyy HH:mm Z"),
            ci("yyyy-MM-dd HH:mm:ss XXX"),
            ci("yyyy-MM-dd HH:mm:ss Z"),
            ci("yyyy-MM-dd HH:mm:ssXXX"),
            ci("yyyy-MM-dd HH:mm:ssZ"),
            isoOffsetNoColon,
        )

    private val spaceIsoFraction: DateTimeFormatter =
        DateTimeFormatterBuilder()
            .parseCaseInsensitive()
            .appendPattern("yyyy-MM-dd HH:mm:ss")
            .optionalStart()
            .appendFraction(ChronoField.NANO_OF_SECOND, 1, 9, true)
            .optionalEnd()
            .toFormatter(Locale.US)

    private val utcDateTimeFormats =
        listOf(
            DateTimeFormatter.ISO_LOCAL_DATE_TIME,
            spaceIsoFraction,
            ci("yyyy-MM-dd HH:mm"),
            ci("dd-MMM-yyyy HH:mm:ss"),
            ci("dd-MMM-yyyy HH:mm"),
        )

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

    /**
     * Lenient parser for RFC 822 / RFC 1123 and ISO 8601 dates used by RSS feeds and news APIs.
     * Honors explicit offsets or named timezones (even when the weekday is wrong); returns null if unparseable.
     */
    fun parseRss(s: String?): Long? {
        val t = s?.trim()?.takeIf { it.isNotEmpty() } ?: return null
        return parseExplicitOffsetOrTz(t) ?: parseDateTime(t)
    }

    /**
     * Parses timestamps with explicit offsets/timezones, or naive date-time formats (such as NewsData.io
     * `pubDate`) as UTC rather than IST. Returns null if unparseable.
     */
    fun parseUtcDateTime(s: String?): Long? {
        val t = s?.trim()?.takeIf { it.isNotEmpty() && it != "-" } ?: return null
        parseExplicitOffsetOrTz(t)?.let { return it }
        for (f in utcDateTimeFormats) {
            runCatching {
                return LocalDateTime
                    .parse(t, f)
                    .atZone(ZoneOffset.UTC)
                    .toInstant()
                    .toEpochMilli()
            }
        }
        return runCatching {
            LocalDate
                .parse(t, DateTimeFormatter.ISO_LOCAL_DATE)
                .atStartOfDay(ZoneOffset.UTC)
                .toInstant()
                .toEpochMilli()
        }.getOrNull()
    }

    private fun parseExplicitOffsetOrTz(t: String): Long? {
        runCatching {
            return ZonedDateTime
                .parse(t, DateTimeFormatter.RFC_1123_DATE_TIME)
                .toInstant()
                .toEpochMilli()
        }
        runCatching {
            return OffsetDateTime.parse(t).toInstant().toEpochMilli()
        }
        runCatching {
            return ZonedDateTime.parse(t).toInstant().toEpochMilli()
        }
        val stripped = t.replace(whitespaceRun, " ").replaceFirst(weekdayPrefix, "")
        val normalized = replaceTrailingTz(stripped)
        for (f in explicitTzFormats) {
            runCatching {
                return OffsetDateTime
                    .parse(normalized, f)
                    .toInstant()
                    .toEpochMilli()
            }
        }
        return null
    }

    private fun replaceTrailingTz(s: String): String {
        val lastSpace = s.lastIndexOf(' ')
        if (lastSpace <= 0) return s
        val tz = s.substring(lastSpace + 1).uppercase(Locale.US)
        val offset = tzOffsets[tz] ?: return s
        return s.substring(0, lastSpace + 1) + offset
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
