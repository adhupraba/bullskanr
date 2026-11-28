package dev.bullskanr.ui.stocks

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.animateContentSize
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.unit.dp
import dev.bullskanr.R
import dev.bullskanr.ui.components.ActiveModelLine
import dev.bullskanr.ui.components.Hint
import dev.bullskanr.ui.format.formatAgo
import dev.bullskanr.ui.format.formatDateTime
import dev.bullskanr.ui.theme.Motion
import dev.bullskanr.ui.theme.animationsOff
import dev.bullskanr.work.RunStatus

@Composable
internal fun StatusStrip(
    status: RunStatus,
    lastRunAt: Long?,
    nextRunAt: Long,
    canRun: Boolean,
    onRun: () -> Unit,
    onStop: () -> Unit,
    modifier: Modifier = Modifier,
    problem: String? = null,
) {
    val off = animationsOff()
    Surface(
        shape = RoundedCornerShape(16.dp),
        color = MaterialTheme.colorScheme.surfaceContainer,
        // Grows and shrinks smoothly when a run starts or ends, or the model line appears.
        modifier = modifier.fillMaxWidth().animateContentSize(tween(if (off) 0 else Motion.MEDIUM, easing = Motion.EmphasizedDecelerate)),
    ) {
        if (status.running) {
            Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        Text(status.title, style = MaterialTheme.typography.titleSmall)
                        // Each step crossfades into the next instead of jumping.
                        AnimatedContent(
                            targetState = status.message ?: "Starting",
                            transitionSpec = {
                                if (off) {
                                    Motion.None
                                } else {
                                    fadeIn(tween(Motion.SHORT)) togetherWith
                                        fadeOut(tween(Motion.SHORT))
                                }
                            },
                            label = "runStep",
                        ) { Hint(it) }
                    }
                    TextButton(onClick = onStop) { Text("Stop") }
                }
                status.model?.let { ActiveModelLine(it) }
                LinearProgressIndicator(Modifier.fillMaxWidth())
            }
        } else {
            Row(Modifier.padding(start = 16.dp, end = 8.dp, top = 10.dp, bottom = 10.dp), verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text(lastRunAt?.let { "Analysed ${formatAgo(it)}" } ?: "Not analysed yet", style = MaterialTheme.typography.titleSmall)
                    problem?.let { Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error) }
                    Hint(if (nextRunAt > 0) "Next automatic run ${formatDateTime(nextRunAt)}" else "No automatic runs scheduled")
                }
                FilledTonalButton(onClick = onRun, enabled = canRun) {
                    Icon(painterResource(R.drawable.ic_play), null, Modifier.size(18.dp))
                    Spacer(Modifier.width(8.dp))
                    Text("Analyse now")
                }
            }
        }
    }
}
