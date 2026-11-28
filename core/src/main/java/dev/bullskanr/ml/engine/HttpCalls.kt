package dev.bullskanr.ml.engine

import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.suspendCancellableCoroutine
import okhttp3.Call
import okhttp3.Callback
import okhttp3.Response
import okhttp3.ResponseBody
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.nio.charset.Charset
import kotlin.coroutines.coroutineContext
import kotlin.coroutines.resumeWithException

private const val STREAM_CHUNK_BYTES = 8192
private const val UTF8_BOM_BYTES = 3
private const val UTF16_BOM_BYTES = 2
private const val UTF32_BOM_BYTES = 4

/**
 * Awaits an OkHttp [Call] via [Call.enqueue], cancelling the call when the coroutine is
 * cancelled and closing any concurrently arriving [Response] if cancellation races completion.
 */
suspend fun Call.awaitResponse(): Response =
    suspendCancellableCoroutine { cont ->
        cont.invokeOnCancellation { cancel() }
        enqueue(
            object : Callback {
                override fun onResponse(
                    call: Call,
                    response: Response,
                ) {
                    cont.resume(response) { _, value, _ ->
                        runCatching { value.close() }
                    }
                }

                override fun onFailure(
                    call: Call,
                    e: IOException,
                ) {
                    if (!cont.isCancelled) {
                        cont.resumeWithException(e)
                    }
                }
            },
        )
    }

/**
 * Reads [body] into a [ByteArray] in chunks, aborting with [IOException] if the payload exceeds
 * [maxBytes] or on coroutine cancellation. Prevents unbounded responses from exhausting heap.
 */
suspend fun readBytesBounded(
    body: ResponseBody,
    maxBytes: Long,
): ByteArray {
    require(maxBytes >= 0) { "maxBytes must be non-negative: $maxBytes" }
    body.use { responseBody ->
        val declared = responseBody.contentLength()
        if (declared > maxBytes) {
            throw IOException("Response exceeded $maxBytes bytes")
        }
        val out = ByteArrayOutputStream()
        val buf = ByteArray(STREAM_CHUNK_BYTES)
        responseBody.source().use { source ->
            var total = 0L
            while (true) {
                coroutineContext.ensureActive()
                val n = source.read(buf, 0, buf.size)
                if (n < 0) break
                total += n
                if (total > maxBytes) {
                    throw IOException("Response exceeded $maxBytes bytes")
                }
                out.write(buf, 0, n)
            }
        }
        return out.toByteArray()
    }
}

/**
 * Reads [body] as text up to [maxBytes], honoring any UTF BOM or content-type charset and falling
 * back to UTF-8. Throws [IOException] if the response exceeds [maxBytes].
 */
suspend fun readTextBounded(
    body: ResponseBody,
    maxBytes: Long,
): String {
    val charset = body.contentType()?.charset(Charsets.UTF_8) ?: Charsets.UTF_8
    val bytes = readBytesBounded(body, maxBytes)
    return decodeTextWithBom(bytes, charset)
}

private fun decodeTextWithBom(
    bytes: ByteArray,
    fallback: Charset,
): String =
    when {
        bytes.size >= UTF8_BOM_BYTES &&
            bytes[0] == 0xEF.toByte() &&
            bytes[1] == 0xBB.toByte() &&
            bytes[2] == 0xBF.toByte() -> {
            String(bytes, UTF8_BOM_BYTES, bytes.size - UTF8_BOM_BYTES, Charsets.UTF_8)
        }

        bytes.size >= UTF32_BOM_BYTES &&
            bytes[0] == 0x00.toByte() &&
            bytes[1] == 0x00.toByte() &&
            bytes[2] == 0xFE.toByte() &&
            bytes[3] == 0xFF.toByte() -> {
            String(bytes, UTF32_BOM_BYTES, bytes.size - UTF32_BOM_BYTES, Charset.forName("UTF-32BE"))
        }

        bytes.size >= UTF32_BOM_BYTES &&
            bytes[0] == 0xFF.toByte() &&
            bytes[1] == 0xFE.toByte() &&
            bytes[2] == 0x00.toByte() &&
            bytes[3] == 0x00.toByte() -> {
            String(bytes, UTF32_BOM_BYTES, bytes.size - UTF32_BOM_BYTES, Charset.forName("UTF-32LE"))
        }

        bytes.size >= UTF16_BOM_BYTES &&
            bytes[0] == 0xFE.toByte() &&
            bytes[1] == 0xFF.toByte() -> {
            String(bytes, UTF16_BOM_BYTES, bytes.size - UTF16_BOM_BYTES, Charsets.UTF_16BE)
        }

        bytes.size >= UTF16_BOM_BYTES &&
            bytes[0] == 0xFF.toByte() &&
            bytes[1] == 0xFE.toByte() -> {
            String(bytes, UTF16_BOM_BYTES, bytes.size - UTF16_BOM_BYTES, Charsets.UTF_16LE)
        }

        else -> {
            String(bytes, fallback)
        }
    }
