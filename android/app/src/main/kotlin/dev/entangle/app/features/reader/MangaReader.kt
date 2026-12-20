package dev.entangle.app.features.reader

import android.graphics.Bitmap
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.calculatePan
import androidx.compose.foundation.gestures.calculateZoom
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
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
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import dev.entangle.app.R
import dev.entangle.app.data.CbzMangaArchive
import dev.entangle.app.ui.rememberEntangleHaptics
import kotlinx.coroutines.flow.distinctUntilChanged

internal enum class MangaReadMode(
    val label: String,
) {
    WEBTOON("Vertical"),
    MANGA_RTL("Manga RTL"),
    COMIC_LTR("Comic LTR"),
}

@Composable
internal fun MangaReader(
    localPath: String,
    entries: List<String>,
    pageIndex: Int,
    mode: MangaReadMode,
    hapticsEnabled: Boolean,
    onPageChange: (Int) -> Unit,
    onToggleControls: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val haptics = rememberEntangleHaptics(hapticsEnabled)
    var scale by remember(localPath, mode) { mutableFloatStateOf(1f) }
    var pan by remember(localPath, mode) { mutableStateOf(Offset.Zero) }
    var viewport by remember { mutableStateOf(IntSize.Zero) }

    fun clampPan(
        candidate: Offset,
        zoom: Float,
    ): Offset {
        if (zoom <= 1.02f || viewport == IntSize.Zero) return Offset.Zero
        val maxX = viewport.width * (zoom - 1f) / 2f
        val maxY = viewport.height * (zoom - 1f) / 2f
        return Offset(candidate.x.coerceIn(-maxX, maxX), candidate.y.coerceIn(-maxY, maxY))
    }

    if (entries.isEmpty()) {
        Box(modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
            Text(stringResource(R.string.manga_no_pages), color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        return
    }

    Box(
        modifier
            .fillMaxSize()
            .background(Color.Black)
            .clipToBounds()
            .onSizeChanged { viewport = it }
            .pointerInput(localPath, mode) {
                detectTapGestures(
                    onTap = { onToggleControls() },
                    onDoubleTap = { tap ->
                        haptics.tap()
                        if (scale > 1.2f) {
                            scale = 1f
                            pan = Offset.Zero
                        } else {
                            scale = 2.2f
                            val center = Offset(viewport.width / 2f, viewport.height / 2f)
                            pan = clampPan((center - tap) * 1.2f, scale)
                        }
                    },
                )
            }.pointerInput(localPath, mode) {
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
            }.testTag("mangaReader"),
    ) {
        val zoomLayerModifier =
            Modifier.fillMaxSize().graphicsLayer {
                scaleX = scale
                scaleY = scale
                translationX = pan.x
                translationY = pan.y
            }

        if (mode == MangaReadMode.WEBTOON) {
            val listState = rememberLazyListState(initialFirstVisibleItemIndex = pageIndex.coerceIn(0, entries.lastIndex))
            LaunchedEffect(pageIndex, entries.size) {
                if (pageIndex in entries.indices && listState.firstVisibleItemIndex != pageIndex) {
                    listState.scrollToItem(pageIndex)
                }
            }
            LaunchedEffect(listState, entries.size) {
                snapshotFlow { listState.firstVisibleItemIndex }
                    .distinctUntilChanged()
                    .collect { idx ->
                        if (idx in entries.indices && idx != pageIndex) {
                            onPageChange(idx)
                        }
                    }
            }
            LazyColumn(
                state = listState,
                userScrollEnabled = scale <= 1.02f,
                modifier = zoomLayerModifier,
                contentPadding = PaddingValues(vertical = 4.dp),
                verticalArrangement = Arrangement.spacedBy(2.dp),
            ) {
                itemsIndexed(entries, key = { _, entry -> entry }) { _, entry ->
                    MangaPageImage(localPath, entry, ContentScale.FillWidth, Modifier.fillMaxWidth())
                }
            }
        } else {
            val pagerState = rememberPagerState(initialPage = pageIndex.coerceIn(0, entries.lastIndex)) { entries.size }
            LaunchedEffect(pageIndex, entries.size) {
                if (pageIndex in entries.indices && pagerState.currentPage != pageIndex) {
                    pagerState.animateScrollToPage(pageIndex)
                }
            }
            LaunchedEffect(pagerState) {
                snapshotFlow { pagerState.currentPage }
                    .distinctUntilChanged()
                    .collect { idx ->
                        if (idx != pageIndex) {
                            haptics.tap()
                            onPageChange(idx)
                        }
                    }
            }
            HorizontalPager(
                state = pagerState,
                reverseLayout = mode == MangaReadMode.MANGA_RTL,
                userScrollEnabled = scale <= 1.02f,
                modifier = zoomLayerModifier,
            ) { page ->
                Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                    MangaPageImage(localPath, entries[page], ContentScale.Fit, Modifier.fillMaxSize())
                }
            }
        }
    }
}

@Composable
private fun MangaPageImage(
    path: String,
    entryName: String,
    scaleType: ContentScale,
    modifier: Modifier = Modifier,
) {
    var bitmap by remember(path, entryName) { mutableStateOf<Bitmap?>(null) }
    var failed by remember(path, entryName) { mutableStateOf(false) }
    LaunchedEffect(path, entryName) {
        bitmap = CbzMangaArchive.loadPageBitmap(path, entryName, maxWidth = 1440)
        if (bitmap == null) failed = true
    }
    val bmp = bitmap
    when {
        bmp != null ->
            Image(
                bitmap = bmp.asImageBitmap(),
                contentDescription = entryName,
                contentScale = scaleType,
                modifier = modifier,
            )
        failed ->
            Box(modifier.fillMaxWidth().padding(24.dp), contentAlignment = Alignment.Center) {
                Text(stringResource(R.string.manga_decode_failed, entryName), color = Color.LightGray)
            }
        else ->
            Box(
                modifier.fillMaxWidth().aspectRatio(0.72f),
                contentAlignment = Alignment.Center,
            ) { CircularProgressIndicator(Modifier.size(24.dp), color = Color.White) }
    }
}
