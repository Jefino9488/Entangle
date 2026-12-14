package dev.entangle.app.features.discover

import android.net.Uri
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.List
import androidx.compose.material.icons.filled.ArrowDropDown
import androidx.compose.material.icons.filled.Search
import androidx.compose.material3.Button
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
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
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateListOf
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
import coil.compose.AsyncImage
import dev.entangle.app.R
import dev.entangle.app.ui.LocalEntangleBottomBarPadding
import kotlinx.coroutines.CancellationException
import java.io.File

@Composable
internal fun CatalogueScreen(
    model: DiscoverViewModel,
    discoverState: DiscoverState,
    onOpen: (Uri) -> Unit,
    onDownloads: () -> Unit,
    onImportLocal: (title: String, file: File, mediaType: String, skipIndexing: Boolean) -> Unit,
    onOpenImportedBook: (String) -> Unit = {},
    isActive: Boolean = true,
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
    var inAppSheet by remember { mutableStateOf<Pair<String, String>?>(null) }
    var skipIndexInApp by remember { mutableStateOf(false) }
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
    LaunchedEffect(isActive, request, attempt) {
        if (isActive && !provider.usesWebBrowser && result == null) {
            try {
                accept(fetchCataloguePage(request))
            } catch (cancel: CancellationException) {
                throw cancel
            } catch (_: Exception) {
                failed = true
            }
        }
    }

    inAppSheet?.let { (sheetTitle, targetUrl) ->
        InAppProviderBookSheet(
            title = sheetTitle,
            initialUrl = targetUrl,
            fallbackHost = provider.host,
            onDownloadIntercepted = { intercepted ->
                inAppSheet = null
                model.downloadAndAutoImport(
                    title = sheetTitle,
                    file = CatalogueFile(intercepted.url, intercepted.filename),
                    skipIndexing = skipIndexInApp,
                    cookies = intercepted.cookies,
                    userAgent = intercepted.userAgent,
                    referer = intercepted.referer,
                    onImportLocal = onImportLocal,
                )
            },
            onDismiss = { inAppSheet = null },
        )
    }

    selected?.let { book ->
        BookDetails(
            book = book,
            provider = provider,
            model = model,
            onOpenInApp = { url, fastRead ->
                skipIndexInApp = fastRead
                selected = null
                inAppSheet = book.title to url
            },
            onImportLocal = onImportLocal,
            dismiss = { selected = null },
        )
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
        discoverState.activeTask?.let { task ->
            Surface(
                color = MaterialTheme.colorScheme.secondaryContainer,
                modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 2.dp),
                shape = RoundedCornerShape(12.dp),
            ) {
                Column(Modifier.padding(horizontal = 12.dp, vertical = 8.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    val label =
                        if (discoverState.progressPercent != null) {
                            "$task (${discoverState.progressPercent}%)"
                        } else {
                            task
                        }
                    Text(label, style = MaterialTheme.typography.labelMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    if (discoverState.progressPercent != null) {
                        LinearProgressIndicator(
                            progress = { discoverState.progressPercent / 100f },
                            modifier = Modifier.fillMaxWidth(),
                        )
                    } else {
                        LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
                    }
                }
            }
        }
        discoverState.notice?.let { notice ->
            Surface(
                color = MaterialTheme.colorScheme.surfaceContainerHigh,
                modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 2.dp),
                shape = RoundedCornerShape(12.dp),
            ) {
                Row(
                    Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 4.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(notice, Modifier.weight(1f), style = MaterialTheme.typography.bodySmall)
                    discoverState.lastImportedDocumentId?.let { docId ->
                        TextButton(onClick = {
                            model.showNotice(null)
                            onOpenImportedBook(docId)
                        }) { Text("Read now") }
                    }
                    TextButton(onClick = { model.showNotice(null) }) { Text("Dismiss") }
                }
            }
        }
        Row(Modifier.fillMaxWidth().padding(horizontal = 4.dp), verticalAlignment = Alignment.CenterVertically) {
            CatalogueFilter(language.label, CatalogueLanguage.entries.map { it.label }, Modifier.weight(1f), "catalogueLanguage") { label ->
                language = CatalogueLanguage.entries.first { it.label == label }
                pageNumber = 1
            }
            CatalogueFilter(
                provider.label,
                ArchiveCatalogue.entries.map { it.label },
                Modifier.weight(1.35f),
                "catalogueProvider",
            ) { label ->
                provider = ArchiveCatalogue.entries.first { it.label == label }
                subject = ""
                pageNumber = 1
            }
            val subjects = if (provider == ArchiveCatalogue.Anna) annaSubjects.keys.toList() else zSubjects.keys.toList()
            CatalogueFilter(subject.ifEmpty { "All topics" }, listOf("All topics") + subjects, Modifier.weight(0.95f), "catalogueSubject") {
                subject = it.takeUnless { label -> label == "All topics" }.orEmpty()
                pageNumber = 1
            }
        }
        val page = result
        when {
            failed ->
                Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Text("Couldn’t load " + provider.label + ". Check your connection and try again.")
                    Row {
                        TextButton(onClick = { attempt++ }) { Text("Retry") }
                        if (provider.usesWebBrowser) {
                            TextButton(onClick = { inAppSheet = provider.label to request.siteUri().toString() }) {
                                Text("Open in-app browser")
                            }
                        }
                    }
                }
            page != null ->
                Column(Modifier.weight(1f).fillMaxWidth()) {
                    if (provider.usesWebBrowser) {
                        Row(
                            Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 2.dp),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Text(
                                "${page.books.size} books · ${provider.label}",
                                style = MaterialTheme.typography.labelMedium,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                            TextButton(onClick = {
                                model.cachedPage = null
                                result = null
                            }) {
                                Text("In-app browser / Sign in")
                            }
                        }
                    }
                    key(request) {
                        CatalogueGrid(page, pageNumber, onSelect = { selected = it }, onChangePage = { pageNumber = it })
                    }
                }
            !provider.usesWebBrowser ->
                Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                    CircularProgressIndicator(Modifier.size(32.dp))
                }
            else ->
                key(request, attempt) {
                    ProviderBrowser(
                        request = request,
                        onPage = accept,
                        onDirectDownload = { intercepted ->
                            model.downloadAndAutoImport(
                                title = intercepted.filename.substringBeforeLast('.'),
                                file = CatalogueFile(intercepted.url, intercepted.filename),
                                skipIndexing = false,
                                cookies = intercepted.cookies,
                                userAgent = intercepted.userAgent,
                                referer = intercepted.referer,
                                onImportLocal = onImportLocal,
                            )
                        },
                        onInspectUrl = { uri ->
                            skipIndexInApp = false
                            inAppSheet = provider.label to uri.toString()
                        },
                        onFailure = { failed = true },
                    )
                }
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
    val bottomBarClearance = LocalEntangleBottomBarPadding.current
    LazyVerticalGrid(
        columns = GridCells.Fixed(3),
        state = rememberLazyGridState(),
        modifier = Modifier.fillMaxSize().testTag("catalogueGrid"),
        contentPadding = PaddingValues(start = 6.dp, end = 6.dp, top = 4.dp, bottom = 16.dp + bottomBarClearance),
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
    model: DiscoverViewModel,
    onOpenInApp: (url: String, fastRead: Boolean) -> Unit,
    onImportLocal: (title: String, file: File, mediaType: String, skipIndexing: Boolean) -> Unit,
    dismiss: () -> Unit,
) {
    var files by remember(book) { mutableStateOf<List<CatalogueFile>?>(null) }
    var chapters by remember(book) { mutableStateOf<List<RemoteChapter>?>(null) }
    var description by remember(book) { mutableStateOf("") }
    var failed by remember(book) { mutableStateOf(false) }

    LaunchedEffect(book, provider) {
        try {
            when (provider) {
                ArchiveCatalogue.InternetArchive -> files = archiveFiles(book)
                ArchiveCatalogue.StandardEbooks -> files = loadStandardEbooksFiles(book.url)
                ArchiveCatalogue.OpenLibrary -> files = loadOpenLibraryFiles(book)
                ArchiveCatalogue.Arxiv -> files = listOfNotNull(book.directFile)
                ArchiveCatalogue.MangaDex -> chapters = loadMangaDexChapters(book.providerId)
                ArchiveCatalogue.ReadNovelFull -> {
                    val details = loadReadNovelFullDetails(book.url)
                    description = details.description
                    chapters = details.chapters
                }
                ArchiveCatalogue.ZLibrary, ArchiveCatalogue.Anna -> files = emptyList()
            }
        } catch (cancel: CancellationException) {
            throw cancel
        } catch (_: Exception) {
            failed = true
        }
    }

    BookDetailsSheet(
        provider = provider,
        book = book,
        files = files,
        chapters = chapters,
        description = description,
        failed = failed,
        onDownloadFile = { file, skipIndexing ->
            dismiss()
            model.downloadAndAutoImport(
                title = book.title,
                file = file,
                skipIndexing = skipIndexing,
                onImportLocal = onImportLocal,
            )
        },
        onDownloadManga = { selectedChapters ->
            dismiss()
            model.downloadMangaChaptersAndImport(
                title = book.title,
                chapters = selectedChapters,
                onImportLocal = onImportLocal,
            )
        },
        onDownloadNovel = { selectedChapters, skipIndexing ->
            dismiss()
            model.downloadNovelChaptersAndImport(
                title = book.title,
                author = book.author,
                chapters = selectedChapters,
                skipIndexing = skipIndexing,
                onImportLocal = onImportLocal,
            )
        },
        onOpenInApp = onOpenInApp,
        dismiss = dismiss,
    )
}

@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
private fun BookDetailsSheet(
    provider: ArchiveCatalogue,
    book: CatalogueBook,
    files: List<CatalogueFile>?,
    chapters: List<RemoteChapter>?,
    description: String,
    failed: Boolean,
    onDownloadFile: (CatalogueFile, Boolean) -> Unit,
    onDownloadManga: (List<RemoteChapter>) -> Unit,
    onDownloadNovel: (List<RemoteChapter>, Boolean) -> Unit,
    onOpenInApp: (url: String, fastRead: Boolean) -> Unit,
    dismiss: () -> Unit,
) {
    var skipIndexing by remember(book) {
        mutableStateOf(provider == ArchiveCatalogue.MangaDex || provider == ArchiveCatalogue.ReadNovelFull)
    }
    val selectedIds = remember(book) { mutableStateListOf<String>() }

    ModalBottomSheet(
        onDismissRequest = dismiss,
        sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
    ) {
        Column(
            Modifier
                .fillMaxWidth()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 20.dp, vertical = 10.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Text(book.title, style = MaterialTheme.typography.titleLarge)
            if (book.author.isNotBlank()) Text(book.author, style = MaterialTheme.typography.titleMedium)
            if (book.metadata.isNotBlank()) {
                Text(book.metadata, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            if (description.isNotBlank()) {
                Text(description, style = MaterialTheme.typography.bodySmall, maxLines = 4, overflow = TextOverflow.Ellipsis)
            }

            if (provider != ArchiveCatalogue.MangaDex) {
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        Text("Fast read (skip heavy indexing)", style = MaterialTheme.typography.bodyMedium)
                        Text(
                            "Open immediately; index later from Home if needed",
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    Switch(checked = skipIndexing, onCheckedChange = { skipIndexing = it })
                }
            }

            HorizontalDivider()

            when {
                provider.usesWebBrowser -> {
                    Text(
                        "Downloads directly inside Entangle and adds to your library automatically.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    if (book.downloadPage != null) {
                        Button(
                            onClick = { onOpenInApp(book.downloadPage, skipIndexing) },
                            modifier = Modifier.fillMaxWidth(),
                        ) {
                            Text("Download & Add to Library")
                        }
                    }
                    OutlinedButton(
                        onClick = { onOpenInApp(book.url, skipIndexing) },
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Text("Choose Format / Sign in (${provider.label})")
                    }
                }
                failed -> Text("Couldn’t load available files or chapters from ${provider.label}.")
                provider == ArchiveCatalogue.MangaDex || provider == ArchiveCatalogue.ReadNovelFull -> {
                    when {
                        chapters == null -> CircularProgressIndicator(Modifier.size(24.dp))
                        chapters.isEmpty() -> Text("No readable chapters found.")
                        else -> {
                            val unitLabel = if (provider == ArchiveCatalogue.MangaDex) "CBZ Manga" else "HTML Novel"
                            Text("${chapters.size} chapters available · Pack as $unitLabel", style = MaterialTheme.typography.labelLarge)
                            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                                val firstFive = chapters.take(5)
                                Button(onClick = {
                                    if (provider == ArchiveCatalogue.MangaDex) {
                                        onDownloadManga(firstFive)
                                    } else {
                                        onDownloadNovel(chapters.take(15), skipIndexing)
                                    }
                                }) {
                                    Text(
                                        if (provider ==
                                            ArchiveCatalogue.MangaDex
                                        ) {
                                            "Download First ${firstFive.size} Ch."
                                        } else {
                                            "Download Ch. 1–${chapters.take(15).size}"
                                        },
                                    )
                                }
                                if (selectedIds.isNotEmpty()) {
                                    val chosen = chapters.filter { it.id in selectedIds }
                                    Button(onClick = {
                                        if (provider == ArchiveCatalogue.MangaDex) {
                                            onDownloadManga(chosen)
                                        } else {
                                            onDownloadNovel(chosen, skipIndexing)
                                        }
                                    }) {
                                        Text("Download Selected (${chosen.size})")
                                    }
                                }
                            }
                            LazyColumn(
                                Modifier.fillMaxWidth().heightIn(max = 260.dp),
                                verticalArrangement = Arrangement.spacedBy(2.dp),
                            ) {
                                items(chapters, key = { it.id }) { ch ->
                                    val isChecked = ch.id in selectedIds
                                    Row(
                                        Modifier
                                            .fillMaxWidth()
                                            .clickable {
                                                if (isChecked) {
                                                    selectedIds.remove(ch.id)
                                                } else if (selectedIds.size <
                                                    25
                                                ) {
                                                    selectedIds.add(ch.id)
                                                }
                                            }.padding(vertical = 4.dp),
                                        verticalAlignment = Alignment.CenterVertically,
                                    ) {
                                        Checkbox(
                                            checked = isChecked,
                                            onCheckedChange = { checked ->
                                                if (checked && selectedIds.size < 25) selectedIds.add(ch.id) else selectedIds.remove(ch.id)
                                            },
                                        )
                                        Text(
                                            ch.title,
                                            Modifier.weight(1f),
                                            style = MaterialTheme.typography.bodyMedium,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis,
                                        )
                                        TextButton(onClick = {
                                            if (provider == ArchiveCatalogue.MangaDex) {
                                                onDownloadManga(listOf(ch))
                                            } else {
                                                onDownloadNovel(listOf(ch), skipIndexing)
                                            }
                                        }) {
                                            Text("Get")
                                        }
                                    }
                                }
                            }
                        }
                    }
                }
                else -> {
                    when {
                        files == null -> CircularProgressIndicator(Modifier.size(24.dp))
                        files.isEmpty() -> Text("No directly downloadable EPUB or PDF formats found.")
                        else ->
                            files.forEach { file ->
                                val ext = file.filename.substringAfterLast('.').uppercase()
                                Button(
                                    onClick = { onDownloadFile(file, skipIndexing) },
                                    modifier = Modifier.fillMaxWidth(),
                                ) {
                                    Text(file.label.ifBlank { "Download & Add $ext" })
                                }
                            }
                    }
                }
            }

            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
                TextButton(onClick = dismiss) { Text("Close") }
            }
        }
    }
}
