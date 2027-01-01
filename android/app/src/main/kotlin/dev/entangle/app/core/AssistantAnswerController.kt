package dev.entangle.app.core

import dev.entangle.app.domain.AssistantAnswer
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch

/** Answer generation used by [AssistantAnswerController]. */
internal fun interface AssistantAnswerSource {
    suspend fun answer(
        question: String,
        useModel: Boolean,
        documentIds: List<String>,
    ): AssistantAnswer
}

/**
 * Owns one assistant request at a time.
 *
 * The job is injected so the ViewModel keeps ownership of cancellation (the "cancel answer"
 * action also cancels native generation), while this class owns the loading/answer/error
 * transitions and is unit-testable.
 */
internal class AssistantAnswerController(
    private val job: JobOwner,
    private val source: AssistantAnswerSource,
    private val state: () -> AppState,
    private val update: ((AppState) -> AppState) -> Unit,
    private val onError: suspend (Exception) -> Unit,
) {
    fun ask(
        question: String,
        useModel: Boolean,
        documentIds: List<String>,
    ) {
        if (question.isBlank() || state().assistantLoading) return
        update { it.copy(assistantLoading = true, assistantAnswer = null, error = null) }
        job.launch {
            try {
                try {
                    val answer = source.answer(question, useModel, documentIds)
                    update { it.copy(assistantAnswer = answer) }
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (error: Exception) {
                    onError(error)
                }
            } finally {
                update { it.copy(assistantLoading = false) }
            }
        }
    }
}
