package dev.entangle.app.core

import dev.entangle.app.domain.BottomReaderState
import dev.entangle.app.domain.ReferencePanelState
import dev.entangle.app.domain.SourcePassage
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ReferenceNavigationPolicyTest {
    @Test
    fun readingIsUnwoundBeforeSelection() {
        val panel = panel(reading = passage("p1"), selectedReferenceId = "r1")

        val outcome = ReferenceNavigationPolicy.back(panel, currentBottomReader = null)

        assertEquals(panel.copy(reading = null), outcome.panel)
        assertNull(outcome.bottomReaderToShow)
        assertFalse(outcome.cancelPendingReview)
    }

    @Test
    fun selectionIsUnwoundNext() {
        val panel = panel(selectedReferenceId = "r1")

        val outcome = ReferenceNavigationPolicy.back(panel, currentBottomReader = null)

        assertEquals(panel.copy(selectedReferenceId = null), outcome.panel)
        assertFalse(outcome.cancelPendingReview)
    }

    @Test
    fun previousPanelIsReturned() {
        val previous = panel(concept = "earlier")
        val panel = panel(previous = previous)

        assertEquals(previous, ReferenceNavigationPolicy.back(panel, null).panel)
    }

    @Test
    fun exhaustedChainRestoresTheBottomReader() {
        val current = BottomReaderState(sessionId = "current")
        val returned = BottomReaderState(sessionId = "returned")
        val panel = panel(returnReader = returned)

        val outcome = ReferenceNavigationPolicy.back(panel, current)

        assertNull(outcome.panel)
        assertEquals(current, outcome.bottomReaderToShow)
        assertTrue(outcome.cancelPendingReview)
    }

    @Test
    fun exhaustedChainUsesTheSavedReaderWhenNoneIsOpen() {
        val returned = BottomReaderState(sessionId = "returned")
        val panel = panel(returnReader = returned)

        assertEquals(returned, ReferenceNavigationPolicy.back(panel, null).bottomReaderToShow)
    }

    private fun panel(
        concept: String = "concept",
        selectedReferenceId: String? = null,
        reading: SourcePassage? = null,
        previous: ReferencePanelState? = null,
        returnReader: BottomReaderState? = null,
    ) = ReferencePanelState(
        concept = concept,
        references = emptyList(),
        selectedReferenceId = selectedReferenceId,
        reading = reading,
        previous = previous,
        returnReader = returnReader,
    )

    private fun passage(id: String) =
        SourcePassage(
            id = id,
            documentId = "doc-$id",
            documentTitle = "Book $id",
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
