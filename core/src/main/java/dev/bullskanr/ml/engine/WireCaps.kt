package dev.bullskanr.ml.engine

/** How strictly the provider can be asked for JSON; detected once and remembered. */
enum class JsonMode { SCHEMA, OBJECT, PROMPT }

/**
 * What a provider+model accepts on the wire. Starts from the preset's documented defaults and is corrected
 * from 400 errors that name the offending parameter, so one model's quirk never needs a code change.
 */
data class WireCaps(
    val jsonMode: JsonMode = JsonMode.SCHEMA,
    val tokenParam: TokenParam = TokenParam.MAX_TOKENS,
    /** False once the model rejected temperature 0 (OpenAI reasoning models only allow the default). */
    val temperature: Boolean = true,
    /** False once the model rejected the chosen reasoning effort; the provider default is used instead. */
    val reasoning: Boolean = true,
) {
    fun encode() = listOf(jsonMode.name, tokenParam.name, temperature, reasoning).joinToString("|")

    companion object {
        fun decode(s: String?): WireCaps? =
            runCatching {
                val p = s!!.split('|')
                WireCaps(JsonMode.valueOf(p[0]), TokenParam.valueOf(p[1]), p[2].toBooleanStrict(), p[3].toBooleanStrict())
            }.getOrNull()

        private val rejectWords =
            listOf(
                "unsupported",
                "not supported",
                "unrecognized",
                "unknown",
                "extra inputs",
                "extra_forbidden",
                "not permitted",
                "not allowed",
                "does not support",
                "deprecated",
            )

        /**
         * The caps to retry with after a 400 carrying [message], or null when the error isn't about anything we can change
         * (then it is reported to the user rather than hidden).
         */
        fun adapt(
            caps: WireCaps,
            message: String?,
            reasoningSent: Boolean,
        ): WireCaps? {
            val m = message?.lowercase() ?: return null
            val mentionsMax = "max_tokens" in m
            val mentionsMaxCompletion = "max_completion_tokens" in m
            val rejected = rejectWords.any { it in m }
            return when {
                // e.g. OpenAI: "Unsupported parameter: 'max_tokens' is not supported with this model. Use 'max_completion_tokens' instead."
                caps.tokenParam == TokenParam.MAX_TOKENS && mentionsMax && (mentionsMaxCompletion || rejected) -> {
                    caps.copy(tokenParam = TokenParam.MAX_COMPLETION_TOKENS)
                }

                // e.g. Mistral: extra_forbidden on max_completion_tokens.
                caps.tokenParam == TokenParam.MAX_COMPLETION_TOKENS && mentionsMaxCompletion && (mentionsMax || rejected) -> {
                    caps.copy(tokenParam = TokenParam.MAX_TOKENS)
                }

                // e.g. "Unsupported value: 'temperature' does not support 0 with this model."
                caps.temperature && "temperature" in m -> {
                    caps.copy(temperature = false)
                }

                // e.g. "Unrecognized request argument supplied: reasoning_effort", or a level the model lacks.
                reasoningSent && caps.reasoning && ("reasoning" in m || "effort" in m) -> {
                    caps.copy(reasoning = false)
                }

                caps.jsonMode != JsonMode.PROMPT && HostedErrors.mentionsJsonFormat(m) -> {
                    caps.copy(jsonMode = if (caps.jsonMode == JsonMode.SCHEMA) JsonMode.OBJECT else JsonMode.PROMPT)
                }

                else -> {
                    null
                }
            }
        }
    }
}
