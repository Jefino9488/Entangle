package dev.entangle.app.features.reader

import android.graphics.Bitmap
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.detectTransformGestures
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.graphics.ColorMatrix
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.clipPath
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.util.VelocityTracker
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import dev.entangle.app.R
import dev.entangle.app.data.PdfPassageBounds
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlin.math.abs
import kotlin.math.min
import kotlin.math.roundToInt

/** The image and its source-coordinate underlines share the same transform. */
@Composable
internal fun PaperPage(
    bitmap: Bitmap,
    pageIndex: Int,
    bounds: List<PdfPassageBounds>,
    showConnections: Boolean,
    fold: Boolean,
    onConnection: (String) -> Unit,
    onToggleControls: () -> Unit,
    modifier: Modifier = Modifier,
    pageCount: Int,
    neighbors: Map<Int, Bitmap>,
    linkedPassages: Set<String>,
    ready: Boolean,
    onWord: (Offset) -> Unit,
    buttonTurn: Int = 0,
    onTurnPage: (Int) -> Unit = {},
    nightInvert: Boolean = false,
    paperWarmth: Boolean = false,
    activeTtsPassageId: String? = null,
) {
    val pageColorFilter =
        remember(nightInvert, paperWarmth) {
            when {
                nightInvert ->
                    ColorFilter.colorMatrix(
                        ColorMatrix(
                            floatArrayOf(
                                -0.82f,
                                0f,
                                0f,
                                0f,
                                232f,
                                0f,
                                -0.82f,
                                0f,
                                0f,
                                232f,
                                0f,
                                0f,
                                -0.82f,
                                0f,
                                228f,
                                0f,
                                0f,
                                0f,
                                1f,
                                0f,
                            ),
                        ),
                    )
                paperWarmth ->
                    ColorFilter.colorMatrix(
                        ColorMatrix(
                            floatArrayOf(
                                0.99f,
                                0f,
                                0f,
                                0f,
                                0f,
                                0f,
                                0.975f,
                                0f,
                                0f,
                                0f,
                                0f,
                                0f,
                                0.945f,
                                0f,
                                0f,
                                0f,
                                0f,
                                0f,
                                1f,
                                0f,
                            ),
                        ),
                    )
                else -> null
            }
        }
    val density = LocalDensity.current
    val haptic = LocalHapticFeedback.current
    var zoom by remember { mutableFloatStateOf(1f) }
    var translation by remember { mutableStateOf(Offset.Zero) }
    var viewport by remember { mutableStateOf(IntSize.Zero) }
    var curl by remember { mutableStateOf<PageCurl?>(null) }
    var settling by remember { mutableStateOf<Job?>(null) }
    var displayedSheet by remember { mutableStateOf(pageIndex to bitmap) }
    var lastSheet by remember { mutableStateOf<Pair<Int, Bitmap>?>(null) }
    val scope = rememberCoroutineScope()
    val turnPage by rememberUpdatedState(onTurnPage)
    val wordAt by rememberUpdatedState(onWord)
    val connectionAt by rememberUpdatedState(onConnection)
    val toggleControls by rememberUpdatedState(onToggleControls)
    val passageBounds by rememberUpdatedState(bounds)
    val pageSize: () -> Size = {
        val fit = min(viewport.width.toFloat() / bitmap.width, viewport.height.toFloat() / bitmap.height)
        Size(bitmap.width * fit, bitmap.height * fit)
    }

    fun pagePoint(point: Offset): Offset {
        val fitted = pageSize()
        return Offset(
            (point.x - (viewport.width - fitted.width) / 2f) / fitted.width,
            (point.y - (viewport.height - fitted.height) / 2f) / fitted.height,
        )
    }

    fun settle(
        released: PageCurl,
        width: Float,
        committed: Boolean,
    ) {
        settling?.cancel()
        settling =
            scope.launch {
                val animation = Animatable(0f)
                val destination = if (committed) released.destination(width) else 0f
                animation.animateTo(1f, tween(if (committed) 250 else 200, easing = FastOutSlowInEasing)) {
                    curl =
                        released.copy(
                            travel = released.travel + (destination - released.travel) * value,
                            tilt = released.tilt * (1f - value),
                        )
                }
                if (committed) turnPage(released.direction) else curl = null
            }
    }

    LaunchedEffect(pageIndex, viewport, fold) {
        zoom = 1f
        translation = Offset.Zero
        settling?.cancel()
        curl = null
    }
    LaunchedEffect(pageIndex, bitmap, fold, neighbors.keys) {
        if (displayedSheet.first != pageIndex) {
            lastSheet = displayedSheet.takeIf { fold && abs(it.first - pageIndex) == 1 && it.first !in neighbors }
        } else if (!fold || lastSheet?.first?.let(neighbors::containsKey) == true) {
            lastSheet = null
        }
        displayedSheet = pageIndex to bitmap
    }
    LaunchedEffect(buttonTurn) {
        if (buttonTurn == 0 || !ready || pageIndex + buttonTurn !in 0 until pageCount) return@LaunchedEffect
        val page = pageSize()
        if (page.width > 0f && fold && zoom == 1f) {
            settle(PageCurl(buttonTurn, page.height * 0.65f, 0f, 0f), page.width, committed = true)
        } else {
            turnPage(buttonTurn)
        }
    }
    Box(
        modifier
            .clipToBounds()
            .onSizeChanged { viewport = it }
            .testTag("pdfPage")
            .pointerInput(pageIndex, ready, fold, pageCount, viewport) {
                awaitEachGesture {
                    val down = awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Initial)
                    if (!ready || settling?.isActive == true || zoom != 1f || viewport.width == 0) return@awaitEachGesture
                    val page = pageSize()
                    var direction = 0
                    var interrupted = false
                    var abandoned = false
                    var last = Offset.Zero
                    val velocity = VelocityTracker()
                    velocity.addPosition(down.uptimeMillis, down.position)
                    do {
                        val event = awaitPointerEvent(PointerEventPass.Initial)
                        if (event.changes.count { it.pressed } > 1) {
                            interrupted = true
                            break
                        }
                        val pointer = event.changes.find { it.id == down.id } ?: break
                        if (!pointer.pressed) break
                        last = pointer.position - down.position
                        velocity.addPosition(pointer.uptimeMillis, pointer.position)
                        if (direction == 0 && !abandoned && last.getDistance() > viewConfiguration.touchSlop) {
                            if (abs(last.x) > abs(last.y) * 1.25f) {
                                val next = if (last.x < 0) 1 else -1
                                if (pageIndex + next in 0 until pageCount) {
                                    direction = next
                                } else {
                                    abandoned = true
                                }
                            } else {
                                abandoned = true
                            }
                        }
                        if (direction != 0) {
                            pointer.consume()
                            if (fold) {
                                val y = (down.position.y - (viewport.height - page.height) / 2f).coerceIn(0f, page.height)
                                val travel = (-last.x * direction).coerceIn(0f, page.width)
                                curl = PageCurl(direction, y, travel, last.y)
                            }
                        }
                    } while (event.changes.any { it.pressed })
                    if (direction != 0) {
                        val fling = -velocity.calculateVelocity().x * direction > 900.dp.toPx()
                        val distance = -last.x * direction
                        val committed = !interrupted && (distance > page.width * 0.26f || (distance > page.width * 0.10f && fling))
                        val released = curl
                        if (released == null) {
                            if (committed) turnPage(direction)
                        } else {
                            settle(released, page.width, committed)
                        }
                    }
                }
            },
    ) {
        Box(
            Modifier
                .fillMaxSize()
                .pointerInput(bitmap, viewport) {
                    detectTransformGestures { centroid, pan, factor, _ ->
                        val oldZoom = zoom
                        zoom = (zoom * factor).coerceIn(1f, 5f)
                        val center = Offset(viewport.width / 2f, viewport.height / 2f)
                        val proposed = (translation - (centroid - center)) * (zoom / oldZoom) + (centroid - center) + pan
                        val fitted = pageSize()
                        val maxX = ((fitted.width * zoom - viewport.width) / 2f).coerceAtLeast(0f)
                        val maxY = ((fitted.height * zoom - viewport.height) / 2f).coerceAtLeast(0f)
                        translation = Offset(proposed.x.coerceIn(-maxX, maxX), proposed.y.coerceIn(-maxY, maxY))
                    }
                }.graphicsLayer(scaleX = zoom, scaleY = zoom, translationX = translation.x, translationY = translation.y)
                .pointerInput(bitmap, ready, haptic) {
                    detectTapGestures(
                        onTap = { if (curl == null) toggleControls() },
                        onLongPress = { point ->
                            if (ready && curl == null) {
                                val normalized = pagePoint(point)
                                if (normalized.x in 0f..1f && normalized.y in 0f..1f) {
                                    haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                                    wordAt(normalized)
                                }
                            }
                        },
                        onDoubleTap = { point ->
                            if (!ready || curl != null) return@detectTapGestures
                            val normalized = pagePoint(point)
                            val match =
                                passageBounds.firstOrNull { passage ->
                                    passage.bounds.any { rect ->
                                        normalized.x in (rect.left - 0.014f)..(rect.right + 0.014f) &&
                                            normalized.y in (rect.top - 0.012f)..(rect.bottom + 0.012f)
                                    }
                                }
                            if (match != null) {
                                connectionAt(match.passageId)
                            } else {
                                zoom = if (zoom > 1f) 1f else 2f
                                translation = Offset.Zero
                            }
                        },
                    )
                },
        ) {
            Image(
                bitmap.asImageBitmap(),
                "Document page ${pageIndex + 1}",
                contentScale = ContentScale.Fit,
                colorFilter = pageColorFilter,
                modifier = Modifier.fillMaxSize(),
            )
            val ttsHighlightColor = MaterialTheme.colorScheme.primary.copy(alpha = 0.18f)
            Canvas(Modifier.fillMaxSize()) {
                if (curl != null) return@Canvas
                val fit = min(size.width / bitmap.width, size.height / bitmap.height)
                val width = bitmap.width * fit
                val height = bitmap.height * fit
                val left = (size.width - width) / 2f
                val top = (size.height - height) / 2f
                if (activeTtsPassageId != null && ready) {
                    val activeBounds = bounds.firstOrNull { it.passageId == activeTtsPassageId }?.bounds.orEmpty()
                    activeBounds.forEach { rect ->
                        drawRoundRect(
                            color = ttsHighlightColor,
                            topLeft = Offset(left + rect.left * width - 2.dp.toPx(), top + rect.top * height - 1.dp.toPx()),
                            size =
                                Size(
                                    (rect.width() * width + 4.dp.toPx()).coerceAtLeast(2f),
                                    (rect.height() * height + 2.dp.toPx()).coerceAtLeast(2f),
                                ),
                            cornerRadius = CornerRadius(3.dp.toPx(), 3.dp.toPx()),
                        )
                    }
                    activeBounds.firstOrNull()?.let { firstRect ->
                        val lastRect = activeBounds.last()
                        drawLine(
                            color = ttsHighlightColor.copy(alpha = 0.85f),
                            start = Offset(left + firstRect.left * width - 5.dp.toPx(), top + firstRect.top * height),
                            end = Offset(left + firstRect.left * width - 5.dp.toPx(), top + lastRect.bottom * height),
                            strokeWidth = 2.5.dp.toPx(),
                            cap = StrokeCap.Round,
                        )
                    }
                }
                if (showConnections && ready) {
                    val invZoom = 1f / zoom.coerceIn(1f, 2.5f)
                    val strokePx = (0.65f * invZoom).dp.toPx()
                    val dashPx = floatArrayOf((0.85f * invZoom).dp.toPx(), (2.6f * invZoom).dp.toPx())
                    val yPadPx = 1.dp.toPx()
                    bounds.filter { it.passageId in linkedPassages }.forEach { passage ->
                        passage.bounds.forEach { rect ->
                            val y = top + rect.bottom * height + yPadPx
                            drawLine(
                                Color(0xFF567442).copy(alpha = 0.48f),
                                Offset(left + rect.left * width, y),
                                Offset(left + rect.right * width, y),
                                strokeWidth = strokePx,
                                cap = StrokeCap.Round,
                                pathEffect = PathEffect.dashPathEffect(dashPx),
                            )
                        }
                    }
                }
                // A small edge shadow gives the page depth without putting texture over printed text.
                drawRect(
                    Brush.horizontalGradient(listOf(Color.Black.copy(alpha = 0.055f), Color.Transparent)),
                    Offset(left, top),
                    Size(4f, height),
                )
            }
            if (ready && curl == null) {
                val passageDescription = stringResource(R.string.cd_passage_on_page, pageIndex + 1)
                bounds.filter { it.bounds.isNotEmpty() }.forEach { passage ->
                    // Expose double-tap links to accessibility services without adding visible controls.
                    val rect = passage.bounds.first()
                    val fitted = pageSize()
                    val x = (viewport.width - fitted.width) / 2f + rect.left * fitted.width
                    val y = (viewport.height - fitted.height) / 2f + rect.top * fitted.height
                    Box(
                        Modifier
                            .offset { IntOffset(x.roundToInt(), y.roundToInt()) }
                            .size(
                                with(density) { (rect.width() * fitted.width).toDp() },
                                with(density) { (rect.height() * fitted.height).toDp() },
                            ).semantics {
                                contentDescription = passageDescription
                                onClick("Open passage connections") {
                                    connectionAt(passage.passageId)
                                    true
                                }
                            }.testTag("pdfLink-${passage.passageId}"),
                    )
                }
            }
        }
        if (zoom > 1.05f && curl == null) {
            Surface(
                shape = CircleShape,
                color = MaterialTheme.colorScheme.surfaceContainerHigh.copy(alpha = 0.92f),
                tonalElevation = 4.dp,
                shadowElevation = 4.dp,
                modifier = Modifier.align(androidx.compose.ui.Alignment.BottomEnd).padding(16.dp),
            ) {
                TextButton(
                    onClick = {
                        zoom = 1f
                        translation = Offset.Zero
                    },
                    modifier = Modifier.testTag("resetPdfZoom"),
                ) {
                    Text(stringResource(R.string.paper_zoom_reset, "%.1f".format(zoom)))
                }
            }
        }
        if (curl != null) {
            val backdrop = MaterialTheme.colorScheme.surface
            Canvas(Modifier.fillMaxSize().testTag(if (curl?.direction == -1) "paperUnturn" else "paperFold")) {
                val active = curl ?: return@Canvas
                drawRect(backdrop)
                val adjacentIndex = pageIndex + active.direction
                val adjacent = neighbors[adjacentIndex] ?: lastSheet?.takeIf { it.first == adjacentIndex }?.second
                if (active.direction < 0) {
                    drawPageUnturn(active, bitmap, adjacent, pageColorFilter)
                } else {
                    drawPageCurl(active, bitmap, adjacent, pageColorFilter)
                }
            }
        }
    }
}

private data class PageCurl(
    val direction: Int,
    val gripY: Float,
    val travel: Float,
    val tilt: Float,
) {
    fun destination(width: Float): Float = if (direction < 0) width else width * 2.05f
}

private fun DrawScope.fittedPage(bitmap: Bitmap): Rect {
    val fit = min(size.width / bitmap.width, size.height / bitmap.height)
    val width = bitmap.width * fit
    val height = bitmap.height * fit
    return Rect(Offset((size.width - width) / 2f, (size.height - height) / 2f), Size(width, height))
}

private fun DrawScope.drawPaper(
    bitmap: Bitmap,
    area: Rect,
    colorFilter: ColorFilter? = null,
) {
    drawImage(
        bitmap.asImageBitmap(),
        dstOffset = IntOffset(area.left.roundToInt(), area.top.roundToInt()),
        dstSize = IntSize(area.width.roundToInt().coerceAtLeast(1), area.height.roundToInt().coerceAtLeast(1)),
        colorFilter = colorFilter,
    )
}

private fun DrawScope.drawPageCurl(
    turn: PageCurl,
    page: Bitmap,
    next: Bitmap?,
    colorFilter: ColorFilter? = null,
) {
    val area = fittedPage(page)
    if (turn.travel < 1f) {
        drawPaper(page, area, colorFilter)
        return
    }
    if (next == null) drawRect(Color(0xFFF8F5ED), area.topLeft, area.size) else drawPaper(next, fittedPage(next), colorFilter)

    val grip = Offset(area.right, area.top + turn.gripY)
    val pull = Offset(turn.travel, -turn.tilt.coerceIn(-turn.travel * 0.8f, turn.travel * 0.8f))
    val normal = pull / pull.getDistance()
    val crease = grip - pull / 2f
    val corners = listOf(area.topLeft, area.topRight, area.bottomRight, area.bottomLeft)

    fun distance(point: Offset) = (point.x - crease.x) * normal.x + (point.y - crease.y) * normal.y

    val front = clipPaper(corners) { -distance(it) }
    val turned = clipPaper(corners, ::distance)
    if (front.isNotEmpty()) clipPath(paperOutline(front)) { drawPaper(page, area, colorFilter) }
    if (turned.isNotEmpty()) {
        val reverse = paperOutline(turned.map { it - normal * (2f * distance(it)) })
        val maximum = turned.maxOf(::distance).coerceAtLeast(1f)
        drawPath(
            reverse,
            color = Color.Black.copy(alpha = 0.14f),
        )
        drawPath(
            reverse,
            Brush.linearGradient(
                colors = listOf(Color(0xFFEFE7D8), Color(0xFFFFFCF6), Color(0xFFD3C7B6)),
                start = crease,
                end = crease - normal * (maximum * 1.8f),
            ),
        )
    }
    if (front.isNotEmpty()) {
        clipPath(paperOutline(front)) {
            drawRect(
                Brush.linearGradient(
                    listOf(Color.Black.copy(alpha = 0.19f), Color.Transparent),
                    start = crease,
                    end = crease - normal * min(32.dp.toPx(), turn.travel * 0.6f),
                ),
                area.topLeft,
                area.size,
            )
        }
    }
}

/** Lay the previous sheet back over the stationary current page. */
private fun DrawScope.drawPageUnturn(
    turn: PageCurl,
    current: Bitmap,
    previous: Bitmap?,
    colorFilter: ColorFilter? = null,
) {
    val currentArea = fittedPage(current)
    drawPaper(current, currentArea, colorFilter)
    if (previous == null) return
    val area = fittedPage(previous)
    val progress = (turn.travel / currentArea.width).coerceIn(0f, 1f)
    if (progress == 0f) return
    if (progress == 1f) {
        drawPaper(previous, area, colorFilter)
        return
    }
    val easingAtEnds = (min(progress, 1f - progress) * 5f).coerceAtMost(1f)
    val slant = (turn.tilt / currentArea.height).coerceIn(-0.3f, 0.3f) * easingAtEnds
    val normal = Offset(1f, -slant)
    val crease = Offset(area.left + area.width * progress, area.top + turn.gripY / currentArea.height * area.height)
    val width = min(36.dp.toPx(), area.width * 0.08f) * easingAtEnds

    fun distance(point: Offset) = (point.x - crease.x) * normal.x + (point.y - crease.y) * normal.y
    val front = clipPaper(listOf(area.topLeft, area.topRight, area.bottomRight, area.bottomLeft)) { -distance(it) }

    if (width > 0f) {
        drawRect(
            Brush.linearGradient(
                0f to Color.Transparent,
                0.45f to Color.Transparent,
                0.5f to Color.Black.copy(alpha = 0.23f),
                1f to Color.Transparent,
                start = crease - normal * width,
                end = crease + normal * width,
            ),
            currentArea.topLeft,
            currentArea.size,
        )
    }
    if (front.size >= 3) {
        clipPath(paperOutline(front)) {
            drawPaper(previous, area, colorFilter)
            if (width > 0f) {
                drawRect(
                    Brush.linearGradient(
                        colors = listOf(Color.Transparent, Color.White.copy(alpha = 0.68f), Color(0xFFE7DECB)),
                        start = crease - normal * width,
                        end = crease,
                    ),
                    area.topLeft,
                    area.size,
                )
            }
        }
    }
}

private fun clipPaper(
    points: List<Offset>,
    distance: (Offset) -> Float,
): List<Offset> =
    buildList {
        for (index in points.indices) {
            val start = points[index]
            val end = points[(index + 1) % points.size]
            val before = distance(start)
            val after = distance(end)
            if (before >= 0f) add(start)
            if ((before >= 0f) != (after >= 0f)) add(start + (end - start) * (before / (before - after)))
        }
    }

private fun paperOutline(points: List<Offset>) =
    Path().apply {
        moveTo(points.first().x, points.first().y)
        points.drop(1).forEach { lineTo(it.x, it.y) }
        close()
    }
