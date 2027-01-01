package dev.entangle.app.data

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Point
import android.graphics.RectF
import android.graphics.Shader
import android.graphics.pdf.PdfRenderer
import android.graphics.pdf.models.selection.SelectionBoundary
import android.os.Build
import android.os.ParcelFileDescriptor
import android.text.Layout
import android.text.StaticLayout
import android.text.TextPaint
import dev.entangle.app.domain.LibraryDocument
import dev.entangle.app.domain.SourcePassage
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import java.io.RandomAccessFile
import java.net.URL
import java.util.zip.ZipFile
import javax.net.ssl.HttpsURLConnection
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
                        coroutineContext.ensureActive()
                        val lines =
                            passage.text
                                .lines()
                                .map { it.trim().trimStart('•', '○', '-', ' ', '\t') }
                                .filter { it.length >= 6 }
                                .distinct()
                        val directRects =
                            lines.flatMap { line ->
                                coroutineContext.ensureActive()
                                searchRectangles(line)
                            }
                        val rectangles =
                            if (directRects.isNotEmpty()) {
                                directRects
                            } else {
                                fallbackSearchPhrases(passage.text).flatMap { phrase ->
                                    coroutineContext.ensureActive()
                                    searchRectangles(phrase)
                                }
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
                try {
                    val descriptor =
                        descriptorOpener?.invoke(document)
                            ?: ParcelFileDescriptor.open(File(document.localPath), ParcelFileDescriptor.MODE_READ_ONLY)
                    descriptor.use { pfd ->
                        PdfRenderer(pfd).use { renderer -> renderer.renderPage(pageIndex, targetWidth) }
                    }
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (error: Exception) {
                    if (isEncryptedPdfFile(File(document.localPath)) || error is SecurityException) {
                        throw IOException("This PDF is password- or copy-protected and cannot be opened.", error)
                    }
                    throw error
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

internal fun firstImgSrc(htmlHead: String): String? =
    Regex("""<img[^>]+src=["']([^"']+)["']""", RegexOption.IGNORE_CASE)
        .find(htmlHead)
        ?.groupValues
        ?.get(1)

internal fun parseHtmlBylineAuthor(htmlHead: String): String? {
    Regex("""<meta[^>]+name=["']author["'][^>]+content=["']([^"']+)["']""", RegexOption.IGNORE_CASE)
        .find(htmlHead)
        ?.groupValues
        ?.get(1)
        ?.trim()
        ?.takeIf(String::isNotBlank)
        ?.let { return it }
    return Regex("""<div[^>]*class=["'][^"']*byline[^"']*["'][^>]*>([^<]+)</div>""", RegexOption.IGNORE_CASE)
        .find(htmlHead)
        ?.groupValues
        ?.get(1)
        ?.substringBefore("·")
        ?.trim()
        ?.takeIf(String::isNotBlank)
}

private fun decodeSampled(
    bytes: ByteArray,
    targetWidth: Int = 420,
): Bitmap? {
    val bounds =
        BitmapFactory.Options().apply { inJustDecodeBounds = true }
    BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
    if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return null
    var sample = 1
    while (bounds.outWidth / (sample * 2) >= targetWidth) sample *= 2
    val opts = BitmapFactory.Options().apply { inSampleSize = sample }
    return BitmapFactory.decodeByteArray(bytes, 0, bytes.size, opts)
}

/**
 * Cover bitmap for non-PDF formats: EPUB zip cover image, the first image embedded
 * in an HTML book (novel downloads embed the provider cover as a data URI), a
 * remote HTTPS cover image, or a drawn title/author cover as a last resort.
 */
suspend fun loadBookCoverBitmap(document: LibraryDocument): Bitmap? =
    withContext(Dispatchers.IO) {
        runCatching {
            val file = File(document.localPath)
            when (document.mediaType) {
                "application/epub+zip", "application/x-epub" -> epubCoverBitmap(file)
                "text/html", "application/xhtml+xml" -> htmlCoverBitmap(file, document) ?: drawnCoverBitmap(document, file)
                "text/plain", "text/markdown" -> drawnCoverBitmap(document, file)
                else -> null
            }
        }.getOrNull()
    }

private fun epubCoverBitmap(file: File): Bitmap? {
    val imageExts = setOf("jpg", "jpeg", "png", "webp", "gif")
    ZipFile(file).use { zip ->
        val entries = zip.entries().toList()
        val coverEntry =
            entries.firstOrNull { e ->
                val name = e.name.lowercase()
                name.substringAfterLast('.') in imageExts && "cover" in name
            } ?: entries.firstOrNull { e ->
                val name = e.name.lowercase()
                name.substringAfterLast('.') in imageExts && ("images/" in name || "image/" in name)
            }
                ?: return null
        val bytes =
            zip.getInputStream(coverEntry).use { input ->
                val out = ByteArrayOutputStream()
                val buffer = ByteArray(64 * 1024)
                var total = 0
                while (true) {
                    val read = input.read(buffer)
                    if (read < 0) break
                    total += read
                    if (total > 8_000_000) break
                    out.write(buffer, 0, read)
                }
                out.toByteArray()
            }
        return decodeSampled(bytes)
    }
}

private fun htmlCoverBitmap(
    file: File,
    document: LibraryDocument,
): Bitmap? {
    val head =
        file.bufferedReader(Charsets.UTF_8).use { reader ->
            val buffer = CharArray(512 * 1024)
            val read = reader.read(buffer)
            if (read <= 0) "" else String(buffer, 0, read)
        }
    val src = firstImgSrc(head) ?: return null
    return when {
        src.startsWith("data:image/") -> {
            val base64 = src.substringAfter(",", "")
            runCatching {
                decodeSampled(
                    java.util.Base64
                        .getMimeDecoder()
                        .decode(base64),
                )
            }.getOrNull()
        }
        src.startsWith("https://") -> {
            runCatching {
                val conn = URL(src).openConnection() as HttpsURLConnection
                conn.connectTimeout = 10_000
                conn.readTimeout = 15_000
                conn.setRequestProperty("User-Agent", "Entangle/1.0 (Android Book Reader)")
                val bytes =
                    conn.inputStream.use { input ->
                        val out = ByteArrayOutputStream()
                        val buffer = ByteArray(64 * 1024)
                        var total = 0
                        while (true) {
                            val read = input.read(buffer)
                            if (read < 0) break
                            total += read
                            if (total > 3_000_000) break
                            out.write(buffer, 0, read)
                        }
                        out.toByteArray()
                    }
                conn.disconnect()
                decodeSampled(bytes)
            }.getOrNull()
        }
        else -> null
    }
}

private fun drawnCoverBitmap(
    document: LibraryDocument,
    file: File,
): Bitmap {
    val width = 420
    val height = 617
    val palettes =
        listOf(
            intArrayOf(Color.rgb(46, 79, 64), Color.rgb(24, 48, 38)),
            intArrayOf(Color.rgb(71, 52, 96), Color.rgb(38, 28, 58)),
            intArrayOf(Color.rgb(94, 58, 40), Color.rgb(56, 34, 24)),
            intArrayOf(Color.rgb(38, 62, 94), Color.rgb(20, 36, 58)),
            intArrayOf(Color.rgb(96, 44, 52), Color.rgb(56, 24, 32)),
        )
    val palette = palettes[(document.title.hashCode() and Int.MAX_VALUE) % palettes.size]
    val bitmap = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
    val canvas = Canvas(bitmap)
    val bg =
        Paint().apply {
            shader =
                LinearGradient(0f, 0f, width.toFloat(), height.toFloat(), palette[0], palette[1], Shader.TileMode.CLAMP)
        }
    canvas.drawRect(0f, 0f, width.toFloat(), height.toFloat(), bg)
    val margin = 36f
    val titlePaint =
        TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.WHITE
            textSize = 40f
            typeface = android.graphics.Typeface.create(android.graphics.Typeface.SERIF, android.graphics.Typeface.BOLD)
        }
    val titleLayout =
        StaticLayout.Builder
            .obtain(document.title, 0, document.title.length, titlePaint, (width - margin * 2).toInt())
            .setAlignment(Layout.Alignment.ALIGN_NORMAL)
            .build()
    canvas.save()
    canvas.translate(margin, 120f)
    titleLayout.draw(canvas)
    canvas.restore()
    val author =
        if (document.mediaType in setOf("text/html", "application/xhtml+xml")) {
            val head =
                runCatching {
                    file.bufferedReader(Charsets.UTF_8).use { reader ->
                        val buffer = CharArray(64 * 1024)
                        val read = reader.read(buffer)
                        if (read <= 0) "" else String(buffer, 0, read)
                    }
                }.getOrDefault("")
            parseHtmlBylineAuthor(head)
        } else {
            null
        }
    val footerPaint =
        TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.argb(220, 255, 255, 255)
            textSize = 24f
            typeface = android.graphics.Typeface.SANS_SERIF
        }
    val footer = author ?: document.mediaType.substringAfterLast('/').uppercase()
    val footerLayout =
        StaticLayout.Builder
            .obtain(footer, 0, footer.length, footerPaint, (width - margin * 2).toInt())
            .setAlignment(Layout.Alignment.ALIGN_NORMAL)
            .build()
    canvas.save()
    canvas.translate(margin, height - margin - footerLayout.height)
    footerLayout.draw(canvas)
    canvas.restore()
    return bitmap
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
        val localPath = key.split('|').getOrNull(2).orEmpty()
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
                        if (error is SecurityException || (localPath.isNotBlank() && isEncryptedPdfFile(File(localPath)))) {
                            throw IOException("This PDF is password- or copy-protected and cannot be opened.", error)
                        }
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

internal fun isEncryptedPdfFile(file: File): Boolean =
    runCatching {
        if (!file.isFile || file.length() < 32L) return@runCatching false
        RandomAccessFile(file, "r").use { raf ->
            val window = minOf(raf.length(), 16_384L).toInt()
            raf.seek(raf.length() - window)
            val tail = ByteArray(window)
            raf.readFully(tail)
            val text = String(tail, Charsets.ISO_8859_1)
            Regex("""/Encrypt\s+\d+\s+\d+\s+R""").containsMatchIn(text) || text.contains("/Encrypt<<")
        }
    }.getOrDefault(false)
