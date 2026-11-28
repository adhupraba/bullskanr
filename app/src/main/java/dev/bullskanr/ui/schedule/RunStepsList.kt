package dev.bullskanr.ui.schedule

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.width
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import dev.bullskanr.ui.theme.gainColor
import dev.bullskanr.ui.theme.isDark
import dev.bullskanr.ui.theme.lossColor

/** A run's log as ✓ / ⚠ / ✗ steps in plain words, with the raw log one tap away. */
@Composable
internal fun RunStepsList(
    log: String,
    modifier: Modifier = Modifier,
) {
    val steps = remember(log) { RunSteps.parse(log) }
    var raw by rememberSaveable { mutableStateOf(false) }
    Column(modifier, verticalArrangement = Arrangement.spacedBy(6.dp)) {
        steps.forEach { step ->
            Row {
                Text(
                    symbol(step.kind),
                    color = stepColor(step.kind),
                    fontWeight = FontWeight.Bold,
                    style = MaterialTheme.typography.bodyMedium,
                    modifier = Modifier.width(22.dp),
                )
                Text(step.text, style = MaterialTheme.typography.bodyMedium)
            }
        }
        TextButton(onClick = { raw = !raw }) { Text(if (raw) "Hide technical log" else "Show technical log") }
        if (raw) Text(log, fontFamily = FontFamily.Monospace, style = MaterialTheme.typography.bodySmall)
    }
}

private fun symbol(kind: StepKind) =
    when (kind) {
        StepKind.DONE -> "✓"
        StepKind.WARNING -> "⚠"
        StepKind.FAILED -> "✗"
        StepKind.INFO -> "•"
    }

@Composable
private fun stepColor(kind: StepKind): Color =
    when (kind) {
        StepKind.DONE -> gainColor()
        StepKind.WARNING -> if (isDark()) Color(0xFFFFB74D) else Color(0xFFB45309)
        StepKind.FAILED -> lossColor()
        StepKind.INFO -> MaterialTheme.colorScheme.onSurfaceVariant
    }
