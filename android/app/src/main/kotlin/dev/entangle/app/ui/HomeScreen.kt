package dev.entangle.app.ui

import android.graphics.Bitmap
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.filled.Search
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.windowsizeclass.WindowWidthSizeClass
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import dev.entangle.app.core.AppState
import dev.entangle.app.core.EntangleViewModel
import dev.entangle.app.data.loadDocumentPreview
import dev.entangle.app.domain.LibraryDocument

@Composable
internal fun HomeScreen(
    state: AppState,
    viewModel: EntangleViewModel,
    widthClass: WindowWidthSizeClass,
    onImport: (String?) -> Unit,
    onOpen: (LibraryDocument) -> Unit,
    onKnowledge: () -> Unit,
    onAssistant: () -> Unit,
) {
    var query by rememberSaveable { mutableStateOf("") }
    var filter by rememberSaveable { mutableStateOf("all") }
    LaunchedEffect(state.categories, state.loading, filter) {
        if (!state.loading && filter != "all" && filter != "none" && state.categories.none { it.id == filter }) filter = "all"
    }
    var createCategory by rememberSaveable { mutableStateOf(false) }
    var addBook by rememberSaveable { mutableStateOf(false) }
    var categoryName by rememberSaveable { mutableStateOf("") }
    var deletingId by rememberSaveable { mutableStateOf<String?>(null) }
    var assigningId by rememberSaveable { mutableStateOf<String?>(null) }
    val deleting = state.documents.find { it.id == deletingId }
    val assigning = state.documents.find { it.id == assigningId }
    if (createCategory) {
        AlertDialog(
            onDismissRequest = { createCategory = false },
            title = { Text("Create category") },
            text = {
                OutlinedTextField(categoryName, {
                    categoryName = it.take(80)
                }, label = { Text("Category name") }, singleLine = true, modifier = Modifier.testTag("categoryName"))
            },
            confirmButton = {
                TextButton(onClick = {
                    viewModel.createCategory(categoryName)
                    categoryName = ""
                    createCategory = false
                }, enabled = categoryName.isNotBlank()) { Text("Create") }
            },
            dismissButton = { TextButton(onClick = { createCategory = false }) { Text("Cancel") } },
        )
    }
    if (addBook || assigning != null) {
        AlertDialog(
            onDismissRequest = {
                addBook = false
                assigningId = null
            },
            title = { Text(if (assigning == null) "Add a book" else "Move to category") },
            text = {
                LazyColumn {
                    item { Text("Choose a category, or keep the book uncategorized.", style = MaterialTheme.typography.bodyMedium) }
                    item {
                        TextButton(onClick = {
                            if (assigning == null) onImport(null) else viewModel.assignCategory(assigning, null)
                            addBook = false
                            assigningId = null
                        }, modifier = Modifier.testTag("addUncategorized")) { Text("Without category") }
                    }
                    items(state.categories, key = { it.id }) { category ->
                        TextButton(onClick = {
                            if (assigning == null) onImport(category.id) else viewModel.assignCategory(assigning, category.id)
                            addBook = false
                            assigningId = null
                        }) { Text(category.name) }
                    }
                }
            },
            confirmButton = {
                TextButton(onClick = {
                    addBook = false
                    assigningId = null
                }) { Text("Cancel") }
            },
        )
    }
    if (deleting != null) {
        AlertDialog(
            onDismissRequest = { deletingId = null },
            title = { Text("Remove ${deleting.title}?") },
            text = { Text("Remove the local book, its notes and indexed passages. Your original file is kept.") },
            confirmButton = {
                TextButton(onClick = {
                    viewModel.removeDocument(deleting)
                    deletingId = null
                }) { Text("Remove") }
            },
            dismissButton = { TextButton(onClick = { deletingId = null }) { Text("Cancel") } },
        )
    }
    val books =
        state.documents.filter { book ->
            book.title.contains(query.trim(), ignoreCase = true) &&
                when (filter) {
                    "all" -> true
                    "none" -> book.categoryId == null
                    else -> book.categoryId == filter
                }
        }
    val recent =
        state.documents
            .filter { it.lastReadAt != null }
            .sortedByDescending { it.lastReadAt }
            .take(8)
    val columns =
        if (widthClass == WindowWidthSizeClass.Compact) {
            2
        } else if (widthClass == WindowWidthSizeClass.Medium) {
            3
        } else {
            5
        }
    LazyColumn(
        Modifier.fillMaxSize().testTag("homeLibrary"),
        contentPadding = PaddingValues(24.dp),
        verticalArrangement = Arrangement.spacedBy(22.dp),
    ) {
        item {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.SpaceBetween) {
                Column {
                    Text("Entangle", style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.primary)
                    Text("Your library", style = MaterialTheme.typography.headlineLarge.copy(fontFamily = FontFamily.Serif))
                }
                IconButton(
                    onClick = {
                        addBook = true
                    },
                    enabled = !state.loading && !state.importing,
                    modifier =
                        Modifier.testTag(
                            "importDocument",
                        ),
                ) { Icon(Icons.Default.Add, "Add book") }
            }
        }
        item {
            OutlinedTextField(query, {
                query = it
            }, placeholder = {
                Text("Search books by name")
            }, leadingIcon = {
                Icon(Icons.Default.Search, null)
            }, singleLine = true, shape = RoundedCornerShape(16.dp), modifier = Modifier.fillMaxWidth().testTag("librarySearch"))
            if (query.isBlank()) {
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    TextButton(onKnowledge, modifier = Modifier.testTag("openKnowledge")) { Text("Knowledge graph") }
                    TextButton(onAssistant, modifier = Modifier.testTag("openAssistant")) { Text("Ask library") }
                }
            }
        }
        if (state.loading ||
            state.importing
        ) {
            item {
                Row(horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically) {
                    CircularProgressIndicator()
                    Text(if (state.importing) "Adding your book…" else "Opening library…")
                }
            }
        }
        if (recent.isNotEmpty() && query.isBlank() && filter == "all") {
            item {
                Text("Continue reading", style = MaterialTheme.typography.titleLarge.copy(fontFamily = FontFamily.Serif))
                Spacer(Modifier.height(12.dp))
                LazyRow(horizontalArrangement = Arrangement.spacedBy(18.dp)) {
                    items(recent, key = { it.id }) { book ->
                        Column(Modifier.width(138.dp).clickable { onOpen(book) }.testTag("recent-${book.id}")) {
                            BookCover(book)
                            Spacer(Modifier.height(8.dp))
                            Text(book.title, style = MaterialTheme.typography.titleSmall)
                            Text(
                                if (book.mediaType ==
                                    "application/pdf"
                                ) {
                                    "Page ${book.pageIndex + 1}"
                                } else {
                                    "Passage ${book.pageIndex + 1}"
                                },
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                    }
                }
            }
        }
        item {
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                Text("Books", style = MaterialTheme.typography.titleLarge.copy(fontFamily = FontFamily.Serif))
                TextButton(onClick = { createCategory = true }, modifier = Modifier.testTag("createCategory")) { Text("+ Category") }
            }
            LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                item { FilterChip(filter == "all", { filter = "all" }, label = { Text("All (${state.documents.size})") }) }
                item { FilterChip(filter == "none", { filter = "none" }, label = { Text("Uncategorized") }) }
                items(state.categories, key = {
                    it.id
                }) { category -> FilterChip(filter == category.id, { filter = category.id }, label = { Text(category.name) }) }
            }
        }
        if (filter == "none" && books.isNotEmpty()) {
            item {
                Card(
                    colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.secondaryContainer),
                    modifier = Modifier.fillMaxWidth().testTag("uncategorizedPrompt"),
                ) {
                    Column(
                        modifier = Modifier.padding(14.dp),
                        verticalArrangement = Arrangement.spacedBy(4.dp),
                    ) {
                        Text(
                            "${books.size} uncategorized ${if (books.size == 1) "book" else "books"}",
                            style = MaterialTheme.typography.titleSmall,
                        )
                        Text(
                            "Confirm a suggested category below or tap the menu on any book to organize your shelf.",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSecondaryContainer,
                        )
                    }
                }
            }
        }
        if (books.isEmpty() && !state.loading) {
            item {
                Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    Text(
                        if (state.documents.isEmpty()) "A little room for your next book." else "No books here yet.",
                        style = MaterialTheme.typography.titleMedium,
                    )
                    Text(
                        if (query.isNotBlank()) "No book names match “$query”." else "Add a PDF, EPUB or document to begin reading.",
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    if (query.isBlank()) Button(onClick = { onImport(filter.takeIf { it != "all" && it != "none" }) }) { Text("Add book") }
                }
            }
        }
        items(books.chunked(columns), key = { it.first().id }) { row ->
            Row(horizontalArrangement = Arrangement.spacedBy(20.dp)) {
                row.forEach { book ->
                    Column(Modifier.weight(1f)) {
                        Column(Modifier.clickable { onOpen(book) }.testTag("document-${book.id}")) {
                            BookCover(book)
                            Spacer(Modifier.height(10.dp))
                            Text(book.title, style = MaterialTheme.typography.titleSmall)
                        }
                        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                            Text(
                                if (book.ingestionState ==
                                    "ready"
                                ) {
                                    book.mediaType.substringAfterLast('/').uppercase()
                                } else {
                                    when (book.ingestionState) {
                                        "failed" -> "Indexing failed"
                                        "paused" -> "Indexing paused"
                                        else -> "Indexing…"
                                    }
                                },
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier.weight(1f),
                            )
                            var menu by rememberSaveable(book.id) { mutableStateOf(false) }
                            Box {
                                IconButton(
                                    onClick = { menu = true },
                                    modifier = Modifier.testTag("bookMenu-${book.id}"),
                                ) { Icon(Icons.Default.MoreVert, "Book options") }
                                DropdownMenu(menu, { menu = false }) {
                                    DropdownMenuItem(text = { Text("Move to category") }, onClick = {
                                        assigningId = book.id
                                        menu = false
                                    })
                                    if (book.ingestionState ==
                                        "failed"
                                    ) {
                                        DropdownMenuItem(text = { Text("Retry indexing") }, onClick = {
                                            viewModel.retryIngestion(book)
                                            menu =
                                                false
                                        })
                                    }
                                    if (book.ingestionState in
                                        setOf("pending", "extracting", "indexing", "paused")
                                    ) {
                                        DropdownMenuItem(text = {
                                            Text(
                                                if (book.ingestionState ==
                                                    "paused"
                                                ) {
                                                    "Resume indexing"
                                                } else {
                                                    "Pause indexing"
                                                },
                                            )
                                        }, onClick = {
                                            viewModel.setIngestionPaused(
                                                book,
                                                book.ingestionState != "paused",
                                            )
                                            ; menu = false
                                        })
                                    }
                                    DropdownMenuItem(text = { Text("Remove book") }, onClick = {
                                        deletingId = book.id
                                        menu = false
                                    })
                                }
                            }
                        }
                        if (book.categoryId == null) {
                            val suggested = state.categories.find { it.id == book.suggestedCategoryId }
                            TextButton(
                                onClick = {
                                    if (suggested != null) {
                                        viewModel.assignCategory(book, suggested.id)
                                    } else {
                                        assigningId = book.id
                                    }
                                },
                                contentPadding = PaddingValues(horizontal = 4.dp, vertical = 0.dp),
                                modifier = Modifier.testTag("classify-${book.id}"),
                            ) {
                                Text(
                                    if (suggested != null) {
                                        "Move to ${suggested.name}?"
                                    } else {
                                        "Classify book"
                                    },
                                    style = MaterialTheme.typography.labelSmall,
                                )
                            }
                        }
                        book.error?.let { Text(it, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall) }
                    }
                }
                repeat(columns - row.size) { Spacer(Modifier.weight(1f)) }
            }
        }
    }
}

@Composable
private fun BookCover(book: LibraryDocument) {
    val bitmap by produceState<Bitmap?>(null, book.id, book.localPath) {
        if (book.mediaType == "application/pdf") value = runCatching { loadDocumentPreview(book, 0, 280).bitmap }.getOrNull()
    }
    Surface(
        shape = RoundedCornerShape(4.dp),
        shadowElevation = 3.dp,
        color = MaterialTheme.colorScheme.surfaceContainerLow,
        modifier = Modifier.fillMaxWidth().aspectRatio(0.72f),
    ) {
        Box(contentAlignment = Alignment.Center) {
            val cover = bitmap
            if (cover !=
                null
            ) {
                Image(
                    cover.asImageBitmap(),
                    "First page of ${book.title}",
                    contentScale = ContentScale.Fit,
                    modifier = Modifier.fillMaxSize(),
                )
            } else {
                Column(
                    Modifier.fillMaxSize().background(MaterialTheme.colorScheme.primaryContainer).padding(16.dp),
                    verticalArrangement = Arrangement.Center,
                ) {
                    Text(
                        book.title,
                        style = MaterialTheme.typography.titleMedium.copy(fontFamily = FontFamily.Serif),
                        color = MaterialTheme.colorScheme.onPrimaryContainer,
                    )
                    Spacer(Modifier.height(12.dp))
                    Text(
                        book.mediaType.substringAfterLast('/').uppercase(),
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onPrimaryContainer,
                    )
                }
            }
        }
    }
}
