package dev.entangle.app

import androidx.compose.ui.test.assertIsOn
import androidx.compose.ui.test.doubleClick
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.isEnabled
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performScrollToKey
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.performTouchInput
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.uiautomator.UiDevice
import dev.entangle.app.data.IngestionWorker
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import uniffi.entangle_android.ConnectionFeedback
import uniffi.entangle_android.Engine
import java.io.File
import java.util.UUID

class KnowledgeAssistantTest {
    @get:Rule val compose = createAndroidComposeRule<MainActivity>()

    @Test
    fun graphEvidencePathAndAssistantOpenTheIndexedSources() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val run = UUID.randomUUID().toString()
        val directory = File(context.cacheDir, "research-$run").apply { mkdirs() }
        val ids = listOf("primer-$run", "reference-$run")
        val titles = listOf("Wiring primer $run", "Wiring reference $run")
        val text = "Radial nerve arises from posterior cord. Radial nerve supplies triceps brachii."
        val database = File(context.noBackupFilesDir, "knowledge/library.sqlite").apply { parentFile!!.mkdirs() }
        Engine.open(database.absolutePath).use { engine ->
            try {
                ids.forEachIndexed { index, id ->
                    val file = File(directory, "$id.txt").apply { writeText(text) }
                    engine.registerDocument(id, titles[index], file.absolutePath, "text/plain")
                    check(engine.processDocument(id, 32u).state == "ready")
                    IngestionWorker.enqueue(context, id)
                }
                val source = engine.passages(ids.first(), null).first()
                val concept = engine.conceptsForPassage(source.id).first { it.id == "c:radial nerve" }
                val graph = engine.graphOverview(concept.id, 1u, emptyList(), null, 16u)
                val edge = graph.edges.first { it.sourceConceptId == concept.id || it.targetConceptId == concept.id }
                val otherId = if (edge.sourceConceptId == concept.id) edge.targetConceptId else edge.sourceConceptId
                val other = graph.nodes.first { it.concept.id == otherId }.concept
                val evidence = engine.graphEvidence(edge.relationshipId, null, null, 10u).items.first()
                val ui = UiDevice.getInstance(InstrumentationRegistry.getInstrumentation())
                compose.onNodeWithTag("openKnowledge").performClick()
                compose.onNodeWithTag("knowledgeQuery").performTextInput(concept.label)
                ui.pressBack()
                waitForTag("concept-${concept.id}")
                compose.onNodeWithTag("concept-${concept.id}").performClick()
                waitForTag("knowledgeMap")
                compose.onNodeWithTag("conceptGraph").performScrollToKey(edge.relationshipId)
                compose.onNodeWithTag("graph-edge-${edge.relationshipId}").performScrollTo().performClick()
                waitForTag("read-source-${evidence.passage.id}")
                compose.onNodeWithTag("read-source-${evidence.passage.id}").performScrollTo().performClick()
                waitForTag("passage-${evidence.passage.id}")
                ui.pressBack()
                waitForTag("graphEvidence")
                ui.pressBack()
                compose.onNodeWithTag("graphPathMode").performClick()
                compose.onNodeWithTag("graphPathQuery").performTextInput(other.label)
                ui.pressBack()
                waitForTag("path-${other.id}")
                compose.onNodeWithTag("path-${other.id}").performScrollTo().performClick()
                compose.waitUntil(
                    10_000,
                ) { compose.onAllNodesWithTag("graph-edge-${edge.relationshipId}").fetchSemanticsNodes().isNotEmpty() }
                compose.onNodeWithContentDescription("Back").performClick()
                compose.onNodeWithContentDescription("Back").performClick()
                waitForTag("openAssistant")
                compose.onNodeWithTag("openAssistant").performClick()
                compose.onNodeWithTag("assistantQuestion").performTextInput("Compare radial nerve")
                ui.pressBack()
                compose.onNodeWithTag("assistantAsk").performScrollTo().performClick()
                val expected = engine.searchEvidence("radial nerve", 8u).first()
                compose.waitUntil(20_000) {
                    compose.onAllNodesWithTag("assistantAnswer").fetchSemanticsNodes().isNotEmpty()
                }
                compose.onNodeWithTag("assistantResults").performScrollToKey(expected.id)
                compose.onNodeWithTag("read-source-${expected.id}").performClick()
                waitForTag("passage-${expected.id}")
            } finally {
                engine.documents().filter { it.id in ids }.forEach { engine.removeDocument(it.id) }
                directory.deleteRecursively()
            }
        }
    }

    private fun waitForTag(tag: String) {
        compose.waitUntil(20_000) { compose.onAllNodesWithTag(tag).fetchSemanticsNodes().isNotEmpty() }
    }

    @Test
    fun indexedSourcesDriveReaderConnectionsAndBookSearchWithoutSuggestions() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val run = UUID.randomUUID().toString()
        val directory = File(context.cacheDir, "knowledge-$run").apply { mkdirs() }
        val ids = listOf("origin-$run", "clinical-$run")
        val titles = listOf("Nerve anatomy $run", "Clinical findings $run")
        val texts =
            listOf(
                "Radial nerve arises from posterior cord. Radial nerve supplies triceps brachii.",
                "Radial nerve injury causes wrist drop. Radial nerve supplies triceps brachii.\n\n" +
                    "A separate chapter describes ankle mobility.",
            )
        val database = File(context.noBackupFilesDir, "knowledge/library.sqlite").apply { parentFile!!.mkdirs() }
        Engine.open(database.absolutePath).use { engine ->
            try {
                ids.forEachIndexed { index, id ->
                    val file = File(directory, "$id.txt").apply { writeText(texts[index]) }
                    engine.registerDocument(id, titles[index], file.absolutePath, "text/plain")
                    check(engine.processDocument(id, 32u).state == "ready")
                    IngestionWorker.enqueue(context, id)
                }
                compose.onNodeWithTag("librarySearch").performTextInput(titles.first())
                UiDevice.getInstance(InstrumentationRegistry.getInstrumentation()).pressBack()
                compose.waitUntil(20_000) { compose.onAllNodesWithTag("document-${ids.first()}").fetchSemanticsNodes().isNotEmpty() }
                compose.onNodeWithTag("nav-Knowledge").assertDoesNotExist()
                compose.onNodeWithTag("nav-Assistant").assertDoesNotExist()
                val concept = engine.concepts("radial nerve", 100u).first { it.id == "c:radial nerve" }
                assertTrue(engine.graph(concept.id).isNotEmpty())
                compose.onNodeWithTag("document-${ids.first()}").performScrollTo().performClick()
                compose.onNodeWithTag("referenceSheet").assertDoesNotExist()
                val passage = engine.passages(ids.first(), null).first()
                compose.waitUntil(10_000) { compose.onAllNodesWithTag("passage-${passage.id}").fetchSemanticsNodes().isNotEmpty() }
                // Wait for the indexed link lookup, then double-tap the actual passage.
                compose.waitForIdle()
                compose.mainClock.advanceTimeBy(1000)
                compose.onNodeWithTag("passage-${passage.id}").performTouchInput { doubleClick() }
                waitForTag("referenceResultsReady")
                val related = engine.passageRelations(passage.id, 40u).first { it.passage.documentId == ids.last() }
                compose.onNodeWithTag("referenceList").performScrollToKey(related.passage.id)
                compose.onNodeWithText(titles.last()).assertExists()
                val helpful = "helpful-${related.passage.id}"
                compose.onNodeWithTag("referenceList").performScrollToNode(hasTestTag(helpful))
                compose.onNodeWithTag(helpful).performClick()
                compose.waitUntil(10_000) {
                    engine.passageRelations(passage.id, 40u).any {
                        it.passage.id == related.passage.id && it.feedback == ConnectionFeedback.HELPFUL
                    }
                }
                compose.onNodeWithText("Close").performClick()
                compose.onNodeWithTag("passage-${passage.id}").performTouchInput { doubleClick() }
                waitForTag("referenceResultsReady")
                compose.onNodeWithTag("referenceList").performScrollToNode(hasTestTag(helpful))
                compose.onNodeWithTag(helpful).assertIsOn()
                val read = "readRelated-${related.passage.id}"
                val second = engine.passages(ids.last(), null)[1]
                compose.onNodeWithTag("referenceList").performScrollToNode(hasTestTag(read))
                compose.onNodeWithTag(read).performClick()
                waitForTag("sheetPassage-${related.passage.id}")
                pressEnabled("sheetNextPassage")
                waitForTag("sheetPassage-${second.id}")
                // Exploring another book in the sheet keeps its saved full-reader location intact.
                assertTrue(engine.documents().first { it.id == ids.last() }.pageIndex == 0u)
                pressEnabled("sheetPreviousPassage")
                pressEnabled("sheetConnections")
                val nestedRead = "readRelated-${passage.id}"
                waitForTag("referenceResultsReady")
                compose.onNodeWithTag("referenceList").performScrollToNode(hasTestTag(nestedRead))
                compose.onNodeWithTag(nestedRead).performClick()
                waitForTag("sheetPassage-${passage.id}")
                compose.onNodeWithTag("referenceBack").performClick()
                waitForTag("referenceList")
                compose.onNodeWithTag("referenceBack").performClick()
                waitForTag("sheetPassage-${related.passage.id}")
                UiDevice.getInstance(InstrumentationRegistry.getInstrumentation()).pressBack()
                waitForTag("referenceList")
                compose.onNodeWithTag("referenceList").performScrollToNode(hasTestTag(read))
                compose.onNodeWithTag(read).performClick()
                pressEnabled("sheetNextPassage")
                compose.onNodeWithTag("referenceFullscreen").performClick()
                compose.onNodeWithTag("referenceSheet").assertDoesNotExist()
                waitForTag("passage-${second.id}")
                runCatching { compose.onNodeWithTag("showReaderControls").performClick() }
                compose.onNodeWithTag("readerBookSearch").performClick()
                compose.onNodeWithTag("bookSearchQuery").performTextInput(titles.first())
                compose.onNodeWithTag("switchBook-${ids.first()}").performClick()
                compose.waitUntil(10_000) {
                    compose.onAllNodesWithTag("readerBookSearch").fetchSemanticsNodes().isNotEmpty() ||
                        compose.onAllNodesWithTag("showReaderControls").fetchSemanticsNodes().isNotEmpty()
                }
            } finally {
                engine.documents().filter { it.id in ids }.forEach { engine.removeDocument(it.id) }
                directory.deleteRecursively()
            }
        }
    }

    private fun pressEnabled(tag: String) {
        val button = hasTestTag(tag) and isEnabled()
        compose.waitUntil(10_000) { compose.onAllNodes(button).fetchSemanticsNodes().isNotEmpty() }
        compose.onNode(button).performClick()
    }
}
