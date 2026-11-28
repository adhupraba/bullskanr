package dev.bullskanr.pipeline

import android.content.Context
import dev.bullskanr.data.Settings
import dev.bullskanr.data.db.AppDatabase
import dev.bullskanr.data.db.MACRO_SYMBOL
import dev.bullskanr.data.db.StockEntity
import dev.bullskanr.data.db.StoryEntity
import dev.bullskanr.ml.engine.BackendChoice
import dev.bullskanr.ml.engine.HostedException
import dev.bullskanr.ml.engine.LiteRtLmEngine
import dev.bullskanr.ml.engine.LlmEngine
import dev.bullskanr.ml.engine.Providers
import dev.bullskanr.ml.models.ModelVerifier
import dev.bullskanr.ml.tagger.BatchResult
import dev.bullskanr.ml.tagger.BatchTagger
import dev.bullskanr.ml.tagger.ItemTagger
import dev.bullskanr.ml.tagger.MacroInput
import dev.bullskanr.ml.tagger.MacroTagger
import dev.bullskanr.ml.tagger.TagInput
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import java.io.File
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference

/** Loaded on-device engine paired with a suspending closer that serializes native teardown. */
internal class LoadedOnDeviceEngine(
    val engine: LlmEngine,
    val closeSuspending: suspend () -> Unit,
)

/** Persistence boundary for [TaggingService], enabling pure-JVM unit testing without Room. */
internal interface TaggingStore {
    suspend fun untagged(
        symbols: List<String>,
        stockSince: Long,
        macroSince: Long,
    ): List<StoryEntity>

    suspend fun upsert(story: StoryEntity)
}

/** Settings and engine-loading boundary for [TaggingService], enabling unit tests without Android Context. */
internal interface TaggingEnvironment {
    val useHosted: Boolean
    val providerId: String
    val fallbackToLocal: Boolean
    val backend: BackendChoice

    fun resolveModel(): File?

    fun addUsage(
        inTokens: Int,
        outTokens: Int,
    )

    fun hostedEngine(): LlmEngine?

    fun missingHostedSetting(): String?

    suspend fun loadOnDevice(
        model: File,
        backend: BackendChoice,
    ): LoadedOnDeviceEngine
}

private class RoomTaggingStore(
    private val db: AppDatabase,
) : TaggingStore {
    override suspend fun untagged(
        symbols: List<String>,
        stockSince: Long,
        macroSince: Long,
    ): List<StoryEntity> = db.stories().untagged(symbols, stockSince, macroSince)

    override suspend fun upsert(story: StoryEntity) = db.stories().upsert(story)
}

private class AndroidTaggingEnvironment(
    private val context: Context,
    private val settings: Settings,
    private val engines: EngineProvider,
) : TaggingEnvironment {
    override val useHosted: Boolean get() = settings.useHosted
    override val providerId: String get() = settings.providerId
    override val fallbackToLocal: Boolean get() = settings.fallbackToLocal
    override val backend: BackendChoice get() = settings.backend

    override fun resolveModel(): File? = settings.resolveModel()

    override fun addUsage(
        inTokens: Int,
        outTokens: Int,
    ) = settings.addUsage(inTokens, outTokens)

    override fun hostedEngine(): LlmEngine? = engines.hostedEngine()

    override fun missingHostedSetting(): String? = engines.missingHostedSetting()

    override suspend fun loadOnDevice(
        model: File,
        backend: BackendChoice,
    ): LoadedOnDeviceEngine {
        // A catalog-named file must be the official one before native code reads it (SEC-10).
        ModelVerifier.ensureTrusted(model, settings)
        val engine = LiteRtLmEngine.load(model, backend, context.cacheDir)
        return LoadedOnDeviceEngine(engine) { engine.closeSuspending() }
    }
}

/**
 * Reads untagged stories, most important first, until the deadline: with the user's hosted model if chosen,
 * and on the phone for whatever it can't read (usage ran out, key rejected, failed batches).
 * Nothing is dropped: whatever is left is read by the next run or the catch-up job.
 */
class TaggingService internal constructor(
    private val store: TaggingStore,
    private val env: TaggingEnvironment,
    private val clock: () -> Long = System::currentTimeMillis,
) {
    constructor(
        context: Context,
        db: AppDatabase,
        settings: Settings,
        engines: EngineProvider,
    ) : this(
        store = RoomTaggingStore(db),
        env = AndroidTaggingEnvironment(context, settings, engines),
    )

    data class Result(
        val tagged: Int,
        val fallback: Int,
        val remaining: Int,
        val taggedIds: List<String>,
        val skippedNoModel: Boolean = false,
        val taggedHosted: Int = 0,
        val taggedOnDevice: Int = 0,
        val loadError: String? = null,
    )

    companion object {
        const val MAX_ATTEMPTS = 2
        const val STOCK_WINDOW_MS = 14 * 86_400_000L
        const val MACRO_WINDOW_MS = 7 * 86_400_000L
        private const val MAX_ERROR_CHARS = 120
        private const val MAX_STOP_ERROR_CHARS = 200
        private const val YIELD_NOTE = "Yielded to higher-priority run"
    }

    suspend fun pending(
        stocks: List<StockEntity>,
        now: Long,
    ): List<StoryEntity> = store.untagged(stocks.map { it.symbol }, now - STOCK_WINDOW_MS, now - MACRO_WINDOW_MS)

    private class Tally {
        var tagged = 0
        var taggedHosted = 0
        var taggedOnDevice = 0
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
        val yielded: Boolean,
    )

    /**
     * @param onlyIds restrict to these stories (watcher mode).
     * @param shouldYield checked before each batch/story so a background run can yield to a waiting FULL run.
     * @param onModel the model reading right now (null once reading is over), for the progress UI.
     */
    suspend fun run(
        stocks: List<StockEntity>,
        now: Long,
        deadline: Long,
        onlyIds: Set<String>? = null,
        shouldYield: () -> Boolean = { false },
        progress: suspend (String) -> Unit,
        note: (String) -> Unit,
        onModel: suspend (ActiveModel?) -> Unit = {},
    ): Result {
        val all = pending(stocks, now)
        val candidates = if (onlyIds != null) all.filter { it.id in onlyIds } else all
        if (candidates.isEmpty()) return Result(0, 0, all.size, emptyList())
        return read(stocks, StoryTagUpdates.fairOrder(candidates, now), deadline, shouldYield, progress, note, onModel).also {
            onModel(null)
        }
    }

    private suspend fun read(
        stocks: List<StockEntity>,
        initial: List<StoryEntity>,
        deadline: Long,
        shouldYield: () -> Boolean,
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
        if (env.useHosted) {
            val provider = Providers.byId(env.providerId).name
            val hosted = env.hostedEngine()
            if (hosted == null) {
                val missing = env.missingHostedSetting() ?: "incomplete settings"
                note("Hosted model not set up ($missing)")
                if (!env.fallbackToLocal) return finish(stocks, tally, note)
                phoneNote = "$provider isn't set up ($missing)"
            } else {
                note("Model: ${hosted.description} · queue ${queue.size} · batches of ${hosted.batchSize}")
                onModel(ActiveModel(hosted.description, onPhone = false))
                progress("Reading news: 0/${queue.size}")
                val out =
                    runBatched(hosted, queue, names, deadline, shouldYield, tally, progress, note) { stop ->
                        // Switch the label at once; batches already in flight still finish.
                        val next = if (env.fallbackToLocal) "switching to the phone" else "the rest waits for the next run"
                        onModel(ActiveModel(hosted.description, onPhone = false, note = "$provider ${stop.reason}: $next"))
                    }
                queue = out.left
                if (queue.isEmpty() || out.yielded || clock() >= deadline || !env.fallbackToLocal) {
                    return finish(stocks, tally, note)
                }
                if (shouldYield()) {
                    note(YIELD_NOTE)
                    return finish(stocks, tally, note)
                }
                phoneNote = out.stop?.let { "$provider ${it.reason}, so the phone reads the rest" }
                    ?: "$provider couldn't read ${queue.size}, so the phone reads them"
                note("Reading the remaining ${queue.size} on the phone")
            }
        }

        if (shouldYield()) {
            note(YIELD_NOTE)
            return finish(stocks, tally, note)
        }

        // 2. On-device model on the phone.
        val model = env.resolveModel()
        if (model == null) {
            note("Tagging skipped: no on-device model installed")
            return finish(stocks, tally, note, skippedNoModel = tally.tagged == 0)
        }
        return readOnDevice(stocks, queue, names, model, phoneNote, deadline, shouldYield, tally, progress, note, onModel)
    }

    private suspend fun readOnDevice(
        stocks: List<StockEntity>,
        queue: List<StoryEntity>,
        names: Map<String, String>,
        model: File,
        phoneNote: String?,
        deadline: Long,
        shouldYield: () -> Boolean,
        tally: Tally,
        progress: suspend (String) -> Unit,
        note: (String) -> Unit,
        onModel: suspend (ActiveModel?) -> Unit,
    ): Result {
        var loaded: LoadedOnDeviceEngine? = null
        var loadError: String? = null
        try {
            progress("Loading on-device model")
            onModel(ActiveModel(ActiveModel.phoneName(model.name), onPhone = true, note = phoneNote))
            loaded =
                try {
                    env.loadOnDevice(model, env.backend)
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    val detail = errorDetail(e)
                    loadError = detail
                    note("⚠ News not read: on-device model failed to load ($detail)")
                    null
                }
            val engine = loaded?.engine
            if (engine != null) {
                onModel(ActiveModel(ActiveModel.phoneName(engine.description), onPhone = true, note = phoneNote))
                note("Model: ${engine.description}, init %.1fs · queue ${queue.size}".format(engine.initSeconds))
                val itemTagger = ItemTagger(engine)
                val macroTagger = MacroTagger(engine)
                for ((i, story) in queue.withIndex()) {
                    if (shouldYield()) {
                        note(YIELD_NOTE)
                        break
                    }
                    if (clock() >= deadline) {
                        note("Tagging time budget reached")
                        break
                    }
                    progress("Reading ${i + 1}/${queue.size}: ${if (story.symbol == MACRO_SYMBOL) "market news" else story.symbol}")
                    val read =
                        if (story.symbol == MACRO_SYMBOL) {
                            tagMacro(macroTagger, story, engine.description)
                        } else {
                            tagStock(itemTagger, story, names, engine.description)
                        }
                    // ItemTagger/MacroTagger catch Throwable; check cancellation before acting on what may be a cancelled call.
                    currentCoroutineContext().ensureActive()
                    when (read) {
                        is PhoneRead.Read -> {
                            record(read.story, tally, onPhone = true)
                        }

                        // The model never answered: no story is charged an attempt (a failing GPU would otherwise turn
                        // the whole backlog neutral within two runs). The rest waits for the next run.
                        is PhoneRead.EngineFailed -> {
                            loadError = read.detail
                            note("⚠ News not read: on-device model failed (${read.detail})")
                            break
                        }
                    }
                }
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            val detail = errorDetail(e)
            loadError = loadError ?: detail
            note("⚠ News not read: on-device tagging failed ($detail)")
        } finally {
            withContext(NonCancellable) {
                loaded?.closeSuspending?.invoke()
            }
        }
        return finish(stocks, tally, note, loadError = loadError)
    }

    private fun errorDetail(e: Exception): String =
        e.message?.takeIf { it.isNotBlank() }?.take(MAX_ERROR_CHARS) ?: e::class.simpleName ?: "unknown error"

    private suspend fun record(
        updated: StoryEntity,
        tally: Tally,
        onPhone: Boolean,
    ) {
        store.upsert(updated)
        when (updated.taggedBy) {
            "llm" -> {
                tally.tagged++
                if (onPhone) tally.taggedOnDevice++ else tally.taggedHosted++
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
        skippedNoModel: Boolean = false,
        loadError: String? = null,
    ): Result {
        val remaining = pending(stocks, clock()).size
        note("Tagging: ${tally.tagged} read, ${tally.fallback} gave up, $remaining waiting")
        return Result(
            tagged = tally.tagged,
            fallback = tally.fallback,
            remaining = remaining,
            taggedIds = tally.ids,
            skippedNoModel = skippedNoModel,
            taggedHosted = tally.taggedHosted,
            taggedOnDevice = tally.taggedOnDevice,
            loadError = loadError,
        )
    }

    /**
     * Hosted engine: batches of company stories and of market stories, several requests in flight.
     * Stops starting new batches as soon as the provider is out of usage, rejects the key, keeps
     * rate-limiting after the engine's own retries ([onStop] fires once, right then), or [shouldYield] fires.
     * Returns the stories not handled, in queue order, so the phone can read them in the same run.
     */
    private suspend fun runBatched(
        engine: LlmEngine,
        queue: List<StoryEntity>,
        names: Map<String, String>,
        deadline: Long,
        shouldYield: () -> Boolean,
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
        val done = ConcurrentHashMap.newKeySet<String>()
        val stop = AtomicReference<Stop?>(null)
        val yielded = AtomicBoolean(false)
        val gate = Semaphore(engine.parallelism)
        val lock = Mutex()
        coroutineScope {
            batches
                .map { batch ->
                    async {
                        if (stop.get() != null || yielded.get() || clock() >= deadline) return@async
                        gate.withPermit {
                            if (stop.get() != null || yielded.get() || clock() >= deadline) return@withPermit
                            if (shouldYield()) {
                                yielded.set(true)
                                return@withPermit
                            }
                            try {
                                if (batch.first().symbol == MACRO_SYMBOL) {
                                    val r = tagger.macro(batch.map { MacroInput(it.title, it.body, it.source) }, deadlineMs = deadline)
                                    keep(r, batch, tally, done, lock, note) { s, parse ->
                                        StoryTagUpdates.applyMacro(s, parse, r.gen?.text.orEmpty(), engine.description)
                                    }
                                } else {
                                    val r =
                                        tagger.company(
                                            batch.map {
                                                TagInput(names[it.symbol] ?: it.symbol, it.symbol, it.source, it.title, it.body)
                                            },
                                            deadlineMs = deadline,
                                        )
                                    keep(r, batch, tally, done, lock, note) { s, parse ->
                                        StoryTagUpdates.applyStock(s, parse, r.gen?.text.orEmpty(), engine.description)
                                    }
                                }
                            } catch (e: HostedException) {
                                when (e.kind) {
                                    // The engine already waited out short rate limits; one that persists means usage is used up for now.
                                    HostedException.Kind.AUTH, HostedException.Kind.QUOTA, HostedException.Kind.RATE_LIMIT -> {
                                        val s = Stop(e.kind, e.message)
                                        if (stop.compareAndSet(null, s)) {
                                            note(
                                                "Hosted model stopped (${e.kind.name.lowercase()}): ${e.message?.take(
                                                    MAX_STOP_ERROR_CHARS,
                                                )}",
                                            )
                                            onStop(s)
                                        }
                                    }

                                    else -> {
                                        note("Batch failed (${e.kind.name.lowercase()}): ${e.message?.take(MAX_ERROR_CHARS)}")
                                    }
                                }
                            } catch (e: CancellationException) {
                                throw e
                            } catch (e: Exception) {
                                note("Batch failed: ${e.message?.take(MAX_ERROR_CHARS)}")
                            }
                            progress("Reading news: ${done.size}/${queue.size}")
                        }
                    }
                }.awaitAll()
        }
        if (yielded.get()) {
            note(YIELD_NOTE)
        } else if (clock() >= deadline) {
            note("Tagging time budget reached")
        }
        return Batched(queue.filter { it.id !in done }, stop.get(), yielded.get())
    }

    /**
     * Stores what a batch answered (bad answers included: they spend an attempt). Stories it never answered (reply cut
     * off, a follow-up request failed) are left as they are, so they cost no attempt and the phone or the next run reads
     * them. A follow-up failure is rethrown afterwards, to be handled like a failed batch.
     */
    private suspend fun <T> keep(
        r: BatchResult<T>,
        batch: List<StoryEntity>,
        tally: Tally,
        done: MutableSet<String>,
        lock: Mutex,
        note: (String) -> Unit,
        update: (StoryEntity, T?) -> StoryEntity,
    ) {
        if (r.gens.isNotEmpty()) env.addUsage(r.promptTokens, r.completionTokens)
        lock.withLock {
            batch.forEachIndexed { i, s ->
                if (i in r.unanswered) return@forEachIndexed
                record(update(s, r.byIndex[i]), tally, onPhone = false)
                done += s.id
            }
        }
        r.error?.let { throw it }
        if (r.unanswered.isNotEmpty()) note("Batch reply cut off: ${r.unanswered.size} stories not answered, left for later")
    }

    /** One story read on the phone: the row to store, or the engine's failure (then nothing is stored). */
    private sealed interface PhoneRead {
        data class Read(
            val story: StoryEntity,
        ) : PhoneRead

        data class EngineFailed(
            val detail: String,
        ) : PhoneRead
    }

    private suspend fun tagStock(
        tagger: ItemTagger,
        s: StoryEntity,
        names: Map<String, String>,
        model: String,
    ): PhoneRead {
        val out = tagger.tag(TagInput(names[s.symbol] ?: s.symbol, s.symbol, s.source, s.title, s.body))
        out.error?.let { return PhoneRead.EngineFailed(it.take(MAX_ERROR_CHARS)) }
        return PhoneRead.Read(StoryTagUpdates.applyStock(s, out.parse, out.raw, model))
    }

    private suspend fun tagMacro(
        tagger: MacroTagger,
        s: StoryEntity,
        model: String,
    ): PhoneRead {
        val out = tagger.tag(s.title, s.body, s.source)
        out.error?.let { return PhoneRead.EngineFailed(it.take(MAX_ERROR_CHARS)) }
        return PhoneRead.Read(StoryTagUpdates.applyMacro(s, out.parse, out.raw, model))
    }
}
