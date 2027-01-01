package dev.entangle.app

import android.os.Bundle
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.test.platform.app.InstrumentationRegistry
import com.google.android.gms.auth.api.identity.AuthorizationResult
import dev.entangle.app.core.AppState
import dev.entangle.app.data.CloudPreferences
import dev.entangle.app.data.GoogleDriveAuthorization
import dev.entangle.app.domain.CloudSettingsSummary
import dev.entangle.app.features.onboarding.OnboardingScreen
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeFalse
import org.junit.Rule
import org.junit.Test

class DriveOnboardingTest {
    @get:Rule val compose = createComposeRule()

    @Test
    fun driveCanBeSkippedAndDeviceImportIsAvailable() {
        var imports = 0
        var finished = false
        compose.setContent {
            MaterialTheme {
                OnboardingScreen(
                    AppState(cloudSettings = CloudSettingsSummary(googleDriveConfigured = true)),
                    {},
                    {},
                    { imports++ },
                    { finished = true },
                    {},
                )
            }
        }
        compose.onNodeWithTag("onboardingNext").performClick()
        compose.onNodeWithText("Google Drive not connected").assertIsDisplayed()
        compose.onNodeWithText("Skip for now").performClick()
        compose.onNodeWithTag("onboardingPickFiles").performClick()
        compose.onNodeWithTag("onboardingNext").performClick()
        compose.onNodeWithTag("onboardingFinish").performClick()
        compose.runOnIdle {
            assertEquals(1, imports)
            assertTrue(finished)
        }
    }

    @Test
    fun unconfiguredBuildSkipsDriveStepAndDrivePicker() {
        compose.setContent {
            MaterialTheme {
                OnboardingScreen(
                    state = AppState(),
                    onConnectDrive = {},
                    onSelectDriveBooks = {},
                    onImportBooks = {},
                    onFinish = {},
                    onImportRecoveryFile = {},
                )
            }
        }

        compose.onNodeWithTag("onboardingNext").performClick()
        compose.onNodeWithTag("onboardingPickFiles").assertIsDisplayed()
        compose.onNodeWithTag("pickDriveBooks").assertDoesNotExist()
    }

    @Test
    fun connectedAccountIsDisplayedAndPickerCanOpen() {
        val state = mutableStateOf(AppState(cloudSettings = CloudSettingsSummary(googleDriveConfigured = true)))
        var pickerOpens = 0
        compose.setContent {
            MaterialTheme {
                OnboardingScreen(
                    state = state.value,
                    onConnectDrive = {
                        state.value =
                            state.value.copy(
                                cloudSettings =
                                    CloudSettingsSummary(
                                        googleDriveConfigured = true,
                                        googleDriveConnected = true,
                                        googleAccountEmail = "reader@example.com",
                                    ),
                            )
                    },
                    onSelectDriveBooks = { pickerOpens++ },
                    onImportBooks = {},
                    onFinish = {},
                    onImportRecoveryFile = {},
                )
            }
        }
        compose.onNodeWithTag("onboardingNext").performClick()
        compose.onNodeWithTag("connectDrive").performClick()
        compose.onNodeWithText("Connected as reader@example.com").assertIsDisplayed()
        compose.onNodeWithTag("onboardingNext").performClick()
        compose.onNodeWithTag("pickDriveBooks").performClick()
        compose.runOnIdle { assertEquals(1, pickerOpens) }
    }

    @Test
    fun unconfiguredBuildCannotStartDriveAuthorization() =
        runBlocking {
            assumeFalse(BuildConfig.GOOGLE_DRIVE_ENABLED)
            val context = InstrumentationRegistry.getInstrumentation().targetContext
            val preferences = CloudPreferences(context, "test-unconfigured-drive")
            val authorization = GoogleDriveAuthorization(context, preferences)
            val failure = runCatching { authorization.start(pickBooks = true, switchAccount = false) }.exceptionOrNull()
            assertTrue(failure?.message.orEmpty().contains("signing SHA-1"))
            assertTrue(!preferences.summary().googleDriveConnected)
        }

    @Test
    fun acceptsOnlyTheRequestedDriveFileScope() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val authorization = GoogleDriveAuthorization(context, CloudPreferences(context, "test-drive-grant"))

        fun response(vararg scopes: String): AuthorizationResult =
            AuthorizationResult(null, "test-access", null, scopes.toList(), null, null, Bundle())

        val fileScope = GoogleDriveAuthorization.DRIVE_FILE_SCOPE
        assertEquals("test-access", authorization.grantedToken(response(fileScope)))
        assertTrue(runCatching { authorization.grantedToken(response()) }.isFailure)
        assertTrue(runCatching { authorization.grantedToken(response(fileScope, "https://www.googleapis.com/auth/drive")) }.isFailure)
    }
}
