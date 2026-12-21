package dev.entangle.app.core

import dev.entangle.app.domain.BottomReaderState
import dev.entangle.app.domain.ConnectionGroup
import dev.entangle.app.domain.ReferencePanelState

/**
 * Owns reference-panel state transitions and the panel job.
 *
 * The ViewModel keeps only telemetry/diagnostics around the returned [ReferenceSelection], so the
 * navigation rules and panel-tree updates are unit-testable without Android state.
 */
internal class ReferencePanelController(
    private val job: JobOwner,
    private val panel: () -> ReferencePanelState?,
    private val applyPanel: (ReferencePanelState?) -> Unit,
    private val bottomReader: () -> BottomReaderState?,
    private val restoreBottomReader: (BottomReaderState) -> Unit,
) {
    fun current(): ReferencePanelState? = panel()

    /** Selects [id] even when it is not in the list, matching the previous behaviour. */
    fun select(id: String): ReferenceSelection? {
        val selection = panel()?.let { ReferenceSelection.from(it, id) }
        applyPanel(panel()?.copy(selectedReferenceId = id))
        return selection
    }

    fun selectGroup(group: ConnectionGroup) {
        applyPanel(panel()?.copy(selectedGroup = group))
    }

    fun update(transform: (ReferencePanelState) -> ReferencePanelState) {
        applyPanel(panel()?.let(transform))
    }

    fun updateFeedback(
        pair: Set<String>,
        transform: (ReferencePanelState, String) -> ReferencePanelState,
    ) {
        applyPanel(panel()?.let { ReferencePanelTree.updateTrail(it, pair, transform) })
    }

    fun back() {
        val current = panel() ?: return
        val outcome = ReferenceNavigationPolicy.back(current, bottomReader())
        if (outcome.cancelPendingReview) job.cancel()
        applyPanel(outcome.panel)
        outcome.bottomReaderToShow?.let(restoreBottomReader)
    }

    fun dismiss() {
        job.cancel()
        applyPanel(null)
    }
}
