package dev.entangle.app.core

import dev.entangle.app.domain.ConnectionFeedback
import dev.entangle.app.domain.ContextualReference
import dev.entangle.app.domain.ReferencePanelState
import dev.entangle.app.domain.SourceLocation
import dev.entangle.app.domain.SourcePassage
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class ConnectionFeedbackPayloadTest {
    private val source = passage("src", "doc-source")

    @Test
    fun votesMapToProtocolStrings() {
        assertEquals("up", ConnectionFeedbackPayload.vote(ConnectionFeedback.HELPFUL))
        assertEquals("down", ConnectionFeedbackPayload.vote(ConnectionFeedback.UNHELPFUL))
        assertNull(ConnectionFeedbackPayload.vote(null))
    }

    @Test
    fun payloadCarriesPanelAndReferenceIdentity() {
        val reference = reference("r1", rankIndex = 3)
        val panel = panel(reference).copy(retrievalMode = "HYBRID_BINARY_INT8")
        val selection = ReferenceSelection.from(panel, reference.id)!!

        val payload =
            ConnectionFeedbackPayload.from(
                panel = panel,
                selection = selection,
                sourcePassage = source,
                feedback = ConnectionFeedback.HELPFUL,
                interactionId = "req-1",
                categoryOf = { "cat-$it" },
            )

        assertEquals("req-1", payload.retrievalRequestId)
        assertEquals(selection.connectionId, payload.connectionId)
        assertEquals(selection.statementId, payload.statementId)
        assertEquals("up", payload.vote)
        assertEquals(3, payload.rank)
        assertEquals("HYBRID_BINARY_INT8", payload.retrievalMode)
        assertEquals("doc-source", payload.sourceDocumentId)
        assertEquals("doc-target", payload.targetDocumentId)
        assertEquals("cat-doc-source", payload.sourceCategory)
        assertEquals("cat-doc-target", payload.targetCategory)
        assertNull(payload.feedbackReason)
    }

    @Test
    fun reasonIsKeptOnlyWhenTheVoteIsUnchanged() {
        fun reasonFor(previous: ConnectionFeedback?) =
            ConnectionFeedbackPayload
                .from(
                    panel = panel(reference("r1")),
                    selection = ReferenceSelection.from(panel(reference("r1")), "r1")!!,
                    sourcePassage = source,
                    feedback = ConnectionFeedback.HELPFUL,
                    interactionId = "",
                    categoryOf = { it },
                    previousFeedback = previous,
                    previousReason = "because",
                ).feedbackReason

        assertEquals("because", reasonFor(ConnectionFeedback.HELPFUL))
        assertNull(reasonFor(ConnectionFeedback.UNHELPFUL))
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
