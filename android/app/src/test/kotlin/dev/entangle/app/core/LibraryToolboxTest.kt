package dev.entangle.app.core

import dev.entangle.app.domain.ContextualReference
import dev.entangle.app.domain.GroupedReferences
import dev.entangle.app.domain.SourceLocation
import dev.entangle.app.domain.SourcePassage
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class LibraryToolboxTest {
    private val source = FakeSource()
    private val toolbox = RustLibraryToolbox(source)

    @Test
    fun searchUsesTheCurrentDocumentScope() =
        runBlocking {
            val result = toolbox.execute(RustLibraryToolbox.SEARCH, mapOf("query" to "radial nerve"), ToolScope(currentDocumentId = "d1"))

            assertEquals(listOf("radial nerve" to "d1"), source.searchCalls)
            assertEquals(listOf("p1"), result.passageIds)
            assertEquals("Book A", result.snippets.single().book)
            assertTrue(result.content.contains("\"passage_ids\":[\"p1\"]"))
        }

    @Test
    fun missingArgumentsProduceAnErrorResult() =
        runBlocking {
            val result = toolbox.execute(RustLibraryToolbox.SEARCH, emptyMap(), ToolScope())

            assertTrue(result.content.contains("missing query"))
            assertTrue(source.searchCalls.isEmpty())
        }

    @Test
    fun unknownToolsProduceAnErrorResult() =
        runBlocking {
            assertTrue(toolbox.execute("nope", emptyMap(), ToolScope()).content.contains("unknown tool"))
        }

    @Test
    fun windowReadsThePassageContext() =
        runBlocking {
            val result = toolbox.execute(RustLibraryToolbox.WINDOW, mapOf("passage_id" to "p1"), ToolScope())

            assertEquals(listOf("p1"), source.windowCalls)
            assertEquals(listOf("p1"), result.passageIds)
        }

    @Test
    fun connectionsCombineAllChannelsAndRespectTheFlag() =
        runBlocking {
            val result =
                toolbox.execute(
                    RustLibraryToolbox.CONNECTIONS,
                    mapOf("passage_id" to "p1", "other_books_only" to "false"),
                    ToolScope(),
                )

            assertEquals(listOf("p1" to false), source.connectionCalls)
            assertEquals(listOf("p2", "p3"), result.passageIds)
        }

    @Test
    fun evidenceIsTheSearchResult() =
        runBlocking {
            val evidence = toolbox.evidence("radial nerve", ToolScope(currentDocumentId = "d1"))

            assertEquals(listOf("p1"), evidence.single().passageIds)
            assertEquals(listOf("radial nerve" to "d1"), source.searchCalls)
        }

    @Test
    fun jsonQuotingEscapesControlCharacters() {
        assertEquals("\"a\\\"b\\\\c\\nd\"", JsonText.quote("a\"b\\c\nd"))
    }

    private class FakeSource : LibraryEvidenceSource {
        val searchCalls = mutableListOf<Pair<String, String?>>()
        val windowCalls = mutableListOf<String>()
        val connectionCalls = mutableListOf<Pair<String, Boolean>>()
        private val passage = passage("p1", "Book A", "Radial nerve runs with the posterior cord.")

        override suspend fun search(
            query: String,
            documentId: String?,
        ): List<SourcePassage> {
            searchCalls += query to documentId
            return listOf(passage)
        }

        override suspend fun readWindow(passageId: String): List<SourcePassage> {
            windowCalls += passageId
            return listOf(passage)
        }

        override suspend fun connections(
            passageId: String,
            otherBooksOnly: Boolean,
        ): GroupedReferences {
            connectionCalls += passageId to otherBooksOnly
            return GroupedReferences(
                sourcePassage = passage,
                sameConcept = listOf(reference("p2")),
                lexicalMatches = listOf(reference("p3")),
            )
        }
    }

    private companion object {
        fun passage(
            id: String,
            title: String,
            text: String,
        ) = SourcePassage(
            id = id,
            documentId = "d1",
            documentTitle = title,
            editionId = "d1:initial",
            section = null,
            pageNumber = 1,
            ordinal = 0,
            text = text,
            startOffset = null,
            endOffset = null,
            extractionMethod = "plain",
            processingVersion = "v1",
        )

        fun reference(id: String) =
            ContextualReference(
                id = id,
                documentTitle = "Book B",
                location =
                    SourceLocation(
                        documentId = "d2",
                        editionId = "d2:initial",
                        section = null,
                        pageNumber = 1,
                        startOffset = null,
                        endOffset = null,
                        extractionMethod = "plain",
                        processingVersion = "v1",
                    ),
                excerpt = "excerpt",
                explanation = "explanation",
                relationshipType = null,
                verificationStatus = "observed",
            )
    }
}
