package dev.entangle.app.features.references

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListLayoutInfo
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.filled.ThumbUp
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.IconButtonDefaults
import androidx.compose.material3.IconToggleButton
import androidx.compose.material3.LoadingIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import dev.entangle.app.R
import dev.entangle.app.domain.ConnectionFeedback
import dev.entangle.app.domain.ConnectionGroup
import dev.entangle.app.domain.ContextualReference
import dev.entangle.app.domain.KnowledgeConcept
import dev.entangle.app.domain.ReaderRelationship
import dev.entangle.app.domain.ReferencePanelState
import dev.entangle.app.domain.SourcePassage
import dev.entangle.app.features.knowledge.ReaderRelationshipDialog
import dev.entangle.app.telemetry.TelemetrySchema
import dev.entangle.app.ui.EntangleExpressiveFilterPill
import kotlinx.coroutines.delay

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ReferencePanel(
    state: ReferencePanelState,
    onSelectReference: (String) -> Unit,
    onBackToList: () -> Unit,
    onDismiss: () -> Unit,
    modifier: Modifier = Modifier,
    onOpenSource: (SourcePassage) -> Unit = {},
    onRelatedRelations: (SourcePassage) -> Unit = {},
    concepts: List<KnowledgeConcept> = emptyList(),
    onOpenConcept: ((KnowledgeConcept) -> Unit)? = null,
    onSaveRelationship: (suspend (ReaderRelationship) -> Unit)? = null,
    onToggleOtherBooks: () -> Unit = {},
    onStopReview: () -> Unit = {},
    onRetryReview: () -> Unit = {},
    onFeedback: ((String, ConnectionFeedback?) -> Unit)? = null,
    onSelectGroup: (ConnectionGroup) -> Unit = {},
    onSaveTrail: () -> Unit = {},
    onFeedbackReason: ((String, ConnectionFeedback, String) -> Unit)? = null,
    onDismissResult: ((String) -> Unit)? = null,
    onStatementOpened: ((ContextualReference, Int, Int) -> Unit)? = null,
    onResultsRendered: ((ReferencePanelState, List<ContextualReference>) -> Unit)? = null,
    onResultImpressed: ((ContextualReference, Int, Float, Long) -> Unit)? = null,
) {
    val visibleReferences =
        remember(state.references, state.dismissedReferenceIds) {
            state.references.filterNot { it.id in state.dismissedReferenceIds }
        }
    val selected = visibleReferences.find { it.id == state.selectedReferenceId }
    val sourcePassage = state.sourcePassage
    val requestKey = state.retrievalRequestId.ifBlank { sourcePassage?.id ?: state.concept }
    val listState = rememberLazyListState()
    val impressedKeys = remember(requestKey) { mutableSetOf<String>() }

    LaunchedEffect(requestKey, state.isLoading, state.error, visibleReferences.size) {
        if (!state.isLoading && state.error == null && selected == null && sourcePassage != null) {
            onResultsRendered?.invoke(state, visibleReferences)
        }
    }

    var explore by remember(sourcePassage?.id) { mutableStateOf(false) }
    var addRelationship by remember(sourcePassage?.id) { mutableStateOf(false) }
    var showSource by remember(sourcePassage?.id) { mutableStateOf(false) }
    var showActions by remember(sourcePassage?.id) { mutableStateOf(false) }
    if (explore && onOpenConcept != null) {
        ModalBottomSheet(
            onDismissRequest = { explore = false },
            sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
        ) {
            Column(Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 10.dp)) {
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        stringResource(R.string.references_concepts_title),
                        Modifier.weight(1f),
                        style = MaterialTheme.typography.titleLarge,
                    )
                    TextButton(onClick = { explore = false }) { Text(stringResource(R.string.action_close)) }
                }
                LazyColumn(Modifier.heightIn(max = 360.dp)) {
                    items(concepts, key = { it.id }) { concept ->
                        TextButton(onClick = { onOpenConcept(concept) }) { Text(concept.label) }
                    }
                }
            }
        }
    }
    if (addRelationship && sourcePassage != null && onSaveRelationship != null) {
        ReaderRelationshipDialog(sourcePassage, concepts, onSaveRelationship) { addRelationship = false }
    }
    Column(modifier.then(if (state.isLoading) Modifier else Modifier.testTag("referenceResultsReady"))) {
        Row(
            Modifier.fillMaxWidth().padding(start = 16.dp, end = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            if ((state.previous != null || state.returnReader != null) && selected == null) {
                IconButton(onClick = onBackToList, modifier = Modifier.testTag("referenceBack")) {
                    Icon(Icons.AutoMirrored.Filled.ArrowBack, "Back to previous view")
                }
            }
            Text(
                if (selected == null) "Passage connections" else "Reference",
                modifier = Modifier.weight(1f),
                style = MaterialTheme.typography.titleLarge.copy(fontFamily = FontFamily.Serif),
            )
            if (selected == null && sourcePassage != null && concepts.isNotEmpty()) {
                Box {
                    IconButton(onClick = { showActions = true }) {
                        Icon(Icons.Default.MoreVert, contentDescription = stringResource(R.string.cd_source_actions))
                    }
                    DropdownMenu(showActions, { showActions = false }) {
                        if (onOpenConcept != null) {
                            DropdownMenuItem(text = { Text(stringResource(R.string.references_explore_concepts)) }, onClick = {
                                showActions = false
                                explore = true
                            })
                        }
                        if (onSaveRelationship != null && concepts.size > 1) {
                            DropdownMenuItem(text = { Text(stringResource(R.string.references_save_relationship)) }, onClick = {
                                showActions = false
                                addRelationship = true
                            })
                        }
                    }
                }
            }
            TextButton(onClick = onDismiss) { Text(stringResource(R.string.action_close)) }
        }
        if (selected != null) {
            TextButton(onClick = onBackToList, modifier = Modifier.padding(start = 8.dp).testTag("referenceBack")) {
                Text(stringResource(R.string.references_back))
            }
        } else if (sourcePassage != null) {
            Row(
                Modifier.fillMaxWidth().padding(horizontal = 16.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                EntangleExpressiveFilterPill(
                    selected = state.otherBooksOnly,
                    label = if (state.otherBooksOnly) "Other books only" else "Hide this book",
                    onClick = onToggleOtherBooks,
                    leadingIcon = { BookVisibilityIcon(state.otherBooksOnly) },
                    modifier = Modifier.testTag("otherBooksOnly"),
                )
                TextButton(onClick = { showSource = !showSource }) {
                    val location = sourcePassage.pageNumber?.let { "p. $it" } ?: "passage"
                    Text(if (showSource) "Hide source" else "Source · $location", maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
                if (state.previous != null) {
                    TextButton(onClick = onSaveTrail, modifier = Modifier.testTag("saveResearchTrail")) {
                        Text(stringResource(R.string.references_save_trail, state.trailDepth()))
                    }
                }
            }
            if (state.previous != null) {
                Text(
                    state.breadcrumbTitles().joinToString(" → "),
                    Modifier.padding(horizontal = 16.dp, vertical = 2.dp),
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            state.trailNotice?.let { notice ->
                Text(
                    notice,
                    Modifier.padding(horizontal = 16.dp, vertical = 2.dp),
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.primary,
                )
            }
            val grouped = state.grouped
            if (grouped != null && !state.isLoading) {
                LazyRow(
                    Modifier.fillMaxWidth().padding(vertical = 4.dp),
                    contentPadding = PaddingValues(horizontal = 16.dp),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    items(ConnectionGroup.entries, key = { it.name }) { group ->
                        val count = grouped.countForGroup(group)
                        EntangleExpressiveFilterPill(
                            selected = state.selectedGroup == group,
                            label = stringResource(R.string.references_group_count, group.label, count),
                            onClick = { onSelectGroup(group) },
                            modifier = Modifier.testTag("group-${group.name}"),
                        )
                    }
                }
            }
        }
        if (state.reviewLoading || state.reviewNotice != null) {
            Row(
                Modifier.fillMaxWidth().padding(horizontal = 16.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                if (state.reviewLoading) LoadingIndicator(Modifier.size(20.dp))
                Text(
                    if (state.reviewLoading) "AI reviewing" else state.reviewNotice.orEmpty(),
                    Modifier.weight(1f),
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                if (state.reviewLoading) TextButton(onClick = onStopReview) { Text(stringResource(R.string.references_stop)) }
                if (state.reviewRetryable) TextButton(onClick = onRetryReview) { Text(stringResource(R.string.references_retry)) }
            }
        }
        state.feedbackNotice?.let {
            Text(it, Modifier.padding(horizontal = 16.dp), color = MaterialTheme.colorScheme.error)
        }
        LazyColumn(
            state = listState,
            modifier = Modifier.weight(1f, fill = false).testTag(if (selected == null) "referenceList" else "referencePreview"),
            contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 4.dp, bottom = 16.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            if (showSource && selected == null && sourcePassage != null) {
                item {
                    Surface(shape = MaterialTheme.shapes.medium, color = MaterialTheme.colorScheme.surfaceContainerLow) {
                        Column(Modifier.fillMaxWidth().padding(12.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                            Text(sourcePassage.documentTitle, style = MaterialTheme.typography.titleSmall)
                            SelectionContainer { Text(sourcePassage.text, style = MaterialTheme.typography.bodyMedium) }
                        }
                    }
                }
            }
            when {
                state.isLoading -> item { LoadingIndicator(Modifier.padding(vertical = 12.dp)) }
                state.error != null -> item { Text(state.error, Modifier.padding(vertical = 12.dp)) }
                visibleReferences.isEmpty() ->
                    item {
                        val scope = if (state.otherBooksOnly) "other indexed books" else "your indexed books"
                        Text(stringResource(R.string.references_no_supported_matches, scope), Modifier.padding(vertical = 12.dp))
                    }
                selected != null ->
                    item {
                        val selectedRank = (visibleReferences.indexOfFirst { it.id == selected.id }.takeIf { it >= 0 } ?: 0) + 1
                        RelatedPassage(
                            selected,
                            onOpenSource,
                            onRelatedRelations,
                            null,
                            sourcePassage?.documentId,
                            onFeedback = onFeedback,
                            feedbackSaving = selected.id in state.feedbackSaving,
                            onFeedbackReason = onFeedbackReason,
                            onStatementOpened = { idx -> onStatementOpened?.invoke(selected, selectedRank, idx) },
                        )
                    }
                else -> {
                    val grouped = state.grouped
                    if (grouped != null) {
                        val sections: List<Pair<ConnectionGroup, List<ContextualReference>>> =
                            if (state.selectedGroup == ConnectionGroup.ALL) {
                                listOf(
                                    ConnectionGroup.RELATIONSHIPS to grouped.relatedRelationships,
                                    ConnectionGroup.SAME_CONCEPT to grouped.sameConcept,
                                    ConnectionGroup.SIMILAR_MEANING to grouped.similarMeaning,
                                    ConnectionGroup.SAME_PHRASE to grouped.samePhrase,
                                    ConnectionGroup.LEXICAL to grouped.lexicalMatches,
                                    ConnectionGroup.BIBLIOGRAPHIC to grouped.bibliographic,
                                ).map { (group, refs) ->
                                    group to refs.filterNot { it.id in state.dismissedReferenceIds }
                                }.filter { it.second.isNotEmpty() }
                            } else {
                                val itemsForTab =
                                    grouped
                                        .itemsForGroup(state.selectedGroup)
                                        .filterNot { it.id in state.dismissedReferenceIds }
                                if (itemsForTab.isEmpty()) emptyList() else listOf(state.selectedGroup to itemsForTab)
                            }
                        if (sections.isEmpty()) {
                            item {
                                Text(
                                    stringResource(R.string.references_no_matches, state.selectedGroup.label.lowercase()),
                                    Modifier.padding(vertical = 12.dp),
                                )
                            }
                        } else {
                            val seenIds = mutableSetOf<String>()
                            var runningRank = 0
                            sections.forEach { (group, groupRefs) ->
                                val uniqueRefs = groupRefs.filter { seenIds.add(it.id) }
                                if (uniqueRefs.isNotEmpty()) {
                                    item(key = "header-${group.name}") {
                                        Text(
                                            "${group.label} (${groupRefs.size})",
                                            Modifier.padding(top = 6.dp, bottom = 2.dp),
                                            style = MaterialTheme.typography.titleSmall,
                                            color = MaterialTheme.colorScheme.primary,
                                        )
                                    }
                                    val baseRank = runningRank
                                    runningRank += uniqueRefs.size
                                    itemsIndexed(uniqueRefs, key = { _, ref -> ref.id }) { index, reference ->
                                        val rank = if (reference.rankIndex > 0) reference.rankIndex else baseRank + index + 1
                                        ImpressionTrackedReferenceCard(
                                            reference = reference,
                                            rank = rank,
                                            itemKey = reference.id,
                                            requestKey = requestKey,
                                            listState = listState,
                                            enabled = true,
                                            impressedKeys = impressedKeys,
                                            sourcePassageId = sourcePassage?.id,
                                            sourceDocumentId = sourcePassage?.documentId,
                                            feedbackSaving = reference.id in state.feedbackSaving,
                                            onOpenSource = onOpenSource,
                                            onRelatedRelations = onRelatedRelations,
                                            onInspect = onSelectReference,
                                            onFeedback = onFeedback,
                                            onFeedbackReason = onFeedbackReason,
                                            onDismissResult = onDismissResult,
                                            onStatementOpened = onStatementOpened,
                                            onResultImpressed = onResultImpressed,
                                        )
                                    }
                                }
                            }
                        }
                    } else {
                        itemsIndexed(visibleReferences, key = { _, ref -> ref.id }) { index, reference ->
                            val rank = if (reference.rankIndex > 0) reference.rankIndex else index + 1
                            ImpressionTrackedReferenceCard(
                                reference = reference,
                                rank = rank,
                                itemKey = reference.id,
                                requestKey = requestKey,
                                listState = listState,
                                enabled = true,
                                impressedKeys = impressedKeys,
                                sourcePassageId = sourcePassage?.id,
                                sourceDocumentId = sourcePassage?.documentId,
                                feedbackSaving = reference.id in state.feedbackSaving,
                                onOpenSource = onOpenSource,
                                onRelatedRelations = onRelatedRelations,
                                onInspect = onSelectReference,
                                onFeedback = onFeedback,
                                onFeedbackReason = onFeedbackReason,
                                onDismissResult = onDismissResult,
                                onStatementOpened = onStatementOpened,
                                onResultImpressed = onResultImpressed,
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun BookVisibilityIcon(hidden: Boolean) {
    val color = MaterialTheme.colorScheme.onSurfaceVariant
    Canvas(Modifier.size(18.dp)) {
        val w = size.width
        val h = size.height
        val eye =
            Path().apply {
                moveTo(w * .06f, h * .5f)
                quadraticTo(w * .5f, -h * .07f, w * .94f, h * .5f)
                quadraticTo(w * .5f, h * 1.07f, w * .06f, h * .5f)
            }
        drawPath(eye, color, style = Stroke(width = 1.5.dp.toPx(), cap = StrokeCap.Round))
        drawCircle(color, radius = h * .13f)
        if (hidden) drawLine(color, Offset(w * .1f, h * .1f), Offset(w * .9f, h * .9f), 1.5.dp.toPx(), StrokeCap.Round)
    }
}

@Composable
private fun ImpressionTrackedReferenceCard(
    reference: ContextualReference,
    rank: Int,
    itemKey: String,
    requestKey: String,
    listState: LazyListState,
    enabled: Boolean,
    impressedKeys: MutableSet<String>,
    sourcePassageId: String?,
    sourceDocumentId: String?,
    feedbackSaving: Boolean,
    onOpenSource: (SourcePassage) -> Unit,
    onRelatedRelations: (SourcePassage) -> Unit,
    onInspect: (String) -> Unit,
    onFeedback: ((String, ConnectionFeedback?) -> Unit)?,
    onFeedbackReason: ((String, ConnectionFeedback, String) -> Unit)?,
    onDismissResult: ((String) -> Unit)?,
    onStatementOpened: ((ContextualReference, Int, Int) -> Unit)?,
    onResultImpressed: ((ContextualReference, Int, Float, Long) -> Unit)?,
) {
    val visibleRatio by remember(listState, itemKey) {
        derivedStateOf { visibleFractionForKey(listState.layoutInfo, itemKey) }
    }
    val eligibleForImpression = enabled && visibleRatio >= 0.5f
    val connKey =
        sourcePassageId?.let { reference.resolvedConnectionId(it) }
            ?: "${reference.id}:${reference.discoveryChannel}"
    LaunchedEffect(requestKey, connKey, eligibleForImpression) {
        if (eligibleForImpression && connKey !in impressedKeys) {
            delay(1_000L)
            val confirmedRatio = visibleFractionForKey(listState.layoutInfo, itemKey)
            if (confirmedRatio >= 0.5f && impressedKeys.add(connKey)) {
                onResultImpressed?.invoke(reference, rank, confirmedRatio, 1_000L)
            }
        }
    }
    Surface(
        color = MaterialTheme.colorScheme.surfaceContainerLow,
        shape = MaterialTheme.shapes.medium,
    ) {
        RelatedPassage(
            reference,
            onOpenSource,
            onRelatedRelations,
            onInspect,
            sourceDocumentId,
            modifier = Modifier.padding(start = 12.dp, end = 12.dp, top = 12.dp, bottom = 4.dp),
            onFeedback = onFeedback,
            feedbackSaving = feedbackSaving,
            onFeedbackReason = onFeedbackReason,
            onDismissResult = onDismissResult,
            onStatementOpened = { index -> onStatementOpened?.invoke(reference, rank, index) },
        )
    }
}

private fun visibleFractionForKey(
    layoutInfo: LazyListLayoutInfo,
    key: Any,
): Float {
    val item = layoutInfo.visibleItemsInfo.firstOrNull { it.key == key } ?: return 0f
    if (item.size <= 0) return 0f
    val top = maxOf(item.offset, layoutInfo.viewportStartOffset)
    val bottom = minOf(item.offset + item.size, layoutInfo.viewportEndOffset)
    val visiblePixels = (bottom - top).coerceAtLeast(0)
    return (visiblePixels.toFloat() / item.size.toFloat()).coerceIn(0f, 1f)
}

@Composable
private fun RelatedPassage(
    reference: ContextualReference,
    onOpenSource: (SourcePassage) -> Unit,
    onRelatedRelations: (SourcePassage) -> Unit,
    onInspect: ((String) -> Unit)?,
    currentBook: String? = null,
    modifier: Modifier = Modifier,
    onFeedback: ((String, ConnectionFeedback?) -> Unit)? = null,
    feedbackSaving: Boolean = false,
    onFeedbackReason: ((String, ConnectionFeedback, String) -> Unit)? = null,
    onDismissResult: ((String) -> Unit)? = null,
    onStatementOpened: ((Int) -> Unit)? = null,
) {
    val ai = reference.reviewModel != null
    val typed =
        reference.relationshipType == "TYPED_ASSERTION_CONNECTION" ||
            reference.discoveryChannel == "TYPED_ASSERTION" ||
            reference.discoveryChannel == "CONTRADICTION"
    val documentCitation = reference.epistemicStatus == "document-level-citation"
    val location =
        if (documentCitation) {
            "Book start"
        } else {
            reference.location.pageNumber?.let { "Page $it" } ?: "Passage ${reference.location.passageOrdinal + 1}"
        }
    val origin = if (currentBook == reference.location.documentId) "This book" else "Other book"
    val epistemicBadge =
        when {
            reference.conflictKind == "polarity-conflict" -> "Contradiction candidate"
            reference.conflictKind == "modality-difference" -> "Modality differs"
            reference.verificationStatus == "semantic-distributional-candidate" -> "Similar terminology"
            reference.discoveryChannel == "SEMANTIC_SIMILARITY" -> "Similar meaning · Not a verified relationship"
            reference.epistemicStatus == "verified-assertion" -> "Verified assertion"
            documentCitation -> "Document citation"
            reference.discoveryChannel == "BIBLIOGRAPHIC" -> "Scholarly citation"
            reference.epistemicStatus == "observed-assertion" || typed -> "Observed assertion"
            reference.discoveryChannel == "CONCEPT_MATCH" -> "Same concept"
            else -> "Lexical wording match"
        }
    val status =
        when {
            ai -> "AI reviewed · quotes checked · $epistemicBadge"
            currentBook != null -> "$origin · $epistemicBadge"
            else -> epistemicBadge
        }
    val statusColor =
        when {
            reference.conflictKind == "polarity-conflict" -> MaterialTheme.colorScheme.error
            reference.conflictKind == "modality-difference" -> MaterialTheme.colorScheme.tertiary
            reference.discoveryChannel == "SEMANTIC_SIMILARITY" -> MaterialTheme.colorScheme.secondary
            else -> MaterialTheme.colorScheme.primary
        }
    Column(modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(5.dp)) {
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
            Text(
                reference.documentTitle,
                Modifier.weight(1f),
                style = MaterialTheme.typography.titleMedium,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
            Text(location, style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        Text(status, style = MaterialTheme.typography.labelSmall, color = statusColor)
        reference.modalityNote?.let { note ->
            Text(note, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.tertiary)
        }
        val bibliographic = reference.discoveryChannel == "BIBLIOGRAPHIC"
        if (ai || typed || bibliographic) {
            Text(reference.explanation, Modifier.testTag("explanation-${reference.id}"), style = MaterialTheme.typography.bodyMedium)
        }
        if (!documentCitation) {
            SelectionContainer {
                Text(
                    if (onInspect == null) reference.excerpt else reference.excerpt.replace(Regex("\\s*\\n\\s*"), " "),
                    style = MaterialTheme.typography.bodyMedium,
                    maxLines = if (onInspect == null) Int.MAX_VALUE else 4,
                    overflow = TextOverflow.Ellipsis,
                    modifier =
                        Modifier.testTag("related-${reference.id}").pointerInput(reference.id) {
                            detectTapGestures(onDoubleTap = { onRelatedRelations(reference.asPassage()) })
                        },
                )
            }
        }
        if (!ai && !typed && !bibliographic && reference.explanation.isNotBlank()) {
            val prefix =
                when {
                    reference.discoveryChannel == "SEMANTIC_SIMILARITY" -> "Similarity"
                    reference.relationshipType == "SHARED_PHRASE" -> "Shared phrase"
                    else -> "Shared wording"
                }
            Text(
                "$prefix · ${reference.explanation}",
                Modifier.testTag("explanation-${reference.id}"),
                style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        if (onInspect == null) {
            reference.citations.forEachIndexed { index, citation ->
                Column(verticalArrangement = Arrangement.spacedBy(6.dp), modifier = Modifier.testTag("citation-${reference.id}-$index")) {
                    Text(
                        "[${index + 1}] ${if (citation.fromReadingPassage) "Reading source" else "Related source"}",
                        style = MaterialTheme.typography.labelMedium,
                    )
                    Text(citation.passage.documentTitle, style = MaterialTheme.typography.titleSmall)
                    Text(
                        citation.passage.pageNumber?.let { "Page $it · passage ${citation.passage.ordinal + 1}" }
                            ?: "Passage ${citation.passage.ordinal + 1}",
                        style = MaterialTheme.typography.labelSmall,
                    )
                    SelectionContainer { Text("“${citation.quote}”", style = MaterialTheme.typography.bodyMedium) }
                    TextButton(onClick = {
                        onStatementOpened?.invoke(index)
                        onOpenSource(citation.passage)
                    }, modifier = Modifier.testTag("openCitation-${reference.id}-$index")) {
                        Text(
                            stringResource(
                                R.string.references_open_citation,
                                index + 1,
                            ),
                        )
                    }
                }
            }
        }
        if (currentBook != null && onFeedback != null) {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Text(
                    stringResource(R.string.references_useful_connection),
                    Modifier.weight(1f),
                    style = MaterialTheme.typography.labelMedium,
                )
                @OptIn(ExperimentalMaterial3ExpressiveApi::class)
                val toggleShapes = IconButtonDefaults.toggleableShapes()
                @OptIn(ExperimentalMaterial3ExpressiveApi::class)
                IconToggleButton(
                    checked = reference.feedback == ConnectionFeedback.HELPFUL,
                    onCheckedChange = { onFeedback(reference.id, if (it) ConnectionFeedback.HELPFUL else null) },
                    shapes = toggleShapes,
                    colors = IconButtonDefaults.iconToggleButtonColors(),
                    enabled = !feedbackSaving,
                    modifier = Modifier.testTag("helpful-${reference.id}"),
                ) {
                    Icon(Icons.Default.ThumbUp, contentDescription = stringResource(R.string.cd_helpful_connection))
                }
                @OptIn(ExperimentalMaterial3ExpressiveApi::class)
                IconToggleButton(
                    checked = reference.feedback == ConnectionFeedback.UNHELPFUL,
                    onCheckedChange = { onFeedback(reference.id, if (it) ConnectionFeedback.UNHELPFUL else null) },
                    shapes = toggleShapes,
                    colors = IconButtonDefaults.iconToggleButtonColors(),
                    enabled = !feedbackSaving,
                    modifier = Modifier.testTag("unhelpful-${reference.id}"),
                ) {
                    Icon(
                        Icons.Default.ThumbUp,
                        contentDescription = stringResource(R.string.cd_unhelpful_connection),
                        modifier = Modifier.rotate(180f),
                    )
                }
            }
            val currentVote = reference.feedback
            if (currentVote != null && onFeedbackReason != null) {
                val reasons =
                    if (currentVote == ConnectionFeedback.HELPFUL) {
                        TelemetrySchema.POSITIVE_FEEDBACK_REASONS
                    } else {
                        TelemetrySchema.NEGATIVE_FEEDBACK_REASONS
                    }
                val selectedLabel = reasons.firstOrNull { it.first == reference.feedbackReason }?.second
                Text(
                    if (selectedLabel != null) "Feedback saved · $selectedLabel" else "Feedback recorded (optional reason):",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.primary,
                    modifier = Modifier.testTag("feedbackConfirmed-${reference.id}"),
                )
                LazyRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    items(reasons, key = { it.first }) { (code, label) ->
                        EntangleExpressiveFilterPill(
                            selected = reference.feedbackReason == code,
                            label = label,
                            onClick = { onFeedbackReason(reference.id, currentVote, code) },
                            modifier = Modifier.testTag("reason-${reference.id}-$code"),
                        )
                    }
                }
            }
        }
        Row(
            Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.End,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            if (onInspect != null && onDismissResult != null) {
                TextButton(
                    onClick = { onDismissResult(reference.id) },
                    modifier = Modifier.testTag("dismiss-${reference.id}"),
                ) {
                    Text(stringResource(R.string.references_hide))
                }
            }
            if (onInspect != null) {
                TextButton(onClick = { onInspect(reference.id) }, modifier = Modifier.testTag("open-${reference.id}")) {
                    Text(stringResource(R.string.references_details))
                }
            }
            @OptIn(ExperimentalMaterial3ExpressiveApi::class)
            FilledTonalButton(
                onClick = { onOpenSource(reference.asPassage()) },
                shapes = ButtonDefaults.shapes(),
                modifier = Modifier.testTag("readRelated-${reference.id}"),
            ) {
                Text(stringResource(R.string.references_read_book))
            }
        }
    }
}

private fun ContextualReference.asPassage(): SourcePassage =
    context.firstOrNull { it.id == id } ?: SourcePassage(
        id,
        location.documentId,
        documentTitle,
        location.editionId.orEmpty(),
        location.section,
        location.pageNumber,
        location.passageOrdinal,
        excerpt,
        location.startOffset,
        location.endOffset,
        location.extractionMethod,
        location.processingVersion,
    )
