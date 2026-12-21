package dev.entangle.app.core

import dev.entangle.app.domain.ReferencePanelState
import dev.entangle.app.domain.SourcePassage
import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Test

class ReferencePanelTreeTest {
    @Test
    fun updatesEveryPanelInTheChainWithTheMatchingSource() {
        val root = panel("root", sourceId = "s1")
        val child = panel("child", sourceId = "s1", previous = root)

        val updated =
            ReferencePanelTree.updateTrail(child, setOf("s1", "t1")) { current, other ->
                current.copy(concept = "${current.concept}->$other")
            }

        assertEquals("child->t1", updated.concept)
        assertEquals("root->t1", updated.previous?.concept)
    }

    @Test
    fun unrelatedPanelsKeepTheirIdentity() {
        val panel = panel("root", sourceId = "other")

        val updated = ReferencePanelTree.updateTrail(panel, setOf("s1", "t1")) { current, _ -> current.copy(concept = "changed") }

        assertSame(panel, updated)
    }

    @Test
    fun aChangedAncestorRebuildsTheChildButNotUnrelatedSiblings() {
        val root = panel("root", sourceId = "s1")
        val child = panel("child", sourceId = "s2", previous = root)

        val updated = ReferencePanelTree.updateTrail(child, setOf("s1", "t1")) { current, _ -> current.copy(concept = "changed") }

        assertEquals("child", updated.concept)
        assertEquals("changed", updated.previous?.concept)
    }

    private fun panel(
        concept: String,
        sourceId: String?,
        previous: ReferencePanelState? = null,
    ) = ReferencePanelState(
        concept = concept,
        references = emptyList(),
        selectedReferenceId = null,
        sourcePassage = sourceId?.let(::passage),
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
