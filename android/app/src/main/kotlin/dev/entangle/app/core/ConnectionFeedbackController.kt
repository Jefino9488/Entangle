package dev.entangle.app.core

import dev.entangle.app.domain.ConnectionFeedback
import dev.entangle.app.domain.ContextualReference
import dev.entangle.app.domain.SourcePassage
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch

/** Everything the ViewModel needs to report after a feedback write completes. */
internal data class ConnectionFeedbackCompletion(
    val payload: ConnectionFeedbackPayload,
    val interactionId: String,
    val sourcePassage: SourcePassage,
    val reference: ContextualReference,
    val feedback: ConnectionFeedback?,
)

/**
 * Runs the connection-feedback write flow.
 *
 * Resolves the target reference, rejects duplicate in-flight pairs, persists under the shared
 * store lock while updating the panel, and always clears the saving flag. Telemetry, stats and
 * diagnostics stay in [onCompleted] on the ViewModel side.
 */
internal class ConnectionFeedbackController(
    private val scope: CoroutineScope,
    private val store: ConnectionFeedbackStore,
    private val panels: ReferencePanelController,
    private val persist: suspend (source: String, target: String, feedback: ConnectionFeedback?) -> Unit,
    private val categoryOf: (String) -> String,
    private val failureNotice: () -> String,
    private val onCompleted: (ConnectionFeedbackCompletion) -> Unit,
) {
    fun submit(
        target: String,
        feedback: ConnectionFeedback?,
        activeInteractionId: String?,
    ) {
        val panel = panels.current() ?: return
        val sourcePassage = panel.sourcePassage ?: return
        val source = sourcePassage.id
        if (source == target) return
        val selection = ReferenceSelection.from(panel, target) ?: return
        if (selection.connectionId == null || selection.statementId == null) return
        val pair = setOf(source, target)
        if (!store.begin(pair)) return
        panels.update { it.copy(feedbackSaving = it.feedbackSaving + target, feedbackNotice = null) }
        val interactionId = panel.retrievalRequestId.ifBlank { activeInteractionId.orEmpty() }
        val payload =
            ConnectionFeedbackPayload.from(
                panel = panel,
                selection = selection,
                sourcePassage = sourcePassage,
                feedback = feedback,
                interactionId = interactionId,
                categoryOf = categoryOf,
                previousFeedback = selection.reference.feedback,
                previousReason = selection.reference.feedbackReason,
            )
        scope.launch {
            try {
                store.withLock {
                    persist(source, target, feedback)
                    onCompleted(
                        ConnectionFeedbackCompletion(
                            payload = payload,
                            interactionId = interactionId,
                            sourcePassage = sourcePassage,
                            reference = selection.reference.copy(feedbackReason = null),
                            feedback = feedback,
                        ),
                    )
                    panels.updateFeedback(pair) { current, related ->
                        current.withUpdatedReference(related) {
                            it.copy(
                                feedback = feedback,
                                feedbackReason = if (feedback == it.feedback) it.feedbackReason else null,
                            )
                        }
                    }
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                panels.updateFeedback(pair) { current, _ -> current.copy(feedbackNotice = failureNotice()) }
            } finally {
                store.end(pair)
                panels.updateFeedback(pair) { current, related -> current.copy(feedbackSaving = current.feedbackSaving - related) }
            }
        }
    }
}
