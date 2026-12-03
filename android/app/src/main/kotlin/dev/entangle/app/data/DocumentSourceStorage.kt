package dev.entangle.app.data

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import java.io.File
import java.io.InputStream
import java.security.MessageDigest

internal data class StoredDocumentResult(
    val file: File,
    val byteCount: Long,
    val sha256Hex: String,
)

/** Keys identify imports. A materialized source is available to the Android reader and local indexer. */
internal interface DocumentSourceStorage {
    suspend fun store(
        documentId: String,
        input: InputStream,
    ): File

    suspend fun storeWithDigest(
        documentId: String,
        input: InputStream,
    ): StoredDocumentResult {
        val file = store(documentId, input)
        return StoredDocumentResult(file, file.length(), sha256File(file))
    }

    fun fileFor(documentId: String): File

    fun remove(documentId: String)
}

internal class PrivateDocumentSourceStorage(
    private val directory: File,
) : DocumentSourceStorage {
    override suspend fun store(
        documentId: String,
        input: InputStream,
    ): File = storeWithDigest(documentId, input).file

    override suspend fun storeWithDigest(
        documentId: String,
        input: InputStream,
    ): StoredDocumentResult {
        val partial = File(directory, "$documentId.part")
        val destination = File(directory, documentId)
        try {
            directory.mkdirs()
            val digest = MessageDigest.getInstance("SHA-256")
            var totalBytes = 0L
            partial.outputStream().use { target ->
                val buffer = ByteArray(64 * 1024)
                while (true) {
                    currentCoroutineContext().ensureActive()
                    val read = input.read(buffer)
                    if (read < 0) break
                    digest.update(buffer, 0, read)
                    target.write(buffer, 0, read)
                    totalBytes += read
                }
            }
            require(partial.length() > 0) { "This document is empty." }
            check(partial.renameTo(destination)) { "Could not save the local document." }
            return StoredDocumentResult(
                file = destination,
                byteCount = totalBytes,
                sha256Hex = digest.digest().toHexString(),
            )
        } finally {
            partial.delete()
        }
    }

    override fun fileFor(documentId: String): File = File(directory, documentId)

    override fun remove(documentId: String) {
        File(directory, documentId).delete()
    }

    fun totalStoredBytes(): Long = directory.listFiles()?.filter { it.isFile && !it.name.endsWith(".part") }?.sumOf { it.length() } ?: 0L
}

internal class DocumentCoverCache(
    private val coversDir: File,
) {
    fun fileFor(documentId: String): File = File(coversDir, "$documentId.png")

    fun load(documentId: String): Bitmap? {
        val file = fileFor(documentId)
        if (!file.isFile) return null
        return runCatching { BitmapFactory.decodeFile(file.absolutePath) }.getOrNull()
    }

    fun save(
        documentId: String,
        bitmap: Bitmap,
    ) {
        runCatching {
            coversDir.mkdirs()
            val part = File(coversDir, "$documentId.png.part")
            val dest = fileFor(documentId)
            part.outputStream().use { out ->
                bitmap.compress(Bitmap.CompressFormat.PNG, 90, out)
            }
            if (!part.renameTo(dest)) {
                part.delete()
            }
        }
    }

    fun remove(documentId: String) {
        fileFor(documentId).delete()
    }
}

internal fun sha256File(file: File): String {
    val digest = MessageDigest.getInstance("SHA-256")
    val buffer = ByteArray(64 * 1024)
    file.inputStream().use { input ->
        while (true) {
            val read = input.read(buffer)
            if (read < 0) break
            digest.update(buffer, 0, read)
        }
    }
    return digest.digest().toHexString()
}

private fun ByteArray.toHexString(): String = joinToString("") { "%02x".format(it) }
