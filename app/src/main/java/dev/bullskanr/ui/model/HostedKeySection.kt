package dev.bullskanr.ui.model

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import dev.bullskanr.ui.theme.Dimens

/**
 * API key section inside [HostedCard].
 *
 * When a key is already saved, "Replace" opens the key entry field while leaving the stored key
 * untouched until a new key is saved, and "Remove" requires explicit confirmation before deleting.
 */
@Composable
internal fun HostedKeySection(
    providerId: String,
    providerName: String,
    hasKey: Boolean,
    onSaveKey: (String) -> Unit,
    onClearKey: () -> Unit,
    modifier: Modifier = Modifier,
) {
    var key by remember(providerId) { mutableStateOf("") }
    // Keyed on both providerId and hasKey so switching providers or losing a key resets edit/dialog state.
    var replacingKey by remember(providerId, hasKey) { mutableStateOf(false) }
    var confirmRemove by remember(providerId, hasKey) { mutableStateOf(false) }

    Column(modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(Dimens.cardGap)) {
        if (hasKey && !replacingKey) {
            Text(
                "$providerName API key saved (encrypted on this phone)",
                style = MaterialTheme.typography.bodyMedium,
            )
            Row(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                TextButton(
                    onClick = {
                        key = ""
                        replacingKey = true
                    },
                ) { Text("Replace") }
                TextButton(onClick = { confirmRemove = true }) {
                    Text("Remove", color = MaterialTheme.colorScheme.error)
                }
            }
        } else {
            OutlinedTextField(
                value = key,
                onValueChange = { key = it },
                singleLine = true,
                label = { Text("$providerName API key") },
                modifier = Modifier.fillMaxWidth(),
                // Password keyboard: the IME must not learn or suggest the key.
                keyboardOptions =
                    KeyboardOptions(
                        autoCorrectEnabled = false,
                        keyboardType = KeyboardType.Password,
                    ),
                visualTransformation = PasswordVisualTransformation(),
                supportingText = {
                    Text("Stored encrypted with the phone's secure hardware; never shown again or backed up")
                },
            )
            Row(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Button(
                    onClick = {
                        onSaveKey(key)
                        key = ""
                        replacingKey = false
                    },
                    enabled = key.isNotBlank(),
                ) { Text("Save key") }
                if (hasKey && replacingKey) {
                    OutlinedButton(
                        onClick = {
                            key = ""
                            replacingKey = false
                        },
                    ) { Text("Cancel") }
                }
            }
        }
    }

    if (confirmRemove) {
        AlertDialog(
            onDismissRequest = { confirmRemove = false },
            title = { Text("Remove $providerName API key?") },
            text = { Text("You will need to enter a key again to use $providerName.") },
            confirmButton = {
                TextButton(
                    onClick = {
                        confirmRemove = false
                        onClearKey()
                    },
                ) {
                    Text("Remove", color = MaterialTheme.colorScheme.error)
                }
            },
            dismissButton = {
                TextButton(onClick = { confirmRemove = false }) { Text("Cancel") }
            },
        )
    }
}
