package dev.entangle.app.domain

data class LibraryDocument(
    val id: String,
    val title: String,
    val localPath: String,
    val mediaType: String,
    val pageIndex: Int = 0,
    val scrollOffset: Int = 0,
    val ingestionState: String = "pending",
    val indexedPassages: Int = 0,
    val error: String? = null,
    val categoryId: String? = null,
    val lastReadAt: String? = null,
    val suggestedCategoryId: String? = null,
    val classificationConfidence: Double = 0.0,
)

data class LibraryCategory(
    val id: String,
    val name: String,
)

data class PassageLink(
    val passageId: String,
    val conceptId: String,
    val label: String,
    val startOffset: Int,
    val endOffset: Int,
)

data class ReadingSettings(
    val theme: String = "paper",
    val fontSize: Float = 18f,
    val lineSpacing: Float = 1.6f,
    val serif: Boolean = true,
    val keepScreenOn: Boolean = true,
    val originalPdf: Boolean = true,
    val showConnections: Boolean = true,
    val pageFold: Boolean = true,
    val otherBooksOnly: Boolean = false,
    val onboardingCompleted: Boolean = false,
    val activeDomainId: String = "general",
    val aiOptInEnabled: Boolean = false,
)

data class SourcePassage(
    val id: String,
    val documentId: String,
    val documentTitle: String,
    val editionId: String,
    val section: String?,
    val pageNumber: Int?,
    val ordinal: Int,
    val text: String,
    val startOffset: Int?,
    val endOffset: Int?,
    val extractionMethod: String,
    val processingVersion: String,
)

data class DocumentSection(
    val title: String,
    val ordinal: Int,
    val pageNumber: Int?,
)

data class KnowledgeConcept(
    val id: String,
    val label: String,
    val mentionCount: Int,
)

data class ReaderAnnotation(
    val id: String,
    val documentId: String,
    val passageId: String?,
    val pageIndex: Int,
    val kind: String,
    val quote: String,
    val note: String,
    val color: String,
    val createdAt: String,
)

data class AssistantAnswer(
    val text: String,
    val sources: List<SourcePassage>,
    val method: String,
)

/** Source page numbers are one-based; reader page indexes are zero-based. */
data class SourceLocation(
    val documentId: String,
    val editionId: String?,
    val section: String?,
    val pageNumber: Int?,
    val startOffset: Int?,
    val endOffset: Int?,
    val extractionMethod: String,
    val processingVersion: String,
    val passageOrdinal: Int = 0,
)

data class ContextualReference(
    val id: String,
    val documentTitle: String,
    val location: SourceLocation,
    val excerpt: String,
    val explanation: String,
    val relationshipType: String?,
    val verificationStatus: String,
    val context: List<SourcePassage> = emptyList(),
    val score: Double = 0.0,
    val citations: List<CitationEvidence> = emptyList(),
    val reviewModel: String? = null,
    val feedback: ConnectionFeedback? = null,
)

enum class ConnectionFeedback { HELPFUL, UNHELPFUL }

data class CitationEvidence(
    val passage: SourcePassage,
    val quote: String,
    val startOffset: Int,
    val endOffset: Int,
    val fromReadingPassage: Boolean,
)

data class OpenRouterModel(
    val id: String,
    val name: String,
    val promptPrice: String?,
    val completionPrice: String?,
    val free: Boolean,
    val supportedParameters: List<String>,
    val requestPrice: String? = null,
)

data class OpenRouterSettings(
    val enabled: Boolean = false,
    val freeOnly: Boolean = true,
    val modelId: String = "",
    val hasKey: Boolean = false,
)

/** The panel has its own selection and navigation, independent of the reader. */
data class ReferencePanelState(
    val concept: String,
    val references: List<ContextualReference>,
    val selectedReferenceId: String?,
    val isLoading: Boolean = false,
    val error: String? = null,
    val sourcePassage: SourcePassage? = null,
    val reviewLoading: Boolean = false,
    val reviewNotice: String? = null,
    val retrievalMillis: Long? = null,
    val cacheHit: Boolean = false,
    val otherBooksOnly: Boolean = false,
    val reviewRetryable: Boolean = false,
    val feedbackSaving: Set<String> = emptySet(),
    val feedbackNotice: String? = null,
    val reading: SourcePassage? = null,
    val previous: ReferencePanelState? = null,
    val sourceConcepts: List<KnowledgeConcept> = emptyList(),
) {
    val canGoBack: Boolean get() = reading != null || selectedReferenceId != null || previous != null

    fun back(): ReferencePanelState? =
        when {
            reading != null -> copy(reading = null)
            selectedReferenceId != null -> copy(selectedReferenceId = null)
            else -> previous
        }
}

data class WordDefinition(
    val meaning: String,
    val partOfSpeech: String,
    val source: String,
    val url: String,
)

data class WordLookupState(
    val term: String = "",
    val headword: String = term,
    val definitions: List<WordDefinition> = emptyList(),
    val citations: List<SourcePassage> = emptyList(),
    val loading: Boolean = true,
    val notice: String? = null,
)

interface ReferenceRepository {
    suspend fun referencesFor(
        conceptId: String,
        sourceDocumentId: String?,
    ): List<ContextualReference>
}

interface PassageConnectionRepository {
    suspend fun passageRelations(
        id: String,
        otherBooksOnly: Boolean,
    ): List<ContextualReference>

    suspend fun passageContext(id: String): List<SourcePassage>

    suspend fun setConnectionFeedback(
        source: String,
        target: String,
        feedback: ConnectionFeedback?,
    )
}

interface DocumentRepository {
    suspend fun documents(): List<LibraryDocument>

    suspend fun savePosition(
        documentId: String,
        pageIndex: Int,
        scrollOffset: Int,
    )
}

interface DocumentIngestionProcessor {
    suspend fun processDocument(id: String): DocumentIngestionProgress
}

data class DocumentIngestionProgress(
    val state: String,
    val processed: Int,
    val total: Int,
    val error: String?,
)

enum class SearchLens(
    val key: String,
    val label: String,
) {
    Occurrences("Occurrences", "Occurrences"),
    PassageMeaning("PassageMeaning", "Passage Meaning"),
    ConceptualClarity("ConceptualClarity", "Conceptual Clarity"),
}

data class DomainCategoryTemplate(
    val name: String,
    val keywords: List<String>,
)

data class DomainProfile(
    val id: String,
    val name: String,
    val description: String,
    val defaultCategories: List<DomainCategoryTemplate>,
    val relationshipVocab: List<String>,
    val searchLensDefault: String?,
    val isActive: Boolean,
    val isBuiltin: Boolean,
)

data class KnowledgeScope(
    val id: String,
    val domainId: String?,
    val name: String,
    val scopeType: String,
    val parentId: String?,
)

data class SemanticAssertion(
    val id: String,
    val subjectId: String,
    val subjectLabel: String,
    val predicate: String,
    val objectId: String,
    val objectLabel: String,
    val modality: String,
    val negated: Boolean,
    val reviewStatus: String,
    val provenance: String,
    val confidence: Double,
    val claimSummary: String,
    val documentId: String,
    val documentTitle: String,
    val passageId: String,
    val pageNumber: Int?,
    val excerptQuote: String,
)

data class MultiLensSearchResult(
    val lens: SearchLens,
    val query: String,
    val occurrences: List<SourcePassage>,
    val conceptMatches: List<KnowledgeConcept>,
    val semanticAssertions: List<SemanticAssertion>,
)
