package dev.bullskanr.tools

import dev.bullskanr.domain.engine.ScoringConfig
import java.io.File
import java.time.LocalDate

/**
 * Usage (from the repo root):
 *   ./gradlew :tools:run --args="download"            # ~1–2 h first time, cached afterwards
 *   ./gradlew :tools:run --args="backtest"            # report → docs/backtest/report.md
 *   ./gradlew :tools:run --args="tune"                # walk-forward weights → docs/backtest/tuning.md + proposed config
 */
fun main(args: Array<String>) {
    val cmd = args.firstOrNull() ?: "help"
    val from = args.getOrNull(1)?.let(LocalDate::parse) ?: LocalDate.of(2023, 12, 1)
    val to = args.getOrNull(2)?.let(LocalDate::parse) ?: LocalDate.now().minusDays(1)
    val h = History()
    val universe = h.universe(extra = listOf("INFY", "RELIANCE", "HDFCBANK"))
    val config = ScoringConfig.loadDefault()
    when (cmd) {
        "download" -> {
            h.downloadAll(universe, from, to)
        }

        "backtest" -> {
            val obs = Backtest(h, config).build(universe, from, to)
            BacktestReport.write(obs, File("docs/backtest/report.md"), "\nConfig: ${config.version}\n")
            h.log("Report written: docs/backtest/report.md (${obs.size} observations)")
        }

        "tune" -> {
            val obs = Backtest(h, config).build(universe, from, to)
            Tuner(h, config).run(obs, File("docs/backtest"))
        }

        else -> {
            println("commands: download | backtest | tune   [from yyyy-mm-dd] [to yyyy-mm-dd]")
        }
    }
}
