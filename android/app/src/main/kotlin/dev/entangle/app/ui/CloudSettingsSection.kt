package dev.entangle.app.ui

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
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
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import dev.entangle.app.core.AppState
import dev.entangle.app.core.EntangleViewModel
import dev.entangle.app.domain.CacheBudgetOption
import dev.entangle.app.domain.RemoteCatalogEntry

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun CloudLifecycleSheet(
    state: AppState,
    viewModel: EntangleViewModel,
    onDismiss: () -> Unit,
) {
    val cloud = state.cloudSettings
    val pdfMb = state.localPdfCacheBytes / (1024.0 * 1024.0)
    val offloadedCount = state.documents.count { it.isAvailableRemotely && !it.cachedLocally }
    val remoteCount = state.documents.count { it.isAvailableRemotely }

    ModalBottomSheet(
        onDismissRequest = onDismiss,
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
            Text("PDF Cache & Lifecycle", style = MaterialTheme.typography.titleLarge)
            Text(
                "Local PDF files: ${"%.1f".format(
                    pdfMb,
                )} MB · $remoteCount cloud-backed ($offloadedCount offloaded). Search, connections, and graph remain offline.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            state.cloudNotice?.let {
                Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.primary)
            }
            state.error?.let {
                Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error)
            }
            Text("Local PDF Cache Budget", style = MaterialTheme.typography.titleSmall)
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                CacheBudgetOption.entries.forEach { option ->
                    FilterChip(
                        selected = cloud.cacheBudget == option,
                        onClick = {
                            viewModel.updateCloudLifecycleOptions(
                                option,
                                cloud.autoUploadToSourceProvider,
                                cloud.autoEvictAfterUpload,
                                cloud.remotePdfStreamingEnabled,
                                cloud.preferredSourceProvider,
                            )
                        },
                        label = { Text(option.label) },
                    )
                }
            }
            OutlinedButton(
                onClick = { viewModel.runLruCacheEvictionNow() },
                enabled = !state.cloudBusy,
                modifier = Modifier.fillMaxWidth(),
            ) {
                Text("Enforce Cache Budget (Evict Oldest Cloud PDFs)")
            }
            HorizontalDivider()
            CloudSwitchRow(
                title = "Remote PDF page streaming",
                description = "Stream individual pages via HTTP Range when inspecting an offloaded book's original page.",
                checked = cloud.remotePdfStreamingEnabled,
            ) { enabled ->
                viewModel.updateCloudLifecycleOptions(
                    cloud.cacheBudget,
                    cloud.autoUploadToSourceProvider,
                    cloud.autoEvictAfterUpload,
                    enabled,
                    cloud.preferredSourceProvider,
                )
            }
            CloudSwitchRow(
                title = "Auto-offload after manual upload",
                description = "Delete local PDF copy after uploading to Cloud once indexing finishes.",
                checked = cloud.autoEvictAfterUpload,
            ) { enabled ->
                viewModel.updateCloudLifecycleOptions(
                    cloud.cacheBudget,
                    cloud.autoUploadToSourceProvider,
                    enabled,
                    cloud.remotePdfStreamingEnabled,
                    cloud.preferredSourceProvider,
                )
            }
            Text("Preferred Source Cloud", style = MaterialTheme.typography.titleSmall)
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                listOf("google_drive" to "Google Drive", "s3" to "S3", "webdav" to "WebDAV").forEach { (id, label) ->
                    FilterChip(
                        selected = cloud.preferredSourceProvider == id,
                        onClick = {
                            viewModel.updateCloudLifecycleOptions(
                                cloud.cacheBudget,
                                cloud.autoUploadToSourceProvider,
                                cloud.autoEvictAfterUpload,
                                cloud.remotePdfStreamingEnabled,
                                id,
                            )
                        },
                        label = { Text(label) },
                    )
                }
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun GoogleDriveSheet(
    state: AppState,
    viewModel: EntangleViewModel,
    onDismiss: () -> Unit,
) {
    val context = LocalContext.current
    val cloud = state.cloudSettings
    // Keep OAuth credentials out of saved instance state.
    var clientIdInput by remember { mutableStateOf("") }
    var clientSecretInput by remember { mutableStateOf("") }
    var showCatalog by rememberSaveable { mutableStateOf(false) }

    if (showCatalog) {
        RemoteCatalogDialog(
            title = "Google Drive Books (Entangle Library)",
            entries = state.remoteCatalog,
            busy = state.cloudBusy,
            onRefresh = { viewModel.loadRemoteCatalog("google_drive") },
            onImport = { entry -> viewModel.importRemoteCatalogBook(entry) },
            onDismiss = { showCatalog = false },
        )
    }

    ModalBottomSheet(
        onDismissRequest = onDismiss,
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
            Text("Google Drive (Books Only)", style = MaterialTheme.typography.titleLarge)
            Text(
                "Uses the non-sensitive drive.file scope via PKCE sign-in. Entangle stores your books in 'Entangle Library' on Drive and never backs up app databases to Google Drive.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Text(
                if (cloud.googleDriveConnected) {
                    "Connected: ${cloud.googleAccountEmail ?: "Google Account"}"
                } else {
                    "Status: Not signed in"
                },
                style = MaterialTheme.typography.titleSmall,
                color = if (cloud.googleDriveConnected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurface,
            )
            state.cloudNotice?.let {
                Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.primary)
            }
            state.error?.let {
                Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error)
            }
            if (!cloud.googleBuiltInClient) {
                OutlinedTextField(
                    value = clientIdInput,
                    onValueChange = { clientIdInput = it },
                    label = {
                        Text(
                            if (cloud.googleClientIdConfigured) {
                                "Google OAuth Client ID (configured)"
                            } else {
                                "Google OAuth Client ID (Desktop app)"
                            },
                        )
                    },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth().testTag("googleClientIdInput"),
                )
                OutlinedTextField(
                    value = clientSecretInput,
                    onValueChange = { clientSecretInput = it },
                    label = { Text("Client Secret (required for Desktop OAuth)") },
                    visualTransformation = PasswordVisualTransformation(),
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth().testTag("googleClientSecretInput"),
                )
            }
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                if (!cloud.googleBuiltInClient) {
                    OutlinedButton(
                        onClick = {
                            if (clientIdInput.isNotBlank()) {
                                viewModel.saveGoogleClientId(clientIdInput, clientSecretInput)
                            }
                        },
                        enabled = clientIdInput.isNotBlank() && !state.cloudBusy,
                    ) { Text("Save OAuth") }
                }
                Button(
                    onClick = {
                        viewModel.signInGoogleDrive(context, clientIdInput, clientSecretInput)
                    },
                    enabled = (clientIdInput.isNotBlank() || cloud.googleClientIdConfigured) && !state.cloudBusy,
                    modifier = Modifier.testTag("googleDriveSignInButton"),
                ) {
                    if (state.cloudBusy) {
                        CircularProgressIndicator(Modifier.size(16.dp), strokeWidth = 2.dp)
                    } else {
                        Text(if (cloud.googleDriveConnected) "Re-authorize" else "Sign in with Google")
                    }
                }
            }
            if (cloud.googleDriveConnected) {
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Button(
                        onClick = {
                            viewModel.loadRemoteCatalog("google_drive")
                            showCatalog = true
                        },
                        enabled = !state.cloudBusy,
                    ) { Text("Browse Drive Books") }
                    TextButton(onClick = { viewModel.disconnectGoogleDrive() }) { Text("Disconnect") }
                }
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun S3AndWebDavSheet(
    state: AppState,
    viewModel: EntangleViewModel,
    onDismiss: () -> Unit,
) {
    val cloud = state.cloudSettings
    var tab by rememberSaveable { mutableStateOf("s3") }
    var showCatalog by rememberSaveable { mutableStateOf(false) }

    var s3Enabled by remember { mutableStateOf(cloud.s3Enabled) }
    var s3Endpoint by remember { mutableStateOf("") }
    var s3Region by remember { mutableStateOf("auto") }
    var s3Bucket by remember { mutableStateOf("") }
    var s3Prefix by remember { mutableStateOf("entangle/") }
    var s3AccessKey by remember { mutableStateOf("") }
    var s3SecretKey by remember { mutableStateOf("") }
    var s3PathStyle by remember { mutableStateOf(true) }

    var davEnabled by remember { mutableStateOf(cloud.webDavEnabled) }
    var davUrl by remember { mutableStateOf("") }
    var davUser by remember { mutableStateOf("") }
    var davPass by remember { mutableStateOf("") }
    var davFolder by remember { mutableStateOf("Entangle") }

    if (showCatalog) {
        RemoteCatalogDialog(
            title = if (tab == "s3") "S3 Books" else "WebDAV Books",
            entries = state.remoteCatalog,
            busy = state.cloudBusy,
            onRefresh = { viewModel.loadRemoteCatalog(tab) },
            onImport = { viewModel.importRemoteCatalogBook(it) },
            onDismiss = { showCatalog = false },
        )
    }

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
    ) {
        Column(
            Modifier
                .fillMaxWidth()
                .heightIn(max = 640.dp)
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 20.dp, vertical = 12.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Text("S3-Compatible & WebDAV", style = MaterialTheme.typography.titleLarge)
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                FilterChip(selected = tab == "s3", onClick = { tab = "s3" }, label = { Text("S3 / R2 / B2") })
                FilterChip(selected = tab == "webdav", onClick = { tab = "webdav" }, label = { Text("WebDAV") })
            }
            state.cloudNotice?.let {
                Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.primary)
            }
            state.error?.let {
                Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error)
            }
            if (tab == "s3") {
                CloudSwitchRow(
                    "Enable S3-compatible storage",
                    cloud.s3BucketSummary.ifBlank { "AWS S3, Cloudflare R2, Backblaze B2, MinIO" },
                    s3Enabled,
                ) {
                    s3Enabled = it
                }
                OutlinedTextField(s3Endpoint, {
                    s3Endpoint = it
                }, label = { Text("Endpoint URL (https://...)") }, singleLine = true, modifier = Modifier.fillMaxWidth())
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedTextField(
                        s3Bucket,
                        { s3Bucket = it },
                        label = { Text("Bucket") },
                        singleLine = true,
                        modifier = Modifier.weight(1f),
                    )
                    OutlinedTextField(
                        s3Region,
                        { s3Region = it },
                        label = { Text("Region") },
                        singleLine = true,
                        modifier = Modifier.weight(1f),
                    )
                }
                OutlinedTextField(
                    s3Prefix,
                    { s3Prefix = it },
                    label = { Text("Key Prefix") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )
                OutlinedTextField(s3AccessKey, {
                    s3AccessKey = it
                }, label = { Text("Access Key ID") }, singleLine = true, modifier = Modifier.fillMaxWidth())
                OutlinedTextField(
                    s3SecretKey,
                    { s3SecretKey = it },
                    label = { Text("Secret Access Key") },
                    visualTransformation = PasswordVisualTransformation(),
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )
                CloudSwitchRow("Path-style URLs", "Recommended for MinIO, R2, and self-hosted S3.", s3PathStyle) { s3PathStyle = it }
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Button(
                        onClick = {
                            viewModel.saveS3Config(
                                s3Enabled,
                                s3Endpoint,
                                s3Region,
                                s3Bucket,
                                s3Prefix,
                                s3AccessKey,
                                s3SecretKey,
                                s3PathStyle,
                            )
                        },
                    ) { Text("Save S3") }
                    if (cloud.s3Enabled) {
                        OutlinedButton(onClick = {
                            viewModel.loadRemoteCatalog("s3")
                            showCatalog = true
                        }) { Text("Browse Books") }
                    }
                }
            } else {
                CloudSwitchRow(
                    "Enable WebDAV storage",
                    cloud.webDavSummary.ifBlank { "Nextcloud, Synology, or rclone serve webdav" },
                    davEnabled,
                ) {
                    davEnabled = it
                }
                OutlinedTextField(
                    davUrl,
                    { davUrl = it },
                    label = { Text("WebDAV Base URL") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )
                OutlinedTextField(
                    davUser,
                    { davUser = it },
                    label = { Text("Username") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )
                OutlinedTextField(
                    davPass,
                    { davPass = it },
                    label = { Text("Password / App Token") },
                    visualTransformation = PasswordVisualTransformation(),
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )
                OutlinedTextField(
                    davFolder,
                    { davFolder = it },
                    label = { Text("Remote Folder") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Button(
                        onClick = { viewModel.saveWebDavConfig(davEnabled, davUrl, davUser, davPass, davFolder) },
                    ) { Text("Save WebDAV") }
                    if (cloud.webDavEnabled) {
                        OutlinedButton(onClick = {
                            viewModel.loadRemoteCatalog("webdav")
                            showCatalog = true
                        }) { Text("Browse Books") }
                    }
                }
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun KnowledgeVaultSheet(
    state: AppState,
    viewModel: EntangleViewModel,
    onDismiss: () -> Unit,
) {
    val cloud = state.cloudSettings
    var target by rememberSaveable {
        mutableStateOf(
            if (cloud.s3Enabled) {
                "s3"
            } else if (cloud.webDavEnabled) {
                "webdav"
            } else {
                "s3"
            },
        )
    }
    var passphrase by remember { mutableStateOf("") }
    var includeArtifacts by rememberSaveable { mutableStateOf(true) }

    val exportLauncher =
        rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/octet-stream")) { uri ->
            if (uri != null && passphrase.length >= 6) {
                viewModel.exportLocalEncryptedVault(uri, passphrase)
            }
        }
    val importLauncher =
        rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
            if (uri != null && passphrase.isNotBlank()) {
                viewModel.importLocalEncryptedVault(uri, passphrase)
            }
        }

    ModalBottomSheet(
        onDismissRequest = onDismiss,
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
            Text("Encrypted Knowledge Vault", style = MaterialTheme.typography.titleLarge)
            Text(
                "Backs up collections, reading positions, highlights, notes, connection ratings, reader claims, and extraction artifacts using client-side AES-256-GCM encryption to S3, WebDAV, or a local file.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            cloud.lastVaultBackupAt?.let {
                Text("Last cloud backup: $it", style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.primary)
            }
            state.cloudNotice?.let {
                Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.primary)
            }
            state.error?.let {
                Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error)
            }
            OutlinedTextField(
                value = passphrase,
                onValueChange = { passphrase = it },
                label = { Text("Vault Recovery Passphrase (min 6 chars)") },
                visualTransformation = PasswordVisualTransformation(),
                singleLine = true,
                modifier = Modifier.fillMaxWidth().testTag("vaultPassphraseInput"),
            )
            CloudSwitchRow(
                title = "Include extraction artifacts",
                description = "Uploads parsed passages so another device restores search & connections without re-downloading PDFs.",
                checked = includeArtifacts,
            ) { includeArtifacts = it }
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                FilterChip(selected = target == "s3", onClick = { target = "s3" }, label = { Text("S3 Storage") })
                FilterChip(selected = target == "webdav", onClick = { target = "webdav" }, label = { Text("WebDAV") })
            }
            val cloudReady = (target == "s3" && cloud.s3Enabled) || (target == "webdav" && cloud.webDavEnabled)
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Button(
                    onClick = { viewModel.backupVaultToCloud(target, passphrase, includeArtifacts) },
                    enabled = cloudReady && passphrase.length >= 6 && !state.cloudBusy,
                    modifier = Modifier.weight(1f),
                ) { Text("Back up to Cloud") }
                OutlinedButton(
                    onClick = { viewModel.restoreVaultFromCloud(target, passphrase) },
                    enabled = cloudReady && passphrase.isNotBlank() && !state.cloudBusy,
                    modifier = Modifier.weight(1f),
                ) { Text("Restore") }
            }
            HorizontalDivider()
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedButton(
                    onClick = { exportLauncher.launch("entangle-vault.etgv1") },
                    enabled = passphrase.length >= 6 && !state.cloudBusy,
                    modifier = Modifier.weight(1f),
                ) { Text("Export Vault File") }
                OutlinedButton(
                    onClick = { importLauncher.launch(arrayOf("*/*")) },
                    enabled = passphrase.isNotBlank() && !state.cloudBusy,
                    modifier = Modifier.weight(1f),
                ) { Text("Import Vault File") }
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun RemoteCatalogDialog(
    title: String,
    entries: List<RemoteCatalogEntry>,
    busy: Boolean,
    onRefresh: () -> Unit,
    onImport: (RemoteCatalogEntry) -> Unit,
    onDismiss: () -> Unit,
) {
    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
    ) {
        Column(Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 10.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Text(title, Modifier.weight(1f), style = MaterialTheme.typography.titleLarge)
                TextButton(onClick = onRefresh, enabled = !busy) { Text("Refresh") }
                TextButton(onClick = onDismiss) { Text("Close") }
            }
            LazyColumn(Modifier.heightIn(max = 380.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                if (entries.isEmpty()) {
                    item { Text("No remote books listed yet.") }
                }
                items(entries, key = { it.locator }) { entry ->
                    Surface(
                        color = MaterialTheme.colorScheme.surfaceContainerLow,
                        shape =
                            androidx.compose.foundation.shape
                                .RoundedCornerShape(12.dp),
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Row(
                            Modifier.padding(12.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(10.dp),
                        ) {
                            Column(Modifier.weight(1f)) {
                                Text(entry.name, style = MaterialTheme.typography.titleSmall)
                                Text(
                                    "${"%.1f".format(entry.sizeBytes / (1024.0 * 1024.0))} MB",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            }
                            Button(
                                onClick = {
                                    onImport(entry)
                                    onDismiss()
                                },
                                enabled = !busy,
                            ) { Text("Import") }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun CloudSwitchRow(
    title: String,
    description: String,
    checked: Boolean,
    onChange: (Boolean) -> Unit,
) {
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(14.dp)) {
        Column(Modifier.weight(1f)) {
            Text(title, style = MaterialTheme.typography.titleSmall)
            Text(description, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        Switch(checked = checked, onCheckedChange = onChange)
    }
}
