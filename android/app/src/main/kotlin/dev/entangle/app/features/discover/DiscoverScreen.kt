package dev.entangle.app.features.discover

import android.app.DownloadManager
import android.content.ActivityNotFoundException
import android.net.Uri
import androidx.activity.compose.BackHandler
import androidx.browser.customtabs.CustomTabsIntent
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.repeatOnLifecycle
import dev.entangle.app.R
import dev.entangle.app.data.LocalLibraryRepository
import dev.entangle.app.ui.LocalEntangleBottomBarPadding
import kotlinx.coroutines.delay
import java.io.File

@Composable
internal fun DiscoverScreen(
    model: DiscoverViewModel,
    importing: Boolean,
    onImport: (Uri) -> Unit,
    onImportLocal: (title: String, file: File, mediaType: String, skipIndexing: Boolean) -> Unit = { _, _, _, _ -> },
    onOpenImportedBook: (String) -> Unit = {},
    onOpenStreamBook: (NativeStreamBook) -> Unit = {},
    onPickFile: () -> Unit,
    isActive: Boolean = true,
    readingSettings: dev.entangle.app.domain.ReadingSettings =
        dev.entangle.app.domain
            .ReadingSettings(),
    onStreamingChanged: (Boolean) -> Unit = {},
) {
    val state by model.state.collectAsStateWithLifecycle()
    val context = LocalContext.current
    val focus = LocalFocusManager.current
    val catalogueState = rememberSaveableStateHolder()
    var downloads by rememberSaveable { mutableStateOf(false) }
    var addLink by rememberSaveable { mutableStateOf(false) }
    val open: (Uri) -> Unit = { uri ->
        focus.clearFocus()
        try {
            CustomTabsIntent
                .Builder()
                .setShowTitle(true)
                .build()
                .launchUrl(context, uri)
        } catch (_: ActivityNotFoundException) {
            downloads = true
            model.showNotice("Install or enable a web browser to open this catalogue.")
        }
    }
    BackHandler(enabled = isActive && downloads && !addLink) { downloads = false }
    if (addLink) {
        DirectDownloadDialog(
            onDismiss = { addLink = false },
            onDownload = { url, name ->
                addLink = false
                downloads = true
                model.download(url, name)
            },
        )
    }
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    val hasActiveDownloads = state.downloads.any { it.active }
    LaunchedEffect(downloads, lifecycle, hasActiveDownloads) {
        if (downloads) {
            lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) {
                model.refresh()
                while (hasActiveDownloads) {
                    delay(1500)
                    model.refresh()
                }
            }
        }
    }
    if (!downloads) {
        catalogueState.SaveableStateProvider("catalogue") {
            CatalogueScreen(
                model = model,
                discoverState = state,
                onOpen = open,
                onDownloads = { downloads = true },
                onImportLocal = onImportLocal,
                onOpenImportedBook = onOpenImportedBook,
                onOpenStreamBook = onOpenStreamBook,
                isActive = isActive,
                readingSettings = readingSettings,
                onStreamingChanged = onStreamingChanged,
            )
        }
        return
    }
    val bottomBarClearance = LocalEntangleBottomBarPadding.current
    LazyColumn(
        Modifier.fillMaxSize().testTag("discoverScreen"),
        contentPadding = PaddingValues(start = 20.dp, end = 20.dp, top = 20.dp, bottom = 20.dp + bottomBarClearance),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        item {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Text(
                    "Downloads",
                    Modifier.weight(1f),
                    style = MaterialTheme.typography.headlineMedium.copy(fontFamily = FontFamily.Serif),
                )
                TextButton(onClick = { downloads = false }) { Text(stringResource(R.string.discover_catalogue)) }
            }
        }
        state.notice?.let { notice ->
            item {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(notice, Modifier.weight(1f), style = MaterialTheme.typography.bodyMedium)
                    TextButton(onClick = { model.showNotice(null) }) { Text(stringResource(R.string.action_dismiss)) }
                }
            }
        }
        item {
            TextButton(enabled = !state.queueing, onClick = { addLink = true }) { Text(stringResource(R.string.discover_download_link)) }
        }
        item { TextButton(enabled = !importing, onClick = onPickFile) { Text(stringResource(R.string.discover_import_file)) } }
        if (state.downloads.isEmpty()) item { Text(if (state.queueing) "Queuing download…" else "No Entangle downloads yet.") }
        items(state.downloads, key = { it.id }) { file ->
            Column(Modifier.fillMaxWidth()) {
                Text(file.title, style = MaterialTheme.typography.titleMedium)
                Text(
                    when (file.status) {
                        DownloadManager.STATUS_SUCCESSFUL ->
                            when {
                                file.webPageInsteadOfFile -> WEB_PAGE_MESSAGE
                                !file.canImport -> "Downloaded · Entangle cannot read this format."
                                else -> "Downloaded"
                            }
                        DownloadManager.STATUS_FAILED -> "Download failed. Open the book page for a fresh link."
                        DownloadManager.STATUS_PAUSED -> "Waiting to resume"
                        DownloadManager.STATUS_RUNNING ->
                            if (file.total > 0) "Downloading · ${100 * file.received / file.total}%" else "Downloading"
                        else -> "Queued"
                    },
                    style = MaterialTheme.typography.bodySmall,
                )
                if (file.canImport) {
                    TextButton(enabled = !importing, onClick = {
                        model.addToLibrary(file, onImport)
                    }) { Text(stringResource(R.string.discover_add_to_library)) }
                }
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun DirectDownloadDialog(
    onDismiss: () -> Unit,
    onDownload: (String, String) -> Unit,
) {
    // Signed download links stay out of the Android saved-state bundle.
    var link by remember { mutableStateOf("") }
    var name by remember { mutableStateOf("") }
    var manuallyNamed by remember { mutableStateOf(false) }
    val uri = directFileUri(link)
    val validName = usableFilename(name)
    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
    ) {
        Column(
            Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 12.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Text(stringResource(R.string.discover_download_link), style = MaterialTheme.typography.titleLarge)
            OutlinedTextField(
                link,
                {
                    link = it
                    if (!manuallyNamed) {
                        name =
                            directFileUri(it)
                                ?.lastPathSegment
                                .orEmpty()
                                .takeIf(::usableFilename)
                                ?.takeIf { file -> LocalLibraryRepository.documentTypeForName(file) != null }
                                .orEmpty()
                    }
                },
                label = { Text(stringResource(R.string.discover_direct_link)) },
                singleLine = true,
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri),
                isError = link.isNotBlank() && uri == null,
                supportingText = { Text(stringResource(R.string.discover_direct_link_hint)) },
                modifier = Modifier.fillMaxWidth().testTag("directFileLink"),
            )
            OutlinedTextField(
                name,
                {
                    name = it
                    manuallyNamed = it.isNotBlank()
                },
                label = { Text(stringResource(R.string.discover_file_name)) },
                singleLine = true,
                isError = name.isNotEmpty() && !validName,
                modifier = Modifier.fillMaxWidth().testTag("downloadFilename"),
            )
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
                TextButton(onClick = onDismiss) { Text(stringResource(R.string.action_cancel)) }
                Button(
                    enabled = uri != null && validName,
                    onClick = { onDownload(link, name) },
                ) { Text(stringResource(R.string.action_download)) }
            }
        }
    }
}
