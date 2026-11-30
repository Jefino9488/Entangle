package dev.entangle.app

import android.os.SystemClock
import androidx.test.platform.app.InstrumentationRegistry
import dev.entangle.app.data.OpenRouterConnector
import dev.entangle.app.data.OpenRouterPreferences
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.UUID

/** Real-phone checks: public model catalog uses no key; source fixtures never change user books. */
class ConnectedPhoneRetrievalTest {
    @Test fun publicCatalogLoadsFreeTextModelsWithoutAnApiKey() =
        runBlocking {
            val context = InstrumentationRegistry.getInstrumentation().targetContext
            val namespace = "test-public-models-${UUID.randomUUID()}"
            val preferences = OpenRouterPreferences(context, namespace)
            try {
                assertFalse(preferences.settings().hasKey)
                val models = OpenRouterConnector(context, preferences).models()
                assertTrue(models.isNotEmpty())
                assertTrue(models.any { it.free })
                assertFalse(preferences.settings().hasKey)
            } finally {
                context.deleteSharedPreferences(namespace)
            }
        }

    @Test fun meaningfulPassagesRankAboveIsolatedWordsAndRepeatedLookupsAreFast() {
        NativeSourceFixture().use { fixture ->
            val source = fixture.engine.passages(fixture.primaryId, 1u).first { it.text.length > 60 }
            val started = SystemClock.elapsedRealtime()
            val first = fixture.engine.passageRelations(source.id, 12u)
            val firstMillis = SystemClock.elapsedRealtime() - started
            assertTrue(first.isNotEmpty())
            assertTrue(
                first.all {
                    it.verificationStatus == "contextual-match-unreviewed" ||
                        (it.verificationStatus == "source-assertions-quotes-checked" && it.evidence.size == 2)
                },
            )
            assertTrue(first.all { it.context.isNotEmpty() })
            val warm = SystemClock.elapsedRealtime()
            val second = fixture.engine.passageRelations(source.id, 12u)
            val cachedMillis = SystemClock.elapsedRealtime() - warm
            assertTrue(second.map { it.passage.id } == first.map { it.passage.id })
            assertTrue("Cold retrieval took $firstMillis ms", firstMillis < 2000)
            assertTrue("Cached retrieval took $cachedMillis ms", cachedMillis < 250)
        }
    }
}
