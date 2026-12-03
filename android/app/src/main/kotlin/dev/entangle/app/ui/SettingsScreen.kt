package dev.entangle.app.ui

import android.Manifest
import android.content.pm.PackageManager
import android.os.Build
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material.icons.filled.Build
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Info
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Slider
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.ContextCompat
import androidx.work.WorkInfo
import dev.entangle.app.core.AppState
import dev.entangle.app.core.EntangleViewModel
import dev.entangle.app.diagnostics.DebugDiagnosticsSettingsSection

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun SettingsScreen(
    state: AppState,
    viewModel: EntangleViewModel,
) {
    val settings = state.readingSettings
    val haptics = rememberEntangleHaptics(settings.hapticsEnabled)
    var activeSheet by rememberSaveable { mutableStateOf<String?>(null) }
    var removingCatId by rememberSaveable { mutableStateOf<String?>(null) }
    var cacheNotice by rememberSaveable { mutableStateOf<String?>(null) }

    val terminologyPicker =
        rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
            if (uri != null) viewModel.importTerminology(uri)
        }
    val folderPicker =
        rememberLauncherForActivityResult(ActivityResultContracts.OpenDocumentTree()) { uri ->
            if (uri != null) {
                haptics.confirm()
                viewModel.addBookFolder(uri)
            }
        }

    when (activeSheet) {
        "appearance" -> {
            ModalBottomSheet(
                onDismissRequest = { activeSheet = null },
                sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
            ) {
                Column(
                    Modifier
                        .fillMaxWidth()
                        .heightIn(max = 620.dp)
                        .verticalScroll(rememberScrollState())
                        .padding(horizontal = 20.dp, vertical = 12.dp),
                    verticalArrangement = Arrangement.spacedBy(14.dp),
                ) {
                    Text("Appearance & Dimensions", style = MaterialTheme.typography.titleLarge)
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        listOf("paper" to "Paper", "white" to "Light", "night" to "Night", "system" to "System").forEach { (value, label) ->
                            FilterChip(
                                settings.theme == value,
                                {
                                    haptics.tap()
                                    viewModel.updateReadingSettings(settings.copy(theme = value))
                                },
                                label = { Text(label) },
                                modifier = Modifier.testTag("theme-$value"),
                            )
                        }
                    }
                    Text("Font size · ${settings.fontSize.toInt()} pt", style = MaterialTheme.typography.titleSmall)
                    Slider(
                        settings.fontSize,
                        { viewModel.updateReadingSettings(settings.copy(fontSize = it)) },
                        valueRange = 14f..28f,
                        steps = 13,
                    )
                    Text("Line spacing · ${"%.1f".format(settings.lineSpacing)}", style = MaterialTheme.typography.titleSmall)
                    Slider(
                        settings.lineSpacing,
                        { viewModel.updateReadingSettings(settings.copy(lineSpacing = it)) },
                        valueRange = 1.2f..2f,
                        steps = 7,
                    )
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        FilterChip(
                            settings.serif,
                            { viewModel.updateReadingSettings(settings.copy(serif = true)) },
                            label = { Text("Serif") },
                        )
                        FilterChip(
                            !settings.serif,
                            { viewModel.updateReadingSettings(settings.copy(serif = false)) },
                            label = { Text("Sans serif") },
                        )
                    }
                    Text(
                        "A quiet page. A little room to think, and a connection when you need it.",
                        style =
                            MaterialTheme.typography.bodyLarge.copy(
                                fontSize = settings.fontSize.sp,
                                lineHeight = (settings.fontSize * settings.lineSpacing).sp,
                                fontFamily = if (settings.serif) FontFamily.Serif else FontFamily.SansSerif,
                            ),
                    )
                    HorizontalDivider()
                    SettingSwitch("Paper fold", "A gentle fold when you turn a page.", settings.pageFold) {
                        viewModel.updateReadingSettings(settings.copy(pageFold = it))
                    }
                    SettingSwitch("Keep screen awake", "While a book is open.", settings.keepScreenOn) {
                        viewModel.updateReadingSettings(settings.copy(keepScreenOn = it))
                    }
                    SettingSwitch("Original PDF pages", "Open PDFs with complete printed layout.", settings.originalPdf) {
                        viewModel.updateReadingSettings(settings.copy(originalPdf = it))
                    }
                    SettingSwitch("Connection underlines", "Mark connected passages while reading.", settings.showConnections) {
                        viewModel.updateReadingSettings(settings.copy(showConnections = it))
                    }
                    SettingSwitch("Haptic feedback", "Subtle vibrations on selection, page turns, and holds.", settings.hapticsEnabled) {
                        viewModel.updateReadingSettings(settings.copy(hapticsEnabled = it))
                    }
                }
            }
        }

        "folders" -> {
            ModalBottomSheet(
                onDismissRequest = { activeSheet = null },
                sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
            ) {
                Column(
                    Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 12.dp),
                    verticalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    Text("Library Locations", style = MaterialTheme.typography.titleLarge)
                    Text(
                        "Entangle scans these folders recursively for PDF, EPUB, TXT, Markdown, HTML, and DOCX books.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    if (state.bookFolders.isEmpty()) {
                        Text("No folders configured yet.", color = MaterialTheme.colorScheme.onSurfaceVariant)
                    } else {
                        state.bookFolders.forEach { folder ->
                            Surface(
                                shape = RoundedCornerShape(10.dp),
                                color = MaterialTheme.colorScheme.surfaceContainerLow,
                                modifier = Modifier.fillMaxWidth(),
                            ) {
                                Row(Modifier.fillMaxWidth().padding(12.dp), verticalAlignment = Alignment.CenterVertically) {
                                    Column(Modifier.weight(1f)) {
                                        Text(folder.label, style = MaterialTheme.typography.titleSmall)
                                        Text(
                                            folder.uri,
                                            style = MaterialTheme.typography.labelSmall,
                                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                                            maxLines = 1,
                                        )
                                    }
                                    TextButton(onClick = { viewModel.removeBookFolder(folder.uri) }) { Text("Remove") }
                                }
                            }
                        }
                    }
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                        Button(
                            onClick = { folderPicker.launch(null) },
                            modifier = Modifier.weight(1f).testTag("settingsAddFolder"),
                        ) { Text("+ Add folder") }
                        OutlinedButton(
                            onClick = {
                                haptics.tap()
                                viewModel.rescanFolders()
                            },
                            enabled = state.bookFolders.isNotEmpty() && !state.folderScanning,
                            modifier = Modifier.weight(1f),
                        ) { Text(if (state.folderScanning) "Scanning…" else "Scan now") }
                    }
                }
            }
        }

        "openrouter" -> {
            ModalBottomSheet(
                onDismissRequest = { activeSheet = null },
                sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
            ) {
                Column(
                    Modifier
                        .fillMaxWidth()
                        .heightIn(max = 600.dp)
                        .verticalScroll(rememberScrollState())
                        .padding(horizontal = 20.dp, vertical = 12.dp),
                    verticalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    SettingSwitch(
                        "AI connection proposals",
                        "Suggest potential connections for manual confirmation.",
                        settings.aiOptInEnabled,
                    ) {
                        viewModel.setAiOptIn(it)
                    }
                    HorizontalDivider()
                    OpenRouterSettingsSection(state, viewModel)
                }
            }
        }

        "retrieval" -> {
            ModalBottomSheet(
                onDismissRequest = { activeSheet = null },
                sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
            ) {
                Column(
                    Modifier
                        .fillMaxWidth()
                        .heightIn(max = 650.dp)
                        .verticalScroll(rememberScrollState())
                        .padding(horizontal = 20.dp, vertical = 12.dp),
                    verticalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    Text("Knowledge & Retrieval Engine", style = MaterialTheme.typography.titleLarge)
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
                                terminologyPicker.launch(arrayOf("application/json", "text/tab-separated-values", "text/plain", "*/*"))
                            },
                            modifier = Modifier.testTag("importTerminologyButton"),
                        ) { Text("Import JSON/TSV") }
                    }
                    state.terminologyNotice?.let { notice ->
                        Text(notice, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.primary)
                    }
                    HorizontalDivider()
                    SemanticIndexSettings(state, viewModel)
                    val weights = state.retrievalWeights
                    Text(
                        "Hybrid ranking · L ${"%.2f".format(weights.lexicalWeight)} · " +
                            "C ${"%.2f".format(weights.conceptWeight)} · " +
                            "R ${"%.2f".format(weights.relationWeight)} · " +
                            "V ${"%.2f".format(weights.vectorWeight)}",
                        style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    Text("Relation weight", style = MaterialTheme.typography.labelSmall)
                    Slider(
                        weights.relationWeight.toFloat(),
                        { viewModel.updateRetrievalWeights(weights.copy(relationWeight = it.toDouble())) },
                        valueRange =
                            0f..1f,
                    )
                    Text("Vector similarity weight", style = MaterialTheme.typography.labelSmall)
                    Slider(
                        weights.vectorWeight.toFloat(),
                        { viewModel.updateRetrievalWeights(weights.copy(vectorWeight = it.toDouble())) },
                        valueRange =
                            0f..1f,
                    )
                }
            }
        }

        "collections" -> {
            ModalBottomSheet(
                onDismissRequest = { activeSheet = null },
                sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
            ) {
                LazyColumn(
                    Modifier.fillMaxWidth().heightIn(max = 460.dp),
                    contentPadding = PaddingValues(horizontal = 20.dp, vertical = 12.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    item { Text("Collections", style = MaterialTheme.typography.titleLarge) }
                    if (state.categories.isEmpty()) {
                        item { Text("No collections created yet.", color = MaterialTheme.colorScheme.onSurfaceVariant) }
                    } else {
                        items(state.categories, key = { it.id }) { cat ->
                            val confirming = removingCatId == cat.id
                            Surface(
                                shape = RoundedCornerShape(10.dp),
                                color = MaterialTheme.colorScheme.surfaceContainerLow,
                                modifier = Modifier.fillMaxWidth(),
                            ) {
                                Row(Modifier.fillMaxWidth().padding(12.dp), verticalAlignment = Alignment.CenterVertically) {
                                    Text(cat.name, Modifier.weight(1f), style = MaterialTheme.typography.bodyLarge)
                                    if (confirming) {
                                        TextButton(onClick = { removingCatId = null }) { Text("Keep") }
                                        Button(
                                            colors = ButtonDefaults.buttonColors(containerColor = MaterialTheme.colorScheme.error),
                                            onClick = {
                                                haptics.confirm()
                                                viewModel.removeCategory(cat.id)
                                                removingCatId = null
                                            },
                                        ) { Text("Remove") }
                                    } else {
                                        TextButton(onClick = { removingCatId = cat.id }) { Text("Remove") }
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }
        "cloudLifecycle" -> {
            CloudLifecycleSheet(state, viewModel) { activeSheet = null }
        }
        "googleDrive" -> {
            GoogleDriveSheet(state, viewModel) { activeSheet = null }
        }
        "s3Webdav" -> {
            S3AndWebDavSheet(state, viewModel) { activeSheet = null }
        }
        "knowledgeVault" -> {
            KnowledgeVaultSheet(state, viewModel) { activeSheet = null }
        }
    }

    LazyColumn(
        Modifier.fillMaxSize().testTag("settingsScreen"),
        contentPadding = PaddingValues(horizontal = 18.dp, vertical = 18.dp),
        verticalArrangement = Arrangement.spacedBy(18.dp),
    ) {
        item {
            Text("Settings", style = MaterialTheme.typography.headlineLarge.copy(fontFamily = FontFamily.Serif))
        }

        item {
            SettingsGroup("AESTHETICS & LAYOUT") {
                SettingsRow(
                    icon = Icons.Default.Settings,
                    title = "Appearance & Dimensions",
                    subtitle = "Themes, font, spacing, page fold, and haptic vibrations",
                    onClick = {
                        haptics.tap()
                        activeSheet = "appearance"
                    },
                    tag = "settingsAppearance",
                )
                HorizontalDivider(Modifier.padding(start = 56.dp))
                SettingsRow(
                    icon = Icons.Default.Search,
                    title = "Library Locations",
                    subtitle =
                        if (state.bookFolders.isEmpty()) {
                            "Configure book scan folders"
                        } else {
                            "${state.bookFolders.size} ${if (state.bookFolders.size == 1) "folder" else "folders"} linked"
                        },
                    onClick = {
                        haptics.tap()
                        activeSheet = "folders"
                    },
                    tag = "settingsFolders",
                )
            }
        }

        item {
            SettingsGroup("KNOWLEDGE & RETRIEVAL") {
                SettingsRow(
                    icon = Icons.Default.Build,
                    title = "Terminology & Embeddings",
                    subtitle =
                        "${state.terminologyEntryCount} glossary entries · " +
                            "${state.semanticProgress?.embeddedPassages ?: 0u} embedded passages",
                    onClick = {
                        haptics.tap()
                        activeSheet = "retrieval"
                    },
                    tag = "settingsTerminology",
                )
                HorizontalDivider(Modifier.padding(start = 56.dp))
                SettingsRow(
                    icon = Icons.Default.Settings,
                    title = "OpenRouter & AI Proposals",
                    subtitle = if (state.openRouter.enabled) "Connected · ${state.openRouter.modelId}" else "Optional cited passage review",
                    onClick = {
                        haptics.tap()
                        activeSheet = "openrouter"
                    },
                    tag = "openRouterSettings",
                )
                HorizontalDivider(Modifier.padding(start = 56.dp))
                SettingsRow(
                    icon = Icons.Default.Search,
                    title = "Collections",
                    subtitle = "${state.categories.size} collections",
                    onClick = {
                        haptics.tap()
                        activeSheet = "collections"
                    },
                )
            }
        }

        item {
            val cloud = state.cloudSettings
            val pdfMb = state.localPdfCacheBytes / (1024.0 * 1024.0)
            val streamText = if (cloud.remotePdfStreamingEnabled) "on" else "off"
            SettingsGroup("CLOUD & STORAGE LIFECYCLE") {
                SettingsRow(
                    icon = Icons.Default.Build,
                    title = "PDF Cache & Streaming",
                    subtitle = "${"%.1f".format(pdfMb)} MB cached · Budget ${cloud.cacheBudget.label} · Streaming $streamText",
                    onClick = {
                        haptics.tap()
                        activeSheet = "cloudLifecycle"
                    },
                    tag = "settingsCloudLifecycle",
                )
                HorizontalDivider(Modifier.padding(start = 56.dp))
                SettingsRow(
                    icon = Icons.Default.Settings,
                    title = "Google Drive (Books)",
                    subtitle =
                        if (cloud.googleDriveConnected) {
                            "Signed in · ${cloud.googleAccountEmail ?: "drive.file"}"
                        } else {
                            "Sign in with Google to upload & stream books"
                        },
                    onClick = {
                        haptics.tap()
                        activeSheet = "googleDrive"
                    },
                    tag = "settingsGoogleDrive",
                )
                HorizontalDivider(Modifier.padding(start = 56.dp))
                SettingsRow(
                    icon = Icons.Default.Settings,
                    title = "S3-Compatible & WebDAV",
                    subtitle =
                        listOfNotNull(
                            if (cloud.s3Enabled) "S3: ${cloud.s3BucketSummary}" else null,
                            if (cloud.webDavEnabled) "WebDAV: ${cloud.webDavSummary}" else null,
                        ).ifEmpty { listOf("Configure Cloudflare R2, B2, S3, or Nextcloud") }.joinToString(" · "),
                    onClick = {
                        haptics.tap()
                        activeSheet = "s3Webdav"
                    },
                    tag = "settingsS3Webdav",
                )
                HorizontalDivider(Modifier.padding(start = 56.dp))
                SettingsRow(
                    icon = Icons.Default.Info,
                    title = "Encrypted Knowledge Vault",
                    subtitle =
                        cloud.lastVaultBackupAt?.let { "Backed up · $it" } ?: "Back up notes, highlights, ratings & extraction artifacts",
                    onClick = {
                        haptics.tap()
                        activeSheet = "knowledgeVault"
                    },
                    tag = "settingsKnowledgeVault",
                )
            }
        }

        item {
            SettingsGroup("STORAGE & CACHE") {
                val mb = state.cacheBytes / (1024.0 * 1024.0)
                SettingsRow(
                    icon = Icons.Default.Delete,
                    title = "Clear Cache",
                    subtitle = cacheNotice ?: "Temporary Cache · ${"%.1f".format(mb)} MB",
                    onClick = {
                        haptics.confirm()
                        viewModel.clearAppCache()
                        cacheNotice = "Temporary cache cleared"
                    },
                )
            }
        }

        item {
            SettingsGroup("APPLICATION INFO") {
                SettingsRow(
                    icon = Icons.Default.Info,
                    title = "About Entangle",
                    subtitle = "${state.documents.size} books · ${state.documents.sumOf { it.indexedPassages }} indexed passages",
                    showChevron = false,
                    onClick = {},
                )
                HorizontalDivider(Modifier.padding(start = 56.dp))
                SettingsRow(
                    icon = Icons.Default.Build,
                    title = "Local Knowledge Engine",
                    subtitle = state.engineSummary,
                    showChevron = false,
                    onClick = {},
                )
                DebugDiagnosticsSettingsSection(onOpenSheet = { haptics.tap() })
            }
        }
    }
}

@Composable
private fun SettingsGroup(
    header: String,
    content: @Composable () -> Unit,
) {
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Text(
            header,
            style = MaterialTheme.typography.labelMedium,
            color = MaterialTheme.colorScheme.primary,
            modifier = Modifier.padding(horizontal = 4.dp),
        )
        Surface(
            shape = RoundedCornerShape(16.dp),
            color = MaterialTheme.colorScheme.surfaceContainerLow,
            modifier = Modifier.fillMaxWidth(),
        ) {
            Column(Modifier.fillMaxWidth()) {
                content()
            }
        }
    }
}

@Composable
private fun SettingsRow(
    icon: ImageVector,
    title: String,
    subtitle: String,
    showChevron: Boolean = true,
    tag: String? = null,
    onClick: () -> Unit,
) {
    Row(
        Modifier
            .fillMaxWidth()
            .then(if (tag != null) Modifier.testTag(tag) else Modifier)
            .clip(RoundedCornerShape(12.dp))
            .clickable(enabled = showChevron, onClick = onClick)
            .padding(horizontal = 14.dp, vertical = 14.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Box(
            Modifier
                .size(34.dp)
                .clip(RoundedCornerShape(10.dp))
                .background(MaterialTheme.colorScheme.primaryContainer),
            contentAlignment = Alignment.Center,
        ) {
            Icon(icon, null, tint = MaterialTheme.colorScheme.onPrimaryContainer, modifier = Modifier.size(18.dp))
        }
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Text(title, style = MaterialTheme.typography.titleSmall)
            Text(subtitle, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        if (showChevron) {
            Icon(Icons.AutoMirrored.Filled.KeyboardArrowRight, null, tint = MaterialTheme.colorScheme.onSurfaceVariant)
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

@Composable
private fun SemanticIndexSettings(
    state: AppState,
    viewModel: EntangleViewModel,
) {
    val context = LocalContext.current
    val picker =
        rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
            uri?.let(viewModel::importSemanticModel)
        }
    val notifications =
        rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) {
            viewModel.startSemanticIndex()
        }
    SemanticIndexSection(
        progress = state.semanticProgress,
        workState = state.semanticWork,
        busy = state.semanticModelBusy,
        actionError = state.semanticActionError,
        onImport = { picker.launch(arrayOf("application/zip", "application/octet-stream", "*/*")) },
        onRemove = viewModel::removeSemanticModel,
        onStart = {
            if (Build.VERSION.SDK_INT >= 33 &&
                ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) !=
                PackageManager.PERMISSION_GRANTED
            ) {
                notifications.launch(Manifest.permission.POST_NOTIFICATIONS)
            } else {
                viewModel.startSemanticIndex()
            }
        },
        onPause = viewModel::pauseSemanticIndex,
    )
}

@Composable
internal fun SemanticIndexSection(
    progress: uniffi.entangle_android.SemanticProgressRecord?,
    workState: WorkInfo.State?,
    busy: Boolean,
    actionError: String?,
    onImport: () -> Unit,
    onRemove: () -> Unit,
    onStart: () -> Unit,
    onPause: () -> Unit,
) {
    val model = progress?.model
    val working = workState != null && model?.autoIndex == true
    val total = progress?.totalPassages ?: 0u
    val embedded = progress?.embeddedPassages ?: 0u
    val fraction = if (total == 0u) 0f else (embedded.toFloat() / total.toFloat()).coerceIn(0f, 1f)
    val modelStatus =
        when {
            model == null -> "No model imported"
            !model.filesAvailable -> "Model files missing"
            else -> "Ready"
        }
    val indexStatus =
        when {
            workState == WorkInfo.State.RUNNING && working -> "Indexing"
            working -> "Queued"
            model?.lastError != null -> "Indexing failed"
            model == null || embedded == 0u && !model.autoIndex -> "Waiting to start"
            total == embedded && total != 0u -> "Complete"
            !model.autoIndex -> "Paused"
            else -> "Ready to resume"
        }
    Text("Semantic indexing", style = MaterialTheme.typography.titleSmall)
    if (model != null) Text("${model.modelId} · ${model.modelVersion}", style = MaterialTheme.typography.bodyMedium)
    Text(modelStatus, style = MaterialTheme.typography.bodySmall)
    if (model != null) {
        Text("$indexStatus · $embedded of $total passages · ${(fraction * 100).toInt()}%", style = MaterialTheme.typography.bodySmall)
        LinearProgressIndicator(progress = { fraction }, modifier = Modifier.fillMaxWidth())
    }
    (actionError ?: model?.lastError)?.let { error ->
        Text(error, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error)
    }
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        OutlinedButton(
            onClick = onImport,
            enabled = !busy,
            modifier = Modifier.testTag("importSemanticModelButton"),
        ) {
            Text(
                if (busy) {
                    "Working…"
                } else if (model == null) {
                    "Import ZIP"
                } else {
                    "Replace ZIP"
                },
            )
        }
        if (model != null) {
            TextButton(onClick = onRemove, enabled = !busy) { Text("Remove model") }
        }
    }
    if (model != null) {
        if (working) {
            TextButton(
                onClick = onPause,
                enabled = !busy,
                modifier = Modifier.testTag("cancelSemanticIndexButton"),
            ) { Text("Cancel indexing") }
        } else {
            Button(
                onClick = onStart,
                enabled = model.filesAvailable && !busy,
                modifier = Modifier.testTag("startSemanticIndexButton"),
            ) {
                Text(
                    when {
                        total != 0u && total == embedded -> "Check index"
                        embedded != 0u || model.lastError != null -> "Resume indexing"
                        else -> "Start indexing"
                    },
                )
            }
        }
    }
}
