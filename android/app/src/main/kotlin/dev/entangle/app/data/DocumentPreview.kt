package dev.entangle.app.data

import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.Point
import android.graphics.RectF
import android.graphics.pdf.PdfRenderer
import android.graphics.pdf.models.selection.SelectionBoundary
import android.os.Build
import android.os.ParcelFileDescriptor
import dev.entangle.app.domain.LibraryDocument
import dev.entangle.app.domain.SourcePassage
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sqrt

data class DocumentPreview(
    val bitmap: Bitmap? = null,
    val text: String? = null,
    val pageCount: Int = 1,
    val message: String? = null,
    val pageIndex: Int = 0,
)

data class PdfPassageBounds(
    val passageId: String,
    val bounds: List<RectF>,
)

/** PDF coordinates are normalized against the original page before the tap reaches this function. */
suspend fun loadPdfWord(
    document: LibraryDocument,
    x: Float,
    y: Float,
    descriptorOpener: (suspend (LibraryDocument) -> ParcelFileDescriptor)? = null,
): String? =
    withContext(Dispatchers.IO) {
        if (Build.VERSION.SDK_INT < 35 || x !in 0f..1f || y !in 0f..1f) return@withContext null
        val descriptor =
            descriptorOpener?.invoke(document)
                ?: ParcelFileDescriptor.open(File(document.localPath), ParcelFileDescriptor.MODE_READ_ONLY)
        descriptor.use { pfd ->
            PdfRenderer(pfd).use { renderer ->
                renderer.openPage(document.pageIndex).use { page ->
                    val point = Point((x * page.width).roundToInt(), (y * page.height).roundToInt())
                    val boundary = SelectionBoundary(point)
                    val selected = page.selectContent(boundary, boundary) ?: return@withContext null
                    val hit =
                        selected.selectedTextContents.firstOrNull { content ->
                            content.bounds.any { rect ->
                                RectF(rect).apply { inset(-2f, -2f) }.contains(point.x.toFloat(), point.y.toFloat())
                            }
                        } ?: return@withContext null
                    lookupWordPattern.find(hit.text)?.value
                }
            }
        }
    }

internal val lookupWordPattern = Regex("[\\p{L}\\p{M}]+(?:['’–-][\\p{L}\\p{M}]+)*")

/** Real page coordinates; never approximate text positions from a flattened string. */
suspend fun loadPdfPassageBounds(
    document: LibraryDocument,
    passages: List<SourcePassage>,
    descriptorOpener: (suspend (LibraryDocument) -> ParcelFileDescriptor)? = null,
): List<PdfPassageBounds> =
    withContext(Dispatchers.IO) {
        if (Build.VERSION.SDK_INT < 35 || passages.isEmpty()) return@withContext emptyList()
        val descriptor =
            descriptorOpener?.invoke(document)
                ?: ParcelFileDescriptor.open(File(document.localPath), ParcelFileDescriptor.MODE_READ_ONLY)
        descriptor.use { pfd ->
            PdfRenderer(pfd).use { renderer ->
                renderer.openPage(document.pageIndex.coerceIn(0, renderer.pageCount - 1)).use { page ->
                    fun searchRectangles(query: String): List<RectF> =
                        page.searchText(query).flatMap { it.bounds }.map { rect ->
                            RectF(
                                rect.left / page.width,
                                rect.top / page.height,
                                rect.right / page.width,
                                rect.bottom / page.height,
                            )
                        }
                    passages.map { passage ->
                        val lines =
                            passage.text
                                .lines()
                                .map { it.trim().trimStart('•', '○', '-', ' ', '\t') }
                                .filter { it.length >= 6 }
                                .distinct()
                        val directRects = lines.flatMap(::searchRectangles)
                        val rectangles =
                            if (directRects.isNotEmpty()) {
                                directRects
                            } else {
                                fallbackSearchPhrases(passage.text).flatMap(::searchRectangles)
                            }
                        PdfPassageBounds(passage.id, rectangles)
                    }
                }
            }
        }
    }

private fun fallbackSearchPhrases(text: String): List<String> {
    val words =
        text
            .replace("-\n", "")
            .replace("\n", " ")
            .trim()
            .split(Regex("\\s+"))
            .filter { it.isNotBlank() }
    if (words.size < 3) return listOfNotNull(words.joinToString(" ").takeIf { it.length >= 6 })
    val anchors = linkedSetOf<String>()
    val step = maxOf(1, words.size / 4)
    var index = 0
    while (index < words.size && anchors.size < 5) {
        val slice = words.subList(index, minOf(index + 4, words.size)).joinToString(" ")
        if (slice.length >= 8) anchors.add(slice)
        index += step
    }
    return anchors.toList()
}

/** One bounded PDF bitmap or a temporary text preview while native extraction runs. */
suspend fun loadDocumentPreview(
    document: LibraryDocument,
    pageIndex: Int,
    targetWidth: Int = 1800,
    descriptorOpener: (suspend (LibraryDocument) -> ParcelFileDescriptor)? = null,
): DocumentPreview =
    withContext(Dispatchers.IO) {
        when (document.mediaType) {
            "application/pdf" -> {
                val descriptor =
                    descriptorOpener?.invoke(document)
                        ?: ParcelFileDescriptor.open(File(document.localPath), ParcelFileDescriptor.MODE_READ_ONLY)
                descriptor.use { pfd ->
                    PdfRenderer(pfd).use { renderer -> renderer.renderPage(pageIndex, targetWidth) }
                }
            }
            "text/plain", "text/markdown" -> {
                File(document.localPath).bufferedReader().use { reader ->
                    val buffer = CharArray(64 * 1024)
                    var size = 0
                    while (size < buffer.size) {
                        val read = reader.read(buffer, size, buffer.size - size)
                        if (read < 0) break
                        size += read
                    }
                    val truncated = size == buffer.size && reader.read() >= 0
                    DocumentPreview(
                        text = String(buffer, 0, size),
                        message = if (truncated) "Preview limited to the first 64 KiB of characters." else null,
                    )
                }
            }
            else -> error("Use the extracted passage reader for this document format.")
        }
    }

private fun PdfRenderer.renderPage(
    pageIndex: Int,
    targetWidth: Int,
): DocumentPreview {
    require(pageCount > 0) { "This PDF has no pages." }
    return openPage(pageIndex.coerceIn(0, pageCount - 1)).use { page ->
        val scale = min(targetWidth.toDouble() / page.width, sqrt(4_500_000.0 / (page.width.toDouble() * page.height)))
        val width = (page.width * scale).toInt().coerceAtLeast(1)
        val height = (page.height * scale).toInt().coerceAtLeast(1)
        val bitmap = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
        bitmap.eraseColor(Color.WHITE)
        page.render(bitmap, null, null, PdfRenderer.Page.RENDER_MODE_FOR_DISPLAY)
        DocumentPreview(bitmap = bitmap, pageCount = pageCount, pageIndex = page.index)
    }
}

/** Keep the current and reference books open. Each native page is closed immediately after rendering. */
internal class ReaderPdfSessions {
    private class Session {
        lateinit var renderer: PdfRenderer

        @Volatile var deadline = Long.MAX_VALUE
    }

    private val sessions = LinkedHashMap<String, Session>(4, 0.75f, true)

    @Synchronized
    fun render(
        key: String,
        page: Int,
        width: Int,
        budgetMillis: Long,
        open: (() -> Long) -> ParcelFileDescriptor,
    ): DocumentPreview {
        val deadline = if (budgetMillis > 0) android.os.SystemClock.elapsedRealtime() + budgetMillis else Long.MAX_VALUE
        val session =
            sessions[key] ?: Session().also { new ->
                if (sessions.size == 2) {
                    val oldest = sessions.entries.iterator()
                    oldest
                        .next()
                        .value.renderer
                        .close()
                    oldest.remove()
                }
                new.deadline = deadline
                val descriptor = open { new.deadline }
                new.renderer =
                    try {
                        PdfRenderer(descriptor)
                    } catch (error: Exception) {
                        descriptor.close()
                        throw error
                    }
                sessions[key] = new
            }
        session.deadline = deadline
        return try {
            session.renderer.renderPage(page, width)
        } catch (error: Exception) {
            sessions.remove(key)?.renderer?.close()
            throw error
        }
    }

    @Synchronized
    fun close() {
        for (session in sessions.values) session.renderer.close()
        sessions.clear()
    }
}
