package dev.entangle.app.core

import dev.entangle.app.domain.SourcePassage
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch
import java.util.UUID

/** Passage lookup used when starting narration from a PDF. */
internal fun interface TtsPassageSource {
    suspend fun passages(documentId: String): List<SourcePassage>
}

/** Playback operations the start controller needs. */
internal interface TtsPlaybackSink {
    fun start(
        passages: List<SourcePassage>,
        index: Int,
        charOffset: Int,
        documentTitle: String,
    )

    fun speakSnippet(
        text: String,
        passageId: String,
        documentId: String,
        documentTitle: String,
    )

    fun seekToPassage(
        passageId: String,
        charOffset: Int,
    ): Boolean
}

/**
 * Chooses where narration starts and hands it to the playback sink.
 *
 * PDFs load their whole passage list asynchronously; reflow documents use the passages already in
 * state. The selected passage wins, then the current page/ordinal, then the first item.
 */
internal class TtsStartController(
    private val scope: CoroutineScope,
    private val source: TtsPassageSource,
    private val sink: TtsPlaybackSink,
    private val state: () -> AppState,
    private val onActivePassages: (List<SourcePassage>) -> Unit,
) {
    fun startFromPassage(passageId: String?) = start(passageId, charOffset = 0)

    fun startFromOffset(
        passageId: String,
        charOffset: Int,
    ) = start(passageId, charOffset)

    fun seek(
        passageId: String,
        charOffset: Int,
    ) {
        if (!sink.seekToPassage(passageId, charOffset)) start(passageId, charOffset)
    }

    fun speakSelectedText(text: String) {
        val document = state().selectedDocument ?: return
        val trimmed = text.trim()
        if (trimmed.isEmpty()) return
        sink.speakSnippet(trimmed, "sel:${UUID.randomUUID()}", document.id, document.title)
    }

    private fun start(
        passageId: String?,
        charOffset: Int,
    ) {
        val selected = state().selectedDocument
        if (selected != null && selected.mediaType == "application/pdf") {
            scope.launch {
                val all = source.passages(selected.id)
                if (all.isEmpty()) return@launch
                onActivePassages(all)
                val index =
                    passageId?.let { id -> all.indexOfFirst { it.id == id }.takeIf { it >= 0 } }
                        ?: all.indexOfFirst { it.pageNumber == selected.pageIndex + 1 }.takeIf { it >= 0 }
                        ?: all.indexOfFirst { (it.pageNumber ?: 1) >= selected.pageIndex + 1 }.takeIf { it >= 0 }
                        ?: all.lastIndex.coerceAtLeast(0)
                sink.start(all, index, charOffset, selected.title)
            }
            return
        }
        val passages = state().passages
        if (passages.isEmpty()) return
        onActivePassages(passages)
        val index =
            passageId?.let { id -> passages.indexOfFirst { it.id == id }.takeIf { it >= 0 } }
                ?: selected?.let { document ->
                    passages
                        .indexOfFirst {
                            if (document.mediaType == "application/pdf") {
                                it.pageNumber == document.pageIndex + 1
                            } else {
                                it.ordinal == document.pageIndex
                            }
                        }.takeIf { it >= 0 }
                }
                ?: 0
        sink.start(passages, index, charOffset, selected?.title.orEmpty())
    }
}
