package dev.bullskanr.domain

import java.time.DayOfWeek
import java.time.Instant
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
            if (weekdaysOnly && isWeekend(day.dayOfWeek)) continue
            for (t in sorted) {
                val candidate = day.atTime(t).atZone(now.zone)
                if (candidate.isAfter(now)) return candidate
            }
        }
        return null
    }

    /**
     * Whether a scheduled run for today (in [now]'s zone) was missed while the phone was off or idle.
     * Uses [nextRunAtMillis] when armed so brand-new installs, future schedules, and stale alarms from
     * earlier days do not trigger unexpectedly, and returns false if a full run already started at or
     * after the missed slot.
     */
    fun missedToday(
        now: ZonedDateTime,
        nextRunAtMillis: Long,
        lastRunAtMillis: Long? = null,
    ): Boolean {
        if (times.isEmpty()) return false
        val today = now.toLocalDate()
        if (weekdaysOnly && isWeekend(today.dayOfWeek)) return false
        if (!now.toLocalTime().isBefore(END_OF_DAY_CUTOFF)) return false

        val latestSlotMillis =
            times
                .distinct()
                .sorted()
                .map { today.atTime(it).atZone(now.zone) }
                .lastOrNull { !it.isAfter(now) }
                ?.toInstant()
                ?.toEpochMilli()
                ?: return false

        if (lastRunAtMillis != null && lastRunAtMillis >= latestSlotMillis) return false

        val nowMillis = now.toInstant().toEpochMilli()
        if (nextRunAtMillis > 0L) {
            if (nextRunAtMillis > nowMillis) return false
            val nextDate = Instant.ofEpochMilli(nextRunAtMillis).atZone(now.zone).toLocalDate()
            if (nextDate != today) return false
            return lastRunAtMillis == null || lastRunAtMillis < nextRunAtMillis
        }

        // No armed alarm timestamp yet: only recover if there is prior run history before today's slot.
        return lastRunAtMillis != null
    }

    companion object {
        private val END_OF_DAY_CUTOFF = LocalTime.of(23, 30)

        val DEFAULT = RunSchedule(listOf(LocalTime.of(8, 30), LocalTime.of(19, 0)), weekdaysOnly = false)

        private fun isWeekend(day: DayOfWeek): Boolean = day == DayOfWeek.SATURDAY || day == DayOfWeek.SUNDAY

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
