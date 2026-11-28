package dev.bullskanr.domain

import java.time.DayOfWeek
import java.time.LocalTime
import java.time.ZonedDateTime

/** Fixed daily run times chosen by the user (IST). */
data class RunSchedule(
    val times: List<LocalTime>,
    val weekdaysOnly: Boolean,
) {
    /** Next trigger strictly after [now], or null if no times are configured. */
    fun next(now: ZonedDateTime): ZonedDateTime? {
        if (times.isEmpty()) return null
        val sorted = times.distinct().sorted()
        for (dayOffset in 0..7) {
            val day = now.toLocalDate().plusDays(dayOffset.toLong())
            if (weekdaysOnly && (day.dayOfWeek == DayOfWeek.SATURDAY || day.dayOfWeek == DayOfWeek.SUNDAY)) continue
            for (t in sorted) {
                val candidate = day.atTime(t).atZone(now.zone)
                if (candidate.isAfter(now)) return candidate
            }
        }
        return null
    }

    companion object {
        val DEFAULT = RunSchedule(listOf(LocalTime.of(8, 30), LocalTime.of(19, 0)), weekdaysOnly = false)

        fun encode(times: List<LocalTime>) = times.distinct().sorted().joinToString(",") { "%02d:%02d".format(it.hour, it.minute) }

        fun decode(s: String?): List<LocalTime> =
            s
                .orEmpty()
                .split(',')
                .mapNotNull { part ->
                    val bits = part.trim().split(':')
                    if (bits.size != 2) return@mapNotNull null
                    val h = bits[0].toIntOrNull() ?: return@mapNotNull null
                    val m = bits[1].toIntOrNull() ?: return@mapNotNull null
                    if (h in 0..23 && m in 0..59) LocalTime.of(h, m) else null
                }.distinct()
                .sorted()
    }
}
