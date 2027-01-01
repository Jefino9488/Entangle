package dev.entangle.app.core

import dev.entangle.app.domain.BottomReaderState
import dev.entangle.app.domain.SourcePassage
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class BottomReaderSessionTest {
    private var now = 1_000L
    private val closed = mutableListOf<Pair<SourcePassage?, Long>>()
    private val session = BottomReaderSession(now = { now }, onClosed = { passage, dwell -> closed += passage to dwell })

    @Test
    fun dwellIsReportedOncePerOpening() {
        val attribution = attribution(startedMs = 1_000)
        session.opened(attribution)
        now = 4_500

        session.closed(BottomReaderState(openedPassage = passage("p1")))
        session.closed(BottomReaderState(openedPassage = passage("p1")))

        assertEquals(listOf(passage("p1") to 3_500L), closed)
    }

    @Test
    fun closingWithoutOpeningDoesNothing() {
        session.closed(BottomReaderState(openedPassage = passage("p1")))

        assertTrue(closed.isEmpty())
    }

    @Test
    fun theCurrentPassageIsPreferredOverTheAnchor() {
        session.opened(attribution(startedMs = 1_000))
        now = 1_010

        session.closed(
            BottomReaderState(
                openedPassage = passage("anchor"),
                passages = listOf(passage("current")),
                currentIndex = 0,
            ).copy(document = null),
        )

        assertEquals(passage("current"), closed.single().first)
    }

    @Test
    fun attributionRemainsAvailableAfterClosing() {
        session.opened(attribution(startedMs = 1_000))
        assertEquals(1_000L, session.attribution?.startedMs)

        now = 2_000
        session.closed(null)

        assertEquals(1_000L, session.attribution?.startedMs)
    }

    private fun attribution(startedMs: Long) =
        BottomReaderAttribution(
            requestId = "req",
            connectionId = "conn",
            statementId = "stmt",
            channel = "DIRECT",
            rank = 0,
            sourceDocumentId = null,
            startedMs = startedMs,
        )

    private fun passage(id: String) =
        SourcePassage(
            id = id,
            documentId = "doc-$id",
            documentTitle = "Book",
            editionId = "doc-$id:initial",
            section = null,
            pageNumber = 1,
            ordinal = 0,
            text = "text",
            startOffset = null,
            endOffset = null,
            extractionMethod = "plain",
            processingVersion = "v1",
        )
}
