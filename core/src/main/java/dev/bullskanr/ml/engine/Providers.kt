package dev.bullskanr.ml.engine

import kotlinx.serialization.json.JsonElement

/** Name of the output-limit field. OpenAI deprecated `max_tokens` (reasoning models reject it); most others only know `max_tokens`. */
enum class TokenParam(
    val wire: String,
) {
    MAX_TOKENS("max_tokens"),
    MAX_COMPLETION_TOKENS("max_completion_tokens"),
}

/** How the reasoning level is sent: top-level `reasoning_effort` (OpenAI style) or OpenRouter's `reasoning: {effort}`. */
enum class ReasoningStyle { EFFORT, OPENROUTER }

/**
 * Where the provider lists its models: OpenAI-style `GET {base}/models`, OpenRouter's text-model filter,
 * or Cloudflare's model search (Workers AI has no `GET /ai/v1/models`).
 */
enum class ModelListStyle { OPENAI, OPENROUTER, CLOUDFLARE }

/** Ready-made settings for OpenAI-compatible providers. The user brings their own key; nothing is hard-wired. */
data class ProviderPreset(
    val id: String,
    val name: String,
    /** Base URL; "{account}" is replaced with the user's account id where needed. */
    val baseUrl: String,
    val defaultModel: String,
    val needsAccountId: Boolean = false,
    val extraParams: Map<String, JsonElement> = emptyMap(),
    /** Documented output-limit field; corrected automatically if a model rejects it. */
    val tokenParam: TokenParam = TokenParam.MAX_TOKENS,
    val reasoningStyle: ReasoningStyle = ReasoningStyle.EFFORT,
    val modelList: ModelListStyle = ModelListStyle.OPENAI,
    val note: String,
) {
    fun resolveBaseUrl(account: String) = baseUrl.replace("{account}", account.trim())
}

/**
 * Reasoning effort the user can pick; NOT_SET sends nothing, so the provider's default applies.
 * Not every model accepts every level: a rejected level falls back to the provider default.
 */
enum class ReasoningEffort(
    val wire: String?,
    val label: String,
    val headroom: Int,
) {
    NOT_SET(null, "Not set (provider default)", 1536),
    NONE("none", "None (no thinking, fastest)", 256),
    MINIMAL("minimal", "Minimal", 512),
    LOW("low", "Low", 768),
    MEDIUM("medium", "Medium", 2048),
    HIGH("high", "High", 4096),
    XHIGH("xhigh", "Extra high (xhigh)", 8192),
    MAX("max", "Max", 16384),
    ;

    companion object {
        fun from(s: String?) = entries.firstOrNull { it.name == s } ?: NOT_SET
    }
}

/**
 * Presets checked against each provider's docs (2026-11-27):
 * - OpenAI: `max_completion_tokens` (max_tokens deprecated, rejected by reasoning models); `reasoning_effort` none…max.
 * - Groq: `max_completion_tokens` (max_tokens deprecated); `reasoning_effort` (gpt-oss: low/medium/high).
 * - Gemini: `reasoning_effort` minimal…xhigh ("none" only on 2.5); `GET /models` ids come as "models/…".
 * - OpenRouter: `max_tokens`; unified `reasoning: {effort}`; `GET /models?output_modalities=text`.
 * - Mistral: `max_tokens` only; `reasoning_effort` on reasoning models (content then arrives as thinking/text chunks).
 * - Cloudflare Workers AI: `max_tokens` (default 256!); models via `GET /accounts/{id}/ai/models/search`.
 */
object Providers {
    val all =
        listOf(
            ProviderPreset(
                id = "cloudflare",
                name = "Cloudflare Workers AI",
                baseUrl = "https://api.cloudflare.com/client/v4/accounts/{account}/ai/v1",
                defaultModel = "@cf/openai/gpt-oss-120b",
                needsAccountId = true,
                modelList = ModelListStyle.CLOUDFLARE,
                note =
                    "Free plan: 10,000 neurons a day (roughly 600–1,000 stories with gpt-oss-120b, fewer at higher reasoning), " +
                        "reset 05:30 IST. Create an API token with Workers AI permission.",
            ),
            ProviderPreset(
                id = "groq",
                name = "Groq",
                baseUrl = "https://api.groq.com/openai/v1",
                defaultModel = "openai/gpt-oss-120b",
                tokenParam = TokenParam.MAX_COMPLETION_TOKENS,
                note = "Free tier without a card; very fast. Daily request and token limits apply.",
            ),
            ProviderPreset(
                id = "gemini",
                name = "Google Gemini",
                baseUrl = "https://generativelanguage.googleapis.com/v1beta/openai",
                defaultModel = "",
                note = "Free tier without billing. Google may use free-tier prompts to improve its products.",
            ),
            ProviderPreset(
                id = "openrouter",
                name = "OpenRouter",
                baseUrl = "https://openrouter.ai/api/v1",
                defaultModel = "",
                reasoningStyle = ReasoningStyle.OPENROUTER,
                modelList = ModelListStyle.OPENROUTER,
                note = "Free models end in \":free\" and have low daily request limits without credits.",
            ),
            ProviderPreset(
                id = "mistral",
                name = "Mistral",
                baseUrl = "https://api.mistral.ai/v1",
                defaultModel = "mistral-small-latest",
                note = "Free Experiment plan needs a verified phone number.",
            ),
            ProviderPreset(
                id = "openai",
                name = "OpenAI",
                baseUrl = "https://api.openai.com/v1",
                defaultModel = "",
                tokenParam = TokenParam.MAX_COMPLETION_TOKENS,
                note = "Paid API.",
            ),
            ProviderPreset(
                id = "custom",
                name = "Custom (any OpenAI-compatible URL)",
                baseUrl = "",
                defaultModel = "",
                note = "Any server with /v1/chat/completions, e.g. vLLM or Ollama on your own computer (HTTPS).",
            ),
        )

    fun byId(id: String?) = all.firstOrNull { it.id == id } ?: all.first()
}
