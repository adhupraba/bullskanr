package dev.bullskanr.work

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import dev.bullskanr.MainActivity
import dev.bullskanr.R
import dev.bullskanr.domain.NotificationSlots
import dev.bullskanr.domain.PublicNotificationCopy
import dev.bullskanr.domain.PublicNotifications
import dev.bullskanr.domain.SymbolAlertGroup
import dev.bullskanr.pipeline.ActiveModel
import dev.bullskanr.pipeline.AnalysisPipeline
import dev.bullskanr.pipeline.RunMode
import dev.bullskanr.pipeline.RunReport

object Notifier {
    const val PROGRESS_ID = NotificationSlots.PROGRESS_ID
    private const val RESULT_ID = NotificationSlots.RESULT_ID
    private const val FAILURE_ID = NotificationSlots.FAILURE_ID
    private const val CH_PROGRESS = "progress"
    private const val CH_SIGNALS = "signals"

    internal fun alertId(symbol: String): Int = NotificationSlots.alertId(symbol)

    fun createChannels(context: Context) {
        val nm = context.getSystemService(NotificationManager::class.java)
        nm.createNotificationChannel(NotificationChannel(CH_PROGRESS, "Analysis progress", NotificationManager.IMPORTANCE_LOW))
        nm.createNotificationChannel(NotificationChannel(CH_SIGNALS, "Buy / sell / hold changes", NotificationManager.IMPORTANCE_DEFAULT))
    }

    private fun openApp(context: Context) =
        PendingIntent.getActivity(
            context,
            0,
            Intent(context, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP),
            PendingIntent.FLAG_IMMUTABLE,
        )

    /** Builds the ongoing foreground notification for an active analysis run. */
    fun progress(
        context: Context,
        mode: RunMode,
        text: String,
        model: ActiveModel? = null,
    ) = NotificationCompat
        .Builder(context, CH_PROGRESS)
        .setSmallIcon(R.drawable.ic_stat)
        .setContentTitle(
            when (mode) {
                RunMode.FULL -> "Analysing your stocks"
                RunMode.CATCH_UP -> "Reading news backlog (charging)"
                RunMode.WATCH -> "Checking breaking news"
                RunMode.FETCH -> "Fetching a new stock's data"
            },
        ).setContentText(text)
        // Shown in the notification header, so the model reading news is visible without opening the app.
        .setSubText(model?.let { (if (it.onPhone) "On phone · " else "") + it.name })
        .setStyle(
            NotificationCompat.BigTextStyle().bigText(
                listOfNotNull(
                    text,
                    model?.let {
                        "Model: ${it.name}"
                    },
                    model?.note,
                ).joinToString("\n"),
            ),
        ).setOngoing(true)
        .setOnlyAlertOnce(true)
        .setContentIntent(openApp(context))
        .applyPrivacy(context, CH_PROGRESS, PublicNotifications.progress())
        .build()

    /**
     * Posts each symbol's alerts under its own stable [alertId] so later runs or failures never overwrite
     * them, and updates [RESULT_ID] only for full runs or verdict changes.
     */
    fun result(
        context: Context,
        r: RunReport,
    ) {
        for (group in NotificationSlots.groupAlerts(r.alerts.map { it.symbol to it.text })) {
            post(context, group.notificationId, alertNotification(context, group))
        }
        if (NotificationSlots.shouldPostSummary(r.mode == RunMode.FULL, r.changes.isNotEmpty())) {
            post(context, RESULT_ID, summaryNotification(context, r))
        }
    }

    private fun alertNotification(
        context: Context,
        group: SymbolAlertGroup,
    ): Notification =
        NotificationCompat
            .Builder(context, CH_SIGNALS)
            .setSmallIcon(R.drawable.ic_stat)
            .setContentTitle(group.title)
            .setContentText(group.previewText)
            .setStyle(NotificationCompat.BigTextStyle().bigText(group.fullText))
            .setContentIntent(openApp(context))
            .setAutoCancel(true)
            .applyPrivacy(context, CH_SIGNALS, group.publicCopy)
            .build()

    private fun summaryNotification(
        context: Context,
        r: RunReport,
    ): Notification {
        val title =
            if (r.changes.isNotEmpty()) {
                r.changes.joinToString(", ") { "${it.symbol} → ${AnalysisPipeline.actionLabel(it.to)}" }
            } else {
                "No changes · ${r.stocks} stocks checked"
            }
        val body =
            buildString {
                if (r.signals.isNotEmpty()) {
                    append(
                        r.signals.entries.joinToString(" · ") { "${it.key}: ${AnalysisPipeline.actionLabel(it.value)}" },
                    )
                }
                if (r.mode == RunMode.FULL) {
                    append("\n${readSummaryLine(r)}")
                    if (r.untaggedLeft > 0) append(", ${r.untaggedLeft} waiting (read while charging)")
                    if (r.newFilings > 0) append(", ${r.newFilings} new results")
                }
                if (r.errors.isNotEmpty()) append("\n⚠ ${r.errors.size} source warnings (see Schedule → run log)")
            }.trim()
        return NotificationCompat
            .Builder(context, CH_SIGNALS)
            .setSmallIcon(R.drawable.ic_stat)
            .setContentTitle(title)
            .apply {
                if (body.isNotEmpty()) {
                    setContentText(body.lineSequence().first())
                    setStyle(NotificationCompat.BigTextStyle().bigText(body))
                }
            }.setContentIntent(openApp(context))
            .setAutoCancel(true)
            .applyPrivacy(context, CH_SIGNALS, PublicNotifications.result(hasAlerts = false))
            .build()
    }

    /** Formats the story-reading counts for a full run notification without assuming on-device execution. */
    internal fun readSummaryLine(r: RunReport): String =
        when {
            r.taggedHosted > 0 && r.taggedOnDevice > 0 -> {
                "${r.newStories} new stories, ${r.taggedHosted} via hosted, ${r.taggedOnDevice} on-device"
            }

            r.taggedHosted > 0 -> {
                "${r.newStories} new stories, ${r.taggedHosted} read via hosted model"
            }

            else -> {
                "${r.newStories} new stories, ${r.tagged} read on-device"
            }
        }

    /** Posts a notification when a full analysis run fails under [FAILURE_ID] so summaries and alerts stay intact. */
    fun failure(
        context: Context,
        msg: String,
    ) = post(
        context,
        FAILURE_ID,
        NotificationCompat
            .Builder(context, CH_SIGNALS)
            .setSmallIcon(R.drawable.ic_stat)
            .setContentTitle("Analysis failed")
            .setContentText(msg.take(200))
            .setContentIntent(openApp(context))
            .setAutoCancel(true)
            .applyPrivacy(context, CH_SIGNALS, PublicNotifications.failure())
            .build(),
    )

    /** Keeps sensitive verdicts and symbols off paired wearables and locked lock screens. */
    private fun NotificationCompat.Builder.applyPrivacy(
        context: Context,
        channelId: String,
        publicCopy: PublicNotificationCopy,
    ): NotificationCompat.Builder =
        setLocalOnly(true)
            .setVisibility(NotificationCompat.VISIBILITY_PRIVATE)
            .setPublicVersion(publicVersion(context, channelId, publicCopy))

    private fun publicVersion(
        context: Context,
        channelId: String,
        copy: PublicNotificationCopy,
    ): Notification =
        NotificationCompat
            .Builder(context, channelId)
            .setSmallIcon(R.drawable.ic_stat)
            .setContentTitle(copy.title)
            .setContentText(copy.text)
            .setLocalOnly(true)
            .build()

    private fun post(
        context: Context,
        id: Int,
        n: Notification,
    ) {
        val nm = NotificationManagerCompat.from(context)
        if (nm.areNotificationsEnabled()) runCatching { nm.notify(id, n) }
    }
}
