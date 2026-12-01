package dev.entangle.app

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith
import uniffi.entangle_android.AnnotationRecord
import uniffi.entangle_android.Engine
import java.io.File

@RunWith(AndroidJUnit4::class)
class NativeIntegrationTest {
    @Test
    fun packagedOnnxRuntimeResumesAnIsolatedLibrary() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val archive = InstrumentationRegistry.getArguments().getString("semanticBundle")?.let { File(context.cacheDir, it) }
        assumeTrue("Supply an existing local MiniLM bundle in the app cache", archive?.isFile == true)
        NativeSourceFixture().use { fixture ->
            val engine = fixture.engine
            val book = File(fixture.directory, "extra.txt")
            book.writeText("Radial nerve arises from posterior cord and supplies triceps brachii.\n\n".repeat(72))
            engine.registerDocument("extra", "Further anatomy", book.absolutePath, "text/plain")
            var progress = engine.processDocument("extra", 32u)
            repeat(16) { if (progress.state != "ready") progress = engine.processDocument("extra", 32u) }
            assertEquals("ready", progress.state)

            val fingerprint = engine.importSemanticModel(checkNotNull(archive).absolutePath)
            assertTrue(engine.setSemanticAutoIndex(fingerprint, true))
            checkNotNull(engine.openSemanticIndex(fingerprint, 3u)).use { job ->
                assertTrue(job.advance())
                assertTrue(engine.setSemanticAutoIndex(fingerprint, false))
                assertFalse(job.advance())
            }

            Engine.open(File(fixture.directory, "library.sqlite").absolutePath).use { reopened ->
                val checkpoint = reopened.semanticProgress()
                assertTrue(checkpoint.embeddedPassages in 1u until checkpoint.totalPassages)
                assertTrue(reopened.setSemanticAutoIndex(fingerprint, true))
                checkNotNull(reopened.openSemanticIndex(fingerprint, 3u)).use { job ->
                    while (job.advance()) Unit
                }
                val complete = reopened.semanticProgress()
                assertEquals(384u, complete.model?.dimensions)
                assertEquals(complete.totalPassages, complete.embeddedPassages)
                val source = reopened.passages(fixture.primaryId, null).first()
                assertTrue(
                    reopened.groupedPassageRelations(source.id, true, 5u).similarMeaning.any {
                        it.passage.documentId == "extra"
                    },
                )
            }
        }
    }

    @Test
    fun kotlinProcessesSourcesAndReadsPersistentEvidence() {
        NativeSourceFixture().use { fixture ->
            val engine = fixture.engine
            assertTrue(engine.status().fts5Enabled)
            assertEquals(12u, engine.status().schemaVersion)
            assertEquals(2u, engine.status().documentCount)
            val primary = engine.passages(fixture.primaryId, null)
            assertTrue(primary.isNotEmpty())
            assertTrue(primary.all { it.pageNumber == 1u && it.documentId == fixture.primaryId })
            assertFalse(engine.search("radial nerve", null, 20u).isEmpty())
            val concept = fixture.radialConcept()
            val references = engine.referencesFor(concept.id, fixture.primaryId, 20u)
            assertTrue(references.isNotEmpty())
            assertTrue(references.all { it.passage.documentId == fixture.secondaryId })
            val graph = engine.graph(concept.id)
            assertTrue(graph.all { it.evidence.text.isNotBlank() })
            assertTrue(graph.any { it.relationshipType == "CO_OCCURS_WITH" })
            val passage = primary.first()
            engine.saveAnnotation(
                AnnotationRecord(
                    "note",
                    fixture.primaryId,
                    passage.id,
                    0u,
                    "note",
                    "Radial nerve",
                    "Compare the clinical source.",
                    "#FFF2AB",
                    "2026-11-21T00:00:00Z",
                ),
            )
            engine.savePosition(fixture.primaryId, 0u, 123u)
            Engine.open(java.io.File(fixture.directory, "library.sqlite").absolutePath).use { reopened ->
                assertEquals(123u, reopened.documents().first { it.id == fixture.primaryId }.scrollOffset)
                assertEquals("Radial nerve", reopened.annotations(fixture.primaryId).single().quote)
            }
            engine.deleteAnnotation("note")
            assertTrue(engine.annotations(fixture.primaryId).isEmpty())
        }
    }
}
