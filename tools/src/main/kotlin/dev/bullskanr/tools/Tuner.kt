package dev.bullskanr.tools

import dev.bullskanr.domain.engine.ScoringConfig
import dev.bullskanr.domain.engine.Weights
import kotlinx.serialization.json.Json
import java.io.File
import java.time.LocalDate

/**
 * Walk-forward search over the weights of the components that have historical data
 * (fundamentals, insider, ownership, regime). News and macro keep their prior share until historical
 * news has been tagged. Only out-of-sample results are reported.
 */
class Tuner(
    private val h: History,
    private val config: ScoringConfig,
) {
    private val keys = listOf("fundamentals", "insider", "ownership", "regime")
    private val hz = 63

    private fun combined(
        o: Obs,
        w: Map<String, Double>,
    ): Double {
        var num = 0.0
        var den = 0.0
        w.forEach { (k, wt) ->
            val c = o.components[k] ?: return@forEach
            num += wt * c.evidence * c.score
            den += wt * c.evidence
        }
        return if (den == 0.0) 0.0 else num / den
    }

    private fun grid(step: Int = 10): List<Map<String, Double>> {
        val out = mutableListOf<Map<String, Double>>()
        for (a in 0..step) {
            for (b in 0..step - a) {
                for (c in 0..step - a - b) {
                    val d = step - a - b - c
                    out +=
                        mapOf(
                            keys[0] to a / step.toDouble(),
                            keys[1] to b / step.toDouble(),
                            keys[2] to c / step.toDouble(),
                            keys[3] to d / step.toDouble(),
                        )
                }
            }
        }
        return out.filter { it.getValue("fundamentals") > 0 }
    }

    fun run(
        obs: List<Obs>,
        outDir: File,
    ) {
        val dates = obs.map { it.date }.distinct().sorted()
        val prior =
            config.long.weights.let { w ->
                mapOf(
                    "fundamentals" to w.fundamentals,
                    "insider" to w.insider,
                    "ownership" to w.ownership,
                    "regime" to w.regime,
                )
            }
        val candidates = grid()
        val sb = StringBuilder("# Walk-forward weight tuning (horizon $hz trading days)\n\n")
        sb.append("Search space: ${candidates.size} weight mixes over $keys (news/macro keep their prior share).\n\n")
        sb.append(
            "| Test window | best train IC | weights (fund/insider/own/regime) | OOS IC tuned | OOS IC prior |\n|---|---|---|---|---|\n",
        )
        val oosTuned = mutableListOf<Double>()
        val oosPrior = mutableListOf<Double>()
        var start = 12
        while (start + 3 <= dates.size) {
            val trainDates = dates.take(start).toSet()
            val testDates = dates.drop(start).take(6).toSet()
            val train = obs.filter { it.date in trainDates }
            val test = obs.filter { it.date in testDates }
            val best = candidates.maxBy { w -> BacktestReport.ic(train, hz) { combined(it, w) }.mean.takeIf { m -> m.isFinite() } ?: -1.0 }
            val trainIc = BacktestReport.ic(train, hz) { combined(it, best) }.mean
            val tIc = BacktestReport.ic(test, hz) { combined(it, best) }.mean
            val pIc = BacktestReport.ic(test, hz) { combined(it, prior) }.mean
            if (tIc.isFinite()) oosTuned += tIc
            if (pIc.isFinite()) oosPrior += pIc
            sb.append(
                "| ${testDates.min()} … ${testDates.max()} | %.3f | %s | %.3f | %.3f |\n".format(
                    trainIc,
                    keys.joinToString("/") {
                        "%.1f".format(best.getValue(it))
                    },
                    tIc,
                    pIc,
                ),
            )
            start += 6
        }
        sb.append(
            "\n**Out-of-sample mean IC:** tuned %.3f vs prior %.3f over %d test windows.\n\n".format(
                oosTuned.average(),
                oosPrior.average(),
                oosTuned.size,
            ),
        )
        val finalW = candidates.maxBy { w -> BacktestReport.ic(obs, hz) { combined(it, w) }.mean.takeIf { m -> m.isFinite() } ?: -1.0 }
        val adopt = oosTuned.isNotEmpty() && oosTuned.average() > oosPrior.average()
        sb.append("Full-sample best weights: ${keys.joinToString(", ") { "$it %.1f".format(finalW.getValue(it)) }}.\n\n")
        sb.append(
            if (adopt) {
                "Recommendation: **adopt** (beats the priors out of sample). A proposed config was written next to this report.\n"
            } else {
                "Recommendation: **keep priors** (tuned weights did not beat them out of sample).\n"
            },
        )
        outDir.mkdirs()
        File(outDir, "tuning.md").writeText(sb.toString())
        if (adopt) {
            // Keep news + macro shares from the prior; distribute the rest per the tuned mix.
            fun rescale(w: Weights): Weights {
                val rest = 1.0 - w.news - w.macro
                return w.copy(
                    fundamentals = rest * finalW.getValue("fundamentals"),
                    insider = rest * finalW.getValue("insider"),
                    ownership = rest * finalW.getValue("ownership"),
                    regime = rest * finalW.getValue("regime"),
                )
            }
            val proposed =
                config.copy(
                    version = "v1-backtest-${LocalDate.now()}",
                    note =
                        "Weights tuned walk-forward on Nifty 200 history (fundamentals/insider/ownership/regime); " +
                            "news & macro shares unchanged. See docs/backtest.",
                    long = config.long.copy(weights = rescale(config.long.weights)),
                    swing = config.swing.copy(weights = rescale(config.swing.weights)),
                )
            File(
                outDir,
                "scoring_config_proposed.json",
            ).writeText(Json { prettyPrint = true }.encodeToString(ScoringConfig.serializer(), proposed))
        }
        h.log("Tuning written: ${File(outDir, "tuning.md")}")
    }
}
