package dev.entangle.app.features.discover

import android.net.Uri
import androidx.compose.foundation.BorderStroke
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
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Search
import androidx.compose.material3.Badge
import androidx.compose.material3.BadgedBox
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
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
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.core.net.toUri
import coil.compose.AsyncImage
import dev.entangle.app.R
import dev.entangle.app.data.DiscoverCatalogHint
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
                Text(stringResource(R.string.catalogue_search, provider.label), maxLines = 1, overflow = TextOverflow.Ellipsis)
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
                        }) { Text(stringResource(R.string.catalogue_read_now)) }
                    }
                    TextButton(onClick = { model.showNotice(null) }) { Text(stringResource(R.string.action_dismiss)) }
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
                    Text(stringResource(R.string.catalogue_load_failed, provider.label))
                    Row {
                        TextButton(onClick = {
                            exhaustedMirrors = emptySet()
                            attempt++
                        }) { Text(stringResource(R.string.novel_reader_retry)) }
                        if (provider.usesWebBrowser) {
                            TextButton(onClick = { signInSheetUrl = request.siteUri().toString() }) {
                                Text(stringResource(R.string.catalogue_open_browser))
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
                            Row {
                                if (provider.accountPath != null) {
                                    TextButton(onClick = {
                                        signInSheetUrl = "https://${request.effectiveHost()}${provider.accountPath}"
                                    }) {
                                        Text(stringResource(R.string.catalogue_my_library))
                                    }
                                }
                                TextButton(onClick = {
                                    signInSheetUrl = "https://${request.effectiveHost()}/login"
                                }) {
                                    Text(stringResource(R.string.catalogue_sign_in))
                                }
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
                Text(stringResource(R.string.catalogue_no_books), Modifier.padding(12.dp))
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
                    TextButton(
                        onClick = { onChangePage(number - 1) },
                        enabled = number > 1,
                    ) { Text(stringResource(R.string.catalogue_previous)) }
                    TextButton(
                        onClick = { onChangePage(number + 1) },
                        enabled = page.hasNext,
                    ) { Text(stringResource(R.string.catalogue_next)) }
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
    var novelDetails by remember(book) { mutableStateOf<NovelDetails?>(null) }
    var chapters by remember(book) { mutableStateOf<List<RemoteChapter>?>(null) }
    var loadingDetails by remember(book) { mutableStateOf(!provider.usesWebBrowser) }
    var failed by remember(book) { mutableStateOf(false) }
    var detailAttempt by remember(book) { mutableIntStateOf(0) }

    LaunchedEffect(book, provider, detailAttempt) {
        if (provider.usesWebBrowser) return@LaunchedEffect
        loadingDetails = true
        failed = false
        try {
            when {
                provider == ArchiveCatalogue.InternetArchive -> files = archiveFiles(book)
                provider == ArchiveCatalogue.Gutenberg -> files = loadGutenbergFiles(book.url)
                provider == ArchiveCatalogue.StandardEbooks -> files = loadStandardEbooksFiles(book.url)
                provider == ArchiveCatalogue.OpenLibrary -> files = loadOpenLibraryFiles(book)
                provider == ArchiveCatalogue.Arxiv -> files = listOfNotNull(book.directFile)
                provider == ArchiveCatalogue.MangaDex -> chapters = loadMangaDexChapters(book.providerId)
                provider.isNovelProvider -> {
                    val loaded = loadNovelDetailsForProvider(provider, book)
                    novelDetails = loaded
                    chapters = loaded.chapters
                }
            }
        } catch (cancel: CancellationException) {
            throw cancel
        } catch (_: Exception) {
            failed = true
        } finally {
            loadingDetails = false
        }
    }

    if (provider.isNovelProvider || provider == ArchiveCatalogue.MangaDex) {
        val resolvedDetails =
            novelDetails ?: chapters?.let { list ->
                NovelDetails(novelId = book.providerId, description = "", chapters = list)
            }
        NovelResultSheet(
            provider = provider,
            book = book,
            details = resolvedDetails,
            loading = loadingDetails,
            failed = failed,
            streamStore = streamStore,
            onRetry = { detailAttempt++ },
            onStreamChapter = { idx ->
                val list = chapters
                if (!list.isNullOrEmpty()) {
                    onStreamNovel(NovelStreamRequest(book, provider, list, idx))
                }
            },
            onDownloadNovel = { selectedChapters, skipIndexing ->
                dismiss()
                model.setPendingCatalogHint(
                    book.title,
                    DiscoverCatalogHint(
                        author = resolvedDetails?.author?.ifBlank { book.author } ?: book.author.takeIf { it.isNotBlank() },
                        category = resolvedDetails?.tags?.firstOrNull() ?: "Web Novels",
                        subjects = resolvedDetails?.tags.orEmpty(),
                    ),
                )
                model.downloadNovelChaptersAndImport(
                    title = book.title,
                    author = resolvedDetails?.author?.ifBlank { book.author } ?: book.author,
                    chapters = selectedChapters,
                    skipIndexing = skipIndexing,
                    onImportLocal = onImportLocal,
                    source = provider,
                    coverUrl = resolvedDetails?.coverUrl ?: book.cover,
                )
            },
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
            dismiss = dismiss,
        )
        return
    }

    BookResultSheet(
        provider = provider,
        book = book,
        files = files,
        description = novelDetails?.description.orEmpty(),
        failed = failed,
        streamStore = streamStore,
        onRetry = { detailAttempt++ },
        onDownloadFile = { file, skipIndexing ->
            dismiss()
            model.setPendingCatalogHint(
                book.title,
                DiscoverCatalogHint(
                    author = book.author.takeIf { it.isNotBlank() },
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
        onHintExtracted = { title, hint -> model.setPendingCatalogHint(title, hint) },
        dismiss = dismiss,
    )
}

internal fun extractCatalogHint(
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
