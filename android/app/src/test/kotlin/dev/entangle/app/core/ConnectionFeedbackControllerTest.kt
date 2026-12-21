package dev.entangle.app.core

import dev.entangle.app.domain.ConnectionFeedback
import dev.entangle.app.domain.ContextualReference
import dev.entangle.app.domain.ReferencePanelState
import dev.entangle.app.domain.SourceLocation
import dev.entangle.app.domain.SourcePassage
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancel
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

class ConnectionFeedbackControllerTest {
    private val scope = CoroutineScope(Dispatchers.Unconfined + Job())
    private val store = ConnectionFeedbackStore()
    private var panel: ReferencePanelState? = null
    private lateinit var panels: ReferencePanelController
    private lateinit var controller: ConnectionFeedbackController
    private val persisted = mutableListOf<Triple<String, String, ConnectionFeedback?>>()
    private val completions = mutableListOf<ConnectionFeedbackCompletion>()
    private var gate: CompletableDeferred<Unit>? = null
    private var failure: Exception? = null

    @Before
    fun setUp() {
        panels =
            ReferencePanelController(
                job = JobOwner(scope),
                panel = { panel },
                applyPanel = { panel = it },
                bottomReader = { null },
                restoreBottomReader = {},
            )
        panel = panel(reference("r1"))
        controller =
            ConnectionFeedbackController(
                scope = scope,
                store = store,
                panels = panels,
                persist = { source, target, feedback ->
                    gate?.await()
                    failure?.let { throw it }
                    persisted += Triple(source, target, feedback)
                },
                categoryOf = { "cat-$it" },
                failureNotice = { "failed" },
                onCompleted = { completions += it },
            )
    }

    @After
    fun tearDown() {
        scope.cancel()
    }

    @Test
    fun successfulFeedbackPersistsReportsAndUpdatesThePanel() {
        controller.submit("r1", ConnectionFeedback.HELPFUL, activeInteractionId = "req-1")

        assertEquals(listOf(Triple("src", "r1", ConnectionFeedback.HELPFUL)), persisted)
        val completion = completions.single()
        assertEquals("up", completion.payload.vote)
        assertEquals("req-1", completion.payload.retrievalRequestId)
        assertEquals(ConnectionFeedback.HELPFUL, panel?.references?.single()?.feedback)
        assertTrue(panel?.feedbackSaving.orEmpty().isEmpty())
    }

    @Test
    fun aDuplicatePairIsIgnoredWhileInFlight() {
        gate = CompletableDeferred()
        controller.submit("r1", ConnectionFeedback.HELPFUL, null)
        controller.submit("r1", ConnectionFeedback.UNHELPFUL, null)
        gate?.complete(Unit)

        assertEquals(1, persisted.size)
        assertEquals(ConnectionFeedback.HELPFUL, persisted.single().third)
    }

    @Test
    fun failureShowsTheNoticeAndClearsSaving() {
        failure = IllegalStateException("write failed")

        controller.submit("r1", ConnectionFeedback.HELPFUL, null)

        assertEquals("failed", panel?.feedbackNotice)
        assertTrue(panel?.feedbackSaving.orEmpty().isEmpty())
        assertTrue(completions.isEmpty())
    }

    @Test
    fun unknownTargetDoesNothing() {
        controller.submit("missing", ConnectionFeedback.HELPFUL, null)

        assertTrue(persisted.isEmpty())
        assertNull(panel?.feedbackNotice)
    }

    @Test
    fun noPanelDoesNothing() {
        panel = null

        controller.submit("r1", ConnectionFeedback.HELPFUL, null)

        assertTrue(persisted.isEmpty())
    }

    private fun panel(vararg refs: ContextualReference) =
        ReferencePanelState(
            concept = "concept",
            references = refs.toList(),
            selectedReferenceId = null,
            sourcePassage = passage("src"),
        )

    private fun reference(id: String) =
        ContextualReference(
            id = id,
            documentTitle = "Target",
            location =
                SourceLocation(
                    documentId = "doc-target",
                    editionId = "doc-target:initial",
                    section = null,
                    pageNumber = 1,
                    startOffset = null,
                    endOffset = null,
                    extractionMethod = "plain",
                    processingVersion = "v1",
                ),
            excerpt = "excerpt",
            explanation = "explanation",
            relationshipType = null,
            verificationStatus = "observed",
        )

    private fun passage(id: String) =
        SourcePassage(
            id = id,
            documentId = "doc-$id",
            documentTitle = "Book",
            editionId = "doc-$id:initial",
            section = null,
            pageNumber = 1,
            ordinal = 0,
            text = "text",
            startOffset = null,
            endOffset = null,
            extractionMethod = "plain",
            processingVersion = "v1",
        )
}
