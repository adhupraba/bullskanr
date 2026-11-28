package dev.bullskanr.work

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent

class AlarmReceiver : BroadcastReceiver() {
    override fun onReceive(
        context: Context,
        intent: Intent,
    ) {
        RunScheduler.runNow(context, "scheduled")
        RunScheduler.scheduleNext(context)
    }
}

/** Re-arms the alarm after reboot, clock/timezone changes and app updates. */
class RescheduleReceiver : BroadcastReceiver() {
    override fun onReceive(
        context: Context,
        intent: Intent,
    ) = RunScheduler.scheduleNext(context)
}
