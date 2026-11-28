package dev.bullskanr.ui.model

import android.app.Application
import android.net.Uri
import android.provider.OpenableColumns
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import dev.bullskanr.BullSkanrApp
import dev.bullskanr.lab.LabRow
import dev.bullskanr.lab.LabSummary
import dev.bullskanr.ml.engine.BackendChoice
import dev.bullskanr.ml.engine.LiteRtLmEngine
import dev.bullskanr.ml.models.ModelDownloads
import dev.bullskanr.ml.models.ModelFileNames
import dev.bullskanr.ml.models.ModelSpec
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

sealed interface EngineStatus {
    data object Unloaded : EngineStatus

    data object Loading : EngineStatus

    data class Ready(
        val description: String,
        val initSeconds: Double,
    ) : EngineStatus

    data class Failed(
        val message: String,
    ) : EngineStatus
}

/** On-device model files, the loaded engine and benchmark runs. */
data class OnDeviceState(
    val modelsDir: String = "",
    val modelFiles: List<File> = emptyList(),
    val selectedModel: File? = null,
    val backend: BackendChoice = BackendChoice.GPU,
    val tagBudgetMinutes: Int = 12,
    val engine: EngineStatus = EngineStatus.Unloaded,
    val importProgress: Float? = null,
    val constrainedJson: Boolean = true,
    val reusePrefix: Boolean = true,
    val liveCompany: String = "Reliance Industries",
    val liveSymbol: String = "RELIANCE",
    val running: Boolean = false,
    val runLabel: String = "",
    val progress: Pair<Int, Int>? = null,
    val rows: List<LabRow> = emptyList(),
    val summary: LabSummary? = null,
    val device: DeviceSnapshot? = null,
    val deviceAtStart: DeviceSnapshot? = null,
    val totalSeconds: Double? = null,
    val message: String? = null,
    val goldSummary: String? = null,
)

/** What the on-device model card can ask for. */
interface OnDeviceModelActions {
    fun refreshModels()

    fun select(file: File)

    fun selectFile(name: String)

    fun download(
        spec: ModelSpec,
        wifiOnly: Boolean,
    )

    fun cancelDownload(spec: ModelSpec)

    fun deleteModel(spec: ModelSpec)

    fun setBackend(backend: BackendChoice)

    fun setTagBudget(minutes: Int)
}

/** What the benchmark card can ask for. */
interface BenchmarkActions {
    fun loadEngine()

    fun unloadEngine()

    fun runFixtures()

    fun runLive()

    fun runGold()

    fun runGold5Min()

    fun cancel()

    fun setConstrained(on: Boolean)

    fun setReusePrefix(on: Boolean)

    fun setLive(
        company: String,
        symbol: String,
    )
}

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
                val dir = modelsDir
                val list =
                    dir
                        .listFiles { f -> f.isFile && f.name.endsWith(".litertlm") }
                        ?.sortedBy { it.name }
                        .orEmpty()
                Triple(dir.absolutePath, list, settings.resolveModel())
            }
        _state.update { s ->
            s.copy(
                modelsDir = dirPath,
                modelFiles = files,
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

    /** Copies a picked .litertlm file into app storage (one-time, several GB). */
    fun importModel(uri: Uri) {
        viewModelScope.launch {
            val app = getApplication<Application>()
            try {
                val (rawName, size) =
                    withContext(Dispatchers.IO) {
                        app.contentResolver.query(uri, null, null, null, null)?.use { c ->
                            c.moveToFirst()
                            val n = c.getString(c.getColumnIndexOrThrow(OpenableColumns.DISPLAY_NAME))
                            val sIdx = c.getColumnIndex(OpenableColumns.SIZE)
                            n to (if (sIdx >= 0 && !c.isNull(sIdx)) c.getLong(sIdx) else -1L)
                        } ?: ("model.litertlm" to -1L)
                    }
                val name =
                    requireNotNull(ModelFileNames.safeImportName(rawName)) {
                        "Pick a model file named like model${ModelFileNames.EXTENSION} (got $rawName)"
                    }
                _state.update { it.copy(importProgress = 0f, message = "Importing $name…") }
                val dest =
                    withContext(Dispatchers.IO) {
                        val dir = modelsDir
                        val outFile = File(dir, name)
                        // Belt and braces: the resolved target must sit directly in the models folder.
                        check(outFile.canonicalFile.parentFile == dir.canonicalFile) { "Unsafe file name: $rawName" }
                        val tmp = File(dir, "$name.part")
                        app.contentResolver.openInputStream(uri)!!.use { input ->
                            tmp.outputStream().use { out ->
                                val buf = ByteArray(IMPORT_BUFFER_BYTES)
                                var copied = 0L
                                while (true) {
                                    val n = input.read(buf)
                                    if (n < 0) break
                                    out.write(buf, 0, n)
                                    copied += n
                                    if (size > 0) _state.update { it.copy(importProgress = copied.toFloat() / size) }
                                }
                            }
                        }
                        check(tmp.renameTo(outFile)) { "rename failed" }
                        outFile
                    }
                refreshModelsNow()
                _state.update { it.copy(importProgress = null, selectedModel = dest, message = "Imported $name") }
            } catch (t: Throwable) {
                if (t is CancellationException) throw t
                _state.update { it.copy(importProgress = null, message = "Import failed: ${t.message}") }
            }
        }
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
        const val IMPORT_BUFFER_BYTES = 8 * 1024 * 1024
        const val MIN_TAG_BUDGET_MIN = 1
        const val MAX_TAG_BUDGET_MIN = 120
    }
}
