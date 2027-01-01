package dev.entangle.app.features.discover

import android.net.Uri
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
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
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.List
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.ArrowDropDown
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Search
import androidx.compose.material3.Badge
import androidx.compose.material3.BadgedBox
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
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
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.core.net.toUri
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import coil.compose.AsyncImage
import dev.entangle.app.R
import dev.entangle.app.data.DiscoverCatalogHint
import dev.entangle.app.data.NovelStreamStore
import dev.entangle.app.domain.ReadingSettings
import dev.entangle.app.features.discover.plugins.InstalledPlugin
import dev.entangle.app.features.discover.plugins.PluginChallengeException
import dev.entangle.app.features.discover.plugins.PluginFilterDefinition
import dev.entangle.app.features.discover.plugins.PluginFilterSelection
import dev.entangle.app.features.discover.plugins.PluginFilterType
import dev.entangle.app.features.discover.plugins.PluginKind
import dev.entangle.app.features.discover.plugins.PluginSourcesSheet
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
    onOpenStreamBook: (NativeStreamBook) -> Unit = {},
    isActive: Boolean = true,
    readingSettings: ReadingSettings = ReadingSettings(),
    onStreamingChanged: (Boolean) -> Unit = {},
) {
    val pluginSnapshot by model.pluginSnapshot.collectAsStateWithLifecycle()
    val enabledPlugins =
        remember(pluginSnapshot.installed) {
            pluginSnapshot.installed.filter { it.enabled }
        }
    val updatesCount = remember(pluginSnapshot.installed) { pluginSnapshot.installed.count { it.hasUpdate } }

    var provider by rememberSaveable { mutableStateOf(ArchiveCatalogue.InternetArchive) }
    var activePluginId by rememberSaveable { mutableStateOf<String?>(null) }
    val activePlugin =
        remember(activePluginId, enabledPlugins) {
            activePluginId?.let { id -> enabledPlugins.firstOrNull { it.id == id } }
        }
    LaunchedEffect(activePluginId, enabledPlugins) {
        if (activePluginId != null && enabledPlugins.none { it.id == activePluginId }) {
            activePluginId = null
        }
    }

    var language by rememberSaveable { mutableStateOf(CatalogueLanguage.Any) }
    var subject by rememberSaveable { mutableStateOf("") }
    var pageNumber by rememberSaveable { mutableIntStateOf(1) }
    var draft by rememberSaveable { mutableStateOf("") }
    var query by rememberSaveable { mutableStateOf("") }
    var zLibraryHost by rememberSaveable { mutableStateOf(model.preferredZLibraryHost()) }
    var exhaustedMirrors by remember(provider, query, language, subject, pageNumber) { mutableStateOf(emptySet<String>()) }
    var attempt by remember { mutableIntStateOf(0) }

    var pluginFilters by remember(activePlugin?.id) { mutableStateOf<List<PluginFilterDefinition>>(emptyList()) }
    var pluginFilterSelections by remember(activePlugin?.id) { mutableStateOf<Map<String, PluginFilterSelection>>(emptyMap()) }
    LaunchedEffect(activePlugin?.id) {
        val plugin = activePlugin
        if (plugin != null) {
            pluginFilters = runCatching { model.pluginRepository.loadFilters(plugin.id) }.getOrDefault(emptyList())
        } else {
            pluginFilters = emptyList()
        }
    }

    val request =
        CatalogueRequest(
            provider = provider,
            query = query,
            language = language,
            subject = subject,
            page = pageNumber,
            hostOverride = zLibraryHost.takeIf { activePlugin == null && provider == ArchiveCatalogue.ZLibrary && it != provider.host },
        )
    val cacheKey =
        remember(activePlugin?.id, activePlugin?.version, request, pluginFilterSelections) {
            if (activePlugin != null) {
                "plugin:${activePlugin.id}:${activePlugin.version}|$query|$pageNumber|${pluginFilterSelections.hashCode()}"
            } else {
                "builtin:${request.provider.name}|${request.query}|${request.language.name}|${request.subject}|${request.page}|${request.effectiveHost()}"
            }
        }
    var result by remember(cacheKey, attempt) { mutableStateOf(model.cachedPage?.takeIf { it.first == cacheKey }?.second) }
    var failed by remember(cacheKey, attempt) { mutableStateOf(false) }
    var failureMessage by remember(cacheKey, attempt) { mutableStateOf<String?>(null) }
    var challengeUrl by remember(cacheKey, attempt) { mutableStateOf<String?>(null) }

    var selected by remember(cacheKey) { mutableStateOf<CatalogueBook?>(null) }
    var novelStreamRequest by remember { mutableStateOf<NovelStreamRequest?>(null) }
    var streamingNovelPlugin by remember { mutableStateOf<InstalledPlugin?>(null) }
    var mangaStreamRequest by remember { mutableStateOf<MangaStreamRequest?>(null) }
    var webStreamTarget by remember { mutableStateOf<Pair<String, String>?>(null) }
    var signInSheetUrl by remember { mutableStateOf<String?>(null) }
    var showSourcesSheet by rememberSaveable { mutableStateOf(false) }

    fun tryNextZLibraryMirror(): Boolean {
        if (activePlugin != null || provider != ArchiveCatalogue.ZLibrary) return false
        val current = request.effectiveHost()
        val next = nextZLibraryMirror(current, exhaustedMirrors) ?: return false
        exhaustedMirrors = exhaustedMirrors + current.lowercase()
        zLibraryHost = next
        failed = false
        failureMessage = null
        model.cachedPage = null
        result = null
        attempt++
        return true
    }

    LaunchedEffect(novelStreamRequest, mangaStreamRequest, webStreamTarget, isActive) {
        val isStreaming =
            (novelStreamRequest != null || mangaStreamRequest != null || webStreamTarget != null) &&
                isActive
        onStreamingChanged(isStreaming)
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
        if (activePlugin == null && provider == ArchiveCatalogue.ZLibrary && acceptedPage.books.isNotEmpty()) {
            val workingHost =
                acceptedPage.books
                    .firstOrNull()
                    ?.url
                    ?.toUri()
                    ?.host ?: zLibraryHost
            model.rememberZLibraryHost(workingHost)
        }
        model.cachedPage = cacheKey to acceptedPage
        result = acceptedPage
    }

    LaunchedEffect(isActive, cacheKey, attempt) {
        val plugin = activePlugin
        val needsFetch = isActive && result == null && (plugin != null || !provider.usesWebBrowser)
        if (needsFetch) {
            failed = false
            failureMessage = null
            challengeUrl = null
            try {
                val page =
                    if (plugin != null) {
                        model.pluginRepository.fetchCatalogue(plugin, query, pageNumber, pluginFilterSelections)
                    } else {
                        fetchCataloguePage(request)
                    }
                accept(page)
            } catch (cancel: CancellationException) {
                throw cancel
            } catch (challenge: PluginChallengeException) {
                failed = true
                challengeUrl = challenge.siteUrl.takeIf { it.isNotBlank() }
                failureMessage = challenge.message
            } catch (error: Exception) {
                failed = true
                failureMessage = error.message
            }
        }
    }

    if (showSourcesSheet) {
        PluginSourcesSheet(
            snapshot = pluginSnapshot,
            discoverState = discoverState,
            onAddRepository = { model.addPluginRepository(it) },
            onRemoveRepository = { model.removePluginRepository(it) },
            onRefreshRepositories = { model.refreshPluginRepositories() },
            onInstallListing = { model.installPlugin(it) },
            onUpdatePlugin = { model.updatePlugin(it) },
            onUpdateAllPlugins = { model.updateAllPlugins() },
            onImportLocalUri = { model.importLocalPlugin(it) },
            onToggleEnabled = { id, en -> model.setPluginEnabled(id, en) },
            onUninstallPlugin = { id ->
                if (activePluginId == id) activePluginId = null
                model.uninstallPlugin(id)
            },
            onOpenPlugin = { plugin ->
                if (!plugin.enabled) model.setPluginEnabled(plugin.id, true)
                activePluginId = plugin.id
                pageNumber = 1
                draft = ""
                query = ""
            },
            onDismiss = { showSourcesSheet = false },
        )
    }

    signInSheetUrl?.let { targetUrl ->
        val fallbackHost =
            activePlugin
                ?.site
                ?.toUri()
                ?.host
                ?.takeIf { it.isNotBlank() }
                ?: request.effectiveHost()
        val label = activePlugin?.name ?: provider.label
        ProviderSignInSheet(
            providerLabel = label,
            initialUrl = targetUrl,
            fallbackHost = fallbackHost,
            onInspectBookUrl = { uri ->
                signInSheetUrl = null
                selected =
                    CatalogueBook(
                        title = label,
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
            activePlugin = activePlugin,
            model = model,
            onImportLocal = onImportLocal,
            onVerifyBrowser = { url -> signInSheetUrl = url },
            onStreamNovel = { plugin, novelReq ->
                selected = null
                streamingNovelPlugin = plugin
                novelStreamRequest = novelReq
            },
            onStreamManga = { mangaReq ->
                selected = null
                mangaStreamRequest = mangaReq
            },
            onStreamWebUrl = { title, url ->
                selected = null
                webStreamTarget = title to url
            },
            onStreamNativeBook = { streamBook ->
                selected = null
                onOpenStreamBook(streamBook)
            },
            dismiss = { selected = null },
        )
    }

    novelStreamRequest?.let { novelReq ->
        val plugin = streamingNovelPlugin
        if (plugin != null) {
            NovelStreamReader(
                request = novelReq,
                fetchChapterBody = { ch -> model.pluginRepository.fetchNovelChapterBody(plugin.id, ch) },
                settings = readingSettings,
                onClose = {
                    novelStreamRequest = null
                    streamingNovelPlugin = null
                },
                onSaveChapter = { chapter ->
                    model.downloadNovelChaptersAndImport(
                        title = novelReq.book.title,
                        author = novelReq.book.author,
                        plugin = plugin,
                        chapters = listOf(chapter),
                        skipIndexing = true,
                        coverUrl = novelReq.book.cover,
                        onImportLocal = onImportLocal,
                    )
                },
            )
            return
        }
    }

    mangaStreamRequest?.let { mangaReq ->
        MangaStreamReader(
            request = mangaReq,
            fetchPages = { ch -> model.pluginRepository.fetchMangaPages(mangaReq.plugin.id, ch) },
            settings = readingSettings,
            onClose = { mangaStreamRequest = null },
            onSaveChapter = { chapter ->
                model.downloadMangaChaptersAndImport(
                    title = mangaReq.book.title,
                    plugin = mangaReq.plugin,
                    chapters = listOf(chapter),
                    onImportLocal = onImportLocal,
                )
            },
        )
        return
    }

    webStreamTarget?.let { (streamTitle, streamUrl) ->
        ProviderWebStreamReader(
            title = streamTitle,
            streamUrl = streamUrl,
            allowedHost = activePlugin?.site?.toUri()?.host ?: provider.host,
            settings = readingSettings,
            onClose = { webStreamTarget = null },
        )
        return
    }

    val activeSourceLabel = activePlugin?.name ?: provider.label
    val activeSiteUri =
        remember(activePlugin, request, draft) {
            if (activePlugin != null && activePlugin.site.isNotBlank()) {
                activePlugin.site.toUri()
            } else {
                request.copy(query = draft.trim()).siteUri()
            }
        }

    Column(Modifier.fillMaxSize().testTag("discoverScreen")) {
        OutlinedTextField(
            draft,
            { draft = it },
            modifier = Modifier.fillMaxWidth().padding(horizontal = 10.dp, vertical = 6.dp).testTag("discoverQuery"),
            singleLine = true,
            shape = RoundedCornerShape(32.dp),
            placeholder = {
                Text(stringResource(R.string.catalogue_search, activeSourceLabel), maxLines = 1, overflow = TextOverflow.Ellipsis)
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
                    IconButton(onClick = { onOpen(activeSiteUri) }) {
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
        Row(
            Modifier.fillMaxWidth().padding(horizontal = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            if (activePlugin == null) {
                CatalogueFilter(
                    language.label,
                    CatalogueLanguage.entries.map { it.label },
                    Modifier.weight(0.95f),
                    "catalogueLanguage",
                ) { label ->
                    language = CatalogueLanguage.entries.first { it.label == label }
                    pageNumber = 1
                }
            }
            SourceSelectorButton(
                activeLabel = activeSourceLabel,
                enabledPlugins = enabledPlugins,
                updatesCount = updatesCount,
                modifier = Modifier.weight(if (activePlugin == null) 1.3f else 1.5f),
                onSelectBuiltIn = { chosen ->
                    activePluginId = null
                    provider = chosen
                    subject = ""
                    pageNumber = 1
                },
                onSelectPlugin = { plugin ->
                    activePluginId = plugin.id
                    subject = ""
                    pageNumber = 1
                },
                onManageSources = { showSourcesSheet = true },
            )
            if (activePlugin == null && (provider == ArchiveCatalogue.InternetArchive || provider == ArchiveCatalogue.ZLibrary)) {
                val subjects = zSubjects.keys.toList()
                CatalogueFilter(
                    subject.ifEmpty { "All topics" },
                    listOf("All topics") + subjects,
                    Modifier.weight(0.95f),
                    "catalogueSubject",
                ) {
                    subject = it.takeUnless { label -> label == "All topics" }.orEmpty()
                    pageNumber = 1
                }
            } else {
                TextButton(
                    onClick = { showSourcesSheet = true },
                    modifier = Modifier.testTag("manageSourcesButton"),
                    contentPadding = PaddingValues(horizontal = 8.dp),
                ) {
                    if (updatesCount > 0) {
                        BadgedBox(badge = { Badge { Text(updatesCount.toString()) } }) {
                            Icon(Icons.Default.Add, null, Modifier.size(16.dp))
                        }
                    } else {
                        Icon(Icons.Default.Add, null, Modifier.size(16.dp))
                    }
                    Spacer(Modifier.width(4.dp))
                    Text(stringResource(R.string.sources_manage), maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
            }
        }
        if (activePlugin != null && pluginFilters.isNotEmpty()) {
            PluginFilterStrip(
                filters = pluginFilters,
                selections = pluginFilterSelections,
                onChange = { next ->
                    pluginFilterSelections = next
                    pageNumber = 1
                },
            )
        }

        val page = result
        when {
            failed ->
                Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Text(failureMessage ?: stringResource(R.string.catalogue_load_failed, activeSourceLabel))
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        TextButton(onClick = {
                            exhaustedMirrors = emptySet()
                            attempt++
                        }) { Text(stringResource(R.string.novel_reader_retry)) }
                        if (activePlugin == null && provider.usesWebBrowser) {
                            TextButton(onClick = { signInSheetUrl = request.siteUri().toString() }) {
                                Text(stringResource(R.string.catalogue_open_browser))
                            }
                        } else if (challengeUrl != null || (activePlugin != null && activePlugin.site.isNotBlank())) {
                            TextButton(onClick = { signInSheetUrl = challengeUrl ?: activePlugin!!.site }) {
                                Text(stringResource(R.string.sources_verify_browser))
                            }
                        }
                    }
                }
            page != null ->
                Column(Modifier.weight(1f).fillMaxWidth()) {
                    if (activePlugin == null && provider.usesWebBrowser) {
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
                    key(cacheKey) {
                        CatalogueGrid(page, pageNumber, onSelect = { selected = it }, onChangePage = { pageNumber = it })
                    }
                }
            activePlugin != null || !provider.usesWebBrowser ->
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
private fun SourceSelectorButton(
    activeLabel: String,
    enabledPlugins: List<InstalledPlugin>,
    updatesCount: Int,
    modifier: Modifier,
    onSelectBuiltIn: (ArchiveCatalogue) -> Unit,
    onSelectPlugin: (InstalledPlugin) -> Unit,
    onManageSources: () -> Unit,
) {
    var expanded by remember { mutableStateOf(false) }
    val novelPlugins = remember(enabledPlugins) { enabledPlugins.filter { it.kind == PluginKind.NOVEL } }
    val mangaPlugins = remember(enabledPlugins) { enabledPlugins.filter { it.kind == PluginKind.MANGA } }

    Box(modifier) {
        TextButton(
            onClick = { expanded = true },
            modifier = Modifier.fillMaxWidth().testTag("catalogueProvider"),
            contentPadding = PaddingValues(horizontal = 4.dp),
        ) {
            Text(activeLabel, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f, fill = false))
            Icon(Icons.Default.ArrowDropDown, null, Modifier.size(16.dp))
        }
        DropdownMenu(expanded, onDismissRequest = { expanded = false }) {
            Text(
                stringResource(R.string.sources_group_libraries),
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.primary,
                modifier = Modifier.padding(horizontal = 12.dp, vertical = 4.dp),
            )
            ArchiveCatalogue.entries.forEach { cat ->
                DropdownMenuItem(
                    text = { Text(cat.label) },
                    onClick = {
                        expanded = false
                        onSelectBuiltIn(cat)
                    },
                )
            }
            if (novelPlugins.isNotEmpty()) {
                HorizontalDivider(Modifier.padding(vertical = 4.dp))
                Text(
                    stringResource(R.string.sources_group_novels),
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.primary,
                    modifier = Modifier.padding(horizontal = 12.dp, vertical = 4.dp),
                )
                novelPlugins.forEach { plugin ->
                    DropdownMenuItem(
                        text = {
                            Text(
                                listOf(plugin.name, plugin.lang.takeIf { it.isNotBlank() }).filterNotNull().joinToString(" · "),
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        },
                        onClick = {
                            expanded = false
                            onSelectPlugin(plugin)
                        },
                    )
                }
            }
            if (mangaPlugins.isNotEmpty()) {
                HorizontalDivider(Modifier.padding(vertical = 4.dp))
                Text(
                    stringResource(R.string.sources_group_manga),
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.primary,
                    modifier = Modifier.padding(horizontal = 12.dp, vertical = 4.dp),
                )
                mangaPlugins.forEach { plugin ->
                    DropdownMenuItem(
                        text = {
                            Text(
                                listOf(plugin.name, plugin.lang.takeIf { it.isNotBlank() }).filterNotNull().joinToString(" · "),
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        },
                        onClick = {
                            expanded = false
                            onSelectPlugin(plugin)
                        },
                    )
                }
            }
            HorizontalDivider(Modifier.padding(vertical = 4.dp))
            DropdownMenuItem(
                text = {
                    val label =
                        if (updatesCount > 0) {
                            "${stringResource(R.string.sources_title)} ($updatesCount)"
                        } else {
                            stringResource(R.string.sources_title)
                        }
                    Text(label, fontWeight = FontWeight.SemiBold)
                },
                leadingIcon = { Icon(Icons.Default.Add, null, Modifier.size(18.dp)) },
                onClick = {
                    expanded = false
                    onManageSources()
                },
            )
        }
    }
}

@Composable
private fun PluginFilterStrip(
    filters: List<PluginFilterDefinition>,
    selections: Map<String, PluginFilterSelection>,
    onChange: (Map<String, PluginFilterSelection>) -> Unit,
) {
    Row(
        modifier =
            Modifier
                .fillMaxWidth()
                .horizontalScroll(rememberScrollState())
                .padding(horizontal = 10.dp, vertical = 2.dp),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        filters.forEach { def ->
            when (def.type) {
                PluginFilterType.SWITCH -> {
                    val current =
                        (selections[def.key] as? PluginFilterSelection.Switch)?.value
                            ?: (def.defaultValue as? Boolean ?: false)
                    FilterChip(
                        selected = current,
                        onClick = { onChange(selections + (def.key to PluginFilterSelection.Switch(!current))) },
                        label = { Text(def.label) },
                    )
                }
                PluginFilterType.PICKER -> {
                    var menuOpen by remember { mutableStateOf(false) }
                    val selectedVal =
                        (selections[def.key] as? PluginFilterSelection.Picker)?.value
                            ?: def.defaultValue?.toString().orEmpty()
                    val selectedOptLabel =
                        def.options.firstOrNull { it.value == selectedVal }?.label ?: def.label
                    Box {
                        FilterChip(
                            selected = selectedVal.isNotEmpty(),
                            onClick = { menuOpen = true },
                            label = { Text(selectedOptLabel) },
                            trailingIcon = { Icon(Icons.Default.ArrowDropDown, null, Modifier.size(16.dp)) },
                        )
                        DropdownMenu(expanded = menuOpen, onDismissRequest = { menuOpen = false }) {
                            def.options.forEach { opt ->
                                DropdownMenuItem(
                                    text = { Text(opt.label) },
                                    onClick = {
                                        menuOpen = false
                                        onChange(selections + (def.key to PluginFilterSelection.Picker(opt.value)))
                                    },
                                )
                            }
                        }
                    }
                }
                else -> Unit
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
    activePlugin: InstalledPlugin?,
    model: DiscoverViewModel,
    onImportLocal: (title: String, file: File, mediaType: String, skipIndexing: Boolean) -> Unit,
    dismiss: () -> Unit,
    onVerifyBrowser: (String) -> Unit = {},
    onStreamNovel: (InstalledPlugin, NovelStreamRequest) -> Unit = { _, _ -> },
    onStreamManga: (MangaStreamRequest) -> Unit = {},
    onStreamWebUrl: (title: String, url: String) -> Unit = { _, _ -> },
    onStreamNativeBook: (NativeStreamBook) -> Unit = {},
) {
    val appContext = LocalContext.current.applicationContext
    val streamStore = remember(appContext) { NovelStreamStore(appContext) }
    var files by remember(book) { mutableStateOf<List<CatalogueFile>?>(null) }
    var novelDetails by remember(book) { mutableStateOf<NovelDetails?>(null) }
    var chapters by remember(book) { mutableStateOf<List<RemoteChapter>?>(null) }
    var loadingDetails by remember(book) { mutableStateOf(activePlugin != null || !provider.usesWebBrowser) }
    var failed by remember(book) { mutableStateOf(false) }
    var errorMessage by remember(book) { mutableStateOf<String?>(null) }
    var challengeUrl by remember(book) { mutableStateOf<String?>(null) }
    var detailAttempt by remember(book) { mutableIntStateOf(0) }

    LaunchedEffect(book, provider, activePlugin?.id, detailAttempt) {
        if (activePlugin == null && provider.usesWebBrowser) return@LaunchedEffect
        loadingDetails = true
        failed = false
        errorMessage = null
        challengeUrl = null
        try {
            if (activePlugin != null) {
                val loaded = model.pluginRepository.loadDetails(activePlugin, book)
                novelDetails = loaded
                chapters = loaded.chapters
            } else {
                when (provider) {
                    ArchiveCatalogue.InternetArchive -> files = archiveFiles(book)
                    ArchiveCatalogue.Gutenberg -> files = loadGutenbergFiles(book.url)
                    ArchiveCatalogue.OpenLibrary -> files = loadOpenLibraryFiles(book)
                    ArchiveCatalogue.Arxiv -> files = listOfNotNull(book.directFile)
                    ArchiveCatalogue.ZLibrary -> Unit
                }
            }
        } catch (cancel: CancellationException) {
            throw cancel
        } catch (challenge: PluginChallengeException) {
            failed = true
            challengeUrl = challenge.siteUrl.takeIf { it.isNotBlank() }
            errorMessage = challenge.message
        } catch (error: Exception) {
            failed = true
            errorMessage = error.message
        } finally {
            loadingDetails = false
        }
    }

    if (activePlugin != null) {
        val isManga = activePlugin.kind == PluginKind.MANGA
        val resolvedDetails =
            novelDetails ?: chapters?.let { list ->
                NovelDetails(novelId = book.providerId, description = "", chapters = list)
            }
        NovelResultSheet(
            sourceId = activePlugin.id,
            sourceLabel = activePlugin.name,
            isManga = isManga,
            book = book,
            details = resolvedDetails,
            loading = loadingDetails,
            failed = failed,
            errorMessage = errorMessage,
            streamStore = streamStore,
            onRetry = { detailAttempt++ },
            onVerifyBrowser =
                if (challengeUrl != null || activePlugin.site.isNotBlank()) {
                    {
                        dismiss()
                        onVerifyBrowser(challengeUrl ?: activePlugin.site)
                    }
                } else {
                    null
                },
            onStreamChapter = { idx ->
                val list = chapters
                if (!list.isNullOrEmpty()) {
                    if (isManga) {
                        onStreamManga(MangaStreamRequest(book, activePlugin, list, idx))
                    } else {
                        onStreamNovel(activePlugin, NovelStreamRequest(book, activePlugin.id, activePlugin.name, list, idx))
                    }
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
                    plugin = activePlugin,
                    chapters = selectedChapters,
                    skipIndexing = skipIndexing,
                    coverUrl = resolvedDetails?.coverUrl ?: book.cover,
                    onImportLocal = onImportLocal,
                )
            },
            onDownloadManga = { selectedChapters ->
                dismiss()
                model.setPendingCatalogHint(
                    book.title,
                    DiscoverCatalogHint(
                        author = resolvedDetails?.author?.ifBlank { book.author } ?: book.author.takeIf { it.isNotBlank() },
                        category = "Manga",
                    ),
                )
                model.downloadMangaChaptersAndImport(
                    title = book.title,
                    plugin = activePlugin,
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
            model.setPendingCatalogHint(
                book.title,
                DiscoverCatalogHint(
                    author = book.author.takeIf { it.isNotBlank() },
                ),
            )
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
