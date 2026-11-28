package dev.bullskanr.work

import android.content.Context
import android.content.pm.ServiceInfo
import androidx.work.CoroutineWorker
import androidx.work.ForegroundInfo
import androidx.work.WorkerParameters
import dev.bullskanr.BullSkanrApp
import dev.bullskanr.pipeline.ActiveModel
import dev.bullskanr.pipeline.AnalysisPipeline
import dev.bullskanr.pipeline.RunMode
import kotlinx.coroutines.CancellationException

class AnalysisWorker(
    context: Context,
    params: WorkerParameters,
) : CoroutineWorker(context, params) {
    private val mode = runCatching { RunMode.valueOf(inputData.getString("mode") ?: "FULL") }.getOrDefault(RunMode.FULL)

    override suspend fun getForegroundInfo(): ForegroundInfo = foreground("Starting…", null)

    private fun foreground(
        text: String,
        model: ActiveModel?,
    ) = ForegroundInfo(
        Notifier.PROGRESS_ID,
        Notifier.progress(applicationContext, mode, text, model),
        ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC,
    )

    override suspend fun doWork(): Result {
        val trigger = inputData.getString("trigger") ?: "manual"
        // Every mode runs as a short foreground job, so Android can't freeze it half-way (seen: a 7-hour hourly check).
        runCatching { setForeground(foreground("Starting…", null)) }
        val graph = BullSkanrApp.graph(applicationContext)
        val pipeline = AnalysisPipeline(applicationContext, graph.db, graph.settings, graph.config)
        var step = "Starting…"
        var model: ActiveModel? = null

        suspend fun publish() {
            setProgress(progressData(step, model))
            runCatching { setForeground(foreground(step, model)) }
        }
        return try {
            val report =
                pipeline.run(mode, trigger, onModel = {
                    model = it
                    publish()
                }) { msg ->
                    step = msg
                    publish()
                }
            if (!report.skipped) Notifier.result(applicationContext, report)
            Result.success()
        } catch (e: Exception) {
            if (e is CancellationException) throw e
            if (mode == RunMode.FULL) Notifier.failure(applicationContext, e.message ?: e.toString())
            if (mode == RunMode.FULL) Result.failure() else Result.success()
        }
    }
}
