package dev.bullskanr.work

import androidx.work.WorkInfo
import androidx.work.WorkManager
import dev.bullskanr.pipeline.ActiveModel
import dev.bullskanr.pipeline.RunMode
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.combine

/** The analysis running right now (if any), for the progress strip on the Stocks screen. */
data class RunStatus(
    val running: Boolean,
    val message: String?,
    val title: String = "Analysing your stocks",
    val mode: RunMode = RunMode.FULL,
    /** Model reading news right now; null outside the reading step. */
    val model: ActiveModel? = null,
    /** True while a full run is running or queued behind a running background job. */
    val hasQueuedFull: Boolean = false,
) {
    companion object {
        val Idle = RunStatus(running = false, message = null)
    }
}

/** What a background job is doing, from WorkManager's own records. */
data class JobStatus(
    val enabled: Boolean,
    val running: Boolean,
    val progress: String?,
    val model: ActiveModel?,
    /** Earliest time WorkManager will consider the next run (constraints may delay it further). */
    val nextAt: Long?,
) {
    companion object {
        val Off = JobStatus(enabled = false, running = false, progress = null, model = null, nextAt = null)
    }
}

/**
 * Any run in progress: whichever job is actually running (full, then catch-up, then watch),
 * falling back to an enqueued full run only when nothing is running yet.
 */
fun WorkManager.observeRunStatus(): Flow<RunStatus> =
    combine(
        getWorkInfosForUniqueWorkFlow(ANALYSIS_WORK),
        getWorkInfosForUniqueWorkFlow(CATCHUP_WORK),
        getWorkInfosForUniqueWorkFlow(WATCH_WORK),
    ) { full, catchUp, watch ->
        selectRunStatus(full, catchUp, watch)
    }

internal fun selectRunStatus(
    full: List<WorkInfo>,
    catchUp: List<WorkInfo>,
    watch: List<WorkInfo>,
): RunStatus {
    fun running(infos: List<WorkInfo>) = infos.firstOrNull { it.state == WorkInfo.State.RUNNING }

    val hasQueuedFull = full.any { it.state == WorkInfo.State.ENQUEUED || it.state == WorkInfo.State.RUNNING }

    fun status(
        info: WorkInfo,
        title: String,
        mode: RunMode,
    ) = RunStatus(
        running = true,
        message = info.progress.getString(KEY_PROGRESS),
        title = title,
        mode = mode,
        model = info.progress.activeModel(),
        hasQueuedFull = hasQueuedFull,
    )

    val fRunning = running(full)
    val cRunning = running(catchUp)
    val hRunning = running(watch)
    val fEnqueued = full.firstOrNull { it.state == WorkInfo.State.ENQUEUED }

    return when {
        fRunning != null -> status(fRunning, "Analysing your stocks", RunMode.FULL)
        cRunning != null -> status(cRunning, "Reading the news backlog (charging)", RunMode.CATCH_UP)
        hRunning != null -> status(hRunning, "Checking breaking news", RunMode.WATCH)
        fEnqueued != null -> status(fEnqueued, "Analysing your stocks", RunMode.FULL)
        else -> RunStatus.Idle
    }
}

/** Status of one periodic job; [enabled] is re-read whenever [changes] emits (settings version). */
fun WorkManager.observeJob(
    name: String,
    changes: Flow<*>,
    enabled: () -> Boolean,
): Flow<JobStatus> =
    combine(getWorkInfosForUniqueWorkFlow(name), changes) { infos, _ ->
        val info = infos.firstOrNull { !it.state.isFinished }
        JobStatus(
            enabled = enabled() && info != null,
            running = info?.state == WorkInfo.State.RUNNING,
            progress = info?.progress?.getString(KEY_PROGRESS),
            model = info?.progress?.activeModel(),
            nextAt = info?.nextScheduleTimeMillis?.takeIf { it > 0 && it < Long.MAX_VALUE },
        )
    }
