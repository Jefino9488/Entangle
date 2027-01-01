package dev.entangle.app.features.reader

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ThumbUp
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButtonDefaults
import androidx.compose.material3.IconToggleButton
import androidx.compose.material3.LoadingIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import dev.entangle.app.R
import dev.entangle.app.domain.SourcePassage
import dev.entangle.app.domain.WordLookupState

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun WordLookupSheet(
    state: WordLookupState,
    onDismiss: () -> Unit,
    onRead: (SourcePassage) -> Unit,
    onSelectSense: (Int) -> Unit = {},
    onSenseFeedback: (Int, String) -> Unit = { _, _ -> },
) {
    val uri = LocalUriHandler.current
    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
        modifier = Modifier.testTag("wordLookupSheet"),
    ) {
        Column(Modifier.fillMaxHeight(0.68f)) {
            Row(Modifier.fillMaxWidth().padding(horizontal = 22.dp), verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text(
                        stringResource(R.string.lookup_word_meaning),
                        style = MaterialTheme.typography.labelLarge,
                        color = MaterialTheme.colorScheme.primary,
                    )
                    val heading = state.headword.ifBlank { "Look up a word" }
                    Text(
                        heading,
                        style = MaterialTheme.typography.headlineMedium.copy(fontFamily = FontFamily.Serif),
                        modifier = Modifier.testTag("lookupHeadword"),
                    )
                }
                TextButton(onDismiss) { Text(stringResource(R.string.action_close)) }
            }
            LazyColumn(
                contentPadding = PaddingValues(22.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                if (state.loading) {
                    item { LoadingIndicator() }
                } else {
                    state.noticeRes?.let { item { Text(stringResource(it)) } }
                    if (state.term.isNotBlank() && !state.headword.equals(state.term, ignoreCase = true)) {
                        item { Text(stringResource(R.string.lookup_result, state.term, state.headword)) }
                    }
                    if (state.noticeRes == null && state.definitions.isEmpty()) {
                        item { Text(stringResource(R.string.lookup_no_definition)) }
                    }
                    itemsIndexed(state.definitions) { index, definition ->
                        val rank = index + 1
                        val isSelected = state.selectedSenseRank == rank
                        val feedback = state.senseFeedback[rank]
                        Surface(
                            color =
                                if (isSelected) {
                                    MaterialTheme.colorScheme.secondaryContainer
                                } else {
                                    MaterialTheme.colorScheme.surfaceContainerLow
                                },
                            shape = MaterialTheme.shapes.medium,
                            border =
                                if (isSelected) {
                                    BorderStroke(1.dp, MaterialTheme.colorScheme.primary)
                                } else {
                                    null
                                },
                            modifier =
                                Modifier
                                    .fillMaxWidth()
                                    .testTag("dictionarySense-$index")
                                    .clickable { onSelectSense(rank) },
                        ) {
                            Column(Modifier.fillMaxWidth().padding(14.dp), verticalArrangement = Arrangement.spacedBy(5.dp)) {
                                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                                    Text(
                                        "${definition.partOfSpeech} · meaning $rank",
                                        Modifier.weight(1f),
                                        style = MaterialTheme.typography.labelMedium,
                                        color = MaterialTheme.colorScheme.primary,
                                    )
                                    @OptIn(ExperimentalMaterial3ExpressiveApi::class)
                                    val senseToggleShapes = IconButtonDefaults.toggleableShapes()
                                    @OptIn(ExperimentalMaterial3ExpressiveApi::class)
                                    IconToggleButton(
                                        checked = feedback == "up",
                                        onCheckedChange = {
                                            onSelectSense(rank)
                                            onSenseFeedback(rank, "up")
                                        },
                                        shapes = senseToggleShapes,
                                        colors = IconButtonDefaults.iconToggleButtonColors(),
                                        modifier = Modifier.testTag("senseHelpful-$index"),
                                    ) {
                                        Icon(Icons.Default.ThumbUp, contentDescription = stringResource(R.string.cd_useful_meaning))
                                    }
                                    @OptIn(ExperimentalMaterial3ExpressiveApi::class)
                                    IconToggleButton(
                                        checked = feedback == "down",
                                        onCheckedChange = {
                                            onSelectSense(rank)
                                            onSenseFeedback(rank, "down")
                                        },
                                        shapes = senseToggleShapes,
                                        colors = IconButtonDefaults.iconToggleButtonColors(),
                                        modifier = Modifier.testTag("senseUnhelpful-$index"),
                                    ) {
                                        Icon(
                                            Icons.Default.ThumbUp,
                                            contentDescription = stringResource(R.string.cd_wrong_meaning),
                                            modifier = Modifier.rotate(180f),
                                        )
                                    }
                                }
                                SelectionContainer { Text(definition.meaning, style = MaterialTheme.typography.bodyLarge) }
                            }
                        }
                    }
                    val citation = state.definitions.firstOrNull()
                    if (citation != null) {
                        item {
                            TextButton(onClick = { runCatching { uri.openUri(citation.url) } }) { Text(citation.source) }
                        }
                    }
                    if (state.citations.isNotEmpty()) {
                        item { Text(stringResource(R.string.lookup_usage), style = MaterialTheme.typography.titleMedium) }
                        items(state.citations, key = { it.id }) { passage ->
                            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                                Text(passage.documentTitle, style = MaterialTheme.typography.titleSmall)
                                Text(
                                    passage.pageNumber?.let { "Page $it" } ?: "Passage ${passage.ordinal + 1}",
                                    style = MaterialTheme.typography.labelMedium,
                                )
                                Text(
                                    passage.text,
                                    maxLines = 5,
                                    overflow = TextOverflow.Ellipsis,
                                    style = MaterialTheme.typography.bodyMedium,
                                )
                                @OptIn(ExperimentalMaterial3ExpressiveApi::class)
                                OutlinedButton(
                                    onClick = { onRead(passage) },
                                    shapes = ButtonDefaults.shapes(),
                                ) { Text(stringResource(R.string.lookup_read_book)) }
                            }
                        }
                    }
                }
            }
        }
    }
}
