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
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material.icons.filled.Build
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Info
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material.icons.filled.Person
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Slider
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.rememberCoroutineScope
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
import dev.entangle.app.BuildConfig
import dev.entangle.app.core.AppState
import dev.entangle.app.core.EntangleViewModel
import dev.entangle.app.data.UserProfileStatsStore
import dev.entangle.app.diagnostics.DebugDiagnosticsSettingsSection
import dev.entangle.app.domain.ReadingSettings
import dev.entangle.app.domain.formatBinarySize
import dev.entangle.app.telemetry.TelemetrySchema
import dev.entangle.app.tts.TtsModelVariant
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun SettingsScreen(
    state: AppState,
    viewModel: EntangleViewModel,
    onConnectDrive: (Boolean) -> Unit,
    onPickDrive: () -> Unit,
) {
    val settings = state.readingSettings
    val haptics = rememberEntangleHaptics(settings.hapticsEnabled)
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var activeSheet by rememberSaveable { mutableStateOf<String?>(null) }
    var removingCatId by rememberSaveable { mutableStateOf<String?>(null) }
    var cacheNotice by rememberSaveable { mutableStateOf<String?>(null) }
    var telemetryNotice by rememberSaveable { mutableStateOf<String?>(null) }
    var testerAliasInput by rememberSaveable(state.telemetryStatus?.testerAlias) {
        mutableStateOf(state.telemetryStatus?.testerAlias ?: BuildConfig.TELEMETRY_TESTER_ALIAS)
    }

    LaunchedEffect(activeSheet) {
        if (activeSheet == "privacy") {
            viewModel.refreshTelemetryStatus()
        }
    }

    val feedbackExportLauncher =
        rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/json")) { uri ->
            if (uri != null) {
                scope.launch {
                    val saved =
                        withContext(Dispatchers.IO) {
                            runCatching {
                                val json = viewModel.exportFeedbackEvaluationJson()
                                context.contentResolver.openOutputStream(uri)?.use { out ->
                                    out.write(json.toByteArray(Charsets.UTF_8))
                                }
                            }.isSuccess
                        }
                    telemetryNotice = if (saved) "Saved evaluation feedback JSON (no source text)." else "Could not write feedback export."
                }
            }
        }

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
                    EntangleConnectedToggleGroup(
                        items =
                            listOf(
                                "paper" to "Paper",
                                "sepia" to "Sepia",
                                "white" to "Light",
                                "night" to "Night",
                                "amoled" to "AMOLED",
                                "system" to "Auto",
                            ),
                        selected = { (value, _) -> settings.theme == value },
                        label = { (_, label) -> label },
                        itemTag = { (value, _) -> "theme-$value" },
                        onSelect = { (value, _) ->
                            haptics.tap()
                            viewModel.updateReadingSettings(settings.copy(theme = value))
                        },
                        contentPadding = PaddingValues(horizontal = 4.dp, vertical = 8.dp),
                        modifier = Modifier.fillMaxWidth(),
                    )
                    Text("Font size · ${settings.fontSize.toInt()} pt", style = MaterialTheme.typography.titleSmall)
                    Slider(
                        settings.fontSize,
                        { viewModel.updateReadingSettings(settings.copy(fontSize = it)) },
                        valueRange = ReadingSettings.FONT_SIZE_RANGE,
                        steps = 13,
                    )
                    Text("Line spacing · ${"%.1f".format(settings.lineSpacing)}", style = MaterialTheme.typography.titleSmall)
                    Slider(
                        settings.lineSpacing,
                        { viewModel.updateReadingSettings(settings.copy(lineSpacing = it)) },
                        valueRange = ReadingSettings.LINE_SPACING_RANGE,
                        steps = 7,
                    )
                    EntangleConnectedToggleGroup(
                        items = listOf(true to "Serif", false to "Sans serif"),
                        selected = { (serif, _) -> settings.serif == serif },
                        label = { (_, label) -> label },
                        onSelect = { (serif, _) ->
                            haptics.tap()
                            viewModel.updateReadingSettings(
                                settings.copy(
                                    serif = serif,
                                    fontFace = if (serif) "merriweather" else "sans",
                                ),
                            )
                        },
                        modifier = Modifier.fillMaxWidth(),
                    )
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
                    SettingSwitch("Justified text", "Even margins for novels and HTML books.", settings.justifyText) {
                        viewModel.updateReadingSettings(settings.copy(justifyText = it))
                    }
                    SettingSwitch("Paper fold", "A gentle fold when you turn a page.", settings.pageFold) {
                        viewModel.updateReadingSettings(settings.copy(pageFold = it))
                    }
                    SettingSwitch("Keep screen awake", "While a book is open.", settings.keepScreenOn) {
                        viewModel.updateReadingSettings(settings.copy(keepScreenOn = it))
                    }
                    SettingSwitch("Original PDF pages", "Open PDFs with complete printed layout.", settings.originalPdf) {
                        viewModel.updateReadingSettings(settings.copy(originalPdf = it))
                    }
                    SettingSwitch("Night mode PDF invert", "Soft dark pages when Night theme is active.", settings.pdfNightInvert) {
                        viewModel.updateReadingSettings(settings.copy(pdfNightInvert = it))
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
                    HorizontalDivider()
                    Text("Semantic Retrieval Mode", style = MaterialTheme.typography.titleSmall)
                    LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        items(
                            listOf(
                                "FP32_EXACT" to "FP32 Exact",
                                "HYBRID_BINARY_INT8" to "Hybrid Binary + INT8",
                            ),
                            key = { it.first },
                        ) { (mode, label) ->
                            EntangleExpressiveFilterPill(
                                selected = settings.semanticRetrievalMode == mode,
                                label = label,
                                onClick = {
                                    haptics.tap()
                                    viewModel.setSemanticRetrievalMode(mode)
                                },
                                modifier = Modifier.testTag("retrievalMode-$mode"),
                            )
                        }
                    }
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

        "privacy" -> {
            val status = state.telemetryStatus
            val telemetryEnabled = status?.telemetryEnabled ?: BuildConfig.TELEMETRY_DEFAULT_ENABLED
            ModalBottomSheet(
                onDismissRequest = { activeSheet = null },
                sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
            ) {
                Column(
                    Modifier
                        .fillMaxWidth()
                        .heightIn(max = 660.dp)
                        .verticalScroll(rememberScrollState())
                        .padding(horizontal = 20.dp, vertical = 12.dp),
                    verticalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    Text("Privacy & Diagnostics", style = MaterialTheme.typography.titleLarge)
                    Text(
                        if (BuildConfig.DEBUG) {
                            "Debug build: anonymous telemetry starts enabled to evaluate cross-book connections and troubleshoot Drive/PDF errors. You can turn it off anytime."
                        } else {
                            "Release build: telemetry is disabled by default unless you explicitly opt in below."
                        },
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    Text(
                        "Never collected: book text, excerpts, document filenames, file paths, emails, Google accounts, advertising IDs, or OAuth tokens.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.primary,
                    )
                    Row(
                        Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(16.dp),
                    ) {
                        Column(Modifier.weight(1f)) {
                            Text("Share anonymous diagnostics", style = MaterialTheme.typography.titleSmall)
                            Text(
                                "Connection relevance feedback, latency, dictionary stats, and Drive/PDF failure categories.",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                        Switch(
                            checked = telemetryEnabled,
                            onCheckedChange = {
                                haptics.tap()
                                viewModel.setTelemetryEnabled(it)
                                telemetryNotice = if (it) "Diagnostics collection enabled." else "Diagnostics collection paused."
                            },
                            modifier = Modifier.testTag("telemetryOptInSwitch"),
                        )
                    }
                    status?.let { s ->
                        Surface(
                            shape = RoundedCornerShape(12.dp),
                            color = MaterialTheme.colorScheme.surfaceContainerLow,
                            modifier = Modifier.fillMaxWidth(),
                        ) {
                            Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                                Text("Install ID: ${s.installId}", style = MaterialTheme.typography.labelSmall)
                                Text(
                                    "Tester alias: ${s.testerAlias} · Mode: ${s.activeRetrievalMode}",
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                                Text(
                                    "Queued events: ${s.queuedEventCount} · Rated connections: ${s.feedbackRecordCount} · PostHog SDK: ${if (s.sdkConfigured) "connected" else "local queue only"}",
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                                s.lastFlushError?.let { err ->
                                    Text(
                                        "Last sync note: $err",
                                        style = MaterialTheme.typography.labelSmall,
                                        color = MaterialTheme.colorScheme.error,
                                    )
                                }
                            }
                        }
                    }
                    if (BuildConfig.DEBUG) {
                        Text("Debug tester alias", style = MaterialTheme.typography.titleSmall)
                        LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            items(TelemetrySchema.TESTER_ALIAS_PRESETS, key = { it }) { preset ->
                                EntangleExpressiveFilterPill(
                                    selected = (status?.testerAlias ?: testerAliasInput) == preset,
                                    label = preset,
                                    onClick = {
                                        testerAliasInput = preset
                                        viewModel.setTesterAlias(preset)
                                        telemetryNotice = "Tester alias set to $preset"
                                    },
                                    modifier = Modifier.testTag("testerAliasChip-$preset"),
                                )
                            }
                        }
                        Row(
                            Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            OutlinedTextField(
                                value = testerAliasInput,
                                onValueChange = { testerAliasInput = it },
                                label = { Text("Custom tester alias") },
                                singleLine = true,
                                modifier = Modifier.weight(1f).testTag("customTesterAliasInput"),
                            )
                            @OptIn(ExperimentalMaterial3ExpressiveApi::class)
                            OutlinedButton(
                                onClick = {
                                    viewModel.setTesterAlias(testerAliasInput)
                                    telemetryNotice = "Tester alias updated."
                                },
                                shapes = ButtonDefaults.shapes(),
                                modifier = Modifier.testTag("applyTesterAliasButton"),
                            ) { Text("Apply") }
                        }
                    }
                    telemetryNotice?.let { msg ->
                        Text(msg, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.primary)
                    }
                    @OptIn(ExperimentalMaterial3ExpressiveApi::class)
                    val telemetryShapes = ButtonDefaults.shapes()
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        @OptIn(ExperimentalMaterial3ExpressiveApi::class)
                        Button(
                            onClick = {
                                feedbackExportLauncher.launch("entangle-feedback-eval-${BuildConfig.VERSION_NAME}.json")
                            },
                            shapes = telemetryShapes,
                            modifier = Modifier.weight(1f).testTag("exportFeedbackJsonButton"),
                        ) { Text("Export Feedback JSON") }
                        @OptIn(ExperimentalMaterial3ExpressiveApi::class)
                        OutlinedButton(
                            onClick = {
                                viewModel.flushTelemetryNow()
                                telemetryNotice = "Requested telemetry sync."
                            },
                            shapes = telemetryShapes,
                            enabled = telemetryEnabled,
                            modifier = Modifier.weight(1f),
                        ) { Text("Sync Now") }
                    }
                    @OptIn(ExperimentalMaterial3ExpressiveApi::class)
                    OutlinedButton(
                        onClick = {
                            viewModel.clearTelemetryData()
                            telemetryNotice = "Cleared local telemetry queue & feedback ledger."
                        },
                        shapes = telemetryShapes,
                        modifier = Modifier.fillMaxWidth(),
                    ) { Text("Clear Local Telemetry Data") }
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
                    item { Text("Collections & Catalog", style = MaterialTheme.typography.titleLarge) }
                    item {
                        SettingSwitch(
                            title = "Online book catalog lookup",
                            description =
                                "Automatically categorize imports using Google Books and Open Library metadata " +
                                    "(title, author, or ISBN only).",
                            enabled = state.readingSettings.onlineCatalogLookup,
                        ) { viewModel.updateReadingSettings(state.readingSettings.copy(onlineCatalogLookup = it)) }
                    }
                    item {
                        OutlinedButton(
                            onClick = {
                                haptics.tap()
                                viewModel.autoOrganizeLibrary(forceRetry = true)
                                activeSheet = null
                            },
                            enabled = !state.organizingLibrary && state.documents.isNotEmpty(),
                            modifier = Modifier.fillMaxWidth(),
                        ) {
                            Text(if (state.organizingLibrary) "Organizing…" else "Auto-organize uncategorized books")
                        }
                    }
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
            GoogleDriveSheet(state, viewModel, onConnectDrive, onPickDrive) { activeSheet = null }
        }
        "knowledgeVault" -> {
            RecoveryFileSheet(state, viewModel, onDismiss = { activeSheet = null })
        }
        "profile" -> {
            ProfileStatsSheet(
                profile = state.userProfile,
                stats = state.readingStats,
                onSaveProfile = viewModel::saveUserProfile,
                onResetStats = viewModel::resetReadingStats,
                onDismiss = { activeSheet = null },
            )
        }
        "updates" -> {
            AppUpdateSheet(
                state = state.appUpdate,
                onCheck = { viewModel.checkForAppUpdates(manual = true) },
                onDownload = viewModel::downloadAndPrepareUpdate,
                onCancelDownload = viewModel::cancelAppUpdateDownload,
                onInstallReady = viewModel::requestInstallReadyUpdate,
                onTogglePreReleases = viewModel::setIncludePreReleases,
                onDismiss = { activeSheet = null },
            )
        }
        "tts" -> {
            EntangleTtsSettingsSheetHost(
                state = state,
                viewModel = viewModel,
                onDismiss = { activeSheet = null },
            )
        }
    }

    val bottomBarClearance = LocalEntangleBottomBarPadding.current
    LazyColumn(
        Modifier.fillMaxSize().testTag("settingsScreen"),
        contentPadding = PaddingValues(start = 18.dp, end = 18.dp, top = 18.dp, bottom = 18.dp + bottomBarClearance),
        verticalArrangement = Arrangement.spacedBy(18.dp),
    ) {
        item {
            Text("Settings", style = MaterialTheme.typography.headlineLarge.copy(fontFamily = FontFamily.Serif))
        }

        item {
            val profile = state.userProfile
            val stats = state.readingStats
            SettingsGroup("READER PROFILE") {
                SettingsRow(
                    icon = Icons.Default.Person,
                    title = profile.displayName.ifBlank { "Set up reader profile" },
                    subtitle =
                        "ID: ${profile.profileId.ifBlank { "reader" }} · " +
                            "${UserProfileStatsStore.formatReadingDuration(stats.totalReadingMs)} read · " +
                            "${stats.currentStreakDays}d streak",
                    onClick = {
                        haptics.tap()
                        activeSheet = "profile"
                    },
                    tag = "settingsProfileRow",
                )
            }
        }

        item {
            SettingsGroup("READ ALOUD") {
                val phononReady = state.ttsModels.isInstalled(dev.entangle.app.tts.TtsModelVariant.PHONON_31M_CPU)
                val kokoroReady =
                    state.ttsModels.installedForKind(
                        dev.entangle.app.tts.SpeechEngineKind.KOKORO_82M,
                        settings.ttsAllowKokoroCpuAdvanced,
                    ) != null
                val activeVoiceLabel =
                    when {
                        settings.ttsEnginePreference == "system" -> "System voice"
                        kokoroReady && settings.ttsEnginePreference != "phonon_31m" ->
                            "Kokoro · ${settings.ttsKokoroVoiceId}"
                        phononReady ->
                            "Phonon · ${settings.ttsPhononVoiceId.replaceFirstChar { it.uppercase() }}"
                        else -> "Freya voice pack (~${formatBinarySize(TtsModelVariant.PHONON_31M_CPU.sizeBytes)})"
                    }
                SettingsRow(
                    icon = Icons.Default.Info,
                    title = "Read aloud voices",
                    subtitle = "$activeVoiceLabel · ${dev.entangle.app.tts.NarrationProfile.fromId(settings.ttsNarrationProfile).label}",
                    onClick = {
                        haptics.tap()
                        activeSheet = "tts"
                    },
                    tag = "settingsTts",
                )
            }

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
            val streamText = if (cloud.remotePdfStreamingEnabled) "on" else "off"
            SettingsGroup("DRIVE & STORAGE") {
                SettingsRow(
                    icon = Icons.Default.Build,
                    title = "Storage & offline reading",
                    subtitle = "${formatBinarySize(
                        state.localPdfCacheBytes,
                    )} cached · Budget ${cloud.cacheBudget.label} · Streaming $streamText",
                    onClick = {
                        haptics.tap()
                        activeSheet = "cloudLifecycle"
                    },
                    tag = "settingsCloudLifecycle",
                )
                HorizontalDivider(Modifier.padding(start = 56.dp))
                SettingsRow(
                    icon = Icons.Default.Settings,
                    title = "Google Drive",
                    subtitle = driveConnectionStatus(cloud),
                    onClick = {
                        haptics.tap()
                        activeSheet = "googleDrive"
                    },
                    tag = "settingsGoogleDrive",
                )
                HorizontalDivider(Modifier.padding(start = 56.dp))
                SettingsRow(
                    icon = Icons.Default.Info,
                    title = "Recovery files",
                    subtitle = "Export or import an encrypted library snapshot",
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
                SettingsRow(
                    icon = Icons.Default.Delete,
                    title = "Clear Cache",
                    subtitle = cacheNotice ?: "Temporary Cache · ${formatBinarySize(state.cacheBytes)}",
                    onClick = {
                        haptics.confirm()
                        viewModel.clearAppCache()
                        cacheNotice = "Temporary cache cleared"
                    },
                )
            }
        }

        item {
            val status = state.telemetryStatus
            val enabled = status?.telemetryEnabled ?: BuildConfig.TELEMETRY_DEFAULT_ENABLED
            SettingsGroup("PRIVACY & DIAGNOSTICS") {
                SettingsRow(
                    icon = Icons.Default.Lock,
                    title = "Telemetry & Diagnostics",
                    subtitle =
                        if (enabled) {
                            "Opted in · ${status?.testerAlias ?: BuildConfig.TELEMETRY_TESTER_ALIAS} · ${status?.queuedEventCount ?: 0} queued"
                        } else {
                            "Disabled · Anonymous diagnostics off by default"
                        },
                    onClick = {
                        haptics.tap()
                        activeSheet = "privacy"
                    },
                    tag = "telemetrySettingsRow",
                )
            }
        }

        item {
            val update = state.appUpdate
            SettingsGroup("APPLICATION INFO") {
                SettingsRow(
                    icon = Icons.Default.Info,
                    title = "About Entangle",
                    subtitle =
                        "v${BuildConfig.VERSION_NAME} (code ${BuildConfig.VERSION_CODE}) · " +
                            "${state.documents.size} books · ${state.documents.sumOf { it.indexedPassages }} indexed passages",
                    showChevron = false,
                    onClick = {},
                )
                HorizontalDivider(Modifier.padding(start = 56.dp))
                SettingsRow(
                    icon = Icons.Default.Info,
                    title = "App Updates",
                    subtitle =
                        when {
                            update.downloading ->
                                "Downloading v${update.availableRelease?.versionName ?: ""}…"
                            update.readyApkVersion != null ->
                                "Update v${update.readyApkVersion} verified & ready to install"
                            update.availableRelease != null ->
                                "Update available: v${update.availableRelease.versionName}"
                            else ->
                                update.statusNotice ?: "Current: v${BuildConfig.VERSION_NAME} · Check GitHub Releases"
                        },
                    onClick = {
                        haptics.tap()
                        activeSheet = "updates"
                        viewModel.checkForAppUpdates(manual = true)
                    },
                    tag = "settingsAppUpdates",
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
