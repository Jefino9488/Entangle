package dev.entangle.app.features.references

import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowLeft
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material.icons.filled.Close
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import dev.entangle.app.R
import dev.entangle.app.data.DocumentPreview
import dev.entangle.app.data.loadDocumentPreview
import dev.entangle.app.domain.LibraryDocument
import dev.entangle.app.domain.ReadingSettings
import dev.entangle.app.domain.SourcePassage
import kotlinx.coroutines.CancellationException

@Composable
internal fun ReferenceReadingPane(
    passage: SourcePassage,
    document: LibraryDocument?,
    settings: ReadingSettings,
    loadWindow: suspend (String) -> List<SourcePassage>,
    onRead: (SourcePassage) -> Unit,
    onConnections: (SourcePassage) -> Unit,
    onBack: () -> Unit,
    onClose: () -> Unit,
    onFullscreen: (SourcePassage) -> Unit,
    modifier: Modifier = Modifier,
    loadPdfPage: suspend (LibraryDocument, Int, Int) -> DocumentPreview = { doc, pageIndex, width ->
        loadDocumentPreview(doc, pageIndex, targetWidth = width)
    },
) {
    var window by remember(passage.id) { mutableStateOf<List<SourcePassage>>(emptyList()) }
    var notice by remember(passage.id) { mutableStateOf<String?>(null) }
    val missingNotice = stringResource(R.string.reference_passage_missing)
    val loadFailedNotice = stringResource(R.string.reference_context_failed)
    LaunchedEffect(passage.id) {
        try {
            window = loadWindow(passage.id)
            if (window.none { it.id == passage.id }) notice = missingNotice
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            notice = loadFailedNotice
        }
    }
    val index = window.indexOfFirst { it.id == passage.id }
    val current = window.getOrNull(index) ?: passage
    val previous = window.getOrNull(index - 1)
    val next = if (index >= 0) window.getOrNull(index + 1) else null
    val page = current.pageNumber
    val pdf = document?.mediaType == "application/pdf" && page != null
    var originalPage by rememberSaveable(passage.documentId) { mutableStateOf(false) }
    Column(modifier.testTag("referenceReader")) {
        Row(Modifier.fillMaxWidth().padding(horizontal = 4.dp), verticalAlignment = Alignment.CenterVertically) {
            IconButton(onClick = onBack, modifier = Modifier.testTag("referenceBack")) {
                Icon(Icons.AutoMirrored.Filled.ArrowBack, "Back to previous view")
            }
            Column(Modifier.weight(1f)) {
                Text(current.documentTitle, style = MaterialTheme.typography.titleMedium, maxLines = 2, overflow = TextOverflow.Ellipsis)
                val location = listOfNotNull(page?.let { "Page $it" }, "Passage ${current.ordinal + 1}").joinToString(" · ")
                Text(location, style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.primary)
            }
            IconButton(
                onClick = { onFullscreen(current) },
                enabled = document != null,
                modifier = Modifier.testTag("referenceFullscreen"),
            ) {
                Icon(painterResource(R.drawable.ic_fullscreen), "Open book full screen")
            }
            IconButton(onClick = onClose) { Icon(Icons.Default.Close, "Close") }
        }
        HorizontalDivider()
        val scroll = key(current.id, originalPage) { rememberScrollState() }
        Column(
            Modifier
                .weight(1f, fill = false)
                .fillMaxWidth()
                .verticalScroll(scroll)
                .padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            if (originalPage && pdf) {
                ReferencePdfPage(
                    document = document,
                    page = page,
                    fallbackText = current.text,
                    settings = settings,
                    loadPdfPage = loadPdfPage,
                )
            } else {
                SelectionContainer {
                    Text(
                        current.text,
                        Modifier.testTag("sheetPassage-${current.id}"),
                        fontFamily = if (settings.serif) FontFamily.Serif else FontFamily.SansSerif,
                        fontSize = settings.fontSize.sp,
                        lineHeight = (settings.fontSize * settings.lineSpacing).sp,
                    )
                }
            }
            notice?.let { Text(it, style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant) }
        }
        HorizontalDivider()
        Row(
            Modifier.fillMaxWidth().padding(horizontal = 4.dp),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            IconButton(
                onClick = { previous?.let(onRead) },
                enabled = previous != null,
                modifier = Modifier.testTag("sheetPreviousPassage"),
            ) {
                Icon(Icons.AutoMirrored.Filled.KeyboardArrowLeft, "Previous passage")
            }
            if (pdf) TextButton(onClick = { originalPage = !originalPage }) { Text(if (originalPage) "Passage" else "Original page") }
            TextButton(onClick = { onConnections(current) }, enabled = index >= 0, modifier = Modifier.testTag("sheetConnections")) {
                Text(stringResource(R.string.bottom_connections))
            }
            IconButton(onClick = { next?.let(onRead) }, enabled = next != null, modifier = Modifier.testTag("sheetNextPassage")) {
                Icon(Icons.AutoMirrored.Filled.KeyboardArrowRight, "Next passage")
            }
        }
    }
}

@Composable
private fun ReferencePdfPage(
    document: LibraryDocument,
    page: Int,
    fallbackText: String,
    settings: ReadingSettings,
    loadPdfPage: suspend (LibraryDocument, Int, Int) -> DocumentPreview,
) {
    var preview by remember(document.id, document.cachedLocally, page) { mutableStateOf<DocumentPreview?>(null) }
    LaunchedEffect(document.id, document.cachedLocally, page) {
        preview =
            try {
                loadPdfPage(document, page - 1, 1000)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                DocumentPreview(message = error.message ?: "Could not display the original page.")
            }
    }
    val result = preview
    when {
        result == null -> {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    CircularProgressIndicator(Modifier.size(18.dp))
                    Text(
                        if (document.cachedLocally) {
                            "Rendering page $page…"
                        } else {
                            "Streaming page $page from ${document.sourceProvider.replace('_', ' ')}…"
                        },
                        style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.primary,
                    )
                }
                if (fallbackText.isNotBlank()) {
                    SelectionContainer {
                        Text(
                            fallbackText,
                            fontFamily = if (settings.serif) FontFamily.Serif else FontFamily.SansSerif,
                            fontSize = settings.fontSize.sp,
                            lineHeight = (settings.fontSize * settings.lineSpacing).sp,
                        )
                    }
                }
            }
        }
        result.bitmap != null -> Image(result.bitmap.asImageBitmap(), "Original PDF page $page", Modifier.fillMaxWidth())
        else -> {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(result.message.orEmpty(), color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall)
                if (fallbackText.isNotBlank()) {
                    SelectionContainer {
                        Text(
                            fallbackText,
                            fontFamily = if (settings.serif) FontFamily.Serif else FontFamily.SansSerif,
                            fontSize = settings.fontSize.sp,
                            lineHeight = (settings.fontSize * settings.lineSpacing).sp,
                        )
                    }
                }
            }
        }
    }
}
