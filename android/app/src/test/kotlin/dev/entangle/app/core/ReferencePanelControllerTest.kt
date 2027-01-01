package dev.entangle.app.core

import dev.entangle.app.domain.BottomReaderState
import dev.entangle.app.domain.ConnectionGroup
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
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

class ReferencePanelControllerTest {
    private val scope = CoroutineScope(Dispatchers.Unconfined + Job())
    private val job = JobOwner(scope)
    private var panel: ReferencePanelState? = null
    private var bottomReader: BottomReaderState? = null
    private val restoredReaders = mutableListOf<BottomReaderState>()
    private lateinit var controller: ReferencePanelController
    private val source = passage("src")

    @Before
    fun setUp() {
        controller =
            ReferencePanelController(
                job = job,
                panel = { panel },
                applyPanel = { panel = it },
                bottomReader = { bottomReader },
                restoreBottomReader = { restoredReaders += it },
            )
    }

    @After
    fun tearDown() {
        scope.cancel()
    }

    @Test
    fun selectUpdatesThePanelAndReturnsTheDerivedSelection() {
        val reference = reference("r1", rankIndex = 4)
        panel = panel(reference)

        val selection = controller.select("r1")

        assertEquals("r1", panel?.selectedReferenceId)
        assertEquals(4, selection?.rank)
    }

    @Test
    fun selectingAnUnknownIdStillRecordsIt() {
        panel = panel(reference("r1"))

        assertNull(controller.select("missing"))
        assertEquals("missing", panel?.selectedReferenceId)
    }

    @Test
    fun selectGroupUpdatesThePanel() {
        panel = panel(reference("r1"))

        controller.selectGroup(ConnectionGroup.SIMILAR_MEANING)

        assertEquals(ConnectionGroup.SIMILAR_MEANING, panel?.selectedGroup)
    }

    @Test
    fun updateAppliesToTheCurrentPanel() {
        panel = panel(reference("r1"))

        controller.update { it.copy(concept = "renamed") }

        assertEquals("renamed", panel?.concept)
    }

    @Test
    fun updateFeedbackWalksThePanelChain() {
        val root = panel(reference("r1")).copy(concept = "root")
        panel = panel(reference("r2")).copy(concept = "leaf", previous = root)

        controller.updateFeedback(setOf("src", "target")) { current, _ ->
            current.copy(concept = "${current.concept}!")
        }

        assertEquals("leaf!", panel?.concept)
        assertEquals("root!", panel?.previous?.concept)
    }

    @Test
    fun backRestoresTheBottomReaderAndCancelsWhenExhausted() {
        val returned = BottomReaderState(sessionId = "returned")
        panel = panel(reference("r1")).copy(returnReader = returned)
        job.launch { CompletableDeferred<Unit>().await() }

        controller.back()

        assertNull(panel)
        assertEquals(listOf(returned), restoredReaders)
        assertFalse(job.isActive)
    }

    @Test
    fun backWithAReadingSelectionKeepsTheJob() {
        panel = panel(reference("r1")).copy(reading = source)
        job.launch { CompletableDeferred<Unit>().await() }

        controller.back()

        assertEquals(null, panel?.reading)
        assertTrue(job.isActive)
    }

    @Test
    fun dismissCancelsAndClears() {
        panel = panel(reference("r1"))

        controller.dismiss()

        assertNull(panel)
        assertFalse(job.isActive)
    }

    private fun panel(vararg refs: ContextualReference) =
        ReferencePanelState(
            concept = "concept",
            references = refs.toList(),
            selectedReferenceId = null,
            sourcePassage = source,
        )

    private fun reference(
        id: String,
        rankIndex: Int = 0,
    ) = ContextualReference(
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
        rankIndex = rankIndex,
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
