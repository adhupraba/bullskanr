package dev.bullskanr.ml.engine

import kotlinx.serialization.json.JsonElement
import java.io.IOException

/** User-supplied connection to any OpenAI-compatible chat-completions API. */
data class HostedConfig(
    /** e.g. https://api.groq.com/openai/v1 (no trailing /chat/completions). */
    val baseUrl: String,
    val apiKey: String,
    val model: String,
    /** Provider label for the UI, e.g. "Cloudflare Workers AI". */
    val label: String,
    /** Extra top-level request fields from the provider preset. */
    val extraParams: Map<String, JsonElement> = emptyMap(),
    /** Wire value of the chosen reasoning effort ("low", "none", …); null = provider default (nothing sent). */
    val reasoningEffort: String? = null,
    val reasoningStyle: ReasoningStyle = ReasoningStyle.EFFORT,
    /** Extra output tokens allowed for hidden reasoning (reasoning models like gpt-oss). */
    val reasoningHeadroom: Int = 1024,
    val batchSize: Int = 15,
    val parallelism: Int = 3,
)

/** A provider failure, classified so callers know whether to retry, send less, or stop using the provider for this run. */
class HostedException(
    val kind: Kind,
    message: String,
    val retryAfterMs: Long? = null,
) : IOException(message) {
    enum class Kind {
        AUTH,
        QUOTA,
        RATE_LIMIT,
        BAD_REQUEST,
        SERVER,
        NETWORK,

        /** Too big for the model's context or its per-minute token allowance: send fewer stories per request. */
        TOO_LARGE,

        /** The provider withheld the answer (content filter); sending the same text again won't help. */
        BLOCKED,
    }
}
