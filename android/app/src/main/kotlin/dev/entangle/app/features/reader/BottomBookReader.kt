package dev.entangle.app.features.reader

import android.util.LruCache
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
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
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowLeft
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material.icons.filled.KeyboardArrowUp
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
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
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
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
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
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
import kotlinx.coroutines.launch
import java.io.IOException

internal val bottomReaderDockHeight = 72.dp

private val bottomPdfPageCache =
    object : LruCache<Triple<String, String?, Int>, DocumentPreview>(20 * 1024 * 1024) {
        override fun sizeOf(
            key: Triple<String, String?, Int>,
            value: DocumentPreview,
        ): Int = value.bitmap?.allocationByteCount ?: 0
    }

internal fun clearBottomReaderPageCache() = bottomPdfPageCache.evictAll()

@Composable
internal fun BottomBookReaderDock(
    state: BottomReaderState,
    settings: ReadingSettings,
    onDetentChange: (BottomReaderDetent) -> Unit,
    onCurrentIndexChange: (Int) -> Unit,
    onPdfPageChanged: (Int) -> Unit,
    onBack: () -> Unit,
    onConnections: (SourcePassage) -> Unit,
    onClose: () -> Unit,
    modifier: Modifier = Modifier,
    dockMaxWidth: Dp = Dp.Unspecified,
    loadPdfPage: suspend (LibraryDocument, Int, Int) -> DocumentPreview = { doc, page, width ->
        loadDocumentPreview(doc, page, targetWidth = width)
    },
) {
    val document = state.document
    val isPdf = document?.isPdf == true
    val visible = state.detent != BottomReaderDetent.PEEK
    val haptics = rememberEntangleHaptics(settings.hapticsEnabled)
    val scope = rememberCoroutineScope()
    // Keep the two lists and zoom state in composition while the dock is collapsed.
    val pdfList = rememberLazyListState(state.pdfPageIndex)
    val textList = rememberLazyListState(state.currentIndex)
    var zoom by rememberSaveable { mutableFloatStateOf(1f) }
    var panX by rememberSaveable { mutableFloatStateOf(0f) }
    var panY by rememberSaveable { mutableFloatStateOf(0f) }
    var totalPages by remember(document?.id, document?.remoteEtag) { mutableIntStateOf(0) }
    var openingError by remember(document?.id, document?.remoteEtag) { mutableStateOf<String?>(null) }
    var attempt by remember { mutableIntStateOf(0) }
    var jumpOpen by rememberSaveable { mutableStateOf(false) }
    val pdfVisible = isPdf && totalPages > 0 && openingError == null
    val position = if (isPdf) state.pdfPageIndex else state.currentIndex
    val count =
        when {
            pdfVisible -> totalPages
            isPdf -> maxOf(state.indexedPdfPageCount, position + 1)
            else -> document?.indexedPassages ?: 0
        }
    val selectPdfPage by rememberUpdatedState(onPdfPageChanged)
    val selectTextPassage by rememberUpdatedState(onCurrentIndexChange)
    val textPassages = remember(state.passages) { state.passages.associateBy { it.ordinal } }
    val current =
        state.currentPassage ?: state.openedPassage?.takeIf {
            document == null || (isPdf && it.pageNumber == state.pdfPageIndex + 1)
        }

    LaunchedEffect(document?.id, document?.remoteEtag, document?.localPath, visible, attempt) {
        if (document?.isPdf != true || !visible || totalPages > 0) return@LaunchedEffect
        openingError = null
        try {
            val page = getBottomPdfPage(document, state.pdfPageIndex, loadPdfPage)
            if (pdfList.firstVisibleItemIndex != page.pageIndex) pdfList.requestScrollToItem(page.pageIndex)
            totalPages = page.pageCount
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (error: Exception) {
            openingError = error.message ?: "Could not open the original PDF."
        }
    }

    LaunchedEffect(pdfVisible, visible, document?.id) {
        if (pdfVisible && visible) {
            snapshotFlow { pdfList.firstVisibleItemIndex.takeIf { pdfList.layoutInfo.totalItemsCount > 0 } }
                .collect { index -> if (index != null) selectPdfPage(index) }
        }
    }

    LaunchedEffect(isPdf, visible, document?.id, count) {
        if (!isPdf && visible && count > 0) {
            snapshotFlow { textList.firstVisibleItemIndex.takeIf { textList.layoutInfo.totalItemsCount > 0 } }
                .collect { index -> if (index != null) selectTextPassage(index) }
        }
    }

    fun navigateTo(index: Int) {
        if (index !in 0 until count || index == position) return
        if (isPdf) {
            if (pdfVisible) scope.launch { pdfList.scrollToItem(index) } else onPdfPageChanged(index)
        } else {
            scope.launch { textList.scrollToItem(index) }
        }
    }

    BoxWithConstraints(modifier.fillMaxSize()) {
        val targetHeight =
            when (state.detent) {
                BottomReaderDetent.PEEK -> bottomReaderDockHeight
                BottomReaderDetent.HALF -> (maxHeight * 0.57f).coerceAtLeast(minOf(maxHeight, 224.dp))
                BottomReaderDetent.EXPANDED -> maxHeight * 0.94f
            }.coerceAtMost(maxHeight)
        val height by animateDpAsState(targetHeight, label = "Connected reader height")
        val dockWidth = if (dockMaxWidth == Dp.Unspecified) Modifier else Modifier.widthIn(max = dockMaxWidth)
        Surface(
            shape = RoundedCornerShape(topStart = 20.dp, topEnd = 20.dp),
            tonalElevation = 6.dp,
            shadowElevation = 8.dp,
            modifier =
                Modifier
                    .align(Alignment.BottomCenter)
                    .then(dockWidth)
                    .fillMaxWidth()
                    .height(height)
                    .testTag("referenceReader"),
        ) {
            Column(Modifier.fillMaxSize()) {
                Column(
                    Modifier
                        .fillMaxWidth()
                        .background(MaterialTheme.colorScheme.surfaceContainerLow)
                        .pointerInput(state.detent) {
                            var distance = 0f
                            detectVerticalDragGestures(
                                onDragStart = { distance = 0f },
                                onVerticalDrag = { _, delta -> distance += delta },
                                onDragEnd = {
                                    if (distance < -40.dp.toPx()) {
                                        onDetentChange(
                                            if (state.detent == BottomReaderDetent.PEEK) {
                                                BottomReaderDetent.HALF
                                            } else {
                                                BottomReaderDetent.EXPANDED
                                            },
                                        )
                                    } else if (distance > 40.dp.toPx()) {
                                        onDetentChange(
                                            if (state.detent == BottomReaderDetent.EXPANDED) {
                                                BottomReaderDetent.HALF
                                            } else {
                                                BottomReaderDetent.PEEK
                                            },
                                        )
                                    }
                                },
                            )
                        },
                    horizontalAlignment = Alignment.CenterHorizontally,
                ) {
                    Box(
                        Modifier
                            .padding(
                                top = 8.dp,
                                bottom = 3.dp,
                            ).size(36.dp, 4.dp)
                            .background(MaterialTheme.colorScheme.outline, CircleShape),
                    )
                    Row(
                        Modifier.fillMaxWidth().padding(horizontal = 4.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        if (visible && state.returnPanel != null) {
                            IconButton(onClick = onBack, modifier = Modifier.testTag("referenceBack")) {
                                Icon(Icons.AutoMirrored.Filled.ArrowBack, "Back to connections")
                            }
                        }
                        Column(Modifier.weight(1f).padding(start = 12.dp)) {
                            Text(
                                document?.title ?: state.openedPassage?.documentTitle.orEmpty(),
                                style = MaterialTheme.typography.titleSmall,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                            val location =
                                when {
                                    isPdf && totalPages > 0 -> "PDF page ${position + 1} of $totalPages"
                                    isPdf -> "PDF page ${position + 1}"
                                    count > 0 -> "Passage ${position + 1} of $count"
                                    else ->
                                        state.openedPassage
                                            ?.pageNumber
                                            ?.let { "Page $it" }
                                            .orEmpty()
                                }
                            Text(
                                location,
                                style = MaterialTheme.typography.labelMedium,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                        if (state.detent == BottomReaderDetent.HALF) {
                            IconButton(
                                onClick = { onDetentChange(BottomReaderDetent.EXPANDED) },
                                modifier = Modifier.testTag("referenceFullscreen"),
                            ) {
                                Icon(painterResource(R.drawable.ic_fullscreen), "Expand connected book")
                            }
                        }
                        IconButton(
                            onClick = {
                                haptics.tap()
                                onDetentChange(if (visible) BottomReaderDetent.PEEK else BottomReaderDetent.HALF)
                            },
                            modifier = Modifier.testTag("toggleBottomReader"),
                        ) {
                            if (visible) {
                                Icon(Icons.Default.KeyboardArrowDown, "Collapse bottom reader")
                            } else {
                                Icon(Icons.Default.KeyboardArrowUp, "Expand bottom reader")
                            }
                        }
                        IconButton(onClick = onClose, modifier = Modifier.testTag("closeBottomReader")) {
                            Icon(Icons.Default.Close, "Close bottom reader")
                        }
                    }
                }

                if (visible) {
                    HorizontalDivider()
                    Box(Modifier.weight(1f).fillMaxWidth()) {
                        when {
                            openingError != null || (document == null && !state.loading) -> {
                                LazyColumn(Modifier.fillMaxSize()) {
                                    item {
                                        IndexedDockPage(
                                            passages = state.passages,
                                            settings = settings,
                                            message = openingError ?: state.error.orEmpty(),
                                            retry = if (isPdf) ({ attempt++ }) else null,
                                        )
                                    }
                                }
                            }
                            pdfVisible -> {
                                ZoomableBottomPdfPages(
                                    document = document,
                                    count = totalPages,
                                    listState = pdfList,
                                    zoom = zoom,
                                    pan = Offset(panX, panY),
                                    onTransform = { scale, pan ->
                                        zoom = scale
                                        panX = pan.x
                                        panY = pan.y
                                    },
                                    excerpts = state.passages,
                                    activePage = state.pdfPageIndex,
                                    settings = settings,
                                    loadPdfPage = loadPdfPage,
                                )
                            }
                            state.loading || isPdf -> {
                                Column(
                                    Modifier.align(Alignment.Center),
                                    horizontalAlignment = Alignment.CenterHorizontally,
                                    verticalArrangement = Arrangement.spacedBy(8.dp),
                                ) {
                                    CircularProgressIndicator(Modifier.size(24.dp))
                                    Text(if (document?.isAvailableRemotely == true) "Opening Drive original…" else "Opening book…")
                                }
                            }
                            else -> {
                                LazyColumn(
                                    state = textList,
                                    contentPadding = PaddingValues(horizontal = 18.dp, vertical = 14.dp),
                                    verticalArrangement = Arrangement.spacedBy(14.dp),
                                    modifier = Modifier.fillMaxSize(),
                                ) {
                                    if (count == 0) {
                                        items(state.passages, key = { it.id }) { PassageText(it, settings) }
                                    } else {
                                        items(count, key = { it }) { ordinal ->
                                            val passage = textPassages[ordinal]
                                            if (passage != null) PassageText(passage, settings) else Box(Modifier.height(170.dp))
                                        }
                                    }
                                }
                            }
                        }
                    }

                    HorizontalDivider()
                    Row(
                        Modifier.fillMaxWidth().padding(horizontal = 4.dp),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        IconButton(
                            onClick = { navigateTo(position - 1) },
                            enabled = position > 0 && (pdfVisible || openingError != null || !isPdf),
                            modifier = Modifier.testTag("sheetPreviousPassage"),
                        ) { Icon(Icons.AutoMirrored.Filled.KeyboardArrowLeft, "Previous page") }
                        if (count > 1) {
                            TextButton(onClick = { jumpOpen = true }, modifier = Modifier.testTag("dockJump")) {
                                Text("Go to")
                            }
                        }
                        TextButton(
                            onClick = { current?.let(onConnections) },
                            enabled = current != null,
                            modifier = Modifier.testTag("sheetConnections"),
                        ) { Text("Connections", maxLines = 1, overflow = TextOverflow.Ellipsis) }
                        IconButton(
                            onClick = { navigateTo(position + 1) },
                            enabled = position + 1 < count && (pdfVisible || openingError != null || !isPdf),
                            modifier = Modifier.testTag("sheetNextPassage"),
                        ) { Icon(Icons.AutoMirrored.Filled.KeyboardArrowRight, "Next page") }
                    }
                }
            }
        }
    }

    if (jumpOpen && visible) {
        var input by rememberSaveable { mutableStateOf((position + 1).toString()) }
        val destination = input.toIntOrNull()?.takeIf { it in 1..count }
        AlertDialog(
            onDismissRequest = { jumpOpen = false },
            title = { Text(if (isPdf) "Go to page" else "Go to passage") },
            text = {
                OutlinedTextField(
                    value = input,
                    onValueChange = { input = it.take(9) },
                    label = { Text("1 to $count") },
                    singleLine = true,
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                )
            },
            confirmButton = {
                TextButton(enabled = destination != null, onClick = {
                    jumpOpen = false
                    destination?.let { navigateTo(it - 1) }
                }) { Text("Go") }
            },
            dismissButton = { TextButton(onClick = { jumpOpen = false }) { Text("Cancel") } },
        )
    }
}

@Composable
private fun ZoomableBottomPdfPages(
    document: LibraryDocument,
    count: Int,
    listState: LazyListState,
    zoom: Float,
    pan: Offset,
    onTransform: (Float, Offset) -> Unit,
    excerpts: List<SourcePassage>,
    activePage: Int,
    settings: ReadingSettings,
    loadPdfPage: suspend (LibraryDocument, Int, Int) -> DocumentPreview,
) {
    var viewport by remember { mutableStateOf(IntSize.Zero) }
    val currentZoom by rememberUpdatedState(zoom)
    val currentPan by rememberUpdatedState(pan)
    val transform by rememberUpdatedState(onTransform)

    fun clampPan(
        candidate: Offset,
        scale: Float,
    ): Offset {
        val maxX = viewport.width * (scale - 1f) / 2f
        val maxY = viewport.height * (scale - 1f) / 2f
        return Offset(candidate.x.coerceIn(-maxX, maxX), candidate.y.coerceIn(-maxY, maxY))
    }

    Box(
        Modifier
            .fillMaxSize()
            .clipToBounds()
            .onSizeChanged { viewport = it }
            .pointerInput(document.id) {
                detectTapGestures(onDoubleTap = { tap ->
                    if (currentZoom > 1.2f) {
                        transform(1f, Offset.Zero)
                    } else {
                        val target = 2.3f
                        val center = Offset(viewport.width / 2f, viewport.height / 2f)
                        transform(target, clampPan((center - tap) * (target - 1f), target))
                    }
                })
            }.pointerInput(document.id) {
                awaitEachGesture {
                    awaitFirstDown(requireUnconsumed = false)
                    var scale = currentZoom
                    var translation = currentPan
                    do {
                        val event = awaitPointerEvent()
                        val zoomChange = event.calculateZoom()
                        val panChange = event.calculatePan()
                        val pointers = event.changes.count { it.pressed }
                        if (zoomChange != 1f || pointers >= 2 || (scale > 1.02f && panChange != Offset.Zero)) {
                            val target = (scale * zoomChange).coerceIn(1f, 4f)
                            translation = clampPan(translation * (target / scale) + panChange, target)
                            scale = target
                            transform(scale, translation)
                            event.changes.forEach { it.consume() }
                        }
                    } while (event.changes.any { it.pressed })
                }
            }.testTag("dockPdfPages"),
    ) {
        LazyColumn(
            state = listState,
            userScrollEnabled = zoom <= 1.02f,
            modifier =
                Modifier.fillMaxSize().graphicsLayer {
                    scaleX = zoom
                    scaleY = zoom
                    val clamped = clampPan(pan, zoom)
                    translationX = clamped.x
                    translationY = clamped.y
                },
            contentPadding = PaddingValues(horizontal = 8.dp, vertical = 10.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            items(count, key = { it }) { index ->
                BottomReaderSinglePdfPage(document, index, if (index == activePage) excerpts else emptyList(), settings, loadPdfPage)
            }
        }
        if (zoom > 1.05f) {
            Surface(
                modifier = Modifier.align(Alignment.BottomEnd).padding(8.dp),
                shape = RoundedCornerShape(14.dp),
                tonalElevation = 3.dp,
            ) {
                TextButton(onClick = { onTransform(1f, Offset.Zero) }, modifier = Modifier.testTag("resetDockZoom")) {
                    Text("Reset zoom")
                }
            }
        }
    }
}

@Composable
private fun BottomReaderSinglePdfPage(
    document: LibraryDocument,
    pageIndex: Int,
    passages: List<SourcePassage>,
    settings: ReadingSettings,
    loadPdfPage: suspend (LibraryDocument, Int, Int) -> DocumentPreview,
) {
    val key = bottomPdfKey(document, pageIndex)
    var preview by remember(key) { mutableStateOf(bottomPdfPageCache.get(key)) }
    var attempt by remember(key) { mutableIntStateOf(0) }
    var error by remember(key) { mutableStateOf<String?>(null) }
    LaunchedEffect(key, attempt) {
        if (preview != null) return@LaunchedEffect
        error = null
        try {
            preview = getBottomPdfPage(document, pageIndex, loadPdfPage)
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (failure: Exception) {
            error = failure.message ?: "Could not display this page."
        }
    }
    val bitmap = preview?.bitmap
    val failure = error
    when {
        bitmap != null ->
            Surface(shape = RoundedCornerShape(6.dp), color = Color.White, modifier = Modifier.fillMaxWidth()) {
                Image(
                    bitmap.asImageBitmap(),
                    contentDescription = "Original PDF page ${pageIndex + 1}",
                    contentScale = ContentScale.FillWidth,
                    modifier = Modifier.fillMaxWidth(),
                )
            }
        failure != null -> IndexedDockPage(passages, settings, failure, retry = { attempt++ })
        else ->
            Box(Modifier.fillMaxWidth().aspectRatio(0.75f), contentAlignment = Alignment.Center) {
                CircularProgressIndicator(Modifier.size(24.dp))
            }
    }
}

@Composable
private fun IndexedDockPage(
    passages: List<SourcePassage>,
    settings: ReadingSettings,
    message: String,
    retry: (() -> Unit)?,
) {
    // Later pages can fail individually inside the original PDF's scrolling list.
    Column(Modifier.fillMaxWidth().heightIn(min = 144.dp).padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Text(message, style = MaterialTheme.typography.bodyMedium)
        if (retry != null) TextButton(onClick = retry) { Text("Retry") }
        if (passages.isNotEmpty()) Text("Indexed text", style = MaterialTheme.typography.titleSmall)
        passages.forEach { PassageText(it, settings) }
    }
}

@Composable
private fun PassageText(
    passage: SourcePassage,
    settings: ReadingSettings,
) {
    SelectionContainer {
        Text(
            passage.text,
            Modifier.fillMaxWidth().testTag("sheetPassage-${passage.id}"),
            fontFamily = if (settings.serif) FontFamily.Serif else FontFamily.SansSerif,
            fontSize = settings.fontSize.sp,
            lineHeight = (settings.fontSize * settings.lineSpacing).sp,
        )
    }
}

private fun bottomPdfKey(
    document: LibraryDocument,
    page: Int,
) = Triple(document.id, document.contentHash ?: document.remoteEtag ?: document.localPath, page)

private suspend fun getBottomPdfPage(
    document: LibraryDocument,
    page: Int,
    loadPdfPage: suspend (LibraryDocument, Int, Int) -> DocumentPreview,
): DocumentPreview {
    val key = bottomPdfKey(document, page)
    bottomPdfPageCache.get(key)?.let { return it }
    val preview = loadPdfPage(document, page, 1100)
    if (preview.bitmap == null || preview.pageCount < 1) {
        throw IOException(preview.message ?: "Could not display the original PDF.")
    }
    if (preview.pageIndex != page) throw IOException("Page ${page + 1} is missing from this original.")
    bottomPdfPageCache.put(key, preview)
    return preview
}
