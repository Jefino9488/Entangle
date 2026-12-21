package dev.entangle.app.core

import dev.entangle.app.domain.LibraryDocument
import dev.entangle.app.domain.SourcePassage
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

class TtsStartControllerTest {
    private val scope = CoroutineScope(Dispatchers.Unconfined + Job())
    private var state = AppState(loading = false)
    private val sink = FakeSink()
    private val active = mutableListOf<List<SourcePassage>>()
    private val pdfPassages = mutableListOf<SourcePassage>()
    private lateinit var controller: TtsStartController

    @Before
    fun setUp() {
        controller =
            TtsStartController(
                scope = scope,
                source = { pdfPassages },
                sink = sink,
                state = { state },
                onActivePassages = { active += it },
            )
    }

    @After
    fun tearDown() {
        scope.cancel()
    }

    @Test
    fun reflowDocumentStartsAtTheSelectedPassage() {
        val target = passage("p2", ordinal = 1)
        state = state.copy(selectedDocument = document("text/plain"), passages = listOf(passage("p1", ordinal = 0), target))

        controller.startFromPassage("p2")

        assertEquals(
            "p2",
            sink.started
                ?.passages
                ?.get(sink.started?.index ?: -1)
                ?.id,
        )
        assertEquals(1, active.size)
    }

    @Test
    fun reflowDocumentFallsBackToTheCurrentOrdinalThenFirst() {
        state =
            state.copy(
                selectedDocument = document("text/plain", pageIndex = 2),
                passages = listOf(passage("p1", ordinal = 2), passage("p2", ordinal = 3)),
            )
        controller.startFromPassage(null)
        assertEquals(0, sink.started?.index)

        state = state.copy(passages = listOf(passage("p1", ordinal = 9)))
        controller.startFromPassage(null)
        assertEquals(0, sink.started?.index)
    }

    @Test
    fun pdfLoadsAllPassagesAndMatchesThePage() {
        pdfPassages += passage("p1", page = 1)
        pdfPassages += passage("p2", page = 2)
        state = state.copy(selectedDocument = document("application/pdf", pageIndex = 1))

        controller.startFromPassage(null)

        assertEquals(1, sink.started?.index)
        assertEquals(pdfPassages, active.single())
    }

    @Test
    fun seekFallsBackToStartingWhenTheControllerCannotSeek() {
        sink.canSeek = false
        state = state.copy(selectedDocument = document("text/plain"), passages = listOf(passage("p1")))

        controller.seek("p1", 10)

        assertEquals(1, sink.seeks)
        assertEquals(10, sink.started?.charOffset)
    }

    @Test
    fun seekDoesNotRestartWhenTheControllerAcceptsIt() {
        sink.canSeek = true
        state = state.copy(selectedDocument = document("text/plain"), passages = listOf(passage("p1")))

        controller.seek("p1", 10)

        assertEquals(1, sink.seeks)
        assertEquals(null, sink.started)
    }

    @Test
    fun speakSelectedTextIgnoresBlankText() {
        state = state.copy(selectedDocument = document("text/plain"))
        controller.speakSelectedText("   ")
        assertFalse(sink.spoken)

        controller.speakSelectedText(" hello ")
        assertTrue(sink.spoken)
    }

    private fun document(
        mediaType: String,
        pageIndex: Int = 0,
    ) = LibraryDocument(id = "d1", title = "Book", localPath = "/tmp/d1", mediaType = mediaType, pageIndex = pageIndex)

    private fun passage(
        id: String,
        ordinal: Int = 0,
        page: Int = 1,
    ) = SourcePassage(
        id = id,
        documentId = "d1",
        documentTitle = "Book",
        editionId = "d1:initial",
        section = null,
        pageNumber = page,
        ordinal = ordinal,
        text = "text",
        startOffset = null,
        endOffset = null,
        extractionMethod = "plain",
        processingVersion = "v1",
    )

    private class Started(
        val passages: List<SourcePassage>,
        val index: Int,
        val charOffset: Int,
    )

    private class FakeSink : TtsPlaybackSink {
        var started: Started? = null
        var spoken = false
        var seeks = 0
        var canSeek = false

        override fun start(
            passages: List<SourcePassage>,
            index: Int,
            charOffset: Int,
            documentTitle: String,
        ) {
            started = Started(passages, index, charOffset)
        }

        override fun speakSnippet(
            text: String,
            passageId: String,
            documentId: String,
            documentTitle: String,
        ) {
            spoken = true
        }

        override fun seekToPassage(
            passageId: String,
            charOffset: Int,
        ): Boolean {
            seeks++
            return canSeek
        }
    }
}
