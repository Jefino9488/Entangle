package dev.entangle.app.features.discover

import android.net.Uri
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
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
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.List
import androidx.compose.material.icons.filled.ArrowDropDown
import androidx.compose.material.icons.filled.Search
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.core.net.toUri
import coil.compose.AsyncImage
import dev.entangle.app.R
import kotlinx.coroutines.CancellationException

@Composable
internal fun CatalogueScreen(
    model: DiscoverViewModel,
    onOpen: (Uri) -> Unit,
    onDownloads: () -> Unit,
    onDownload: (CatalogueFile) -> Unit,
) {
    var provider by rememberSaveable { mutableStateOf(ArchiveCatalogue.InternetArchive) }
    var language by rememberSaveable { mutableStateOf(CatalogueLanguage.Any) }
    var subject by rememberSaveable { mutableStateOf("") }
    var pageNumber by rememberSaveable { mutableIntStateOf(1) }
    var draft by rememberSaveable { mutableStateOf("") }
    var query by rememberSaveable { mutableStateOf("") }
    var attempt by remember { mutableIntStateOf(0) }
    val request = CatalogueRequest(provider, query, language, subject, pageNumber)
    var result by remember(request, attempt) { mutableStateOf(model.cachedPage?.takeIf { it.first == request }?.second) }
    var failed by remember(request, attempt) { mutableStateOf(false) }
    var selected by remember(request) { mutableStateOf<CatalogueBook?>(null) }
    val focus = LocalFocusManager.current
    val submit: () -> Unit = {
        query = draft.trim()
        pageNumber = 1
        focus.clearFocus()
        if (failed) attempt++
    }
    val accept: (CataloguePage) -> Unit = {
        model.cachedPage = request to it
        result = it
    }
    LaunchedEffect(request, attempt) {
        if (provider == ArchiveCatalogue.InternetArchive && result == null) {
            try {
                accept(archiveBooks(request))
            } catch (cancel: CancellationException) {
                throw cancel
            } catch (_: Exception) {
                failed = true
            }
        }
    }
    selected?.let { book ->
        BookDetails(book, provider, onOpen, onDownload) { selected = null }
    }
    Column(Modifier.fillMaxSize().testTag("discoverScreen")) {
        OutlinedTextField(
            draft,
            { draft = it },
            modifier = Modifier.fillMaxWidth().padding(horizontal = 10.dp, vertical = 6.dp).testTag("discoverQuery"),
            singleLine = true,
            shape = RoundedCornerShape(32.dp),
            placeholder = {
                Text("Search " + provider.label, maxLines = 1, overflow = TextOverflow.Ellipsis)
            },
            leadingIcon = { IconButton(onClick = submit) { Icon(Icons.Default.Search, "Search catalogue") } },
            trailingIcon = {
                Row {
                    IconButton(onClick = { onOpen(request.copy(query = draft.trim()).siteUri()) }) {
                        Icon(painterResource(R.drawable.ic_catalogue_globe), "Open catalogue website")
                    }
                    IconButton(onClick = onDownloads) { Icon(Icons.AutoMirrored.Filled.List, "Downloads") }
                }
            },
            keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
            keyboardActions = KeyboardActions(onSearch = { submit() }),
        )
        Row(Modifier.fillMaxWidth().padding(horizontal = 4.dp), verticalAlignment = Alignment.CenterVertically) {
            CatalogueFilter(language.label, CatalogueLanguage.entries.map { it.label }, Modifier.weight(1f), "catalogueLanguage") { label ->
                language = CatalogueLanguage.entries.first { it.label == label }
                pageNumber = 1
            }
            CatalogueFilter(
                provider.label,
                ArchiveCatalogue.entries.map { it.label },
                Modifier.weight(1.25f),
                "catalogueProvider",
            ) { label ->
                provider = ArchiveCatalogue.entries.first { it.label == label }
                subject = ""
                pageNumber = 1
            }
            val subjects = if (provider == ArchiveCatalogue.Anna) annaSubjects.keys.toList() else zSubjects.keys.toList()
            CatalogueFilter(subject.ifEmpty { "All topics" }, listOf("All topics") + subjects, Modifier.weight(1f), "catalogueSubject") {
                subject = it.takeUnless { label -> label == "All topics" }.orEmpty()
                pageNumber = 1
            }
        }
        val page = result
        when {
            failed ->
                Column(Modifier.padding(16.dp)) {
                    Text("Couldn’t load " + provider.label + ". Check your connection and try again.")
                    Row {
                        TextButton(onClick = { attempt++ }) { Text("Retry") }
                        TextButton(onClick = { onOpen(request.siteUri()) }) { Text("Open website") }
                    }
                }
            page != null ->
                key(request) {
                    CatalogueGrid(page, pageNumber, onSelect = { selected = it }, onChangePage = { pageNumber = it })
                }
            provider == ArchiveCatalogue.InternetArchive ->
                Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                    CircularProgressIndicator(Modifier.size(32.dp))
                }
            else -> key(request, attempt) { ProviderBrowser(request, accept, onOpen) { failed = true } }
        }
    }
}

@Composable
private fun CatalogueFilter(
    label: String,
    options: List<String>,
    modifier: Modifier,
    tag: String,
    choose: (String) -> Unit,
) {
    var expanded by remember { mutableStateOf(false) }
    Box(modifier) {
        TextButton(onClick = {
            expanded = true
        }, modifier = Modifier.fillMaxWidth().testTag(tag), contentPadding = PaddingValues(horizontal = 2.dp)) {
            Text(label, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f, fill = false))
            Icon(Icons.Default.ArrowDropDown, null, Modifier.size(16.dp))
        }
        DropdownMenu(expanded, onDismissRequest = { expanded = false }) {
            options.forEach { option ->
                DropdownMenuItem(text = { Text(option) }, onClick = {
                    expanded = false
                    choose(option)
                })
            }
        }
    }
}

@Composable
internal fun CatalogueGrid(
    page: CataloguePage,
    number: Int,
    onSelect: (CatalogueBook) -> Unit,
    onChangePage: (Int) -> Unit,
) {
    LazyVerticalGrid(
        columns = GridCells.Fixed(3),
        state = rememberLazyGridState(),
        modifier = Modifier.fillMaxSize().testTag("catalogueGrid"),
        contentPadding = PaddingValues(start = 6.dp, end = 6.dp, top = 4.dp, bottom = 16.dp),
        horizontalArrangement = Arrangement.spacedBy(5.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp),
    ) {
        if (page.books.isEmpty()) {
            item(span = { GridItemSpan(maxLineSpan) }) {
                Text("No books found. Try another search or change the filters.", Modifier.padding(12.dp))
            }
        }
        items(page.books, key = { it.url }) { book ->
            Column(Modifier.fillMaxWidth().clickable { onSelect(book) }, horizontalAlignment = Alignment.CenterHorizontally) {
                Box(
                    Modifier
                        .fillMaxWidth()
                        .aspectRatio(0.69f)
                        .clip(RoundedCornerShape(6.dp))
                        .background(MaterialTheme.colorScheme.surfaceContainerHighest),
                    contentAlignment = Alignment.Center,
                ) {
                    Text(
                        book.title.take(1),
                        style = MaterialTheme.typography.headlineLarge,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    if (book.cover != null) {
                        AsyncImage(
                            model = book.cover,
                            contentDescription = null,
                            contentScale = ContentScale.Crop,
                            modifier = Modifier.fillMaxSize(),
                        )
                    }
                }
                Spacer(Modifier.height(5.dp))
                Text(
                    book.title,
                    textAlign = TextAlign.Center,
                    style = MaterialTheme.typography.bodyMedium,
                    minLines = 2,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
        if (number > 1 || page.hasNext) {
            item(span = { GridItemSpan(maxLineSpan) }) {
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                    TextButton(onClick = { onChangePage(number - 1) }, enabled = number > 1) { Text("Previous") }
                    TextButton(onClick = { onChangePage(number + 1) }, enabled = page.hasNext) { Text("Next") }
                }
            }
        }
    }
}

@Composable
private fun BookDetails(
    book: CatalogueBook,
    provider: ArchiveCatalogue,
    onOpen: (Uri) -> Unit,
    onDownload: (CatalogueFile) -> Unit,
    dismiss: () -> Unit,
) {
    var files by remember(book) { mutableStateOf<List<CatalogueFile>?>(null) }
    var failed by remember(book) { mutableStateOf(false) }
    LaunchedEffect(book) {
        if (provider == ArchiveCatalogue.InternetArchive) {
            try {
                files = archiveFiles(book)
            } catch (cancel: CancellationException) {
                throw cancel
            } catch (_: Exception) {
                failed = true
            }
        }
    }
    AlertDialog(onDismissRequest = dismiss, title = { Text(book.title, maxLines = 4, overflow = TextOverflow.Ellipsis) }, text = {
        Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            if (book.author.isNotBlank()) Text(book.author, style = MaterialTheme.typography.titleMedium)
            if (book.metadata.isNotBlank()) Text(book.metadata, style = MaterialTheme.typography.bodySmall)
            if (provider == ArchiveCatalogue.InternetArchive) {
                when {
                    failed -> Text("Open the book page to check available files.")
                    files == null -> CircularProgressIndicator(Modifier.size(24.dp))
                    files!!.isEmpty() -> Text("Check the book page for available formats.")
                    else ->
                        files.orEmpty().forEach { file ->
                            TextButton(onClick = {
                                dismiss()
                                onDownload(file)
                            }) {
                                Text(
                                    "Download " + file.filename.substringAfterLast('.').uppercase(),
                                )
                            }
                        }
                }
            } else if (book.downloadPage != null) {
                TextButton(onClick = { onOpen(book.downloadPage.toUri()) }) { Text("Download from " + provider.label) }
            } else {
                Text("Open the book page to choose an available free download.")
            }
        }
    }, confirmButton = {
        TextButton(onClick = { onOpen(book.url.toUri()) }) { Text("Open book page") }
    }, dismissButton = { TextButton(onClick = dismiss) { Text("Close") } })
}
