package dev.entangle.app.core

import androidx.annotation.StringRes
import dev.entangle.app.R
import dev.entangle.app.domain.BottomReaderState
import dev.entangle.app.domain.LibraryDocument
import dev.entangle.app.domain.SourcePassage
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch

/** Library reads needed to load the bottom reader's passage window. */
internal interface BottomReaderContentSource {
    suspend fun findDocument(documentId: String): LibraryDocument?

    suspend fun indexedPdfPageCount(documentId: String): Int

    suspend fun passages(
        documentId: String,
        pageNumber: Int,
    ): List<SourcePassage>

    suspend fun passageRange(
        documentId: String,
        start: Int,
        count: Int,
    ): List<SourcePassage>
}

/** Result of one bottom-reader content load, including telemetry fields. */
internal data class BottomReaderLoad(
    val sessionId: String,
    val anchor: SourcePassage,
    val document: LibraryDocument?,
    val success: Boolean,
    val durationMs: Double,
    val pageNumber: Int?,
    val failureCategory: String?,
    @param:StringRes val errorRes: Int?,
    val passages: List<SourcePassage>,
    val currentIndex: Int,
    val indexedPdfPageCount: Int,
)

/**
 * Loads the passage window shown by the bottom reader.
 *
 * Owns the loading job (a new load cancels the previous one) and resolves the document, the
 * PDF/page window or the rolling text window. The ViewModel only applies the result and emits
 * telemetry, which makes this class testable with a fake source.
 */
internal class BottomReaderContentLoader(
    private val scope: CoroutineScope,
    private val source: BottomReaderContentSource,
    private val now: () -> Long,
    private val classifyError: (Throwable) -> String,
    private val onLoaded: (BottomReaderLoad) -> Unit,
) {
    private var job: Job? = null

    fun load(reader: BottomReaderState) {
        val anchor = reader.openedPassage ?: return
        job?.cancel()
        job =
            scope.launch {
                val startedMs = now()
                try {
                    val document = reader.document ?: source.findDocument(anchor.documentId)
                    if (document == null) {
                        onLoaded(failure(reader, anchor, null, startedMs, "document_missing", R.string.book_missing))
                        return@launch
                    }
                    val pageCount = if (document.isPdf) source.indexedPdfPageCount(document.id) else 0
                    val passages =
                        (
                            if (document.isPdf) {
                                source.passages(document.id, reader.pdfPageIndex + 1)
                            } else {
                                val start = ((reader.currentIndex / PAGE_BATCH) - 1).coerceAtLeast(0) * PAGE_BATCH
                                source.passageRange(document.id, start, WINDOW_PASSAGES)
                            }
                        ).filter { it.editionId == anchor.editionId }
                    val first = if (document.isPdf) passages.indexOfFirst { it.id == anchor.id }.coerceAtLeast(0) else reader.currentIndex
                    onLoaded(
                        BottomReaderLoad(
                            sessionId = reader.sessionId,
                            anchor = anchor,
                            document = document,
                            success = true,
                            durationMs = (now() - startedMs).toDouble(),
                            pageNumber = passagePageNumber(anchor, reader.pdfPageIndex),
                            failureCategory = null,
                            errorRes = null,
                            passages =
                                if (passages.isEmpty() && anchor.pageNumber == reader.pdfPageIndex + 1) {
                                    listOf(anchor)
                                } else {
                                    passages
                                },
                            currentIndex = if (document.isPdf) first else reader.currentIndex,
                            indexedPdfPageCount = pageCount,
                        ),
                    )
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (error: Exception) {
                    onLoaded(
                        failure(
                            reader,
                            anchor,
                            reader.document,
                            startedMs,
                            classifyError(error),
                            R.string.book_text_load_failed,
                        ),
                    )
                }
            }
    }

    fun cancel() {
        job?.cancel()
        job = null
    }

    private fun failure(
        reader: BottomReaderState,
        anchor: SourcePassage,
        document: LibraryDocument?,
        startedMs: Long,
        category: String,
        @StringRes errorRes: Int,
    ) = BottomReaderLoad(
        sessionId = reader.sessionId,
        anchor = anchor,
        document = document,
        success = false,
        durationMs = (now() - startedMs).toDouble(),
        pageNumber = passagePageNumber(anchor, reader.pdfPageIndex),
        failureCategory = category,
        errorRes = errorRes,
        passages = emptyList(),
        currentIndex = reader.currentIndex,
        indexedPdfPageCount = reader.indexedPdfPageCount,
    )

    private fun passagePageNumber(
        anchor: SourcePassage,
        pdfPageIndex: Int,
    ): Int = anchor.pageNumber ?: (pdfPageIndex + 1)

    companion object {
        const val PAGE_BATCH: Int = 16
        const val WINDOW_PASSAGES: Int = 48
    }
}
