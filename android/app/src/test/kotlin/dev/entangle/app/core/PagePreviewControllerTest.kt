package dev.entangle.app.core

import dev.entangle.app.data.DocumentPreview
import dev.entangle.app.data.ReaderPageCache
import dev.entangle.app.domain.LibraryDocument
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancel
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

class PagePreviewControllerTest {
    private val scope = CoroutineScope(Dispatchers.Unconfined + Job())
    private var state = AppState(loading = false)
    private val cache = ReaderPageCache<Pair<String, Int>, DocumentPreview>(maxBytes = 1024) { 0L }
    private val source = FakeSource()
    private val loaded = mutableListOf<Triple<LibraryDocument, Double, Boolean>>()
    private val failed = mutableListOf<Pair<LibraryDocument, Throwable>>()
    private val boundsReady = mutableListOf<LibraryDocument>()
    private lateinit var controller: PagePreviewController

    @Before
    fun setUp() {
        controller =
            PagePreviewController(
                scope = scope,
                source = source,
                cache = cache,
                state = { state },
                update = { transform -> state = transform(state) },
                now = { 1_000L },
                onPageLoaded = { document, elapsed, rendered -> loaded += Triple(document, elapsed, rendered) },
                onPageFailed = { document, error, _ -> failed += document to error },
                onPdfBoundsReady = { boundsReady += it },
                fallbackError = { "fallback" },
                pageDirection = { 1 },
            )
    }

    @After
    fun tearDown() {
        scope.cancel()
    }

    @Test
    fun textPreviewIsPublished() {
        val document = document(mediaType = "text/plain")
        state = state.copy(selectedDocument = document)
        source.preview = DocumentPreview(text = "hello", pageCount = 2)

        controller.load(document)

        assertEquals("hello", state.preview?.text)
        assertEquals(2, state.preview?.pageCount)
        assertEquals(123L, state.localPdfCacheBytes)
        assertFalse(state.previewLoading)
        assertEquals(1, loaded.size)
        assertFalse(loaded.single().third)
    }

    @Test
    fun pdfPreviewSchedulesBounds() {
        val document = document(mediaType = "application/pdf")
        state = state.copy(selectedDocument = document)
        source.preview = DocumentPreview(pageCount = 5)

        controller.load(document)

        assertEquals(listOf(document), boundsReady)
        assertEquals(5, state.preview?.pageCount)
    }

    @Test
    fun aResultForAnotherPageIsDropped() {
        val document = document(mediaType = "text/plain")
        state = state.copy(selectedDocument = document)
        source.gate = CompletableDeferred()
        source.preview = DocumentPreview(text = "stale")

        controller.load(document)
        state = state.copy(selectedDocument = document.copy(pageIndex = 1))
        source.gate?.complete(Unit)

        assertNull(state.preview)
        assertTrue(loaded.isEmpty())
    }

    @Test
    fun failureIsReportedAndClassifiedToTheCaller() {
        val document = document(mediaType = "text/plain")
        state = state.copy(selectedDocument = document)
        source.failure = IllegalStateException("boom")

        controller.load(document)

        assertEquals("boom", state.error)
        assertNull(state.preview)
        assertEquals(1, failed.size)
    }

    @Test
    fun unsupportedMediaTypeClearsWithoutCallingTheSource() {
        val document = document(mediaType = "image/png")
        state = state.copy(selectedDocument = document, preview = DocumentPreview(text = "old"))

        controller.load(document)

        assertNull(state.preview)
        assertEquals(0, source.calls)
    }

    @Test
    fun cancelDropsThePendingResult() {
        val document = document(mediaType = "text/plain")
        state = state.copy(selectedDocument = document)
        source.gate = CompletableDeferred()
        source.preview = DocumentPreview(text = "late")

        controller.load(document)
        controller.cancel()
        source.gate?.complete(Unit)

        assertNull(state.preview)
    }

    private fun document(mediaType: String) =
        LibraryDocument(id = "d1", title = "Book", localPath = "/tmp/d1", mediaType = mediaType, pageIndex = 0)

    private class FakeSource : PagePreviewSource {
        var preview = DocumentPreview()
        var failure: Exception? = null
        var gate: CompletableDeferred<Unit>? = null
        var calls = 0

        override suspend fun load(
            document: LibraryDocument,
            pageIndex: Int,
            targetWidth: Int,
            allowDownload: Boolean,
            onDownloading: () -> Unit,
        ): DocumentPreview {
            calls++
            gate?.await()
            failure?.let { throw it }
            return preview
        }

        override fun localPdfCacheBytes(): Long = 123L
    }
}
