package dev.entangle.app.ui

import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.unit.dp
import dev.entangle.app.R
import dev.entangle.app.core.AppState
import dev.entangle.app.core.EntangleViewModel
import dev.entangle.app.domain.CacheBudgetOption
import dev.entangle.app.domain.CloudSettingsSummary

@Composable
internal fun DriveHeading() {
    Row(horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically) {
        Image(painterResource(R.drawable.ic_google_drive), contentDescription = null, modifier = Modifier.size(36.dp))
        Text("Google Drive", style = MaterialTheme.typography.headlineSmall)
    }
}

internal fun driveConnectionStatus(cloud: CloudSettingsSummary): String =
    when {
        !cloud.googleDriveConfigured -> "Drive setup is missing from this build."
        cloud.googleDriveNeedsAuthorization -> "Reconnect ${cloud.googleAccountEmail.orEmpty()}"
        cloud.googleDriveConnected -> "Connected as ${cloud.googleAccountEmail}"
        else -> "Google Drive disconnected"
    }

@Composable
internal fun DriveConnectionDetails(state: AppState) {
    Text(driveConnectionStatus(state.cloudSettings), modifier = Modifier.testTag("driveConnectionStatus"))
    if (!state.cloudSettings.googleDriveConfigured) {
        Text(
            "To enable Drive, register the Android package and signing SHA-1 with Google, then build with " +
                "ENTANGLE_GOOGLE_DRIVE_ENABLED=true.",
            style = MaterialTheme.typography.bodySmall,
        )
    }
    Text("Entangle can access books you select in Drive and files it creates there.", style = MaterialTheme.typography.bodyMedium)
}

@Composable
internal fun DriveImportStatus(state: AppState) {
    if (state.driveImportsQueued > 0 || state.driveImportsRunning > 0) {
        Text(
            "${state.driveImportsQueued} queued · ${state.driveImportsRunning} importing or indexing",
            style = MaterialTheme.typography.bodySmall,
            modifier = Modifier.testTag("driveImportStatus"),
        )
    }
    state.activeDriveImport?.let { item ->
        Text("${item.phase} · ${item.title}", style = MaterialTheme.typography.bodySmall)
        if (item.total > 0) {
            LinearProgressIndicator(
                progress = { (item.completed.toDouble() / item.total).toFloat().coerceIn(0f, 1f) },
                modifier = Modifier.fillMaxWidth(),
            )
        }
    }
    state.driveImportIssue?.let { Text(it, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall) }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun GoogleDriveSheet(
    state: AppState,
    viewModel: EntangleViewModel,
    onConnectDrive: (Boolean) -> Unit,
    onPickDrive: () -> Unit,
    onDismiss: () -> Unit,
) {
    val cloud = state.cloudSettings
    var choosingUpload by rememberSaveable { mutableStateOf(false) }
    val uploadable = remember(state.documents) { state.documents.filter { it.cachedLocally && !it.isAvailableRemotely } }
    ModalBottomSheet(onDismissRequest = onDismiss, sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)) {
        LazyColumn(
            Modifier.fillMaxWidth().padding(horizontal = 24.dp, vertical = 12.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            item { DriveHeading() }
            item { Column(verticalArrangement = Arrangement.spacedBy(8.dp)) { DriveConnectionDetails(state) } }
            if (cloud.googleDriveConnected) {
                item {
                    Button(onClick = onPickDrive, enabled = !state.cloudBusy, modifier = Modifier.testTag("pickDriveBooks")) {
                        Text("Select books from Google Drive")
                    }
                }
                item {
                    OutlinedButton(onClick = { choosingUpload = !choosingUpload }, enabled = !state.cloudBusy && uploadable.isNotEmpty()) {
                        Text("Upload a local original")
                    }
                }
                if (choosingUpload) {
                    items(uploadable, key = { it.id }) { book ->
                        TextButton(onClick = {
                            choosingUpload = false
                            viewModel.uploadDocumentToDrive(book)
                        }) { Text(book.title) }
                    }
                }
                item {
                    TextButton(onClick = viewModel::syncDriveBooks, enabled = !state.cloudBusy) { Text("Check for updated editions") }
                }
            } else {
                item {
                    Button(onClick = { onConnectDrive(false) }, enabled = !state.cloudBusy, modifier = Modifier.testTag("connectDrive")) {
                        Text(if (cloud.googleDriveNeedsAuthorization) "Reconnect Google Drive" else "Connect Google Drive")
                    }
                }
            }
            if (cloud.googleAccountEmail != null && cloud.googleDriveConfigured) {
                item {
                    TextButton(onClick = { onConnectDrive(true) }, enabled = !state.cloudBusy) { Text("Switch Google account") }
                }
                item {
                    TextButton(onClick = viewModel::disconnectGoogleDrive, enabled = !state.cloudBusy) { Text("Disconnect Google Drive") }
                }
            }
            item { DriveImportStatus(state) }
            state.activeDriveImport?.let { progress ->
                item {
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        TextButton(onClick = { viewModel.stopDriveImport(progress, pause = true) }) { Text("Pause import") }
                        TextButton(onClick = { viewModel.stopDriveImport(progress, pause = false) }) { Text("Cancel import") }
                    }
                }
            }
            items(state.stoppedDriveImports, key = { it.jobId }) { progress ->
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                    Text(progress.title, Modifier.weight(1f))
                    TextButton(
                        onClick = { viewModel.requeueDriveImport(progress) },
                        enabled =
                            cloud.googleDriveConnected && !state.cloudBusy,
                    ) {
                        Text(if (progress.phase == "Paused") "Resume import" else "Retry import")
                    }
                }
            }
            state.cloudNotice?.let { item { Text(it, style = MaterialTheme.typography.bodySmall) } }
            state.error?.let { item { Text(it, color = MaterialTheme.colorScheme.error) } }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun CloudLifecycleSheet(
    state: AppState,
    viewModel: EntangleViewModel,
    onDismiss: () -> Unit,
) {
    val cloud = state.cloudSettings
    ModalBottomSheet(onDismissRequest = onDismiss, sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)) {
        Column(
            Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(horizontal = 24.dp, vertical = 12.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Text("Storage & offline reading", style = MaterialTheme.typography.titleLarge)
            val pins = state.offlinePins.size
            Text("${formatStorage(state.localPdfCacheBytes)} of originals and cached PDF data · $pins pinned")
            Text("${formatStorage(state.libraryIndexBytes)} of library data", style = MaterialTheme.typography.bodySmall)
            Text("Drive cache budget", style = MaterialTheme.typography.titleSmall)
            CacheBudgetOption.entries.forEach { budget ->
                FilterChip(
                    selected = cloud.cacheBudget == budget,
                    onClick = {
                        viewModel.updateCloudLifecycleOptions(
                            budget,
                            cloud.autoEvictAfterUpload,
                            cloud.remotePdfStreamingEnabled,
                        )
                    },
                    label = { Text(budget.label) },
                )
            }
            StorageSwitch("Stream PDFs from Google Drive", cloud.remotePdfStreamingEnabled) {
                viewModel.updateCloudLifecycleOptions(cloud.cacheBudget, cloud.autoEvictAfterUpload, it)
            }
            StorageSwitch("Remove device copy after a verified upload", cloud.autoEvictAfterUpload) {
                viewModel.updateCloudLifecycleOptions(cloud.cacheBudget, it, cloud.remotePdfStreamingEnabled)
            }
            OutlinedButton(onClick = viewModel::runLruCacheEvictionNow, enabled = !state.cloudBusy) { Text("Apply cache budget") }
            Text("Use a book's menu in the library to keep its original offline.", style = MaterialTheme.typography.bodySmall)
            state.cloudNotice?.let { Text(it, style = MaterialTheme.typography.bodySmall) }
            state.error?.let { Text(it, color = MaterialTheme.colorScheme.error) }
        }
    }
}

@Composable
private fun StorageSwitch(
    label: String,
    checked: Boolean,
    onChange: (Boolean) -> Unit,
) {
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        Text(label, Modifier.weight(1f))
        Switch(checked = checked, onCheckedChange = onChange)
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun RecoveryFileSheet(
    state: AppState,
    viewModel: EntangleViewModel,
    onDismiss: () -> Unit,
    importOnly: Boolean = false,
) {
    var source by rememberSaveable { mutableStateOf<Uri?>(null) }
    var exportCode by remember { mutableStateOf("") }
    var importCode by remember { mutableStateOf("") }
    val pickSource =
        rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
            if (uri != null) {
                source = uri
                importCode = ""
                viewModel.dismissError()
            }
        }
    val pickDestination =
        rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/octet-stream")) { uri ->
            if (uri != null && exportCode.isNotBlank()) viewModel.exportLocalEncryptedVault(uri, exportCode)
        }
    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
    ) {
        Column(
            Modifier
                .fillMaxWidth()
                .heightIn(max = 600.dp)
                .imePadding()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 24.dp, vertical = 12.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Text(if (importOnly) "Import recovery file" else "Recovery files", style = MaterialTheme.typography.titleLarge)
            Text(
                "A recovery file contains your index, notes, highlights and reading positions. " +
                    "Keep the file and its recovery code somewhere accessible after reinstalling.",
                style = MaterialTheme.typography.bodyMedium,
            )
            if (!importOnly) {
                if (exportCode.isEmpty()) {
                    OutlinedButton(onClick = { exportCode = viewModel.newRecoveryCode() }, enabled = !state.cloudBusy) {
                        Text("Export recovery file")
                    }
                } else {
                    Text("Copy this recovery code before exporting.", style = MaterialTheme.typography.titleSmall)
                    SelectionContainer { Text(exportCode) }
                    OutlinedButton(onClick = { pickDestination.launch("Entangle-recovery.etg2") }, enabled = !state.cloudBusy) {
                        Text("Choose export location")
                    }
                }
            }
            if (state.documents.isNotEmpty()) {
                Text("Importing a recovery snapshot requires an empty library.", style = MaterialTheme.typography.bodySmall)
            }
            OutlinedButton(onClick = { pickSource.launch(arrayOf("*/*")) }, enabled = !state.cloudBusy && state.documents.isEmpty()) {
                Text("Choose recovery file")
            }
            val selectedSource = source
            if (selectedSource != null && state.documents.isEmpty()) {
                OutlinedTextField(
                    value = importCode,
                    onValueChange = { importCode = it },
                    singleLine = true,
                    label = { Text("Recovery code") },
                    modifier = Modifier.fillMaxWidth(),
                )
                Button(
                    onClick = { viewModel.importLocalEncryptedVault(selectedSource, importCode) },
                    enabled = importCode.isNotBlank() && !state.cloudBusy,
                ) { Text("Verify and import") }
            }
            state.cloudNotice?.let { Text(it, style = MaterialTheme.typography.bodySmall) }
            state.error?.let { Text(it, color = MaterialTheme.colorScheme.error) }
        }
    }
}

private fun formatStorage(bytes: Long): String = "%.1f MB".format(bytes / 1_000_000.0)
