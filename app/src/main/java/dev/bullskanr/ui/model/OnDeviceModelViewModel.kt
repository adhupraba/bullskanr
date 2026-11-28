package dev.bullskanr.ui.model

import android.app.Application
import android.net.Uri
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import dev.bullskanr.BullSkanrApp
import dev.bullskanr.ml.engine.BackendChoice
import dev.bullskanr.ml.engine.LiteRtLmEngine
import dev.bullskanr.ml.models.ModelDownloads
import dev.bullskanr.ml.models.ModelSpec
import dev.bullskanr.ml.models.ModelVerifier
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File

/** Model tab, on-device part: model files (download, import, select), backend, reading budget, and benchmarks. */
@OptIn(ExperimentalCoroutinesApi::class)
class OnDeviceModelViewModel(
    app: Application,
) : AndroidViewModel(app),
    OnDeviceModelActions,
    BenchmarkActions {
    private val _state = MutableStateFlow(OnDeviceState())
    val state: StateFlow<OnDeviceState> = _state.asStateFlow()

    private var engine: LiteRtLmEngine? = null
    private var loadJob: Job? = null
    private val io = Dispatchers.IO.limitedParallelism(1)

    /** Model + backend choice is shared with scheduled analysis runs. */
    private val graph by lazy { BullSkanrApp.graph(app) }
    private val settings by lazy { graph.settings }
    private val engines by lazy { graph.engines }
    private val modelsDir: File by lazy { settings.modelsDir }
    private val importer = ModelImporter(app.contentResolver, { modelsDir }, { settings })
    private val benchmarks =
        ModelBenchmarkRunner(
            app = app,
            scope = viewModelScope,
            io = io,
            settingsProvider = { settings },
            enginesProvider = { engines },
            modelsDirProvider = { modelsDir },
            state = _state,
        )

    init {
        // Plain preference reads (already in memory), so the first frame shows the saved backend and reading time.
        _state.update { it.copy(backend = settings.backend, tagBudgetMinutes = settings.tagBudgetMinutes) }
        viewModelScope.launch {
            refreshModelsNow()
            refreshDeviceNow()
        }
    }

    override fun refreshModels() {
        viewModelScope.launch { refreshModelsNow() }
    }

    private suspend fun refreshModelsNow() {
        val (dirPath, files, selected) =
            withContext(Dispatchers.IO) {
                settings.notifyChanged()
                importer.sweepStale()
                val dir = modelsDir
                val list =
                    dir
                        .listFiles { f -> f.isFile && f.name.endsWith(".litertlm") }
                        ?.sortedBy { it.name }
                        .orEmpty()
                Triple(dir.absolutePath, list.map { it to it.length() }, settings.resolveModel())
            }
        _state.update { s ->
            s.copy(
                modelsDir = dirPath,
                modelFiles = files.map { it.first },
                modelSizes = files.associate { (f, size) -> f.name to size },
                selectedModel = selected,
            )
        }
    }

    fun refreshDevice() {
        viewModelScope.launch { refreshDeviceNow() }
    }

    private suspend fun refreshDeviceNow() {
        val snap = withContext(Dispatchers.IO) { DeviceStats.snapshot(getApplication()) }
        _state.update { it.copy(device = snap) }
    }

    override fun select(file: File) =
        updateEngineSetting({ it.copy(selectedModel = file) }) {
            val changed = settings.modelFileName != file.name
            settings.modelFileName = file.name
            changed
        }

    override fun selectFile(name: String) {
        viewModelScope.launch {
            refreshModelsNow()
            _state.value.modelFiles
                .firstOrNull { it.name == name }
                ?.let(::select)
        }
    }

    override fun download(
        spec: ModelSpec,
        wifiOnly: Boolean,
    ) {
        ModelDownloads.start(getApplication(), spec, wifiOnly)
    }

    override fun cancelDownload(spec: ModelSpec) {
        ModelDownloads.cancel(getApplication(), spec)
    }

    override fun deleteModel(spec: ModelSpec) {
        viewModelScope.launch {
            if (_state.value.selectedModel?.name == spec.fileName) unloadEngineNow()
            withContext(io) {
                ModelDownloads.delete(getApplication(), spec)
                if (settings.modelFileName == spec.fileName) settings.modelFileName = null
            }
            refreshModelsNow()
        }
    }

    override fun setBackend(backend: BackendChoice) =
        updateEngineSetting({ it.copy(backend = backend) }) {
            val changed = settings.backend != backend
            settings.backend = backend
            changed
        }

    private fun updateEngineSetting(
        optimistic: (OnDeviceState) -> OnDeviceState,
        persistAndCheckChanged: () -> Boolean,
    ) {
        _state.update(optimistic)
        viewModelScope.launch {
            val changed = withContext(io) { persistAndCheckChanged() }
            if (changed && (engine != null || loadJob?.isActive == true)) {
                unloadEngineNow()
                refreshDeviceNow()
            }
        }
    }

    override fun setTagBudget(minutes: Int) {
        val clamped = minutes.coerceIn(MIN_TAG_BUDGET_MIN, MAX_TAG_BUDGET_MIN)
        _state.update { it.copy(tagBudgetMinutes = clamped) }
        viewModelScope.launch(io) { settings.tagBudgetMinutes = clamped }
    }

    override fun setConstrained(on: Boolean) = _state.update { it.copy(constrainedJson = on) }

    override fun setReusePrefix(on: Boolean) = _state.update { it.copy(reusePrefix = on) }

    override fun setLive(
        company: String,
        symbol: String,
    ) = _state.update { it.copy(liveCompany = company, liveSymbol = symbol) }

    fun dismissMessage() = _state.update { it.copy(message = null) }

    /** Copies a picked .litertlm file into app storage (one-time, several GB), then makes it the model in use. */
    fun importModel(uri: Uri) {
        viewModelScope.launch {
            try {
                val dest = importer.import(uri, importListener)
                refreshModelsNow()
                // Persists the choice for scheduled runs and unloads an engine still holding the old model (MODEL-01).
                select(dest)
                _state.update { it.copy(importProgress = null, message = "Imported ${dest.name}") }
            } catch (e: CancellationException) {
                _state.update { it.copy(importProgress = null) }
                throw e
            } catch (e: Exception) {
                _state.update { it.copy(importProgress = null, message = "Import failed: ${e.message}") }
            }
        }
    }

    private val importListener =
        object : ModelImporter.Listener {
            override fun started(name: String) = _state.update { it.copy(importProgress = 0f, message = "Importing $name…") }

            override fun progress(fraction: Float) = _state.update { it.copy(importProgress = fraction) }

            override fun checking(name: String) = _state.update { it.copy(message = "Checking $name is the official file…") }
        }

    override fun loadEngine() {
        val model =
            _state.value.selectedModel ?: run {
                _state.update { it.copy(message = "No model selected. Download or import a .litertlm first.") }
                return
            }
        val previousLoad = loadJob
        loadJob =
            viewModelScope.launch {
                previousLoad?.cancelAndJoin()
                unloadLoadedEngine()
                _state.update { it.copy(engine = EngineStatus.Loading) }
                var loaded: LiteRtLmEngine? = null
                try {
                    val cache = withContext(Dispatchers.IO) { getApplication<Application>().cacheDir }
                    ModelVerifier.ensureTrusted(model, settings)
                    loaded = LiteRtLmEngine.load(model, _state.value.backend, cache)
                    // If cancelled right as load returns (e.g. onCleared or unload), close cleanly instead of leaking.
                    ensureActive()
                    engine = loaded
                    val ready = loaded
                    loaded = null
                    _state.update { it.copy(engine = EngineStatus.Ready(ready.description, ready.initSeconds)) }
                } catch (t: Throwable) {
                    loaded?.let { e -> withContext(NonCancellable) { e.closeSuspending() } }
                    if (t is CancellationException) throw t
                    _state.update { it.copy(engine = EngineStatus.Failed(t.toString())) }
                }
                refreshDeviceNow()
            }
    }

    override fun unloadEngine() {
        viewModelScope.launch {
            unloadEngineNow()
            refreshDeviceNow()
        }
    }

    private suspend fun unloadEngineNow() {
        loadJob?.cancelAndJoin()
        loadJob = null
        unloadLoadedEngine()
    }

    private suspend fun unloadLoadedEngine() {
        benchmarks.cancelAndJoin()
        val current = engine
        engine = null
        try {
            current?.let { e -> withContext(NonCancellable) { e.closeSuspending() } }
        } finally {
            _state.update { it.copy(engine = EngineStatus.Unloaded) }
        }
    }

    override fun runFixtures() = benchmarks.runFixtures(engine)

    override fun runLive() = benchmarks.runLive(engine)

    override fun cancel() = benchmarks.cancel()

    /** Runs the labelled real-world gold set (core/src/main/resources/gold) with the loaded model. */
    override fun runGold() = benchmarks.runGold(engine)

    override fun runGold5Min() = benchmarks.runGold5Min(engine)

    override fun onCleared() {
        loadJob?.cancel()
        engine?.close()
        engine = null
    }

    private companion object {
        const val MIN_TAG_BUDGET_MIN = 1
        const val MAX_TAG_BUDGET_MIN = 120
    }
}
