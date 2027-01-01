package dev.entangle.app.features.discover

import android.app.Application
import android.app.DownloadManager
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.provider.OpenableColumns
import android.webkit.CookieManager
import androidx.core.content.edit
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import dev.entangle.app.data.DiscoverCatalogHint
import dev.entangle.app.data.LocalLibraryRepository
import dev.entangle.app.features.discover.plugins.InstalledPlugin
import dev.entangle.app.features.discover.plugins.PluginRepository
import dev.entangle.app.features.discover.plugins.PluginRuntime
import dev.entangle.app.features.discover.plugins.RemotePluginListing
import dev.entangle.app.features.discover.plugins.SharedPrefsPluginStorage
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.io.InputStream
import java.util.UUID

internal data class ArchiveDownload(
    val id: Long,
    val title: String,
    val status: Int,
    val received: Long,
    val total: Long,
    val mediaType: String?,
) {
    val active get() =
        status == DownloadManager.STATUS_PENDING ||
            status == DownloadManager.STATUS_RUNNING ||
            status == DownloadManager.STATUS_PAUSED
    val documentType get() = LocalLibraryRepository.documentTypeForName(title) ?: mediaType
    val webPageInsteadOfFile get() = mediaType in htmlTypes && LocalLibraryRepository.documentTypeForName(title) != "text/html"
    val canImport get() =
        status == DownloadManager.STATUS_SUCCESSFUL &&
            !webPageInsteadOfFile &&
            documentType in LocalLibraryRepository.supportedTypes
}

internal const val WEB_PAGE_MESSAGE = "The link returned a web page. Sign in or pick a direct file format."
private val htmlTypes = setOf("text/html", "application/xhtml+xml")
private val htmlStart = Regex("""^\s*(?:<!doctype\s+html\b|<html\b|<head\b|<body\b)""", RegexOption.IGNORE_CASE)

internal fun beginsWithWebPage(input: InputStream): Boolean {
    val header = ByteArray(1024)
    val count = input.buffered().read(header)
    return count > 0 && htmlStart.containsMatchIn(String(header, 0, count, Charsets.UTF_8).removePrefix("\uFEFF"))
}

internal data class DiscoverState(
    val queueing: Boolean = false,
    val activeTask: String? = null,
    val progressPercent: Int? = null,
    val downloads: List<ArchiveDownload> = emptyList(),
    val notice: String? = null,
    val lastImportedDocumentId: String? = null,
    val pluginBusy: Boolean = false,
    val pluginBusyPluginId: String? = null,
)

internal class DiscoverViewModel(
    application: Application,
) : AndroidViewModel(application) {
    var cachedPage: Pair<String, CataloguePage>? = null
    private val pendingHints = linkedMapOf<String, DiscoverCatalogHint>()
    private val discoverPrefs = application.getSharedPreferences("entangle_discover_prefs", android.content.Context.MODE_PRIVATE)
    private val manager = application.getSystemService(DownloadManager::class.java)
    private val mutableState = MutableStateFlow(DiscoverState())
    val state = mutableState.asStateFlow()

    val pluginRuntime = PluginRuntime(storageBackend = SharedPrefsPluginStorage(application))
    val pluginRepository = PluginRepository(baseDir = application.noBackupFilesDir, runtime = pluginRuntime)
    val pluginSnapshot = pluginRepository.snapshot

    fun preferredZLibraryHost(): String {
        val saved = discoverPrefs.getString("zlib_preferred_host", null)?.trim()
        return zLibraryMirrors.firstOrNull { it.equals(saved, ignoreCase = true) } ?: ArchiveCatalogue.ZLibrary.host
    }

    fun rememberZLibraryHost(host: String) {
        val clean = host.removePrefix("www.").trim().lowercase()
        val matched = zLibraryMirrors.firstOrNull { clean == it || clean.endsWith(".$it") } ?: return
        discoverPrefs.edit { putString("zlib_preferred_host", matched) }
    }

    fun setPendingCatalogHint(
        title: String,
        hint: DiscoverCatalogHint,
    ) {
        val key = title.trim().lowercase()
        if (key.isBlank()) return
        synchronized(pendingHints) {
            if (pendingHints.size > 32) {
                val oldest = pendingHints.keys.firstOrNull()
                if (oldest != null) pendingHints.remove(oldest)
            }
            pendingHints[key] = hint
        }
    }

    fun consumePendingCatalogHint(title: String): DiscoverCatalogHint? {
        val key = title.trim().lowercase()
        synchronized(pendingHints) {
            return pendingHints.remove(key)
        }
    }

    fun showNotice(
        message: String?,
        importedDocumentId: String? = null,
    ) {
        mutableState.update {
            it.copy(
                notice = message,
                lastImportedDocumentId = importedDocumentId ?: if (message == null) null else it.lastImportedDocumentId,
            )
        }
    }

    fun markLastImportedDocument(docId: String?) {
        mutableState.update { it.copy(lastImportedDocumentId = docId) }
    }

    fun addPluginRepository(url: String) {
        if (mutableState.value.pluginBusy) return
        mutableState.update { it.copy(pluginBusy = true, notice = null) }
        viewModelScope.launch {
            try {
                val added = pluginRepository.addRepository(url)
                showNotice("Added source list (${added.size} sources available).")
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                showNotice(error.message ?: "Couldn’t load that source list.")
            } finally {
                mutableState.update { it.copy(pluginBusy = false) }
            }
        }
    }

    fun removePluginRepository(url: String) {
        viewModelScope.launch {
            runCatching { pluginRepository.removeRepository(url) }
        }
    }

    fun refreshPluginRepositories() {
        if (mutableState.value.pluginBusy) return
        mutableState.update { it.copy(pluginBusy = true, notice = null) }
        viewModelScope.launch {
            try {
                val updates = pluginRepository.refreshRepositories()
                val msg =
                    if (updates > 0) {
                        "$updates source update${if (updates == 1) "" else "s"} available."
                    } else {
                        "All reading sources are up to date."
                    }
                showNotice(msg)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                showNotice(error.message ?: "Couldn’t refresh source lists.")
            } finally {
                mutableState.update { it.copy(pluginBusy = false) }
            }
        }
    }

    fun installPlugin(listing: RemotePluginListing) {
        if (mutableState.value.pluginBusy) return
        mutableState.update { it.copy(pluginBusy = true, pluginBusyPluginId = listing.id, notice = null) }
        viewModelScope.launch {
            try {
                val installed = pluginRepository.installFromListing(listing)
                showNotice("Installed ${installed.name}.")
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                showNotice(error.message ?: "Couldn’t install ${listing.name}.")
            } finally {
                mutableState.update { it.copy(pluginBusy = false, pluginBusyPluginId = null) }
            }
        }
    }

    fun updatePlugin(pluginId: String) {
        if (mutableState.value.pluginBusy) return
        mutableState.update { it.copy(pluginBusy = true, pluginBusyPluginId = pluginId, notice = null) }
        viewModelScope.launch {
            try {
                val updated = pluginRepository.updatePlugin(pluginId)
                cachedPage = null
                showNotice("Updated ${updated.name} to ${updated.version}.")
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                showNotice(error.message ?: "Couldn’t update source.")
            } finally {
                mutableState.update { it.copy(pluginBusy = false, pluginBusyPluginId = null) }
            }
        }
    }

    fun updateAllPlugins() {
        if (mutableState.value.pluginBusy) return
        mutableState.update { it.copy(pluginBusy = true, notice = null) }
        viewModelScope.launch {
            try {
                val (updated, failed) = pluginRepository.updateAllPlugins()
                cachedPage = null
                val msg =
                    when {
                        updated > 0 && failed == 0 -> "Updated $updated source${if (updated == 1) "" else "s"}."
                        updated > 0 -> "Updated $updated source${if (updated == 1) "" else "s"}, $failed failed."
                        else -> "No updates succeeded."
                    }
                showNotice(msg)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                showNotice(error.message ?: "Couldn’t update sources.")
            } finally {
                mutableState.update { it.copy(pluginBusy = false) }
            }
        }
    }

    fun importLocalPlugin(uri: Uri) {
        if (mutableState.value.pluginBusy) return
        mutableState.update { it.copy(pluginBusy = true, notice = null) }
        viewModelScope.launch {
            try {
                val (bytes, name) =
                    withContext(Dispatchers.IO) {
                        val cr = getApplication<Application>().contentResolver
                        val displayName =
                            cr.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { cursor ->
                                if (cursor.moveToFirst()) cursor.getString(0) else null
                            } ?: uri.lastPathSegment?.substringAfterLast('/') ?: "local_source.js"
                        val content = cr.openInputStream(uri)?.use { it.readBytes() } ?: ByteArray(0)
                        content to displayName
                    }
                val installed = pluginRepository.importLocalBytes(bytes, name)
                showNotice("Installed ${installed.name} from file.")
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                showNotice(error.message ?: "Couldn’t install that file as a source.")
            } finally {
                mutableState.update { it.copy(pluginBusy = false) }
            }
        }
    }

    fun setPluginEnabled(
        pluginId: String,
        enabled: Boolean,
    ) {
        viewModelScope.launch {
            runCatching { pluginRepository.setPluginEnabled(pluginId, enabled) }
        }
    }

    fun uninstallPlugin(pluginId: String) {
        viewModelScope.launch {
            runCatching {
                pluginRepository.uninstallPlugin(pluginId)
                cachedPage = null
            }
        }
    }

    fun downloadAndAutoImport(
        title: String,
        file: CatalogueFile,
        skipIndexing: Boolean = false,
        cookies: String? = null,
        userAgent: String? = null,
        referer: String? = null,
        onImportLocal: (title: String, downloaded: File, mediaType: String, skipIndexing: Boolean) -> Unit,
    ) {
        val mediaType = LocalLibraryRepository.documentTypeForName(file.filename)
        if (mediaType == null || mediaType !in LocalLibraryRepository.supportedTypes) {
            showNotice("Entangle does not support '${file.filename.substringAfterLast('.')}' files yet.")
            return
        }
        if (mutableState.value.activeTask != null) return
        mutableState.update {
            it.copy(
                activeTask = "Downloading $title…",
                progressPercent = 0,
                notice = null,
            )
        }
        viewModelScope.launch {
            try {
                val temp =
                    downloadDirectFileToTemp(
                        cacheDir = getApplication<Application>().cacheDir,
                        url = file.url,
                        filename = file.filename,
                        cookies = cookies,
                        userAgent = userAgent,
                        referer = referer,
                        onProgress = { pct -> mutableState.update { it.copy(progressPercent = pct) } },
                    )
                onImportLocal(title, temp, mediaType, skipIndexing)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                showNotice(error.message ?: "Download failed.")
            } finally {
                mutableState.update { it.copy(activeTask = null, progressPercent = null) }
            }
        }
    }

    fun streamDirectBook(
        title: String,
        file: CatalogueFile,
        cookies: String? = null,
        userAgent: String? = null,
        referer: String? = null,
        onReady: (NativeStreamBook) -> Unit,
    ) {
        val mediaType = LocalLibraryRepository.documentTypeForName(file.filename)
        if (mediaType == null || mediaType !in LocalLibraryRepository.supportedTypes) {
            showNotice("Entangle cannot stream '${file.filename.substringAfterLast('.')}' files yet.")
            return
        }
        if (mutableState.value.activeTask != null) return
        mutableState.update {
            it.copy(
                activeTask = "Opening $title…",
                progressPercent = 0,
                notice = null,
            )
        }
        viewModelScope.launch {
            try {
                val streamDir =
                    withContext(Dispatchers.IO) {
                        File(getApplication<Application>().cacheDir, "stream_books").apply {
                            mkdirs()
                            listFiles()?.sortedByDescending { it.lastModified() }?.drop(4)?.forEach { it.delete() }
                        }
                    }
                val temp =
                    downloadDirectFileToTemp(
                        cacheDir = streamDir,
                        url = file.url,
                        filename = file.filename,
                        cookies = cookies,
                        userAgent = userAgent,
                        referer = referer,
                        onProgress = { pct -> mutableState.update { it.copy(progressPercent = pct) } },
                    )
                onReady(NativeStreamBook(title = title, file = temp, mediaType = mediaType))
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                showNotice(error.message ?: "Couldn’t stream this book.")
            } finally {
                mutableState.update { it.copy(activeTask = null, progressPercent = null) }
            }
        }
    }

    fun downloadMangaChaptersAndImport(
        title: String,
        plugin: InstalledPlugin,
        chapters: List<RemoteChapter>,
        onImportLocal: (title: String, downloaded: File, mediaType: String, skipIndexing: Boolean) -> Unit,
    ) {
        if (mutableState.value.activeTask != null) return
        val volumeTitle =
            if (chapters.size == 1) {
                "$title · ${chapters.first().title}"
            } else {
                "$title (${chapters.first().number}–${chapters.last().number})"
            }
        mutableState.update { it.copy(activeTask = "Saving $volumeTitle…", progressPercent = null, notice = null) }
        viewModelScope.launch {
            try {
                val cookies = runCatching { CookieManager.getInstance().getCookie(plugin.site) }.getOrNull()
                val cbz =
                    downloadMangaChaptersAsCbz(
                        cacheDir = getApplication<Application>().cacheDir,
                        title = volumeTitle,
                        chapters = chapters,
                        fetchPages = { ch -> pluginRepository.fetchMangaPages(plugin.id, ch) },
                        defaultCookies = cookies,
                        onProgress = { msg -> mutableState.update { it.copy(activeTask = msg) } },
                    )
                onImportLocal(volumeTitle, cbz, "application/vnd.comicbook+zip", true)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                showNotice(error.message ?: "Failed to save manga chapters.")
            } finally {
                mutableState.update { it.copy(activeTask = null, progressPercent = null) }
            }
        }
    }

    fun downloadNovelChaptersAndImport(
        title: String,
        author: String,
        plugin: InstalledPlugin,
        chapters: List<RemoteChapter>,
        skipIndexing: Boolean = true,
        coverUrl: String? = null,
        onImportLocal: (title: String, downloaded: File, mediaType: String, skipIndexing: Boolean) -> Unit,
    ) {
        if (mutableState.value.activeTask != null) return
        val bookTitle =
            if (chapters.size == 1) {
                "$title · ${chapters.first().title}"
            } else {
                "$title (Ch. ${chapters.first().number}–${chapters.last().number})"
            }
        mutableState.update { it.copy(activeTask = "Saving $bookTitle…", progressPercent = null, notice = null) }
        viewModelScope.launch {
            try {
                val headers =
                    buildMap {
                        if (plugin.site.isNotBlank()) put("Referer", plugin.site)
                        runCatching { CookieManager.getInstance().getCookie(plugin.site) }
                            .getOrNull()
                            ?.takeIf { it.isNotBlank() }
                            ?.let { put("Cookie", it) }
                    }
                val htmlFile =
                    downloadNovelChaptersAsHtml(
                        cacheDir = getApplication<Application>().cacheDir,
                        title = bookTitle,
                        author = author,
                        chapters = chapters,
                        fetchChapter = { ch -> pluginRepository.fetchNovelChapterBody(plugin.id, ch) },
                        onProgress = { msg -> mutableState.update { it.copy(activeTask = msg) } },
                        coverUrl = coverUrl,
                        coverHeaders = headers,
                    )
                onImportLocal(bookTitle, htmlFile, "text/html", skipIndexing)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                showNotice(error.message ?: "Failed to save chapters.")
            } finally {
                mutableState.update { it.copy(activeTask = null, progressPercent = null) }
            }
        }
    }

    fun download(
        input: String,
        filename: String,
    ) {
        val link = directFileUri(input) ?: return showNotice("Enter a direct HTTPS file link from the catalogue.")
        if (!usableFilename(filename)) return showNotice("Enter a valid file name, including its extension.")
        if (mutableState.value.queueing) return
        mutableState.update { it.copy(queueing = true, notice = null) }
        viewModelScope.launch {
            try {
                withContext(Dispatchers.IO) {
                    val path = "Entangle/${UUID.randomUUID()}/${Uri.encode(filename)}"
                    val request =
                        DownloadManager
                            .Request(link)
                            .setTitle(filename)
                            .setNotificationVisibility(DownloadManager.Request.VISIBILITY_VISIBLE_NOTIFY_COMPLETED)
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                        request.setDestinationInExternalPublicDir(Environment.DIRECTORY_DOWNLOADS, path)
                    } else {
                        request.setDestinationInExternalFilesDir(getApplication(), Environment.DIRECTORY_DOWNLOADS, path)
                    }
                    manager.enqueue(request)
                }
                refresh()
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                showNotice("Android could not queue the download.")
            } finally {
                mutableState.update { it.copy(queueing = false) }
            }
        }
    }

    suspend fun refresh() {
        try {
            val rows =
                withContext(Dispatchers.IO) {
                    buildList {
                        manager.query(DownloadManager.Query())?.use { cursor ->
                            val id = cursor.getColumnIndexOrThrow(DownloadManager.COLUMN_ID)
                            val title = cursor.getColumnIndexOrThrow(DownloadManager.COLUMN_TITLE)
                            val status = cursor.getColumnIndexOrThrow(DownloadManager.COLUMN_STATUS)
                            val received = cursor.getColumnIndexOrThrow(DownloadManager.COLUMN_BYTES_DOWNLOADED_SO_FAR)
                            val total = cursor.getColumnIndexOrThrow(DownloadManager.COLUMN_TOTAL_SIZE_BYTES)
                            val mediaType = cursor.getColumnIndexOrThrow(DownloadManager.COLUMN_MEDIA_TYPE)
                            while (cursor.moveToNext()) {
                                add(
                                    ArchiveDownload(
                                        cursor.getLong(id),
                                        cursor.getString(title).orEmpty(),
                                        cursor.getInt(status),
                                        cursor.getLong(received),
                                        cursor.getLong(total),
                                        cursor
                                            .getString(mediaType)
                                            ?.substringBefore(';')
                                            ?.trim()
                                            ?.lowercase(),
                                    ),
                                )
                            }
                        }
                    }
                }
            mutableState.update { it.copy(downloads = rows) }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            showNotice("Android could not read the download queue.")
        }
    }

    fun addToLibrary(
        file: ArchiveDownload,
        onImport: (Uri) -> Unit,
    ) {
        viewModelScope.launch {
            try {
                val uri =
                    withContext(Dispatchers.IO) {
                        val uri = manager.getUriForDownloadedFile(file.id) ?: return@withContext null
                        val input = getApplication<Application>().contentResolver.openInputStream(uri) ?: return@withContext null
                        val webPage = input.use { file.documentType != "text/html" && beginsWithWebPage(it) }
                        require(!file.webPageInsteadOfFile && !webPage) { WEB_PAGE_MESSAGE }
                        uri
                    }
                if (uri == null) showNotice("This download is no longer available.") else onImport(uri)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: IllegalArgumentException) {
                showNotice(error.message ?: "Android could not open the download.")
            } catch (_: Exception) {
                showNotice("Android could not open the downloaded file.")
            }
        }
    }
}
