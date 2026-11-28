package dev.bullskanr.ml.engine

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import java.util.concurrent.TimeUnit

/**
 * Hosted engine. Only the prompt text (public news + company name) is sent; nothing about the user's portfolio.
 * Adapts to the provider: JSON strictness (schema → object → prompt), the output-limit field name, temperature
 * and reasoning effort are corrected one at a time from errors that name them; anything else is reported.
 */
class OpenAiCompatEngine(
    private val config: HostedConfig,
    caps: WireCaps = WireCaps(),
    private val client: OkHttpClient = defaultClient,
    /** Called when the engine learns something about the provider, so callers can persist it. */
    private val onCapsChanged: (WireCaps) -> Unit = {},
) : LlmEngine {
    @Volatile var caps: WireCaps = caps
        private set
    private val lock = Any()

    val jsonMode: JsonMode get() = caps.jsonMode

    /** False once the provider rejected the chosen reasoning effort (its default is used instead). */
    val reasoningAccepted: Boolean get() = caps.reasoning

    override val description = "${config.label} · ${config.model}"
    override val initSeconds = 0.0
    override val batchSize = config.batchSize
    override val parallelism = config.parallelism
    override val hosted = true

    override suspend fun generate(request: GenRequest): GenResult =
        withContext(Dispatchers.IO) {
            var attempt = 0
            val seen = mutableSetOf(caps)
            // Reasoning models spend hidden tokens before answering, so they get extra output room.
            var budget = request.maxOutputTokens + config.reasoningHeadroom
            var grewBudget = false
            // Set while retrying once without the reasoning effort after a 400 that named nothing we could fix.
            var probe: Pair<WireCaps, HostedException>? = null
            // Set once that retry worked, while the original request goes out once more (see [Confirm]).
            var confirm: Confirm? = null
            while (true) {
                checkBudget(request.deadlineMs)
                attempt++
                val used = probe?.first ?: caps
                val t0 = System.nanoTime()
                val body =
                    ChatCompletions.requestBody(
                        request,
                        used,
                        config.model,
                        budget,
                        config.reasoningEffort,
                        config.reasoningStyle,
                        config.extraParams,
                    )
                val parsed =
                    try {
                        answerOf(ChatCompletions.parseResponse(post(body, request.deadlineMs)))
                    } catch (e: HostedException) {
                        // Failed without the effort too: the effort wasn't the cause, so report the original error and keep it on.
                        probe?.let { throw it.second }
                        val check = confirm
                        if (check != null) {
                            // The same failure again with the effort: now it is proven, so remember to leave it out.
                            if (e.kind == check.original.kind && e.message == check.original.message) learnNoReasoning(check.without)
                            return@withContext check.answer
                        }
                        val next =
                            if (e.kind ==
                                HostedException.Kind.BAD_REQUEST
                            ) {
                                WireCaps.adapt(used, e.message, config.reasoningEffort != null)
                            } else {
                                null
                            }
                        if (next != null) {
                            // Another parallel request may already have learned the same thing; retry with whatever is current.
                            val now =
                                synchronized(lock) {
                                    if (caps == used) {
                                        caps = next
                                        onCapsChanged(next)
                                    }
                                    caps
                                }
                            if (seen.add(now)) continue
                            throw e
                        }
                        // Some providers reject an effort without naming it (Cloudflare: "Bad input: oneOf … not met").
                        // Try once without it; only a success there, and the same failure again with it, proves the effort was the problem.
                        if (e.kind == HostedException.Kind.BAD_REQUEST && config.reasoningEffort != null && used.reasoning) {
                            probe = used.copy(reasoning = false) to e
                            continue
                        }
                        when {
                            // Wait at least as long as the provider asks (it's a per-minute limit), and back off between attempts.
                            e.kind == HostedException.Kind.RATE_LIMIT && attempt <= 4 -> {
                                delayWithinBudget(
                                    maxOf(e.retryAfterMs ?: 0, 2_000L * attempt).coerceAtMost(MAX_RATE_LIMIT_WAIT_MS),
                                    request.deadlineMs,
                                )
                            }

                            (e.kind == HostedException.Kind.SERVER || e.kind == HostedException.Kind.NETWORK) && attempt <= 3 -> {
                                delayWithinBudget(1_500L * attempt, request.deadlineMs)
                            }

                            else -> {
                                throw e
                            }
                        }
                        continue
                    }
                val ms = (System.nanoTime() - t0) / 1_000_000
                if (parsed.content.isBlank()) {
                    // Only a cut-off reply gets here blank: hidden reasoning used the whole budget. One retry with twice the room.
                    if (!grewBudget) {
                        grewBudget = true
                        budget = (budget * 2).coerceAtMost(MAX_BUDGET)
                        continue
                    }
                    throw HostedException(
                        HostedException.Kind.BAD_REQUEST,
                        "Model ran out of output tokens before answering (try a lower reasoning effort)",
                    )
                }
                val result =
                    GenResult(
                        text = parsed.content,
                        wallMillis = ms,
                        timeToFirstTokenSec = null,
                        prefillTokens = parsed.promptTokens,
                        decodeTokens = parsed.completionTokens,
                        prefillTokensPerSec = null,
                        decodeTokensPerSec = parsed.completionTokens?.let { if (ms > 0) it * 1000.0 / ms else null },
                        finishReason = parsed.finishReason,
                    )
                val probed = probe
                if (probed != null) {
                    probe = null
                    confirm = Confirm(probed.first, probed.second, result)
                    continue
                }
                return@withContext result
            }
            @Suppress("UNREACHABLE_CODE")
            error("unreachable")
        }

    /**
     * After the request worked without the reasoning effort, the original request (with it) is sent once more. Only the
     * same failure again saves the lesson [without]; a success means the first failure was random (Groq's occasional
     * 400s), and the user's effort stays on. Either way the caller gets an answer: [answer] if the original fails again.
     */
    private data class Confirm(
        val without: WireCaps,
        val original: HostedException,
        val answer: GenResult,
    )

    private fun learnNoReasoning(without: WireCaps) {
        synchronized(lock) {
            if (caps == without.copy(reasoning = true)) {
                caps = without
                onCapsChanged(without)
            }
        }
    }

    /**
     * A blank answer is a failure, retried or reported rather than read as "no items", except a cut-off one, which the
     * caller gives more room. A content filter is not retried: the same text would be withheld again.
     */
    private fun answerOf(p: ChatCompletions.Parsed): ChatCompletions.Parsed {
        if (p.content.isNotBlank() || p.finishReason == GenResult.FINISH_LENGTH) return p
        throw if (p.finishReason == FINISH_CONTENT_FILTER) {
            HostedException(HostedException.Kind.BLOCKED, "The provider withheld the answer (content filter)")
        } else {
            HostedException(
                HostedException.Kind.SERVER,
                "The provider returned an empty answer (finish_reason: ${p.finishReason ?: "none"})",
            )
        }
    }

    private fun checkBudget(deadlineMs: Long?): Long? {
        if (deadlineMs == null) return null
        val remaining = deadlineMs - System.currentTimeMillis()
        if (remaining <= 0) {
            throw HostedException(HostedException.Kind.RATE_LIMIT, BUDGET_REACHED_MESSAGE)
        }
        return remaining
    }

    private suspend fun delayWithinBudget(
        waitMs: Long,
        deadlineMs: Long?,
    ) {
        if (deadlineMs == null) {
            delay(waitMs)
            return
        }
        val remaining = checkBudget(deadlineMs)!!
        if (waitMs >= remaining) {
            throw HostedException(HostedException.Kind.RATE_LIMIT, BUDGET_REACHED_MESSAGE)
        }
        delay(waitMs.coerceAtMost(remaining))
    }

    private fun clientForCall(deadlineMs: Long?): OkHttpClient {
        val remaining = checkBudget(deadlineMs) ?: return client
        val configured = client.callTimeoutMillis
        if (configured != 0 && remaining >= configured) return client
        return client
            .newBuilder()
            .callTimeout(remaining.coerceAtLeast(MIN_CALL_TIMEOUT_MS), TimeUnit.MILLISECONDS)
            .build()
    }

    private suspend fun post(
        body: String,
        deadlineMs: Long?,
    ): String {
        val req =
            Request
                .Builder()
                .url(config.baseUrl.trimEnd('/') + "/chat/completions")
                .header("Authorization", "Bearer ${config.apiKey}")
                .header("Content-Type", "application/json")
                .post(body.toRequestBody(JSON))
                .build()
        return HostedErrors.execute(clientForCall(deadlineMs), req)
    }

    override fun close() {}

    companion object {
        private val JSON = "application/json".toMediaType()
        private const val MAX_BUDGET = 32_768
        private const val MAX_RATE_LIMIT_WAIT_MS = 65_000L
        private const val MIN_CALL_TIMEOUT_MS = 1_000L
        private const val FINISH_CONTENT_FILTER = "content_filter"
        internal const val BUDGET_REACHED_MESSAGE = "Tagging time budget reached"

        val defaultClient: OkHttpClient =
            OkHttpClient
                .Builder()
                .connectTimeout(20, TimeUnit.SECONDS)
                .readTimeout(120, TimeUnit.SECONDS)
                .callTimeout(180, TimeUnit.SECONDS)
                .build()
    }
}
