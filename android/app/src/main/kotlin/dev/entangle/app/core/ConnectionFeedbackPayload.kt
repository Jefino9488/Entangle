package dev.entangle.app.core

import dev.entangle.app.domain.ConnectionFeedback
import dev.entangle.app.domain.ReferencePanelState
import dev.entangle.app.domain.SourcePassage

/** Telemetry fields shared by the connection-feedback actions. */
internal data class ConnectionFeedbackPayload(
    val retrievalRequestId: String,
    val connectionId: String,
    val statementId: String,
    val vote: String?,
    val feedbackReason: String?,
    val channel: String,
    val rank: Int,
    val retrievalMode: String,
    val sourceDocumentId: String,
    val targetDocumentId: String,
    val sourceCategory: String,
    val targetCategory: String,
) {
    companion object {
        fun vote(feedback: ConnectionFeedback?): String? =
            when (feedback) {
                ConnectionFeedback.HELPFUL -> "up"
                ConnectionFeedback.UNHELPFUL -> "down"
                null -> null
            }

        fun from(
            panel: ReferencePanelState,
            selection: ReferenceSelection,
            sourcePassage: SourcePassage,
            feedback: ConnectionFeedback?,
            interactionId: String,
            categoryOf: (String) -> String,
            previousFeedback: ConnectionFeedback? = null,
            previousReason: String? = null,
        ): ConnectionFeedbackPayload {
            val reference = selection.reference
            return ConnectionFeedbackPayload(
                retrievalRequestId = interactionId,
                connectionId = selection.connectionId.orEmpty(),
                statementId = selection.statementId.orEmpty(),
                vote = vote(feedback),
                feedbackReason = if (feedback == previousFeedback) previousReason else null,
                channel = reference.discoveryChannel,
                rank = selection.rank,
                retrievalMode = panel.retrievalMode,
                sourceDocumentId = sourcePassage.documentId,
                targetDocumentId = reference.location.documentId,
                sourceCategory = categoryOf(sourcePassage.documentId),
                targetCategory = categoryOf(reference.location.documentId),
            )
        }
    }
}
