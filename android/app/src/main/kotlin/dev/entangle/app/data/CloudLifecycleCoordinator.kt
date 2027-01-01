package dev.entangle.app.data

import android.content.Context
import android.os.ParcelFileDescriptor
import dev.entangle.app.domain.CacheBudgetOption
import dev.entangle.app.domain.LibraryDocument
import dev.entangle.app.domain.RemoteCatalogEntry
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import uniffi.entangle_android.Engine
import java.io.File
import java.io.IOException
import java.util.UUID

internal class CloudLifecycleCoordinator(
    private val context: Context,
    private val engine: Engine,
    private val sourceStorage: DocumentSourceStorage,
    val coverCache: DocumentCoverCache,
    val rangeCache: DiskBlockRangeCache,
    val preferences: CloudPreferences,
    val googleDrive: GoogleDriveClient = GoogleDriveClient(context, preferences),
) {
    suspend fun ensureCoverThumbnail(document: LibraryDocument) {
        withContext(Dispatchers.IO) {
            if (coverCache.fileFor(document.id).isFile) return@withContext
            val localFile = File(document.localPath)
            if (!localFile.isFile) return@withContext
            when (document.mediaType) {
                "application/pdf" -> {
                    runCatching {
                        loadDocumentPreview(document, 0, targetWidth = 280).bitmap?.let { bmp ->
                            coverCache.save(document.id, bmp)
                        }
                    }
                }
                "application/vnd.comicbook+zip", "application/x-cbz" -> {
                    runCatching {
                        CbzMangaArchive.loadCoverBitmap(document.localPath)?.let { bmp ->
                            coverCache.save(document.id, bmp)
                        }
                    }
                }
            }
        }
    }

    suspend fun uploadDocument(
        document: LibraryDocument,
        evictAfterUpload: Boolean = false,
    ): LibraryDocument =
        withContext(Dispatchers.IO) {
            val localFile = cachedSource(document) ?: throw IOException("Select an available local original first.")

            ensureCoverThumbnail(document)
            val hash = sha256File(localFile)
            if (document.contentHash != null && document.contentHash != hash) {
                throw IOException("This original does not match the indexed edition.")
            }
            val remoteName = buildRemoteFileName(document)
            val uploaded = googleDrive.uploadFile(remoteName, localFile, document.mediaType)
            require(
                uploaded.etag != null &&
                    uploaded.sizeBytes == localFile.length() &&
                    uploaded.checksum == digestFile(localFile, "MD5"),
            ) { "Could not verify the uploaded Drive edition." }

            engine.setDocumentSource(
                documentId = document.id,
                sourceProvider = "google_drive",
                sourceLocator = uploaded.locator,
                remoteEtag = uploaded.etag,
                contentHash = hash,
                fileSizeBytes = (uploaded.sizeBytes.takeIf { it > 0L } ?: localFile.length()).toULong(),
            )

            if (evictAfterUpload && document.isIndexed && localFile.delete()) {
                rangeCache.clearDocument(document.id)
                engine.setDocumentCached(document.id, null, false, uploaded.sizeBytes.toULong())
            } else {
                evictLruCacheIfNeeded(activeDocumentId = document.id)
            }

            engine.documents().first { it.id == document.id }.toDomain()
        }

    suspend fun offloadLocalCopy(document: LibraryDocument): LibraryDocument =
        transferMutex.withLock {
            withContext(Dispatchers.IO) {
                require(document.isAvailableRemotely && document.isIndexed && document.remoteEtag != null) {
                    "A verified Drive original and a finished index are required before offloading."
                }
                verifiedDriveSource(document)
                ensureCoverThumbnail(document)
                val local = cachedSource(document)
                if (local != null && !local.delete()) throw IOException("Could not remove this cached original.")
                preferences.setPinned(document.id, false)
                rangeCache.clearDocument(document.id)
                engine.setDocumentCached(document.id, null, false, document.fileSizeBytes.takeIf { it > 0L }?.toULong())
                engine.documents().first { it.id == document.id }.toDomain()
            }
        }

    suspend fun hydrateToLocalCache(document: LibraryDocument): LibraryDocument =
        transferMutex.withLock {
            withContext(Dispatchers.IO) {
                val existing = cachedSource(document)
                if (existing != null) {
                    if (!document.cachedLocally) {
                        engine.setDocumentCached(document.id, existing.absolutePath, true, existing.length().toULong())
                    }
                    engine.touchDocumentAccess(document.id)
                    return@withContext engine.documents().first { it.id == document.id }.toDomain()
                }

                val remote = verifiedDriveSource(document)
                reserveSourceBytes(remote.sizeBytes, document.id)
                val dest = sourceStorage.fileFor(document.id)
                val staged = File(dest.parentFile, "${dest.name}.fetching")
                try {
                    googleDrive.downloadFile(remote, staged)
                    if (document.contentHash != null && sha256File(staged) != document.contentHash) {
                        throw DriveEditionChangedException()
                    }
                    if (!staged.renameTo(dest)) throw IOException("Could not cache the original.")
                } finally {
                    staged.delete()
                }
                engine.setDocumentCached(document.id, dest.absolutePath, true, dest.length().toULong())
                val updated = engine.documents().first { it.id == document.id }.toDomain()
                ensureCoverThumbnail(updated)
                updated
            }
        }

    suspend fun registerDriveBook(
        entry: RemoteCatalogEntry,
        mediaType: String,
        onProgress: (Long, Long) -> Unit,
    ): LibraryDocument = transferMutex.withLock { withContext(Dispatchers.IO) { stageDriveDocument(entry, mediaType, onProgress) } }

    private suspend fun stageDriveDocument(
        entry: RemoteCatalogEntry,
        mediaType: String,
        onProgress: (Long, Long) -> Unit,
    ): LibraryDocument {
        val records = engine.documents().map { it.toDomain() }
        val current = records.firstOrNull { it.sourceProvider == "google_drive" && it.sourceLocator == entry.locator }
        val revision = entry.etag ?: throw IOException("Drive did not provide an edition signature for this book.")
        if (current != null && entry.matchesDriveEdition(current.remoteEtag)) {
            if (current.title != entry.name || current.remoteEtag != revision) {
                engine.renameRemoteDocument(current.id, entry.name, revision)
            }
            return engine.documents().first { it.id == current.id }.toDomain()
        }
        val pending =
            records.firstOrNull {
                it.sourceProvider == "google_drive_pending" && it.sourceLocator == entry.locator && it.remoteEtag == revision
            }
        if (pending != null && File(pending.localPath).isFile) return pending
        if (mediaType != "application/pdf" || android.os.Build.VERSION.SDK_INT < 35) {
            require(entry.sizeBytes in 1..MAX_LEGACY_PARSE_BYTES) { "This format or Android version has a 64 MiB import limit." }
        }
        val id = pending?.id ?: UUID.nameUUIDFromBytes("google_drive:${entry.locator}:$revision".toByteArray()).toString()
        val dest = sourceStorage.fileFor(id)
        reserveSourceBytes(entry.sizeBytes, id)
        try {
            googleDrive.downloadFile(entry, dest, onProgress)
            val hash = sha256File(dest)
            if (current != null && current.contentHash == hash) {
                engine.renameRemoteDocument(current.id, entry.name, revision)
                dest.delete()
                return engine.documents().first { it.id == current.id }.toDomain()
            }
            if (pending == null) {
                engine.registerRemoteDocument(
                    id = id,
                    title = entry.name,
                    localCachePath = dest.absolutePath,
                    mediaType = mediaType,
                    sourceProvider = "google_drive_pending",
                    sourceLocator = entry.locator,
                    remoteEtag = revision,
                    contentHash = hash,
                    fileSizeBytes = dest.length().toULong(),
                    cachedLocally = true,
                    skipIndexing = false,
                )
            } else {
                check(pending.contentHash == hash) { "The downloaded book changed before preparation." }
                engine.setDocumentCached(id, dest.absolutePath, true, dest.length().toULong())
            }
        } catch (error: Exception) {
            dest.delete()
            throw error
        }
        val registered = checkNotNull(engine.findDocument(id)).toDomain()
        ensureCoverThumbnail(registered)
        return registered
    }

    suspend fun pinRemoteDocument(
        document: LibraryDocument,
        pin: Boolean,
    ): LibraryDocument {
        if (!pin) {
            preferences.setPinned(document.id, false)
            evictLruCacheIfNeeded()
            return document
        }
        val updated = hydrateToLocalCache(document)
        preferences.setPinned(updated.id, true)
        return updated
    }

    private suspend fun reserveSourceBytes(
        bytes: Long,
        activeId: String,
    ) {
        require(bytes > 0) { "Drive did not return the source size." }
        require(bytes <= context.noBackupFilesDir.usableSpace) { "Free some device storage before downloading this book." }
        val limit = preferences.cacheBudget().maxBytes
        if (limit == Long.MAX_VALUE) return
        require(bytes <= limit) { "This book does not fit the selected source cache budget." }
        evictLruCacheIfNeeded(activeId, bytes)
        require(sourceCacheBytes() <= limit - bytes) { "Free some cached space or increase the source cache budget." }
    }

    private fun sourceCacheBytes(): Long = cachedCloudSourceBytes() + rangeCache.totalBytes()

    private fun cachedCloudSourceBytes(): Long =
        engine.documents().sumOf { book ->
            if (book.sourceProvider in setOf("google_drive", "google_drive_pending") &&
                book.cachedLocally
            ) {
                File(book.localPath).length()
            } else {
                0L
            }
        }

    suspend fun evictLruCacheIfNeeded(
        activeDocumentId: String? = null,
        reserve: Long = 0,
    ): Int =
        withContext(Dispatchers.IO) {
            val budget = preferences.cacheBudget()
            if (budget == CacheBudgetOption.UNLIMITED) return@withContext 0
            val pinned = preferences.pinnedDocuments()
            val evictable =
                engine
                    .evictableCachedDocuments()
                    .map { it.toDomain() }
                    .filter { it.isAvailableRemotely && it.isIndexed && it.remoteEtag != null }
            rangeCache.trimToBytes(
                minOf(
                    DiskBlockRangeCache.DEFAULT_MAX_CACHE_BYTES,
                    (budget.maxBytes - reserve - cachedCloudSourceBytes()).coerceAtLeast(0),
                ),
            )
            var totalBytes = sourceCacheBytes()
            var evicted = 0
            for (doc in evictable) {
                if (totalBytes <= budget.maxBytes - reserve) break
                if (doc.id == activeDocumentId || doc.id in activeReaderIds || doc.id in pinned) continue
                if (!preferences.summary().googleDriveConnected) break
                try {
                    verifiedDriveSource(doc)
                } catch (_: IOException) {
                    // An inaccessible or replaced Drive file cannot recover this cached edition.
                    continue
                }
                ensureCoverThumbnail(doc)
                val f = File(doc.localPath)
                val len = if (f.isFile) f.length() else doc.fileSizeBytes
                if (f.delete() || !f.exists()) {
                    rangeCache.clearDocument(doc.id)
                    engine.setDocumentCached(doc.id, null, false, len.takeIf { it > 0L }?.toULong())
                    totalBytes = (totalBytes - len).coerceAtLeast(0L)
                    evicted++
                }
            }
            evicted
        }

    fun cachedSource(document: LibraryDocument): File? {
        val stored = File(document.localPath)
        if (stored.isFile && stored.length() > 0L) return stored
        return if (document.isAvailableRemotely) {
            sourceStorage.fileFor(document.id).takeIf { it.isFile && it.length() > 0L }
        } else {
            null
        }
    }

    private suspend fun verifiedDriveSource(document: LibraryDocument): RemoteCatalogEntry {
        if (!document.isAvailableRemotely) throw IOException(document.unavailableOriginalMessage)
        if (context.getSystemService(android.net.ConnectivityManager::class.java)?.activeNetwork == null) {
            throw IOException("Connect to the internet to open this book's Drive original.")
        }
        val remote =
            googleDrive.head(requireNotNull(document.sourceLocator))
                ?: throw IOException("This original has been removed or is no longer shared in Google Drive.")
        if (document.remoteEtag != null && !remote.matchesDriveEdition(document.remoteEtag)) {
            throw DriveEditionChangedException()
        }
        if (document.remoteEtag == null && document.contentHash == null) {
            throw IOException("This edition has no recorded checksum. Select the original again in Google Drive.")
        }
        return remote
    }

    fun openSeekablePdfDescriptor(
        document: LibraryDocument,
        rangeDeadline: () -> Long = { Long.MAX_VALUE },
    ): ParcelFileDescriptor {
        runCatching { engine.touchDocumentAccess(document.id) }
        val localFile = cachedSource(document)
        if (localFile != null) {
            return ParcelFileDescriptor.open(localFile, ParcelFileDescriptor.MODE_READ_ONLY)
        }
        if (!document.isAvailableRemotely) throw IOException(document.unavailableOriginalMessage)
        if (!preferences.remoteStreamingEnabled) throw RangeUnsupportedException("PDF streaming is off.")
        val locator = requireNotNull(document.sourceLocator)
        val edition = document.remoteEtag ?: throw RangeUnsupportedException("A verified download is required for this edition.")
        val remainingCache = (preferences.cacheBudget().maxBytes - cachedCloudSourceBytes()).coerceAtLeast(0)
        rangeCache.setDiskCapacity(minOf(DiskBlockRangeCache.DEFAULT_MAX_CACHE_BYTES, remainingCache))
        return PdfSourceOpener.openSeekableDescriptor(
            context = context,
            document = document,
            blockCache = rangeCache,
            fetcherProvider = {
                val upstream = googleDrive.rangeFetcher(locator, document.fileSizeBytes, edition)
                object : RemoteByteRangeFetcher by upstream {
                    override fun fetchRange(
                        startInclusive: Long,
                        endInclusive: Long,
                    ): ByteArray {
                        if (android.os.SystemClock.elapsedRealtime() >= rangeDeadline()) {
                            throw RangeUnsupportedException("PDF streaming exceeded the page time budget.")
                        }
                        return upstream.fetchRange(startInclusive, endInclusive)
                    }
                }
            },
        )
    }

    private fun buildRemoteFileName(document: LibraryDocument): String {
        val ext =
            when (document.mediaType) {
                "application/pdf" -> ".pdf"
                "application/epub+zip" -> ".epub"
                "application/vnd.openxmlformats-officedocument.wordprocessingml.document" -> ".docx"
                "text/markdown" -> ".md"
                "text/html" -> ".html"
                "application/x-fictionbuffer+xml", "application/x-fb2+xml" -> ".fb2"
                "application/vnd.comicbook+zip", "application/x-cbz" -> ".cbz"
                else -> ".txt"
            }
        val cleanBase =
            document.title
                .replace(Regex("[^A-Za-z0-9._ -]"), "_")
                .trim()
                .take(80)
                .ifBlank { document.id }
        return if (cleanBase.endsWith(ext, ignoreCase = true)) cleanBase else "$cleanBase$ext"
    }

    companion object {
        private val transferMutex = Mutex()
        private const val MAX_LEGACY_PARSE_BYTES = 64L * 1024 * 1024

        @Volatile var activeReaderIds: Set<String> = emptySet()
    }
}
