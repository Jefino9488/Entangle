package dev.entangle.app

import android.net.Uri
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.work.WorkInfo
import androidx.work.WorkManager
import dev.entangle.app.data.IngestionWorker
import dev.entangle.app.data.LocalLibraryRepository
import dev.entangle.app.data.SemanticIndexWorker
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.util.UUID

@RunWith(AndroidJUnit4::class)
class SemanticIndexTest {
    @Test
    fun foregroundWorkerPersistsCancelsResumesAndIndexesNewImports() {
        val registry = InstrumentationRegistry.getInstrumentation()
        val context = registry.targetContext
        val bundle = InstrumentationRegistry.getArguments().getString("semanticBundle")?.let { File(context.cacheDir, it) }
        assumeTrue("Supply an existing local MiniLM bundle in the app cache", bundle?.isFile == true)
        ActivityScenario.launch(MainActivity::class.java).use {
            runBlocking {
                val repository = LocalLibraryRepository(context)
                val workManager = WorkManager.getInstance(context)
                val library = File(context.noBackupFilesDir, "knowledge/library.sqlite")
                val engine = withContext(Dispatchers.IO) { LocalLibraryRepository.sharedEngine(library.absolutePath) }
                assumeTrue("Use a test installation without an active embedding model", repository.semanticProgress().model == null)
                val files = mutableMapOf<String, File>()

                suspend fun addBook(passages: Int): String =
                    withContext(Dispatchers.IO) {
                        val id = UUID.randomUUID().toString()
                        val file = File(context.cacheDir, "$id.txt")
                        files[id] = file
                        file.writeText("The radial nerve crosses the humerus at the spiral groove.\n\n".repeat(passages))
                        engine.registerDocument(id, "Semantic test", file.absolutePath, "text/plain")
                        id
                    }

                try {
                    val book = addBook(900)
                    await {
                        val progress = repository.processDocument(book)
                        check(progress.state != "failed") { progress.error ?: "Fixture ingestion failed" }
                        progress.state == "ready"
                    }
                    repository.importSemanticModel(Uri.fromFile(checkNotNull(bundle)))
                    val model = checkNotNull(repository.semanticProgress().model)
                    assertEquals(384u, model.dimensions)
                    assertTrue(model.filesAvailable)
                    val name = SemanticIndexWorker.workName(model.fingerprint)
                    repository.startSemanticIndex()
                    repository.startSemanticIndex()
                    await {
                        repository.semanticProgress().embeddedPassages in 1u..899u &&
                            workManager.getWorkInfosForUniqueWorkFlow(name).first().any { it.state == WorkInfo.State.RUNNING }
                    }
                    assertEquals(1, workManager.getWorkInfosForUniqueWorkFlow(name).first().count { !it.state.isFinished })
                    repository.pauseSemanticIndex()
                    await { workManager.getWorkInfosForUniqueWorkFlow(name).first().all { it.state.isFinished } }
                    val checkpoint = repository.semanticProgress()
                    assertTrue(checkpoint.embeddedPassages in 1u until checkpoint.totalPassages)
                    repository.startSemanticIndex()
                    await {
                        val progress = repository.semanticProgress()
                        progress.embeddedPassages == progress.totalPassages
                    }
                    val before = repository.semanticProgress().totalPassages
                    val laterBook = addBook(20)
                    withContext(Dispatchers.Main) { IngestionWorker.enqueue(context, laterBook) }
                    await {
                        val progress = repository.semanticProgress()
                        progress.totalPassages > before && progress.embeddedPassages == progress.totalPassages
                    }
                } finally {
                    repository.removeSemanticModel()
                    withContext(Dispatchers.IO) {
                        files.forEach { (id, file) ->
                            engine.removeDocument(id)
                            file.delete()
                        }
                    }
                }
            }
        }
    }

    private suspend fun await(condition: suspend () -> Boolean) = withTimeout(90_000) { while (!condition()) delay(75) }
}
