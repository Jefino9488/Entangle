package dev.entangle.app.features.onboarding

import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import dev.entangle.app.data.LocalLibraryRepository
import dev.entangle.app.domain.BookFolder
import dev.entangle.app.domain.DomainProfile

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun OnboardingScreen(
    profiles: List<DomainProfile>,
    initialDomainId: String,
    bookFolders: List<BookFolder> = emptyList(),
    onAddFolder: (Uri) -> Unit = {},
    onImportBooks: (List<Uri>) -> Unit = {},
    onCreateCustomDomain: (name: String, description: String, categoriesCsv: String, vocabCsv: String) -> Unit,
    onFinish: (domainId: String, aiOptIn: Boolean) -> Unit,
) {
    var step by rememberSaveable { mutableIntStateOf(0) }
    var selectedDomainId by rememberSaveable(profiles) {
        mutableStateOf(
            profiles.firstOrNull { it.isActive }?.id
                ?: profiles.firstOrNull { it.id == initialDomainId }?.id
                ?: profiles.firstOrNull()?.id
                ?: "general",
        )
    }
    var aiOptIn by rememberSaveable { mutableStateOf(false) }
    var showCustomSheet by rememberSaveable { mutableStateOf(false) }
    var customName by rememberSaveable { mutableStateOf("") }
    var customDesc by rememberSaveable { mutableStateOf("") }
    var customCats by rememberSaveable { mutableStateOf("") }
    var customVocab by rememberSaveable { mutableStateOf("") }
    val folderPicker =
        rememberLauncherForActivityResult(ActivityResultContracts.OpenDocumentTree()) { uri ->
            uri?.let(onAddFolder)
        }
    val filesPicker =
        rememberLauncherForActivityResult(ActivityResultContracts.OpenMultipleDocuments()) { uris ->
            if (uris.isNotEmpty()) onImportBooks(uris)
        }

    if (showCustomSheet) {
        ModalBottomSheet(
            onDismissRequest = { showCustomSheet = false },
            sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
        ) {
            Column(
                Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 12.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                Text("Create custom domain", style = MaterialTheme.typography.titleLarge)
                OutlinedTextField(
                    customName,
                    { customName = it },
                    label = { Text("Domain name (e.g. Law, Physics)") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )
                OutlinedTextField(
                    customDesc,
                    { customDesc = it },
                    label = { Text("Description") },
                    modifier = Modifier.fillMaxWidth(),
                )
                OutlinedTextField(
                    customCats,
                    { customCats = it },
                    label = { Text("Starter collections (comma-separated)") },
                    modifier = Modifier.fillMaxWidth(),
                )
                OutlinedTextField(
                    customVocab,
                    { customVocab = it },
                    label = { Text("Key relationship verbs (comma-separated)") },
                    modifier = Modifier.fillMaxWidth(),
                )
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
                    TextButton(onClick = { showCustomSheet = false }) { Text("Cancel") }
                    Button(
                        onClick = {
                            if (customName.isNotBlank()) {
                                onCreateCustomDomain(customName, customDesc, customCats, customVocab)
                                val newId = "custom:${customName.trim().lowercase().replace(Regex("[^a-z0-9]+"), "-")}"
                                selectedDomainId = newId
                                showCustomSheet = false
                            }
                        },
                        enabled = customName.isNotBlank(),
                    ) { Text("Create") }
                }
            }
        }
    }

    Scaffold { padding ->
        Column(
            modifier =
                Modifier
                    .fillMaxSize()
                    .padding(padding)
                    .padding(24.dp)
                    .testTag("onboardingScreen"),
            verticalArrangement = Arrangement.SpaceBetween,
        ) {
            when (step) {
                0 -> {
                    Column(verticalArrangement = Arrangement.spacedBy(16.dp)) {
                        Spacer(Modifier.height(24.dp))
                        Text(
                            "Welcome to Entangle",
                            style = MaterialTheme.typography.headlineMedium.copy(fontFamily = FontFamily.Serif),
                        )
                        Text(
                            "An offline-first personal research space where your books become interconnected, evidence-grounded knowledge.",
                            style = MaterialTheme.typography.bodyLarge,
                        )
                        Card(
                            colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant),
                        ) {
                            Column(
                                modifier = Modifier.padding(16.dp),
                                verticalArrangement = Arrangement.spacedBy(8.dp),
                            ) {
                                Text("Reading-First Philosophy", style = MaterialTheme.typography.titleMedium)
                                Text(
                                    "Every concept and connection links directly back to the exact passage and page in your books—no fabricated claims, no forced AI summaries.",
                                    style = MaterialTheme.typography.bodyMedium,
                                )
                            }
                        }
                    }
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
                        Button(onClick = { step = 1 }, modifier = Modifier.testTag("onboardingNext")) {
                            Text("Get started")
                        }
                    }
                }

                1 -> {
                    Column(
                        modifier = Modifier.weight(1f),
                        verticalArrangement = Arrangement.spacedBy(12.dp),
                    ) {
                        Text(
                            "How will you use Entangle?",
                            style = MaterialTheme.typography.headlineSmall.copy(fontFamily = FontFamily.Serif),
                        )
                        Text(
                            "Choose a domain profile to set up starter bookshelf categories and conceptual relationships. You can customize or switch anytime.",
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                        LazyColumn(
                            modifier = Modifier.weight(1f),
                            verticalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            items(profiles, key = { it.id }) { profile ->
                                val selected = profile.id == selectedDomainId
                                Card(
                                    onClick = { selectedDomainId = profile.id },
                                    border =
                                        if (selected) {
                                            BorderStroke(2.dp, MaterialTheme.colorScheme.primary)
                                        } else {
                                            BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant)
                                        },
                                    modifier = Modifier.fillMaxWidth().testTag("domain-${profile.id}"),
                                ) {
                                    Column(
                                        modifier = Modifier.padding(14.dp),
                                        verticalArrangement = Arrangement.spacedBy(4.dp),
                                    ) {
                                        Text(profile.name, style = MaterialTheme.typography.titleMedium)
                                        if (profile.description.isNotBlank()) {
                                            Text(
                                                profile.description,
                                                style = MaterialTheme.typography.bodySmall,
                                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                            )
                                        }
                                        if (profile.defaultCategories.isNotEmpty()) {
                                            Text(
                                                "Categories: ${profile.defaultCategories.joinToString(", ") { it.name }}",
                                                style = MaterialTheme.typography.labelSmall,
                                                color = MaterialTheme.colorScheme.primary,
                                            )
                                        }
                                    }
                                }
                            }
                            item {
                                OutlinedButton(
                                    onClick = { showCustomSheet = true },
                                    modifier = Modifier.fillMaxWidth(),
                                ) {
                                    Text("+ Create custom domain")
                                }
                            }
                        }
                    }
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                        TextButton(onClick = { step = 0 }) { Text("Back") }
                        Button(onClick = { step = 2 }, modifier = Modifier.testTag("onboardingNext")) {
                            Text("Continue")
                        }
                    }
                }

                else -> {
                    Column(verticalArrangement = Arrangement.spacedBy(16.dp)) {
                        Spacer(Modifier.height(16.dp))
                        Text(
                            "Library Folders & AI",
                            style = MaterialTheme.typography.headlineSmall.copy(fontFamily = FontFamily.Serif),
                        )
                        Card(
                            colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant),
                        ) {
                            Column(
                                Modifier.fillMaxWidth().padding(16.dp),
                                verticalArrangement = Arrangement.spacedBy(8.dp),
                            ) {
                                Text("Point to your book folder (optional)", style = MaterialTheme.typography.titleMedium)
                                Text(
                                    "Already have PDFs, EPUBs, or DOCX books in a folder? Select a folder or multiple files to import and index them automatically.",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                                if (bookFolders.isNotEmpty()) {
                                    Text(
                                        "Linked: ${bookFolders.joinToString(", ") { it.label }}",
                                        style = MaterialTheme.typography.labelMedium,
                                        color = MaterialTheme.colorScheme.primary,
                                    )
                                }
                                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                    OutlinedButton(
                                        onClick = { folderPicker.launch(null) },
                                        modifier = Modifier.testTag("onboardingPickFolder"),
                                    ) { Text("Choose folder") }
                                    TextButton(
                                        onClick = { filesPicker.launch(LocalLibraryRepository.supportedTypes.toTypedArray()) },
                                        modifier = Modifier.testTag("onboardingPickFiles"),
                                    ) { Text("Pick books") }
                                }
                            }
                        }
                        Card(
                            colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant),
                        ) {
                            Row(
                                modifier = Modifier.fillMaxWidth().padding(16.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.SpaceBetween,
                            ) {
                                Column(Modifier.weight(1f).padding(end = 12.dp)) {
                                    Text("Enable optional AI assistance", style = MaterialTheme.typography.titleMedium)
                                    Text(
                                        "When enabled, AI proposals appear with an 'AI-Proposed' badge and exact source quotes for you to confirm or dismiss.",
                                        style = MaterialTheme.typography.bodySmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    )
                                }
                                Switch(checked = aiOptIn, onCheckedChange = { aiOptIn = it })
                            }
                        }
                    }
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                        TextButton(onClick = { step = 1 }) { Text("Back") }
                        Button(
                            onClick = { onFinish(selectedDomainId, aiOptIn) },
                            modifier = Modifier.testTag("onboardingFinish"),
                        ) {
                            Text("Start reading")
                        }
                    }
                }
            }
        }
    }
}
