package dev.bullskanr.ui.detail

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.SegmentedButton
import androidx.compose.material3.SegmentedButtonDefaults
import androidx.compose.material3.SingleChoiceSegmentedButtonRow
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import dev.bullskanr.data.db.StockEntity
import dev.bullskanr.domain.Sectors
import dev.bullskanr.ui.components.Hint
import dev.bullskanr.ui.components.SectionCard
import dev.bullskanr.ui.format.sectorLabel

// ───────────────────────── settings ─────────────────────────

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun StockSettingsCard(
    stock: StockEntity,
    onSetHorizon: (String) -> Unit,
    onSetSector: (String) -> Unit,
    onSaveAliases: (String) -> Unit,
    onRemove: () -> Unit,
    modifier: Modifier = Modifier,
) {
    var pickingSector by remember { mutableStateOf(false) }
    var confirmRemove by remember { mutableStateOf(false) }
    var aliases by remember(stock.aliases) { mutableStateOf(stock.aliases) }
    SectionCard(title = "Settings for ${stock.symbol}", modifier = modifier.padding(top = 12.dp)) {
        Text("Investment horizon", style = MaterialTheme.typography.titleSmall)
        SingleChoiceSegmentedButtonRow(Modifier.fillMaxWidth()) {
            listOf("LONG" to "Long-term", "SWING" to "Swing").forEachIndexed { i, (k, label) ->
                SegmentedButton(
                    selected = stock.horizon == k,
                    onClick = { onSetHorizon(k) },
                    shape = SegmentedButtonDefaults.itemShape(i, 2),
                ) { Text(label) }
            }
        }
        Hint(
            if (stock.horizon == "SWING") {
                "Swing reacts faster to news, world events and market mood."
            } else {
                "Long-term weighs results most and lets short-lived news fade quickly."
            },
        )

        HorizontalDivider(Modifier.padding(vertical = 6.dp))
        Row(verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text("Sector", style = MaterialTheme.typography.titleSmall)
                Hint("Decides how oil, the rupee, rates, tariffs and wars affect this stock")
            }
            TextButton(onClick = { pickingSector = true }) { Text(sectorLabel(stock.sector)) }
        }

        HorizontalDivider(Modifier.padding(vertical = 6.dp))
        Text("Other names in headlines", style = MaterialTheme.typography.titleSmall)
        OutlinedTextField(
            aliases,
            { aliases = it },
            singleLine = true,
            placeholder = { Text("e.g. RIL, Jio") },
            modifier = Modifier.fillMaxWidth(),
            supportingText = { Text("Comma separated. Helps match news that doesn't use the full company name.") },
        )
        if (aliases != stock.aliases) FilledTonalButton(onClick = { onSaveAliases(aliases) }) { Text("Save names") }

        HorizontalDivider(Modifier.padding(vertical = 6.dp))
        TextButton(
            onClick = { confirmRemove = true },
        ) { Text("Remove ${stock.symbol} from my stocks", color = MaterialTheme.colorScheme.error) }
    }

    if (pickingSector) {
        AlertDialog(
            onDismissRequest = { pickingSector = false },
            title = { Text("Sector for world events") },
            text = {
                Column(Modifier.heightIn(max = 420.dp).verticalScroll(rememberScrollState())) {
                    Sectors.buckets.forEach { b ->
                        Row(
                            Modifier
                                .fillMaxWidth()
                                .clickable {
                                    onSetSector(b)
                                    pickingSector = false
                                }.padding(vertical = 10.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Text(sectorLabel(b), style = MaterialTheme.typography.bodyLarge, modifier = Modifier.weight(1f))
                            if (stock.sector ==
                                b
                            ) {
                                Text("Current", style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.primary)
                            }
                        }
                    }
                }
            },
            confirmButton = { TextButton(onClick = { pickingSector = false }) { Text("Close") } },
        )
    }
    if (confirmRemove) {
        AlertDialog(
            onDismissRequest = { confirmRemove = false },
            title = { Text("Remove ${stock.symbol}?") },
            text = { Text("Its position, news and signals will no longer be tracked.") },
            confirmButton = {
                TextButton(onClick = {
                    confirmRemove = false
                    onRemove()
                }) {
                    Text("Remove", color = MaterialTheme.colorScheme.error)
                }
            },
            dismissButton = { TextButton(onClick = { confirmRemove = false }) { Text("Keep") } },
        )
    }
}
