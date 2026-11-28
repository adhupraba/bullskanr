package dev.bullskanr.ml.engine

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put

/** The OpenAI-compatible chat-completions wire format: request bodies (per [WireCaps]) and reply parsing. */
object ChatCompletions {
    private val json = Json { ignoreUnknownKeys = true }
    private val thinkTags = Regex("(?s)<think>.*?</think>")

    /** The parts of a reply the engine uses. */
    data class Parsed(
        val content: String,
        val promptTokens: Int?,
        val completionTokens: Int?,
        val finishReason: String?,
    )

    fun requestBody(
        request: GenRequest,
        caps: WireCaps,
        model: String? = null,
        maxTokens: Int = request.maxOutputTokens,
        reasoningEffort: String? = null,
        reasoningStyle: ReasoningStyle = ReasoningStyle.EFFORT,
        extras: Map<String, JsonElement> = emptyMap(),
    ): String =
        buildJsonObject {
            val mode = caps.jsonMode
            model?.let { put("model", it) }
            put(
                "messages",
                buildJsonArray {
                    add(
                        buildJsonObject {
                            put("role", "system")
                            put(
                                "content",
                                request.systemPrompt +
                                    if (mode == JsonMode.PROMPT &&
                                        request.jsonSchema != null
                                    ) {
                                        "\nReply with JSON only, matching this schema: ${request.jsonSchema}"
                                    } else {
                                        ""
                                    },
                            )
                        },
                    )
                    add(
                        buildJsonObject {
                            put("role", "user")
                            put("content", request.userPrompt)
                        },
                    )
                },
            )
            if (caps.temperature) put("temperature", 0.0)
            put(caps.tokenParam.wire, maxTokens)
            if (request.jsonSchema != null) {
                when (mode) {
                    JsonMode.SCHEMA -> {
                        put(
                            "response_format",
                            buildJsonObject {
                                put("type", "json_schema")
                                put(
                                    "json_schema",
                                    buildJsonObject {
                                        put("name", "result")
                                        put("strict", true)
                                        put("schema", strictSchema(json.parseToJsonElement(request.jsonSchema)))
                                    },
                                )
                            },
                        )
                    }

                    JsonMode.OBJECT -> {
                        put("response_format", buildJsonObject { put("type", "json_object") })
                    }

                    JsonMode.PROMPT -> {}
                }
            }
            if (reasoningEffort != null && caps.reasoning) {
                when (reasoningStyle) {
                    ReasoningStyle.EFFORT -> put("reasoning_effort", reasoningEffort)
                    ReasoningStyle.OPENROUTER -> put("reasoning", buildJsonObject { put("effort", reasoningEffort) })
                }
            }
            extras.forEach { (k, v) -> put(k, v) }
        }.toString()

    /**
     * Strict structured outputs (OpenAI, Groq) need every property listed in `required` and
     * `additionalProperties: false` on every object. Optional fields become required; parsers accept empty values.
     */
    fun strictSchema(schema: JsonElement): JsonElement =
        when (schema) {
            is JsonObject -> {
                val props = schema["properties"] as? JsonObject
                val out =
                    schema
                        .mapValues { (k, v) ->
                            when (k) {
                                "properties" -> JsonObject((v as JsonObject).mapValues { strictSchema(it.value) })
                                "items", "anyOf", "oneOf", "allOf", "\$defs", "definitions" -> strictSchema(v)
                                else -> v
                            }
                        }.toMutableMap()
                if (props != null) {
                    val required = (schema["required"] as? JsonArray)?.mapNotNull { it.jsonPrimitive.contentOrNull }.orEmpty()
                    out["required"] = JsonArray((required + props.keys.filter { it !in required }).map(::JsonPrimitive))
                    out["additionalProperties"] = JsonPrimitive(false)
                }
                JsonObject(out)
            }

            is JsonArray -> {
                JsonArray(schema.map(::strictSchema))
            }

            else -> {
                schema
            }
        }

    /**
     * Reads a 200 reply. Anything that isn't a usable reply (not JSON, an error object, no choices) becomes a classified
     * [HostedException], so the engine retries or reports it instead of taking it for a blank answer.
     */
    fun parseResponse(raw: String): Parsed =
        try {
            parseReply(raw)
        } catch (e: HostedException) {
            throw e
        } catch (e: IllegalArgumentException) {
            // kotlinx.serialization's parse and shape errors (an HTML page, a list where an object belongs) are all IAEs.
            throw HostedException(HostedException.Kind.SERVER, "Unreadable reply from the provider: ${raw.take(MAX_SNIPPET_CHARS)}")
        }

    private fun parseReply(raw: String): Parsed {
        val o =
            json.parseToJsonElement(raw) as? JsonObject
                ?: throw HostedException(HostedException.Kind.SERVER, "Unreadable reply from the provider: ${raw.take(MAX_SNIPPET_CHARS)}")
        val choice = (o["choices"] as? JsonArray)?.firstOrNull() as? JsonObject
        // OpenRouter reports upstream failures as a 200 carrying an "error" object, at the top level or in the choice.
        (choice?.get("error") ?: o["error"])?.takeIf { it !is JsonNull }?.let { throw providerError(it) }
        if (choice == null) throw HostedException(HostedException.Kind.SERVER, "The provider's reply had no answer (no choices)")
        val msg = choice["message"] as? JsonObject
        val content =
            when (val c = msg?.get("content")) {
                null, is JsonNull -> {
                    ""
                }

                is JsonPrimitive -> {
                    c.contentOrNull.orEmpty()
                }

                // Content parts; Mistral reasoning models send a "thinking" chunk before the "text" answer.
                is JsonArray -> {
                    c.joinToString("") { part ->
                        val p = part as? JsonObject
                        if (p?.get("type")?.jsonPrimitive?.contentOrNull ==
                            "thinking"
                        ) {
                            ""
                        } else {
                            p
                                ?.get("text")
                                ?.jsonPrimitive
                                ?.contentOrNull
                                .orEmpty()
                        }
                    }
                }

                else -> {
                    c.toString()
                }
            }
        val usage = o["usage"] as? JsonObject
        return Parsed(
            // Groq's "raw" reasoning format and self-hosted reasoning models put thinking inline in <think> tags.
            content = content.replace(thinkTags, "").trim(),
            promptTokens = (usage?.get("prompt_tokens") as? JsonPrimitive)?.intOrNull,
            completionTokens = (usage?.get("completion_tokens") as? JsonPrimitive)?.intOrNull,
            finishReason = (choice["finish_reason"] as? JsonPrimitive)?.contentOrNull,
        )
    }

    /** An error object found in a 200 reply, classified by its own code when it has one. */
    private fun providerError(err: JsonElement): HostedException {
        val obj = err as? JsonObject
        val message = (obj?.get("message") as? JsonPrimitive)?.contentOrNull ?: (err as? JsonPrimitive)?.contentOrNull ?: "unknown error"
        val code = (obj?.get("code") as? JsonPrimitive)?.intOrNull
        val kind = if (code != null) HostedErrors.classify(code, message) else HostedException.Kind.SERVER
        return HostedException(kind, "Provider error: ${message.take(MAX_SNIPPET_CHARS)}")
    }

    private const val MAX_SNIPPET_CHARS = 300
}
