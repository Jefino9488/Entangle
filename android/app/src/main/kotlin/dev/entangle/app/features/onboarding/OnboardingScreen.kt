package dev.entangle.app.features.onboarding

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.material3.Button
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import dev.entangle.app.core.AppState
import dev.entangle.app.ui.DriveConnectionDetails
import dev.entangle.app.ui.DriveHeading
import dev.entangle.app.ui.DriveImportStatus
import dev.entangle.app.ui.driveConnectionStatus

@Composable
internal fun OnboardingScreen(
    state: AppState,
    onConnectDrive: () -> Unit,
    onSelectDriveBooks: () -> Unit,
    onImportBooks: () -> Unit,
    onFinish: () -> Unit,
    onImportRecoveryFile: () -> Unit,
) {
    var step by rememberSaveable { mutableIntStateOf(0) }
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
                    item { Text("Welcome to Entangle", style = MaterialTheme.typography.headlineMedium) }
                    item { Text("Your books, connected. Read your sources and discover related passages across your library.") }
                    item {
                        Button(onClick = { step = 1 }, modifier = Modifier.testTag("onboardingNext")) { Text("Get started") }
                    }
                    item { TextButton(onClick = onImportRecoveryFile) { Text("Import recovery file") } }
                }
                if (step == 1) {
                    item { DriveHeading() }
                    item { Text("Connect Drive to add books and read their original pages.") }
                    item {
                        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) { DriveConnectionDetails(state) }
                    }
                    if (!state.cloudSettings.googleDriveConnected) {
                        item {
                            OutlinedButton(
                                onClick = onConnectDrive,
                                enabled = !state.cloudBusy,
                                modifier = Modifier.testTag("connectDrive"),
                            ) {
                                Text("Connect Google Drive")
                            }
                        }
                    }
                    item {
                        Button(onClick = { step = 2 }, modifier = Modifier.testTag("onboardingNext")) {
                            Text(if (state.cloudSettings.googleDriveConnected) "Continue" else "Skip for now")
                        }
                    }
                }
                if (step == 2) {
                    item { Text("Add books", style = MaterialTheme.typography.headlineMedium) }
                    item { Text("Indexed books can be searched offline. Originals can stay in Google Drive.") }
                    item {
                        Button(onClick = onImportBooks, enabled = !state.importing, modifier = Modifier.testTag("onboardingPickFiles")) {
                            Text("Import books from this device")
                        }
                    }
                    item {
                        OutlinedButton(
                            onClick = onSelectDriveBooks,
                            enabled = !state.cloudBusy,
                            modifier = Modifier.testTag("pickDriveBooks"),
                        ) {
                            Text("Select books from Google Drive")
                        }
                    }
                    item {
                        Button(onClick = { step = 3 }, modifier = Modifier.testTag("onboardingNext")) { Text("Continue") }
                    }
                }
                if (step == 3) {
                    val drive = state.documents.count { it.sourceProvider.startsWith("google_drive") }
                    val indexed = state.documents.count { it.isIndexed }
                    item { Text("Ready to explore", style = MaterialTheme.typography.headlineMedium) }
                    item { Text(driveConnectionStatus(state.cloudSettings)) }
                    item { Text("${state.documents.size - drive} device books · $drive Drive books") }
                    item { Text("$indexed books searchable offline") }
                    item { Button(onClick = onFinish, modifier = Modifier.testTag("onboardingFinish")) { Text("Open library") } }
                }
                if (step > 0) {
                    item { TextButton(onClick = { step-- }) { Text("Back") } }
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
