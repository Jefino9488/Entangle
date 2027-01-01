package dev.entangle.app.features.reader

import android.content.ClipData
import android.content.ClipboardManager
import android.view.WindowManager
import androidx.activity.compose.BackHandler
import androidx.activity.compose.LocalActivity
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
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
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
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
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material.icons.filled.KeyboardArrowUp
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.FilledTonalIconButton
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.LoadingIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.ModalBottomSheetProperties
import androidx.compose.material3.OutlinedButton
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
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import dev.entangle.app.R
import dev.entangle.app.core.AppState
import dev.entangle.app.core.EntangleViewModel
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
import dev.entangle.app.tts.NarrationProfile
import dev.entangle.app.tts.formatSpeedLabel
import dev.entangle.app.ui.EntangleFormatting
import dev.entangle.app.ui.readerTheme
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
    onStartTtsFromOffset: (String, Int) -> Unit = { _, _ -> },
    onSeekTtsPassage: (String, Int) -> Unit = { _, _ -> },
    onSpeakText: (String) -> Unit = {},
    onToggleTts: () -> Unit = {},
    onNextTts: () -> Unit = {},
    onPrevTts: () -> Unit = {},
    onCycleTtsSpeed: () -> Unit = {},
    onStopTts: () -> Unit = {},
    onToggleTtsProfile: () -> Unit = {},
    onOpenTtsSettings: (List<String>) -> Unit = {},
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
    onProgressChange: (Float) -> Unit = {},
    onSaveStreamToLibrary: (() -> Unit)? = null,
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
            Text(
                stringResource(R.string.reader_empty_title),
                style = MaterialTheme.typography.headlineLarge.copy(fontFamily = FontFamily.Serif),
            )
            BookPicker(state.documents, onOpenBook)
            if (state.documents.isEmpty()) TextButton(onClick = onOpenLibrary) { Text(stringResource(R.string.reader_add_books)) }
        }
        return
    }
    val isStream = EntangleViewModel.isStreamDocumentId(document.id)
    var showLocalPdfImage by rememberSaveable(document.id) {
        mutableStateOf(
            (state.readingSettings.originalPdf || isStream) && document.mediaType == "application/pdf",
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
    var epubVisibleText by remember(document.id) { mutableStateOf("") }
    val currentPassage =
        remember(
            passages,
            state.passages,
            state.selectedPassage?.id,
            epubFormattedActive,
            epubVisibleText,
            epubCurrentPage,
            epubTotalPages,
        ) {
            if (epubFormattedActive) {
                val fracIdx =
                    if (epubTotalPages > 1 && state.passages.isNotEmpty()) {
                        ((epubCurrentPage.toFloat() / (epubTotalPages - 1).toFloat()) * state.passages.lastIndex)
                            .roundToInt()
                            .coerceIn(0, state.passages.lastIndex)
                    } else {
                        0
                    }
                val fallbackEpubPassage =
                    state.passages.getOrNull(fracIdx) ?: state.passages.firstOrNull()
                if (epubVisibleText.isNotBlank()) {
                    findBestVisiblePassageId(state.passages, epubVisibleText, fallbackEpubPassage?.id)
                        ?.let { id -> state.passages.find { it.id == id } }
                        ?: fallbackEpubPassage
                } else {
                    fallbackEpubPassage
                }
            } else {
                passages.find { it.id == state.selectedPassage?.id } ?: passages.firstOrNull()
            }
        }
    val activeTtsPassage =
        remember(
            state.tts.active,
            state.tts.documentId,
            state.tts.passageId,
            state.passages,
            passages,
            document.id,
        ) {
            if (!state.tts.active || state.tts.documentId != document.id) {
                null
            } else {
                state.passages.find { it.id == state.tts.passageId }
                    ?: passages.find { it.id == state.tts.passageId }
            }
        }
    val activeTtsSnippet =
        remember(activeTtsPassage, state.tts.activeWordStartChar) {
            activeTtsPassage?.let { p ->
                extractTtsHighlightWindow(p.text, state.tts.activeWordStartChar)
            }
        }
    val activeTtsPassageAnchor =
        remember(activeTtsPassage, state.tts.activeWordStartChar) {
            activeTtsPassage?.let { p ->
                extractTtsAnchorWindow(p.text, state.tts.activeWordStartChar)
            }
        }
    val onListenFromSelection: (String, Int) -> Unit = { passageId, offset ->
        if (state.tts.active && state.tts.documentId == document.id) {
            onSeekTtsPassage(passageId, offset)
        } else {
            onStartTtsFromOffset(passageId, offset)
        }
    }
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
    val readerTheme = state.readingSettings.readerTheme
    val isDarkTheme = readerTheme.isDark(isSystemInDarkTheme())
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
            paperWarmth = !isDarkTheme && readerTheme.warmPaper,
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
    val ttsVisibleForDoc = state.tts.active && state.tts.documentId == document.id
    var ttsWaveDocked by rememberSaveable(document.id) { mutableStateOf(false) }
    val currentChapterTitle =
        remember(chapterSummary, epubFormattedActive) {
            if (epubFormattedActive) {
                chapterSummary
                    ?.substringBefore(" · ")
                    ?.trim()
                    ?.takeIf { it.isNotBlank() && !it.endsWith("% read") }
            } else {
                currentPassage?.section?.trim()?.takeIf { it.isNotBlank() }
            }
        }
    val activePageFraction = if (count > 1) activePageIndex.toFloat() / (count - 1).toFloat() else 0f
    val pagePreviewSamples =
        remember(
            state.passages,
            epubVisibleText,
            activePageIndex,
            epubFormattedActive,
            currentChapterTitle,
            activePageFraction,
            currentPassage?.id,
        ) {
            extractPagePreviewSamples(
                passages = state.passages,
                visibleText = epubVisibleText,
                activePageIndex = activePageIndex,
                currentPassage = currentPassage,
                epubFormatted = epubFormattedActive,
                chapterTitle = currentChapterTitle,
                pageFraction = activePageFraction,
            )
        }
    Box(Modifier.fillMaxSize().testTag("readerWorkspace")) {
        // Fixed-size viewport with unified MaterialTheme.colorScheme.surfaceContainer overview canvas.
        val clampedOverview = overviewProgress.coerceIn(0f, 1f)
        val overviewBg = MaterialTheme.colorScheme.surfaceContainer.copy(alpha = overviewDimAlpha.coerceIn(0f, 1f))
        val epubCardScale = 1f - 0.32f * overviewProgress
        val epubCardRadius = (16f * clampedOverview).dp
        val epubCardElevation = (6f * clampedOverview).dp
        val epubYBiasPx = with(density) { -8.dp.toPx() * overviewProgress }
        Column(Modifier.fillMaxSize()) {
            Box(
                Modifier
                    .weight(1f)
                    .fillMaxWidth()
                    .padding(bottom = bottomDockPadding)
                    .background(overviewBg),
            ) {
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
                                activeTtsSnippet = activeTtsSnippet,
                                activeTtsPassageAnchor = activeTtsPassageAnchor,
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
                                    activeTtsSnippet = activeTtsSnippet,
                                    activeTtsPassageAnchor = activeTtsPassageAnchor,
                                    onPageChanged = { p -> epubPageStore.save(epubPageKey, p, "", 0) },
                                    onPageStateChanged = { p, total ->
                                        epubCurrentPage = p
                                        epubTotalPages = total
                                        if (total > 0) {
                                            onProgressChange((p + 1).toFloat() / total.toFloat())
                                        }
                                    },
                                    onChapterPagesChanged = { pagesMap -> epubChapterPages = pagesMap },
                                    onAdjacentPagesChanged = { prevText, nextText ->
                                        epubPrevPreview = prevText
                                        epubNextPreview = nextText
                                    },
                                    onVisibleTextChanged = { text -> epubVisibleText = text },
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
                                    activeTtsSnippet = activeTtsSnippet,
                                    activeTtsPassageAnchor = activeTtsPassageAnchor,
                                    onScrollChanged = { scroll -> onPositionChange(document.pageIndex, scroll) },
                                    onScrollProgressChanged = { frac, anchor ->
                                        epubVerticalFraction = frac
                                        epubVerticalAnchor = anchor
                                    },
                                    onVisibleTextChanged = { text -> epubVisibleText = text },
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
                                        paperWarmth = !isDarkTheme && readerTheme.warmPaper,
                                        activeTtsPassageId =
                                            state.tts.passageId.takeIf {
                                                state.tts.active &&
                                                    state.tts.documentId == document.id
                                            },
                                    )
                                }
                            } else if (!state.previewLoading && state.pdfReaderError != null) {
                                Column(Modifier.fillMaxSize()) {
                                    Column(
                                        Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 8.dp),
                                        verticalArrangement = Arrangement.spacedBy(4.dp),
                                    ) {
                                        Text(state.pdfReaderError, style = MaterialTheme.typography.bodySmall)
                                        TextButton(onClick = onRetryOriginalPdf) { Text(stringResource(R.string.reader_retry_pdf)) }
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
                                                onListenFromSelection,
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
                                    onListenFromSelection,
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
            }
            if (ttsVisibleForDoc && !controls) {
                Surface(
                    color = MaterialTheme.colorScheme.surface,
                    modifier = Modifier.fillMaxWidth().navigationBarsPadding(),
                ) {
                    TtsMiniPanel(
                        tts = state.tts,
                        waveDocked = ttsWaveDocked,
                        onToggleWaveDock = { ttsWaveDocked = !ttsWaveDocked },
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
                        onToggleProfile = {
                            haptics.tap()
                            onToggleTtsProfile()
                        },
                        onOpenSettings = {
                            haptics.tap()
                            onOpenTtsSettings(pagePreviewSamples)
                        },
                        onClose = {
                            haptics.tap()
                            ttsWaveDocked = false
                            onStopTts()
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
                showReadAloudButton = state.passages.isNotEmpty() || document.indexedPassages > 0,
                readAloudActive = state.tts.active && state.tts.documentId == document.id && state.tts.playing,
                onReadAloud = {
                    haptics.tap()
                    menu = false
                    dialog = "ttsStart"
                },
                onSaveStreamToLibrary = onSaveStreamToLibrary.takeIf { isStream },
            ) {
                DropdownMenuItem(
                    text = { Text(stringResource(R.string.reader_menu_contents)) },
                    onClick = {
                        menu = false
                        navInitialTab = 0
                        dialog = "contents"
                    },
                    modifier = Modifier.testTag("readerContents"),
                )
                DropdownMenuItem(
                    text = { Text(stringResource(R.string.reader_menu_quotes, state.annotations.count { it.kind != "bookmark" })) },
                    onClick = {
                        menu = false
                        navInitialTab = 2
                        dialog = "annotations"
                    },
                    modifier = Modifier.testTag("readerAnnotations"),
                )
                DropdownMenuItem(
                    text = { Text(stringResource(R.string.reader_menu_go_to_page)) },
                    onClick = {
                        menu = false
                        dialog = "page"
                    },
                )
                if (state.passages.isNotEmpty() || document.indexedPassages > 0) {
                    DropdownMenuItem(
                        text = { Text(if (state.tts.active && state.tts.playing) "Read aloud controls" else "Read aloud (TTS)") },
                        leadingIcon = { HeadphonesIcon(active = state.tts.active && state.tts.playing) },
                        onClick = {
                            menu = false
                            haptics.tap()
                            dialog = "ttsStart"
                        },
                        modifier = Modifier.testTag("readerTtsButton"),
                    )
                }
                if (currentPassage != null && onOpenKnowledge != null) {
                    DropdownMenuItem(
                        text = { Text(stringResource(R.string.reader_menu_connections)) },
                        onClick = {
                            menu = false
                            onPassageRelations(currentPassage)
                        },
                        modifier = Modifier.testTag("currentPassageConnections"),
                    )
                }
                if (pdf && !document.isAvailableRemotely && !isStream) {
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
                        text = { Text(stringResource(R.string.reader_mode_vertical)) },
                        onClick = {
                            menu = false
                            mangaMode = MangaReadMode.WEBTOON
                        },
                    )
                    DropdownMenuItem(
                        text = { Text(stringResource(R.string.reader_mode_manga)) },
                        onClick = {
                            menu = false
                            mangaMode = MangaReadMode.MANGA_RTL
                        },
                    )
                    DropdownMenuItem(
                        text = { Text(stringResource(R.string.reader_mode_comic)) },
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
                    text = { Text(stringResource(R.string.reader_general_settings)) },
                    onClick = {
                        menu = false
                        onOpenSettings()
                    },
                )
            }
        }
        Column(Modifier.align(Alignment.BottomCenter).fillMaxWidth()) {
            if (ttsVisibleForDoc && controls) {
                TtsMiniPanel(
                    tts = state.tts,
                    waveDocked = ttsWaveDocked,
                    onToggleWaveDock = { ttsWaveDocked = !ttsWaveDocked },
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
                    onToggleProfile = {
                        haptics.tap()
                        onToggleTtsProfile()
                    },
                    onOpenSettings = {
                        haptics.tap()
                        onOpenTtsSettings(pagePreviewSamples)
                    },
                    onClose = {
                        haptics.tap()
                        ttsWaveDocked = false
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
            } else if (!ttsVisibleForDoc) {
                ImmersiveProgressFooter(
                    currentPage = activePageIndex,
                    totalPages = count,
                    chapterFractions = chapterFractions,
                    onOpenOverview = { controls = true },
                )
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
                    val hit = findPassageOffsetForSelection(state.passages, selected)
                    if (hit != null && selected.length >= 24) {
                        onStartTtsFromOffset(hit.first, hit.second)
                    } else {
                        onSpeakText(selected)
                    }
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
                        Text(stringResource(R.string.reader_switch_book), Modifier.weight(1f), style = MaterialTheme.typography.titleLarge)
                        TextButton(onClick = { dialog = null }) { Text(stringResource(R.string.action_close)) }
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
                    Text(
                        stringResource(if (pdf || epubPagedActive) R.string.reader_go_to_page else R.string.reader_go_to_passage),
                        style = MaterialTheme.typography.titleLarge,
                    )
                    OutlinedTextField(
                        pageNumber,
                        { pageNumber = it.filter(Char::isDigit) },
                        label = { Text(stringResource(R.string.reader_page_range, count)) },
                        singleLine = true,
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                        modifier = Modifier.fillMaxWidth().testTag("goToPage"),
                    )
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
                        TextButton(onClick = { dialog = null }) { Text(stringResource(R.string.action_cancel)) }
                        Button(
                            onClick = {
                                pageNumber.toIntOrNull()?.let { jumpToActivePage(it - 1) }
                                dialog = null
                            },
                            enabled = (pageNumber.toIntOrNull() ?: 0) in 1..count,
                        ) { Text(stringResource(R.string.reader_go)) }
                    }
                }
            }
        "ttsStart" -> {
            val candidates =
                remember(
                    state.passages,
                    epubVisibleText,
                    activePageIndex,
                    epubFormattedActive,
                    currentChapterTitle,
                    activePageFraction,
                    currentPassage?.id,
                ) {
                    extractPageStartCandidates(
                        passages = state.passages,
                        visibleText = epubVisibleText,
                        activePageIndex = activePageIndex,
                        currentPassage = currentPassage,
                        epubFormatted = epubFormattedActive,
                        chapterTitle = currentChapterTitle,
                        pageFraction = activePageFraction,
                    )
                }
            val startContextLabel =
                listOfNotNull(
                    currentChapterTitle,
                    if (epubVerticalActive) {
                        "${(activePageFraction * 100).roundToInt().coerceIn(0, 100)}% read"
                    } else {
                        "Page ${activePageIndex + 1} of $count"
                    },
                ).joinToString(" · ")
            TtsStartOptionsSheet(
                tts = state.tts,
                isActiveForDoc = ttsVisibleForDoc,
                waveDocked = ttsWaveDocked,
                contextLabel = startContextLabel,
                candidates = candidates,
                onStartFromPage = {
                    dialog = null
                    controls = false
                    val targetId = candidates.firstOrNull()?.passage?.id ?: currentPassage?.id
                    onStartTts(targetId)
                },
                onStartFromCandidate = { candidate ->
                    dialog = null
                    controls = false
                    onStartTtsFromOffset(candidate.passage.id, candidate.charOffset)
                },
                onTogglePlayPause = {
                    dialog = null
                    controls = false
                    onToggleTts()
                },
                onToggleWaveDock = {
                    ttsWaveDocked = !ttsWaveDocked
                    dialog = null
                    controls = false
                },
                onStopTts = {
                    dialog = null
                    ttsWaveDocked = false
                    onStopTts()
                },
                onOpenVoiceSettings = {
                    dialog = null
                    onOpenTtsSettings(pagePreviewSamples)
                },
                onDismiss = { dialog = null },
            )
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
    onListenFromSelection: ((String, Int) -> Unit)? = null,
) {
    val document = state.selectedDocument ?: return
    val scroll = rememberScrollState(document.scrollOffset)
    var activeWordY by remember { mutableStateOf<Float?>(null) }
    LaunchedEffect(state.tts.active, state.tts.passageId, state.tts.activeWordStartChar, activeWordY) {
        val targetY = activeWordY ?: return@LaunchedEffect
        if (!state.tts.active || !state.tts.playing) return@LaunchedEffect
        val viewportHeight = scroll.viewportSize.takeIf { it > 0 } ?: return@LaunchedEffect
        val cur = scroll.value.toFloat()
        if (targetY < cur + viewportHeight * 0.15f || targetY > cur + viewportHeight * 0.72f) {
            val dest = (targetY - viewportHeight * 0.30f).roundToInt().coerceIn(0, scroll.maxValue)
            scroll.animateScrollTo(dest)
        }
    }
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
                    contentDescription = stringResource(R.string.cd_document_page, document.pageIndex + 1),
                    modifier = Modifier.fillMaxWidth(),
                )
            }
            state.preview?.message?.let { Text(it) }
            if (passages.isNotEmpty()) Text(stringResource(R.string.reader_select_text_hint))
        } else if (passages.isNotEmpty()) {
            passages.forEach { passage ->
                val passageTtsActive = state.tts.active && state.tts.documentId == document.id && state.tts.passageId == passage.id
                val wordRange =
                    if (passageTtsActive && state.tts.activeWordStartChar != null && state.tts.activeWordEndChar != null) {
                        TextRange(state.tts.activeWordStartChar, state.tts.activeWordEndChar)
                    } else {
                        null
                    }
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
                    isTtsActive = passageTtsActive,
                    onSpeakPassage = onSpeakPassage,
                    activeWordRange = wordRange,
                    onListenFromSelection = onListenFromSelection,
                    onActiveWordY = if (passageTtsActive) { y -> activeWordY = y } else null,
                )
            }
        } else {
            if (state.previewLoading) LoadingIndicator()
            state.preview?.text?.let { Text(it, style = MaterialTheme.typography.bodyLarge) }
            when (document.ingestionState) {
                "failed", "error" -> Text(document.error ?: "Text extraction failed. Retry processing from the library.")
                "complete", "completed", "ready" -> Text(stringResource(R.string.reader_no_text_image_only))
                "paused" -> Text(stringResource(R.string.reader_processing_paused))
                else -> {
                    LoadingIndicator()
                    Text(stringResource(R.string.reader_extracting, document.indexedPassages))
                }
            }
        }
    }
}

private fun normalizeMatchText(raw: String): String =
    raw
        .replace('\u2018', '\'')
        .replace('\u2019', '\'')
        .replace('\u201C', '"')
        .replace('\u201D', '"')
        .replace('\u2013', '-')
        .replace('\u2014', '-')
        .replace("\u00AD", "")
        .replace(Regex("""\s+"""), " ")
        .trim()

private val DROP_CAP_SPACE_REGEX = Regex("""\b([b-hj-z])\s+([a-z']{2,})\b""")

private fun collapseDropCapForMatch(rawLower: String): String = DROP_CAP_SPACE_REGEX.replace(rawLower, "$1$2")

private fun locateAnchorWordIndex(
    rawText: String,
    needle: String,
    anchorWord: String?,
): Int {
    if (anchorWord.isNullOrBlank()) return 0
    val direct = rawText.indexOf(anchorWord, ignoreCase = true)
    val baseIdx =
        if (direct >= 0) {
            direct
        } else if (anchorWord.length >= 3) {
            val splitPattern =
                Regex(
                    """(?i)\b${Regex.escape(anchorWord.take(1))}\s+${Regex.escape(anchorWord.drop(1))}""",
                )
            splitPattern.find(rawText)?.range?.first ?: 0
        } else {
            0
        }
    val startsWithQuote = needle.trimStart().firstOrNull() in setOf('"', '\'', '\u201C', '\u2018')
    return if (startsWithQuote && baseIdx > 0 && rawText[baseIdx - 1] in setOf('"', '\'', '\u201C', '\u2018')) {
        baseIdx - 1
    } else {
        baseIdx
    }
}

internal fun findBestVisiblePassageId(
    passages: List<SourcePassage>,
    visibleText: String,
    fallbackSelectedId: String?,
): String? {
    val clean = normalizeMatchText(visibleText)
    if (clean.length < 8 || passages.isEmpty()) return fallbackSelectedId
    val lines =
        clean
            .split('\n', '.', '!', '?')
            .map { it.trim() }
            .filter { it.length >= 10 }
    val probe = (lines.firstOrNull { !it.all(Char::isDigit) } ?: clean).take(36).lowercase()
    if (probe.length >= 8) {
        val dropProbe = collapseDropCapForMatch(probe)
        passages
            .firstOrNull {
                val pLower = normalizeMatchText(it.text).lowercase()
                pLower.contains(probe) || collapseDropCapForMatch(pLower).contains(dropProbe)
            }?.let { return it.id }
    }
    val words =
        clean
            .lowercase()
            .replace(Regex("""[^a-z0-9 ]+"""), " ")
            .split(Regex("""\s+"""))
            .filter { it.length >= 4 }
            .distinct()
            .take(18)
    if (words.size >= 3) {
        val best =
            passages.maxByOrNull { passage ->
                val pLower = collapseDropCapForMatch(normalizeMatchText(passage.text).lowercase())
                words.count { w -> pLower.contains(w) }
            }
        if (best != null) {
            val bestLower = collapseDropCapForMatch(normalizeMatchText(best.text).lowercase())
            if (words.count { bestLower.contains(it) } >= 3) {
                return best.id
            }
        }
    }
    return fallbackSelectedId
}

internal fun findPassageOffsetForSelection(
    passages: List<SourcePassage>,
    selection: String,
): Pair<String, Int>? {
    val rawClean = normalizeMatchText(selection)
    val needle = rawClean.take(44)
    if (needle.length < 6) return null
    val dropNeedle = collapseDropCapForMatch(needle.lowercase())
    val words =
        needle
            .replace(Regex("""[^\p{L}\p{N}]+"""), " ")
            .trim()
            .split(Regex("""\s+"""))
            .filter { it.length >= 2 }
    val anchorWord = words.firstOrNull()
    for (p in passages) {
        val exactIdx = p.text.indexOf(needle, ignoreCase = true)
        if (exactIdx >= 0) return p.id to exactIdx
        val pNorm = normalizeMatchText(p.text)
        val pDropLower = collapseDropCapForMatch(pNorm.lowercase())
        if (pNorm.contains(needle, ignoreCase = true) || pDropLower.contains(dropNeedle)) {
            return p.id to locateAnchorWordIndex(p.text, needle, anchorWord)
        }
    }
    val longWords =
        rawClean
            .replace(Regex("""[^\p{L}\p{N}]+"""), " ")
            .trim()
            .split(Regex("""\s+"""))
            .filter { it.length >= 3 }
    if (longWords.size >= 3) {
        val phrase = longWords.take(4)
        for (p in passages) {
            val pLower = collapseDropCapForMatch(normalizeMatchText(p.text).lowercase())
            if (phrase.all { pLower.contains(it.lowercase()) }) {
                return p.id to locateAnchorWordIndex(p.text, needle, phrase.first())
            }
        }
    }
    return null
}

private fun extractTtsHighlightWindow(
    text: String,
    startChar: Int?,
): String? {
    val clean = text.trim()
    if (clean.isEmpty()) return null
    val idx = (startChar ?: 0).coerceIn(0, clean.lastIndex)
    var winStart = idx
    while (winStart > 0 && idx - winStart < 12 && !clean[winStart - 1].isWhitespace()) winStart--
    val winEnd = minOf(clean.length, winStart + 56)
    return clean
        .substring(winStart, winEnd)
        .replace(Regex("""\s+"""), " ")
        .trim()
        .takeIf { it.length >= 3 }
}

private fun extractTtsAnchorWindow(
    text: String,
    startChar: Int?,
): String? {
    val clean = text.trim()
    if (clean.isEmpty()) return null
    val idx = (startChar ?: 0).coerceIn(0, clean.lastIndex)
    var anchorStart = idx
    while (anchorStart > 0 && idx - anchorStart < 110) {
        val prev = clean[anchorStart - 1]
        if (prev == '\n') break
        if (anchorStart >= 2 && clean[anchorStart - 2] in charArrayOf('.', '!', '?') && prev.isWhitespace()) {
            break
        }
        anchorStart--
    }
    if (anchorStart > 0 && !clean[anchorStart - 1].isWhitespace() && clean[anchorStart - 1] != '\n') {
        while (anchorStart < idx && !clean[anchorStart].isWhitespace()) anchorStart++
        while (anchorStart < clean.length && clean[anchorStart].isWhitespace()) anchorStart++
    }
    var anchorEnd = minOf(clean.length, anchorStart + 80)
    val newlinePos = clean.indexOf('\n', anchorStart)
    if (newlinePos in anchorStart until anchorEnd) {
        anchorEnd = newlinePos
    } else if (anchorEnd < clean.length) {
        while (anchorEnd > anchorStart + 20 && !clean[anchorEnd].isWhitespace()) anchorEnd--
    }
    return clean
        .substring(anchorStart, anchorEnd)
        .replace(Regex("""\s+"""), " ")
        .trim()
        .takeIf { it.length >= 4 }
}

internal data class PageStartCandidate(
    val passage: SourcePassage,
    val charOffset: Int,
    val preview: String,
)

private fun resolveEpubFallbackPassages(
    passages: List<SourcePassage>,
    chapterTitle: String?,
    pageFraction: Float,
): List<SourcePassage> {
    if (passages.isEmpty()) return emptyList()
    if (!chapterTitle.isNullOrBlank()) {
        val chapterKey = normalizeMatchText(chapterTitle).lowercase()
        val chMatches =
            passages.filter { p ->
                val sec = normalizeMatchText(p.section.orEmpty()).lowercase()
                sec.isNotEmpty() && (sec == chapterKey || sec.contains(chapterKey) || chapterKey.contains(sec))
            }
        if (chMatches.isNotEmpty()) return chMatches.take(8)
    }
    val fracIdx = (pageFraction.coerceIn(0f, 1f) * passages.lastIndex).roundToInt().coerceIn(0, passages.lastIndex)
    return passages.subList(fracIdx, minOf(passages.size, fracIdx + 6))
}

internal fun extractPageStartCandidates(
    passages: List<SourcePassage>,
    visibleText: String,
    activePageIndex: Int,
    currentPassage: SourcePassage?,
    epubFormatted: Boolean = false,
    chapterTitle: String? = null,
    pageFraction: Float = 0f,
): List<PageStartCandidate> {
    if (passages.isEmpty()) return emptyList()
    val out = mutableListOf<PageStartCandidate>()
    val cleanVisible = visibleText.trim()
    val fallbackAnchor =
        findBestVisiblePassageId(passages, cleanVisible, null)?.let { id -> passages.firstOrNull { it.id == id } }
            ?: resolveEpubFallbackPassages(passages, chapterTitle, pageFraction).firstOrNull()
    if (cleanVisible.length >= 8) {
        val blocks =
            cleanVisible
                .split(Regex("""\n{2,}|\n"""))
                .map { it.replace(Regex("""\s+"""), " ").trim() }
                .filter { it.length >= 8 && !it.all(Char::isDigit) }
        for (block in blocks.take(12)) {
            val hit = findPassageOffsetForSelection(passages, block.take(44))
            val matchedPassage = hit?.first?.let { id -> passages.firstOrNull { it.id == id } }
            val resolvedPassage = matchedPassage ?: if (epubFormatted) fallbackAnchor else null
            val offset = if (matchedPassage != null) hit.second else 0
            if (resolvedPassage != null &&
                out.none {
                    it.preview == block ||
                        (matchedPassage != null && it.passage.id == resolvedPassage.id && kotlin.math.abs(it.charOffset - offset) < 12)
                }
            ) {
                out += PageStartCandidate(resolvedPassage, offset, block)
            }
        }
    }
    if (out.isEmpty()) {
        val pool =
            if (epubFormatted) {
                resolveEpubFallbackPassages(passages, chapterTitle, pageFraction)
            } else {
                val pageMatches =
                    passages.filter { it.pageNumber != null && it.pageNumber - 1 == activePageIndex }
                if (pageMatches.isNotEmpty()) {
                    pageMatches
                } else {
                    val anchorIdx =
                        currentPassage?.let { cur -> passages.indexOfFirst { it.id == cur.id } }?.takeIf { it >= 0 }
                            ?: 0
                    passages.subList(anchorIdx, minOf(passages.size, anchorIdx + 6))
                }
            }
        pool.take(10).forEach { p ->
            val clean = p.text.replace(Regex("""\s+"""), " ").trim()
            if (clean.length >= 8) {
                out += PageStartCandidate(p, 0, clean)
            }
        }
    }
    return out
}

internal fun extractPagePreviewSamples(
    passages: List<SourcePassage>,
    visibleText: String,
    activePageIndex: Int,
    currentPassage: SourcePassage?,
    epubFormatted: Boolean = false,
    chapterTitle: String? = null,
    pageFraction: Float = 0f,
): List<String> {
    val sourceTexts =
        buildList {
            val clean = visibleText.trim()
            if (clean.length >= 16) add(clean)
            if (!epubFormatted) {
                passages
                    .filter { it.pageNumber != null && it.pageNumber - 1 == activePageIndex }
                    .take(4)
                    .forEach { add(it.text) }
            }
            if (isEmpty()) {
                val pool =
                    if (epubFormatted) {
                        resolveEpubFallbackPassages(passages, chapterTitle, pageFraction)
                    } else {
                        val idx = currentPassage?.let { cur -> passages.indexOfFirst { it.id == cur.id } }?.coerceAtLeast(0) ?: 0
                        passages.subList(idx, minOf(passages.size, idx + 4))
                    }
                pool.take(4).forEach { add(it.text) }
            }
        }
    val sentenceSplit = Regex("""(?<=[.!?])\s+|\n+""")
    return sourceTexts
        .flatMap { it.split(sentenceSplit) }
        .map { it.replace(Regex("""\s+"""), " ").trim() }
        .filter { it.length in 22..170 && !it.all(Char::isDigit) }
        .distinct()
        .take(10)
        .ifEmpty {
            sourceTexts
                .map { it.replace(Regex("""\s+"""), " ").trim().take(150) }
                .filter { it.length >= 16 }
                .distinct()
                .take(4)
        }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun TtsStartOptionsSheet(
    tts: TtsState,
    isActiveForDoc: Boolean,
    waveDocked: Boolean,
    contextLabel: String,
    candidates: List<PageStartCandidate>,
    onStartFromPage: () -> Unit,
    onStartFromCandidate: (PageStartCandidate) -> Unit,
    onTogglePlayPause: () -> Unit,
    onToggleWaveDock: () -> Unit,
    onStopTts: () -> Unit,
    onOpenVoiceSettings: () -> Unit,
    onDismiss: () -> Unit,
) {
    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
        containerColor = MaterialTheme.colorScheme.surfaceContainerLow,
    ) {
        Column(
            Modifier
                .fillMaxWidth()
                .heightIn(max = 580.dp)
                .padding(horizontal = 20.dp, vertical = 10.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text(stringResource(R.string.reader_read_aloud), style = MaterialTheme.typography.titleLarge)
                    if (contextLabel.isNotBlank()) {
                        Text(
                            contextLabel,
                            style = MaterialTheme.typography.labelMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                }
                TextButton(onClick = onDismiss) { Text(stringResource(R.string.action_close)) }
            }
            if (isActiveForDoc) {
                Text(
                    listOfNotNull(
                        tts.activeEngineLabel.takeIf { it.isNotBlank() },
                        tts.activeVoiceLabel.takeIf { it.isNotBlank() },
                        if (tts.playing) "Playing passage ${tts.passageOrdinal + 1}" else "Paused",
                    ).joinToString(" · "),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.primary,
                )
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Button(onClick = onTogglePlayPause, modifier = Modifier.weight(1f)) {
                        Text(if (tts.playing) "Pause" else "Resume", maxLines = 1)
                    }
                    OutlinedButton(onClick = onToggleWaveDock, modifier = Modifier.weight(1f)) {
                        Text(if (waveDocked) "Show controls" else "Dock wave", maxLines = 1)
                    }
                }
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedButton(onClick = onOpenVoiceSettings, modifier = Modifier.weight(1f)) {
                        Text(stringResource(R.string.reader_voices), maxLines = 1)
                    }
                    TextButton(onClick = onStopTts, modifier = Modifier.weight(1f)) {
                        Text(stringResource(R.string.reader_stop), color = MaterialTheme.colorScheme.error, maxLines = 1)
                    }
                }
                HorizontalDivider()
            } else {
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    Button(
                        onClick = onStartFromPage,
                        modifier = Modifier.weight(1f).testTag("ttsStartFromPageButton"),
                    ) {
                        Text(stringResource(R.string.reader_read_this_page), maxLines = 1)
                    }
                    OutlinedButton(onClick = onOpenVoiceSettings, modifier = Modifier.weight(1f)) {
                        Text(stringResource(R.string.reader_voices), maxLines = 1)
                    }
                }
            }
            if (candidates.isNotEmpty()) {
                Text(
                    "Start from a paragraph on this page",
                    style = MaterialTheme.typography.titleSmall,
                )
                LazyColumn(
                    Modifier.fillMaxWidth().heightIn(max = 260.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    items(candidates) { candidate ->
                        Surface(
                            shape = RoundedCornerShape(12.dp),
                            color = MaterialTheme.colorScheme.surfaceContainer,
                            modifier =
                                Modifier
                                    .fillMaxWidth()
                                    .clip(RoundedCornerShape(12.dp))
                                    .clickable { onStartFromCandidate(candidate) },
                        ) {
                            Text(
                                text = candidate.preview,
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurface,
                                maxLines = 2,
                                overflow = TextOverflow.Ellipsis,
                                modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp),
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun TtsWaveBars(
    playing: Boolean,
    modifier: Modifier = Modifier,
) {
    val tint = if (playing) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant
    val phase =
        if (playing) {
            val transition = rememberInfiniteTransition(label = "ttsWave")
            val animated by transition.animateFloat(
                initialValue = 0f,
                targetValue = (2.0 * Math.PI).toFloat(),
                animationSpec =
                    infiniteRepeatable(
                        animation = tween(durationMillis = 1050, easing = LinearEasing),
                        repeatMode = RepeatMode.Restart,
                    ),
                label = "ttsWavePhase",
            )
            animated
        } else {
            0f
        }
    Canvas(modifier.size(width = 24.dp, height = 18.dp)) {
        val barCount = 5
        val gap = size.width / (barCount * 2f)
        val barW = gap * 1.1f
        for (i in 0 until barCount) {
            val frac =
                if (playing) {
                    val v = kotlin.math.sin(phase.toDouble() + i * 0.9) * 0.38 + 0.58
                    v.toFloat().coerceIn(0.24f, 1.0f)
                } else {
                    if (i % 2 == 0) 0.28f else 0.44f
                }
            val barH = size.height * frac
            val left = i * (barW + gap * 0.9f)
            val top = (size.height - barH) / 2f
            drawRoundRect(
                color = tint,
                topLeft = Offset(left, top),
                size =
                    androidx.compose.ui.geometry
                        .Size(barW, barH),
                cornerRadius =
                    androidx.compose.ui.geometry
                        .CornerRadius(barW, barW),
            )
        }
    }
}

@Composable
private fun TtsMiniPanel(
    tts: TtsState,
    waveDocked: Boolean,
    onToggleWaveDock: () -> Unit,
    onTogglePlayPause: () -> Unit,
    onPrev: () -> Unit,
    onNext: () -> Unit,
    onCycleSpeed: () -> Unit,
    onToggleProfile: () -> Unit,
    onOpenSettings: () -> Unit,
    onClose: () -> Unit,
) {
    val profile = NarrationProfile.fromId(tts.narrationProfileId)
    val voicePart =
        tts.activeVoiceLabel
            .takeIf { it.isNotBlank() }
            ?: tts.activeVoiceId
                ?.substringAfter('_')
                ?.replaceFirstChar { it.uppercase() }
    val headline =
        listOfNotNull(
            tts.activeEngineLabel.takeIf { it.isNotBlank() },
            voicePart,
        ).joinToString(" · ").ifBlank { "Natural Narration" }
    val statusLine =
        tts.error
            ?: tts.thermalNotice
            ?: tts.fallbackNotice
            ?: if (tts.preparing) {
                "Loading ${tts.activeEngineLabel}…"
            } else {
                val stateLabel = if (tts.playing) "Reading" else "Paused"
                "$stateLabel · Passage ${tts.passageOrdinal + 1} of ${tts.totalPassages.coerceAtLeast(1)}"
            }
    val progress =
        if (tts.totalPassages > 0) {
            ((tts.passageOrdinal + 1).toFloat() / tts.totalPassages.toFloat()).coerceIn(0f, 1f)
        } else {
            0f
        }

    if (waveDocked) {
        Surface(
            shape = RoundedCornerShape(16.dp),
            tonalElevation = 3.dp,
            color = MaterialTheme.colorScheme.surfaceContainer,
            modifier =
                Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 12.dp, vertical = 4.dp)
                    .testTag("ttsWaveDock"),
        ) {
            Row(
                Modifier
                    .fillMaxWidth()
                    .clickable(onClick = onToggleWaveDock)
                    .padding(horizontal = 12.dp, vertical = 4.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                TtsWaveBars(playing = tts.playing)
                Spacer(Modifier.width(2.dp))
                Text(
                    text =
                        listOfNotNull(
                            voicePart ?: tts.activeEngineLabel.takeIf { it.isNotBlank() },
                            "P${tts.passageOrdinal + 1}/${tts.totalPassages.coerceAtLeast(1)}",
                            formatSpeedLabel(tts.speed),
                        ).joinToString(" · "),
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.onSurface,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f),
                )
                FilledTonalIconButton(
                    onClick = onTogglePlayPause,
                    modifier = Modifier.size(34.dp).testTag("ttsPlayPause"),
                ) {
                    if (tts.playing) {
                        PauseIcon()
                    } else {
                        Icon(Icons.Default.PlayArrow, "Play", modifier = Modifier.size(18.dp))
                    }
                }
                IconButton(onClick = onToggleWaveDock, modifier = Modifier.size(32.dp)) {
                    Icon(Icons.Default.KeyboardArrowUp, "Expand controls", modifier = Modifier.size(18.dp))
                }
                IconButton(
                    onClick = onClose,
                    modifier = Modifier.size(32.dp).testTag("ttsClose"),
                ) {
                    Icon(Icons.Default.Close, "Stop speech", modifier = Modifier.size(18.dp))
                }
            }
        }
        return
    }

    Surface(
        shape = RoundedCornerShape(18.dp),
        tonalElevation = 3.dp,
        color = MaterialTheme.colorScheme.surfaceContainer,
        modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 4.dp).testTag("ttsMiniPanel"),
    ) {
        Column(
            Modifier.fillMaxWidth().padding(horizontal = 14.dp, vertical = 8.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            Row(
                Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                TtsWaveBars(playing = tts.playing)
                Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(1.dp)) {
                    Text(
                        text = headline,
                        style = MaterialTheme.typography.titleSmall,
                        color = MaterialTheme.colorScheme.primary,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    Text(
                        text = statusLine,
                        style = MaterialTheme.typography.bodySmall,
                        color =
                            if (tts.error != null) {
                                MaterialTheme.colorScheme.error
                            } else {
                                MaterialTheme.colorScheme.onSurfaceVariant
                            },
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
                IconButton(
                    onClick = onToggleWaveDock,
                    modifier = Modifier.size(34.dp).testTag("ttsMinimizeWave"),
                ) {
                    Icon(Icons.Default.KeyboardArrowDown, "Minimize to audio wave", modifier = Modifier.size(20.dp))
                }
                IconButton(
                    onClick = onOpenSettings,
                    modifier = Modifier.size(34.dp).testTag("ttsSettingsButton"),
                ) {
                    Icon(Icons.Default.Settings, "Voice settings", modifier = Modifier.size(19.dp))
                }
                IconButton(
                    onClick = onClose,
                    modifier = Modifier.size(34.dp).testTag("ttsClose"),
                ) {
                    Icon(Icons.Default.Close, "Stop speech", modifier = Modifier.size(19.dp))
                }
            }

            if (tts.preparing) {
                LinearProgressIndicator(modifier = Modifier.fillMaxWidth().height(3.dp).clip(CircleShape))
            } else {
                LinearProgressIndicator(
                    progress = { progress },
                    modifier = Modifier.fillMaxWidth().height(3.dp).clip(CircleShape),
                )
            }

            Row(
                Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                Surface(
                    shape = CircleShape,
                    color = MaterialTheme.colorScheme.surfaceContainerHigh,
                    modifier = Modifier.clip(CircleShape).clickable(onClick = onCycleSpeed),
                ) {
                    Text(
                        formatSpeedLabel(tts.speed),
                        Modifier.padding(horizontal = 12.dp, vertical = 6.dp),
                        style = MaterialTheme.typography.labelLarge,
                        color = MaterialTheme.colorScheme.onSurface,
                    )
                }

                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    IconButton(
                        onClick = onPrev,
                        enabled = tts.passageOrdinal > 0,
                        modifier = Modifier.size(38.dp),
                    ) {
                        Icon(Icons.AutoMirrored.Filled.KeyboardArrowLeft, "Previous spoken passage")
                    }
                    FilledTonalIconButton(
                        onClick = onTogglePlayPause,
                        modifier = Modifier.size(width = 54.dp, height = 36.dp).testTag("ttsPlayPause"),
                    ) {
                        if (tts.playing) {
                            PauseIcon()
                        } else {
                            Icon(Icons.Default.PlayArrow, "Play")
                        }
                    }
                    IconButton(
                        onClick = onNext,
                        enabled = tts.passageOrdinal + 1 < tts.totalPassages,
                        modifier = Modifier.size(38.dp),
                    ) {
                        Icon(Icons.AutoMirrored.Filled.KeyboardArrowRight, "Next spoken passage")
                    }
                }

                Surface(
                    shape = CircleShape,
                    color = MaterialTheme.colorScheme.secondaryContainer,
                    modifier = Modifier.clip(CircleShape).clickable(onClick = onToggleProfile).testTag("ttsProfileQuickToggle"),
                ) {
                    Text(
                        if (profile == NarrationProfile.NATURAL_READING) "Natural" else "Audiobook",
                        Modifier.padding(horizontal = 12.dp, vertical = 6.dp),
                        style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.onSecondaryContainer,
                        maxLines = 1,
                    )
                }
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
