package dev.entangle.app.core

import dev.entangle.app.domain.ReferencePanelState

/** Immutable helpers for the reference panel's `previous` chain. */
internal object ReferencePanelTree {
    /**
     * Applies [update] to every panel in the chain whose source passage belongs to [pair], passing
     * the other id of the pair. Panels that do not change keep their identity so Compose can skip
     * recomposition, and a panel with no source passage stops the walk.
     *
     * [pair] must contain exactly two ids.
     */
    fun updateTrail(
        panel: ReferencePanelState,
        pair: Set<String>,
        update: (ReferencePanelState, String) -> ReferencePanelState,
    ): ReferencePanelState {
        require(pair.size == 2) { "pair must contain the source and target ids" }
        val previous = panel.previous?.let { updateTrail(it, pair, update) }
        val current = if (previous === panel.previous) panel else panel.copy(previous = previous)
        val source = current.sourcePassage?.id ?: return current
        return if (source in pair) update(current, (pair - source).single()) else current
    }
}
