package dev.bullskanr.ui.schedule

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import dev.bullskanr.data.db.RunSummary
import dev.bullskanr.pipeline.ActiveModel
import dev.bullskanr.ui.components.ActiveModelLine
import dev.bullskanr.ui.components.Hint
import dev.bullskanr.ui.components.SectionCard
import dev.bullskanr.ui.format.formatDateTime
import dev.bullskanr.work.JobStatus

@Composable
internal fun BackgroundJobsCard(
    catchUp: JobStatus,
    watch: JobStatus,
    lastCatchUp: RunSummary?,
    lastWatch: RunSummary?,
    catchUpEnabled: Boolean,
    watchEnabled: Boolean,
    modifier: Modifier = Modifier,
) {
    SectionCard(title = "Background jobs", modifier = modifier) {
        JobLine(
            name = "Backlog reading while charging",
            status =
                when {
                    !catchUpEnabled -> {
                        "Off"
                    }

                    catchUp.running -> {
                        "Running now" + (catchUp.progress?.let { ": $it" } ?: "")
                    }

                    catchUp.nextAt != null && catchUp.nextAt!! > System.currentTimeMillis() -> {
                        "Next allowed after ${formatDateTime(catchUp.nextAt)}, once the phone is charging and left idle"
                    }

                    else -> {
                        "Waiting for the phone to be charging and left idle (screen off for a while, usually overnight)"
                    }
                },
            last = lastCatchUp?.let { r -> "Last: ${formatDateTime(r.startedAt)}, ${readSummary(r.status)}" },
            active = catchUp.running,
            model = catchUp.model.takeIf { catchUp.running },
        )
        HorizontalDivider(Modifier.padding(vertical = 4.dp))
        JobLine(
            name = "Hourly breaking-news check",
            status =
                when {
                    !watchEnabled -> "Off"
                    watch.running -> "Running now" + (watch.progress?.let { ": $it" } ?: "")
                    watch.nextAt != null -> "Next check around ${formatDateTime(watch.nextAt)}"
                    else -> "Scheduled every hour when online"
                },
            last = lastWatch?.let { r -> "Last time it found something: ${formatDateTime(r.startedAt)}, ${readSummary(r.status)}" },
            active = watch.running,
            model = watch.model.takeIf { watch.running },
        )
        Hint("Quiet hourly checks aren't logged, so Recent runs keeps your real analyses.")
    }
}

@Composable
internal fun JobLine(
    name: String,
    status: String,
    last: String?,
    active: Boolean,
    model: ActiveModel? = null,
) = Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
    Text(name, style = MaterialTheme.typography.titleSmall)
    Text(
        status,
        style = MaterialTheme.typography.bodyMedium,
        color = if (active) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurface,
    )
    model?.let { ActiveModelLine(it, Modifier.padding(top = 2.dp)) }
    last?.let { Hint(it) }
}

/** "OK · 3 stocks · 4 new stories · 37 read · 12 waiting · …" → "37 read, 12 waiting". */
internal fun readSummary(status: String): String {
    if (!status.startsWith("OK")) return status
    val parts = status.split(" · ")
    val read = parts.firstOrNull { it.endsWith(" read") }
    val waiting = parts.firstOrNull { it.endsWith(" waiting") }
    return listOfNotNull(read, waiting).joinToString(", ").ifEmpty { "nothing new" }
}
