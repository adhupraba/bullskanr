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
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.File
import java.util.concurrent.atomic.AtomicReference
import kotlin.coroutines.CoroutineContext

/**
 * LiteRT-LM backed engine (same runtime as Google AI Edge Gallery).
 * Native LiteRT state and [ExperimentalFlags] are global and not thread-safe, so all load, generate, and close
 * calls across every instance are serialized through the process-wide [engineLane] and [engineMutex].
 */
@OptIn(ExperimentalApi::class) // getBenchmarkInfo() is experimental; used only for metrics
class LiteRtLmEngine private constructor(
    private val engine: Engine,
    override val description: String,
    override val initSeconds: Double,
) : LlmEngine {
    @Volatile
    private var closed = false

    /** Cached pre-filled base conversations keyed by (system prompt, schema, temperature, maxTokens). */
    private val bases = HashMap<BaseKey, Conversation>()

    private data class BaseKey(
        val system: String,
        val schema: String?,
        val temperature: Double,
        val maxOutputTokens: Int,
    )

    override suspend fun generate(request: GenRequest): GenResult =
        withContext(engineLane) {
            engineMutex.withLock {
                check(!closed) { "LiteRT engine is closed" }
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
                    val wallMs = (System.nanoTime() - start) / NANOS_PER_MILLI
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

    private fun closeNative() {
        if (closed) return
        closed = true
        bases.values.forEach { runCatching { it.close() } }
        bases.clear()
        runCatching { engine.close() }
    }

    /** Closes native LiteRT resources under [engineMutex] and [NonCancellable], serialized with any active work. */
    suspend fun closeSuspending() {
        withContext(NonCancellable + engineLane) {
            engineMutex.withLock {
                closeNative()
            }
        }
    }

    override fun close() {
        // Dispatch off the caller thread (e.g. ViewModel.onCleared on Main) onto the shared engine lane.
        closeScope.launch {
            engineMutex.withLock {
                closeNative()
            }
        }
    }

    companion object {
        private const val DEFAULT_MAX_TOKENS = 2048
        private const val NANOS_PER_MILLI = 1_000_000L
        private const val NANOS_PER_SEC = 1e9

        private val engineMutex = Mutex()
        private val engineLane = Dispatchers.IO.limitedParallelism(1)
        private val closeScope = CoroutineScope(SupervisorJob() + engineLane)

        /**
         * Loads the model on the shared [engineLane] under [engineMutex]. Blocking and slow (seconds); call off the main
         * thread. Falls back to CPU if GPU initialization fails. Any newly initialized engine is closed immediately if
         * the caller is cancelled during or right as loading finishes.
         */
        suspend fun load(
            modelFile: File,
            backend: BackendChoice,
            cacheDir: File,
            maxNumTokens: Int = DEFAULT_MAX_TOKENS,
        ): LiteRtLmEngine {
            currentCoroutineContext().ensureActive()
            val callerContext = currentCoroutineContext()
            val created = AtomicReference<LiteRtLmEngine?>(null)
            try {
                val engine =
                    withContext(NonCancellable + engineLane) {
                        engineMutex.withLock {
                            if (!callerContext.isActive) {
                                throw CancellationException("Cancelled before loading LiteRT model")
                            }
                            require(modelFile.exists()) { "Model not found: ${modelFile.path}" }
                            val loaded = loadWithFallback(modelFile, backend, cacheDir, maxNumTokens, callerContext)
                            created.set(loaded)
                            if (!callerContext.isActive) {
                                loaded.closeNative()
                                created.set(null)
                                throw CancellationException("Cancelled while loading LiteRT model")
                            }
                            loaded
                        }
                    }
                currentCoroutineContext().ensureActive()
                return engine
            } catch (t: Throwable) {
                runCatching { created.getAndSet(null)?.closeSuspending() }
                throw t
            }
        }

        private fun loadWithFallback(
            modelFile: File,
            backend: BackendChoice,
            cacheDir: File,
            maxNumTokens: Int,
            callerContext: CoroutineContext,
        ): LiteRtLmEngine {
            fun tryLoad(choice: BackendChoice): LiteRtLmEngine {
                if (!callerContext.isActive) {
                    throw CancellationException("Cancelled before initializing $choice backend")
                }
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
                val secs = (System.nanoTime() - start) / NANOS_PER_SEC
                return LiteRtLmEngine(engine, "${modelFile.name} · ${choice.name}", secs)
            }
            return if (backend == BackendChoice.GPU) {
                runCatching { tryLoad(BackendChoice.GPU) }.getOrElse { gpuError ->
                    if (gpuError is CancellationException) throw gpuError
                    if (!callerContext.isActive) {
                        throw CancellationException("Cancelled after GPU initialization failed")
                    }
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
