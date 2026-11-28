package dev.bullskanr.ui.schedule

import android.app.Application
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import androidx.work.WorkManager
import dev.bullskanr.BullSkanrApp
import dev.bullskanr.data.SecretStore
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
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.emitAll
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import java.time.LocalTime

/** Settings shown on the Schedule tab, re-read whenever settings or stored secrets change. API keys are never held here. */
data class ScheduleSettings(
    val schedule: RunSchedule,
    val catchUpEnabled: Boolean,
    val watchEnabled: Boolean,
    val hasMarketauxKey: Boolean,
    val hasNewsDataKey: Boolean,
    val newsKeyLostMessage: String? = null,
)

/** Schedule tab: run times, background jobs, optional news API keys and the run log. */
@OptIn(ExperimentalCoroutinesApi::class)
class ScheduleViewModel(
    app: Application,
) : AndroidViewModel(app) {
    private val graph by lazy { BullSkanrApp.graph(app) }
    private val settings by lazy { graph.settings }
    private val secrets by lazy { graph.secrets }
    private val runsDao = graph.db.runs()
    private val workManager = WorkManager.getInstance(app)
    private val io = Dispatchers.IO.limitedParallelism(1)

    // Schedule/toggles come straight from in-memory SharedPreferences so switches never show stale defaults on frame 1;
    // Keystore reads and legacy news-key migration run off the main thread on [io].
    val state: StateFlow<ScheduleSettings> =
        flow {
            val s = secrets
            emitAll(combine(settings.version, s.version) { _, _ -> snapshot(s) })
        }.flowOn(io)
            .state(initialSnapshot())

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

    /** Saves or replaces the Marketaux API key in encrypted storage; blank input is ignored. */
    fun saveMarketauxKey(key: String) = saveKey(SecretStore.KEY_MARKETAUX, key)

    /** Removes the saved Marketaux API key from encrypted storage. */
    fun removeMarketauxKey() = removeKey(SecretStore.KEY_MARKETAUX)

    /** Saves or replaces the NewsData.io API key in encrypted storage; blank input is ignored. */
    fun saveNewsDataKey(key: String) = saveKey(SecretStore.KEY_NEWSDATA, key)

    /** Removes the saved NewsData.io API key from encrypted storage. */
    fun removeNewsDataKey() = removeKey(SecretStore.KEY_NEWSDATA)

    /** Dismisses the notice shown when a previously saved news API key couldn't be decrypted on this device. */
    fun dismissNewsKeyLost() {
        viewModelScope.launch(io) {
            secrets.clearLost(SecretStore.KEY_MARKETAUX)
            secrets.clearLost(SecretStore.KEY_NEWSDATA)
        }
    }

    private fun saveKey(
        name: String,
        key: String,
    ) {
        val trimmed = key.trim()
        if (trimmed.isEmpty()) return
        viewModelScope.launch(io) {
            secrets.put(name, trimmed)
        }
    }

    private fun removeKey(name: String) {
        viewModelScope.launch(io) {
            secrets.put(name, null)
        }
    }

    private fun updateSchedule(mutate: () -> Unit) {
        viewModelScope.launch(io) {
            mutate()
            RunScheduler.scheduleNext(getApplication())
        }
    }

    private fun initialSnapshot() =
        ScheduleSettings(
            schedule = settings.schedule,
            catchUpEnabled = settings.catchUpEnabled,
            watchEnabled = settings.watchEnabled,
            hasMarketauxKey = false,
            hasNewsDataKey = false,
        )

    private fun snapshot(secretStore: SecretStore): ScheduleSettings {
        val hasMarketaux = secretStore.has(SecretStore.KEY_MARKETAUX)
        val hasNewsData = secretStore.has(SecretStore.KEY_NEWSDATA)
        val lostProviders =
            buildList {
                if (secretStore.wasLost(SecretStore.KEY_MARKETAUX)) add("Marketaux")
                if (secretStore.wasLost(SecretStore.KEY_NEWSDATA)) add("NewsData.io")
            }
        val lostMessage =
            if (lostProviders.isEmpty()) {
                null
            } else {
                "Saved ${lostProviders.joinToString(" and ")} key couldn't be unlocked on this phone and was cleared. " +
                    "Re-enter it if you still want to use it."
            }
        return ScheduleSettings(
            schedule = settings.schedule,
            catchUpEnabled = settings.catchUpEnabled,
            watchEnabled = settings.watchEnabled,
            hasMarketauxKey = hasMarketaux,
            hasNewsDataKey = hasNewsData,
            newsKeyLostMessage = lostMessage,
        )
    }

    private fun <T> Flow<T>.state(initial: T): StateFlow<T> = stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), initial)
}
