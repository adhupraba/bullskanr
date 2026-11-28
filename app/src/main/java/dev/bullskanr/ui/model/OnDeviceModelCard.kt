package dev.bullskanr.ui.model

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.FilterChip
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import dev.bullskanr.ml.models.ModelCatalog
import dev.bullskanr.ml.models.ModelDownloadState
import dev.bullskanr.ml.models.ModelDownloads
import dev.bullskanr.ml.models.ModelSpec
import dev.bullskanr.ui.components.Hint
import dev.bullskanr.ui.components.SectionCard

@Composable
internal fun ModelCard(
    s: OnDeviceState,
    isFallback: Boolean,
    actions: OnDeviceModelActions,
    onPick: () -> Unit,
) = SectionCard(
    title = if (isFallback) "On-device model (fallback)" else "Model for analysis runs",
) {
    var wifiOnly by remember { mutableStateOf(true) }
    run {
        Hint("Download once from Hugging Face (free, no account). It stays on this phone and is verified before use.")

        val installedSizes = remember(s.modelFiles) { s.modelFiles.associate { it.name to it.length() } }
        val importedFiles = remember(s.modelFiles) { s.modelFiles.filter { f -> ModelCatalog.all.none { it.fileName == f.name } } }

        ModelCatalog.all.forEach { spec ->
            val installed = installedSizes[spec.fileName] == spec.sizeBytes
            CatalogRow(spec, installed, selected = s.selectedModel?.name == spec.fileName, wifiOnly = wifiOnly, actions = actions)
        }
        // Files added via Import / adb that are not in the catalog.
        importedFiles.forEach { f ->
            FilterChip(
                selected = f == s.selectedModel,
                onClick = { actions.select(f) },
                label = { Text("${f.name} (${f.length() / (1 shl 20)} MB) · imported") },
            )
        }
        ToggleRow("Download over Wi-Fi only", wifiOnly) { wifiOnly = it }

        s.importProgress?.let { LinearProgressIndicator(progress = { it }, modifier = Modifier.fillMaxWidth()) }
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            OutlinedButton(onClick = onPick, enabled = s.importProgress == null) { Text("Import .litertlm file") }
            OutlinedButton(onClick = actions::refreshModels) { Text("Rescan") }
        }
    }
}

@Composable
internal fun CatalogRow(
    spec: ModelSpec,
    installed: Boolean,
    selected: Boolean,
    wifiOnly: Boolean,
    actions: OnDeviceModelActions,
) {
    val ctx = LocalContext.current
    val job by remember(spec.id) { ModelDownloads.observe(ctx, spec) }.collectAsState(ModelDownloadState.NotInstalled)
    LaunchedEffect(job) { if (job == ModelDownloadState.Installed) actions.refreshModels() }
    val active = job is ModelDownloadState.Queued || job is ModelDownloadState.Downloading || job is ModelDownloadState.Verifying
    val state =
        when {
            active -> job
            installed -> ModelDownloadState.Installed
            job is ModelDownloadState.Failed -> job
            else -> ModelDownloadState.NotInstalled
        }
    val gb = "%.1f GB".format(spec.sizeBytes / 1e9)
    Card(
        colors =
            CardDefaults.cardColors(
                containerColor =
                    if (selected && state == ModelDownloadState.Installed) {
                        MaterialTheme.colorScheme.primaryContainer
                    } else {
                        MaterialTheme.colorScheme.surfaceVariant
                    },
            ),
    ) {
        Column(Modifier.padding(12.dp).fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Text(spec.title, fontWeight = FontWeight.SemiBold)
            Text("${spec.note} · $gb", style = MaterialTheme.typography.bodySmall)
            when (val st = state) {
                ModelDownloadState.NotInstalled -> {
                    Button(onClick = { actions.download(spec, wifiOnly) }) { Text("Download ($gb)") }
                }

                ModelDownloadState.Queued -> {
                    Text(if (wifiOnly) "Waiting for Wi-Fi…" else "Starting…", style = MaterialTheme.typography.bodySmall)
                    LinearProgressIndicator(Modifier.fillMaxWidth())
                    OutlinedButton(onClick = { actions.cancelDownload(spec) }) { Text("Cancel") }
                }

                is ModelDownloadState.Downloading -> {
                    val frac = if (st.total > 0) st.bytes.toFloat() / st.total else 0f
                    LinearProgressIndicator(progress = { frac }, modifier = Modifier.fillMaxWidth())
                    Text(
                        "%.2f / %.2f GB (%.0f%%) · continues in background".format(st.bytes / 1e9, st.total / 1e9, frac * 100),
                        style = MaterialTheme.typography.bodySmall,
                    )
                    OutlinedButton(onClick = { actions.cancelDownload(spec) }) { Text("Pause") }
                }

                ModelDownloadState.Verifying -> {
                    Text("Verifying file integrity…", style = MaterialTheme.typography.bodySmall)
                    LinearProgressIndicator(Modifier.fillMaxWidth())
                }

                ModelDownloadState.Installed -> {
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                        if (selected) {
                            Text(
                                "✓ In use",
                                color = MaterialTheme.colorScheme.onPrimaryContainer,
                                fontWeight = FontWeight.Bold,
                                style = MaterialTheme.typography.titleSmall,
                            )
                        } else {
                            Button(onClick = { actions.selectFile(spec.fileName) }) { Text("Use this model") }
                        }
                        OutlinedButton(onClick = { actions.deleteModel(spec) }) { Text("Delete") }
                    }
                }

                is ModelDownloadState.Failed -> {
                    Text(st.message, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall)
                    Button(onClick = { actions.download(spec, wifiOnly) }) { Text("Retry download") }
                }
            }
        }
    }
}
