package dev.entangle.app.core

import dev.entangle.app.domain.BottomReaderDetent
import dev.entangle.app.domain.BottomReaderState
import dev.entangle.app.domain.ReferencePanelState
import dev.entangle.app.domain.SourcePassage

/** Builds the initial bottom-reader state from a passage and an optional saved snapshot. */
internal object BottomReaderFactory {
    fun create(
        passage: SourcePassage,
        returnPanel: ReferencePanelState?,
        snapshot: BottomReaderSnapshot?,
        newSessionId: () -> String,
    ): BottomReaderState =
        BottomReaderState(
            document = null,
            passages = listOf(passage),
            currentIndex = snapshot?.index ?: passage.ordinal,
            detent = snapshot?.detent?.let(::detent) ?: BottomReaderDetent.HALF,
            loading = true,
            returnPanel = returnPanel,
            openedPassage = passage,
            pdfPageIndex = snapshot?.page ?: ((passage.pageNumber ?: 1) - 1).coerceAtLeast(0),
            sessionId = snapshot?.sessionId ?: newSessionId(),
        )

    private fun detent(name: String): BottomReaderDetent? = BottomReaderDetent.entries.firstOrNull { it.name == name }
}
