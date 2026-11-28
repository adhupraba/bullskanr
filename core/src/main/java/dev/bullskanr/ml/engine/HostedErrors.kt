package dev.bullskanr.ml.engine

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.IOException

/** Turns provider HTTP failures into a [HostedException] with a [HostedException.Kind] the callers can act on. */
object HostedErrors {
    private val json = Json { ignoreUnknownKeys = true }

    /** A provider asking to wait this little is a per-minute limit: wait and retry. */
    private const val SHORT_WAIT_MS = 2 * 60_000L

    /** Asking to wait longer than this means the usage allowance is used up for now. */
    private const val LONG_WAIT_MS = 5 * 60_000L

    /** Default maximum response size for hosted LLM/model-list calls (2 MiB). */
    private const val DEFAULT_MAX_BYTES = 2L * 1024 * 1024

    /** Runs a request and returns the body, or throws a classified [HostedException]. */
    internal suspend fun execute(
        client: OkHttpClient,
        req: Request,
        maxBytes: Long = DEFAULT_MAX_BYTES,
    ): String {
        val resp =
            try {
                client.newCall(req).awaitResponse()
            } catch (e: IOException) {
                throw HostedException(HostedException.Kind.NETWORK, "Network error: ${e.message}")
            }
        return resp.use { r ->
            val text =
                try {
                    readTextBounded(r.body, maxBytes)
                } catch (e: IOException) {
                    throw HostedException(HostedException.Kind.NETWORK, "Network error: ${e.message}")
                }
            if (r.isSuccessful) return@use text
            val msg = errorMessage(text) ?: "HTTP ${r.code}"
            val retryAfter = r.header("Retry-After")?.toDoubleOrNull()?.let { (it * 1000).toLong() } ?: retryHintMs(msg)
            val kind = classify(r.code, msg, retryAfter)
            throw HostedException(kind, "HTTP ${r.code}: ${msg.take(300)}", retryAfter)
        }
    }

    fun errorMessage(body: String): String? =
        runCatching {
            val o = json.parseToJsonElement(body)
            when (o) {
                is JsonObject -> {
                    (o["error"] as? JsonObject)?.get("message")?.jsonPrimitive?.contentOrNull
                        ?: (o["error"] as? JsonPrimitive)?.contentOrNull
                        ?: (o["errors"] as? JsonArray)
                            ?.firstOrNull()
                            ?.jsonObject
                            ?.get("message")
                            ?.jsonPrimitive
                            ?.contentOrNull
                        ?: (o["detail"] as? JsonPrimitive)?.contentOrNull
                        ?: (o["message"] as? JsonPrimitive)?.contentOrNull
                }

                is JsonArray -> {
                    o
                        .firstOrNull()
                        ?.jsonObject
                        ?.get("error")
                        ?.jsonObject
                        ?.get("message")
                        ?.jsonPrimitive
                        ?.contentOrNull
                }

                else -> {
                    null
                }
            }
        }.getOrNull() ?: body.takeIf { it.isNotBlank() }?.take(300)

    /**
     * QUOTA means "usage is used up for now" (no credits, daily/monthly cap, or a wait of many minutes):
     * the run stops using the provider. RATE_LIMIT is a short per-minute limit that a retry can get past.
     */
    fun classify(
        code: Int,
        msg: String,
        retryAfterMs: Long? = null,
    ): HostedException.Kind {
        val m = msg.lowercase()
        val wait = retryAfterMs ?: retryHintMs(msg)
        val perMinute = listOf("per minute", "per-min", "per_min", "perminute", "(tpm)", "(rpm)").any { it in m }
        val perDay =
            listOf(
                "per day",
                "per-day",
                "per_day",
                "perday",
                "(tpd)",
                "(rpd)",
                "daily",
                "per month",
                "monthly",
            ).any { it in m }
        val money = listOf("quota", "insufficient", "credit", "billing", "balance").any { it in m }
        val credentialWords = listOf("key", "auth", "token", "permission")
        return when {
            // Status first: a 5xx is the provider's own trouble ("insufficient capacity" is no used-up quota), so it is retried.
            code >= 500 -> HostedException.Kind.SERVER

            code == 413 || (code == 400 && tooLargeWords.any { it in m }) -> HostedException.Kind.TOO_LARGE

            // Groq's json_validate_failed: this sample didn't fit the schema; another one usually does, so it is retried.
            code == 400 && generationFailedWords.any { it in m } -> HostedException.Kind.SERVER

            code == 401 || (code == 403 && credentialWords.any { it in m }) -> HostedException.Kind.AUTH

            code == 402 || perDay -> HostedException.Kind.QUOTA

            code == 429 && (perMinute || (wait != null && wait <= SHORT_WAIT_MS)) -> HostedException.Kind.RATE_LIMIT

            money -> HostedException.Kind.QUOTA

            code == 429 -> if (wait != null && wait > LONG_WAIT_MS) HostedException.Kind.QUOTA else HostedException.Kind.RATE_LIMIT

            code == 403 -> HostedException.Kind.AUTH

            code in 400..499 -> HostedException.Kind.BAD_REQUEST

            else -> HostedException.Kind.SERVER
        }
    }

    /** A request bigger than the model's context or its per-minute token allowance (Groq's 413 "Request too large … TPM"). */
    private val tooLargeWords =
        listOf(
            "context length",
            "context_length",
            "maximum context",
            "context window",
            "too many tokens",
            "prompt is too long",
            "input is too long",
            "request too large",
            "reduce the length",
            "reduce your message size",
        )

    /** The model's sampled output failed the provider's own JSON check: nothing about the request is wrong. */
    private val generationFailedWords = listOf("json_validate_failed", "failed to generate json", "failed_generation")

    private val retryHint = Regex("""(?i)(?:try again|retry) (?:in|after) ((?:[\d.]+\s*(?:ms|h|m|s)\s*)+)""")
    private val retryPart = Regex("""([\d.]+)\s*(ms|h|m|s)""")

    /** "Please try again in 1m26.4s" / "retry in 33.6s" / "try again in 20ms" → milliseconds. */
    fun retryHintMs(msg: String): Long? {
        val hint = retryHint.find(msg)?.groupValues?.get(1) ?: return null
        var total = 0.0
        for (p in retryPart.findAll(hint)) {
            val n = p.groupValues[1].toDoubleOrNull() ?: return null
            total += n *
                when (p.groupValues[2].lowercase()) {
                    "ms" -> 1.0
                    "s" -> 1_000.0
                    "m" -> 60_000.0
                    else -> 3_600_000.0
                }
        }
        return total.toLong().takeIf { it > 0 }
    }

    fun mentionsJsonFormat(msg: String?): Boolean {
        val m = msg?.lowercase() ?: return false
        return "response_format" in m || "json_schema" in m || "json schema" in m || "structured output" in m ||
            "json_object" in m || "response_schema" in m || "additionalproperties" in m
    }
}
