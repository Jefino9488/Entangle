package dev.entangle.app.ui

import android.text.format.Formatter
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.LoadingIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import dev.entangle.app.R
import dev.entangle.app.data.AppUpdateProtocol
import dev.entangle.app.domain.AppUpdateState

@OptIn(ExperimentalMaterial3Api::class, ExperimentalMaterial3ExpressiveApi::class)
@Composable
internal fun AppUpdateSheet(
    state: AppUpdateState,
    onCheck: () -> Unit,
    onDownload: () -> Unit,
    onCancelDownload: () -> Unit,
    onInstallReady: () -> Unit,
    onTogglePreReleases: (Boolean) -> Unit,
    onDismiss: () -> Unit,
) {
    val context = LocalContext.current
    val uriHandler = LocalUriHandler.current
    val buttonShapes = ButtonDefaults.shapes()
    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
        modifier = Modifier.testTag("appUpdateSheet"),
    ) {
        Column(
            Modifier
                .fillMaxWidth()
                .heightIn(max = 620.dp)
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 20.dp, vertical = 12.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Text(stringResource(R.string.app_updates_title), style = MaterialTheme.typography.titleLarge)
            Surface(
                shape = RoundedCornerShape(14.dp),
                color = MaterialTheme.colorScheme.surfaceContainerLow,
                modifier = Modifier.fillMaxWidth(),
            ) {
                Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Text(
                        stringResource(R.string.app_updates_installed),
                        style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.primary,
                    )
                    Text(
                        "v${state.currentVersionName.ifBlank { "0.1.0" }} (code ${state.currentVersionCode})",
                        style = MaterialTheme.typography.titleSmall,
                    )
                }
            }

            Row(
                Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                Column(Modifier.weight(1f)) {
                    Text(stringResource(R.string.app_updates_prereleases), style = MaterialTheme.typography.titleSmall)
                    Text(
                        "Receive preview builds published on GitHub Releases before 1.0.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                Switch(
                    checked = state.includePreReleases,
                    onCheckedChange = onTogglePreReleases,
                    enabled = !state.downloading && !state.checking,
                    modifier = Modifier.testTag("includePreReleasesSwitch"),
                )
            }

            if (state.checking) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                    modifier = Modifier.padding(vertical = 4.dp),
                ) {
                    LoadingIndicator(Modifier.size(24.dp))
                    Text(stringResource(R.string.app_updates_checking), style = MaterialTheme.typography.bodyMedium)
                }
            }

            val release = state.availableRelease
            if (release != null) {
                HorizontalDivider()
                Surface(
                    shape = RoundedCornerShape(14.dp),
                    color = MaterialTheme.colorScheme.secondaryContainer,
                    modifier = Modifier.fillMaxWidth().testTag("availableUpdateCard"),
                ) {
                    Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        val channelTag = if (release.prerelease) "Pre-release" else "Release"
                        val sizeText = Formatter.formatShortFileSize(context, release.apkSizeBytes)
                        Text(
                            "${release.title} · $channelTag",
                            style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.SemiBold),
                            color = MaterialTheme.colorScheme.onSecondaryContainer,
                        )
                        Text(
                            "${release.apkName} · $sizeText",
                            style = MaterialTheme.typography.labelMedium,
                            color = MaterialTheme.colorScheme.onSecondaryContainer.copy(alpha = 0.85f),
                        )
                        if (release.notes.isNotBlank()) {
                            Text(
                                release.notes,
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSecondaryContainer,
                            )
                        }
                    }
                }
            }

            if (state.downloading) {
                val downloaded = Formatter.formatShortFileSize(context, state.downloadedBytes)
                val total =
                    if (state.totalBytes > 0L) Formatter.formatShortFileSize(context, state.totalBytes) else "…"
                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    val progress = state.downloadProgress
                    if (progress != null) {
                        LinearProgressIndicator(progress = { progress }, modifier = Modifier.fillMaxWidth())
                    } else {
                        LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
                    }
                    Text(
                        "Downloading update · $downloaded / $total",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }

            state.verifiedSha256?.let { sha ->
                Text(
                    "SHA-256 verified: ${sha.take(16)}…${sha.takeLast(8)}",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.primary,
                )
            }
            state.statusNotice?.let { notice ->
                Text(
                    notice.resolve(),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.primary,
                    modifier = Modifier.testTag("appUpdateNotice"),
                )
            }
            state.error?.let { err ->
                Text(
                    err.resolve(),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.error,
                    modifier = Modifier.testTag("appUpdateError"),
                )
            }

            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                when {
                    state.downloading -> {
                        OutlinedButton(
                            onClick = onCancelDownload,
                            shapes = buttonShapes,
                            modifier = Modifier.weight(1f),
                        ) { Text(stringResource(R.string.action_cancel)) }
                    }
                    state.readyApkPath != null -> {
                        Button(
                            onClick = onInstallReady,
                            shapes = buttonShapes,
                            modifier = Modifier.weight(1f).testTag("installReadyUpdateButton"),
                        ) {
                            Text(
                                if (state.needsInstallPermission) {
                                    "Allow & install update"
                                } else {
                                    "Install update"
                                },
                            )
                        }
                    }
                    release != null -> {
                        Button(
                            onClick = onDownload,
                            shapes = buttonShapes,
                            enabled = !state.checking,
                            modifier = Modifier.weight(1f).testTag("downloadUpdateButton"),
                        ) { Text(stringResource(R.string.app_updates_download_install)) }
                    }
                    else -> {
                        Button(
                            onClick = onCheck,
                            shapes = buttonShapes,
                            enabled = !state.checking,
                            modifier = Modifier.weight(1f).testTag("checkUpdatesButton"),
                        ) { Text(stringResource(R.string.app_updates_check)) }
                    }
                }
            }

            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                TextButton(
                    onClick = {
                        runCatching {
                            uriHandler.openUri(release?.htmlUrl ?: AppUpdateProtocol.RELEASES_PAGE_URL)
                        }
                    },
                ) { Text(stringResource(R.string.app_updates_open_releases)) }
                if (release != null && !state.downloading && !state.checking) {
                    TextButton(onClick = onCheck) { Text(stringResource(R.string.app_updates_refresh)) }
                }
            }
        }
    }
}
