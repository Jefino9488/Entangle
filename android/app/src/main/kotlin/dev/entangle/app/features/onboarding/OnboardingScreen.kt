package dev.entangle.app.features.onboarding

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import dev.entangle.app.R
import dev.entangle.app.core.AppState
import dev.entangle.app.data.UserProfileStatsStore
import dev.entangle.app.domain.ReadingSettings
import dev.entangle.app.ui.DriveConnectionDetails
import dev.entangle.app.ui.DriveHeading
import dev.entangle.app.ui.DriveImportStatus
import dev.entangle.app.ui.EntangleConnectedToggleGroup
import dev.entangle.app.ui.driveConnectionStatus

@Composable
internal fun OnboardingScreen(
    state: AppState,
    onConnectDrive: () -> Unit,
    onSelectDriveBooks: () -> Unit,
    onImportBooks: () -> Unit,
    onFinish: () -> Unit,
    onImportRecoveryFile: () -> Unit,
    onSaveProfile: (name: String, dailyGoalMinutes: Int) -> Unit = { _, _ -> },
) {
    var step by rememberSaveable { mutableIntStateOf(0) }
    var profileName by rememberSaveable(state.userProfile.displayName) { mutableStateOf(state.userProfile.displayName) }
    var dailyGoalMinutes by rememberSaveable(state.userProfile.dailyGoalMinutes) {
        mutableIntStateOf(state.userProfile.dailyGoalMinutes.coerceIn(15, 120))
    }
    BackHandler(enabled = step > 0) { step-- }
    Scaffold { padding ->
        Box(Modifier.fillMaxSize().padding(padding), contentAlignment = Alignment.Center) {
            LazyColumn(
                Modifier
                    .widthIn(max = 520.dp)
                    .fillMaxWidth()
                    .padding(horizontal = 24.dp)
                    .testTag("onboardingScreen"),
                verticalArrangement = Arrangement.spacedBy(16.dp),
            ) {
                if (step == 0) {
                    val previewProfileId = UserProfileStatsStore.generateProfileId(profileName, state.userProfile.installId)
                    item { Text(stringResource(R.string.onboarding_welcome_title), style = MaterialTheme.typography.headlineMedium) }
                    item { Text(stringResource(R.string.onboarding_welcome_body)) }
                    item {
                        Surface(
                            shape = RoundedCornerShape(16.dp),
                            color = MaterialTheme.colorScheme.surfaceContainerLow,
                            modifier = Modifier.fillMaxWidth(),
                        ) {
                            Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                                Text(stringResource(R.string.onboarding_profile_title), style = MaterialTheme.typography.titleSmall)
                                OutlinedTextField(
                                    value = profileName,
                                    onValueChange = { profileName = it.take(40) },
                                    label = { Text(stringResource(R.string.onboarding_profile_name_label)) },
                                    placeholder = { Text(stringResource(R.string.onboarding_profile_name_hint)) },
                                    singleLine = true,
                                    modifier = Modifier.fillMaxWidth().testTag("onboardingProfileNameInput"),
                                )
                                Text(
                                    stringResource(R.string.onboarding_profile_id, previewProfileId),
                                    style = MaterialTheme.typography.labelMedium,
                                    color = MaterialTheme.colorScheme.primary,
                                    modifier = Modifier.testTag("onboardingProfileIdPreview"),
                                )
                                Text(
                                    stringResource(R.string.onboarding_profile_id_explanation),
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                                Text(stringResource(R.string.onboarding_daily_goal), style = MaterialTheme.typography.labelLarge)
                                val goalLabels =
                                    ReadingSettings.READING_GOAL_PRESETS_MINUTES
                                        .map { it to stringResource(R.string.onboarding_goal_minutes, it) }
                                        .toMap()
                                EntangleConnectedToggleGroup(
                                    items = ReadingSettings.READING_GOAL_PRESETS_MINUTES,
                                    selected = { dailyGoalMinutes == it },
                                    label = { goalLabels.getValue(it) },
                                    itemTag = { "onboardingGoalChip-$it" },
                                    onSelect = { dailyGoalMinutes = it },
                                    contentPadding = PaddingValues(horizontal = 8.dp, vertical = 8.dp),
                                    modifier = Modifier.fillMaxWidth(),
                                )
                            }
                        }
                    }
                    item {
                        @OptIn(ExperimentalMaterial3ExpressiveApi::class)
                        Button(
                            onClick = {
                                onSaveProfile(profileName, dailyGoalMinutes)
                                step = 1
                            },
                            shapes = ButtonDefaults.shapes(),
                            modifier = Modifier.testTag("onboardingNext"),
                        ) { Text(stringResource(R.string.onboarding_get_started)) }
                    }
                    item { TextButton(onClick = onImportRecoveryFile) { Text(stringResource(R.string.onboarding_import_recovery)) } }
                }
                if (step == 1) {
                    item { DriveHeading() }
                    item { Text(stringResource(R.string.onboarding_connect_drive_body)) }
                    item {
                        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) { DriveConnectionDetails(state) }
                    }
                    if (!state.cloudSettings.googleDriveConnected) {
                        item {
                            @OptIn(ExperimentalMaterial3ExpressiveApi::class)
                            OutlinedButton(
                                onClick = onConnectDrive,
                                shapes = ButtonDefaults.shapes(),
                                enabled = !state.cloudBusy,
                                modifier = Modifier.testTag("connectDrive"),
                            ) {
                                Text(stringResource(R.string.onboarding_connect_drive))
                            }
                        }
                    }
                    item {
                        @OptIn(ExperimentalMaterial3ExpressiveApi::class)
                        Button(
                            onClick = { step = 2 },
                            shapes = ButtonDefaults.shapes(),
                            modifier = Modifier.testTag("onboardingNext"),
                        ) {
                            Text(
                                stringResource(
                                    if (state.cloudSettings.googleDriveConnected) {
                                        R.string.onboarding_continue
                                    } else {
                                        R.string.onboarding_skip
                                    },
                                ),
                            )
                        }
                    }
                }
                if (step == 2) {
                    item { Text(stringResource(R.string.onboarding_add_books_title), style = MaterialTheme.typography.headlineMedium) }
                    item { Text(stringResource(R.string.onboarding_add_books_body)) }
                    item {
                        @OptIn(ExperimentalMaterial3ExpressiveApi::class)
                        Button(
                            onClick = onImportBooks,
                            shapes = ButtonDefaults.shapes(),
                            enabled = !state.importing,
                            modifier = Modifier.testTag("onboardingPickFiles"),
                        ) {
                            Text(stringResource(R.string.onboarding_import_device))
                        }
                    }
                    item {
                        @OptIn(ExperimentalMaterial3ExpressiveApi::class)
                        OutlinedButton(
                            onClick = onSelectDriveBooks,
                            shapes = ButtonDefaults.shapes(),
                            enabled = !state.cloudBusy,
                            modifier = Modifier.testTag("pickDriveBooks"),
                        ) {
                            Text(stringResource(R.string.onboarding_select_drive_books))
                        }
                    }
                    item {
                        @OptIn(ExperimentalMaterial3ExpressiveApi::class)
                        Button(
                            onClick = { step = 3 },
                            shapes = ButtonDefaults.shapes(),
                            modifier = Modifier.testTag("onboardingNext"),
                        ) { Text(stringResource(R.string.onboarding_continue)) }
                    }
                }
                if (step == 3) {
                    val drive = state.documents.count { it.sourceProvider.startsWith("google_drive") }
                    val indexed = state.documents.count { it.isIndexed }
                    item { Text(stringResource(R.string.onboarding_ready_title), style = MaterialTheme.typography.headlineMedium) }
                    item { Text(driveConnectionStatus(state.cloudSettings)) }
                    item { Text(stringResource(R.string.onboarding_library_counts, state.documents.size - drive, drive)) }
                    item { Text(stringResource(R.string.onboarding_searchable_offline, indexed)) }
                    item {
                        @OptIn(ExperimentalMaterial3ExpressiveApi::class)
                        Button(
                            onClick = onFinish,
                            shapes = ButtonDefaults.shapes(),
                            modifier = Modifier.testTag("onboardingFinish"),
                        ) { Text(stringResource(R.string.onboarding_open_library)) }
                    }
                }
                if (step > 0) {
                    item { TextButton(onClick = { step-- }) { Text(stringResource(R.string.onboarding_back)) } }
                }
                item {
                    if (state.cloudBusy || state.importing) LinearProgressIndicator(Modifier.fillMaxWidth())
                    if (step >= 2) DriveImportStatus(state)
                    state.cloudNotice?.let { Text(it, style = MaterialTheme.typography.bodySmall) }
                    state.error?.let { Text(it, color = MaterialTheme.colorScheme.error) }
                }
            }
        }
    }
}
