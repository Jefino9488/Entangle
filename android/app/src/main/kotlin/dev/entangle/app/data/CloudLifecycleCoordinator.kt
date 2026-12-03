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
import uniffi.entangle_android.VaultRestoreReportRecord
import java.io.File
import java.io.IOException
import java.util.UUID

internal data class VaultSyncResult(
    val uploadedDocuments: Int = 0,
    val artifactsUploaded: Int = 0,
    val message: String,
)

internal class CloudLifecycleCoordinator(
    private val context: Context,
    private val engine: Engine,
    private val sourceStorage: DocumentSourceStorage,
    val coverCache: DocumentCoverCache,
    val rangeCache: DiskBlockRangeCache,
    val preferences: CloudPreferences,
) {
    val googleDrive = GoogleDriveClient(preferences)
    val s3Client = S3Client { preferences.s3Config() }
    val webDavClient = WebDavClient { preferences.webDavConfig() }

    private val transferMutex = Mutex()

    fun clientFor(provider: String): RemoteSourceClient? =
        when (provider) {
            "google_drive" -> googleDrive
            "s3" -> s3Client
            "webdav" -> webDavClient
            else -> null
        }

    fun vaultClientFor(target: String): VaultObjectStorageClient? =
        when (target) {
            "s3" -> s3Client
            "webdav" -> webDavClient
            else -> null
        }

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
        providerId: String,
        evictAfterUpload: Boolean = false,
    ): LibraryDocument =
        withContext(Dispatchers.IO) {
            val client =
                clientFor(providerId)
                    ?: throw IllegalArgumentException("Unsupported cloud storage provider: $providerId")
            val localFile = File(document.localPath)
            require(localFile.isFile) { "Download or cache this book locally before uploading it." }

            ensureCoverThumbnail(document)
            val hash = document.contentHash?.takeIf { it.isNotBlank() } ?: sha256File(localFile)
            val remoteName = buildRemoteFileName(document)
            val uploaded = client.uploadFile(remoteName, localFile, document.mediaType)

            engine.setDocumentSource(
                documentId = document.id,
                sourceProvider = providerId,
                sourceLocator = uploaded.locator,
                remoteEtag = uploaded.etag,
                contentHash = hash,
                fileSizeBytes = (uploaded.sizeBytes.takeIf { it > 0L } ?: localFile.length()).toULong(),
            )

            if (evictAfterUpload && document.isIndexed) {
                localFile.delete()
                rangeCache.clearDocument(document.id)
                engine.setDocumentCached(document.id, null, false, uploaded.sizeBytes.toULong())
            } else {
                evictLruCacheIfNeeded(activeDocumentId = document.id)
            }

            engine.documents().first { it.id == document.id }.toDomain()
        }

    suspend fun offloadLocalCopy(document: LibraryDocument): LibraryDocument =
        withContext(Dispatchers.IO) {
            require(document.isAvailableRemotely) { "Upload this book to cloud storage before removing its local copy." }
            require(document.isIndexed) { "Finish indexing this book before offloading its local copy." }
            ensureCoverThumbnail(document)
            File(document.localPath).delete()
            rangeCache.clearDocument(document.id)
            engine.setDocumentCached(document.id, null, false, document.fileSizeBytes.takeIf { it > 0L }?.toULong())
            engine.documents().first { it.id == document.id }.toDomain()
        }

    suspend fun hydrateToLocalCache(document: LibraryDocument): LibraryDocument =
        transferMutex.withLock {
            withContext(Dispatchers.IO) {
                val existing = File(document.localPath)
                if (document.cachedLocally && existing.isFile && existing.length() > 0L) {
                    engine.touchDocumentAccess(document.id)
                    return@withContext engine.documents().first { it.id == document.id }.toDomain()
                }
                val locator =
                    document.sourceLocator?.takeIf { it.isNotBlank() }
                        ?: throw IOException("No remote file location is recorded for '${document.title}'.")
                val client =
                    clientFor(document.sourceProvider)
                        ?: throw IOException("Remote provider '${document.sourceProvider}' is not configured.")
                val dest = sourceStorage.fileFor(document.id)
                client.downloadFile(locator, dest)
                engine.setDocumentCached(document.id, dest.absolutePath, true, dest.length().toULong())
                val updated = engine.documents().first { it.id == document.id }.toDomain()
                ensureCoverThumbnail(updated)
                evictLruCacheIfNeeded(activeDocumentId = updated.id)
                updated
            }
        }

    suspend fun registerRemoteAndDownload(
        entry: RemoteCatalogEntry,
        mediaType: String,
        skipIndexing: Boolean = false,
    ): LibraryDocument =
        withContext(Dispatchers.IO) {
            val id = UUID.randomUUID().toString()
            val dest = sourceStorage.fileFor(id)
            val client =
                clientFor(entry.provider)
                    ?: throw IOException("Provider '${entry.provider}' is not available.")
            client.downloadFile(entry.locator, dest)
            val hash = sha256File(dest)
            engine.registerRemoteDocument(
                id = id,
                title = entry.name,
                localCachePath = dest.absolutePath,
                mediaType = mediaType,
                sourceProvider = entry.provider,
                sourceLocator = entry.locator,
                remoteEtag = entry.etag,
                contentHash = hash,
                fileSizeBytes = dest.length().toULong(),
                cachedLocally = true,
                skipIndexing = skipIndexing,
            )
            val doc = engine.documents().first { it.id == id }.toDomain()
            ensureCoverThumbnail(doc)
            evictLruCacheIfNeeded(activeDocumentId = doc.id)
            doc
        }

    suspend fun evictLruCacheIfNeeded(activeDocumentId: String? = null): Int =
        withContext(Dispatchers.IO) {
            val budget = preferences.cacheBudget()
            if (budget == CacheBudgetOption.UNLIMITED) return@withContext 0
            val evictable = engine.evictableCachedDocuments().map { it.toDomain() }
            var totalBytes =
                evictable.sumOf { doc ->
                    val f = File(doc.localPath)
                    if (f.isFile) f.length() else doc.fileSizeBytes
                }
            var evicted = 0
            for (doc in evictable) {
                if (totalBytes <= budget.maxBytes) break
                if (doc.id == activeDocumentId) continue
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

    fun openSeekablePdfDescriptor(document: LibraryDocument): ParcelFileDescriptor {
        runCatching { engine.touchDocumentAccess(document.id) }
        val localFile = File(document.localPath)
        if (localFile.isFile && localFile.length() > 0L) {
            return ParcelFileDescriptor.open(localFile, ParcelFileDescriptor.MODE_READ_ONLY)
        }
        val streamingEnabled = preferences.summary().remotePdfStreamingEnabled
        if (!streamingEnabled || !document.isAvailableRemotely) {
            throw IOException("This PDF is not cached locally. Download it first or enable remote streaming.")
        }
        return PdfSourceOpener.openSeekableDescriptor(
            context = context,
            document = document,
            blockCache = rangeCache,
            fetcherProvider = { doc ->
                val locator = doc.sourceLocator ?: return@openSeekableDescriptor null
                clientFor(doc.sourceProvider)?.rangeFetcher(
                    locator,
                    doc.fileSizeBytes.takeIf { it > 0L },
                )
            },
        )
    }

    suspend fun backupEncryptedVault(
        targetProvider: String,
        passphrase: String,
        includeExtractionArtifacts: Boolean = true,
    ): VaultSyncResult =
        withContext(Dispatchers.IO) {
            val client =
                vaultClientFor(targetProvider)
                    ?: throw IllegalArgumentException(
                        "Encrypted Knowledge Vault backups use S3-compatible or WebDAV storage (Google Drive is for user books only).",
                    )
            val vaultJson = engine.exportUserVaultJson()
            val encryptedVault = CloudVaultCrypto.encryptJson(vaultJson, passphrase)
            client.putBytes(VAULT_OBJECT_PATH, encryptedVault, "application/octet-stream")

            var artifactsUploaded = 0
            if (includeExtractionArtifacts) {
                val readyDocs = engine.documents().map { it.toDomain() }.filter { it.isIndexed && it.indexedPassages > 0 }
                for (doc in readyDocs) {
                    val key = artifactObjectPath(doc.contentHash ?: doc.id)
                    if (!client.exists(key)) {
                        val artifactJson = engine.exportExtractionArtifact(doc.id)
                        val encryptedArtifact = CloudVaultCrypto.encryptJson(artifactJson, passphrase)
                        client.putBytes(key, encryptedArtifact, "application/octet-stream")
                        artifactsUploaded++
                    }
                }
            }
            val now =
                java.time.Instant
                    .now()
                    .toString()
            preferences.saveVaultOptions(targetProvider, passphrase)
            preferences.markVaultBackedUp(now)
            VaultSyncResult(
                artifactsUploaded = artifactsUploaded,
                message = "Encrypted vault backed up ($artifactsUploaded extraction artifacts uploaded).",
            )
        }

    suspend fun restoreEncryptedVault(
        targetProvider: String,
        passphrase: String,
    ): VaultRestoreReportRecord =
        withContext(Dispatchers.IO) {
            val client =
                vaultClientFor(targetProvider)
                    ?: throw IllegalArgumentException("Select S3-compatible or WebDAV storage to restore your Vault.")
            val encrypted = client.getBytes(VAULT_OBJECT_PATH)
            val vaultJson = CloudVaultCrypto.decryptJson(encrypted, passphrase)
            val cachePrefix = sourceStorage.fileFor("placeholder").parentFile?.absolutePath ?: context.noBackupFilesDir.absolutePath
            val report = engine.importUserVaultJson(vaultJson, cachePrefix)

            // Fetch encrypted extraction artifacts for remote books that are not yet indexed locally.
            val docs = engine.documents().map { it.toDomain() }
            for (doc in docs) {
                if (doc.indexedPassages == 0 && doc.isAvailableRemotely) {
                    val key = artifactObjectPath(doc.contentHash ?: doc.id)
                    if (runCatching { client.exists(key) }.getOrDefault(false)) {
                        runCatching {
                            val artEncrypted = client.getBytes(key)
                            val artJson = CloudVaultCrypto.decryptJson(artEncrypted, passphrase)
                            engine.importExtractionArtifact(
                                artifactJson = artJson,
                                localCachePath = sourceStorage.fileFor(doc.id).absolutePath,
                                sourceProvider = doc.sourceProvider,
                                sourceLocator = doc.sourceLocator,
                                remoteEtag = doc.remoteEtag,
                            )
                        }
                    }
                }
            }
            preferences.saveVaultOptions(targetProvider, passphrase)
            report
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
        const val VAULT_OBJECT_PATH = "vault/entangle-vault.enc"

        fun artifactObjectPath(hashOrId: String): String = "artifacts/$hashOrId.entangle-art"
    }
}
