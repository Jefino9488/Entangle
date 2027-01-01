package dev.entangle.app.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.LoadingIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import dev.entangle.app.R
import dev.entangle.app.core.AppState
import dev.entangle.app.core.EntangleViewModel
import dev.entangle.app.data.OpenRouterProtocol

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun OpenRouterSettingsSection(
    state: AppState,
    viewModel: EntangleViewModel,
) {
    val configuration = state.openRouter
    // Do not use rememberSaveable for credentials: Android saved state must never contain the key.
    var keyInput by remember { mutableStateOf("") }
    var showModels by rememberSaveable { mutableStateOf(false) }
    var query by rememberSaveable { mutableStateOf("") }
    val selected = state.openRouterModels.find { it.id == configuration.modelId }
    val filtered =
        remember(state.openRouterModels, configuration.freeOnly, query) {
            state.openRouterModels.filter {
                (!configuration.freeOnly || it.free) &&
                    (it.name.contains(query, true) || it.id.contains(query, true))
            }
        }
    if (showModels) {
        ModalBottomSheet(
            onDismissRequest = { showModels = false },
            sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
        ) {
            Column(
                Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 8.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                    Text(stringResource(R.string.openrouter_choose_model), Modifier.weight(1f), style = MaterialTheme.typography.titleLarge)
                    TextButton(onClick = { showModels = false }) { Text(stringResource(R.string.action_close)) }
                }
                OutlinedTextField(
                    query,
                    { query = it },
                    placeholder = { Text(stringResource(R.string.openrouter_search_models)) },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth().testTag("modelQuery"),
                )
                LazyColumn(Modifier.heightIn(max = 380.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    if (filtered.isEmpty()) item { Text(stringResource(R.string.openrouter_no_models)) }
                    items(filtered, key = { it.id }) { model ->
                        TextButton(
                            onClick = {
                                viewModel.updateOpenRouter(configuration.copy(modelId = model.id))
                                showModels = false
                            },
                            modifier = Modifier.fillMaxWidth().testTag("model-${model.id}"),
                        ) {
                            Column(Modifier.fillMaxWidth()) {
                                Text(model.name, style = MaterialTheme.typography.titleSmall)
                                Text(OpenRouterProtocol.priceLabel(model), style = MaterialTheme.typography.bodySmall)
                            }
                        }
                    }
                }
            }
        }
    }
    Column(verticalArrangement = Arrangement.spacedBy(14.dp), modifier = Modifier.testTag("openRouterSettings")) {
        Text(stringResource(R.string.openrouter_title), style = MaterialTheme.typography.titleLarge)
        Text(stringResource(R.string.openrouter_explanation), style = MaterialTheme.typography.bodyMedium)
        OutlinedTextField(
            keyInput,
            { keyInput = it },
            label = { Text(if (configuration.hasKey) "Replace personal key" else "Your personal access key") },
            visualTransformation = PasswordVisualTransformation(),
            singleLine = true,
            modifier = Modifier.fillMaxWidth().testTag("openRouterApiKey"),
            supportingText = {
                Text(
                    if (configuration.hasKey) {
                        "An access key is saved on this device."
                    } else {
                        "Enter your own key. Nothing is shared until you ask."
                    },
                )
            },
        )
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Button(
                onClick = {
                    viewModel.saveOpenRouterKey(keyInput)
                    keyInput = ""
                },
                enabled =
                    keyInput.isNotBlank() && !state.openRouterKeySaving,
                modifier = Modifier.testTag("saveOpenRouterKey"),
            ) { Text(stringResource(R.string.openrouter_save_key)) }
            if (configuration.hasKey) {
                TextButton(
                    onClick = viewModel::removeOpenRouterKey,
                    modifier = Modifier.testTag("removeOpenRouterKey"),
                ) {
                    Text(stringResource(R.string.openrouter_remove_key))
                }
            }
        }
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text(stringResource(R.string.openrouter_free_only), style = MaterialTheme.typography.titleSmall)
                Text(stringResource(R.string.openrouter_free_only_desc), style = MaterialTheme.typography.bodySmall)
            }
            Switch(configuration.freeOnly, {
                viewModel.updateOpenRouter(configuration.copy(freeOnly = it))
            }, modifier = Modifier.testTag("freeModelsOnly"))
        }
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            TextButton(
                onClick = viewModel::loadOpenRouterModels,
                enabled = !state.openRouterLoading,
                modifier = Modifier.testTag("refreshOpenRouterModels"),
            ) {
                Text(stringResource(R.string.openrouter_refresh_models))
            }
            TextButton(onClick = {
                showModels = true
            }, enabled = state.openRouterModels.isNotEmpty(), modifier = Modifier.testTag("chooseOpenRouterModel")) {
                Text(stringResource(R.string.openrouter_choose_model_action))
            }
        }
        Text(selected?.name ?: configuration.modelId.ifBlank { "No helper selected" }, style = MaterialTheme.typography.titleSmall)
        selected?.let { Text(OpenRouterProtocol.priceLabel(it), style = MaterialTheme.typography.bodySmall) }
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text(stringResource(R.string.openrouter_review_connections), style = MaterialTheme.typography.titleSmall)
                Text(
                    "When you double-tap a passage, summarize why related passages connect.",
                    style = MaterialTheme.typography.bodySmall,
                )
            }
            Switch(
                configuration.enabled,
                { viewModel.updateOpenRouter(configuration.copy(enabled = it)) },
                enabled =
                    configuration.hasKey && selected != null,
                modifier = Modifier.testTag("enableOpenRouterReview"),
            )
        }
        if (configuration.hasKey) {
            TextButton(
                onClick = viewModel::testOpenRouterConnection,
                enabled = !state.openRouterLoading,
                modifier = Modifier.testTag("testOpenRouterConnection"),
            ) {
                Text(stringResource(R.string.openrouter_test_connection))
            }
        }
        if (state.openRouterLoading || state.openRouterKeySaving) LoadingIndicator()
        state.openRouterNotice?.let {
            Text(
                it,
                style = MaterialTheme.typography.bodySmall,
                modifier = Modifier.testTag("openRouterNotice"),
            )
        }
        Text(
            "Explanations appear only after you open a connection. Quotes are checked against your indexed sources.",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.padding(bottom = 4.dp),
        )
    }
}
