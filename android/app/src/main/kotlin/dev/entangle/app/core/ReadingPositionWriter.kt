package dev.entangle.app.core

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/**
 * Serializes reading-position writes.
 *
 * Page turns and scroll saves can arrive faster than SQLite commits; one mutex keeps the last
 * write from racing an earlier one on another thread.
 */
internal class ReadingPositionWriter(
    private val scope: CoroutineScope,
    private val persist: suspend (documentId: String, pageIndex: Int, scrollOffset: Int) -> Unit,
) {
    private val mutex = Mutex()

    fun save(
        documentId: String,
        pageIndex: Int,
        scrollOffset: Int,
    ) {
        scope.launch {
            mutex.withLock { persist(documentId, pageIndex, scrollOffset) }
        }
    }
}
