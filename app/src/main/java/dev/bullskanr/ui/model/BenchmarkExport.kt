package dev.bullskanr.ui.model

import dev.bullskanr.eval.GoldReport
import dev.bullskanr.lab.LabRow
import dev.bullskanr.ml.tagger.EventType
import dev.bullskanr.ml.tagger.TagOutcome
import dev.bullskanr.ml.tagger.TagParse
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/** Benchmark results as JSON files next to the models folder (pull them with `adb pull`). */
internal object BenchmarkExport {
    /** A new file named like "lab-results-20261127-180412.json". */
    fun file(
        dir: File?,
        prefix: String,
    ): File = File(dir, "$prefix-${SimpleDateFormat("yyyyMMdd-HHmmss", Locale.US).format(Date())}.json")

    /** Gold-set report: metrics plus one entry per company and per macro item. */
    fun goldJson(
        r: GoldReport,
        secs: Double,
        maxMinutes: Int? = null,
        deviceStart: String? = null,
        deviceEnd: String? = null,
    ): JsonObject =
        buildJsonObject {
            put("gold", r.goldVersion)
            put("model", r.model)
            put("seconds", secs)
            put("maxMinutes", maxMinutes)
            put("completed", r.company.size + r.macro.size)
            deviceStart?.let { put("deviceStart", it) }
            deviceEnd?.let { put("deviceEnd", it) }
            put("metrics", buildJsonObject { r.metrics().forEach { (k, v) -> put(k, if (v.isNaN()) null else v) } })
            put(
                "company",
                buildJsonArray {
                    r.company.forEach { o ->
                        add(
                            buildJsonObject {
                                put("id", o.item.id)
                                put("symbol", o.item.symbol)
                                put("title", o.item.title)
                                put("source", o.item.source)
                                put("expectedDirection", o.item.direction)
                                put("expectedEvent", o.item.event)
                                put("expectedMateriality", o.item.materiality)
                                put("about", o.item.about)
                                put("ok", o.ok)
                                put("sentiment", o.sentiment)
                                put("materiality", o.materiality)
                                put("event", o.event)
                                put("credibility", o.credibility)
                                put("ms", o.millis)
                                put("attempts", o.attempts)
                                put("prefillTps", o.prefillTps)
                                put("decodeTps", o.decodeTps)
                                put("ttftSec", o.ttftSec)
                                put("failure", o.failure)
                                put("raw", o.raw)
                            },
                        )
                    }
                },
            )
            put(
                "macro",
                buildJsonArray {
                    r.macro.forEach { o ->
                        add(
                            buildJsonObject {
                                put("id", o.item.id)
                                put("title", o.item.title)
                                put("ok", o.ok)
                                put("relevance", o.relevance)
                                put("persistence", o.persistence)
                                put("factors", buildJsonArray { o.factors.forEach { (f, d) -> add(JsonPrimitive("$f:$d")) } })
                                put("ms", o.millis)
                                put("failure", o.failure)
                                put("raw", o.raw)
                            },
                        )
                    }
                },
            )
        }

    /** One benchmark run: settings, device before/after, summary and every row with its raw model output. */
    fun resultsJson(state: OnDeviceState): JsonObject =
        buildJsonObject {
            put("run", state.runLabel)
            put("engine", (state.engine as? EngineStatus.Ready)?.description ?: "?")
            put("initSeconds", (state.engine as? EngineStatus.Ready)?.initSeconds ?: -1.0)
            put("constrainedJson", state.constrainedJson)
            put("reusePrefix", state.reusePrefix)
            put("totalSeconds", state.totalSeconds ?: -1.0)
            put("deviceStart", state.deviceAtStart.toString())
            put("deviceEnd", state.device.toString())
            put("summary", state.summary.toString())
            put(
                "rows",
                buildJsonArray {
                    state.rows.forEach { r ->
                        add(
                            buildJsonObject {
                                put("title", r.title)
                                put("source", r.source)
                                put("expectedSign", r.expectedSign?.let { JsonPrimitive(it) } ?: JsonPrimitive(null as Int?))
                                put("expectedEvent", r.expectedEvent?.wire)
                                put("sentiment", r.tag?.sentiment)
                                put("materiality", r.tag?.materiality)
                                put("event", r.tag?.eventType?.wire)
                                put("credibility", r.tag?.credibility)
                                put("summary", r.tag?.summary)
                                put("failure", r.failure)
                                put("ms", r.wallMillis)
                                put("attempts", r.attempts)
                                put("prefillTps", r.prefillTps)
                                put("decodeTps", r.decodeTps)
                                put("ttftSec", r.ttftSec)
                                put("raw", r.raw)
                            },
                        )
                    }
                },
            )
        }
}

/** One tagged benchmark item as a table row, with the expected answer when known. */
internal fun TagOutcome.toLabRow(
    sign: Int?,
    event: EventType?,
) = LabRow(
    title = input.title,
    source = input.source,
    expectedSign = sign,
    expectedEvent = event,
    tag = (parse as? TagParse.Ok)?.tag,
    failure = error ?: (parse as? TagParse.Failed)?.reason,
    wallMillis = gen?.wallMillis ?: 0,
    attempts = attempts,
    prefillTps = gen?.prefillTokensPerSec,
    decodeTps = gen?.decodeTokensPerSec,
    ttftSec = gen?.timeToFirstTokenSec,
    raw = raw,
)
