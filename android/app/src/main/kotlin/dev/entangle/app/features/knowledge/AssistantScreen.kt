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
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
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
        AlertDialog(
            onDismissRequest = { confirmRemove = false },
            title = { Text("Remove local model?") },
            text = { Text("You can still retrieve evidence from your books.") },
            confirmButton = {
                TextButton(onClick = {
                    confirmRemove = false
                    localModel = false
                    viewModel.removeModel()
                }) { Text("Remove") }
            },
            dismissButton = { TextButton(onClick = { confirmRemove = false }) { Text("Cancel") } },
        )
    }
    if (choosingBooks) {
        AlertDialog(
            onDismissRequest = { choosingBooks = false },
            title = { Text("Choose books to search") },
            text = {
                LazyColumn(Modifier.heightIn(max = 320.dp)) {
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
            },
            confirmButton = { TextButton(onClick = { choosingBooks = false }) { Text("Done") } },
            dismissButton = { TextButton(onClick = { bookIds = arrayListOf() }) { Text("Clear") } },
        )
    }
    Column(Modifier.fillMaxSize().testTag("assistantScreen")) {
        ResearchHeader("Ask your library", onBack)
        LazyColumn(
            Modifier.fillMaxSize().testTag("assistantResults"),
            contentPadding = PaddingValues(24.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp),
        ) {
            item {
                OutlinedTextField(
                    question,
                    { question = it.take(500) },
                    label = { Text("Question or terms to compare") },
                    minLines = 2,
                    maxLines = 4,
                    modifier = Modifier.fillMaxWidth().testTag("assistantQuestion"),
                )
            }
            item {
                TextButton(
                    onClick = { choosingBooks = true },
                    enabled = indexedBooks.isNotEmpty() && !state.assistantLoading,
                    modifier = Modifier.testTag("assistantBooks"),
                ) { Text(if (selectedBooks.isEmpty()) "All indexed books" else "${selectedBooks.size} books selected") }
            }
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
            item {
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Button(
                        onClick = {
                            focus.clearFocus()
                            viewModel.askQuestion(question.trim(), useModel, selectedBooks.map { it.id })
                        },
                        enabled = question.isNotBlank() && !state.assistantLoading && !state.modelImporting,
                        modifier = Modifier.testTag("assistantAsk"),
                    ) { Text(if (useModel) "Ask local model" else "Find evidence") }
                    if (state.assistantLoading) {
                        TextButton(onClick = viewModel::cancelAnswer) { Text("Cancel") }
                    }
                }
            }
            if (state.assistantLoading) item { CircularProgressIndicator() }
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
