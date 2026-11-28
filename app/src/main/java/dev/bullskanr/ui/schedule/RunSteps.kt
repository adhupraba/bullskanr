package dev.bullskanr.ui.schedule

/** How a run step went. */
enum class StepKind { DONE, WARNING, FAILED, INFO }

/** One readable step of a run ("Read 25 stories, 2 couldn't be read"). */
data class RunStep(
    val kind: StepKind,
    val text: String,
)

/**
 * Turns a run's raw log (written by AnalysisPipeline and its helpers) into plain-language steps with a status.
 * Lines it doesn't recognise are kept as they are, so nothing is hidden. Pure, so it is unit-tested directly.
 */
object RunSteps {
    private val history = Regex("""^(Price|Index) history: \+(\d+) days \((\d+) still missing\)""")
    private val news = Regex("""^News: (\d+) new items → (\d+) new stories \((\d+) market-wide, (\d+) filings\)""")
    private val hostedModel = Regex("""^Model: (.+?) · queue (\d+) · batches of \d+""")
    private val phoneModel = Regex("""^Model: (.+?), init [\d.]+s · queue (\d+)""")
    private val stopped = Regex("""^Hosted model stopped \((\w+)\): (.*)""")
    private val tagging = Regex("""^Tagging: (\d+) read, (\d+) gave up, (\d+) waiting""")
    private val watch = Regex("""^Watch: (\d+) new stories, (\d+) breaking""")
    private val signals = Regex("""^Signals: \{(.*)\}""")
    private val sector = Regex("""^(\S+): sector (.+?) → \S+""")
    private val unparsed = Regex("""^(\S+): could not parse""")
    private val remaining = Regex("""^Reading the remaining (\d+) on the phone""")

    fun parse(log: String): List<RunStep> {
        val steps = mutableListOf<RunStep>()
        var historyAt = -1
        var historySummary = mutableListOf<String>()
        var historyOk = true
        for (raw in log.lines()) {
            val line = raw.trim()
            if (line.isEmpty() || raw.startsWith("\t") || line.startsWith("at ") || line.startsWith("Caused by")) continue
            history.find(line)?.let { m ->
                val (what, added, missing) = m.destructured
                if (historyAt < 0) {
                    historyAt = steps.size
                    steps += RunStep(StepKind.DONE, "")
                }
                if (added != "0") historySummary += "+$added days of ${what.lowercase()} data"
                if (missing != "0") {
                    historyOk = false
                    historySummary += "$missing days of ${what.lowercase()} data still to fetch"
                }
                val text =
                    if (historySummary.isEmpty()) {
                        "Market prices up to date"
                    } else {
                        "Market prices: " +
                            historySummary.joinToString(", ")
                    }
                steps[historyAt] = RunStep(if (historyOk) StepKind.DONE else StepKind.INFO, text)
                continue
            }
            steps += step(line) ?: continue
        }
        return steps
    }

    /** One log line as a step, or null for lines folded into others. */
    private fun step(line: String): RunStep? {
        news.find(line)?.let { m ->
            val (_, stories, market, filings) = m.destructured
            return if (stories == "0") {
                RunStep(StepKind.DONE, "Fetched news: nothing new")
            } else {
                RunStep(StepKind.DONE, "Fetched news: $stories new stories ($market market-wide, $filings filings)")
            }
        }
        phoneModel.find(line)?.let { m ->
            return RunStep(StepKind.DONE, "Reading ${m.groupValues[2]} stories on the phone (${phoneName(m.groupValues[1])})")
        }
        hostedModel.find(line)?.let { m -> return RunStep(StepKind.DONE, "Reading ${m.groupValues[2]} stories with ${m.groupValues[1]}") }
        stopped.find(line)?.let { m ->
            val why =
                when (m.groupValues[1]) {
                    "quota" -> "its usage ran out"
                    "auth" -> "it rejected the key"
                    else -> "it kept rate-limiting"
                }
            return RunStep(StepKind.WARNING, "Hosted model stopped: $why (${m.groupValues[2].shorten()})")
        }
        remaining.find(line)?.let { m -> return RunStep(StepKind.INFO, "Switched to the phone for the remaining ${m.groupValues[1]}") }
        tagging.find(line)?.let { m ->
            val (read, gaveUp, waiting) = m.destructured
            val text =
                buildString {
                    append(if (read == "1") "Read 1 story" else "Read $read stories")
                    if (gaveUp != "0") append(", $gaveUp couldn't be read")
                    if (waiting != "0") append(", $waiting left for the next run")
                }
            return RunStep(if (gaveUp == "0") StepKind.DONE else StepKind.WARNING, text)
        }
        watch.find(line)?.let { m ->
            return RunStep(StepKind.DONE, "Checked headlines: ${m.groupValues[1]} new, ${m.groupValues[2]} breaking")
        }
        signals.find(line)?.let { m ->
            val verdicts =
                m.groupValues[1].split(", ").filter { it.isNotBlank() }.joinToString(", ") { pair ->
                    val (symbol, action) = pair.split("=", limit = 2).let { it[0] to it.getOrElse(1) { "" } }
                    "$symbol ${action.lowercase().replaceFirstChar { it.uppercase() }}"
                }
            return RunStep(StepKind.DONE, "Verdicts: $verdicts")
        }
        sector.find(line)?.let { m -> return RunStep(StepKind.DONE, "${m.groupValues[1]}: sector set to ${m.groupValues[2]}") }
        unparsed.find(line)?.let { m -> return RunStep(StepKind.WARNING, "${m.groupValues[1]}: couldn't read a results file") }
        return when {
            line.startsWith("FII/DII flows:") -> {
                if (line.endsWith(" rows")) {
                    RunStep(StepKind.DONE, "Foreign and domestic fund flows updated")
                } else {
                    RunStep(StepKind.WARNING, "Fund flows not available: ${line.removePrefix("FII/DII flows:").trim().shorten()}")
                }
            }

            line.startsWith("bhavcopy ") || line.startsWith("indices ") -> {
                RunStep(StepKind.WARNING, "Some market data wasn't available (${line.shorten()})")
            }

            line.startsWith("feed:") -> {
                RunStep(StepKind.WARNING, "News feed problem: ${line.removePrefix("feed:").trim().shorten()}")
            }

            line.startsWith("⚠") -> {
                RunStep(StepKind.WARNING, line.removePrefix("⚠").trim())
            }

            line.startsWith("✗") -> {
                RunStep(StepKind.FAILED, "Run failed: " + line.removePrefix("✗").trim().shorten())
            }

            line.startsWith("Batch failed") -> {
                RunStep(StepKind.WARNING, "A batch of stories failed: ${line.substringAfter(": ").shorten()}")
            }

            line.startsWith("Hosted model not set up") -> {
                RunStep(StepKind.WARNING, line.replace(" (", ": ").removeSuffix(")"))
            }

            line == "Tagging time budget reached" -> {
                RunStep(StepKind.INFO, "Reading time ran out; the rest waits for the next run")
            }

            line.startsWith("Tagging skipped") -> {
                RunStep(StepKind.WARNING, "News not read: no on-device model installed")
            }

            line == "No stocks in watchlist" -> {
                RunStep(StepKind.INFO, "No stocks to analyse")
            }

            else -> {
                RunStep(StepKind.INFO, line)
            }
        }
    }

    /** "gemma-4-E4B-it-gpu.litertlm · GPU" → "gemma-4-E4B-it-gpu, GPU". */
    private fun phoneName(description: String) = description.replace(".litertlm", "").replace(" · ", ", ")

    private const val MESSAGE_CHARS = 90

    /** Error excerpts: at most [MESSAGE_CHARS], cut at a word with "…" so they don't end mid-punctuation. */
    private fun String.shorten(): String {
        if (length <= MESSAGE_CHARS) return this
        return take(MESSAGE_CHARS).substringBeforeLast(' ').trimEnd(',', ';', ':', '.', ' ') + "…"
    }
}
