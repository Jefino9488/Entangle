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
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.ArrowForward
import androidx.compose.material.icons.automirrored.filled.List
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.Star
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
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
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import dev.entangle.app.R
import dev.entangle.app.core.AppState
import dev.entangle.app.core.EntangleViewModel
import dev.entangle.app.core.SmartShelfKind
import dev.entangle.app.core.SmartShelves
import dev.entangle.app.data.BookCatalogEntry
import dev.entangle.app.data.CbzMangaArchive
import dev.entangle.app.data.DocumentCoverCache
import dev.entangle.app.data.loadDocumentPreview
import dev.entangle.app.domain.DocumentFormats
import dev.entangle.app.domain.LibraryCategory
import dev.entangle.app.domain.LibraryDocument
import dev.entangle.app.domain.ReadingStatus
import dev.entangle.app.domain.formatBinarySize
import kotlinx.coroutines.delay
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import java.io.File
import java.time.Year
import kotlin.math.roundToInt
import androidx.compose.foundation.lazy.grid.items as gridItems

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
    var tabIndex by rememberSaveable { mutableIntStateOf(0) } // 0 = Books, 1 = Shelves, 2 = Notebook
    var notebookBookFilterId by rememberSaveable { mutableStateOf<String?>(null) }
    var detailTargetKey by rememberSaveable {
        mutableStateOf<String?>(null)
    } // null = Home feed, "continue", "uncategorized", "cat:<id>", "smart:<key>", "series:<name>"
    var detailQuery by rememberSaveable(detailTargetKey) { mutableStateOf("") }
    var detailSearchOpen by rememberSaveable(detailTargetKey) { mutableStateOf(false) }
    var detailSortMode by rememberSaveable(detailTargetKey) { mutableIntStateOf(0) } // 0 = Recent, 1 = Title, 2 = Progress, 3 = Author
    var detailGridView by rememberSaveable {
        mutableStateOf(state.readingSettings.libraryViewMode == "grid")
    }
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
        val currentYear = Year.now().value
        ProfileStatsSheet(
            profile = state.userProfile,
            stats = state.readingStats,
            onSaveProfile = viewModel::saveUserProfile,
            onResetStats = viewModel::resetReadingStats,
            onDismiss = { showProfileSheet = false },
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
                    stringResource(R.string.home_remove_collection_body),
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
        BookDetailsSheet(
            book = holdBook,
            state = state,
            viewModel = viewModel,
            onRead = { doc ->
                holdBookId = null
                onOpen(doc)
            },
            onOpenNotebookForBook = { doc ->
                holdBookId = null
                notebookBookFilterId = doc.id
                tabIndex = 2
            },
            onCreateShelf = {
                holdBookId = null
                createCollectionSheet = true
            },
            onDismiss = { holdBookId = null },
        )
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
                        book.author?.contains(q, ignoreCase = true) == true ||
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
                        stringResource(R.string.home_continue_reading) to sortedBooks.filter { it.lastReadAt != null }
                    activeDetailKey == "uncategorized" ->
                        stringResource(R.string.home_uncategorized) to booksByCategory[null].orEmpty()
                    activeDetailKey.startsWith("smart:") -> {
                        val kind = SmartShelfKind.fromKey(activeDetailKey)
                        (kind?.let { stringResource(it.titleRes) } ?: stringResource(R.string.home_collection_label)) to
                            (kind?.let { SmartShelves.booksForSmartShelf(sortedBooks, it) } ?: emptyList())
                    }
                    activeDetailKey.startsWith("series:") -> {
                        val seriesName = activeDetailKey.removePrefix("series:")
                        seriesName to
                            sortedBooks
                                .filter { it.seriesName?.equals(seriesName, ignoreCase = true) == true }
                                .sortedBy { it.seriesIndex ?: Double.MAX_VALUE }
                    }
                    activeDetailKey.startsWith("cat:") -> {
                        val catId = activeDetailKey.removePrefix("cat:")
                        val category = state.categories.find { it.id == catId }
                        (category?.name ?: "Shelf") to booksByCategory[catId].orEmpty()
                    }
                    else -> "All Books" to sortedBooks
                }
            val visibleDetailBooks =
                remember(rawDetailBooks, detailQuery, detailSortMode, state.catalogMetadata) {
                    val q = detailQuery.trim()
                    rawDetailBooks
                        .filter { book ->
                            val author = book.author ?: state.catalogMetadata[book.id]?.author
                            q.isEmpty() ||
                                book.title.contains(q, ignoreCase = true) ||
                                EntangleFormatting.readableBookTitle(book.title).contains(q, ignoreCase = true) ||
                                author?.contains(q, ignoreCase = true) == true
                        }.let { list ->
                            when (detailSortMode) {
                                1 -> list.sortedBy { EntangleFormatting.readableBookTitle(it.title).lowercase() }
                                2 -> list.sortedByDescending { it.progressFraction ?: 0f }
                                3 ->
                                    list.sortedBy {
                                        (it.author ?: state.catalogMetadata[it.id]?.author ?: "zzz").lowercase()
                                    }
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
                gridView = detailGridView,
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
                onToggleGridView = {
                    haptics.tap()
                    val next = !detailGridView
                    detailGridView = next
                    viewModel.updateReadingSettings(
                        state.readingSettings.copy(libraryViewMode = if (next) "grid" else "list"),
                    )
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

                    val homeTabs =
                        listOf(
                            stringResource(R.string.home_tab_books) to 0,
                            stringResource(R.string.home_tab_shelves) to 1,
                            stringResource(R.string.home_tab_notebook) to 2,
                        )
                    EntangleConnectedToggleGroup(
                        items = homeTabs,
                        selected = { (_, idx) -> tabIndex == idx },
                        label = { (label, _) -> label },
                        itemTag = { (label, _) -> "tab-$label" },
                        onSelect = { (_, idx) ->
                            if (tabIndex != idx) {
                                haptics.tap()
                                fabExpanded = false
                                if (idx != 2) notebookBookFilterId = null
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
                                            state.appUpdate.readyApkPath != null -> "Ready to install"
                                            state.appUpdate.downloading -> "Downloading update…"
                                            pendingUpdate.prerelease -> "Preview update available"
                                            else -> "New version ready"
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

                    if (state.tts.active) {
                        ListeningNowBar(
                            tts = state.tts,
                            onTogglePlay = { viewModel.toggleTtsPlayPause() },
                            onOpenBook = {
                                val doc = state.documents.find { it.id == state.tts.documentId }
                                if (doc != null) onOpen(doc)
                            },
                            onStop = { viewModel.stopTts() },
                        )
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
                                                stringResource(
                                                    if (state.documents.isEmpty()) {
                                                        R.string.home_empty_shelf_title
                                                    } else {
                                                        R.string.home_no_match_title
                                                    },
                                                ),
                                                style = MaterialTheme.typography.titleMedium,
                                            )
                                            Text(
                                                if (query.isNotBlank()) {
                                                    stringResource(R.string.home_no_match_query, query)
                                                } else {
                                                    stringResource(R.string.home_empty_shelf_body)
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
                                            title =
                                                if (populatedCategories.isEmpty()) {
                                                    stringResource(R.string.home_all_books)
                                                } else {
                                                    stringResource(
                                                        R.string.home_uncategorized,
                                                    )
                                                },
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
                    } else if (activeTab == 1) {
                        val uncategorizedBooks = booksByCategory[null].orEmpty()
                        val smartShelves = remember(sortedBooks) { SmartShelves.build(sortedBooks) }
                        val seriesGroups = remember(sortedBooks) { SmartShelves.seriesGroups(sortedBooks) }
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
                            contentPadding =
                                PaddingValues(
                                    start = 16.dp,
                                    end = 16.dp,
                                    top = 4.dp,
                                    bottom = 96.dp + bottomBarClearance,
                                ),
                            verticalArrangement = Arrangement.spacedBy(12.dp),
                        ) {
                            if (smartShelves.isNotEmpty()) {
                                item {
                                    Text(
                                        stringResource(R.string.home_smart_shelves),
                                        style = MaterialTheme.typography.titleMedium.copy(fontFamily = FontFamily.Serif),
                                    )
                                }
                                items(smartShelves, key = { it.kind.key }) { shelf ->
                                    val countLabel =
                                        pluralStringResource(R.plurals.home_book_count, shelf.books.size, shelf.books.size)
                                    CollectionCard(
                                        category = LibraryCategory(shelf.kind.key, stringResource(shelf.kind.titleRes)),
                                        books = shelf.books,
                                        subtitleOverride =
                                            stringResource(
                                                R.string.home_shelf_subtitle,
                                                countLabel,
                                                stringResource(shelf.kind.subtitleRes),
                                            ),
                                        onOpen = {
                                            haptics.tap()
                                            detailTargetKey = shelf.kind.key
                                        },
                                        onRemove = null,
                                    )
                                }
                            }
                            if (seriesGroups.isNotEmpty()) {
                                item {
                                    Text(
                                        stringResource(R.string.home_series),
                                        style = MaterialTheme.typography.titleMedium.copy(fontFamily = FontFamily.Serif),
                                        modifier = Modifier.padding(top = 6.dp),
                                    )
                                }
                                items(seriesGroups, key = { "series:${it.seriesName}" }) { group ->
                                    CollectionCard(
                                        category = LibraryCategory("series:${group.seriesName}", group.seriesName),
                                        books = group.books,
                                        onOpen = {
                                            haptics.tap()
                                            detailTargetKey = "series:${group.seriesName}"
                                        },
                                        onRemove = null,
                                    )
                                }
                            }
                            item {
                                Row(
                                    Modifier.fillMaxWidth().padding(top = if (smartShelves.isNotEmpty()) 6.dp else 0.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.SpaceBetween,
                                ) {
                                    Text(
                                        stringResource(R.string.home_custom_shelves, state.categories.size),
                                        style = MaterialTheme.typography.titleMedium.copy(fontFamily = FontFamily.Serif),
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
                                                            stringResource(R.string.organize_matching)
                                                        } else {
                                                            pluralStringResource(
                                                                R.plurals.home_unsorted_count,
                                                                uncategorizedBooks.size,
                                                                uncategorizedBooks.size,
                                                            )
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
                                        stringResource(R.string.home_shelves_empty_hint),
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
                                            category = LibraryCategory("uncategorized", stringResource(R.string.home_uncategorized)),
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
                    } else {
                        NotebookTabContent(
                            state = state,
                            viewModel = viewModel,
                            bookFilterId = notebookBookFilterId,
                            onClearBookFilter = { notebookBookFilterId = null },
                            onOpenEntry = { doc, pageIndex ->
                                onOpen(doc.copy(pageIndex = pageIndex))
                            },
                            bottomBarClearance = bottomBarClearance,
                        )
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
                DocumentFormats.friendlyLabel(book.mediaType),
                book.progressFraction?.let { "${(it * 100f).roundToInt()}%" }
                    ?: if (book.fileSizeBytes > 0) formatBinarySize(book.fileSizeBytes) else null,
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
    gridView: Boolean,
    bottomBarClearance: androidx.compose.ui.unit.Dp,
    onBack: () -> Unit,
    onToggleSearch: () -> Unit,
    onToggleGridView: () -> Unit,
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
            IconButton(onClick = onToggleGridView, modifier = Modifier.testTag("toggleShelfGrid")) {
                if (gridView) {
                    Icon(
                        Icons.AutoMirrored.Filled.List,
                        contentDescription = "List view",
                    )
                } else {
                    GridSquaresIcon()
                }
            }
            Box {
                IconButton(onClick = { sortMenuOpen = true }) {
                    Icon(Icons.Default.MoreVert, contentDescription = stringResource(R.string.cd_sort_options))
                }
                DropdownMenu(
                    expanded = sortMenuOpen,
                    onDismissRequest = { sortMenuOpen = false },
                ) {
                    listOf("Recently read", "Title A–Z", "Reading progress", "Author A–Z").forEachIndexed { idx, label ->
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
        } else if (gridView) {
            LazyVerticalGrid(
                columns = GridCells.Adaptive(minSize = 112.dp),
                modifier = Modifier.fillMaxSize(),
                contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 6.dp, bottom = 96.dp + bottomBarClearance),
                horizontalArrangement = Arrangement.spacedBy(12.dp),
                verticalArrangement = Arrangement.spacedBy(16.dp),
            ) {
                gridItems(books, key = { it.id }) { book ->
                    PortraitBookCard(
                        book = book,
                        onOpen = { onOpen(book) },
                        onHold = { onHold(book) },
                    )
                }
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
    val formatLabel = DocumentFormats.friendlyLabel(book.mediaType)
    val sizeLabel = if (book.fileSizeBytes > 0) formatBinarySize(book.fileSizeBytes) else null
    val progressFraction = book.progressFraction
    val progressLabel =
        when {
            book.ingestionState == "failed" -> stringResource(R.string.home_book_needs_attention)
            book.statusEnum == ReadingStatus.FINISHED -> stringResource(R.string.reading_status_finished)
            progressFraction != null -> "${(progressFraction * 100f).roundToInt()}%"
            book.lastReadAt != null && book.pageIndex > 0 -> "Page ${book.pageIndex + 1}"
            book.lastReadAt != null -> stringResource(R.string.reading_status_reading)
            book.statusEnum == ReadingStatus.WANT_TO_READ ->
                stringResource(R.string.reading_status_want_to_read)
            else -> stringResource(R.string.home_book_ready)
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
            val author = book.author?.takeIf { it.isNotBlank() } ?: catalogInfo?.author?.takeIf { it.isNotBlank() }
            if (author != null) {
                Text(
                    author,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                Text(
                    listOfNotNull(formatLabel, sizeLabel, progressLabel).joinToString(" · "),
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f, fill = false),
                )
                book.rating?.let { r ->
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(2.dp)) {
                        Icon(
                            Icons.Filled.Star,
                            contentDescription = null,
                            tint = Color(0xFFE0A82E),
                            modifier = Modifier.size(13.dp),
                        )
                        Text(
                            "$r",
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
            }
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
    subtitleOverride: String? = null,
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
                    subtitleOverride
                        ?: if (books.isEmpty()) {
                            stringResource(R.string.home_no_books_yet)
                        } else {
                            val sizePart = if (totalBytes >= 100_000) " · ${formatBinarySize(totalBytes)}" else ""
                            "${books.size} ${if (books.size == 1) "book" else "books"}$sizePart"
                        },
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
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
                        DocumentFormats.friendlyLabel(book.mediaType),
                        style = EntangleMonoTextStyle,
                        color = MaterialTheme.colorScheme.onPrimaryContainer,
                    )
                }
            }
            if (compactBadge) {
                if (book.statusEnum == ReadingStatus.FINISHED) {
                    Surface(
                        shape = CircleShape,
                        color = Color(0xCC1E5631),
                        modifier = Modifier.align(Alignment.TopEnd).padding(6.dp).size(22.dp),
                    ) {
                        Box(contentAlignment = Alignment.Center) {
                            Icon(
                                Icons.Default.Check,
                                contentDescription = "Finished",
                                tint = Color.White,
                                modifier = Modifier.size(14.dp),
                            )
                        }
                    }
                } else {
                    Surface(
                        shape = RoundedCornerShape(8.dp),
                        color = Color(0xCC1B1C1A),
                        modifier = Modifier.align(Alignment.TopEnd).padding(6.dp),
                    ) {
                        Text(
                            if (topRightBadge ==
                                book.mediaType
                                    .substringAfterLast('/')
                                    .uppercase()
                                    .take(4)
                            ) {
                                DocumentFormats.friendlyLabel(book.mediaType)
                            } else {
                                topRightBadge
                            },
                            Modifier.padding(horizontal = 6.dp, vertical = 2.dp),
                            style = EntangleMonoTextStyle,
                            color = Color.White,
                        )
                    }
                }
                if (book.isAvailableRemotely || book.isLegacyCloudSource) {
                    Surface(
                        shape = RoundedCornerShape(8.dp),
                        color = if (book.cachedLocally) Color(0xCC1E5631) else Color(0xCC243B55),
                        modifier = Modifier.align(Alignment.BottomStart).padding(start = 6.dp, end = 6.dp, bottom = 8.dp),
                    ) {
                        Text(
                            if (book.isLegacyCloudSource) {
                                "Cloud"
                            } else if (book.cachedLocally) {
                                "Offline"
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
            book.progressFraction?.let { progress ->
                if (book.statusEnum != ReadingStatus.FINISHED) {
                    LinearProgressIndicator(
                        progress = { progress },
                        modifier =
                            Modifier
                                .fillMaxWidth()
                                .height(3.dp)
                                .align(Alignment.BottomCenter),
                        color = MaterialTheme.colorScheme.primary,
                        trackColor = Color(0x66000000),
                    )
                }
            }
        }
    }
}

@Composable
private fun ListeningNowBar(
    tts: dev.entangle.app.domain.TtsState,
    onTogglePlay: () -> Unit,
    onOpenBook: () -> Unit,
    onStop: () -> Unit,
) {
    Surface(
        onClick = onOpenBook,
        shape = RoundedCornerShape(14.dp),
        color = MaterialTheme.colorScheme.primaryContainer,
        modifier = Modifier.fillMaxWidth().testTag("homeListeningNowBar"),
    ) {
        Row(
            Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            SpeakerWavesIcon(
                tint = MaterialTheme.colorScheme.onPrimaryContainer,
                modifier = Modifier.size(20.dp),
            )
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(1.dp)) {
                Text(
                    EntangleFormatting.readableBookTitle(tts.documentTitle.ifBlank { "Reading aloud" }),
                    style = MaterialTheme.typography.labelLarge,
                    color = MaterialTheme.colorScheme.onPrimaryContainer,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                Text(
                    if (tts.playing) "Listening now" else "Paused",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onPrimaryContainer.copy(alpha = 0.8f),
                )
            }
            IconButton(onClick = onTogglePlay, modifier = Modifier.size(34.dp)) {
                if (tts.playing) {
                    PauseBarsIcon(tint = MaterialTheme.colorScheme.onPrimaryContainer)
                } else {
                    Icon(
                        Icons.Default.PlayArrow,
                        contentDescription = "Resume",
                        tint = MaterialTheme.colorScheme.onPrimaryContainer,
                    )
                }
            }
            IconButton(onClick = onStop, modifier = Modifier.size(32.dp)) {
                Icon(
                    Icons.Default.Close,
                    contentDescription = "Stop",
                    tint = MaterialTheme.colorScheme.onPrimaryContainer,
                    modifier = Modifier.size(18.dp),
                )
            }
        }
    }
}

@Composable
private fun GridSquaresIcon(tint: Color = LocalContentColor.current) {
    Canvas(Modifier.size(20.dp)) {
        val gap = 3.dp.toPx()
        val cell = (size.minDimension - gap) / 2f
        val r =
            androidx.compose.ui.geometry
                .CornerRadius(2.dp.toPx())
        for (row in 0..1) {
            for (col in 0..1) {
                drawRoundRect(
                    color = tint,
                    topLeft = Offset(col * (cell + gap), row * (cell + gap)),
                    size =
                        androidx.compose.ui.geometry
                            .Size(cell, cell),
                    cornerRadius = r,
                )
            }
        }
    }
}

@Composable
private fun PauseBarsIcon(tint: Color = LocalContentColor.current) {
    Canvas(Modifier.size(18.dp)) {
        val barW = size.width * 0.24f
        val h = size.height * 0.72f
        val top = (size.height - h) / 2f
        drawRect(
            tint,
            topLeft = Offset(size.width * 0.2f, top),
            size =
                androidx.compose.ui.geometry
                    .Size(barW, h),
        )
        drawRect(
            tint,
            topLeft = Offset(size.width * 0.56f, top),
            size =
                androidx.compose.ui.geometry
                    .Size(barW, h),
        )
    }
}

@Composable
private fun SpeakerWavesIcon(
    tint: Color = LocalContentColor.current,
    modifier: Modifier = Modifier,
) {
    Canvas(modifier.size(20.dp)) {
        val w = size.width
        val h = size.height
        val path =
            androidx.compose.ui.graphics.Path().apply {
                moveTo(w * 0.14f, h * 0.36f)
                lineTo(w * 0.34f, h * 0.36f)
                lineTo(w * 0.56f, h * 0.18f)
                lineTo(w * 0.56f, h * 0.82f)
                lineTo(w * 0.34f, h * 0.64f)
                lineTo(w * 0.14f, h * 0.64f)
                close()
            }
        drawPath(path, tint)
        drawLine(tint, Offset(w * 0.70f, h * 0.34f), Offset(w * 0.70f, h * 0.66f), strokeWidth = 1.8.dp.toPx(), cap = StrokeCap.Round)
        drawLine(tint, Offset(w * 0.84f, h * 0.24f), Offset(w * 0.84f, h * 0.76f), strokeWidth = 1.8.dp.toPx(), cap = StrokeCap.Round)
    }
}
