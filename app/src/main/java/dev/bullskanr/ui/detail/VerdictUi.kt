package dev.bullskanr.ui.detail

import dev.bullskanr.data.StockRow
import dev.bullskanr.data.db.SignalEntity
import dev.bullskanr.domain.Action
import dev.bullskanr.domain.engine.Horizon
import dev.bullskanr.domain.engine.ScoringConfig
import dev.bullskanr.domain.engine.Thresholds
import dev.bullskanr.ui.format.actionSentence
import dev.bullskanr.ui.format.componentLabel
import dev.bullskanr.ui.format.formatDate
import kotlin.math.abs

/** Where the score bar changes colour: the verdict's own cut-offs; [sell] only for a stock you hold. */
data class ScoreCuts(
    val trim: Double,
    val buy: Double,
    val sell: Double? = null,
)

/** Pre-computed driver bar row for [VerdictCard]. */
data class DriverUi(
    val key: String,
    val label: String,
    val value: Double,
    val scale: Double,
    val hasData: Boolean,
    val reasons: List<String>,
)

/** Pre-parsed verdict card model computed off the main thread in [StockDetailViewModel]. */
data class VerdictUi(
    val signalId: Long,
    val action: String,
    val label: String,
    val sentence: String,
    val outlook: String,
    val confidencePct: String,
    val newsCoveragePct: String?,
    val why: List<String>,
    val score: Double,
    val cuts: ScoreCuts,
    val drivers: List<DriverUi>,
    val notes: List<String>,
    val createdAt: Long,
    val previousLabel: String?,
    val sinceDate: String,
)

internal fun buildVerdictUi(
    row: StockRow,
    history: List<SignalEntity>,
    config: ScoringConfig,
): VerdictUi? {
    val signal = row.signal ?: return null
    val held = row.holding != null
    val d = parseDetails(signal.reasonsJson)
    val label = Action.labelFor(signal.action) ?: signal.action
    val why = VerdictExplainer.explain(d.contributions, d.reasons, signal.confidence, signal.newsCoverage)
    val horizon = runCatching { Horizon.valueOf(row.stock.horizon) }.getOrDefault(Horizon.LONG)
    val profile = config.profile(horizon)
    val weights = profile.weights
    val fallback =
        mapOf(
            "fundamentals" to signal.fundScore * weights.fundamentals,
            "news" to signal.newsScore * weights.news,
            "insider" to signal.insiderScore * weights.insider,
            "ownership" to signal.ownershipScore * weights.ownership,
            "macro" to signal.macroScore * weights.macro,
            "regime" to signal.regimeScore * weights.regime,
        )
    val contrib = d.contributions ?: fallback
    val scale = maxOf(0.25, contrib.values.maxOfOrNull { abs(it) } ?: 0.0)
    val drivers =
        componentOrder
            .sortedWith(compareByDescending<String> { (d.evidence?.get(it) ?: 1.0) > 0 }.thenByDescending { abs(contrib[it] ?: 0.0) })
            .map { k ->
                DriverUi(
                    key = k,
                    label = componentLabel(k),
                    value = contrib[k] ?: 0.0,
                    scale = scale,
                    hasData = (d.evidence?.get(k) ?: 1.0) > 0,
                    reasons = d.reasons[k].orEmpty(),
                )
            }
    // Only a change of the same kind: Watch → Hold just means the user entered a holding.
    val previous = history.drop(1).firstOrNull { it.action != signal.action && Action.sameFamily(it.action, signal.action) }
    val since = history.takeWhile { it.action == signal.action }.lastOrNull()?.createdAt ?: signal.createdAt
    return VerdictUi(
        signalId = signal.id,
        action = signal.action,
        label = label,
        sentence = actionSentence(signal.action) + if (held) " · you hold this stock" else "",
        outlook = signal.outlook.lowercase(),
        confidencePct = "%.0f%%".format(signal.confidence * 100),
        newsCoveragePct = if (signal.newsCoverage < 0.995) "%.0f%%".format(signal.newsCoverage * 100) else null,
        why = why,
        score = signal.score,
        cuts = scoreCuts(d.cuts, profile.thresholds, held),
        drivers = drivers,
        notes = d.notes,
        createdAt = signal.createdAt,
        previousLabel = previous?.let { Action.labelFor(it.action) },
        sinceDate = formatDate(since),
    )
}

/**
 * The cut-offs the verdict used (hysteresis band, risk-off bar), else the profile's for older verdicts (UI-08).
 * Held stocks also get the Sell line.
 */
internal fun scoreCuts(
    stored: Map<String, Double>?,
    profile: Thresholds,
    held: Boolean,
): ScoreCuts {
    val trim = stored?.get("trim") ?: profile.trim
    val buy = stored?.get("buy") ?: profile.buy
    val sell = stored?.get("sell") ?: profile.sell
    return ScoreCuts(trim = trim, buy = buy, sell = if (held) sell else null)
}
