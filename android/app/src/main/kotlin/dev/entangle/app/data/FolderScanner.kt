package dev.entangle.app.data

import android.content.Context
import android.net.Uri
import android.provider.DocumentsContract
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive

internal data class ScannedBookFile(
    val uri: Uri,
    val displayName: String,
    val sizeBytes: Long,
    val mediaType: String,
) {
    val dedupKey: String get() = "$displayName:$sizeBytes"
}

internal object FolderScanner {
    fun folderLabel(treeUri: Uri): String {
        val docId = runCatching { DocumentsContract.getTreeDocumentId(treeUri) }.getOrNull().orEmpty()
        val afterColon = docId.substringAfter(':', docId).trim('/')
        return afterColon.substringAfterLast('/').ifBlank { afterColon.ifBlank { "Book folder" } }
    }

    suspend fun scanTree(
        context: Context,
        treeUri: Uri,
        maxFiles: Int = 500,
    ): List<ScannedBookFile> {
        val resolver = context.contentResolver
        val rootId = runCatching { DocumentsContract.getTreeDocumentId(treeUri) }.getOrNull() ?: return emptyList()
        val pendingDirs = ArrayDeque<String>().apply { add(rootId) }
        val visited = mutableSetOf<String>()
        val results = mutableListOf<ScannedBookFile>()
        val projection =
            arrayOf(
                DocumentsContract.Document.COLUMN_DOCUMENT_ID,
                DocumentsContract.Document.COLUMN_DISPLAY_NAME,
                DocumentsContract.Document.COLUMN_MIME_TYPE,
                DocumentsContract.Document.COLUMN_SIZE,
            )

        while (pendingDirs.isNotEmpty() && results.size < maxFiles) {
            currentCoroutineContext().ensureActive()
            val dirId = pendingDirs.removeFirst()
            if (!visited.add(dirId)) continue
            val childrenUri = DocumentsContract.buildChildDocumentsUriUsingTree(treeUri, dirId)
            runCatching {
                resolver.query(childrenUri, projection, null, null, null)?.use { cursor ->
                    val idIdx = cursor.getColumnIndex(DocumentsContract.Document.COLUMN_DOCUMENT_ID)
                    val nameIdx = cursor.getColumnIndex(DocumentsContract.Document.COLUMN_DISPLAY_NAME)
                    val mimeIdx = cursor.getColumnIndex(DocumentsContract.Document.COLUMN_MIME_TYPE)
                    val sizeIdx = cursor.getColumnIndex(DocumentsContract.Document.COLUMN_SIZE)
                    while (cursor.moveToNext() && results.size < maxFiles) {
                        val docId = if (idIdx >= 0) cursor.getString(idIdx) else continue
                        val name = if (nameIdx >= 0) cursor.getString(nameIdx).orEmpty() else ""
                        val mime = if (mimeIdx >= 0) cursor.getString(mimeIdx).orEmpty() else ""
                        val size = if (sizeIdx >= 0) cursor.getLong(sizeIdx) else 0L
                        if (name.startsWith(".")) continue
                        if (mime == DocumentsContract.Document.MIME_TYPE_DIR) {
                            pendingDirs.addLast(docId)
                        } else {
                            val type = LocalLibraryRepository.documentTypeForName(name)
                            if (type != null && size >= 0L) {
                                val docUri = DocumentsContract.buildDocumentUriUsingTree(treeUri, docId)
                                results.add(ScannedBookFile(docUri, name, size, type))
                            }
                        }
                    }
                }
            }
        }
        return results
    }
}
