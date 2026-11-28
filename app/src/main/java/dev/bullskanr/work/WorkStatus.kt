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

/** Any run in progress: Analyse now / scheduled first, then the charging catch-up, then the hourly check. */
fun WorkManager.observeRunStatus(): Flow<RunStatus> =
    combine(
        getWorkInfosForUniqueWorkFlow(ANALYSIS_WORK),
        getWorkInfosForUniqueWorkFlow(CATCHUP_WORK),
        getWorkInfosForUniqueWorkFlow(WATCH_WORK),
    ) { full, catchUp, watch ->
        fun running(infos: List<WorkInfo>) = infos.firstOrNull { it.state == WorkInfo.State.RUNNING }

        fun status(
            info: WorkInfo,
            title: String,
            mode: RunMode,
        ) = RunStatus(true, info.progress.getString(KEY_PROGRESS), title, mode, info.progress.activeModel())
        val f = full.firstOrNull { it.state == WorkInfo.State.RUNNING || it.state == WorkInfo.State.ENQUEUED }
        val c = running(catchUp)
        val h = running(watch)
        when {
            f != null -> status(f, "Analysing your stocks", RunMode.FULL)
            c != null -> status(c, "Reading the news backlog (charging)", RunMode.CATCH_UP)
            h != null -> status(h, "Checking breaking news", RunMode.WATCH)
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
