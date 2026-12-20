package dev.entangle.app.features.discover

import android.annotation.SuppressLint
import android.app.Activity
import android.content.Context
import android.content.ContextWrapper
import android.view.WindowManager
import android.webkit.CookieManager
import android.webkit.WebChromeClient
import android.webkit.WebResourceError
import android.webkit.WebResourceRequest
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowLeft
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import dev.entangle.app.R
import dev.entangle.app.data.CbzMangaArchive
import dev.entangle.app.data.DocumentPreview
import dev.entangle.app.data.EpubHtml
import dev.entangle.app.data.EpubRendition
import dev.entangle.app.data.loadDocumentPreview
import dev.entangle.app.domain.LibraryDocument
import dev.entangle.app.domain.ReadingSettings
import dev.entangle.app.features.reader.EpubNavigationCommand
import dev.entangle.app.features.reader.EpubPagedReader
import dev.entangle.app.features.reader.HtmlBookReader
import dev.entangle.app.features.reader.MangaReadMode
import dev.entangle.app.features.reader.MangaReader
import dev.entangle.app.features.reader.PaperPage
import java.io.File

internal data class NativeStreamBook(
    val title: String,
    val file: File,
    val mediaType: String,
)

/**
 * Full-screen distraction-free web stream reader for providers that offer an
 * online reader (such as Z-Library's `/read/...` endpoint). Shares cookies with
 * the in-app provider session and blocks off-domain popups/redirects.
 */
@SuppressLint("SetJavaScriptEnabled")
@Composable
internal fun ProviderWebStreamReader(
    title: String,
    streamUrl: String,
    allowedHost: String,
    settings: ReadingSettings,
    onClose: () -> Unit,
    onSaveDownload: (() -> Unit)? = null,
) {
    val context = LocalContext.current
    var webView by remember { mutableStateOf<WebView?>(null) }
    var progress by remember { mutableIntStateOf(0) }
    var loadError by remember { mutableStateOf<String?>(null) }

    BackHandler {
        val web = webView
        if (web != null && web.canGoBack()) {
            web.goBack()
        } else {
            onClose()
        }
    }

    DisposableEffect(settings.keepScreenOn) {
        val activity = context.findHostActivity()
        if (settings.keepScreenOn) activity?.window?.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        onDispose {
            if (settings.keepScreenOn) activity?.window?.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
            CookieManager.getInstance().flush()
            webView?.stopLoading()
            webView?.destroy()
            webView = null
        }
    }

    Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
        Column(Modifier.fillMaxSize()) {
            Row(
                Modifier.fillMaxWidth().padding(horizontal = 4.dp, vertical = 4.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                IconButton(onClick = onClose) {
                    Icon(Icons.AutoMirrored.Filled.ArrowBack, "Back to Discover")
                }
                Column(Modifier.weight(1f)) {
                    Text(title, style = MaterialTheme.typography.titleSmall, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    Text(
                        "Streaming online",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                if (onSaveDownload != null) {
                    TextButton(onClick = onSaveDownload) { Text(stringResource(R.string.action_save)) }
                }
                IconButton(onClick = {
                    loadError = null
                    webView?.reload()
                }) {
                    Icon(Icons.Default.Refresh, "Reload")
                }
            }
            if (progress in 1..99) {
                LinearProgressIndicator(progress = { progress / 100f }, modifier = Modifier.fillMaxWidth())
            } else {
                HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.5f))
            }
            Box(Modifier.weight(1f).fillMaxWidth()) {
                AndroidView(
                    modifier = Modifier.fillMaxSize(),
                    factory = { ctx ->
                        WebView(ctx).apply {
                            webView = this
                            CookieManager.getInstance().setAcceptCookie(true)
                            CookieManager.getInstance().setAcceptThirdPartyCookies(this, true)
                            this.settings.apply {
                                javaScriptEnabled = true
                                domStorageEnabled = true
                                allowFileAccess = false
                                allowContentAccess = false
                                builtInZoomControls = true
                                displayZoomControls = false
                                mixedContentMode = WebSettings.MIXED_CONTENT_NEVER_ALLOW
                                setSupportMultipleWindows(false)
                            }
                            webChromeClient =
                                object : WebChromeClient() {
                                    override fun onProgressChanged(
                                        view: WebView?,
                                        newProgress: Int,
                                    ) {
                                        progress = newProgress
                                    }
                                }
                            webViewClient =
                                object : WebViewClient() {
                                    override fun shouldOverrideUrlLoading(
                                        view: WebView?,
                                        request: WebResourceRequest?,
                                    ): Boolean {
                                        val uri = request?.url ?: return true
                                        if (!uri.scheme.equals("https", ignoreCase = true)) return true
                                        val host = uri.host?.lowercase().orEmpty()
                                        val rootHost = allowedHost.removePrefix("www.").lowercase()
                                        val sameZlib =
                                            rootHost in zLibraryMirrors && zLibraryMirrors.any { m -> host == m || host.endsWith(".$m") }
                                        val sameFamily = host == rootHost || host.endsWith(".$rootHost") || sameZlib
                                        return !sameFamily
                                    }

                                    override fun onReceivedError(
                                        view: WebView?,
                                        request: WebResourceRequest?,
                                        error: WebResourceError?,
                                    ) {
                                        if (request?.isForMainFrame == true) {
                                            loadError = error?.description?.toString() ?: "Failed to load online reader."
                                        }
                                    }
                                }
                            loadUrl(streamUrl)
                        }
                    },
                )
                loadError?.let { err ->
                    Surface(
                        color = MaterialTheme.colorScheme.surfaceContainerHigh,
                        modifier = Modifier.align(Alignment.Center).padding(24.dp),
                        shape = MaterialTheme.shapes.medium,
                    ) {
                        Column(
                            Modifier.padding(16.dp),
                            horizontalAlignment = Alignment.CenterHorizontally,
                            verticalArrangement = Arrangement.spacedBy(10.dp),
                        ) {
                            Text(err, style = MaterialTheme.typography.bodyMedium)
                            OutlinedButton(onClick = {
                                loadError = null
                                webView?.reload()
                            }) { Text(stringResource(R.string.novel_reader_retry)) }
                        }
                    }
                }
            }
        }
    }
}

/**
 * Native temporary stream reader for EPUB, HTML, PDF, and CBZ files downloaded
 * into cache without importing/indexing into the permanent library database.
 */
@Composable
internal fun NativeStreamBookReader(
    book: NativeStreamBook,
    settings: ReadingSettings,
    savedToLibrary: Boolean = false,
    onSaveToLibrary: () -> Unit,
    onClose: () -> Unit,
) {
    val context = LocalContext.current
    val isEpub = book.mediaType in setOf("application/epub+zip", "application/x-epub")
    val isHtml = book.mediaType in setOf("text/html", "application/xhtml+xml")
    val isPdf = book.mediaType == "application/pdf"
    val isComic = book.mediaType in setOf("application/vnd.comicbook+zip", "application/x-cbz")

    BackHandler(onBack = onClose)

    DisposableEffect(settings.keepScreenOn) {
        val activity = context.findHostActivity()
        if (settings.keepScreenOn) activity?.window?.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        onDispose {
            if (settings.keepScreenOn) activity?.window?.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        }
    }

    var controlsVisible by remember { mutableStateOf(true) }
    var epubRendition by remember(book.file) { mutableStateOf<EpubRendition?>(null) }
    var epubLoading by remember(book.file) { mutableStateOf(isEpub) }
    var epubPaged by remember(book.file) { mutableStateOf(true) }
    var epubPage by remember(book.file) { mutableIntStateOf(0) }
    var epubTotal by remember(book.file) { mutableIntStateOf(0) }
    var navSeq by remember(book.file) { mutableLongStateOf(0L) }
    var navCommand by remember(book.file) { mutableStateOf<EpubNavigationCommand?>(null) }
    var pdfPageIndex by remember(book.file) { mutableIntStateOf(0) }
    var pdfPreview by remember(book.file) { mutableStateOf<DocumentPreview?>(null) }
    var pdfLoading by remember(book.file) { mutableStateOf(false) }

    LaunchedEffect(book.file, isEpub) {
        if (isEpub) {
            epubLoading = true
            epubRendition =
                EpubHtml.generateRenditionIfNeeded(
                    epubFile = book.file,
                    cacheDir = context.cacheDir,
                    cacheKey = "stream-${book.file.name}-${book.file.length()}",
                )
            epubLoading = false
        }
    }

    LaunchedEffect(book.file, pdfPageIndex, isPdf) {
        if (isPdf) {
            pdfLoading = true
            pdfPreview =
                runCatching {
                    loadDocumentPreview(
                        LibraryDocument("stream", book.title, book.file.absolutePath, book.mediaType, pageIndex = pdfPageIndex),
                        pdfPageIndex,
                        targetWidth = 1500,
                    )
                }.getOrNull()
            pdfLoading = false
        }
    }

    val comicEntries by produceState<List<String>>(emptyList(), book.file, isComic) {
        value = if (isComic) CbzMangaArchive.listEntries(book.file.absolutePath) else emptyList()
    }

    Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
        Column(Modifier.fillMaxSize()) {
            if (controlsVisible) {
                Surface(color = MaterialTheme.colorScheme.surfaceContainerLow, tonalElevation = 2.dp) {
                    Column {
                        Row(
                            Modifier.fillMaxWidth().padding(horizontal = 4.dp, vertical = 2.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            IconButton(onClick = onClose) {
                                Icon(Icons.AutoMirrored.Filled.ArrowBack, "Close stream")
                            }
                            Column(Modifier.weight(1f)) {
                                Text(
                                    book.title,
                                    style = MaterialTheme.typography.titleSmall,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                                val totalCount = pdfPreview?.pageCount ?: 0
                                val sub =
                                    when {
                                        isEpub && epubPaged && epubTotal > 0 ->
                                            "Stream · ${epubPage + 1} / $epubTotal"
                                        isPdf && totalCount > 0 ->
                                            "Stream · ${pdfPageIndex + 1} / $totalCount"
                                        isComic && comicEntries.isNotEmpty() ->
                                            "Stream · ${pdfPageIndex + 1} / ${comicEntries.size}"
                                        else -> "Temporary stream"
                                    }
                                Text(
                                    sub,
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            }
                            if (isEpub && epubRendition != null) {
                                TextButton(onClick = { epubPaged = !epubPaged }) {
                                    Text(if (epubPaged) "Scroll" else "Paged")
                                }
                            }
                            TextButton(
                                onClick = onSaveToLibrary,
                                enabled = !savedToLibrary,
                            ) { Text(if (savedToLibrary) "Saved" else "Save") }
                        }
                        HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.5f))
                    }
                }
            }
            Box(Modifier.weight(1f).fillMaxWidth()) {
                when {
                    isComic ->
                        MangaReader(
                            localPath = book.file.absolutePath,
                            entries = comicEntries,
                            pageIndex = pdfPageIndex,
                            mode = MangaReadMode.WEBTOON,
                            hapticsEnabled = settings.hapticsEnabled,
                            onPageChange = { pdfPageIndex = it },
                            onToggleControls = { controlsVisible = !controlsVisible },
                            modifier = Modifier.fillMaxSize(),
                        )
                    isHtml ->
                        HtmlBookReader(
                            localPath = book.file.absolutePath,
                            scrollOffset = 0,
                            settings = settings,
                            onScrollChanged = {},
                            onToggleControls = { controlsVisible = !controlsVisible },
                            modifier = Modifier.fillMaxSize(),
                        )
                    isEpub && epubLoading ->
                        CircularProgressIndicator(Modifier.align(Alignment.Center).size(32.dp))
                    isEpub && epubRendition != null ->
                        if (epubPaged) {
                            EpubPagedReader(
                                localPath = epubRendition!!.htmlPath,
                                epubPath = book.file.absolutePath,
                                initialPage = 0,
                                settings = settings,
                                navigationCommand = navCommand,
                                onPageChanged = { epubPage = it },
                                onPageStateChanged = { p, t ->
                                    epubPage = p
                                    epubTotal = t
                                },
                                onToggleControls = { controlsVisible = !controlsVisible },
                                onPaginationFailed = { epubPaged = false },
                                modifier = Modifier.fillMaxSize(),
                            )
                        } else {
                            HtmlBookReader(
                                localPath = epubRendition!!.htmlPath,
                                epubPath = book.file.absolutePath,
                                preSanitized = true,
                                scrollOffset = 0,
                                settings = settings,
                                onScrollChanged = {},
                                onToggleControls = { controlsVisible = !controlsVisible },
                                modifier = Modifier.fillMaxSize(),
                            )
                        }
                    isPdf -> {
                        val bmp = pdfPreview?.bitmap
                        if (bmp != null) {
                            PaperPage(
                                bitmap = bmp,
                                pageIndex = pdfPageIndex,
                                bounds = emptyList(),
                                showConnections = false,
                                fold = settings.pageFold,
                                onConnection = {},
                                onToggleControls = { controlsVisible = !controlsVisible },
                                modifier = Modifier.fillMaxSize(),
                                pageCount = pdfPreview?.pageCount ?: 1,
                                neighbors = emptyMap(),
                                linkedPassages = emptySet(),
                                ready = !pdfLoading,
                                onWord = {},
                                onTurnPage = { dir ->
                                    val max = (pdfPreview?.pageCount ?: 1) - 1
                                    pdfPageIndex = (pdfPageIndex + dir).coerceIn(0, max.coerceAtLeast(0))
                                },
                            )
                        } else {
                            CircularProgressIndicator(Modifier.align(Alignment.Center).size(32.dp))
                        }
                    }
                    else ->
                        Text(
                            "Could not render streamed file. Try saving to your library.",
                            modifier = Modifier.align(Alignment.Center).padding(24.dp),
                        )
                }
            }
            if (controlsVisible && ((isEpub && epubPaged && epubTotal > 1) || (isPdf && (pdfPreview?.pageCount ?: 1) > 1))) {
                val total = if (isEpub) epubTotal else (pdfPreview?.pageCount ?: 1)
                val cur = if (isEpub) epubPage else pdfPageIndex
                Surface(color = MaterialTheme.colorScheme.surfaceContainerLow, tonalElevation = 2.dp) {
                    Row(
                        Modifier.fillMaxWidth().padding(horizontal = 8.dp),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        IconButton(
                            enabled = cur > 0,
                            onClick = {
                                if (isEpub) {
                                    navCommand = EpubNavigationCommand(++navSeq, page = cur - 1)
                                } else {
                                    pdfPageIndex = (cur - 1).coerceAtLeast(0)
                                }
                            },
                        ) { Icon(Icons.AutoMirrored.Filled.KeyboardArrowLeft, "Previous") }
                        Text(
                            stringResource(R.string.novel_reader_chapter_position, cur + 1, total),
                            style = MaterialTheme.typography.labelMedium,
                        )
                        IconButton(
                            enabled = cur + 1 < total,
                            onClick = {
                                if (isEpub) {
                                    navCommand = EpubNavigationCommand(++navSeq, page = cur + 1)
                                } else {
                                    pdfPageIndex = (cur + 1).coerceAtMost(total - 1)
                                }
                            },
                        ) { Icon(Icons.AutoMirrored.Filled.KeyboardArrowRight, "Next") }
                    }
                }
            }
        }
    }
}

private tailrec fun Context.findHostActivity(): Activity? =
    when (this) {
        is Activity -> this
        is ContextWrapper -> baseContext.findHostActivity()
        else -> null
    }
