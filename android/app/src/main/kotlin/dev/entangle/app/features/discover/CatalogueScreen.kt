package dev.entangle.app.features.discover

import android.net.Uri
import androidx.compose.foundation.BorderStroke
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
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.List
import androidx.compose.material.icons.filled.ArrowDropDown
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Search
import androidx.compose.material3.Badge
import androidx.compose.material3.BadgedBox
import androidx.compose.material3.Button
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledTonalButton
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
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.core.net.toUri
import coil.compose.AsyncImage
import dev.entangle.app.R
import dev.entangle.app.data.DiscoverCatalogHint
import dev.entangle.app.data.LocalLibraryRepository
import dev.entangle.app.data.NovelStreamStore
import dev.entangle.app.domain.ReadingSettings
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
    readingSettings: ReadingSettings = ReadingSettings(),
    onStreamingChanged: (Boolean) -> Unit = {},
) {
    var provider by rememberSaveable { mutableStateOf(ArchiveCatalogue.ZLibrary) }
    var language by rememberSaveable { mutableStateOf(CatalogueLanguage.Any) }
    var subject by rememberSaveable { mutableStateOf("") }
    var pageNumber by rememberSaveable { mutableIntStateOf(1) }
    var draft by rememberSaveable { mutableStateOf("") }
    var query by rememberSaveable { mutableStateOf("") }
    var zLibraryHost by rememberSaveable { mutableStateOf(model.preferredZLibraryHost()) }
    var exhaustedMirrors by remember(provider, query, language, subject, pageNumber) { mutableStateOf(emptySet<String>()) }
    var attempt by remember { mutableIntStateOf(0) }
    val request =
        CatalogueRequest(
            provider = provider,
            query = query,
            language = language,
            subject = subject,
            page = pageNumber,
            hostOverride = zLibraryHost.takeIf { provider == ArchiveCatalogue.ZLibrary && it != provider.host },
        )
    var result by remember(request, attempt) { mutableStateOf(model.cachedPage?.takeIf { it.first == request }?.second) }
    var failed by remember(request, attempt) { mutableStateOf(false) }
    var selected by remember(request) { mutableStateOf<CatalogueBook?>(null) }
    var streamRequest by remember { mutableStateOf<NovelStreamRequest?>(null) }
    var webStreamTarget by remember { mutableStateOf<Pair<String, String>?>(null) }
    var nativeStreamBook by remember { mutableStateOf<NativeStreamBook?>(null) }
    var signInSheetUrl by remember { mutableStateOf<String?>(null) }

    fun tryNextZLibraryMirror(): Boolean {
        if (provider != ArchiveCatalogue.ZLibrary) return false
        val current = request.effectiveHost()
        val next = nextZLibraryMirror(current, exhaustedMirrors) ?: return false
        exhaustedMirrors = exhaustedMirrors + current.lowercase()
        zLibraryHost = next
        failed = false
        model.cachedPage = null
        result = null
        attempt++
        return true
    }

    LaunchedEffect(streamRequest, webStreamTarget, nativeStreamBook, isActive) {
        onStreamingChanged((streamRequest != null || webStreamTarget != null || nativeStreamBook != null) && isActive)
    }
    DisposableEffect(Unit) {
        onDispose { onStreamingChanged(false) }
    }

    val focus = LocalFocusManager.current
    val submit: () -> Unit = {
        query = draft.trim()
        pageNumber = 1
        focus.clearFocus()
        if (failed) {
            exhaustedMirrors = emptySet()
            attempt++
        }
    }
    val accept: (CataloguePage) -> Unit = { acceptedPage ->
        if (provider == ArchiveCatalogue.ZLibrary && acceptedPage.books.isNotEmpty()) {
            val workingHost =
                acceptedPage.books
                    .firstOrNull()
                    ?.url
                    ?.toUri()
                    ?.host ?: zLibraryHost
            model.rememberZLibraryHost(workingHost)
        }
        model.cachedPage = request to acceptedPage
        result = acceptedPage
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

    signInSheetUrl?.let { targetUrl ->
        ProviderSignInSheet(
            providerLabel = provider.label,
            initialUrl = targetUrl,
            fallbackHost = request.effectiveHost(),
            onInspectBookUrl = { uri ->
                signInSheetUrl = null
                selected =
                    CatalogueBook(
                        title = provider.label,
                        author = "",
                        cover = null,
                        url = uri.toString(),
                    )
            },
            onDownloadIntercepted = { intercepted ->
                signInSheetUrl = null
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
            onDone = { shouldRefresh ->
                signInSheetUrl = null
                if (shouldRefresh) {
                    model.cachedPage = null
                    result = null
                    attempt++
                }
            },
        )
    }

    selected?.let { book ->
        BookDetails(
            book = book,
            provider = provider,
            model = model,
            onImportLocal = onImportLocal,
            onStreamNovel = { novelReq ->
                selected = null
                streamRequest = novelReq
            },
            onStreamWebUrl = { title, url ->
                selected = null
                webStreamTarget = title to url
            },
            onStreamNativeBook = { streamBook ->
                selected = null
                nativeStreamBook = streamBook
            },
            dismiss = { selected = null },
        )
    }

    streamRequest?.let { novelReq ->
        NovelStreamReader(
            request = novelReq,
            settings = readingSettings,
            onClose = { streamRequest = null },
            onSaveChapter = { chapter ->
                model.downloadNovelChaptersAndImport(
                    title = novelReq.book.title,
                    author = novelReq.book.author,
                    chapters = listOf(chapter),
                    skipIndexing = true,
                    onImportLocal = onImportLocal,
                    source = novelReq.provider,
                    coverUrl = novelReq.book.cover,
                )
            },
        )
        return
    }

    webStreamTarget?.let { (streamTitle, streamUrl) ->
        ProviderWebStreamReader(
            title = streamTitle,
            streamUrl = streamUrl,
            allowedHost = provider.host,
            settings = readingSettings,
            onClose = { webStreamTarget = null },
        )
        return
    }

    nativeStreamBook?.let { streamBook ->
        val streamContext = LocalContext.current
        var savedStream by remember(streamBook.file) { mutableStateOf(false) }
        NativeStreamBookReader(
            book = streamBook,
            settings = readingSettings,
            savedToLibrary = savedStream,
            onSaveToLibrary = {
                if (!savedStream) {
                    savedStream = true
                    val ext = streamBook.file.extension.ifBlank { "epub" }
                    val importCopy = File(streamContext.cacheDir, "save_${System.currentTimeMillis()}.$ext")
                    runCatching { streamBook.file.copyTo(importCopy, overwrite = true) }.onSuccess {
                        onImportLocal(streamBook.title, importCopy, streamBook.mediaType, true)
                    }
                }
            },
            onClose = { nativeStreamBook = null },
        )
        return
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
                Row(verticalAlignment = Alignment.CenterVertically) {
                    if (draft.isNotEmpty()) {
                        IconButton(onClick = {
                            draft = ""
                            if (query.isNotEmpty()) {
                                query = ""
                                pageNumber = 1
                            }
                        }) {
                            Icon(Icons.Default.Close, "Clear search", modifier = Modifier.size(18.dp))
                        }
                    }
                    IconButton(onClick = { onOpen(request.copy(query = draft.trim()).siteUri()) }) {
                        Icon(painterResource(R.drawable.ic_catalogue_globe), "Open catalogue website")
                    }
                    IconButton(onClick = onDownloads) {
                        val activeDownloads = discoverState.downloads.any { it.active }
                        if (activeDownloads) {
                            BadgedBox(badge = { Badge() }) {
                                Icon(Icons.AutoMirrored.Filled.List, "Downloads")
                            }
                        } else {
                            Icon(Icons.AutoMirrored.Filled.List, "Downloads")
                        }
                    }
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
        Row(Modifier.fillMaxWidth().padding(horizontal = 6.dp), verticalAlignment = Alignment.CenterVertically) {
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
                        TextButton(onClick = {
                            exhaustedMirrors = emptySet()
                            attempt++
                        }) { Text("Retry") }
                        if (provider.usesWebBrowser) {
                            TextButton(onClick = { signInSheetUrl = request.siteUri().toString() }) {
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
                                signInSheetUrl = "https://${request.effectiveHost()}/login"
                            }) {
                                Text("Sign in / Browser")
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
                            selected =
                                CatalogueBook(
                                    title = provider.label,
                                    author = "",
                                    cover = null,
                                    url = uri.toString(),
                                )
                        },
                        onFailure = {
                            if (!tryNextZLibraryMirror()) failed = true
                        },
                        onAutoFailover =
                            if (provider == ArchiveCatalogue.ZLibrary) {
                                { tryNextZLibraryMirror() }
                            } else {
                                null
                            },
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
        contentPadding = PaddingValues(start = 8.dp, end = 8.dp, top = 4.dp, bottom = 16.dp + bottomBarClearance),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp),
    ) {
        if (page.books.isEmpty()) {
            item(span = { GridItemSpan(maxLineSpan) }) {
                Text("No books found. Try another search or change the filters.", Modifier.padding(12.dp))
            }
        }
        items(page.books, key = { it.url }) { book ->
            Column(
                Modifier.fillMaxWidth().clip(RoundedCornerShape(8.dp)).clickable { onSelect(book) },
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                Surface(
                    shape = RoundedCornerShape(8.dp),
                    color = MaterialTheme.colorScheme.surfaceContainerHighest,
                    border = BorderStroke(0.5.dp, MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.55f)),
                    modifier = Modifier.fillMaxWidth().aspectRatio(0.68f),
                ) {
                    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                        Text(
                            book.title.take(1).uppercase(),
                            style = MaterialTheme.typography.headlineLarge.copy(fontFamily = FontFamily.Serif),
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
                        if (book.formatLabel.isNotBlank()) {
                            Surface(
                                shape = RoundedCornerShape(5.dp),
                                color = MaterialTheme.colorScheme.surfaceContainerHigh.copy(alpha = 0.90f),
                                modifier = Modifier.align(Alignment.BottomStart).padding(5.dp),
                            ) {
                                Text(
                                    book.formatLabel.take(5),
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.onSurface,
                                    modifier = Modifier.padding(horizontal = 5.dp, vertical = 2.dp),
                                )
                            }
                        }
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
                if (book.author.isNotBlank()) {
                    Text(
                        book.author,
                        textAlign = TextAlign.Center,
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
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
    onImportLocal: (title: String, file: File, mediaType: String, skipIndexing: Boolean) -> Unit,
    dismiss: () -> Unit,
    onStreamNovel: (NovelStreamRequest) -> Unit = {},
    onStreamWebUrl: (title: String, url: String) -> Unit = { _, _ -> },
    onStreamNativeBook: (NativeStreamBook) -> Unit = {},
) {
    val appContext = LocalContext.current.applicationContext
    val streamStore = remember(appContext) { NovelStreamStore(appContext) }
    var files by remember(book) { mutableStateOf<List<CatalogueFile>?>(null) }
    var chapters by remember(book) { mutableStateOf<List<RemoteChapter>?>(null) }
    var description by remember(book) { mutableStateOf("") }
    var failed by remember(book) { mutableStateOf(false) }

    LaunchedEffect(book, provider) {
        if (provider.usesWebBrowser) return@LaunchedEffect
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
                ArchiveCatalogue.RoyalRoad -> {
                    val details = loadRoyalRoadDetails(book)
                    description = details.description
                    chapters = details.chapters
                }
                ArchiveCatalogue.ZLibrary, ArchiveCatalogue.Anna -> Unit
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
            val defaultCategory =
                when (provider) {
                    ArchiveCatalogue.MangaDex -> "Manga"
                    ArchiveCatalogue.ReadNovelFull, ArchiveCatalogue.RoyalRoad -> "Web Novels"
                    else -> null
                }
            model.setPendingCatalogHint(
                book.title,
                DiscoverCatalogHint(
                    author = book.author.takeIf { it.isNotBlank() },
                    category = defaultCategory,
                ),
            )
            model.downloadAndAutoImport(
                title = book.title,
                file = file,
                skipIndexing = skipIndexing,
                onImportLocal = onImportLocal,
            )
        },
        onStreamFile = { file ->
            dismiss()
            model.streamDirectBook(
                title = book.title,
                file = file,
                onReady = onStreamNativeBook,
            )
        },
        onDownloadIntercepted = { title, intercepted, skipIndexing, isStream ->
            dismiss()
            val file = CatalogueFile(intercepted.url, intercepted.filename)
            if (isStream) {
                model.streamDirectBook(
                    title = title,
                    file = file,
                    cookies = intercepted.cookies,
                    userAgent = intercepted.userAgent,
                    referer = intercepted.referer,
                    onReady = onStreamNativeBook,
                )
            } else {
                model.downloadAndAutoImport(
                    title = title,
                    file = file,
                    skipIndexing = skipIndexing,
                    cookies = intercepted.cookies,
                    userAgent = intercepted.userAgent,
                    referer = intercepted.referer,
                    onImportLocal = onImportLocal,
                )
            }
        },
        onStreamWebUrl = onStreamWebUrl,
        onDownloadManga = { selectedChapters ->
            dismiss()
            model.setPendingCatalogHint(
                book.title,
                DiscoverCatalogHint(
                    author = book.author.takeIf { it.isNotBlank() },
                    category = "Manga",
                ),
            )
            model.downloadMangaChaptersAndImport(
                title = book.title,
                chapters = selectedChapters,
                onImportLocal = onImportLocal,
            )
        },
        onDownloadNovel = { selectedChapters, skipIndexing ->
            dismiss()
            model.setPendingCatalogHint(
                book.title,
                DiscoverCatalogHint(
                    author = book.author.takeIf { it.isNotBlank() },
                    category = "Web Novels",
                ),
            )
            model.downloadNovelChaptersAndImport(
                title = book.title,
                author = book.author,
                chapters = selectedChapters,
                skipIndexing = skipIndexing,
                onImportLocal = onImportLocal,
                source = provider,
                coverUrl = book.cover,
            )
        },
        onHintExtracted = { title, hint -> model.setPendingCatalogHint(title, hint) },
        dismiss = dismiss,
        savedChapterIndex =
            chapters
                ?.let { list ->
                    val saved = streamStore.load(novelStreamKey(provider, book))?.chapterIndex ?: 0
                    saved.coerceIn(0, (list.size - 1).coerceAtLeast(0))
                } ?: 0,
        onStreamChapter = { idx ->
            val list = chapters
            if (!list.isNullOrEmpty()) {
                onStreamNovel(NovelStreamRequest(book, provider, list, idx))
            }
        },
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
    onStreamFile: (CatalogueFile) -> Unit,
    onDownloadIntercepted: (title: String, InterceptedDownload, skipIndexing: Boolean, isStream: Boolean) -> Unit,
    onStreamWebUrl: (title: String, url: String) -> Unit,
    onDownloadManga: (List<RemoteChapter>) -> Unit,
    onDownloadNovel: (List<RemoteChapter>, Boolean) -> Unit,
    dismiss: () -> Unit,
    savedChapterIndex: Int = 0,
    onStreamChapter: (Int) -> Unit = {},
    onHintExtracted: (String, DiscoverCatalogHint) -> Unit = { _, _ -> },
) {
    var skipIndexing by remember(book) {
        mutableStateOf(
            provider == ArchiveCatalogue.MangaDex ||
                provider == ArchiveCatalogue.ReadNovelFull ||
                provider == ArchiveCatalogue.RoyalRoad,
        )
    }
    val selectedIds = remember(book) { mutableStateListOf<String>() }

    // Background Z-Library / Anna's Archive book detail state (never auto-downloads).
    var scraped by remember(book) { mutableStateOf<ProviderScrapedDetails?>(null) }
    var bgLoading by remember(book) { mutableStateOf(provider.usesWebBrowser) }
    var bgError by remember(book) { mutableStateOf<String?>(null) }
    var websiteVisible by remember(book) { mutableStateOf(false) }
    var downloadSeq by remember(book) { mutableLongStateOf(0L) }
    var downloadCommand by remember(book) { mutableStateOf<ProviderDownloadCommand?>(null) }
    var actionStatus by remember(book) { mutableStateOf<String?>(null) }

    val displayTitle = scraped?.title?.ifBlank { book.title } ?: book.title
    val displaySubtitle = scraped?.subtitle.orEmpty()
    val displayAuthor = scraped?.author?.ifBlank { book.author } ?: book.author
    val displayCover = scraped?.cover ?: book.cover
    val displayDescription = scraped?.description?.ifBlank { description } ?: description
    val displayRating = scraped?.rating?.ifBlank { book.rating } ?: book.rating

    ModalBottomSheet(
        onDismissRequest = dismiss,
        sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
    ) {
        Column(
            Modifier
                .fillMaxWidth()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 20.dp, vertical = 10.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Row(
                Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(14.dp),
                verticalAlignment = Alignment.Top,
            ) {
                Surface(
                    shape = RoundedCornerShape(10.dp),
                    color = MaterialTheme.colorScheme.surfaceContainerHighest,
                    border = BorderStroke(0.5.dp, MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.6f)),
                    modifier = Modifier.width(86.dp).aspectRatio(0.68f),
                ) {
                    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                        Text(
                            displayTitle.take(1).uppercase(),
                            style = MaterialTheme.typography.headlineMedium.copy(fontFamily = FontFamily.Serif),
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                        if (displayCover != null) {
                            AsyncImage(
                                model = displayCover,
                                contentDescription = null,
                                contentScale = ContentScale.Crop,
                                modifier = Modifier.fillMaxSize(),
                            )
                        }
                    }
                }
                Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Text(
                        displayTitle,
                        style = MaterialTheme.typography.titleLarge.copy(fontFamily = FontFamily.Serif),
                        maxLines = 3,
                        overflow = TextOverflow.Ellipsis,
                    )
                    if (displaySubtitle.isNotBlank()) {
                        Text(
                            displaySubtitle,
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    if (displayAuthor.isNotBlank()) {
                        Text(displayAuthor, style = MaterialTheme.typography.titleSmall, color = MaterialTheme.colorScheme.primary)
                    }
                    val quickBadges =
                        listOfNotNull(
                            displayRating.takeIf { it.isNotBlank() },
                            book.formatLabel.takeIf { it.isNotBlank() },
                            book.fileSizeLabel.takeIf { it.isNotBlank() },
                            book.year.takeIf { it.isNotBlank() },
                            book.language.takeIf { it.isNotBlank() },
                        ).distinct()
                    if (quickBadges.isNotEmpty()) {
                        Text(
                            quickBadges.joinToString(" · "),
                            style = MaterialTheme.typography.labelMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    } else if (book.metadata.isNotBlank()) {
                        Text(
                            book.metadata,
                            style = MaterialTheme.typography.labelMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
            }

            if (provider.usesWebBrowser && bgLoading && scraped == null) {
                Row(
                    Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    CircularProgressIndicator(Modifier.size(16.dp), strokeWidth = 2.dp)
                    Text(
                        "Loading details & formats from ${provider.label}…",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }

            val allProps = scraped?.properties.orEmpty()
            val categoryValue =
                allProps
                    .firstOrNull { (k, _) ->
                        k.contains("categor", ignoreCase = true) ||
                            k.contains("subject", ignoreCase = true) ||
                            k.contains("genre", ignoreCase = true)
                    }?.second
                    ?.substringAfter(" - ")
                    ?.substringAfter(" / ")
                    ?.trim()
                    .orEmpty()
            val compactMeta =
                allProps
                    .filterNot { (k, _) ->
                        val lower = k.lowercase()
                        "categor" in lower ||
                            "subject" in lower ||
                            "genre" in lower ||
                            lower == "content type" ||
                            lower == "year" ||
                            lower == "language" ||
                            lower == "file"
                    }.take(4)
                    .map { (k, v) -> "${k.replace("ISBN, ASIN, ISSN", "ID")}: $v" }
            if (categoryValue.isNotBlank() || compactMeta.isNotEmpty()) {
                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    if (categoryValue.isNotBlank()) {
                        Surface(
                            shape = RoundedCornerShape(8.dp),
                            color = MaterialTheme.colorScheme.secondaryContainer.copy(alpha = 0.65f),
                        ) {
                            Text(
                                categoryValue,
                                style = MaterialTheme.typography.labelMedium,
                                color = MaterialTheme.colorScheme.onSecondaryContainer,
                                modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp),
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                    }
                    if (compactMeta.isNotEmpty()) {
                        Text(
                            compactMeta.joinToString(" · "),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
            }

            if (displayDescription.isNotBlank()) {
                var expanded by remember(book) { mutableStateOf(false) }
                Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Text("About this book", style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.primary)
                    Text(
                        displayDescription,
                        style = MaterialTheme.typography.bodySmall,
                        maxLines = if (expanded) Int.MAX_VALUE else 5,
                        overflow = if (expanded) TextOverflow.Visible else TextOverflow.Ellipsis,
                        modifier = Modifier.clickable { expanded = !expanded },
                    )
                    if (displayDescription.length > 220) {
                        Text(
                            if (expanded) "Show less" else "Show more",
                            style = MaterialTheme.typography.labelMedium,
                            color = MaterialTheme.colorScheme.primary,
                            modifier = Modifier.clickable { expanded = !expanded },
                        )
                    }
                }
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
                    val details = scraped
                    actionStatus?.let { status ->
                        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            CircularProgressIndicator(Modifier.size(16.dp), strokeWidth = 2.dp)
                            Text(status, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.primary)
                        }
                    }
                    if (!details?.quotaMessage.isNullOrBlank()) {
                        Surface(
                            color = MaterialTheme.colorScheme.errorContainer,
                            shape = RoundedCornerShape(10.dp),
                            modifier = Modifier.fillMaxWidth(),
                        ) {
                            Text(
                                details!!.quotaMessage,
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onErrorContainer,
                                modifier = Modifier.padding(10.dp),
                            )
                        }
                    }
                    if (bgError != null && details == null) {
                        Text(
                            bgError.orEmpty(),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.error,
                        )
                    }
                    if (details != null && (details.needsLogin || details.needsChallenge) && details.formats.none { !it.requiresLogin }) {
                        Surface(
                            color = MaterialTheme.colorScheme.secondaryContainer,
                            shape = RoundedCornerShape(12.dp),
                            modifier = Modifier.fillMaxWidth(),
                        ) {
                            Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                                Text(
                                    if (details.needsChallenge) {
                                        "${provider.label} requires quick browser verification."
                                    } else {
                                        "Sign in to ${provider.label} to unlock downloads & online reading."
                                    },
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSecondaryContainer,
                                )
                                Button(
                                    onClick = { websiteVisible = true },
                                    modifier = Modifier.fillMaxWidth(),
                                ) {
                                    Text(if (details.needsChallenge) "Verify in browser" else "Sign in to ${provider.label}")
                                }
                            }
                        }
                    }

                    // Stream Reading (only shown when verified same-domain online reader works)
                    details?.streamUrl?.let { sUrl ->
                        FilledTonalButton(
                            onClick = { onStreamWebUrl(displayTitle, sUrl) },
                            modifier = Modifier.fillMaxWidth().height(46.dp),
                            shape = RoundedCornerShape(14.dp),
                        ) {
                            Text(
                                if (details.streamLabel.isNotBlank()) {
                                    "${details.streamLabel} · Stream"
                                } else {
                                    "Read Online · Stream"
                                },
                            )
                        }
                    }

                    // On-click Download buttons (HTML conversions filtered out; no fake Z-Library stream button)
                    val formats = details?.formats.orEmpty()
                    if (formats.isNotEmpty()) {
                        val primary = formats.first()
                        val primaryLabel =
                            buildString {
                                append("Download")
                                if (primary.format.isNotBlank()) {
                                    append(" ")
                                    append(primary.format)
                                }
                                if (primary.size.isNotBlank()) {
                                    append(" · ")
                                    append(primary.size)
                                } else if (primary.format.isBlank() && primary.label.isNotBlank()) {
                                    append(" · ")
                                    append(primary.label)
                                }
                            }
                        Button(
                            onClick = {
                                actionStatus = "Downloading ${primary.format.ifBlank { "book" }}…"
                                downloadCommand = ProviderDownloadCommand(++downloadSeq, primary, stream = false)
                            },
                            modifier = Modifier.fillMaxWidth().height(48.dp),
                            shape = RoundedCornerShape(14.dp),
                        ) {
                            Text(primaryLabel, fontWeight = FontWeight.SemiBold)
                        }
                        if (formats.size > 1) {
                            FlowRow(
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                                verticalArrangement = Arrangement.spacedBy(6.dp),
                            ) {
                                formats.drop(1).forEach { fmt ->
                                    val chipText =
                                        listOf(fmt.format, fmt.size)
                                            .filter { it.isNotBlank() }
                                            .joinToString(" · ")
                                            .ifBlank { fmt.label }
                                    OutlinedButton(
                                        onClick = {
                                            actionStatus = "Downloading ${fmt.format.ifBlank { "file" }}…"
                                            downloadCommand = ProviderDownloadCommand(++downloadSeq, fmt, stream = false)
                                        },
                                        shape = RoundedCornerShape(12.dp),
                                    ) {
                                        Text(chipText)
                                    }
                                }
                            }
                        }
                    } else if (!bgLoading && details != null && !details.needsLogin && !details.needsChallenge) {
                        Text(
                            "No direct download buttons were detected on this page. Open the webpage below to inspect.",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }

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
                            onHintExtracted(
                                resolvedTitle,
                                extractCatalogHint(resolvedAuthor, extracted.properties),
                            )
                            if ((extracted.needsLogin || extracted.needsChallenge) && wasActing) {
                                websiteVisible = true
                            }
                        },
                        onDownloadIntercepted = { intercepted, stream ->
                            actionStatus = null
                            onHintExtracted(
                                displayTitle,
                                extractCatalogHint(displayAuthor, scraped?.properties.orEmpty()),
                            )
                            onDownloadIntercepted(displayTitle, intercepted, skipIndexing, stream)
                        },
                        onFailed = { err ->
                            bgError = err
                            actionStatus = null
                        },
                    )
                }
                failed -> Text("Couldn’t load available files or chapters from ${provider.label}.")
                provider == ArchiveCatalogue.MangaDex ||
                    provider == ArchiveCatalogue.ReadNovelFull ||
                    provider == ArchiveCatalogue.RoyalRoad -> {
                    when {
                        chapters == null -> CircularProgressIndicator(Modifier.size(24.dp))
                        chapters.isEmpty() -> Text("No readable chapters found.")
                        else -> {
                            val unitLabel = if (provider == ArchiveCatalogue.MangaDex) "CBZ Manga" else "HTML Novel"
                            val selectionCap = if (provider == ArchiveCatalogue.MangaDex) 25 else 500
                            Text("${chapters.size} chapters available · Pack as $unitLabel", style = MaterialTheme.typography.labelLarge)
                            if (provider != ArchiveCatalogue.MangaDex) {
                                Button(
                                    onClick = { onStreamChapter(savedChapterIndex) },
                                    modifier = Modifier.fillMaxWidth(),
                                ) {
                                    Text(
                                        if (savedChapterIndex > 0) {
                                            "Read · Continue Chapter ${chapters
                                                .getOrNull(savedChapterIndex)
                                                ?.number ?: (savedChapterIndex + 1)}"
                                        } else {
                                            "Read now · stream chapters in-app"
                                        },
                                    )
                                }
                            }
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
                                        if (provider == ArchiveCatalogue.MangaDex) {
                                            "Download First ${firstFive.size} Ch."
                                        } else {
                                            "Download Ch. 1–${chapters.take(15).size}"
                                        },
                                    )
                                }
                                if (provider != ArchiveCatalogue.MangaDex && chapters.size > 15) {
                                    Button(onClick = { onDownloadNovel(chapters.take(selectionCap), skipIndexing) }) {
                                        Text("Download All (${chapters.size})")
                                    }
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
                                itemsIndexed(chapters, key = { _, ch -> ch.id }) { chIndex, ch ->
                                    val isChecked = ch.id in selectedIds
                                    val isNovel = provider != ArchiveCatalogue.MangaDex
                                    Row(
                                        Modifier
                                            .fillMaxWidth()
                                            .clickable {
                                                if (isNovel) {
                                                    onStreamChapter(chIndex)
                                                } else if (isChecked) {
                                                    selectedIds.remove(ch.id)
                                                } else if (selectedIds.size < selectionCap) {
                                                    selectedIds.add(ch.id)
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
                        else -> {
                            val primary = files.first()
                            val primaryMedia = LocalLibraryRepository.documentTypeForName(primary.filename)
                            if (primaryMedia in LocalLibraryRepository.supportedTypes) {
                                FilledTonalButton(
                                    onClick = { onStreamFile(primary) },
                                    modifier = Modifier.fillMaxWidth(),
                                ) {
                                    Text("Stream & Read · ${primary.filename.substringAfterLast('.').uppercase()}")
                                }
                            }
                            files.forEachIndexed { idx, file ->
                                val ext = file.filename.substringAfterLast('.').uppercase()
                                val label = file.label.ifBlank { "Download & Read · $ext" }
                                if (idx == 0) {
                                    Button(
                                        onClick = { onDownloadFile(file, skipIndexing) },
                                        modifier = Modifier.fillMaxWidth(),
                                    ) {
                                        Text(label)
                                    }
                                } else {
                                    OutlinedButton(
                                        onClick = { onDownloadFile(file, skipIndexing) },
                                        modifier = Modifier.fillMaxWidth(),
                                    ) {
                                        Text(label)
                                    }
                                }
                            }
                        }
                    }
                }
            }

            Row(
                Modifier.fillMaxWidth(),
                horizontalArrangement = if (provider.usesWebBrowser) Arrangement.SpaceBetween else Arrangement.End,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                if (provider.usesWebBrowser) {
                    TextButton(onClick = { websiteVisible = !websiteVisible }) {
                        Text(if (websiteVisible) "Hide webpage" else "Open ${provider.label} page")
                    }
                }
                TextButton(onClick = dismiss) { Text("Close") }
            }
        }
    }
}

private fun extractCatalogHint(
    author: String,
    properties: List<Pair<String, String>>,
): DiscoverCatalogHint {
    val categoryValue =
        properties
            .firstOrNull { (k, _) ->
                k.contains("categor", ignoreCase = true) ||
                    k.contains("subject", ignoreCase = true) ||
                    k.contains("genre", ignoreCase = true)
            }?.second
    val isbnValue =
        properties
            .firstOrNull { (k, _) -> k.contains("isbn", ignoreCase = true) }
            ?.second
    val subjects =
        categoryValue
            ?.split(',', ';', '|')
            ?.map { it.trim() }
            ?.filter { it.isNotBlank() }
            .orEmpty()
    return DiscoverCatalogHint(
        author = author.takeIf { it.isNotBlank() },
        category = subjects.firstOrNull(),
        subjects = subjects,
        isbn = isbnValue,
    )
}
