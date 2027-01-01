package dev.entangle.app.ui

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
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
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import dev.entangle.app.R
import dev.entangle.app.data.UserProfileStatsStore
import dev.entangle.app.domain.ReadingSettings
import dev.entangle.app.domain.ReadingStatsSummary
import dev.entangle.app.domain.UserProfile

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
                contentDescription = stringResource(R.string.profile_avatar),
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
                    contentDescription = stringResource(R.string.profile_reader_avatar),
                    tint = MaterialTheme.colorScheme.onPrimaryContainer,
                    modifier = Modifier.size(20.dp),
                )
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
internal fun ProfileStatsSheet(
    profile: UserProfile,
    stats: ReadingStatsSummary,
    onSaveProfile: (name: String, dailyGoalMinutes: Int) -> Unit,
    onResetStats: () -> Unit,
    onDismiss: () -> Unit,
    finishedBooksCount: Int = 0,
    highlightsCount: Int = 0,
    yearlyBookGoal: Int = 12,
    onChangeYearlyGoal: (Int) -> Unit = {},
) {
    var nameInput by rememberSaveable(profile.displayName) { mutableStateOf(profile.displayName) }
    var selectedGoal by rememberSaveable(profile.dailyGoalMinutes) { mutableIntStateOf(profile.dailyGoalMinutes) }
    var notice by rememberSaveable { mutableStateOf<String?>(null) }
    var confirmReset by rememberSaveable { mutableStateOf(false) }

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
                        stringResource(R.string.profile_title),
                        style = MaterialTheme.typography.titleLarge.copy(fontFamily = FontFamily.Serif),
                    )
                    Text(
                        nameInput.trim().takeIf { it.isNotBlank() }?.let {
                            stringResource(R.string.profile_reading_space, it)
                        }
                            ?: stringResource(R.string.profile_unique_id),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.primary,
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
                        Text(
                            stringResource(R.string.profile_today_goal),
                            style = MaterialTheme.typography.titleSmall,
                            modifier = Modifier.weight(1f),
                        )
                        Text(
                            stringResource(R.string.profile_goal_progress, todayMinutes, selectedGoal),
                            style = MaterialTheme.typography.labelMedium,
                            color = MaterialTheme.colorScheme.primary,
                        )
                    }
                    LinearProgressIndicator(
                        progress = { goalProgress },
                        modifier = Modifier.fillMaxWidth(),
                    )
                    Text(
                        stringResource(
                            R.string.profile_week_summary,
                            UserProfileStatsStore.formatReadingDuration(stats.thisWeekReadingMs),
                            stats.currentStreakDays,
                            stats.longestStreakDays,
                        ),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }

            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                StatTile(
                    label = stringResource(R.string.profile_total_read),
                    value = UserProfileStatsStore.formatReadingDuration(stats.totalReadingMs),
                    detail = stringResource(R.string.profile_sessions, stats.sessionsCount),
                    modifier = Modifier.weight(1f),
                    tag = "statTotalRead",
                )
                StatTile(
                    label = stringResource(R.string.profile_pages_turned),
                    value = stats.pagesTurned.toString(),
                    detail = stringResource(R.string.profile_books_opened, stats.booksOpenedCount),
                    modifier = Modifier.weight(1f),
                    tag = "statPagesTurned",
                )
            }
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                StatTile(
                    label = stringResource(R.string.profile_connections_explored),
                    value = stats.connectionsExplored.toString(),
                    detail = stringResource(R.string.profile_votes_given, stats.feedbackSubmitted),
                    modifier = Modifier.weight(1f),
                    tag = "statConnectionsExplored",
                )
                StatTile(
                    label = stringResource(R.string.profile_words_looked_up),
                    value = stats.dictionaryLookups.toString(),
                    detail = stringResource(R.string.profile_long_press_dictionary),
                    modifier = Modifier.weight(1f),
                    tag = "statLookups",
                )
            }

            if (stats.last7DaysMs.any { it.second > 0L }) {
                Surface(
                    shape = RoundedCornerShape(14.dp),
                    color = MaterialTheme.colorScheme.surfaceContainerLow,
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                        Text(stringResource(R.string.profile_seven_day_rhythm), style = MaterialTheme.typography.titleSmall)
                        val maxMs = stats.last7DaysMs.maxOf { it.second }.coerceAtLeast(60_000L)
                        Row(
                            Modifier.fillMaxWidth().height(76.dp),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.Bottom,
                        ) {
                            stats.last7DaysMs.forEach { (dayLabel, ms) ->
                                val barFraction = (ms.toFloat() / maxMs.toFloat()).coerceIn(0.08f, 1f)
                                val dayDescription =
                                    stringResource(
                                        R.string.profile_day_reading,
                                        dayLabel,
                                        (ms / 60_000L).toInt(),
                                    )
                                Column(
                                    horizontalAlignment = Alignment.CenterHorizontally,
                                    verticalArrangement = Arrangement.Bottom,
                                    modifier =
                                        Modifier
                                            .weight(1f)
                                            .semantics { contentDescription = dayDescription },
                                ) {
                                    Box(
                                        Modifier
                                            .width(18.dp)
                                            .height((48.dp * barFraction))
                                            .clip(RoundedCornerShape(topStart = 6.dp, topEnd = 6.dp))
                                            .background(
                                                if (ms > 0L) {
                                                    MaterialTheme.colorScheme.primary
                                                } else {
                                                    MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.5f)
                                                },
                                            ),
                                    )
                                    Text(
                                        dayLabel.take(2),
                                        style = MaterialTheme.typography.labelSmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                        modifier = Modifier.padding(top = 4.dp),
                                    )
                                }
                            }
                        }
                    }
                }
            }

            Surface(
                shape = RoundedCornerShape(14.dp),
                color = MaterialTheme.colorScheme.surfaceContainerLow,
                modifier = Modifier.fillMaxWidth(),
            ) {
                Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                        Text(
                            stringResource(R.string.profile_yearly_goal),
                            style = MaterialTheme.typography.titleSmall,
                            modifier = Modifier.weight(1f),
                        )
                        Text(
                            stringResource(
                                R.string.profile_yearly_goal_progress,
                                finishedBooksCount,
                                yearlyBookGoal,
                            ),
                            style = MaterialTheme.typography.labelMedium,
                            color = MaterialTheme.colorScheme.primary,
                        )
                    }
                    val goalDescription =
                        stringResource(
                            R.string.profile_yearly_goal_description,
                            finishedBooksCount,
                            yearlyBookGoal.coerceAtLeast(1),
                        )
                    LinearProgressIndicator(
                        progress = { (finishedBooksCount.toFloat() / yearlyBookGoal.coerceAtLeast(1).toFloat()).coerceIn(0f, 1f) },
                        modifier =
                            Modifier.fillMaxWidth().semantics {
                                contentDescription = goalDescription
                            },
                    )
                    val goalLabels =
                        listOf(6, 12, 24, 52).associateWith {
                            stringResource(R.string.profile_goal_option, it)
                        }
                    EntangleConnectedToggleGroup(
                        items = listOf(6, 12, 24, 52),
                        selected = { yearlyBookGoal == it },
                        label = { goalLabels.getValue(it) },
                        onSelect = onChangeYearlyGoal,
                        contentPadding = PaddingValues(horizontal = 8.dp, vertical = 6.dp),
                        modifier = Modifier.fillMaxWidth(),
                    )
                }
            }

            val firstChapter = stringResource(R.string.profile_milestone_first_chapter)
            val threeDayStreak = stringResource(R.string.profile_milestone_streak_3)
            val weeklongReader = stringResource(R.string.profile_milestone_streak_7)
            val bookFinisher = stringResource(R.string.profile_milestone_finisher)
            val tenHours = stringResource(R.string.profile_milestone_hours)
            val noteKeeper = stringResource(R.string.profile_milestone_notes)
            val milestones =
                buildList {
                    if (stats.sessionsCount >= 1) add(firstChapter)
                    if (stats.currentStreakDays >= 3 || stats.longestStreakDays >= 3) add(threeDayStreak)
                    if (stats.currentStreakDays >= 7 || stats.longestStreakDays >= 7) add(weeklongReader)
                    if (finishedBooksCount >= 1) add(bookFinisher)
                    if (stats.totalReadingMs >= 10L * 3_600_000L) add(tenHours)
                    if (highlightsCount >= 10) add(noteKeeper)
                }
            if (milestones.isNotEmpty()) {
                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Text(stringResource(R.string.profile_milestones), style = MaterialTheme.typography.titleSmall)
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        milestones.forEach { badge ->
                            Surface(
                                shape = RoundedCornerShape(20.dp),
                                color = MaterialTheme.colorScheme.secondaryContainer,
                            ) {
                                Text(
                                    badge,
                                    style = MaterialTheme.typography.labelMedium,
                                    color = MaterialTheme.colorScheme.onSecondaryContainer,
                                    modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp),
                                )
                            }
                        }
                    }
                }
            }

            if (stats.topBooks.isNotEmpty()) {
                Text(stringResource(R.string.profile_reading_time_by_book), style = MaterialTheme.typography.titleSmall)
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
                                    stringResource(
                                        R.string.profile_book_time,
                                        UserProfileStatsStore.formatReadingDuration(book.readingMs),
                                        book.pagesVisited,
                                    ),
                                    style = EntangleMonoTextStyle,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            }
                        }
                    }
                }
            }

            HorizontalDivider()
            Text(stringResource(R.string.profile_edit), style = MaterialTheme.typography.titleSmall)
            OutlinedTextField(
                value = nameInput,
                onValueChange = { nameInput = it.take(40) },
                label = { Text(stringResource(R.string.profile_display_name)) },
                placeholder = { Text(stringResource(R.string.profile_display_name_hint)) },
                singleLine = true,
                modifier = Modifier.fillMaxWidth().testTag("profileNameInput"),
            )
            Text(stringResource(R.string.profile_daily_goal), style = MaterialTheme.typography.labelLarge)
            val goalLabels =
                ReadingSettings.READING_GOAL_PRESETS_MINUTES
                    .map {
                        it to
                            stringResource(
                                R.string.profile_goal_minutes,
                                it,
                            )
                    }.toMap()
            EntangleConnectedToggleGroup(
                items = ReadingSettings.READING_GOAL_PRESETS_MINUTES,
                selected = { selectedGoal == it },
                label = { goalLabels.getValue(it) },
                itemTag = { "profileGoalChip-$it" },
                onSelect = { selectedGoal = it },
                contentPadding = PaddingValues(horizontal = 8.dp, vertical = 8.dp),
                modifier = Modifier.fillMaxWidth(),
            )
            Text(
                stringResource(R.string.profile_privacy_note),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            notice?.let { msg ->
                Text(msg, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.primary)
            }
            @OptIn(ExperimentalMaterial3ExpressiveApi::class)
            val buttonShapes = ButtonDefaults.shapes()
            val savedNotice = stringResource(R.string.profile_saved)
            val resetNotice = stringResource(R.string.profile_stats_reset)
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                @OptIn(ExperimentalMaterial3ExpressiveApi::class)
                Button(
                    onClick = {
                        onSaveProfile(nameInput, selectedGoal)
                        notice = savedNotice
                    },
                    shapes = buttonShapes,
                    modifier = Modifier.weight(1f).testTag("saveProfileButton"),
                ) {
                    Text(stringResource(R.string.profile_save))
                }
                if (confirmReset) {
                    @OptIn(ExperimentalMaterial3ExpressiveApi::class)
                    OutlinedButton(
                        onClick = {
                            onResetStats()
                            confirmReset = false
                            notice = resetNotice
                        },
                        shapes = buttonShapes,
                        modifier = Modifier.weight(1f),
                    ) { Text(stringResource(R.string.profile_confirm_reset)) }
                } else {
                    TextButton(onClick = { confirmReset = true }) { Text(stringResource(R.string.profile_reset_stats)) }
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
