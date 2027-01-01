package dev.entangle.app.core

import dev.entangle.app.domain.ContextualReference
import dev.entangle.app.domain.ReferencePanelState
import dev.entangle.app.domain.SourcePassage

/** The selected reference plus the ids derived for telemetry and diagnostics. */
internal data class ReferenceSelection(
    val reference: ContextualReference,
    val index: Int,
    val rank: Int,
    val sourcePassage: SourcePassage?,
    val connectionId: String?,
    val statementId: String?,
) {
    companion object {
        fun from(
            panel: ReferencePanelState,
            referenceId: String,
        ): ReferenceSelection? {
            val index = panel.references.indexOfFirst { it.id == referenceId }
            val reference = panel.references.getOrNull(index) ?: return null
            val rank = if (reference.rankIndex > 0) reference.rankIndex else index + 1
            val sourcePassage = panel.sourcePassage
            val connectionId = sourcePassage?.let { reference.resolvedConnectionId(it.id) }
            return ReferenceSelection(
                reference = reference,
                index = index,
                rank = rank,
                sourcePassage = sourcePassage,
                connectionId = connectionId,
                statementId = connectionId?.let { reference.resolvedStatementId(it, rank) },
            )
        }
    }
}
