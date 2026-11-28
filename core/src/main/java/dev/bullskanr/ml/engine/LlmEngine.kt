package dev.bullskanr.ml.engine

/**
 * LLM abstraction used for tagging news. Implementations: on-device LiteRtLmEngine in the app,
 * and [OpenAiCompatEngine] for any user-chosen OpenAI-compatible hosted model.
 */
interface LlmEngine : AutoCloseable {
    val description: String

    /** Seconds the engine took to initialize (load weights, compile GPU kernels). */
    val initSeconds: Double

    /** Stories per request the engine handles well (small on-device models: 1; hosted models: ~15). */
    val batchSize: Int get() = 1

    /** Concurrent requests the engine tolerates. */
    val parallelism: Int get() = 1

    /** True when requests leave the phone (UI wording, fallback rules). */
    val hosted: Boolean get() = false

    suspend fun generate(request: GenRequest): GenResult
}

data class GenRequest(
    val systemPrompt: String,
    val userPrompt: String,
    /** JSON schema string. When non-null, decoding is constrained to valid JSON for it. */
    val jsonSchema: String? = null,
    val maxOutputTokens: Int = 256,
    val temperature: Double = 0.1,
    /**
     * Reuse a pre-filled conversation containing the system prompt (cloned per request)
     * instead of prefilling the system prompt every call.
     */
    val reusePrefix: Boolean = true,
    /** Optional epoch-millis deadline after which retries and calls abort rather than exceed the run budget. */
    val deadlineMs: Long? = null,
)

data class GenResult(
    val text: String,
    val wallMillis: Long,
    val timeToFirstTokenSec: Double?,
    val prefillTokens: Int?,
    val decodeTokens: Int?,
    val prefillTokensPerSec: Double?,
    val decodeTokensPerSec: Double?,
    /** Why the model stopped, as the provider said it ("stop", "length", …); null when the engine doesn't say. */
    val finishReason: String? = null,
) {
    /** True when the output limit cut the answer off: whatever is missing from it was never answered, not answered badly. */
    val cutOff: Boolean get() = finishReason == FINISH_LENGTH

    companion object {
        /** The finish reason OpenAI-compatible APIs give when the output limit was reached. */
        const val FINISH_LENGTH = "length"
    }
}

enum class BackendChoice { GPU, CPU }
