package dev.entangle.app.features.reader

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.PrimaryTabRow
import androidx.compose.material3.Surface
import androidx.compose.material3.Tab
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import dev.entangle.app.R
import dev.entangle.app.domain.DocumentSection
import dev.entangle.app.domain.ReaderAnnotation
import dev.entangle.app.domain.SourcePassage
import dev.entangle.app.ui.EntangleMonoTextStyle

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun ReaderSearchDialog(
    results: List<SourcePassage>,
    loading: Boolean,
    onSearch: (String) -> Unit,
    onJump: (SourcePassage) -> Unit,
    onDismiss: () -> Unit,
    epubMode: Boolean = false,
    epubHits: List<EpubSearchHit> = emptyList(),
    onEpubSearch: (String) -> Unit = {},
    onJumpEpubHit: (EpubSearchHit) -> Unit = {},
) {
    var query by rememberSaveable { mutableStateOf("") }
    var submitted by rememberSaveable { mutableStateOf(false) }
    val search = {
        val clean = query.trim()
        submitted = true
        if (epubMode) onEpubSearch(clean) else onSearch(clean)
    }
    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
    ) {
        Column(
            Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 10.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Text(stringResource(R.string.reader_search_title), Modifier.weight(1f), style = MaterialTheme.typography.titleLarge)
                IconButton(onClick = onDismiss) { Icon(Icons.Default.Close, "Close search") }
            }
            OutlinedTextField(
                value = query,
                onValueChange = {
                    query = it
                    submitted = false
                },
                label = { Text(stringResource(R.string.reader_search_hint)) },
                singleLine = true,
                keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
                keyboardActions = KeyboardActions(onSearch = { search() }),
                modifier = Modifier.fillMaxWidth().testTag("readerSearchQuery"),
            )
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
                Button(
                    onClick = search,
                    enabled = query.isNotBlank(),
                    modifier = Modifier.testTag("submitReaderSearch"),
                ) { Text(stringResource(R.string.reader_search_action)) }
            }
            if (loading) CircularProgressIndicator(Modifier.padding(vertical = 8.dp))
            LazyColumn(
                Modifier.heightIn(max = 420.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp),
                contentPadding = PaddingValues(bottom = 16.dp),
            ) {
                if (epubMode) {
                    if (submitted && !loading && epubHits.isEmpty()) {
                        item { Text(stringResource(R.string.reader_search_no_epub), color = MaterialTheme.colorScheme.onSurfaceVariant) }
                    }
                    itemsIndexed(epubHits) { _, hit ->
                        Surface(
                            shape = RoundedCornerShape(12.dp),
                            color = MaterialTheme.colorScheme.surfaceContainerLow,
                            modifier =
                                Modifier
                                    .fillMaxWidth()
                                    .clip(RoundedCornerShape(12.dp))
                                    .clickable { onJumpEpubHit(hit) },
                        ) {
                            Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                                val header =
                                    listOfNotNull(
                                        hit.chapterTitle.takeIf { it.isNotBlank() },
                                        "Page ${hit.pageIndex + 1}",
                                    ).joinToString(" · ")
                                Text(header, style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.primary)
                                Text(
                                    hit.snippet,
                                    style = MaterialTheme.typography.bodyMedium,
                                    maxLines = 4,
                                    overflow = TextOverflow.Ellipsis,
                                )
                            }
                        }
                    }
                } else {
                    if (submitted && !loading && results.isEmpty()) {
                        item {
                            Text(
                                stringResource(R.string.reader_search_no_passages),
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                    }
                    items(results, key = { it.id }) { passage ->
                        Card(onClick = { onJump(passage) }, modifier = Modifier.fillMaxWidth()) {
                            Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                                Text(
                                    sourceLabel(passage),
                                    style = MaterialTheme.typography.labelMedium,
                                    color = MaterialTheme.colorScheme.primary,
                                )
                                Text(passage.text, maxLines = 4, overflow = TextOverflow.Ellipsis)
                            }
                        }
                    }
                }
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun ReaderNavigationSheet(
    title: String,
    sections: List<DocumentSection>,
    currentPageIndex: Int,
    annotations: List<ReaderAnnotation>,
    initialTab: Int = 0,
    onSelectSection: (DocumentSection) -> Unit,
    onJumpAnnotation: (ReaderAnnotation) -> Unit,
    onDeleteAnnotation: (String) -> Unit,
    onDismiss: () -> Unit,
) {
    var selectedTab by rememberSaveable(initialTab) { mutableIntStateOf(initialTab.coerceIn(0, 2)) }
    val bookmarks =
        remember(annotations) {
            annotations.filter { it.kind == "bookmark" }.sortedBy { it.pageIndex }
        }
    val quotes =
        remember(annotations) {
            annotations.filter { it.kind in setOf("highlight", "note") }.sortedByDescending { it.createdAt }
        }
    val activeSectionIdx =
        remember(sections, currentPageIndex) {
            var bestIdx = -1
            var bestPage = -1
            sections.forEachIndexed { idx, s ->
                val pageZero = (s.pageNumber?.minus(1)) ?: -1
                if (pageZero in 0..currentPageIndex && pageZero >= bestPage) {
                    bestPage = pageZero
                    bestIdx = idx
                }
            }
            bestIdx
        }

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
    ) {
        Column(Modifier.fillMaxWidth().heightIn(max = 620.dp)) {
            Row(
                Modifier.fillMaxWidth().padding(horizontal = 8.dp, vertical = 4.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                IconButton(onClick = onDismiss) {
                    Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = stringResource(R.string.cd_close_navigation))
                }
                Text(
                    title,
                    style = MaterialTheme.typography.titleMedium,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f).padding(horizontal = 6.dp),
                )
            }
            PrimaryTabRow(selectedTabIndex = selectedTab) {
                Tab(
                    selected = selectedTab == 0,
                    onClick = { selectedTab = 0 },
                    text = { Text(stringResource(R.string.reader_tab_contents)) },
                )
                Tab(
                    selected = selectedTab == 1,
                    onClick = { selectedTab = 1 },
                    text = { Text(stringResource(R.string.reader_tab_bookmarks)) },
                )
                Tab(
                    selected = selectedTab == 2,
                    onClick = { selectedTab = 2 },
                    text = { Text(stringResource(R.string.reader_tab_quotes)) },
                )
            }
            LazyColumn(
                Modifier.fillMaxWidth().weight(1f),
                contentPadding = PaddingValues(horizontal = 16.dp, vertical = 14.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                when (selectedTab) {
                    0 -> {
                        if (sections.isEmpty()) {
                            item {
                                Text(
                                    "No chapter outline detected for this book.",
                                    style = MaterialTheme.typography.bodyMedium,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    modifier = Modifier.padding(8.dp),
                                )
                            }
                        } else {
                            itemsIndexed(sections) { idx, section ->
                                val isCurrent = idx == activeSectionIdx
                                Surface(
                                    shape = RoundedCornerShape(12.dp),
                                    color =
                                        if (isCurrent) {
                                            MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.72f)
                                        } else {
                                            MaterialTheme.colorScheme.surfaceContainerLow
                                        },
                                    border =
                                        if (isCurrent) {
                                            BorderStroke(1.dp, MaterialTheme.colorScheme.primary.copy(alpha = 0.45f))
                                        } else {
                                            null
                                        },
                                    modifier =
                                        Modifier
                                            .fillMaxWidth()
                                            .clip(RoundedCornerShape(12.dp))
                                            .clickable { onSelectSection(section) },
                                ) {
                                    Row(
                                        Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 14.dp),
                                        verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.spacedBy(12.dp),
                                    ) {
                                        Text(
                                            section.title,
                                            style =
                                                MaterialTheme.typography.bodyMedium.copy(
                                                    fontWeight = if (isCurrent) FontWeight.SemiBold else FontWeight.Normal,
                                                ),
                                            color =
                                                if (isCurrent) {
                                                    MaterialTheme.colorScheme.onPrimaryContainer
                                                } else {
                                                    MaterialTheme.colorScheme.onSurface
                                                },
                                            maxLines = 2,
                                            overflow = TextOverflow.Ellipsis,
                                            modifier = Modifier.weight(1f),
                                        )
                                        val pageText = section.pageNumber?.toString() ?: ""
                                        if (pageText.isNotEmpty()) {
                                            Text(
                                                pageText,
                                                style = EntangleMonoTextStyle,
                                                color =
                                                    if (isCurrent) {
                                                        MaterialTheme.colorScheme.onPrimaryContainer
                                                    } else {
                                                        MaterialTheme.colorScheme.onSurfaceVariant
                                                    },
                                            )
                                        }
                                    }
                                }
                            }
                        }
                    }
                    1 -> {
                        if (bookmarks.isEmpty()) {
                            item {
                                Text(
                                    "Tap the bookmark icon in the reader toolbar to save pages you want to revisit.",
                                    style = MaterialTheme.typography.bodyMedium,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    modifier = Modifier.padding(8.dp),
                                )
                            }
                        } else {
                            items(bookmarks, key = { it.id }) { bm ->
                                val chapterTitle =
                                    sections
                                        .lastOrNull { (it.pageNumber?.minus(1) ?: Int.MAX_VALUE) <= bm.pageIndex }
                                        ?.title
                                Surface(
                                    shape = RoundedCornerShape(12.dp),
                                    color = MaterialTheme.colorScheme.surfaceContainerLow,
                                    modifier =
                                        Modifier
                                            .fillMaxWidth()
                                            .clip(RoundedCornerShape(12.dp))
                                            .clickable { onJumpAnnotation(bm) }
                                            .testTag("annotation-${bm.id}"),
                                ) {
                                    Row(
                                        Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 14.dp),
                                        verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.spacedBy(12.dp),
                                    ) {
                                        BookmarkRibbonIcon(
                                            filled = true,
                                            tint = MaterialTheme.colorScheme.primary,
                                            modifier = Modifier.size(20.dp),
                                        )
                                        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                                            Text(
                                                chapterTitle ?: stringResource(R.string.reader_page_number, bm.pageIndex + 1),
                                                style = MaterialTheme.typography.titleSmall,
                                                maxLines = 1,
                                                overflow = TextOverflow.Ellipsis,
                                            )
                                            Text(
                                                buildString {
                                                    append("Page ${bm.pageIndex + 1}")
                                                    if (bm.createdAt.length >= 10) append(" · ${bm.createdAt.take(10)}")
                                                },
                                                style = MaterialTheme.typography.labelSmall,
                                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                            )
                                        }
                                        IconButton(
                                            onClick = { onDeleteAnnotation(bm.id) },
                                            modifier = Modifier.testTag("delete-${bm.id}"),
                                        ) {
                                            Icon(Icons.Default.Delete, contentDescription = stringResource(R.string.cd_remove_bookmark))
                                        }
                                    }
                                }
                            }
                        }
                    }
                    else -> {
                        if (quotes.isEmpty()) {
                            item {
                                Text(
                                    "Long-press any word to highlight quotes or write notes.",
                                    style = MaterialTheme.typography.bodyMedium,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    modifier = Modifier.padding(8.dp),
                                )
                            }
                        } else {
                            items(quotes, key = { it.id }) { ann ->
                                Surface(
                                    shape = RoundedCornerShape(12.dp),
                                    color = MaterialTheme.colorScheme.surfaceContainerLow,
                                    modifier =
                                        Modifier
                                            .fillMaxWidth()
                                            .clip(RoundedCornerShape(12.dp))
                                            .clickable { onJumpAnnotation(ann) }
                                            .testTag("annotation-${ann.id}"),
                                ) {
                                    Row(
                                        Modifier.fillMaxWidth().height(IntrinsicSize.Min).padding(14.dp),
                                        horizontalArrangement = Arrangement.spacedBy(12.dp),
                                    ) {
                                        Box(
                                            Modifier
                                                .width(4.dp)
                                                .fillMaxHeight()
                                                .clip(RoundedCornerShape(2.dp))
                                                .background(quoteAccentColor(ann.color)),
                                        )
                                        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                                            if (ann.quote.isNotBlank()) {
                                                Text(
                                                    ann.quote,
                                                    style = MaterialTheme.typography.bodyMedium,
                                                    maxLines = 4,
                                                    overflow = TextOverflow.Ellipsis,
                                                )
                                            }
                                            if (ann.note.isNotBlank()) {
                                                Text(
                                                    ann.note,
                                                    style = MaterialTheme.typography.bodySmall,
                                                    color = MaterialTheme.colorScheme.primary,
                                                )
                                            }
                                            Text(
                                                "Page ${ann.pageIndex + 1}",
                                                style = MaterialTheme.typography.labelSmall,
                                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                            )
                                        }
                                        IconButton(
                                            onClick = { onDeleteAnnotation(ann.id) },
                                            modifier = Modifier.align(Alignment.Top).testTag("delete-${ann.id}"),
                                        ) {
                                            Icon(Icons.Default.Delete, contentDescription = stringResource(R.string.cd_delete_quote))
                                        }
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}

private fun quoteAccentColor(colorName: String): Color =
    when (colorName.lowercase()) {
        "green", "sage", "#c7edcf" -> Color(0xFF66BB6A)
        "blue", "sky", "#cbe2fa" -> Color(0xFF42A5F5)
        "pink", "rose", "#f9c6d7" -> Color(0xFFEC407A)
        else -> Color(0xFFE5A93B)
    }

@Composable
internal fun ReaderContentsDialog(
    sections: List<DocumentSection>,
    onSection: (DocumentSection) -> Unit,
    onDismiss: () -> Unit,
) = ReaderNavigationSheet(
    title = stringResource(R.string.dialog_contents_title),
    sections = sections,
    currentPageIndex = 0,
    annotations = emptyList(),
    initialTab = 0,
    onSelectSection = onSection,
    onJumpAnnotation = {},
    onDeleteAnnotation = {},
    onDismiss = onDismiss,
)

@Composable
internal fun ReaderAnnotationsDialog(
    annotations: List<ReaderAnnotation>,
    onJump: (ReaderAnnotation) -> Unit,
    onDelete: (String) -> Unit,
    onDismiss: () -> Unit,
) = ReaderNavigationSheet(
    title = stringResource(R.string.dialog_bookmarks_quotes_title),
    sections = emptyList(),
    currentPageIndex = 0,
    annotations = annotations,
    initialTab = 2,
    onSelectSection = {},
    onJumpAnnotation = onJump,
    onDeleteAnnotation = onDelete,
    onDismiss = onDismiss,
)

private fun sourceLabel(passage: SourcePassage): String =
    listOfNotNull(passage.section, passage.pageNumber?.let { "Page $it" }).joinToString(" · ").ifBlank {
        "Passage ${passage.ordinal + 1}"
    }
