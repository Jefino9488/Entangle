package dev.entangle.app.features.reader

import android.graphics.Bitmap
import android.view.WindowManager
import androidx.activity.compose.BackHandler
import androidx.activity.compose.LocalActivity
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowLeft
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Search
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.ModalBottomSheetProperties
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Slider
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.material3.windowsizeclass.WindowWidthSizeClass
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import dev.entangle.app.core.AppState
import dev.entangle.app.data.CbzMangaArchive
import dev.entangle.app.data.DocumentPreview
import dev.entangle.app.data.loadDocumentPreview
import dev.entangle.app.domain.BottomReaderDetent
import dev.entangle.app.domain.ConnectionFeedback
import dev.entangle.app.domain.ConnectionGroup
import dev.entangle.app.domain.KnowledgeConcept
import dev.entangle.app.domain.LibraryDocument
import dev.entangle.app.domain.ReaderAnnotation
import dev.entangle.app.domain.ReaderRelationship
import dev.entangle.app.domain.SourcePassage
import dev.entangle.app.domain.TtsState
import dev.entangle.app.features.references.ReferencePanel
import dev.entangle.app.features.references.ReferenceReadingPane
import dev.entangle.app.ui.rememberEntangleHaptics
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.FlowPreview
import kotlinx.coroutines.flow.debounce
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.filter
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.onEach

@Suppress("UNUSED_PARAMETER")
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ReaderWorkspace(
    state: AppState,
    widthClass: WindowWidthSizeClass,
    onPageChange: (Int) -> Unit,
    onPositionChange: (Int, Int) -> Unit,
    onSelectPassage: (SourcePassage) -> Unit,
    onJumpToPassage: (SourcePassage) -> Unit,
    onFindReferences: (KnowledgeConcept) -> Unit,
    onSearch: (String) -> Unit,
    onSaveAnnotation: (ReaderAnnotation) -> Unit,
    onDeleteAnnotation: (String) -> Unit,
    onReferenceSelect: (String) -> Unit,
    onReferenceBack: () -> Unit,
    onReferenceDismiss: () -> Unit,
    onOpenLibrary: () -> Unit,
    onOpenBook: (LibraryDocument) -> Unit = {},
    onPassageRelations: (SourcePassage) -> Unit = {},
    onOpenSettings: () -> Unit = {},
    onOpenKnowledge: ((KnowledgeConcept) -> Unit)? = null,
    onSaveRelationship: (suspend (ReaderRelationship) -> Unit)? = null,
    exitLabel: String = "Home",
    onPdfWord: (Offset) -> Unit = {},
    onTextWord: (String) -> Unit = {},
    onDismissWord: () -> Unit = {},
    onToggleOtherBooks: () -> Unit = {},
    onStopReview: () -> Unit = {},
    onRetryReview: () -> Unit = {},
    onConnectionFeedback: ((String, ConnectionFeedback?) -> Unit)? = null,
    onSelectReferenceGroup: (ConnectionGroup) -> Unit = {},
    onSaveResearchTrail: () -> Unit = {},
    onReadReference: (SourcePassage) -> Unit = {},
    loadReferenceWindow: suspend (String) -> List<SourcePassage> = { emptyList() },
    onBottomReaderDetent: (BottomReaderDetent) -> Unit = {},
    onBottomReaderIndex: (Int) -> Unit = {},
    onBottomReaderBack: () -> Unit = {},
    onBottomReaderFullscreen: () -> Unit = {},
    onBottomReaderClose: () -> Unit = {},
    onStartTts: (String?) -> Unit = {},
    onToggleTts: () -> Unit = {},
    onNextTts: () -> Unit = {},
    onPrevTts: () -> Unit = {},
    onCycleTtsSpeed: () -> Unit = {},
    onStopTts: () -> Unit = {},
    loadPdfPage: suspend (LibraryDocument, Int, Int) -> DocumentPreview = { doc, pageIndex, width ->
        loadDocumentPreview(doc, pageIndex, targetWidth = width)
    },
    onHydrateBook: (LibraryDocument) -> Unit = {},
) {
    val document = state.selectedDocument
    var dialog by rememberSaveable(document?.id) { mutableStateOf<String?>(null) }
    var controls by rememberSaveable(document?.id) { mutableStateOf(true) }
    val activity = LocalActivity.current
    DisposableEffect(activity, document?.id, state.readingSettings.keepScreenOn) {
        if (document != null &&
            state.readingSettings.keepScreenOn
        ) {
            activity?.window?.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        }
        onDispose { activity?.window?.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON) }
    }
    if (document == null) {
        Column(Modifier.fillMaxSize().padding(24.dp), verticalArrangement = Arrangement.spacedBy(20.dp)) {
            Text("Find your next page", style = MaterialTheme.typography.headlineLarge.copy(fontFamily = FontFamily.Serif))
            BookPicker(state.documents, onOpenBook)
            if (state.documents.isEmpty()) TextButton(onClick = onOpenLibrary) { Text("Add books from Home") }
        }
        return
    }
    var showPageImage by rememberSaveable(document.id) {
        mutableStateOf(
            state.readingSettings.originalPdf && document.mediaType == "application/pdf",
        )
    }
    var mangaMode by rememberSaveable(document.id) { mutableStateOf(MangaReadMode.WEBTOON) }
    var htmlFormatted by rememberSaveable(document.id) { mutableStateOf(true) }
    var menu by remember { mutableStateOf(false) }
    var pageNumber by rememberSaveable(document.id, document.pageIndex) { mutableStateOf((document.pageIndex + 1).toString()) }
    val pdf = document.mediaType == "application/pdf"
    val isComic = document.mediaType in setOf("application/vnd.comicbook+zip", "application/x-cbz")
    val isHtml = document.mediaType in setOf("text/html", "application/xhtml+xml")
    val comicEntries by produceState<List<String>>(emptyList(), document.id, document.localPath, isComic) {
        value = if (isComic) CbzMangaArchive.listEntries(document.localPath) else emptyList()
    }
    val passages =
        if (pdf) {
            state.passages.filter { it.pageNumber == document.pageIndex + 1 }
        } else {
            state.passages.filter {
                it.ordinal ==
                    document.pageIndex
            }
        }
    val currentPassage = passages.find { it.id == state.selectedPassage?.id } ?: passages.firstOrNull()
    val count =
        when {
            pdf ->
                maxOf(
                    state.preview?.pageCount ?: 1,
                    if (state.pdfFallbackDocumentId == document.id) state.pdfFallbackPageCount else 1,
                )
            isComic -> comicEntries.size.coerceAtLeast(1)
            else -> state.passages.size.coerceAtLeast(1)
        }
    val panel = state.referencePanel
    val fold = state.readingSettings.pageFold
    val haptics = rememberEntangleHaptics(state.readingSettings.hapticsEnabled)
    var buttonTurn by remember(document.id, document.pageIndex) { mutableIntStateOf(0) }
    val stepPage: (Int) -> Unit = { direction ->
        haptics.tap()
        if (pdf && showPageImage && fold && state.preview?.bitmap != null) {
            buttonTurn = direction
        } else {
            onPageChange(document.pageIndex + direction)
        }
    }
    var neighbors by remember(document.id, document.cachedLocally) { mutableStateOf<Map<Int, Bitmap>>(emptyMap()) }
    LaunchedEffect(document.id, document.cachedLocally, document.pageIndex, showPageImage, fold, count) {
        val wanted = listOf(document.pageIndex + 1, document.pageIndex - 1).filter { it in 0 until count }
        val canPrefetch = pdf && showPageImage && fold && document.cachedLocally
        neighbors = if (canPrefetch) neighbors.filterKeys { it in wanted || it == document.pageIndex } else emptyMap()
        if (canPrefetch) {
            for (page in wanted) {
                if (page in neighbors) continue
                val adjacent =
                    try {
                        loadPdfPage(document, page, 860).bitmap
                    } catch (cancelled: CancellationException) {
                        throw cancelled
                    } catch (_: Exception) {
                        null
                    }
                if (adjacent != null) neighbors = neighbors + (page to adjacent)
            }
        }
    }
    val bottomDockPadding = if (state.bottomReader != null) 74.dp else 0.dp
    Box(Modifier.fillMaxSize().testTag("readerWorkspace")) {
        Column(Modifier.fillMaxSize().padding(bottom = bottomDockPadding)) {
            if (controls) {
                Row(Modifier.fillMaxWidth().padding(horizontal = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                    IconButton(onClick = onOpenLibrary) { Icon(Icons.AutoMirrored.Filled.ArrowBack, exitLabel) }
                    TextButton(onClick = { dialog = "books" }, modifier = Modifier.weight(1f).testTag("readerBookSearch")) {
                        Text(document.title, style = MaterialTheme.typography.titleSmall, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    }
                    IconButton(
                        onClick = {
                            haptics.tap()
                            if (state.tts.active) onToggleTts() else onStartTts(currentPassage?.id)
                        },
                        enabled = state.passages.isNotEmpty(),
                        modifier = Modifier.testTag("readerTtsButton"),
                    ) { HeadphonesIcon(active = state.tts.active && state.tts.playing) }
                    IconButton(
                        onClick = { dialog = "search" },
                        modifier = Modifier.testTag("readerSearch"),
                    ) { Icon(Icons.Default.Search, "Search this book") }
                    Box {
                        IconButton(
                            onClick = { menu = true },
                            modifier = Modifier.testTag("readerMenu"),
                        ) { Icon(Icons.Default.MoreVert, "Reading options") }
                        DropdownMenu(menu, { menu = false }) {
                            DropdownMenuItem(text = { Text("Contents") }, onClick = {
                                menu = false
                                dialog = "contents"
                            }, modifier = Modifier.testTag("readerContents"))
                            DropdownMenuItem(text = { Text("Notes & bookmarks (${state.annotations.size})") }, onClick = {
                                menu = false
                                dialog =
                                    "annotations"
                            }, modifier = Modifier.testTag("readerAnnotations"))
                            DropdownMenuItem(text = { Text("Bookmark page") }, onClick = {
                                menu = false
                                onSaveAnnotation(newAnnotation(document.id, currentPassage, document.pageIndex, "bookmark"))
                            }, modifier = Modifier.testTag("bookmarkPage"))
                            if (currentPassage != null && onOpenKnowledge != null) {
                                DropdownMenuItem(
                                    text = { Text("Passage connections") },
                                    onClick = {
                                        menu = false
                                        onPassageRelations(currentPassage)
                                    },
                                    modifier = Modifier.testTag("currentPassageConnections"),
                                )
                            }
                            if (pdf) {
                                DropdownMenuItem(text = { Text(if (showPageImage) "Read as text" else "Original PDF page") }, onClick = {
                                    menu =
                                        false
                                    ; showPageImage = !showPageImage
                                }, modifier = Modifier.testTag("toggleReaderView"))
                            }
                            if (isComic) {
                                DropdownMenuItem(
                                    text = { Text("Mode: Vertical (Webtoon)") },
                                    onClick = {
                                        menu = false
                                        mangaMode = MangaReadMode.WEBTOON
                                    },
                                )
                                DropdownMenuItem(
                                    text = { Text("Mode: Manga (Right to Left)") },
                                    onClick = {
                                        menu = false
                                        mangaMode = MangaReadMode.MANGA_RTL
                                    },
                                )
                                DropdownMenuItem(
                                    text = { Text("Mode: Comic (Left to Right)") },
                                    onClick = {
                                        menu = false
                                        mangaMode = MangaReadMode.COMIC_LTR
                                    },
                                )
                            }
                            if (isHtml && state.passages.isNotEmpty()) {
                                DropdownMenuItem(
                                    text = { Text(if (htmlFormatted) "Read indexed passages" else "Formatted HTML") },
                                    onClick = {
                                        menu = false
                                        htmlFormatted = !htmlFormatted
                                    },
                                )
                            }
                            DropdownMenuItem(text = { Text("Reading settings") }, onClick = {
                                menu = false
                                onOpenSettings()
                            })
                            DropdownMenuItem(text = { Text("Hide controls") }, onClick = {
                                menu = false
                                controls = false
                            })
                        }
                    }
                }
            }
            Box(Modifier.weight(1f).fillMaxWidth()) {
                if (isComic) {
                    MangaReader(
                        localPath = document.localPath,
                        entries = comicEntries,
                        pageIndex = document.pageIndex,
                        mode = mangaMode,
                        hapticsEnabled = state.readingSettings.hapticsEnabled,
                        onPageChange = onPageChange,
                        onToggleControls = { controls = !controls },
                        modifier = Modifier.fillMaxSize(),
                    )
                } else if (isHtml && (htmlFormatted || state.passages.isEmpty())) {
                    HtmlBookReader(
                        localPath = document.localPath,
                        scrollOffset = document.scrollOffset,
                        settings = state.readingSettings,
                        onScrollChanged = { scroll -> onPositionChange(document.pageIndex, scroll) },
                        modifier = Modifier.fillMaxSize(),
                    )
                } else if (pdf && showPageImage) {
                    val bitmap =
                        state.preview?.bitmap?.takeIf {
                            document.cachedLocally || state.preview?.pageIndex == document.pageIndex
                        }
                    val pageReady = !state.previewLoading && state.preview?.pageIndex == document.pageIndex
                    if (bitmap != null) {
                        key(document.id) {
                            PaperPage(
                                bitmap,
                                state.preview?.pageIndex ?: document.pageIndex,
                                state.pdfPassageBounds,
                                state.readingSettings.showConnections,
                                fold,
                                { id -> passages.find { it.id == id }?.let(onPassageRelations) },
                                { controls = !controls },
                                Modifier.fillMaxSize(),
                                pageCount = count,
                                neighbors = neighbors,
                                linkedPassages = state.passageLinks.mapTo(mutableSetOf()) { it.passageId },
                                ready = pageReady,
                                onWord = onPdfWord,
                                buttonTurn = buttonTurn,
                                onTurnPage = { direction -> if (!state.previewLoading) onPageChange(document.pageIndex + direction) },
                            )
                        }
                    } else if (passages.isNotEmpty()) {
                        Column(Modifier.fillMaxSize()) {
                            if (!state.previewLoading && !document.cachedLocally && document.isAvailableRemotely) {
                                Surface(
                                    color = MaterialTheme.colorScheme.secondaryContainer,
                                    modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 6.dp),
                                    shape = RoundedCornerShape(10.dp),
                                ) {
                                    Row(
                                        Modifier.padding(horizontal = 12.dp, vertical = 6.dp),
                                        verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                                    ) {
                                        Text(
                                            "Cloud PDF · Offline text view (double-tap text for connections)",
                                            style = MaterialTheme.typography.labelSmall,
                                            modifier = Modifier.weight(1f),
                                        )
                                        TextButton(onClick = { onHydrateBook(document) }) { Text("Download") }
                                    }
                                }
                            }
                            key(document.id, document.pageIndex) {
                                ReaderContent(
                                    state,
                                    passages,
                                    false,
                                    panel != null || state.wordLookup != null,
                                    onPositionChange,
                                    onSelectPassage,
                                    onPassageRelations,
                                    onSaveAnnotation,
                                    Modifier.weight(1f).fillMaxWidth(),
                                    onTextWord,
                                    onStartTts,
                                )
                            }
                        }
                    } else if (!state.previewLoading && !document.cachedLocally && document.isAvailableRemotely) {
                        Surface(
                            shape = RoundedCornerShape(14.dp),
                            color = MaterialTheme.colorScheme.secondaryContainer,
                            modifier = Modifier.align(Alignment.Center).padding(24.dp),
                        ) {
                            Column(
                                Modifier.padding(18.dp),
                                verticalArrangement = Arrangement.spacedBy(10.dp),
                                horizontalAlignment = Alignment.CenterHorizontally,
                            ) {
                                Text(
                                    "Page ${document.pageIndex + 1} is stored in Cloud.",
                                    style = MaterialTheme.typography.titleSmall,
                                )
                                Text(
                                    "Connect to stream original PDF pages, or download the book for full offline visual reading.",
                                    style = MaterialTheme.typography.bodySmall,
                                )
                                TextButton(onClick = { onHydrateBook(document) }) { Text("Download offline") }
                            }
                        }
                    }
                    if (state.previewLoading) {
                        Surface(
                            shape = RoundedCornerShape(20.dp),
                            color = MaterialTheme.colorScheme.surfaceContainerHigh.copy(alpha = 0.94f),
                            shadowElevation = 4.dp,
                            modifier =
                                Modifier
                                    .align(
                                        if (passages.isNotEmpty()) Alignment.TopCenter else Alignment.Center,
                                    ).padding(top = 12.dp),
                        ) {
                            Row(
                                Modifier.padding(horizontal = 14.dp, vertical = 8.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(10.dp),
                            ) {
                                CircularProgressIndicator(Modifier.size(18.dp), strokeWidth = 2.dp)
                                Text(
                                    if (!document.cachedLocally && document.isAvailableRemotely) {
                                        "Streaming page ${document.pageIndex + 1} from ${document.sourceProvider.replace('_', ' ')}…"
                                    } else {
                                        "Rendering page ${document.pageIndex + 1}…"
                                    },
                                    style = MaterialTheme.typography.labelMedium,
                                )
                            }
                        }
                    }
                } else {
                    key(document.id, document.pageIndex) {
                        ReaderContent(
                            state,
                            passages,
                            false,
                            panel != null || state.wordLookup != null,
                            onPositionChange,
                            onSelectPassage,
                            onPassageRelations,
                            onSaveAnnotation,
                            Modifier.fillMaxSize(),
                            onTextWord,
                            onStartTts,
                        )
                    }
                }
            }
            if (state.tts.active && state.tts.documentId == document.id) {
                TtsMiniPanel(
                    tts = state.tts,
                    onTogglePlayPause = {
                        haptics.tap()
                        onToggleTts()
                    },
                    onPrev = {
                        haptics.tap()
                        onPrevTts()
                    },
                    onNext = {
                        haptics.tap()
                        onNextTts()
                    },
                    onCycleSpeed = {
                        haptics.tap()
                        onCycleTtsSpeed()
                    },
                    onClose = {
                        haptics.tap()
                        onStopTts()
                    },
                )
            }
            if (controls) {
                Row(Modifier.fillMaxWidth().padding(horizontal = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                    IconButton(onClick = {
                        stepPage(-1)
                    }, enabled = document.pageIndex > 0 && !state.previewLoading, modifier = Modifier.testTag("previousPage")) {
                        Icon(Icons.AutoMirrored.Filled.KeyboardArrowLeft, "Previous page")
                    }
                    TextButton(
                        onClick = { dialog = "page" },
                        modifier = Modifier.testTag("readerPagePicker"),
                    ) { Text("${document.pageIndex + 1} / $count", style = MaterialTheme.typography.labelMedium) }
                    var target by remember(document.id, document.pageIndex) { mutableFloatStateOf(document.pageIndex.toFloat()) }
                    Slider(
                        target,
                        { target = it },
                        onValueChangeFinished = { onPageChange(target.toInt()) },
                        valueRange =
                            0f..(count - 1).coerceAtLeast(1).toFloat(),
                        enabled = count > 1 && !state.previewLoading,
                        modifier = Modifier.weight(1f),
                    )
                    IconButton(onClick = {
                        stepPage(1)
                    }, enabled = document.pageIndex + 1 < count && !state.previewLoading, modifier = Modifier.testTag("nextPage")) {
                        Icon(Icons.AutoMirrored.Filled.KeyboardArrowRight, "Next page")
                    }
                }
            } else {
                // A narrow tap target remains available even with a selectable text page.
                TextButton(onClick = {
                    controls = true
                }, modifier = Modifier.align(Alignment.CenterHorizontally).testTag("showReaderControls")) {
                    Text("${document.pageIndex + 1} / $count", style = MaterialTheme.typography.labelSmall)
                }
            }
        }
        state.bottomReader?.let { bottomState ->
            BackHandler(enabled = bottomState.detent != BottomReaderDetent.PEEK && panel == null) {
                when {
                    bottomState.detent == BottomReaderDetent.EXPANDED -> onBottomReaderDetent(BottomReaderDetent.HALF)
                    bottomState.returnPanel != null -> onBottomReaderBack()
                    else -> onBottomReaderDetent(BottomReaderDetent.PEEK)
                }
            }
            BottomBookReaderDock(
                state = bottomState,
                settings = state.readingSettings,
                onDetentChange = onBottomReaderDetent,
                onCurrentIndexChange = onBottomReaderIndex,
                onBack = onBottomReaderBack,
                onConnections = onPassageRelations,
                onFullscreen = onBottomReaderFullscreen,
                onClose = onBottomReaderClose,
                loadPdfPage = loadPdfPage,
            )
        }
    }
    if (panel != null) {
        val maxSheetHeight = (LocalConfiguration.current.screenHeightDp * 0.88f).dp
        val sheetScreens = rememberSaveableStateHolder()
        ModalBottomSheet(
            onDismissRequest = onReferenceDismiss,
            properties = ModalBottomSheetProperties(shouldDismissOnBackPress = false),
            sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
            modifier = Modifier.testTag("referenceSheet"),
            dragHandle = {
                Box(
                    Modifier
                        .padding(top = 8.dp, bottom = 3.dp)
                        .size(width = 32.dp, height = 4.dp)
                        .background(MaterialTheme.colorScheme.outlineVariant, CircleShape),
                )
            },
        ) {
            BackHandler { if (panel.canGoBack) onReferenceBack() else onReferenceDismiss() }
            val reading = panel.reading
            val pane = Modifier.fillMaxWidth().heightIn(max = maxSheetHeight)
            if (reading != null) {
                ReferenceReadingPane(
                    reading,
                    state.documents.find { it.id == reading.documentId },
                    state.readingSettings,
                    loadReferenceWindow,
                    onReadReference,
                    onPassageRelations,
                    onReferenceBack,
                    onReferenceDismiss,
                    onFullscreen = { passage ->
                        onReferenceDismiss()
                        onJumpToPassage(passage)
                    },
                    modifier = pane,
                    loadPdfPage = loadPdfPage,
                )
            } else {
                val resultKey = listOf(panel.sourcePassage?.id ?: panel.concept, panel.selectedReferenceId).joinToString("/")
                sheetScreens.SaveableStateProvider(resultKey) {
                    ReferencePanel(
                        panel,
                        onReferenceSelect,
                        onReferenceBack,
                        onReferenceDismiss,
                        pane,
                        onOpenSource = onReadReference,
                        onRelatedRelations = onPassageRelations,
                        concepts =
                            if (state.selectedPassage?.id == panel.sourcePassage?.id) state.selectedConcepts else panel.sourceConcepts,
                        onOpenConcept =
                            onOpenKnowledge?.let { open ->
                                { concept ->
                                    onReferenceDismiss()
                                    open(concept)
                                }
                            },
                        onSaveRelationship = onSaveRelationship,
                        onToggleOtherBooks = onToggleOtherBooks,
                        onStopReview = onStopReview,
                        onRetryReview = onRetryReview,
                        onFeedback = onConnectionFeedback,
                        onSelectGroup = onSelectReferenceGroup,
                        onSaveTrail = onSaveResearchTrail,
                    )
                }
            }
        }
    }
    state.wordLookup?.let { lookup ->
        WordLookupSheet(lookup, onDismissWord) { source ->
            onDismissWord()
            onReadReference(source)
        }
    }
    when (dialog) {
        "books" ->
            ModalBottomSheet(
                onDismissRequest = { dialog = null },
                sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
            ) {
                Column(
                    Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 8.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                        Text("Switch book", Modifier.weight(1f), style = MaterialTheme.typography.titleLarge)
                        TextButton(onClick = { dialog = null }) { Text("Close") }
                    }
                    BookPicker(state.documents) {
                        dialog = null
                        onOpenBook(it)
                    }
                }
            }
        "search" ->
            ReaderSearchDialog(state.readerSearchResults, state.readerSearchLoading, onSearch, {
                onJumpToPassage(it)
                dialog = null
            }, {
                dialog =
                    null
            })
        "contents" ->
            ReaderContentsDialog(state.sections, onSection = { section ->
                val passage = state.passages.find { it.ordinal == section.ordinal }
                if (passage != null) onJumpToPassage(passage) else onPageChange(section.pageNumber?.minus(1) ?: section.ordinal)
                dialog = null
            }, onDismiss = { dialog = null })
        "annotations" ->
            ReaderAnnotationsDialog(state.annotations, { annotation ->
                val passage = state.passages.find { it.id == annotation.passageId }
                if (passage != null) onJumpToPassage(passage) else onPageChange(annotation.pageIndex)
                dialog = null
            }, onDeleteAnnotation, { dialog = null })
        "page" ->
            ModalBottomSheet(
                onDismissRequest = { dialog = null },
                sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
            ) {
                Column(
                    Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 12.dp),
                    verticalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    Text("Go to ${if (pdf) "page" else "passage"}", style = MaterialTheme.typography.titleLarge)
                    OutlinedTextField(
                        pageNumber,
                        { pageNumber = it.filter(Char::isDigit) },
                        label = { Text("1–$count") },
                        singleLine = true,
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                        modifier = Modifier.fillMaxWidth().testTag("goToPage"),
                    )
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
                        TextButton(onClick = { dialog = null }) { Text("Cancel") }
                        Button(
                            onClick = {
                                pageNumber.toIntOrNull()?.let { onPageChange(it - 1) }
                                dialog = null
                            },
                            enabled = (pageNumber.toIntOrNull() ?: 0) in 1..count,
                        ) { Text("Go") }
                    }
                }
            }
    }
}

@Composable
private fun BookPicker(
    books: List<LibraryDocument>,
    onOpen: (LibraryDocument) -> Unit,
) {
    var query by rememberSaveable { mutableStateOf("") }
    val results = books.filter { it.title.contains(query.trim(), ignoreCase = true) }
    Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
        OutlinedTextField(query, {
            query = it
        }, placeholder = {
            Text(
                "Search any book by name",
            )
        }, singleLine = true, modifier = Modifier.fillMaxWidth().testTag("bookSearchQuery"))
        LazyColumn(Modifier.heightIn(max = 420.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            if (results.isEmpty()) item { Text(if (books.isEmpty()) "Your books will appear here." else "No book names match.") }
            items(results, key = { it.id }) { book ->
                TextButton(onClick = { onOpen(book) }, modifier = Modifier.fillMaxWidth().testTag("switchBook-${book.id}")) {
                    Column(Modifier.fillMaxWidth()) {
                        Text(book.title, style = MaterialTheme.typography.titleSmall)
                        Text(
                            if (book.lastReadAt !=
                                null
                            ) {
                                "Continue at ${if (book.mediaType == "application/pdf") "page" else "passage"} ${book.pageIndex + 1}"
                            } else {
                                "Start reading"
                            },
                            style = MaterialTheme.typography.labelSmall,
                        )
                    }
                }
            }
        }
    }
}

@OptIn(FlowPreview::class, ExperimentalLayoutApi::class)
@Composable
private fun ReaderContent(
    state: AppState,
    passages: List<SourcePassage>,
    showPageImage: Boolean,
    paneOpen: Boolean,
    onPositionChange: (Int, Int) -> Unit,
    onSelectPassage: (SourcePassage) -> Unit,
    onPassageRelations: (SourcePassage) -> Unit,
    onSaveAnnotation: (ReaderAnnotation) -> Unit,
    modifier: Modifier,
    onTextWord: (String) -> Unit,
    onSpeakPassage: ((String) -> Unit)? = null,
) {
    val document = state.selectedDocument ?: return
    val scroll = rememberScrollState(document.scrollOffset)
    val positionCallback by rememberUpdatedState(onPositionChange)
    val contentReady =
        if (showPageImage && document.mediaType == "application/pdf") {
            state.preview?.bitmap != null
        } else {
            passages.isNotEmpty() || state.preview?.text != null
        }
    var anchor by rememberSaveable(document.id, document.pageIndex) { mutableIntStateOf(document.scrollOffset) }
    var paneWasOpen by remember { mutableStateOf(false) }
    var restoring by remember { mutableStateOf(true) }
    // Capture before this composition's narrower pane can clamp the ScrollState during measurement.
    val enteringPaneOffset = remember(paneOpen) { scroll.value }
    val latestPaneOpen by rememberUpdatedState(paneOpen)
    val latestContentReady by rememberUpdatedState(contentReady)
    LaunchedEffect(paneOpen, contentReady) {
        if (paneOpen) {
            if (!paneWasOpen) {
                anchor = enteringPaneOffset
                paneWasOpen = true
                if (contentReady) positionCallback(document.pageIndex, anchor)
            }
            restoring = false
        } else if (contentReady) {
            restoring = true
            // Wait for the full-width page (or newly loaded bitmap) to receive its final scroll bounds.
            withFrameNanos { }
            withFrameNanos { }
            scroll.scrollTo(anchor)
            anchor = scroll.value
            paneWasOpen = false
            restoring = false
        }
    }
    LaunchedEffect(document.id, document.pageIndex, scroll, paneOpen, contentReady) {
        if (contentReady) {
            snapshotFlow { Triple(scroll.value, scroll.isScrollInProgress, restoring) }
                .filter { !it.third && (!paneOpen || it.second) }
                .map { it.first }
                .distinctUntilChanged()
                .onEach { anchor = it }
                .debounce(250)
                .collect { positionCallback(document.pageIndex, it) }
        }
    }
    DisposableEffect(document.id, document.pageIndex, scroll) {
        onDispose {
            if (latestContentReady) {
                positionCallback(document.pageIndex, if (latestPaneOpen || restoring) anchor else scroll.value)
            }
        }
    }
    Column(
        modifier.verticalScroll(scroll).padding(20.dp).testTag("primaryReaderScroll"),
        verticalArrangement = Arrangement.spacedBy(20.dp),
    ) {
        if (showPageImage && document.mediaType == "application/pdf") {
            if (state.previewLoading) CircularProgressIndicator()
            state.preview?.bitmap?.let {
                Image(
                    it.asImageBitmap(),
                    contentDescription = "Document page ${document.pageIndex + 1}",
                    modifier = Modifier.fillMaxWidth(),
                )
            }
            state.preview?.message?.let { Text(it) }
            if (passages.isNotEmpty()) Text("Select Text above to annotate or explore the concepts on this page.")
        } else if (passages.isNotEmpty()) {
            passages.forEach { passage ->
                PassageContent(
                    passage,
                    document.pageIndex,
                    state.annotations.filter { it.passageId == passage.id },
                    state.selectedPassage?.id == passage.id,
                    onSelectPassage,
                    onSaveAnnotation,
                    connected = state.passageLinks.any { it.passageId == passage.id },
                    onRelations = onPassageRelations,
                    onWord = onTextWord,
                    settings = state.readingSettings,
                    isTtsActive = state.tts.active && state.tts.documentId == document.id && state.tts.passageId == passage.id,
                    onSpeakPassage = onSpeakPassage,
                )
            }
        } else {
            if (state.previewLoading) CircularProgressIndicator()
            state.preview?.text?.let { Text(it, style = MaterialTheme.typography.bodyLarge) }
            when (document.ingestionState) {
                "failed", "error" -> Text(document.error ?: "Text extraction failed. Retry processing from the library.")
                "complete", "completed", "ready" -> Text("No text was extracted at this location. Image-only pages require OCR.")
                "paused" -> Text("Processing is paused. Resume from the library to extract text and discover concepts.")
                else -> {
                    CircularProgressIndicator()
                    Text("Extracting local text… ${document.indexedPassages} passages indexed.")
                }
            }
        }
    }
}

@Composable
private fun TtsMiniPanel(
    tts: TtsState,
    onTogglePlayPause: () -> Unit,
    onPrev: () -> Unit,
    onNext: () -> Unit,
    onCycleSpeed: () -> Unit,
    onClose: () -> Unit,
) {
    Surface(
        shape = RoundedCornerShape(16.dp),
        tonalElevation = 4.dp,
        shadowElevation = 4.dp,
        color = MaterialTheme.colorScheme.surfaceContainer,
        modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 4.dp).testTag("ttsMiniPanel"),
    ) {
        Row(
            Modifier.fillMaxWidth().padding(horizontal = 8.dp, vertical = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            IconButton(onClick = onPrev, enabled = tts.passageOrdinal > 0) {
                Icon(Icons.AutoMirrored.Filled.KeyboardArrowLeft, "Previous spoken passage")
            }
            IconButton(onClick = onTogglePlayPause, modifier = Modifier.testTag("ttsPlayPause")) {
                if (tts.playing) {
                    PauseIcon()
                } else {
                    Icon(Icons.Default.PlayArrow, "Play")
                }
            }
            IconButton(onClick = onNext, enabled = tts.passageOrdinal + 1 < tts.totalPassages) {
                Icon(Icons.AutoMirrored.Filled.KeyboardArrowRight, "Next spoken passage")
            }
            Column(Modifier.weight(1f)) {
                Text(
                    if (tts.playing) "Reading aloud" else "Paused",
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.primary,
                )
                Text(
                    tts.error ?: "Passage ${tts.passageOrdinal + 1} of ${tts.totalPassages.coerceAtLeast(1)}",
                    style = MaterialTheme.typography.labelSmall,
                    color = if (tts.error != null) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                )
            }
            Surface(
                shape = RoundedCornerShape(10.dp),
                color = MaterialTheme.colorScheme.primaryContainer,
                modifier = Modifier.clip(RoundedCornerShape(10.dp)).clickable(onClick = onCycleSpeed),
            ) {
                Text(
                    "${"%.2g".format(tts.speed)}x",
                    Modifier.padding(horizontal = 8.dp, vertical = 4.dp),
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.onPrimaryContainer,
                )
            }
            IconButton(onClick = onClose, modifier = Modifier.testTag("ttsClose")) {
                Icon(Icons.Default.Close, "Stop speech")
            }
        }
    }
}

@Composable
private fun PauseIcon() {
    val tint = MaterialTheme.colorScheme.onSurface
    Canvas(Modifier.size(20.dp)) {
        val barWidth = size.width * 0.22f
        val barHeight = size.height * 0.65f
        val top = (size.height - barHeight) / 2f
        drawRect(
            tint,
            topLeft = Offset(size.width * 0.22f, top),
            size =
                androidx.compose.ui.geometry
                    .Size(barWidth, barHeight),
        )
        drawRect(
            tint,
            topLeft = Offset(size.width * 0.56f, top),
            size =
                androidx.compose.ui.geometry
                    .Size(barWidth, barHeight),
        )
    }
}

@Composable
private fun HeadphonesIcon(active: Boolean) {
    val tint = if (active) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurface
    Canvas(Modifier.size(20.dp)) {
        val w = size.width
        val h = size.height
        drawArc(
            color = tint,
            startAngle = 180f,
            sweepAngle = 180f,
            useCenter = false,
            topLeft = Offset(w * 0.15f, h * 0.16f),
            size =
                androidx.compose.ui.geometry
                    .Size(w * 0.70f, h * 0.68f),
            style = Stroke(width = 1.8.dp.toPx(), cap = StrokeCap.Round),
        )
        drawRoundRect(
            color = tint,
            topLeft = Offset(w * 0.10f, h * 0.48f),
            size =
                androidx.compose.ui.geometry
                    .Size(w * 0.18f, h * 0.34f),
            cornerRadius =
                androidx.compose.ui.geometry
                    .CornerRadius(3.dp.toPx(), 3.dp.toPx()),
        )
        drawRoundRect(
            color = tint,
            topLeft = Offset(w * 0.72f, h * 0.48f),
            size =
                androidx.compose.ui.geometry
                    .Size(w * 0.18f, h * 0.34f),
            cornerRadius =
                androidx.compose.ui.geometry
                    .CornerRadius(3.dp.toPx(), 3.dp.toPx()),
        )
    }
}
