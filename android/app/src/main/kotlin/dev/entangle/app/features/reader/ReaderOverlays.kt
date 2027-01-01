package dev.entangle.app.features.reader

import android.graphics.Bitmap
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.List
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.filled.Search
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.graphics.ColorMatrix
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.Fill
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import dev.entangle.app.R
import dev.entangle.app.domain.ReaderAnnotation
import dev.entangle.app.domain.ReadingSettings
import dev.entangle.app.ui.EntangleConnectedToggleGroup
import dev.entangle.app.ui.EntangleMonoTextStyle
import dev.entangle.app.ui.ReaderTheme
import dev.entangle.app.ui.readerTheme
import kotlin.math.roundToInt

@Composable
internal fun BookmarkRibbonIcon(
    filled: Boolean,
    modifier: Modifier = Modifier,
    tint: Color = MaterialTheme.colorScheme.onSurface,
) {
    Canvas(modifier.size(20.dp)) {
        val left = size.width * 0.24f
        val right = size.width * 0.76f
        val top = size.height * 0.14f
        val bottom = size.height * 0.88f
        val notchY = size.height * 0.68f
        val centerX = size.width * 0.50f
        val path =
            Path().apply {
                moveTo(left, top)
                lineTo(right, top)
                lineTo(right, bottom)
                lineTo(centerX, notchY)
                lineTo(left, bottom)
                close()
            }
        if (filled) {
            drawPath(path, color = tint, style = Fill)
        } else {
            drawPath(path, color = tint, style = Stroke(width = 1.8.dp.toPx(), join = StrokeJoin.Round))
        }
    }
}

@Composable
internal fun ImmersiveProgressFooter(
    currentPage: Int,
    totalPages: Int,
    chapterFractions: List<Float>,
    onOpenOverview: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val safeTotal = totalPages.coerceAtLeast(1)
    val fraction = if (safeTotal <= 1) 1f else currentPage.toFloat() / (safeTotal - 1).toFloat()
    val trackColor = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.14f)
    val progressColor = MaterialTheme.colorScheme.primary.copy(alpha = 0.55f)
    val dotColor = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.45f)

    Row(
        modifier
            .fillMaxWidth()
            .clickable(onClick = onOpenOverview)
            .padding(horizontal = 20.dp, vertical = 10.dp)
            .testTag("showReaderControls"),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Canvas(Modifier.weight(1f).height(8.dp)) {
            val cy = size.height / 2f
            val trackH = 2.dp.toPx()
            drawRoundRect(
                color = trackColor,
                topLeft = Offset(0f, cy - trackH / 2f),
                size = Size(size.width, trackH),
                cornerRadius = CornerRadius(trackH, trackH),
            )
            if (safeTotal > 1) {
                drawRoundRect(
                    color = progressColor,
                    topLeft = Offset(0f, cy - trackH / 2f),
                    size = Size((size.width * fraction).coerceIn(trackH, size.width), trackH),
                    cornerRadius = CornerRadius(trackH, trackH),
                )
            }
            chapterFractions.forEach { chFrac ->
                val x = (chFrac.coerceIn(0f, 1f) * size.width)
                drawCircle(
                    color = if (chFrac <= fraction + 0.005f) progressColor else dotColor,
                    radius = 2.dp.toPx(),
                    center = Offset(x, cy),
                )
            }
        }
        Text(
            "${currentPage + 1} / $safeTotal",
            style = EntangleMonoTextStyle,
            color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.65f),
        )
    }
}

@Composable
internal fun rememberReaderPdfColorFilter(
    nightInvert: Boolean,
    paperWarmth: Boolean,
): ColorFilter? =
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

@Composable
internal fun ReaderCarouselPeekCards(
    overviewProgress: Float,
    currentPage: Int,
    totalPages: Int,
    dragOffsetPx: Float = 0f,
    isPdf: Boolean = false,
    centerBitmap: Bitmap? = null,
    prevBitmap: Bitmap? = null,
    nextBitmap: Bitmap? = null,
    pdfColorFilter: ColorFilter? = null,
    prevText: String = "",
    nextText: String = "",
    onJumpPage: (Int) -> Unit,
    modifier: Modifier = Modifier,
) {
    if (overviewProgress <= 0.03f) return
    val density = LocalDensity.current
    val alpha = overviewProgress.coerceIn(0f, 1f)
    BoxWithConstraints(modifier.fillMaxSize()) {
        val gapPx = with(density) { 14.dp.toPx() }
        val cardScale = 0.68f
        val (cardW, cardH) =
            if (isPdf && centerBitmap != null && centerBitmap.width > 0 && centerBitmap.height > 0) {
                val aspect = centerBitmap.width.toFloat() / centerBitmap.height.toFloat()
                val availW = maxWidth * 0.72f
                val availH = (maxHeight - 172.dp).coerceAtLeast(220.dp)
                if (availW / availH > aspect) {
                    (availH * aspect) to availH
                } else {
                    availW to (availW / aspect)
                }
            } else {
                (maxWidth * cardScale) to (maxHeight * cardScale)
            }
        val pitchPx = with(density) { cardW.toPx() } + gapPx
        val yBiasPx = with(density) { -8.dp.toPx() * alpha }

        // Flanking Prev page card rendered at full card width & slid left by pitchPx.
        if (currentPage > 0 && totalPages > 1) {
            CarouselSideCard(
                bitmap = if (isPdf) prevBitmap else null,
                pdfColorFilter = pdfColorFilter,
                text = prevText,
                pageNum = currentPage,
                cardW = cardW,
                cardH = cardH,
                onClick = { onJumpPage(currentPage - 1) },
                modifier =
                    Modifier
                        .align(Alignment.Center)
                        .graphicsLayer {
                            this.alpha = alpha
                            translationX = dragOffsetPx - pitchPx - (1f - alpha) * 40f
                            translationY = yBiasPx
                        },
            )
        }

        // For PDFs, render the tightly aspect-fitted center page card right here so there are zero
        // blank portrait margins above/below the sheet and zero curl artifacts in overview mode.
        if (isPdf && centerBitmap != null) {
            Surface(
                shape = RoundedCornerShape(14.dp),
                color = MaterialTheme.colorScheme.surface,
                shadowElevation = (12f * alpha).dp,
                border = BorderStroke(0.6.dp, MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.55f * alpha)),
                modifier =
                    Modifier
                        .align(Alignment.Center)
                        .size(cardW, cardH)
                        .graphicsLayer {
                            this.alpha = alpha
                            translationX = dragOffsetPx
                            translationY = yBiasPx
                        },
            ) {
                Image(
                    bitmap = centerBitmap.asImageBitmap(),
                    contentDescription = stringResource(R.string.cd_page, currentPage + 1),
                    contentScale = ContentScale.Fit,
                    colorFilter = pdfColorFilter,
                    modifier = Modifier.fillMaxSize(),
                )
            }
        }

        // Flanking Next page card rendered at full card width & slid right by pitchPx.
        if (currentPage + 1 < totalPages && totalPages > 1) {
            CarouselSideCard(
                bitmap = if (isPdf) nextBitmap else null,
                pdfColorFilter = pdfColorFilter,
                text = nextText,
                pageNum = currentPage + 2,
                cardW = cardW,
                cardH = cardH,
                onClick = { onJumpPage(currentPage + 1) },
                modifier =
                    Modifier
                        .align(Alignment.Center)
                        .graphicsLayer {
                            this.alpha = alpha
                            translationX = dragOffsetPx + pitchPx + (1f - alpha) * 40f
                            translationY = yBiasPx
                        },
            )
        }
    }
}

@Composable
private fun CarouselSideCard(
    bitmap: Bitmap?,
    pdfColorFilter: ColorFilter?,
    text: String,
    pageNum: Int,
    cardW: androidx.compose.ui.unit.Dp,
    cardH: androidx.compose.ui.unit.Dp,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val cardMod = modifier.size(cardW, cardH)
    Surface(
        onClick = onClick,
        shape = RoundedCornerShape(14.dp),
        color = MaterialTheme.colorScheme.background,
        tonalElevation = 0.dp,
        shadowElevation = 6.dp,
        border = BorderStroke(0.6.dp, MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.45f)),
        modifier = cardMod,
    ) {
        if (bitmap != null) {
            Image(
                bitmap = bitmap.asImageBitmap(),
                contentDescription = stringResource(R.string.cd_page_preview, pageNum),
                contentScale = ContentScale.Fit,
                colorFilter = pdfColorFilter,
                modifier = Modifier.fillMaxSize(),
            )
        } else {
            Column(
                Modifier.fillMaxSize().padding(horizontal = 16.dp, vertical = 18.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                Text(
                    "$pageNum",
                    style = EntangleMonoTextStyle,
                    color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.55f),
                )
                if (text.isNotBlank()) {
                    Text(
                        text,
                        style = MaterialTheme.typography.bodySmall.copy(fontFamily = FontFamily.Serif),
                        color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.78f),
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
        }
    }
}

@Composable
internal fun ReaderOverviewTopBar(
    title: String,
    bookmarked: Boolean,
    showAppearanceButton: Boolean,
    onBack: () -> Unit,
    onOpenBookSwitch: () -> Unit,
    onSearch: () -> Unit,
    onToggleBookmark: () -> Unit,
    onOpenAppearance: () -> Unit,
    menuExpanded: Boolean,
    onOpenMenu: () -> Unit,
    onDismissMenu: () -> Unit,
    seamless: Boolean = false,
    showReadAloudButton: Boolean = false,
    readAloudActive: Boolean = false,
    onReadAloud: () -> Unit = {},
    onSaveStreamToLibrary: (() -> Unit)? = null,
    menuContent: @Composable () -> Unit,
) {
    Surface(
        color = if (seamless) Color.Transparent else MaterialTheme.colorScheme.surfaceContainer.copy(alpha = 0.96f),
        tonalElevation = 0.dp,
    ) {
        Row(
            Modifier
                .fillMaxWidth()
                .height(54.dp)
                .padding(horizontal = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            IconButton(
                onClick = onBack,
                modifier = Modifier.size(40.dp),
            ) {
                Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = stringResource(R.string.cd_back))
            }
            TextButton(
                onClick = onOpenBookSwitch,
                contentPadding = PaddingValues(horizontal = 4.dp),
                modifier = Modifier.weight(1f).testTag("readerBookSearch"),
            ) {
                Text(
                    title,
                    style = MaterialTheme.typography.titleSmall,
                    color = MaterialTheme.colorScheme.onSurface,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    textAlign = TextAlign.Start,
                    modifier = Modifier.fillMaxWidth(),
                )
            }
            IconButton(
                onClick = onSearch,
                modifier = Modifier.size(40.dp).testTag("readerSearch"),
            ) {
                Icon(Icons.Default.Search, contentDescription = stringResource(R.string.cd_search_in_book))
            }
            IconButton(
                onClick = onToggleBookmark,
                modifier = Modifier.size(40.dp).testTag("bookmarkPage"),
            ) {
                BookmarkRibbonIcon(
                    filled = bookmarked,
                    tint = if (bookmarked) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurface,
                )
            }
            if (showReadAloudButton) {
                IconButton(
                    onClick = onReadAloud,
                    modifier = Modifier.testTag("readerReadAloud"),
                ) {
                    HeadphonesIcon(active = readAloudActive)
                }
            }
            if (onSaveStreamToLibrary != null) {
                TextButton(
                    onClick = onSaveStreamToLibrary,
                    contentPadding = PaddingValues(horizontal = 8.dp),
                    modifier = Modifier.testTag("readerSaveStream"),
                ) {
                    Text(stringResource(R.string.action_save))
                }
            }
            if (showAppearanceButton) {
                TextButton(
                    onClick = onOpenAppearance,
                    contentPadding = PaddingValues(horizontal = 6.dp),
                    modifier = Modifier.testTag("readerAppearance"),
                ) {
                    Text(
                        "Aa",
                        style = MaterialTheme.typography.titleMedium.copy(fontFamily = FontFamily.Serif),
                    )
                }
            }
            Box {
                IconButton(
                    onClick = onOpenMenu,
                    modifier = Modifier.size(40.dp).testTag("readerMenu"),
                ) {
                    Icon(Icons.Default.MoreVert, contentDescription = stringResource(R.string.cd_more_options))
                }
                androidx.compose.material3.DropdownMenu(
                    expanded = menuExpanded,
                    onDismissRequest = onDismissMenu,
                ) {
                    menuContent()
                }
            }
        }
    }
}

@Composable
internal fun ReaderOverviewBottomBar(
    currentPage: Int,
    totalPages: Int,
    chapterSummary: String?,
    chapterFractions: List<Float>,
    enabled: Boolean,
    onOpenContents: () -> Unit,
    onStepPage: (Int) -> Unit = {},
    onOpenPagePicker: () -> Unit,
    onScrubStart: () -> Unit,
    onScrubFinish: (Int) -> Unit,
    seamless: Boolean = false,
) {
    val safeTotal = totalPages.coerceAtLeast(1)
    var dragging by remember(safeTotal) { mutableStateOf(false) }
    var scrubPage by remember(safeTotal) { mutableIntStateOf(currentPage.coerceIn(0, safeTotal - 1)) }
    LaunchedEffect(currentPage, safeTotal) {
        if (!dragging) {
            scrubPage = currentPage.coerceIn(0, safeTotal - 1)
        }
    }
    val displayPage = if (dragging) scrubPage else currentPage.coerceIn(0, safeTotal - 1)
    val summaryText = if (dragging) "Jump to page ${displayPage + 1} of $safeTotal" else chapterSummary

    Surface(
        color = if (seamless) Color.Transparent else MaterialTheme.colorScheme.surfaceContainer.copy(alpha = 0.96f),
        tonalElevation = 0.dp,
    ) {
        Column(
            Modifier
                .fillMaxWidth()
                .padding(start = 10.dp, end = 12.dp, top = 6.dp, bottom = 12.dp),
            verticalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            if (!summaryText.isNullOrBlank()) {
                Text(
                    summaryText,
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.align(Alignment.CenterHorizontally).padding(horizontal = 16.dp),
                )
            }
            Row(
                Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                IconButton(
                    onClick = onOpenContents,
                    modifier = Modifier.testTag("readerContents"),
                ) {
                    Icon(Icons.AutoMirrored.Filled.List, contentDescription = stringResource(R.string.cd_contents_bookmarks_quotes))
                }
                ReaderScrubberTrack(
                    pageIndex = displayPage,
                    totalPages = safeTotal,
                    chapterFractions = chapterFractions,
                    enabled = safeTotal > 1 && enabled,
                    dragging = dragging,
                    onScrub = { page ->
                        if (!dragging) {
                            dragging = true
                            onScrubStart()
                        }
                        scrubPage = page
                    },
                    onCommit = { page ->
                        dragging = false
                        onScrubFinish(page)
                    },
                    modifier = Modifier.weight(1f),
                )
                TextButton(
                    onClick = onOpenPagePicker,
                    contentPadding = PaddingValues(horizontal = 8.dp),
                    modifier = Modifier.testTag("readerPagePicker"),
                ) {
                    Text(
                        "${displayPage + 1} / $safeTotal",
                        style = EntangleMonoTextStyle,
                    )
                }
            }
        }
    }
}

@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
private fun ReaderScrubberTrack(
    pageIndex: Int,
    totalPages: Int,
    chapterFractions: List<Float>,
    enabled: Boolean,
    dragging: Boolean,
    onScrub: (Int) -> Unit,
    onCommit: (Int) -> Unit,
    modifier: Modifier = Modifier,
) {
    val activeTrack = MaterialTheme.colorScheme.primary
    val inactiveTrack = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.16f)
    val dotColor = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.45f)
    val dotActiveColor = MaterialTheme.colorScheme.onPrimary
    val thumbRing = MaterialTheme.colorScheme.surface
    var widthPx by remember { mutableIntStateOf(1) }
    val latestOnScrub by rememberUpdatedState(onScrub)
    val latestOnCommit by rememberUpdatedState(onCommit)
    var lastDraggedPage by remember(totalPages) { mutableIntStateOf(pageIndex) }
    val thumbScale by animateFloatAsState(
        targetValue = if (dragging) 1.32f else 1f,
        animationSpec = MaterialTheme.motionScheme.fastSpatialSpec(),
        label = "scrubberThumbScale",
    )

    fun fractionToPage(x: Float): Int {
        val pad = widthPx * 0.02f
        val span = (widthPx - pad * 2f).coerceAtLeast(1f)
        val frac = ((x - pad) / span).coerceIn(0f, 1f)
        return (frac * (totalPages - 1)).roundToInt().coerceIn(0, (totalPages - 1).coerceAtLeast(0))
    }

    val progress = if (totalPages <= 1) 1f else pageIndex.toFloat() / (totalPages - 1).toFloat()

    Box(
        modifier
            .height(38.dp)
            .onSizeChanged { widthPx = it.width.coerceAtLeast(1) }
            .pointerInput(enabled, totalPages) {
                if (!enabled) return@pointerInput
                detectTapGestures { offset ->
                    val target = fractionToPage(offset.x)
                    latestOnCommit(target)
                }
            }.pointerInput(enabled, totalPages) {
                if (!enabled) return@pointerInput
                detectHorizontalDragGestures(
                    onDragStart = { start ->
                        lastDraggedPage = fractionToPage(start.x)
                        latestOnScrub(lastDraggedPage)
                    },
                    onHorizontalDrag = { change, _ ->
                        change.consume()
                        lastDraggedPage = fractionToPage(change.position.x)
                        latestOnScrub(lastDraggedPage)
                    },
                    onDragEnd = { latestOnCommit(lastDraggedPage) },
                    onDragCancel = { latestOnCommit(lastDraggedPage) },
                )
            },
        contentAlignment = Alignment.Center,
    ) {
        Canvas(Modifier.fillMaxWidth().height(20.dp)) {
            val hPad = 7.dp.toPx()
            val trackW = (size.width - hPad * 2f).coerceAtLeast(1f)
            val cy = size.height / 2f
            val trackH = 3.dp.toPx()
            drawRoundRect(
                color = inactiveTrack,
                topLeft = Offset(hPad, cy - trackH / 2f),
                size = Size(trackW, trackH),
                cornerRadius = CornerRadius(trackH, trackH),
            )
            if (totalPages > 1) {
                val fillW = (trackW * progress).coerceIn(0f, trackW)
                drawRoundRect(
                    color = activeTrack,
                    topLeft = Offset(hPad, cy - trackH / 2f),
                    size = Size(fillW, trackH),
                    cornerRadius = CornerRadius(trackH, trackH),
                )
            }
            chapterFractions.forEach { frac ->
                val x = hPad + frac.coerceIn(0f, 1f) * trackW
                val passed = frac <= progress + 0.005f
                drawCircle(
                    color = if (passed) dotActiveColor else dotColor,
                    radius = 1.6.dp.toPx(),
                    center = Offset(x, cy),
                )
            }
            val thumbX = hPad + progress.coerceIn(0f, 1f) * trackW
            val safeThumbScale = thumbScale.coerceAtLeast(0.1f)
            drawCircle(
                color = thumbRing,
                radius = 8.5.dp.toPx() * safeThumbScale,
                center = Offset(thumbX, cy),
            )
            drawCircle(
                color = activeTrack,
                radius = 6.5.dp.toPx() * safeThumbScale,
                center = Offset(thumbX, cy),
            )
        }
    }
}

@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
internal fun BoxScope.EpubFloatingSelectionPill(
    selection: EpubSelectionInfo?,
    canFindLinks: Boolean,
    onCopy: (String) -> Unit,
    onHighlight: (text: String, color: String) -> Unit,
    onNote: (String) -> Unit,
    onDictionary: (String) -> Unit,
    onSpeak: (String) -> Unit,
    onConnections: (String) -> Unit,
) {
    AnimatedVisibility(
        visible = selection != null,
        enter = fadeIn(MaterialTheme.motionScheme.fastEffectsSpec()),
        exit = fadeOut(MaterialTheme.motionScheme.fastEffectsSpec()),
        modifier =
            Modifier
                .align(if ((selection?.topFraction ?: 0.5f) > 0.28f) Alignment.TopCenter else Alignment.BottomCenter)
                .padding(horizontal = 16.dp, vertical = 72.dp),
    ) {
        val current = selection ?: return@AnimatedVisibility
        var showColors by remember(current.text) { mutableStateOf(false) }
        Surface(
            shape = RoundedCornerShape(18.dp),
            color = MaterialTheme.colorScheme.surfaceContainerHigh,
            tonalElevation = 6.dp,
            shadowElevation = 8.dp,
            border = BorderStroke(0.5.dp, MaterialTheme.colorScheme.outlineVariant),
            modifier = Modifier.widthIn(max = 420.dp),
        ) {
            Column(Modifier.padding(horizontal = 10.dp, vertical = 6.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Row(
                    Modifier.horizontalScroll(rememberScrollState()),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    TextButton(onClick = { onCopy(current.text) }) { Text(stringResource(R.string.reader_selection_copy)) }
                    TextButton(onClick = { showColors = !showColors }) { Text(stringResource(R.string.reader_selection_quote)) }
                    TextButton(onClick = { onNote(current.text) }) { Text(stringResource(R.string.reader_selection_note)) }
                    TextButton(onClick = { onDictionary(current.text) }) { Text(stringResource(R.string.reader_selection_dictionary)) }
                    TextButton(onClick = { onSpeak(current.text) }) { Text(stringResource(R.string.reader_selection_speak)) }
                    if (canFindLinks) {
                        TextButton(onClick = { onConnections(current.text) }) { Text(stringResource(R.string.reader_selection_links)) }
                    }
                }
                if (showColors) {
                    Row(
                        Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 8.dp, vertical = 4.dp),
                        horizontalArrangement = Arrangement.spacedBy(14.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text(
                            stringResource(R.string.reader_highlight),
                            style = MaterialTheme.typography.labelMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                        listOf(
                            "#FFF2AB" to Color(0xFFF3D250),
                            "#C7EDCF" to Color(0xFF81C784),
                            "#CBE2FA" to Color(0xFF64B5F6),
                            "#F9C6D7" to Color(0xFFF48FB1),
                        ).forEach { (key, swatch) ->
                            Surface(
                                onClick = { onHighlight(current.text, key) },
                                shape = CircleShape,
                                color = swatch,
                                border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
                                modifier = Modifier.size(28.dp),
                            ) {}
                        }
                    }
                }
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun ReaderAppearanceCardSheet(
    settings: ReadingSettings,
    isPdf: Boolean,
    isEpubFormatted: Boolean,
    isDarkTheme: Boolean,
    showOriginalPdf: Boolean,
    canTogglePdfMode: Boolean,
    onUpdateSettings: (ReadingSettings) -> Unit,
    onToggleOriginalPdf: (Boolean) -> Unit,
    onOpenGeneralSettings: () -> Unit,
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
                .heightIn(max = 620.dp)
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 22.dp, vertical = 12.dp),
            verticalArrangement = Arrangement.spacedBy(18.dp),
        ) {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Text(stringResource(R.string.reader_appearance_title), Modifier.weight(1f), style = MaterialTheme.typography.titleLarge)
                TextButton(onClick = onDismiss) { Text(stringResource(R.string.action_done)) }
            }

            // Color Mode swatches (uncongested clean row)
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Text(
                    stringResource(R.string.reader_color_mode),
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Row(
                    Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    ReaderTheme.entries.forEach { theme ->
                        val key = theme.id
                        val label = stringResource(theme.labelRes)
                        val swatch = theme.swatchColor()
                        val selected = settings.readerTheme == theme
                        Surface(
                            onClick = { onUpdateSettings(settings.copy(theme = key)) },
                            shape = RoundedCornerShape(14.dp),
                            color =
                                if (selected) {
                                    MaterialTheme.colorScheme.primaryContainer
                                } else {
                                    MaterialTheme.colorScheme.surfaceContainerLow
                                },
                            border =
                                BorderStroke(
                                    if (selected) 1.5.dp else 0.8.dp,
                                    if (selected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.outlineVariant,
                                ),
                            modifier = Modifier.testTag("readerTheme-$key"),
                        ) {
                            Row(
                                Modifier.padding(horizontal = 12.dp, vertical = 10.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                            ) {
                                Box(
                                    Modifier
                                        .size(16.dp)
                                        .clip(CircleShape)
                                        .background(swatch)
                                        .padding(1.dp),
                                )
                                Text(
                                    label,
                                    style = MaterialTheme.typography.labelLarge,
                                    color =
                                        if (selected) {
                                            MaterialTheme.colorScheme.onPrimaryContainer
                                        } else {
                                            MaterialTheme.colorScheme.onSurface
                                        },
                                )
                            }
                        }
                    }
                }
            }

            if (isEpubFormatted) {
                Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Text(
                        stringResource(R.string.reader_page_flipping),
                        style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    EntangleConnectedToggleGroup(
                        items = listOf("horizontal" to "Horizontal", "vertical" to "Vertical"),
                        selected = { (mode, _) -> settings.epubScrollMode == mode },
                        label = { (_, label) -> label },
                        onSelect = { (mode, _) -> onUpdateSettings(settings.copy(epubScrollMode = mode)) },
                        modifier = Modifier.fillMaxWidth(),
                    )
                }
            }

            if (canTogglePdfMode) {
                Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Text(
                        stringResource(R.string.reader_document_view),
                        style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    EntangleConnectedToggleGroup(
                        items = listOf(true to "Original PDF", false to "Reflowed text"),
                        selected = { (orig, _) -> showOriginalPdf == orig },
                        label = { (_, label) -> label },
                        onSelect = { (orig, _) -> onToggleOriginalPdf(orig) },
                        modifier = Modifier.fillMaxWidth(),
                    )
                }
            }

            if (!isPdf || !showOriginalPdf) {
                Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Text(
                        stringResource(R.string.reader_font_face),
                        style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    Row(
                        Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        listOf(
                            "merriweather" to "Merriweather",
                            "literata" to "Literata",
                            "serif" to "Serif",
                            "sans" to "Sans",
                            "mono" to "Mono",
                        ).forEach { (face, label) ->
                            val selected = settings.fontFace == face
                            Surface(
                                onClick = {
                                    onUpdateSettings(
                                        settings.copy(
                                            fontFace = face,
                                            serif = face != "sans" && face != "mono",
                                        ),
                                    )
                                },
                                shape = CircleShape,
                                color =
                                    if (selected) {
                                        MaterialTheme.colorScheme.primary
                                    } else {
                                        MaterialTheme.colorScheme.surfaceContainerLow
                                    },
                                border =
                                    if (selected) {
                                        null
                                    } else {
                                        BorderStroke(0.8.dp, MaterialTheme.colorScheme.outlineVariant)
                                    },
                            ) {
                                Text(
                                    label,
                                    style = MaterialTheme.typography.labelLarge,
                                    color = if (selected) MaterialTheme.colorScheme.onPrimary else MaterialTheme.colorScheme.onSurface,
                                    modifier = Modifier.padding(horizontal = 14.dp, vertical = 9.dp),
                                )
                            }
                        }
                    }
                }

                // Clean side-by-side steppers for Font Size & Line Spacing (uncongested!)
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    StepperControlBox(
                        label = stringResource(R.string.reader_font_size_label),
                        valueText = "${settings.fontSize.toInt()}",
                        canDecrement = settings.fontSize > 12f,
                        canIncrement = settings.fontSize < 32f,
                        onDecrement = { onUpdateSettings(settings.copy(fontSize = (settings.fontSize - 1f).coerceAtLeast(12f))) },
                        onIncrement = { onUpdateSettings(settings.copy(fontSize = (settings.fontSize + 1f).coerceAtMost(32f))) },
                        modifier = Modifier.weight(1f),
                    )
                    StepperControlBox(
                        label = stringResource(R.string.reader_line_spacing_label),
                        valueText = "${(settings.lineSpacing * 100f).roundToInt()}%",
                        canDecrement = settings.lineSpacing > 1.05f,
                        canIncrement = settings.lineSpacing < 2.15f,
                        onDecrement = {
                            val next = (((settings.lineSpacing - 0.1f).coerceAtLeast(1.0f)) * 10f).roundToInt() / 10f
                            onUpdateSettings(settings.copy(lineSpacing = next))
                        },
                        onIncrement = {
                            val next = (((settings.lineSpacing + 0.1f).coerceAtMost(2.2f)) * 10f).roundToInt() / 10f
                            onUpdateSettings(settings.copy(lineSpacing = next))
                        },
                        modifier = Modifier.weight(1f),
                    )
                }

                Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Text(
                        "FONT THICKNESS",
                        style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    EntangleConnectedToggleGroup(
                        items = listOf(300 to "Light", 400 to "Regular", 500 to "Medium", 600 to "Bold"),
                        selected = { (w, _) -> settings.fontWeight == w },
                        label = { (_, label) -> label },
                        onSelect = { (w, _) -> onUpdateSettings(settings.copy(fontWeight = w)) },
                        modifier = Modifier.fillMaxWidth(),
                    )
                }

                Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Text(
                        stringResource(R.string.reader_text_align),
                        style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    EntangleConnectedToggleGroup(
                        items = listOf("original" to "Original", "justify" to "Justify", "left" to "Left"),
                        selected = { (mode, _) -> settings.textAlign == mode },
                        label = { (_, label) -> label },
                        onSelect = { (mode, _) ->
                            onUpdateSettings(
                                settings.copy(
                                    textAlign = mode,
                                    justifyText = mode != "left",
                                ),
                            )
                        },
                        modifier = Modifier.fillMaxWidth(),
                    )
                }

                Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Text(
                        stringResource(R.string.reader_page_margins),
                        style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    EntangleConnectedToggleGroup(
                        items = listOf("compact" to "Compact", "standard" to "Standard", "wide" to "Wide"),
                        selected = { (mode, _) -> settings.pageMargins == mode },
                        label = { (_, label) -> label },
                        onSelect = { (mode, _) -> onUpdateSettings(settings.copy(pageMargins = mode)) },
                        modifier = Modifier.fillMaxWidth(),
                    )
                }

                if (isEpubFormatted) {
                    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                        Column(Modifier.weight(1f)) {
                            Text(stringResource(R.string.reader_two_pages_landscape), style = MaterialTheme.typography.bodyMedium)
                            Text(
                                "Show a two-column spread on wide screens",
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                        Switch(
                            checked = settings.twoPageLandscape,
                            onCheckedChange = { onUpdateSettings(settings.copy(twoPageLandscape = it)) },
                        )
                    }
                }
            }

            if (isPdf && showOriginalPdf) {
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                    Text(stringResource(R.string.reader_paper_fold), Modifier.weight(1f), style = MaterialTheme.typography.bodyMedium)
                    Switch(checked = settings.pageFold, onCheckedChange = { onUpdateSettings(settings.copy(pageFold = it)) })
                }
                if (isDarkTheme) {
                    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                        Column(Modifier.weight(1f)) {
                            Text(stringResource(R.string.reader_dark_pdf_pages), style = MaterialTheme.typography.bodyMedium)
                            Text(
                                "Invert bright white PDFs in dark mode",
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                        Switch(
                            checked = settings.pdfNightInvert,
                            onCheckedChange = { onUpdateSettings(settings.copy(pdfNightInvert = it)) },
                        )
                    }
                }
            }

            HorizontalDivider()

            FilledTonalButton(
                onClick = {
                    onDismiss()
                    onOpenGeneralSettings()
                },
                modifier = Modifier.fillMaxWidth(),
            ) {
                Text(stringResource(R.string.reader_general_settings))
            }
            Spacer(Modifier.height(6.dp))
        }
    }
}

@Composable
private fun StepperControlBox(
    label: String,
    valueText: String,
    canDecrement: Boolean,
    canIncrement: Boolean,
    onDecrement: () -> Unit,
    onIncrement: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Column(modifier, verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Text(label, style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
        Surface(
            shape = RoundedCornerShape(14.dp),
            color = MaterialTheme.colorScheme.surfaceContainerLow,
            border = BorderStroke(0.8.dp, MaterialTheme.colorScheme.outlineVariant),
        ) {
            Row(
                Modifier.fillMaxWidth().padding(horizontal = 4.dp, vertical = 2.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                IconButton(onClick = onDecrement, enabled = canDecrement) {
                    Text("−", style = MaterialTheme.typography.titleLarge)
                }
                Text(valueText, style = MaterialTheme.typography.titleMedium)
                IconButton(onClick = onIncrement, enabled = canIncrement) {
                    Text("+", style = MaterialTheme.typography.titleLarge)
                }
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun HighlightNoteSheet(
    quote: String,
    existing: ReaderAnnotation? = null,
    onSave: (note: String, color: String) -> Unit,
    onDelete: (() -> Unit)? = null,
    onDismiss: () -> Unit,
) {
    var noteText by remember(quote, existing?.id) { mutableStateOf(existing?.note.orEmpty()) }
    var color by remember(quote, existing?.id) { mutableStateOf(existing?.color?.ifBlank { "#FFF2AB" } ?: "#FFF2AB") }
    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
        containerColor = MaterialTheme.colorScheme.surfaceContainerLow,
    ) {
        Column(
            Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 12.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp),
        ) {
            Text(if (existing == null) "Save quote & note" else "Edit highlight", style = MaterialTheme.typography.titleLarge)
            Surface(
                shape = RoundedCornerShape(12.dp),
                color = MaterialTheme.colorScheme.surfaceContainerLow,
                modifier = Modifier.fillMaxWidth(),
            ) {
                Text(
                    quote,
                    style = MaterialTheme.typography.bodyMedium,
                    maxLines = 4,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.padding(14.dp),
                )
            }
            Row(horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically) {
                Text(stringResource(R.string.reader_color), style = MaterialTheme.typography.labelLarge)
                listOf(
                    "#FFF2AB" to Color(0xFFF3D250),
                    "#C7EDCF" to Color(0xFF81C784),
                    "#CBE2FA" to Color(0xFF64B5F6),
                    "#F9C6D7" to Color(0xFFF48FB1),
                ).forEach { (key, swatch) ->
                    Surface(
                        onClick = { color = key },
                        shape = CircleShape,
                        color = swatch,
                        border =
                            BorderStroke(
                                if (color.equals(key, ignoreCase = true)) 2.5.dp else 1.dp,
                                if (color.equals(key, ignoreCase = true)) {
                                    MaterialTheme.colorScheme.primary
                                } else {
                                    MaterialTheme.colorScheme.outlineVariant
                                },
                            ),
                        modifier = Modifier.size(32.dp),
                    ) {}
                }
            }
            OutlinedTextField(
                value = noteText,
                onValueChange = { noteText = it },
                label = { Text(stringResource(R.string.reader_note_optional)) },
                minLines = 2,
                maxLines = 5,
                modifier = Modifier.fillMaxWidth(),
            )
            Row(
                Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(10.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                if (onDelete != null) {
                    OutlinedButton(
                        onClick = onDelete,
                        colors = ButtonDefaults.outlinedButtonColors(contentColor = MaterialTheme.colorScheme.error),
                    ) { Text(stringResource(R.string.action_delete)) }
                }
                Spacer(Modifier.weight(1f))
                TextButton(onClick = onDismiss) { Text(stringResource(R.string.action_cancel)) }
                Button(onClick = { onSave(noteText.trim(), color) }) { Text(stringResource(R.string.action_save)) }
            }
        }
    }
}

@Composable
internal fun HeadphonesIcon(
    active: Boolean,
    modifier: Modifier = Modifier,
) {
    val tint = if (active) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant
    Canvas(modifier.size(20.dp)) {
        val w = size.width
        val h = size.height
        val stroke = 1.8.dp.toPx()
        drawArc(
            color = tint,
            startAngle = 180f,
            sweepAngle = 180f,
            useCenter = false,
            topLeft = Offset(w * 0.16f, h * 0.14f),
            size = Size(w * 0.68f, h * 0.72f),
            style = Stroke(width = stroke, cap = StrokeCap.Round, join = StrokeJoin.Round),
        )
        val cupWidth = w * 0.2f
        val cupHeight = h * 0.34f
        val cupRadius = CornerRadius(w * 0.08f, w * 0.08f)
        val cupStyle = if (active) Fill else Stroke(width = stroke, join = StrokeJoin.Round)
        drawRoundRect(
            color = tint,
            topLeft = Offset(w * 0.12f, h * 0.5f),
            size = Size(cupWidth, cupHeight),
            cornerRadius = cupRadius,
            style = cupStyle,
        )
        drawRoundRect(
            color = tint,
            topLeft = Offset(w * 0.68f, h * 0.5f),
            size = Size(cupWidth, cupHeight),
            cornerRadius = cupRadius,
            style = cupStyle,
        )
    }
}
