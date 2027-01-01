package dev.entangle.app.ui

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.annotation.StringRes
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Share
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import dev.entangle.app.R
import dev.entangle.app.core.AppState
import dev.entangle.app.core.EntangleViewModel
import dev.entangle.app.core.NotebookExporter
import dev.entangle.app.domain.LibraryAnnotation
import dev.entangle.app.domain.LibraryDocument
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

private enum class NotebookFilter(
    @param:StringRes val labelRes: Int,
) {
    ALL(R.string.notebook_filter_all),
    HIGHLIGHTS(R.string.notebook_filter_highlights),
    NOTES(R.string.notebook_filter_notes),
    BOOKMARKS(R.string.notebook_filter_bookmarks),
    TRAILS(R.string.notebook_filter_trails),
}

@Composable
internal fun NotebookTabContent(
    state: AppState,
    viewModel: EntangleViewModel,
    bookFilterId: String?,
    onClearBookFilter: () -> Unit,
    onOpenEntry: (LibraryDocument, Int) -> Unit,
    bottomBarClearance: Dp,
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val haptics = rememberEntangleHaptics(state.readingSettings.hapticsEnabled)
    var filter by rememberSaveable { mutableStateOf(NotebookFilter.ALL) }
    var search by rememberSaveable { mutableStateOf("") }
    var exportNotice by rememberSaveable { mutableStateOf<String?>(null) }
    val exportedMessage = stringResource(R.string.notebook_exported)
    val exportFailedMessage = stringResource(R.string.notebook_export_failed)

    val exportLauncher =
        rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("text/markdown")) { uri ->
            if (uri != null) {
                scope.launch {
                    val saved =
                        withContext(Dispatchers.IO) {
                            runCatching {
                                val md =
                                    NotebookExporter.toMarkdown(
                                        annotations = state.libraryAnnotations,
                                        trails = state.researchTrails,
                                        bookFilterId = bookFilterId,
                                    )
                                context.contentResolver.openOutputStream(uri)?.use { out ->
                                    out.write(md.toByteArray(Charsets.UTF_8))
                                }
                            }.isSuccess
                        }
                    exportNotice = if (saved) exportedMessage else exportFailedMessage
                }
            }
        }

    val docsById = remember(state.documents) { state.documents.associateBy { it.id } }
    val filteredAnnotations =
        remember(state.libraryAnnotations, bookFilterId, filter, search) {
            val q = search.trim()
            state.libraryAnnotations.filter { item ->
                val ann = item.annotation
                val matchesBook = bookFilterId == null || ann.documentId == bookFilterId
                val matchesKind =
                    when (filter) {
                        NotebookFilter.ALL -> true
                        NotebookFilter.HIGHLIGHTS -> ann.kind == "highlight"
                        NotebookFilter.NOTES -> ann.kind == "note" || (ann.kind == "highlight" && ann.note.isNotBlank())
                        NotebookFilter.BOOKMARKS -> ann.kind == "bookmark"
                        NotebookFilter.TRAILS -> false
                    }
                val matchesQuery =
                    q.isEmpty() ||
                        ann.quote.contains(q, ignoreCase = true) ||
                        ann.note.contains(q, ignoreCase = true) ||
                        item.author?.contains(q, ignoreCase = true) == true ||
                        item.documentTitle.contains(q, ignoreCase = true)
                matchesBook && matchesKind && matchesQuery
            }
        }
    val filteredTrails =
        remember(state.researchTrails, filter, search, bookFilterId) {
            if (bookFilterId != null || (filter != NotebookFilter.ALL && filter != NotebookFilter.TRAILS)) {
                emptyList()
            } else {
                val q = search.trim()
                state.researchTrails.filter { trail ->
                    q.isEmpty() ||
                        trail.title.contains(q, ignoreCase = true) ||
                        trail.steps.any {
                            it.title.contains(q, ignoreCase = true) ||
                                it.subtitle.contains(q, ignoreCase = true) ||
                                it.note.contains(q, ignoreCase = true)
                        }
                }
            }
        }

    LazyColumn(
        Modifier.fillMaxSize().testTag("notebookTab"),
        contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 4.dp, bottom = 96.dp + bottomBarClearance),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        item {
            Row(
                Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                val count = filteredAnnotations.size + filteredTrails.size
                Text(
                    stringResource(
                        R.string.notebook_saved_count,
                        count,
                        stringResource(
                            if (count == 1) R.string.notebook_entry else R.string.notebook_entries,
                        ),
                    ),
                    style = MaterialTheme.typography.titleMedium,
                )
                TextButton(
                    onClick = {
                        haptics.tap()
                        exportLauncher.launch("entangle-notebook.md")
                    },
                    enabled = state.libraryAnnotations.isNotEmpty() || state.researchTrails.isNotEmpty(),
                    modifier = Modifier.testTag("exportNotebookMarkdown"),
                ) {
                    Icon(Icons.Default.Share, contentDescription = null, modifier = Modifier.size(16.dp))
                    Text(stringResource(R.string.notebook_export), modifier = Modifier.padding(start = 4.dp))
                }
            }
        }

        exportNotice?.let { msg ->
            item {
                Text(msg, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.primary)
            }
        }

        if (bookFilterId != null) {
            item {
                val bookTitle =
                    docsById[bookFilterId]
                        ?.let { EntangleFormatting.readableBookTitle(it.title) }
                        ?: stringResource(R.string.notebook_selected_book)
                Surface(
                    shape = RoundedCornerShape(12.dp),
                    color = MaterialTheme.colorScheme.primaryContainer,
                ) {
                    Row(
                        Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text(
                            stringResource(R.string.notebook_filtered_by_book, bookTitle),
                            style = MaterialTheme.typography.labelLarge,
                            color = MaterialTheme.colorScheme.onPrimaryContainer,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.weight(1f),
                        )
                        IconButton(onClick = onClearBookFilter, modifier = Modifier.size(28.dp)) {
                            Icon(
                                Icons.Default.Close,
                                contentDescription = stringResource(R.string.notebook_clear_book_filter),
                                modifier = Modifier.size(16.dp),
                            )
                        }
                    }
                }
            }
        }

        item {
            OutlinedTextField(
                value = search,
                onValueChange = { search = it },
                placeholder = { Text(stringResource(R.string.notebook_search_hint)) },
                singleLine = true,
                modifier = Modifier.fillMaxWidth().testTag("notebookSearch"),
            )
        }

        item {
            LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                items(NotebookFilter.entries, key = { it.name }) { kind ->
                    EntangleExpressiveFilterPill(
                        selected = filter == kind,
                        label = stringResource(kind.labelRes),
                        onClick = {
                            haptics.tap()
                            filter = kind
                        },
                        modifier = Modifier.testTag("notebookFilter-${kind.name}"),
                    )
                }
            }
        }

        if (filteredAnnotations.isEmpty() && filteredTrails.isEmpty()) {
            item {
                Surface(
                    shape = RoundedCornerShape(16.dp),
                    color = MaterialTheme.colorScheme.surfaceContainerLow,
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Column(Modifier.padding(18.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        Text(
                            if (state.libraryAnnotations.isEmpty() && state.researchTrails.isEmpty()) {
                                stringResource(R.string.notebook_empty_title)
                            } else {
                                stringResource(R.string.notebook_empty_filtered)
                            },
                            style = MaterialTheme.typography.titleMedium,
                        )
                        Text(
                            stringResource(R.string.notebook_empty_body),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
            }
        } else {
            items(filteredAnnotations, key = { it.annotation.id }) { item ->
                val doc = docsById[item.annotation.documentId]
                NotebookAnnotationCard(
                    item = item,
                    onOpen = {
                        if (doc != null) {
                            haptics.tap()
                            onOpenEntry(doc, item.annotation.pageIndex)
                        }
                    },
                    onDelete = {
                        haptics.confirm()
                        viewModel.deleteAnnotation(item.annotation.id)
                    },
                )
            }
            if (filteredTrails.isNotEmpty()) {
                item {
                    Text(
                        stringResource(R.string.notebook_saved_trails),
                        style = MaterialTheme.typography.titleMedium.copy(fontFamily = FontFamily.Serif),
                        modifier = Modifier.padding(top = 6.dp),
                    )
                }
                items(filteredTrails, key = { it.id }) { trail ->
                    Surface(
                        shape = RoundedCornerShape(14.dp),
                        color = MaterialTheme.colorScheme.surfaceContainerLow,
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                                Text(trail.title, Modifier.weight(1f), style = MaterialTheme.typography.titleSmall)
                                IconButton(
                                    onClick = { viewModel.deleteResearchTrail(trail.id) },
                                    modifier = Modifier.size(32.dp),
                                ) {
                                    Icon(
                                        Icons.Default.Delete,
                                        contentDescription = stringResource(R.string.notebook_delete_trail),
                                        modifier = Modifier.size(18.dp),
                                    )
                                }
                            }
                            trail.steps.forEach { step ->
                                Column(verticalArrangement = Arrangement.spacedBy(1.dp)) {
                                    val subtitle =
                                        step.subtitle
                                            .takeIf { it.isNotBlank() }
                                            ?.let { " · $it" }
                                            .orEmpty()
                                    Text(
                                        "${step.stepOrder + 1}. ${step.title}$subtitle",
                                        style = MaterialTheme.typography.bodySmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    )
                                    if (step.note.isNotBlank()) {
                                        Text(
                                            step.note,
                                            style = MaterialTheme.typography.bodySmall,
                                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                                            maxLines = 2,
                                            overflow = TextOverflow.Ellipsis,
                                        )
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

@Composable
private fun NotebookAnnotationCard(
    item: LibraryAnnotation,
    onOpen: () -> Unit,
    onDelete: () -> Unit,
) {
    val ann = item.annotation
    val accentColor =
        runCatching {
            val hex = ann.color.removePrefix("#")
            if (hex.length == 6) Color(("FF$hex").toLong(16)) else MaterialTheme.colorScheme.primary
        }.getOrElse { MaterialTheme.colorScheme.primary }
    val kindLabel =
        when (ann.kind) {
            "bookmark" -> stringResource(R.string.notebook_kind_bookmark)
            "note" -> stringResource(R.string.notebook_kind_note)
            else -> stringResource(R.string.notebook_kind_highlight)
        }

    Surface(
        shape = RoundedCornerShape(14.dp),
        color = MaterialTheme.colorScheme.surfaceContainerLow,
        border = BorderStroke(0.5.dp, MaterialTheme.colorScheme.outlineVariant),
        modifier =
            Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(14.dp))
                .clickable(onClick = onOpen),
    ) {
        Row(Modifier.fillMaxWidth().padding(12.dp), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            Box(
                Modifier
                    .width(4.dp)
                    .align(Alignment.CenterVertically)
                    .size(width = 4.dp, height = 44.dp)
                    .clip(RoundedCornerShape(2.dp))
                    .background(accentColor),
            )
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        EntangleFormatting.readableBookTitle(item.documentTitle),
                        style = MaterialTheme.typography.labelLarge,
                        color = MaterialTheme.colorScheme.primary,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f),
                    )
                    Text(
                        stringResource(R.string.notebook_position, kindLabel, ann.pageIndex + 1),
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                if (ann.quote.isNotBlank()) {
                    Text(
                        "“${ann.quote.trim()}”",
                        style = MaterialTheme.typography.bodyMedium.copy(fontFamily = FontFamily.Serif),
                        maxLines = 4,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
                if (ann.note.isNotBlank()) {
                    Text(
                        ann.note.trim(),
                        style = MaterialTheme.typography.bodySmall.copy(fontWeight = FontWeight.Medium),
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 3,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
            IconButton(onClick = onDelete, modifier = Modifier.size(32.dp)) {
                Icon(
                    Icons.Default.Delete,
                    contentDescription = stringResource(R.string.notebook_delete_entry),
                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.size(18.dp),
                )
            }
        }
    }
}
