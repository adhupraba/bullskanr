package dev.bullskanr.ml.engine

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonObject
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import okio.Buffer

/** Fake HTTP: answers each POST with the next canned (code, body) and records the request bodies. */
internal class FakeHttp(
    vararg replies: Pair<Int, String>,
) {
    val queue = ArrayDeque(replies.toList())
    val sent = mutableListOf<JsonObject>()
    val urls = mutableListOf<String>()
    val client: OkHttpClient =
        OkHttpClient
            .Builder()
            .addInterceptor { chain ->
                val r = chain.request()
                urls += r.url.toString()
                r.body?.let { b ->
                    val buf = Buffer()
                    b.writeTo(buf)
                    sent += Json.parseToJsonElement(buf.readUtf8()).jsonObject
                }
                val (code, text) = queue.removeFirst()
                Response
                    .Builder()
                    .request(r)
                    .protocol(Protocol.HTTP_1_1)
                    .code(code)
                    .message("x")
                    .body(text.toResponseBody("application/json".toMediaType()))
                    .build()
            }.build()
}

/** An OpenAI-style error body carrying [msg]. */
internal fun errorBody(msg: String) = """{"error":{"message":${Json.encodeToString(JsonPrimitive(msg))}}}"""

/** A chat-completions reply whose answer is [content], stopped for [finish]. */
internal fun replyBody(
    content: String,
    finish: String = "stop",
) = """{"choices":[{"message":{"content":${Json.encodeToString(
    JsonPrimitive(content),
)}},"finish_reason":"$finish"}],"usage":{"prompt_tokens":10,"completion_tokens":5}}"""
