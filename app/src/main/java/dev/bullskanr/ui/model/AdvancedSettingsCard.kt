package dev.bullskanr.ui.model

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import dev.bullskanr.ml.engine.BackendChoice
import dev.bullskanr.ui.components.Hint
import dev.bullskanr.ui.components.SectionCard

/** The row that opens the Model tab's advanced part (fine-tuning and benchmarks); the basics stay above it. */
@Composable
internal fun AdvancedToggle(
    expanded: Boolean,
    onToggle: () -> Unit,
    modifier: Modifier = Modifier,
) = Row(
    modifier.fillMaxWidth().clickable(onClick = onToggle).padding(vertical = 12.dp),
    verticalAlignment = Alignment.CenterVertically,
) {
    Column(Modifier.weight(1f)) {
        Text("Advanced", style = MaterialTheme.typography.titleMedium)
        Hint("Reasoning effort, phone speed settings and benchmarks")
    }
    Text(
        if (expanded) "Hide" else "Show",
        style = MaterialTheme.typography.labelLarge,
        color = MaterialTheme.colorScheme.primary,
    )
}

/** Settings most people never need: hosted reasoning effort, GPU or CPU on the phone, and the reading time budget. */
@Composable
internal fun AdvancedSettingsCard(
    hosted: HostedState,
    device: OnDeviceState,
    hostedActions: HostedModelActions,
    deviceActions: OnDeviceModelActions,
    modifier: Modifier = Modifier,
) = SectionCard(modifier, title = "Advanced settings") {
    if (hosted.mode == "HOSTED") ReasoningDropdown(hosted.reasoningEffort, hostedActions::setReasoning)
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        Text("Phone model runs on", style = MaterialTheme.typography.bodyMedium)
        BackendChoice.entries.forEach { b ->
            FilterChip(selected = device.backend == b, onClick = { deviceActions.setBackend(b) }, label = { Text(b.name) })
        }
    }
    var budget by remember(device.tagBudgetMinutes) { mutableStateOf(device.tagBudgetMinutes.toString()) }
    // Only a value in range is saved, and an out-of-range one says so, so the field never shows a number that isn't
    // the saved one (UI-12).
    val typed = budget.trim().toIntOrNull()
    val inRange = typed != null && typed in MIN_BUDGET_MIN..MAX_BUDGET_MIN
    Row(verticalAlignment = Alignment.CenterVertically) {
        Text("Reading time per scheduled run (min)", Modifier.weight(1f), style = MaterialTheme.typography.bodyMedium)
        OutlinedTextField(
            budget,
            {
                budget = it
                it
                    .trim()
                    .toIntOrNull()
                    ?.takeIf { m -> m in MIN_BUDGET_MIN..MAX_BUDGET_MIN }
                    ?.let(deviceActions::setTagBudget)
            },
            singleLine = true,
            isError = !inRange,
            modifier = Modifier.width(90.dp),
        )
    }
    if (!inRange) {
        Text(
            "Use $MIN_BUDGET_MIN to $MAX_BUDGET_MIN minutes; ${device.tagBudgetMinutes} is saved.",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.error,
        )
    }
    Hint("Most important stories are read first. Anything left is read by the next run or while charging; nothing is skipped.")
}

/** Same range the setting is clamped to in [OnDeviceModelViewModel.setTagBudget]. */
private const val MIN_BUDGET_MIN = 1
private const val MAX_BUDGET_MIN = 120
