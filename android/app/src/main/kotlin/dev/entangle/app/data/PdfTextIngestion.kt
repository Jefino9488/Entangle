package dev.entangle.app.data

import android.graphics.pdf.PdfRenderer
import android.os.Build
import android.os.ParcelFileDescriptor
import androidx.annotation.RequiresApi
import dev.entangle.app.telemetry.EntangleTelemetry
import dev.entangle.app.telemetry.SpacedLetterDetector
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import uniffi.entangle_android.Engine
import uniffi.entangle_android.IngestionProgress
import uniffi.entangle_android.PdfExtractionCursor
import java.io.File

/** The renderer reads a seekable file descriptor. Only a few pages cross the FFI boundary at once. */
@RequiresApi(Build.VERSION_CODES.VANILLA_ICE_CREAM)
internal suspend fun stagePdfText(
    engine: Engine,
    id: String,
    cursor: PdfExtractionCursor,
): IngestionProgress {
    val first = cursor.nextPage.toInt()
    return try {
        PdfRendererGate.withBackgroundLock {
            ParcelFileDescriptor.open(File(cursor.localPath), ParcelFileDescriptor.MODE_READ_ONLY).use { descriptor ->
                PdfRenderer(descriptor).use { renderer ->
                    require(renderer.pageCount > first) { "This PDF has no remaining pages." }
                    val pages = mutableListOf<String>()
                    for (index in first until minOf(first + 4, renderer.pageCount)) {
                        currentCoroutineContext().ensureActive()
                        if (index > first && PdfRendererGate.isReaderWaiting()) break
                        pages +=
                            renderer.openPage(index).use { page ->
                                page.textContents.joinToString("\n\n") { it.text }
                            }
                    }
                    currentCoroutineContext().ensureActive()
                    val spacedStats = SpacedLetterDetector.analyzePages(pages)
                    EntangleTelemetry.clientOrNull()?.onSpacedLetterStatistics(
                        documentId = id,
                        pagesInspected = spacedStats.pagesInspected,
                        affectedPages = spacedStats.affectedPages,
                        spacedRunCount = spacedStats.spacedRunCount,
                        repairedTokenCount = spacedStats.repairedTokenCount,
                        spacedCharacterRatio = spacedStats.spacedCharacterRatio,
                    )
                    engine.stagePdfPages(id, cursor.nextPage, renderer.pageCount.toUInt(), pages)
                }
            }
        }
    } catch (cancelled: CancellationException) {
        throw cancelled
    } catch (error: Exception) {
        engine.failPdfExtraction(id, cursor.nextPage, error.localizedMessage ?: "The PDF page could not be read.")
    }
}
