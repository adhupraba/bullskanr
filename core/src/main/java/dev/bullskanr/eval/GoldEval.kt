package dev.bullskanr.eval

import dev.bullskanr.domain.AnnouncementRules
import dev.bullskanr.domain.runCatchingCancellable
import dev.bullskanr.ml.engine.HostedException
import dev.bullskanr.ml.engine.LlmEngine
import dev.bullskanr.ml.tagger.BatchResult
import dev.bullskanr.ml.tagger.BatchTagger
import dev.bullskanr.ml.tagger.EventType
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
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.boolean
import kotlinx.serialization.json.double
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import java.util.concurrent.atomic.AtomicInteger
import kotlin.math.abs

/** One labelled real-world item (see core/src/main/resources/gold). */
sealed interface GoldItem {
    val id: Int
    val title: String
    val source: String

    data class Company(
        override val id: Int,
        override val title: String,
        override val source: String,
        val symbol: String,
        val company: String,
        val isFiling: Boolean,
        val direction: Int,
        val event: String,
        val materiality: Double,
        val about: Boolean,
    ) : GoldItem

    data class Macro(
        override val id: Int,
        override val title: String,
        override val source: String,
        val factors: Set<Pair<String, Int>>,
        val persistence: String,
        val relevance: Double,
    ) : GoldItem
}

object GoldSet {
    fun load(resource: String = "/gold/gold_v1.json"): Pair<String, List<GoldItem>> {
        val text =
            GoldSet::class.java
                .getResourceAsStream(resource)!!
                .bufferedReader()
                .use { it.readText() }
        val root = Json.parseToJsonElement(text).jsonObject
        val items =
            root["items"]!!.jsonArray.map { el ->
                val o = el.jsonObject
                val l = o["label"]!!.jsonObject
                val kind = o.str("kind")
                if (kind == "macro") {
                    GoldItem.Macro(
                        o["id"]!!.jsonPrimitive.int,
                        o.str("title"),
                        o.str("source"),
                        l["factors"]!!
                            .jsonArray
                            .map { f ->
                                f.jsonObject.str("factor") to f.jsonObject["direction"]!!.jsonPrimitive.int
                            }.toSet(),
                        l.str("persistence"),
                        l["india_relevance"]!!.jsonPrimitive.double,
                    )
                } else {
                    GoldItem.Company(
                        o["id"]!!.jsonPrimitive.int,
                        o.str("title"),
                        o.str("source"),
                        o.str("symbol"),
                        o.str("company"),
                        kind == "filing",
                        l["direction"]!!.jsonPrimitive.int,
                        l.str("event"),
                        l["materiality"]!!.jsonPrimitive.double,
                        l["about"]!!.jsonPrimitive.boolean,
                    )
                }
            }
        return root.str("version") to items
    }

    private fun JsonObject.str(k: String) = this[k]?.jsonPrimitive?.content.orEmpty()

    /** Filings our rules mark routine never reach the model, so they are excluded from evaluation. */
    fun evaluable(items: List<GoldItem>) =
        items.filter {
            it !is GoldItem.Company || !it.isFiling ||
                !AnnouncementRules.isRoutine(it.source.substringAfter("NSE filing · "), it.title)
        }
}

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

object GoldMetrics {
    private fun sign(x: Double) =
        if (x > 0.2) {
            1
        } else if (x < -0.2) {
            -1
        } else {
            0
        }

    fun spearman(
        a: List<Double>,
        b: List<Double>,
    ): Double {
        if (a.size < 3) return Double.NaN

        fun ranks(x: List<Double>): List<Double> {
            val idx = x.indices.sortedBy { x[it] }
            val r = DoubleArray(x.size)
            var i = 0
            while (i < idx.size) {
                var j = i
                while (j + 1 < idx.size && x[idx[j + 1]] == x[idx[i]]) j++
                val avg = (i + j) / 2.0
                for (k in i..j) r[idx[k]] = avg
                i = j + 1
            }
            return r.toList()
        }
        val ra = ranks(a)
        val rb = ranks(b)
        val ma = ra.average()
        val mb = rb.average()
        val cov = ra.indices.sumOf { (ra[it] - ma) * (rb[it] - mb) }
        val va = ra.sumOf { (it - ma) * (it - ma) }
        val vb = rb.sumOf { (it - mb) * (it - mb) }
        return if (va == 0.0 || vb == 0.0) Double.NaN else cov / kotlin.math.sqrt(va * vb)
    }

    fun compute(r: GoldReport): Map<String, Double> {
        val m = linkedMapOf<String, Double>()
        val c = r.company
        if (c.isNotEmpty()) {
            m["company.n"] = c.size.toDouble()
            m["company.valid_output"] = validShare(c.map { it.ok to it.engineError })
            c.count { it.engineError }.takeIf { it > 0 }?.let { m["company.engine_errors"] = it.toDouble() }
            val ok = c.filter { it.ok }
            val classes = listOf(-1, 0, 1).filter { cl -> ok.any { it.item.direction == cl } }
            m["company.direction_balanced_acc"] =
                classes
                    .map { cl ->
                        val xs = ok.filter { it.item.direction == cl }
                        xs.count { sign(it.sentiment) == cl }.toDouble() / xs.size
                    }.average()
            val moving = ok.filter { it.item.direction != 0 }
            if (moving.isNotEmpty()) {
                m["company.direction_acc_on_movers"] =
                    moving.count { sign(it.sentiment) == it.item.direction }.toDouble() / moving.size
            }
            val opposite = moving.count { sign(it.sentiment) == -it.item.direction }
            if (moving.isNotEmpty()) m["company.direction_opposite_rate"] = opposite.toDouble() / moving.size
            val events = ok.filter { it.item.event != EventType.OTHER.wire }
            if (events.isNotEmpty()) m["company.event_acc_non_other"] = events.count { it.event == it.item.event }.toDouble() / events.size
            m["company.materiality_spearman"] = spearman(ok.map { it.item.materiality }, ok.map { it.materiality })
            val irrelevant = ok.filter { !it.item.about }
            if (irrelevant.isNotEmpty()) {
                m["company.irrelevant_detected"] =
                    irrelevant.count { it.materiality < 0.15 }.toDouble() / irrelevant.size
            }
            val important = ok.filter { it.item.about && it.item.materiality >= 0.5 }
            if (important.isNotEmpty()) {
                m["company.important_flagged"] =
                    important.count { it.materiality >= 0.3 }.toDouble() / important.size
            }
            m["company.mean_ms"] = c.map { it.millis }.average()
        }
        val mc = r.macro
        if (mc.isNotEmpty()) {
            m["macro.n"] = mc.size.toDouble()
            m["macro.valid_output"] = validShare(mc.map { it.ok to it.engineError })
            mc.count { it.engineError }.takeIf { it > 0 }?.let { m["macro.engine_errors"] = it.toDouble() }
            val ok = mc.filter { it.ok }
            var tp = 0
            var fp = 0
            var fn = 0
            ok.forEach { o ->
                val got = if (o.relevance < 0.3) emptySet() else o.factors
                tp += got.count { it in o.item.factors }
                fp += got.count { it !in o.item.factors }
                fn +=
                    o.item.factors.count { it !in got }
            }
            val p = if (tp + fp == 0) 0.0 else tp.toDouble() / (tp + fp)
            val rc = if (tp + fn == 0) 0.0 else tp.toDouble() / (tp + fn)
            m["macro.factor_precision"] = p
            m["macro.factor_recall"] = rc
            m["macro.factor_f1"] = if (p + rc == 0.0) 0.0 else 2 * p * rc / (p + rc)
            val noise = ok.filter { it.item.factors.isEmpty() }
            if (noise.isNotEmpty()) {
                m["macro.noise_rejected"] =
                    noise.count { it.factors.isEmpty() || it.relevance < 0.3 }.toDouble() / noise.size
            }
            m["macro.relevance_spearman"] = spearman(ok.map { it.item.relevance }, ok.map { it.relevance })
            m["macro.mean_ms"] = mc.map { it.millis }.average()
        }
        return m
    }

    /** Share of valid answers among items the model actually answered; engine failures are reported separately. */
    private fun validShare(okAndEngineError: List<Pair<Boolean, Boolean>>): Double {
        val answered = okAndEngineError.filter { !it.second }
        return if (answered.isEmpty()) 0.0 else answered.count { it.first }.toDouble() / answered.size
    }

    fun summary(r: GoldReport): String =
        buildString {
            append("Gold ${r.goldVersion} · ${r.model}\n")
            compute(r).forEach { (k, v) ->
                append(
                    "%-34s %s\n".format(
                        k,
                        if (k.endsWith(".n") ||
                            k.endsWith("_ms") ||
                            k.endsWith("_errors")
                        ) {
                            "%.0f".format(v)
                        } else {
                            "%.3f".format(v)
                        },
                    ),
                )
            }
        }
}

/** Groups raw outcomes produced by [GoldEvaluator.run]. */
fun goldReport(
    version: String,
    model: String,
    outcomes: List<Any>,
) = GoldReport(version, model, outcomes.filterIsInstance<CompanyOutcome>(), outcomes.filterIsInstance<MacroOutcome>())
