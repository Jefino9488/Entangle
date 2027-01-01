package dev.entangle.app.core

import dev.entangle.app.domain.BottomReaderDetent
import dev.entangle.app.domain.BottomReaderState
import dev.entangle.app.domain.SourcePassage
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class BottomReaderSnapshotTest {
    @Test
    fun aReaderWithoutAnOpenedPassageIsNotSaved() {
        assertNull(BottomReaderSnapshot.of(null))
        assertNull(BottomReaderSnapshot.of(BottomReaderState(sessionId = "s")))
    }

    @Test
    fun roundTripsTheReaderFields() {
        val reader =
            BottomReaderState(
                passages = listOf(passage("p1")),
                openedPassage = passage("p1"),
                currentIndex = 7,
                detent = BottomReaderDetent.EXPANDED,
                pdfPageIndex = 3,
                sessionId = "session-1",
            )

        val decoded = BottomReaderSnapshot.decode(BottomReaderSnapshot.of(reader)!!.encode())

        assertEquals("p1", decoded?.passageId)
        assertEquals("session-1", decoded?.sessionId)
        assertEquals(BottomReaderDetent.EXPANDED.name, decoded?.detent)
        assertEquals(3, decoded?.page)
        assertEquals(7, decoded?.index)
    }

    @Test
    fun aSnapshotWithoutAPassageIsIgnored() {
        assertNull(BottomReaderSnapshot.decode(emptyMap()))
        assertNull(BottomReaderSnapshot.decode(mapOf(BottomReaderSnapshot.KEY_SESSION to "s")))
    }

    @Test
    fun optionalFieldsStayNullForTheCallerToDefault() {
        val decoded = BottomReaderSnapshot.decode(mapOf(BottomReaderSnapshot.KEY_PASSAGE to "p1"))

        assertEquals("p1", decoded?.passageId)
        assertNull(decoded?.sessionId)
        assertNull(decoded?.detent)
        assertNull(decoded?.page)
        assertNull(decoded?.index)
    }

    private fun passage(id: String) =
        SourcePassage(
            id = id,
            documentId = "doc-$id",
            documentTitle = "Book",
            editionId = "doc-$id:initial",
            section = null,
            pageNumber = 2,
            ordinal = 0,
            text = "text",
            startOffset = null,
            endOffset = null,
            extractionMethod = "plain",
            processingVersion = "v1",
        )
}
