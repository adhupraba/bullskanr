package dev.bullskanr.pipeline

import dev.bullskanr.data.db.MACRO_SYMBOL
import dev.bullskanr.data.db.StoryEntity
import dev.bullskanr.ml.engine.HostedException
import dev.bullskanr.ml.engine.LlmEngine
import dev.bullskanr.ml.tagger.BatchResult
import dev.bullskanr.ml.tagger.BatchTagger
import dev.bullskanr.ml.tagger.MacroInput
import dev.bullskanr.ml.tagger.TagInput
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.sync.withPermit
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference

/**
 * The hosted half of [TaggingService]: reads stories with the user's hosted model in batches, several requests in
 * flight, and hands each finished story to [record]. Split out of TaggingService (MISC-01); behaviour unchanged.
 */
internal class HostedBatchReader(
    private val env: TaggingEnvironment,
    private val clock: () -> Long,
    /** Stores one story's new row and counts it as read by the hosted model. */
    private val record: suspend (StoryEntity) -> Unit,
) {
    /** Why the hosted model stopped part-way: [kind] decides whether it's worth trying again this run (it isn't). */
    data class Stop(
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

    data class Batched(
        val left: List<StoryEntity>,
        val stop: Stop?,
        val yielded: Boolean,
    )

    /**
     * Hosted engine: batches of company stories and of market stories, several requests in flight.
     * Stops starting new batches as soon as the provider is out of usage, rejects the key, keeps
     * rate-limiting after the engine's own retries ([onStop] fires once, right then), or [shouldYield] fires.
     * Returns the stories not handled, in queue order, so the phone can read them in the same run.
     */
    suspend fun read(
        engine: LlmEngine,
        queue: List<StoryEntity>,
        names: Map<String, String>,
        deadline: Long,
        shouldYield: () -> Boolean,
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
                                    keep(r, batch, done, lock, note) { s, parse ->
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
                                    keep(r, batch, done, lock, note) { s, parse ->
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
                                                    TaggingService.MAX_STOP_ERROR_CHARS,
                                                )}",
                                            )
                                            onStop(s)
                                        }
                                    }

                                    else -> {
                                        note(
                                            "Batch failed (${e.kind.name.lowercase()}): ${e.message?.take(TaggingService.MAX_ERROR_CHARS)}",
                                        )
                                    }
                                }
                            } catch (e: CancellationException) {
                                throw e
                            } catch (e: Exception) {
                                note("Batch failed: ${e.message?.take(TaggingService.MAX_ERROR_CHARS)}")
                            }
                            progress("Reading news: ${done.size}/${queue.size}")
                        }
                    }
                }.awaitAll()
        }
        if (yielded.get()) {
            note(TaggingService.YIELD_NOTE)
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
        done: MutableSet<String>,
        lock: Mutex,
        note: (String) -> Unit,
        update: (StoryEntity, T?) -> StoryEntity,
    ) {
        if (r.gens.isNotEmpty()) env.addUsage(r.promptTokens, r.completionTokens)
        lock.withLock {
            batch.forEachIndexed { i, s ->
                if (i in r.unanswered) return@forEachIndexed
                record(update(s, r.byIndex[i]))
                done += s.id
            }
        }
        r.error?.let { throw it }
        if (r.unanswered.isNotEmpty()) note("Batch reply cut off: ${r.unanswered.size} stories not answered, left for later")
    }
}
