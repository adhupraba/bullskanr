package dev.bullskanr.ui.stocks

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.unit.dp
import dev.bullskanr.data.db.SymbolEntity
import dev.bullskanr.ui.components.Hint

// ───────────────────────── add stock ─────────────────────────

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun AddStockSheet(
    results: List<SymbolEntity>,
    status: String?,
    tracked: Set<String>,
    onOpen: () -> Unit,
    onSearch: (String) -> Unit,
    onAdd: (SymbolEntity) -> Unit,
    onDismiss: () -> Unit,
) {
    var q by rememberSaveable { mutableStateOf("") }
    val focus = remember { FocusRequester() }
    val currentOnOpen by rememberUpdatedState(onOpen)
    LaunchedEffect(Unit) {
        currentOnOpen()
        runCatching { focus.requestFocus() }
    }
    ModalBottomSheet(onDismissRequest = onDismiss, sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)) {
        Column(Modifier.padding(horizontal = 24.dp).fillMaxHeight(0.9f), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Text("Add a stock", style = MaterialTheme.typography.titleLarge)
            OutlinedTextField(
                q,
                {
                    q = it
                    onSearch(it)
                },
                singleLine = true,
                modifier = Modifier.fillMaxWidth().focusRequester(focus),
                placeholder = { Text("Company name or NSE symbol") },
            )
            status?.let { Hint(it) }
            if (q.trim().length < 2) {
                Hint("Type at least two letters, for example “infosys” or “TCS”.")
            } else if (results.isEmpty() && status == null) {
                Hint("No NSE equity matches “${q.trim()}”.")
            }
            LazyColumn(contentPadding = PaddingValues(bottom = 24.dp)) {
                items(if (q.trim().length < 2) emptyList() else results, key = { it.symbol }) { s ->
                    val already = s.symbol in tracked
                    Row(
                        Modifier
                            .fillMaxWidth()
                            .clickable(enabled = !already) {
                                onAdd(s)
                                onDismiss()
                            }.padding(vertical = 12.dp)
                            .alpha(if (already) 0.5f else 1f),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Column(Modifier.weight(1f)) {
                            Text(s.symbol, style = MaterialTheme.typography.titleMedium)
                            Hint(s.name)
                        }
                        Text(
                            if (already) "Added" else "Add",
                            style = MaterialTheme.typography.labelLarge,
                            color = if (already) MaterialTheme.colorScheme.onSurfaceVariant else MaterialTheme.colorScheme.primary,
                        )
                    }
                    HorizontalDivider()
                }
            }
        }
    }
}
