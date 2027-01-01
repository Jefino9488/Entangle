package dev.entangle.app.features.knowledge

import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.isImeVisible
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.Send
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.DateRange
import androidx.compose.material.icons.filled.List
import androidx.compose.material.icons.filled.Menu
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.AssistChip
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import dev.entangle.app.R
import dev.entangle.app.core.AppState
import dev.entangle.app.core.ChatMessage
import dev.entangle.app.core.EntangleViewModel
import dev.entangle.app.ui.LocalEntangleBottomBarPadding

/**
 * Simple chat surface: greeting and suggestions when empty, then a message thread with a
 * rounded composer. The hamburger holds library-wide actions and the gear switches models.
 */
@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
internal fun AssistantChatScreen(
    state: AppState,
    viewModel: EntangleViewModel,
    onBack: () -> Unit,
    onOpenHistory: () -> Unit,
    onOpenSettings: () -> Unit,
    onOpenReader: () -> Unit,
) {
    var input by rememberSaveable { mutableStateOf("") }
    var scopeThisBook by rememberSaveable { mutableStateOf(true) }
    var taggedIds by rememberSaveable { mutableStateOf(emptyList<String>()) }
    var bookPicker by remember { mutableStateOf(false) }
    var menuOpen by remember { mutableStateOf(false) }
    var modelSheet by remember { mutableStateOf(false) }
    var notesSheet by remember { mutableStateOf(false) }
    var lookupOpen by remember { mutableStateOf(false) }
    var lookupTerm by rememberSaveable { mutableStateOf("") }
    val focus = LocalFocusManager.current
    val listState = rememberLazyListState()
    val messages = state.assistantMessages
    val hasBook = state.selectedDocument != null
    val aiReady = state.openRouter.hasKey && state.readingSettings.aiOptInEnabled
    val activeModel = state.openRouterModels.firstOrNull { it.id == state.openRouter.modelId }
    val modelName = activeModel?.name ?: stringResource(R.string.chat_model_default)
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)

    val imeVisible = WindowInsets.isImeVisible
    LaunchedEffect(messages.size, state.assistantThinking, imeVisible) {
        if (messages.isNotEmpty()) listState.animateScrollToItem(messages.lastIndex)
    }

    fun send(text: String) {
        if (text.isBlank() || state.assistantThinking) return
        val ids =
            when {
                taggedIds.isNotEmpty() -> taggedIds
                scopeThisBook -> listOfNotNull(state.selectedDocument?.id)
                else -> emptyList()
            }
        viewModel.sendAssistantMessage(
            question = text,
            documentId = state.selectedDocument?.id,
            documentIds = ids,
        )
        input = ""
        taggedIds = emptyList()
        focus.clearFocus()
    }

    val bottomBarClearance = LocalEntangleBottomBarPadding.current
    Column(
        Modifier
            .fillMaxSize()
            .imePadding()
            .padding(bottom = if (imeVisible) 0.dp else bottomBarClearance),
    ) {
        Row(
            Modifier.fillMaxWidth().padding(horizontal = 8.dp, vertical = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            IconButton(onClick = { menuOpen = true }) { Icon(Icons.Default.Menu, stringResource(R.string.chat_menu)) }
            Text(
                stringResource(R.string.chat_title),
                style = MaterialTheme.typography.titleLarge,
                modifier = Modifier.weight(1f),
            )
            IconButton(onClick = { modelSheet = true }) {
                Icon(Icons.Default.Settings, stringResource(R.string.chat_model_settings))
            }
        }

        Box(Modifier.weight(1f).fillMaxWidth()) {
            if (messages.isEmpty()) {
                Column(
                    Modifier.align(Alignment.Center).padding(horizontal = 28.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(20.dp),
                ) {
                    Image(
                        painterResource(R.drawable.ic_entangle_mark),
                        contentDescription = null,
                        modifier = Modifier.size(72.dp),
                    )
                    Text(
                        stringResource(
                            R.string.chat_greeting,
                            state.userProfile.displayName.ifBlank { stringResource(R.string.chat_reader) },
                        ),
                        style = MaterialTheme.typography.headlineSmall,
                        textAlign = TextAlign.Center,
                    )
                }
            } else {
                LazyColumn(
                    state = listState,
                    modifier = Modifier.fillMaxSize().testTag("assistantChat"),
                    contentPadding = PaddingValues(horizontal = 16.dp, vertical = 12.dp),
                    verticalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    items(messages) { message -> MessageRow(message, onCitation = { id -> viewModel.openCitation(id, onOpenReader) }) }
                    if (state.assistantThinking) {
                        item {
                            Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                                CircularProgressIndicator(Modifier.size(14.dp), strokeWidth = 2.dp)
                                Text(
                                    state.assistantActivity
                                        ?.let { stringResource(R.string.chat_using_tool, it) }
                                        ?: stringResource(R.string.chat_thinking),
                                    style = MaterialTheme.typography.bodySmall,
                                )
                            }
                        }
                    }
                }
            }
        }

        if (messages.isEmpty()) {
            Column(Modifier.padding(horizontal = 20.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                SuggestionRow(Icons.Default.Search, stringResource(R.string.chat_suggestion_connections)) { send(it) }
                SuggestionRow(Icons.Default.List, stringResource(R.string.chat_suggestion_explain)) { send(it) }
            }
        }

        Row(
            Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            FilterChip(
                selected = aiReady,
                onClick = { viewModel.setAiOptIn(!state.readingSettings.aiOptInEnabled) },
                label = {
                    Text(
                        if (aiReady) {
                            stringResource(R.string.chat_mode_ai, modelName.substringBefore('(').trim().take(22))
                        } else {
                            stringResource(R.string.chat_mode_evidence)
                        },
                    )
                },
            )
            if (hasBook) {
                FilterChip(
                    selected = scopeThisBook,
                    onClick = { scopeThisBook = !scopeThisBook },
                    label = {
                        Text(
                            if (scopeThisBook) {
                                stringResource(R.string.chat_scope_book)
                            } else {
                                stringResource(R.string.chat_scope_all)
                            },
                        )
                    },
                )
            }
        }

        if (taggedIds.isNotEmpty()) {
            Row(
                Modifier.horizontalScroll(rememberScrollState()).padding(horizontal = 16.dp),
                horizontalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                taggedIds.forEach { id ->
                    val title = state.documents.firstOrNull { it.id == id }?.title ?: id
                    AssistChip(
                        onClick = { taggedIds = taggedIds - id },
                        label = { Text(title, maxLines = 1, overflow = TextOverflow.Ellipsis) },
                    )
                }
            }
        }

        Surface(
            shape = CircleShape,
            color = MaterialTheme.colorScheme.surfaceContainerHigh,
            modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 8.dp),
        ) {
            Row(
                Modifier.padding(start = 6.dp, end = 6.dp, top = 2.dp, bottom = 2.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                IconButton(onClick = { bookPicker = true }) {
                    Text("@", style = MaterialTheme.typography.titleLarge)
                }
                BasicTextField(
                    value = input,
                    onValueChange = {
                        input = it
                        if (it.endsWith("@")) bookPicker = true
                    },
                    modifier = Modifier.weight(1f).testTag("assistantChatInput"),
                    textStyle = MaterialTheme.typography.bodyLarge.copy(color = MaterialTheme.colorScheme.onSurface),
                    maxLines = 4,
                    keyboardOptions = KeyboardOptions(imeAction = ImeAction.Send),
                    keyboardActions = KeyboardActions(onSend = { send(input) }),
                    decorationBox = { inner ->
                        if (input.isEmpty()) {
                            Text(
                                stringResource(R.string.chat_input_hint),
                                style = MaterialTheme.typography.bodyLarge,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                        inner()
                    },
                )
                IconButton(
                    onClick = { send(input) },
                    enabled = input.isNotBlank() && !state.assistantThinking,
                    modifier =
                        Modifier
                            .size(44.dp)
                            .clip(CircleShape)
                            .background(MaterialTheme.colorScheme.primary),
                ) {
                    Icon(
                        Icons.AutoMirrored.Filled.Send,
                        stringResource(R.string.chat_send),
                        tint = MaterialTheme.colorScheme.onPrimary,
                    )
                }
            }
        }
    }

    if (bookPicker) {
        ModalBottomSheet(onDismissRequest = { bookPicker = false }, sheetState = sheetState) {
            Column(Modifier.fillMaxWidth().padding(horizontal = 20.dp).padding(bottom = 24.dp)) {
                Text(stringResource(R.string.chat_tag_title), style = MaterialTheme.typography.titleLarge)
                Text(
                    stringResource(R.string.chat_tag_hint),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                if (state.documents.isEmpty()) {
                    Text(
                        stringResource(R.string.chat_tag_empty),
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(vertical = 12.dp),
                    )
                } else {
                    LazyColumn(Modifier.heightIn(max = 420.dp)) {
                        items(state.documents) { document ->
                            Row(
                                Modifier
                                    .fillMaxWidth()
                                    .clickable {
                                        taggedIds =
                                            if (document.id in taggedIds) taggedIds - document.id else taggedIds + document.id
                                    }.padding(vertical = 12.dp),
                                horizontalArrangement = Arrangement.spacedBy(12.dp),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Icon(
                                    if (document.id in taggedIds) Icons.Default.Check else Icons.Default.Add,
                                    contentDescription = null,
                                    tint = MaterialTheme.colorScheme.primary,
                                )
                                Text(document.title, maxLines = 1, overflow = TextOverflow.Ellipsis)
                            }
                        }
                    }
                }
                TextButton(onClick = { bookPicker = false }, modifier = Modifier.align(Alignment.End)) {
                    Text(stringResource(R.string.action_done))
                }
            }
        }
    }

    if (menuOpen) {
        ModalBottomSheet(onDismissRequest = { menuOpen = false }, sheetState = sheetState) {
            Column(Modifier.fillMaxWidth().padding(bottom = 24.dp)) {
                MenuRow(Icons.Default.Refresh, stringResource(R.string.chat_new)) {
                    viewModel.clearAssistantChat()
                    menuOpen = false
                }
                MenuRow(Icons.Default.DateRange, stringResource(R.string.chat_history)) {
                    menuOpen = false
                    onOpenHistory()
                }
                MenuRow(Icons.Default.List, stringResource(R.string.chat_notes)) {
                    menuOpen = false
                    notesSheet = true
                }
                MenuRow(Icons.Default.Search, stringResource(R.string.chat_lookup)) {
                    menuOpen = false
                    lookupOpen = true
                }
                MenuRow(Icons.Default.Settings, stringResource(R.string.chat_settings)) {
                    menuOpen = false
                    onOpenSettings()
                }
            }
        }
    }

    if (modelSheet) {
        ModalBottomSheet(onDismissRequest = { modelSheet = false }, sheetState = sheetState) {
            Column(Modifier.fillMaxWidth().padding(horizontal = 20.dp).padding(bottom = 24.dp)) {
                Text(stringResource(R.string.chat_model_title), style = MaterialTheme.typography.titleLarge)
                Text(
                    stringResource(R.string.chat_model_hint),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Row(Modifier.padding(vertical = 8.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    TextButton(onClick = viewModel::loadOpenRouterModels) { Text(stringResource(R.string.chat_model_refresh)) }
                    TextButton(onClick = { viewModel.setAiOptIn(!state.readingSettings.aiOptInEnabled) }) {
                        Text(
                            if (aiReady) {
                                stringResource(R.string.chat_mode_ai, modelName)
                            } else {
                                stringResource(R.string.chat_mode_evidence)
                            },
                        )
                    }
                }
                LazyColumn(Modifier.heightIn(max = 420.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    items(state.openRouterModels) { model ->
                        Row(
                            Modifier
                                .fillMaxWidth()
                                .clip(RoundedCornerShape(10.dp))
                                .clickable {
                                    viewModel.updateOpenRouter(state.openRouter.copy(modelId = model.id))
                                    modelSheet = false
                                }.padding(12.dp),
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Column(Modifier.weight(1f)) {
                                Text(model.name, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                Text(
                                    if (model.free) stringResource(R.string.chat_model_free) else model.id,
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            }
                            if (model.id == state.openRouter.modelId) {
                                Icon(Icons.Default.Check, null, tint = MaterialTheme.colorScheme.primary)
                            }
                        }
                    }
                }
            }
        }
    }

    if (notesSheet) {
        ModalBottomSheet(onDismissRequest = { notesSheet = false }, sheetState = sheetState) {
            Column(Modifier.fillMaxWidth().padding(horizontal = 20.dp).padding(bottom = 24.dp)) {
                Text(stringResource(R.string.chat_notes), style = MaterialTheme.typography.titleLarge)
                when {
                    state.selectedDocument == null ->
                        Text(
                            stringResource(R.string.chat_notes_no_book),
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.padding(vertical = 12.dp),
                        )
                    state.annotations.isEmpty() ->
                        Text(
                            stringResource(R.string.chat_notes_empty),
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.padding(vertical = 12.dp),
                        )
                    else ->
                        LazyColumn(Modifier.heightIn(max = 420.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                            items(state.annotations) { annotation ->
                                Column(Modifier.fillMaxWidth().padding(vertical = 6.dp)) {
                                    Text(
                                        annotation.quote,
                                        style = MaterialTheme.typography.bodyMedium,
                                        maxLines = 3,
                                        overflow = TextOverflow.Ellipsis,
                                    )
                                    if (annotation.note.isNotBlank()) {
                                        Text(
                                            annotation.note,
                                            style = MaterialTheme.typography.bodySmall,
                                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                                        )
                                    }
                                }
                            }
                        }
                }
            }
        }
    }

    if (lookupOpen) {
        AlertDialog(
            onDismissRequest = { lookupOpen = false },
            title = { Text(stringResource(R.string.chat_lookup)) },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(
                        if (hasBook) {
                            stringResource(R.string.chat_lookup_hint)
                        } else {
                            stringResource(R.string.chat_lookup_needs_book)
                        },
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    OutlinedTextField(
                        value = lookupTerm,
                        onValueChange = { lookupTerm = it },
                        singleLine = true,
                        label = { Text(stringResource(R.string.chat_lookup_label)) },
                    )
                }
            },
            confirmButton = {
                TextButton(
                    enabled = hasBook && lookupTerm.isNotBlank(),
                    onClick = {
                        viewModel.lookupTextWord(lookupTerm.trim())
                        lookupOpen = false
                        lookupTerm = ""
                    },
                ) { Text(stringResource(R.string.chat_lookup_action)) }
            },
            dismissButton = {
                TextButton(onClick = { lookupOpen = false }) { Text(stringResource(R.string.action_cancel)) }
            },
        )
    }
}

@Composable
private fun MenuRow(
    icon: ImageVector,
    label: String,
    onClick: () -> Unit,
) {
    Row(
        Modifier.fillMaxWidth().clickable(onClick = onClick).padding(horizontal = 20.dp, vertical = 16.dp),
        horizontalArrangement = Arrangement.spacedBy(16.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(icon, contentDescription = null, tint = MaterialTheme.colorScheme.onSurfaceVariant)
        Text(label, style = MaterialTheme.typography.bodyLarge)
    }
}

@Composable
private fun MessageRow(
    message: ChatMessage,
    onCitation: (String) -> Unit,
) {
    val isUser = message.role == "user"
    Column(
        Modifier.fillMaxWidth(),
        horizontalAlignment = if (isUser) Alignment.End else Alignment.Start,
    ) {
        Surface(
            shape = RoundedCornerShape(if (isUser) 20.dp else 6.dp),
            color =
                if (isUser) {
                    MaterialTheme.colorScheme.primaryContainer
                } else {
                    MaterialTheme.colorScheme.surfaceContainerLow
                },
            modifier = Modifier.fillMaxWidth(if (isUser) 0.86f else 1f),
        ) {
            if (isUser) {
                Text(
                    message.content,
                    style = MaterialTheme.typography.bodyLarge,
                    modifier = Modifier.padding(horizontal = 16.dp, vertical = 12.dp),
                )
            } else {
                MarkdownText(
                    message.content,
                    modifier = Modifier.padding(horizontal = 16.dp, vertical = 12.dp),
                )
            }
        }
        if (message.citations.isNotEmpty()) {
            FlowRow(
                Modifier.padding(top = 4.dp),
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalArrangement = Arrangement.spacedBy(2.dp),
            ) {
                message.citations.forEachIndexed { index, snippet ->
                    AssistChip(
                        onClick = { onCitation(snippet.passageId) },
                        label = {
                            Text(
                                "${index + 1}. ${snippet.book.substringBeforeLast(
                                    '.',
                                ).take(18)} · p.${snippet.passageId.substringAfterLast(':')}",
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        },
                    )
                }
            }
        }
    }
}

@Composable
private fun SuggestionRow(
    icon: ImageVector,
    text: String,
    onClick: (String) -> Unit,
) {
    Surface(
        onClick = { onClick(text) },
        color = MaterialTheme.colorScheme.surface,
        shape = RoundedCornerShape(14.dp),
        modifier = Modifier.fillMaxWidth(),
    ) {
        Row(
            Modifier.padding(horizontal = 12.dp, vertical = 12.dp),
            horizontalArrangement = Arrangement.spacedBy(12.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Icon(icon, contentDescription = null, tint = MaterialTheme.colorScheme.onSurfaceVariant)
            Text(
                text,
                style = MaterialTheme.typography.bodyLarge,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

@Composable
private fun MarkdownText(
    text: String,
    modifier: Modifier = Modifier,
) {
    Text(
        remember(text) { markdownToAnnotatedString(text) },
        style = MaterialTheme.typography.bodyLarge,
        modifier = modifier,
    )
}

/** Minimal markdown: bold, inline code and dash bullets; everything else stays literal. */
internal fun markdownToAnnotatedString(text: String): AnnotatedString =
    buildAnnotatedString {
        text.lines().forEachIndexed { index, line ->
            if (index > 0) append('\n')
            val trimmed = line.trimStart()
            if (trimmed.startsWith("- ") || trimmed.startsWith("* ")) {
                append("• ")
                appendInline(trimmed.drop(2))
            } else {
                appendInline(line)
            }
        }
    }

private fun AnnotatedString.Builder.appendInline(text: String) {
    val bold = SpanStyle(fontWeight = FontWeight.SemiBold)
    val code = SpanStyle(fontFamily = FontFamily.Monospace, background = Color(0x22000000))
    var index = 0
    while (index < text.length) {
        val boldStart = text.indexOf("**", index)
        val codeStart = text.indexOf('`', index)
        val next =
            listOfNotNull(
                boldStart.takeIf { it >= 0 }?.let { it to true },
                codeStart.takeIf { it >= 0 }?.let { it to false },
            ).minByOrNull { it.first }
        if (next == null) {
            append(text.substring(index))
            return
        }
        append(text.substring(index, next.first))
        val delimiter = if (next.second) "**" else "`"
        val end = text.indexOf(delimiter, next.first + delimiter.length)
        if (end < 0) {
            append(text.substring(next.first))
            return
        }
        withStyle(if (next.second) bold else code) {
            append(text.substring(next.first + delimiter.length, end))
        }
        index = end + delimiter.length
    }
}
