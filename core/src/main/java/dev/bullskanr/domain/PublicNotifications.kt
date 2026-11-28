package dev.bullskanr.domain

/** Generic lock-screen notification copy that never exposes stock symbols, verdicts, holdings, or counts. */
data class PublicNotificationCopy(
    val title: String,
    val text: String,
)

/** Chooses redacted lock-screen notification copy so sensitive portfolio or signal details stay private. */
object PublicNotifications {
    const val TITLE = "BullSkanr"
    const val TEXT_PROGRESS = "Analysing stocks"
    const val TEXT_ALERT = "Alert"
    const val TEXT_FINISHED = "Analysis finished"
    const val TEXT_FAILED = "Analysis failed"

    /** Generic copy shown on a locked screen while any analysis run is in progress. */
    fun progress(): PublicNotificationCopy = PublicNotificationCopy(TITLE, TEXT_PROGRESS)

    /** Generic copy for a completed run, distinguishing urgent alerts without exposing symbols or counts. */
    fun result(hasAlerts: Boolean): PublicNotificationCopy = PublicNotificationCopy(TITLE, if (hasAlerts) TEXT_ALERT else TEXT_FINISHED)

    /** Generic copy when a run fails, hiding exception messages that could contain URLs or stock symbols. */
    fun failure(): PublicNotificationCopy = PublicNotificationCopy(TITLE, TEXT_FAILED)
}

/** Per-symbol alert notification payload before wrapping in Android's NotificationCompat. */
data class SymbolAlertGroup(
    val notificationId: Int,
    val symbol: String,
    val title: String,
    val previewText: String,
    val fullText: String,
    val publicCopy: PublicNotificationCopy,
)

/**
 * Notification ID slots and pure routing rules so run summaries, failures, and per-symbol alerts
 * never overwrite each other across runs.
 */
object NotificationSlots {
    const val PROGRESS_ID = 2001
    const val RESULT_ID = 2002

    /** Reserved by `ModelDownloadWorker` so analysis notifications stay disjoint from download progress. */
    const val MODEL_DOWNLOAD_ID = 2003
    const val FAILURE_ID = 2004
    const val ALERT_ID_BASE = 3000
    private const val ALERT_ID_MASK = 0x7FFF

    /** Stable notification ID for [symbol] in `[3000, 35767]`, disjoint from fixed status IDs. */
    fun alertId(symbol: String): Int = ALERT_ID_BASE + (symbol.hashCode() and ALERT_ID_MASK)

    /** Whether [RESULT_ID] should be posted (only FULL runs or runs with verdict changes). */
    fun shouldPostSummary(
        isFullRun: Boolean,
        hasChanges: Boolean,
    ): Boolean = isFullRun || hasChanges

    /**
     * Groups `(symbol, text)` alerts by symbol into separate per-symbol payloads, deduplicating identical
     * lines per symbol and attaching redacted lock-screen copy.
     */
    fun groupAlerts(alerts: List<Pair<String, String>>): List<SymbolAlertGroup> =
        alerts
            .groupBy({ it.first }, { it.second })
            .mapNotNull { (symbol, rawTexts) ->
                val texts = rawTexts.distinct()
                if (texts.isEmpty()) return@mapNotNull null
                val title = if (texts.size > 1) "Event alert: $symbol (${texts.size})" else "Event alert: $symbol"
                SymbolAlertGroup(
                    notificationId = alertId(symbol),
                    symbol = symbol,
                    title = title,
                    previewText = texts.first(),
                    fullText = texts.joinToString("\n"),
                    publicCopy = PublicNotifications.result(hasAlerts = true),
                )
            }
}
