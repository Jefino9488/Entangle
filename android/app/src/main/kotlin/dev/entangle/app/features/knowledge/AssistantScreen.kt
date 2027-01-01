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
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import dev.entangle.app.R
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
    var bookIds by rememberSaveable { mutableStateOf(emptyList<String>()) }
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
                Text(stringResource(R.string.assistant_remove_model_title), style = MaterialTheme.typography.titleLarge)
                Text(stringResource(R.string.assistant_remove_model_body))
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
                    TextButton(onClick = { confirmRemove = false }) { Text(stringResource(R.string.action_cancel)) }
                    Button(
                        colors = ButtonDefaults.buttonColors(containerColor = MaterialTheme.colorScheme.error),
                        onClick = {
                            confirmRemove = false
                            localModel = false
                            viewModel.removeModel()
                        },
                    ) { Text(stringResource(R.string.action_remove)) }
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
                Text(stringResource(R.string.assistant_choose_books), style = MaterialTheme.typography.titleLarge)
                LazyColumn(Modifier.heightIn(max = 360.dp)) {
                    item { Text(stringResource(R.string.assistant_choose_books_hint)) }
                    items(indexedBooks, key = { it.id }) { book ->
                        Row(verticalAlignment = androidx.compose.ui.Alignment.CenterVertically) {
                            val checked = book.id in bookIds
                            Checkbox(
                                checked,
                                onCheckedChange = { select ->
                                    bookIds = if (select) bookIds + book.id else bookIds - book.id
                                },
                                enabled = checked || selectedBooks.size < 8,
                                modifier = Modifier.testTag("assistant-book-${book.id}"),
                            )
                            Text(book.title)
                        }
                    }
                }
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
                    TextButton(onClick = { bookIds = emptyList() }) { Text(stringResource(R.string.action_clear)) }
                    Button(onClick = { choosingBooks = false }) { Text(stringResource(R.string.action_done)) }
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
                        stringResource(R.string.assistant_review_inbox_title, state.pendingReviews.size),
                        Modifier.weight(1f),
                        style = MaterialTheme.typography.titleLarge,
                    )
                    TextButton(onClick = { showReviewInbox = false }) { Text(stringResource(R.string.action_close)) }
                }
                LazyColumn(Modifier.heightIn(max = 420.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    if (state.pendingReviews.isEmpty()) {
                        item { Text(stringResource(R.string.assistant_no_pending_reviews)) }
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
                                        stringResource(R.string.assistant_negated_claim),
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
                                        Text(stringResource(R.string.assistant_confirm))
                                    }
                                    OutlinedButton(onClick = { viewModel.reviewAssertion(assertion.id, "rejected") }) {
                                        Text(stringResource(R.string.assistant_dismiss))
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
        ResearchHeader(stringResource(R.string.assistant_title), onBack)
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
                        Text(stringResource(R.string.assistant_review_button, state.pendingReviews.size))
                    }
                }
            }
            item {
                OutlinedTextField(
                    question,
                    { question = it.take(500) },
                    label = { Text(stringResource(R.string.assistant_search_hint)) },
                    minLines = 2,
                    maxLines = 4,
                    modifier = Modifier.fillMaxWidth().testTag("assistantQuestion"),
                )
            }
            item {
                Text(
                    stringResource(R.string.assistant_search_perspective),
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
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
                ) {
                    Text(
                        if (selectedBooks.isEmpty()) {
                            stringResource(R.string.assistant_all_indexed_books)
                        } else {
                            stringResource(R.string.assistant_books_selected, selectedBooks.size)
                        },
                    )
                }
            }
            if (state.readingSettings.aiOptInEnabled) {
                item {
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        FilterChip(!useModel, {
                            localModel = false
                        }, { Text(stringResource(R.string.assistant_source_evidence)) }, enabled = !state.assistantLoading)
                        FilterChip(
                            useModel,
                            { localModel = true },
                            { Text(stringResource(R.string.assistant_local_model)) },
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
                                stringResource(R.string.assistant_ask_local_model)
                            } else {
                                stringResource(R.string.assistant_explore_lens, state.searchLens.label)
                            },
                        )
                    }
                    if (state.assistantLoading) {
                        TextButton(onClick = viewModel::cancelAnswer) { Text(stringResource(R.string.action_cancel)) }
                    }
                }
            }
            if (state.assistantLoading || state.multiLensLoading) item { CircularProgressIndicator() }
            state.multiLensResult?.let { lensResult ->
                if (lensResult.lens == dev.entangle.app.domain.SearchLens.ConceptualClarity && lensResult.semanticAssertions.isNotEmpty()) {
                    item {
                        Text(stringResource(R.string.assistant_conceptual_relationships), style = MaterialTheme.typography.titleMedium)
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
                    state.modelImporting -> Text(stringResource(R.string.assistant_importing_model))
                    model == null ->
                        TextButton(onClick = { importModel.launch(arrayOf("*/*")) }, enabled = !state.assistantLoading) {
                            Text(stringResource(R.string.assistant_import_model))
                        }
                    else -> {
                        Text(model.name)
                        TextButton(onClick = {
                            confirmRemove = true
                        }, enabled = !state.assistantLoading) { Text(stringResource(R.string.assistant_remove_model_title)) }
                    }
                }
            }
        }
    }
}
