package dev.entangle.app.features.knowledge

import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import dev.entangle.app.core.AppState
import dev.entangle.app.core.EntangleViewModel
import dev.entangle.app.domain.SourcePassage

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun AssistantScreen(
    state: AppState,
    viewModel: EntangleViewModel,
    onBack: () -> Unit,
    onRead: (SourcePassage) -> Unit,
) {
    var question by rememberSaveable { mutableStateOf("") }
    var localModel by rememberSaveable { mutableStateOf(false) }
    var confirmRemove by rememberSaveable { mutableStateOf(false) }
    var choosingBooks by rememberSaveable { mutableStateOf(false) }
    var showReviewInbox by rememberSaveable { mutableStateOf(false) }
    var bookIds by rememberSaveable { mutableStateOf(arrayListOf<String>()) }
    val indexedBooks = state.documents.filter { it.indexedPassages > 0 }
    val selectedBooks = indexedBooks.filter { it.id in bookIds }
    val model = state.model
    val useModel = localModel && model != null
    val focus = LocalFocusManager.current
    val importModel =
        rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri: Uri? ->
            uri?.let {
                localModel = true
                viewModel.importModel(it)
            }
        }
    if (confirmRemove) {
        ModalBottomSheet(
            onDismissRequest = { confirmRemove = false },
            sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
        ) {
            Column(
                Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 12.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                Text("Remove local model?", style = MaterialTheme.typography.titleLarge)
                Text("You can still retrieve evidence from your books.")
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
                    TextButton(onClick = { confirmRemove = false }) { Text("Cancel") }
                    Button(
                        colors = ButtonDefaults.buttonColors(containerColor = MaterialTheme.colorScheme.error),
                        onClick = {
                            confirmRemove = false
                            localModel = false
                            viewModel.removeModel()
                        },
                    ) { Text("Remove") }
                }
            }
        }
    }
    if (choosingBooks) {
        ModalBottomSheet(
            onDismissRequest = { choosingBooks = false },
            sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
        ) {
            Column(
                Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 10.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                Text("Choose books to search", style = MaterialTheme.typography.titleLarge)
                LazyColumn(Modifier.heightIn(max = 360.dp)) {
                    item { Text("Select up to eight books. Clear the selection to search the whole library.") }
                    items(indexedBooks, key = { it.id }) { book ->
                        Row(verticalAlignment = androidx.compose.ui.Alignment.CenterVertically) {
                            val checked = book.id in bookIds
                            Checkbox(
                                checked,
                                onCheckedChange = { select ->
                                    bookIds = ArrayList(if (select) bookIds + book.id else bookIds - book.id)
                                },
                                enabled = checked || selectedBooks.size < 8,
                                modifier = Modifier.testTag("assistant-book-${book.id}"),
                            )
                            Text(book.title)
                        }
                    }
                }
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
                    TextButton(onClick = { bookIds = arrayListOf() }) { Text("Clear") }
                    Button(onClick = { choosingBooks = false }) { Text("Done") }
                }
            }
        }
    }
    if (showReviewInbox) {
        ModalBottomSheet(
            onDismissRequest = { showReviewInbox = false },
            sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
        ) {
            Column(
                Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 10.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                Row(Modifier.fillMaxWidth(), verticalAlignment = androidx.compose.ui.Alignment.CenterVertically) {
                    Text(
                        "Review AI-Proposed Connections (${state.pendingReviews.size})",
                        Modifier.weight(1f),
                        style = MaterialTheme.typography.titleLarge,
                    )
                    TextButton(onClick = { showReviewInbox = false }) { Text("Close") }
                }
                LazyColumn(Modifier.heightIn(max = 420.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    if (state.pendingReviews.isEmpty()) {
                        item { Text("No pending AI proposals to review.") }
                    }
                    items(state.pendingReviews, key = { it.id }) { assertion ->
                        Card(colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant)) {
                            Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                                Text(
                                    "${assertion.subjectLabel} → ${assertion.predicate.lowercase().replace(
                                        '_',
                                        ' ',
                                    )} → ${assertion.objectLabel}",
                                    style = MaterialTheme.typography.titleSmall,
                                )
                                if (assertion.negated) {
                                    Text(
                                        "Negated claim",
                                        style = MaterialTheme.typography.labelSmall,
                                        color = MaterialTheme.colorScheme.error,
                                    )
                                }
                                Text(
                                    "\"${assertion.excerptQuote}\"",
                                    style = MaterialTheme.typography.bodySmall,
                                )
                                Text(
                                    "${assertion.documentTitle}${assertion.pageNumber?.let { " · p. $it" } ?: ""}",
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                    Button(onClick = { viewModel.reviewAssertion(assertion.id, "confirmed") }) {
                                        Text("Confirm")
                                    }
                                    OutlinedButton(onClick = { viewModel.reviewAssertion(assertion.id, "rejected") }) {
                                        Text("Dismiss")
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }
    }
    Column(Modifier.fillMaxSize().testTag("assistantScreen")) {
        ResearchHeader("Ask & Explore", onBack)
        LazyColumn(
            Modifier.fillMaxSize().testTag("assistantResults"),
            contentPadding = PaddingValues(24.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp),
        ) {
            if (state.pendingReviews.isNotEmpty()) {
                item {
                    OutlinedButton(
                        onClick = { showReviewInbox = true },
                        modifier = Modifier.fillMaxWidth().testTag("reviewInboxButton"),
                    ) {
                        Text("Review ${state.pendingReviews.size} AI-Proposed Connections")
                    }
                }
            }
            item {
                OutlinedTextField(
                    question,
                    { question = it.take(500) },
                    label = { Text("Search concepts, exact words, or ask a question") },
                    minLines = 2,
                    maxLines = 4,
                    modifier = Modifier.fillMaxWidth().testTag("assistantQuestion"),
                )
            }
            item {
                Text("Search Perspective", style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    items(dev.entangle.app.domain.SearchLens.entries, key = { it.key }) { lens ->
                        FilterChip(
                            selected = state.searchLens == lens,
                            onClick = {
                                viewModel.setSearchLens(lens)
                                if (question.isNotBlank()) {
                                    viewModel.searchWithLens(question.trim(), lens)
                                }
                            },
                            label = { Text(lens.label) },
                            modifier = Modifier.testTag("lens-${lens.key}"),
                        )
                    }
                }
            }
            item {
                TextButton(
                    onClick = { choosingBooks = true },
                    enabled = indexedBooks.isNotEmpty() && !state.assistantLoading,
                    modifier = Modifier.testTag("assistantBooks"),
                ) { Text(if (selectedBooks.isEmpty()) "All indexed books" else "${selectedBooks.size} books selected") }
            }
            if (state.readingSettings.aiOptInEnabled) {
                item {
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        FilterChip(!useModel, { localModel = false }, { Text("Source evidence") }, enabled = !state.assistantLoading)
                        FilterChip(
                            useModel,
                            { localModel = true },
                            { Text("Local model") },
                            enabled = model != null && !state.assistantLoading,
                        )
                    }
                }
            }
            item {
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Button(
                        onClick = {
                            focus.clearFocus()
                            viewModel.searchWithLens(question.trim(), state.searchLens)
                            viewModel.askQuestion(
                                question.trim(),
                                useModel && state.readingSettings.aiOptInEnabled,
                                selectedBooks.map { it.id },
                            )
                        },
                        enabled = question.isNotBlank() && !state.assistantLoading && !state.modelImporting,
                        modifier = Modifier.testTag("assistantAsk"),
                    ) {
                        Text(
                            if (useModel &&
                                state.readingSettings.aiOptInEnabled
                            ) {
                                "Ask local model"
                            } else {
                                "Explore ${state.searchLens.label}"
                            },
                        )
                    }
                    if (state.assistantLoading) {
                        TextButton(onClick = viewModel::cancelAnswer) { Text("Cancel") }
                    }
                }
            }
            if (state.assistantLoading || state.multiLensLoading) item { CircularProgressIndicator() }
            state.multiLensResult?.let { lensResult ->
                if (lensResult.lens == dev.entangle.app.domain.SearchLens.ConceptualClarity && lensResult.semanticAssertions.isNotEmpty()) {
                    item {
                        Text("Conceptual Relationships", style = MaterialTheme.typography.titleMedium)
                    }
                    items(lensResult.semanticAssertions, key = { it.id }) { assertion ->
                        Card(colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant)) {
                            Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                                    Text(
                                        "${assertion.subjectLabel} → ${assertion.predicate.lowercase().replace(
                                            '_',
                                            ' ',
                                        )} → ${assertion.objectLabel}",
                                        style = MaterialTheme.typography.titleSmall,
                                        modifier = Modifier.weight(1f),
                                    )
                                    Text(
                                        assertion.reviewStatus,
                                        style = MaterialTheme.typography.labelSmall,
                                        color = MaterialTheme.colorScheme.primary,
                                    )
                                }
                                if (assertion.negated || assertion.modality != "asserted") {
                                    Text(
                                        buildString {
                                            if (assertion.negated) append("Negated · ")
                                            append(assertion.modality)
                                        },
                                        style = MaterialTheme.typography.labelSmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    )
                                }
                                Text("\"${assertion.excerptQuote}\"", style = MaterialTheme.typography.bodySmall)
                                Text(
                                    "${assertion.documentTitle}${assertion.pageNumber?.let { " · p. $it" } ?: ""}",
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            }
                        }
                    }
                }
            }
            state.assistantAnswer?.let { answer ->
                item {
                    Text(answer.method, style = MaterialTheme.typography.labelLarge, modifier = Modifier.testTag("assistantAnswer"))
                    SelectionContainer { Text(answer.text) }
                }
                itemsIndexed(answer.sources, key = { _, passage -> passage.id }) { index, passage ->
                    HorizontalDivider()
                    ResearchSource(passage, citation = (index + 1).takeIf { answer.method.startsWith("On-device model") }, onRead = onRead)
                }
            }
            item {
                HorizontalDivider()
                when {
                    state.modelImporting -> Text("Importing local model…")
                    model == null ->
                        TextButton(onClick = { importModel.launch(arrayOf("*/*")) }, enabled = !state.assistantLoading) {
                            Text("Import a GGUF model")
                        }
                    else -> {
                        Text(model.name)
                        TextButton(onClick = { confirmRemove = true }, enabled = !state.assistantLoading) { Text("Remove local model") }
                    }
                }
            }
        }
    }
}
