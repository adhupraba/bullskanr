package dev.bullskanr.pipeline

import kotlinx.coroutines.sync.Mutex
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference

/** How much a run does. */
enum class RunMode {
    /** Scheduled or manual: fetch everything, read news within the time budget, score. */
    FULL,

    /** While charging + idle: read the whole backlog, extend history, re-score. */
    CATCH_UP,

    /** Hourly: headlines only; read breaking stories immediately and alert. */
    WATCH,

    /**
     * Right after a stock is added: its prices, filings, results, insider trades, shareholding and news, with no model
     * and no scoring (the next full run reads and scores everything together).
     */
    FETCH,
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
    val taggedHosted: Int = 0,
    val taggedOnDevice: Int = 0,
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
    private val fullWaitingCount = AtomicInteger(0)

    /** True while at least one [RunMode.FULL] run is waiting to acquire [mutex], signalling background work to yield. */
    val isFullWaiting: Boolean get() = fullWaitingCount.get() > 0

    /** Mode of the run currently holding [mutex], or null when idle. */
    val activeMode = AtomicReference<RunMode?>(null)

    /** Marks a [RunMode.FULL] run as waiting on [mutex]; pair with [exitFullWait] in `finally`. */
    fun enterFullWait() {
        fullWaitingCount.incrementAndGet()
    }

    /** Clears one wait mark recorded by [enterFullWait]. */
    fun exitFullWait() {
        fullWaitingCount.decrementAndGet()
    }
}
