package dev.entangle.app.features.reader

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.Card
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.unit.dp
import dev.entangle.app.domain.DocumentSection
import dev.entangle.app.domain.ReaderAnnotation
import dev.entangle.app.domain.SourcePassage

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun ReaderSearchDialog(
    results: List<SourcePassage>,
    loading: Boolean,
    onSearch: (String) -> Unit,
    onJump: (SourcePassage) -> Unit,
    onDismiss: () -> Unit,
) {
    var query by rememberSaveable { mutableStateOf("") }
    var submitted by rememberSaveable { mutableStateOf(false) }
    val search = {
        submitted = true
        onSearch(query.trim())
    }
    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
    ) {
        Column(
            Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 8.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Text("Search this document", Modifier.weight(1f), style = MaterialTheme.typography.titleLarge)
                TextButton(onClick = onDismiss) { Text("Close") }
            }
            OutlinedTextField(
                value = query,
                onValueChange = {
                    query = it
                    submitted = false
                },
                label = { Text("Words or phrase") },
                singleLine = true,
                keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
                keyboardActions = KeyboardActions(onSearch = { search() }),
                modifier = Modifier.fillMaxWidth().testTag("readerSearchQuery"),
            )
            TextButton(
                onClick = search,
                enabled = query.isNotBlank(),
                modifier = Modifier.testTag("submitReaderSearch"),
            ) { Text("Search") }
            if (loading) CircularProgressIndicator()
            LazyColumn(Modifier.heightIn(max = 420.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                if (submitted && !loading && results.isEmpty()) item { Text("No matching passages in the indexed text.") }
                items(results, key = { it.id }) { passage ->
                    Card(onClick = { onJump(passage) }, modifier = Modifier.fillMaxWidth()) {
                        Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                            Text(sourceLabel(passage), style = MaterialTheme.typography.labelMedium)
                            Text(passage.text, maxLines = 4)
                        }
                    }
                }
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun ReaderContentsDialog(
    sections: List<DocumentSection>,
    onSection: (DocumentSection) -> Unit,
    onDismiss: () -> Unit,
) {
    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
    ) {
        Column(
            Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 8.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Text("Document contents", Modifier.weight(1f), style = MaterialTheme.typography.titleLarge)
                TextButton(onClick = onDismiss) { Text("Close") }
            }
            LazyColumn(Modifier.heightIn(max = 480.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                if (sections.isEmpty()) item { Text("No section headings were extracted from this document.") }
                items(sections) { section ->
                    TextButton(onClick = { onSection(section) }, modifier = Modifier.fillMaxWidth()) {
                        Column(Modifier.fillMaxWidth()) {
                            Text(section.title)
                            Text(
                                section.pageNumber?.let { "Page $it" } ?: "Passage ${section.ordinal + 1}",
                                style = MaterialTheme.typography.labelSmall,
                            )
                        }
                    }
                }
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun ReaderAnnotationsDialog(
    annotations: List<ReaderAnnotation>,
    onJump: (ReaderAnnotation) -> Unit,
    onDelete: (String) -> Unit,
    onDismiss: () -> Unit,
) {
    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
    ) {
        Column(
            Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 8.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Text("Highlights, notes & bookmarks", Modifier.weight(1f), style = MaterialTheme.typography.titleLarge)
                TextButton(onClick = onDismiss) { Text("Close") }
            }
            LazyColumn(Modifier.heightIn(max = 480.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                if (annotations.isEmpty()) {
                    item {
                        Text("Long-press and select text to highlight, copy, or add a note.")
                    }
                }
                items(annotations, key = { it.id }) { annotation ->
                    Card(Modifier.fillMaxWidth().testTag("annotation-${annotation.id}")) {
                        Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                            Text(annotation.kind.replaceFirstChar { it.uppercase() }, style = MaterialTheme.typography.labelMedium)
                            if (annotation.quote.isNotBlank()) Text(annotation.quote, maxLines = 4)
                            if (annotation.note.isNotBlank()) Text(annotation.note)
                            Text("Reading location ${annotation.pageIndex + 1}", style = MaterialTheme.typography.labelSmall)
                            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                TextButton(onClick = { onJump(annotation) }) { Text("Open source") }
                                TextButton(
                                    onClick = { onDelete(annotation.id) },
                                    modifier = Modifier.testTag("delete-${annotation.id}"),
                                ) { Text("Delete") }
                            }
                        }
                    }
                }
            }
        }
    }
}

private fun sourceLabel(passage: SourcePassage): String =
    listOfNotNull(passage.section, passage.pageNumber?.let { "Page $it" }).joinToString(" · ").ifBlank {
        "Passage ${passage.ordinal + 1}"
    }
