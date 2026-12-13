package dev.entangle.app.ui

import android.graphics.Bitmap
import android.util.LruCache
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowForward
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Search
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FloatingActionButton
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.SmallFloatingActionButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import dev.entangle.app.R
import dev.entangle.app.core.AppState
import dev.entangle.app.core.EntangleViewModel
import dev.entangle.app.data.CbzMangaArchive
import dev.entangle.app.data.DocumentCoverCache
import dev.entangle.app.data.loadDocumentPreview
import dev.entangle.app.domain.LibraryCategory
import dev.entangle.app.domain.LibraryDocument
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import java.io.File

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun HomeScreen(
    state: AppState,
    viewModel: EntangleViewModel,
    onImport: () -> Unit,
    onAddFolder: () -> Unit = {},
    onConnectDrive: (Boolean) -> Unit,
    onPickDrive: () -> Unit,
    onOpen: (LibraryDocument) -> Unit,
) {
    val haptics = rememberEntangleHaptics(state.readingSettings.hapticsEnabled)
    var query by rememberSaveable { mutableStateOf("") }
    var tabIndex by rememberSaveable { mutableIntStateOf(0) } // 0 = Books, 1 = Collections
    var filter by rememberSaveable { mutableStateOf("all") }
    var sortMode by rememberSaveable { mutableIntStateOf(0) } // 0 = Date Read, 1 = Title, 2 = Passages
    var shelfLayout by rememberSaveable { mutableStateOf(true) }
    var showFilterSheet by rememberSaveable { mutableStateOf(false) }
    var showDrive by rememberSaveable { mutableStateOf(false) }
    var showProfileSheet by rememberSaveable { mutableStateOf(false) }
    var fabExpanded by rememberSaveable { mutableStateOf(false) }
    val openDrive = {
        showDrive = true
    }
    var createCollectionSheet by rememberSaveable { mutableStateOf(false) }
    var categoryName by rememberSaveable { mutableStateOf("") }
    var holdBookId by rememberSaveable { mutableStateOf<String?>(null) }
    var confirmRemoveInSheet by rememberSaveable(holdBookId) { mutableStateOf(false) }
    var removingCollectionId by rememberSaveable { mutableStateOf<String?>(null) }

    LaunchedEffect(state.categories, state.loading, filter) {
        if (!state.loading && filter != "all" && filter != "none" && state.categories.none { it.id == filter }) {
            filter = "all"
        }
    }

    val holdBook = state.documents.find { it.id == holdBookId }
    val removingCollection = state.categories.find { it.id == removingCollectionId }

    if (showDrive) {
        GoogleDriveSheet(state, viewModel, onConnectDrive, onPickDrive) { showDrive = false }
    }

    if (showProfileSheet) {
        ProfileStatsSheet(
            profile = state.userProfile,
            stats = state.readingStats,
            onSaveProfile = viewModel::saveUserProfile,
            onResetStats = viewModel::resetReadingStats,
            onDismiss = { showProfileSheet = false },
        )
    }

    if (createCollectionSheet) {
        ModalBottomSheet(
            onDismissRequest = { createCollectionSheet = false },
            sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
        ) {
            Column(
                Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 12.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                Text("New collection", style = MaterialTheme.typography.titleLarge.copy(fontFamily = FontFamily.Serif))
                OutlinedTextField(
                    categoryName,
                    { categoryName = it.take(80) },
                    label = { Text("Collection name") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth().testTag("categoryName"),
                )
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
                    TextButton(onClick = { createCollectionSheet = false }) { Text("Cancel") }
                    Button(
                        onClick = {
                            haptics.confirm()
                            viewModel.createCategory(categoryName)
                            categoryName = ""
                            createCollectionSheet = false
                        },
                        enabled = categoryName.isNotBlank(),
                    ) { Text("Create") }
                }
            }
        }
    }

    if (showFilterSheet) {
        ModalBottomSheet(
            onDismissRequest = { showFilterSheet = false },
            sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
        ) {
            Column(
                Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 12.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Text("Filter by collection", style = MaterialTheme.typography.titleLarge)
                FilterOptionRow("All books (${state.documents.size})", filter == "all") {
                    haptics.tap()
                    filter = "all"
                    showFilterSheet = false
                }
                FilterOptionRow("Uncategorized", filter == "none") {
                    haptics.tap()
                    filter = "none"
                    showFilterSheet = false
                }
                state.categories.forEach { category ->
                    val count = state.documents.count { it.categoryId == category.id }
                    FilterOptionRow("${category.name} ($count)", filter == category.id) {
                        haptics.tap()
                        filter = category.id
                        showFilterSheet = false
                    }
                }
            }
        }
    }

    if (removingCollection != null) {
        ModalBottomSheet(
            onDismissRequest = { removingCollectionId = null },
            sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
        ) {
            Column(
                Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 12.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                Text("Remove ${removingCollection.name}?", style = MaterialTheme.typography.titleLarge)
                Text(
                    "Books inside this collection will stay in your library as uncategorized.",
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
                    TextButton(onClick = { removingCollectionId = null }) { Text("Cancel") }
                    Button(
                        colors = ButtonDefaults.buttonColors(containerColor = MaterialTheme.colorScheme.error),
                        onClick = {
                            haptics.confirm()
                            viewModel.removeCategory(removingCollection.id)
                            removingCollectionId = null
                        },
                    ) { Text("Remove") }
                }
            }
        }
    }

    if (holdBook != null) {
        ModalBottomSheet(
            onDismissRequest = { holdBookId = null },
            sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
            modifier = Modifier.testTag("bookHoldSheet"),
        ) {
            Column(
                Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 8.dp),
                verticalArrangement = Arrangement.spacedBy(14.dp),
            ) {
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(14.dp), verticalAlignment = Alignment.Top) {
                    Box(Modifier.width(82.dp)) { BookCover(holdBook, compactBadge = true) }
                    Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        Text(
                            holdBook.title,
                            style = MaterialTheme.typography.titleLarge.copy(fontFamily = FontFamily.Serif),
                        )
                        val formatLabel = holdBook.mediaType.substringAfterLast('/').uppercase()
                        val isComic = holdBook.mediaType in setOf("application/vnd.comicbook+zip", "application/x-cbz")
                        val locLabel =
                            if (holdBook.mediaType == "application/pdf" || isComic) {
                                "Page ${holdBook.pageIndex + 1}"
                            } else {
                                "Passage ${holdBook.pageIndex + 1}"
                            }
                        val statusText =
                            when {
                                isComic -> "CBZ · Manga / Comic · $locLabel"
                                holdBook.ingestionState == "ready" && holdBook.indexedPassages == 0 ->
                                    "$formatLabel · Read-only · $locLabel"
                                holdBook.ingestionState == "ready" ->
                                    "$formatLabel · ${holdBook.indexedPassages} passages · $locLabel"
                                holdBook.ingestionState == "failed" -> "$formatLabel · Indexing failed"
                                holdBook.ingestionState == "paused" -> "$formatLabel · Indexing paused"
                                else -> "$formatLabel · Indexing ${holdBook.indexedPassages} passages…"
                            }
                        Text(statusText, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        val lifecycleParts =
                            listOf(
                                if (holdBook.isIndexed) "Indexed" else "Indexing",
                                when {
                                    holdBook.isAvailableRemotely -> "Google Drive"
                                    holdBook.isLegacyCloudSource -> "Legacy cloud source"
                                    holdBook.sourceProvider == "google_drive_archive" -> "Earlier Drive edition"
                                    else -> "On this device"
                                },
                                if (holdBook.cachedLocally) "Original on device" else "Original absent from device",
                            )
                        Text(
                            lifecycleParts.joinToString(" · "),
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.primary,
                        )
                        holdBook.error?.let { msg ->
                            Text(msg, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error, maxLines = 3)
                        }
                    }
                }
                HorizontalDivider()
                Text("Collection", style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.primary)
                LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    item {
                        FilterChip(
                            selected = holdBook.categoryId == null,
                            onClick = {
                                haptics.tap()
                                viewModel.assignCategory(holdBook, null)
                            },
                            label = { Text("Uncategorized") },
                            modifier = Modifier.testTag("moveUncategorized"),
                        )
                    }
                    items(state.categories, key = { it.id }) { category ->
                        FilterChip(
                            selected = holdBook.categoryId == category.id,
                            onClick = {
                                haptics.tap()
                                viewModel.assignCategory(holdBook, category.id)
                            },
                            label = { Text(category.name) },
                        )
                    }
                    item {
                        FilterChip(
                            selected = false,
                            onClick = {
                                holdBookId = null
                                createCollectionSheet = true
                            },
                            label = { Text("+ New") },
                        )
                    }
                }
                if (holdBook.ingestionState == "failed") {
                    OutlinedButton(
                        onClick = {
                            haptics.tap()
                            viewModel.retryIngestion(holdBook)
                        },
                        modifier = Modifier.fillMaxWidth(),
                    ) { Text("Retry indexing") }
                } else if (holdBook.ingestionState in setOf("pending", "extracting", "indexing", "paused")) {
                    OutlinedButton(
                        onClick = {
                            haptics.tap()
                            viewModel.setIngestionPaused(holdBook, holdBook.ingestionState != "paused")
                        },
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Text(if (holdBook.ingestionState == "paused") "Resume indexing" else "Pause indexing")
                    }
                } else if (holdBook.ingestionState == "ready" &&
                    holdBook.indexedPassages == 0 &&
                    holdBook.mediaType !in setOf("application/vnd.comicbook+zip", "application/x-cbz")
                ) {
                    OutlinedButton(
                        onClick = {
                            haptics.tap()
                            viewModel.enableDocumentIndexing(holdBook)
                            holdBookId = null
                        },
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Text("Index for Knowledge Graph")
                    }
                }
                if (holdBook.isLegacyCloudSource) {
                    Text(
                        "This book's previous cloud source is no longer supported. " +
                            if (holdBook.cachedLocally) {
                                "You can upload its local original to Drive."
                            } else {
                                "You can still read its indexed text."
                            },
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                if (!holdBook.isAvailableRemotely && holdBook.cachedLocally && state.cloudSettings.googleDriveConnected) {
                    OutlinedButton(
                        onClick = {
                            haptics.tap()
                            viewModel.uploadDocumentToDrive(holdBook)
                            holdBookId = null
                        },
                        enabled = !state.cloudBusy,
                        modifier = Modifier.fillMaxWidth().testTag("uploadBookToCloudButton"),
                    ) {
                        Text("Upload original to Google Drive")
                    }
                } else if (holdBook.isAvailableRemotely && holdBook.cachedLocally && holdBook.isIndexed) {
                    OutlinedButton(
                        onClick = {
                            haptics.tap()
                            viewModel.offloadLocalDocument(holdBook)
                            holdBookId = null
                        },
                        enabled = !state.cloudBusy,
                        modifier = Modifier.fillMaxWidth().testTag("offloadLocalBookButton"),
                    ) {
                        Text("Offload local file (keep index)")
                    }
                } else if (holdBook.isAvailableRemotely && !holdBook.cachedLocally) {
                    OutlinedButton(
                        onClick = {
                            haptics.tap()
                            viewModel.hydrateRemoteDocument(holdBook)
                            holdBookId = null
                        },
                        enabled = !state.cloudBusy,
                        modifier = Modifier.fillMaxWidth().testTag("downloadRemoteBookButton"),
                    ) {
                        Text("Download original for offline reading")
                    }
                }
                if (holdBook.isAvailableRemotely && holdBook.cachedLocally && holdBook.isIndexed) {
                    val pinned = holdBook.id in state.offlinePins
                    OutlinedButton(
                        onClick = { viewModel.setBookPinned(holdBook, !pinned) },
                        enabled = !state.cloudBusy,
                        modifier = Modifier.fillMaxWidth(),
                    ) { Text(if (pinned) "Remove offline pin" else "Keep original offline") }
                }
                if (confirmRemoveInSheet) {
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                        OutlinedButton(
                            onClick = { confirmRemoveInSheet = false },
                            modifier = Modifier.weight(1f),
                        ) { Text("Keep book") }
                        Button(
                            colors = ButtonDefaults.buttonColors(containerColor = MaterialTheme.colorScheme.error),
                            onClick = {
                                haptics.confirm()
                                viewModel.removeDocument(holdBook)
                                holdBookId = null
                            },
                            modifier = Modifier.weight(1f),
                        ) { Text("Confirm remove") }
                    }
                } else {
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                        OutlinedButton(
                            onClick = { confirmRemoveInSheet = true },
                            modifier = Modifier.weight(1f),
                        ) { Text("Remove") }
                        Button(
                            onClick = {
                                haptics.tap()
                                holdBookId = null
                                onOpen(holdBook)
                            },
                            modifier = Modifier.weight(1f),
                        ) { Text("Read book") }
                    }
                }
            }
        }
    }

    val filteredBooks =
        state.documents
            .filter { book ->
                book.title.contains(query.trim(), ignoreCase = true) &&
                    when (filter) {
                        "all" -> true
                        "none" -> book.categoryId == null
                        else -> book.categoryId == filter
                    }
            }.let { list ->
                when (sortMode) {
                    1 -> list.sortedBy { it.title.lowercase() }
                    2 -> list.sortedByDescending { it.indexedPassages }
                    else -> list.sortedByDescending { it.lastReadAt ?: "" }
                }
            }

    Box(Modifier.fillMaxSize()) {
        LazyColumn(
            Modifier.fillMaxSize().testTag("homeLibrary"),
            contentPadding = PaddingValues(start = 14.dp, end = 14.dp, top = 14.dp, bottom = 92.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp),
        ) {
            item {
                Row(
                    Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    Surface(
                        shape = RoundedCornerShape(22.dp),
                        color = MaterialTheme.colorScheme.surfaceContainerLow,
                        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
                        modifier = Modifier.weight(1f).height(44.dp),
                    ) {
                        Row(
                            Modifier.fillMaxSize().padding(horizontal = 12.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            Icon(
                                Icons.Default.Search,
                                contentDescription = null,
                                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier.size(18.dp),
                            )
                            Box(Modifier.weight(1f), contentAlignment = Alignment.CenterStart) {
                                BasicTextField(
                                    value = query,
                                    onValueChange = { query = it },
                                    singleLine = true,
                                    textStyle =
                                        MaterialTheme.typography.bodyMedium.copy(
                                            color = MaterialTheme.colorScheme.onSurface,
                                        ),
                                    cursorBrush = SolidColor(MaterialTheme.colorScheme.primary),
                                    modifier = Modifier.fillMaxWidth().testTag("librarySearch"),
                                )
                                if (query.isEmpty()) {
                                    Text(
                                        "Search library…",
                                        style = MaterialTheme.typography.bodyMedium,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                    )
                                }
                            }
                            if (query.isNotEmpty()) {
                                IconButton(
                                    onClick = { query = "" },
                                    modifier = Modifier.size(28.dp),
                                ) {
                                    Icon(
                                        Icons.Default.Close,
                                        contentDescription = "Clear search",
                                        modifier = Modifier.size(16.dp),
                                        tint = MaterialTheme.colorScheme.onSurfaceVariant,
                                    )
                                }
                            }
                        }
                    }
                    ProfileCornerAvatar(
                        displayName = state.userProfile.displayName,
                        onClick = {
                            haptics.tap()
                            fabExpanded = false
                            showProfileSheet = true
                        },
                    )
                }
            }
            if (state.driveImportsQueued > 0 || state.driveImportsRunning > 0 || state.driveImportIssue != null) {
                item { DriveImportStatus(state) }
            }

            item {
                Surface(
                    shape = RoundedCornerShape(14.dp),
                    color = MaterialTheme.colorScheme.surfaceContainer,
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Row(Modifier.fillMaxWidth().padding(4.dp)) {
                        listOf("Books" to 0, "Collections" to 1).forEach { (label, idx) ->
                            val active = tabIndex == idx
                            Surface(
                                shape = RoundedCornerShape(10.dp),
                                color = if (active) MaterialTheme.colorScheme.primary else Color.Transparent,
                                modifier =
                                    Modifier
                                        .weight(1f)
                                        .clip(RoundedCornerShape(10.dp))
                                        .clickable {
                                            haptics.tap()
                                            tabIndex = idx
                                        }.testTag("tab-$label"),
                            ) {
                                Box(Modifier.padding(vertical = 9.dp), contentAlignment = Alignment.Center) {
                                    Text(
                                        label,
                                        style = MaterialTheme.typography.titleSmall,
                                        color =
                                            if (active) {
                                                MaterialTheme.colorScheme.onPrimary
                                            } else {
                                                MaterialTheme.colorScheme.onSurfaceVariant
                                            },
                                    )
                                }
                            }
                        }
                    }
                }
            }

            if (state.loading || state.importing || state.folderScanning) {
                item {
                    Row(horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically) {
                        CircularProgressIndicator(Modifier.size(20.dp), strokeWidth = 2.dp)
                        Text(
                            state.importStatus
                                ?: if (state.importing) "Adding books…" else "Opening library…",
                            style = MaterialTheme.typography.bodyMedium,
                        )
                    }
                }
            }

            if (tabIndex == 0) {
                item {
                    LazyRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
                        item {
                            val sortLabel =
                                when (sortMode) {
                                    1 -> "Title A–Z"
                                    2 -> "Indexed"
                                    else -> "Date Read ↓"
                                }
                            FilterChip(
                                selected = sortMode != 0,
                                onClick = {
                                    haptics.tap()
                                    sortMode = (sortMode + 1) % 3
                                },
                                label = { Text(sortLabel, maxLines = 1) },
                            )
                        }
                        item {
                            val activeLabel =
                                when (filter) {
                                    "all" -> "Filter"
                                    "none" -> "Uncategorized"
                                    else -> state.categories.find { it.id == filter }?.name ?: "Filter"
                                }
                            FilterChip(
                                selected = filter != "all",
                                onClick = {
                                    haptics.tap()
                                    showFilterSheet = true
                                },
                                label = { Text(activeLabel, maxLines = 1) },
                            )
                        }
                        item {
                            FilterChip(
                                selected = !shelfLayout,
                                onClick = {
                                    haptics.tap()
                                    shelfLayout = !shelfLayout
                                },
                                label = { Text(if (shelfLayout) "Shelves" else "Grid", maxLines = 1) },
                            )
                        }
                        item {
                            Text(
                                "${filteredBooks.size} ${if (filteredBooks.size == 1) "book" else "books"}",
                                style = MaterialTheme.typography.labelMedium,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                maxLines = 1,
                                modifier = Modifier.padding(horizontal = 4.dp),
                            )
                        }
                    }
                }

                if (filteredBooks.isEmpty() && !state.loading) {
                    item {
                        Surface(
                            shape = RoundedCornerShape(16.dp),
                            color = MaterialTheme.colorScheme.surfaceContainerLow,
                            modifier = Modifier.fillMaxWidth(),
                        ) {
                            Column(Modifier.padding(18.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                                Text(
                                    if (state.documents.isEmpty()) "Your shelf is ready." else "No books match here.",
                                    style = MaterialTheme.typography.titleMedium,
                                )
                                Text(
                                    if (query.isNotBlank()) {
                                        "No book titles match “$query”."
                                    } else {
                                        "Pick one or more books, or point Entangle to a book folder on your device."
                                    },
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    style = MaterialTheme.typography.bodyMedium,
                                )
                                if (query.isBlank()) {
                                    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                                        Button(onClick = onImport) { Text("Import from this device") }
                                        OutlinedButton(onClick = openDrive) { Text("Add from Google Drive") }
                                    }
                                }
                            }
                        }
                    }
                } else {
                    val showShelves =
                        shelfLayout &&
                            query.isBlank() &&
                            filter == "all" &&
                            (state.categories.isNotEmpty() || filteredBooks.any { it.lastReadAt != null })
                    if (showShelves) {
                        val continueReading = filteredBooks.filter { it.lastReadAt != null }
                        if (continueReading.isNotEmpty()) {
                            item(key = "shelf-continue") {
                                ShelfSection(
                                    title = "Continue Reading",
                                    books = continueReading,
                                    onMore = { shelfLayout = false },
                                    onOpen = {
                                        haptics.tap()
                                        onOpen(it)
                                    },
                                    onHold = {
                                        haptics.longPress()
                                        holdBookId = it.id
                                    },
                                )
                            }
                        }
                        state.categories.forEach { category ->
                            val catBooks = filteredBooks.filter { it.categoryId == category.id }
                            if (catBooks.isNotEmpty()) {
                                item(key = "shelf-${category.id}") {
                                    ShelfSection(
                                        title = category.name,
                                        books = catBooks,
                                        onMore = { filter = category.id },
                                        onOpen = {
                                            haptics.tap()
                                            onOpen(it)
                                        },
                                        onHold = {
                                            haptics.longPress()
                                            holdBookId = it.id
                                        },
                                    )
                                }
                            }
                        }
                        val uncategorized = filteredBooks.filter { it.categoryId == null }
                        if (uncategorized.isNotEmpty()) {
                            item(key = "shelf-uncategorized") {
                                ShelfSection(
                                    title = "All & Uncategorized",
                                    books = uncategorized,
                                    onMore = { filter = "none" },
                                    onOpen = {
                                        haptics.tap()
                                        onOpen(it)
                                    },
                                    onHold = {
                                        haptics.longPress()
                                        holdBookId = it.id
                                    },
                                )
                            }
                        }
                    } else {
                        items(filteredBooks.chunked(3), key = { it.first().id }) { row ->
                            Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                                row.forEach { book ->
                                    PortraitBookCard(
                                        book = book,
                                        onOpen = {
                                            haptics.tap()
                                            onOpen(book)
                                        },
                                        onHold = {
                                            haptics.longPress()
                                            holdBookId = book.id
                                        },
                                        modifier = Modifier.weight(1f),
                                    )
                                }
                                repeat(3 - row.size) { Spacer(Modifier.weight(1f)) }
                            }
                        }
                    }
                }
            } else {
                item {
                    Row(
                        Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween,
                    ) {
                        Text(
                            "${state.categories.size} ${if (state.categories.size == 1) "collection" else "collections"}",
                            style = MaterialTheme.typography.titleMedium,
                        )
                        TextButton(
                            onClick = { createCollectionSheet = true },
                            modifier = Modifier.testTag("createCategory"),
                        ) { Text("+ New collection") }
                    }
                }
                if (state.categories.isEmpty()) {
                    item {
                        Text(
                            "Create collections to organize your books by subject, specialty, or reading goal.",
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                } else {
                    items(state.categories, key = { it.id }) { category ->
                        CollectionCard(
                            category = category,
                            books = state.documents.filter { it.categoryId == category.id },
                            onOpen = {
                                haptics.tap()
                                filter = category.id
                                tabIndex = 0
                            },
                            onRemove = { removingCollectionId = category.id },
                        )
                    }
                }
            }
        }

        if (fabExpanded) {
            Box(
                Modifier
                    .fillMaxSize()
                    .background(Color.Black.copy(alpha = 0.22f))
                    .clickable { fabExpanded = false },
            )
        }

        HomeActionsFab(
            expanded = fabExpanded,
            onToggle = {
                haptics.tap()
                fabExpanded = !fabExpanded
            },
            canSync = state.bookFolders.isNotEmpty() && !state.folderScanning && !state.importing,
            canImport = !state.loading && !state.importing,
            canAddFolder = !state.loading,
            onSync = {
                haptics.tap()
                fabExpanded = false
                viewModel.rescanFolders()
            },
            onImport = {
                haptics.tap()
                fabExpanded = false
                onImport()
            },
            onAddFolder = {
                haptics.tap()
                fabExpanded = false
                onAddFolder()
            },
            onDrive = {
                haptics.tap()
                fabExpanded = false
                openDrive()
            },
            modifier = Modifier.align(Alignment.BottomEnd).padding(16.dp),
        )
    }
}

@Composable
internal fun HomeActionsFab(
    expanded: Boolean,
    onToggle: () -> Unit,
    canSync: Boolean,
    canImport: Boolean,
    canAddFolder: Boolean,
    onSync: () -> Unit,
    onImport: () -> Unit,
    onAddFolder: () -> Unit,
    onDrive: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Column(
        modifier = modifier,
        horizontalAlignment = Alignment.End,
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        AnimatedVisibility(visible = expanded) {
            Column(
                horizontalAlignment = Alignment.End,
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                FabMenuRow(
                    label = "Sync folders",
                    enabled = canSync,
                    tag = "rescanFoldersButton",
                    onClick = onSync,
                ) { Icon(Icons.Default.Refresh, "Scan book folders", modifier = Modifier.size(18.dp)) }
                FabMenuRow(
                    label = "Add folder",
                    enabled = canAddFolder,
                    tag = "addBookFolder",
                    onClick = onAddFolder,
                ) { FolderAddIcon() }
                FabMenuRow(
                    label = "Google Drive",
                    enabled = true,
                    tag = "libraryDrive",
                    onClick = onDrive,
                ) { Image(painterResource(R.drawable.ic_google_drive), "Google Drive", Modifier.size(20.dp)) }
                FabMenuRow(
                    label = "Import book",
                    enabled = canImport,
                    tag = "importDocument",
                    onClick = onImport,
                ) { Icon(Icons.Default.Add, "Import books", modifier = Modifier.size(20.dp)) }
            }
        }
        FloatingActionButton(
            onClick = onToggle,
            shape = CircleShape,
            containerColor = MaterialTheme.colorScheme.primary,
            contentColor = MaterialTheme.colorScheme.onPrimary,
            modifier = Modifier.testTag("homeActionsFab"),
        ) {
            Icon(
                if (expanded) Icons.Default.Close else Icons.Default.Add,
                contentDescription = if (expanded) "Close actions" else "Library actions",
            )
        }
    }
}

@Composable
private fun FabMenuRow(
    label: String,
    enabled: Boolean,
    tag: String,
    onClick: () -> Unit,
    icon: @Composable () -> Unit,
) {
    Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        Surface(
            shape = RoundedCornerShape(10.dp),
            color = MaterialTheme.colorScheme.surfaceContainerHigh,
            shadowElevation = 2.dp,
        ) {
            Text(
                label,
                style = MaterialTheme.typography.labelLarge,
                color =
                    if (enabled) {
                        MaterialTheme.colorScheme.onSurface
                    } else {
                        MaterialTheme.colorScheme.onSurface.copy(alpha = 0.45f)
                    },
                modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp),
            )
        }
        SmallFloatingActionButton(
            onClick = { if (enabled) onClick() },
            shape = CircleShape,
            containerColor = MaterialTheme.colorScheme.surfaceContainerLow,
            contentColor = MaterialTheme.colorScheme.onSurface,
            modifier = Modifier.testTag(tag),
        ) { icon() }
    }
}

@Composable
private fun ShelfSection(
    title: String,
    books: List<LibraryDocument>,
    onMore: () -> Unit,
    onOpen: (LibraryDocument) -> Unit,
    onHold: (LibraryDocument) -> Unit,
) {
    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
        Row(
            Modifier.fillMaxWidth().clickable { onMore() },
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            Text(title, style = MaterialTheme.typography.titleLarge.copy(fontFamily = FontFamily.Serif))
            Icon(Icons.AutoMirrored.Filled.ArrowForward, contentDescription = "Open $title", modifier = Modifier.size(20.dp))
        }
        LazyRow(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            items(books, key = { it.id }) { book ->
                PortraitBookCard(
                    book = book,
                    onOpen = { onOpen(book) },
                    onHold = { onHold(book) },
                    modifier = Modifier.width(114.dp),
                )
            }
        }
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun PortraitBookCard(
    book: LibraryDocument,
    onOpen: () -> Unit,
    onHold: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Column(
        modifier
            .clip(RoundedCornerShape(12.dp))
            .combinedClickable(onClick = onOpen, onLongClick = onHold)
            .testTag("document-${book.id}"),
        verticalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        BookCover(book, compactBadge = true)
        Text(
            book.title,
            style = MaterialTheme.typography.bodySmall.copy(fontWeight = FontWeight.Medium),
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

@Composable
private fun CollectionCard(
    category: LibraryCategory,
    books: List<LibraryDocument>,
    onOpen: () -> Unit,
    onRemove: () -> Unit,
) {
    Surface(
        shape = RoundedCornerShape(14.dp),
        color = MaterialTheme.colorScheme.surfaceContainerLow,
        modifier = Modifier.fillMaxWidth().clip(RoundedCornerShape(14.dp)).clickable(onClick = onOpen),
    ) {
        Row(
            Modifier.fillMaxWidth().padding(14.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Text(category.name, style = MaterialTheme.typography.titleMedium)
                Text(
                    "${books.size} ${if (books.size == 1) "book" else "books"}",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            TextButton(onClick = onRemove) { Text("Remove") }
        }
    }
}

@Composable
private fun FilterOptionRow(
    label: String,
    selected: Boolean,
    onClick: () -> Unit,
) {
    Surface(
        shape = RoundedCornerShape(10.dp),
        color = if (selected) MaterialTheme.colorScheme.primaryContainer else MaterialTheme.colorScheme.surfaceContainerLow,
        modifier = Modifier.fillMaxWidth().clip(RoundedCornerShape(10.dp)).clickable(onClick = onClick),
    ) {
        Text(
            label,
            Modifier.padding(horizontal = 14.dp, vertical = 12.dp),
            style = MaterialTheme.typography.bodyLarge,
            color = if (selected) MaterialTheme.colorScheme.onPrimaryContainer else MaterialTheme.colorScheme.onSurface,
        )
    }
}

@Composable
private fun FolderAddIcon() {
    val tint = MaterialTheme.colorScheme.onSurface
    Canvas(Modifier.size(22.dp)) {
        val w = size.width
        val h = size.height
        val path =
            androidx.compose.ui.graphics.Path().apply {
                moveTo(w * 0.1f, h * 0.25f)
                lineTo(w * 0.42f, h * 0.25f)
                lineTo(w * 0.52f, h * 0.36f)
                lineTo(w * 0.9f, h * 0.36f)
                lineTo(w * 0.9f, h * 0.82f)
                lineTo(w * 0.1f, h * 0.82f)
                close()
            }
        drawPath(path, tint, style = Stroke(width = 1.8.dp.toPx(), cap = StrokeCap.Round))
        drawLine(tint, Offset(w * 0.5f, h * 0.48f), Offset(w * 0.5f, h * 0.7f), strokeWidth = 1.8.dp.toPx(), cap = StrokeCap.Round)
        drawLine(tint, Offset(w * 0.39f, h * 0.59f), Offset(w * 0.61f, h * 0.59f), strokeWidth = 1.8.dp.toPx(), cap = StrokeCap.Round)
    }
}

private val coverSlots = Semaphore(2)
private val covers =
    object : LruCache<String, Bitmap>(6 * 1024 * 1024) {
        override fun sizeOf(
            key: String,
            value: Bitmap,
        ): Int = value.allocationByteCount
    }

@Composable
internal fun BookCover(
    book: LibraryDocument,
    compactBadge: Boolean = false,
) {
    val context = LocalContext.current
    val bitmap by produceState<Bitmap?>(null, book.id, book.cachedLocally) {
        val coverStore = DocumentCoverCache(File(context.noBackupFilesDir, "covers"))
        val cachedThumb = covers.get(book.id) ?: coverStore.load(book.id)?.also { covers.put(book.id, it) }
        if (cachedThumb != null) {
            value = cachedThumb
        } else if (book.cachedLocally && File(book.localPath).isFile) {
            if (book.mediaType == "application/pdf") {
                value =
                    coverSlots.withPermit {
                        covers.get(book.id) ?: try {
                            loadDocumentPreview(book, 0, 280).bitmap?.also {
                                covers.put(book.id, it)
                                coverStore.save(book.id, it)
                            }
                        } catch (cancelled: kotlinx.coroutines.CancellationException) {
                            throw cancelled
                        } catch (_: Exception) {
                            null
                        }
                    }
            } else if (book.mediaType in setOf("application/vnd.comicbook+zip", "application/x-cbz")) {
                value =
                    coverSlots.withPermit {
                        covers.get(book.id) ?: CbzMangaArchive.loadCoverBitmap(book.localPath)?.also {
                            covers.put(book.id, it)
                            coverStore.save(book.id, it)
                        }
                    }
            }
        }
    }
    val topRightBadge =
        when {
            book.ingestionState == "failed" -> "!"
            book.ingestionState !in setOf("ready", "complete", "completed") -> "…"
            book.lastReadAt != null -> "p.${book.pageIndex + 1}"
            else ->
                book.mediaType
                    .substringAfterLast('/')
                    .uppercase()
                    .take(4)
        }
    Surface(
        shape = RoundedCornerShape(12.dp),
        shadowElevation = 3.dp,
        color = MaterialTheme.colorScheme.surfaceContainerLow,
        modifier = Modifier.fillMaxWidth().aspectRatio(0.68f),
    ) {
        Box(contentAlignment = Alignment.Center) {
            val cover = bitmap
            if (cover != null) {
                Image(
                    cover.asImageBitmap(),
                    "First page of ${book.title}",
                    contentScale = ContentScale.Crop,
                    modifier = Modifier.fillMaxSize(),
                )
            } else {
                val gradient =
                    Brush.linearGradient(
                        listOf(
                            MaterialTheme.colorScheme.primaryContainer,
                            MaterialTheme.colorScheme.secondaryContainer,
                        ),
                    )
                Column(
                    Modifier.fillMaxSize().background(gradient).padding(12.dp),
                    verticalArrangement = Arrangement.Center,
                ) {
                    Text(
                        book.title,
                        style = MaterialTheme.typography.titleSmall.copy(fontFamily = FontFamily.Serif),
                        maxLines = 4,
                        overflow = TextOverflow.Ellipsis,
                        color = MaterialTheme.colorScheme.onPrimaryContainer,
                    )
                    Spacer(Modifier.height(10.dp))
                    Text(
                        book.mediaType.substringAfterLast('/').uppercase(),
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onPrimaryContainer,
                    )
                }
            }
            if (compactBadge) {
                Surface(
                    shape = RoundedCornerShape(8.dp),
                    color = Color(0xCC121417),
                    modifier = Modifier.align(Alignment.TopEnd).padding(6.dp),
                ) {
                    Text(
                        topRightBadge,
                        Modifier.padding(horizontal = 6.dp, vertical = 2.dp),
                        style = MaterialTheme.typography.labelSmall,
                        color = Color.White,
                    )
                }
                if (book.isAvailableRemotely || book.isLegacyCloudSource) {
                    Surface(
                        shape = RoundedCornerShape(8.dp),
                        color = if (book.cachedLocally) Color(0xCC1E5631) else Color(0xCC243B55),
                        modifier = Modifier.align(Alignment.BottomStart).padding(6.dp),
                    ) {
                        Text(
                            if (book.isLegacyCloudSource) {
                                "Legacy"
                            } else if (book.cachedLocally) {
                                "Drive · offline"
                            } else {
                                "Drive"
                            },
                            Modifier.padding(horizontal = 6.dp, vertical = 2.dp),
                            style = MaterialTheme.typography.labelSmall,
                            color = Color.White,
                        )
                    }
                }
            }
        }
    }
}
