package dev.entangle.app.core

import dev.entangle.app.domain.BottomReaderState

/**
 * Tracks the currently open bottom reader: its telemetry attribution and how long it stayed open.
 *
 * Extracted from two loose ViewModel fields so the dwell accounting is testable.
 */
internal class BottomReaderSession(
    private val now: () -> Long,
    private val onClosed: (openedPassage: dev.entangle.app.domain.SourcePassage?, dwellMs: Long) -> Unit,
) {
    var attribution: BottomReaderAttribution? = null
        private set

    private var openedAtMs = 0L

    fun opened(attribution: BottomReaderAttribution) {
        this.attribution = attribution
        openedAtMs = attribution.startedMs
    }

    /** Reports dwell time once per opening and resets the session. */
    fun closed(reader: BottomReaderState?) {
        if (openedAtMs <= 0L) return
        onClosed(
            reader?.currentPassage ?: reader?.openedPassage,
            (now() - openedAtMs).coerceAtLeast(0L),
        )
        openedAtMs = 0L
    }
}
