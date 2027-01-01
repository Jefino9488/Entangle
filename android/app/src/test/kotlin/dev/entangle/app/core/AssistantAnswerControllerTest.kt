package dev.entangle.app.core

import dev.entangle.app.domain.AssistantAnswer
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancel
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

class AssistantAnswerControllerTest {
    private val scope = CoroutineScope(Dispatchers.Unconfined + Job())
    private val job = JobOwner(scope)
    private var state = AppState(loading = false)
    private val errors = mutableListOf<Exception>()
    private var gate: CompletableDeferred<Unit>? = null
    private var failure: Exception? = null
    private val calls = mutableListOf<Pair<String, Boolean>>()
    private lateinit var controller: AssistantAnswerController

    @Before
    fun setUp() {
        controller =
            AssistantAnswerController(
                job = job,
                source = { question, useModel, _ ->
                    calls += question to useModel
                    gate?.await()
                    failure?.let { throw it }
                    AssistantAnswer(text = "answer: $question", sources = emptyList(), method = "fts")
                },
                state = { state },
                update = { transform -> state = transform(state) },
                onError = { errors += it },
            )
    }

    @After
    fun tearDown() {
        scope.cancel()
    }

    @Test
    fun answerIsPublishedAndLoadingCleared() {
        controller.ask("question", useModel = true, documentIds = listOf("d1"))

        assertEquals(listOf("question" to true), calls)
        assertEquals("answer: question", state.assistantAnswer?.text)
        assertFalse(state.assistantLoading)
    }

    @Test
    fun blankQuestionDoesNothing() {
        controller.ask("  ", useModel = false, documentIds = emptyList())

        assertTrue(calls.isEmpty())
        assertNull(state.assistantAnswer)
    }

    @Test
    fun aRequestWhileLoadingIsIgnored() {
        gate = CompletableDeferred()
        controller.ask("first", useModel = false, documentIds = emptyList())
        controller.ask("second", useModel = false, documentIds = emptyList())
        gate?.complete(Unit)

        assertEquals(listOf("first" to false), calls)
    }

    @Test
    fun failureIsReportedAndLoadingCleared() {
        failure = IllegalStateException("model failed")

        controller.ask("question", useModel = false, documentIds = emptyList())

        assertEquals(1, errors.size)
        assertFalse(state.assistantLoading)
        assertNull(state.assistantAnswer)
    }

    @Test
    fun cancellingTheJobClearsLoading() {
        gate = CompletableDeferred()
        controller.ask("question", useModel = false, documentIds = emptyList())
        job.cancel()
        gate?.complete(Unit)

        assertFalse(state.assistantLoading)
        assertNull(state.assistantAnswer)
    }
}
