package dev.entangle.app

import androidx.compose.foundation.layout.Column
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.work.WorkInfo
import dev.entangle.app.ui.SemanticIndexSection
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import uniffi.entangle_android.SemanticModelRecord
import uniffi.entangle_android.SemanticProgressRecord

class SettingsSemanticUiTest {
    @get:Rule val compose = createComposeRule()

    @Test
    fun settingsDisplaysModelProgressStatesAndErrors() {
        val model =
            SemanticModelRecord(
                fingerprint = "a".repeat(64),
                modelId = "sentence-transformers/all-MiniLM-L6-v2",
                modelVersion = "xenova-int8-dynamic",
                dimensions = 384u,
                filesAvailable = true,
                autoIndex = false,
                lastError = null,
            )
        val progressState = mutableStateOf<SemanticProgressRecord?>(null)
        val workState = mutableStateOf<WorkInfo.State?>(null)
        val actionError = mutableStateOf<String?>(null)
        var started = false
        var paused = false
        compose.setContent {
            MaterialTheme {
                Column {
                    SemanticIndexSection(
                        progress = progressState.value,
                        workState = workState.value,
                        busy = false,
                        actionError = actionError.value,
                        onImport = {},
                        onRemove = {},
                        onStart = { started = true },
                        onPause = { paused = true },
                    )
                }
            }
        }
        compose.onNodeWithText("No model imported").assertIsDisplayed()
        compose.onNodeWithTag("importSemanticModelButton").assertIsDisplayed()

        progressState.value = SemanticProgressRecord(model = model, embeddedPassages = 0u, totalPassages = 100u)
        compose.onNodeWithText("sentence-transformers/all-MiniLM-L6-v2 · xenova-int8-dynamic").assertIsDisplayed()
        compose.onNodeWithText("Ready").assertIsDisplayed()
        compose.onNodeWithText("Waiting to start · 0 of 100 passages · 0%").assertIsDisplayed()
        compose.onNodeWithText("Start indexing").performClick()
        assertTrue(started)

        progressState.value = SemanticProgressRecord(model = model.copy(autoIndex = true), embeddedPassages = 32u, totalPassages = 100u)
        workState.value = WorkInfo.State.RUNNING
        compose.onNodeWithText("Indexing · 32 of 100 passages · 32%").assertIsDisplayed()
        compose.onNodeWithTag("cancelSemanticIndexButton").performClick()
        assertTrue(paused)

        workState.value = null
        progressState.value = SemanticProgressRecord(model = model.copy(autoIndex = false), embeddedPassages = 32u, totalPassages = 100u)
        compose.onNodeWithText("Paused · 32 of 100 passages · 32%").assertIsDisplayed()
        compose.onNodeWithText("Resume indexing").assertIsDisplayed()

        progressState.value =
            SemanticProgressRecord(
                model = model.copy(autoIndex = true, lastError = "Model file missing"),
                embeddedPassages = 32u,
                totalPassages = 100u,
            )
        compose.onNodeWithText("Indexing failed · 32 of 100 passages · 32%").assertIsDisplayed()
        compose.onNodeWithText("Model file missing").assertIsDisplayed()

        progressState.value = SemanticProgressRecord(model = model.copy(autoIndex = true), embeddedPassages = 100u, totalPassages = 100u)
        compose.onNodeWithText("Complete · 100 of 100 passages · 100%").assertIsDisplayed()
    }
}
