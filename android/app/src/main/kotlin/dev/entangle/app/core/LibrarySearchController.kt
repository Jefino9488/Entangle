package dev.entangle.app.core

import dev.entangle.app.domain.MultiLensSearchResult
import dev.entangle.app.domain.SearchLens
import dev.entangle.app.domain.SourcePassage
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch

/** Search capabilities the controller needs; the ViewModel adapts the Rust-backed repository. */
internal interface PassageSearchSource {
    suspend fun search(query: String): List<SourcePassage>

    suspend fun searchWithin(
        query: String,
        documentId: String,
    ): List<SourcePassage>

    suspend fun searchWithLens(
        query: String,
        lens: SearchLens,
        scopeId: String?,
    ): MultiLensSearchResult
}

/**
 * Owns the single search job shared by reader search, library search and lens search.
 *
 * Starting any search cancels the previous one, matching the original ViewModel behaviour, and
 * every outcome is delivered through callbacks so this class is testable without Android.
 */
internal class LibrarySearchController(
    private val scope: CoroutineScope,
    private val source: PassageSearchSource,
    private val onDocumentLoading: (Boolean) -> Unit,
    private val onDocumentResults: (List<SourcePassage>) -> Unit,
    private val onLibraryResults: (List<SourcePassage>) -> Unit,
    private val onLensSelected: (SearchLens) -> Unit,
    private val onLensLoading: (Boolean) -> Unit,
    private val onLensResults: (MultiLensSearchResult?) -> Unit,
    private val onError: suspend (Exception) -> Unit,
) {
    private var job: Job? = null

    fun searchDocument(
        query: String,
        documentId: String?,
    ) {
        if (documentId == null) return
        cancel()
        onDocumentLoading(query.isNotBlank())
        job =
            scope.launch {
                try {
                    onDocumentResults(if (query.isBlank()) emptyList() else source.searchWithin(query, documentId))
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (error: Exception) {
                    onError(error)
                } finally {
                    onDocumentLoading(false)
                }
            }
    }

    fun searchLibrary(query: String) {
        cancel()
        job =
            scope.launch {
                try {
                    onLibraryResults(if (query.isBlank()) emptyList() else source.search(query))
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (error: Exception) {
                    onError(error)
                }
            }
    }

    fun searchWithLens(
        query: String,
        lens: SearchLens,
        scopeId: String?,
    ) {
        val trimmed = query.trim()
        if (trimmed.isBlank()) {
            onLensResults(null)
            onLensLoading(false)
            return
        }
        cancel()
        onLensSelected(lens)
        onLensLoading(true)
        job =
            scope.launch {
                try {
                    onLensResults(source.searchWithLens(trimmed, lens, scopeId))
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (error: Exception) {
                    onError(error)
                } finally {
                    onLensLoading(false)
                }
            }
    }

    fun cancel() {
        job?.cancel()
        job = null
    }
}
