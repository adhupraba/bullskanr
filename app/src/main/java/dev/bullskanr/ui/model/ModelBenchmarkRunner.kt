package dev.bullskanr.ui.model

import android.app.Application
import dev.bullskanr.data.Settings
import dev.bullskanr.data.sources.news.GoogleNewsRss
import dev.bullskanr.eval.GoldEvaluator
import dev.bullskanr.eval.GoldReport
import dev.bullskanr.eval.GoldSet
import dev.bullskanr.eval.goldReport
import dev.bullskanr.lab.LabFixtures
import dev.bullskanr.lab.LabMetrics
import dev.bullskanr.lab.LabRow
import dev.bullskanr.ml.engine.LlmEngine
import dev.bullskanr.ml.tagger.EventType
import dev.bullskanr.ml.tagger.ItemTagger
import dev.bullskanr.ml.tagger.TagInput
import dev.bullskanr.pipeline.EngineProvider
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.JsonObject
import java.io.File

/**
 * Executes model benchmarks (synthetic fixtures, live RSS headlines, and the labelled gold set) and exports JSON
 * results off the main thread.
 */
internal class ModelBenchmarkRunner(
    private val app: Application,
    private val scope: CoroutineScope,
    private val io: CoroutineDispatcher,
    private val settingsProvider: () -> Settings,
    private val enginesProvider: () -> EngineProvider,
    private val modelsDirProvider: () -> File,
    private val state: MutableStateFlow<OnDeviceState>,
    private val rss: GoogleNewsRss = GoogleNewsRss(),
) {
    private var runJob: Job? = null

    fun cancel() {
        runJob?.cancel()
    }

    suspend fun cancelAndJoin() {
        runJob?.cancelAndJoin()
    }

    fun runFixtures(engine: LlmEngine?) =
        launchOnLocal(engine) { e ->
            runItems(e, "20 synthetic fixtures") {
                LabFixtures.all.map { Triple(it.input, it.expectedSign, it.expectedEvent) }
            }
        }

    fun runLive(engine: LlmEngine?) =
        launchOnLocal(engine) { e ->
            val s = state.value
            runItems(e, "Live Google News: ${s.liveCompany}") {
                rss.search(s.liveCompany, limit = LIVE_NEWS_LIMIT).map { item ->
                    Triple(TagInput(s.liveCompany, s.liveSymbol, item.source, item.title, item.description), null, null)
                }
            }
        }

    fun runGold(
        localEngine: LlmEngine?,
        maxMinutes: Int? = null,
    ) {
        if (state.value.running || runJob?.isActive == true) return
        runJob =
            scope.launch {
                val (useHosted, hosted) =
                    withContext(io) {
                        val settings = settingsProvider()
                        settings.useHosted to (if (localEngine == null && settings.useHosted) enginesProvider().hostedEngine() else null)
                    }
                val engine =
                    localEngine ?: hosted ?: run {
                        state.update {
                            val msg =
                                if (useHosted) {
                                    "Finish the hosted model setup first, or load an on-device model."
                                } else {
                                    "Load the model first."
                                }
                            it.copy(message = msg)
                        }
                        return@launch
                    }
                executeGold(engine, maxMinutes)
            }
    }

    fun runGold5Min(localEngine: LlmEngine?) = runGold(localEngine, maxMinutes = FIVE_MIN_BENCHMARK_MIN)

    private fun launchOnLocal(
        engine: LlmEngine?,
        block: suspend (LlmEngine) -> Unit,
    ) {
        if (state.value.running || runJob?.isActive == true) return
        val ready =
            engine ?: run {
                state.update { it.copy(message = "Load the model first.") }
                return
            }
        runJob = scope.launch { block(ready) }
    }

    private suspend fun executeGold(
        engine: LlmEngine,
        maxMinutes: Int?,
    ) {
        val (version, items) =
            withContext(Dispatchers.IO) {
                val (v, all) = GoldSet.load()
                v to GoldSet.evaluable(all)
            }
        val limitLabel = if (maxMinutes != null) " (${maxMinutes}m cap)" else ""
        val start = System.nanoTime()
        val before = withContext(Dispatchers.IO) { DeviceStats.snapshot(app) }
        state.update {
            it.copy(
                running = true,
                runLabel = "Gold set $version (${items.size} real items$limitLabel)",
                rows = emptyList(),
                summary = null,
                goldSummary = null,
                deviceAtStart = before,
                progress = 0 to items.size,
            )
        }
        val completed = mutableListOf<Any>()
        try {
            val s = state.value
            GoldEvaluator(engine, constrainedJson = s.constrainedJson, reusePrefix = s.reusePrefix).run(
                items = items,
                maxDurationMillis = maxMinutes?.let { it * MILLIS_PER_MIN },
                onItem = { completed += it },
            ) { i, n ->
                val snap = if (i % DEVICE_POLL_EVERY == 0) withContext(Dispatchers.IO) { DeviceStats.snapshot(app) } else null
                state.update { it.copy(progress = i to n, device = snap ?: it.device) }
            }
        } catch (t: Throwable) {
            if (t is CancellationException) throw t
            state.update { it.copy(message = "Gold run failed: ${t.message}") }
        } finally {
            val secs = (System.nanoTime() - start) / NANOS_PER_SEC
            val after = withContext(NonCancellable + Dispatchers.IO) { DeviceStats.snapshot(app) }
            if (completed.isNotEmpty()) {
                val report = goldReport(version, engine.description, completed)
                state.update {
                    it.copy(
                        running = false,
                        device = after,
                        goldSummary = report.summary() + "Completed ${completed.size}/${items.size} in %.1fs".format(secs),
                    )
                }
                withContext(NonCancellable) {
                    exportGold(report, secs, maxMinutes, before.toString(), after.toString())
                }
            } else {
                state.update { it.copy(running = false, device = after) }
            }
        }
    }

    private suspend fun runItems(
        engine: LlmEngine,
        label: String,
        items: suspend () -> List<Triple<TagInput, Int?, EventType?>>,
    ) {
        val start = System.nanoTime()
        val before = withContext(Dispatchers.IO) { DeviceStats.snapshot(app) }
        state.update {
            it.copy(
                running = true,
                runLabel = label,
                rows = emptyList(),
                summary = null,
                deviceAtStart = before,
                device = before,
                totalSeconds = null,
                progress = null,
            )
        }
        try {
            val work = items()
            val tagger = ItemTagger(engine, state.value.constrainedJson, state.value.reusePrefix)
            val rows = mutableListOf<LabRow>()
            work.forEachIndexed { i, (input, sign, event) ->
                state.update { it.copy(progress = i to work.size) }
                val outcome = tagger.tag(input)
                rows += outcome.toLabRow(sign, event)
                val snap = withContext(Dispatchers.IO) { DeviceStats.snapshot(app) }
                state.update {
                    it.copy(
                        rows = rows.toList(),
                        summary = LabMetrics.summarize(rows),
                        device = snap,
                    )
                }
            }
            state.update { it.copy(progress = work.size to work.size) }
        } catch (t: Throwable) {
            if (t is CancellationException) throw t
            state.update { it.copy(message = "Run failed: ${t.message}") }
        } finally {
            val secs = (System.nanoTime() - start) / NANOS_PER_SEC
            val after = withContext(NonCancellable + Dispatchers.IO) { DeviceStats.snapshot(app) }
            state.update { it.copy(running = false, totalSeconds = secs, device = after) }
            val current = state.value
            if (current.rows.isNotEmpty()) {
                withContext(NonCancellable) {
                    exportJson("lab-results", BenchmarkExport.resultsJson(current))
                }
            }
        }
    }

    private suspend fun exportGold(
        report: GoldReport,
        secs: Double,
        maxMinutes: Int?,
        deviceStart: String,
        deviceEnd: String,
    ) = exportJson("gold-results", BenchmarkExport.goldJson(report, secs, maxMinutes, deviceStart, deviceEnd))

    private suspend fun exportJson(
        prefix: String,
        json: JsonObject,
    ) {
        val savedName =
            withContext(Dispatchers.IO) {
                val out = BenchmarkExport.file(modelsDirProvider().parentFile, prefix)
                runCatching {
                    out.writeText(json.toString())
                    out.name
                }.getOrNull()
            }
        if (savedName != null) state.update { it.copy(message = "Saved $savedName") }
    }

    private companion object {
        const val LIVE_NEWS_LIMIT = 15
        const val DEVICE_POLL_EVERY = 10
        const val FIVE_MIN_BENCHMARK_MIN = 5
        const val MILLIS_PER_MIN = 60_000L
        const val NANOS_PER_SEC = 1e9
    }
}
