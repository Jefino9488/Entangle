package dev.entangle.app.core

import dev.entangle.app.domain.ReferencePanelState
import dev.entangle.app.domain.SourcePassage
import dev.entangle.app.telemetry.TelemetryRedactor

/**
 * Identity of one bottom-reader opening, used to attribute outcome telemetry.
 *
 * Previously eight separate fields on the ViewModel; grouping them makes the derived
 * request/connection/statement ids a single tested unit.
 */
internal data class BottomReaderAttribution(
    val requestId: String,
    val connectionId: String,
    val statementId: String,
    val channel: String,
    val rank: Int,
    val sourceDocumentId: String?,
    val startedMs: Long,
) {
    companion object {
        fun from(
            passage: SourcePassage,
            returnPanel: ReferencePanelState?,
            activeInteractionId: String?,
            nowMs: Long,
        ): BottomReaderAttribution {
            val matchedRef = returnPanel?.references?.find { it.id == passage.id }
            val sourcePassage = returnPanel?.sourcePassage
            val requestId =
                returnPanel?.retrievalRequestId?.ifBlank { activeInteractionId.orEmpty() }
                    ?: activeInteractionId.orEmpty()
            val rank =
                matchedRef?.let { ref ->
                    if (ref.rankIndex > 0) {
                        ref.rankIndex
                    } else {
                        val index = returnPanel?.references?.indexOfFirst { it.id == ref.id } ?: -1
                        (index.takeIf { it >= 0 } ?: 0) + 1
                    }
                } ?: 0
            val connectionId =
                when {
                    sourcePassage != null && matchedRef != null -> matchedRef.resolvedConnectionId(sourcePassage.id)
                    matchedRef != null ->
                        matchedRef.connectionId.ifBlank {
                            TelemetryRedactor.connectionId(sourcePassage?.id.orEmpty(), passage.id, matchedRef.discoveryChannel)
                        }
                    else -> TelemetryRedactor.connectionId(sourcePassage?.id.orEmpty(), passage.id, "DIRECT")
                }
            val statementId =
                matchedRef?.resolvedStatementId(connectionId, rank)
                    ?: TelemetryRedactor.statementId(connectionId, emptyList(), "DIRECT", rank)
            return BottomReaderAttribution(
                requestId = requestId,
                connectionId = connectionId,
                statementId = statementId,
                channel = matchedRef?.discoveryChannel ?: "DIRECT",
                rank = rank,
                sourceDocumentId = sourcePassage?.documentId,
                startedMs = nowMs,
            )
        }
    }
}
