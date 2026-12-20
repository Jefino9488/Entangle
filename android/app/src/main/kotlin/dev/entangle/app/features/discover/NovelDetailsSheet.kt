package dev.entangle.app.features.discover

import android.content.Intent
import android.os.Build
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Search
import androidx.compose.material3.Button
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.LocalContentColor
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
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.blur
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.core.net.toUri
import coil.compose.AsyncImage
import dev.entangle.app.R
import dev.entangle.app.data.DiscoverCatalogHint
import dev.entangle.app.data.LocalLibraryRepository
import dev.entangle.app.data.NovelStreamStore
import kotlinx.coroutines.CancellationException
import java.util.Locale

private enum class NovelSheetTab(
    val title: String,
) {
    Novel("Novel"),
    Reviews("Reviews"),
    Chapters("Chapters"),
}

private enum class ChapterReadFilter(
    val label: String,
) {
    All("All"),
    Unread("Unread"),
    Read("Read"),
}

internal fun providerSupportsReviews(provider: ArchiveCatalogue): Boolean =
    provider in
        setOf(
            ArchiveCatalogue.Chikari,
            ArchiveCatalogue.NovelBuddy,
            ArchiveCatalogue.NovelBin,
            ArchiveCatalogue.FreeWebNovel,
            ArchiveCatalogue.LibRead,
            ArchiveCatalogue.BrightNovel,
            ArchiveCatalogue.WuxiaClick,
            ArchiveCatalogue.PawRead,
        )

@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
internal fun NovelResultSheet(
    provider: ArchiveCatalogue,
    book: CatalogueBook,
    details: NovelDetails?,
    loading: Boolean,
    failed: Boolean,
    streamStore: NovelStreamStore,
    onRetry: () -> Unit,
    onStreamChapter: (Int) -> Unit,
    onDownloadNovel: (List<RemoteChapter>, Boolean) -> Unit,
    onDownloadManga: (List<RemoteChapter>) -> Unit,
    dismiss: () -> Unit,
) {
    val context = LocalContext.current
    val key = remember(provider, book) { novelStreamKey(provider, book) }
    var bookmarked by remember(key) { mutableStateOf(streamStore.isBookmarked(key)) }
    val readIds = remember(key, details) { streamStore.readChapterIds(key) }
    val savedIndex =
        remember(key, details) {
            val maxIdx = ((details?.chapters?.size ?: 1) - 1).coerceAtLeast(0)
            (streamStore.load(key)?.chapterIndex ?: 0).coerceIn(0, maxIdx)
        }
    val hasReviews = providerSupportsReviews(provider)
    val tabs =
        remember(hasReviews, details) {
            buildList {
                add(NovelSheetTab.Novel)
                if (hasReviews && provider != ArchiveCatalogue.MangaDex) add(NovelSheetTab.Reviews)
                add(NovelSheetTab.Chapters)
            }
        }
    var activeTab by remember(book) { mutableStateOf(NovelSheetTab.Novel) }
    var synopsisExpanded by remember(book) { mutableStateOf(false) }
    var skipIndexing by remember(book) { mutableStateOf(true) }
    var showFullPoster by remember(book) { mutableStateOf(false) }

    var reviews by remember(book) { mutableStateOf<List<NovelReview>?>(null) }
    var loadingReviews by remember(book) { mutableStateOf(false) }
    var chapterQuery by remember(book) { mutableStateOf("") }
    var sortDescending by remember(book) { mutableStateOf(false) }
    var readFilter by remember(book) { mutableStateOf(ChapterReadFilter.All) }
    val selectedIds = remember(book) { mutableStateListOf<String>() }

    LaunchedEffect(activeTab, details) {
        if (activeTab == NovelSheetTab.Reviews && reviews == null && details != null && !loadingReviews) {
            loadingReviews = true
            try {
                reviews = loadNovelReviewsForProvider(provider, book, details, page = 1)
            } catch (cancel: CancellationException) {
                throw cancel
            } catch (_: Exception) {
                reviews = emptyList()
            } finally {
                loadingReviews = false
            }
        }
    }

    val chapters = details?.chapters
    val displayTitle = book.title
    val displayAuthor = details?.author?.ifBlank { book.author } ?: book.author
    val displayCover = details?.coverUrl?.takeIf { it.isNotBlank() } ?: book.cover
    val displayStatus = details?.status?.ifBlank { "" }.orEmpty()
    val displayLatest = chapters?.lastOrNull()?.title.orEmpty()
    val isManga = provider == ArchiveCatalogue.MangaDex
    val selectionCap = if (isManga) 25 else 500

    ModalBottomSheet(
        onDismissRequest = dismiss,
        sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
        dragHandle = null,
        containerColor = MaterialTheme.colorScheme.surface,
    ) {
        Box(Modifier.fillMaxWidth().fillMaxHeight(0.92f)) {
            Column(Modifier.fillMaxSize()) {
                SheetHeroBackdropHeader(
                    title = displayTitle,
                    subtitle =
                        listOf(displayAuthor, provider.label.substringBefore(" ("))
                            .filter { it.isNotBlank() }
                            .joinToString(" · "),
                    coverUrl = displayCover,
                    statusLine = displayStatus,
                    secondaryLine = if (displayLatest.isNotBlank()) "Latest: $displayLatest" else "",
                    loadingLabel = if (loading && displayLatest.isBlank()) "Loading details & chapters…" else "",
                    onPosterClick = { showFullPoster = true },
                )

                SheetQuickActionBar(
                    bookmarked = bookmarked,
                    openLabel = "Open",
                    onToggleBookmark = {
                        bookmarked = !bookmarked
                        streamStore.setBookmarked(key, bookmarked)
                    },
                    onOpen = {
                        runCatching {
                            context.startActivity(
                                Intent(Intent.ACTION_VIEW, book.url.toUri()).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
                            )
                        }
                    },
                    onShare = { shareBookLink(context, displayTitle, book.url) },
                )

                // Segmented Pill Tabs: Novel | Reviews | Chapters
                Row(
                    Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 16.dp, vertical = 10.dp),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    tabs.forEach { tab ->
                        val selected = activeTab == tab
                        val tabText =
                            if (tab == NovelSheetTab.Chapters && chapters != null) {
                                "${tab.title} (${chapters.size})"
                            } else {
                                tab.title
                            }
                        Surface(
                            shape = RoundedCornerShape(999.dp),
                            color =
                                if (selected) {
                                    MaterialTheme.colorScheme.onSurface
                                } else {
                                    Color.Transparent
                                },
                            modifier = Modifier.clip(RoundedCornerShape(999.dp)).clickable { activeTab = tab },
                        ) {
                            Text(
                                tabText,
                                style = MaterialTheme.typography.labelLarge.copy(fontWeight = FontWeight.SemiBold),
                                color =
                                    if (selected) {
                                        MaterialTheme.colorScheme.surface
                                    } else {
                                        MaterialTheme.colorScheme.onSurfaceVariant
                                    },
                                modifier = Modifier.padding(horizontal = 14.dp, vertical = 7.dp),
                            )
                        }
                    }
                }

                // Tab Body
                Box(Modifier.weight(1f).fillMaxWidth()) {
                    when {
                        failed && details == null ->
                            Column(
                                Modifier.align(Alignment.Center).padding(24.dp),
                                horizontalAlignment = Alignment.CenterHorizontally,
                                verticalArrangement = Arrangement.spacedBy(10.dp),
                            ) {
                                Text(
                                    "Couldn’t load details from ${provider.label}.",
                                    style = MaterialTheme.typography.bodyMedium,
                                    textAlign = TextAlign.Center,
                                )
                                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                    FilledTonalButton(onClick = onRetry) { Text(stringResource(R.string.novel_reader_retry)) }
                                    OutlinedButton(onClick = {
                                        runCatching {
                                            context.startActivity(
                                                Intent(Intent.ACTION_VIEW, book.url.toUri()).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
                                            )
                                        }
                                    }) { Text(stringResource(R.string.novel_open_page)) }
                                }
                            }
                        activeTab == NovelSheetTab.Novel ->
                            Column(
                                Modifier
                                    .fillMaxSize()
                                    .verticalScroll(rememberScrollState())
                                    .padding(horizontal = 16.dp, vertical = 4.dp),
                                verticalArrangement = Arrangement.spacedBy(12.dp),
                            ) {
                                // 3-Column Metrics Strip (Views | Rating ★ | Chapters)
                                Row(
                                    Modifier.fillMaxWidth().padding(vertical = 4.dp),
                                    horizontalArrangement = Arrangement.SpaceEvenly,
                                ) {
                                    MetricColumn(
                                        value = details?.views?.let(::formatCompactNumber) ?: "No Data",
                                        label = stringResource(R.string.novel_stat_views),
                                        modifier = Modifier.weight(1f),
                                    )
                                    val ratingStr =
                                        details?.rating?.let { String.format(Locale.US, "%.2f★", it) }
                                            ?: book.rating.ifBlank { "No Data" }
                                    val votesStr =
                                        details?.ratingCount?.takeIf { it > 0 }?.let { "$it votes" } ?: "Rating"
                                    MetricColumn(
                                        value = ratingStr,
                                        label = votesStr,
                                        modifier = Modifier.weight(1f),
                                    )
                                    MetricColumn(
                                        value = chapters?.size?.toString() ?: if (loading) "…" else "—",
                                        label = stringResource(R.string.novel_stat_chapters),
                                        modifier = Modifier.weight(1f),
                                    )
                                }
                                HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.6f))
                                if (!details?.description.isNullOrBlank()) {
                                    Text(
                                        details!!.description,
                                        style = MaterialTheme.typography.bodyMedium,
                                        color = MaterialTheme.colorScheme.onSurface,
                                        maxLines = if (synopsisExpanded) Int.MAX_VALUE else 7,
                                        overflow = TextOverflow.Ellipsis,
                                        modifier = Modifier.fillMaxWidth().clickable { synopsisExpanded = !synopsisExpanded },
                                    )
                                } else if (loading) {
                                    Row(
                                        verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                                    ) {
                                        CircularProgressIndicator(Modifier.size(16.dp), strokeWidth = 2.dp)
                                        Text(
                                            "Fetching synopsis…",
                                            style = MaterialTheme.typography.bodySmall,
                                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                                        )
                                    }
                                }
                                val tags = details?.tags.orEmpty()
                                if (tags.isNotEmpty()) {
                                    FlowRow(
                                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                                        verticalArrangement = Arrangement.spacedBy(8.dp),
                                    ) {
                                        tags.forEach { tag ->
                                            Surface(
                                                shape = RoundedCornerShape(8.dp),
                                                color = MaterialTheme.colorScheme.surfaceContainerHigh,
                                            ) {
                                                Text(
                                                    tag,
                                                    style = MaterialTheme.typography.labelMedium,
                                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                                    modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp),
                                                )
                                            }
                                        }
                                    }
                                }
                                if (!isManga) {
                                    Row(
                                        Modifier.fillMaxWidth().padding(top = 4.dp),
                                        verticalAlignment = Alignment.CenterVertically,
                                    ) {
                                        Column(Modifier.weight(1f)) {
                                            Text(stringResource(R.string.novel_fast_download), style = MaterialTheme.typography.bodyMedium)
                                            Text(
                                                "Import bundled chapters into Home immediately",
                                                style = MaterialTheme.typography.labelSmall,
                                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                            )
                                        }
                                        Switch(checked = skipIndexing, onCheckedChange = { skipIndexing = it })
                                    }
                                }
                                Spacer(Modifier.height(8.dp))
                            }
                        activeTab == NovelSheetTab.Reviews ->
                            when {
                                loadingReviews ->
                                    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                                        CircularProgressIndicator(Modifier.size(28.dp))
                                    }
                                reviews.isNullOrEmpty() ->
                                    Box(Modifier.fillMaxSize().padding(24.dp), contentAlignment = Alignment.Center) {
                                        Text(
                                            "No reviews posted yet for this novel.",
                                            style = MaterialTheme.typography.bodyMedium,
                                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                                        )
                                    }
                                else ->
                                    LazyColumn(
                                        Modifier.fillMaxSize(),
                                        contentPadding = PaddingValues(16.dp),
                                        verticalArrangement = Arrangement.spacedBy(14.dp),
                                    ) {
                                        items(reviews!!) { review ->
                                            ReviewCard(review)
                                        }
                                    }
                            }
                        activeTab == NovelSheetTab.Chapters ->
                            when {
                                chapters == null ->
                                    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                                        CircularProgressIndicator(Modifier.size(28.dp))
                                    }
                                chapters.isEmpty() ->
                                    Box(Modifier.fillMaxSize().padding(24.dp), contentAlignment = Alignment.Center) {
                                        Text(
                                            stringResource(R.string.novel_no_chapters, provider.label),
                                            style = MaterialTheme.typography.bodyMedium,
                                        )
                                    }
                                else -> {
                                    val filtered =
                                        remember(chapters, chapterQuery, sortDescending, readFilter, readIds) {
                                            val indexed = chapters.mapIndexed { idx, ch -> idx to ch }
                                            val byFilter =
                                                when (readFilter) {
                                                    ChapterReadFilter.All -> indexed
                                                    ChapterReadFilter.Read -> indexed.filter { (_, ch) -> ch.id in readIds }
                                                    ChapterReadFilter.Unread -> indexed.filter { (_, ch) -> ch.id !in readIds }
                                                }
                                            val q = chapterQuery.trim()
                                            val searched =
                                                if (q.isEmpty()) {
                                                    byFilter
                                                } else {
                                                    byFilter.filter { (_, ch) ->
                                                        ch.title.contains(q, ignoreCase = true) || ch.number.contains(q, ignoreCase = true)
                                                    }
                                                }
                                            if (sortDescending) searched.reversed() else searched
                                        }
                                    Column(Modifier.fillMaxSize().padding(horizontal = 16.dp)) {
                                        Row(
                                            Modifier.fillMaxWidth(),
                                            verticalAlignment = Alignment.CenterVertically,
                                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                                        ) {
                                            OutlinedTextField(
                                                value = chapterQuery,
                                                onValueChange = { chapterQuery = it },
                                                placeholder = { Text(stringResource(R.string.novel_search_chapters)) },
                                                leadingIcon = {
                                                    Icon(
                                                        Icons.Default.Search,
                                                        contentDescription = null,
                                                        modifier = Modifier.size(18.dp),
                                                    )
                                                },
                                                singleLine = true,
                                                shape = RoundedCornerShape(12.dp),
                                                modifier = Modifier.weight(1f),
                                            )
                                            OutlinedButton(
                                                onClick = { sortDescending = !sortDescending },
                                                contentPadding = PaddingValues(horizontal = 10.dp, vertical = 10.dp),
                                            ) {
                                                Text(if (sortDescending) "Newest" else "Oldest")
                                            }
                                        }
                                        Row(
                                            Modifier
                                                .fillMaxWidth()
                                                .horizontalScroll(rememberScrollState())
                                                .padding(vertical = 6.dp),
                                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                                        ) {
                                            ChapterReadFilter.entries.forEach { f ->
                                                FilterChip(
                                                    selected = readFilter == f,
                                                    onClick = { readFilter = f },
                                                    label = { Text(f.label) },
                                                )
                                            }
                                            if (selectedIds.isNotEmpty()) {
                                                FilterChip(
                                                    selected = false,
                                                    onClick = { selectedIds.clear() },
                                                    label = { Text(stringResource(R.string.novel_clear_selection, selectedIds.size)) },
                                                )
                                            }
                                        }
                                        LazyColumn(Modifier.weight(1f).fillMaxWidth()) {
                                            items(filtered, key = { (idx, ch) -> "${idx}_${ch.id}" }) { (origIdx, ch) ->
                                                val isChecked = ch.id in selectedIds
                                                val isRead = ch.id in readIds
                                                Row(
                                                    Modifier
                                                        .fillMaxWidth()
                                                        .clickable {
                                                            if (isManga) {
                                                                if (isChecked) {
                                                                    selectedIds.remove(ch.id)
                                                                } else if (selectedIds.size < selectionCap) {
                                                                    selectedIds.add(ch.id)
                                                                }
                                                            } else {
                                                                onStreamChapter(origIdx)
                                                            }
                                                        }.padding(vertical = 4.dp),
                                                    verticalAlignment = Alignment.CenterVertically,
                                                ) {
                                                    Checkbox(
                                                        checked = isChecked,
                                                        onCheckedChange = { checked ->
                                                            if (checked && selectedIds.size < selectionCap) {
                                                                selectedIds.add(ch.id)
                                                            } else {
                                                                selectedIds.remove(ch.id)
                                                            }
                                                        },
                                                    )
                                                    Column(Modifier.weight(1f)) {
                                                        Text(
                                                            ch.title,
                                                            style = MaterialTheme.typography.bodyMedium,
                                                            color =
                                                                if (isRead) {
                                                                    MaterialTheme.colorScheme.onSurfaceVariant
                                                                } else {
                                                                    MaterialTheme.colorScheme.onSurface
                                                                },
                                                            maxLines = 2,
                                                            overflow = TextOverflow.Ellipsis,
                                                        )
                                                        if (ch.dateOfRelease.isNotBlank() || isRead) {
                                                            Text(
                                                                listOfNotNull(
                                                                    ch.dateOfRelease.takeIf { it.isNotBlank() },
                                                                    if (isRead) "Read" else null,
                                                                ).joinToString(" · "),
                                                                style = MaterialTheme.typography.labelSmall,
                                                                color = MaterialTheme.colorScheme.primary,
                                                            )
                                                        }
                                                    }
                                                    TextButton(onClick = {
                                                        if (isManga) {
                                                            onDownloadManga(listOf(ch))
                                                        } else {
                                                            onDownloadNovel(listOf(ch), skipIndexing)
                                                        }
                                                    }) {
                                                        Text(stringResource(R.string.novel_get))
                                                    }
                                                }
                                            }
                                        }
                                    }
                                }
                            }
                    }
                }

                // Pinned QuickNovel-style Bottom Bar (Read / Stream + Download)
                Surface(
                    color = MaterialTheme.colorScheme.surfaceContainer,
                    modifier = Modifier.fillMaxWidth().navigationBarsPadding(),
                ) {
                    Column {
                        HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.5f))
                        Row(
                            Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 16.dp, vertical = 10.dp),
                            horizontalArrangement = Arrangement.spacedBy(10.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            if (!isManga) {
                                val readLabel =
                                    if (savedIndex > 0 && !chapters.isNullOrEmpty()) {
                                        "Continue Ch. ${chapters
                                            .getOrNull(
                                                savedIndex,
                                            )?.number
                                            ?.ifBlank { "${savedIndex + 1}" } ?: (savedIndex + 1)}"
                                    } else {
                                        "Read · Stream"
                                    }
                                Button(
                                    enabled = !chapters.isNullOrEmpty(),
                                    onClick = { onStreamChapter(savedIndex) },
                                    shape = RoundedCornerShape(14.dp),
                                    modifier = Modifier.weight(1f).height(48.dp),
                                ) {
                                    Text(readLabel, fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                }
                            }
                            val batchToDownload =
                                remember(chapters, selectedIds.toList(), isManga) {
                                    when {
                                        chapters.isNullOrEmpty() -> emptyList()
                                        selectedIds.isNotEmpty() -> chapters.filter { it.id in selectedIds }
                                        isManga -> chapters.take(5)
                                        else -> chapters.take(25)
                                    }
                                }
                            val downloadLabel =
                                when {
                                    selectedIds.isNotEmpty() -> "Download (${selectedIds.size})"
                                    chapters.isNullOrEmpty() -> "Download"
                                    isManga -> "Get Ch. 1–${batchToDownload.size}"
                                    chapters.size <= 25 -> "Download (${chapters.size})"
                                    else -> "Download Ch. 1–25"
                                }
                            FilledTonalButton(
                                enabled = batchToDownload.isNotEmpty(),
                                onClick = {
                                    if (isManga) {
                                        onDownloadManga(batchToDownload)
                                    } else {
                                        onDownloadNovel(batchToDownload, skipIndexing)
                                    }
                                },
                                shape = RoundedCornerShape(14.dp),
                                modifier = Modifier.weight(1f).height(48.dp),
                            ) {
                                Text(downloadLabel, maxLines = 1, overflow = TextOverflow.Ellipsis)
                            }
                        }
                    }
                }
            }

            SheetFullPosterOverlay(
                visible = showFullPoster && displayCover != null,
                coverUrl = displayCover,
                title = displayTitle,
                onDismiss = { showFullPoster = false },
            )
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
internal fun BookResultSheet(
    provider: ArchiveCatalogue,
    book: CatalogueBook,
    files: List<CatalogueFile>?,
    description: String,
    failed: Boolean,
    streamStore: NovelStreamStore,
    onRetry: () -> Unit,
    onDownloadFile: (CatalogueFile, Boolean) -> Unit,
    onStreamFile: (CatalogueFile) -> Unit,
    onDownloadIntercepted: (title: String, InterceptedDownload, skipIndexing: Boolean, isStream: Boolean) -> Unit,
    onStreamWebUrl: (title: String, url: String) -> Unit,
    onHintExtracted: (String, DiscoverCatalogHint) -> Unit,
    dismiss: () -> Unit,
) {
    val context = LocalContext.current
    val key = remember(provider, book) { novelStreamKey(provider, book) }
    var bookmarked by remember(key) { mutableStateOf(streamStore.isBookmarked(key)) }
    var skipIndexing by remember(book) { mutableStateOf(false) }
    var synopsisExpanded by remember(book) { mutableStateOf(false) }
    var showFullPoster by remember(book) { mutableStateOf(false) }

    var scraped by remember(book) { mutableStateOf<ProviderScrapedDetails?>(null) }
    var bgLoading by remember(book) { mutableStateOf(provider.usesWebBrowser) }
    var bgError by remember(book) { mutableStateOf<String?>(null) }
    var websiteVisible by remember(book) { mutableStateOf(false) }
    var downloadSeq by remember(book) { mutableLongStateOf(0L) }
    var downloadCommand by remember(book) { mutableStateOf<ProviderDownloadCommand?>(null) }
    var actionStatus by remember(book) { mutableStateOf<String?>(null) }

    val displayTitle = scraped?.title?.ifBlank { book.title } ?: book.title
    val displayAuthor = scraped?.author?.ifBlank { book.author } ?: book.author
    val displayCover = scraped?.cover ?: book.cover
    val displayDescription = scraped?.description?.ifBlank { description } ?: description
    val displayRating = scraped?.rating?.ifBlank { book.rating } ?: book.rating
    val allProps = scraped?.properties.orEmpty()
    val pagesProp = allProps.firstOrNull { (k, _) -> k.equals("Pages", ignoreCase = true) }?.second.orEmpty()
    val yearProp =
        allProps
            .firstOrNull { (k, _) -> k.equals("Year", ignoreCase = true) }
            ?.second
            .orEmpty()
            .ifBlank { book.year }
    val langProp =
        allProps
            .firstOrNull { (k, _) -> k.equals("Language", ignoreCase = true) }
            ?.second
            .orEmpty()
            .ifBlank { book.language }
    val primaryDirect = files?.firstOrNull()
    val primaryWeb = scraped?.formats?.firstOrNull()
    val formatMetric =
        primaryWeb?.format?.takeIf { it.isNotBlank() }
            ?: primaryDirect?.filename?.substringAfterLast('.')?.uppercase()
            ?: book.formatLabel.ifBlank { "Book" }
    val sizeMetric =
        primaryWeb?.size?.takeIf { it.isNotBlank() }
            ?: book.fileSizeLabel.takeIf { it.isNotBlank() }
            ?: langProp.ifBlank { "—" }
    val tags =
        remember(allProps) {
            allProps
                .filter { (k, _) ->
                    k.contains("categor", ignoreCase = true) ||
                        k.contains("subject", ignoreCase = true) ||
                        k.contains("genre", ignoreCase = true)
                }.flatMap { (_, v) -> v.split(',', ';', '|', '-', '/') }
                .map { it.trim() }
                .filter { it.length in 2..40 }
                .distinct()
        }
    val compactMeta =
        remember(allProps) {
            val seenValues = mutableSetOf<String>()
            allProps
                .filterNot { (k, _) ->
                    val lower = k.lowercase()
                    "categor" in lower ||
                        "subject" in lower ||
                        "genre" in lower ||
                        lower == "content type" ||
                        lower == "year" ||
                        lower == "language" ||
                        lower == "file" ||
                        lower == "pages"
                }.mapNotNull { (k, v) ->
                    val trimmed = v.trim()
                    if (trimmed.isBlank() || !seenValues.add(trimmed.lowercase())) {
                        null
                    } else {
                        "${k.replace("ISBN, ASIN, ISSN", "ID")}: $trimmed"
                    }
                }.take(4)
        }

    ModalBottomSheet(
        onDismissRequest = dismiss,
        sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
        dragHandle = null,
        containerColor = MaterialTheme.colorScheme.surface,
    ) {
        Box(Modifier.fillMaxWidth().fillMaxHeight(0.92f)) {
            Column(Modifier.fillMaxSize()) {
                SheetHeroBackdropHeader(
                    title = displayTitle,
                    subtitle =
                        listOf(displayAuthor, provider.label)
                            .filter { it.isNotBlank() }
                            .joinToString(" · "),
                    coverUrl = displayCover,
                    statusLine =
                        listOfNotNull(
                            scraped?.subtitle?.takeIf { it.isNotBlank() },
                            book.metadata.takeIf { scraped?.subtitle.isNullOrBlank() && it.isNotBlank() },
                        ).firstOrNull().orEmpty(),
                    secondaryLine =
                        listOfNotNull(
                            yearProp.takeIf { it.isNotBlank() },
                            langProp.takeIf { it.isNotBlank() },
                        ).joinToString(" · "),
                    loadingLabel =
                        if ((provider.usesWebBrowser && bgLoading && scraped == null) ||
                            (!provider.usesWebBrowser && files == null && !failed)
                        ) {
                            "Loading details & formats from ${provider.label}…"
                        } else {
                            ""
                        },
                    onPosterClick = { showFullPoster = true },
                )

                SheetQuickActionBar(
                    bookmarked = bookmarked,
                    openLabel = if (provider.usesWebBrowser && websiteVisible) "Hide web" else "Open",
                    onToggleBookmark = {
                        bookmarked = !bookmarked
                        streamStore.setBookmarked(key, bookmarked)
                    },
                    onOpen = {
                        if (provider.usesWebBrowser) {
                            websiteVisible = !websiteVisible
                        } else {
                            runCatching {
                                context.startActivity(
                                    Intent(Intent.ACTION_VIEW, book.url.toUri()).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
                                )
                            }
                        }
                    },
                    onShare = { shareBookLink(context, displayTitle, book.url) },
                )

                Column(
                    Modifier
                        .weight(1f)
                        .fillMaxWidth()
                        .verticalScroll(rememberScrollState())
                        .padding(horizontal = 16.dp, vertical = 12.dp),
                    verticalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    // 3-Column Metrics Strip matching QuickNovel design
                    Row(
                        Modifier.fillMaxWidth().padding(vertical = 2.dp),
                        horizontalArrangement = Arrangement.SpaceEvenly,
                    ) {
                        MetricColumn(
                            value =
                                when {
                                    pagesProp.isNotBlank() -> pagesProp
                                    yearProp.isNotBlank() -> yearProp
                                    files != null -> "${files.size}"
                                    else -> "—"
                                },
                            label =
                                when {
                                    pagesProp.isNotBlank() -> "Pages"
                                    yearProp.isNotBlank() -> "Year"
                                    else -> "Files"
                                },
                            modifier = Modifier.weight(1f),
                        )
                        MetricColumn(
                            value = displayRating.ifBlank { formatMetric },
                            label = if (displayRating.isNotBlank()) "Rating" else "Format",
                            modifier = Modifier.weight(1f),
                        )
                        MetricColumn(
                            value = sizeMetric,
                            label = if (sizeMetric == langProp && langProp.isNotBlank()) "Language" else "Size",
                            modifier = Modifier.weight(1f),
                        )
                    }
                    HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.6f))

                    actionStatus?.let { status ->
                        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            CircularProgressIndicator(Modifier.size(16.dp), strokeWidth = 2.dp)
                            Text(status, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.primary)
                        }
                    }

                    if (!scraped?.quotaMessage.isNullOrBlank()) {
                        Surface(
                            color = MaterialTheme.colorScheme.errorContainer,
                            shape = RoundedCornerShape(10.dp),
                            modifier = Modifier.fillMaxWidth(),
                        ) {
                            Text(
                                scraped!!.quotaMessage,
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onErrorContainer,
                                modifier = Modifier.padding(10.dp),
                            )
                        }
                    }

                    if (provider.usesWebBrowser &&
                        scraped != null &&
                        (scraped!!.needsLogin || scraped!!.needsChallenge) &&
                        scraped!!.formats.none { !it.requiresLogin }
                    ) {
                        Surface(
                            color = MaterialTheme.colorScheme.secondaryContainer,
                            shape = RoundedCornerShape(12.dp),
                            modifier = Modifier.fillMaxWidth(),
                        ) {
                            Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                                Text(
                                    if (scraped!!.needsChallenge) {
                                        "${provider.label} requires quick browser verification."
                                    } else {
                                        "Sign in to ${provider.label} to unlock downloads & reading."
                                    },
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSecondaryContainer,
                                )
                                Button(onClick = { websiteVisible = true }, modifier = Modifier.fillMaxWidth()) {
                                    Text(if (scraped!!.needsChallenge) "Verify in browser" else "Sign in to ${provider.label}")
                                }
                            }
                        }
                    }

                    if (bgError != null && scraped == null) {
                        Text(bgError.orEmpty(), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error)
                    } else if (!provider.usesWebBrowser && failed && files.isNullOrEmpty()) {
                        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                            Text(
                                stringResource(R.string.novel_couldnt_load_files, provider.label),
                                style = MaterialTheme.typography.bodySmall,
                            )
                            FilledTonalButton(onClick = onRetry) { Text(stringResource(R.string.novel_reader_retry)) }
                        }
                    }

                    if (displayDescription.isNotBlank()) {
                        Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                            Text(
                                stringResource(R.string.novel_about_book),
                                style = MaterialTheme.typography.labelLarge,
                                color = MaterialTheme.colorScheme.primary,
                            )
                            Text(
                                displayDescription,
                                style = MaterialTheme.typography.bodyMedium,
                                maxLines = if (synopsisExpanded) Int.MAX_VALUE else 6,
                                overflow = TextOverflow.Ellipsis,
                                modifier = Modifier.fillMaxWidth().clickable { synopsisExpanded = !synopsisExpanded },
                            )
                        }
                    }

                    if (tags.isNotEmpty()) {
                        FlowRow(
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            verticalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            tags.forEach { tag ->
                                Surface(
                                    shape = RoundedCornerShape(8.dp),
                                    color = MaterialTheme.colorScheme.surfaceContainerHigh,
                                ) {
                                    Text(
                                        tag,
                                        style = MaterialTheme.typography.labelMedium,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                        modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp),
                                    )
                                }
                            }
                        }
                    }

                    if (compactMeta.isNotEmpty()) {
                        Text(
                            compactMeta.joinToString(" · "),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }

                    // Extra format options beyond primary
                    val extraWebFormats = scraped?.formats?.drop(1).orEmpty()
                    val extraDirectFiles = files?.drop(1).orEmpty()
                    if (extraWebFormats.isNotEmpty()) {
                        Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                            Text(
                                "Other formats",
                                style = MaterialTheme.typography.labelMedium,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                                extraWebFormats.forEach { fmt ->
                                    val chipText =
                                        listOf(
                                            fmt.format,
                                            fmt.size,
                                        ).filter { it.isNotBlank() }.joinToString(" · ").ifBlank { fmt.label }
                                    OutlinedButton(
                                        onClick = {
                                            actionStatus = "Downloading ${fmt.format.ifBlank { "file" }}…"
                                            downloadCommand = ProviderDownloadCommand(++downloadSeq, fmt, stream = false)
                                        },
                                        shape = RoundedCornerShape(12.dp),
                                    ) { Text(chipText) }
                                }
                            }
                        }
                    } else if (extraDirectFiles.isNotEmpty()) {
                        Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                            Text(
                                "Other formats",
                                style = MaterialTheme.typography.labelMedium,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                            extraDirectFiles.forEach { file ->
                                val ext = file.filename.substringAfterLast('.').uppercase()
                                OutlinedButton(
                                    onClick = { onDownloadFile(file, skipIndexing) },
                                    modifier = Modifier.fillMaxWidth(),
                                    shape = RoundedCornerShape(12.dp),
                                ) { Text(file.label.ifBlank { "Download · $ext" }) }
                            }
                        }
                    }

                    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                        Column(Modifier.weight(1f)) {
                            Text(stringResource(R.string.novel_fast_read), style = MaterialTheme.typography.bodyMedium)
                            Text(
                                "Open immediately; index later from Home if needed",
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                        Switch(checked = skipIndexing, onCheckedChange = { skipIndexing = it })
                    }

                    if (provider.usesWebBrowser) {
                        ProviderBackgroundBookLoader(
                            bookTitle = displayTitle,
                            bookUrl = book.url,
                            fallbackHost =
                                book.url
                                    .toUri()
                                    .host
                                    ?.removePrefix("www.")
                                    ?.takeIf { it.isNotBlank() } ?: provider.host,
                            websiteVisible = websiteVisible,
                            downloadCommand = downloadCommand,
                            onToggleWebsite = { websiteVisible = it },
                            onLoadingChanged = { bgLoading = it },
                            onDetailsExtracted = { extracted ->
                                val wasActing = actionStatus != null
                                scraped = extracted
                                actionStatus = null
                                val resolvedTitle = extracted.title.ifBlank { book.title }
                                val resolvedAuthor = extracted.author.ifBlank { book.author }
                                onHintExtracted(resolvedTitle, extractCatalogHint(resolvedAuthor, extracted.properties))
                                if ((extracted.needsLogin || extracted.needsChallenge) && wasActing) {
                                    websiteVisible = true
                                }
                            },
                            onDownloadIntercepted = { intercepted, stream ->
                                actionStatus = null
                                onHintExtracted(displayTitle, extractCatalogHint(displayAuthor, scraped?.properties.orEmpty()))
                                onDownloadIntercepted(displayTitle, intercepted, skipIndexing, stream)
                            },
                            onFailed = { err ->
                                bgError = err
                                actionStatus = null
                            },
                        )
                    }
                }

                // Pinned Bottom CTA Bar matching QuickNovel ResultScreen
                val canStreamDirect =
                    primaryDirect != null &&
                        LocalLibraryRepository.documentTypeForName(primaryDirect.filename) in LocalLibraryRepository.supportedTypes
                val canStreamWeb = !scraped?.streamUrl.isNullOrBlank()
                val primaryLabel =
                    when {
                        primaryWeb != null ->
                            buildString {
                                append("Download")
                                if (primaryWeb.format.isNotBlank()) append(" ${primaryWeb.format}")
                                if (primaryWeb.size.isNotBlank()) {
                                    append(" · ${primaryWeb.size}")
                                } else if (primaryWeb.format.isBlank() && primaryWeb.label.isNotBlank()) {
                                    append(" · ${primaryWeb.label}")
                                }
                            }
                        primaryDirect != null ->
                            primaryDirect.label.ifBlank {
                                "Download ${primaryDirect.filename.substringAfterLast('.').uppercase()}"
                            }
                        bgLoading -> "Checking…"
                        else -> "Open ${provider.label}"
                    }
                Surface(
                    color = MaterialTheme.colorScheme.surfaceContainer,
                    modifier = Modifier.fillMaxWidth().navigationBarsPadding(),
                ) {
                    Column {
                        HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.5f))
                        Row(
                            Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 10.dp),
                            horizontalArrangement = Arrangement.spacedBy(10.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            if (canStreamDirect && primaryDirect != null) {
                                FilledTonalButton(
                                    onClick = { onStreamFile(primaryDirect) },
                                    shape = RoundedCornerShape(14.dp),
                                    modifier = Modifier.weight(1f).height(48.dp),
                                ) {
                                    Text(
                                        "Stream · ${primaryDirect.filename.substringAfterLast('.').uppercase()}",
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                    )
                                }
                            } else if (canStreamWeb) {
                                FilledTonalButton(
                                    onClick = { onStreamWebUrl(displayTitle, scraped!!.streamUrl!!) },
                                    shape = RoundedCornerShape(14.dp),
                                    modifier = Modifier.weight(1f).height(48.dp),
                                ) {
                                    Text(stringResource(R.string.novel_read_stream), maxLines = 1, overflow = TextOverflow.Ellipsis)
                                }
                            }
                            Button(
                                enabled = primaryWeb != null || primaryDirect != null || (!bgLoading && provider.usesWebBrowser),
                                onClick = {
                                    when {
                                        primaryWeb != null -> {
                                            actionStatus = "Downloading ${primaryWeb.format.ifBlank { "book" }}…"
                                            downloadCommand = ProviderDownloadCommand(++downloadSeq, primaryWeb, stream = false)
                                        }
                                        primaryDirect != null -> onDownloadFile(primaryDirect, skipIndexing)
                                        provider.usesWebBrowser -> websiteVisible = !websiteVisible
                                    }
                                },
                                shape = RoundedCornerShape(14.dp),
                                modifier = Modifier.weight(1f).height(48.dp),
                            ) {
                                Text(primaryLabel, fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis)
                            }
                        }
                    }
                }
            }

            SheetFullPosterOverlay(
                visible = showFullPoster && displayCover != null,
                coverUrl = displayCover,
                title = displayTitle,
                onDismiss = { showFullPoster = false },
            )
        }
    }
}

@Composable
private fun SheetHeroBackdropHeader(
    title: String,
    subtitle: String,
    coverUrl: String?,
    statusLine: String,
    secondaryLine: String,
    loadingLabel: String,
    onPosterClick: () -> Unit,
) {
    Box(Modifier.fillMaxWidth()) {
        val surfaceColor = MaterialTheme.colorScheme.surface
        if (coverUrl != null) {
            val backdropMod =
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                    Modifier.matchParentSize().blur(18.dp).alpha(0.32f)
                } else {
                    Modifier.matchParentSize().alpha(0.18f)
                }
            AsyncImage(
                model = coverUrl,
                contentDescription = null,
                contentScale = ContentScale.Crop,
                modifier = backdropMod,
            )
            Box(
                Modifier
                    .matchParentSize()
                    .background(
                        Brush.verticalGradient(
                            colors = listOf(Color.Transparent, surfaceColor.copy(alpha = 0.85f), surfaceColor),
                        ),
                    ),
            )
        }
        Column(Modifier.fillMaxWidth().padding(top = 12.dp, start = 16.dp, end = 16.dp, bottom = 14.dp)) {
            Box(
                Modifier
                    .align(Alignment.CenterHorizontally)
                    .padding(bottom = 12.dp)
                    .size(width = 36.dp, height = 4.dp)
                    .clip(CircleShape)
                    .background(MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.35f)),
            )
            Row(
                Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(14.dp),
                verticalAlignment = Alignment.Top,
            ) {
                Surface(
                    shape = RoundedCornerShape(10.dp),
                    color = MaterialTheme.colorScheme.surfaceContainerHighest,
                    border = BorderStroke(0.5.dp, MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.55f)),
                    modifier =
                        Modifier
                            .width(96.dp)
                            .aspectRatio(0.67f)
                            .clickable(enabled = coverUrl != null, onClick = onPosterClick),
                ) {
                    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                        Text(
                            title.take(1).uppercase(),
                            style = MaterialTheme.typography.headlineLarge.copy(fontFamily = FontFamily.Serif),
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                        if (coverUrl != null) {
                            AsyncImage(
                                model = coverUrl,
                                contentDescription = null,
                                contentScale = ContentScale.Crop,
                                modifier = Modifier.fillMaxSize(),
                            )
                        }
                    }
                }
                Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Text(
                        title,
                        style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.SemiBold),
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                    )
                    if (subtitle.isNotBlank()) {
                        Text(
                            subtitle,
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.primary,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                    if (statusLine.isNotBlank()) {
                        Text(
                            statusLine,
                            style = MaterialTheme.typography.bodySmall.copy(fontWeight = FontWeight.Bold),
                            color = MaterialTheme.colorScheme.onSurface,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                    if (secondaryLine.isNotBlank()) {
                        Text(
                            secondaryLine,
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    } else if (loadingLabel.isNotBlank()) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                            modifier = Modifier.padding(top = 4.dp),
                        ) {
                            CircularProgressIndicator(Modifier.size(14.dp), strokeWidth = 2.dp)
                            Text(
                                loadingLabel,
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun SheetQuickActionBar(
    bookmarked: Boolean,
    openLabel: String,
    onToggleBookmark: () -> Unit,
    onOpen: () -> Unit,
    onShare: () -> Unit,
) {
    Surface(
        shape = RoundedCornerShape(16.dp),
        color = MaterialTheme.colorScheme.surfaceContainer,
        modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp),
    ) {
        Row(
            Modifier.fillMaxWidth().padding(vertical = 8.dp),
            horizontalArrangement = Arrangement.SpaceEvenly,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            SheetActionTile(
                label = if (bookmarked) "Bookmarked" else "Bookmark",
                active = bookmarked,
                modifier = Modifier.weight(1f),
                onClick = onToggleBookmark,
            ) {
                Icon(
                    if (bookmarked) Icons.Default.Check else Icons.Default.Add,
                    contentDescription = null,
                    tint = if (bookmarked) MaterialTheme.colorScheme.primary else LocalContentColor.current,
                    modifier = Modifier.size(20.dp),
                )
            }
            SheetActionTile(
                label = openLabel,
                active = false,
                modifier = Modifier.weight(1f),
                onClick = onOpen,
            ) {
                Icon(
                    painter = painterResource(R.drawable.ic_catalogue_globe),
                    contentDescription = null,
                    modifier = Modifier.size(20.dp),
                )
            }
            SheetActionTile(
                label = stringResource(R.string.novel_share),
                active = false,
                modifier = Modifier.weight(1f),
                onClick = onShare,
            ) {
                ShareNetworkIcon(Modifier.size(20.dp))
            }
        }
    }
}

@Composable
private fun SheetFullPosterOverlay(
    visible: Boolean,
    coverUrl: String?,
    title: String,
    onDismiss: () -> Unit,
) {
    androidx.compose.animation.AnimatedVisibility(visible = visible && coverUrl != null) {
        BackHandler(enabled = visible) { onDismiss() }
        Box(
            Modifier
                .fillMaxSize()
                .background(MaterialTheme.colorScheme.scrim.copy(alpha = 0.85f))
                .clickable(onClick = onDismiss),
            contentAlignment = Alignment.Center,
        ) {
            AsyncImage(
                model = coverUrl,
                contentDescription = title,
                contentScale = ContentScale.Fit,
                modifier = Modifier.fillMaxSize().padding(24.dp),
            )
        }
    }
}

private fun shareBookLink(
    context: android.content.Context,
    title: String,
    url: String,
) {
    runCatching {
        val shareIntent =
            Intent(Intent.ACTION_SEND).apply {
                type = "text/plain"
                putExtra(Intent.EXTRA_SUBJECT, title)
                putExtra(Intent.EXTRA_TEXT, "$title\n$url")
            }
        context.startActivity(Intent.createChooser(shareIntent, title).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
    }
}

@Composable
private fun SheetActionTile(
    label: String,
    active: Boolean,
    modifier: Modifier = Modifier,
    onClick: () -> Unit,
    icon: @Composable () -> Unit,
) {
    Column(
        modifier =
            modifier
                .clip(RoundedCornerShape(12.dp))
                .clickable(onClick = onClick)
                .padding(vertical = 8.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        Text(
            label,
            style = MaterialTheme.typography.labelMedium,
            color = if (active) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurface,
        )
        icon()
    }
}

@Composable
private fun MetricColumn(
    value: String,
    label: String,
    modifier: Modifier = Modifier,
) {
    Column(
        modifier = modifier,
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(2.dp),
    ) {
        Text(
            value,
            style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.SemiBold),
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
        Text(
            label,
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            maxLines = 1,
        )
    }
}

@Composable
private fun ReviewCard(review: NovelReview) {
    var expanded by remember(review) { mutableStateOf(false) }
    var revealSpoiler by remember(review) { mutableStateOf(false) }
    val hideBody = review.containsSpoilers && !revealSpoiler
    Surface(
        shape = RoundedCornerShape(12.dp),
        color = MaterialTheme.colorScheme.surfaceContainerLow,
        modifier = Modifier.fillMaxWidth(),
    ) {
        Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                Surface(
                    shape = CircleShape,
                    color = MaterialTheme.colorScheme.primaryContainer,
                    modifier = Modifier.size(34.dp),
                ) {
                    Box(contentAlignment = Alignment.Center) {
                        Text(
                            review.username.take(1).uppercase(),
                            style = MaterialTheme.typography.labelLarge,
                            color = MaterialTheme.colorScheme.onPrimaryContainer,
                        )
                        if (review.avatarUrl != null) {
                            AsyncImage(
                                model = review.avatarUrl,
                                contentDescription = null,
                                contentScale = ContentScale.Crop,
                                modifier = Modifier.fillMaxSize().clip(CircleShape),
                            )
                        }
                    }
                }
                Column(Modifier.weight(1f)) {
                    Text(review.username, style = MaterialTheme.typography.labelLarge, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    if (review.date.isNotBlank() || review.rating != null) {
                        Text(
                            listOfNotNull(
                                review.rating?.let { String.format(Locale.US, "%.1f★", it) },
                                review.date.takeIf { it.isNotBlank() },
                            ).joinToString(" · "),
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
            }
            Text(
                if (hideBody) "Contains spoilers — tap to reveal" else review.body,
                style = MaterialTheme.typography.bodySmall,
                color = if (hideBody) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurface,
                maxLines = if (expanded) Int.MAX_VALUE else 6,
                overflow = TextOverflow.Ellipsis,
                modifier =
                    Modifier
                        .fillMaxWidth()
                        .clickable {
                            if (hideBody) revealSpoiler = true else expanded = !expanded
                        },
            )
        }
    }
}

@Composable
private fun ShareNetworkIcon(modifier: Modifier = Modifier) {
    val tint = LocalContentColor.current
    Canvas(modifier) {
        val stroke = Stroke(width = size.minDimension * 0.1f, cap = StrokeCap.Round, join = StrokeJoin.Round)
        val r = size.minDimension * 0.13f
        val left = Offset(size.width * 0.24f, size.height * 0.50f)
        val topRight = Offset(size.width * 0.74f, size.height * 0.22f)
        val bottomRight = Offset(size.width * 0.74f, size.height * 0.78f)
        drawLine(tint, left, topRight, strokeWidth = stroke.width)
        drawLine(tint, left, bottomRight, strokeWidth = stroke.width)
        drawCircle(tint, radius = r, center = left, style = stroke)
        drawCircle(tint, radius = r, center = topRight, style = stroke)
        drawCircle(tint, radius = r, center = bottomRight, style = stroke)
        val path = Path()
        drawPath(path, tint)
    }
}

internal fun formatCompactNumber(value: Int): String =
    when {
        value >= 1_000_000 -> String.format(Locale.US, "%.1fM", value / 1_000_000f)
        value >= 1_000 -> String.format(Locale.US, "%.1fK", value / 1_000f)
        else -> value.toString()
    }
