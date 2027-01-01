package dev.entangle.app.features.discover.plugins

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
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
import androidx.compose.material3.PrimaryTabRow
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Tab
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import coil.compose.AsyncImage
import dev.entangle.app.R
import dev.entangle.app.features.discover.DiscoverState

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun PluginSourcesSheet(
    snapshot: PluginRepositorySnapshot,
    discoverState: DiscoverState,
    onAddRepository: (String) -> Unit,
    onRemoveRepository: (String) -> Unit,
    onRefreshRepositories: () -> Unit,
    onInstallListing: (RemotePluginListing) -> Unit,
    onUpdatePlugin: (String) -> Unit,
    onUpdateAllPlugins: () -> Unit,
    onImportLocalUri: (android.net.Uri) -> Unit,
    onToggleEnabled: (String, Boolean) -> Unit,
    onUninstallPlugin: (String) -> Unit,
    onOpenPlugin: (InstalledPlugin) -> Unit,
    onDismiss: () -> Unit,
) {
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    var activeTab by remember { mutableIntStateOf(0) }
    var showAddRepoDialog by remember { mutableStateOf(false) }
    var repoUrlDraft by remember { mutableStateOf("") }
    var filterQuery by remember { mutableStateOf("") }
    var kindFilter by remember { mutableStateOf<PluginKind?>(null) }

    val localFileLauncher =
        rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
            if (uri != null) onImportLocalUri(uri)
        }

    if (showAddRepoDialog) {
        AlertDialog(
            onDismissRequest = { showAddRepoDialog = false },
            title = { Text(stringResource(R.string.sources_add_list_title)) },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(
                        stringResource(R.string.sources_add_list_hint),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    OutlinedTextField(
                        value = repoUrlDraft,
                        onValueChange = { repoUrlDraft = it },
                        singleLine = true,
                        placeholder = { Text(stringResource(R.string.sources_add_list_placeholder)) },
                        modifier = Modifier.fillMaxWidth().testTag("repoUrlField"),
                    )
                }
            },
            confirmButton = {
                Button(
                    onClick = {
                        val trimmed = repoUrlDraft.trim()
                        if (trimmed.isNotEmpty()) {
                            onAddRepository(trimmed)
                            repoUrlDraft = ""
                            showAddRepoDialog = false
                            activeTab = 1
                        }
                    },
                    enabled = repoUrlDraft.isNotBlank() && !discoverState.pluginBusy,
                ) { Text(stringResource(R.string.action_create)) }
            },
            dismissButton = {
                TextButton(onClick = { showAddRepoDialog = false }) {
                    Text(stringResource(R.string.action_cancel))
                }
            },
        )
    }

    val updatesAvailableCount = snapshot.installed.count { it.hasUpdate }
    val installedById = remember(snapshot.installed) { snapshot.installed.associateBy { it.id } }

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = sheetState,
    ) {
        Column(
            modifier =
                Modifier
                    .fillMaxWidth()
                    .navigationBarsPadding()
                    .padding(bottom = 16.dp),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 4.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    stringResource(R.string.sources_title),
                    style = MaterialTheme.typography.titleLarge,
                    modifier = Modifier.weight(1f),
                )
                if (updatesAvailableCount > 0) {
                    TextButton(
                        onClick = onUpdateAllPlugins,
                        enabled = !discoverState.pluginBusy,
                    ) {
                        Text(stringResource(R.string.sources_update_all, updatesAvailableCount))
                    }
                }
                IconButton(
                    onClick = onRefreshRepositories,
                    enabled = !discoverState.pluginBusy && snapshot.repos.isNotEmpty(),
                ) {
                    Icon(Icons.Default.Refresh, contentDescription = stringResource(R.string.sources_check_updates))
                }
            }

            Row(
                modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 6.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                OutlinedButton(
                    onClick = { showAddRepoDialog = true },
                    modifier = Modifier.weight(1f),
                ) {
                    Icon(Icons.Default.Add, null, Modifier.size(16.dp))
                    Spacer(Modifier.width(6.dp))
                    Text(stringResource(R.string.sources_add_list), maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
                OutlinedButton(
                    onClick = {
                        localFileLauncher.launch(arrayOf("*/*"))
                    },
                    modifier = Modifier.weight(1f),
                ) {
                    Text(stringResource(R.string.sources_install_file), maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
            }

            PrimaryTabRow(selectedTabIndex = activeTab) {
                Tab(
                    selected = activeTab == 0,
                    onClick = { activeTab = 0 },
                    text = { Text("${stringResource(R.string.sources_tab_installed)} (${snapshot.installed.size})") },
                )
                Tab(
                    selected = activeTab == 1,
                    onClick = { activeTab = 1 },
                    text = { Text("${stringResource(R.string.sources_tab_browse)} (${snapshot.available.size})") },
                )
            }

            if (activeTab == 0) {
                if (snapshot.installed.isEmpty()) {
                    Text(
                        stringResource(R.string.sources_empty_installed),
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(20.dp),
                    )
                } else {
                    LazyColumn(
                        contentPadding = PaddingValues(16.dp),
                        verticalArrangement = Arrangement.spacedBy(10.dp),
                        modifier = Modifier.fillMaxWidth().height(420.dp),
                    ) {
                        items(snapshot.installed, key = { it.id }) { plugin ->
                            InstalledPluginCard(
                                plugin = plugin,
                                busy = discoverState.pluginBusy && discoverState.pluginBusyPluginId == plugin.id,
                                onToggle = { enabled -> onToggleEnabled(plugin.id, enabled) },
                                onUpdate = { onUpdatePlugin(plugin.id) },
                                onUninstall = { onUninstallPlugin(plugin.id) },
                                onOpen = {
                                    onOpenPlugin(plugin)
                                    onDismiss()
                                },
                            )
                        }
                    }
                }
            } else {
                Column(modifier = Modifier.fillMaxWidth()) {
                    if (snapshot.repos.isNotEmpty()) {
                        Column(Modifier.padding(horizontal = 16.dp, vertical = 8.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                            snapshot.repos.forEach { repo ->
                                Row(
                                    verticalAlignment = Alignment.CenterVertically,
                                    modifier = Modifier.fillMaxWidth(),
                                ) {
                                    Column(Modifier.weight(1f)) {
                                        Text(
                                            repo.name,
                                            style = MaterialTheme.typography.labelLarge,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis,
                                        )
                                        Text(
                                            repo.url,
                                            style = MaterialTheme.typography.labelSmall,
                                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis,
                                        )
                                    }
                                    IconButton(onClick = { onRemoveRepository(repo.url) }) {
                                        Icon(Icons.Default.Delete, contentDescription = "Remove list", modifier = Modifier.size(18.dp))
                                    }
                                }
                            }
                            HorizontalDivider()
                        }
                    }
                    if (snapshot.available.isEmpty()) {
                        Text(
                            stringResource(R.string.sources_empty_browse),
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.padding(20.dp),
                        )
                    } else {
                        OutlinedTextField(
                            value = filterQuery,
                            onValueChange = { filterQuery = it },
                            singleLine = true,
                            placeholder = { Text(stringResource(R.string.sources_search_hint)) },
                            modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 4.dp),
                        )
                        Row(
                            modifier = Modifier.padding(horizontal = 16.dp, vertical = 4.dp),
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            FilterChip(
                                selected = kindFilter == null,
                                onClick = { kindFilter = null },
                                label = { Text("All") },
                            )
                            FilterChip(
                                selected = kindFilter == PluginKind.NOVEL,
                                onClick = { kindFilter = PluginKind.NOVEL },
                                label = { Text(PluginKind.NOVEL.label) },
                            )
                            FilterChip(
                                selected = kindFilter == PluginKind.MANGA,
                                onClick = { kindFilter = PluginKind.MANGA },
                                label = { Text(PluginKind.MANGA.label) },
                            )
                        }
                        val q = filterQuery.trim().lowercase()
                        val filtered =
                            remember(snapshot.available, q, kindFilter) {
                                snapshot.available.filter { listing ->
                                    (kindFilter == null || listing.kind == kindFilter) &&
                                        (
                                            q.isEmpty() ||
                                                listing.name.lowercase().contains(q) ||
                                                listing.lang.lowercase().contains(q) ||
                                                listing.site.lowercase().contains(q)
                                        )
                                }
                            }
                        LazyColumn(
                            contentPadding = PaddingValues(16.dp),
                            verticalArrangement = Arrangement.spacedBy(8.dp),
                            modifier = Modifier.fillMaxWidth().height(360.dp),
                        ) {
                            items(filtered, key = { "${it.repoUrl}|${it.id}" }) { listing ->
                                val installed = installedById[listing.id]
                                val isBusy = discoverState.pluginBusy && discoverState.pluginBusyPluginId == listing.id
                                BrowseListingCard(
                                    listing = listing,
                                    installed = installed,
                                    busy = isBusy,
                                    onInstall = { onInstallListing(listing) },
                                    onUpdate = { onUpdatePlugin(listing.id) },
                                )
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun InstalledPluginCard(
    plugin: InstalledPlugin,
    busy: Boolean,
    onToggle: (Boolean) -> Unit,
    onUpdate: () -> Unit,
    onUninstall: () -> Unit,
    onOpen: () -> Unit,
) {
    Surface(
        shape = RoundedCornerShape(12.dp),
        color = MaterialTheme.colorScheme.surfaceContainerLow,
        border = BorderStroke(0.5.dp, MaterialTheme.colorScheme.outlineVariant),
        onClick = onOpen,
    ) {
        Row(
            modifier = Modifier.fillMaxWidth().padding(12.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            PluginIcon(plugin.iconUrl, plugin.name)
            Column(Modifier.weight(1f)) {
                Text(plugin.name, style = MaterialTheme.typography.titleSmall, maxLines = 1, overflow = TextOverflow.Ellipsis)
                Text(
                    listOf(plugin.kind.label, plugin.lang, "v${plugin.version}").filter { it.isNotBlank() }.joinToString(" · "),
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                )
            }
            if (busy) {
                CircularProgressIndicator(Modifier.size(20.dp), strokeWidth = 2.dp)
            } else if (plugin.hasUpdate) {
                Button(onClick = onUpdate, contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp)) {
                    Text(stringResource(R.string.sources_update), style = MaterialTheme.typography.labelMedium)
                }
            }
            Switch(checked = plugin.enabled, onCheckedChange = onToggle)
            IconButton(onClick = onUninstall) {
                Icon(Icons.Default.Delete, contentDescription = "Remove source", modifier = Modifier.size(18.dp))
            }
        }
    }
}

@Composable
private fun BrowseListingCard(
    listing: RemotePluginListing,
    installed: InstalledPlugin?,
    busy: Boolean,
    onInstall: () -> Unit,
    onUpdate: () -> Unit,
) {
    Surface(
        shape = RoundedCornerShape(12.dp),
        color = MaterialTheme.colorScheme.surfaceContainerLow,
        border = BorderStroke(0.5.dp, MaterialTheme.colorScheme.outlineVariant),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth().padding(12.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            PluginIcon(listing.iconUrl, listing.name)
            Column(Modifier.weight(1f)) {
                Text(listing.name, style = MaterialTheme.typography.titleSmall, maxLines = 1, overflow = TextOverflow.Ellipsis)
                Text(
                    listOf(listing.kind.label, listing.lang, "v${listing.version}").filter { it.isNotBlank() }.joinToString(" · "),
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                )
            }
            when {
                busy -> CircularProgressIndicator(Modifier.size(20.dp), strokeWidth = 2.dp)
                installed == null ->
                    OutlinedButton(onClick = onInstall, contentPadding = PaddingValues(horizontal = 12.dp, vertical = 4.dp)) {
                        Text(stringResource(R.string.sources_install))
                    }
                installed.hasUpdate ->
                    Button(onClick = onUpdate, contentPadding = PaddingValues(horizontal = 12.dp, vertical = 4.dp)) {
                        Text(stringResource(R.string.sources_update))
                    }
                else ->
                    Text(
                        stringResource(R.string.sources_installed_badge),
                        style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.primary,
                        modifier = Modifier.padding(horizontal = 6.dp),
                    )
            }
        }
    }
}

@Composable
private fun PluginIcon(
    iconUrl: String?,
    fallbackName: String,
) {
    Surface(
        shape = RoundedCornerShape(8.dp),
        color = MaterialTheme.colorScheme.surfaceContainerHighest,
        modifier = Modifier.size(36.dp),
    ) {
        Box(contentAlignment = Alignment.Center) {
            Text(fallbackName.take(1).uppercase(), style = MaterialTheme.typography.labelLarge)
            if (!iconUrl.isNullOrBlank()) {
                AsyncImage(
                    model = iconUrl,
                    contentDescription = null,
                    contentScale = ContentScale.Crop,
                    modifier = Modifier.size(36.dp).clip(RoundedCornerShape(8.dp)),
                )
            }
        }
    }
}
