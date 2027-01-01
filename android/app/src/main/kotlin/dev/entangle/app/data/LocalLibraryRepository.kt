package dev.entangle.app.data

import android.content.Context
import android.graphics.Bitmap
import android.net.Uri
import android.os.Build
import android.os.ParcelFileDescriptor
import android.os.SystemClock
import android.provider.OpenableColumns
import androidx.work.WorkManager
import dev.entangle.app.domain.AssistantAnswer
import dev.entangle.app.domain.BibliographicReference
import dev.entangle.app.domain.CacheBudgetOption
import dev.entangle.app.domain.CitationEvidence
import dev.entangle.app.domain.CloudSettingsSummary
import dev.entangle.app.domain.ConceptEquivalence
import dev.entangle.app.domain.ConceptIdentity
import dev.entangle.app.domain.ConnectionFeedback
import dev.entangle.app.domain.ContextualReference
import dev.entangle.app.domain.DocumentFormats
import dev.entangle.app.domain.DocumentIdentifier
import dev.entangle.app.domain.DocumentIngestionProcessor
import dev.entangle.app.domain.DocumentIngestionProgress
import dev.entangle.app.domain.DocumentRepository
import dev.entangle.app.domain.DocumentSection
import dev.entangle.app.domain.GroupedReferences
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
import dev.entangle.app.domain.RemoteCatalogEntry
import dev.entangle.app.domain.ResearchTrail
import dev.entangle.app.domain.ResearchTrailStep
import dev.entangle.app.domain.RetrievalWeights
import dev.entangle.app.domain.ScoreBreakdown
import dev.entangle.app.domain.SourceLocation
import dev.entangle.app.domain.SourcePassage
import dev.entangle.app.domain.TerminologyMapping
import dev.entangle.app.domain.formatBinarySize
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import uniffi.entangle_android.AnnotationRecord
import uniffi.entangle_android.BibliographicReferenceRecord
import uniffi.entangle_android.ConceptEquivalenceRecord
import uniffi.entangle_android.ConceptIdentityRecord
import uniffi.entangle_android.ConceptRecord
import uniffi.entangle_android.DocumentIdentifierRecord
import uniffi.entangle_android.DocumentRecord
import uniffi.entangle_android.Engine
import uniffi.entangle_android.EngineStatus
import uniffi.entangle_android.GraphEdgeSummaryRecord
import uniffi.entangle_android.GroupedReferencesRecord
import uniffi.entangle_android.PassageRecord
import uniffi.entangle_android.ReaderAssertionInput
import uniffi.entangle_android.ReferenceRecord
import uniffi.entangle_android.ResearchTrailRecord
import uniffi.entangle_android.ResearchTrailStepRecord
import uniffi.entangle_android.RetrievalWeightsRecord
import uniffi.entangle_android.ScoreBreakdownRecord
import uniffi.entangle_android.SemanticProgressRecord
import uniffi.entangle_android.TerminologyMappingRecord
import uniffi.entangle_android.VaultRestoreReportRecord
import uniffi.entangle_android.generateLocalAnswer
import uniffi.entangle_android.validateLocalModel
import java.io.File
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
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

    private val databasePath by lazy {
        val directory = File(context.noBackupFilesDir, "knowledge").apply { mkdirs() }
        File(directory, "library.sqlite").absolutePath
    }
    private val engine: Engine by lazy { sharedEngine(databasePath) }

    private val recoveryFile by lazy { LibraryRecoveryFile(engine, context.cacheDir) }

    internal val cloudPreferences: CloudPreferences by lazy { CloudPreferences(context) }

    internal val coverCache: DocumentCoverCache by lazy {
        DocumentCoverCache(File(context.noBackupFilesDir, "covers"))
    }

    internal val rangeBlockCache: DiskBlockRangeCache by lazy {
        File(context.cacheDir, "range_blocks").takeIf { it.exists() }?.deleteRecursively()
        File(context.cacheDir, "range_blocks_v2").takeIf { it.exists() }?.deleteRecursively()
        File(context.cacheDir, "range_blocks_v3").takeIf { it.exists() }?.deleteRecursively()
        DiskBlockRangeCache(File(context.cacheDir, "range_blocks_v4"))
    }

    internal val cloudCoordinator: CloudLifecycleCoordinator by lazy {
        CloudLifecycleCoordinator(
            context = context,
            engine = engine,
            sourceStorage = sourceStorage,
            coverCache = coverCache,
            rangeCache = rangeBlockCache,
            preferences = cloudPreferences,
        )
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

    internal suspend fun pdfMetadata(documentId: String): ExtractedBookMetadata? =
        withContext(Dispatchers.IO) {
            runCatching {
                val metadata = engine.pdfDocumentMetadata(documentId)
                val authors =
                    metadata.author
                        ?.split(';', ',', '&')
                        ?.map(String::trim)
                        ?.filter { it.isNotBlank() }
                        .orEmpty()
                val subjects =
                    metadata.subject
                        ?.split(';')
                        ?.map(String::trim)
                        ?.filter { it.isNotBlank() }
                        .orEmpty()
                val keywords =
                    metadata.keywords
                        ?.split(';', ',')
                        ?.map(String::trim)
                        ?.filter { it.isNotBlank() }
                        .orEmpty()
                ExtractedBookMetadata(
                    title = metadata.title?.trim().orEmpty(),
                    authors = authors,
                    subjects = (subjects + keywords).distinct(),
                    isbn =
                        listOf(metadata.subject, metadata.keywords, metadata.title)
                            .filterNotNull()
                            .firstNotNullOfOrNull(BookMetadataExtractor::normalizeIsbn),
                )
            }.getOrNull()
        }

    suspend fun setCatalogCategory(
        documentId: String,
        categoryId: String?,
    ): Boolean =
        withContext(Dispatchers.IO) {
            engine.setCatalogCategory(documentId, categoryId)
        }

    suspend fun resolveOrCreateCategory(name: String): LibraryCategory =
        withContext(Dispatchers.IO) {
            categoryMutex.withLock {
                val trimmed = name.trim().take(80)
                require(trimmed.isNotEmpty()) { "Category name cannot be blank" }
                val existing =
                    engine.categories().find { it.name.equals(trimmed, ignoreCase = true) }
                if (existing != null) {
                    LibraryCategory(existing.id, existing.name)
                } else {
                    val id = UUID.randomUUID().toString()
                    engine.createCategory(id, trimmed)
                    LibraryCategory(id, trimmed)
                }
            }
        }

    suspend fun markOpened(id: String) = withContext(Dispatchers.IO) { engine.markOpened(id) }

    suspend fun setDocumentProgressFraction(
        id: String,
        fraction: Double,
    ) = withContext(Dispatchers.IO) {
        if (fraction.isFinite()) {
            engine.setDocumentProgressFraction(id, fraction.coerceIn(0.0, 1.0))
        }
    }

    suspend fun updateDocumentDetails(
        documentId: String,
        update: dev.entangle.app.domain.DocumentDetailsUpdate,
    ) = withContext(Dispatchers.IO) {
        engine.updateDocumentDetails(
            documentId,
            uniffi.entangle_android.DocumentDetailsUpdateRecord(
                title = update.title,
                author = update.author,
                seriesName = update.seriesName,
                seriesIndex = update.seriesIndex,
                clearSeriesIndex = update.clearSeriesIndex,
                description = update.description,
                readingStatus = update.readingStatus,
                rating = update.rating?.toUInt(),
                clearRating = update.clearRating,
            ),
        )
    }

    suspend fun setCatalogAuthor(
        documentId: String,
        author: String,
    ): Boolean =
        withContext(Dispatchers.IO) {
            if (author.isBlank()) return@withContext false
            engine.setCatalogAuthor(documentId, author.trim())
        }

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
            ranked.map(ReferenceRecord::toDomain)
        }

    suspend fun setSemanticRetrievalMode(
        mode: String,
        candidatePoolSize: Int = 500,
    ) = withContext(Dispatchers.IO) {
        val mapped =
            when (mode.trim().uppercase()) {
                "HYBRID_BINARY_INT8" -> uniffi.entangle_android.SemanticRetrievalModeRecord.HYBRID_BINARY_INT8
                "INT8_EXACT" -> uniffi.entangle_android.SemanticRetrievalModeRecord.INT8_EXACT
                "BINARY_ONLY" -> uniffi.entangle_android.SemanticRetrievalModeRecord.BINARY_ONLY
                else -> uniffi.entangle_android.SemanticRetrievalModeRecord.FP32_EXACT
            }
        engine.setSemanticRetrievalMode(mapped, candidatePoolSize.coerceAtLeast(1).toUInt())
    }

    suspend fun validateHybridSemanticIndex(): uniffi.entangle_android.HybridIndexStatusRecord? =
        withContext(Dispatchers.IO) { engine.validateHybridSemanticIndex() }

    override suspend fun groupedPassageRelations(
        id: String,
        otherBooksOnly: Boolean,
        limitPerGroup: Int,
    ): GroupedReferences =
        withContext(Dispatchers.IO) {
            engine.groupedPassageRelations(id, otherBooksOnly, limitPerGroup.coerceAtLeast(1).toUInt()).toDomain()
        }

    override suspend fun groupedPassageRelationsProfiled(
        id: String,
        otherBooksOnly: Boolean,
        limitPerGroup: Int,
    ): dev.entangle.app.domain.GroupedRetrievalOutcome =
        withContext(Dispatchers.IO) {
            val res = engine.groupedPassageRelationsProfiled(id, otherBooksOnly, limitPerGroup.coerceAtLeast(1).toUInt())
            val p = res.profile
            val channelDurations =
                mapOf(
                    "TYPED_ASSERTION" to p.typedRelationshipsMs,
                    "CONCEPT_MATCH" to p.sameConceptMs,
                    "SEMANTIC_SIMILARITY" to p.denseSemanticMs,
                    "SHARED_PHRASE" to p.wordingPhraseMs,
                    "LEXICAL_BM25" to p.bm25Ms,
                    "BIBLIOGRAPHIC" to p.bibliographicMs,
                )
            dev.entangle.app.domain.GroupedRetrievalOutcome(
                grouped = res.references.toDomain(),
                profile =
                    dev.entangle.app.domain.RetrievalTelemetryProfile(
                        totalMs = p.totalMs,
                        binaryScanMs = p.binaryScanMs,
                        int8RerankMs = p.int8RerankMs,
                        denseSemanticMs = p.denseSemanticMs,
                        candidatePoolSize = p.candidatePoolSize.toInt(),
                        binaryCandidateCount = p.binaryCandidateCount.toInt(),
                        semanticCandidateCount = p.semanticCandidateCount.toInt(),
                        semanticMode = p.semanticMode,
                        usedHybridIndex = p.usedHybridIndex,
                        cacheHit = p.cacheHit,
                        channelDurationsMs = channelDurations,
                    ),
            )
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
            engine.documents().map(DocumentRecord::toDomain)
        }

    suspend fun importDocument(
        uri: Uri,
        skipIndexing: Boolean = false,
    ): LibraryDocument = importDocumentWithName(uri, null, skipIndexing)

    suspend fun importDocumentWithName(
        uri: Uri,
        overrideTitle: String? = null,
        skipIndexing: Boolean = false,
    ): LibraryDocument =
        withContext(Dispatchers.IO) {
            val resolver = context.contentResolver
            val title =
                overrideTitle?.takeIf { it.isNotBlank() }
                    ?: resolver
                        .query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)
                        ?.use { cursor ->
                            if (cursor.moveToFirst()) cursor.getString(0) else null
                        }?.takeIf { it.isNotBlank() } ?: "Imported document"
            val mediaType = documentTypeForName(title) ?: resolver.getType(uri) ?: "application/octet-stream"
            require(mediaType in supportedTypes) { "Choose a PDF, EPUB, CBZ manga, HTML, FB2, text, Markdown, or DOCX document." }
            val id = UUID.randomUUID().toString()
            try {
                val input = resolver.openInputStream(uri) ?: error("The document provider could not open this file.")
                val stored = input.use { sourceStorage.storeWithDigest(id, it) }
                val readOnly = skipIndexing || mediaType in readOnlyByDefaultTypes
                engine.registerLibraryDocument(id, title, stored.file.absolutePath, mediaType, readOnly)
                engine.setDocumentSource(
                    documentId = id,
                    sourceProvider = "local",
                    sourceLocator = null,
                    remoteEtag = null,
                    contentHash = stored.sha256Hex,
                    fileSizeBytes = stored.byteCount.toULong(),
                )
                val doc =
                    LibraryDocument(
                        id = id,
                        title = title,
                        localPath = stored.file.absolutePath,
                        mediaType = mediaType,
                        ingestionState = if (readOnly) "ready" else "pending",
                        contentHash = stored.sha256Hex,
                        fileSizeBytes = stored.byteCount,
                        cachedLocally = true,
                    )
                cloudCoordinator.ensureCoverThumbnail(doc)
                doc
            } catch (error: Exception) {
                sourceStorage.remove(id)
                coverCache.remove(id)
                throw error
            }
        }

    suspend fun importLocalFile(
        title: String,
        sourceFile: File,
        mediaType: String,
        skipIndexing: Boolean = true,
    ): LibraryDocument =
        withContext(Dispatchers.IO) {
            val id = UUID.randomUUID().toString()
            try {
                val stored = sourceFile.inputStream().use { sourceStorage.storeWithDigest(id, it) }
                val readOnly = skipIndexing || mediaType in readOnlyByDefaultTypes
                engine.registerLibraryDocument(id, title, stored.file.absolutePath, mediaType, readOnly)
                engine.setDocumentSource(
                    documentId = id,
                    sourceProvider = "local",
                    sourceLocator = null,
                    remoteEtag = null,
                    contentHash = stored.sha256Hex,
                    fileSizeBytes = stored.byteCount.toULong(),
                )
                val doc =
                    LibraryDocument(
                        id = id,
                        title = title,
                        localPath = stored.file.absolutePath,
                        mediaType = mediaType,
                        ingestionState = if (skipIndexing || mediaType in readOnlyByDefaultTypes) "ready" else "pending",
                        contentHash = stored.sha256Hex,
                        fileSizeBytes = stored.byteCount,
                        cachedLocally = true,
                    )
                cloudCoordinator.ensureCoverThumbnail(doc)
                doc
            } catch (error: Exception) {
                sourceStorage.remove(id)
                coverCache.remove(id)
                throw error
            }
        }

    suspend fun enableIndexing(documentId: String) =
        withContext(Dispatchers.IO) {
            engine.enableDocumentIndexing(documentId)
        }

    suspend fun temporaryCacheBytes(): Long =
        withContext(Dispatchers.IO) {
            directoryBytes(context.cacheDir)
        }

    suspend fun clearTemporaryCache(): Long =
        withContext(Dispatchers.IO) {
            context.cacheDir.listFiles()?.forEach { child ->
                child.deleteRecursively()
            }
            directoryBytes(context.cacheDir)
        }

    private fun directoryBytes(dir: File): Long = dir.walkTopDown().filter { it.isFile }.sumOf { it.length() }

    override suspend fun savePosition(
        documentId: String,
        pageIndex: Int,
        scrollOffset: Int,
    ) = withContext(Dispatchers.IO) {
        require(pageIndex >= 0 && scrollOffset >= 0)
        engine.savePosition(documentId, pageIndex.toUInt(), scrollOffset.toUInt())
    }

    override suspend fun processDocument(id: String): DocumentIngestionProgress = processWithEngine(engine, id)

    internal fun openDriveIndexWriter(): Engine = Engine.open(databasePath)

    internal suspend fun processWithEngine(
        writer: Engine,
        id: String,
    ): DocumentIngestionProgress =
        withContext(Dispatchers.IO) {
            ingestionMutex.withLock {
                val cursor = if (Build.VERSION.SDK_INT >= 35) writer.pdfExtractionCursor(id) else null
                val progress =
                    if (Build.VERSION.SDK_INT >= 35 && cursor != null) {
                        stagePdfText(writer, id, cursor)
                    } else {
                        writer.processLibraryDocument(id, 64u)
                    }
                DocumentIngestionProgress(progress.state, progress.processed.toInt(), progress.total.toInt(), progress.error)
            }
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

    suspend fun findDocument(id: String): LibraryDocument? = withContext(Dispatchers.IO) { engine.findDocument(id)?.toDomain() }

    suspend fun indexedPdfPageCount(id: String): Int = withContext(Dispatchers.IO) { engine.indexedPdfPageCount(id).toInt() }

    suspend fun passageRange(
        id: String,
        firstOrdinal: Int,
        count: Int,
    ): List<SourcePassage> =
        withContext(Dispatchers.IO) { engine.passageRange(id, firstOrdinal.toUInt(), count.toUInt()).map { it.toDomain() } }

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
            engine.referencesFor(conceptId, sourceDocumentId, 40u).map(ReferenceRecord::toDomain)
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
        excludeCoOccurrence: Boolean = false,
    ): KnowledgeNeighborhood =
        withContext(Dispatchers.IO) {
            val overview =
                engine.graphOverviewFiltered(
                    conceptId,
                    depth.toUInt(),
                    listOfNotNull(relation?.name),
                    provenance,
                    excludeCoOccurrence,
                    16u,
                )
            val concepts = overview.nodes.map { it.concept.toDomain() }
            val byId = concepts.associateBy { it.id }
            KnowledgeNeighborhood(concepts, overview.edges.map { it.toDomain(byId) }, overview.truncated)
        }

    suspend fun knowledgePath(
        originId: String,
        targetId: String,
        relation: KnowledgeRelation?,
        excludeCoOccurrence: Boolean = false,
    ): KnowledgePath? =
        withContext(Dispatchers.IO) {
            val path = engine.graphPathOverviewFiltered(originId, targetId, listOfNotNull(relation?.name), excludeCoOccurrence)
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

    suspend fun allAnnotations(): List<dev.entangle.app.domain.LibraryAnnotation> =
        withContext(Dispatchers.IO) {
            engine.allAnnotations().map { item ->
                val a = item.annotation
                dev.entangle.app.domain.LibraryAnnotation(
                    annotation =
                        ReaderAnnotation(
                            a.id,
                            a.documentId,
                            a.passageId,
                            a.pageIndex.toInt(),
                            a.kind,
                            a.quote,
                            a.note,
                            a.color,
                            a.createdAt,
                        ),
                    documentTitle = item.documentTitle,
                    author = item.author,
                    mediaType = item.mediaType,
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
            coverCache.remove(document.id)
            rangeBlockCache.clearDocument(document.id)
        }

    fun cloudSettingsSummary(): CloudSettingsSummary = cloudPreferences.summary()

    suspend fun updateCloudLifecycleOptions(
        cacheBudget: CacheBudgetOption,
        autoEvict: Boolean,
        remoteStreaming: Boolean,
    ): CloudSettingsSummary =
        withContext(Dispatchers.IO) {
            cloudPreferences.saveLifecycleOptions(cacheBudget, autoEvict, remoteStreaming)
            cloudCoordinator.evictLruCacheIfNeeded()
            cloudPreferences.summary()
        }

    fun localPdfCacheBytes(): Long =
        ((sourceStorage as? PrivateDocumentSourceStorage)?.totalStoredBytes() ?: 0L) + rangeBlockCache.totalBytes()

    fun libraryIndexBytes(): Long {
        val dir = File(context.noBackupFilesDir, "knowledge")
        return dir.listFiles()?.filter { it.isFile && it.name.startsWith("library.sqlite") }?.sumOf { it.length() } ?: 0
    }

    fun coreAppBytes(): Long =
        (listOf(context.applicationInfo.sourceDir) + context.applicationInfo.splitSourceDirs.orEmpty()).sumOf { File(it).length() }

    fun optionalModelBytes(): Long =
        directoryBytes(File(context.noBackupFilesDir, "models")) +
            directoryBytes(File(context.noBackupFilesDir, "knowledge/library.semantic-models")) +
            directoryBytes(File(context.noBackupFilesDir, "tts_models"))

    suspend fun loadCoverThumbnail(document: LibraryDocument): Bitmap? =
        withContext(Dispatchers.IO) {
            coverCache.load(document.id)?.let { return@withContext it }
            if (File(document.localPath).isFile) {
                cloudCoordinator.ensureCoverThumbnail(document)
                return@withContext coverCache.load(document.id)
            }
            null
        }

    suspend fun openPdfDescriptor(document: LibraryDocument): ParcelFileDescriptor =
        withContext(Dispatchers.IO) {
            cloudCoordinator.openSeekablePdfDescriptor(document)
        }

    private val readerPdfSessions = ReaderPdfSessions()

    fun closeReaderPdfSessions() = readerPdfSessions.close()

    suspend fun loadCloudPreviewWithFallback(
        document: LibraryDocument,
        pageIndex: Int,
        targetWidth: Int = 1800,
        allowDownload: Boolean = true,
        onDownload: () -> Unit = {},
    ): DocumentPreview =
        withContext(Dispatchers.IO) {
            if (document.mediaType != "application/pdf") {
                return@withContext loadDocumentPreview(document, pageIndex, targetWidth)
            }
            val local = cloudCoordinator.cachedSource(document)
            val remote = local == null && document.isAvailableRemotely

            suspend fun render(
                book: LibraryDocument,
                path: File? = cloudCoordinator.cachedSource(book),
            ): DocumentPreview =
                PdfRendererGate.withReaderPriority {
                    val account = if (path == null) cloudPreferences.accountEmail else null
                    val key = "${book.id}|${book.remoteEtag}|${path?.absolutePath}|$account"
                    readerPdfSessions.render(key, pageIndex, targetWidth, if (path == null) 5_000L else 0L) { deadline ->
                        cloudCoordinator.openSeekablePdfDescriptor(book, deadline)
                    }
                }

            try {
                render(document, local)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                if (!allowDownload || !remote || error is DriveAuthorizationException) throw error
                onDownload()
                render(cloudCoordinator.hydrateToLocalCache(document))
            }
        }

    suspend fun uploadDocumentToDrive(
        document: LibraryDocument,
        evictAfterUpload: Boolean,
    ): LibraryDocument = cloudCoordinator.uploadDocument(document, evictAfterUpload)

    suspend fun offloadLocalDocument(document: LibraryDocument): LibraryDocument = cloudCoordinator.offloadLocalCopy(document)

    suspend fun evictLruCache(activeDocumentId: String? = null): Int = cloudCoordinator.evictLruCacheIfNeeded(activeDocumentId)

    internal fun protectReaderOriginals(ids: Set<String>) {
        CloudLifecycleCoordinator.activeReaderIds = ids
    }

    internal fun migrateCloudPreferences() {
        cloudPreferences.removeObsoleteDriveCredentials()
        WorkManager.getInstance(context).cancelUniqueWork("entangle-drive-backup")
    }

    internal suspend fun startDriveAuthorization(
        pickBooks: Boolean,
        switchAccount: Boolean,
    ) = cloudCoordinator.googleDrive.authorization.start(pickBooks, switchAccount)

    internal fun readDriveAuthorization(data: android.content.Intent?) = cloudCoordinator.googleDrive.authorization.readResult(data)

    internal suspend fun finishDriveAuthorization(
        result: com.google.android.gms.auth.api.identity.AuthorizationResult,
        pickBooks: Boolean,
        switchAccount: Boolean,
    ): String {
        val drive = cloudCoordinator.googleDrive
        val token = drive.authorization.grantedToken(result)
        val email = drive.accountEmail(token)
        val previous = cloudPreferences.accountEmail
        if (previous != null && !switchAccount && !email.equals(previous, ignoreCase = true)) {
            throw DriveAuthorizationException("Select Switch account in Settings to use a different Google account.")
        }
        drive.authorization.acceptAccount(email, token)
        if (!pickBooks) return "Connected Google Drive ($email)."

        val selection = pickedDriveIds(result.tokenResponseParams?.getString("picked_file_ids"))
        if (selection.isEmpty()) return "No Drive books were selected."
        val queued = DriveImportWorker.enqueue(context, selection, email)
        val count = "$queued Drive item${if (queued == 1) "" else "s"} queued."
        val existing = if (selection.size > queued) " ${selection.size - queued} already queued." else ""
        return "$count$existing Folders include only books already shared with Entangle."
    }

    internal suspend fun syncDriveChanges(): Int {
        val email = cloudPreferences.accountEmail ?: throw DriveAuthorizationException("Connect Google Drive first.")
        val drive = cloudCoordinator.googleDrive
        val current = documents().filter { it.sourceProvider == "google_drive" }.associateBy { it.sourceLocator }
        val start = cloudPreferences.driveChangeToken()

        suspend fun initial(): GoogleDriveClient.Changes {
            val token = drive.initialChangeToken()
            return GoogleDriveClient.Changes(drive.listFiles(), token)
        }
        val page =
            if (start == null) {
                initial()
            } else {
                try {
                    drive.changesSince(start)
                } catch (error: GoogleDriveClient.DriveHttpException) {
                    if (error.status != 410) throw error
                    initial()
                }
            }
        val changed =
            page.entries.filter { entry ->
                val book = current[entry.locator] ?: return@filter false
                val revisionChanged = !entry.matchesDriveEdition(book.remoteEtag)
                val titleChanged = book.title != entry.name
                if (revisionChanged || titleChanged) {
                    dev.entangle.app.telemetry.EntangleTelemetry.clientOrNull()?.onDriveRevisionDetected(
                        driveFileId = entry.locator,
                        documentId = book.id,
                        changeType = if (revisionChanged) "revision_changed" else "metadata_updated",
                        previousRevisionHash = book.remoteEtag,
                        newRevisionHash = entry.etag,
                    )
                    true
                } else {
                    false
                }
            }
        val count = DriveImportWorker.enqueue(context, changed.map { it.locator }, email)
        cloudPreferences.saveDriveChangeToken(email, page.nextToken)
        return count
    }

    private fun RemoteCatalogEntry.bookMediaType(): String? = documentTypeForName(name) ?: mimeType?.takeIf { it in supportedTypes }

    internal suspend fun importDriveFile(
        fileId: String,
        account: String,
        onProgress: (String, Long, Long) -> Unit,
    ): LibraryDocument? {
        val drive = cloudCoordinator.googleDrive
        val entry =
            drive.head(fileId) ?: throw java.io.FileNotFoundException(
                "A selected Drive original has been removed or is no longer shared.",
            )
        if (cloudPreferences.accountEmail != account) throw DriveAuthorizationException("The Google Drive account changed.")
        if (entry.mimeType == GoogleDriveClient.FOLDER_MIME) {
            val children = drive.folderChildren(fileId).filter { it.bookMediaType() != null }
            if (children.isEmpty()) {
                throw java.io.FileNotFoundException(
                    "No authorized books were found in ${entry.name}. Select the books themselves in Google Drive.",
                )
            }
            DriveImportWorker.enqueue(context, children.map { it.locator }, account)
            return null
        }
        val type = entry.bookMediaType() ?: throw IllegalArgumentException("Unsupported Drive book: ${entry.name}")
        onProgress(entry.name, 0, entry.sizeBytes)
        return cloudCoordinator.registerDriveBook(entry, type) { received, size -> onProgress(entry.name, received, size) }
    }

    internal fun pinnedDocuments(): Set<String> = cloudPreferences.pinnedDocuments()

    internal suspend fun pinRemoteDocument(
        document: LibraryDocument,
        pin: Boolean,
    ): LibraryDocument = cloudCoordinator.pinRemoteDocument(document, pin)

    internal suspend fun disconnectGoogleDrive(): Boolean = cloudCoordinator.googleDrive.authorization.disconnect()

    suspend fun exportEncryptedVaultToUri(
        uri: Uri,
        code: String,
    ) = withContext(Dispatchers.IO) {
        require(LibraryRecoveryFile.isRecoveryCode(code)) { "Enter a valid Entangle recovery code." }
        val out = context.contentResolver.openOutputStream(uri, "wt") ?: error("Could not open the recovery file.")
        out.use { recoveryFile.export(it, code) }
    }

    suspend fun importEncryptedVaultFromUri(
        uri: Uri,
        code: String,
    ): VaultRestoreReportRecord =
        withContext(Dispatchers.IO) {
            val source = context.contentResolver.openInputStream(uri) ?: error("Could not open the recovery file.")
            source.buffered().use {
                it.mark(4)
                val v2 = it.read() == 'E'.code && it.read() == 'T'.code && it.read() == 'G'.code && it.read() == '2'.code
                it.reset()
                if (v2) return@withContext recoveryFile.import(it, code)
                // Older portable recovery files merge their records through the existing Rust import.
                val json = CloudVaultCrypto.decryptJson(it.readBytes(), code)
                val cachePrefix = sourceStorage.fileFor("placeholder").parentFile?.absolutePath ?: context.noBackupFilesDir.absolutePath
                engine.importUserVaultJson(json, cachePrefix)
            }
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
                    "No saved passage supports this question yet. Try a term used in your sources, or wait for book preparation to finish.",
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
                    val model = requireNotNull(modelInfo()) { "Add an offline AI pack before using local inference." }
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
                val source = context.contentResolver.openInputStream(uri) ?: error("Could not open the model file.")
                source.use { input ->
                    partial.outputStream().use { output ->
                        val bytes = ByteArray(64 * 1024)
                        var total = 0L
                        while (true) {
                            currentCoroutineContext().ensureActive()
                            val count = input.read(bytes)
                            if (count < 0) break
                            total += count
                            require(total <= 512L * 1024 * 1024) {
                                "Choose a quantized GGUF below ${formatBinarySize(512L * 1024 * 1024)} for this device's memory budget."
                            }
                            output.write(bytes, 0, count)
                        }
                    }
                }
                partial.inputStream().use { input ->
                    val header = ByteArray(4)
                    require(
                        input.read(header) == 4 && String(header, Charsets.US_ASCII) == "GGUF",
                    ) { "Choose a valid offline AI pack." }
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
        private val ingestionMutex = Mutex()
        private val categoryMutex = Mutex()
        private val semanticControls = Mutex()
        private const val SEMANTIC_THREADS = 3
        private const val MAX_EMBEDDING_ARCHIVE_BYTES = 192L * 1024 * 1024

        private val engineCache = ConcurrentHashMap<String, Engine>()

        internal fun sharedEngine(dbPath: String): Engine =
            engineCache[dbPath] ?: synchronized(engineCache) {
                engineCache.getOrPut(dbPath) { Engine.open(dbPath) }
            }

        val readOnlyByDefaultTypes =
            setOf(
                "application/vnd.comicbook+zip",
                "application/x-cbz",
                "text/html",
                "application/xhtml+xml",
            )
        val supportedTypes = DocumentFormats.supportedTypes

        fun documentTypeForName(name: String): String? = DocumentFormats.mediaTypeFor(name)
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

    suspend fun importTerminologyUri(uri: Uri): Int =
        withContext(Dispatchers.IO) {
            val text =
                context.contentResolver
                    .openInputStream(uri)
                    ?.bufferedReader()
                    ?.use { it.readText() }
                    ?: error("Unable to open terminology glossary file.")
            val trimmed = text.trimStart()
            val count =
                if (trimmed.startsWith("[") || trimmed.startsWith("{")) {
                    engine.importTerminologyJson(text)
                } else {
                    engine.importTerminologyTsv(text)
                }
            count.toInt()
        }

    suspend fun terminologyEntryCount(): Int =
        withContext(Dispatchers.IO) {
            engine.terminologyEntryCount().toInt()
        }

    suspend fun conceptIdentity(conceptId: String): ConceptIdentity =
        withContext(Dispatchers.IO) {
            engine.conceptIdentity(conceptId).toDomain()
        }

    suspend fun linkConceptEquivalence(
        sourceConceptId: String,
        targetConceptId: String,
        relationKind: String = "EXACT",
        provenance: String = "reader",
        evidenceNote: String = "",
    ) = withContext(Dispatchers.IO) {
        engine.linkConceptEquivalence(sourceConceptId, targetConceptId, relationKind, provenance, evidenceNote)
    }

    suspend fun documentIdentifiers(documentId: String): List<DocumentIdentifier> =
        withContext(Dispatchers.IO) {
            engine.documentIdentifiers(documentId).map(DocumentIdentifierRecord::toDomain)
        }

    suspend fun documentBibliographicReferences(documentId: String): List<BibliographicReference> =
        withContext(Dispatchers.IO) {
            engine.documentBibliographicReferences(documentId).map(BibliographicReferenceRecord::toDomain)
        }

    suspend fun importBibliography(
        documentId: String,
        rawBibliography: String,
    ): Int =
        withContext(Dispatchers.IO) {
            engine.importBibliography(documentId, rawBibliography).toInt()
        }

    suspend fun semanticProgress(): SemanticProgressRecord = withContext(Dispatchers.IO) { engine.semanticProgress() }

    suspend fun ensureBundledSemanticModel() =
        withContext(Dispatchers.IO) {
            semanticControls.withLock {
                val current = engine.semanticProgress().model
                if (current?.filesAvailable == true) return@withLock
                val asset = "embeddings/all-MiniLM-L6-v2.zip"
                if (context.assets
                        .list("embeddings")
                        .orEmpty()
                        .none { it == asset.substringAfter('/') }
                ) {
                    return@withLock
                }
                val archive = File.createTempFile("embedding-", ".zip", context.cacheDir)
                try {
                    context.assets.open(asset).use { source -> archive.outputStream().use { source.copyTo(it) } }
                    val model = engine.installBundledSemanticModel(archive.absolutePath)
                    if (model != null && current == null) engine.setSemanticAutoIndex(model, true)
                } finally {
                    archive.delete()
                }
            }
            scheduleSemanticIndexIfNeeded(followUp = true)
        }

    suspend fun importSemanticModel(uri: Uri) =
        withContext(Dispatchers.IO) {
            val archive = File.createTempFile("embedding-", ".zip", context.cacheDir)
            try {
                val input = requireNotNull(context.contentResolver.openInputStream(uri)) { "Could not open the model ZIP" }
                input.use {
                    archive.outputStream().use { output ->
                        val buffer = ByteArray(64 * 1024)
                        var total = 0L
                        while (true) {
                            currentCoroutineContext().ensureActive()
                            val count = input.read(buffer)
                            if (count < 0) break
                            total += count
                            require(total <= MAX_EMBEDDING_ARCHIVE_BYTES) { "Model ZIP exceeds the 192 MiB package limit" }
                            output.write(buffer, 0, count)
                        }
                    }
                }
                semanticControls.withLock {
                    val old = engine.semanticProgress().model?.fingerprint
                    val selected = engine.importSemanticModel(archive.absolutePath)
                    if (old != null && old != selected) {
                        SemanticIndexWorker.cancel(context, old)
                        val progress = engine.semanticProgress()
                        if (progress.model?.autoIndex == true && progress.embeddedPassages < progress.totalPassages) {
                            SemanticIndexWorker.enqueue(context, selected, followUp = false, skipComplete = true)
                        }
                    }
                }
            } finally {
                archive.delete()
            }
        }

    suspend fun removeSemanticModel() =
        withContext(Dispatchers.IO) {
            semanticControls.withLock {
                val old = engine.semanticProgress().model?.fingerprint
                engine.removeSemanticModel()
                if (old != null) SemanticIndexWorker.cancel(context, old)
            }
        }

    suspend fun startSemanticIndex() =
        withContext(Dispatchers.IO) {
            semanticControls.withLock {
                val model = engine.semanticProgress().model ?: error("Add a Smart Search pack before preparing books")
                check(model.filesAvailable) { "Model files are missing. Import the bundle again." }
                if (engine.setSemanticAutoIndex(model.fingerprint, true)) {
                    SemanticIndexWorker.enqueue(context, model.fingerprint, followUp = false, skipComplete = false)
                }
            }
        }

    suspend fun pauseSemanticIndex() =
        withContext(Dispatchers.IO) {
            semanticControls.withLock {
                val model = engine.semanticProgress().model ?: return@withLock
                engine.setSemanticAutoIndex(model.fingerprint, false)
                SemanticIndexWorker.cancel(context, model.fingerprint)
            }
        }

    suspend fun scheduleSemanticIndexIfNeeded(followUp: Boolean) =
        withContext(Dispatchers.IO) {
            semanticControls.withLock {
                val progress = engine.semanticProgress()
                val model = progress.model ?: return@withLock
                if (model.autoIndex && model.lastError == null && progress.embeddedPassages < progress.totalPassages) {
                    SemanticIndexWorker.enqueue(context, model.fingerprint, followUp, skipComplete = true)
                }
            }
        }

    suspend fun recordSemanticIndexError(
        fingerprint: String,
        message: String,
    ) = withContext(Dispatchers.IO) { engine.setSemanticIndexError(fingerprint, message) }

    suspend fun runSemanticIndex(
        fingerprint: String,
        publish: suspend (SemanticProgressRecord) -> Unit,
    ) = withContext(Dispatchers.IO) {
        val index = engine.openSemanticIndex(fingerprint, SEMANTIC_THREADS.toUInt()) ?: return@withContext
        try {
            suspend fun publishSelectedModel() {
                val progress = engine.semanticProgress()
                if (progress.model?.fingerprint == fingerprint) publish(progress)
            }
            var lastUpdate = SystemClock.elapsedRealtime()
            while (true) {
                currentCoroutineContext().ensureActive()
                if (!index.advance()) break
                val now = SystemClock.elapsedRealtime()
                if (now - lastUpdate >= 1_500) {
                    publishSelectedModel()
                    lastUpdate = now
                }
            }
            publishSelectedModel()
        } finally {
            index.destroy()
        }
    }

    suspend fun retrievalWeights(profileKey: String = "default"): RetrievalWeights =
        withContext(Dispatchers.IO) {
            engine.retrievalWeights(profileKey).toDomain()
        }

    suspend fun setRetrievalWeights(weights: RetrievalWeights) =
        withContext(Dispatchers.IO) {
            engine.setRetrievalWeights(
                RetrievalWeightsRecord(
                    profileKey = weights.profileKey,
                    lexicalWeight = weights.lexicalWeight,
                    conceptWeight = weights.conceptWeight,
                    relationWeight = weights.relationWeight,
                    vectorWeight = weights.vectorWeight,
                ),
            )
        }

    suspend fun saveResearchTrail(
        id: String,
        title: String,
        steps: List<ResearchTrailStep>,
    ) = withContext(Dispatchers.IO) {
        engine.saveResearchTrail(
            id,
            title,
            steps.map {
                ResearchTrailStepRecord(
                    stepOrder = it.stepOrder.toUInt(),
                    stepKind = it.stepKind,
                    entityId = it.entityId,
                    title = it.title,
                    subtitle = it.subtitle,
                    note = it.note,
                )
            },
        )
    }

    suspend fun researchTrails(): List<ResearchTrail> =
        withContext(Dispatchers.IO) {
            engine.researchTrails().map(ResearchTrailRecord::toDomain)
        }

    suspend fun deleteResearchTrail(id: String) =
        withContext(Dispatchers.IO) {
            engine.deleteResearchTrail(id)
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
        conditionText = conditionText,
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

private fun ScoreBreakdownRecord.toDomain() =
    ScoreBreakdown(
        lexical = lexical,
        concept = concept,
        relation = relation,
        vector = vector,
        bibliographic = bibliographic,
    )

private fun ReferenceRecord.toDomain(): ContextualReference =
    ContextualReference(
        id = passage.id,
        documentTitle = passage.documentTitle,
        location =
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
        excerpt = passage.text,
        explanation = explanation,
        relationshipType = relationshipType,
        verificationStatus = verificationStatus,
        context = context.map(PassageRecord::toDomain),
        score = score,
        citations =
            evidence.map {
                CitationEvidence(
                    it.passage.toDomain(),
                    it.quote,
                    it.startOffset.toInt(),
                    it.endOffset.toInt(),
                    it.fromReadingPassage,
                )
            },
        feedback =
            when (feedback) {
                NativeConnectionFeedback.HELPFUL -> ConnectionFeedback.HELPFUL
                NativeConnectionFeedback.UNHELPFUL -> ConnectionFeedback.UNHELPFUL
                null -> null
            },
        discoveryChannel = discoveryChannel,
        epistemicStatus = epistemicStatus,
        conflictKind = conflictKind,
        modalityNote = modalityNote,
        scoreBreakdown = scoreBreakdown?.toDomain(),
    )

private fun GroupedReferencesRecord.toDomain() =
    GroupedReferences(
        sourcePassage = sourcePassage.toDomain(),
        sourceConcepts = sourceConcepts.map(ConceptRecord::toDomain),
        relatedRelationships = relatedRelationships.map(ReferenceRecord::toDomain),
        sameConcept = sameConcept.map(ReferenceRecord::toDomain),
        similarMeaning = similarMeaning.map(ReferenceRecord::toDomain),
        samePhrase = samePhrase.map(ReferenceRecord::toDomain),
        lexicalMatches = lexicalMatches.map(ReferenceRecord::toDomain),
        bibliographic = bibliographic.map(ReferenceRecord::toDomain),
    )

private fun TerminologyMappingRecord.toDomain() =
    TerminologyMapping(id, conceptId, system, code, preferredTerm, confidence, provenance, sourceDetail)

private fun ConceptEquivalenceRecord.toDomain() =
    ConceptEquivalence(
        id = id,
        sourceConceptId = sourceConceptId,
        targetConceptId = targetConceptId,
        targetLabel = targetLabel,
        relationKind = relationKind,
        confidence = confidence,
        provenance = provenance,
        evidenceNote = evidenceNote,
    )

private fun ConceptIdentityRecord.toDomain() =
    ConceptIdentity(
        concept = concept.toDomain(),
        aliases = aliases,
        terminologyMappings = terminologyMappings.map(TerminologyMappingRecord::toDomain),
        equivalences = equivalences.map(ConceptEquivalenceRecord::toDomain),
    )

private fun DocumentIdentifierRecord.toDomain() = DocumentIdentifier(id, documentId, idType, idValue, normalizedValue, source)

private fun BibliographicReferenceRecord.toDomain() =
    BibliographicReference(
        id = id,
        sourceDocumentId = sourceDocumentId,
        sourceDocumentTitle = sourceDocumentTitle,
        sourcePassageId = sourcePassageId,
        rawCitation = rawCitation,
        citedTitle = citedTitle,
        citedAuthors = citedAuthors,
        citedYear = citedYear,
        citedDoi = citedDoi,
        citedPmid = citedPmid,
        citedIsbn = citedIsbn,
        citedArxiv = citedArxiv,
        targetDocumentId = targetDocumentId,
        targetDocumentTitle = targetDocumentTitle,
        matchMethod = matchMethod,
        matchConfidence = matchConfidence,
    )

private fun RetrievalWeightsRecord.toDomain() = RetrievalWeights(profileKey, lexicalWeight, conceptWeight, relationWeight, vectorWeight)

private fun ResearchTrailStepRecord.toDomain() = ResearchTrailStep(stepOrder.toInt(), stepKind, entityId, title, subtitle, note)

private fun ResearchTrailRecord.toDomain() = ResearchTrail(id, title, createdAt, steps.map(ResearchTrailStepRecord::toDomain))

internal fun DocumentRecord.toDomain() =
    LibraryDocument(
        id = id,
        title = title,
        localPath = localPath,
        mediaType = mediaType,
        pageIndex = pageIndex.toInt(),
        scrollOffset = scrollOffset.toInt(),
        ingestionState = ingestionState,
        indexedPassages = indexedPassages.toInt(),
        error = error,
        categoryId = categoryId,
        lastReadAt = lastReadAt,
        suggestedCategoryId = suggestedCategoryId,
        classificationConfidence = classificationConfidence,
        sourceProvider = sourceProvider,
        sourceLocator = sourceLocator,
        remoteEtag = remoteEtag,
        contentHash = contentHash,
        fileSizeBytes = fileSizeBytes.toLong(),
        cachedLocally = cachedLocally,
        lastAccessedAt = lastAccessedAt,
        readingStatus = readingStatus,
        totalPages = totalPages.toInt(),
        rating = rating?.toInt(),
        author = author,
        seriesName = seriesName,
        seriesIndex = seriesIndex,
        description = description,
        savedProgressFraction = progressFraction,
        finishedAt = finishedAt,
    )
