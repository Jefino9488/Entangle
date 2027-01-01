package dev.entangle.app

import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.pdf.PdfDocument
import android.os.Bundle
import android.os.ParcelFileDescriptor
import android.os.SystemClock
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.doubleClick
import androidx.compose.ui.test.junit4.StateRestorationTester
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTouchInput
import androidx.test.platform.app.InstrumentationRegistry
import dev.entangle.app.data.DocumentPreview
import dev.entangle.app.data.ReaderPdfSessions
import dev.entangle.app.domain.BottomReaderState
import dev.entangle.app.domain.LibraryDocument
import dev.entangle.app.domain.ReadingSettings
import dev.entangle.app.features.reader.BottomBookReaderDock
import org.junit.Assert.assertEquals
import org.junit.Assume.assumeTrue
import org.junit.Rule
import org.junit.Test
import java.io.File
import java.io.IOException

class PdfReaderPagingTest {
    @get:Rule val compose = createComposeRule()

    @Test
    fun referenceSheetRetriesAtCitationPageThenReadsLaterOriginalPages() {
        val book =
            LibraryDocument("reference-paging", "Reference", "", "application/pdf", sourceProvider = "google_drive", sourceLocator = "file")
        val state = mutableStateOf(BottomReaderState(document = book, pdfPageIndex = 2))
        var attempts = 0
        val restoration = StateRestorationTester(compose)
        restoration.setContent {
            BottomBookReaderDock(
                state = state.value,
                settings = ReadingSettings(originalPdf = false),
                onDetentChange = { state.value = state.value.copy(detent = it) },
                onCurrentIndexChange = {},
                onPdfPageChanged = { state.value = state.value.copy(pdfPageIndex = it) },
                onBack = {},
                onConnections = {},
                onClose = {},
                modifier = Modifier.fillMaxSize(),
                loadPdfPage = { _, index, _ ->
                    if (attempts++ == 0) throw IOException("Temporary Drive error")
                    DocumentPreview(
                        bitmap = Bitmap.createBitmap(72, 180, Bitmap.Config.ARGB_8888),
                        pageCount = 8,
                        pageIndex = index,
                    )
                },
            )
        }
        compose.onNodeWithText("Temporary Drive error").assertExists()
        compose.onNodeWithText("Retry").performClick()
        compose.onNodeWithContentDescription("Original PDF page 3").assertExists()
        compose.onNodeWithText("PDF page 3 of 8").assertExists()
        compose.onNodeWithTag("sheetNextPassage").assertIsEnabled().performClick()
        compose.onNodeWithContentDescription("Original PDF page 4").assertExists()
        compose.onNodeWithText("PDF page 4 of 8").assertExists()
        compose.onNodeWithTag("dockPdfPages").performTouchInput { doubleClick() }
        compose.onNodeWithTag("resetDockZoom").assertExists()
        compose.onNodeWithTag("toggleBottomReader").performClick()
        compose.onNodeWithTag("dockPdfPages").assertDoesNotExist()
        compose.onNodeWithText("PDF page 4 of 8").assertExists()
        compose.onNodeWithTag("toggleBottomReader").performClick()
        compose.onNodeWithText("PDF page 4 of 8").assertExists()
        compose.onNodeWithTag("resetDockZoom").assertExists()
        restoration.emulateSavedInstanceStateRestore()
        compose.onNodeWithText("PDF page 4 of 8").assertExists()
        compose.onNodeWithTag("resetDockZoom").assertExists()
    }

    @Test
    fun nativeRendererKeepsBothBooksOpenAcrossPageTurns() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val source = File.createTempFile("multipage-", ".pdf", context.cacheDir)
        val sessions = ReaderPdfSessions()
        try {
            val pdf = PdfDocument()
            try {
                for ((index, color) in listOf(Color.RED, Color.GREEN, Color.BLUE).withIndex()) {
                    val page = pdf.startPage(PdfDocument.PageInfo.Builder(100, 140, index + 1).create())
                    page.canvas.drawColor(color)
                    pdf.finishPage(page)
                }
                source.outputStream().use(pdf::writeTo)
            } finally {
                pdf.close()
            }
            var opens = 0

            fun render(
                book: String,
                index: Int,
            ) = sessions.render(book, index, 100, 0) {
                opens++
                ParcelFileDescriptor.open(source, ParcelFileDescriptor.MODE_READ_ONLY)
            }
            assertEquals(Color.RED, render("current", 0).bitmap?.getPixel(50, 50))
            assertEquals(Color.BLUE, render("reference", 2).bitmap?.getPixel(50, 50))
            val laterPage = render("current", 1)
            assertEquals(3, laterPage.pageCount)
            assertEquals(Color.GREEN, laterPage.bitmap?.getPixel(50, 50))
            assertEquals(2, opens)
        } finally {
            sessions.close()
            source.delete()
        }
    }

    /** Opt in with two real PDFs already readable by the app on the test device. */
    @Test
    fun profileTwoLocalOriginals() {
        val arguments = InstrumentationRegistry.getArguments()
        val books = listOfNotNull(arguments.getString("readerPdfA"), arguments.getString("readerPdfB")).map(::File)
        assumeTrue(books.size == 2 && books.all { it.isFile })
        val sessions = ReaderPdfSessions()
        try {
            fun sample(
                book: File,
                page: Int,
            ): Pair<Int, Double> {
                val start = SystemClock.elapsedRealtimeNanos()
                val preview =
                    sessions.render(book.name, page, 1100, 0) {
                        ParcelFileDescriptor.open(book, ParcelFileDescriptor.MODE_READ_ONLY)
                    }
                checkNotNull(preview.bitmap).recycle()
                return preview.pageCount to (SystemClock.elapsedRealtimeNanos() - start) / 1_000_000.0
            }
            val firstPage =
                List(10) { index ->
                    sessions.close()
                    sample(books[index % 2], 0).second
                }
            val counts = books.map { sample(it, 0).first }
            val pageTurn =
                List(40) { step ->
                    val book = step % 2
                    sample(books[book], (step / 2 + 1) % counts[book]).second
                }
            val seed = kotlin.random.Random(247)
            val randomPage =
                List(40) { step ->
                    val book = step % 2
                    sample(books[book], seed.nextInt(counts[book])).second
                }

            fun percentiles(samples: List<Double>): String {
                val sorted = samples.sorted()
                val median = sorted[(samples.size - 1) / 2]
                val p95 = sorted[kotlin.math.ceil(samples.size * 0.95).toInt() - 1]
                return "%.1f/%.1f ms".format(java.util.Locale.ROOT, median, p95)
            }
            val peak = File("/proc/self/status").useLines { lines -> lines.firstOrNull { it.startsWith("VmHWM:") } }
            InstrumentationRegistry.getInstrumentation().sendStatus(
                2,
                Bundle().apply {
                    putString(
                        "readerBenchmark",
                        "pages=$counts first p50/p95=${percentiles(firstPage)}, next=${percentiles(pageTurn)}, " +
                            "random=${percentiles(randomPage)}, $peak",
                    )
                },
            )
        } finally {
            sessions.close()
        }
    }
}
