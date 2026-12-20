package dev.entangle.app.ui

import android.graphics.Bitmap
import android.util.LruCache
import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.SizeTransform
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.interaction.MutableInteractionSource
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
import androidx.compose.foundation.layout.heightIn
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
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.ArrowForward
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Search
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.LoadingIndicator
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.ToggleFloatingActionButton
import androidx.compose.material3.ToggleFloatingActionButtonDefaults
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.material3.ripple
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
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
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import dev.entangle.app.R
import dev.entangle.app.core.AppState
import dev.entangle.app.core.EntangleViewModel
import dev.entangle.app.data.BookCatalogEntry
import dev.entangle.app.data.CbzMangaArchive
import dev.entangle.app.data.DocumentCoverCache
import dev.entangle.app.data.loadDocumentPreview
import dev.entangle.app.domain.LibraryCategory
import dev.entangle.app.domain.LibraryDocument
import dev.entangle.app.domain.formatBinarySize
import kotlinx.coroutines.delay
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
    isActive: Boolean = true,
) {
    val haptics = rememberEntangleHaptics(state.readingSettings.hapticsEnabled)
    var query by rememberSaveable { mutableStateOf("") }
    var tabIndex by rememberSaveable { mutableIntStateOf(0) } // 0 = Books, 1 = Collections
    var detailTargetKey by rememberSaveable { mutableStateOf<String?>(null) } // null = Home feed, "continue", "uncategorized", "cat:<id>"
    var detailQuery by rememberSaveable(detailTargetKey) { mutableStateOf("") }
    var detailSearchOpen by rememberSaveable(detailTargetKey) { mutableStateOf(false) }
    var detailSortMode by rememberSaveable(detailTargetKey) { mutableIntStateOf(0) } // 0 = Recent, 1 = Title, 2 = Size
    var showDrive by rememberSaveable { mutableStateOf(false) }
    var showProfileSheet by rememberSaveable { mutableStateOf(false) }
    var showUpdateSheet by rememberSaveable { mutableStateOf(false) }
    var fabExpanded by rememberSaveable { mutableStateOf(false) }
    val openDrive = {
        showDrive = true
    }
    var createCollectionSheet by rememberSaveable { mutableStateOf(false) }
    var categoryName by rememberSaveable { mutableStateOf("") }
    var holdBookId by rememberSaveable { mutableStateOf<String?>(null) }
    var confirmRemoveInSheet by rememberSaveable(holdBookId) { mutableStateOf(false) }
    var removingCollectionId by rememberSaveable { mutableStateOf<String?>(null) }

    LaunchedEffect(state.categories, state.loading, detailTargetKey) {
        val activeKey = detailTargetKey
        if (!state.loading && activeKey != null && activeKey.startsWith("cat:")) {
            val categoryId = activeKey.removePrefix("cat:")
            if (state.categories.none { it.id == categoryId }) {
                detailTargetKey = null
            }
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

    if (showUpdateSheet) {
        AppUpdateSheet(
            state = state.appUpdate,
            onCheck = { viewModel.checkForAppUpdates(manual = true) },
            onDownload = viewModel::downloadAndPrepareUpdate,
            onCancelDownload = viewModel::cancelAppUpdateDownload,
            onInstallReady = viewModel::requestInstallReadyUpdate,
            onTogglePreReleases = viewModel::setIncludePreReleases,
            onDismiss = { showUpdateSheet = false },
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
                Text(
                    stringResource(R.string.home_new_collection),
                    style = MaterialTheme.typography.titleLarge.copy(fontFamily = FontFamily.Serif),
                )
                OutlinedTextField(
                    categoryName,
                    { categoryName = it.take(80) },
                    label = { Text(stringResource(R.string.home_collection_name)) },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth().testTag("categoryName"),
                )
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
                    TextButton(onClick = { createCollectionSheet = false }) { Text(stringResource(R.string.action_cancel)) }
                    @OptIn(ExperimentalMaterial3ExpressiveApi::class)
                    Button(
                        onClick = {
                            haptics.confirm()
                            viewModel.createCategory(categoryName)
                            categoryName = ""
                            createCollectionSheet = false
                        },
                        shapes = ButtonDefaults.shapes(),
                        enabled = categoryName.isNotBlank(),
                    ) { Text(stringResource(R.string.action_create)) }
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
                Text(stringResource(R.string.home_remove_collection, removingCollection.name), style = MaterialTheme.typography.titleLarge)
                Text(
                    "Books inside this collection will stay in your library as uncategorized.",
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
                    TextButton(onClick = { removingCollectionId = null }) { Text(stringResource(R.string.action_cancel)) }
                    @OptIn(ExperimentalMaterial3ExpressiveApi::class)
                    Button(
                        shapes = ButtonDefaults.shapes(),
                        colors = ButtonDefaults.buttonColors(containerColor = MaterialTheme.colorScheme.error),
                        onClick = {
                            haptics.confirm()
                            viewModel.removeCategory(removingCollection.id)
                            removingCollectionId = null
                        },
                    ) { Text(stringResource(R.string.action_remove)) }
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
                            EntangleFormatting.readableBookTitle(holdBook.title),
                            style = MaterialTheme.typography.titleLarge,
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
                Text(
                    stringResource(R.string.home_collection_label),
                    style = MaterialTheme.typography.labelLarge,
                    color = MaterialTheme.colorScheme.primary,
                )
                LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    item {
                        EntangleExpressiveFilterPill(
                            selected = holdBook.categoryId == null,
                            label = stringResource(R.string.home_uncategorized),
                            onClick = {
                                haptics.tap()
                                viewModel.assignCategory(holdBook, null)
                            },
                            modifier = Modifier.testTag("moveUncategorized"),
                        )
                    }
                    items(state.categories, key = { it.id }) { category ->
                        EntangleExpressiveFilterPill(
                            selected = holdBook.categoryId == category.id,
                            label = category.name,
                            onClick = {
                                haptics.tap()
                                viewModel.assignCategory(holdBook, category.id)
                            },
                        )
                    }
                    item {
                        EntangleExpressiveFilterPill(
                            selected = false,
                            label = stringResource(R.string.home_new_chip),
                            onClick = {
                                holdBookId = null
                                createCollectionSheet = true
                            },
                        )
                    }
                }
                @OptIn(ExperimentalMaterial3ExpressiveApi::class)
                val sheetShapes = ButtonDefaults.shapes()
                if (holdBook.ingestionState == "failed") {
                    @OptIn(ExperimentalMaterial3ExpressiveApi::class)
                    OutlinedButton(
                        onClick = {
                            haptics.tap()
                            viewModel.retryIngestion(holdBook)
                        },
                        shapes = sheetShapes,
                        modifier = Modifier.fillMaxWidth(),
                    ) { Text(stringResource(R.string.home_retry_indexing)) }
                } else if (holdBook.ingestionState in setOf("pending", "extracting", "indexing", "paused")) {
                    @OptIn(ExperimentalMaterial3ExpressiveApi::class)
                    OutlinedButton(
                        onClick = {
                            haptics.tap()
                            viewModel.setIngestionPaused(holdBook, holdBook.ingestionState != "paused")
                        },
                        shapes = sheetShapes,
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Text(if (holdBook.ingestionState == "paused") "Resume indexing" else "Pause indexing")
                    }
                } else if (holdBook.ingestionState == "ready" &&
                    holdBook.indexedPassages == 0 &&
                    holdBook.mediaType !in setOf("application/vnd.comicbook+zip", "application/x-cbz")
                ) {
                    @OptIn(ExperimentalMaterial3ExpressiveApi::class)
                    OutlinedButton(
                        onClick = {
                            haptics.tap()
                            viewModel.enableDocumentIndexing(holdBook)
                            holdBookId = null
                        },
                        shapes = sheetShapes,
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Text(stringResource(R.string.home_index_graph))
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
                    @OptIn(ExperimentalMaterial3ExpressiveApi::class)
                    OutlinedButton(
                        onClick = {
                            haptics.tap()
                            viewModel.uploadDocumentToDrive(holdBook)
                            holdBookId = null
                        },
                        shapes = sheetShapes,
                        enabled = !state.cloudBusy,
                        modifier = Modifier.fillMaxWidth().testTag("uploadBookToCloudButton"),
                    ) {
                        Text(stringResource(R.string.home_upload_original))
                    }
                } else if (holdBook.isAvailableRemotely && holdBook.cachedLocally && holdBook.isIndexed) {
                    @OptIn(ExperimentalMaterial3ExpressiveApi::class)
                    OutlinedButton(
                        onClick = {
                            haptics.tap()
                            viewModel.offloadLocalDocument(holdBook)
                            holdBookId = null
                        },
                        shapes = sheetShapes,
                        enabled = !state.cloudBusy,
                        modifier = Modifier.fillMaxWidth().testTag("offloadLocalBookButton"),
                    ) {
                        Text(stringResource(R.string.home_offload_local))
                    }
                } else if (holdBook.isAvailableRemotely && !holdBook.cachedLocally) {
                    @OptIn(ExperimentalMaterial3ExpressiveApi::class)
                    OutlinedButton(
                        onClick = {
                            haptics.tap()
                            viewModel.hydrateRemoteDocument(holdBook)
                            holdBookId = null
                        },
                        shapes = sheetShapes,
                        enabled = !state.cloudBusy,
                        modifier = Modifier.fillMaxWidth().testTag("downloadRemoteBookButton"),
                    ) {
                        Text(stringResource(R.string.home_download_original))
                    }
                }
                if (holdBook.isAvailableRemotely && holdBook.cachedLocally && holdBook.isIndexed) {
                    val pinned = holdBook.id in state.offlinePins
                    @OptIn(ExperimentalMaterial3ExpressiveApi::class)
                    OutlinedButton(
                        onClick = { viewModel.setBookPinned(holdBook, !pinned) },
                        shapes = sheetShapes,
                        enabled = !state.cloudBusy,
                        modifier = Modifier.fillMaxWidth(),
                    ) { Text(if (pinned) "Remove offline pin" else "Keep original offline") }
                }
                if (confirmRemoveInSheet) {
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                        @OptIn(ExperimentalMaterial3ExpressiveApi::class)
                        OutlinedButton(
                            onClick = { confirmRemoveInSheet = false },
                            shapes = sheetShapes,
                            modifier = Modifier.weight(1f),
                        ) { Text(stringResource(R.string.home_keep_book)) }
                        @OptIn(ExperimentalMaterial3ExpressiveApi::class)
                        Button(
                            shapes = sheetShapes,
                            colors = ButtonDefaults.buttonColors(containerColor = MaterialTheme.colorScheme.error),
                            onClick = {
                                haptics.confirm()
                                viewModel.removeDocument(holdBook)
                                holdBookId = null
                            },
                            modifier = Modifier.weight(1f),
                        ) { Text(stringResource(R.string.home_confirm_remove)) }
                    }
                } else {
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                        @OptIn(ExperimentalMaterial3ExpressiveApi::class)
                        OutlinedButton(
                            onClick = { confirmRemoveInSheet = true },
                            shapes = sheetShapes,
                            modifier = Modifier.weight(1f),
                        ) { Text(stringResource(R.string.action_remove)) }
                        @OptIn(ExperimentalMaterial3ExpressiveApi::class)
                        Button(
                            shapes = sheetShapes,
                            onClick = {
                                haptics.tap()
                                holdBookId = null
                                onOpen(holdBook)
                            },
                            modifier = Modifier.weight(1f),
                        ) { Text(stringResource(R.string.home_read_book)) }
                    }
                }
            }
        }
    }

    LaunchedEffect(isActive) {
        if (!isActive) fabExpanded = false
    }

    BackHandler(enabled = isActive && fabExpanded) { fabExpanded = false }
    BackHandler(enabled = isActive && !fabExpanded && detailTargetKey != null) { detailTargetKey = null }

    val sortedBooks =
        remember(state.documents) {
            state.documents.sortedByDescending { it.lastReadAt ?: "" }
        }
    val filteredBooks =
        remember(sortedBooks, query, state.catalogMetadata) {
            val q = query.trim()
            if (q.isEmpty()) {
                sortedBooks
            } else {
                sortedBooks.filter { book ->
                    book.title.contains(q, ignoreCase = true) ||
                        EntangleFormatting.readableBookTitle(book.title).contains(q, ignoreCase = true) ||
                        state.catalogMetadata[book.id]?.author?.contains(q, ignoreCase = true) == true
                }
            }
        }
    val booksByCategory = remember(sortedBooks) { sortedBooks.groupBy { it.categoryId } }
    val bottomBarClearance = LocalEntangleBottomBarPadding.current

    Box(Modifier.fillMaxSize()) {
        val activeDetailKey = detailTargetKey
        if (activeDetailKey != null) {
            val (detailTitle, rawDetailBooks) =
                when {
                    activeDetailKey == "continue" ->
                        "Continue Reading" to sortedBooks.filter { it.lastReadAt != null }
                    activeDetailKey == "uncategorized" ->
                        "Uncategorized" to booksByCategory[null].orEmpty()
                    activeDetailKey.startsWith("cat:") -> {
                        val catId = activeDetailKey.removePrefix("cat:")
                        val category = state.categories.find { it.id == catId }
                        (category?.name ?: "Collection") to booksByCategory[catId].orEmpty()
                    }
                    else -> "All Books" to sortedBooks
                }
            val visibleDetailBooks =
                remember(rawDetailBooks, detailQuery, detailSortMode, state.catalogMetadata) {
                    val q = detailQuery.trim()
                    rawDetailBooks
                        .filter { book ->
                            q.isEmpty() ||
                                book.title.contains(q, ignoreCase = true) ||
                                EntangleFormatting.readableBookTitle(book.title).contains(q, ignoreCase = true) ||
                                state.catalogMetadata[book.id]?.author?.contains(q, ignoreCase = true) == true
                        }.let { list ->
                            when (detailSortMode) {
                                1 -> list.sortedBy { EntangleFormatting.readableBookTitle(it.title).lowercase() }
                                2 -> list.sortedByDescending { it.fileSizeBytes }
                                else -> list.sortedByDescending { it.lastReadAt ?: "" }
                            }
                        }
                }
            CategoryDetailView(
                title = detailTitle,
                books = visibleDetailBooks,
                catalogMetadata = state.catalogMetadata,
                searchOpen = detailSearchOpen,
                query = detailQuery,
                sortMode = detailSortMode,
                bottomBarClearance = bottomBarClearance,
                onBack = {
                    haptics.tap()
                    detailTargetKey = null
                },
                onToggleSearch = {
                    haptics.tap()
                    detailSearchOpen = !detailSearchOpen
                    if (!detailSearchOpen) detailQuery = ""
                },
                onQueryChange = { detailQuery = it },
                onSortChange = { detailSortMode = it },
                onOpen = { book ->
                    haptics.tap()
                    onOpen(book)
                },
                onHold = { book ->
                    haptics.longPress()
                    holdBookId = book.id
                },
            )
        } else {
            Column(Modifier.fillMaxSize().testTag("homeLibrary")) {
                Column(
                    Modifier
                        .fillMaxWidth()
                        .padding(start = 16.dp, end = 16.dp, top = 16.dp, bottom = 10.dp),
                    verticalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    Row(
                        Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                    ) {
                        Surface(
                            shape = CircleShape,
                            color = MaterialTheme.colorScheme.surfaceContainerLow,
                            border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
                            modifier = Modifier.weight(1f).height(46.dp),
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
                                        onValueChange = {
                                            query = it
                                            fabExpanded = false
                                            if (it.isNotEmpty() && tabIndex != 0) tabIndex = 0
                                        },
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
                                            contentDescription = stringResource(R.string.cd_clear_search),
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

                    EntangleConnectedToggleGroup(
                        items = listOf("Books" to 0, "Collections" to 1),
                        selected = { (_, idx) -> tabIndex == idx },
                        label = { (label, _) -> label },
                        itemTag = { (label, _) -> "tab-$label" },
                        onSelect = { (_, idx) ->
                            if (tabIndex != idx) {
                                haptics.tap()
                                fabExpanded = false
                                tabIndex = idx
                            }
                        },
                        containerColor = MaterialTheme.colorScheme.surfaceContainerLow,
                        contentColor = MaterialTheme.colorScheme.onSurfaceVariant,
                        checkedContainerColor = MaterialTheme.colorScheme.primary,
                        checkedContentColor = MaterialTheme.colorScheme.onPrimary,
                        expandedRatio = 0.06f,
                        textStyle = MaterialTheme.typography.titleSmall,
                        contentPadding = PaddingValues(horizontal = 14.dp, vertical = 8.dp),
                        modifier = Modifier.fillMaxWidth(),
                    )

                    val pendingUpdate = state.appUpdate.availableRelease
                    if (pendingUpdate != null && state.appUpdate.bannerDismissedForTag != pendingUpdate.tagName) {
                        Surface(
                            onClick = {
                                haptics.tap()
                                showUpdateSheet = true
                            },
                            shape = RoundedCornerShape(14.dp),
                            color = MaterialTheme.colorScheme.secondaryContainer,
                            modifier = Modifier.fillMaxWidth().testTag("homeUpdateBanner"),
                        ) {
                            Row(
                                Modifier.fillMaxWidth().padding(horizontal = 14.dp, vertical = 10.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(10.dp),
                            ) {
                                Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                                    Text(
                                        "Update available · v${pendingUpdate.versionName}",
                                        style = MaterialTheme.typography.titleSmall,
                                        color = MaterialTheme.colorScheme.onSecondaryContainer,
                                    )
                                    Text(
                                        when {
                                            state.appUpdate.readyApkPath != null -> "Verified · Ready to install"
                                            state.appUpdate.downloading -> "Downloading update…"
                                            pendingUpdate.prerelease -> "GitHub Pre-release"
                                            else -> "GitHub Release"
                                        },
                                        style = MaterialTheme.typography.bodySmall,
                                        color = MaterialTheme.colorScheme.onSecondaryContainer.copy(alpha = 0.85f),
                                    )
                                }
                                TextButton(
                                    onClick = {
                                        haptics.tap()
                                        showUpdateSheet = true
                                    },
                                    modifier = Modifier.testTag("homeUpdateAction"),
                                ) {
                                    Text(
                                        if (state.appUpdate.readyApkPath != null) "Install" else "Update",
                                        color = MaterialTheme.colorScheme.primary,
                                    )
                                }
                                IconButton(
                                    onClick = {
                                        haptics.tap()
                                        viewModel.dismissUpdateBanner()
                                    },
                                    modifier = Modifier.size(28.dp).testTag("dismissHomeUpdateBanner"),
                                ) {
                                    Icon(
                                        Icons.Default.Close,
                                        contentDescription = stringResource(R.string.cd_dismiss_update_banner),
                                        modifier = Modifier.size(16.dp),
                                        tint = MaterialTheme.colorScheme.onSecondaryContainer,
                                    )
                                }
                            }
                        }
                    }

                    if (state.driveImportsQueued > 0 || state.driveImportsRunning > 0 || state.driveImportIssue != null) {
                        DriveImportStatus(state)
                    }

                    if (state.loading || state.importing || state.folderScanning) {
                        Row(horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically) {
                            LoadingIndicator(Modifier.size(24.dp))
                            Text(
                                state.importStatus
                                    ?: if (state.importing) "Adding books…" else "Opening library…",
                                style = MaterialTheme.typography.bodyMedium,
                            )
                        }
                    }
                }

                val spatialSpec = MaterialTheme.motionScheme.defaultSpatialSpec<IntOffset>()
                val effectsSpec = MaterialTheme.motionScheme.defaultEffectsSpec<Float>()
                AnimatedContent(
                    targetState = tabIndex,
                    transitionSpec = {
                        val direction = if (targetState > initialState) 1 else -1
                        (slideInHorizontally(spatialSpec) { width -> direction * (width / 8) } + fadeIn(effectsSpec))
                            .togetherWith(slideOutHorizontally(spatialSpec) { width -> -direction * (width / 8) } + fadeOut(effectsSpec))
                            .using(SizeTransform(clip = false))
                    },
                    modifier = Modifier.weight(1f).fillMaxWidth(),
                    label = "homeTabContent",
                ) { activeTab ->
                    if (activeTab == 0) {
                        LazyColumn(
                            Modifier.fillMaxSize(),
                            contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 4.dp, bottom = 96.dp + bottomBarClearance),
                            verticalArrangement = Arrangement.spacedBy(20.dp),
                        ) {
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
                                                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                                                    @OptIn(ExperimentalMaterial3ExpressiveApi::class)
                                                    Button(
                                                        onClick = onImport,
                                                        shapes = ButtonDefaults.shapes(),
                                                    ) { Text(stringResource(R.string.home_import_device)) }
                                                    @OptIn(ExperimentalMaterial3ExpressiveApi::class)
                                                    OutlinedButton(
                                                        onClick = openDrive,
                                                        shapes = ButtonDefaults.shapes(),
                                                    ) { Text(stringResource(R.string.home_add_drive)) }
                                                }
                                            }
                                        }
                                    }
                                }
                            } else if (query.isNotBlank()) {
                                items(filteredBooks, key = { it.id }) { book ->
                                    PlayBooksListRow(
                                        book = book,
                                        catalogInfo = state.catalogMetadata[book.id],
                                        onOpen = {
                                            haptics.tap()
                                            onOpen(book)
                                        },
                                        onHold = {
                                            haptics.longPress()
                                            holdBookId = book.id
                                        },
                                    )
                                }
                            } else {
                                val continueReading = sortedBooks.filter { it.lastReadAt != null }
                                if (continueReading.isNotEmpty()) {
                                    item(key = "shelf-continue") {
                                        ShelfSection(
                                            title = stringResource(R.string.home_continue_reading),
                                            books = continueReading,
                                            onMore = {
                                                haptics.tap()
                                                detailTargetKey = "continue"
                                            },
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
                                val populatedCategories =
                                    state.categories
                                        .mapNotNull { category ->
                                            val catBooks = booksByCategory[category.id].orEmpty()
                                            if (catBooks.isEmpty()) null else category to catBooks
                                        }.sortedByDescending { (_, books) -> books.size }
                                populatedCategories.forEach { (category, catBooks) ->
                                    item(key = "shelf-${category.id}") {
                                        ShelfSection(
                                            title = category.name,
                                            books = catBooks,
                                            onMore = {
                                                haptics.tap()
                                                detailTargetKey = "cat:${category.id}"
                                            },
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
                                val uncategorized = booksByCategory[null].orEmpty()
                                if (uncategorized.isNotEmpty()) {
                                    item(key = "shelf-uncategorized") {
                                        ShelfSection(
                                            title = if (populatedCategories.isEmpty()) "All Books" else "Uncategorized",
                                            books = uncategorized,
                                            onMore = {
                                                haptics.tap()
                                                detailTargetKey = "uncategorized"
                                            },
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
                        }
                    } else {
                        val uncategorizedBooks = booksByCategory[null].orEmpty()
                        val orderedCategories =
                            remember(state.categories, booksByCategory) {
                                state.categories.sortedWith(
                                    compareByDescending<LibraryCategory> { (booksByCategory[it.id]?.size ?: 0) > 0 }
                                        .thenByDescending { booksByCategory[it.id]?.size ?: 0 }
                                        .thenBy { it.name.lowercase() },
                                )
                            }
                        LazyColumn(
                            Modifier.fillMaxSize(),
                            contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 4.dp, bottom = 96.dp + bottomBarClearance),
                            verticalArrangement = Arrangement.spacedBy(12.dp),
                        ) {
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
                                    ) { Text(stringResource(R.string.home_new_collection_action)) }
                                }
                            }
                            if (uncategorizedBooks.isNotEmpty() || state.organizingLibrary) {
                                item(key = "catalog-organize-banner") {
                                    Surface(
                                        shape = RoundedCornerShape(14.dp),
                                        color = MaterialTheme.colorScheme.secondaryContainer.copy(alpha = 0.55f),
                                        modifier = Modifier.fillMaxWidth(),
                                    ) {
                                        Column(
                                            Modifier.fillMaxWidth().padding(14.dp),
                                            verticalArrangement = Arrangement.spacedBy(8.dp),
                                        ) {
                                            Row(
                                                Modifier.fillMaxWidth(),
                                                verticalAlignment = Alignment.CenterVertically,
                                                horizontalArrangement = Arrangement.spacedBy(12.dp),
                                            ) {
                                                Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                                                    Text(
                                                        if (state.organizingLibrary) {
                                                            "Organizing with Book Catalog…"
                                                        } else {
                                                            "${uncategorizedBooks.size} uncategorized ${if (uncategorizedBooks.size == 1) "book" else "books"}"
                                                        },
                                                        style = MaterialTheme.typography.titleSmall,
                                                    )
                                                    Text(
                                                        state.organizeStatus?.resolve()
                                                            ?: stringResource(R.string.home_categorize_hint),
                                                        style = MaterialTheme.typography.bodySmall,
                                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                                        maxLines = 2,
                                                        overflow = TextOverflow.Ellipsis,
                                                    )
                                                }
                                                if (!state.organizingLibrary) {
                                                    FilledTonalActionChip(
                                                        label = stringResource(R.string.home_organize),
                                                        onClick = {
                                                            haptics.tap()
                                                            viewModel.autoOrganizeLibrary(forceRetry = false)
                                                        },
                                                    )
                                                }
                                            }
                                            if (state.organizingLibrary) {
                                                LinearProgressIndicator(Modifier.fillMaxWidth())
                                            }
                                        }
                                    }
                                }
                            }
                            if (orderedCategories.isEmpty() && uncategorizedBooks.isEmpty()) {
                                item {
                                    Text(
                                        "Create collections or import books to organize your library cleanly by subject.",
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    )
                                }
                            } else {
                                items(orderedCategories, key = { it.id }) { category ->
                                    CollectionCard(
                                        category = category,
                                        books = booksByCategory[category.id].orEmpty(),
                                        onOpen = {
                                            haptics.tap()
                                            detailTargetKey = "cat:${category.id}"
                                        },
                                        onRemove = { removingCollectionId = category.id },
                                    )
                                }
                                if (uncategorizedBooks.isNotEmpty()) {
                                    item(key = "collection-uncategorized") {
                                        CollectionCard(
                                            category = LibraryCategory("uncategorized", "Uncategorized"),
                                            books = uncategorizedBooks,
                                            onOpen = {
                                                haptics.tap()
                                                detailTargetKey = "uncategorized"
                                            },
                                            onRemove = null,
                                        )
                                    }
                                }
                            }
                        }
                    }
                }
            }

            val scrimAlpha by animateFloatAsState(
                targetValue = if (fabExpanded) 0.24f else 0f,
                animationSpec = MaterialTheme.motionScheme.fastEffectsSpec(),
                label = "fabScrim",
            )
            if (scrimAlpha > 0.005f) {
                val scrimInteraction = remember { MutableInteractionSource() }
                Box(
                    Modifier
                        .fillMaxSize()
                        .background(Color.Black.copy(alpha = scrimAlpha))
                        .clickable(
                            interactionSource = scrimInteraction,
                            indication = null,
                            enabled = fabExpanded,
                        ) { fabExpanded = false },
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
                modifier = Modifier.align(Alignment.BottomEnd).padding(end = 16.dp, bottom = 14.dp + bottomBarClearance),
            )
        }
    }
}

@OptIn(ExperimentalMaterial3ExpressiveApi::class)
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
    val fastSpatial = MaterialTheme.motionScheme.fastSpatialSpec<IntOffset>()
    val scaleSpatial = MaterialTheme.motionScheme.fastSpatialSpec<Float>()
    val fastEffects = MaterialTheme.motionScheme.fastEffectsSpec<Float>()
    Column(
        modifier = modifier,
        horizontalAlignment = Alignment.End,
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        AnimatedVisibility(
            visible = expanded,
            enter =
                fadeIn(fastEffects) +
                    slideInVertically(fastSpatial) { it / 4 } +
                    scaleIn(scaleSpatial, initialScale = 0.9f),
            exit = fadeOut(fastEffects) + scaleOut(fastEffects, targetScale = 0.92f),
        ) {
            Column(
                horizontalAlignment = Alignment.End,
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                HomeFabMenuAction(
                    label = stringResource(R.string.home_sync_folders),
                    enabled = canSync,
                    tag = "rescanFoldersButton",
                    staggerIndex = 3,
                    onClick = onSync,
                ) { Icon(Icons.Default.Refresh, stringResource(R.string.cd_scan_folders), modifier = Modifier.size(18.dp)) }
                HomeFabMenuAction(
                    label = stringResource(R.string.home_add_folder),
                    enabled = canAddFolder,
                    tag = "addBookFolder",
                    staggerIndex = 2,
                    onClick = onAddFolder,
                ) { FolderAddIcon(tint = LocalContentColor.current) }
                HomeFabMenuAction(
                    label = stringResource(R.string.drive_title),
                    enabled = true,
                    tag = "libraryDrive",
                    staggerIndex = 1,
                    onClick = onDrive,
                ) { Image(painterResource(R.drawable.ic_google_drive), stringResource(R.string.drive_title), Modifier.size(20.dp)) }
                HomeFabMenuAction(
                    label = stringResource(R.string.home_import_book),
                    enabled = canImport,
                    tag = "importDocument",
                    staggerIndex = 0,
                    onClick = onImport,
                ) { Icon(Icons.Default.Add, stringResource(R.string.cd_import_books), modifier = Modifier.size(20.dp)) }
            }
        }
        ToggleFloatingActionButton(
            checked = expanded,
            onCheckedChange = { onToggle() },
            modifier = Modifier.testTag("homeActionsFab"),
            containerColor =
                ToggleFloatingActionButtonDefaults.containerColor(
                    initialColor = MaterialTheme.colorScheme.primary,
                    finalColor = MaterialTheme.colorScheme.primaryContainer,
                ),
        ) {
            val iconTint =
                lerp(
                    MaterialTheme.colorScheme.onPrimary,
                    MaterialTheme.colorScheme.onPrimaryContainer,
                    checkedProgress,
                )
            Icon(
                imageVector = Icons.Default.Add,
                contentDescription = if (expanded) "Close actions" else "Library actions",
                tint = iconTint,
                modifier =
                    Modifier
                        .size(24.dp)
                        .graphicsLayer {
                            rotationZ = 45f * checkedProgress
                        },
            )
        }
    }
}

@Composable
private fun HomeFabMenuAction(
    label: String,
    enabled: Boolean,
    tag: String,
    staggerIndex: Int,
    onClick: () -> Unit,
    icon: @Composable () -> Unit,
) {
    var revealed by remember { mutableStateOf(false) }
    LaunchedEffect(staggerIndex) {
        if (staggerIndex > 0) delay(staggerIndex * 18L)
        revealed = true
    }
    val progress by animateFloatAsState(
        targetValue = if (revealed) 1f else 0f,
        animationSpec = MaterialTheme.motionScheme.fastSpatialSpec(),
        label = "fabItemReveal",
    )
    val itemAlpha by animateFloatAsState(
        targetValue = if (revealed) 1f else 0f,
        animationSpec = MaterialTheme.motionScheme.fastEffectsSpec(),
        label = "fabItemAlpha",
    )
    val contentColor =
        if (enabled) {
            MaterialTheme.colorScheme.onSurface
        } else {
            MaterialTheme.colorScheme.onSurface.copy(alpha = 0.45f)
        }
    Surface(
        onClick = { if (enabled) onClick() },
        shape = CircleShape,
        color = MaterialTheme.colorScheme.surfaceContainerLow,
        contentColor = contentColor,
        tonalElevation = 2.dp,
        shadowElevation = 4.dp,
        border = BorderStroke(0.5.dp, MaterialTheme.colorScheme.outlineVariant),
        modifier =
            Modifier
                .graphicsLayer {
                    val scale = 0.90f + (0.10f * progress)
                    scaleX = scale
                    scaleY = scale
                    translationY = (1f - progress) * 18f
                    alpha = itemAlpha
                }.heightIn(min = 44.dp)
                .testTag(tag),
    ) {
        Row(
            Modifier.padding(horizontal = 16.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            icon()
            Text(label, style = MaterialTheme.typography.labelLarge, maxLines = 1)
        }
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
            Icon(
                Icons.AutoMirrored.Filled.ArrowForward,
                contentDescription = stringResource(R.string.cd_open_book, title),
                modifier = Modifier.size(20.dp),
            )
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
    val interactionSource = remember { MutableInteractionSource() }
    val scale = rememberExpressivePressScale(interactionSource, pressedScale = 0.95f)
    Column(
        modifier
            .graphicsLayer {
                scaleX = scale
                scaleY = scale
            }.clip(RoundedCornerShape(12.dp))
            .combinedClickable(
                interactionSource = interactionSource,
                indication = ripple(),
                onClick = onOpen,
                onLongClick = onHold,
            ).testTag("document-${book.id}"),
        verticalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        BookCover(book, compactBadge = true)
        Text(
            EntangleFormatting.readableBookTitle(book.title),
            style = MaterialTheme.typography.bodySmall.copy(fontWeight = FontWeight.Medium),
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
        )
        Text(
            listOfNotNull(
                book.mediaType
                    .substringAfterLast('/')
                    .uppercase()
                    .take(4),
                if (book.fileSizeBytes > 0) formatBinarySize(book.fileSizeBytes) else null,
            ).joinToString(" · "),
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            maxLines = 1,
        )
    }
}

@Composable
private fun CategoryDetailView(
    title: String,
    books: List<LibraryDocument>,
    catalogMetadata: Map<String, BookCatalogEntry>,
    searchOpen: Boolean,
    query: String,
    sortMode: Int,
    bottomBarClearance: androidx.compose.ui.unit.Dp,
    onBack: () -> Unit,
    onToggleSearch: () -> Unit,
    onQueryChange: (String) -> Unit,
    onSortChange: (Int) -> Unit,
    onOpen: (LibraryDocument) -> Unit,
    onHold: (LibraryDocument) -> Unit,
) {
    var sortMenuOpen by remember { mutableStateOf(false) }
    Column(Modifier.fillMaxSize().testTag("categoryDetailView")) {
        Row(
            Modifier
                .fillMaxWidth()
                .padding(horizontal = 8.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            IconButton(onClick = onBack) {
                Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = stringResource(R.string.cd_back_to_shelves))
            }
            if (searchOpen) {
                Surface(
                    shape = CircleShape,
                    color = MaterialTheme.colorScheme.surfaceContainerLow,
                    border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
                    modifier = Modifier.weight(1f).height(40.dp),
                ) {
                    Box(Modifier.fillMaxSize().padding(horizontal = 14.dp), contentAlignment = Alignment.CenterStart) {
                        BasicTextField(
                            value = query,
                            onValueChange = onQueryChange,
                            singleLine = true,
                            textStyle =
                                MaterialTheme.typography.bodyMedium.copy(
                                    color = MaterialTheme.colorScheme.onSurface,
                                ),
                            cursorBrush = SolidColor(MaterialTheme.colorScheme.primary),
                            modifier = Modifier.fillMaxWidth(),
                        )
                        if (query.isEmpty()) {
                            Text(
                                "Search in $title…",
                                style = MaterialTheme.typography.bodyMedium,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                    }
                }
            } else {
                Text(
                    title,
                    style = MaterialTheme.typography.titleLarge,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f).padding(horizontal = 8.dp),
                )
            }
            IconButton(onClick = onToggleSearch) {
                Icon(
                    if (searchOpen) Icons.Default.Close else Icons.Default.Search,
                    contentDescription = if (searchOpen) "Close search" else "Search in $title",
                )
            }
            Box {
                IconButton(onClick = { sortMenuOpen = true }) {
                    Icon(Icons.Default.MoreVert, contentDescription = stringResource(R.string.cd_sort_options))
                }
                DropdownMenu(
                    expanded = sortMenuOpen,
                    onDismissRequest = { sortMenuOpen = false },
                ) {
                    listOf("Recently read", "Title A–Z", "File size").forEachIndexed { idx, label ->
                        DropdownMenuItem(
                            text = { Text(if (sortMode == idx) "✓ $label" else label) },
                            onClick = {
                                onSortChange(idx)
                                sortMenuOpen = false
                            },
                        )
                    }
                }
            }
        }
        if (books.isEmpty()) {
            Box(Modifier.fillMaxSize().padding(24.dp), contentAlignment = Alignment.Center) {
                Text(
                    if (query.isNotBlank()) "No matching books in $title." else "No books in $title yet.",
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        } else {
            LazyColumn(
                Modifier.fillMaxSize(),
                contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 6.dp, bottom = 96.dp + bottomBarClearance),
                verticalArrangement = Arrangement.spacedBy(14.dp),
            ) {
                items(books, key = { it.id }) { book ->
                    PlayBooksListRow(
                        book = book,
                        catalogInfo = catalogMetadata[book.id],
                        onOpen = { onOpen(book) },
                        onHold = { onHold(book) },
                    )
                }
            }
        }
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun PlayBooksListRow(
    book: LibraryDocument,
    catalogInfo: BookCatalogEntry?,
    onOpen: () -> Unit,
    onHold: () -> Unit,
) {
    val interactionSource = remember { MutableInteractionSource() }
    val scale = rememberExpressivePressScale(interactionSource, pressedScale = 0.98f)
    val formatLabel =
        book.mediaType
            .substringAfterLast('/')
            .uppercase()
            .take(5)
    val sizeLabel = if (book.fileSizeBytes > 0) formatBinarySize(book.fileSizeBytes) else null
    val progressLabel =
        when {
            book.ingestionState == "failed" -> "Needs attention"
            book.lastReadAt != null && book.pageIndex > 0 -> "Page ${book.pageIndex + 1}"
            book.lastReadAt != null -> "Started"
            book.indexedPassages > 0 -> "Indexed · Ready"
            else -> "Ready"
        }
    Row(
        Modifier
            .fillMaxWidth()
            .graphicsLayer {
                scaleX = scale
                scaleY = scale
            }.clip(RoundedCornerShape(10.dp))
            .combinedClickable(
                interactionSource = interactionSource,
                indication = ripple(),
                onClick = onOpen,
                onLongClick = onHold,
            ).padding(vertical = 4.dp)
            .testTag("document-${book.id}"),
        horizontalArrangement = Arrangement.spacedBy(16.dp),
        verticalAlignment = Alignment.Top,
    ) {
        Box(Modifier.width(66.dp)) {
            BookCover(book, compactBadge = false)
        }
        Column(
            Modifier.weight(1f).padding(top = 2.dp),
            verticalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            Text(
                EntangleFormatting.readableBookTitle(book.title),
                style = MaterialTheme.typography.titleMedium,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
            val author = catalogInfo?.author?.takeIf { it.isNotBlank() }
            if (author != null) {
                Text(
                    author,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            Text(
                listOfNotNull(formatLabel, sizeLabel, progressLabel).joinToString(" · "),
                style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}

@Composable
private fun FilledTonalActionChip(
    label: String,
    onClick: () -> Unit,
) {
    Surface(
        onClick = onClick,
        shape = CircleShape,
        color = MaterialTheme.colorScheme.primary,
        contentColor = MaterialTheme.colorScheme.onPrimary,
    ) {
        Text(
            label,
            style = MaterialTheme.typography.labelMedium,
            modifier = Modifier.padding(horizontal = 14.dp, vertical = 8.dp),
        )
    }
}

@Composable
private fun CollectionCard(
    category: LibraryCategory,
    books: List<LibraryDocument>,
    onOpen: () -> Unit,
    onRemove: (() -> Unit)?,
) {
    val interactionSource = remember { MutableInteractionSource() }
    val scale = rememberExpressivePressScale(interactionSource, pressedScale = 0.98f)
    val totalBytes = books.sumOf { it.fileSizeBytes }
    Surface(
        shape = RoundedCornerShape(16.dp),
        color = MaterialTheme.colorScheme.surfaceContainerLow,
        modifier =
            Modifier
                .fillMaxWidth()
                .graphicsLayer {
                    scaleX = scale
                    scaleY = scale
                }.clip(RoundedCornerShape(16.dp))
                .clickable(
                    interactionSource = interactionSource,
                    indication = ripple(),
                    onClick = onOpen,
                ),
    ) {
        Row(
            Modifier.fillMaxWidth().padding(14.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(14.dp),
        ) {
            CollectionCoverCollage(category.name, books)
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Text(
                    category.name,
                    style = MaterialTheme.typography.titleMedium,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                Text(
                    if (books.isEmpty()) {
                        "No books yet"
                    } else {
                        val sizePart = if (totalBytes >= 100_000) " · ${formatBinarySize(totalBytes)}" else ""
                        "${books.size} ${if (books.size == 1) "book" else "books"}$sizePart"
                    },
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            if (onRemove != null) {
                IconButton(onClick = onRemove) {
                    Icon(
                        Icons.Default.Delete,
                        contentDescription = stringResource(R.string.cd_remove_collection, category.name),
                        tint = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
            Icon(
                Icons.AutoMirrored.Filled.ArrowForward,
                contentDescription = stringResource(R.string.cd_open_collection, category.name),
                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.size(18.dp),
            )
        }
    }
}

@Composable
private fun CollectionCoverCollage(
    collectionName: String,
    books: List<LibraryDocument>,
) {
    val preview = books.take(3)
    if (preview.isEmpty()) {
        Surface(
            shape = RoundedCornerShape(10.dp),
            color = MaterialTheme.colorScheme.surfaceContainerHighest,
            modifier = Modifier.size(width = 56.dp, height = 66.dp),
        ) {
            Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                Text(
                    collectionName
                        .trim()
                        .take(1)
                        .uppercase()
                        .ifBlank { "B" },
                    style = MaterialTheme.typography.titleLarge.copy(fontFamily = FontFamily.Serif),
                    color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.65f),
                )
            }
        }
    } else {
        Box(Modifier.size(width = 64.dp, height = 66.dp), contentAlignment = Alignment.CenterStart) {
            preview.reversed().forEachIndexed { revIdx, book ->
                val idx = preview.size - 1 - revIdx
                Box(
                    Modifier
                        .padding(start = (idx * 10).dp)
                        .width(42.dp),
                ) {
                    BookCover(book, compactBadge = false)
                }
            }
        }
    }
}

@Composable
private fun FolderAddIcon(tint: Color = MaterialTheme.colorScheme.onSurface) {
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
            } else {
                value =
                    coverSlots.withPermit {
                        covers.get(book.id) ?: dev.entangle.app.data.loadBookCoverBitmap(book)?.also {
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
            book.lastReadAt != null ->
                if (book.mediaType in
                    setOf(
                        "text/html",
                        "application/xhtml+xml",
                        "text/plain",
                        "text/markdown",
                        "application/epub+zip",
                        "application/x-epub",
                    ) &&
                    book.scrollOffset > 0
                ) {
                    "▶"
                } else {
                    "p.${book.pageIndex + 1}"
                }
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
                            MaterialTheme.colorScheme.primary,
                        ),
                    )
                Column(
                    Modifier.fillMaxSize().background(gradient).padding(12.dp),
                    verticalArrangement = Arrangement.Center,
                ) {
                    Text(
                        EntangleFormatting.readableBookTitle(book.title),
                        style = MaterialTheme.typography.titleSmall.copy(fontFamily = FontFamily.Serif),
                        maxLines = 4,
                        overflow = TextOverflow.Ellipsis,
                        color = MaterialTheme.colorScheme.onPrimaryContainer,
                    )
                    Spacer(Modifier.height(10.dp))
                    Text(
                        book.mediaType.substringAfterLast('/').uppercase(),
                        style = EntangleMonoTextStyle,
                        color = MaterialTheme.colorScheme.onPrimaryContainer,
                    )
                }
            }
            if (compactBadge) {
                Surface(
                    shape = RoundedCornerShape(8.dp),
                    color = Color(0xCC1B1C1A),
                    modifier = Modifier.align(Alignment.TopEnd).padding(6.dp),
                ) {
                    Text(
                        topRightBadge,
                        Modifier.padding(horizontal = 6.dp, vertical = 2.dp),
                        style = EntangleMonoTextStyle,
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
