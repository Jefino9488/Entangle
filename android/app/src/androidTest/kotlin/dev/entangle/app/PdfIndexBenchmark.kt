package dev.entangle.app

import android.content.ContextWrapper
import android.os.Bundle
import android.os.SystemClock
import androidx.test.platform.app.InstrumentationRegistry
import dev.entangle.app.data.LocalLibraryRepository
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeNotNull
import org.junit.Test
import uniffi.entangle_android.Engine
import java.io.File
import java.util.UUID

/** Opt-in benchmark. Supply a readable staged file via -e pdfSource and its original title via -e bookTitle. */
class PdfIndexBenchmark {
    @Test
    fun indexLocalPdf() {
        val args = InstrumentationRegistry.getArguments()
        val path = args.getString("pdfSource")
        assumeNotNull(path)
        val source = File(checkNotNull(path))
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val app = instrumentation.targetContext
        val scratch = File(app.cacheDir, "pdf-index-${UUID.randomUUID()}")
        val context =
            object : ContextWrapper(app) {
                override fun getNoBackupFilesDir(): File = scratch
            }
        val library = File(scratch, "knowledge").apply { mkdirs() }
        val title = args.getString("bookTitle") ?: source.name
        try {
            Engine.open(File(library, "library.sqlite").absolutePath).use { engine ->
                engine.registerDocument("bench", title, source.absolutePath, "application/pdf")
                val repo = LocalLibraryRepository(context)
                val start = SystemClock.elapsedRealtime()
                runBlocking {
                    var progress = repo.processDocument("bench")
                    while (progress.state == "extracting" || progress.state == "indexing" || progress.state == "pending") {
                        progress = repo.processDocument("bench")
                    }
                    val elapsed = SystemClock.elapsedRealtime() - start
                    val doc = engine.documents().single()
                    val category = engine.categories().find { it.id == doc.categoryId }?.name
                    instrumentation.sendStatus(
                        2,
                        Bundle().apply {
                            putString(
                                "benchmark",
                                "bytes=${source.length()} ms=$elapsed state=${progress.state} passages=${progress.processed} shelf=$category message=${progress.error}",
                            )
                        },
                    )
                    assertTrue(progress.state == "ready" || (progress.state == "failed" && progress.processed == 0))
                }
            }
        } finally {
            scratch.deleteRecursively()
        }
    }
}
