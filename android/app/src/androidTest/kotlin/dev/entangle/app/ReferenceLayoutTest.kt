package dev.entangle.app

import androidx.compose.foundation.layout.heightIn
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.windowsizeclass.WindowWidthSizeClass
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsOff
import androidx.compose.ui.test.assertIsOn
import androidx.compose.ui.test.doubleClick
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.unit.dp
import dev.entangle.app.core.AppState
import dev.entangle.app.domain.PassageLink
import dev.entangle.app.domain.ReadingSettings
import dev.entangle.app.domain.ReferencePanelState
import dev.entangle.app.features.reader.ReaderWorkspace
import dev.entangle.app.features.references.ReferencePanel
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test

class ReferenceLayoutTest {
    @get:Rule val compose = createComposeRule()

    @Test fun localResultIsVisibleWhileReviewCanBeStoppedAndRetried() {
        NativeSourceFixture().use { fixture ->
            val source = fixture.passages(fixture.primaryId).first()
            val references = fixture.references()
            val state = mutableStateOf(ReferencePanelState("Connections", references, null, sourcePassage = source, reviewLoading = true))
            compose.setContent {
                MaterialTheme {
                    ReferencePanel(
                        state.value,
                        {},
                        {},
                        {},
                        Modifier.heightIn(max = 450.dp),
                        onStopReview = {
                            state.value =
                                state.value.copy(reviewLoading = false, reviewNotice = "AI review stopped.", reviewRetryable = true)
                        },
                        onRetryReview = {
                            state.value = state.value.copy(reviewLoading = true, reviewNotice = null, reviewRetryable = false)
                        },
                    )
                }
            }
            compose.onNodeWithTag("related-${references.first().id}").assertIsDisplayed()
            compose.onNodeWithText("Stop").performClick()
            compose.onNodeWithText("AI review stopped.").assertExists()
            compose.onNodeWithTag("related-${references.first().id}").assertIsDisplayed()
            compose.onNodeWithText("Retry").performClick()
            compose.onNodeWithText("AI reviewing").assertExists()
        }
    }

    @Test fun compactSheetPreviewAndDismissPreserveReaderScroll() = verifyLayout(WindowWidthSizeClass.Compact)

    @Test fun expandedSheetPreviewAndDismissPreserveReaderScroll() = verifyLayout(WindowWidthSizeClass.Expanded)

    @Test fun connectionThumbsAreMutuallyExclusiveAndCanBeCleared() {
        NativeSourceFixture().use { fixture ->
            val source = fixture.passages(fixture.primaryId).first()
            val reference = fixture.references().first()
            val state = mutableStateOf(ReferencePanelState("Connections", listOf(reference), null, sourcePassage = source))
            compose.setContent {
                MaterialTheme {
                    ReferencePanel(
                        state.value,
                        {},
                        {},
                        {},
                        Modifier.heightIn(max = 450.dp),
                        onFeedback = { id, vote ->
                            state.value = state.value.copy(references = listOf(reference.copy(feedback = vote)))
                            assertEquals(reference.id, id)
                        },
                    )
                }
            }
            val helpful = compose.onNodeWithTag("helpful-${reference.id}")
            val unhelpful = compose.onNodeWithTag("unhelpful-${reference.id}")
            helpful.assertIsOff().performClick().assertIsOn()
            unhelpful.assertIsOff().performClick().assertIsOn()
            helpful.assertIsOff()
            unhelpful.performClick().assertIsOff()
        }
    }

    private fun verifyLayout(width: WindowWidthSizeClass) {
        NativeSourceFixture().use { fixture ->
            val references = fixture.references()
            val passages = fixture.passages(fixture.primaryId)
            assertTrue(references.isNotEmpty())
            val links =
                fixture.engine.passageLinks(fixture.primaryId, 1u).map {
                    PassageLink(it.passageId, it.conceptId, it.label, it.startOffset.toInt(), it.endOffset.toInt())
                }
            val state =
                mutableStateOf(
                    AppState(
                        loading = false,
                        documents = listOf(fixture.document(fixture.primaryId), fixture.document(fixture.secondaryId)),
                        selectedDocument = fixture.document(fixture.primaryId),
                        passages = passages,
                        preview = fixture.preview(),
                        readingSettings = ReadingSettings(originalPdf = false),
                        passageLinks = links,
                    ),
                )
            compose.setContent {
                MaterialTheme {
                    ReaderWorkspace(
                        state.value,
                        width,
                        {},
                        { page, offset ->
                            state.value =
                                state.value.copy(
                                    selectedDocument = state.value.selectedDocument!!.copy(pageIndex = page, scrollOffset = offset),
                                )
                        },
                        {},
                        {},
                        {},
                        {},
                        {},
                        {},
                        { id ->
                            state.value = state.value.copy(referencePanel = state.value.referencePanel!!.copy(selectedReferenceId = id))
                        },
                        {
                            state.value = state.value.copy(referencePanel = state.value.referencePanel!!.back())
                        },
                        { state.value = state.value.copy(referencePanel = null) },
                        {},
                        onPassageRelations = { source ->
                            state.value =
                                state.value.copy(
                                    referencePanel = ReferencePanelState("Connections", references, null, sourcePassage = source),
                                )
                        },
                        onReadReference = { source ->
                            state.value = state.value.copy(referencePanel = state.value.referencePanel!!.copy(reading = source))
                        },
                        loadReferenceWindow = { id -> fixture.engine.readingWindow(id).map { it.domain() } },
                    )
                }
            }
            val passage = passages.last()
            compose.onNodeWithTag("passage-${passage.id}").performScrollTo()
            compose.mainClock.advanceTimeBy(500)
            val before = scrollOffset()
            assertTrue("The source text should have scrolled", before > 0)
            compose.onNodeWithTag("passage-${passage.id}").performTouchInput { doubleClick() }
            compose.onNodeWithTag("referenceSheet").assertExists()
            compose.onNodeWithTag("referenceList").performScrollToNode(hasTestTag("open-${references.first().id}"))
            compose.onNodeWithTag("open-${references.first().id}").performClick()
            compose.onNodeWithTag("referencePreview").assertExists()
            val read = "readRelated-${references.first().id}"
            compose.onNodeWithTag("referencePreview").performScrollToNode(hasTestTag(read))
            compose.onNodeWithTag(read).performClick()
            compose.onNodeWithTag("sheetPassage-${references.first().id}").assertExists()
            compose.onNodeWithTag("referenceBack").performClick()
            compose.onNodeWithTag("referencePreview").assertExists()
            compose.onNodeWithTag("referenceBack").performClick()
            compose.onNodeWithTag("referenceList").assertExists()
            compose.onNodeWithText("Close").performClick()
            compose.mainClock.advanceTimeBy(500)
            compose.onNodeWithTag("referenceSheet").assertDoesNotExist()
            assertEquals(before, scrollOffset(), 0.1f)
        }
    }

    private fun scrollOffset() =
        compose
            .onNodeWithTag("primaryReaderScroll")
            .fetchSemanticsNode()
            .config[SemanticsProperties.VerticalScrollAxisRange]
            .value()
}
