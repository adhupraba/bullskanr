package dev.bullskanr.ml.tagger

import dev.bullskanr.ml.engine.GenRequest
import dev.bullskanr.ml.engine.GenResult
import dev.bullskanr.ml.engine.HostedException
import dev.bullskanr.ml.engine.LlmEngine
import kotlinx.coroutines.CancellationException
import kotlinx.serialization.json.JsonObject
import kotlin.random.Random

data class MacroInput(
    val title: String,
    val body: String,
    val source: String,
)

/**
 * What one batch produced, keyed by the item's index in the request.
 *
 * [byIndex] holds the model's answer per item: Ok, or Failed when the answer itself was bad (unparseable, an id answered
 * twice, a ref that belongs to another item). [unanswered] items were never answered because the reply was cut off or a
 * follow-up request failed: not the model's fault, so callers must not count them against the story. An index in
 * neither was skipped by the model in a complete reply. [error] is why a follow-up request failed after earlier ones
 * had answered; when the very first request fails, the tagger throws instead.
 */
data class BatchResult<T>(
    val byIndex: Map<Int, T>,
    val gens: List<GenResult> = emptyList(),
    val unanswered: Set<Int> = emptySet(),
    val error: Exception? = null,
) {
    /** The last reply, for its raw text. */
    val gen: GenResult? get() = gens.lastOrNull()
    val promptTokens: Int get() = gens.sumOf { it.prefillTokens ?: 0 }
    val completionTokens: Int get() = gens.sumOf { it.decodeTokens ?: 0 }
    val wallMillis: Long get() = gens.sumOf { it.wallMillis }
}

/**
 * Tags many stories per request (for hosted models). Same prompts, schemas and parsers as single-item tagging,
 * so a story's tag means the same thing whichever way it was read.
 *
 * Each item carries its index as "id" and a random short "ref" the model must copy back, so an answer given to the
 * wrong item is caught instead of being stored on the wrong story ([BatchParser.match]). A cut-off reply keeps its
 * finished items and asks again for the rest in smaller requests; a TOO_LARGE error halves the requests, and the
 * smaller size is kept for every later batch of this tagger (one run), so they don't all fail the same way.
 */
class BatchTagger(
    private val engine: LlmEngine,
    private val random: Random = Random.Default,
) {
    /** Most items per request; lowered after a TOO_LARGE error. */
    @Volatile private var maxItems = Int.MAX_VALUE

    private val batchNote =
        """

You will receive several items, each headed by its "id" and "ref". Judge each one independently.
Reply with one JSON object {"items": [...]} containing exactly one entry per item,
each with that item's "id" and "ref" copied exactly.""".trimEnd()

    suspend fun company(
        inputs: List<TagInput>,
        deadlineMs: Long? = null,
    ): BatchResult<TagParse> =
        tagAll(
            Batch(inputs.size, TagPrompt.system + batchNote, BatchSchemas.company, COMPANY_TOKENS_PER_ITEM, deadlineMs) {
                TagPrompt.user(inputs[it])
            },
            parse = { TagParser.parse(it.toString()) },
            rejected = { TagParse.Failed(it) },
        )

    suspend fun macro(
        inputs: List<MacroInput>,
        deadlineMs: Long? = null,
    ): BatchResult<MacroParse> =
        tagAll(
            Batch(inputs.size, MacroPrompt.system + batchNote, BatchSchemas.macro, MACRO_TOKENS_PER_ITEM, deadlineMs) {
                MacroPrompt.user(inputs[it].title, inputs[it].body, inputs[it].source)
            },
            parse = { MacroParser.parse(it.toString()) },
            rejected = { MacroParse.Failed(it) },
        )

    /** What every request of one batch shares; [prompt] renders item i. */
    private class Batch(
        val count: Int,
        val system: String,
        val schema: String,
        val tokensPerItem: Int,
        val deadlineMs: Long?,
        val prompt: (Int) -> String,
    )

    private suspend fun <T> tagAll(
        batch: Batch,
        parse: (JsonObject) -> T,
        rejected: (String) -> T,
    ): BatchResult<T> {
        val refs = BatchParser.refs(batch.count, random)
        val results = HashMap<Int, T>()
        val gens = mutableListOf<GenResult>()
        val unanswered = mutableSetOf<Int>()
        val pending = ArrayDeque(split((0 until batch.count).toList()))
        var error: Exception? = null
        while (pending.isNotEmpty()) {
            val chunk = pending.removeFirst()
            val gen =
                try {
                    engine.generate(request(batch, chunk, refs))
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    if ((e as? HostedException)?.kind == HostedException.Kind.TOO_LARGE && chunk.size > 1) {
                        maxItems = minOf(maxItems, chunk.size / 2)
                        split(chunk).asReversed().forEach(pending::addFirst)
                        continue
                    }
                    if (gens.isEmpty()) throw e
                    error = e
                    pending.addFirst(chunk)
                    break
                }
            gens += gen
            BatchParser.match(BatchParser.items(gen.text), chunk, refs).forEach { (i, answer) ->
                results[i] =
                    when (answer) {
                        is BatchParser.Answer.Given -> parse(answer.item)
                        is BatchParser.Answer.Rejected -> rejected(answer.reason)
                    }
            }
            val missing = chunk.filter { it !in results }
            if (gen.cutOff && missing.isNotEmpty()) {
                when {
                    // Some items were answered: ask again for the rest (fewer each time, so this ends).
                    missing.size < chunk.size -> pending.addFirst(missing)

                    // Nothing fit: halve.
                    chunk.size > 1 -> chunk.chunked((chunk.size + 1) / 2).asReversed().forEach(pending::addFirst)

                    else -> unanswered += missing
                }
            }
        }
        pending.forEach { unanswered += it }
        return BatchResult(results, gens, unanswered, error)
    }

    private fun split(indices: List<Int>): List<List<Int>> =
        if (indices.isEmpty()) emptyList() else indices.chunked(maxItems.coerceIn(1, indices.size))

    private fun request(
        batch: Batch,
        chunk: List<Int>,
        refs: List<String>,
    ) = GenRequest(
        batch.system,
        chunk.joinToString("\n\n") { i -> "Item id: $i · ref: ${refs[i]}\n" + batch.prompt(i) },
        batch.schema,
        maxOutputTokens = batch.tokensPerItem * chunk.size + REPLY_OVERHEAD_TOKENS,
        temperature = 0.0,
        reusePrefix = false,
        deadlineMs = batch.deadlineMs,
    )

    private companion object {
        /** Output room per item: the tag (~50 tokens) plus its id and ref. */
        const val COMPANY_TOKENS_PER_ITEM = 80

        /** Output room per market item: up to 4 factors with sectors (~170 tokens at most; most use far fewer). */
        const val MACRO_TOKENS_PER_ITEM = 160

        /** The {"items": [...]} wrapper and stray whitespace. */
        const val REPLY_OVERHEAD_TOKENS = 60
    }
}
