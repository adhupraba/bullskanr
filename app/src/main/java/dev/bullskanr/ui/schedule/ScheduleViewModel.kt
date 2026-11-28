package dev.bullskanr.ui.schedule

import android.app.Application
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import androidx.work.WorkManager
import dev.bullskanr.BullSkanrApp
import dev.bullskanr.data.db.RunEntity
import dev.bullskanr.data.db.RunSummary
import dev.bullskanr.domain.RunSchedule
import dev.bullskanr.work.CATCHUP_WORK
import dev.bullskanr.work.JobStatus
import dev.bullskanr.work.RunScheduler
import dev.bullskanr.work.WATCH_WORK
import dev.bullskanr.work.observeJob
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import java.time.LocalTime

/** Settings shown on the Schedule tab, re-read whenever settings change. */
data class ScheduleSettings(
    val schedule: RunSchedule,
    val catchUpEnabled: Boolean,
    val watchEnabled: Boolean,
    val marketauxKey: String,
    val newsDataKey: String,
)

/** Schedule tab: run times, background jobs, optional news API keys and the run log. */
@OptIn(ExperimentalCoroutinesApi::class)
class ScheduleViewModel(
    app: Application,
) : AndroidViewModel(app) {
    private val graph = BullSkanrApp.graph(app)
    private val settings = graph.settings
    private val runsDao = graph.db.runs()
    private val workManager = WorkManager.getInstance(app)
    private val io = Dispatchers.IO.limitedParallelism(1)

    // Settings are SharedPreferences, already in memory after app start: reading them up front is cheap and means the
    // tab never shows defaults first (a toggle tapped then would have saved the default of the other switch).
    val state: StateFlow<ScheduleSettings> = settings.version.map { snapshot() }.state(snapshot())

    val nextRunAt: StateFlow<Long> = settings.version.map { settings.nextRunAt }.state(settings.nextRunAt)

    /** Newest runs first (the database keeps the last 15). */
    val runs: StateFlow<List<RunEntity>> = runsDao.observeRecent().state(emptyList())

    val catchUpJob: StateFlow<JobStatus> =
        workManager
            .observeJob(CATCHUP_WORK, settings.version) {
                settings.catchUpEnabled
            }.flowOn(Dispatchers.IO)
            .state(JobStatus.Off)
    val watchJob: StateFlow<JobStatus> =
        workManager
            .observeJob(WATCH_WORK, settings.version) { settings.watchEnabled }
            .flowOn(Dispatchers.IO)
            .state(JobStatus.Off)
    val lastCatchUp: StateFlow<RunSummary?> = runsDao.observeLatestSummary("catch_up").state(null)
    val lastWatch: StateFlow<RunSummary?> = runsDao.observeLatestSummary("watch").state(null)

    fun addTime(t: LocalTime) = updateSchedule { settings.addTime(t) }

    fun removeTime(t: LocalTime) = updateSchedule { settings.removeTime(t) }

    fun setWeekdaysOnly(on: Boolean) = updateSchedule { settings.updateSchedule { it.copy(weekdaysOnly = on) } }

    fun setBackgroundJobs(
        catchUp: Boolean,
        watch: Boolean,
    ) {
        viewModelScope.launch(io) {
            settings.catchUpEnabled = catchUp
            settings.watchEnabled = watch
            RunScheduler.ensurePeriodic(getApplication())
        }
    }

    /** Optional extra news APIs; blank keys switch them off. */
    fun saveNewsKeys(
        marketaux: String,
        newsData: String,
    ) {
        viewModelScope.launch(io) {
            settings.marketauxKey = marketaux
            settings.newsDataKey = newsData
        }
    }

    private fun updateSchedule(mutate: () -> Unit) {
        viewModelScope.launch(io) {
            mutate()
            RunScheduler.scheduleNext(getApplication())
        }
    }

    private fun snapshot() =
        ScheduleSettings(settings.schedule, settings.catchUpEnabled, settings.watchEnabled, settings.marketauxKey, settings.newsDataKey)

    private fun <T> Flow<T>.state(initial: T): StateFlow<T> = stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), initial)
}
