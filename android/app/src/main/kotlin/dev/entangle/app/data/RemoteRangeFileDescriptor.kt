package dev.entangle.app.data

import android.content.Context
import android.os.Handler
import android.os.HandlerThread
import android.os.ParcelFileDescriptor
import android.os.ProxyFileDescriptorCallback
import android.os.storage.StorageManager
import android.system.ErrnoException
import android.system.OsConstants
import dev.entangle.app.domain.LibraryDocument
import java.io.File
import java.io.IOException
import java.io.RandomAccessFile

internal class RangeUnsupportedException(
    message: String,
) : IOException(message)

internal interface RemoteByteRangeFetcher {
    fun fetchRange(
        startInclusive: Long,
        endInclusive: Long,
    ): ByteArray

    fun contentLength(): Long?
}

/**
 * Disk-backed sparse block cache for HTTP Range reads.
 * Keeps PDF header, cross-reference tables, and font blocks warm across page jumps.
 */
internal class DiskBlockRangeCache(
    private val rootDir: File,
    val blockSizeBytes: Int = DEFAULT_BLOCK_SIZE_BYTES,
    private val maxTotalBytes: Long = DEFAULT_MAX_CACHE_BYTES,
    private val maxMemoryBytes: Long = DEFAULT_MAX_MEMORY_BYTES,
) {
    private val lock = Any()
    private val memoryCache =
        object : LinkedHashMap<String, ByteArray>(32, 0.75f, true) {}
    private var currentMemoryBytes: Long = 0L

    fun read(
        documentId: String,
        offset: Long,
        size: Int,
        totalSize: Long,
        destination: ByteArray,
        fetcher: RemoteByteRangeFetcher,
    ): Int {
        if (offset < 0L || size <= 0 || totalSize <= 0L || offset >= totalSize) return 0
        val bytesToRead = minOf(size.toLong(), totalSize - offset).toInt().coerceAtMost(destination.size)
        var written = 0
        while (written < bytesToRead) {
            val pos = offset + written
            val blockIndex = pos / blockSizeBytes
            val blockOffset = (pos % blockSizeBytes).toInt()
            val blockStart = blockIndex * blockSizeBytes
            val blockEndInclusive = minOf(blockStart + blockSizeBytes - 1L, totalSize - 1L)
            val expectedLen = (blockEndInclusive - blockStart + 1L).toInt()

            val blockBytes = loadOrFetchBlock(documentId, blockIndex, blockStart, blockEndInclusive, expectedLen, fetcher)
            val available = (blockBytes.size - blockOffset).coerceAtLeast(0)
            if (available == 0) break
            val copyCount = minOf(available, bytesToRead - written)
            System.arraycopy(blockBytes, blockOffset, destination, written, copyCount)
            written += copyCount
        }
        return written
    }

    fun clearDocument(documentId: String) {
        synchronized(lock) {
            val prefix = "$documentId/"
            val iterator = memoryCache.entries.iterator()
            while (iterator.hasNext()) {
                val entry = iterator.next()
                if (entry.key.startsWith(prefix)) {
                    currentMemoryBytes -= entry.value.size
                    iterator.remove()
                }
            }
            File(rootDir, documentId).deleteRecursively()
        }
    }

    fun totalBytes(): Long {
        synchronized(lock) {
            return rootDir.walkTopDown().filter { it.isFile && !it.name.endsWith(".part") }.sumOf { it.length() }
        }
    }

    private fun putMemoryLocked(
        cacheKey: String,
        bytes: ByteArray,
    ) {
        if (maxMemoryBytes <= 0L || bytes.size > maxMemoryBytes) return
        val existing = memoryCache.remove(cacheKey)
        if (existing != null) currentMemoryBytes -= existing.size
        memoryCache[cacheKey] = bytes
        currentMemoryBytes += bytes.size
        val iterator = memoryCache.entries.iterator()
        while (currentMemoryBytes > maxMemoryBytes && iterator.hasNext()) {
            val evicted = iterator.next()
            currentMemoryBytes -= evicted.value.size
            iterator.remove()
        }
    }

    private fun loadOrFetchBlock(
        documentId: String,
        blockIndex: Long,
        blockStart: Long,
        blockEndInclusive: Long,
        expectedLen: Int,
        fetcher: RemoteByteRangeFetcher,
    ): ByteArray {
        val fileName = "blk_$blockIndex.bin"
        val cacheKey = "$documentId/$fileName"
        synchronized(lock) {
            memoryCache[cacheKey]?.takeIf { it.size == expectedLen }?.let { return it }
        }
        val docDir = File(rootDir, documentId)
        val blockFile = File(docDir, fileName)
        synchronized(lock) {
            if (blockFile.isFile && blockFile.length() == expectedLen.toLong()) {
                blockFile.setLastModified(System.currentTimeMillis())
                val bytes = blockFile.readBytes()
                putMemoryLocked(cacheKey, bytes)
                return bytes
            }
        }
        val fetched = fetcher.fetchRange(blockStart, blockEndInclusive)
        if (fetched.isEmpty()) {
            throw IOException("Empty range response for bytes $blockStart-$blockEndInclusive")
        }
        synchronized(lock) {
            docDir.mkdirs()
            val part = File(docDir, "$fileName.part")
            part.writeBytes(fetched)
            if (!part.renameTo(blockFile)) {
                part.delete()
            }
            putMemoryLocked(cacheKey, fetched)
            trimIfNeededLocked()
        }
        return fetched
    }

    private fun trimIfNeededLocked() {
        val files =
            rootDir
                .walkTopDown()
                .filter { it.isFile && !it.name.endsWith(".part") }
                .sortedBy { it.lastModified() }
                .toList()
        var currentTotal = files.sumOf { it.length() }
        for (file in files) {
            if (currentTotal <= maxTotalBytes) break
            val len = file.length()
            if (file.delete()) {
                currentTotal -= len
                val docId = file.parentFile?.name
                if (docId != null) {
                    memoryCache.remove("$docId/${file.name}")?.let { evicted ->
                        currentMemoryBytes -= evicted.size
                    }
                }
            }
        }
    }

    companion object {
        const val DEFAULT_BLOCK_SIZE_BYTES: Int = 512 * 1024
        const val DEFAULT_MAX_CACHE_BYTES: Long = 64L * 1024L * 1024L
        const val DEFAULT_MAX_MEMORY_BYTES: Long = 8L * 1024L * 1024L
    }
}

internal class RemoteRangeProxyCallback(
    private val documentId: String,
    private val totalSize: Long,
    private val blockCache: DiskBlockRangeCache,
    private val fetcher: RemoteByteRangeFetcher,
) : ProxyFileDescriptorCallback() {
    override fun onGetSize(): Long = totalSize

    override fun onRead(
        offset: Long,
        size: Int,
        data: ByteArray,
    ): Int =
        try {
            blockCache.read(documentId, offset, size, totalSize, data, fetcher)
        } catch (error: RangeUnsupportedException) {
            PdfSourceOpener.markRangeUnsupported(documentId)
            throw ErrnoException("onRead", OsConstants.EIO, error)
        } catch (error: Exception) {
            throw ErrnoException("onRead", OsConstants.EIO, error)
        }

    override fun onRelease() = Unit
}

internal object PdfSourceOpener {
    private val proxyThread: HandlerThread by lazy {
        HandlerThread("entangle-range-proxy").apply { start() }
    }
    private val proxyHandler: Handler by lazy { Handler(proxyThread.looper) }
    private val rangeUnsupportedDocIds = java.util.Collections.synchronizedSet(mutableSetOf<String>())

    fun markRangeUnsupported(documentId: String) {
        rangeUnsupportedDocIds.add(documentId)
    }

    fun consumeRangeUnsupported(documentId: String): Boolean = rangeUnsupportedDocIds.remove(documentId)

    fun openSeekableDescriptor(
        context: Context,
        document: LibraryDocument,
        blockCache: DiskBlockRangeCache,
        fetcherProvider: ((LibraryDocument) -> RemoteByteRangeFetcher?)?,
    ): ParcelFileDescriptor {
        rangeUnsupportedDocIds.remove(document.id)
        val localFile = File(document.localPath)
        if (localFile.isFile && localFile.length() > 0L) {
            return ParcelFileDescriptor.open(localFile, ParcelFileDescriptor.MODE_READ_ONLY)
        }
        val fetcher =
            fetcherProvider?.invoke(document)
                ?: throw IOException("This document is not cached locally and has no active remote source.")
        val totalSize =
            document.fileSizeBytes.takeIf { it > 0L }
                ?: fetcher.contentLength()
                ?: throw IOException("Remote file size is unavailable for range streaming.")
        val storageManager =
            context.getSystemService(Context.STORAGE_SERVICE) as? StorageManager
                ?: throw IOException("Android StorageManager is unavailable.")
        val callback =
            RemoteRangeProxyCallback(
                documentId = document.id,
                totalSize = totalSize,
                blockCache = blockCache,
                fetcher = fetcher,
            )
        return storageManager.openProxyFileDescriptor(
            ParcelFileDescriptor.MODE_READ_ONLY,
            callback,
            proxyHandler,
        )
    }

    /** Utility for unit/integration tests wrapping a local file via RandomAccessFile. */
    fun localFileFetcher(file: File): RemoteByteRangeFetcher =
        object : RemoteByteRangeFetcher {
            override fun fetchRange(
                startInclusive: Long,
                endInclusive: Long,
            ): ByteArray {
                val len = (endInclusive - startInclusive + 1L).toInt().coerceAtLeast(0)
                val out = ByteArray(len)
                RandomAccessFile(file, "r").use { raf ->
                    raf.seek(startInclusive)
                    var readTotal = 0
                    while (readTotal < len) {
                        val read = raf.read(out, readTotal, len - readTotal)
                        if (read < 0) break
                        readTotal += read
                    }
                    return if (readTotal == len) out else out.copyOf(readTotal)
                }
            }

            override fun contentLength(): Long = file.length()
        }
}
