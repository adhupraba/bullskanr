package dev.bullskanr

import android.app.Application
import android.content.Context
import android.util.Log
import dev.bullskanr.work.Notifier
import dev.bullskanr.work.RunScheduler
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch

class BullSkanrApp : Application() {
    lateinit var graph: AppGraph
        private set

    /** Process-wide scope for one-off housekeeping; never cancelled. */
    private val appScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    override fun onCreate() {
        super.onCreate()
        graph = AppGraph(this)
        Notifier.createChannels(this)
        appScope.launch {
            // Two separate guards: a scheduling failure must not skip the run-log cleanup (or the reverse).
            runCatching {
                RunScheduler.scheduleNext(this@BullSkanrApp)
                RunScheduler.ensurePeriodic(this@BullSkanrApp)
            }.onFailure { Log.w(TAG, "Could not schedule analysis runs", it) }
            runCatching {
                // A new process means no run can still be in progress: anything left "RUNNING" was killed.
                graph.db.runs().markInterrupted()
                // Clear any run logs beyond the newest 15.
                graph.db.runs().prune()
            }.onFailure { Log.w(TAG, "Could not tidy run logs", it) }
        }
    }

    companion object {
        private const val TAG = "BullSkanrApp"

        fun graph(context: Context): AppGraph = (context.applicationContext as BullSkanrApp).graph
    }
}
