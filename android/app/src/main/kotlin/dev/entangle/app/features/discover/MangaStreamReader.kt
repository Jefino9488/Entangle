package dev.entangle.app.features.discover

import android.app.Activity
import android.content.Context
import android.content.ContextWrapper
import android.view.WindowManager
import android.webkit.CookieManager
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
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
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
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import dev.entangle.app.R
import dev.entangle.app.data.NovelStreamStore
import dev.entangle.app.domain.ReadingSettings
import dev.entangle.app.features.discover.plugins.InstalledPlugin
import dev.entangle.app.features.reader.MangaPageSource
import dev.entangle.app.features.reader.MangaReadMode
import dev.entangle.app.features.reader.MangaReader
import kotlinx.coroutines.CancellationException

internal data class MangaStreamRequest(
    val book: CatalogueBook,
    val plugin: InstalledPlugin,
    val chapters: List<RemoteChapter>,
    val initialIndex: Int,
)

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun MangaStreamReader(
    request: MangaStreamRequest,
    fetchPages: suspend (RemoteChapter) -> List<MangaPage>,
    settings: ReadingSettings,
    onClose: () -> Unit,
    onSaveChapter: (RemoteChapter) -> Unit,
) {
    val context = LocalContext.current
    val store = remember { NovelStreamStore(context.applicationContext) }
    val key = remember(request.book, request.plugin.id) { novelStreamKey(request.plugin.id, request.book) }
    val chapters = request.chapters
    var index by remember(key) {
        mutableIntStateOf(request.initialIndex.coerceIn(0, (chapters.size - 1).coerceAtLeast(0)))
    }
    var pageIndex by remember(key, index) {
        mutableIntStateOf(
            store
                .load(key)
                ?.takeIf { it.chapterIndex == index }
                ?.scrollY ?: 0,
        )
    }
    var pages by remember(key, index) { mutableStateOf<List<MangaPage>?>(null) }
    var failed by remember(key, index) { mutableStateOf(false) }
    var errorMessage by remember(key, index) { mutableStateOf<String?>(null) }
    var attempt by remember(key, index) { mutableIntStateOf(0) }
    var controlsVisible by remember(key) { mutableStateOf(true) }
    var mode by remember(key) { mutableStateOf(MangaReadMode.WEBTOON) }
    var showChapters by remember(key) { mutableStateOf(false) }
    var bookmarked by remember(key) { mutableStateOf(store.isBookmarked(key)) }
    var readIds by remember(key) { mutableStateOf(store.readChapterIds(key)) }
    var chapterQuery by remember(key) { mutableStateOf("") }
    var sortDescending by remember(key) { mutableStateOf(false) }

    val chapter = chapters.getOrNull(index)

    fun saveProgress() {
        val ch = chapters.getOrNull(index) ?: return
        store.save(key, index, ch.id, pageIndex)
        if (ch.id.isNotBlank() && ch.id !in readIds) readIds = readIds + ch.id
    }

    BackHandler {
        saveProgress()
        onClose()
    }
    DisposableEffect(key) {
        onDispose { saveProgress() }
    }
    DisposableEffect(settings.keepScreenOn) {
        val activity = context.findMangaHostActivity()
        if (settings.keepScreenOn) activity?.window?.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        onDispose {
            if (settings.keepScreenOn) activity?.window?.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        }
    }

    LaunchedEffect(key, index, attempt) {
        failed = false
        errorMessage = null
        pages = null
        val ch = chapters.getOrNull(index) ?: return@LaunchedEffect
        try {
            val loaded = fetchPages(ch)
            if (loaded.isEmpty()) {
                failed = true
                errorMessage = "No pages returned for this chapter."
            } else {
                pages = loaded
                store.save(key, index, ch.id, pageIndex)
                if (ch.id.isNotBlank()) readIds = readIds + ch.id
            }
        } catch (cancel: CancellationException) {
            throw cancel
        } catch (e: Exception) {
            failed = true
            errorMessage = e.message?.take(140)
        }
    }

    Box(Modifier.fillMaxSize().background(Color.Black)) {
        val currentPages = pages
        when {
            failed ->
                Column(
                    Modifier.align(Alignment.Center).padding(24.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Text(errorMessage ?: "Couldn’t load chapter.", color = Color.LightGray)
                    Button(onClick = { attempt++ }) {
                        Text(stringResource(R.string.novel_reader_retry))
                    }
                }
            currentPages == null ->
                CircularProgressIndicator(Modifier.align(Alignment.Center).size(32.dp), color = Color.White)
            else -> {
                val cookies =
                    remember(request.plugin.site) {
                        runCatching { CookieManager.getInstance().getCookie(request.plugin.site) }.getOrNull()
                    }
                val pageSource =
                    remember(key, index, currentPages, cookies) {
                        MangaPageSource.RemotePages(
                            streamId = "$key|$index",
                            pages = currentPages,
                            defaultCookies = cookies,
                        )
                    }
                MangaReader(
                    source = pageSource,
                    pageIndex = pageIndex,
                    mode = mode,
                    hapticsEnabled = settings.hapticsEnabled,
                    onPageChange = { nextPage ->
                        pageIndex = nextPage
                        chapter?.let { ch -> store.save(key, index, ch.id, nextPage) }
                    },
                    onToggleControls = { controlsVisible = !controlsVisible },
                    modifier = Modifier.fillMaxSize(),
                )
            }
        }

        if (controlsVisible) {
            Surface(
                color = MaterialTheme.colorScheme.surface.copy(alpha = 0.94f),
                tonalElevation = 2.dp,
                modifier = Modifier.align(Alignment.TopCenter).fillMaxWidth().statusBarsPadding(),
            ) {
                Column {
                    Row(
                        Modifier.fillMaxWidth().padding(horizontal = 4.dp, vertical = 4.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        IconButton(onClick = {
                            saveProgress()
                            onClose()
                        }) {
                            Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = stringResource(R.string.cd_back_to_catalogue))
                        }
                        Column(Modifier.weight(1f)) {
                            Text(
                                request.book.title,
                                style = MaterialTheme.typography.titleSmall,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                            val totalPages = pages?.size ?: 0
                            val subtitle =
                                listOfNotNull(
                                    chapter?.title?.takeIf { it.isNotBlank() },
                                    if (totalPages > 0) "${pageIndex + 1} / $totalPages" else null,
                                ).joinToString(" · ")
                            Text(
                                subtitle,
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                        TextButton(onClick = {
                            mode =
                                when (mode) {
                                    MangaReadMode.WEBTOON -> MangaReadMode.MANGA_RTL
                                    MangaReadMode.MANGA_RTL -> MangaReadMode.COMIC_LTR
                                    MangaReadMode.COMIC_LTR -> MangaReadMode.WEBTOON
                                }
                        }) {
                            val modeRes =
                                when (mode) {
                                    MangaReadMode.WEBTOON -> R.string.manga_mode_webtoon
                                    MangaReadMode.MANGA_RTL -> R.string.manga_mode_rtl
                                    MangaReadMode.COMIC_LTR -> R.string.manga_mode_ltr
                                }
                            Text(stringResource(modeRes))
                        }
                        TextButton(onClick = { showChapters = true }) {
                            Text(stringResource(R.string.novel_reader_chapter_position, index + 1, chapters.size))
                        }
                        TextButton(onClick = {
                            bookmarked = !bookmarked
                            store.setBookmarked(key, bookmarked)
                        }) {
                            Text(if (bookmarked) "Saved" else "Save")
                        }
                    }
                    HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.5f))
                }
            }

            Surface(
                color = MaterialTheme.colorScheme.surface.copy(alpha = 0.94f),
                tonalElevation = 2.dp,
                modifier = Modifier.align(Alignment.BottomCenter).fillMaxWidth().navigationBarsPadding(),
            ) {
                Column {
                    HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.5f))
                    Row(
                        Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 6.dp),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        OutlinedButton(
                            enabled = index > 0,
                            onClick = {
                                saveProgress()
                                index--
                                pageIndex = 0
                            },
                        ) { Text(stringResource(R.string.novel_reader_prev)) }

                        TextButton(
                            enabled = chapter != null,
                            onClick = { chapter?.let(onSaveChapter) },
                        ) { Text(stringResource(R.string.manga_save_chapter)) }

                        Button(
                            enabled = index < chapters.lastIndex,
                            onClick = {
                                saveProgress()
                                index++
                                pageIndex = 0
                            },
                        ) { Text(stringResource(R.string.novel_reader_next)) }
                    }
                }
            }
        }
    }

    if (showChapters) {
        ModalBottomSheet(
            onDismissRequest = { showChapters = false },
            sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
        ) {
            Column(
                Modifier.fillMaxWidth().heightIn(max = 540.dp).padding(horizontal = 16.dp, vertical = 8.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        stringResource(R.string.novel_reader_chapters, chapters.size),
                        style = MaterialTheme.typography.titleMedium,
                        modifier = Modifier.weight(1f),
                    )
                    TextButton(onClick = { sortDescending = !sortDescending }) {
                        Icon(Icons.AutoMirrored.Filled.List, null, Modifier.size(16.dp))
                        Spacer(Modifier.width(4.dp))
                        Text(if (sortDescending) "Newest first" else "Oldest first")
                    }
                }
                OutlinedTextField(
                    value = chapterQuery,
                    onValueChange = { chapterQuery = it },
                    singleLine = true,
                    placeholder = { Text(stringResource(R.string.novel_reader_search_hint)) },
                    leadingIcon = { Icon(Icons.Default.Search, null, Modifier.size(18.dp)) },
                    shape = RoundedCornerShape(12.dp),
                    modifier = Modifier.fillMaxWidth(),
                )
                val q = chapterQuery.trim().lowercase()
                val indexed =
                    remember(chapters, q, sortDescending) {
                        val list =
                            chapters
                                .mapIndexed { i, c -> i to c }
                                .filter { (_, c) ->
                                    q.isEmpty() ||
                                        c.title.lowercase().contains(q) ||
                                        c.number.lowercase().contains(q)
                                }
                        if (sortDescending) list.asReversed() else list
                    }
                LazyColumn(Modifier.fillMaxWidth().weight(1f, fill = false)) {
                    itemsIndexed(indexed, key = { _, pair -> pair.second.id.ifBlank { "${pair.first}" } }) { _, (origIdx, ch) ->
                        val active = origIdx == index
                        val isRead = ch.id in readIds
                        Row(
                            Modifier
                                .fillMaxWidth()
                                .background(
                                    if (active) {
                                        MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.45f)
                                    } else {
                                        MaterialTheme.colorScheme.surface
                                    },
                                ).clickable {
                                    saveProgress()
                                    index = origIdx
                                    pageIndex = 0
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
                                Text("✓", style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.primary)
                            }
                        }
                    }
                }
            }
        }
    }
}

private tailrec fun Context.findMangaHostActivity(): Activity? =
    when (this) {
        is Activity -> this
        is ContextWrapper -> baseContext.findMangaHostActivity()
        else -> null
    }
