package dev.entangle.app.core

import dev.entangle.app.domain.BottomReaderDetent
import dev.entangle.app.domain.SourcePassage
import org.junit.Assert.assertEquals
import org.junit.Test

class BottomReaderFactoryTest {
    private val passage =
        SourcePassage(
            id = "p1",
            documentId = "d1",
            documentTitle = "Book",
            editionId = "d1:initial",
            section = null,
            pageNumber = 4,
            ordinal = 9,
            text = "text",
            startOffset = null,
            endOffset = null,
            extractionMethod = "plain",
            processingVersion = "v1",
        )

    @Test
    fun withoutASnapshotPassageDefaultsApply() {
        val reader = BottomReaderFactory.create(passage, returnPanel = null, snapshot = null, newSessionId = { "new-session" })

        assertEquals(9, reader.currentIndex)
        assertEquals(BottomReaderDetent.HALF, reader.detent)
        assertEquals(3, reader.pdfPageIndex)
        assertEquals("new-session", reader.sessionId)
        assertEquals(listOf(passage), reader.passages)
    }

    @Test
    fun snapshotValuesWin() {
        val snapshot = BottomReaderSnapshot(passageId = "p1", sessionId = "saved", detent = "EXPANDED", page = 7, index = 2)

        val reader = BottomReaderFactory.create(passage, returnPanel = null, snapshot = snapshot, newSessionId = { "new" })

        assertEquals(2, reader.currentIndex)
        assertEquals(BottomReaderDetent.EXPANDED, reader.detent)
        assertEquals(7, reader.pdfPageIndex)
        assertEquals("saved", reader.sessionId)
    }

    @Test
    fun anUnknownDetentFallsBackToHalf() {
        val snapshot = BottomReaderSnapshot(passageId = "p1", detent = "GONE")

        assertEquals(BottomReaderDetent.HALF, BottomReaderFactory.create(passage, null, snapshot) { "s" }.detent)
    }
}
