package dev.bullskanr.domain.engine

import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

@Serializable
data class Weights(
    val fundamentals: Double,
    val news: Double,
    val insider: Double,
    val ownership: Double,
    val macro: Double,
    val regime: Double,
)

@Serializable
data class Thresholds(
    val buy: Double,
    val trim: Double,
    val sell: Double,
    val minConfidence: Double,
)

@Serializable
data class HorizonProfile(
    val weights: Weights,
    val newsHalfLifeDays: Double,
    val macroTransientHalfLifeDays: Double,
    val macroLastingHalfLifeDays: Double,
    val thresholds: Thresholds,
)

/**
 * Every tunable number in the scoring, in one versioned file (assets/scoring_config.json).
 * Phase 4's walk-forward backtest produces new versions; the app never hard-codes these.
 */
@Serializable
data class ScoringConfig(
    val version: String,
    val note: String = "",
    val long: HorizonProfile,
    val swing: HorizonProfile,
    val newsWindowDays: Int = 30,
    val storyCoverageCap: Double = 3.0,
    val coverageConfidenceFloor: Double = 0.5,
    val maxWeight: Double = 0.15,
    val concentrationTrim: Double = 0.25,
    val riskOffBuyPenalty: Double = 0.10,
    val reactionSigma: Double = 2.0,
    /** How far past a threshold the score must move before an existing verdict changes (see DecisionEngine). */
    val hysteresis: Double = 0.05,
    /** How far below minConfidence an existing verdict that needed it may fall before it changes (see DecisionEngine). */
    val confidenceHysteresis: Double = 0.05,
    val defaultExposure: Map<String, Double> = emptyMap(),
    val exposures: Map<String, Map<String, Double>> = emptyMap(),
) {
    fun profile(h: Horizon) = if (h == Horizon.SWING) swing else long

    /** Sector sensitivity to a macro factor: sector-specific value, else the market-wide default, else 0. */
    fun exposure(
        sector: String,
        factor: String,
    ): Double = exposures[sector]?.get(factor) ?: defaultExposure[factor] ?: 0.0

    companion object {
        private val json = Json { ignoreUnknownKeys = true }

        fun parse(text: String): ScoringConfig = json.decodeFromString(serializer(), text)

        /** The config shipped in core's resources (scoring_config.json). */
        fun loadDefault(): ScoringConfig =
            parse(
                ScoringConfig::class.java
                    .getResourceAsStream("/scoring_config.json")!!
                    .bufferedReader()
                    .use { it.readText() },
            )
    }
}

enum class Horizon { LONG, SWING }
