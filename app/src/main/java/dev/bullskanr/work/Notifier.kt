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
import dev.bullskanr.pipeline.ActiveModel
import dev.bullskanr.pipeline.AnalysisPipeline
import dev.bullskanr.pipeline.RunMode
import dev.bullskanr.pipeline.RunReport

object Notifier {
    const val PROGRESS_ID = 2001
    private const val RESULT_ID = 2002
    private const val CH_PROGRESS = "progress"
    private const val CH_SIGNALS = "signals"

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
        .build()

    /** FULL runs always report; background runs only when something changed or an alert fired. */
    fun result(
        context: Context,
        r: RunReport,
    ) {
        if (r.mode != RunMode.FULL && r.changes.isEmpty() && r.alerts.isEmpty()) return
        val title =
            when {
                r.alerts.isNotEmpty() -> "Event alert: " + r.alerts.joinToString(", ") { it.symbol }.take(80)
                r.changes.isNotEmpty() -> r.changes.joinToString(", ") { "${it.symbol} → ${AnalysisPipeline.actionLabel(it.to)}" }
                else -> "No changes · ${r.stocks} stocks checked"
            }
        val body =
            buildString {
                r.alerts.take(4).forEach { append(it.text).append('\n') }
                if (r.signals.isNotEmpty()) {
                    append(
                        r.signals.entries.joinToString(" · ") { "${it.key}: ${AnalysisPipeline.actionLabel(it.value)}" },
                    )
                }
                if (r.mode == RunMode.FULL) {
                    append("\n${r.newStories} new stories, ${r.tagged} read on-device")
                    if (r.untaggedLeft > 0) append(", ${r.untaggedLeft} waiting (read while charging)")
                    if (r.newFilings > 0) append(", ${r.newFilings} new results")
                }
                if (r.errors.isNotEmpty()) append("\n⚠ ${r.errors.size} source warnings (see Schedule → run log)")
            }.trim()
        post(
            context,
            NotificationCompat
                .Builder(context, CH_SIGNALS)
                .setSmallIcon(R.drawable.ic_stat)
                .setContentTitle(title)
                .setContentText(body.lineSequence().first())
                .setStyle(NotificationCompat.BigTextStyle().bigText(body))
                .setContentIntent(openApp(context))
                .setAutoCancel(true)
                .build(),
        )
    }

    fun failure(
        context: Context,
        msg: String,
    ) = post(
        context,
        NotificationCompat
            .Builder(context, CH_SIGNALS)
            .setSmallIcon(R.drawable.ic_stat)
            .setContentTitle("Analysis failed")
            .setContentText(msg.take(200))
            .setContentIntent(openApp(context))
            .setAutoCancel(true)
            .build(),
    )

    private fun post(
        context: Context,
        n: Notification,
    ) {
        val nm = NotificationManagerCompat.from(context)
        if (nm.areNotificationsEnabled()) runCatching { nm.notify(RESULT_ID, n) }
    }
}
