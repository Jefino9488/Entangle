package dev.entangle.app.data

import android.content.Context
import android.net.Uri
import android.os.Build
import android.provider.OpenableColumns
import dev.entangle.app.domain.AssistantAnswer
import dev.entangle.app.domain.CitationEvidence
import dev.entangle.app.domain.ConnectionFeedback
import dev.entangle.app.domain.ContextualReference
import dev.entangle.app.domain.DocumentIngestionProcessor
import dev.entangle.app.domain.DocumentIngestionProgress
import dev.entangle.app.domain.DocumentRepository
import dev.entangle.app.domain.DocumentSection
import dev.entangle.app.domain.KnowledgeCatalog
import dev.entangle.app.domain.KnowledgeConcept
import dev.entangle.app.domain.KnowledgeEvidence
import dev.entangle.app.domain.KnowledgeEvidencePage
import dev.entangle.app.domain.KnowledgeGroup
import dev.entangle.app.domain.KnowledgeNeighborhood
import dev.entangle.app.domain.KnowledgePath
import dev.entangle.app.domain.KnowledgeRelation
import dev.entangle.app.domain.KnowledgeRelationship
import dev.entangle.app.domain.LibraryCategory
import dev.entangle.app.domain.LibraryDocument
import dev.entangle.app.domain.PassageConnectionRepository
import dev.entangle.app.domain.PassageLink
import dev.entangle.app.domain.RankedKnowledgeConcept
import dev.entangle.app.domain.ReaderAnnotation
import dev.entangle.app.domain.ReaderRelationship
import dev.entangle.app.domain.ReferenceRepository
import dev.entangle.app.domain.SourceLocation
import dev.entangle.app.domain.SourcePassage
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import uniffi.entangle_android.AnnotationRecord
import uniffi.entangle_android.ConceptRecord
import uniffi.entangle_android.Engine
import uniffi.entangle_android.EngineStatus
import uniffi.entangle_android.GraphEdgeSummaryRecord
import uniffi.entangle_android.PassageRecord
import uniffi.entangle_android.ReaderAssertionInput
import uniffi.entangle_android.generateLocalAnswer
import uniffi.entangle_android.validateLocalModel
import java.io.File
import java.util.UUID
import uniffi.entangle_android.ConnectionFeedback as NativeConnectionFeedback

/** All engine calls and file access run on IO. Rust exclusively owns library.sqlite. */
class LocalLibraryRepository internal constructor(
    private val context: Context,
    private val sourceStorage: DocumentSourceStorage,
) : DocumentRepository,
    ReferenceRepository,
    DocumentIngestionProcessor,
    PassageConnectionRepository {
    constructor(context: Context) : this(context, PrivateDocumentSourceStorage(File(context.noBackupFilesDir, "documents")))

    private val engine: Engine by lazy {
        val directory = File(context.noBackupFilesDir, "knowledge").apply { mkdirs() }
        Engine.open(File(directory, "library.sqlite").absolutePath)
    }

    suspend fun status(): EngineStatus = withContext(Dispatchers.IO) { engine.status() }

    suspend fun backfillPassageAssertions(): Int = withContext(Dispatchers.IO) { engine.backfillPassageAssertions(32u).toInt() }

    suspend fun categories(): List<LibraryCategory> =
        withContext(Dispatchers.IO) {
            engine.categories().map { LibraryCategory(it.id, it.name) }
        }

    suspend fun createCategory(name: String) =
        withContext(Dispatchers.IO) {
            engine.createCategory(UUID.randomUUID().toString(), name)
        }

    suspend fun removeCategory(id: String) = withContext(Dispatchers.IO) { engine.removeCategory(id) }

    suspend fun assignCategory(
        documentId: String,
        categoryId: String?,
    ) = withContext(Dispatchers.IO) {
        engine.assignCategory(documentId, categoryId)
    }

    suspend fun markOpened(id: String) = withContext(Dispatchers.IO) { engine.markOpened(id) }

    suspend fun passageLinks(
        id: String,
        page: Int?,
    ): List<PassageLink> =
        withContext(Dispatchers.IO) {
            engine.passageLinks(id, page?.toUInt()).map {
                PassageLink(it.passageId, it.conceptId, it.label, it.startOffset.toInt(), it.endOffset.toInt())
            }
        }

    override suspend fun passageRelations(
        id: String,
        otherBooksOnly: Boolean,
    ): List<ContextualReference> =
        withContext(Dispatchers.IO) {
            val otherBooks = engine.scopedPassageRelations(id, true, 12u)
            val ranked =
                if (otherBooksOnly) {
                    otherBooks
                } else {
                    val all = engine.passageRelations(id, 12u)
                    // Reserve the leading cards for strong matches from other books.
                    val preferred = (all + otherBooks).sortedByDescending { it.score }.distinctBy { it.passage.id }
                    (
                        preferred.filter { it.feedback == NativeConnectionFeedback.HELPFUL } +
                            otherBooks.filter { it.feedback != NativeConnectionFeedback.UNHELPFUL }.take(3) +
                            preferred
                    ).distinctBy { it.passage.id }
                        .take(12)
                }
            ranked.map { reference ->
                val p = reference.passage
                ContextualReference(
                    p.id,
                    p.documentTitle,
                    SourceLocation(
                        p.documentId,
                        p.editionId,
                        p.section,
                        p.pageNumber?.toInt(),
                        p.startOffset?.toInt(),
                        p.endOffset?.toInt(),
                        p.extractionMethod,
                        p.processingVersion,
                        p.ordinal.toInt(),
                    ),
                    p.text,
                    reference.explanation,
                    reference.relationshipType,
                    reference.verificationStatus,
                    context = reference.context.map(PassageRecord::toDomain),
                    score = reference.score,
                    citations =
                        reference.evidence.map {
                            CitationEvidence(
                                it.passage.toDomain(),
                                it.quote,
                                it.startOffset.toInt(),
                                it.endOffset.toInt(),
                                it.fromReadingPassage,
                            )
                        },
                    feedback =
                        when (reference.feedback) {
                            NativeConnectionFeedback.HELPFUL -> ConnectionFeedback.HELPFUL
                            NativeConnectionFeedback.UNHELPFUL -> ConnectionFeedback.UNHELPFUL
                            null -> null
                        },
                )
            }
        }

    suspend fun readingWindow(id: String): List<SourcePassage> =
        withContext(Dispatchers.IO) { engine.readingWindow(id).map(PassageRecord::toDomain) }

    override suspend fun passageContext(id: String): List<SourcePassage> =
        withContext(Dispatchers.IO) {
            engine.passageContext(id).map(PassageRecord::toDomain)
        }

    override suspend fun setConnectionFeedback(
        source: String,
        target: String,
        feedback: ConnectionFeedback?,
    ) = withContext(Dispatchers.IO) {
        val vote =
            when (feedback) {
                ConnectionFeedback.HELPFUL -> NativeConnectionFeedback.HELPFUL
                ConnectionFeedback.UNHELPFUL -> NativeConnectionFeedback.UNHELPFUL
                null -> null
            }
        engine.setConnectionFeedback(source, target, vote)
    }

    suspend fun passageLinksForPassage(id: String): List<PassageLink> =
        withContext(Dispatchers.IO) {
            engine
                .passageLinksForPassage(
                    id,
                ).map { PassageLink(it.passageId, it.conceptId, it.label, it.startOffset.toInt(), it.endOffset.toInt()) }
        }

    override suspend fun documents(): List<LibraryDocument> =
        withContext(Dispatchers.IO) {
            engine.documents().map {
                LibraryDocument(
                    it.id,
                    it.title,
                    it.localPath,
                    it.mediaType,
                    it.pageIndex.toInt(),
                    it.scrollOffset.toInt(),
                    it.ingestionState,
                    it.indexedPassages.toInt(),
                    it.error,
                    it.categoryId,
                    it.lastReadAt,
                    it.suggestedCategoryId,
                    it.classificationConfidence,
                )
            }
        }

    suspend fun importDocument(uri: Uri): LibraryDocument =
        withContext(Dispatchers.IO) {
            val resolver = context.contentResolver
            val title =
                resolver
                    .query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)
                    ?.use { cursor ->
                        if (cursor.moveToFirst()) cursor.getString(0) else null
                    }?.takeIf { it.isNotBlank() } ?: "Imported document"
            val mediaType = documentTypeForName(title) ?: resolver.getType(uri) ?: "application/octet-stream"
            require(mediaType in supportedTypes) { "Choose a PDF, EPUB, text, Markdown, HTML, or DOCX document." }
            val id = UUID.randomUUID().toString()
            try {
                val input = resolver.openInputStream(uri) ?: error("The document provider could not open this file.")
                val destination = input.use { sourceStorage.store(id, it) }
                engine.registerDocument(id, title, destination.absolutePath, mediaType)
                LibraryDocument(id, title, destination.absolutePath, mediaType)
            } catch (error: Exception) {
                sourceStorage.remove(id)
                throw error
            }
        }

    override suspend fun savePosition(
        documentId: String,
        pageIndex: Int,
        scrollOffset: Int,
    ) = withContext(Dispatchers.IO) {
        require(pageIndex >= 0 && scrollOffset >= 0)
        engine.savePosition(documentId, pageIndex.toUInt(), scrollOffset.toUInt())
    }

    override suspend fun processDocument(id: String) =
        withContext(Dispatchers.IO) {
            val cursor = if (Build.VERSION.SDK_INT >= 35) engine.pdfExtractionCursor(id) else null
            val progress =
                if (Build.VERSION.SDK_INT >= 35 && cursor != null) {
                    stagePdfText(engine, id, cursor)
                } else {
                    engine.processDocument(id, 64u)
                }
            DocumentIngestionProgress(progress.state, progress.processed.toInt(), progress.total.toInt(), progress.error)
        }

    suspend fun setPaused(
        id: String,
        paused: Boolean,
    ) = withContext(Dispatchers.IO) { engine.setIngestionPaused(id, paused) }

    suspend fun retryDocument(id: String) = withContext(Dispatchers.IO) { engine.retryDocument(id) }

    suspend fun passages(
        id: String,
        page: Int? = null,
    ): List<SourcePassage> =
        withContext(Dispatchers.IO) {
            engine.passages(id, page?.toUInt()).map(PassageRecord::toDomain)
        }

    suspend fun sections(id: String): List<DocumentSection> =
        withContext(Dispatchers.IO) {
            engine.sections(id).map { DocumentSection(it.title, it.ordinal.toInt(), it.pageNumber?.toInt()) }
        }

    suspend fun search(
        query: String,
        documentId: String? = null,
    ): List<SourcePassage> =
        withContext(Dispatchers.IO) {
            engine.search(query, documentId, 40u).map(PassageRecord::toDomain)
        }

    suspend fun concepts(query: String = ""): List<KnowledgeConcept> =
        withContext(Dispatchers.IO) {
            engine.concepts(query, 100u).map(ConceptRecord::toDomain)
        }

    suspend fun conceptsForPassage(id: String): List<KnowledgeConcept> =
        withContext(Dispatchers.IO) {
            engine.conceptsForPassage(id).map(ConceptRecord::toDomain)
        }

    override suspend fun referencesFor(
        conceptId: String,
        sourceDocumentId: String?,
    ): List<ContextualReference> =
        withContext(Dispatchers.IO) {
            engine.referencesFor(conceptId, sourceDocumentId, 40u).map { reference ->
                val passage = reference.passage
                ContextualReference(
                    passage.id,
                    passage.documentTitle,
                    SourceLocation(
                        passage.documentId,
                        passage.editionId,
                        passage.section,
                        passage.pageNumber?.toInt(),
                        passage.startOffset?.toInt(),
                        passage.endOffset?.toInt(),
                        passage.extractionMethod,
                        passage.processingVersion,
                        passage.ordinal.toInt(),
                    ),
                    passage.text,
                    reference.explanation,
                    reference.relationshipType,
                    reference.verificationStatus,
                )
            }
        }

    suspend fun knowledgeCatalog(): KnowledgeCatalog =
        withContext(Dispatchers.IO) {
            KnowledgeCatalog(
                engine.rankedConnections(null, 15u).map { RankedKnowledgeConcept(it.concept.toDomain(), it.degree.toInt()) },
                engine.connectedComponents(10u).map { KnowledgeGroup(it.size.toInt(), it.topConcepts.map(ConceptRecord::toDomain)) },
            )
        }

    suspend fun knowledgeNeighborhood(
        conceptId: String,
        depth: Int,
        relation: KnowledgeRelation?,
        provenance: String?,
    ): KnowledgeNeighborhood =
        withContext(Dispatchers.IO) {
            val overview = engine.graphOverview(conceptId, depth.toUInt(), listOfNotNull(relation?.name), provenance, 16u)
            val concepts = overview.nodes.map { it.concept.toDomain() }
            val byId = concepts.associateBy { it.id }
            KnowledgeNeighborhood(concepts, overview.edges.map { it.toDomain(byId) }, overview.truncated)
        }

    suspend fun knowledgePath(
        originId: String,
        targetId: String,
        relation: KnowledgeRelation?,
    ): KnowledgePath? =
        withContext(Dispatchers.IO) {
            val path = engine.graphPathOverview(originId, targetId, listOfNotNull(relation?.name))
            if (!path.found) return@withContext null
            val concepts = path.concepts.map(ConceptRecord::toDomain)
            val byId = concepts.associateBy { it.id }
            KnowledgePath(concepts, path.edges.map { it.toDomain(byId) })
        }

    suspend fun knowledgeEvidence(
        relationshipId: String,
        provenance: String?,
        cursor: Long?,
    ): KnowledgeEvidencePage =
        withContext(Dispatchers.IO) {
            val page = engine.graphEvidence(relationshipId, provenance, cursor, 10u)
            KnowledgeEvidencePage(
                page.items.map {
                    KnowledgeEvidence(
                        it.id,
                        it.assertionId,
                        it.passage.toDomain(),
                        it.quote,
                        it.claim,
                        it.provenance,
                        it.verificationStatus,
                    )
                },
                page.nextCursor,
            )
        }

    suspend fun saveReaderRelationship(relationship: ReaderRelationship) =
        withContext(Dispatchers.IO) {
            engine.saveReaderAssertion(
                ReaderAssertionInput(
                    relationship.source.id,
                    relationship.target.id,
                    relationship.type.name,
                    relationship.passage.id,
                    relationship.quote,
                    relationship.interpretation,
                ),
            )
        }

    suspend fun removeReaderRelationship(assertionId: String) = withContext(Dispatchers.IO) { engine.removeReaderAssertion(assertionId) }

    suspend fun annotations(documentId: String): List<ReaderAnnotation> =
        withContext(Dispatchers.IO) {
            engine.annotations(documentId).map {
                ReaderAnnotation(
                    it.id,
                    it.documentId,
                    it.passageId,
                    it.pageIndex.toInt(),
                    it.kind,
                    it.quote,
                    it.note,
                    it.color,
                    it.createdAt,
                )
            }
        }

    suspend fun saveAnnotation(annotation: ReaderAnnotation) =
        withContext(Dispatchers.IO) {
            engine.saveAnnotation(
                AnnotationRecord(
                    annotation.id,
                    annotation.documentId,
                    annotation.passageId,
                    annotation.pageIndex.toUInt(),
                    annotation.kind,
                    annotation.quote,
                    annotation.note,
                    annotation.color,
                    annotation.createdAt,
                ),
            )
        }

    suspend fun deleteAnnotation(id: String) = withContext(Dispatchers.IO) { engine.deleteAnnotation(id) }

    suspend fun removeDocument(document: LibraryDocument) =
        withContext(Dispatchers.IO) {
            engine.removeDocument(document.id)
            sourceStorage.remove(document.id)
        }

    suspend fun answer(
        question: String,
        useModel: Boolean,
        documentIds: List<String>,
    ): AssistantAnswer =
        withContext(Dispatchers.IO) {
            val ignored =
                setOf(
                    "what",
                    "which",
                    "when",
                    "where",
                    "does",
                    "have",
                    "about",
                    "explain",
                    "compare",
                    "between",
                    "these",
                    "sources",
                    "from",
                    "with",
                    "this",
                    "that",
                    "the",
                    "and",
                    "how",
                    "why",
                    "are",
                    "for",
                )
            val terms =
                Regex("[\\p{L}\\p{N}]+")
                    .findAll(question.lowercase())
                    .map {
                        it.value
                    }.filter { it.length > 2 && it !in ignored }
                    .distinct()
                    .toList()
            val query = terms.joinToString(" ").ifBlank { question.trim() }
            val evidence =
                if (documentIds.isEmpty()) {
                    engine.searchEvidence(query, 8u)
                } else {
                    val byDocument =
                        documentIds
                            .distinct()
                            .take(8)
                            .map { engine.search(query, it, 2u) }
                            .filter { it.isNotEmpty() }
                    (byDocument.map { it.first() } + byDocument.mapNotNull { it.getOrNull(1) }).take(8)
                }.map(PassageRecord::toDomain)
            if (evidence.isEmpty()) {
                return@withContext AssistantAnswer(
                    "No indexed passage supports this question yet. Try a term used in your sources, or check that indexing has finished.",
                    emptyList(),
                    "Local evidence",
                )
            }
            val contexts =
                evidence
                    .mapIndexed { index, passage ->
                        val title = passage.documentTitle.replace('\n', ' ').replace('\r', ' ')
                        val section = passage.section?.replace('\n', ' ')?.replace('\r', ' ') ?: "Source"
                        val location = passage.pageNumber?.let { "page $it" } ?: "passage ${passage.ordinal + 1}"
                        val excerpt =
                            passage.text
                                .take(1800)
                                .replace('\n', ' ')
                                .replace('\r', ' ')
                        "[${index + 1}] $title · $section · $location\n$excerpt"
                    }.joinToString("\n\n")
            val text =
                if (useModel) {
                    val model = requireNotNull(modelInfo()) { "Import a local GGUF model to use model inference." }
                    currentCoroutineContext().ensureActive()
                    generateLocalAnswer(model.path, question, contexts, 256u)
                } else {
                    val sourceCount = evidence.map { it.documentId }.distinct().size
                    "Found ${evidence.size} relevant passages across $sourceCount source${if (sourceCount == 1) "" else "s"}."
                }
            AssistantAnswer(text, evidence, if (useModel) "On-device model · source context" else "Local evidence · exact source excerpts")
        }

    suspend fun modelInfo(): LocalModelInfo? =
        withContext(Dispatchers.IO) {
            val directory = File(context.noBackupFilesDir, "models")
            val model = File(directory, "current.gguf")
            if (!model.isFile) {
                null
            } else {
                LocalModelInfo(
                    File(directory, "name.txt")
                        .takeIf {
                            it.isFile
                        }?.readText() ?: "Local GGUF",
                    model.absolutePath,
                    model.length(),
                )
            }
        }

    suspend fun importModel(uri: Uri): LocalModelInfo =
        withContext(Dispatchers.IO) {
            val title =
                context.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use {
                    if (it.moveToFirst()) it.getString(0) else null
                } ?: "Local GGUF"
            val directory = File(context.noBackupFilesDir, "models").apply { mkdirs() }
            val partial = File(directory, "pending.gguf")
            try {
                context.contentResolver.openInputStream(uri)!!.use { input ->
                    partial.outputStream().use { output ->
                        val bytes = ByteArray(64 * 1024)
                        var total = 0L
                        while (true) {
                            currentCoroutineContext().ensureActive()
                            val count = input.read(bytes)
                            if (count < 0) break
                            total += count
                            require(total <= 512L * 1024 * 1024) { "Choose a quantized GGUF below 512 MB for this device's memory budget." }
                            output.write(bytes, 0, count)
                        }
                    }
                }
                partial.inputStream().use { input ->
                    val header = ByteArray(4)
                    require(
                        input.read(header) == 4 && String(header, Charsets.US_ASCII) == "GGUF",
                    ) { "The selected file is not a GGUF model." }
                }
                validateLocalModel(partial.absolutePath)
                val destination = File(directory, "current.gguf")
                check(partial.renameTo(destination)) { "Could not save the model." }
                File(directory, "name.txt").writeText(title)
                LocalModelInfo(title, destination.absolutePath, destination.length())
            } finally {
                partial.delete()
            }
        }

    suspend fun removeModel() =
        withContext(Dispatchers.IO) {
            File(context.noBackupFilesDir, "models/current.gguf").delete()
            File(context.noBackupFilesDir, "models/name.txt").delete()
        }

    companion object {
        private val typesByExtension =
            mapOf(
                "pdf" to "application/pdf",
                "epub" to "application/epub+zip",
                "txt" to "text/plain",
                "md" to "text/markdown",
                "markdown" to "text/markdown",
                "html" to "text/html",
                "htm" to "text/html",
                "docx" to "application/vnd.openxmlformats-officedocument.wordprocessingml.document",
            )
        val supportedTypes = typesByExtension.values.toSet()

        fun documentTypeForName(name: String): String? = typesByExtension[name.substringAfterLast('.', "").lowercase()]
    }

    suspend fun domainProfiles(): List<dev.entangle.app.domain.DomainProfile> =
        withContext(Dispatchers.IO) {
            engine.domainProfiles().map { p ->
                dev.entangle.app.domain.DomainProfile(
                    id = p.id,
                    name = p.name,
                    description = p.description,
                    defaultCategories =
                        p.defaultCategories.map { c ->
                            dev.entangle.app.domain
                                .DomainCategoryTemplate(c.name, c.keywords)
                        },
                    relationshipVocab = p.relationshipVocab,
                    searchLensDefault = p.searchLensDefault,
                    isActive = p.isActive,
                    isBuiltin = p.isBuiltin,
                )
            }
        }

    suspend fun applyDomainProfile(profileId: String) =
        withContext(Dispatchers.IO) {
            engine.applyDomainProfile(profileId)
        }

    suspend fun createDomainProfile(
        id: String,
        name: String,
        description: String,
        categories: List<dev.entangle.app.domain.DomainCategoryTemplate>,
        relationshipVocab: List<String>,
    ): dev.entangle.app.domain.DomainProfile =
        withContext(Dispatchers.IO) {
            val created =
                engine.createDomainProfile(
                    id = id,
                    name = name,
                    description = description,
                    categories =
                        categories.map {
                            uniffi.entangle_android.DomainCategoryTemplateRecord(it.name, it.keywords)
                        },
                    relationshipVocab = relationshipVocab,
                )
            dev.entangle.app.domain.DomainProfile(
                id = created.id,
                name = created.name,
                description = created.description,
                defaultCategories =
                    created.defaultCategories.map { c ->
                        dev.entangle.app.domain
                            .DomainCategoryTemplate(c.name, c.keywords)
                    },
                relationshipVocab = created.relationshipVocab,
                searchLensDefault = created.searchLensDefault,
                isActive = created.isActive,
                isBuiltin = created.isBuiltin,
            )
        }

    suspend fun knowledgeScopes(): List<dev.entangle.app.domain.KnowledgeScope> =
        withContext(Dispatchers.IO) {
            engine.knowledgeScopes().map {
                dev.entangle.app.domain.KnowledgeScope(
                    id = it.id,
                    domainId = it.domainId,
                    name = it.name,
                    scopeType = it.scopeType,
                    parentId = it.parentId,
                )
            }
        }

    suspend fun searchWithLens(
        query: String,
        lens: dev.entangle.app.domain.SearchLens,
        scopeId: String? = null,
        limit: Int = 12,
    ): dev.entangle.app.domain.MultiLensSearchResult =
        withContext(Dispatchers.IO) {
            val res = engine.searchWithLens(query, lens.key, scopeId, limit.toUInt())
            dev.entangle.app.domain.MultiLensSearchResult(
                lens = lens,
                query = res.query,
                occurrences = res.occurrences.map(PassageRecord::toDomain),
                conceptMatches = res.conceptMatches.map(ConceptRecord::toDomain),
                semanticAssertions = res.semanticAssertions.map(uniffi.entangle_android.SemanticAssertionRecord::toDomain),
            )
        }

    suspend fun pendingReviewAssertions(limit: Int = 50): List<dev.entangle.app.domain.SemanticAssertion> =
        withContext(Dispatchers.IO) {
            engine.pendingReviewAssertions(limit.toUInt()).map(uniffi.entangle_android.SemanticAssertionRecord::toDomain)
        }

    suspend fun reviewAssertion(
        assertionId: String,
        decision: String,
        notes: String = "",
    ) = withContext(Dispatchers.IO) {
        engine.reviewAssertion(assertionId, decision, notes)
    }
}

data class LocalModelInfo(
    val name: String,
    val path: String,
    val sizeBytes: Long,
)

private fun ConceptRecord.toDomain() = KnowledgeConcept(id, label, mentionCount.toInt())

private fun GraphEdgeSummaryRecord.toDomain(concepts: Map<String, KnowledgeConcept>) =
    KnowledgeRelationship(
        relationshipId,
        concepts.getValue(sourceConceptId),
        concepts.getValue(targetConceptId),
        relationshipType,
        evidenceCount.toInt(),
        hasConflict,
    )

private fun uniffi.entangle_android.SemanticAssertionRecord.toDomain() =
    dev.entangle.app.domain.SemanticAssertion(
        id = id,
        subjectId = subjectId,
        subjectLabel = subjectLabel,
        predicate = predicate,
        objectId = objectId,
        objectLabel = objectLabel,
        modality = modality,
        negated = negated,
        reviewStatus = reviewStatus,
        provenance = provenance,
        confidence = confidence,
        claimSummary = claimSummary,
        documentId = documentId,
        documentTitle = documentTitle,
        passageId = passageId,
        pageNumber = pageNumber?.toInt(),
        excerptQuote = excerptQuote,
    )

private fun PassageRecord.toDomain() =
    SourcePassage(
        id,
        documentId,
        documentTitle,
        editionId,
        section,
        pageNumber?.toInt(),
        ordinal.toInt(),
        text,
        startOffset?.toInt(),
        endOffset?.toInt(),
        extractionMethod,
        processingVersion,
    )
