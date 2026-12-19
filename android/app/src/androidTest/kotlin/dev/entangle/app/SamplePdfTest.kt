package dev.entangle.app

import android.content.ContentUris
import android.graphics.PointF
import android.graphics.pdf.PdfRenderer
import android.os.ParcelFileDescriptor
import android.provider.MediaStore
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.test.doubleClick
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.longClick
import androidx.compose.ui.test.onAllNodesWithContentDescription
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performScrollToKey
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.performTextReplacement
import androidx.compose.ui.test.performTouchInput
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.uiautomator.UiDevice
import dev.entangle.app.data.IngestionWorker
import dev.entangle.app.data.loadDocumentPreview
import dev.entangle.app.data.loadPdfPassageBounds
import dev.entangle.app.data.loadPdfWord
import dev.entangle.app.domain.LibraryDocument
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Rule
import org.junit.Test
import uniffi.entangle_android.Engine
import java.io.File
import kotlin.math.min

/** Opt-in validation of user-supplied PDFs, copied to an emulator by the developer. */
class SamplePdfTest {
    @get:Rule val compose = createAndroidComposeRule<MainActivity>()

    @Test
    fun originalMedicalPdfsHaveUncroppedPagesAndDoubleTapConnections() {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        assumeTrue(InstrumentationRegistry.getArguments().getString("medicalSamples") == "true")
        val context = instrumentation.targetContext
        val directory = File(context.noBackupFilesDir, "documents")
        val samples =
            listOf(
                Triple("sample-pathology", "Cerebellum Patho .pdf", 356),
                Triple("sample-physiology", "cerebellum physio.pdf", 187),
            )
        val database = File(context.noBackupFilesDir, "knowledge/library.sqlite").apply { parentFile!!.mkdirs() }
        Engine.open(database.absolutePath).use { engine ->
            // Exact IDs from an interrupted developer test; no automatic library-wide cleanup.
            val cleanupIds =
                InstrumentationRegistry
                    .getArguments()
                    .getString("cleanupDocuments")
                    ?.split(",")
                    .orEmpty()
                    .toSet()
            engine.documents().filter { it.id in cleanupIds }.forEach { document ->
                engine.removeDocument(document.id)
                File(document.localPath).delete()
                val resolver = instrumentation.context.contentResolver
                resolver
                    .query(
                        MediaStore.Downloads.EXTERNAL_CONTENT_URI,
                        arrayOf(MediaStore.Downloads._ID),
                        "${MediaStore.Downloads.DISPLAY_NAME} = ?",
                        arrayOf(document.title),
                        null,
                    )?.use { cursor ->
                        while (cursor.moveToNext()) {
                            resolver.delete(
                                ContentUris.withAppendedId(MediaStore.Downloads.EXTERNAL_CONTENT_URI, cursor.getLong(0)),
                                null,
                                null,
                            )
                        }
                    }
            }
            samples.forEach { (id, title, pages) ->
                val file = File(directory, id)
                check(file.isFile) { "Copy the supplied PDF to ${file.absolutePath} before running this opt-in test." }
                if (engine.documents().none { it.id == id }) engine.registerDocument(id, title, file.absolutePath, "application/pdf")
                var progress = engine.processDocument(id, 32u)
                while (progress.state !in setOf("ready", "failed")) progress = engine.processDocument(id, 32u)
                check(progress.state == "ready") { progress.error ?: progress.state }
                val document = LibraryDocument(id, title, file.absolutePath, "application/pdf")
                val preview = runBlocking { loadDocumentPreview(document, 0) }
                assertEquals(pages, preview.pageCount)
                assertEquals(612f / 792f, preview.bitmap!!.width.toFloat() / preview.bitmap.height, 0.002f)
                val passages = engine.passages(id, 1u).map { it.domain() }
                val links = engine.passageLinks(id, 1u).map { it.passageId }.toSet()
                val bounds = runBlocking { loadPdfPassageBounds(document, passages.filter { it.id in links }) }
                assertTrue("Original PDF must expose aligned connection bounds", bounds.any { it.bounds.isNotEmpty() })
                IngestionWorker.enqueue(context, id)
            }
            val pathology = samples.first()
            val physiology = samples.last()
            val mechanism =
                engine.passages(pathology.first, null).first {
                    it.text.length > 60 && it.text.contains("ATP", ignoreCase = true) && it.text.contains("pump", ignoreCase = true)
                }
            assertTrue(
                "Find physiology passages that connect to the indexed pathology mechanism",
                engine.passageRelations(mechanism.id, 30u).any { it.passage.documentId == physiology.first },
            )
            compose.onNodeWithTag("librarySearch").performTextInput(pathology.second)
            UiDevice.getInstance(instrumentation).pressBack()
            compose.waitUntil(30_000) { compose.onAllNodesWithTag("document-${pathology.first}").fetchSemanticsNodes().isNotEmpty() }
            compose.onNodeWithTag("document-${pathology.first}").performScrollTo().performClick()
            compose.waitUntil(15_000) { compose.onAllNodesWithTag("pdfPage").fetchSemanticsNodes().isNotEmpty() }
            goToPage(1)
            val record = engine.documents().first { it.id == pathology.first }
            val document = LibraryDocument(record.id, record.title, record.localPath, record.mediaType)
            val passages = engine.passages(record.id, 1u).map { it.domain() }
            val links = engine.passageLinks(record.id, 1u).map { it.passageId }.toSet()
            val bounds = runBlocking { loadPdfPassageBounds(document, passages.filter { it.id in links }) }
            val link = bounds.first { it.bounds.isNotEmpty() }
            compose.waitUntil(15_000) {
                compose.onAllNodesWithTag("pdfLink-${link.passageId}", useUnmergedTree = true).fetchSemanticsNodes().isNotEmpty()
            }
            val rectangle = link.bounds.first()
            compose.onNodeWithTag("pdfPage").performTouchInput {
                val fit = min(width / 612f, height / 792f)
                val pageWidth = 612f * fit
                val pageHeight = 792f * fit
                val x = (width - pageWidth) / 2f + rectangle.centerX() * pageWidth
                val y = (height - pageHeight) / 2f + rectangle.centerY() * pageHeight
                doubleClick(Offset(x, y))
            }
            compose.waitUntil(10_000) { compose.onAllNodesWithTag("referenceSheet").fetchSemanticsNodes().isNotEmpty() }
            compose.onNodeWithText("Close").performClick()
            compose.onNodeWithTag("pdfPage").assertExists()

            val page = compose.onNodeWithTag("pdfPage")
            page.performTouchInput {
                down(Offset(width * .86f, height * .53f))
                moveTo(Offset(width * .35f, height * .58f), delayMillis = 70)
            }
            compose.onNodeWithTag("paperFold").assertExists()
            page.performTouchInput {
                moveTo(Offset(width * .83f, height * .54f), delayMillis = 150)
                up()
            }
            compose.onNodeWithTag("paperFold").assertDoesNotExist()
            waitForPage(1)

            page.performTouchInput {
                down(Offset(width * .85f, height * .55f))
                moveTo(Offset(width * .30f, height * .55f), delayMillis = 200)
                up()
            }
            waitForPage(2)
            page.performTouchInput {
                down(Offset(width * .14f, height * .55f))
                moveTo(Offset(width * .70f, height * .58f), delayMillis = 200)
                up()
            }
            waitForPage(1)

            goToPage(53)
            val word = renderedWordCenter(File(record.localPath), 52, "Hematopoietic")
            val selected = runBlocking { loadPdfWord(document.copy(pageIndex = 52), word.x, word.y) }
            assertEquals("Hematopoietic", selected)
            page.performTouchInput { longClick(pagePoint(word), durationMillis = 2000) }
            compose.waitUntil(10_000) {
                compose.onAllNodesWithTag("lookupHeadword").fetchSemanticsNodes().isNotEmpty() &&
                    compose.onAllNodesWithText("pertaining to the formation of blood or blood cells").fetchSemanticsNodes().isNotEmpty()
            }
            compose.onNodeWithTag("wordLookupSheet").assertExists()
            compose.onNodeWithText("Princeton WordNet 3.1").assertExists()
            compose.onNodeWithText("Close").performClick()
            waitForPage(53)

            val mechanismPage = checkNotNull(mechanism.pageNumber).toInt()
            goToPage(mechanismPage)
            val target = engine.scopedPassageRelations(mechanism.id, true, 12u).first { it.passage.documentId == physiology.first }
            val mechanismBounds =
                runBlocking { loadPdfPassageBounds(document.copy(pageIndex = mechanismPage - 1), listOf(mechanism.domain())) }
                    .single()
                    .bounds
                    .first()
            compose.waitUntil(10_000) {
                compose.onAllNodesWithTag("pdfLink-${mechanism.id}", useUnmergedTree = true).fetchSemanticsNodes().isNotEmpty()
            }
            page.performTouchInput { doubleClick(pagePoint(PointF(mechanismBounds.centerX(), mechanismBounds.centerY()))) }
            compose.waitUntil(10_000) { compose.onAllNodesWithTag("referenceResultsReady").fetchSemanticsNodes().isNotEmpty() }
            val changedScope = compose.onAllNodesWithText("Hide this book").fetchSemanticsNodes().isNotEmpty()
            if (changedScope) compose.onNodeWithTag("otherBooksOnly").performClick()
            compose.waitUntil(10_000) { compose.onAllNodesWithTag("referenceResultsReady").fetchSemanticsNodes().isNotEmpty() }
            compose.onNodeWithText("Other books only").assertExists()
            compose.onNodeWithTag("referenceList").performScrollToKey(target.passage.id)
            assertTrue(compose.onAllNodesWithText(physiology.second).fetchSemanticsNodes().isNotEmpty())
            assertTrue(compose.onAllNodesWithText("This book · Local match").fetchSemanticsNodes().isEmpty())
            compose.onNodeWithText("Close").performClick()
            waitForPage(mechanismPage)
            for ((sourcePage, wording, expectedPage) in listOf(
                Triple(286, "Loss of dopaminergic neuron", 125u),
                Triple(286, "Risk factors include Age", 125u),
                Triple(211, "Bird beak appearance", 174u),
            )) {
                goToPage(sourcePage)
                val source = engine.passages(record.id, sourcePage.toUInt()).first { it.text.contains(wording) }
                val match =
                    engine.scopedPassageRelations(source.id, true, 12u).first {
                        it.passage.documentId == physiology.first && it.passage.pageNumber == expectedPage
                    }
                val anchor =
                    runBlocking { loadPdfPassageBounds(document.copy(pageIndex = sourcePage - 1), listOf(source.domain())) }
                        .single()
                        .bounds
                        .first()
                compose.waitUntil(10_000) {
                    compose.onAllNodesWithTag("pdfLink-${source.id}", useUnmergedTree = true).fetchSemanticsNodes().isNotEmpty()
                }
                page.performTouchInput { doubleClick(pagePoint(PointF(anchor.centerX(), anchor.centerY()))) }
                compose.waitUntil(10_000) { compose.onAllNodesWithTag("referenceResultsReady").fetchSemanticsNodes().isNotEmpty() }
                compose.onNodeWithTag("referenceList").performScrollToKey(match.passage.id)
                compose.onNodeWithTag("related-${match.passage.id}").assertExists()
                if (changedScope && sourcePage == 211) compose.onNodeWithTag("otherBooksOnly").performClick()
                compose.onNodeWithText("Close").performClick()
                waitForPage(sourcePage)
            }
        }
    }

    private fun goToPage(number: Int) {
        runCatching { compose.onNodeWithTag("showReaderControls").performClick() }
        compose.onNodeWithTag("readerPagePicker").performClick()
        compose.onNodeWithTag("goToPage").performTextReplacement(number.toString())
        compose.onNodeWithText("Go").performClick()
        waitForPage(number)
    }

    private fun waitForPage(number: Int) {
        compose.waitUntil(12_000) {
            compose.onAllNodesWithContentDescription("Document page $number").fetchSemanticsNodes().isNotEmpty()
        }
    }

    private fun renderedWordCenter(
        file: File,
        number: Int,
        term: String,
    ): PointF =
        ParcelFileDescriptor.open(file, ParcelFileDescriptor.MODE_READ_ONLY).use { descriptor ->
            PdfRenderer(descriptor).use { renderer ->
                renderer.openPage(number).use { page ->
                    val word =
                        page
                            .searchText(term)
                            .first()
                            .bounds
                            .first()
                    PointF(word.centerX() / page.width, word.centerY() / page.height)
                }
            }
        }
}

private fun androidx.compose.ui.test.TouchInjectionScope.pagePoint(point: PointF): Offset {
    val fit = min(width / 612f, height / 792f)
    val pageWidth = 612f * fit
    val pageHeight = 792f * fit
    return Offset((width - pageWidth) / 2f + point.x * pageWidth, (height - pageHeight) / 2f + point.y * pageHeight)
}
