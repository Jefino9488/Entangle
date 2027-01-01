package dev.entangle.app.core

import dev.entangle.app.domain.ContextualReference
import dev.entangle.app.domain.ReferencePanelState
import dev.entangle.app.domain.SourceLocation
import dev.entangle.app.domain.SourcePassage
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class BottomReaderAttributionTest {
    private val source = passage("src", "doc-source")
    private val target = passage("target", "doc-target")

    @Test
    fun withoutAPanelItFallsBackToTheActiveInteraction() {
        val attribution =
            BottomReaderAttribution.from(target, returnPanel = null, activeInteractionId = "interaction-1", nowMs = 123L)

        assertEquals("interaction-1", attribution.requestId)
        assertEquals("DIRECT", attribution.channel)
        assertEquals(0, attribution.rank)
        assertNull(attribution.sourceDocumentId)
        assertEquals(123L, attribution.startedMs)
    }

    @Test
    fun rankPrefersTheExplicitRankIndex() {
        val panel = panel(reference(target.id, rankIndex = 3), reference("other", rankIndex = 0))

        assertEquals(3, BottomReaderAttribution.from(target, panel, null, 0L).rank)
    }

    @Test
    fun rankFallsBackToTheListPosition() {
        val panel = panel(reference("other", rankIndex = 0), reference(target.id, rankIndex = 0))

        assertEquals(2, BottomReaderAttribution.from(target, panel, null, 0L).rank)
    }

    @Test
    fun matchedReferenceSuppliesConnectionAndStatementIds() {
        val ref = reference(target.id, rankIndex = 2, connectionId = "conn-1")
        val attribution = BottomReaderAttribution.from(target, panel(ref), activeInteractionId = null, nowMs = 0L)

        assertEquals("doc-source", attribution.sourceDocumentId)
        assertEquals("conn-1", attribution.connectionId)
        assertEquals(ref.resolvedStatementId("conn-1", 2), attribution.statementId)
        assertEquals(ref.discoveryChannel, attribution.channel)
    }

    @Test
    fun requestIdPrefersThePanelRequest() {
        val panel = panel(reference(target.id)).copy(retrievalRequestId = "req-9")

        assertEquals("req-9", BottomReaderAttribution.from(target, panel, "interaction-1", 0L).requestId)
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
        documentTitle = "Target book",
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
        discoveryChannel = "TYPED",
        connectionId = connectionId,
        rankIndex = rankIndex,
    )

    private fun passage(
        id: String,
        documentId: String,
    ) = SourcePassage(
        id = id,
        documentId = documentId,
        documentTitle = "Book $documentId",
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
