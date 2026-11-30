package dev.entangle.app

import androidx.test.platform.app.InstrumentationRegistry
import dev.entangle.app.data.OpenRouterConnector
import dev.entangle.app.data.OpenRouterPreferences
import dev.entangle.app.data.OpenRouterProtocol
import dev.entangle.app.data.OpenRouterTransport
import dev.entangle.app.data.ReviewRequestException
import dev.entangle.app.domain.ContextualReference
import dev.entangle.app.domain.OpenRouterSettings
import dev.entangle.app.domain.SourceLocation
import dev.entangle.app.domain.SourcePassage
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.UUID

class OpenRouterContractTest {
    private val source =
        passage("reading", "Évidence: ATP loss inhibits sodium pump activity causing water accumulation and cell swelling.")
    private val target = passage("related", "Reduced ATP decreases sodium pump activity so water accumulation produces cell swelling.")
    private val reference =
        ContextualReference(
            target.id,
            target.documentTitle,
            SourceLocation(
                target.documentId,
                target.editionId,
                target.section,
                target.pageNumber,
                target.startOffset,
                target.endOffset,
                target.extractionMethod,
                target.processingVersion,
                target.ordinal,
            ),
            target.text,
            "Contextual match",
            "CONTEXTUAL_TEXT_MATCH",
            "unreviewed",
        )
    private val input = OpenRouterProtocol.ReviewInput(source, listOf(source), listOf(reference))

    @Test fun rejectsSingleWordsForgedQuotesInventedCitationsAndIncompleteResponses() {
        val valid = validReview()
        val accepted = OpenRouterProtocol.validate(valid.toString(), input, "fixture/free")
        assertEquals(1, accepted.size)
        assertEquals(2, accepted.single().citations.size)
        val first = accepted.single().citations.first()
        val offset =
            source.startOffset!! +
                source.text
                    .substringBefore("ATP loss")
                    .toByteArray(Charsets.UTF_8)
                    .size
        assertEquals(offset, first.startOffset)
        assertTrue(first.quote.contains("ATP loss inhibits sodium pump activity"))
        for ((field, value) in listOf(
            "source_quote" to "ATP",
            "explanation" to "Both passages mention ATP and sodium pump activity.",
            "source_quote" to "Invented source words that never appear here",
            "target_citation" to "R9P0",
            "source_citation" to "S9",
            "confidence" to 0.1,
        )) {
            val invalid = JSONObject(valid.toString())
            invalid.getJSONArray("relations").getJSONObject(0).put(field, value)
            assertTrue(OpenRouterProtocol.validate(invalid.toString(), input, "fixture/free").isEmpty())
        }
        val incomplete =
            JSONObject().put(
                "choices",
                JSONArray().put(JSONObject().put("finish_reason", "length").put("message", JSONObject().put("content", valid.toString()))),
            )
        assertTrue(runCatching { OpenRouterProtocol.completionContent(incomplete.toString()) }.isFailure)
    }

    @Test fun quotationKeepsNegationAndRejectsOnePassageCitedTwice() {
        val negative = passage("negative", "The finding is not associated with increased water accumulation inside the cell.")
        assertEquals(null, OpenRouterProtocol.quotation(negative, "associated with increased water accumulation inside the cell", true))
        assertNotNull(OpenRouterProtocol.quotation(negative, "not associated with increased water accumulation inside the cell", true))
        val same = reference.copy(context = listOf(source))
        val inputWithOverlap = OpenRouterProtocol.ReviewInput(source, listOf(source), listOf(same))
        val invalid = validReview()
        invalid
            .getJSONArray("relations")
            .getJSONObject(0)
            .put("target_citation", "R0P1")
            .put("target_quote", "ATP loss inhibits sodium pump activity")
        assertTrue(OpenRouterProtocol.validate(invalid.toString(), inputWithOverlap, "fixture/free").isEmpty())
    }

    @Test fun freeFilterRejectsUnknownDynamicAndRequestChargedModels() {
        val models = OpenRouterProtocol.parseModels(catalog())
        assertTrue(models.first { it.id == "fixture/free" }.free)
        assertFalse(models.first { it.id == "fixture/paid" }.free)
        assertFalse(models.first { it.id == "fixture/dynamic" }.free)
        assertFalse(models.first { it.id == "fixture/request" }.free)
        val body = OpenRouterProtocol.request(input, models.first { it.free }, true)
        assertEquals(0, body.getJSONObject("provider").getJSONObject("max_price").getInt("prompt"))
        assertEquals("json_schema", body.getJSONObject("response_format").getString("type"))
        assertTrue(runCatching { OpenRouterProtocol.request(input, models.first { it.id == "fixture/paid" }, true) }.isFailure)
    }

    @Test fun quotesTheWholeShortHeadingOnlyForAPhraseMatch() {
        val heading = passage("heading", "Achalasia Cardia")
        val excerpt = "Achalasia cardia involves failure of the lower esophageal sphincter to relax."
        val expanded = reference.copy(excerpt = excerpt)
        val phrase = expanded.copy(relationshipType = "SHARED_PHRASE")
        val reply = validReview()
        reply
            .getJSONArray("relations")
            .getJSONObject(0)
            .put("source_quote", "Achalasia Cardia")
            .put("target_quote", "failure of the lower esophageal sphincter to relax")
            .put("explanation", "The physiology excerpt explains the impaired sphincter relaxation in achalasia.")
        assertEquals(
            1,
            OpenRouterProtocol
                .validate(
                    reply.toString(),
                    OpenRouterProtocol.ReviewInput(heading, emptyList(), listOf(phrase)),
                    "free",
                ).size,
        )
        assertTrue(
            OpenRouterProtocol
                .validate(
                    reply.toString(),
                    OpenRouterProtocol.ReviewInput(heading, emptyList(), listOf(expanded)),
                    "free",
                ).isEmpty(),
        )
    }

    @Test fun slowReviewCancelsAndRetryKeepsValidCitations() =
        runBlocking {
            val context = InstrumentationRegistry.getInstrumentation().targetContext
            val namespace = "test-timeout-${UUID.randomUUID()}"
            val preferences = OpenRouterPreferences(context, namespace)
            val transport = FixtureTransport().apply { reviewDelayMillis = 5_000 }
            val connector = OpenRouterConnector(context, preferences, transport, namespace, reviewTimeoutMillis = 250)
            try {
                preferences.saveKey("fixture-timeout-only")
                connector.models()
                preferences.save(OpenRouterSettings(enabled = true, modelId = "fixture/free", hasKey = true))
                val error = runCatching { connector.review(source, emptyList(), listOf(reference)) }.exceptionOrNull()
                assertTrue(error is ReviewRequestException)
                assertEquals("AI review timed out.", error?.message)
                assertTrue(transport.reviewCancelled)
                transport.reviewDelayMillis = 0
                val retried = connector.review(source, emptyList(), listOf(reference))
                assertFalse(retried.cached)
                assertEquals(
                    2,
                    retried.references
                        .single()
                        .citations.size,
                )
            } finally {
                connector.clearCachedReviews()
                preferences.removeKey()
                context.deleteSharedPreferences(namespace)
            }
        }

    @Test fun keyStartsEmptyIsEncryptedAndReviewCacheAvoidsDuplicateRequests() =
        runBlocking {
            val context = InstrumentationRegistry.getInstrumentation().targetContext
            val namespace = "test-openrouter-${UUID.randomUUID()}"
            val preferences = OpenRouterPreferences(context, namespace)
            val transport = FixtureTransport()
            val connector = OpenRouterConnector(context, preferences, transport, namespace)
            try {
                assertFalse(preferences.settings().hasKey)
                assertEquals(null, preferences.key())
                val fixtureCredential = "fixture-credential-only"
                preferences.saveKey(fixtureCredential)
                assertEquals(fixtureCredential, preferences.key())
                assertFalse(
                    context
                        .getSharedPreferences(namespace, 0)
                        .all.values
                        .any { it.toString().contains(fixtureCredential) },
                )
                connector.models()
                assertEquals(null, transport.catalogKey)
                // Request fees must survive compact catalog persistence.
                assertFalse(preferences.models().first { it.id == "fixture/request" }.free)
                preferences.save(OpenRouterSettings(enabled = true, modelId = "fixture/free", hasKey = true))
                val first = connector.review(source, listOf(source), listOf(reference))
                assertFalse(first.cached)
                assertEquals(1, first.references.size)
                assertEquals(
                    2,
                    first.references
                        .single()
                        .citations.size,
                )
                val second = connector.review(source, listOf(source), listOf(reference))
                assertTrue(second.cached)
                assertEquals(1, transport.reviewCalls)
                assertFalse(transport.lastRequest!!.toString().contains(fixtureCredential))
                preferences.removeKey()
                assertFalse(preferences.settings().enabled)
                assertEquals(null, preferences.key())
            } finally {
                connector.clearCachedReviews()
                preferences.removeKey()
                context.deleteSharedPreferences(namespace)
            }
        }

    private inner class FixtureTransport : OpenRouterTransport {
        var catalogKey: String? = "not-called"
        var reviewCalls = 0
        var lastRequest: JSONObject? = null
        var reviewDelayMillis = 0L
        var reviewCancelled = false

        override suspend fun request(
            path: String,
            body: JSONObject?,
            apiKey: String?,
        ): String {
            if (path.startsWith("models")) {
                catalogKey = apiKey
                return catalog()
            }
            assertEquals("chat/completions", path)
            assertNotNull(apiKey)
            lastRequest = body
            reviewCalls++
            if (reviewDelayMillis > 0) {
                try {
                    delay(reviewDelayMillis)
                } finally {
                    reviewCancelled = true
                }
            }
            return JSONObject()
                .put(
                    "choices",
                    JSONArray().put(
                        JSONObject()
                            .put("finish_reason", "stop")
                            .put("message", JSONObject().put("content", validReview().toString())),
                    ),
                ).toString()
        }
    }

    private fun catalog(): String {
        fun model(
            id: String,
            prompt: String,
            completion: String,
            request: String = "0",
        ) = JSONObject()
            .put("id", id)
            .put("name", id)
            .put(
                "architecture",
                JSONObject().put("input_modalities", JSONArray(listOf("text"))).put("output_modalities", JSONArray(listOf("text"))),
            ).put("pricing", JSONObject().put("prompt", prompt).put("completion", completion).put("request", request))
            .put("supported_parameters", JSONArray(listOf("response_format", "structured_outputs")))
        return JSONObject()
            .put(
                "data",
                JSONArray(
                    listOf(
                        model("fixture/free", "0.0", "0"),
                        model("fixture/paid", "0.001", "0.002"),
                        model("fixture/dynamic", "-1", "-1"),
                        model("fixture/request", "0", "0", "0.01"),
                    ),
                ),
            ).toString()
    }

    private fun validReview() =
        JSONObject().put(
            "relations",
            JSONArray().put(
                JSONObject()
                    .put("candidate", "R0")
                    .put("relation", "CAUSE_EFFECT")
                    .put("confidence", 0.9)
                    .put(
                        "explanation",
                        "ATP loss reduces sodium pumping, causing the water accumulation and swelling described in both passages.",
                    ).put("source_citation", "S0")
                    .put("source_quote", "ATP loss inhibits sodium pump activity")
                    .put("target_citation", "R0P0")
                    .put("target_quote", "Reduced ATP decreases sodium pump activity"),
            ),
        )

    private fun passage(
        id: String,
        text: String,
    ) = SourcePassage(
        id,
        "book-$id",
        "Book $id",
        "edition-$id",
        "Transport",
        15,
        4,
        text,
        23,
        23 + text.toByteArray(Charsets.UTF_8).size,
        "fixture",
        "v1",
    )
}
