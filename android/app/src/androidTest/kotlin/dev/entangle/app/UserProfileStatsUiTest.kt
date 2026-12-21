package dev.entangle.app

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextReplacement
import androidx.compose.ui.unit.dp
import dev.entangle.app.core.AppState
import dev.entangle.app.domain.BookReadingStat
import dev.entangle.app.domain.ReadingStatsSummary
import dev.entangle.app.domain.UserProfile
import dev.entangle.app.features.onboarding.OnboardingScreen
import dev.entangle.app.ui.HomeActionsFab
import dev.entangle.app.ui.ProfileCornerAvatar
import dev.entangle.app.ui.ProfileStatsSheet
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test

class UserProfileStatsUiTest {
    @get:Rule val compose = createComposeRule()

    @Test
    fun onboardingCapturesProfileNameAndGoalWithLiveUniqueId() {
        var savedName = ""
        var savedGoal = 0
        compose.setContent {
            MaterialTheme {
                OnboardingScreen(
                    state =
                        AppState(
                            userProfile =
                                UserProfile(
                                    installId = "93303bc2-0446-4960-99f8-0122ca77a7f8",
                                    profileId = "reader_9330",
                                    dailyGoalMinutes = 30,
                                ),
                        ),
                    onConnectDrive = {},
                    onSelectDriveBooks = {},
                    onImportBooks = {},
                    onFinish = {},
                    onImportRecoveryFile = {},
                    onSaveProfile = { name, goal ->
                        savedName = name
                        savedGoal = goal
                    },
                )
            }
        }

        compose.onNodeWithTag("onboardingProfileNameInput").performTextReplacement("Alex")
        compose.onNodeWithTag("onboardingProfileIdPreview").assertTextContains("alex_9330", substring = true)
        compose.onNodeWithTag("onboardingGoalChip-45").performClick()
        compose.onNodeWithTag("onboardingNext").performClick()
        // Confirm navigation moved to Google Drive step
        compose.onNodeWithText("Skip for now").assertIsDisplayed()

        compose.runOnIdle {
            assertEquals("Alex", savedName)
            assertEquals(45, savedGoal)
        }
    }

    @Test
    fun profileCornerAvatarFabMenuAndSheetWorkCleanly() {
        val profile =
            mutableStateOf(
                UserProfile(
                    displayName = "Alex",
                    profileId = "alex_9330",
                    installId = "93303bc2-0446-4960-99f8-0122ca77a7f8",
                    dailyGoalMinutes = 30,
                ),
            )
        val stats =
            ReadingStatsSummary(
                totalReadingMs = 90L * 60_000L, // 1.5 hrs
                todayReadingMs = 20L * 60_000L,
                thisWeekReadingMs = 90L * 60_000L,
                dailyGoalMinutes = 30,
                currentStreakDays = 4,
                longestStreakDays = 7,
                sessionsCount = 6,
                pagesTurned = 48,
                booksOpenedCount = 2,
                connectionsExplored = 11,
                feedbackSubmitted = 5,
                dictionaryLookups = 9,
                topBooks = listOf(BookReadingStat("b1", "Gray's Anatomy", 90L * 60_000L, pagesVisited = 48)),
            )
        val showSheet = mutableStateOf(false)
        val fabExpanded = mutableStateOf(false)
        var lastSaved: Pair<String, Int>? = null
        var importedClicked = false
        var driveClicked = false

        compose.setContent {
            MaterialTheme {
                Box(Modifier.fillMaxSize()) {
                    ProfileCornerAvatar(
                        displayName = profile.value.displayName,
                        onClick = { showSheet.value = true },
                        modifier = Modifier.align(Alignment.TopEnd).padding(16.dp),
                    )
                    HomeActionsFab(
                        expanded = fabExpanded.value,
                        onToggle = { fabExpanded.value = !fabExpanded.value },
                        canSync = true,
                        canImport = true,
                        canAddFolder = true,
                        onSync = { fabExpanded.value = false },
                        onImport = {
                            fabExpanded.value = false
                            importedClicked = true
                        },
                        onAddFolder = { fabExpanded.value = false },
                        onDrive = {
                            fabExpanded.value = false
                            driveClicked = true
                        },
                        modifier = Modifier.align(Alignment.BottomEnd).padding(16.dp),
                    )
                    if (showSheet.value) {
                        ProfileStatsSheet(
                            profile = profile.value,
                            stats = stats,
                            onSaveProfile = { name, goal ->
                                lastSaved = name to goal
                                profile.value = profile.value.copy(displayName = name, profileId = "maya_9330", dailyGoalMinutes = goal)
                            },
                            onResetStats = {},
                            onDismiss = { showSheet.value = false },
                        )
                    }
                }
            }
        }

        // FAB expands cleanly to show Sync, Add folder, Drive, and Import
        compose.onNodeWithTag("homeActionsFab").performClick()
        compose.onNodeWithTag("rescanFoldersButton").assertIsDisplayed()
        compose.onNodeWithTag("addBookFolder").assertIsDisplayed()
        compose.onNodeWithTag("libraryDrive").assertIsDisplayed()
        compose.onNodeWithTag("importDocument").performClick()
        compose.onNodeWithTag("homeActionsFab").performClick()
        compose.onNodeWithTag("libraryDrive").performClick()
        compose.runOnIdle {
            assertTrue(importedClicked)
            assertTrue(driveClicked)
        }

        // Circle profile opens stats sheet and updates profile
        compose.onNodeWithTag("openProfileStatsHome").assertTextContains("A", substring = true)
        compose.onNodeWithTag("openProfileStatsHome").performClick()

        compose.onNodeWithTag("statTotalRead").assertTextContains("1.5 hrs", substring = true)
        compose.onNodeWithTag("statPagesTurned").assertTextContains("48", substring = true)
        compose.onNodeWithTag("statConnectionsExplored").assertTextContains("11", substring = true)
        compose.onNodeWithTag("statLookups").assertTextContains("9", substring = true)
        compose.onNodeWithText("Gray's Anatomy").assertIsDisplayed()

        compose.onNodeWithTag("profileNameInput").performScrollTo().performTextReplacement("Maya")
        compose.onNodeWithTag("profileGoalChip-60").performScrollTo().performClick()
        compose.onNodeWithTag("saveProfileButton").performScrollTo().performClick()

        compose.runOnIdle {
            assertEquals("Maya" to 60, lastSaved)
        }
        compose.onNodeWithTag("profileUniqueIdText").assertTextContains("maya_9330", substring = true)
    }
}
