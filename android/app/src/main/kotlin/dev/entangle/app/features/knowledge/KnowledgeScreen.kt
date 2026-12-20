package dev.entangle.app.features.knowledge

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import dev.entangle.app.R
import dev.entangle.app.core.AppState
import dev.entangle.app.core.EntangleViewModel
import dev.entangle.app.domain.KnowledgeConcept
import dev.entangle.app.domain.KnowledgeEvidencePage
import dev.entangle.app.domain.KnowledgeRelation
import dev.entangle.app.domain.KnowledgeRelationship
import dev.entangle.app.domain.ResearchTrail
import dev.entangle.app.domain.SourcePassage
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay

@Composable
internal fun KnowledgeScreen(
    state: AppState,
    viewModel: EntangleViewModel,
    onBack: () -> Unit,
    onRead: (SourcePassage) -> Unit,
) {
    val center = state.graphConcept
    val revision = state.knowledgeRevision to state.documents.map { Triple(it.id, it.indexedPassages, it.ingestionState) }
    var query by rememberSaveable { mutableStateOf("") }
    Column(Modifier.fillMaxSize().testTag("knowledgeScreen")) {
        ResearchHeader(
            "Knowledge graph",
            if (center == null) {
                onBack
            } else {
                { viewModel.selectGraphConcept(null) }
            },
        )
        if (center == null) {
            KnowledgeBrowse(query, { query = it }, revision, viewModel, state.researchTrails)
        } else {
            BackHandler { viewModel.selectGraphConcept(null) }
            key(center.id) { ConceptGraph(center, revision, viewModel, onRead) }
        }
    }
}

@Composable
private fun KnowledgeBrowse(
    query: String,
    onQuery: (String) -> Unit,
    revision: Any,
    viewModel: EntangleViewModel,
    trails: List<ResearchTrail> = emptyList(),
) {
    val normalized = query.trim()
    val focus = LocalFocusManager.current
    val selectConcept: (KnowledgeConcept) -> Unit = {
        focus.clearFocus()
        viewModel.selectGraphConcept(it)
    }
    val catalog = if (normalized.isEmpty()) loadResearch(revision) { viewModel.knowledgeCatalog() } else null
    val matches =
        if (normalized.isNotEmpty()) {
            loadResearch(revision, normalized) {
                delay(180)
                viewModel.findKnowledgeConcepts(normalized)
            }
        } else {
            null
        }
    LazyColumn(
        Modifier.fillMaxSize().testTag("knowledgeList"),
        contentPadding = PaddingValues(24.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        item {
            OutlinedTextField(
                query,
                onQuery,
                label = { Text(stringResource(R.string.knowledge_search_concepts)) },
                singleLine = true,
                modifier = Modifier.fillMaxWidth().testTag("knowledgeQuery"),
            )
        }
        if (normalized.isEmpty()) {
            loadItems(catalog) { result ->
                if (result.ranked.isEmpty()) {
                    item { Text(stringResource(R.string.knowledge_import_hint)) }
                } else {
                    item { ResearchHeading("Most connected concepts") }
                    items(result.ranked, key = { it.concept.id }) { ranked ->
                        ConceptRow(ranked.concept, "${ranked.degree} connections", selectConcept)
                    }
                }
                if (result.groups.isNotEmpty()) {
                    item { ResearchHeading("Connected groups") }
                    items(result.groups.size) { index ->
                        val group = result.groups[index]
                        Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                            Text(
                                stringResource(R.string.knowledge_connected_concepts, group.size),
                                style = MaterialTheme.typography.labelLarge,
                            )
                            group.concepts.forEach { ConceptRow(it, null, selectConcept, "group") }
                        }
                    }
                }
            }
            if (trails.isNotEmpty()) {
                item { ResearchHeading("Saved research trails") }
                items(trails, key = { it.id }) { trail ->
                    Surface(shape = MaterialTheme.shapes.medium, color = MaterialTheme.colorScheme.surfaceContainerLow) {
                        Column(Modifier.fillMaxWidth().padding(12.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                                Text(trail.title, Modifier.weight(1f), style = MaterialTheme.typography.titleSmall)
                                TextButton(
                                    onClick = { viewModel.deleteResearchTrail(trail.id) },
                                ) { Text(stringResource(R.string.action_delete)) }
                            }
                            trail.steps.forEach { step ->
                                Text(
                                    "${step.stepOrder + 1}. ${step.title}",
                                    style = MaterialTheme.typography.labelMedium,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            }
                        }
                    }
                }
            }
        } else {
            loadItems(matches) { concepts ->
                if (concepts.isEmpty()) item { Text(stringResource(R.string.knowledge_no_matches)) }
                items(concepts, key = { it.id }) { ConceptRow(it, "${it.mentionCount} mentions", selectConcept) }
            }
        }
    }
}

@Composable
private fun ConceptGraph(
    center: KnowledgeConcept,
    revision: Any,
    viewModel: EntangleViewModel,
    onRead: (SourcePassage) -> Unit,
) {
    val focus = LocalFocusManager.current
    var depth by rememberSaveable { mutableIntStateOf(1) }
    var relation by rememberSaveable { mutableStateOf<KnowledgeRelation?>(null) }
    var origin by rememberSaveable { mutableStateOf<String?>(null) }
    var excludeCoOccurrence by rememberSaveable { mutableStateOf(false) }
    var pathMode by rememberSaveable { mutableStateOf(false) }
    var targetQuery by rememberSaveable { mutableStateOf("") }
    var targetId by rememberSaveable { mutableStateOf<String?>(null) }
    var selectedId by rememberSaveable(
        center.id,
        relation,
        origin,
        depth,
        excludeCoOccurrence,
        pathMode,
        targetId,
    ) {
        mutableStateOf<String?>(null)
    }
    val identity = loadResearch(revision, center.id) { viewModel.conceptIdentity(center.id) }
    val graph =
        if (!pathMode) {
            loadResearch(revision, depth, relation, origin, excludeCoOccurrence) {
                viewModel.knowledgeNeighborhood(center.id, depth, relation, origin, excludeCoOccurrence)
            }
        } else {
            null
        }
    val targets =
        if (pathMode && targetId == null && targetQuery.isNotBlank()) {
            loadResearch(revision, targetQuery) {
                delay(180)
                viewModel.findKnowledgeConcepts(targetQuery.trim()).filter { it.id != center.id }
            }
        } else {
            null
        }
    val destination = targetId
    val path =
        if (pathMode && destination != null) {
            loadResearch(revision, destination, relation, excludeCoOccurrence) {
                viewModel.knowledgePath(center.id, destination, relation, excludeCoOccurrence)
            }
        } else {
            null
        }
    val edges = if (pathMode) path?.getOrNull()?.relationships else graph?.getOrNull()?.relationships
    val selected = edges?.find { it.id == selectedId }
    if (selected != null) {
        RelationshipSources(selected, if (pathMode) null else origin, revision, viewModel, { selectedId = null }, onRead)
        return
    }
    LazyColumn(
        Modifier.fillMaxSize().testTag("conceptGraph"),
        contentPadding = PaddingValues(24.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        item { ResearchHeading(center.label) }
        identity?.getOrNull()?.let { idInfo ->
            if (idInfo.aliases.isNotEmpty() || idInfo.terminologyMappings.isNotEmpty() || idInfo.equivalences.isNotEmpty()) {
                item {
                    Surface(shape = MaterialTheme.shapes.medium, color = MaterialTheme.colorScheme.surfaceContainerLow) {
                        Column(Modifier.fillMaxWidth().padding(12.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                            if (idInfo.aliases.isNotEmpty()) {
                                Text(
                                    "Observed spellings · ${idInfo.aliases.joinToString(", ")}",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            }
                            if (idInfo.terminologyMappings.isNotEmpty()) {
                                val codes =
                                    idInfo.terminologyMappings.joinToString(" · ") {
                                        "${it.system}:${it.code} (${it.preferredTerm})"
                                    }
                                Text(
                                    "Terminology · $codes",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.primary,
                                )
                            }
                            if (idInfo.equivalences.isNotEmpty()) {
                                val equivText =
                                    idInfo.equivalences.joinToString(", ") {
                                        "${it.targetLabel} (${it.relationKind.lowercase()})"
                                    }
                                Text(
                                    stringResource(R.string.knowledge_linked_concepts, equivText),
                                    style = MaterialTheme.typography.bodySmall,
                                )
                            }
                        }
                    }
                }
            }
        }
        item {
            LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                item { FilterChip(!pathMode, { pathMode = false }, { Text(stringResource(R.string.knowledge_connections)) }) }
                item {
                    FilterChip(pathMode, {
                        pathMode = true
                    }, { Text(stringResource(R.string.knowledge_find_path)) }, modifier = Modifier.testTag("graphPathMode"))
                }
                item {
                    FilterChip(
                        excludeCoOccurrence,
                        { excludeCoOccurrence = !excludeCoOccurrence },
                        { Text(stringResource(R.string.knowledge_semantic_only)) },
                        modifier = Modifier.testTag("semanticOnlyFilter"),
                    )
                }
            }
        }
        item {
            LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                item { FilterChip(relation == null, { relation = null }, { Text(stringResource(R.string.knowledge_all_relationships)) }) }
                items(KnowledgeRelation.entries) { type ->
                    FilterChip(relation == type, { relation = type }, { Text(type.label) })
                }
            }
        }
        if (!pathMode) {
            item {
                LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    item { FilterChip(depth == 1, { depth = 1 }, { Text(stringResource(R.string.knowledge_hops, 1)) }) }
                    item { FilterChip(depth == 2, { depth = 2 }, { Text(stringResource(R.string.knowledge_hops, 2)) }) }
                    item { FilterChip(depth == 3, { depth = 3 }, { Text(stringResource(R.string.knowledge_hops, 3)) }) }
                    item { FilterChip(origin == null, { origin = null }, { Text(stringResource(R.string.knowledge_all_origins)) }) }
                    item {
                        FilterChip(
                            origin == "deterministic",
                            { origin = "deterministic" },
                            { Text(stringResource(R.string.knowledge_indexed)) },
                        )
                    }
                    item {
                        FilterChip(
                            origin == "deterministic-linguistic",
                            { origin = "deterministic-linguistic" },
                            { Text(stringResource(R.string.knowledge_source_relationships)) },
                        )
                    }
                    item {
                        FilterChip(
                            origin == "reader",
                            { origin = "reader" },
                            { Text(stringResource(R.string.knowledge_reader_saved)) },
                        )
                    }
                }
            }
            loadItems(graph) { neighborhood ->
                if (neighborhood.concepts.isEmpty()) item { Text(stringResource(R.string.knowledge_concept_missing)) }
                if (neighborhood.concepts.isNotEmpty() && neighborhood.relationships.isEmpty()) {
                    item { Text(stringResource(R.string.knowledge_no_filtered_connections)) }
                }
                if (neighborhood.truncated) item { Text(stringResource(R.string.knowledge_truncated)) }
                val relationships = neighborhood.relationships.sortedBy { it.type == KnowledgeRelation.CO_OCCURS_WITH.name }
                val neighbors =
                    relationships
                        .mapNotNull { edge ->
                            when (center.id) {
                                edge.source.id -> edge.target
                                edge.target.id -> edge.source
                                else -> null
                            }
                        }.distinctBy { it.id }
                        .take(6)
                if (neighbors.isNotEmpty()) {
                    item { NeighborhoodMap(center, neighbors, viewModel::selectGraphConcept) }
                }
                items(relationships, key = { it.id }) { edge ->
                    RelationshipRow(edge, { selectedId = edge.id }, viewModel::selectGraphConcept)
                }
            }
        } else {
            item {
                OutlinedTextField(
                    targetQuery,
                    {
                        targetQuery = it
                        targetId = null
                    },
                    label = { Text(stringResource(R.string.knowledge_search_second)) },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth().testTag("graphPathQuery"),
                )
            }
            if (destination != null) {
                loadItems(path) { route ->
                    if (route == null) {
                        item { Text(stringResource(R.string.knowledge_no_path)) }
                    } else {
                        item { ResearchHeading("${route.relationships.size}-step path") }
                        items(route.relationships, key = { it.id }) { edge ->
                            RelationshipRow(edge, { selectedId = edge.id }, viewModel::selectGraphConcept)
                        }
                    }
                }
            } else if (targetQuery.isNotBlank()) {
                loadItems(targets) { concepts ->
                    if (concepts.isEmpty()) item { Text(stringResource(R.string.knowledge_no_other_concepts)) }
                    items(concepts, key = { it.id }) { concept ->
                        ConceptRow(concept, null, {
                            focus.clearFocus()
                            targetQuery = it.label
                            targetId = it.id
                        }, "path")
                    }
                }
            }
        }
    }
}

@Composable
private fun NeighborhoodMap(
    center: KnowledgeConcept,
    neighbors: List<KnowledgeConcept>,
    onConcept: (KnowledgeConcept) -> Unit,
) {
    val lineColor = MaterialTheme.colorScheme.outline
    BoxWithConstraints(Modifier.fillMaxWidth().height(188.dp).testTag("knowledgeMap")) {
        val nodeWidth = (maxWidth / 3f - 6.dp).coerceAtMost(138.dp)
        val centerX = maxWidth / 2f
        val centerY = 94.dp
        val columnSpace = (nodeWidth + 8.dp).coerceAtMost((maxWidth - nodeWidth) / 2f)
        val points =
            neighbors.indices.map { index ->
                val direction = if (index % 2 == 0) -1 else 1
                val row = listOf(0, -1, 1)[index / 2]
                centerX + columnSpace * direction to centerY + 62.dp * row
            }
        Box(
            Modifier.fillMaxSize().drawBehind {
                val centerPoint = Offset(centerX.toPx(), centerY.toPx())
                points.forEach { (x, y) -> drawLine(lineColor, centerPoint, Offset(x.toPx(), y.toPx()), 1.dp.toPx()) }
            },
        )
        neighbors.zip(points).forEach { (concept, point) ->
            val (x, y) = point
            Surface(
                onClick = { onConcept(concept) },
                modifier = Modifier.offset(x - nodeWidth / 2f, y - 26.dp).width(nodeWidth).height(52.dp),
                shape = MaterialTheme.shapes.medium,
                color = MaterialTheme.colorScheme.surfaceContainerHigh,
            ) {
                Box(contentAlignment = Alignment.Center) { MapLabel(concept.label) }
            }
        }
        Surface(
            modifier = Modifier.offset(centerX - nodeWidth / 2f, centerY - 26.dp).width(nodeWidth).height(52.dp),
            shape = MaterialTheme.shapes.medium,
            color = MaterialTheme.colorScheme.primaryContainer,
        ) {
            Box(contentAlignment = Alignment.Center) { MapLabel(center.label) }
        }
    }
}

@Composable
private fun MapLabel(label: String) {
    Text(
        label,
        Modifier.padding(horizontal = 5.dp),
        style = MaterialTheme.typography.labelMedium,
        textAlign = TextAlign.Center,
        maxLines = 2,
        overflow = TextOverflow.Ellipsis,
    )
}

@Composable
private fun RelationshipSources(
    edge: KnowledgeRelationship,
    provenance: String?,
    revision: Any,
    viewModel: EntangleViewModel,
    onBack: () -> Unit,
    onRead: (SourcePassage) -> Unit,
) {
    BackHandler(onBack = onBack)
    var cursor by rememberSaveable(edge.id) { mutableStateOf<Long?>(null) }
    var removingId by remember { mutableStateOf<String?>(null) }
    val listState = rememberLazyListState()
    LaunchedEffect(cursor) { listState.scrollToItem(0) }
    removingId?.let { assertionId ->
        ConfirmRemoveRelationshipSheet(
            onConfirm = {
                removingId = null
                cursor = null
                viewModel.removeReaderRelationship(assertionId)
            },
            onDismiss = { removingId = null },
        )
    }
    val page = loadResearch(revision, edge.id, provenance, cursor) { viewModel.knowledgeEvidence(edge.id, provenance, cursor) }
    LazyColumn(
        Modifier.fillMaxSize().testTag("graphEvidence"),
        state = listState,
        contentPadding = PaddingValues(24.dp),
        verticalArrangement = Arrangement.spacedBy(16.dp),
    ) {
        item {
            TextButton(onClick = onBack) { Text(stringResource(R.string.knowledge_back)) }
            ResearchHeading(edge.title)
        }
        loadItems(page) { result: KnowledgeEvidencePage ->
            if (result.items.isEmpty()) item { Text(stringResource(R.string.knowledge_no_source_passages)) }
            items(result.items, key = { it.id }) { evidence ->
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(evidence.status.replace('-', ' ').replaceFirstChar { it.uppercase() }, style = MaterialTheme.typography.labelLarge)
                    if (evidence.provenance !in setOf("deterministic", "deterministic-linguistic", "reader")) {
                        Text(
                            stringResource(R.string.knowledge_source_of_interpretation, evidence.provenance),
                            style = MaterialTheme.typography.labelSmall,
                        )
                    }
                    if (evidence.claim.isNotBlank() && evidence.provenance != "deterministic") Text(evidence.claim)
                    ResearchSource(evidence.passage, evidence.quote, onRead = onRead)
                    if (evidence.provenance == "reader") {
                        TextButton(
                            onClick = { removingId = evidence.assertionId },
                        ) { Text(stringResource(R.string.knowledge_remove_saved)) }
                    }
                    HorizontalDivider()
                }
            }
            item {
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    if (cursor != null) TextButton(onClick = { cursor = null }) { Text(stringResource(R.string.knowledge_first_page)) }
                    result.nextCursor?.let { next ->
                        TextButton(onClick = { cursor = next }) { Text(stringResource(R.string.knowledge_more_sources)) }
                    }
                }
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun ConfirmRemoveRelationshipSheet(
    onConfirm: () -> Unit,
    onDismiss: () -> Unit,
) {
    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
    ) {
        Column(
            Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 12.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Text(stringResource(R.string.knowledge_remove_title), style = MaterialTheme.typography.titleLarge)
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
                OutlinedButton(
                    onClick = onDismiss,
                    modifier = Modifier.padding(end = 8.dp),
                ) { Text(stringResource(R.string.action_cancel)) }
                Button(
                    colors = ButtonDefaults.buttonColors(containerColor = MaterialTheme.colorScheme.error),
                    onClick = onConfirm,
                ) { Text(stringResource(R.string.action_remove)) }
            }
        }
    }
}

@Composable
private fun RelationshipRow(
    edge: KnowledgeRelationship,
    onEvidence: () -> Unit,
    onConcept: (KnowledgeConcept) -> Unit,
) {
    Surface(shape = MaterialTheme.shapes.medium, color = MaterialTheme.colorScheme.surfaceContainerLow) {
        Column(Modifier.fillMaxWidth().padding(12.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Text(edge.title, style = MaterialTheme.typography.titleMedium)
            if (edge.hasConflict) Text(stringResource(R.string.knowledge_conflict), color = MaterialTheme.colorScheme.error)
            TextButton(onEvidence, modifier = Modifier.testTag("graph-edge-${edge.id}")) {
                Text(stringResource(R.string.knowledge_view_evidence, edge.evidenceCount))
            }
            LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                items(listOf(edge.source, edge.target), key = { it.id }) { concept ->
                    FilterChip(false, { onConcept(concept) }, { Text(concept.label) })
                }
            }
        }
    }
}

@Composable
private fun ConceptRow(
    concept: KnowledgeConcept,
    supporting: String?,
    onSelect: (KnowledgeConcept) -> Unit,
    tag: String = "concept",
) {
    Column(
        Modifier
            .fillMaxWidth()
            .testTag("$tag-${concept.id}")
            .clickable { onSelect(concept) }
            .padding(vertical = 10.dp),
        verticalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        Text(concept.label, style = MaterialTheme.typography.titleMedium)
        supporting?.let { Text(it, style = MaterialTheme.typography.bodySmall) }
    }
}

@Composable
internal fun ResearchHeader(
    title: String,
    onBack: () -> Unit,
) {
    Row(Modifier.fillMaxWidth().padding(horizontal = 8.dp), verticalAlignment = Alignment.CenterVertically) {
        IconButton(onClick = onBack) { Icon(Icons.AutoMirrored.Filled.ArrowBack, "Back") }
        Text(title, style = MaterialTheme.typography.titleLarge.copy(fontFamily = FontFamily.Serif))
    }
}

@Composable
private fun ResearchHeading(text: String) = Text(text, style = MaterialTheme.typography.headlineSmall.copy(fontFamily = FontFamily.Serif))

@Composable
internal fun ResearchSource(
    passage: SourcePassage,
    quote: String = passage.text,
    citation: Int? = null,
    onRead: (SourcePassage) -> Unit,
) {
    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
        val title = if (citation == null) passage.documentTitle else "[$citation] ${passage.documentTitle}"
        Text(title, style = MaterialTheme.typography.titleMedium)
        val location = listOfNotNull(passage.pageNumber?.let { "Page $it" }, passage.section, "Passage ${passage.ordinal + 1}")
        Text(location.joinToString(" · "), style = MaterialTheme.typography.labelMedium)
        SelectionContainer { Text(quote.ifBlank { passage.text }) }
        TextButton({
            onRead(passage)
        }, modifier = Modifier.testTag("read-source-${passage.id}")) { Text(stringResource(R.string.knowledge_read_in_book)) }
    }
}

@Composable
private fun <T> loadResearch(
    vararg keys: Any?,
    load: suspend () -> T,
): Result<T>? {
    var result by remember(*keys) { mutableStateOf<Result<T>?>(null) }
    LaunchedEffect(*keys) {
        result =
            try {
                Result.success(load())
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                Result.failure(IllegalStateException("Could not load library connections."))
            }
    }
    return result
}

private fun <T> LazyListScope.loadItems(
    result: Result<T>?,
    content: LazyListScope.(T) -> Unit,
) {
    when {
        result == null -> item { Box(Modifier.padding(12.dp)) { CircularProgressIndicator() } }
        result.isFailure -> item { Text(stringResource(R.string.knowledge_load_failed)) }
        else -> content(result.getOrThrow())
    }
}

private val KnowledgeRelationship.title get() = "${source.label} $label ${target.label}"
