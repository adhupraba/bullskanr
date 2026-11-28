package dev.bullskanr.ml.tagger

import dev.bullskanr.ml.engine.GenRequest
import dev.bullskanr.ml.engine.GenResult
import dev.bullskanr.ml.engine.LlmEngine
import kotlinx.coroutines.CancellationException

data class TagOutcome(
    val input: TagInput,
    val parse: TagParse,
    val raw: String,
    val attempts: Int,
    val gen: GenResult?,
    /** Set only when the engine itself failed (no answer at all), as opposed to a bad answer. */
    val error: String? = null,
)

/**
 * Tags one item with the on-device LLM. Retries once on unparseable output. An engine failure comes back as
 * [TagOutcome.error] (with a Failed parse): the model never answered, so callers must not count it against the story.
 */
class ItemTagger(
    private val engine: LlmEngine,
    var constrainedJson: Boolean = true,
    var reusePrefix: Boolean = true,
) {
    suspend fun tag(input: TagInput): TagOutcome {
        var last: GenResult? = null
        var lastParse: TagParse = TagParse.Failed("not run")
        for (attempt in 1..2) {
            val result =
                try {
                    engine.generate(
                        GenRequest(
                            systemPrompt = TagPrompt.system,
                            userPrompt = TagPrompt.user(input),
                            jsonSchema = if (constrainedJson) TagSchema.json else null,
                            maxOutputTokens = 64,
                            temperature = if (attempt == 1) 0.1 else 0.4,
                            reusePrefix = reusePrefix,
                        ),
                    )
                } catch (e: CancellationException) {
                    throw e
                } catch (t: Throwable) {
                    return TagOutcome(input, TagParse.Failed("engine error"), "", attempt, last, t.toString())
                }
            last = result
            lastParse = TagParser.parse(result.text)
            if (lastParse is TagParse.Ok) return TagOutcome(input, lastParse, result.text, attempt, result)
        }
        return TagOutcome(input, lastParse, last?.text.orEmpty(), 2, last)
    }
}
