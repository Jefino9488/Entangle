package dev.entangle.app.features.reader

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.calculatePan
import androidx.compose.foundation.gestures.calculateZoom
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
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
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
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
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import dev.entangle.app.R
import dev.entangle.app.data.CbzMangaArchive
import dev.entangle.app.features.discover.MangaPage
import dev.entangle.app.features.discover.readHttpBytes
import dev.entangle.app.ui.rememberEntangleHaptics
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.security.MessageDigest

internal enum class MangaReadMode(
    val label: String,
) {
    WEBTOON("Vertical"),
    MANGA_RTL("Manga RTL"),
    COMIC_LTR("Comic LTR"),
}

internal sealed class MangaPageSource {
    abstract val cacheKey: String
    abstract val count: Int

    data class LocalCbz(
        val localPath: String,
        val entries: List<String>,
    ) : MangaPageSource() {
        override val cacheKey: String get() = localPath
        override val count: Int get() = entries.size
    }

    data class RemotePages(
        val streamId: String,
        val pages: List<MangaPage>,
        val defaultCookies: String? = null,
    ) : MangaPageSource() {
        override val cacheKey: String get() = streamId
        override val count: Int get() = pages.size
    }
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
    val source = remember(localPath, entries) { MangaPageSource.LocalCbz(localPath, entries) }
    MangaReader(
        source = source,
        pageIndex = pageIndex,
        mode = mode,
        hapticsEnabled = hapticsEnabled,
        onPageChange = onPageChange,
        onToggleControls = onToggleControls,
        modifier = modifier,
    )
}

@Composable
internal fun MangaReader(
    source: MangaPageSource,
    pageIndex: Int,
    mode: MangaReadMode,
    hapticsEnabled: Boolean,
    onPageChange: (Int) -> Unit,
    onToggleControls: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val context = LocalContext.current
    val haptics = rememberEntangleHaptics(hapticsEnabled)
    var scale by remember(source.cacheKey, mode) { mutableFloatStateOf(1f) }
    var pan by remember(source.cacheKey, mode) { mutableStateOf(Offset.Zero) }
    var viewport by remember { mutableStateOf(IntSize.Zero) }
    val pageCount = source.count

    fun clampPan(
        candidate: Offset,
        zoom: Float,
    ): Offset {
        if (zoom <= 1.02f || viewport == IntSize.Zero) return Offset.Zero
        val maxX = viewport.width * (zoom - 1f) / 2f
        val maxY = viewport.height * (zoom - 1f) / 2f
        return Offset(candidate.x.coerceIn(-maxX, maxX), candidate.y.coerceIn(-maxY, maxY))
    }

    if (pageCount == 0) {
        Box(modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
            Text(stringResource(R.string.manga_no_pages), color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        return
    }

    // Quietly prefetch the next two remote pages so page flips and webtoon scrolling feel seamless.
    LaunchedEffect(source, pageIndex) {
        if (source is MangaPageSource.RemotePages) {
            val cacheDir = File(context.cacheDir, "manga_stream").apply { mkdirs() }
            for (ahead in 1..2) {
                val targetIdx = pageIndex + ahead
                val page = source.pages.getOrNull(targetIdx) ?: continue
                launch(Dispatchers.IO) {
                    runCatching { loadRemotePageBytes(cacheDir, page, source.defaultCookies, forceRefresh = false) }
                }
            }
        }
    }

    Box(
        modifier
            .fillMaxSize()
            .background(Color.Black)
            .clipToBounds()
            .onSizeChanged { viewport = it }
            .pointerInput(source.cacheKey, mode) {
                detectTapGestures(
                    onTap = { onToggleControls() },
                    onDoubleTap = {
                        haptics.tap()
                        if (scale > 1.05f) {
                            scale = 1f
                            pan = Offset.Zero
                        } else {
                            scale = 2.2f
                        }
                    },
                )
            }.pointerInput(source.cacheKey, mode) {
                awaitEachGesture {
                    awaitFirstDown(requireUnconsumed = false)
                    do {
                        val event = awaitPointerEvent()
                        val zoomChange = event.calculateZoom()
                        val panChange = event.calculatePan()
                        if (event.changes.size >= 2 && (zoomChange != 1f || panChange != Offset.Zero)) {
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
            val listState = rememberLazyListState(initialFirstVisibleItemIndex = pageIndex.coerceIn(0, pageCount - 1))
            LaunchedEffect(pageIndex, pageCount) {
                if (pageIndex in 0 until pageCount && listState.firstVisibleItemIndex != pageIndex) {
                    listState.scrollToItem(pageIndex)
                }
            }
            LaunchedEffect(listState, pageCount) {
                snapshotFlow { listState.firstVisibleItemIndex }
                    .distinctUntilChanged()
                    .collect { idx ->
                        if (idx in 0 until pageCount && idx != pageIndex) {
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
                itemsIndexed((0 until pageCount).toList(), key = { _, idx -> "${source.cacheKey}:$idx" }) { idx, _ ->
                    MangaPageImage(source, idx, ContentScale.FillWidth, Modifier.fillMaxWidth())
                }
            }
        } else {
            val pagerState = rememberPagerState(initialPage = pageIndex.coerceIn(0, pageCount - 1)) { pageCount }
            LaunchedEffect(pageIndex, pageCount) {
                if (pageIndex in 0 until pageCount && pagerState.currentPage != pageIndex) {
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
                    MangaPageImage(source, page, ContentScale.Fit, Modifier.fillMaxSize())
                }
            }
        }
    }
}

@Composable
private fun MangaPageImage(
    source: MangaPageSource,
    index: Int,
    scaleType: ContentScale,
    modifier: Modifier = Modifier,
) {
    val context = LocalContext.current
    var bitmap by remember(source.cacheKey, index) { mutableStateOf<Bitmap?>(null) }
    var failed by remember(source.cacheKey, index) { mutableStateOf(false) }
    var retryTick by remember(source.cacheKey, index) { mutableIntStateOf(0) }

    LaunchedEffect(source.cacheKey, index, retryTick) {
        failed = false
        bitmap = null
        val loaded =
            when (source) {
                is MangaPageSource.LocalCbz -> {
                    val entryName = source.entries.getOrNull(index)
                    if (entryName != null) CbzMangaArchive.loadPageBitmap(source.localPath, entryName, maxWidth = 1440) else null
                }
                is MangaPageSource.RemotePages -> {
                    val page = source.pages.getOrNull(index)
                    if (page != null) {
                        val cacheDir = File(context.cacheDir, "manga_stream").apply { mkdirs() }
                        runCatching {
                            val file = loadRemotePageBytes(cacheDir, page, source.defaultCookies, forceRefresh = retryTick > 0)
                            decodeSampledFileBitmap(file, maxWidth = 1440)
                        }.getOrNull()
                    } else {
                        null
                    }
                }
            }
        if (loaded == null) failed = true else bitmap = loaded
    }

    val bmp = bitmap
    when {
        bmp != null ->
            Image(
                bitmap = bmp.asImageBitmap(),
                contentDescription = "Page ${index + 1}",
                contentScale = scaleType,
                modifier = modifier,
            )
        failed ->
            Column(
                modifier.fillMaxWidth().padding(24.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                val label =
                    when (source) {
                        is MangaPageSource.LocalCbz ->
                            stringResource(R.string.manga_decode_failed, source.entries.getOrElse(index) { "" })
                        is MangaPageSource.RemotePages ->
                            stringResource(R.string.manga_page_failed, index + 1)
                    }
                Text(label, color = Color.LightGray)
                if (source is MangaPageSource.RemotePages) {
                    TextButton(onClick = { retryTick++ }) {
                        Text(stringResource(R.string.novel_reader_retry), color = Color.White)
                    }
                }
            }
        else ->
            Box(
                modifier.fillMaxWidth().aspectRatio(0.72f),
                contentAlignment = Alignment.Center,
            ) { CircularProgressIndicator(Modifier.size(24.dp), color = Color.White) }
    }
}

private suspend fun loadRemotePageBytes(
    cacheDir: File,
    page: MangaPage,
    defaultCookies: String?,
    forceRefresh: Boolean,
): File =
    withContext(Dispatchers.IO) {
        val digest =
            MessageDigest
                .getInstance("SHA-256")
                .digest(page.url.toByteArray())
                .joinToString("") { "%02x".format(it) }
                .take(24)
        val file = File(cacheDir, "$digest.img")
        if (!forceRefresh && file.isFile && file.length() > 128L) {
            return@withContext file
        }
        val headers =
            buildMap {
                putAll(page.headers)
                if (!defaultCookies.isNullOrBlank() && keys.none { it.equals("Cookie", ignoreCase = true) }) {
                    put("Cookie", defaultCookies)
                }
            }
        val bytes = readHttpBytes(page.url, headers = headers)
        file.writeBytes(bytes)
        file
    }

private suspend fun decodeSampledFileBitmap(
    file: File,
    maxWidth: Int,
): Bitmap? =
    withContext(Dispatchers.IO) {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeFile(file.absolutePath, bounds)
        if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return@withContext null
        var sample = 1
        while ((bounds.outWidth / sample) > maxWidth * 2) {
            sample *= 2
        }
        BitmapFactory.decodeFile(
            file.absolutePath,
            BitmapFactory.Options().apply { inSampleSize = sample },
        )
    }
