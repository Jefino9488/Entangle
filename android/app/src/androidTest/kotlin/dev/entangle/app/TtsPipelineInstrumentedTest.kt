package dev.entangle.app

import androidx.compose.material3.MaterialTheme
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsOff
import androidx.compose.ui.test.assertIsOn
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.text.TextRange
import androidx.test.ext.junit.runners.AndroidJUnit4
import dev.entangle.app.domain.ReadingSettings
import dev.entangle.app.domain.SourcePassage
import dev.entangle.app.features.reader.PassageContent
import dev.entangle.app.tts.NarrationProfile
import dev.entangle.app.tts.TtsModelManagerState
import dev.entangle.app.ui.TtsSettingsSheet
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class TtsPipelineInstrumentedTest {
    @get:Rule val compose = createComposeRule()

    @Test
    fun ttsSettingsSheetPresentsFreyaDefaultAndExplicitKokoroCpuWarningGate() {
        var allowKokoroCpu = false
        var chosenProfile: NarrationProfile? = null
        var previewClicked = false
        compose.setContent {
            MaterialTheme {
                TtsSettingsSheet(
                    settings = ReadingSettings(ttsAllowKokoroCpuAdvanced = allowKokoroCpu),
                    modelState = TtsModelManagerState(),
                    onSelectEnginePreference = {},
                    onSelectNarrationProfile = { chosenProfile = it },
                    onSelectVoice = { _, _ -> },
                    onChangeSpeed = {},
                    onToggleAllowKokoroCpu = { allowKokoroCpu = it },
                    onDownloadVariant = {},
                    onCancelDownload = {},
                    onVerifyVariant = {},
                    onRemoveVariant = {},
                    onPreviewVoice = { previewClicked = true },
                    onDismiss = {},
                )
            }
        }

        compose.onNodeWithText("Everyday · Natural & fast").assertIsDisplayed()
        compose.onNodeWithTag("ttsTab-kokoro_82m").performClick()
        compose.onNodeWithTag("allowKokoroCpuSwitch").assertIsOff()
        compose.onNodeWithTag("kokoroCpuDownloadButton").assertDoesNotExist()

        compose.onNodeWithTag("ttsProfile-audiobook").performClick()
        assertEquals(NarrationProfile.AUDIOBOOK_READING, chosenProfile)

        compose.onNodeWithText("Preview voice").performScrollTo().performClick()
        assertTrue(previewClicked)

        compose.onNodeWithTag("allowKokoroCpuSwitch").performClick()
        assertTrue(allowKokoroCpu)
    }

    @Test
    fun ttsSettingsSheetRevealsKokoroCpuDownloadWhenExplicitlyEnabled() {
        var previewedText: String? = null
        compose.setContent {
            MaterialTheme {
                TtsSettingsSheet(
                    settings = ReadingSettings(ttsAllowKokoroCpuAdvanced = true),
                    modelState = TtsModelManagerState(),
                    previewSamples = listOf("Habits are the compound interest of self-improvement."),
                    onSelectEnginePreference = {},
                    onSelectNarrationProfile = {},
                    onSelectVoice = { _, _ -> },
                    onChangeSpeed = {},
                    onToggleAllowKokoroCpu = {},
                    onDownloadVariant = {},
                    onCancelDownload = {},
                    onVerifyVariant = {},
                    onRemoveVariant = {},
                    onPreviewVoice = {},
                    onPreviewSample = { previewedText = it },
                    onDismiss = {},
                )
            }
        }
        compose.onNodeWithTag("allowKokoroCpuSwitch").assertIsOn()
        compose.onNodeWithTag("kokoroCpuDownloadButton").performScrollTo().assertIsDisplayed()
        compose.onNodeWithText("Sample from current page").performScrollTo().assertIsDisplayed()
        compose.onNodeWithText("Preview voice").performScrollTo().performClick()
        assertEquals("Habits are the compound interest of self-improvement.", previewedText)
    }

    @Test
    fun passageContentPreservesOriginalWordingWithActiveWordHighlight() {
        val raw = "The patient received 5 mg of H₂O in 2026."
        val passage =
            SourcePassage(
                id = "p-ui-1",
                documentId = "doc-ui-1",
                documentTitle = "Sample",
                editionId = "ed-1",
                section = "Intro",
                pageNumber = 1,
                ordinal = 0,
                text = raw,
                startOffset = null,
                endOffset = null,
                extractionMethod = "epub",
                processingVersion = "1",
            )
        compose.setContent {
            MaterialTheme {
                PassageContent(
                    passage = passage,
                    pageIndex = 0,
                    annotations = emptyList(),
                    selected = false,
                    onSelectPassage = {},
                    onSaveAnnotation = {},
                    isTtsActive = true,
                    activeWordRange = TextRange(21, 25),
                    onListenFromSelection = { _, _ -> },
                )
            }
        }
        compose.onNodeWithTag("passage-p-ui-1").assertIsDisplayed()
        compose.onNodeWithText(raw).assertIsDisplayed()
    }
}
