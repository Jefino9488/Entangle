package dev.entangle.app.core

import dev.entangle.app.domain.ContextualReference
import dev.entangle.app.domain.ReferencePanelState
import dev.entangle.app.domain.SourceLocation
import dev.entangle.app.domain.SourcePassage
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class ReferenceSelectionTest {
    private val source = passage("src", "doc-source")

    @Test
    fun unknownReferenceIsIgnored() {
        assertNull(ReferenceSelection.from(panel(reference("r1")), "missing"))
    }

    @Test
    fun rankPrefersTheExplicitRankIndex() {
        val selection = ReferenceSelection.from(panel(reference("r1", rankIndex = 0), reference("r2", rankIndex = 7)), "r2")

        assertEquals(7, selection?.rank)
    }

    @Test
    fun rankFallsBackToListPosition() {
        val selection = ReferenceSelection.from(panel(reference("r1"), reference("r2")), "r2")

        assertEquals(2, selection?.rank)
        assertEquals(1, selection?.index)
    }

    @Test
    fun idsAreDerivedWhenASourcePassageExists() {
        val ref = reference("r1", rankIndex = 2, connectionId = "conn-1")
        val selection = ReferenceSelection.from(panel(ref), "r1")

        assertEquals("conn-1", selection?.connectionId)
        assertEquals(ref.resolvedStatementId("conn-1", 2), selection?.statementId)
        assertEquals("doc-source", selection?.sourcePassage?.documentId)
    }

    @Test
    fun noSourcePassageMeansNoDerivedIds() {
        val selection = ReferenceSelection.from(panel(reference("r1")).copy(sourcePassage = null), "r1")

        assertNull(selection?.connectionId)
        assertNull(selection?.statementId)
    }

    private fun panel(vararg refs: ContextualReference) =
        ReferencePanelState(
            concept = "concept",
            references = refs.toList(),
            selectedReferenceId = null,
            sourcePassage = source,
        )

    private fun reference(
        id: String,
        rankIndex: Int = 0,
        connectionId: String = "",
    ) = ContextualReference(
        id = id,
        documentTitle = "Target",
        location =
            SourceLocation(
                documentId = "doc-target",
                editionId = "doc-target:initial",
                section = null,
                pageNumber = 1,
                startOffset = null,
                endOffset = null,
                extractionMethod = "plain",
                processingVersion = "v1",
            ),
        excerpt = "excerpt",
        explanation = "explanation",
        relationshipType = null,
        verificationStatus = "observed",
        connectionId = connectionId,
        rankIndex = rankIndex,
    )

    private fun passage(
        id: String,
        documentId: String,
    ) = SourcePassage(
        id = id,
        documentId = documentId,
        documentTitle = "Book",
        editionId = "$documentId:initial",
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
