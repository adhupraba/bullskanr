package dev.bullskanr

import android.content.Context
import dev.bullskanr.data.SecretStore
import dev.bullskanr.data.Settings
import dev.bullskanr.data.db.AppDatabase
import dev.bullskanr.data.sources.nse.NseClient
import dev.bullskanr.domain.engine.ScoringConfig
import dev.bullskanr.pipeline.EngineProvider
import dev.bullskanr.pipeline.MarketData
import dev.bullskanr.pipeline.Rescorer
import dev.bullskanr.pipeline.ScoringService

/**
 * Manual dependency injection: one instance of each service per process, created on first use
 * so app start (and every background job start) only pays for what it touches.
 * Get it anywhere with [BullSkanrApp.graph].
 */
class AppGraph(
    context: Context,
) {
    private val app = context.applicationContext

    val db: AppDatabase by lazy { AppDatabase.build(app) }
    val settings: Settings by lazy { Settings(app) }

    /** Versioned scoring parameters (core/src/main/resources/scoring_config.json). */
    val config: ScoringConfig by lazy { ScoringConfig.loadDefault() }

    /** API keys (hosted models and optional news APIs), encrypted with the Android Keystore. */
    val secrets: SecretStore by lazy {
        SecretStore(app).also { settings.migrateNewsKeysTo(it) }
    }

    /** Builds the hosted or on-device model the user chose. */
    val engines: EngineProvider by lazy { EngineProvider(settings, secrets) }

    /** Re-scores from stored data after the user edits a holding, horizon or sector (see [Rescorer]). */
    val rescorer: Rescorer by lazy { Rescorer { ScoringService(db, MarketData(db, settings, NseClient()), config) } }
}
