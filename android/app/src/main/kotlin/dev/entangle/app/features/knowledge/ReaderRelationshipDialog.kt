package dev.entangle.app.features.knowledge

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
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
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import dev.entangle.app.R
import dev.entangle.app.domain.KnowledgeConcept
import dev.entangle.app.domain.KnowledgeRelation
import dev.entangle.app.domain.ReaderRelationship
import dev.entangle.app.domain.SourcePassage
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun ReaderRelationshipDialog(
    passage: SourcePassage,
    concepts: List<KnowledgeConcept>,
    onSave: suspend (ReaderRelationship) -> Unit,
    onDismiss: () -> Unit,
) {
    var sourceId by rememberSaveable(passage.id) { mutableStateOf<String?>(null) }
    var targetId by rememberSaveable(passage.id) { mutableStateOf<String?>(null) }
    var type by rememberSaveable(passage.id) { mutableStateOf<KnowledgeRelation?>(null) }
    var quote by rememberSaveable(passage.id) { mutableStateOf("") }
    var interpretation by rememberSaveable(passage.id) { mutableStateOf("") }
    var saving by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    val scope = rememberCoroutineScope()
    val source = concepts.find { it.id == sourceId }
    val target = concepts.find { it.id == targetId }
    val relation = type
    val exactQuote = quote.trim()
    val quoteValid = exactQuote.isNotEmpty() && exactQuote in passage.text
    ModalBottomSheet(
        onDismissRequest = { if (!saving) onDismiss() },
        sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
    ) {
        Column(
            Modifier
                .fillMaxWidth()
                .heightIn(max = 540.dp)
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 20.dp, vertical = 12.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Text(stringResource(R.string.relationship_save_title), style = MaterialTheme.typography.titleLarge)
            Text(stringResource(R.string.relationship_hint))
            RelationshipPicker(source?.label ?: "Choose source concept", concepts.filter { it.id != targetId }, { it.label }) {
                sourceId = it.id
            }
            RelationshipPicker(relation?.label ?: "Choose relationship", KnowledgeRelation.entries, { it.label }) { type = it }
            RelationshipPicker(target?.label ?: "Choose target concept", concepts.filter { it.id != sourceId }, { it.label }) {
                targetId = it.id
            }
            TextButton(onClick = { quote = passage.text }, enabled = !saving) { Text(stringResource(R.string.relationship_quote_passage)) }
            OutlinedTextField(
                quote,
                { quote = it },
                label = { Text(stringResource(R.string.relationship_exact_quote)) },
                maxLines = 4,
                isError = quote.isNotBlank() && !quoteValid,
                supportingText = { if (quote.isNotBlank() && !quoteValid) Text(stringResource(R.string.relationship_exact_warning)) },
                modifier = Modifier.fillMaxWidth().testTag("relationshipQuote"),
                enabled = !saving,
            )
            OutlinedTextField(
                interpretation,
                { interpretation = it.take(500) },
                label = { Text(stringResource(R.string.relationship_interpretation)) },
                maxLines = 3,
                modifier = Modifier.fillMaxWidth().testTag("relationshipInterpretation"),
                enabled = !saving,
            )
            error?.let { Text(it, color = MaterialTheme.colorScheme.error) }
            val saveFailedMessage = stringResource(R.string.relationship_save_failed)
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
                TextButton(onDismiss, enabled = !saving) { Text(stringResource(R.string.action_cancel)) }
                Button(
                    onClick = {
                        if (source != null && target != null && relation != null) {
                            saving = true
                            error = null
                            scope.launch {
                                try {
                                    onSave(ReaderRelationship(passage, source, target, relation, exactQuote, interpretation.trim()))
                                    onDismiss()
                                } catch (cancelled: CancellationException) {
                                    throw cancelled
                                } catch (_: Exception) {
                                    error = saveFailedMessage
                                } finally {
                                    saving = false
                                }
                            }
                        }
                    },
                    enabled = !saving && source != null && target != null && relation != null && quoteValid && interpretation.isNotBlank(),
                    modifier = Modifier.testTag("saveRelationship"),
                ) { Text(if (saving) "Saving…" else "Save relationship") }
            }
        }
    }
}

@Composable
private fun <T> RelationshipPicker(
    label: String,
    options: List<T>,
    optionLabel: (T) -> String,
    onSelect: (T) -> Unit,
) {
    var expanded by remember { mutableStateOf(false) }
    Column {
        OutlinedButton(onClick = { expanded = true }, modifier = Modifier.fillMaxWidth()) { Text(label) }
        DropdownMenu(expanded, { expanded = false }, modifier = Modifier.heightIn(max = 300.dp)) {
            options.forEach { option ->
                DropdownMenuItem(text = { Text(optionLabel(option)) }, onClick = {
                    expanded = false
                    onSelect(option)
                })
            }
        }
    }
}
