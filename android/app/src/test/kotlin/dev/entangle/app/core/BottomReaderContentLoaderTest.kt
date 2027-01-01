package dev.entangle.app.core

import dev.entangle.app.R
import dev.entangle.app.domain.BottomReaderState
import dev.entangle.app.domain.LibraryDocument
import dev.entangle.app.domain.SourcePassage
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancel
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

class BottomReaderContentLoaderTest {
    private val scope = CoroutineScope(Dispatchers.Unconfined + Job())
    private val source = FakeSource()
    private val loads = mutableListOf<BottomReaderLoad>()
    private lateinit var loader: BottomReaderContentLoader
    private val anchor = passage("p1", "d1", "e1", page = 3)

    @Before
    fun setUp() {
        loader =
            BottomReaderContentLoader(
                scope = scope,
                source = source,
                now = { 1_000L },
                classifyError = { "classified" },
                onLoaded = { loads += it },
            )
    }

    @After
    fun tearDown() {
        scope.cancel()
    }

    @Test
    fun textDocumentLoadsARollingWindow() {
        val reader = reader(anchor, pdfPageIndex = 0, currentIndex = 40, isPdf = false)

        loader.load(reader)

        val load = loads.single()
        assertTrue(load.success)
        assertEquals(listOf(Triple("d1", 16, 48)), source.rangeCalls)
        assertEquals(source.rangePassages, load.passages)
        assertEquals(40, load.currentIndex)
        assertEquals(0, load.indexedPdfPageCount)
        assertNull(load.errorRes)
    }

    @Test
    fun pdfLoadsThePageAndFindsTheAnchor() {
        source.pdfPassages = listOf(passage("p2", "d1", "e1", page = 3), anchor)
        val reader = reader(anchor, pdfPageIndex = 2, currentIndex = 0, isPdf = true)

        loader.load(reader)

        val load = loads.single()
        assertEquals(1, load.currentIndex)
        assertEquals(7, load.indexedPdfPageCount)
        assertEquals(3, load.pageNumber)
    }

    @Test
    fun emptyPdfWindowKeepsTheAnchor() {
        source.pdfPassages = emptyList()
        val reader = reader(anchor, pdfPageIndex = 2, currentIndex = 0, isPdf = true)

        loader.load(reader)

        assertEquals(listOf(anchor), loads.single().passages)
    }

    @Test
    fun missingDocumentIsReportedWithItsNotice() {
        source.document = null
        val reader = reader(anchor, pdfPageIndex = 0, currentIndex = 0, isPdf = false)

        loader.load(reader)

        val load = loads.single()
        assertEquals(false, load.success)
        assertEquals("document_missing", load.failureCategory)
        assertEquals(R.string.book_missing, load.errorRes)
    }

    @Test
    fun failureIsClassifiedWithTheLoadNotice() {
        source.document = null
        source.failure = IllegalStateException("database is locked")
        val reader = reader(anchor, pdfPageIndex = 0, currentIndex = 0, isPdf = false)

        loader.load(reader)

        val load = loads.single()
        assertEquals(false, load.success)
        assertEquals("classified", load.failureCategory)
        assertEquals(R.string.book_text_load_failed, load.errorRes)
    }

    @Test
    fun aNewLoadCancelsThePreviousOne() {
        source.document = null
        source.gate = CompletableDeferred()
        loader.load(reader(anchor, pdfPageIndex = 0, currentIndex = 0, isPdf = false))
        loader.load(reader(anchor.copy(id = "p3"), pdfPageIndex = 0, currentIndex = 0, isPdf = false))
        source.gate?.complete(Unit)

        assertEquals(listOf("p3"), loads.map { it.anchor.id })
    }

    private fun reader(
        anchor: SourcePassage,
        pdfPageIndex: Int,
        currentIndex: Int,
        isPdf: Boolean,
    ) = BottomReaderState(
        document = source.document?.copy(mediaType = if (isPdf) "application/pdf" else "text/plain"),
        passages = emptyList(),
        currentIndex = currentIndex,
        openedPassage = anchor,
        pdfPageIndex = pdfPageIndex,
        sessionId = "session",
    )

    private class FakeSource : BottomReaderContentSource {
        var document: LibraryDocument? = LibraryDocument(id = "d1", title = "Book", localPath = "/tmp/d1", mediaType = "text/plain")
        var pdfPassages = emptyList<SourcePassage>()
        var rangePassages = listOf(passage("p10", "d1", "e1"))
        var rangeCalls = mutableListOf<Triple<String, Int, Int>>()
        var failure: Exception? = null
        var gate: CompletableDeferred<Unit>? = null

        override suspend fun findDocument(documentId: String): LibraryDocument? {
            gate?.await()
            failure?.let { throw it }
            return document
        }

        override suspend fun indexedPdfPageCount(documentId: String): Int = 7

        override suspend fun passages(
            documentId: String,
            pageNumber: Int,
        ): List<SourcePassage> = pdfPassages

        override suspend fun passageRange(
            documentId: String,
            start: Int,
            count: Int,
        ): List<SourcePassage> {
            rangeCalls += Triple(documentId, start, count)
            return rangePassages
        }
    }

    private companion object {
        fun passage(
            id: String,
            documentId: String,
            editionId: String,
            page: Int = 1,
        ) = SourcePassage(
            id = id,
            documentId = documentId,
            documentTitle = "Book $documentId",
            editionId = editionId,
            section = null,
            pageNumber = page,
            ordinal = 0,
            text = "text",
            startOffset = null,
            endOffset = null,
            extractionMethod = "plain",
            processingVersion = "v1",
        )
    }
}
