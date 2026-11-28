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
import java.time.ZonedDateTime
import java.util.concurrent.TimeUnit

object RunScheduler {
    private const val REQ_ALARM = 1001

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
     * Background jobs:
     * - catch-up: reads the whole news backlog and extends price history while charging + idle (every 6 h at most);
     * - watch: hourly headline check that reads only breaking stories and alerts on holdings.
     */
    fun ensurePeriodic(context: Context) {
        val wm = WorkManager.getInstance(context)
        val settings = BullSkanrApp.graph(context).settings
        if (settings.catchUpEnabled) {
            val req =
                PeriodicWorkRequestBuilder<AnalysisWorker>(6, TimeUnit.HOURS)
                    .setInputData(workDataOf("trigger" to "charging", "mode" to RunMode.CATCH_UP.name))
                    .setConstraints(
                        Constraints
                            .Builder()
                            .setRequiresCharging(true)
                            .setRequiresDeviceIdle(true)
                            .setRequiresBatteryNotLow(true)
                            .setRequiredNetworkType(NetworkType.CONNECTED)
                            .build(),
                    ).build()
            wm.enqueueUniquePeriodicWork(CATCHUP_WORK, ExistingPeriodicWorkPolicy.KEEP, req)
        } else {
            wm.cancelUniqueWork(CATCHUP_WORK)
        }
        if (settings.watchEnabled) {
            val req =
                PeriodicWorkRequestBuilder<AnalysisWorker>(1, TimeUnit.HOURS)
                    .setInputData(workDataOf("trigger" to "hourly", "mode" to RunMode.WATCH.name))
                    .setConstraints(
                        Constraints
                            .Builder()
                            .setRequiredNetworkType(NetworkType.CONNECTED)
                            .setRequiresBatteryNotLow(true)
                            .build(),
                    ).build()
            wm.enqueueUniquePeriodicWork(WATCH_WORK, ExistingPeriodicWorkPolicy.KEEP, req)
        } else {
            wm.cancelUniqueWork(WATCH_WORK)
        }
    }

    fun cancel(context: Context) = WorkManager.getInstance(context).cancelUniqueWork(ANALYSIS_WORK)

    /** Stops the current run of a periodic job and re-arms it, so it still runs next time. */
    fun stopBackground(
        context: Context,
        name: String,
    ) {
        WorkManager.getInstance(context).cancelUniqueWork(name)
        ensurePeriodic(context)
    }
}
