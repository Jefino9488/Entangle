package dev.entangle.app.core

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

/**
 * Attributes foreground reader time to the document being read.
 *
 * Time is recorded only while the app is in the foreground, a reader session is active and a
 * document is open. Elapsed time is flushed on every state transition (background, session end,
 * document switch) and periodically, so a process kill loses at most one heartbeat.
 *
 * Extracted from `EntangleViewModel` so the accounting rules are unit-testable with a fake clock.
 */
internal class ReadingSessionClock(
    private val scope: CoroutineScope,
    private val now: () -> Long,
    private val currentDocument: () -> Pair<String?, String?>,
    private val onElapsed: (documentId: String?, documentTitle: String?, elapsedMs: Long) -> Unit,
    private val heartbeatIntervalMs: Long = DEFAULT_HEARTBEAT_MS,
) {
    private var foreground = false
    private var sessionActive = false
    private var startedAt = 0L
    private var documentId: String? = null
    private var documentTitle: String? = null
    private var heartbeat: Job? = null

    /** Returns true when the value actually changed. */
    fun setForeground(value: Boolean): Boolean {
        if (foreground == value) return false
        foreground = value
        if (value) {
            sync()
        } else {
            flush()
            sync()
        }
        return true
    }

    /** Returns true when the value actually changed. */
    fun setSessionActive(value: Boolean): Boolean {
        if (sessionActive == value) return false
        flush()
        sessionActive = value
        sync()
        return true
    }

    /** Recomputes the clock after the reader switched documents or panels. */
    fun sync() {
        val (id, title) = currentDocument()
        if (id != documentId) flush()
        if (foreground && sessionActive && id != null) {
            documentId = id
            documentTitle = title
            if (startedAt == 0L) startedAt = now()
            if (heartbeat?.isActive != true) {
                heartbeat =
                    scope.launch {
                        while (isActive && foreground && sessionActive) {
                            delay(heartbeatIntervalMs)
                            flush()
                        }
                    }
            }
        } else {
            heartbeat?.cancel()
            heartbeat = null
            startedAt = 0L
            documentId = id
            documentTitle = title
        }
    }

    fun flush() {
        if (startedAt <= 0L) return
        val current = now()
        val delta = (current - startedAt).coerceAtLeast(0L)
        startedAt = if (foreground && sessionActive && documentId != null) current else 0L
        if (delta >= MIN_RECORDED_MS) {
            onElapsed(documentId, documentTitle, delta)
        }
    }

    /** Stops the heartbeat and records the final interval. */
    fun shutdown() {
        heartbeat?.cancel()
        heartbeat = null
        flush()
    }

    companion object {
        const val DEFAULT_HEARTBEAT_MS: Long = 15_000L
        const val MIN_RECORDED_MS: Long = 1_000L
    }
}
