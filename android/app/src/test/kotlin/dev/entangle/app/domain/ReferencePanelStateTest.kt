package dev.entangle.app.domain

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ReferencePanelStateTest {
    @Test
    fun backUnwindsReadingThenSelectionThenPrevious() {
        val previous = panel("root")
        val panel =
            panel("leaf", previous = previous).copy(
                reading = passage("p1"),
                selectedReferenceId = "r1",
            )

        val afterReading = panel.back()
        assertEquals(null, afterReading?.reading)
        assertEquals("r1", afterReading?.selectedReferenceId)

        val afterSelection = afterReading?.back()
        assertEquals(null, afterSelection?.selectedReferenceId)
        assertEquals(previous, afterSelection?.previous)

        assertNull(previous.back())
    }

    @Test
    fun canGoBackCoversEverySource() {
        assertFalse(panel("plain").canGoBack)
        assertTrue(panel("reading").copy(reading = passage("p1")).canGoBack)
        assertTrue(panel("selected").copy(selectedReferenceId = "r1").canGoBack)
        assertTrue(panel("nested", previous = panel("root")).canGoBack)
        assertTrue(panel("returned").copy(returnReader = BottomReaderState(sessionId = "s")).canGoBack)
    }

    @Test
    fun trailDepthAndBreadcrumbsFollowThePreviousChain() {
        val root = panel("Root")
        val middle = panel("Middle", previous = root)
        val leaf = panel("Leaf", previous = middle)

        assertEquals(3, leaf.trailDepth())
        assertEquals(listOf("Root", "Middle", "Leaf"), leaf.breadcrumbTitles())
    }

    private fun panel(
        concept: String,
        previous: ReferencePanelState? = null,
    ) = ReferencePanelState(
        concept = concept,
        references = emptyList(),
        selectedReferenceId = null,
        previous = previous,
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
