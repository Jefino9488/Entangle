package dev.entangle.app.ui

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Person
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.material3.ripple
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import dev.entangle.app.data.UserProfileStatsStore
import dev.entangle.app.domain.ReadingStatsSummary
import dev.entangle.app.domain.UserProfile

private val GOAL_PRESETS_MINUTES = listOf(15, 30, 45, 60)

@Composable
internal fun ProfileMonogramBadge(
    displayName: String,
    modifier: Modifier = Modifier,
) {
    val initial =
        displayName
            .trim()
            .firstOrNull()
            ?.uppercaseChar()
            ?.toString()
    Box(
        modifier =
            modifier
                .size(36.dp)
                .clip(CircleShape)
                .background(MaterialTheme.colorScheme.primaryContainer),
        contentAlignment = Alignment.Center,
    ) {
        if (initial != null) {
            Text(
                initial,
                style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.SemiBold),
                color = MaterialTheme.colorScheme.onPrimaryContainer,
            )
        } else {
            Icon(
                Icons.Default.Person,
                contentDescription = "Profile",
                tint = MaterialTheme.colorScheme.onPrimaryContainer,
                modifier = Modifier.size(18.dp),
            )
        }
    }
}

@Composable
internal fun ProfileCornerAvatar(
    displayName: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val interactionSource = remember { MutableInteractionSource() }
    val scale = rememberExpressivePressScale(interactionSource, pressedScale = 0.90f)
    Surface(
        shape = CircleShape,
        color = MaterialTheme.colorScheme.primaryContainer,
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
        modifier =
            modifier
                .size(44.dp)
                .graphicsLayer {
                    scaleX = scale
                    scaleY = scale
                }.clip(CircleShape)
                .clickable(
                    interactionSource = interactionSource,
                    indication = ripple(),
                    onClick = onClick,
                ).testTag("openProfileStatsHome"),
    ) {
        Box(contentAlignment = Alignment.Center) {
            val initial =
                displayName
                    .trim()
                    .firstOrNull()
                    ?.uppercaseChar()
                    ?.toString()
            if (initial != null) {
                Text(
                    initial,
                    style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.SemiBold),
                    color = MaterialTheme.colorScheme.onPrimaryContainer,
                )
            } else {
                Icon(
                    Icons.Default.Person,
                    contentDescription = "Reader profile",
                    tint = MaterialTheme.colorScheme.onPrimaryContainer,
                    modifier = Modifier.size(20.dp),
                )
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun ProfileStatsSheet(
    profile: UserProfile,
    stats: ReadingStatsSummary,
    onSaveProfile: (name: String, dailyGoalMinutes: Int) -> Unit,
    onResetStats: () -> Unit,
    onDismiss: () -> Unit,
) {
    var nameInput by rememberSaveable(profile.displayName) { mutableStateOf(profile.displayName) }
    var selectedGoal by rememberSaveable(profile.dailyGoalMinutes) { mutableIntStateOf(profile.dailyGoalMinutes) }
    var notice by rememberSaveable { mutableStateOf<String?>(null) }
    var confirmReset by rememberSaveable { mutableStateOf(false) }

    val previewId = UserProfileStatsStore.generateProfileId(nameInput, profile.installId)
    val todayMinutes = (stats.todayReadingMs / 60_000L).toInt()
    val goalMs = selectedGoal.coerceAtLeast(1) * 60_000L
    val goalProgress = (stats.todayReadingMs.toFloat() / goalMs.toFloat()).coerceIn(0f, 1f)

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
    ) {
        Column(
            Modifier
                .fillMaxWidth()
                .heightIn(max = 680.dp)
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 20.dp, vertical = 12.dp)
                .testTag("profileStatsSheet"),
            verticalArrangement = Arrangement.spacedBy(14.dp),
        ) {
            Row(
                Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                ProfileMonogramBadge(nameInput, modifier = Modifier.size(44.dp))
                Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                    Text(
                        "Reader Profile & Stats",
                        style = MaterialTheme.typography.titleLarge.copy(fontFamily = FontFamily.Serif),
                    )
                    Text(
                        "Unique ID: $previewId",
                        style = EntangleMonoTextStyle,
                        color = MaterialTheme.colorScheme.primary,
                        modifier = Modifier.testTag("profileUniqueIdText"),
                    )
                }
            }

            Surface(
                shape = RoundedCornerShape(14.dp),
                color = MaterialTheme.colorScheme.surfaceContainerLow,
                modifier = Modifier.fillMaxWidth(),
            ) {
                Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                        Text("Today's reading goal", style = MaterialTheme.typography.titleSmall, modifier = Modifier.weight(1f))
                        Text(
                            "$todayMinutes / $selectedGoal min",
                            style = MaterialTheme.typography.labelMedium,
                            color = MaterialTheme.colorScheme.primary,
                        )
                    }
                    LinearProgressIndicator(
                        progress = { goalProgress },
                        modifier = Modifier.fillMaxWidth(),
                    )
                    Text(
                        "This week: ${UserProfileStatsStore.formatReadingDuration(stats.thisWeekReadingMs)} · " +
                            "Current streak: ${stats.currentStreakDays}d (best ${stats.longestStreakDays}d)",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }

            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                StatTile(
                    label = "Total read",
                    value = UserProfileStatsStore.formatReadingDuration(stats.totalReadingMs),
                    detail = "${stats.sessionsCount} sessions",
                    modifier = Modifier.weight(1f),
                    tag = "statTotalRead",
                )
                StatTile(
                    label = "Pages turned",
                    value = stats.pagesTurned.toString(),
                    detail = "${stats.booksOpenedCount} books opened",
                    modifier = Modifier.weight(1f),
                    tag = "statPagesTurned",
                )
            }
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                StatTile(
                    label = "Connections explored",
                    value = stats.connectionsExplored.toString(),
                    detail = "${stats.feedbackSubmitted} votes given",
                    modifier = Modifier.weight(1f),
                    tag = "statConnectionsExplored",
                )
                StatTile(
                    label = "Words looked up",
                    value = stats.dictionaryLookups.toString(),
                    detail = "Long-press dictionary",
                    modifier = Modifier.weight(1f),
                    tag = "statLookups",
                )
            }

            if (stats.topBooks.isNotEmpty()) {
                Text("Reading time by book", style = MaterialTheme.typography.titleSmall)
                Surface(
                    shape = RoundedCornerShape(14.dp),
                    color = MaterialTheme.colorScheme.surfaceContainerLow,
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        stats.topBooks.take(5).forEachIndexed { idx, book ->
                            if (idx > 0) HorizontalDivider()
                            Row(
                                Modifier.fillMaxWidth(),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                            ) {
                                Text(
                                    EntangleFormatting.readableBookTitle(book.title),
                                    style = MaterialTheme.typography.bodyMedium,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                    modifier = Modifier.weight(1f),
                                )
                                Text(
                                    "${UserProfileStatsStore.formatReadingDuration(book.readingMs)} · ${book.pagesVisited}p",
                                    style = EntangleMonoTextStyle,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            }
                        }
                    }
                }
            }

            HorizontalDivider()
            Text("Edit profile", style = MaterialTheme.typography.titleSmall)
            OutlinedTextField(
                value = nameInput,
                onValueChange = { nameInput = it.take(40) },
                label = { Text("Display name") },
                placeholder = { Text("e.g. Alex") },
                singleLine = true,
                modifier = Modifier.fillMaxWidth().testTag("profileNameInput"),
            )
            Text("Daily reading goal", style = MaterialTheme.typography.labelLarge)
            EntangleConnectedToggleGroup(
                items = GOAL_PRESETS_MINUTES,
                selected = { selectedGoal == it },
                label = { "${it}m" },
                itemTag = { "profileGoalChip-$it" },
                onSelect = { selectedGoal = it },
                contentPadding = PaddingValues(horizontal = 8.dp, vertical = 8.dp),
                modifier = Modifier.fillMaxWidth(),
            )
            Text(
                "Your name and reading metrics stay local on this device. Only the pseudonymous ID ($previewId) is used to distinguish installs in diagnostics.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            notice?.let { msg ->
                Text(msg, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.primary)
            }
            @OptIn(ExperimentalMaterial3ExpressiveApi::class)
            val buttonShapes = ButtonDefaults.shapes()
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                @OptIn(ExperimentalMaterial3ExpressiveApi::class)
                Button(
                    onClick = {
                        onSaveProfile(nameInput, selectedGoal)
                        notice = "Saved profile ($previewId)."
                    },
                    shapes = buttonShapes,
                    modifier = Modifier.weight(1f).testTag("saveProfileButton"),
                ) {
                    Text("Save profile")
                }
                if (confirmReset) {
                    @OptIn(ExperimentalMaterial3ExpressiveApi::class)
                    OutlinedButton(
                        onClick = {
                            onResetStats()
                            confirmReset = false
                            notice = "Reading stats reset."
                        },
                        shapes = buttonShapes,
                        modifier = Modifier.weight(1f),
                    ) { Text("Confirm reset") }
                } else {
                    TextButton(onClick = { confirmReset = true }) { Text("Reset stats") }
                }
            }
        }
    }
}

@Composable
private fun StatTile(
    label: String,
    value: String,
    detail: String,
    modifier: Modifier = Modifier,
    tag: String? = null,
) {
    Surface(
        shape = RoundedCornerShape(14.dp),
        color = MaterialTheme.colorScheme.surfaceContainerLow,
        modifier =
            modifier
                .semantics(mergeDescendants = true) {}
                .let { if (tag != null) it.testTag(tag) else it },
    ) {
        Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Text(label, style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
            Text(value, style = MaterialTheme.typography.titleLarge.copy(fontWeight = FontWeight.SemiBold))
            Text(detail, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}
