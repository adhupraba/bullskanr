package dev.bullskanr.lab

import dev.bullskanr.ml.tagger.EventType
import dev.bullskanr.ml.tagger.NewsTag
import kotlin.math.ceil

data class LabRow(
    val title: String,
    val source: String,
    val expectedSign: Int?, // null for live items (no ground truth)
    val expectedEvent: EventType?,
    val tag: NewsTag?,
    val failure: String?,
    val wallMillis: Long,
    val attempts: Int,
    val prefillTps: Double?,
    val decodeTps: Double?,
    val ttftSec: Double?,
    val raw: String,
)

data class LabSummary(
    val items: Int,
    val jsonOk: Int,
    val signCorrect: Int,
    val signScored: Int,
    val eventCorrect: Int,
    val eventScored: Int,
    val meanMs: Double,
    val p50Ms: Long,
    val p90Ms: Long,
    val meanPrefillTps: Double?,
    val meanDecodeTps: Double?,
    val retries: Int,
) {
    /** Estimated minutes of compute for the plan's daily load (~200 items for ~20 stocks). */
    val minutesPer200: Double get() = meanMs * 200 / 60_000.0
}

object LabMetrics {
    const val NEUTRAL_BAND = 0.2

    fun signOf(sentiment: Double): Int =
        when {
            sentiment > NEUTRAL_BAND -> 1
            sentiment < -NEUTRAL_BAND -> -1
            else -> 0
        }

    fun summarize(rows: List<LabRow>): LabSummary? {
        if (rows.isEmpty()) return null
        val ms = rows.map { it.wallMillis }.sorted()
        val ok = rows.filter { it.tag != null }
        val signRows = ok.filter { it.expectedSign != null }
        val eventRows = ok.filter { it.expectedEvent != null }
        return LabSummary(
            items = rows.size,
            jsonOk = ok.size,
            signCorrect = signRows.count { signOf(it.tag!!.sentiment) == it.expectedSign },
            signScored = signRows.size,
            eventCorrect = eventRows.count { it.tag!!.eventType == it.expectedEvent },
            eventScored = eventRows.size,
            meanMs = ms.average(),
            p50Ms = percentile(ms, 0.5),
            p90Ms = percentile(ms, 0.9),
            meanPrefillTps = rows.mapNotNull { it.prefillTps }.takeIf { it.isNotEmpty() }?.average(),
            meanDecodeTps = rows.mapNotNull { it.decodeTps }.takeIf { it.isNotEmpty() }?.average(),
            retries = rows.count { it.attempts > 1 },
        )
    }

    /** Nearest-rank percentile on a sorted list. */
    fun percentile(
        sorted: List<Long>,
        p: Double,
    ): Long {
        if (sorted.isEmpty()) return 0
        val rank = ceil(p * sorted.size).toInt().coerceIn(1, sorted.size)
        return sorted[rank - 1]
    }
}
