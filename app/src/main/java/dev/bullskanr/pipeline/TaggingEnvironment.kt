package dev.bullskanr.pipeline

import android.content.Context
import dev.bullskanr.data.Settings
import dev.bullskanr.data.db.AppDatabase
import dev.bullskanr.data.db.StoryEntity
import dev.bullskanr.ml.engine.BackendChoice
import dev.bullskanr.ml.engine.LiteRtLmEngine
import dev.bullskanr.ml.engine.LlmEngine
import dev.bullskanr.ml.models.ModelVerifier
import java.io.File

/** Loaded on-device engine paired with a suspending closer that serializes native teardown. */
internal class LoadedOnDeviceEngine(
    val engine: LlmEngine,
    val closeSuspending: suspend () -> Unit,
)

/** Persistence boundary for [TaggingService], enabling pure-JVM unit testing without Room. */
internal interface TaggingStore {
    suspend fun untagged(
        symbols: List<String>,
        stockSince: Long,
        macroSince: Long,
    ): List<StoryEntity>

    suspend fun upsert(story: StoryEntity)
}

/** Settings and engine-loading boundary for [TaggingService], enabling unit tests without Android Context. */
internal interface TaggingEnvironment {
    val useHosted: Boolean
    val providerId: String
    val fallbackToLocal: Boolean
    val backend: BackendChoice

    fun resolveModel(): File?

    fun addUsage(
        inTokens: Int,
        outTokens: Int,
    )

    fun hostedEngine(): LlmEngine?

    fun missingHostedSetting(): String?

    suspend fun loadOnDevice(
        model: File,
        backend: BackendChoice,
    ): LoadedOnDeviceEngine
}

internal class RoomTaggingStore(
    private val db: AppDatabase,
) : TaggingStore {
    override suspend fun untagged(
        symbols: List<String>,
        stockSince: Long,
        macroSince: Long,
    ): List<StoryEntity> = db.stories().untagged(symbols, stockSince, macroSince)

    override suspend fun upsert(story: StoryEntity) = db.stories().upsert(story)
}

internal class AndroidTaggingEnvironment(
    private val context: Context,
    private val settings: Settings,
    private val engines: EngineProvider,
) : TaggingEnvironment {
    override val useHosted: Boolean get() = settings.useHosted
    override val providerId: String get() = settings.providerId
    override val fallbackToLocal: Boolean get() = settings.fallbackToLocal
    override val backend: BackendChoice get() = settings.backend

    override fun resolveModel(): File? = settings.resolveModel()

    override fun addUsage(
        inTokens: Int,
        outTokens: Int,
    ) = settings.addUsage(inTokens, outTokens)

    override fun hostedEngine(): LlmEngine? = engines.hostedEngine()

    override fun missingHostedSetting(): String? = engines.missingHostedSetting()

    override suspend fun loadOnDevice(
        model: File,
        backend: BackendChoice,
    ): LoadedOnDeviceEngine {
        // A catalog-named file must be the official one before native code reads it (SEC-10).
        ModelVerifier.ensureTrusted(model, settings)
        val engine = LiteRtLmEngine.load(model, backend, context.cacheDir)
        return LoadedOnDeviceEngine(engine) { engine.closeSuspending() }
    }
}
