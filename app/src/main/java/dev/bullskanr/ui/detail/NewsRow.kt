package dev.bullskanr.ui.detail

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.ReadOnlyComposable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import dev.bullskanr.data.db.StorySummary
import dev.bullskanr.data.db.countsInAnalysis
import dev.bullskanr.ui.format.eventLabel
import dev.bullskanr.ui.format.formatAgo
import dev.bullskanr.ui.format.impactLabel
import dev.bullskanr.ui.theme.gainColor
import dev.bullskanr.ui.theme.lossColor

private val newsRowShape = RoundedCornerShape(8.dp)

/**
 * One story as a compact row: a tone bar on the left (green, red, or grey), the headline,
 * where and when it was published, and a tag only when the model found something worth saying.
 */
@Composable
internal fun NewsRow(
    item: NewsRowUi,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val story = item.story
    val barColor = toneColor(item)
    Column(
        modifier
            .fillMaxWidth()
            .clip(newsRowShape)
            .clickable(onClick = onClick)
            .padding(vertical = 10.dp)
            .drawBehind {
                val w = 3.dp.toPx()
                val r = 2.dp.toPx()
                drawRoundRect(barColor, Offset.Zero, Size(w, size.height), CornerRadius(r, r))
            }.padding(start = 15.dp),
        verticalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        Text(story.title, style = MaterialTheme.typography.bodyMedium, maxLines = 2, overflow = TextOverflow.Ellipsis)
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            val muted = MaterialTheme.colorScheme.onSurfaceVariant
            Text(
                item.outlet,
                style = MaterialTheme.typography.labelMedium,
                color = muted,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f, fill = false),
            )
            if (story.coverage > 1) {
                Text(
                    "${story.coverage} outlets",
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.primary,
                )
            }
            Text(formatAgo(story.lastSeen), style = MaterialTheme.typography.labelMedium, color = muted)
        }
        item.tag?.let { tag ->
            Text(
                tag,
                style = MaterialTheme.typography.bodySmall,
                color = toneTextColor(item.tone),
            )
        }
    }
}

/** Green for good news, red for bad, grey for neutral or not read; stronger the more it matters. */
@Composable
@ReadOnlyComposable
private fun toneColor(item: NewsRowUi): Color {
    if (!item.read) return MaterialTheme.colorScheme.outlineVariant
    val base =
        when (item.tone) {
            StoryTone.POSITIVE -> gainColor()
            StoryTone.NEGATIVE -> lossColor()
            StoryTone.NEUTRAL -> MaterialTheme.colorScheme.outline
        }
    return base.copy(alpha = item.toneAlpha)
}

@Composable
@ReadOnlyComposable
private fun toneTextColor(tone: StoryTone): Color =
    when (tone) {
        StoryTone.POSITIVE -> gainColor()
        StoryTone.NEGATIVE -> lossColor()
        StoryTone.NEUTRAL -> MaterialTheme.colorScheme.onSurfaceVariant
    }

/**
 * What the model concluded, in plain words ("Negative, regulatory, high impact"), or null when there's nothing
 * to add (a neutral, low-impact story). Unread and routine stories say why they don't count.
 */
internal fun storyTag(
    story: StorySummary,
    now: Long = story.lastSeen,
): String? {
    val sentiment = story.sentiment ?: 0.0
    return when {
        story.taggedAt == null -> {
            when {
                !NewsSelection.isWaiting(story, now) -> "Older than ${NewsSelection.WAITING_WINDOW_DAYS} days, not read"
                story.tagError != null -> "Couldn't be read yet, will retry"
                else -> "Not read yet"
            }
        }

        story.taggedBy == "rule" -> {
            "Routine paperwork, no effect"
        }

        story.taggedBy == "fallback" -> {
            "Couldn't be read, counted as neutral"
        }

        !story.countsInAnalysis() -> {
            "Only one lesser-known outlet so far; counts once another reports it"
        }

        else -> {
            val tone =
                when {
                    sentiment > NewsSelection.TONE_THRESHOLD -> "Positive"
                    sentiment < -NewsSelection.TONE_THRESHOLD -> "Negative"
                    else -> null
                }
            val event = eventLabel(story.eventType).takeIf { it != "General" }
            val impact = impactLabel(story.materiality).takeIf { it.isNotBlank() && it != "Low impact" }
            listOfNotNull(tone, event, impact)
                .mapIndexed { i, part -> if (i == 0) part else part.replaceFirstChar { it.lowercase() } }
                .joinToString(", ")
                .ifEmpty { null }
        }
    }
}
