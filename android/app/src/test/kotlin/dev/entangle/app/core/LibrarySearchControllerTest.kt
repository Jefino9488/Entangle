package dev.entangle.app.core

import dev.entangle.app.domain.MultiLensSearchResult
import dev.entangle.app.domain.SearchLens
import dev.entangle.app.domain.SourcePassage
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancel
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

class LibrarySearchControllerTest {
    private val scope = CoroutineScope(Dispatchers.Unconfined + Job())
    private val source = FakeSearchSource()
    private val documentResults = mutableListOf<List<SourcePassage>>()
    private val libraryResults = mutableListOf<List<SourcePassage>>()
    private val lensResults = mutableListOf<MultiLensSearchResult?>()
    private val documentLoading = mutableListOf<Boolean>()
    private val lensLoading = mutableListOf<Boolean>()
    private val selectedLenses = mutableListOf<SearchLens>()
    private val errors = mutableListOf<Exception>()
    private lateinit var controller: LibrarySearchController

    @Before
    fun setUp() {
        controller =
            LibrarySearchController(
                scope = scope,
                source = source,
                onDocumentLoading = { documentLoading.add(it) },
                onDocumentResults = { documentResults.add(it) },
                onLibraryResults = { libraryResults.add(it) },
                onLensSelected = { selectedLenses.add(it) },
                onLensLoading = { lensLoading.add(it) },
                onLensResults = { lensResults.add(it) },
                onError = { errors.add(it) },
            )
    }

    @After
    fun tearDown() {
        scope.cancel()
    }

    @Test
    fun documentSearchWithoutAnOpenDocumentDoesNothing() {
        controller.searchDocument("term", documentId = null)

        assertTrue(documentLoading.isEmpty())
        assertTrue(source.withinCalls.isEmpty())
    }

    @Test
    fun blankDocumentSearchClearsResultsWithoutQuerying() {
        controller.searchDocument("  ", documentId = "d1")

        assertEquals(listOf(false, false), documentLoading)
        assertEquals(listOf(emptyList<SourcePassage>()), documentResults)
        assertTrue(source.withinCalls.isEmpty())
    }

    @Test
    fun documentSearchScopesToTheDocument() {
        controller.searchDocument("term", documentId = "d1")

        assertEquals(listOf("term" to "d1"), source.withinCalls)
        assertEquals(listOf(source.passages), documentResults)
        assertEquals(listOf(true, false), documentLoading)
    }

    @Test
    fun librarySearchReturnsResults() {
        controller.searchLibrary("term")

        assertEquals(listOf("term"), source.libraryCalls)
        assertEquals(listOf(source.passages), libraryResults)
    }

    @Test
    fun lensSearchSelectsLensAndReportsLoading() {
        controller.searchWithLens("term", SearchLens.PassageMeaning, scopeId = "scope-1")

        assertEquals(listOf(SearchLens.PassageMeaning), selectedLenses)
        assertEquals(listOf(true, false), lensLoading)
        assertEquals(listOf("term" to (SearchLens.PassageMeaning to "scope-1")), source.lensCalls)
        assertEquals(SearchLens.PassageMeaning, lensResults.single()?.lens)
    }

    @Test
    fun blankLensSearchClearsWithoutQuerying() {
        controller.searchWithLens("  ", SearchLens.Occurrences, scopeId = null)

        assertEquals(listOf<MultiLensSearchResult?>(null), lensResults)
        assertEquals(listOf(false), lensLoading)
        assertTrue(source.lensCalls.isEmpty())
        assertTrue(selectedLenses.isEmpty())
    }

    @Test
    fun failureIsReportedAndLoadingStops() {
        val failure = IllegalStateException("search failed")
        source.failure = failure

        controller.searchLibrary("term")

        assertEquals(listOf(failure), errors)
    }

    @Test
    fun startingASearchCancelsThePreviousOne() {
        source.gate = CompletableDeferred()
        controller.searchLibrary("first")
        controller.searchLibrary("second")
        source.gate?.complete(Unit)

        assertEquals(listOf("first", "second"), source.libraryCalls)
        assertEquals(1, libraryResults.size)
        assertFalse(scope.coroutineContext[Job]?.isCancelled ?: true)
    }

    private class FakeSearchSource : PassageSearchSource {
        val passages = listOf(passage("p1", "d1"))
        val withinCalls = mutableListOf<Pair<String, String>>()
        val libraryCalls = mutableListOf<String>()
        val lensCalls = mutableListOf<Pair<String, Pair<SearchLens, String?>>>()
        var failure: Exception? = null
        var gate: CompletableDeferred<Unit>? = null

        override suspend fun search(query: String): List<SourcePassage> {
            libraryCalls += query
            gate?.await()
            failure?.let { throw it }
            return passages
        }

        override suspend fun searchWithin(
            query: String,
            documentId: String,
        ): List<SourcePassage> {
            withinCalls += query to documentId
            failure?.let { throw it }
            return passages
        }

        override suspend fun searchWithLens(
            query: String,
            lens: SearchLens,
            scopeId: String?,
        ): MultiLensSearchResult {
            lensCalls += query to (lens to scopeId)
            failure?.let { throw it }
            return MultiLensSearchResult(lens, query, passages, emptyList(), emptyList())
        }
    }

    private companion object {
        fun passage(
            id: String,
            documentId: String,
        ) = SourcePassage(
            id = id,
            documentId = documentId,
            documentTitle = "Book $documentId",
            editionId = "$documentId:initial",
            section = null,
            pageNumber = 1,
            ordinal = 0,
            text = "sample text",
            startOffset = null,
            endOffset = null,
            extractionMethod = "plain",
            processingVersion = "v1",
        )
    }
}
