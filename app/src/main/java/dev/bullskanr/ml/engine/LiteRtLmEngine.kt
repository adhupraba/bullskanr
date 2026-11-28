package dev.bullskanr.ml.engine

import android.util.Log
import com.google.ai.edge.litertlm.Backend
import com.google.ai.edge.litertlm.Content
import com.google.ai.edge.litertlm.Contents
import com.google.ai.edge.litertlm.Conversation
import com.google.ai.edge.litertlm.ConversationConfig
import com.google.ai.edge.litertlm.Engine
import com.google.ai.edge.litertlm.EngineConfig
import com.google.ai.edge.litertlm.ExperimentalApi
import com.google.ai.edge.litertlm.ExperimentalFlags
import com.google.ai.edge.litertlm.Message
import com.google.ai.edge.litertlm.ResponseFormat
import com.google.ai.edge.litertlm.SamplerConfig
import com.google.ai.edge.litertlm.ThinkingConfig
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.File

/**
 * LiteRT-LM backed engine (same runtime as Google AI Edge Gallery).
 * Not thread-safe internally, so all calls are serialized with a mutex on a single IO lane.
 */
@OptIn(ExperimentalApi::class) // getBenchmarkInfo() is experimental; used only for metrics
class LiteRtLmEngine private constructor(
    private val engine: Engine,
    override val description: String,
    override val initSeconds: Double,
) : LlmEngine {
    private val lock = Mutex()
    private val lane = Dispatchers.IO.limitedParallelism(1)

    /** Cached pre-filled base conversations keyed by (system prompt, schema, temperature, maxTokens). */
    private val bases = HashMap<BaseKey, Conversation>()

    private data class BaseKey(
        val system: String,
        val schema: String?,
        val temperature: Double,
        val maxOutputTokens: Int,
    )

    override suspend fun generate(request: GenRequest): GenResult =
        withContext(lane) {
            lock.withLock {
                val start = System.nanoTime()
                // Global flag read at conversation creation; safe because all calls are serialized.
                ExperimentalFlags.enableConversationConstrainedDecoding = request.jsonSchema != null
                val conversation =
                    if (request.reusePrefix) {
                        baseFor(request).clone()
                    } else {
                        engine.createConversation(configFor(request, prefill = false))
                    }
                conversation.use { conv ->
                    val reply: Message =
                        conv.sendMessage(
                            request.userPrompt,
                            responseFormat = request.jsonSchema?.let { ResponseFormat.json(it) },
                        )
                    val wallMs = (System.nanoTime() - start) / 1_000_000
                    val bench = runCatching { conv.getBenchmarkInfo() }.getOrNull()
                    GenResult(
                        text = reply.plainText(),
                        wallMillis = wallMs,
                        timeToFirstTokenSec = bench?.timeToFirstTokenInSecond,
                        prefillTokens = bench?.lastPrefillTokenCount,
                        decodeTokens = bench?.lastDecodeTokenCount,
                        prefillTokensPerSec = bench?.lastPrefillTokensPerSecond,
                        decodeTokensPerSec = bench?.lastDecodeTokensPerSecond,
                    )
                }
            }
        }

    private fun baseFor(request: GenRequest): Conversation {
        val key = BaseKey(request.systemPrompt, request.jsonSchema, request.temperature, request.maxOutputTokens)
        return bases.getOrPut(key) { engine.createConversation(configFor(request, prefill = true)) }
    }

    private fun configFor(
        request: GenRequest,
        prefill: Boolean,
    ) = ConversationConfig(
        systemInstruction = Contents.of(request.systemPrompt),
        samplerConfig = SamplerConfig(topK = 1, topP = 1.0, temperature = request.temperature, seed = 42),
        prefillPrefaceOnInit = prefill,
        maxOutputToken = request.maxOutputTokens,
        // Gemma 4 can "think"; tagging is a short classification task, so skip it for speed.
        thinkingConfig = ThinkingConfig(enableThinking = false),
        enableResponseFormat = request.jsonSchema != null,
    )

    override fun close() {
        bases.values.forEach { runCatching { it.close() } }
        bases.clear()
        engine.close()
    }

    companion object {
        /**
         * Loads the model. Blocking and slow (seconds); call off the main thread.
         * Falls back to CPU if GPU initialization fails.
         */
        suspend fun load(
            modelFile: File,
            backend: BackendChoice,
            cacheDir: File,
            maxNumTokens: Int = 2048,
        ): LiteRtLmEngine =
            withContext(Dispatchers.IO) {
                require(modelFile.exists()) { "Model not found: ${modelFile.path}" }

                fun tryLoad(choice: BackendChoice): LiteRtLmEngine {
                    val config =
                        EngineConfig(
                            modelPath = modelFile.absolutePath,
                            backend =
                                when (choice) {
                                    BackendChoice.GPU -> Backend.GPU()
                                    BackendChoice.CPU -> Backend.CPU()
                                },
                            maxNumTokens = maxNumTokens,
                            cacheDir = cacheDir.absolutePath,
                        )
                    val start = System.nanoTime()
                    ExperimentalFlags.enableBenchmark = true // enables per-call prefill/decode stats
                    val engine = Engine(config)
                    try {
                        engine.initialize()
                    } catch (t: Throwable) {
                        runCatching { engine.close() }
                        throw t
                    }
                    val secs = (System.nanoTime() - start) / 1e9
                    return LiteRtLmEngine(engine, "${modelFile.name} · ${choice.name}", secs)
                }
                if (backend == BackendChoice.GPU) {
                    runCatching { tryLoad(BackendChoice.GPU) }.getOrElse { gpuError ->
                        tryLoad(BackendChoice.CPU).also {
                            Log.w("LiteRtLmEngine", "GPU init failed, using CPU", gpuError)
                        }
                    }
                } else {
                    tryLoad(BackendChoice.CPU)
                }
            }
    }
}

private fun Message.plainText(): String = contents.contents.filterIsInstance<Content.Text>().joinToString("") { it.text }
