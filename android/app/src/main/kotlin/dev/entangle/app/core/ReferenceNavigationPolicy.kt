package dev.entangle.app.core

import dev.entangle.app.domain.BottomReaderState
import dev.entangle.app.domain.ReferencePanelState

/** Result of pressing back inside the reference panel. */
internal data class ReferenceBackOutcome(
    val panel: ReferencePanelState?,
    val bottomReaderToShow: BottomReaderState?,
    val cancelPendingReview: Boolean,
)

/**
 * Reference-panel back navigation.
 *
 * The panel first unwinds its own reading/selection/previous chain. When that chain is exhausted
 * and the panel was opened from the bottom reader, the panel closes and the reader is shown again.
 */
internal object ReferenceNavigationPolicy {
    fun back(
        panel: ReferencePanelState,
        currentBottomReader: BottomReaderState?,
    ): ReferenceBackOutcome {
        val cancelPendingReview = panel.reading == null && panel.selectedReferenceId == null
        val previous = panel.back()
        return if (previous == null && panel.returnReader != null) {
            ReferenceBackOutcome(
                panel = null,
                bottomReaderToShow = currentBottomReader ?: panel.returnReader,
                cancelPendingReview = cancelPendingReview,
            )
        } else {
            ReferenceBackOutcome(
                panel = previous,
                bottomReaderToShow = null,
                cancelPendingReview = cancelPendingReview,
            )
        }
    }
}
