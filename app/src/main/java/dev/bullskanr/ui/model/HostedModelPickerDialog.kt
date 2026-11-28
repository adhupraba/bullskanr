package dev.bullskanr.ui.model

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import dev.bullskanr.ui.components.Hint

private const val MODEL_SEARCH_THRESHOLD = 10
private val MODEL_LIST_MAX_HEIGHT = 420.dp

/** Modal picker displaying chat models fetched from the active hosted provider. */
@Composable
internal fun HostedModelPickerDialog(
    providerName: String,
    currentModel: String,
    models: List<String>,
    loading: Boolean,
    error: String?,
    onRetry: () -> Unit,
    onPick: (String) -> Unit,
    onDismiss: () -> Unit,
    modifier: Modifier = Modifier,
) {
    var filter by remember { mutableStateOf("") }
    AlertDialog(
        onDismissRequest = onDismiss,
        modifier = modifier,
        title = { Text("Models from $providerName") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                when {
                    loading -> {
                        LinearProgressIndicator(Modifier.fillMaxWidth())
                        Hint("Loading models…")
                    }

                    error != null -> {
                        Text(
                            "Couldn't load the model list: $error",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.error,
                        )
                        Hint("You can still type the model ID in the Model field.")
                    }

                    models.isEmpty() -> {
                        Hint("$providerName returned no chat models. Type the model ID in the Model field instead.")
                    }

                    else -> {
                        if (models.size > MODEL_SEARCH_THRESHOLD) {
                            OutlinedTextField(
                                value = filter,
                                onValueChange = { filter = it },
                                singleLine = true,
                                label = { Text("Search ${models.size} models") },
                                modifier = Modifier.fillMaxWidth(),
                            )
                        }
                        val shown =
                            remember(models, filter) {
                                models.filter { filter.isBlank() || it.contains(filter.trim(), ignoreCase = true) }
                            }
                        LazyColumn(Modifier.heightIn(max = MODEL_LIST_MAX_HEIGHT)) {
                            items(shown) { id ->
                                Text(
                                    id,
                                    style = MaterialTheme.typography.bodyMedium,
                                    fontWeight = if (id == currentModel) FontWeight.Bold else null,
                                    modifier =
                                        Modifier
                                            .fillMaxWidth()
                                            .clickable { onPick(id) }
                                            .padding(vertical = 10.dp),
                                )
                            }
                        }
                    }
                }
            }
        },
        confirmButton = {
            Row {
                if (error != null) TextButton(onClick = onRetry) { Text("Retry") }
                TextButton(onClick = onDismiss) { Text("Close") }
            }
        },
    )
}
