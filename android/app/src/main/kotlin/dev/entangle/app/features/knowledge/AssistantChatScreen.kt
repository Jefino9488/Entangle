package dev.entangle.app.features.knowledge

import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.Send
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Menu
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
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
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.unit.dp
import dev.entangle.app.R
import dev.entangle.app.core.AppState
import dev.entangle.app.core.ChatMessage
import dev.entangle.app.core.EntangleViewModel

/**
 * Simple chat surface: greeting and suggestions when empty, then a message thread with a
 * rounded composer. Advanced retrieval controls stay on the research screen.
 */
@Composable
internal fun AssistantChatScreen(
    state: AppState,
    viewModel: EntangleViewModel,
    onBack: () -> Unit,
) {
    var input by rememberSaveable { mutableStateOf("") }
    var scopeThisBook by rememberSaveable { mutableStateOf(true) }
    var scopeMenu by remember { mutableStateOf(false) }
    val focus = LocalFocusManager.current
    val listState = rememberLazyListState()
    val messages = state.assistantMessages
    val hasBook = state.selectedDocument != null
    val aiReady = state.openRouter.hasKey && state.readingSettings.aiOptInEnabled
    val modelName =
        state.openRouterModels.firstOrNull { it.id == state.openRouter.modelId }?.name
            ?: stringResource(R.string.chat_model_default)

    LaunchedEffect(messages.size, state.assistantThinking) {
        if (messages.isNotEmpty()) listState.animateScrollToItem(messages.lastIndex)
    }

    fun send(text: String) {
        if (text.isBlank() || state.assistantThinking) return
        viewModel.sendAssistantMessage(text, if (scopeThisBook) state.selectedDocument?.id else null)
        input = ""
        focus.clearFocus()
    }

    Column(Modifier.fillMaxSize()) {
        Row(
            Modifier.fillMaxWidth().padding(horizontal = 8.dp, vertical = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            IconButton(onClick = onBack) { Icon(Icons.Default.Menu, stringResource(R.string.chat_menu)) }
            Text(
                stringResource(R.string.chat_title),
                style = MaterialTheme.typography.titleLarge,
                modifier = Modifier.weight(1f),
            )
            IconButton(onClick = viewModel::clearAssistantChat) {
                Icon(Icons.Default.Refresh, stringResource(R.string.chat_new))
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
                        painterResource(R.drawable.ic_entangle),
                        contentDescription = null,
                        modifier = Modifier.size(56.dp),
                    )
                    Text(
                        stringResource(
                            R.string.chat_greeting,
                            state.userProfile.displayName.ifBlank { stringResource(R.string.chat_reader) },
                        ),
                        style = MaterialTheme.typography.headlineMedium,
                        textAlign = androidx.compose.ui.text.style.TextAlign.Center,
                    )
                }
            } else {
                LazyColumn(
                    state = listState,
                    modifier = Modifier.fillMaxSize().testTag("assistantChat"),
                    contentPadding = PaddingValues(horizontal = 16.dp, vertical = 12.dp),
                    verticalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    items(messages) { message -> MessageRow(message) }
                    if (state.assistantThinking) {
                        item {
                            Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                                CircularProgressIndicator(Modifier.size(14.dp), strokeWidth = 2.dp)
                                Text(stringResource(R.string.chat_thinking), style = MaterialTheme.typography.bodySmall)
                            }
                        }
                    }
                }
            }
        }

        if (messages.isEmpty()) {
            Column(Modifier.padding(horizontal = 20.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                SuggestionRow(stringResource(R.string.chat_suggestion_connections)) { send(it) }
                SuggestionRow(stringResource(R.string.chat_suggestion_explain)) { send(it) }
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
                            stringResource(R.string.chat_mode_ai, modelName)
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

        Surface(
            shape = CircleShape,
            color = MaterialTheme.colorScheme.surfaceContainerHigh,
            modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 8.dp),
        ) {
            Row(
                Modifier.padding(start = 6.dp, end = 6.dp, top = 2.dp, bottom = 2.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Box {
                    IconButton(onClick = { scopeMenu = true }) {
                        Icon(Icons.Default.Add, stringResource(R.string.chat_scope_menu))
                    }
                    DropdownMenu(expanded = scopeMenu, onDismissRequest = { scopeMenu = false }) {
                        DropdownMenuItem(
                            text = { Text(stringResource(R.string.chat_scope_all)) },
                            onClick = {
                                scopeThisBook = false
                                scopeMenu = false
                            },
                        )
                        DropdownMenuItem(
                            text = { Text(stringResource(R.string.chat_scope_book)) },
                            enabled = hasBook,
                            onClick = {
                                scopeThisBook = true
                                scopeMenu = false
                            },
                        )
                    }
                }
                BasicTextField(
                    value = input,
                    onValueChange = { input = it },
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
}

@Composable
private fun MessageRow(message: ChatMessage) {
    val isUser = message.role == "user"
    Row(
        Modifier.fillMaxWidth(),
        horizontalArrangement = if (isUser) Arrangement.End else Arrangement.Start,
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
            Text(
                message.content,
                style = MaterialTheme.typography.bodyLarge,
                modifier = Modifier.padding(horizontal = 16.dp, vertical = 12.dp),
            )
        }
    }
}

@Composable
private fun SuggestionRow(
    text: String,
    onClick: (String) -> Unit,
) {
    Surface(
        onClick = { onClick(text) },
        color = MaterialTheme.colorScheme.surface,
        shape = RoundedCornerShape(14.dp),
        modifier = Modifier.fillMaxWidth(),
    ) {
        Text(
            text,
            style = MaterialTheme.typography.bodyLarge,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.padding(horizontal = 12.dp, vertical = 12.dp),
        )
    }
}
