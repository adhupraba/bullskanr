package dev.bullskanr.pipeline

import android.util.Log
import dev.bullskanr.domain.Dates
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.withLock
import java.time.LocalDate

/**
 * Re-evaluates the latest verdict of already-analysed stocks from stored data (no downloads, no model, no new history
 * entry; see [ScoringService.scoreAll]) right after the user changes something
 * a verdict depends on: a holding (which also shifts every other holding's share of the portfolio), a stock's horizon
 * or sector, or removing a stock. Without it, a stock you just bought kept showing "Watch" until the next run.
 *
 * Runs on its own process-wide scope so leaving the screen doesn't cancel it; requests that arrive while one is
 * running collapse into a single follow-up. It waits for a running analysis to finish (that run reads and writes the
 * same tables, and scores at its end anyway) and never notifies: the user made the change themselves.
 */
class Rescorer(
    private val scoring: () -> ScoringService,
) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val requests = Channel<Unit>(Channel.CONFLATED)

    init {
        scope.launch {
            for (request in requests) {
                runCatching {
                    PipelineLock.mutex.withLock {
                        scoring().scoreAll(LocalDate.now(Dates.IST), System.currentTimeMillis(), refreshLatest = true)
                    }
                }.onFailure { Log.w(TAG, "Re-scoring after an edit failed", it) }
            }
        }
    }

    /** Asks for a re-score; requests made while one is pending or running are combined into one. */
    fun request() {
        requests.trySend(Unit)
    }

    private companion object {
        const val TAG = "Rescorer"
    }
}
