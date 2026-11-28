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
    Row(verticalAlignment = Alignment.CenterVertically) {
        Text("Reading time per scheduled run (min)", Modifier.weight(1f), style = MaterialTheme.typography.bodyMedium)
        OutlinedTextField(
            budget,
            {
                budget = it
                it.toIntOrNull()?.let(deviceActions::setTagBudget)
            },
            singleLine = true,
            modifier = Modifier.width(90.dp),
        )
    }
    Hint("Most important stories are read first. Anything left is read by the next run or while charging; nothing is skipped.")
}
