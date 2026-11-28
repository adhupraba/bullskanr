package dev.bullskanr.eval

import dev.bullskanr.domain.runCatchingCancellable
import dev.bullskanr.ml.engine.HostedException
import dev.bullskanr.ml.engine.LlmEngine
import dev.bullskanr.ml.tagger.BatchResult
import dev.bullskanr.ml.tagger.BatchTagger
import dev.bullskanr.ml.tagger.ItemTagger
import dev.bullskanr.ml.tagger.MacroInput
import dev.bullskanr.ml.tagger.MacroParse
import dev.bullskanr.ml.tagger.MacroTag
import dev.bullskanr.ml.tagger.MacroTagger
import dev.bullskanr.ml.tagger.NewsTag
import dev.bullskanr.ml.tagger.TagInput
import dev.bullskanr.ml.tagger.TagParse
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import java.util.concurrent.atomic.AtomicInteger
import kotlin.math.abs

data class CompanyOutcome(
    val item: GoldItem.Company,
    val ok: Boolean,
    val sentiment: Double,
    val materiality: Double,
    val event: String,
    val millis: Long,
    val credibility: Double = 0.0,
    val attempts: Int = 1,
    val prefillTps: Double? = null,
    val decodeTps: Double? = null,
    val ttftSec: Double? = null,
    val raw: String = "",
    val failure: String? = null,
    /** No answer because the engine failed (quota, network, cut off), not because the model answered badly. */
    val engineError: Boolean = false,
)

data class MacroOutcome(
    val item: GoldItem.Macro,
    val ok: Boolean,
    val factors: Set<Pair<String, Int>>,
    val relevance: Double,
    val persistence: String,
    val millis: Long,
    val raw: String = "",
    val failure: String? = null,
    /** No answer because the engine failed (quota, network, cut off), not because the model answered badly. */
    val engineError: Boolean = false,
)

data class GoldReport(
    val goldVersion: String,
    val model: String,
    val company: List<CompanyOutcome>,
    val macro: List<MacroOutcome>,
) {
    fun metrics(): Map<String, Double> = GoldMetrics.compute(this)

    fun summary(): String = GoldMetrics.summary(this)
}

class GoldEvaluator(
    private val engine: LlmEngine,
    private val constrainedJson: Boolean = true,
    private val reusePrefix: Boolean = true,
) {
    suspend fun run(
        items: List<GoldItem>,
        progress: suspend (Int, Int) -> Unit = { _, _ -> },
    ): List<Any> = run(items, maxDurationMillis = null, onItem = {}, progress = progress)

    /** Runs [items], optionally stopping once [maxDurationMillis] elapses and streaming each completed result to [onItem]. */
    suspend fun run(
        items: List<GoldItem>,
        maxDurationMillis: Long? = null,
        onItem: suspend (Any) -> Unit = {},
        progress: suspend (Int, Int) -> Unit = { _, _ -> },
    ): List<Any> =
        if (engine.batchSize > 1) {
            runBatched(items, maxDurationMillis, onItem, progress)
        } else {
            runSingle(items, maxDurationMillis, onItem, progress)
        }

    private suspend fun runSingle(
        items: List<GoldItem>,
        maxDurationMillis: Long?,
        onItem: suspend (Any) -> Unit,
        progress: suspend (Int, Int) -> Unit,
    ): List<Any> {
        val itemTagger = ItemTagger(engine, constrainedJson, reusePrefix)
        val macroTagger = MacroTagger(engine, constrainedJson, reusePrefix)
        val deadlineNs = maxDurationMillis?.let { System.nanoTime() + it * 1_000_000L }
        val out = mutableListOf<Any>()
        for ((i, it) in items.withIndex()) {
            if (deadlineNs != null && System.nanoTime() >= deadlineNs) break
            progress(i, items.size)
            val t0 = System.nanoTime()
            val outcome: Any =
                when (it) {
                    is GoldItem.Company -> {
                        val r = itemTagger.tag(TagInput(it.company, it.symbol, it.source, it.title))
                        val tag = (r.parse as? TagParse.Ok)?.tag
                        CompanyOutcome(
                            item = it,
                            ok = tag != null,
                            sentiment = tag?.sentiment ?: 0.0,
                            materiality = tag?.materiality ?: 0.0,
                            event = tag?.eventType?.wire ?: "",
                            millis = (System.nanoTime() - t0) / 1_000_000,
                            credibility = tag?.credibility ?: 0.0,
                            attempts = r.attempts,
                            prefillTps = r.gen?.prefillTokensPerSec,
                            decodeTps = r.gen?.decodeTokensPerSec,
                            ttftSec = r.gen?.timeToFirstTokenSec,
                            raw = r.raw,
                            failure = r.error ?: (r.parse as? TagParse.Failed)?.reason,
                            engineError = r.error != null,
                        )
                    }

                    is GoldItem.Macro -> {
                        val r = macroTagger.tag(it.title, "", it.source)
                        val tag = (r.parse as? MacroParse.Ok)?.tag
                        macroOutcome(
                            it,
                            tag,
                            (System.nanoTime() - t0) / 1_000_000,
                            raw = r.raw,
                            failure = r.error ?: (r.parse as? MacroParse.Failed)?.reason,
                            engineError = r.error != null,
                        )
                    }
                }
            if (deadlineNs != null && System.nanoTime() > deadlineNs) break
            out += outcome
            onItem(outcome)
        }
        progress(out.size, items.size)
        return out
    }

    /**
     * Hosted engines: same prompts, many items per request, several requests in flight. Stops starting batches once
     * [maxDurationMillis] has passed; items cut short by it are left out, like [runSingle] does.
     */
    private suspend fun runBatched(
        items: List<GoldItem>,
        maxDurationMillis: Long?,
        onItem: suspend (Any) -> Unit,
        progress: suspend (Int, Int) -> Unit,
    ): List<Any> =
        coroutineScope {
            val deadlineMs = maxDurationMillis?.let { System.currentTimeMillis() + it }

            fun timeUp() = deadlineMs != null && System.currentTimeMillis() >= deadlineMs
            val tagger = BatchTagger(engine)
            val gate = Semaphore(engine.parallelism)
            val done = AtomicInteger(0)
            val company = items.filterIsInstance<GoldItem.Company>().chunked(engine.batchSize)
            val macro = items.filterIsInstance<GoldItem.Macro>().chunked(engine.batchSize)
            val jobs =
                company.map { batch ->
                    async<List<Any>> {
                        gate.withPermit {
                            if (timeUp()) return@withPermit emptyList()
                            val t0 = System.nanoTime()
                            val r =
                                runCatchingCancellable {
                                    tagger.company(batch.map { TagInput(it.company, it.symbol, it.source, it.title) }, deadlineMs)
                                }
                            val per = (System.nanoTime() - t0) / 1_000_000 / batch.size
                            batch
                                .mapIndexedNotNull { i, it ->
                                    val miss = miss(r, i) { p -> (p as? TagParse.Failed)?.reason }
                                    if (miss.engine && timeUp()) return@mapIndexedNotNull null
                                    val tag = (r.getOrNull()?.byIndex?.get(i) as? TagParse.Ok)?.tag
                                    companyOutcome(it, tag, per, miss).also { o -> onItem(o) }
                                }.also { progress(done.addAndGet(it.size), items.size) }
                        }
                    }
                } +
                    macro.map { batch ->
                        async<List<Any>> {
                            gate.withPermit {
                                if (timeUp()) return@withPermit emptyList()
                                val t0 = System.nanoTime()
                                val r =
                                    runCatchingCancellable { tagger.macro(batch.map { MacroInput(it.title, "", it.source) }, deadlineMs) }
                                val per = (System.nanoTime() - t0) / 1_000_000 / batch.size
                                batch
                                    .mapIndexedNotNull { i, it ->
                                        val miss = miss(r, i) { p -> (p as? MacroParse.Failed)?.reason }
                                        if (miss.engine && timeUp()) return@mapIndexedNotNull null
                                        val tag = (r.getOrNull()?.byIndex?.get(i) as? MacroParse.Ok)?.tag
                                        macroOutcome(it, tag, per, failure = miss.reason, engineError = miss.engine).also { o -> onItem(o) }
                                    }.also { progress(done.addAndGet(it.size), items.size) }
                            }
                        }
                    }
            jobs.awaitAll().flatten()
        }

    /** Why an item has no tag, and whether the engine (not the model's answer) was at fault: those don't count as invalid output. */
    private data class Miss(
        val reason: String?,
        val engine: Boolean,
    )

    private fun <T> miss(
        r: Result<BatchResult<T>>,
        i: Int,
        failedReason: (T) -> String?,
    ): Miss {
        val res = r.getOrElse { return Miss(errorText(it), engine = true) }
        if (i in res.unanswered) return Miss(res.error?.let(::errorText) ?: "reply cut off", engine = true)
        val parse = res.byIndex[i] ?: return Miss("missing from batch reply", engine = false)
        return Miss(failedReason(parse), engine = false)
    }

    private fun errorText(e: Throwable): String =
        (e as? HostedException)?.let { "hosted error (${it.kind.name.lowercase()}): ${it.message}" } ?: "engine error: $e"

    private fun companyOutcome(
        it: GoldItem.Company,
        tag: NewsTag?,
        ms: Long,
        miss: Miss,
    ) = CompanyOutcome(
        it,
        tag != null,
        tag?.sentiment ?: 0.0,
        tag?.materiality ?: 0.0,
        tag?.eventType?.wire ?: "",
        ms,
        credibility = tag?.credibility ?: 0.0,
        failure = if (tag != null) null else miss.reason,
        engineError = tag == null && miss.engine,
    )

    private fun macroOutcome(
        it: GoldItem.Macro,
        tag: MacroTag?,
        ms: Long,
        raw: String = "",
        failure: String? = null,
        engineError: Boolean = false,
    ) = MacroOutcome(
        it,
        tag != null,
        tag
            ?.factors
            ?.filter { f -> abs(f.direction) >= 0.2 }
            ?.map { f ->
                f.factor.wire to (
                    if (f.direction >
                        0
                    ) {
                        1
                    } else {
                        -1
                    }
                )
            }?.toSet()
            .orEmpty(),
        tag?.indiaRelevance ?: 0.0,
        tag
            ?.persistence
            ?.name
            ?.lowercase()
            .orEmpty(),
        ms,
        raw = raw,
        failure = if (tag != null) null else failure,
        engineError = tag == null && engineError,
    )
}

/** Groups raw outcomes produced by [GoldEvaluator.run]. */
fun goldReport(
    version: String,
    model: String,
    outcomes: List<Any>,
) = GoldReport(version, model, outcomes.filterIsInstance<CompanyOutcome>(), outcomes.filterIsInstance<MacroOutcome>())
