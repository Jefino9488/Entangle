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
import androidx.compose.material.icons.filled.DateRange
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
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.ContextCompat
import androidx.work.WorkInfo
import dev.entangle.app.BuildConfig
import dev.entangle.app.R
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
import java.time.Year

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun SettingsScreen(
    state: AppState,
    viewModel: EntangleViewModel,
    onConnectDrive: (Boolean) -> Unit,
    onPickDrive: () -> Unit,
    onOpenHistory: () -> Unit,
) {
    val settings = state.readingSettings
    val haptics = rememberEntangleHaptics(settings.hapticsEnabled)
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var activeSheet by rememberSaveable { mutableStateOf<String?>(null) }
    var removingCatId by rememberSaveable { mutableStateOf<String?>(null) }
    var cacheNotice by rememberSaveable { mutableStateOf<String?>(null) }
    var telemetryNoticeRes by rememberSaveable { mutableStateOf<Int?>(null) }
    var telemetryNoticeArg by rememberSaveable { mutableStateOf<String?>(null) }
    var aboutTapCount by rememberSaveable { mutableStateOf(0) }
    var devUnlockNotice by rememberSaveable { mutableStateOf<String?>(null) }
    val showDevControls = settings.developerOptionsEnabled || BuildConfig.DEBUG
    val developerEnabledNotice = stringResource(R.string.settings_developer_enabled)
    val developerHiddenNotice = stringResource(R.string.settings_developer_hidden)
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
                    telemetryNoticeRes =
                        if (saved) R.string.privacy_feedback_saved else R.string.privacy_feedback_failed
                    telemetryNoticeArg = null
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
                    Text(stringResource(R.string.settings_appearance), style = MaterialTheme.typography.titleLarge)
                    val themeLabels = ReaderTheme.entries.map { it to stringResource(it.labelRes) }.toMap()
                    EntangleConnectedToggleGroup(
                        items = ReaderTheme.entries,
                        selected = { it == settings.readerTheme },
                        label = { themeLabels.getValue(it) },
                        itemTag = { "theme-${it.id}" },
                        onSelect = {
                            haptics.tap()
                            viewModel.updateReadingSettings(settings.copy(theme = it.id))
                        },
                        contentPadding = PaddingValues(horizontal = 4.dp, vertical = 8.dp),
                        modifier = Modifier.fillMaxWidth(),
                    )
                    Text(
                        stringResource(R.string.appearance_font_size, settings.fontSize.toInt()),
                        style = MaterialTheme.typography.titleSmall,
                    )
                    Slider(
                        settings.fontSize,
                        { viewModel.updateReadingSettings(settings.copy(fontSize = it)) },
                        valueRange = ReadingSettings.FONT_SIZE_RANGE,
                        steps = 13,
                    )
                    Text(
                        stringResource(R.string.appearance_line_spacing, "%.1f".format(settings.lineSpacing)),
                        style = MaterialTheme.typography.titleSmall,
                    )
                    Slider(
                        settings.lineSpacing,
                        { viewModel.updateReadingSettings(settings.copy(lineSpacing = it)) },
                        valueRange = ReadingSettings.LINE_SPACING_RANGE,
                        steps = 7,
                    )
                    val serifLabels =
                        mapOf(
                            true to stringResource(R.string.appearance_serif),
                            false to stringResource(R.string.appearance_sans_serif),
                        )
                    EntangleConnectedToggleGroup(
                        items = listOf(true, false),
                        selected = { settings.serif == it },
                        label = { serifLabels.getValue(it) },
                        onSelect = { serif ->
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
                        stringResource(R.string.appearance_preview),
                        style =
                            MaterialTheme.typography.bodyLarge.copy(
                                fontSize = settings.fontSize.sp,
                                lineHeight = (settings.fontSize * settings.lineSpacing).sp,
                                fontFamily = if (settings.serif) FontFamily.Serif else FontFamily.SansSerif,
                            ),
                    )
                    HorizontalDivider()
                    SettingSwitch(
                        stringResource(R.string.appearance_justified_title),
                        stringResource(R.string.appearance_justified_desc),
                        settings.justifyText,
                    ) {
                        viewModel.updateReadingSettings(settings.copy(justifyText = it))
                    }
                    SettingSwitch(
                        stringResource(R.string.appearance_paper_fold_title),
                        stringResource(R.string.appearance_paper_fold_desc),
                        settings.pageFold,
                    ) {
                        viewModel.updateReadingSettings(settings.copy(pageFold = it))
                    }
                    SettingSwitch(
                        stringResource(R.string.appearance_keep_awake_title),
                        stringResource(R.string.appearance_keep_awake_desc),
                        settings.keepScreenOn,
                    ) {
                        viewModel.updateReadingSettings(settings.copy(keepScreenOn = it))
                    }
                    SettingSwitch(
                        stringResource(R.string.appearance_original_pdf_title),
                        stringResource(R.string.appearance_original_pdf_desc),
                        settings.originalPdf,
                    ) {
                        viewModel.updateReadingSettings(settings.copy(originalPdf = it))
                    }
                    SettingSwitch(
                        stringResource(R.string.appearance_pdf_invert_title),
                        stringResource(R.string.appearance_pdf_invert_desc),
                        settings.pdfNightInvert,
                    ) {
                        viewModel.updateReadingSettings(settings.copy(pdfNightInvert = it))
                    }
                    SettingSwitch(
                        stringResource(R.string.appearance_connections_title),
                        stringResource(R.string.appearance_connections_desc),
                        settings.showConnections,
                    ) {
                        viewModel.updateReadingSettings(settings.copy(showConnections = it))
                    }
                    SettingSwitch(
                        stringResource(R.string.appearance_haptics_title),
                        stringResource(R.string.appearance_haptics_desc),
                        settings.hapticsEnabled,
                    ) {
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
                    Text(stringResource(R.string.settings_library_locations), style = MaterialTheme.typography.titleLarge)
                    Text(
                        stringResource(R.string.folders_description),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    if (state.bookFolders.isEmpty()) {
                        Text(stringResource(R.string.folders_empty), color = MaterialTheme.colorScheme.onSurfaceVariant)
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
                                    TextButton(
                                        onClick = { viewModel.removeBookFolder(folder.uri) },
                                    ) { Text(stringResource(R.string.action_remove)) }
                                }
                            }
                        }
                    }
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                        Button(
                            onClick = { folderPicker.launch(null) },
                            modifier = Modifier.weight(1f).testTag("settingsAddFolder"),
                        ) { Text(stringResource(R.string.folders_add)) }
                        OutlinedButton(
                            onClick = {
                                haptics.tap()
                                viewModel.rescanFolders()
                            },
                            enabled = state.bookFolders.isNotEmpty() && !state.folderScanning,
                            modifier = Modifier.weight(1f),
                        ) { Text(stringResource(if (state.folderScanning) R.string.folders_scanning else R.string.folders_scan_now)) }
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
                        stringResource(R.string.ai_proposals_title),
                        stringResource(R.string.ai_proposals_desc),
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
                    Text(stringResource(R.string.retrieval_title), style = MaterialTheme.typography.titleLarge)
                    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                        Column(Modifier.weight(1f)) {
                            Text(stringResource(R.string.retrieval_glossary), style = MaterialTheme.typography.titleSmall)
                            Text(
                                stringResource(R.string.retrieval_glossary_count, state.terminologyEntryCount),
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                        TextButton(
                            onClick = {
                                terminologyPicker.launch(arrayOf("application/json", "text/tab-separated-values", "text/plain", "*/*"))
                            },
                            modifier = Modifier.testTag("importTerminologyButton"),
                        ) { Text(stringResource(R.string.retrieval_import)) }
                    }
                    state.terminologyNotice?.let { notice ->
                        Text(notice, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.primary)
                    }
                    HorizontalDivider()
                    SemanticIndexSettings(state, viewModel, showDevDetails = showDevControls)
                    if (showDevControls) {
                        HorizontalDivider()
                        Text(stringResource(R.string.retrieval_mode), style = MaterialTheme.typography.titleSmall)
                        val retrievalModes =
                            listOf(
                                "FP32_EXACT" to stringResource(R.string.retrieval_mode_fp32),
                                "HYBRID_BINARY_INT8" to stringResource(R.string.retrieval_mode_hybrid),
                            )
                        LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            items(retrievalModes, key = { it.first }) { (mode, label) ->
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
                            stringResource(
                                R.string.retrieval_weights,
                                "%.2f".format(weights.lexicalWeight),
                                "%.2f".format(weights.conceptWeight),
                                "%.2f".format(weights.relationWeight),
                                "%.2f".format(weights.vectorWeight),
                            ),
                            style = MaterialTheme.typography.labelMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                        Text(stringResource(R.string.retrieval_relation_weight), style = MaterialTheme.typography.labelSmall)
                        Slider(
                            weights.relationWeight.toFloat(),
                            { viewModel.updateRetrievalWeights(weights.copy(relationWeight = it.toDouble())) },
                            valueRange =
                                0f..1f,
                        )
                        Text(stringResource(R.string.retrieval_vector_weight), style = MaterialTheme.typography.labelSmall)
                        Slider(
                            weights.vectorWeight.toFloat(),
                            { viewModel.updateRetrievalWeights(weights.copy(vectorWeight = it.toDouble())) },
                            valueRange =
                                0f..1f,
                        )
                    }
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
                    Text(stringResource(R.string.privacy_title), style = MaterialTheme.typography.titleLarge)
                    Text(
                        if (BuildConfig.DEBUG) {
                            stringResource(R.string.privacy_debug_note)
                        } else {
                            stringResource(R.string.privacy_release_note)
                        },
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    Text(
                        stringResource(R.string.privacy_never_collected),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.primary,
                    )
                    Row(
                        Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(16.dp),
                    ) {
                        Column(Modifier.weight(1f)) {
                            Text(stringResource(R.string.privacy_share_diagnostics), style = MaterialTheme.typography.titleSmall)
                            Text(
                                stringResource(R.string.privacy_share_diagnostics_desc),
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                        Switch(
                            checked = telemetryEnabled,
                            onCheckedChange = {
                                haptics.tap()
                                viewModel.setTelemetryEnabled(it)
                                telemetryNoticeRes =
                                    if (it) R.string.privacy_enabled_notice else R.string.privacy_paused_notice
                                telemetryNoticeArg = null
                            },
                            modifier = Modifier.testTag("telemetryOptInSwitch"),
                        )
                    }
                    if (showDevControls) {
                        status?.let { s ->
                            Surface(
                                shape = RoundedCornerShape(12.dp),
                                color = MaterialTheme.colorScheme.surfaceContainerLow,
                                modifier = Modifier.fillMaxWidth(),
                            ) {
                                Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                                    Text(
                                        stringResource(R.string.privacy_install_id, s.installId),
                                        style = MaterialTheme.typography.labelSmall,
                                    )
                                    Text(
                                        stringResource(R.string.privacy_tester_alias, s.testerAlias, s.activeRetrievalMode),
                                        style = MaterialTheme.typography.labelSmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    )
                                    Text(
                                        stringResource(
                                            R.string.privacy_queue_stats,
                                            s.queuedEventCount,
                                            s.feedbackRecordCount,
                                            stringResource(
                                                if (s.sdkConfigured) R.string.privacy_sdk_connected else R.string.privacy_sdk_local,
                                            ),
                                        ),
                                        style = MaterialTheme.typography.labelSmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    )
                                    s.lastFlushError?.let { err ->
                                        Text(
                                            stringResource(R.string.privacy_last_sync, err),
                                            style = MaterialTheme.typography.labelSmall,
                                            color = MaterialTheme.colorScheme.error,
                                        )
                                    }
                                }
                            }
                        }
                    }
                    if (BuildConfig.DEBUG) {
                        Text(stringResource(R.string.privacy_debug_alias), style = MaterialTheme.typography.titleSmall)
                        LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            items(TelemetrySchema.TESTER_ALIAS_PRESETS, key = { it }) { preset ->
                                EntangleExpressiveFilterPill(
                                    selected = (status?.testerAlias ?: testerAliasInput) == preset,
                                    label = preset,
                                    onClick = {
                                        testerAliasInput = preset
                                        viewModel.setTesterAlias(preset)
                                        telemetryNoticeRes = R.string.privacy_alias_set
                                        telemetryNoticeArg = preset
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
                                label = { Text(stringResource(R.string.privacy_custom_alias)) },
                                singleLine = true,
                                modifier = Modifier.weight(1f).testTag("customTesterAliasInput"),
                            )
                            @OptIn(ExperimentalMaterial3ExpressiveApi::class)
                            OutlinedButton(
                                onClick = {
                                    viewModel.setTesterAlias(testerAliasInput)
                                    telemetryNoticeRes = R.string.privacy_alias_updated
                                    telemetryNoticeArg = null
                                },
                                shapes = ButtonDefaults.shapes(),
                                modifier = Modifier.testTag("applyTesterAliasButton"),
                            ) { Text(stringResource(R.string.action_apply)) }
                        }
                    }
                    telemetryNoticeRes?.let { res ->
                        val arg = telemetryNoticeArg
                        Text(
                            if (arg != null) stringResource(res, arg) else stringResource(res),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.primary,
                        )
                    }
                    @OptIn(ExperimentalMaterial3ExpressiveApi::class)
                    val telemetryShapes = ButtonDefaults.shapes()
                    if (showDevControls) {
                        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            @OptIn(ExperimentalMaterial3ExpressiveApi::class)
                            Button(
                                onClick = {
                                    feedbackExportLauncher.launch("entangle-feedback-eval-${BuildConfig.VERSION_NAME}.json")
                                },
                                shapes = telemetryShapes,
                                modifier = Modifier.weight(1f).testTag("exportFeedbackJsonButton"),
                            ) { Text(stringResource(R.string.privacy_export_feedback)) }
                            @OptIn(ExperimentalMaterial3ExpressiveApi::class)
                            OutlinedButton(
                                onClick = {
                                    viewModel.flushTelemetryNow()
                                    telemetryNoticeRes = R.string.privacy_requested_sync
                                    telemetryNoticeArg = null
                                },
                                shapes = telemetryShapes,
                                enabled = telemetryEnabled,
                                modifier = Modifier.weight(1f),
                            ) { Text(stringResource(R.string.privacy_sync_now)) }
                        }
                    }
                    @OptIn(ExperimentalMaterial3ExpressiveApi::class)
                    OutlinedButton(
                        onClick = {
                            viewModel.clearTelemetryData()
                            telemetryNoticeRes = R.string.privacy_cleared_telemetry
                            telemetryNoticeArg = null
                        },
                        shapes = telemetryShapes,
                        modifier = Modifier.fillMaxWidth(),
                    ) { Text(stringResource(R.string.privacy_clear_telemetry)) }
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
                    item { Text(stringResource(R.string.collections_title), style = MaterialTheme.typography.titleLarge) }
                    item {
                        SettingSwitch(
                            title = stringResource(R.string.collections_online_lookup),
                            description =
                                stringResource(R.string.collections_online_lookup_desc),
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
                            Text(
                                stringResource(
                                    if (state.organizingLibrary) R.string.collections_organizing else R.string.collections_auto_organize,
                                ),
                            )
                        }
                    }
                    if (state.categories.isEmpty()) {
                        item { Text(stringResource(R.string.collections_empty), color = MaterialTheme.colorScheme.onSurfaceVariant) }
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
                                        TextButton(onClick = { removingCatId = null }) { Text(stringResource(R.string.action_keep)) }
                                        Button(
                                            colors = ButtonDefaults.buttonColors(containerColor = MaterialTheme.colorScheme.error),
                                            onClick = {
                                                haptics.confirm()
                                                viewModel.removeCategory(cat.id)
                                                removingCatId = null
                                            },
                                        ) { Text(stringResource(R.string.action_remove)) }
                                    } else {
                                        TextButton(onClick = { removingCatId = cat.id }) { Text(stringResource(R.string.action_remove)) }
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
            val currentYear = Year.now().value
            ProfileStatsSheet(
                profile = state.userProfile,
                stats = state.readingStats,
                onSaveProfile = viewModel::saveUserProfile,
                onResetStats = viewModel::resetReadingStats,
                onDismiss = { activeSheet = null },
                finishedBooksCount = state.documents.count { it.finishedInYear(currentYear) },
                highlightsCount =
                    state.libraryAnnotations.count {
                        it.annotation.kind == "highlight" || it.annotation.kind == "note"
                    },
                yearlyBookGoal = state.readingSettings.yearlyBookGoal,
                onChangeYearlyGoal = { goal ->
                    viewModel.updateReadingSettings(state.readingSettings.copy(yearlyBookGoal = goal))
                },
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
            Text(
                stringResource(R.string.settings_title),
                style = MaterialTheme.typography.headlineLarge.copy(fontFamily = FontFamily.Serif),
            )
        }

        item {
            val profile = state.userProfile
            val stats = state.readingStats
            SettingsGroup(stringResource(R.string.settings_group_reader_profile)) {
                SettingsRow(
                    icon = Icons.Default.Person,
                    title = profile.displayName.ifBlank { stringResource(R.string.settings_profile_setup) },
                    subtitle =
                        stringResource(
                            R.string.settings_profile_summary,
                            UserProfileStatsStore.formatReadingDuration(stats.totalReadingMs),
                            stats.currentStreakDays,
                        ),
                    onClick = {
                        haptics.tap()
                        activeSheet = "profile"
                    },
                    tag = "settingsProfileRow",
                )
                HorizontalDivider(Modifier.padding(start = 56.dp))
                SettingsRow(
                    icon = Icons.Default.DateRange,
                    title = stringResource(R.string.settings_history_title),
                    subtitle = stringResource(R.string.settings_history_subtitle),
                    onClick = {
                        haptics.tap()
                        onOpenHistory()
                    },
                    tag = "settingsHistoryRow",
                )
            }
        }

        item {
            SettingsGroup(stringResource(R.string.settings_group_read_aloud)) {
                val phononReady = state.ttsModels.isInstalled(dev.entangle.app.tts.TtsModelVariant.PHONON_31M_CPU)
                val kokoroReady =
                    state.ttsModels.installedForKind(
                        dev.entangle.app.tts.SpeechEngineKind.KOKORO_82M,
                        settings.ttsAllowKokoroCpuAdvanced,
                    ) != null
                val activeVoiceLabel =
                    when {
                        settings.ttsEnginePreference == "system" -> stringResource(R.string.settings_system_voice)
                        kokoroReady && settings.ttsEnginePreference != "phonon_31m" ->
                            stringResource(R.string.settings_kokoro_voice, settings.ttsKokoroVoiceId)
                        phononReady ->
                            stringResource(R.string.settings_phonon_voice, settings.ttsPhononVoiceId.replaceFirstChar { it.uppercase() })
                        else ->
                            stringResource(
                                R.string.settings_voice_pack_missing,
                                formatBinarySize(TtsModelVariant.PHONON_31M_CPU.sizeBytes),
                            )
                    }
                SettingsRow(
                    icon = Icons.Default.Info,
                    title = stringResource(R.string.settings_read_aloud_voices),
                    subtitle =
                        stringResource(
                            R.string.settings_voice_subtitle,
                            activeVoiceLabel,
                            dev.entangle.app.tts.NarrationProfile
                                .fromId(settings.ttsNarrationProfile)
                                .label,
                        ),
                    onClick = {
                        haptics.tap()
                        activeSheet = "tts"
                    },
                    tag = "settingsTts",
                )
            }

            SettingsGroup(stringResource(R.string.settings_group_aesthetics)) {
                SettingsRow(
                    icon = Icons.Default.Settings,
                    title = stringResource(R.string.settings_appearance),
                    subtitle = stringResource(R.string.settings_appearance_subtitle),
                    onClick = {
                        haptics.tap()
                        activeSheet = "appearance"
                    },
                    tag = "settingsAppearance",
                )
                HorizontalDivider(Modifier.padding(start = 56.dp))
                SettingsRow(
                    icon = Icons.Default.Search,
                    title = stringResource(R.string.settings_library_locations),
                    subtitle =
                        if (state.bookFolders.isEmpty()) {
                            stringResource(R.string.settings_configure_folders)
                        } else {
                            stringResource(
                                if (state.bookFolders.size == 1) R.string.settings_folder_linked else R.string.settings_folders_linked,
                                state.bookFolders.size,
                            )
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
            SettingsGroup(stringResource(R.string.settings_group_knowledge)) {
                SettingsRow(
                    icon = Icons.Default.Build,
                    title = stringResource(R.string.settings_terminology),
                    subtitle =
                        stringResource(
                            R.string.settings_terminology_summary,
                            state.terminologyEntryCount,
                            (state.semanticProgress?.embeddedPassages ?: 0u).toInt(),
                        ),
                    onClick = {
                        haptics.tap()
                        activeSheet = "retrieval"
                    },
                    tag = "settingsTerminology",
                )
                HorizontalDivider(Modifier.padding(start = 56.dp))
                SettingsRow(
                    icon = Icons.Default.Settings,
                    title = stringResource(R.string.settings_openrouter),
                    subtitle =
                        if (state.openRouter.enabled) {
                            stringResource(R.string.settings_openrouter_connected, state.openRouter.modelId)
                        } else {
                            stringResource(R.string.settings_openrouter_optional)
                        },
                    onClick = {
                        haptics.tap()
                        activeSheet = "openrouter"
                    },
                    tag = "openRouterSettings",
                )
                HorizontalDivider(Modifier.padding(start = 56.dp))
                SettingsRow(
                    icon = Icons.Default.Search,
                    title = stringResource(R.string.settings_collections),
                    subtitle = stringResource(R.string.settings_collections_count, state.categories.size),
                    onClick = {
                        haptics.tap()
                        activeSheet = "collections"
                    },
                )
            }
        }

        item {
            val cloud = state.cloudSettings
            val streamText = stringResource(if (cloud.remotePdfStreamingEnabled) R.string.common_on else R.string.common_off)
            SettingsGroup(stringResource(R.string.settings_group_drive)) {
                SettingsRow(
                    icon = Icons.Default.Build,
                    title = stringResource(R.string.settings_storage),
                    subtitle =
                        stringResource(
                            R.string.settings_storage_summary,
                            formatBinarySize(state.localPdfCacheBytes),
                            cloud.cacheBudget.label,
                            streamText,
                        ),
                    onClick = {
                        haptics.tap()
                        activeSheet = "cloudLifecycle"
                    },
                    tag = "settingsCloudLifecycle",
                )
                HorizontalDivider(Modifier.padding(start = 56.dp))
                SettingsRow(
                    icon = Icons.Default.Settings,
                    title = stringResource(R.string.settings_google_drive),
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
                    title = stringResource(R.string.settings_recovery),
                    subtitle = stringResource(R.string.settings_recovery_subtitle),
                    onClick = {
                        haptics.tap()
                        activeSheet = "knowledgeVault"
                    },
                    tag = "settingsKnowledgeVault",
                )
            }
        }

        item {
            SettingsGroup(stringResource(R.string.settings_group_storage)) {
                val clearedNotice = stringResource(R.string.settings_cache_cleared)
                SettingsRow(
                    icon = Icons.Default.Delete,
                    title = stringResource(R.string.settings_clear_cache),
                    subtitle = cacheNotice ?: stringResource(R.string.settings_cache_summary, formatBinarySize(state.cacheBytes)),
                    onClick = {
                        haptics.confirm()
                        viewModel.clearAppCache()
                        cacheNotice = clearedNotice
                    },
                )
            }
        }

        item {
            val status = state.telemetryStatus
            val enabled = status?.telemetryEnabled ?: BuildConfig.TELEMETRY_DEFAULT_ENABLED
            SettingsGroup(stringResource(R.string.settings_group_privacy)) {
                SettingsRow(
                    icon = Icons.Default.Lock,
                    title = stringResource(R.string.settings_telemetry),
                    subtitle =
                        if (enabled) {
                            stringResource(
                                R.string.settings_telemetry_opted_in,
                                status?.testerAlias ?: BuildConfig.TELEMETRY_TESTER_ALIAS,
                                status?.queuedEventCount ?: 0,
                            )
                        } else {
                            stringResource(R.string.settings_telemetry_disabled)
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
            SettingsGroup(stringResource(R.string.settings_group_about)) {
                SettingsRow(
                    icon = Icons.Default.Info,
                    title = stringResource(R.string.settings_about),
                    subtitle =
                        devUnlockNotice
                            ?: stringResource(
                                R.string.settings_about_summary,
                                BuildConfig.VERSION_NAME,
                                state.documents.size,
                            ),
                    showChevron = false,
                    onClick =
                        if (BuildConfig.DEBUG) {
                            null
                        } else {
                            {
                                aboutTapCount++
                                if (aboutTapCount >= 7) {
                                    aboutTapCount = 0
                                    val next = !settings.developerOptionsEnabled
                                    viewModel.updateReadingSettings(settings.copy(developerOptionsEnabled = next))
                                    devUnlockNotice =
                                        if (next) developerEnabledNotice else developerHiddenNotice
                                }
                            }
                        },
                )
                HorizontalDivider(Modifier.padding(start = 56.dp))
                SettingsRow(
                    icon = Icons.Default.Info,
                    title = stringResource(R.string.settings_app_updates),
                    subtitle =
                        when {
                            update.downloading ->
                                stringResource(R.string.settings_update_downloading, update.availableRelease?.versionName ?: "")
                            update.readyApkVersion != null ->
                                stringResource(R.string.settings_update_ready, update.readyApkVersion)
                            update.availableRelease != null ->
                                stringResource(R.string.settings_update_available, update.availableRelease.versionName)
                            else ->
                                update.statusNotice?.resolve() ?: stringResource(R.string.settings_update_current, BuildConfig.VERSION_NAME)
                        },
                    onClick = {
                        haptics.tap()
                        activeSheet = "updates"
                        viewModel.checkForAppUpdates(manual = true)
                    },
                    tag = "settingsAppUpdates",
                )
                if (showDevControls) {
                    HorizontalDivider(Modifier.padding(start = 56.dp))
                    SettingsRow(
                        icon = Icons.Default.Build,
                        title = stringResource(R.string.settings_local_engine),
                        subtitle = state.engineSummary,
                        showChevron = false,
                    )
                    DebugDiagnosticsSettingsSection(onOpenSheet = { haptics.tap() })
                }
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
    onClick: (() -> Unit)? = null,
) {
    Row(
        Modifier
            .fillMaxWidth()
            .then(if (tag != null) Modifier.testTag(tag) else Modifier)
            .clip(RoundedCornerShape(12.dp))
            .then(if (onClick != null) Modifier.clickable(onClick = onClick) else Modifier)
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
    showDevDetails: Boolean = false,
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
        showDevDetails = showDevDetails,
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
    showDevDetails: Boolean = false,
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
            model == null -> stringResource(R.string.semantic_no_model)
            !model.filesAvailable -> stringResource(R.string.semantic_model_files_missing)
            else -> stringResource(R.string.semantic_ready)
        }
    val indexStatus =
        when {
            workState == WorkInfo.State.RUNNING && working -> stringResource(R.string.semantic_status_indexing)
            working -> stringResource(R.string.semantic_status_queued)
            model?.lastError != null -> stringResource(R.string.semantic_status_indexing_failed)
            model == null || embedded == 0u && !model.autoIndex -> stringResource(R.string.semantic_status_waiting)
            total == embedded && total != 0u -> stringResource(R.string.semantic_status_complete)
            !model.autoIndex -> stringResource(R.string.semantic_status_paused)
            else -> stringResource(R.string.semantic_status_ready_resume)
        }
    Text(stringResource(R.string.semantic_indexing_title), style = MaterialTheme.typography.titleSmall)
    if (model != null) {
        Text(
            if (showDevDetails) {
                "${model.modelId} · ${model.modelVersion}"
            } else {
                stringResource(R.string.semantic_model_summary, model.modelVersion)
            },
            style = MaterialTheme.typography.bodyMedium,
        )
    }
    Text(modelStatus, style = MaterialTheme.typography.bodySmall)
    if (model != null) {
        Text(
            stringResource(R.string.semantic_progress, indexStatus, embedded.toInt(), total.toInt(), (fraction * 100).toInt()),
            style = MaterialTheme.typography.bodySmall,
        )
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
                    stringResource(R.string.semantic_working)
                } else if (model == null) {
                    stringResource(R.string.semantic_import_zip)
                } else {
                    stringResource(R.string.semantic_replace_zip)
                },
            )
        }
        if (model != null) {
            TextButton(onClick = onRemove, enabled = !busy) { Text(stringResource(R.string.semantic_remove_model)) }
        }
    }
    if (model != null) {
        if (working) {
            TextButton(
                onClick = onPause,
                enabled = !busy,
                modifier = Modifier.testTag("cancelSemanticIndexButton"),
            ) { Text(stringResource(R.string.semantic_cancel_indexing)) }
        } else {
            Button(
                onClick = onStart,
                enabled = model.filesAvailable && !busy,
                modifier = Modifier.testTag("startSemanticIndexButton"),
            ) {
                Text(
                    when {
                        total != 0u && total == embedded -> stringResource(R.string.semantic_check_index)
                        embedded != 0u || model.lastError != null -> stringResource(R.string.semantic_resume_indexing)
                        else -> stringResource(R.string.semantic_start_indexing)
                    },
                )
            }
        }
    }
}
