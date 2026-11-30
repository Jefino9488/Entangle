package dev.entangle.app.data

import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import java.io.File
import java.io.InputStream

/** Keys identify imports. A materialized source is available to the Android reader and local indexer. */
internal interface DocumentSourceStorage {
    suspend fun store(
        documentId: String,
        input: InputStream,
    ): File

    fun remove(documentId: String)
}

internal class PrivateDocumentSourceStorage(
    private val directory: File,
) : DocumentSourceStorage {
    override suspend fun store(
        documentId: String,
        input: InputStream,
    ): File {
        val partial = File(directory, "$documentId.part")
        val destination = File(directory, documentId)
        try {
            directory.mkdirs()
            partial.outputStream().use { target ->
                val buffer = ByteArray(64 * 1024)
                while (true) {
                    currentCoroutineContext().ensureActive()
                    val read = input.read(buffer)
                    if (read < 0) break
                    target.write(buffer, 0, read)
                }
            }
            require(partial.length() > 0) { "This document is empty." }
            check(partial.renameTo(destination)) { "Could not save the local document." }
            return destination
        } finally {
            partial.delete()
        }
    }

    override fun remove(documentId: String) {
        File(directory, documentId).delete()
    }
}
