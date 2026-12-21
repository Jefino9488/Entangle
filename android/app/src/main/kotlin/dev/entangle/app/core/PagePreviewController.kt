package dev.entangle.app.core

import android.graphics.Bitmap
import dev.entangle.app.data.DocumentPreview
import dev.entangle.app.data.ReaderPageCache
import dev.entangle.app.domain.LibraryDocument
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch

/** Page rendering needed by [PagePreviewController]. */
internal interface PagePreviewSource {
    suspend fun load(
        document: LibraryDocument,
        pageIndex: Int,
        targetWidth: Int,
        allowDownload: Boolean,
        onDownloading: () -> Unit,
    ): DocumentPreview

    fun localPdfCacheBytes(): Long
}

/**
 * Loads the primary reader page into state, reusing the sliding page cache.
 *
 * Owns its job so a new page cancels the previous load, drops results for a page the reader has
 * left, and reports timing through callbacks so telemetry stays in the ViewModel.
 */
internal class PagePreviewController(
    private val scope: CoroutineScope,
    private val source: PagePreviewSource,
    private val cache: ReaderPageCache<Pair<String, Int>, DocumentPreview>,
    private val state: () -> AppState,
    private val update: ((AppState) -> AppState) -> Unit,
    private val now: () -> Long,
    private val onPageLoaded: (LibraryDocument, Double, Boolean) -> Unit,
    private val onPageFailed: (LibraryDocument, Throwable, Double) -> Unit,
    private val onPdfBoundsReady: (LibraryDocument) -> Unit,
    private val fallbackError: () -> String,
) {
    private var job: Job? = null

    fun neighbors(
        documentId: String,
        pageIndex: Int,
    ): Map<Int, Bitmap> =
        buildMap {
            for (adjacent in listOf(pageIndex - 1, pageIndex + 1)) {
                cache[documentId to adjacent]?.bitmap?.let { put(adjacent, it) }
            }
        }

    fun trim(
        documentId: String,
        centerPage: Int,
    ) {
        val keepRange = PageWindowPolicy.retainRange(centerPage)
        cache.removeWhere { (docId, page) -> docId != documentId || page !in keepRange }
    }

    fun cancel() {
        job?.cancel()
        job = null
    }

    fun load(document: LibraryDocument) {
        job?.cancel()
        if (document.mediaType != "application/pdf" && document.mediaType !in TEXT_TYPES) {
            update { it.copy(preview = null, windowNeighbors = emptyMap(), previewLoading = false) }
            return
        }
        if (document.mediaType == "application/pdf") {
            val cached = cache[document.id to document.pageIndex]
            if (cached?.bitmap != null) {
                trim(document.id, document.pageIndex)
                update {
                    it.copy(
                        preview = cached,
                        windowNeighbors = neighbors(document.id, document.pageIndex),
                        previewLoading = false,
                        error = null,
                        pdfReaderError = null,
                    )
                }
                onPdfBoundsReady(document)
                return
            }
        }
        update {
            it.copy(
                windowNeighbors = neighbors(document.id, document.pageIndex),
                previewLoading = true,
                pdfReaderError = null,
                pdfDownloadingOriginal = false,
                error = null,
            )
        }
        val startedMs = now()
        job =
            scope.launch {
                try {
                    val preview =
                        source.load(document, document.pageIndex, targetWidth = 1500, allowDownload = true) {
                            update { current ->
                                if (current.isAt(document)) current.copy(pdfDownloadingOriginal = true) else current
                            }
                        }
                    if (state().isAt(document)) {
                        val elapsedMs = (now() - startedMs).toDouble()
                        if (document.mediaType == "application/pdf" && preview.bitmap != null) {
                            cache[document.id to document.pageIndex] = preview
                            trim(document.id, document.pageIndex)
                        }
                        onPageLoaded(document, elapsedMs, preview.bitmap != null)
                        update {
                            it.copy(
                                preview = preview,
                                windowNeighbors = neighbors(document.id, document.pageIndex),
                                localPdfCacheBytes = source.localPdfCacheBytes(),
                            )
                        }
                        onPdfBoundsReady(document)
                    }
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (error: Exception) {
                    if (state().isAt(document)) {
                        val elapsedMs = (now() - startedMs).toDouble()
                        onPageFailed(document, error, elapsedMs)
                        val message = error.localizedMessage ?: fallbackError()
                        update {
                            if (document.mediaType == "application/pdf") {
                                it.copy(preview = null, pdfReaderError = message)
                            } else {
                                it.copy(preview = null, error = message)
                            }
                        }
                    }
                } finally {
                    if (state().isAt(document)) {
                        update { it.copy(previewLoading = false, pdfDownloadingOriginal = false) }
                    }
                }
            }
    }

    private fun AppState.isAt(document: LibraryDocument): Boolean =
        selectedDocument?.let { it.id == document.id && it.pageIndex == document.pageIndex } == true

    private companion object {
        val TEXT_TYPES = setOf("text/plain", "text/markdown")
    }
}
