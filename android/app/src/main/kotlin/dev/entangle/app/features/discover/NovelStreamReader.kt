package dev.entangle.app.features.discover

import android.app.Activity
import android.content.Context
import android.content.ContextWrapper
import android.content.Intent
import android.graphics.Bitmap
import android.view.WindowManager
import android.webkit.WebChromeClient
import android.webkit.WebResourceError
import android.webkit.WebResourceRequest
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.List
import androidx.compose.material.icons.filled.Search
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import dev.entangle.app.R
import dev.entangle.app.data.NovelStreamStore
import dev.entangle.app.domain.ReadingSettings
import dev.entangle.app.features.reader.HtmlBookReader
import dev.entangle.app.ui.ReaderTheme
import dev.entangle.app.ui.readerTheme
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import kotlin.math.roundToInt

internal data class NovelStreamRequest(
    val book: CatalogueBook,
    val sourceId: String,
    val sourceName: String,
    val chapters: List<RemoteChapter>,
    val initialIndex: Int,
)

internal fun novelStreamKey(
    sourceId: String,
    book: CatalogueBook,
): String = "$sourceId|${book.providerId.ifBlank { book.url }}"

/**
 * Stream-read-as-you-go novel reader: fetches one chapter at a time (no library
 * import), reuses the HTML reader typography, saves chapter + scroll position,
 * and offers a one-tap save of the current chapter into the library.
 */
@Composable
internal fun NovelStreamReader(
    request: NovelStreamRequest,
    fetchChapterBody: suspend (RemoteChapter) -> String,
    settings: ReadingSettings,
    onClose: () -> Unit,
    onSaveChapter: (RemoteChapter) -> Unit,
) {
    val context = LocalContext.current
    val store = remember { NovelStreamStore(context.applicationContext) }
    val key = remember(request.book, request.sourceId) { novelStreamKey(request.sourceId, request.book) }
    val chapters = request.chapters
    var index by remember(key) {
        mutableIntStateOf(request.initialIndex.coerceIn(0, (chapters.size - 1).coerceAtLeast(0)))
    }
    var chapterFile by remember(key) { mutableStateOf<String?>(null) }
    var originalMode by remember(key) { mutableStateOf(false) }
    var showChapters by remember(key) { mutableStateOf(false) }
    var showTypography by remember(key) { mutableStateOf(false) }
    var readerSettings by remember(settings) { mutableStateOf(settings) }
    var bookmarked by remember(key) { mutableStateOf(store.isBookmarked(key)) }
    var readIds by remember(key) { mutableStateOf(store.readChapterIds(key)) }
    var chapterQuery by remember(key) { mutableStateOf("") }
    var sortDescending by remember(key) { mutableStateOf(false) }
    var failed by remember(key) { mutableStateOf(false) }
    var errorMessage by remember(key, index) { mutableStateOf<String?>(null) }
    var attempt by remember(key, index) { mutableIntStateOf(0) }
    val lastY = remember(key) { mutableIntStateOf(0) }
    val lastSaveAt = remember(key) { mutableLongStateOf(0L) }
    val restoreScroll =
        remember(key, index) {
            store.load(key)?.takeIf { it.chapterIndex == index }?.scrollY ?: 0
        }
    val chapter = chapters.getOrNull(index)

    fun saveNow() {
        val ch = chapters.getOrNull(index) ?: return
        store.save(key, index, ch.id, lastY.intValue)
        if (ch.id.isNotBlank() && ch.id !in readIds) {
            readIds = readIds + ch.id
        }
    }

    BackHandler {
        if (showTypography) {
            showTypography = false
        } else {
            saveNow()
            onClose()
        }
    }
    DisposableEffect(key) {
        onDispose { saveNow() }
    }
    DisposableEffect(readerSettings.keepScreenOn) {
        val activity = context.findActivity()
        if (readerSettings.keepScreenOn) activity?.window?.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        onDispose {
            if (readerSettings.keepScreenOn) {
                activity?.window?.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
            }
        }
    }

    LaunchedEffect(key, index, attempt, originalMode) {
        failed = false
        errorMessage = null
        chapterFile = null
        if (originalMode) return@LaunchedEffect
        val ch = chapters.getOrNull(index) ?: return@LaunchedEffect
        try {
            val file = ensureCachedChapterHtml(context.cacheDir, key, fetchChapterBody, ch, forceRefresh = attempt > 0)
            chapterFile = file.absolutePath
            store.save(key, index, ch.id, restoreScroll)
            if (ch.id.isNotBlank()) readIds = readIds + ch.id
            // Warm the next chapter quietly so "Next chapter" flips instantaneously
            val nextChapter = chapters.getOrNull(index + 1)
            if (nextChapter != null) {
                launch(Dispatchers.IO) {
                    runCatching { ensureCachedChapterHtml(context.cacheDir, key, fetchChapterBody, nextChapter, forceRefresh = false) }
                }
            }
        } catch (cancel: CancellationException) {
            throw cancel
        } catch (e: Exception) {
            failed = true
            errorMessage = e.message?.take(120)
        }
    }

    Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
        Column(Modifier.fillMaxSize()) {
            Row(
                Modifier.fillMaxWidth().padding(horizontal = 4.dp, vertical = 6.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                IconButton(onClick = {
                    saveNow()
                    onClose()
                }) {
                    Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = stringResource(R.string.cd_back_to_catalogue))
                }
                Column(Modifier.weight(1f)) {
                    Text(
                        request.book.title,
                        style = MaterialTheme.typography.titleMedium,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    Text(
                        chapter?.title ?: "",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
                TextButton(onClick = { showChapters = true }) {
                    Text(stringResource(R.string.novel_reader_chapter_position, index + 1, chapters.size))
                }
                TextButton(onClick = { showTypography = !showTypography }) {
                    Text("Aa", fontWeight = FontWeight.SemiBold)
                }
                TextButton(onClick = {
                    bookmarked = !bookmarked
                    store.setBookmarked(key, bookmarked)
                }) {
                    Text(if (bookmarked) "Saved" else "Save")
                }
                TextButton(onClick = {
                    saveNow()
                    originalMode = !originalMode
                }) {
                    Text(if (originalMode) "Reader" else "Web")
                }
            }
            if (showTypography) {
                Surface(
                    color = MaterialTheme.colorScheme.surfaceContainerHigh,
                    tonalElevation = 2.dp,
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Column(
                        Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 10.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        Row(
                            Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            val themes =
                                ReaderTheme.entries.filter {
                                    it != ReaderTheme.WHITE && it != ReaderTheme.SYSTEM
                                }
                            themes.forEach { theme ->
                                FilterChip(
                                    selected = readerSettings.readerTheme == theme,
                                    onClick = { readerSettings = readerSettings.copy(theme = theme.id) },
                                    label = { Text(stringResource(theme.labelRes)) },
                                )
                            }
                        }
                        Row(
                            Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            Text(stringResource(R.string.novel_reader_size), style = MaterialTheme.typography.labelMedium)
                            OutlinedButton(onClick = {
                                readerSettings = readerSettings.copy(fontSize = (readerSettings.fontSize - 1f).coerceAtLeast(13f))
                            }) { Text("A-") }
                            Text("${readerSettings.fontSize.roundToInt()}sp", style = MaterialTheme.typography.labelLarge)
                            OutlinedButton(onClick = {
                                readerSettings = readerSettings.copy(fontSize = (readerSettings.fontSize + 1f).coerceAtMost(30f))
                            }) { Text("A+") }
                            Spacer(Modifier.weight(1f))
                            FilterChip(
                                selected = readerSettings.serif,
                                onClick = { readerSettings = readerSettings.copy(serif = !readerSettings.serif) },
                                label = { Text(if (readerSettings.serif) "Serif" else "Sans") },
                            )
                        }
                    }
                }
            }
            HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.5f))
            Box(Modifier.weight(1f).fillMaxWidth()) {
                when {
                    originalMode && chapter != null ->
                        OriginalWebPage(
                            url = chapter.url,
                            restoreScroll = restoreScroll,
                            onScrollChanged = { y ->
                                lastY.intValue = y
                                val now = System.currentTimeMillis()
                                if (now - lastSaveAt.longValue > 600) {
                                    lastSaveAt.longValue = now
                                    saveNow()
                                }
                            },
                            modifier = Modifier.fillMaxSize(),
                        )
                    failed ->
                        Column(
                            Modifier.align(Alignment.Center).padding(24.dp),
                            horizontalAlignment = Alignment.CenterHorizontally,
                            verticalArrangement = Arrangement.spacedBy(12.dp),
                        ) {
                            Text(
                                buildString {
                                    append("Couldn’t extract this chapter cleanly.")
                                    errorMessage?.let { append(" ($it)") }
                                    append(" You can retry, switch to Web view, or save it to your library.")
                                },
                                style = MaterialTheme.typography.bodyMedium,
                            )
                            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                OutlinedButton(onClick = { attempt++ }) { Text(stringResource(R.string.novel_reader_retry)) }
                                OutlinedButton(onClick = { originalMode = true }) { Text(stringResource(R.string.novel_reader_web_page)) }
                                if (chapter != null) {
                                    OutlinedButton(onClick = { onSaveChapter(chapter) }) { Text(stringResource(R.string.action_save)) }
                                }
                            }
                        }
                    chapterFile == null ->
                        CircularProgressIndicator(Modifier.align(Alignment.Center).size(36.dp))
                    else ->
                        HtmlBookReader(
                            localPath = chapterFile!!,
                            scrollOffset = restoreScroll,
                            settings = readerSettings,
                            preSanitized = true,
                            onScrollChanged = { y ->
                                lastY.intValue = y
                                val now = System.currentTimeMillis()
                                if (now - lastSaveAt.longValue > 600) {
                                    lastSaveAt.longValue = now
                                    saveNow()
                                }
                            },
                            modifier = Modifier.fillMaxSize().background(MaterialTheme.colorScheme.background),
                        )
                }
            }
            HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.5f))
            Row(
                Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 10.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                OutlinedButton(
                    enabled = index > 0 && (originalMode || chapterFile != null),
                    onClick = {
                        saveNow()
                        index--
                    },
                ) { Text(stringResource(R.string.novel_reader_prev)) }
                IconButton(onClick = { showChapters = true }) {
                    Icon(Icons.AutoMirrored.Filled.List, "Chapters")
                }
                if (chapter != null) {
                    OutlinedButton(onClick = { onSaveChapter(chapter) }) { Text(stringResource(R.string.action_save)) }
                }
                Button(
                    enabled = index < chapters.lastIndex && (originalMode || chapterFile != null),
                    onClick = {
                        saveNow()
                        index++
                    },
                    modifier = Modifier.weight(1f),
                ) { Text(stringResource(R.string.novel_reader_next)) }
            }
        }
    }

    if (showChapters) {
        @OptIn(ExperimentalMaterial3Api::class)
        ModalBottomSheet(
            onDismissRequest = { showChapters = false },
            sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
        ) {
            val indexedChapters =
                remember(chapters, chapterQuery, sortDescending) {
                    val base = chapters.mapIndexed { idx, ch -> idx to ch }
                    val ordered = if (sortDescending) base.reversed() else base
                    val q = chapterQuery.trim()
                    if (q.isEmpty()) {
                        ordered
                    } else {
                        ordered.filter { (_, ch) ->
                            ch.title.contains(q, ignoreCase = true) ||
                                ch.number.contains(q, ignoreCase = true)
                        }
                    }
                }
            Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp)) {
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        stringResource(R.string.novel_reader_chapters, chapters.size),
                        Modifier.weight(1f),
                        style = MaterialTheme.typography.titleLarge,
                    )
                    TextButton(onClick = { sortDescending = !sortDescending }) {
                        Text(if (sortDescending) "Newest ↓" else "Oldest ↑")
                    }
                    TextButton(onClick = { showChapters = false }) { Text(stringResource(R.string.action_close)) }
                }
                OutlinedTextField(
                    value = chapterQuery,
                    onValueChange = { chapterQuery = it },
                    placeholder = { Text(stringResource(R.string.novel_reader_search_hint)) },
                    leadingIcon = { Icon(Icons.Default.Search, contentDescription = null) },
                    singleLine = true,
                    shape = RoundedCornerShape(12.dp),
                    modifier = Modifier.fillMaxWidth().padding(vertical = 6.dp),
                )
                LazyColumn(Modifier.fillMaxWidth().heightIn(max = 440.dp)) {
                    itemsIndexed(indexedChapters, key = { _, pair -> "${pair.first}_${pair.second.id}" }) { _, (origIdx, ch) ->
                        val active = origIdx == index
                        val isRead = ch.id in readIds
                        Row(
                            Modifier
                                .fillMaxWidth()
                                .clickable {
                                    saveNow()
                                    index = origIdx
                                    showChapters = false
                                }.padding(horizontal = 8.dp, vertical = 12.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Text(
                                ch.title,
                                style = MaterialTheme.typography.bodyMedium,
                                fontWeight = if (active) FontWeight.SemiBold else FontWeight.Normal,
                                color =
                                    when {
                                        active -> MaterialTheme.colorScheme.primary
                                        isRead -> MaterialTheme.colorScheme.onSurfaceVariant
                                        else -> MaterialTheme.colorScheme.onSurface
                                    },
                                maxLines = 2,
                                overflow = TextOverflow.Ellipsis,
                                modifier = Modifier.weight(1f),
                            )
                            if (isRead && !active) {
                                Spacer(Modifier.width(8.dp))
                                Text(
                                    "✓",
                                    style = MaterialTheme.typography.labelMedium,
                                    color = MaterialTheme.colorScheme.primary,
                                )
                            }
                        }
                    }
                }
            }
        }
    }
}

private suspend fun ensureCachedChapterHtml(
    cacheDir: File,
    key: String,
    fetchChapterBody: suspend (RemoteChapter) -> String,
    chapter: RemoteChapter,
    forceRefresh: Boolean,
): File =
    withContext(Dispatchers.IO) {
        val dir = File(cacheDir, "novel_stream").apply { mkdirs() }
        val safeKey = key.replace(Regex("[^A-Za-z0-9._-]"), "_").take(80)
        val safeChapter = chapter.id.replace(Regex("[^A-Za-z0-9._-]"), "_").take(80)
        val file = File(dir, "${safeKey}_$safeChapter.html")
        if (!forceRefresh && file.isFile && file.length() > 160L) {
            return@withContext file
        }
        val body = fetchChapterBody(chapter)
        val doc =
            """
            <!DOCTYPE html>
            <html lang="en"><head><meta charset="utf-8"/>
            <title>${escapeHtml(chapter.title)}</title></head>
            <body><h1>${escapeHtml(chapter.title)}</h1>$body</body></html>
            """.trimIndent()
        file.writeText(doc, Charsets.UTF_8)
        file
    }

/**
 * Renders the chapter's original web page (site layout, images, ads-free where the
 * site allows) instead of extracted text. JS is enabled because most novel sites
 * require it; popups/multiple windows and off-site navigation are blocked, and
 * mixed content is refused.
 */
@Composable
private fun OriginalWebPage(
    url: String,
    restoreScroll: Int,
    onScrollChanged: (Int) -> Unit,
    modifier: Modifier = Modifier,
) {
    val context = LocalContext.current
    var loadProgress by remember(url) { mutableIntStateOf(0) }
    var restored by remember(url) { mutableStateOf(false) }
    Box(modifier) {
        AndroidView(
            modifier = Modifier.fillMaxSize(),
            factory = { ctx ->
                WebView(ctx).apply {
                    setBackgroundColor(android.graphics.Color.WHITE)
                    settings.apply {
                        javaScriptEnabled = true
                        domStorageEnabled = false
                        allowFileAccess = false
                        allowContentAccess = false
                        builtInZoomControls = true
                        displayZoomControls = false
                        mixedContentMode = WebSettings.MIXED_CONTENT_NEVER_ALLOW
                    }
                    webChromeClient =
                        object : WebChromeClient() {
                            override fun onProgressChanged(
                                view: WebView?,
                                newProgress: Int,
                            ) {
                                loadProgress = newProgress
                            }
                        }
                    webViewClient =
                        object : WebViewClient() {
                            override fun onPageStarted(
                                view: WebView?,
                                startedUrl: String?,
                                favicon: Bitmap?,
                            ) {
                                loadProgress = 0
                            }

                            override fun onPageFinished(
                                view: WebView?,
                                finishedUrl: String?,
                            ) {
                                loadProgress = 100
                                if (!restored && restoreScroll > 0) {
                                    restored = true
                                    view?.post { view.scrollTo(0, restoreScroll) }
                                }
                            }

                            override fun shouldOverrideUrlLoading(
                                view: WebView?,
                                request: WebResourceRequest?,
                            ): Boolean {
                                val target = request?.url ?: return false
                                val startsChapter = target.toString().startsWith(url)
                                if (!startsChapter && target.scheme in setOf("https", "http")) {
                                    runCatching {
                                        context.startActivity(
                                            Intent(Intent.ACTION_VIEW, target).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
                                        )
                                    }
                                    return true
                                }
                                return false
                            }

                            override fun onReceivedError(
                                view: WebView?,
                                request: WebResourceRequest?,
                                error: WebResourceError?,
                            ) {
                                if (request?.isForMainFrame == true) loadProgress = 100
                            }
                        }
                    setOnScrollChangeListener { _, _, scrollY, _, _ -> onScrollChanged(scrollY) }
                    loadUrl(url)
                }
            },
            update = { web ->
                if (web.url != url) {
                    restored = false
                    web.loadUrl(url)
                }
            },
        )
        if (loadProgress in 1..99) {
            androidx.compose.material3.LinearProgressIndicator(
                progress = { loadProgress / 100f },
                modifier = Modifier.fillMaxWidth().align(Alignment.TopCenter),
            )
        }
    }
}

private tailrec fun Context.findActivity(): Activity? =
    when (this) {
        is Activity -> this
        is ContextWrapper -> baseContext.findActivity()
        else -> null
    }
