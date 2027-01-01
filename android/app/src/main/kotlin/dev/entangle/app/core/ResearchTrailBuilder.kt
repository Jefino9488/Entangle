package dev.entangle.app.core

import dev.entangle.app.domain.ReferencePanelState
import dev.entangle.app.domain.ResearchTrailStep

/** Builds a saved research trail from a reference-panel history chain. */
internal object ResearchTrailBuilder {
    private const val EXCERPT_CHARS = 120

    /**
     * One step per panel that has a source passage, with contiguous step orders.
     *
     * The previous implementation used the index in the full chain, so panels without a source
     * passage left gaps (0, 2, 3) in the stored order.
     */
    fun steps(chain: List<ReferencePanelState>): List<ResearchTrailStep> =
        chain
            .mapNotNull { node ->
                val passage = node.sourcePassage ?: return@mapNotNull null
                ResearchTrailStep(
                    stepOrder = 0,
                    stepKind = "passage",
                    entityId = passage.id,
                    title =
                        buildString {
                            append(passage.documentTitle)
                            passage.pageNumber?.let { page -> append(" · p.$page") }
                        },
                    subtitle = node.concept,
                    note = passage.text.trim().take(EXCERPT_CHARS),
                )
            }.mapIndexed { index, step -> step.copy(stepOrder = index) }

    fun title(steps: List<ResearchTrailStep>): String =
        if (steps.size == 1) {
            steps.first().title
        } else {
            "${steps.first().title} → ${steps.last().title} (${steps.size} steps)"
        }
}
