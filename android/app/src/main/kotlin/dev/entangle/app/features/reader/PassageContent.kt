package dev.entangle.app.features.reader

import android.content.ClipData
import android.content.ClipboardManager
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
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
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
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
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInParent
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import dev.entangle.app.R
import dev.entangle.app.data.lookupWordPattern
import dev.entangle.app.domain.ReaderAnnotation
import dev.entangle.app.domain.ReadingSettings
import dev.entangle.app.domain.SourcePassage
import dev.entangle.app.ui.rememberEntangleHaptics
import java.time.Instant
import java.util.UUID

internal fun newAnnotation(
    documentId: String,
    passage: SourcePassage?,
    pageIndex: Int,
    kind: String,
    quote: String = "",
    note: String = "",
    color: String = "#FFF2AB",
) = ReaderAnnotation(
    id = UUID.randomUUID().toString(),
    documentId = documentId,
    passageId = passage?.id,
    pageIndex = pageIndex,
    kind = kind,
    quote = quote,
    note = note,
    color = color,
    createdAt = Instant.now().toString(),
)

private val highlightColors =
    listOf(
        "#FFF2AB" to "Yellow",
        "#C7EDCF" to "Green",
        "#CBE2FA" to "Blue",
        "#F9C6D7" to "Rose",
    )

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun PassageContent(
    passage: SourcePassage,
    pageIndex: Int,
    annotations: List<ReaderAnnotation>,
    selected: Boolean,
    onSelectPassage: (SourcePassage) -> Unit,
    onSaveAnnotation: (ReaderAnnotation) -> Unit,
    connected: Boolean = false,
    onRelations: (SourcePassage) -> Unit = {},
    onWord: (String) -> Unit = {},
    settings: ReadingSettings = ReadingSettings(),
    isTtsActive: Boolean = false,
    onSpeakPassage: ((String) -> Unit)? = null,
    activeWordRange: TextRange? = null,
    onListenFromSelection: ((String, Int) -> Unit)? = null,
    onActiveWordY: ((Float) -> Unit)? = null,
) {
    var layout by remember { mutableStateOf<TextLayoutResult?>(null) }
    val lookup by rememberUpdatedState(onWord)
    val openRelations by rememberUpdatedState(onRelations)
    val haptics = rememberEntangleHaptics(settings.hapticsEnabled)
    val context = LocalContext.current
    val underlineColor = MaterialTheme.colorScheme.primary.copy(alpha = 0.45f)
    var selectionStart by rememberSaveable(passage.id) { mutableIntStateOf(0) }
    var selectionEnd by rememberSaveable(passage.id) { mutableIntStateOf(0) }
    var annotationKind by rememberSaveable(passage.id) { mutableStateOf<String?>(null) }
    var copiedNotice by remember(passage.id, selectionStart, selectionEnd) { mutableStateOf(false) }

    val ttsWordBg = MaterialTheme.colorScheme.primary.copy(alpha = 0.28f)
    val ttsWordFg = MaterialTheme.colorScheme.onPrimaryContainer
    val text =
        buildAnnotatedString {
            append(passage.text)
            annotations.filter { it.kind == "highlight" && it.quote.isNotBlank() }.forEach { annotation ->
                var start = passage.text.indexOf(annotation.quote)
                while (start >= 0) {
                    val color =
                        runCatching { Color(android.graphics.Color.parseColor(annotation.color)) }
                            .getOrDefault(Color(0xFFFFF2AB))
                    addStyle(SpanStyle(background = color), start, start + annotation.quote.length)
                    start = passage.text.indexOf(annotation.quote, start + annotation.quote.length)
                }
            }
            if (isTtsActive && activeWordRange != null) {
                val wordStart = activeWordRange.start.coerceIn(0, passage.text.length)
                val wordEnd = activeWordRange.end.coerceIn(wordStart, passage.text.length)
                if (wordEnd > wordStart) {
                    addStyle(SpanStyle(background = ttsWordBg, color = ttsWordFg), wordStart, wordEnd)
                }
            }
        }
    val selection = TextRange(selectionStart.coerceIn(0, text.length), selectionEnd.coerceIn(0, text.length))
    val quote = if (selection.collapsed) passage.text else passage.text.substring(selection.min, selection.max)
    var topInColumn by remember { mutableFloatStateOf(0f) }

    LaunchedEffect(isTtsActive, activeWordRange, layout) {
        val textLayout = layout ?: return@LaunchedEffect
        if (!isTtsActive || activeWordRange == null || passage.text.isEmpty()) return@LaunchedEffect
        val offset = activeWordRange.start.coerceIn(0, passage.text.lastIndex)
        val box = textLayout.getBoundingBox(offset)
        onActiveWordY?.invoke(topInColumn + box.top)
    }

    Surface(
        shape = RoundedCornerShape(10.dp),
        color = if (isTtsActive) MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.35f) else Color.Transparent,
        modifier = Modifier.fillMaxWidth().onGloballyPositioned { topInColumn = it.positionInParent().y },
    ) {
        Column(
            Modifier.padding(vertical = if (isTtsActive) 6.dp else 0.dp, horizontal = if (isTtsActive) 8.dp else 0.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            BasicTextField(
                value = TextFieldValue(text, selection),
                onValueChange = {
                    if (it.selection.start != selectionStart || it.selection.end != selectionEnd) {
                        selectionStart = it.selection.start
                        selectionEnd = it.selection.end
                        if (!selected) onSelectPassage(passage)
                    }
                },
                readOnly = true,
                textStyle =
                    MaterialTheme.typography.bodyLarge.copy(
                        color = MaterialTheme.colorScheme.onSurface,
                        fontSize = settings.fontSize.sp,
                        lineHeight = (settings.fontSize * settings.lineSpacing).sp,
                        fontFamily = if (settings.serif) FontFamily.Serif else FontFamily.SansSerif,
                    ),
                onTextLayout = { layout = it },
                modifier =
                    Modifier
                        .fillMaxWidth()
                        .testTag("passage-${passage.id}")
                        .drawBehind {
                            if (connected && settings.showConnections) {
                                layout?.let { result ->
                                    repeat(result.lineCount) { line ->
                                        if (result.getLineEnd(line, visibleEnd = true) > result.getLineStart(line)) {
                                            val y = result.getLineBaseline(line) + 4.dp.toPx()
                                            drawLine(
                                                underlineColor,
                                                Offset(result.getLineLeft(line), y),
                                                Offset(result.getLineRight(line), y),
                                                strokeWidth = 0.75.dp.toPx(),
                                                cap = StrokeCap.Round,
                                                pathEffect = PathEffect.dashPathEffect(floatArrayOf(0.9.dp.toPx(), 3.dp.toPx())),
                                            )
                                        }
                                    }
                                }
                            }
                        }.pointerInput(passage.id, connected, settings.showConnections) {
                            var lastUp = 0L
                            var lastPoint = Offset.Zero
                            awaitEachGesture {
                                val down = awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Initial)
                                var moved = false
                                var upTime = down.uptimeMillis
                                val completed =
                                    withTimeoutOrNull(viewConfiguration.longPressTimeoutMillis) {
                                        do {
                                            val event = awaitPointerEvent(PointerEventPass.Initial)
                                            val pointer = event.changes.firstOrNull { it.id == down.id } ?: break
                                            moved = (pointer.position - down.position).getDistance() > viewConfiguration.touchSlop ||
                                                event.changes.count { it.pressed } > 1
                                            upTime = pointer.uptimeMillis
                                        } while (!moved && event.changes.any { it.pressed })
                                        true
                                    }
                                if (completed == null) {
                                    // Long-press: vibrate and select word/phrase for copy, highlight, or word lookup.
                                    layout?.let { result ->
                                        val index =
                                            result
                                                .getOffsetForPosition(
                                                    down.position,
                                                ).coerceIn(0, passage.text.lastIndex.coerceAtLeast(0))
                                        val match = lookupWordPattern.findAll(passage.text).firstOrNull { index in it.range }
                                        if (match != null && result.getBoundingBox(index).inflate(6.dp.toPx()).contains(down.position)) {
                                            haptics.longPress()
                                            selectionStart = match.range.first
                                            selectionEnd = (match.range.last + 1).coerceAtMost(passage.text.length)
                                            onSelectPassage(passage)
                                        }
                                    }
                                    lastUp = 0L
                                } else if (!moved && upTime > down.uptimeMillis) {
                                    if (down.uptimeMillis - lastUp in
                                        viewConfiguration.doubleTapMinTimeMillis..viewConfiguration.doubleTapTimeoutMillis &&
                                        (down.position - lastPoint).getDistance() < viewConfiguration.touchSlop * 2
                                    ) {
                                        haptics.confirm()
                                        openRelations(passage)
                                        lastUp = 0L
                                    } else {
                                        lastUp = upTime
                                        lastPoint = down.position
                                    }
                                } else {
                                    lastUp = 0L
                                }
                            }
                        },
            )
            if (!selection.collapsed) {
                Surface(
                    shape = RoundedCornerShape(14.dp),
                    color = MaterialTheme.colorScheme.surfaceContainer,
                    tonalElevation = 2.dp,
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Column(Modifier.padding(10.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Row(
                            Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            Text(
                                "${selection.length} chars",
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier.weight(1f),
                            )
                            highlightColors.forEach { (hex, label) ->
                                val bg = Color(android.graphics.Color.parseColor(hex))
                                Box(
                                    Modifier
                                        .size(22.dp)
                                        .clip(CircleShape)
                                        .background(bg)
                                        .border(1.dp, MaterialTheme.colorScheme.outlineVariant, CircleShape)
                                        .clickable {
                                            haptics.confirm()
                                            onSaveAnnotation(
                                                newAnnotation(passage.documentId, passage, pageIndex, "highlight", quote, "", hex),
                                            )
                                            selectionStart = 0
                                            selectionEnd = 0
                                        },
                                )
                            }
                        }
                        FlowRow(horizontalArrangement = Arrangement.spacedBy(4.dp), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                            TextButton(
                                onClick = {
                                    haptics.confirm()
                                    val cm = context.getSystemService(ClipboardManager::class.java)
                                    cm?.setPrimaryClip(ClipData.newPlainText("Passage excerpt", quote))
                                    copiedNotice = true
                                },
                                modifier = Modifier.testTag("copy-${passage.id}"),
                            ) { Text(if (copiedNotice) "Copied" else "Copy") }
                            TextButton(
                                onClick = {
                                    haptics.tap()
                                    annotationKind = "highlight"
                                },
                                modifier = Modifier.testTag("highlight-${passage.id}"),
                            ) { Text(stringResource(R.string.reader_highlight_selection)) }
                            TextButton(
                                onClick = {
                                    haptics.tap()
                                    annotationKind = "note"
                                },
                                modifier = Modifier.testTag("note-${passage.id}"),
                            ) { Text(stringResource(R.string.reader_add_note)) }
                            TextButton(
                                onClick = {
                                    haptics.tap()
                                    val firstWord = lookupWordPattern.find(quote)?.value ?: quote.trim()
                                    if (firstWord.isNotBlank()) lookup(firstWord)
                                },
                            ) { Text(stringResource(R.string.reader_define)) }
                            if (onSpeakPassage != null) {
                                TextButton(
                                    onClick = {
                                        haptics.tap()
                                        onSpeakPassage(passage.id)
                                    },
                                ) { Text(stringResource(R.string.reader_speak)) }
                            }
                            if (onListenFromSelection != null && !selection.collapsed) {
                                TextButton(
                                    onClick = {
                                        haptics.tap()
                                        onListenFromSelection(passage.id, selection.min)
                                    },
                                ) { Text(stringResource(R.string.reader_listen_here)) }
                            }
                            TextButton(
                                onClick = {
                                    haptics.tap()
                                    val extended = expandByOneWord(passage.text, selection.min, selection.max)
                                    selectionStart = extended.first
                                    selectionEnd = extended.second
                                },
                            ) { Text(stringResource(R.string.reader_add_word)) }
                            TextButton(
                                onClick = {
                                    haptics.tap()
                                    selectionStart = 0
                                    selectionEnd = passage.text.length
                                },
                            ) { Text(stringResource(R.string.reader_all)) }
                            TextButton(
                                onClick = {
                                    selectionStart = 0
                                    selectionEnd = 0
                                },
                            ) { Text(stringResource(R.string.action_clear)) }
                        }
                    }
                }
            }
        }
    }

    annotationKind?.let { kind ->
        AnnotationSheet(
            kind,
            quote,
            onSave = { note, color ->
                haptics.confirm()
                onSaveAnnotation(newAnnotation(passage.documentId, passage, pageIndex, kind, quote, note, color))
                annotationKind = null
            },
            onDismiss = { annotationKind = null },
        )
    }
}

private fun expandByOneWord(
    text: String,
    start: Int,
    end: Int,
): Pair<Int, Int> {
    var curEnd = end.coerceIn(start, text.length)
    while (curEnd < text.length && text[curEnd].isWhitespace()) curEnd += 1
    while (curEnd < text.length && !text[curEnd].isWhitespace()) curEnd += 1
    return start to curEnd
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun AnnotationSheet(
    kind: String,
    quote: String,
    onSave: (String, String) -> Unit,
    onDismiss: () -> Unit,
) {
    var note by rememberSaveable { mutableStateOf("") }
    var color by rememberSaveable { mutableStateOf("#FFF2AB") }
    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
    ) {
        Column(
            Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 12.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Text(
                if (kind == "highlight") "Save highlight" else "Add source note",
                style = MaterialTheme.typography.titleLarge,
            )
            Text(
                quote.take(240) + if (quote.length > 240) "…" else "",
                style = MaterialTheme.typography.bodyMedium,
                maxLines = 5,
            )
            Text(
                "The exact quote stays linked to this source passage.",
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            OutlinedTextField(
                value = note,
                onValueChange = { note = it },
                label = { Text(if (kind == "note") "Your note" else "Note (optional)") },
                modifier = Modifier.fillMaxWidth().heightIn(max = 160.dp).testTag("annotationNote"),
                minLines = 2,
            )
            if (kind == "highlight") {
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    highlightColors.forEach { (value, label) ->
                        FilterChip(selected = color == value, onClick = { color = value }, label = { Text(label) })
                    }
                }
            }
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
                TextButton(onClick = onDismiss) { Text(stringResource(R.string.action_cancel)) }
                Button(
                    onClick = { onSave(note.trim(), color) },
                    enabled = kind == "highlight" || note.isNotBlank(),
                    modifier = Modifier.testTag("saveAnnotation"),
                ) { Text(stringResource(R.string.action_save)) }
            }
        }
    }
}
