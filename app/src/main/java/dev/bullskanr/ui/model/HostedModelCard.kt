package dev.bullskanr.ui.model

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExposedDropdownMenuAnchorType
import androidx.compose.material3.ExposedDropdownMenuBox
import androidx.compose.material3.ExposedDropdownMenuDefaults
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.SegmentedButton
import androidx.compose.material3.SegmentedButtonDefaults
import androidx.compose.material3.SingleChoiceSegmentedButtonRow
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import dev.bullskanr.ml.engine.Providers
import dev.bullskanr.ml.engine.ReasoningEffort
import dev.bullskanr.ui.components.Hint
import dev.bullskanr.ui.components.SectionCard
import dev.bullskanr.ui.theme.gainColor
import java.time.LocalDate
import java.time.ZoneId

// ───────────────────────── hosted model ─────────────────────────

@Composable
internal fun WhereCard(
    h: HostedState,
    actions: HostedModelActions,
) = SectionCard(title = "Where news is read") {
    SingleChoiceSegmentedButtonRow(Modifier.fillMaxWidth()) {
        listOf("ON_DEVICE" to "On this phone", "HOSTED" to "Hosted model").forEachIndexed { i, (k, label) ->
            SegmentedButton(
                selected = h.mode == k,
                onClick = { actions.setLlmMode(k) },
                shape = SegmentedButtonDefaults.itemShape(i, 2),
            ) { Text(label) }
        }
    }
    Hint(
        if (h.mode == "HOSTED") {
            "News headlines are sent to your provider to be read. Your holdings, prices and buy/sell decisions never leave this phone."
        } else {
            "Reads news on the phone: private and free, but slow, and the phone gets warm on large backlogs."
        },
    )
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun HostedCard(
    h: HostedState,
    actions: HostedModelActions,
) {
    val preset =
        Providers
            .byId(h.providerId)
    // Text fields own their text while typing; keying them on the saved value made a stale state emission
    // reset the field mid-typing and drop characters. Re-read only when the provider changes.
    var account by remember { mutableStateOf(h.accountId) }
    var baseUrl by remember { mutableStateOf(h.baseUrl) }
    var model by remember(h.providerId) { mutableStateOf(h.model) }
    var key by remember(h.providerId) { mutableStateOf("") }
    // IDs and URLs must reach the provider exactly as typed: no autocorrect or auto-space after "." (gpt-4.1).
    val idKeyboard =
        KeyboardOptions(
            autoCorrectEnabled = false,
            keyboardType = KeyboardType.Uri,
        )
    var picking by remember { mutableStateOf(false) }
    SectionCard(title = "Hosted model (OpenAI-compatible)") {
        Text("Provider", style = MaterialTheme.typography.titleSmall)
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Providers.all.forEach { p ->
                FilterChip(selected = p.id == h.providerId, onClick = { actions.setProvider(p.id) }, label = { Text(p.name) })
            }
        }
        Hint(preset.note)
        if (h.providersWithKey.isNotEmpty()) {
            Hint(
                "Keys saved for: " +
                    Providers.all
                        .filter { it.id in h.providersWithKey }
                        .joinToString(", ") { it.name },
            )
        }

        if (preset.needsAccountId) {
            OutlinedTextField(
                account,
                {
                    account = it
                    actions.setAccountId(it)
                },
                singleLine = true,
                keyboardOptions = idKeyboard,
                label = { Text("${preset.name.substringBefore(' ')} account ID") },
                modifier = Modifier.fillMaxWidth(),
                supportingText = { Text("Shown in your Cloudflare dashboard URL and on the Workers AI page") },
            )
        }
        if (preset.id ==
            "custom"
        ) {
            OutlinedTextField(
                baseUrl,
                {
                    baseUrl = it
                    actions.setBaseUrl(it)
                },
                singleLine = true,
                keyboardOptions = idKeyboard,
                label = { Text("Base URL") },
                placeholder = { Text("https://example.com/v1") },
                modifier = Modifier.fillMaxWidth(),
            )
        }

        OutlinedTextField(
            model,
            {
                model = it
                actions.setHostedModel(it)
            },
            singleLine = true,
            keyboardOptions = idKeyboard,
            label = { Text("Model") },
            placeholder = { Text(preset.defaultModel.ifBlank { "model id" }) },
            modifier = Modifier.fillMaxWidth(),
            supportingText = {
                Text(
                    if (preset.defaultModel.isNotBlank()) "Leave empty for ${preset.defaultModel}" else "Required for this provider",
                )
            },
        )
        if (h.hasKey) {
            TextButton(onClick = {
                actions.loadModelList()
                picking = true
            }) { Text("Pick from provider's model list") }
        }

        if (h.hasKey) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    "${preset.name} API key saved (encrypted on this phone)",
                    style = MaterialTheme.typography.bodyMedium,
                    modifier = Modifier.weight(1f),
                )
                TextButton(onClick = actions::clearKey) { Text("Replace") }
            }
        } else {
            OutlinedTextField(
                key,
                { key = it },
                singleLine = true,
                label = { Text("${preset.name} API key") },
                modifier = Modifier.fillMaxWidth(),
                // Password keyboard: the IME must not learn or suggest the key.
                keyboardOptions =
                    KeyboardOptions(
                        autoCorrectEnabled = false,
                        keyboardType = KeyboardType.Password,
                    ),
                visualTransformation =
                    androidx.compose.ui.text.input
                        .PasswordVisualTransformation(),
                supportingText = { Text("Stored encrypted with the phone's secure hardware; never shown again or backed up") },
            )
            Button(onClick = {
                actions.saveKey(key)
                key = ""
            }, enabled = key.isNotBlank()) { Text("Save key") }
        }

        Row(verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text("Fall back to the phone", style = MaterialTheme.typography.bodyMedium)
                Hint("If the provider fails or the free quota runs out, the phone model reads the rest")
            }
            Switch(h.fallbackToLocal, actions::setFallback)
        }

        h.missing?.let { Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error) }
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Button(
                onClick = actions::testConnection,
                enabled = h.missing == null && !h.testing,
            ) { Text(if (h.testing) "Testing…" else "Test connection") }
        }
        if (h.testing) LinearProgressIndicator(Modifier.fillMaxWidth())
        h.testResult?.let {
            Text(
                it,
                style = MaterialTheme.typography.bodySmall,
                color =
                    when (h.testOk) {
                        true -> gainColor()
                        false -> MaterialTheme.colorScheme.error
                        null -> MaterialTheme.colorScheme.onSurfaceVariant
                    },
            )
        }

        h.usage?.let { u ->
            val today =
                LocalDate
                    .now(ZoneId.of("Asia/Kolkata"))
                    .toString()
            if (u.day == today && u.requestsDay > 0) {
                HorizontalDivider(Modifier.padding(vertical = 4.dp))
                Text("Usage", style = MaterialTheme.typography.titleSmall)
                Hint(
                    "Today: ${u.requestsDay} requests, %,d tokens in, %,d out. This month: %,d in, %,d out.".format(
                        u.dayIn,
                        u.dayOut,
                        u.monthIn,
                        u.monthOut,
                    ),
                )
                if (preset.id == "cloudflare" && (h.model.isBlank() || h.model == "@cf/openai/gpt-oss-120b")) {
                    val neurons = u.dayIn * 31_818.0 / 1e6 + u.dayOut * 68_182.0 / 1e6
                    Hint("About %,.0f of today's 10,000 free neurons used (resets 05:30 IST).".format(neurons))
                }
            }
        }
    }
    if (picking) {
        var filter by remember { mutableStateOf("") }
        AlertDialog(
            onDismissRequest = { picking = false },
            title = { Text("Models from ${preset.name}") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    when {
                        h.modelsLoading -> {
                            LinearProgressIndicator(Modifier.fillMaxWidth())
                            Hint("Loading models…")
                        }

                        h.modelsError != null -> {
                            Text(
                                "Couldn't load the model list: ${h.modelsError}",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.error,
                            )
                            Hint("You can still type the model ID in the Model field.")
                        }

                        h.models.isEmpty() -> {
                            Hint("${preset.name} returned no chat models. Type the model ID in the Model field instead.")
                        }

                        else -> {
                            if (h.models.size > 10) {
                                OutlinedTextField(
                                    filter,
                                    { filter = it },
                                    singleLine = true,
                                    label = { Text("Search ${h.models.size} models") },
                                    modifier = Modifier.fillMaxWidth(),
                                )
                            }
                            val shown = h.models.filter { filter.isBlank() || it.contains(filter.trim(), ignoreCase = true) }
                            LazyColumn(Modifier.heightIn(max = 420.dp)) {
                                items(shown) { id ->
                                    Text(
                                        id,
                                        style = MaterialTheme.typography.bodyMedium,
                                        fontWeight = if (id == h.model) FontWeight.Bold else null,
                                        modifier =
                                            Modifier
                                                .fillMaxWidth()
                                                .clickable {
                                                    model = id
                                                    actions.setHostedModel(id)
                                                    picking = false
                                                }.padding(vertical = 10.dp),
                                    )
                                }
                            }
                        }
                    }
                }
            },
            confirmButton = {
                Row {
                    if (h.modelsError != null) TextButton(onClick = actions::loadModelList) { Text("Retry") }
                    TextButton(onClick = { picking = false }) { Text("Close") }
                }
            },
        )
    }
}

@Composable
internal fun ReasoningDropdown(
    current: String,
    onPick: (String) -> Unit,
) {
    var expanded by remember { mutableStateOf(false) }
    val selected =
        ReasoningEffort
            .from(current)
    ExposedDropdownMenuBox(expanded = expanded, onExpandedChange = { expanded = it }) {
        OutlinedTextField(
            value = selected.label,
            onValueChange = {},
            readOnly = true,
            singleLine = true,
            label = { Text("Reasoning effort") },
            trailingIcon = {
                ExposedDropdownMenuDefaults
                    .TrailingIcon(expanded)
            },
            supportingText = {
                Text(
                    "Higher effort can help with tricky calls such as world events, but is slower and uses more tokens. Levels a model doesn't support fall back to the provider default.",
                )
            },
            modifier =
                Modifier
                    .fillMaxWidth()
                    .menuAnchor(ExposedDropdownMenuAnchorType.PrimaryNotEditable),
        )
        DropdownMenu(
            expanded = expanded,
            onDismissRequest = { expanded = false },
            modifier = Modifier.exposedDropdownSize(),
        ) {
            ReasoningEffort.entries.forEach { e ->
                DropdownMenuItem(
                    text = { Text(e.label) },
                    onClick = {
                        onPick(e.name)
                        expanded = false
                    },
                )
            }
        }
    }
}
