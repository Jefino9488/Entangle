package dev.entangle.app.ui

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Slider
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import dev.entangle.app.core.AppState
import dev.entangle.app.core.EntangleViewModel

@Composable
internal fun SettingsScreen(
    state: AppState,
    viewModel: EntangleViewModel,
) {
    val settings = state.readingSettings
    var removing by rememberSaveable { mutableStateOf<String?>(null) }
    val terminologyPicker =
        rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
            if (uri != null) viewModel.importTerminology(uri)
        }
    val category = state.categories.find { it.id == removing }
    if (category != null) {
        AlertDialog(
            onDismissRequest = { removing = null },
            title = { Text("Remove ${category.name}?") },
            text = { Text("Its books will become uncategorized and stay in your library.") },
            confirmButton = {
                TextButton(onClick = {
                    viewModel.removeCategory(category.id)
                    removing = null
                }) { Text("Remove category") }
            },
            dismissButton = { TextButton(onClick = { removing = null }) { Text("Cancel") } },
        )
    }
    LazyColumn(
        Modifier.fillMaxSize().testTag("settingsPage"),
        contentPadding = PaddingValues(24.dp),
        verticalArrangement = Arrangement.spacedBy(20.dp),
    ) {
        item {
            Text("Make yourself comfortable", style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.primary)
            Text("Settings", style = MaterialTheme.typography.headlineLarge.copy(fontFamily = FontFamily.Serif))
        }
        item {
            Text("Knowledge Domain & Reading Philosophy", style = MaterialTheme.typography.titleMedium)
            Spacer(Modifier.height(6.dp))
            androidx.compose.foundation.lazy.LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                items(state.domainProfiles, key = { it.id }) { profile ->
                    FilterChip(
                        selected = profile.isActive,
                        onClick = { viewModel.applyDomainProfile(profile.id) },
                        label = { Text(profile.name) },
                        modifier = Modifier.testTag("settings-domain-${profile.id}"),
                    )
                }
            }
            Spacer(Modifier.height(8.dp))
            SettingSwitch(
                "Optional AI assistance",
                "Promote direct reading first. When enabled, AI proposals appear with source quotes for your review.",
                settings.aiOptInEnabled,
            ) {
                viewModel.setAiOptIn(it)
            }
        }
        item { HorizontalDivider() }
        item { OpenRouterSettingsSection(state, viewModel) }
        item { HorizontalDivider() }
        item {
            Text("Appearance", style = MaterialTheme.typography.titleMedium)
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                listOf("paper" to "Paper", "white" to "Light", "night" to "Night", "system" to "System").forEach { (value, label) ->
                    FilterChip(settings.theme == value, {
                        viewModel.updateReadingSettings(settings.copy(theme = value))
                    }, label = { Text(label) }, modifier = Modifier.testTag("theme-$value"))
                }
            }
        }
        item {
            SettingSwitch("Paper fold", "A gentle fold when you turn a page.", settings.pageFold) {
                viewModel.updateReadingSettings(settings.copy(pageFold = it))
            }
        }
        item {
            SettingSwitch("Keep screen awake", "While a book is open.", settings.keepScreenOn) {
                viewModel.updateReadingSettings(settings.copy(keepScreenOn = it))
            }
        }
        item { HorizontalDivider() }
        item { Text("Reading", style = MaterialTheme.typography.titleMedium) }
        item {
            SettingSwitch(
                "Original PDF pages",
                "Open PDFs with their complete layout. Text view is always available.",
                settings.originalPdf,
            ) {
                viewModel.updateReadingSettings(settings.copy(originalPdf = it))
            }
        }
        item {
            SettingSwitch(
                "Connection underlines",
                "Mark connected passages with dotted underlines.",
                settings.showConnections,
            ) {
                viewModel.updateReadingSettings(settings.copy(showConnections = it))
            }
        }
        item {
            Text("Text size · ${settings.fontSize.toInt()}", style = MaterialTheme.typography.titleSmall)
            Slider(settings.fontSize, {
                viewModel.updateReadingSettings(settings.copy(fontSize = it))
            }, valueRange = 14f..28f, steps = 13, modifier = Modifier.testTag("fontSize"))
            Text("Line spacing · ${"%.1f".format(settings.lineSpacing)}", style = MaterialTheme.typography.titleSmall)
            Slider(
                settings.lineSpacing,
                { viewModel.updateReadingSettings(settings.copy(lineSpacing = it)) },
                valueRange = 1.2f..2f,
                steps = 7,
            )
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                FilterChip(settings.serif, { viewModel.updateReadingSettings(settings.copy(serif = true)) }, label = { Text("Serif") })
                FilterChip(
                    !settings.serif,
                    { viewModel.updateReadingSettings(settings.copy(serif = false)) },
                    label = { Text("Sans serif") },
                )
            }
            Text(
                "A quiet page. A little room to think, and a connection when you need it.",
                Modifier.fillMaxWidth().padding(vertical = 16.dp),
                style =
                    MaterialTheme.typography.bodyLarge.copy(
                        fontSize = settings.fontSize.sp,
                        lineHeight =
                            (
                                settings.fontSize *
                                    settings.lineSpacing
                            ).sp,
                        fontFamily = if (settings.serif) FontFamily.Serif else FontFamily.SansSerif,
                    ),
            )
            Text(
                "Text controls apply to the text view. Original PDF typography stays as printed.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        if (state.categories.isNotEmpty()) {
            item {
                HorizontalDivider()
                Text("Categories", Modifier.padding(top = 20.dp), style = MaterialTheme.typography.titleMedium)
            }
            items(state.categories, key = { it.id }) { item ->
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                    Text(item.name, Modifier.weight(1f))
                    TextButton(onClick = { removing = item.id }) { Text("Remove") }
                }
            }
        }
        item { HorizontalDivider() }
        item {
            Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text("Knowledge & retrieval", style = MaterialTheme.typography.titleMedium)
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        Text("Terminology glossary", style = MaterialTheme.typography.titleSmall)
                        Text(
                            "${state.terminologyEntryCount} glossary entries loaded",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    TextButton(
                        onClick = {
                            terminologyPicker.launch(
                                arrayOf("application/json", "text/tab-separated-values", "text/plain", "*/*"),
                            )
                        },
                        modifier = Modifier.testTag("importTerminologyButton"),
                    ) {
                        Text("Import JSON/TSV")
                    }
                }
                state.terminologyNotice?.let { notice ->
                    Text(notice, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.primary)
                }
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        Text("Semantic embeddings", style = MaterialTheme.typography.titleSmall)
                        Text(
                            "${state.embeddingStats.neuralPassages}/${state.embeddingStats.totalPassages} neural · " +
                                "${state.embeddingStats.embeddedPassages} total indexed",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    if (state.model != null) {
                        TextButton(
                            onClick = { viewModel.indexPassagesWithGgufEmbeddings() },
                            enabled = !state.embeddingRunning,
                            modifier = Modifier.testTag("indexGgufEmbeddingsButton"),
                        ) {
                            Text(if (state.embeddingRunning) "Indexing…" else "Index GGUF")
                        }
                    }
                }
                val weights = state.retrievalWeights
                Text(
                    "Hybrid weights · Lexical ${"%.2f".format(weights.lexicalWeight)} · " +
                        "Concept ${"%.2f".format(weights.conceptWeight)} · " +
                        "Relation ${"%.2f".format(weights.relationWeight)} · " +
                        "Vector ${"%.2f".format(weights.vectorWeight)}",
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Slider(
                    value = weights.relationWeight.toFloat(),
                    onValueChange = { value ->
                        viewModel.updateRetrievalWeights(weights.copy(relationWeight = value.toDouble()))
                    },
                    valueRange = 0f..1f,
                )
                Slider(
                    value = weights.vectorWeight.toFloat(),
                    onValueChange = { value ->
                        viewModel.updateRetrievalWeights(weights.copy(vectorWeight = value.toDouble()))
                    },
                    valueRange = 0f..1f,
                )
            }
        }
        item { HorizontalDivider() }
        item {
            Text("On your device", style = MaterialTheme.typography.titleMedium)
            Text(
                "${state.documents.size} books · ${state.documents.sumOf { it.indexedPassages }} indexed passages",
                Modifier.padding(top = 8.dp),
            )
            Text(
                "Your library stays on this device. Enabled OpenRouter reviews send selected passage excerpts to the provider.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

@Composable
private fun SettingSwitch(
    title: String,
    description: String,
    enabled: Boolean,
    onChange: (Boolean) -> Unit,
) {
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(16.dp)) {
        Column(Modifier.weight(1f)) {
            Text(title, style = MaterialTheme.typography.titleSmall)
            Text(description, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        Switch(enabled, onChange, modifier = Modifier.testTag(title))
    }
}
