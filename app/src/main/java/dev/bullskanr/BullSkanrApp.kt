package dev.bullskanr

import android.app.Application
import android.content.Context
import android.util.Log
import dev.bullskanr.work.Notifier
import dev.bullskanr.work.RunScheduler
import kotlinx.coroutines.CancellationException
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
        val processStartedAt = System.currentTimeMillis()
        graph = AppGraph(this)
        Notifier.createChannels(this)
        appScope.launch {
            runCatching {
                if (!graph.settings.repairedNoDataDates) {
                    graph.settings.noDataDates = emptySet()
                    graph.settings.repairedNoDataDates = true
                }
            }.onFailure {
                if (it is CancellationException) throw it
                Log.w(TAG, "Could not repair no-data dates", it)
            }
            // Two separate guards: a run-log cleanup failure must not skip scheduling (or the reverse).
            // Cleanup runs first so AlarmReceiver on the main thread can update nextRunAt before missed-run check.
            runCatching {
                // Only rows started before this process launched can be from a killed previous process.
                graph.db.runs().markInterrupted(processStartedAt)
                // Clear any run logs beyond the newest 15.
                graph.db.runs().prune()
                if (!graph.settings.repairedFailedFilings) {
                    graph.db.financials().deleteFailedFilings()
                    graph.settings.repairedFailedFilings = true
                }
            }.onFailure {
                if (it is CancellationException) throw it
                Log.w(TAG, "Could not tidy run logs", it)
            }
            runCatching {
                RunScheduler.rescheduleAfterSystemEvent(this@BullSkanrApp)
                RunScheduler.ensurePeriodic(this@BullSkanrApp)
            }.onFailure {
                if (it is CancellationException) throw it
                Log.w(TAG, "Could not schedule analysis runs", it)
            }
        }
    }

    companion object {
        private const val TAG = "BullSkanrApp"

        fun graph(context: Context): AppGraph = (context.applicationContext as BullSkanrApp).graph
    }
}
