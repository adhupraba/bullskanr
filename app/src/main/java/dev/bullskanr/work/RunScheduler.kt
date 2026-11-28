package dev.bullskanr.work

import android.app.AlarmManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import androidx.work.Constraints
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.ExistingWorkPolicy
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.OutOfQuotaPolicy
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.workDataOf
import dev.bullskanr.BullSkanrApp
import dev.bullskanr.domain.Dates
import dev.bullskanr.pipeline.RunMode
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.time.ZonedDateTime
import java.util.concurrent.TimeUnit

object RunScheduler {
    private const val REQ_ALARM = 1001
    private const val CATCHUP_INTERVAL_HOURS = 6L
    private const val WATCH_INTERVAL_HOURS = 1L

    /** Serializes missed-run recovery and alarm re-arming across app start and system broadcasts. */
    private val rescheduleMutex = Mutex()

    private fun alarmIntent(context: Context) =
        PendingIntent.getBroadcast(
            context,
            REQ_ALARM,
            Intent(context, AlarmReceiver::class.java),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )

    /** Arms an exact alarm for the next configured time (or clears it if none). */
    fun scheduleNext(context: Context) {
        val settings = BullSkanrApp.graph(context).settings
        val am = context.getSystemService(AlarmManager::class.java)
        val pi = alarmIntent(context)
        val next = settings.schedule.next(ZonedDateTime.now(Dates.IST))
        if (next == null) {
            am.cancel(pi)
            settings.nextRunAt = 0
            return
        }
        val at = next.toInstant().toEpochMilli()
        if (am.canScheduleExactAlarms()) {
            am.setExactAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, at, pi)
        } else {
            am.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, at, pi)
        }
        settings.nextRunAt = at
    }

    /**
     * Checks whether today's scheduled run was missed while the phone was off or idle, enqueues one
     * catch-up full run if needed, and re-arms the alarm for the next upcoming slot.
     */
    suspend fun rescheduleAfterSystemEvent(context: Context) {
        val appContext = context.applicationContext
        withContext(Dispatchers.IO) {
            rescheduleMutex.withLock {
                val graph = BullSkanrApp.graph(appContext)
                val lastFullAt = graph.db.runs().latestFullStartedAt()
                val settings = graph.settings
                if (settings.schedule.missedToday(ZonedDateTime.now(Dates.IST), settings.nextRunAt, lastFullAt)) {
                    runNow(appContext, "missed")
                }
                scheduleNext(appContext)
            }
        }
    }

    fun runNow(
        context: Context,
        trigger: String,
    ) {
        val req =
            OneTimeWorkRequestBuilder<AnalysisWorker>()
                .setExpedited(OutOfQuotaPolicy.RUN_AS_NON_EXPEDITED_WORK_REQUEST)
                .setInputData(workDataOf("trigger" to trigger, "mode" to RunMode.FULL.name))
                .addTag(ANALYSIS_WORK)
                .build()
        WorkManager.getInstance(context).enqueueUniqueWork(ANALYSIS_WORK, ExistingWorkPolicy.KEEP, req)
    }

    /**
     * Fetches a just-added stock's data in the background (prices, filings, results, insider trades, news) as soon as
     * there is a network, without the model. Waits behind a run that is in progress.
     */
    fun fetchStock(
        context: Context,
        symbol: String,
    ) {
        val req =
            OneTimeWorkRequestBuilder<AnalysisWorker>()
                .setExpedited(OutOfQuotaPolicy.RUN_AS_NON_EXPEDITED_WORK_REQUEST)
                .setConstraints(Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build())
                .setInputData(workDataOf("trigger" to "added", "mode" to RunMode.FETCH.name, AnalysisWorker.KEY_SYMBOL to symbol))
                .addTag(FETCH_WORK)
                .build()
        WorkManager.getInstance(context).enqueueUniqueWork(fetchWorkName(symbol), ExistingWorkPolicy.KEEP, req)
    }

    /** One fetch per stock: adding the same stock twice while its fetch waits doesn't queue a second one. */
    internal fun fetchWorkName(symbol: String) = "$FETCH_WORK-$symbol"

    /**
     * Background jobs:
     * - catch-up: reads the whole news backlog and extends price history while charging + idle (every 6 h at most);
     * - watch: hourly headline check that reads only breaking stories and alerts on holdings.
     */
    fun ensurePeriodic(context: Context) {
        val wm = WorkManager.getInstance(context)
        val settings = BullSkanrApp.graph(context).settings
        if (settings.catchUpEnabled) {
            enqueuePeriodicCatchUp(wm, delayFirst = false)
        } else {
            wm.cancelUniqueWork(CATCHUP_WORK)
        }
        if (settings.watchEnabled) {
            enqueuePeriodicWatch(wm, delayFirst = false)
        } else {
            wm.cancelUniqueWork(WATCH_WORK)
        }
    }

    private fun enqueuePeriodicCatchUp(
        wm: WorkManager,
        delayFirst: Boolean,
    ) {
        val req =
            PeriodicWorkRequestBuilder<AnalysisWorker>(CATCHUP_INTERVAL_HOURS, TimeUnit.HOURS)
                .setInputData(workDataOf("trigger" to "charging", "mode" to RunMode.CATCH_UP.name))
                .setConstraints(
                    Constraints
                        .Builder()
                        .setRequiresCharging(true)
                        .setRequiresDeviceIdle(true)
                        .setRequiresBatteryNotLow(true)
                        .setRequiredNetworkType(NetworkType.CONNECTED)
                        .build(),
                ).apply {
                    if (delayFirst) setInitialDelay(CATCHUP_INTERVAL_HOURS, TimeUnit.HOURS)
                }.build()
        wm.enqueueUniquePeriodicWork(CATCHUP_WORK, ExistingPeriodicWorkPolicy.KEEP, req)
    }

    private fun enqueuePeriodicWatch(
        wm: WorkManager,
        delayFirst: Boolean,
    ) {
        val req =
            PeriodicWorkRequestBuilder<AnalysisWorker>(WATCH_INTERVAL_HOURS, TimeUnit.HOURS)
                .setInputData(workDataOf("trigger" to "hourly", "mode" to RunMode.WATCH.name))
                .setConstraints(
                    Constraints
                        .Builder()
                        .setRequiredNetworkType(NetworkType.CONNECTED)
                        .setRequiresBatteryNotLow(true)
                        .build(),
                ).apply {
                    if (delayFirst) setInitialDelay(WATCH_INTERVAL_HOURS, TimeUnit.HOURS)
                }.build()
        wm.enqueueUniquePeriodicWork(WATCH_WORK, ExistingPeriodicWorkPolicy.KEEP, req)
    }

    fun cancel(context: Context) = WorkManager.getInstance(context).cancelUniqueWork(ANALYSIS_WORK)

    /** Stops the current run of a periodic job and re-arms only that job after its full interval. */
    fun stopBackground(
        context: Context,
        name: String,
    ) {
        val wm = WorkManager.getInstance(context)
        val settings = BullSkanrApp.graph(context).settings
        wm.cancelUniqueWork(name)
        when (name) {
            CATCHUP_WORK -> if (settings.catchUpEnabled) enqueuePeriodicCatchUp(wm, delayFirst = true)
            WATCH_WORK -> if (settings.watchEnabled) enqueuePeriodicWatch(wm, delayFirst = true)
        }
    }
}
