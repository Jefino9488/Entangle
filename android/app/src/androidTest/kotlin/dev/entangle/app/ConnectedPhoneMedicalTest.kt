package dev.entangle.app

import android.os.SystemClock
import androidx.test.platform.app.InstrumentationRegistry
import dev.entangle.app.data.loadDocumentPreview
import dev.entangle.app.data.loadPdfPassageBounds
import dev.entangle.app.domain.LibraryDocument
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import uniffi.entangle_android.Engine
import java.io.File

/** Read-only checks of the user's already imported PDFs on the connected phone. */
class ConnectedPhoneMedicalTest {
    @Test fun realMedicalParagraphsHaveCrossBookContextAndFastCachedRetrieval() =
        runBlocking {
            val context = InstrumentationRegistry.getInstrumentation().targetContext
            val database = File(context.noBackupFilesDir, "knowledge/library.sqlite")
            assumeTrue("Import both sample PDFs into the app before running this check", database.isFile)
            Engine.open(database.absolutePath).use { engine ->
                val books = engine.documents()
                val pathology = books.firstOrNull { it.title.contains("cerebellum", true) && it.title.contains("patho", true) }
                val physiology = books.firstOrNull { it.title.contains("cerebellum", true) && it.title.contains("physio", true) }
                assumeTrue("Both sample PDFs must be present in the library", pathology != null && physiology != null)
                checkNotNull(pathology)
                checkNotNull(physiology)
                assertEquals("ready", pathology.ingestionState)
                assertEquals("ready", physiology.ingestionState)
                val source =
                    engine.passages(pathology.id, null).first {
                        it.text.length > 60 &&
                            it.text.contains("ATP", true) &&
                            it.text.contains("pump", true)
                    }
                val started = SystemClock.elapsedRealtime()
                val results = engine.passageRelations(source.id, 12u)
                val cold = SystemClock.elapsedRealtime() - started
                val cachedAt = SystemClock.elapsedRealtime()
                val repeated = engine.passageRelations(source.id, 12u)
                val warm = SystemClock.elapsedRealtime() - cachedAt
                println("Full medical library: cold retrieval $cold ms; cached $warm ms; ${results.size} contextual candidates")
                assertTrue(results.any { it.passage.documentId == physiology.id })
                assertTrue(results.all { it.context.isNotEmpty() })
                assertTrue(
                    results.all {
                        it.verificationStatus == "contextual-match-unreviewed" ||
                            (it.verificationStatus == "source-assertions-quotes-checked" && it.evidence.size == 2)
                    },
                )
                assertTrue(repeated.map { it.passage.id } == results.map { it.passage.id })
                assertTrue("Cold retrieval took $cold ms", cold < 2000)
                assertTrue("Cached retrieval took $warm ms", warm < 250)
                listOf(pathology to 356, physiology to 187).forEach { (book, pages) ->
                    val document = LibraryDocument(book.id, book.title, book.localPath, book.mediaType)
                    val preview = loadDocumentPreview(document, 0)
                    assertEquals(pages, preview.pageCount)
                    assertEquals(612f / 792f, preview.bitmap!!.width.toFloat() / preview.bitmap.height, 0.002f)
                    val pagePassages = engine.passages(book.id, 1u).map { it.domain() }
                    val links = engine.passageLinks(book.id, 1u).map { it.passageId }.toSet()
                    val bounds = loadPdfPassageBounds(document, pagePassages.filter { it.id in links })
                    assertTrue(bounds.any { it.bounds.isNotEmpty() })
                }
            }
        }
}
