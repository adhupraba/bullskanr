package dev.bullskanr.pipeline

import kotlinx.coroutines.sync.Mutex

/** How much a run does. */
enum class RunMode {
    /** Scheduled or manual: fetch everything, read news within the time budget, score. */
    FULL,

    /** While charging + idle: read the whole backlog, extend history, re-score. */
    CATCH_UP,

    /** Hourly: headlines only; read breaking stories immediately and alert. */
    WATCH,
}

/** A stock whose verdict changed in this run. */
data class SignalChange(
    val symbol: String,
    val from: String?,
    val to: String,
)

/** What a run did, for the notification and the run log summary. */
data class RunReport(
    val mode: RunMode,
    val stocks: Int,
    val newItems: Int,
    val newStories: Int,
    val tagged: Int,
    val untaggedLeft: Int,
    val newFilings: Int,
    val changes: List<SignalChange>,
    val signals: Map<String, String>,
    val alerts: List<Alert>,
    val errors: List<String>,
    val skipped: Boolean = false,
) {
    companion object {
        /** Nothing to do (no stocks), or [skipped] because another run holds the lock. */
        fun empty(
            mode: RunMode,
            errors: List<String> = emptyList(),
            skipped: Boolean = false,
        ) = RunReport(mode, 0, 0, 0, 0, 0, 0, emptyList(), emptyMap(), emptyList(), errors, skipped)
    }
}

/** Only one run at a time (one model instance, consistent DB state). */
object PipelineLock {
    val mutex = Mutex()
}
