package dev.bullskanr.ui.model

import dev.bullskanr.lab.LabRow
import dev.bullskanr.lab.LabSummary
import dev.bullskanr.ml.engine.BackendChoice
import dev.bullskanr.ml.models.ModelSpec
import java.io.File

/** Whether the Model tab's benchmark engine is loaded. */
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
    /** Size of each model file by name, read off the main thread with the list (UI-14). */
    val modelSizes: Map<String, Long> = emptyMap(),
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
