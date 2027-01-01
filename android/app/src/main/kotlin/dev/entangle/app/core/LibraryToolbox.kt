package dev.entangle.app.core

import dev.entangle.app.domain.ContextualReference
import dev.entangle.app.domain.GroupedReferences
import dev.entangle.app.domain.SourcePassage
import org.json.JSONObject

/** Library reads the assistant tools need; the ViewModel adapts the Rust-backed repository. */
internal interface LibraryEvidenceSource {
    suspend fun search(
        query: String,
        documentId: String?,
    ): List<SourcePassage>

    suspend fun readWindow(passageId: String): List<SourcePassage>

    suspend fun connections(
        passageId: String,
        otherBooksOnly: Boolean,
    ): GroupedReferences
}

/**
 * Tools exposed to the assistant, all backed by the local Rust engine.
 *
 * Arguments arrive as flat string maps (the model's JSON is parsed by the caller), which keeps
 * this class unit-testable without Android's JSON implementation.
 */
internal class RustLibraryToolbox(
    private val source: LibraryEvidenceSource,
) : LibraryToolbox {
    override val tools: List<ToolSpec> =
        listOf(
            ToolSpec(
                name = SEARCH,
                description = "Search the reader's books for passages matching a query.",
                parametersJson = """{"type":"object","properties":{"query":{"type":"string"}},"required":["query"]}""",
            ),
            ToolSpec(
                name = WINDOW,
                description = "Read the passages around a passage id to get more context.",
                parametersJson = """{"type":"object","properties":{"passage_id":{"type":"string"}},"required":["passage_id"]}""",
            ),
            ToolSpec(
                name = CONNECTIONS,
                description = "Find cross-book connections for a passage id.",
                parametersJson =
                    """{"type":"object",
                       "properties":{"passage_id":{"type":"string"},"other_books_only":{"type":"string"}},
                       "required":["passage_id"]}""",
            ),
        )

    override suspend fun execute(
        name: String,
        arguments: Map<String, String>,
        scope: ToolScope,
    ): ToolResult =
        when (name) {
            SEARCH -> {
                val query = arguments["query"].orEmpty().trim()
                if (query.isEmpty()) {
                    ToolResult.error("missing query")
                } else {
                    val passages = source.search(query, scope.currentDocumentId)
                    result(if (scope.documentIds.isEmpty()) passages else passages.filter { it.documentId in scope.documentIds })
                }
            }
            WINDOW -> {
                val id = arguments["passage_id"].orEmpty()
                if (id.isEmpty()) ToolResult.error("missing passage_id") else result(source.readWindow(id))
            }
            CONNECTIONS -> {
                val id = arguments["passage_id"].orEmpty()
                if (id.isEmpty()) {
                    ToolResult.error("missing passage_id")
                } else {
                    val grouped = source.connections(id, arguments["other_books_only"] != "false")
                    referenceResult(
                        grouped.relatedRelationships + grouped.sameConcept + grouped.similarMeaning +
                            grouped.samePhrase + grouped.lexicalMatches + grouped.bibliographic,
                    )
                }
            }
            else -> ToolResult.error("unknown tool: $name")
        }

    override suspend fun evidence(
        question: String,
        scope: ToolScope,
    ): List<ToolResult> = listOf(result(source.search(question, scope.currentDocumentId)))

    private fun result(passages: List<SourcePassage>): ToolResult =
        resultOf(passages.distinctBy { it.id }.map { EvidenceSnippet(it.id, it.documentTitle, excerpt(it.text)) })

    private fun referenceResult(references: List<ContextualReference>): ToolResult =
        resultOf(references.distinctBy { it.id }.map { EvidenceSnippet(it.id, it.documentTitle, excerpt(it.excerpt)) })

    private fun resultOf(limited: List<EvidenceSnippet>): ToolResult {
        val snippets = limited.take(MAX_RESULTS)
        val content =
            buildString {
                append("""{"passage_ids":[""")
                append(snippets.joinToString(",") { JsonText.quote(it.passageId) })
                append("""],"passages":[""")
                append(
                    snippets.joinToString(",") { snippet ->
                        """{"id":${JsonText.quote(
                            snippet.passageId,
                        )},"book":${JsonText.quote(snippet.book)},"text":${JsonText.quote(snippet.text)}}"""
                    },
                )
                append("]}")
            }
        return ToolResult(content, snippets)
    }

    private fun excerpt(text: String): String = text.trim().replace(Regex("\\s+"), " ").take(EXCERPT_CHARS)

    companion object {
        const val SEARCH = "search_library"
        const val WINDOW = "read_passage_window"
        const val CONNECTIONS = "connect_passages"
        private const val MAX_RESULTS = 6
        private const val EXCERPT_CHARS = 320
    }
}

/** Parses the model's flat JSON arguments; nested values are stringified. */
internal object JsonToolArguments {
    fun parse(raw: String): Map<String, String> =
        runCatching {
            val json = JSONObject(raw)
            buildMap {
                for (key in json.keys()) put(key, json.optString(key))
            }
        }.getOrDefault(emptyMap())
}

internal object JsonText {
    fun quote(value: String): String =
        buildString {
            append('"')
            for (char in value) {
                when (char) {
                    '"' -> append("\\\"")
                    '\\' -> append("\\\\")
                    '\n' -> append("\\n")
                    '\r' -> append("\\r")
                    '\t' -> append("\\t")
                    else -> if (char < ' ') append("\\u%04x".format(char.code)) else append(char)
                }
            }
            append('"')
        }
}
