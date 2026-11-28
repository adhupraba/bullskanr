package dev.bullskanr.pipeline

import android.content.Context
import dev.bullskanr.data.Settings
import dev.bullskanr.data.db.AppDatabase
import dev.bullskanr.data.db.MACRO_SYMBOL
import dev.bullskanr.data.db.StockEntity
import dev.bullskanr.data.db.StoryEntity
import dev.bullskanr.ml.engine.HostedException
import dev.bullskanr.ml.engine.LiteRtLmEngine
import dev.bullskanr.ml.engine.OpenAiCompatEngine
import dev.bullskanr.ml.engine.Providers
import dev.bullskanr.ml.tagger.BatchTagger
import dev.bullskanr.ml.tagger.ItemTagger
import dev.bullskanr.ml.tagger.MacroInput
import dev.bullskanr.ml.tagger.MacroParse
import dev.bullskanr.ml.tagger.MacroTagger
import dev.bullskanr.ml.tagger.TagInput
import dev.bullskanr.ml.tagger.TagParse
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.sync.withPermit
import java.util.concurrent.ConcurrentHashMap

/**
 * Reads untagged stories, most important first, until the deadline: with the user's hosted model if chosen,
 * and on the phone for whatever it can't read (usage ran out, key rejected, failed batches).
 * Nothing is dropped: whatever is left is read by the next run or the catch-up job.
 */
class TaggingService(
    private val context: Context,
    private val db: AppDatabase,
    private val settings: Settings,
    private val engines: EngineProvider,
) {
    data class Result(
        val tagged: Int,
        val fallback: Int,
        val remaining: Int,
        val taggedIds: List<String>,
        val skippedNoModel: Boolean = false,
    )

    companion object {
        const val MAX_ATTEMPTS = 2
        const val STOCK_WINDOW_MS = 14 * 86_400_000L
        const val MACRO_WINDOW_MS = 7 * 86_400_000L
    }

    suspend fun pending(
        stocks: List<StockEntity>,
        now: Long,
    ): List<StoryEntity> = db.stories().untagged(stocks.map { it.symbol }, now - STOCK_WINDOW_MS, now - MACRO_WINDOW_MS)

    private class Tally {
        var tagged = 0
        var fallback = 0
        val ids = mutableListOf<String>()
    }

    /** Why the hosted model stopped part-way: [kind] decides whether it's worth trying again this run (it isn't). */
    private data class Stop(
        val kind: HostedException.Kind,
        val message: String?,
    ) {
        val reason get() =
            when (kind) {
                HostedException.Kind.QUOTA -> "usage ran out"
                HostedException.Kind.AUTH -> "rejected the key"
                else -> "kept rate-limiting"
            }
    }

    private data class Batched(
        val left: List<StoryEntity>,
        val stop: Stop?,
    )

    /**
     * @param onlyIds restrict to these stories (watcher mode).
     * @param onModel the model reading right now (null once reading is over), for the progress UI.
     */
    suspend fun run(
        stocks: List<StockEntity>,
        now: Long,
        deadline: Long,
        onlyIds: Set<String>? = null,
        progress: suspend (String) -> Unit,
        note: (String) -> Unit,
        onModel: suspend (ActiveModel?) -> Unit = {},
    ): Result {
        val all = pending(stocks, now)
        val candidates = if (onlyIds != null) all.filter { it.id in onlyIds } else all
        if (candidates.isEmpty()) return Result(0, 0, all.size, emptyList())
        return read(stocks, StoryTagUpdates.fairOrder(candidates, now), deadline, progress, note, onModel).also { onModel(null) }
    }

    private suspend fun read(
        stocks: List<StockEntity>,
        initial: List<StoryEntity>,
        deadline: Long,
        progress: suspend (String) -> Unit,
        note: (String) -> Unit,
        onModel: suspend (ActiveModel?) -> Unit,
    ): Result {
        var queue = initial
        val names = stocks.associate { it.symbol to it.name }
        val tally = Tally()
        // Why the phone is reading instead of the chosen hosted model (shown next to the model name).
        var phoneNote: String? = null

        // 1. The user's hosted model, if chosen.
        if (settings.useHosted) {
            val provider = Providers.byId(settings.providerId).name
            val hosted = engines.hostedEngine()
            if (hosted == null) {
                val missing = engines.missingHostedSetting() ?: "incomplete settings"
                note("Hosted model not set up ($missing)")
                if (!settings.fallbackToLocal) return finish(stocks, tally, note)
                phoneNote = "$provider isn't set up ($missing)"
            } else {
                note("Model: ${hosted.description} · queue ${queue.size} · batches of ${hosted.batchSize}")
                onModel(ActiveModel(hosted.description, onPhone = false))
                progress("Reading news: 0/${queue.size}")
                val out =
                    runBatched(hosted, queue, names, deadline, tally, progress, note) { stop ->
                        // Switch the label at once; batches already in flight still finish.
                        val next = if (settings.fallbackToLocal) "switching to the phone" else "the rest waits for the next run"
                        onModel(ActiveModel(hosted.description, onPhone = false, note = "$provider ${stop.reason}: $next"))
                    }
                queue = out.left
                if (queue.isEmpty() || System.currentTimeMillis() >= deadline || !settings.fallbackToLocal) {
                    return finish(stocks, tally, note)
                }
                phoneNote = out.stop?.let { "$provider ${it.reason}, so the phone reads the rest" }
                    ?: "$provider couldn't read ${queue.size}, so the phone reads them"
                note("Reading the remaining ${queue.size} on the phone")
            }
        }

        // 2. On-device model on the phone.
        val model = settings.resolveModel()
        if (model == null) {
            note("Tagging skipped: no on-device model installed")
            val r = finish(stocks, tally, note)
            return r.copy(skippedNoModel = tally.tagged == 0)
        }
        progress("Loading on-device model")
        onModel(ActiveModel(ActiveModel.phoneName(model.name), onPhone = true, note = phoneNote))
        val engine = LiteRtLmEngine.load(model, settings.backend, context.cacheDir)
        onModel(ActiveModel(ActiveModel.phoneName(engine.description), onPhone = true, note = phoneNote))
        note("Model: ${engine.description}, init %.1fs · queue ${queue.size}".format(engine.initSeconds))
        val itemTagger = ItemTagger(engine)
        val macroTagger = MacroTagger(engine)
        try {
            for ((i, story) in queue.withIndex()) {
                if (System.currentTimeMillis() >= deadline) {
                    note("Tagging time budget reached")
                    break
                }
                progress("Reading ${i + 1}/${queue.size}: ${if (story.symbol == MACRO_SYMBOL) "market news" else story.symbol}")
                val updated =
                    if (story.symbol == MACRO_SYMBOL) {
                        tagMacro(macroTagger, story, engine.description)
                    } else {
                        tagStock(itemTagger, story, names, engine.description)
                    }
                record(updated, tally)
            }
        } finally {
            engine.close()
        }
        return finish(stocks, tally, note)
    }

    private suspend fun record(
        updated: StoryEntity,
        tally: Tally,
    ) {
        db.stories().upsert(updated)
        when (updated.taggedBy) {
            "llm" -> {
                tally.tagged++
                tally.ids += updated.id
            }

            "fallback" -> {
                tally.fallback++
            }
        }
    }

    private suspend fun finish(
        stocks: List<StockEntity>,
        tally: Tally,
        note: (String) -> Unit,
    ): Result {
        val remaining = pending(stocks, System.currentTimeMillis()).size
        note("Tagging: ${tally.tagged} read, ${tally.fallback} gave up, $remaining waiting")
        return Result(tally.tagged, tally.fallback, remaining, tally.ids)
    }

    /**
     * Hosted engine: batches of company stories and of market stories, several requests in flight.
     * Stops starting new batches as soon as the provider is out of usage, rejects the key, or keeps
     * rate-limiting after the engine's own retries ([onStop] fires once, right then).
     * Returns the stories not handled, in queue order, so the phone can read them in the same run.
     */
    private suspend fun runBatched(
        engine: OpenAiCompatEngine,
        queue: List<StoryEntity>,
        names: Map<String, String>,
        deadline: Long,
        tally: Tally,
        progress: suspend (String) -> Unit,
        note: (String) -> Unit,
        onStop: suspend (Stop) -> Unit,
    ): Batched {
        val tagger = BatchTagger(engine)
        val company = queue.filter { it.symbol != MACRO_SYMBOL }.chunked(engine.batchSize)
        val macro = queue.filter { it.symbol == MACRO_SYMBOL }.chunked(engine.batchSize)
        // Interleave so neither kind waits for the other.
        val batches = (0 until maxOf(company.size, macro.size)).flatMap { i -> listOfNotNull(company.getOrNull(i), macro.getOrNull(i)) }
        val done =
            ConcurrentHashMap
                .newKeySet<String>()
        val stop =
            java.util.concurrent.atomic
                .AtomicReference<Stop?>(null)
        val gate = Semaphore(engine.parallelism)
        val lock = Mutex()
        var finished = 0
        coroutineScope {
            batches
                .map { batch ->
                    async {
                        gate.withPermit {
                            if (stop.get() != null || System.currentTimeMillis() >= deadline) return@withPermit
                            try {
                                val isMacro = batch.first().symbol == MACRO_SYMBOL
                                if (isMacro) {
                                    val r = tagger.macro(batch.map { MacroInput(it.title, it.body, it.source) })
                                    r.gen?.let { settings.addUsage(it.prefillTokens ?: 0, it.decodeTokens ?: 0) }
                                    lock.withLock {
                                        batch.forEachIndexed { i, s ->
                                            val parse = r.byIndex[i]
                                            record(StoryTagUpdates.applyMacro(s, parse, r.gen?.text.orEmpty(), engine.description), tally)
                                            done += s.id
                                        }
                                    }
                                } else {
                                    val r =
                                        tagger.company(
                                            batch.map { TagInput(names[it.symbol] ?: it.symbol, it.symbol, it.source, it.title, it.body) },
                                        )
                                    r.gen?.let { settings.addUsage(it.prefillTokens ?: 0, it.decodeTokens ?: 0) }
                                    lock.withLock {
                                        batch.forEachIndexed { i, s ->
                                            record(
                                                StoryTagUpdates.applyStock(s, r.byIndex[i], r.gen?.text.orEmpty(), engine.description),
                                                tally,
                                            )
                                            done += s.id
                                        }
                                    }
                                }
                            } catch (e: HostedException) {
                                when (e.kind) {
                                    // The engine already waited out short rate limits; one that persists means usage is used up for now.
                                    HostedException.Kind.AUTH, HostedException.Kind.QUOTA, HostedException.Kind.RATE_LIMIT -> {
                                        val s = Stop(e.kind, e.message)
                                        if (stop.compareAndSet(null, s)) {
                                            note("Hosted model stopped (${e.kind.name.lowercase()}): ${e.message?.take(200)}")
                                            onStop(s)
                                        }
                                    }

                                    else -> {
                                        note("Batch failed (${e.kind.name.lowercase()}): ${e.message?.take(120)}")
                                    }
                                }
                            } catch (e: CancellationException) {
                                throw e
                            } catch (e: Exception) {
                                note("Batch failed: ${e.message?.take(120)}")
                            }
                            lock.withLock { finished++ }
                            progress("Reading news: ${done.size}/${queue.size}")
                        }
                    }
                }.awaitAll()
        }
        if (System.currentTimeMillis() >= deadline) note("Tagging time budget reached")
        return Batched(queue.filter { it.id !in done }, stop.get())
    }

    private suspend fun tagStock(
        tagger: ItemTagger,
        s: StoryEntity,
        names: Map<String, String>,
        model: String,
    ): StoryEntity {
        val out = tagger.tag(TagInput(names[s.symbol] ?: s.symbol, s.symbol, s.source, s.title, s.body))
        return StoryTagUpdates.applyStock(
            s,
            out.parse.takeIf { it is TagParse.Ok } ?: TagParse.Failed((out.parse as? TagParse.Failed)?.reason ?: out.error ?: "unknown"),
            out.raw,
            model,
        )
    }

    private suspend fun tagMacro(
        tagger: MacroTagger,
        s: StoryEntity,
        model: String,
    ): StoryEntity {
        val out = tagger.tag(s.title, s.body, s.source)
        return StoryTagUpdates.applyMacro(
            s,
            out.parse.takeIf { it is MacroParse.Ok }
                ?: MacroParse.Failed((out.parse as? MacroParse.Failed)?.reason ?: out.error ?: "unknown"),
            out.raw,
            model,
        )
    }
}
