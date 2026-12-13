package dev.entangle.app.diagnostics

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material.icons.filled.Build
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Checkbox
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import dev.entangle.app.BuildConfig
import dev.entangle.app.telemetry.EntangleTelemetry
import dev.entangle.app.telemetry.TelemetrySchema
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun DebugDiagnosticsSettingsSectionUi(onOpenSheet: () -> Unit) {
    val context = LocalContext.current
    val summary by PlatformDiagnostics.summaryFlow.collectAsState()
    var showSheet by rememberSaveable { mutableStateOf(false) }
    var confirmClear by rememberSaveable { mutableStateOf(false) }
    var notice by rememberSaveable { mutableStateOf<String?>(null) }
    var telemetryStatus by rememberSaveable { mutableStateOf<String?>(null) }
    var consentSingleConnectionText by rememberSaveable { mutableStateOf(false) }
    var customAlias by rememberSaveable { mutableStateOf(EntangleTelemetry.testerAlias()) }
    val scope = rememberCoroutineScope()

    LaunchedEffect(showSheet) {
        PlatformDiagnostics.init(context)
        PlatformDiagnostics.refreshSummaryAsync()
        customAlias = EntangleTelemetry.testerAlias()
        EntangleTelemetry.statusSnapshot()?.let { st ->
            telemetryStatus =
                "ID ${st.installId.take(8)}… · ${st.testerAlias} · ${st.activeRetrievalMode} · " +
                "${if (st.telemetryEnabled) "on" else "off"} · PostHog ${if (st.sdkConfigured) "ok" else "local"}"
        }
    }

    val feedbackSaveLauncher =
        rememberLauncherForActivityResult(
            ActivityResultContracts.CreateDocument("application/json"),
        ) { uri ->
            if (uri != null) {
                scope.launch {
                    val saved =
                        withContext(Dispatchers.IO) {
                            runCatching {
                                val json = EntangleTelemetry.exportFeedbackEvaluationJson()
                                context.contentResolver.openOutputStream(uri)?.use { out ->
                                    out.write(json.toByteArray(Charsets.UTF_8))
                                }
                            }.isSuccess
                        }
                    notice = if (saved) "Saved evaluation feedback JSON." else "Could not write feedback file."
                }
            }
        }

    val singleConnLauncher =
        rememberLauncherForActivityResult(
            ActivityResultContracts.CreateDocument("application/json"),
        ) { uri ->
            if (uri != null) {
                scope.launch {
                    val saved =
                        withContext(Dispatchers.IO) {
                            runCatching {
                                val client = EntangleTelemetry.clientOrNull()
                                val latest = client?.feedbackStore?.snapshotRecords()?.lastOrNull()
                                val json =
                                    if (client != null && latest != null) {
                                        client.exportSingleConnectionDiagnosticJson(
                                            retrievalRequestId = latest.retrievalRequestId,
                                            connectionId = latest.connectionId,
                                            statementId = latest.statementId,
                                            channel = latest.channel,
                                            rank = latest.rank,
                                            retrievalMode = latest.retrievalMode,
                                            sourceDocumentId = latest.sourceDocumentRef,
                                            targetDocumentId = latest.targetDocumentRef,
                                            sourcePassageId = latest.sourceDocumentRef,
                                            targetPassageId = latest.targetDocumentRef,
                                            relationshipType = "RATED_CONNECTION",
                                            verificationStatus = latest.vote,
                                            score = 0.0,
                                            sourceExcerpt =
                                                if (consentSingleConnectionText) {
                                                    "Local consented diagnostic record (open in reader for passage view)"
                                                } else {
                                                    null
                                                },
                                            targetExcerpt = null,
                                            explanation = latest.feedbackReason,
                                            userConsentedLocalOnly = consentSingleConnectionText,
                                        )
                                    } else {
                                        """{"schemaVersion":${TelemetrySchema.SCHEMA_VERSION},"note":"No rated connections yet"}"""
                                    }
                                context.contentResolver.openOutputStream(uri)?.use { out ->
                                    out.write(json.toByteArray(Charsets.UTF_8))
                                }
                            }.isSuccess
                        }
                    notice = if (saved) "Saved single-connection local diagnostic JSON." else "Could not write diagnostic file."
                }
            }
        }

    val saveLauncher =
        rememberLauncherForActivityResult(
            ActivityResultContracts.CreateDocument("application/json"),
        ) { uri ->
            if (uri != null) {
                scope.launch {
                    val saved =
                        withContext(Dispatchers.IO) {
                            runCatching {
                                val json = PlatformDiagnostics.exportAuditBundleJson(context)
                                context.contentResolver.openOutputStream(uri)?.use { out ->
                                    out.write(json.toByteArray(Charsets.UTF_8))
                                }
                            }.isSuccess
                        }
                    notice = if (saved) "Saved debug audit bundle." else "Could not write export file."
                }
            }
        }

    HorizontalDivider(Modifier.padding(start = 56.dp))
    Row(
        Modifier
            .fillMaxWidth()
            .testTag("debugDiagnosticsRow")
            .clip(RoundedCornerShape(12.dp))
            .clickable {
                onOpenSheet()
                showSheet = true
            }.padding(horizontal = 14.dp, vertical = 14.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Box(
            Modifier
                .size(34.dp)
                .clip(RoundedCornerShape(10.dp))
                .background(MaterialTheme.colorScheme.secondaryContainer),
            contentAlignment = Alignment.Center,
        ) {
            Icon(
                Icons.Default.Build,
                null,
                tint = MaterialTheme.colorScheme.onSecondaryContainer,
                modifier = Modifier.size(18.dp),
            )
        }
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Text("Diagnostics & Audit Logs (Debug Only)", style = MaterialTheme.typography.titleSmall)
            val kb = summary.logBytes / 1024.0
            Text(
                "${"%.1f".format(summary.totalActiveMinutes)} min active · ${summary.totalEvents} events · ${"%.1f".format(kb)} KB",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        Icon(Icons.AutoMirrored.Filled.KeyboardArrowRight, null, tint = MaterialTheme.colorScheme.onSurfaceVariant)
    }

    if (showSheet) {
        ModalBottomSheet(
            onDismissRequest = {
                confirmClear = false
                showSheet = false
            },
            sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
        ) {
            Column(
                Modifier
                    .fillMaxWidth()
                    .heightIn(max = 640.dp)
                    .verticalScroll(rememberScrollState())
                    .padding(horizontal = 20.dp, vertical = 12.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                Text("Debug Audit & Diagnostics", style = MaterialTheme.typography.titleLarge)
                Text(
                    "Excluded from release builds · ${BuildConfig.VERSION_NAME} (#${BuildConfig.VERSION_CODE})",
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.primary,
                )

                Surface(
                    shape = RoundedCornerShape(14.dp),
                    color = MaterialTheme.colorScheme.surfaceContainerLow,
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        Text(
                            "Usage: ${"%.1f".format(summary.totalActiveMinutes)} min across ${summary.sessionsCount} sessions",
                            style = MaterialTheme.typography.bodyMedium,
                        )
                        Text(
                            "Books opened: ${summary.documentsOpened} · Page turns: ${summary.pageTurns}",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                        Text(
                            "Double-taps: ${summary.passagesDoubleTapped} · Shown: ${summary.totalConnectionsShown} · Clicked: ${summary.connectionsClicked} · Read: ${summary.connectedPassagesOpened}",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                        val votes = summary.thumbsUpCount + summary.thumbsDownCount
                        val accuracyText =
                            if (votes > 0) {
                                "${(100.0 * summary.thumbsUpCount / votes).toInt()}% helpful"
                            } else {
                                "No votes yet"
                            }
                        Text(
                            "Ratings: 👍 ${summary.thumbsUpCount} / 👎 ${summary.thumbsDownCount} ($accuracyText)",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.primary,
                        )
                        telemetryStatus?.let { st ->
                            Text(st, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                    }
                }

                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    TelemetrySchema.TESTER_ALIAS_PRESETS.forEach { preset ->
                        FilterChip(
                            selected = customAlias == preset,
                            onClick = {
                                customAlias = EntangleTelemetry.setTesterAlias(preset)
                                notice = "Tester alias set to $customAlias"
                            },
                            label = { Text(preset) },
                        )
                    }
                }
                Row(
                    Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    OutlinedTextField(
                        value = customAlias,
                        onValueChange = { customAlias = it },
                        label = { Text("Custom tester alias") },
                        singleLine = true,
                        modifier = Modifier.weight(1f),
                    )
                    OutlinedButton(onClick = {
                        customAlias = EntangleTelemetry.setTesterAlias(customAlias)
                        notice = "Tester alias set to $customAlias"
                    }) { Text("Set") }
                }

                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Checkbox(
                        checked = consentSingleConnectionText,
                        onCheckedChange = { consentSingleConnectionText = it },
                    )
                    Text(
                        "Consent to include local diagnostic details for latest rated connection (local export only)",
                        style = MaterialTheme.typography.bodySmall,
                    )
                }

                notice?.let { msg ->
                    Text(msg, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.primary)
                }

                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    Button(
                        onClick = { saveLauncher.launch("entangle-audit-${BuildConfig.VERSION_NAME}.json") },
                        modifier = Modifier.weight(1f),
                    ) { Text("Save Audit") }
                    Button(
                        onClick = { feedbackSaveLauncher.launch("entangle-feedback-${BuildConfig.VERSION_NAME}.json") },
                        modifier = Modifier.weight(1f),
                    ) { Text("Export Feedback") }
                }
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    OutlinedButton(
                        onClick = { singleConnLauncher.launch("entangle-single-conn-${BuildConfig.VERSION_NAME}.json") },
                        modifier = Modifier.weight(1f),
                    ) { Text("Export 1 Connection") }
                    OutlinedButton(
                        onClick = {
                            scope.launch {
                                val ok =
                                    withContext(Dispatchers.IO) {
                                        runCatching { PlatformDiagnostics.shareAuditBundle(context) }.isSuccess
                                    }
                                if (!ok) notice = "Could not share audit file."
                            }
                        },
                        modifier = Modifier.weight(1f),
                    ) { Text("Share Report") }
                }

                if (summary.recentLines.isNotEmpty()) {
                    Text("Recent events", style = MaterialTheme.typography.titleSmall)
                    Surface(
                        shape = RoundedCornerShape(12.dp),
                        color = MaterialTheme.colorScheme.surfaceContainerLowest,
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Column(Modifier.padding(10.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                            summary.recentLines.forEach { line ->
                                Text(
                                    line,
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            }
                        }
                    }
                }

                HorizontalDivider()

                if (confirmClear) {
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                        OutlinedButton(onClick = { confirmClear = false }, modifier = Modifier.weight(1f)) { Text("Keep logs") }
                        Button(
                            colors = ButtonDefaults.buttonColors(containerColor = MaterialTheme.colorScheme.error),
                            onClick = {
                                PlatformDiagnostics.clearLogs(context)
                                confirmClear = false
                                notice = "Cleared stored audit logs."
                            },
                            modifier = Modifier.weight(1f),
                        ) { Text("Confirm clear") }
                    }
                } else {
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                        TextButton(onClick = { confirmClear = true }) { Text("Clear logs") }
                        TextButton(onClick = { showSheet = false }) { Text("Done") }
                    }
                }
            }
        }
    }
}
