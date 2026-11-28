package dev.bullskanr.domain

import dev.bullskanr.domain.engine.ScoringConfig

/** The exact config the app ships (core/src/main/resources/scoring_config.json). */
object TestConfig {
    fun load(): ScoringConfig = ScoringConfig.loadDefault()
}
