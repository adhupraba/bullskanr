package dev.bullskanr.pipeline

import android.util.Log
import dev.bullskanr.BuildConfig
import kotlin.coroutines.cancellation.CancellationException

/** One run's log (saved with the run, shown under Schedule → Recent runs) and its warnings. Safe from parallel fetches. */
class RunLog(
    private val tag: String = "AnalysisPipeline",
) {
    private val lines = StringBuilder()
    private val warningList = mutableListOf<String>()

    /** Warnings so far (failed sources and similar); the run itself carries on. */
    val warnings: List<String> get() = synchronized(this) { warningList.toList() }

    /** Appends [msg] to the stored run log and mirrors it to logcat in debug builds only. */
    fun note(msg: String) {
        if (BuildConfig.DEBUG) Log.i(tag, msg)
        synchronized(this) { lines.append(msg).append('\n') }
    }

    /** Records a warning without a log line. */
    fun warning(msg: String) {
        synchronized(this) { warningList += msg }
    }

    /** The newest [maxChars] characters of the log. */
    fun text(maxChars: Int = 20_000): String = synchronized(this) { lines.toString().takeLast(maxChars) }

    /** Runs [block]; a failure becomes a warning ("label failed: …") and null, so one broken source never stops a run. */
    inline fun <T> attempt(
        label: String,
        block: () -> T,
    ): T? =
        try {
            block()
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            val m = "$label failed: ${e.message?.take(140)}"
            warning(m)
            note("⚠ $m")
            null
        }
}
