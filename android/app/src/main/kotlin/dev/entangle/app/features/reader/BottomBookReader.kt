package dev.entangle.app.features.reader

import android.util.LruCache
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.calculatePan
import androidx.compose.foundation.gestures.calculateZoom
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.detectVerticalDragGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowLeft
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material.icons.filled.KeyboardArrowUp
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import dev.entangle.app.R
import dev.entangle.app.data.DocumentPreview
import dev.entangle.app.data.loadDocumentPreview
import dev.entangle.app.domain.BottomReaderDetent
import dev.entangle.app.domain.BottomReaderState
import dev.entangle.app.domain.LibraryDocument
import dev.entangle.app.domain.ReadingSettings
import dev.entangle.app.domain.SourcePassage
import dev.entangle.app.ui.rememberEntangleHaptics
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.launch

private val bottomPdfPageCache =
    object : LruCache<String, DocumentPreview>(18) {
        override fun sizeOf(
            key: String,
            value: DocumentPreview,
        ): Int = 1
    }

/**
 * Expandable/contractible parallel bottom-sheet reader for connected books and citations.
 * Swiping down contracts cleanly to a persistent mini dock ([BottomReaderDetent.PEEK]) so the user can
 * keep reading the primary book above and swipe back up anytime; only the explicit Close button dismisses it.
 */
@Composable
internal fun BottomBookReaderDock(
    state: BottomReaderState,
    settings: ReadingSettings,
    onDetentChange: (BottomReaderDetent) -> Unit,
    onCurrentIndexChange: (Int) -> Unit,
    onBack: () -> Unit,
    onConnections: (SourcePassage) -> Unit,
    onFullscreen: () -> Unit,
    onClose: () -> Unit,
    modifier: Modifier = Modifier,
    loadPdfPage: suspend (LibraryDocument, Int, Int) -> DocumentPreview = { doc, pageIndex, width ->
        loadDocumentPreview(doc, pageIndex, targetWidth = width)
    },
) {
    val haptics = rememberEntangleHaptics(settings.hapticsEnabled)
    val scope = rememberCoroutineScope()
    val current = state.currentPassage
    val listState = rememberLazyListState()
    val doc = state.document
    val isPdf = doc?.mediaType == "application/pdf"
    var originalPage by rememberSaveable(doc?.id) { mutableStateOf(isPdf && settings.originalPdf) }
    var activePdfPage by remember(doc?.id, current?.pageNumber) {
        mutableIntStateOf(((current?.pageNumber ?: 1) - 1).coerceAtLeast(0))
    }
    var pdfTotalPages by remember(doc?.id) { mutableIntStateOf(1) }

    LaunchedEffect(state.passages.size, state.currentIndex, originalPage) {
        if (!originalPage && state.passages.isNotEmpty() && state.currentIndex in state.passages.indices) {
            listState.scrollToItem(state.currentIndex)
        }
    }
    LaunchedEffect(listState, state.passages.size, originalPage) {
        if (!originalPage) {
            snapshotFlow { listState.firstVisibleItemIndex }
                .distinctUntilChanged()
                .collect { idx ->
                    if (idx in state.passages.indices && idx != state.currentIndex) {
                        onCurrentIndexChange(idx)
                    }
                }
        }
    }

    BoxWithConstraints(modifier.fillMaxSize()) {
        val peekHeight = 72.dp
        val halfHeight = (maxHeight * 0.56f).coerceAtLeast(240.dp)
        val expandedHeight = (maxHeight * 0.90f).coerceAtLeast(320.dp)
        val targetHeight =
            when (state.detent) {
                BottomReaderDetent.PEEK -> peekHeight
                BottomReaderDetent.HALF -> halfHeight
                BottomReaderDetent.EXPANDED -> expandedHeight
            }
        val animatedHeight by animateDpAsState(targetHeight, animationSpec = tween(220), label = "bottomReaderHeight")
        var accumulatedDrag by remember { mutableFloatStateOf(0f) }

        Surface(
            shape = RoundedCornerShape(topStart = 20.dp, topEnd = 20.dp),
            tonalElevation = 6.dp,
            shadowElevation = 12.dp,
            color = MaterialTheme.colorScheme.surface,
            modifier =
                Modifier
                    .align(Alignment.BottomCenter)
                    .fillMaxWidth()
                    .height(animatedHeight)
                    .testTag("referenceReader"),
        ) {
            Column(Modifier.fillMaxSize()) {
                // Drag handle & persistent mini header (never closes on swipe down!)
                Column(
                    Modifier
                        .fillMaxWidth()
                        .background(MaterialTheme.colorScheme.surfaceContainerLow)
                        .pointerInput(state.detent) {
                            detectVerticalDragGestures(
                                onDragStart = { accumulatedDrag = 0f },
                                onVerticalDrag = { _, dragAmount ->
                                    accumulatedDrag += dragAmount
                                },
                                onDragEnd = {
                                    when {
                                        accumulatedDrag < -48f -> {
                                            val next =
                                                when (state.detent) {
                                                    BottomReaderDetent.PEEK -> BottomReaderDetent.HALF
                                                    BottomReaderDetent.HALF -> BottomReaderDetent.EXPANDED
                                                    BottomReaderDetent.EXPANDED -> BottomReaderDetent.EXPANDED
                                                }
                                            if (next != state.detent) {
                                                haptics.confirm()
                                                onDetentChange(next)
                                            }
                                        }
                                        accumulatedDrag > 48f -> {
                                            val next =
                                                when (state.detent) {
                                                    BottomReaderDetent.EXPANDED -> BottomReaderDetent.HALF
                                                    BottomReaderDetent.HALF -> BottomReaderDetent.PEEK
                                                    BottomReaderDetent.PEEK -> BottomReaderDetent.PEEK
                                                }
                                            if (next != state.detent) {
                                                haptics.confirm()
                                                onDetentChange(next)
                                            }
                                        }
                                    }
                                    accumulatedDrag = 0f
                                },
                            )
                        }.clickable(enabled = state.detent == BottomReaderDetent.PEEK) {
                            haptics.tap()
                            onDetentChange(BottomReaderDetent.HALF)
                        },
                    horizontalAlignment = Alignment.CenterHorizontally,
                ) {
                    Box(
                        Modifier
                            .padding(top = 8.dp, bottom = 4.dp)
                            .size(width = 36.dp, height = 4.dp)
                            .clip(CircleShape)
                            .background(MaterialTheme.colorScheme.outlineVariant),
                    )
                    Row(
                        Modifier.fillMaxWidth().padding(horizontal = 6.dp, vertical = 2.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        if (state.detent != BottomReaderDetent.PEEK && state.returnPanel != null) {
                            IconButton(
                                onClick = {
                                    haptics.tap()
                                    onBack()
                                },
                                modifier = Modifier.testTag("referenceBack"),
                            ) {
                                Icon(Icons.AutoMirrored.Filled.ArrowBack, "Back to connections")
                            }
                        } else {
                            IconButton(
                                onClick = {
                                    haptics.tap()
                                    val next =
                                        when (state.detent) {
                                            BottomReaderDetent.PEEK -> BottomReaderDetent.HALF
                                            BottomReaderDetent.HALF -> BottomReaderDetent.EXPANDED
                                            BottomReaderDetent.EXPANDED -> BottomReaderDetent.HALF
                                        }
                                    onDetentChange(next)
                                },
                            ) {
                                Icon(
                                    if (state.detent == BottomReaderDetent.EXPANDED) {
                                        Icons.Default.KeyboardArrowDown
                                    } else {
                                        Icons.Default.KeyboardArrowUp
                                    },
                                    contentDescription = "Resize bottom reader",
                                )
                            }
                        }
                        Column(Modifier.weight(1f)) {
                            Text(
                                current?.documentTitle ?: doc?.title ?: "Connected book",
                                style = MaterialTheme.typography.titleSmall,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                            val loc =
                                if (originalPage && isPdf) {
                                    "PDF Page ${activePdfPage + 1} of ${pdfTotalPages.coerceAtLeast(1)}"
                                } else {
                                    listOfNotNull(
                                        current?.pageNumber?.let { "Page $it" },
                                        "Passage ${(current?.ordinal ?: state.currentIndex) + 1} of ${state.passages.size.coerceAtLeast(
                                            1,
                                        )}",
                                    ).joinToString(" · ")
                                }
                            Text(
                                if (state.detent == BottomReaderDetent.PEEK) "Swipe up to resume · $loc" else loc,
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.primary,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                        IconButton(
                            onClick = {
                                haptics.confirm()
                                onFullscreen()
                            },
                            enabled = doc != null && current != null,
                            modifier = Modifier.testTag("referenceFullscreen"),
                        ) {
                            Icon(painterResource(R.drawable.ic_fullscreen), "Open full screen")
                        }
                        IconButton(
                            onClick = {
                                haptics.tap()
                                onClose()
                            },
                            modifier = Modifier.testTag("closeBottomReader"),
                        ) {
                            Icon(Icons.Default.Close, "Close bottom reader")
                        }
                    }
                }

                if (state.detent != BottomReaderDetent.PEEK) {
                    HorizontalDivider()

                    Box(Modifier.weight(1f).fillMaxWidth()) {
                        if (originalPage && isPdf) {
                            BottomReaderPdfPages(
                                document = doc,
                                initialPage = ((current?.pageNumber ?: 1) - 1).coerceAtLeast(0),
                                currentPage = activePdfPage,
                                onPageChanged = { pageIdx, total ->
                                    activePdfPage = pageIdx
                                    pdfTotalPages = total
                                    val match = state.passages.indexOfFirst { (it.pageNumber ?: 0) == pageIdx + 1 }
                                    if (match >= 0 && match != state.currentIndex) {
                                        onCurrentIndexChange(match)
                                    }
                                },
                                haptics = haptics,
                                loadPdfPage = loadPdfPage,
                            )
                        } else {
                            LazyColumn(
                                state = listState,
                                modifier = Modifier.fillMaxSize(),
                                contentPadding = PaddingValues(horizontal = 18.dp, vertical = 14.dp),
                                verticalArrangement = Arrangement.spacedBy(14.dp),
                            ) {
                                itemsIndexed(state.passages, key = { _, item -> item.id }) { idx, item ->
                                    val isCurrent = idx == state.currentIndex
                                    Surface(
                                        shape = RoundedCornerShape(10.dp),
                                        color =
                                            if (isCurrent) {
                                                MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.25f)
                                            } else {
                                                MaterialTheme.colorScheme.surface
                                            },
                                        modifier = Modifier.fillMaxWidth(),
                                    ) {
                                        SelectionContainer {
                                            Text(
                                                item.text,
                                                Modifier.padding(8.dp).testTag("sheetPassage-${item.id}"),
                                                fontFamily = if (settings.serif) FontFamily.Serif else FontFamily.SansSerif,
                                                fontSize = settings.fontSize.sp,
                                                lineHeight = (settings.fontSize * settings.lineSpacing).sp,
                                            )
                                        }
                                    }
                                }
                            }
                        }
                        if (state.loading) {
                            CircularProgressIndicator(Modifier.align(Alignment.TopEnd).padding(12.dp).size(18.dp), strokeWidth = 2.dp)
                        }
                    }

                    state.error?.let { msg ->
                        Text(
                            msg,
                            Modifier.padding(horizontal = 16.dp, vertical = 4.dp),
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.error,
                        )
                    }

                    HorizontalDivider()
                    Row(
                        Modifier.fillMaxWidth().padding(horizontal = 4.dp),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        IconButton(
                            onClick = {
                                haptics.tap()
                                if (originalPage && isPdf) {
                                    activePdfPage = (activePdfPage - 1).coerceAtLeast(0)
                                } else {
                                    val prev = (state.currentIndex - 1).coerceAtLeast(0)
                                    onCurrentIndexChange(prev)
                                    scope.launch { listState.animateScrollToItem(prev) }
                                }
                            },
                            enabled = if (originalPage && isPdf) activePdfPage > 0 else state.currentIndex > 0,
                            modifier = Modifier.testTag("sheetPreviousPassage"),
                        ) { Icon(Icons.AutoMirrored.Filled.KeyboardArrowLeft, "Previous page") }

                        if (isPdf) {
                            TextButton(onClick = {
                                haptics.tap()
                                originalPage = !originalPage
                            }) {
                                Text(if (originalPage) "Book text" else "Original PDF")
                            }
                        }

                        TextButton(
                            onClick = {
                                current?.let { p ->
                                    haptics.tap()
                                    onConnections(p)
                                }
                            },
                            enabled = current != null && !state.loading,
                            modifier = Modifier.testTag("sheetConnections"),
                        ) { Text("Connections") }

                        IconButton(
                            onClick = {
                                haptics.tap()
                                if (originalPage && isPdf) {
                                    activePdfPage = (activePdfPage + 1).coerceAtMost((pdfTotalPages - 1).coerceAtLeast(0))
                                } else {
                                    val next = (state.currentIndex + 1).coerceAtMost(state.passages.lastIndex.coerceAtLeast(0))
                                    onCurrentIndexChange(next)
                                    scope.launch { listState.animateScrollToItem(next) }
                                }
                            },
                            enabled =
                                if (originalPage && isPdf) {
                                    activePdfPage + 1 < pdfTotalPages
                                } else {
                                    state.currentIndex + 1 < state.passages.size
                                },
                            modifier = Modifier.testTag("sheetNextPassage"),
                        ) { Icon(Icons.AutoMirrored.Filled.KeyboardArrowRight, "Next page") }
                    }
                }
            }
        }
    }
}

@Composable
private fun BottomReaderPdfPages(
    document: LibraryDocument,
    initialPage: Int,
    currentPage: Int,
    onPageChanged: (Int, Int) -> Unit,
    haptics: dev.entangle.app.ui.EntangleHaptics,
    loadPdfPage: suspend (LibraryDocument, Int, Int) -> DocumentPreview,
) {
    var totalPages by remember(document.id, document.cachedLocally) { mutableIntStateOf(1) }
    var scale by remember(document.id) { mutableFloatStateOf(1f) }
    var pan by remember(document.id) { mutableStateOf(Offset.Zero) }
    var viewport by remember { mutableStateOf(IntSize.Zero) }
    val pdfListState = rememberLazyListState()

    LaunchedEffect(document.id, document.cachedLocally) {
        val meta =
            runCatching { loadPdfPage(document, initialPage.coerceAtLeast(0), 400) }.getOrNull()
        totalPages = (meta?.pageCount ?: 1).coerceAtLeast(1)
        val clamped = initialPage.coerceIn(0, totalPages - 1)
        pdfListState.scrollToItem(clamped)
        onPageChanged(clamped, totalPages)
    }

    LaunchedEffect(currentPage, totalPages) {
        if (totalPages > 1 && currentPage in 0 until totalPages && pdfListState.firstVisibleItemIndex != currentPage) {
            pdfListState.animateScrollToItem(currentPage)
        }
    }

    LaunchedEffect(pdfListState, totalPages) {
        snapshotFlow { pdfListState.firstVisibleItemIndex }
            .distinctUntilChanged()
            .collect { visible ->
                if (visible in 0 until totalPages) {
                    onPageChanged(visible, totalPages)
                }
            }
    }

    fun clampPan(
        candidate: Offset,
        zoom: Float,
    ): Offset {
        if (zoom <= 1.02f || viewport == IntSize.Zero) return Offset.Zero
        val maxX = viewport.width * (zoom - 1f) / 2f
        val maxY = viewport.height * (zoom - 1f) / 2f
        return Offset(candidate.x.coerceIn(-maxX, maxX), candidate.y.coerceIn(-maxY, maxY))
    }

    Box(
        Modifier
            .fillMaxSize()
            .clipToBounds()
            .onSizeChanged { viewport = it }
            .pointerInput(document.id) {
                detectTapGestures(
                    onDoubleTap = { tap ->
                        haptics.tap()
                        if (scale > 1.2f) {
                            scale = 1f
                            pan = Offset.Zero
                        } else {
                            scale = 2.3f
                            val center = Offset(viewport.width / 2f, viewport.height / 2f)
                            pan = clampPan((center - tap) * 1.3f, scale)
                        }
                    },
                )
            }.pointerInput(document.id) {
                awaitEachGesture {
                    awaitFirstDown(requireUnconsumed = false)
                    do {
                        val event = awaitPointerEvent()
                        val zoomChange = event.calculateZoom()
                        val panChange = event.calculatePan()
                        val pointers = event.changes.count { it.pressed }
                        if (pointers >= 2 || zoomChange != 1f) {
                            val nextScale = (scale * zoomChange).coerceIn(1f, 4f)
                            val nextPan = clampPan(pan * (nextScale / scale) + panChange, nextScale)
                            scale = nextScale
                            pan = nextPan
                            event.changes.forEach { it.consume() }
                        } else if (scale > 1.02f && panChange != Offset.Zero) {
                            pan = clampPan(pan + panChange, scale)
                            event.changes.forEach { it.consume() }
                        }
                    } while (event.changes.any { it.pressed })
                }
            },
    ) {
        LazyColumn(
            state = pdfListState,
            userScrollEnabled = scale <= 1.02f,
            modifier =
                Modifier.fillMaxSize().graphicsLayer {
                    scaleX = scale
                    scaleY = scale
                    translationX = pan.x
                    translationY = pan.y
                },
            contentPadding = PaddingValues(horizontal = 8.dp, vertical = 10.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            itemsIndexed(List(totalPages) { it }, key = { _, page -> page }) { _, pageIdx ->
                BottomReaderSinglePdfPage(document, pageIdx, loadPdfPage)
            }
        }
        Row(
            Modifier
                .align(Alignment.BottomEnd)
                .padding(10.dp),
            horizontalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            if (scale > 1.05f) {
                Surface(
                    shape = RoundedCornerShape(14.dp),
                    color = Color(0xCC181A18),
                    modifier =
                        Modifier.clip(RoundedCornerShape(14.dp)).clickable {
                            haptics.tap()
                            scale = 1f
                            pan = Offset.Zero
                        },
                ) {
                    Text(
                        "${"%.1f".format(scale)}x · Reset",
                        Modifier.padding(horizontal = 10.dp, vertical = 5.dp),
                        style = MaterialTheme.typography.labelSmall,
                        color = Color.White,
                    )
                }
            }
        }
    }
}

@Composable
private fun BottomReaderSinglePdfPage(
    document: LibraryDocument,
    pageIndex: Int,
    loadPdfPage: suspend (LibraryDocument, Int, Int) -> DocumentPreview,
) {
    val cacheKey = "${document.id}#${document.cachedLocally}#$pageIndex"
    var preview by remember(cacheKey) { mutableStateOf(bottomPdfPageCache.get(cacheKey)) }
    LaunchedEffect(cacheKey) {
        if (preview == null) {
            preview =
                try {
                    loadPdfPage(document, pageIndex, 1400).also {
                        bottomPdfPageCache.put(cacheKey, it)
                    }
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (_: Exception) {
                    DocumentPreview(message = "Could not display page ${pageIndex + 1}.")
                }
        }
    }
    Surface(
        shape = RoundedCornerShape(6.dp),
        shadowElevation = 2.dp,
        color = Color.White,
        modifier = Modifier.fillMaxWidth(),
    ) {
        val result = preview
        when {
            result == null ->
                Box(
                    Modifier.fillMaxWidth().aspectRatio(0.75f),
                    contentAlignment = Alignment.Center,
                ) { CircularProgressIndicator(Modifier.size(24.dp)) }
            result.bitmap != null ->
                Image(
                    bitmap = result.bitmap.asImageBitmap(),
                    contentDescription = "Original PDF page ${pageIndex + 1}",
                    contentScale = ContentScale.FillWidth,
                    modifier = Modifier.fillMaxWidth(),
                )
            else ->
                Box(
                    Modifier.fillMaxWidth().padding(20.dp),
                    contentAlignment = Alignment.Center,
                ) { Text(result.message.orEmpty(), color = Color.DarkGray) }
        }
    }
}
