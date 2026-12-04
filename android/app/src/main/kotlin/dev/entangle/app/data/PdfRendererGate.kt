package dev.entangle.app.data

import kotlinx.coroutines.delay
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.util.concurrent.atomic.AtomicInteger

/**
 * Coordinates access to Android's process-wide PdfProcessor lock so background indexing never starves
 * active reader page rendering, word lookup, or passage bounds extraction.
 */
internal object PdfRendererGate {
    private val rendererMutex = Mutex()
    private val waitingReaders = AtomicInteger(0)

    fun isReaderWaiting(): Boolean = waitingReaders.get() > 0

    suspend fun <T> withReaderPriority(block: suspend () -> T): T {
        waitingReaders.incrementAndGet()
        return try {
            rendererMutex.withLock { block() }
        } finally {
            waitingReaders.decrementAndGet()
        }
    }

    suspend fun <T> withBackgroundLock(block: suspend () -> T): T {
        while (waitingReaders.get() > 0) {
            delay(25)
        }
        return rendererMutex.withLock { block() }
    }
}
