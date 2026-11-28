package dev.bullskanr.work

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.util.Log
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch

class AlarmReceiver : BroadcastReceiver() {
    override fun onReceive(
        context: Context,
        intent: Intent,
    ) {
        RunScheduler.runNow(context, "scheduled")
        RunScheduler.scheduleNext(context)
    }
}

/** Re-arms the alarm (and triggers any run missed today) after reboot, clock/timezone changes and app updates. */
class RescheduleReceiver : BroadcastReceiver() {
    override fun onReceive(
        context: Context,
        intent: Intent,
    ) {
        val pending = goAsync()
        val appContext = context.applicationContext
        CoroutineScope(SupervisorJob() + Dispatchers.IO).launch {
            try {
                RunScheduler.rescheduleAfterSystemEvent(appContext)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.w(TAG, "Could not reschedule analysis runs", e)
            } finally {
                pending.finish()
            }
        }
    }

    private companion object {
        private const val TAG = "RescheduleReceiver"
    }
}
