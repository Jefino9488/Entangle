package dev.entangle.app

import androidx.compose.foundation.layout.heightIn
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsOn
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.unit.dp
import androidx.test.platform.app.InstrumentationRegistry
import dev.entangle.app.domain.ConnectionFeedback
import dev.entangle.app.domain.ContextualReference
import dev.entangle.app.domain.ReferencePanelState
import dev.entangle.app.domain.WordDefinition
import dev.entangle.app.domain.WordLookupState
import dev.entangle.app.features.reader.WordLookupSheet
import dev.entangle.app.features.references.ReferencePanel
import dev.entangle.app.telemetry.EntangleTelemetry
import dev.entangle.app.telemetry.FeedbackEvaluationStore
import dev.entangle.app.telemetry.PostHogTelemetryClient
import dev.entangle.app.telemetry.TelemetryPreferences
import dev.entangle.app.telemetry.TelemetryQueue
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import java.io.File

class TelemetryUiAcceptanceTest {
    @get:Rule val compose = createComposeRule()

    @Test
    fun impressionsFireOncePerRequestAfterOneSecondAndSurviveRecompositionWithoutClickInterference() {
        NativeSourceFixture().use { fixture ->
            val source = fixture.passages(fixture.primaryId).first()
            val references =
                fixture.references().take(2).mapIndexed { index, ref ->
                    ref.copy(
                        connectionId = ref.resolvedConnectionId(source.id),
                        statementId = ref.resolvedStatementId(ref.resolvedConnectionId(source.id), index + 1),
                        rankIndex = index + 1,
                    )
                }
            val state =
                mutableStateOf(
                    ReferencePanelState(
                        concept = "Connections",
                        references = references,
                        selectedReferenceId = null,
                        sourcePassage = source,
                        retrievalRequestId = "req_ui_test_1",
                        retrievalMode = "HYBRID_BINARY_INT8",
                    ),
                )

            val renderedCalls = mutableListOf<Int>()
            val impressedIds = mutableListOf<Pair<String, Int>>()
            val selectedIds = mutableListOf<String>()
            val dismissedIds = mutableListOf<String>()
            val feedbackCalls = mutableListOf<Triple<String, ConnectionFeedback?, String?>>()

            compose.setContent {
                MaterialTheme {
                    ReferencePanel(
                        state = state.value,
                        onSelectReference = { id -> selectedIds.add(id) },
                        onBackToList = {},
                        onDismiss = {},
                        modifier = Modifier.heightIn(max = 600.dp),
                        onFeedback = { id, vote ->
                            state.value =
                                state.value.copy(
                                    references =
                                        state.value.references.map {
                                            if (it.id == id) it.copy(feedback = vote, feedbackReason = null) else it
                                        },
                                )
                            feedbackCalls.add(Triple(id, vote, null))
                        },
                        onFeedbackReason = { id, vote, reason ->
                            state.value =
                                state.value.copy(
                                    references =
                                        state.value.references.map {
                                            if (it.id == id) it.copy(feedback = vote, feedbackReason = reason) else it
                                        },
                                )
                            feedbackCalls.add(Triple(id, vote, reason))
                        },
                        onDismissResult = { id ->
                            state.value = state.value.copy(dismissedReferenceIds = state.value.dismissedReferenceIds + id)
                            dismissedIds.add(id)
                        },
                        onResultsRendered = { _, visible -> renderedCalls.add(visible.size) },
                        onResultImpressed = { ref: ContextualReference, rank: Int, ratio: Float, dwellMs: Long ->
                            assertTrue(ratio >= 0.5f)
                            assertTrue(dwellMs >= 1_000L)
                            impressedIds.add(ref.resolvedConnectionId(source.id) to rank)
                        },
                    )
                }
            }

            // Before 1s threshold -> zero impressions
            compose.mainClock.advanceTimeBy(450L)
            compose.waitForIdle()
            assertEquals(0, impressedIds.size)

            // Cross 1s visibility threshold -> visible item impressed once
            compose.mainClock.advanceTimeBy(700L)
            compose.waitForIdle()
            val afterFirstSecond = impressedIds.toList()
            assertTrue(afterFirstSecond.isNotEmpty())
            assertEquals(afterFirstSecond.distinct().size, afterFirstSecond.size)

            // Force Compose recomposition without changing retrievalRequestId -> zero duplicate impressions
            state.value = state.value.copy(otherBooksOnly = false)
            compose.mainClock.advanceTimeBy(1_500L)
            compose.waitForIdle()
            assertEquals(afterFirstSecond.size, impressedIds.size)
            assertEquals(1, renderedCalls.size)

            // Thumbs-up + reason chip do NOT trigger onSelectReference
            val firstRef = references.first()
            compose.onNodeWithTag("helpful-${firstRef.id}").performClick()
            compose.onNodeWithTag("helpful-${firstRef.id}").assertIsOn()
            compose.onNodeWithTag("feedbackConfirmed-${firstRef.id}").assertIsDisplayed()
            compose.onNodeWithTag("reason-${firstRef.id}-relevant").performClick()
            compose.waitForIdle()

            assertTrue(selectedIds.isEmpty())
            assertTrue(feedbackCalls.any { it.first == firstRef.id && it.second == ConnectionFeedback.HELPFUL && it.third == "relevant" })

            // Dismiss hides result cleanly and fires dismiss callback
            compose.onNodeWithTag("dismiss-${firstRef.id}").performClick()
            compose.waitForIdle()
            assertEquals(listOf(firstRef.id), dismissedIds)
        }
    }

    @Test
    fun dictionaryAlternateMeaningSelectionAndFeedbackCaptureCorrectRank() {
        val state =
            mutableStateOf(
                WordLookupState(
                    term = "nerve",
                    headword = "nerve",
                    definitions =
                        listOf(
                            WordDefinition(
                                "any bundle of nerve fibers running to various organs",
                                "noun",
                                "Princeton WordNet 3.1",
                                "https://wordnet.princeton.edu/",
                            ),
                            WordDefinition("the courage to carry on", "noun", "Princeton WordNet 3.1", "https://wordnet.princeton.edu/"),
                        ),
                    loading = false,
                    lookupId = "dict_ui_1",
                    detectedDomain = "medical",
                    bookSubject = "Anatomy",
                    selectedSenseRank = 1,
                ),
            )
        val selectedRanks = mutableListOf<Int>()
        val senseVotes = mutableListOf<Pair<Int, String>>()

        compose.setContent {
            MaterialTheme {
                WordLookupSheet(
                    state = state.value,
                    onDismiss = {},
                    onRead = {},
                    onSelectSense = { rank ->
                        selectedRanks.add(rank)
                        state.value = state.value.copy(selectedSenseRank = rank)
                    },
                    onSenseFeedback = { rank, vote ->
                        senseVotes.add(rank to vote)
                        state.value = state.value.copy(senseFeedback = state.value.senseFeedback + (rank to vote))
                    },
                )
            }
        }

        // Select second (alternative) meaning
        compose.onNodeWithTag("dictionarySense-1").performClick()
        compose.onNodeWithTag("senseHelpful-1").performClick()
        compose.waitForIdle()

        assertTrue(2 in selectedRanks)
        assertEquals(listOf(2 to "up"), senseVotes)
        assertEquals(2, state.value.selectedSenseRank)
    }

    @Test
    fun androidContextInitializesPostHogSafelyAndGracefullyHandlesMissingKey() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val client = EntangleTelemetry.initialize(context)
        assertTrue(EntangleTelemetry.isInitialized())
        assertEquals(BuildConfig.TELEMETRY_DEFAULT_ENABLED, client.isTelemetryEnabled())
        assertFalse(client.installId().isBlank())

        // Persist install_id across fresh TelemetryPreferences instances on Android SharedPreferences
        val reloaded = TelemetryPreferences.create(context)
        assertEquals(client.installId(), reloaded.installId())

        // Missing API key degrades gracefully without throwing
        val dir = File(context.cacheDir, "telemetry_missing_key_test").apply { mkdirs() }
        val prefs = TelemetryPreferences.create(context)
        val noKeyTransport = PostHogTelemetryClient(context, apiKey = "", host = BuildConfig.POSTHOG_HOST)
        val missingKeyClient =
            dev.entangle.app.telemetry.EntangleTelemetryClient(
                preferences = prefs,
                queue = TelemetryQueue(dir),
                feedbackStore = FeedbackEvaluationStore(dir),
                transport = noKeyTransport,
            )
        missingKeyClient.start()
        assertFalse(noKeyTransport.isConfigured)
        assertNotNull(missingKeyClient.statusSnapshot())
        missingKeyClient.onRetrievalStarted("req-nokey", "d1", "p1", "General", "FP32_EXACT", 500, true)
        missingKeyClient.queue.awaitIdle()
        missingKeyClient.shutdown()
        dir.deleteRecursively()
    }
}
