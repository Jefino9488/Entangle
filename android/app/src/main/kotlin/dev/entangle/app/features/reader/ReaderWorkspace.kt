package dev.entangle.app.features.reader

import android.content.ClipData
import android.content.ClipboardManager
import android.view.WindowManager
import androidx.activity.compose.BackHandler
import androidx.activity.compose.LocalActivity
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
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
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowLeft
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LoadingIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.ModalBottomSheetProperties
import androidx.compose.material3.OutlinedTextField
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
import androidx.compose.runtime.mutableLongStateOf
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
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import dev.entangle.app.core.AppState
import dev.entangle.app.data.CbzMangaArchive
import dev.entangle.app.data.DocumentPreview
import dev.entangle.app.data.EpubChapter
import dev.entangle.app.data.EpubHtml
import dev.entangle.app.data.EpubRendition
import dev.entangle.app.data.NovelStreamStore
import dev.entangle.app.data.loadDocumentPreview
import dev.entangle.app.domain.BottomReaderDetent
import dev.entangle.app.domain.ConnectionFeedback
import dev.entangle.app.domain.ConnectionGroup
import dev.entangle.app.domain.ContextualReference
import dev.entangle.app.domain.DocumentSection
import dev.entangle.app.domain.KnowledgeConcept
import dev.entangle.app.domain.LibraryDocument
import dev.entangle.app.domain.ReaderAnnotation
import dev.entangle.app.domain.ReaderRelationship
import dev.entangle.app.domain.ReadingSettings
import dev.entangle.app.domain.ReferencePanelState
import dev.entangle.app.domain.SourcePassage
import dev.entangle.app.domain.TtsState
import dev.entangle.app.features.references.ReferencePanel
import dev.entangle.app.features.references.ReferenceReadingPane
import dev.entangle.app.ui.EntangleFormatting
import dev.entangle.app.ui.rememberEntangleHaptics
import kotlinx.coroutines.FlowPreview
import kotlinx.coroutines.flow.debounce
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.filter
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.onEach
import kotlin.math.roundToInt

@OptIn(ExperimentalMaterial3Api::class, ExperimentalMaterial3ExpressiveApi::class)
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
    onBottomReaderPdfPage: (Int) -> Unit = {},
    onRetryOriginalPdf: () -> Unit = {},
    onBottomReaderBack: () -> Unit = {},
    onBottomReaderClose: () -> Unit = {},
    onStartTts: (String?) -> Unit = {},
    onSpeakText: (String) -> Unit = {},
    onToggleTts: () -> Unit = {},
    onNextTts: () -> Unit = {},
    onPrevTts: () -> Unit = {},
    onCycleTtsSpeed: () -> Unit = {},
    onStopTts: () -> Unit = {},
    loadPdfPage: suspend (LibraryDocument, Int, Int) -> DocumentPreview = { doc, pageIndex, width ->
        loadDocumentPreview(doc, pageIndex, targetWidth = width)
    },
    onHydrateBook: (LibraryDocument) -> Unit = {},
    onConnectionFeedbackReason: ((String, ConnectionFeedback, String) -> Unit)? = null,
    onDismissConnectionResult: ((String) -> Unit)? = null,
    onStatementOpened: ((ContextualReference, Int, Int) -> Unit)? = null,
    onConnectionResultsRendered: ((ReferencePanelState, List<ContextualReference>) -> Unit)? = null,
    onConnectionResultImpressed: ((ContextualReference, Int, Float, Long) -> Unit)? = null,
    onSelectDictionarySense: (Int) -> Unit = {},
    onDictionarySenseFeedback: (Int, String) -> Unit = { _, _ -> },
    onReaderSwitched: (String, String, LibraryDocument) -> Unit = { _, _, _ -> },
    onUpdateReadingSettings: (ReadingSettings) -> Unit = {},
) {
    val document = state.selectedDocument
    var dialog by rememberSaveable(document?.id) { mutableStateOf<String?>(null) }
    var controls by rememberSaveable(document?.id) { mutableStateOf(false) }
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
    var showLocalPdfImage by rememberSaveable(document.id) {
        mutableStateOf(
            state.readingSettings.originalPdf && document.mediaType == "application/pdf",
        )
    }
    val showPageImage = showLocalPdfImage || document.mediaType == "application/pdf" && document.isAvailableRemotely
    var mangaMode by rememberSaveable(document.id) { mutableStateOf(MangaReadMode.WEBTOON) }
    var htmlFormatted by rememberSaveable(document.id) { mutableStateOf(true) }
    val epubPaged = state.readingSettings.epubScrollMode != "vertical"
    var menu by remember { mutableStateOf(false) }
    val pdf = document.mediaType == "application/pdf"
    val isComic = document.mediaType in setOf("application/vnd.comicbook+zip", "application/x-cbz")
    val isHtml = document.mediaType in setOf("text/html", "application/xhtml+xml")
    val isEpub = document.mediaType in setOf("application/epub+zip", "application/x-epub")
    val readerContext = LocalContext.current
    var epubPreparing by remember(document.id, document.localPath, isEpub) { mutableStateOf(isEpub) }
    var epubRendition by remember(document.id, document.localPath, isEpub) { mutableStateOf<EpubRendition?>(null) }
    LaunchedEffect(document.id, document.localPath, isEpub) {
        if (isEpub) {
            epubPreparing = true
            epubRendition =
                EpubHtml.generateRenditionIfNeeded(
                    epubFile = java.io.File(document.localPath),
                    cacheDir = readerContext.cacheDir,
                    cacheKey = "${document.id}-${document.fileSizeBytes}",
                )
            epubPreparing = false
        } else {
            epubPreparing = false
            epubRendition = null
        }
    }
    val epubFormattedPath = epubRendition?.htmlPath
    val epubChapters: List<EpubChapter> = epubRendition?.chapters.orEmpty()
    val epubPageStore = remember { NovelStreamStore(readerContext.applicationContext) }
    val epubPageKey = "epub:${document.id}"
    val epubInitialPage =
        remember(document.id) { epubPageStore.load(epubPageKey)?.chapterIndex ?: 0 }
    var epubCurrentPage by rememberSaveable(document.id) { mutableIntStateOf(epubInitialPage) }
    var epubTotalPages by remember(document.id) { mutableIntStateOf(0) }
    var epubNavSeq by remember(document.id) { mutableLongStateOf(0L) }
    var epubNavCommand by remember(document.id) { mutableStateOf<EpubNavigationCommand?>(null) }
    var epubChapterPages by remember(document.id) { mutableStateOf<Map<String, Int>>(emptyMap()) }
    var epubVerticalFraction by rememberSaveable(document.id) { mutableFloatStateOf(0f) }
    var epubVerticalAnchor by remember(document.id) { mutableStateOf<String?>(null) }
    var epubPrevPreview by remember(document.id) { mutableStateOf("") }
    var epubNextPreview by remember(document.id) { mutableStateOf("") }
    var epubSelection by remember(document.id) { mutableStateOf<EpubSelectionInfo?>(null) }
    var clearSelSeq by remember(document.id) { mutableLongStateOf(0L) }
    var epubSearchReq by remember(document.id) { mutableStateOf<EpubSearchRequest?>(null) }
    var epubSearchHits by remember(document.id) { mutableStateOf<List<EpubSearchHit>>(emptyList()) }
    var pendingNoteQuote by remember(document.id) { mutableStateOf<String?>(null) }
    var editingAnnotation by remember(document.id) { mutableStateOf<ReaderAnnotation?>(null) }
    var navInitialTab by remember(document.id) { mutableIntStateOf(0) }
    val epubFormattedActive = isEpub && epubFormattedPath != null && (htmlFormatted || state.passages.isEmpty())
    val epubPagedActive = epubFormattedActive && epubPaged
    val epubVerticalActive = epubFormattedActive && !epubPaged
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
            epubPagedActive -> epubTotalPages.coerceAtLeast(1)
            epubVerticalActive -> epubTotalPages.takeIf { it > 1 } ?: 100
            pdf ->
                maxOf(
                    state.preview?.pageCount ?: 1,
                    if (state.pdfFallbackDocumentId == document.id) state.pdfFallbackPageCount else 1,
                )
            isComic -> comicEntries.size.coerceAtLeast(1)
            else -> state.passages.size.coerceAtLeast(1)
        }
    val activePageIndex =
        when {
            epubPagedActive -> epubCurrentPage.coerceIn(0, (count - 1).coerceAtLeast(0))
            epubVerticalActive -> (epubVerticalFraction * (count - 1)).roundToInt().coerceIn(0, (count - 1).coerceAtLeast(0))
            else -> document.pageIndex
        }
    var pageNumber by rememberSaveable(document.id, activePageIndex) { mutableStateOf((activePageIndex + 1).toString()) }
    val isDarkTheme =
        state.readingSettings.theme == "night" ||
            state.readingSettings.theme == "amoled" ||
            (state.readingSettings.theme == "system" && isSystemInDarkTheme())
    val panel = state.referencePanel
    val fold = state.readingSettings.pageFold
    val haptics = rememberEntangleHaptics(state.readingSettings.hapticsEnabled)
    var buttonTurn by remember(document.id, document.pageIndex) { mutableIntStateOf(0) }
    val currentBookmark =
        remember(state.annotations, activePageIndex) {
            state.annotations.firstOrNull { it.kind == "bookmark" && it.pageIndex == activePageIndex }
        }
    val tocSections =
        remember(epubFormattedActive, epubChapters, epubChapterPages, state.sections) {
            if (epubFormattedActive && epubChapters.isNotEmpty()) {
                epubChapters.mapIndexed { idx, ch ->
                    val resolvedPage = epubChapterPages[ch.anchor]?.let { it + 1 }
                    DocumentSection(title = ch.title, ordinal = idx, pageNumber = resolvedPage)
                }
            } else {
                state.sections
            }
        }
    val chapterFractions =
        remember(tocSections, count) {
            if (count <= 1) {
                emptyList()
            } else {
                tocSections
                    .mapNotNull { it.pageNumber?.minus(1) }
                    .filter { it in 1 until count }
                    .distinct()
                    .map { it.toFloat() / (count - 1).toFloat() }
            }
        }
    val chapterSummary =
        remember(
            epubPagedActive,
            epubVerticalActive,
            epubVerticalFraction,
            epubVerticalAnchor,
            epubChapters,
            epubChapterPages,
            tocSections,
            activePageIndex,
            count,
        ) {
            if (epubPagedActive && epubChapters.isNotEmpty() && epubChapterPages.isNotEmpty()) {
                val sorted =
                    epubChapters
                        .mapNotNull { ch -> epubChapterPages[ch.anchor]?.let { page -> ch.title to page } }
                        .sortedBy { it.second }
                val activeIdx = sorted.indexOfLast { it.second <= activePageIndex }
                if (activeIdx >= 0) {
                    val (title, _) = sorted[activeIdx]
                    val nextStart = sorted.getOrNull(activeIdx + 1)?.second ?: count
                    val left = (nextStart - activePageIndex - 1).coerceAtLeast(0)
                    val pagesWord = if (left == 1) "page" else "pages"
                    "$title · $left $pagesWord left in chapter"
                } else {
                    null
                }
            } else if (epubVerticalActive) {
                val activeTitle = epubChapters.firstOrNull { it.anchor == epubVerticalAnchor }?.title
                val pct = (epubVerticalFraction * 100f).roundToInt().coerceIn(0, 100)
                listOfNotNull(activeTitle, "$pct% read").joinToString(" · ")
            } else if (count > 1) {
                val activeSection = tocSections.lastOrNull { (it.pageNumber?.minus(1) ?: Int.MAX_VALUE) <= activePageIndex }?.title
                val pct = ((activePageIndex + 1) * 100 / count).coerceIn(1, 100)
                listOfNotNull(activeSection, "$pct% read").joinToString(" · ")
            } else {
                null
            }
        }
    val jumpToActivePage: (Int) -> Unit = { target ->
        if (epubPagedActive) {
            val clamped = target.coerceIn(0, (count - 1).coerceAtLeast(0))
            epubNavCommand = EpubNavigationCommand(++epubNavSeq, page = clamped)
        } else if (epubVerticalActive) {
            val clamped = target.coerceIn(0, (count - 1).coerceAtLeast(0))
            val frac = if (count > 1) clamped.toFloat() / (count - 1).toFloat() else 0f
            epubVerticalFraction = frac
            epubNavCommand = EpubNavigationCommand(++epubNavSeq, scrollFraction = frac)
        } else {
            onPageChange(target)
        }
    }
    val stepPage: (Int) -> Unit = { direction ->
        haptics.tap()
        if (epubPagedActive || epubVerticalActive) {
            jumpToActivePage(activePageIndex + direction)
        } else if (!controls && pdf && showPageImage && fold && state.preview?.bitmap != null) {
            buttonTurn = direction
        } else {
            onPageChange(document.pageIndex + direction)
        }
    }
    val toggleCurrentBookmark: () -> Unit = {
        haptics.confirm()
        val existing = currentBookmark
        if (existing != null) {
            onDeleteAnnotation(existing.id)
        } else {
            onSaveAnnotation(newAnnotation(document.id, currentPassage, activePageIndex, "bookmark"))
        }
    }
    BackHandler(enabled = epubSelection != null) {
        epubSelection = null
        clearSelSeq++
    }
    BackHandler(enabled = epubSelection == null && controls) {
        controls = false
    }
    val neighbors = if (pdf && showPageImage) state.windowNeighbors else emptyMap()
    val carouselEnabled = epubPagedActive || (pdf && showPageImage)
    val overviewProgress by animateFloatAsState(
        targetValue = if (controls && carouselEnabled) 1f else 0f,
        animationSpec = MaterialTheme.motionScheme.defaultSpatialSpec(),
        label = "readerOverviewCarousel",
    )
    val overviewDimAlpha by animateFloatAsState(
        targetValue = if (controls && carouselEnabled) 1f else 0f,
        animationSpec = MaterialTheme.motionScheme.defaultEffectsSpec(),
        label = "readerOverviewBackdrop",
    )
    var rawCarouselDragPx by remember(activePageIndex, controls) { mutableFloatStateOf(0f) }
    val carouselDragPx by animateFloatAsState(
        targetValue = rawCarouselDragPx,
        animationSpec = MaterialTheme.motionScheme.fastSpatialSpec(),
        label = "carouselDrag",
    )
    val pdfColorFilter =
        rememberReaderPdfColorFilter(
            nightInvert = isDarkTheme && state.readingSettings.pdfNightInvert,
            paperWarmth = !isDarkTheme && (state.readingSettings.theme == "paper" || state.readingSettings.theme == "sepia"),
        )
    val pdfCenterBitmap =
        remember(pdf, showPageImage, state.preview, neighbors, activePageIndex) {
            if (!pdf || !showPageImage) {
                null
            } else {
                state.preview?.bitmap?.takeIf { state.preview.pageIndex == activePageIndex }
                    ?: neighbors[activePageIndex]
                    ?: state.preview?.bitmap
            }
        }
    val density = LocalDensity.current
    val bottomDockPadding = if (state.bottomReader != null) bottomReaderDockHeight else 0.dp
    Box(Modifier.fillMaxSize().testTag("readerWorkspace")) {
        // Fixed-size viewport with unified MaterialTheme.colorScheme.surfaceContainer overview canvas.
        val clampedOverview = overviewProgress.coerceIn(0f, 1f)
        val overviewBg = MaterialTheme.colorScheme.surfaceContainer.copy(alpha = overviewDimAlpha.coerceIn(0f, 1f))
        val epubCardScale = 1f - 0.32f * overviewProgress
        val epubCardRadius = (16f * clampedOverview).dp
        val epubCardElevation = (6f * clampedOverview).dp
        val epubYBiasPx = with(density) { -8.dp.toPx() * overviewProgress }
        Box(Modifier.fillMaxSize().padding(bottom = bottomDockPadding).background(overviewBg)) {
            if (carouselEnabled) {
                ReaderCarouselPeekCards(
                    overviewProgress = overviewProgress,
                    currentPage = activePageIndex,
                    totalPages = count,
                    dragOffsetPx = carouselDragPx,
                    isPdf = pdf && showPageImage,
                    centerBitmap = pdfCenterBitmap,
                    prevBitmap = if (pdf) neighbors[activePageIndex - 1] else null,
                    nextBitmap = if (pdf) neighbors[activePageIndex + 1] else null,
                    pdfColorFilter = pdfColorFilter,
                    prevText = if (epubPagedActive) epubPrevPreview else "",
                    nextText = if (epubPagedActive) epubNextPreview else "",
                    onJumpPage = { target ->
                        haptics.tap()
                        jumpToActivePage(target)
                    },
                )
            }
            val useEpubCardTransform = epubPagedActive && overviewProgress > 0.01f
            val pdfUnderlayAlpha = if (pdf && showPageImage) (1f - overviewProgress * 1.6f).coerceIn(0f, 1f) else 1f
            Surface(
                shape = RoundedCornerShape(if (epubPagedActive) epubCardRadius else 0.dp),
                shadowElevation = if (epubPagedActive) epubCardElevation else 0.dp,
                border =
                    if (useEpubCardTransform) {
                        BorderStroke(
                            0.6.dp,
                            MaterialTheme.colorScheme.outlineVariant.copy(alpha = (0.45f * clampedOverview).coerceIn(0f, 1f)),
                        )
                    } else {
                        null
                    },
                color = if (useEpubCardTransform) MaterialTheme.colorScheme.background else Color.Transparent,
                modifier =
                    Modifier
                        .fillMaxSize()
                        .graphicsLayer {
                            alpha = pdfUnderlayAlpha
                            if (useEpubCardTransform) {
                                scaleX = epubCardScale
                                scaleY = epubCardScale
                                translationX = carouselDragPx
                                translationY = epubYBiasPx
                            }
                        },
            ) {
                Box(Modifier.fillMaxSize()) {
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
                            onToggleControls = { controls = !controls },
                            modifier = Modifier.fillMaxSize(),
                        )
                    } else if (isEpub && epubPreparing && (htmlFormatted || state.passages.isEmpty())) {
                        Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                            Column(
                                horizontalAlignment = Alignment.CenterHorizontally,
                                verticalArrangement = Arrangement.spacedBy(10.dp),
                            ) {
                                CircularProgressIndicator()
                                Text(
                                    "Preparing EPUB…",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            }
                        }
                    } else if (epubFormattedActive) {
                        if (epubPaged) {
                            EpubPagedReader(
                                localPath = epubFormattedPath!!,
                                epubPath = document.localPath,
                                initialPage = epubInitialPage,
                                settings = state.readingSettings,
                                chapters = epubChapters,
                                annotations = state.annotations,
                                navigationCommand = epubNavCommand,
                                searchRequest = epubSearchReq,
                                clearSelectionSeq = clearSelSeq,
                                onPageChanged = { p -> epubPageStore.save(epubPageKey, p, "", 0) },
                                onPageStateChanged = { p, total ->
                                    epubCurrentPage = p
                                    epubTotalPages = total
                                },
                                onChapterPagesChanged = { pagesMap -> epubChapterPages = pagesMap },
                                onAdjacentPagesChanged = { prevText, nextText ->
                                    epubPrevPreview = prevText
                                    epubNextPreview = nextText
                                },
                                onSelectionChanged = { info -> epubSelection = info },
                                onAnnotationClicked = { annId ->
                                    state.annotations.find { it.id == annId }?.let { editingAnnotation = it }
                                },
                                onSearchResults = { hits -> epubSearchHits = hits },
                                onToggleControls = {
                                    epubSelection = null
                                    controls = !controls
                                },
                                onPaginationFailed = {
                                    onUpdateReadingSettings(state.readingSettings.copy(epubScrollMode = "vertical"))
                                },
                                modifier = Modifier.fillMaxSize(),
                            )
                        } else {
                            HtmlBookReader(
                                localPath = epubFormattedPath!!,
                                epubPath = document.localPath,
                                preSanitized = true,
                                scrollOffset = document.scrollOffset,
                                settings = state.readingSettings,
                                chapters = epubChapters,
                                navigationCommand = epubNavCommand,
                                onScrollChanged = { scroll -> onPositionChange(document.pageIndex, scroll) },
                                onScrollProgressChanged = { frac, anchor ->
                                    epubVerticalFraction = frac
                                    epubVerticalAnchor = anchor
                                },
                                onToggleControls = { controls = !controls },
                                modifier = Modifier.fillMaxSize(),
                            )
                        }
                    } else if (pdf && showPageImage) {
                        val bitmap =
                            state.preview?.bitmap?.takeIf { state.preview.pageIndex == document.pageIndex }
                                ?: neighbors[document.pageIndex]
                                ?: state.preview?.bitmap?.takeIf { document.cachedLocally }
                        val pageReady = !state.previewLoading && state.preview?.pageIndex == document.pageIndex
                        if (bitmap != null) {
                            key(document.id) {
                                PaperPage(
                                    bitmap,
                                    state.preview?.pageIndex ?: document.pageIndex,
                                    state.pdfPassageBounds,
                                    state.readingSettings.showConnections,
                                    fold = fold && !controls,
                                    { id -> passages.find { it.id == id }?.let(onPassageRelations) },
                                    { controls = !controls },
                                    Modifier.fillMaxSize(),
                                    pageCount = count,
                                    neighbors = neighbors,
                                    linkedPassages = state.passageLinks.mapTo(mutableSetOf()) { it.passageId },
                                    ready = pageReady,
                                    onWord = onPdfWord,
                                    buttonTurn = buttonTurn,
                                    onTurnPage = { direction ->
                                        if (!state.previewLoading) onPageChange(document.pageIndex + direction)
                                    },
                                    nightInvert = isDarkTheme && state.readingSettings.pdfNightInvert,
                                    paperWarmth =
                                        !isDarkTheme &&
                                            (state.readingSettings.theme == "paper" || state.readingSettings.theme == "sepia"),
                                )
                            }
                        } else if (!state.previewLoading && state.pdfReaderError != null) {
                            Column(Modifier.fillMaxSize()) {
                                Column(
                                    Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 8.dp),
                                    verticalArrangement = Arrangement.spacedBy(4.dp),
                                ) {
                                    Text(state.pdfReaderError, style = MaterialTheme.typography.bodySmall)
                                    TextButton(onClick = onRetryOriginalPdf) { Text("Retry original PDF") }
                                }
                                if (passages.isNotEmpty()) {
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
                                            if (bitmap == null || passages.isEmpty()) Alignment.Center else Alignment.TopCenter,
                                        ).padding(top = if (bitmap == null || passages.isEmpty()) 0.dp else 12.dp),
                            ) {
                                Row(
                                    Modifier.padding(horizontal = 14.dp, vertical = 8.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                                ) {
                                    LoadingIndicator(Modifier.size(22.dp))
                                    Text(
                                        if (state.pdfDownloadingOriginal) {
                                            "Downloading original PDF…"
                                        } else if (!document.cachedLocally && document.isAvailableRemotely) {
                                            "Streaming page ${document.pageIndex + 1} from Google Drive…"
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
                    if (!controls && currentBookmark != null) {
                        Surface(
                            onClick = {
                                navInitialTab = 1
                                dialog = "annotations"
                            },
                            shape = RoundedCornerShape(bottomStart = 10.dp, bottomEnd = 10.dp),
                            color = MaterialTheme.colorScheme.surfaceContainerLow.copy(alpha = 0.85f),
                            tonalElevation = 2.dp,
                            modifier = Modifier.align(Alignment.TopEnd).padding(end = 14.dp),
                        ) {
                            Box(Modifier.padding(horizontal = 8.dp, vertical = 6.dp)) {
                                BookmarkRibbonIcon(filled = true, tint = MaterialTheme.colorScheme.primary)
                            }
                        }
                    }
                    if (controls && carouselEnabled) {
                        Box(
                            Modifier
                                .fillMaxSize()
                                .pointerInput(activePageIndex, count) {
                                    detectTapGestures(
                                        onTap = { controls = false },
                                    )
                                }.pointerInput(activePageIndex, count) {
                                    detectHorizontalDragGestures(
                                        onDragStart = { rawCarouselDragPx = 0f },
                                        onHorizontalDrag = { _, delta ->
                                            val proposed = rawCarouselDragPx + delta
                                            val maxDrag = size.width * 0.45f
                                            val limited =
                                                when {
                                                    proposed > 0f && activePageIndex == 0 -> proposed * 0.25f
                                                    proposed < 0f && activePageIndex + 1 >= count -> proposed * 0.25f
                                                    else -> proposed
                                                }
                                            rawCarouselDragPx = limited.coerceIn(-maxDrag, maxDrag)
                                        },
                                        onDragEnd = {
                                            val threshold = size.width * 0.16f
                                            when {
                                                rawCarouselDragPx > threshold && activePageIndex > 0 ->
                                                    stepPage(-1)
                                                rawCarouselDragPx < -threshold && activePageIndex + 1 < count ->
                                                    stepPage(1)
                                            }
                                            rawCarouselDragPx = 0f
                                        },
                                        onDragCancel = { rawCarouselDragPx = 0f },
                                    )
                                },
                        )
                    }
                }
            }
            AnimatedVisibility(
                visible = controls,
                enter =
                    fadeIn(MaterialTheme.motionScheme.fastEffectsSpec()) +
                        slideInVertically(MaterialTheme.motionScheme.fastSpatialSpec()) { -it / 3 },
                exit =
                    fadeOut(MaterialTheme.motionScheme.fastEffectsSpec()) +
                        slideOutVertically(MaterialTheme.motionScheme.fastSpatialSpec()) { -it / 3 },
                modifier = Modifier.align(Alignment.TopCenter),
            ) {
                ReaderOverviewTopBar(
                    title = EntangleFormatting.readableBookTitle(document.title),
                    bookmarked = currentBookmark != null,
                    showAppearanceButton = isEpub || isHtml || pdf,
                    onBack = onOpenLibrary,
                    onOpenBookSwitch = { dialog = "books" },
                    onSearch = { dialog = "search" },
                    onToggleBookmark = toggleCurrentBookmark,
                    onOpenAppearance = {
                        haptics.tap()
                        dialog = "appearance"
                    },
                    menuExpanded = menu,
                    onOpenMenu = { menu = true },
                    onDismissMenu = { menu = false },
                    seamless = carouselEnabled,
                ) {
                    DropdownMenuItem(
                        text = { Text("Contents, bookmarks & quotes") },
                        onClick = {
                            menu = false
                            navInitialTab = 0
                            dialog = "contents"
                        },
                        modifier = Modifier.testTag("readerContents"),
                    )
                    DropdownMenuItem(
                        text = { Text("Quotes & notes (${state.annotations.count { it.kind != "bookmark" }})") },
                        onClick = {
                            menu = false
                            navInitialTab = 2
                            dialog = "annotations"
                        },
                        modifier = Modifier.testTag("readerAnnotations"),
                    )
                    DropdownMenuItem(
                        text = { Text("Go to page") },
                        onClick = {
                            menu = false
                            dialog = "page"
                        },
                    )
                    if (state.passages.isNotEmpty()) {
                        DropdownMenuItem(
                            text = { Text(if (state.tts.active && state.tts.playing) "Pause read aloud" else "Read aloud (TTS)") },
                            leadingIcon = { HeadphonesIcon(active = state.tts.active && state.tts.playing) },
                            onClick = {
                                menu = false
                                haptics.tap()
                                if (state.tts.active) onToggleTts() else onStartTts(currentPassage?.id)
                            },
                            modifier = Modifier.testTag("readerTtsButton"),
                        )
                    }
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
                    if (pdf && !document.isAvailableRemotely) {
                        DropdownMenuItem(
                            text = { Text(if (showPageImage) "Read as text" else "Original PDF page") },
                            onClick = {
                                menu = false
                                val nextPdf = !showLocalPdfImage
                                onReaderSwitched(
                                    if (showLocalPdfImage) "pdf_original" else "pdf_text",
                                    if (nextPdf) "pdf_original" else "pdf_text",
                                    document,
                                )
                                showLocalPdfImage = nextPdf
                            },
                            modifier = Modifier.testTag("toggleReaderView"),
                        )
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
                    if (isEpub && epubFormattedPath != null && htmlFormatted) {
                        DropdownMenuItem(
                            text = { Text(if (epubPaged) "Vertical scroll EPUB" else "Horizontal paged EPUB") },
                            onClick = {
                                menu = false
                                val nextMode = if (epubPaged) "vertical" else "horizontal"
                                onUpdateReadingSettings(state.readingSettings.copy(epubScrollMode = nextMode))
                            },
                        )
                    }
                    if ((isHtml || isEpub) && state.passages.isNotEmpty()) {
                        DropdownMenuItem(
                            text = {
                                Text(
                                    when {
                                        htmlFormatted -> "Read indexed passages"
                                        isEpub -> "Formatted EPUB"
                                        else -> "Formatted HTML"
                                    },
                                )
                            },
                            onClick = {
                                menu = false
                                val nextHtml = !htmlFormatted
                                onReaderSwitched(
                                    if (htmlFormatted) {
                                        if (isEpub) "epub_formatted" else "html_formatted"
                                    } else {
                                        "indexed_text"
                                    },
                                    if (nextHtml) {
                                        if (isEpub) "epub_formatted" else "html_formatted"
                                    } else {
                                        "indexed_text"
                                    },
                                    document,
                                )
                                htmlFormatted = nextHtml
                            },
                        )
                    }
                    DropdownMenuItem(
                        text = { Text("General settings") },
                        onClick = {
                            menu = false
                            onOpenSettings()
                        },
                    )
                }
            }
            Column(Modifier.align(Alignment.BottomCenter).fillMaxWidth()) {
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
                    ReaderOverviewBottomBar(
                        currentPage = activePageIndex,
                        totalPages = count,
                        chapterSummary = chapterSummary,
                        chapterFractions = chapterFractions,
                        enabled = !pdf || !state.previewLoading,
                        onOpenContents = {
                            haptics.tap()
                            navInitialTab = 0
                            dialog = "contents"
                        },
                        onStepPage = stepPage,
                        onOpenPagePicker = { dialog = "page" },
                        onScrubStart = {},
                        onScrubFinish = { targetPage -> jumpToActivePage(targetPage) },
                        seamless = carouselEnabled,
                    )
                } else {
                    ImmersiveProgressFooter(
                        currentPage = activePageIndex,
                        totalPages = count,
                        chapterFractions = chapterFractions,
                        onOpenOverview = { controls = true },
                    )
                }
            }
        }
        if (epubPagedActive && !controls) {
            EpubFloatingSelectionPill(
                selection = epubSelection,
                canFindLinks = state.passages.isNotEmpty(),
                onCopy = { selected ->
                    readerContext
                        .getSystemService(ClipboardManager::class.java)
                        ?.setPrimaryClip(ClipData.newPlainText("Book excerpt", selected))
                    haptics.tap()
                    clearSelSeq++
                    epubSelection = null
                },
                onHighlight = { selected, color ->
                    haptics.confirm()
                    onSaveAnnotation(
                        newAnnotation(
                            documentId = document.id,
                            passage = null,
                            pageIndex = activePageIndex,
                            kind = "highlight",
                            quote = selected,
                            color = color,
                        ),
                    )
                    clearSelSeq++
                    epubSelection = null
                },
                onNote = { selected ->
                    pendingNoteQuote = selected
                    clearSelSeq++
                    epubSelection = null
                },
                onDictionary = { selected ->
                    val word =
                        selected
                            .trim()
                            .split(Regex("\\s+"))
                            .firstOrNull()
                            ?.trim { !it.isLetter() }
                            .orEmpty()
                    if (word.isNotBlank()) onTextWord(word)
                    clearSelSeq++
                    epubSelection = null
                },
                onSpeak = { selected ->
                    onSpeakText(selected)
                    clearSelSeq++
                    epubSelection = null
                },
                onConnections = { selected ->
                    val firstWord =
                        selected
                            .trim()
                            .split(Regex("\\s+"))
                            .firstOrNull()
                            .orEmpty()
                    if (firstWord.isNotBlank()) {
                        onSearch(firstWord)
                        dialog = "search"
                    }
                    clearSelSeq++
                    epubSelection = null
                },
            )
        }
        state.bottomReader?.let { bottomState ->
            BackHandler(enabled = bottomState.detent != BottomReaderDetent.PEEK && panel == null) {
                onBottomReaderDetent(BottomReaderDetent.PEEK)
            }
            key(bottomState.sessionId) {
                BottomBookReaderDock(
                    state = bottomState,
                    settings = state.readingSettings,
                    onDetentChange = onBottomReaderDetent,
                    onCurrentIndexChange = onBottomReaderIndex,
                    onPdfPageChanged = onBottomReaderPdfPage,
                    onBack = onBottomReaderBack,
                    onConnections = onPassageRelations,
                    onClose = onBottomReaderClose,
                    dockMaxWidth = if (widthClass == WindowWidthSizeClass.Expanded) 760.dp else Dp.Unspecified,
                    hidePeekBar = controls && carouselEnabled,
                    loadPdfPage = loadPdfPage,
                )
            }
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
                        onFeedbackReason = onConnectionFeedbackReason,
                        onDismissResult = onDismissConnectionResult,
                        onStatementOpened = onStatementOpened,
                        onResultsRendered = onConnectionResultsRendered,
                        onResultImpressed = onConnectionResultImpressed,
                    )
                }
            }
        }
    }
    state.wordLookup?.let { lookup ->
        WordLookupSheet(
            state = lookup,
            onDismiss = onDismissWord,
            onRead = { source ->
                onDismissWord()
                onReadReference(source)
            },
            onSelectSense = onSelectDictionarySense,
            onSenseFeedback = onDictionarySenseFeedback,
        )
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
            ReaderSearchDialog(
                results = state.readerSearchResults,
                loading = state.readerSearchLoading,
                onSearch = onSearch,
                onJump = {
                    onJumpToPassage(it)
                    dialog = null
                },
                onDismiss = { dialog = null },
                epubMode = epubPagedActive,
                epubHits = epubSearchHits,
                onEpubSearch = { q -> epubSearchReq = EpubSearchRequest(++epubNavSeq, q) },
                onJumpEpubHit = { hit ->
                    epubNavCommand = EpubNavigationCommand(++epubNavSeq, page = hit.pageIndex)
                    dialog = null
                },
            )
        "contents", "annotations" -> {
            val initialTab = if (dialog == "annotations") navInitialTab else 0
            ReaderNavigationSheet(
                title = EntangleFormatting.readableBookTitle(document.title),
                sections = tocSections,
                currentPageIndex = activePageIndex,
                annotations = state.annotations,
                initialTab = initialTab,
                onSelectSection = { section ->
                    if (epubFormattedActive && epubChapters.isNotEmpty()) {
                        epubChapters.getOrNull(section.ordinal)?.let { ch ->
                            epubNavCommand = EpubNavigationCommand(++epubNavSeq, anchor = ch.anchor)
                        }
                    } else {
                        val passage = state.passages.find { it.ordinal == section.ordinal }
                        if (passage != null) {
                            onJumpToPassage(passage)
                        } else {
                            onPageChange(section.pageNumber?.minus(1) ?: section.ordinal)
                        }
                    }
                    dialog = null
                },
                onJumpAnnotation = { annotation ->
                    if (epubPagedActive) {
                        epubNavCommand = EpubNavigationCommand(++epubNavSeq, page = annotation.pageIndex)
                    } else {
                        val passage = state.passages.find { it.id == annotation.passageId }
                        if (passage != null) onJumpToPassage(passage) else onPageChange(annotation.pageIndex)
                    }
                    dialog = null
                },
                onDeleteAnnotation = onDeleteAnnotation,
                onDismiss = { dialog = null },
            )
        }
        "appearance" ->
            ReaderAppearanceCardSheet(
                settings = state.readingSettings,
                isPdf = pdf,
                isEpubFormatted = epubFormattedActive,
                isDarkTheme = isDarkTheme,
                showOriginalPdf = showLocalPdfImage,
                canTogglePdfMode = pdf && !document.isAvailableRemotely,
                onUpdateSettings = onUpdateReadingSettings,
                onToggleOriginalPdf = { nextPdf ->
                    onReaderSwitched(
                        if (showLocalPdfImage) "pdf_original" else "pdf_text",
                        if (nextPdf) "pdf_original" else "pdf_text",
                        document,
                    )
                    showLocalPdfImage = nextPdf
                },
                onOpenGeneralSettings = onOpenSettings,
                onDismiss = { dialog = null },
            )
        "page" ->
            ModalBottomSheet(
                onDismissRequest = { dialog = null },
                sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
            ) {
                Column(
                    Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 12.dp),
                    verticalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    Text("Go to ${if (pdf || epubPagedActive) "page" else "passage"}", style = MaterialTheme.typography.titleLarge)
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
                                pageNumber.toIntOrNull()?.let { jumpToActivePage(it - 1) }
                                dialog = null
                            },
                            enabled = (pageNumber.toIntOrNull() ?: 0) in 1..count,
                        ) { Text("Go") }
                    }
                }
            }
    }
    pendingNoteQuote?.let { quote ->
        HighlightNoteSheet(
            quote = quote,
            existing = null,
            onSave = { note, color ->
                onSaveAnnotation(
                    newAnnotation(
                        documentId = document.id,
                        passage = null,
                        pageIndex = activePageIndex,
                        kind = if (note.isNotBlank()) "note" else "highlight",
                        quote = quote,
                        note = note,
                        color = color,
                    ),
                )
                pendingNoteQuote = null
            },
            onDismiss = { pendingNoteQuote = null },
        )
    }
    editingAnnotation?.let { existing ->
        HighlightNoteSheet(
            quote = existing.quote.ifBlank { "Page ${existing.pageIndex + 1}" },
            existing = existing,
            onSave = { note, color ->
                onSaveAnnotation(
                    existing.copy(
                        kind = if (note.isNotBlank()) "note" else "highlight",
                        note = note,
                        color = color,
                    ),
                )
                editingAnnotation = null
            },
            onDelete = {
                onDeleteAnnotation(existing.id)
                editingAnnotation = null
            },
            onDismiss = { editingAnnotation = null },
        )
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
            if (state.previewLoading) LoadingIndicator()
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
            if (state.previewLoading) LoadingIndicator()
            state.preview?.text?.let { Text(it, style = MaterialTheme.typography.bodyLarge) }
            when (document.ingestionState) {
                "failed", "error" -> Text(document.error ?: "Text extraction failed. Retry processing from the library.")
                "complete", "completed", "ready" -> Text("No text was extracted at this location. Image-only pages require OCR.")
                "paused" -> Text("Processing is paused. Resume from the library to extract text and discover concepts.")
                else -> {
                    LoadingIndicator()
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
