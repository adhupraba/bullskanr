package dev.bullskanr.ui.model

import android.app.Application
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import dev.bullskanr.BullSkanrApp
import dev.bullskanr.data.Settings
import dev.bullskanr.ml.engine.HostedException
import dev.bullskanr.ml.engine.OpenAiCompatEngine
import dev.bullskanr.ml.engine.ReasoningEffort
import dev.bullskanr.ml.tagger.BatchResult
import dev.bullskanr.ml.tagger.BatchTagger
import dev.bullskanr.ml.tagger.TagInput
import dev.bullskanr.ml.tagger.TagParse
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.util.concurrent.atomic.AtomicLong

/** Hosted-model settings as shown on the Model tab (the key itself is never held here). */
data class HostedState(
    val mode: String = "ON_DEVICE",
    val providerId: String = "cloudflare",
    val accountId: String = "",
    val baseUrl: String = "",
    val model: String = "",
    val hasKey: Boolean = false,
    /** Provider ids with a saved key, so switching back needs no re-entry. */
    val providersWithKey: Set<String> = emptySet(),
    val fallbackToLocal: Boolean = true,
    val reasoningEffort: String = "NOT_SET",
    val testing: Boolean = false,
    val testResult: String? = null,
    val testOk: Boolean? = null,
    val models: List<String> = emptyList(),
    val modelsLoading: Boolean = false,
    val modelsError: String? = null,
    val usage: Settings.Usage? = null,
    /** First setting still missing before the hosted model can be used, or null when ready. */
    val missing: String? = null,
)

/** What the hosted-model cards can ask for. */
interface HostedModelActions {
    fun setLlmMode(mode: String)

    fun setProvider(id: String)

    fun setAccountId(value: String)

    fun setBaseUrl(value: String)

    fun setHostedModel(value: String)

    fun setFallback(on: Boolean)

    fun setReasoning(name: String)

    fun saveKey(key: String)

    fun clearKey()

    /** Sends two sample headlines in one request and reports speed, what the provider accepted, and the tags. */
    fun testConnection()

    /** Loads the provider's chat models for the picker. */
    fun loadModelList()
}

/** Model tab, hosted part: where news is read, provider, account, model, key (per provider), reasoning effort. */
@OptIn(ExperimentalCoroutinesApi::class)
class HostedModelViewModel(
    app: Application,
) : AndroidViewModel(app),
    HostedModelActions {
    private val graph by lazy { BullSkanrApp.graph(app) }
    private val settings by lazy { graph.settings }
    private val engines by lazy { graph.engines }
    private val io = Dispatchers.IO.limitedParallelism(1)
    private val pendingWriteGen = AtomicLong(0L)
    private val _state = MutableStateFlow(HostedState())
    val state: StateFlow<HostedState> = _state.asStateFlow()
    private var modelListJob: Job? = null

    init {
        viewModelScope.launch(io) { syncSnapshot() }
    }

    /** Re-reads everything persisted (settings and which keys exist); always run on [io]. */
    private fun syncSnapshot() =
        _state.update {
            it.copy(
                mode = settings.llmMode,
                providerId = settings.providerId,
                accountId = settings.accountId,
                baseUrl = settings.customBaseUrl,
                model = settings.hostedModel,
                hasKey = engines.hasKey(),
                providersWithKey = engines.providersWithKey(),
                fallbackToLocal = settings.fallbackToLocal,
                usage = settings.usage,
                missing = engines.missingHostedSetting(),
                reasoningEffort = settings.reasoningEffort,
            )
        }

    private fun persistAndSync(
        optimistic: (HostedState) -> HostedState = { it },
        persist: () -> Unit,
    ) {
        val gen = pendingWriteGen.incrementAndGet()
        _state.update(optimistic)
        viewModelScope.launch(io) {
            persist()
            // Skip redundant intermediate snapshots when newer typing/changes are already queued on io.
            if (pendingWriteGen.get() == gen) syncSnapshot()
        }
    }

    override fun setLlmMode(mode: String) = persistAndSync({ it.copy(mode = mode) }) { settings.llmMode = mode }

    override fun setProvider(id: String) {
        // Each provider keeps its own model and key, so providerId/model/hasKey sync atomically on io
        // (HostedCard keys its model field on h.providerId).
        modelListJob?.cancel()
        persistAndSync(
            optimistic = {
                it.copy(
                    models = emptyList(),
                    modelsLoading = false,
                    modelsError = null,
                    testResult = null,
                    testOk = null,
                )
            },
        ) {
            settings.providerId = id
        }
    }

    override fun setAccountId(value: String) = persistAndSync({ it.copy(accountId = value) }) { settings.accountId = value }

    override fun setBaseUrl(value: String) = persistAndSync({ it.copy(baseUrl = value) }) { settings.customBaseUrl = value }

    override fun setHostedModel(value: String) = persistAndSync({ it.copy(model = value) }) { settings.hostedModel = value }

    override fun setFallback(on: Boolean) = persistAndSync({ it.copy(fallbackToLocal = on) }) { settings.fallbackToLocal = on }

    override fun setReasoning(name: String) = persistAndSync({ it.copy(reasoningEffort = name) }) { settings.reasoningEffort = name }

    override fun saveKey(key: String) = persistAndSync { engines.saveKey(key) }

    override fun clearKey() = persistAndSync { engines.saveKey(null) }

    override fun testConnection() {
        if (_state.value.testing) return
        _state.update { it.copy(testing = true, testResult = null, testOk = null) }
        viewModelScope.launch {
            // Fresh: re-learn what this provider/model accepts instead of trusting earlier runs.
            val (engine, missing) =
                withContext(io) {
                    val e = engines.hostedEngine(fresh = true)
                    e to (if (e == null) engines.missingHostedSetting() else null)
                }
            if (engine == null) {
                _state.update { it.copy(testing = false, testResult = missing ?: "Settings incomplete", testOk = false) }
                return@launch
            }
            val result = runCatching { BatchTagger(engine).company(TEST_SAMPLES) }
            val (ok, report) =
                withContext(io) {
                    result.getOrNull()?.gen?.let { settings.addUsage(it.prefillTokens ?: 0, it.decodeTokens ?: 0) }
                    val outcome =
                        result.fold(
                            onSuccess = { successReport(engine, it) },
                            onFailure = { false to failureReport(it) },
                        )
                    syncSnapshot()
                    outcome
                }
            _state.update { it.copy(testing = false, testOk = ok, testResult = report) }
        }
    }

    override fun loadModelList() {
        modelListJob?.cancel()
        _state.update { it.copy(models = emptyList(), modelsLoading = true, modelsError = null) }
        modelListJob =
            viewModelScope.launch {
                val result = runCatching { engines.listModels() }
                if (result.exceptionOrNull() is CancellationException) return@launch
                _state.update {
                    it.copy(
                        modelsLoading = false,
                        models = result.getOrDefault(emptyList()),
                        modelsError = result.exceptionOrNull()?.let(::modelListError),
                    )
                }
            }
    }

    /** "Connected. 2 stories in 1.2 s, … JSON mode: schema. …" plus one line per sample; ok when every sample was tagged. */
    private fun successReport(
        engine: OpenAiCompatEngine,
        r: BatchResult<TagParse>,
    ): Pair<Boolean, String> {
        val tags = TEST_SAMPLES.indices.map { i -> (r.byIndex[i] as? TagParse.Ok)?.tag }
        val ok = tags.all { it != null }
        val caps = engine.caps
        val effort = ReasoningEffort.from(settings.reasoningEffort)
        val report =
            buildString {
                append(if (ok) "Connected" else "Connected, but the answers were incomplete")
                append(". 2 stories in %.1f s".format((r.gen?.wallMillis ?: 0) / 1000.0))
                r.gen?.let { append(", ${it.prefillTokens ?: "?"} tokens in, ${it.decodeTokens ?: "?"} out") }
                append(". JSON mode: ${caps.jsonMode.name.lowercase()}. Output limit sent as ${caps.tokenParam.wire}.")
                if (!caps.temperature) append(" Temperature: provider default (this model doesn't accept 0).")
                append(
                    when {
                        effort.wire == null -> " Reasoning: provider default."
                        engine.reasoningAccepted -> " Reasoning: ${effort.wire}."
                        else -> " Reasoning: \"${effort.wire}\" not accepted by this model, so the provider default was used."
                    },
                )
                TEST_SAMPLES.forEachIndexed { i, sample ->
                    val tag = tags[i]
                    val answer =
                        tag?.let {
                            "%s, %s, impact %.1f".format(sentimentWord(it.sentiment), it.eventType.wire.replace('_', ' '), it.materiality)
                        } ?: "no valid answer"
                    append("\n${sample.symbol}: $answer")
                }
            }
        return ok to report
    }

    private fun failureReport(e: Throwable): String =
        when ((e as? HostedException)?.kind) {
            HostedException.Kind.AUTH -> "The provider rejected the key or account: ${e.message}"
            HostedException.Kind.QUOTA -> "Free quota or credit used up: ${e.message}"
            HostedException.Kind.NETWORK -> "Couldn't reach the provider: ${e.message}"
            else -> "Failed: ${e.message}"
        }

    private fun modelListError(e: Throwable): String =
        when ((e as? HostedException)?.kind) {
            HostedException.Kind.AUTH -> "The provider rejected the key or account: ${e.message}"
            HostedException.Kind.NETWORK -> "Couldn't reach the provider: ${e.message}"
            else -> e.message ?: e.toString()
        }

    private companion object {
        /** Two public headlines with an obvious answer each: a big order win and a regulator's warning. */
        val TEST_SAMPLES =
            listOf(
                TagInput("Larsen & Toubro", "LT", "Economic Times", "L&T bags ₹2,150 crore order from NHAI for expressway package"),
                TagInput(
                    "Sun Pharmaceutical Industries",
                    "SUNPHARMA",
                    "Reuters",
                    "USFDA issues warning letter to Sun Pharma's Halol plant",
                ),
            )

        fun sentimentWord(sentiment: Double) =
            when {
                sentiment > 0.2 -> "positive"
                sentiment < -0.2 -> "negative"
                else -> "neutral"
            }
    }
}
