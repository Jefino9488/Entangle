package dev.entangle.app.ui

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material.icons.filled.KeyboardArrowUp
import androidx.compose.material.icons.filled.Star
import androidx.compose.material.icons.outlined.Star
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import dev.entangle.app.R
import dev.entangle.app.core.AppState
import dev.entangle.app.core.EntangleViewModel
import dev.entangle.app.domain.DocumentDetailsUpdate
import dev.entangle.app.domain.DocumentFormats
import dev.entangle.app.domain.LibraryDocument
import dev.entangle.app.domain.ReadingStatus
import kotlin.math.roundToInt

@OptIn(ExperimentalMaterial3Api::class, ExperimentalMaterial3ExpressiveApi::class, ExperimentalLayoutApi::class)
@Composable
internal fun BookDetailsSheet(
    book: LibraryDocument,
    state: AppState,
    viewModel: EntangleViewModel,
    onRead: (LibraryDocument) -> Unit,
    onOpenNotebookForBook: (LibraryDocument) -> Unit,
    onCreateShelf: () -> Unit,
    onDismiss: () -> Unit,
) {
    val haptics = rememberEntangleHaptics(state.readingSettings.hapticsEnabled)
    val catalogEntry = state.catalogMetadata[book.id]
    val resolvedAuthor = book.author?.takeIf { it.isNotBlank() } ?: catalogEntry?.author?.takeIf { it.isNotBlank() }
    val formatLabel = DocumentFormats.friendlyLabel(book.mediaType)
    val isComic = DocumentFormats.isComic(book.mediaType)
    val notesCount = state.libraryAnnotations.count { it.annotation.documentId == book.id }

    var confirmRemove by rememberSaveable(book.id) { mutableStateOf(false) }
    var manageFileExpanded by rememberSaveable(book.id) { mutableStateOf(book.ingestionState == "failed") }
    var editingInfo by rememberSaveable(book.id) { mutableStateOf(false) }

    var editTitle by rememberSaveable(book.id, editingInfo) { mutableStateOf(EntangleFormatting.readableBookTitle(book.title)) }
    var editAuthor by rememberSaveable(book.id, editingInfo) { mutableStateOf(resolvedAuthor.orEmpty()) }
    var editSeries by rememberSaveable(book.id, editingInfo) { mutableStateOf(book.seriesName.orEmpty()) }
    var editSeriesNum by rememberSaveable(book.id, editingInfo) {
        mutableStateOf(
            book.seriesIndex
                ?.let { idx ->
                    if (idx % 1.0 == 0.0) idx.toInt().toString() else idx.toString()
                }.orEmpty(),
        )
    }
    var editDescription by rememberSaveable(book.id, editingInfo) { mutableStateOf(book.description.orEmpty()) }

    val sheetShapes = ButtonDefaults.shapes()

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
        modifier = Modifier.testTag("bookHoldSheet"),
    ) {
        Column(
            Modifier
                .fillMaxWidth()
                .heightIn(max = 680.dp)
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 20.dp, vertical = 10.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp),
        ) {
            if (editingInfo) {
                val parsedSeriesIndex = editSeriesNum.trim().toDoubleOrNull()
                val seriesIndexInvalid =
                    editSeriesNum.isNotBlank() && (parsedSeriesIndex == null || parsedSeriesIndex < 0.0)
                Text(
                    stringResource(R.string.book_details_edit_title),
                    style = MaterialTheme.typography.titleLarge.copy(fontFamily = FontFamily.Serif),
                )
                OutlinedTextField(
                    value = editTitle,
                    onValueChange = { editTitle = it.take(160) },
                    label = { Text(stringResource(R.string.book_details_title)) },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )
                OutlinedTextField(
                    value = editAuthor,
                    onValueChange = { editAuthor = it.take(120) },
                    label = { Text(stringResource(R.string.book_details_author)) },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    OutlinedTextField(
                        value = editSeries,
                        onValueChange = { editSeries = it.take(100) },
                        label = { Text(stringResource(R.string.book_details_series)) },
                        singleLine = true,
                        modifier = Modifier.weight(2f),
                    )
                    OutlinedTextField(
                        value = editSeriesNum,
                        onValueChange = { editSeriesNum = it.take(8) },
                        label = { Text(stringResource(R.string.book_details_series_number)) },
                        singleLine = true,
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
                        isError = seriesIndexInvalid,
                        supportingText = {
                            if (seriesIndexInvalid) {
                                Text(stringResource(R.string.book_details_series_number_error))
                            }
                        },
                        modifier = Modifier.weight(1f),
                    )
                }
                OutlinedTextField(
                    value = editDescription,
                    onValueChange = { editDescription = it.take(2000) },
                    label = { Text(stringResource(R.string.book_details_description)) },
                    minLines = 3,
                    maxLines = 5,
                    modifier = Modifier.fillMaxWidth(),
                )
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
                    TextButton(onClick = { editingInfo = false }) { Text(stringResource(R.string.action_cancel)) }
                    Button(
                        onClick = {
                            haptics.confirm()
                            viewModel.updateDocumentDetails(
                                book.id,
                                DocumentDetailsUpdate(
                                    title = editTitle.trim().takeIf { it.isNotBlank() },
                                    author = editAuthor,
                                    seriesName = editSeries,
                                    seriesIndex = parsedSeriesIndex,
                                    clearSeriesIndex = editSeriesNum.isBlank(),
                                    description = editDescription,
                                ),
                            )
                            editingInfo = false
                        },
                        enabled = editTitle.isNotBlank() && !seriesIndexInvalid,
                        shapes = sheetShapes,
                    ) { Text(stringResource(R.string.action_save)) }
                }
            } else {
                Row(
                    Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(14.dp),
                    verticalAlignment = Alignment.Top,
                ) {
                    Box(Modifier.width(86.dp)) { BookCover(book, compactBadge = true) }
                    Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.Top) {
                            Text(
                                EntangleFormatting.readableBookTitle(book.title),
                                style = MaterialTheme.typography.titleLarge.copy(fontFamily = FontFamily.Serif),
                                maxLines = 3,
                                overflow = TextOverflow.Ellipsis,
                                modifier = Modifier.weight(1f),
                            )
                            IconButton(
                                onClick = {
                                    haptics.tap()
                                    editingInfo = true
                                },
                                modifier = Modifier.size(36.dp).testTag("editBookDetails"),
                            ) {
                                Icon(
                                    Icons.Default.Edit,
                                    contentDescription = stringResource(R.string.book_details_edit),
                                    modifier = Modifier.size(18.dp),
                                )
                            }
                        }
                        if (resolvedAuthor != null) {
                            Text(
                                resolvedAuthor,
                                style = MaterialTheme.typography.bodyMedium,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                        val seriesBadge =
                            book.seriesName?.takeIf { it.isNotBlank() }?.let { series ->
                                val idx =
                                    book.seriesIndex
                                        ?.let { num ->
                                            if (num % 1.0 == 0.0) " #${num.toInt()}" else " #$num"
                                        }.orEmpty()
                                "$series$idx"
                            }
                        if (seriesBadge != null) {
                            Text(
                                seriesBadge,
                                style = MaterialTheme.typography.labelMedium,
                                color = MaterialTheme.colorScheme.primary,
                            )
                        }
                        val savedProgress = book.progressFraction
                        val progressText =
                            when {
                                book.statusEnum == ReadingStatus.FINISHED ->
                                    stringResource(R.string.book_details_finished, formatLabel)
                                book.isPdf && book.totalPages > 0 && (book.lastReadAt != null || book.pageIndex > 0) -> {
                                    val pct = (((book.pageIndex + 1).toFloat() / book.totalPages) * 100f).roundToInt().coerceIn(1, 100)
                                    stringResource(
                                        R.string.book_details_pdf_progress,
                                        formatLabel,
                                        pct,
                                        book.pageIndex + 1,
                                        book.totalPages,
                                    )
                                }
                                savedProgress != null -> {
                                    val pct = (savedProgress * 100f).roundToInt().coerceIn(1, 100)
                                    stringResource(R.string.book_details_progress, formatLabel, pct)
                                }
                                book.lastReadAt != null ->
                                    stringResource(R.string.book_details_position, formatLabel, book.pageIndex + 1)
                                else -> formatLabel
                            }
                        Text(
                            progressText,
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                        val offlineLabel =
                            when {
                                book.cachedLocally && book.isAvailableRemotely ->
                                    stringResource(R.string.book_details_offline_backup)
                                book.cachedLocally -> stringResource(R.string.book_details_offline)
                                book.isAvailableRemotely -> stringResource(R.string.book_details_drive)
                                else -> stringResource(R.string.book_details_summary_only)
                            }
                        Text(
                            offlineLabel,
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.primary,
                        )
                    }
                }

                book.progressFraction?.let { progress ->
                    LinearProgressIndicator(
                        progress = { progress },
                        modifier =
                            Modifier.fillMaxWidth().semantics {
                                contentDescription = "$formatLabel ${(progress * 100f).roundToInt()}%"
                            },
                    )
                }

                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    Button(
                        shapes = sheetShapes,
                        onClick = {
                            haptics.tap()
                            onRead(book)
                        },
                        modifier = Modifier.weight(1f),
                    ) {
                        Text(
                            if (book.lastReadAt != null && book.statusEnum != ReadingStatus.FINISHED) {
                                stringResource(R.string.book_details_continue_reading)
                            } else {
                                stringResource(R.string.home_read_book)
                            },
                        )
                    }
                    OutlinedButton(
                        shapes = sheetShapes,
                        onClick = {
                            haptics.tap()
                            onOpenNotebookForBook(book)
                        },
                    ) {
                        Text(
                            if (notesCount > 0) {
                                stringResource(R.string.book_details_notes_count, notesCount)
                            } else {
                                stringResource(R.string.book_details_notes)
                            },
                        )
                    }
                }

                HorizontalDivider()

                // Reading status
                Text(
                    stringResource(R.string.book_details_reading_status),
                    style = MaterialTheme.typography.labelLarge,
                    color = MaterialTheme.colorScheme.primary,
                )
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    listOf(
                        ReadingStatus.WANT_TO_READ,
                        ReadingStatus.READING,
                        ReadingStatus.FINISHED,
                        ReadingStatus.PAUSED,
                    ).forEach { status ->
                        EntangleExpressiveFilterPill(
                            selected = book.statusEnum == status,
                            label = stringResource(status.labelRes),
                            onClick = {
                                haptics.tap()
                                val nextKey = if (book.statusEnum == status) ReadingStatus.UNREAD.key else status.key
                                viewModel.updateDocumentDetails(
                                    book.id,
                                    DocumentDetailsUpdate(readingStatus = nextKey),
                                )
                            },
                            modifier = Modifier.testTag("status-${status.key}"),
                        )
                    }
                }

                // Personal star rating
                Row(
                    Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween,
                ) {
                    Text(stringResource(R.string.book_details_your_rating), style = MaterialTheme.typography.labelLarge)
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        val currentRating = book.rating ?: 0
                        for (star in 1..5) {
                            val filled = star <= currentRating
                            IconButton(
                                onClick = {
                                    haptics.tap()
                                    if (currentRating == star) {
                                        viewModel.updateDocumentDetails(book.id, DocumentDetailsUpdate(clearRating = true))
                                    } else {
                                        viewModel.updateDocumentDetails(book.id, DocumentDetailsUpdate(rating = star))
                                    }
                                },
                                modifier = Modifier.size(36.dp).testTag("rateStar-$star"),
                            ) {
                                Icon(
                                    if (filled) Icons.Filled.Star else Icons.Outlined.Star,
                                    contentDescription = stringResource(R.string.book_details_rate_stars, star),
                                    tint =
                                        if (filled) {
                                            Color(
                                                0xFFE0A82E,
                                            )
                                        } else {
                                            MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.45f)
                                        },
                                )
                            }
                        }
                    }
                }

                if (!book.description.isNullOrBlank()) {
                    Surface(
                        shape = RoundedCornerShape(12.dp),
                        color = MaterialTheme.colorScheme.surfaceContainerLow,
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                            Text(
                                stringResource(R.string.book_details_about),
                                style = MaterialTheme.typography.labelMedium,
                                color = MaterialTheme.colorScheme.primary,
                            )
                            Text(
                                book.description,
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                maxLines = 6,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                    }
                }

                // Shelves
                Text(
                    stringResource(R.string.home_collection_label),
                    style = MaterialTheme.typography.labelLarge,
                    color = MaterialTheme.colorScheme.primary,
                )
                LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    item {
                        EntangleExpressiveFilterPill(
                            selected = book.categoryId == null,
                            label = stringResource(R.string.home_uncategorized),
                            onClick = {
                                haptics.tap()
                                viewModel.assignCategory(book, null)
                            },
                            modifier = Modifier.testTag("moveUncategorized"),
                        )
                    }
                    items(state.categories, key = { it.id }) { category ->
                        EntangleExpressiveFilterPill(
                            selected = book.categoryId == category.id,
                            label = category.name,
                            onClick = {
                                haptics.tap()
                                viewModel.assignCategory(book, category.id)
                            },
                        )
                    }
                    item {
                        EntangleExpressiveFilterPill(
                            selected = false,
                            label = stringResource(R.string.home_new_chip),
                            onClick = onCreateShelf,
                        )
                    }
                }

                HorizontalDivider()

                // Collapsible file & backup management
                Row(
                    Modifier
                        .fillMaxWidth()
                        .clickable { manageFileExpanded = !manageFileExpanded }
                        .padding(vertical = 4.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween,
                ) {
                    Text(stringResource(R.string.book_details_manage_file), style = MaterialTheme.typography.titleSmall)
                    Icon(
                        if (manageFileExpanded) Icons.Default.KeyboardArrowUp else Icons.Default.KeyboardArrowDown,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }

                AnimatedVisibility(visible = manageFileExpanded) {
                    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                        book.error?.let { msg ->
                            Text(msg, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error)
                        }
                        if (book.ingestionState == "failed") {
                            OutlinedButton(
                                onClick = {
                                    haptics.tap()
                                    viewModel.retryIngestion(book)
                                },
                                shapes = sheetShapes,
                                modifier = Modifier.fillMaxWidth(),
                            ) { Text(stringResource(R.string.home_retry_indexing)) }
                        } else if (book.ingestionState in setOf("pending", "extracting", "indexing", "paused")) {
                            OutlinedButton(
                                onClick = {
                                    haptics.tap()
                                    viewModel.setIngestionPaused(book, book.ingestionState != "paused")
                                },
                                shapes = sheetShapes,
                                modifier = Modifier.fillMaxWidth(),
                            ) {
                                Text(
                                    stringResource(
                                        if (book.ingestionState == "paused") {
                                            R.string.book_details_resume_prep
                                        } else {
                                            R.string.book_details_pause_prep
                                        },
                                    ),
                                )
                            }
                        } else if (book.ingestionState == "ready" &&
                            book.indexedPassages == 0 &&
                            !isComic
                        ) {
                            OutlinedButton(
                                onClick = {
                                    haptics.tap()
                                    viewModel.enableDocumentIndexing(book)
                                    onDismiss()
                                },
                                shapes = sheetShapes,
                                modifier = Modifier.fillMaxWidth(),
                            ) {
                                Text(stringResource(R.string.home_index_graph))
                            }
                        }
                        if (book.isLegacyCloudSource) {
                            Text(
                                stringResource(
                                    if (book.cachedLocally) {
                                        R.string.book_details_legacy_backup
                                    } else {
                                        R.string.book_details_legacy_saved
                                    },
                                ),
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                        if (!book.isAvailableRemotely && book.cachedLocally && state.cloudSettings.googleDriveConnected) {
                            OutlinedButton(
                                onClick = {
                                    haptics.tap()
                                    viewModel.uploadDocumentToDrive(book)
                                    onDismiss()
                                },
                                shapes = sheetShapes,
                                enabled = !state.cloudBusy,
                                modifier = Modifier.fillMaxWidth().testTag("uploadBookToCloudButton"),
                            ) {
                                Text(stringResource(R.string.home_upload_original))
                            }
                        } else if (book.isAvailableRemotely && book.cachedLocally && book.isIndexed) {
                            OutlinedButton(
                                onClick = {
                                    haptics.tap()
                                    viewModel.offloadLocalDocument(book)
                                    onDismiss()
                                },
                                shapes = sheetShapes,
                                enabled = !state.cloudBusy,
                                modifier = Modifier.fillMaxWidth().testTag("offloadLocalBookButton"),
                            ) {
                                Text(stringResource(R.string.home_offload_local))
                            }
                        } else if (book.isAvailableRemotely && !book.cachedLocally) {
                            OutlinedButton(
                                onClick = {
                                    haptics.tap()
                                    viewModel.hydrateRemoteDocument(book)
                                    onDismiss()
                                },
                                shapes = sheetShapes,
                                enabled = !state.cloudBusy,
                                modifier = Modifier.fillMaxWidth().testTag("downloadRemoteBookButton"),
                            ) {
                                Text(stringResource(R.string.home_download_original))
                            }
                        }
                        if (book.isAvailableRemotely && book.cachedLocally && book.isIndexed) {
                            val pinned = book.id in state.offlinePins
                            OutlinedButton(
                                onClick = { viewModel.setBookPinned(book, !pinned) },
                                shapes = sheetShapes,
                                enabled = !state.cloudBusy,
                                modifier = Modifier.fillMaxWidth(),
                            ) {
                                Text(
                                    stringResource(
                                        if (pinned) R.string.book_details_unpin else R.string.book_details_pin,
                                    ),
                                )
                            }
                        }
                        if (confirmRemove) {
                            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                                OutlinedButton(
                                    onClick = { confirmRemove = false },
                                    shapes = sheetShapes,
                                    modifier = Modifier.weight(1f),
                                ) { Text(stringResource(R.string.home_keep_book)) }
                                Button(
                                    shapes = sheetShapes,
                                    colors = ButtonDefaults.buttonColors(containerColor = MaterialTheme.colorScheme.error),
                                    onClick = {
                                        haptics.confirm()
                                        viewModel.removeDocument(book)
                                        onDismiss()
                                    },
                                    modifier = Modifier.weight(1f),
                                ) { Text(stringResource(R.string.home_confirm_remove)) }
                            }
                        } else {
                            OutlinedButton(
                                onClick = { confirmRemove = true },
                                shapes = sheetShapes,
                                modifier = Modifier.fillMaxWidth(),
                            ) { Text(stringResource(R.string.book_details_remove)) }
                        }
                    }
                }
            }
        }
    }
}
