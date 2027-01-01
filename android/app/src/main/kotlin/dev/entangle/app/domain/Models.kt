package dev.entangle.app.domain

import androidx.annotation.StringRes
import dev.entangle.app.R
import java.time.Instant
import java.time.ZoneId

enum class ReadingStatus(
    val key: String,
    @param:StringRes val labelRes: Int,
) {
    UNREAD("unread", R.string.reading_status_unread),
    WANT_TO_READ("want_to_read", R.string.reading_status_want_to_read),
    READING("reading", R.string.reading_status_reading),
    FINISHED("finished", R.string.reading_status_finished),
    PAUSED("paused", R.string.reading_status_paused),
    ;

    companion object {
        fun fromKey(raw: String?): ReadingStatus = entries.firstOrNull { it.key == raw } ?: UNREAD
    }
}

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
    val sourceProvider: String = "local",
    val sourceLocator: String? = null,
    val remoteEtag: String? = null,
    val contentHash: String? = null,
    val fileSizeBytes: Long = 0L,
    val cachedLocally: Boolean = true,
    val lastAccessedAt: String? = null,
    val readingStatus: String = "unread",
    val totalPages: Int = 0,
    val rating: Int? = null,
    val author: String? = null,
    val seriesName: String? = null,
    val seriesIndex: Double? = null,
    val description: String? = null,
    val savedProgressFraction: Double? = null,
    val finishedAt: String? = null,
) {
    val isIndexed: Boolean get() = ingestionState == "ready"
    val isAvailableRemotely: Boolean get() = sourceProvider == "google_drive" && !sourceLocator.isNullOrBlank()
    val isLegacyCloudSource: Boolean get() = sourceProvider == "s3" || sourceProvider == "webdav"
    val statusEnum: ReadingStatus get() = ReadingStatus.fromKey(readingStatus)
    val progressFraction: Float?
        get() =
            when {
                statusEnum == ReadingStatus.FINISHED -> 1f
                savedProgressFraction != null ->
                    savedProgressFraction.toFloat().coerceIn(0f, 1f)
                isPdf && totalPages > 0 && (lastReadAt != null || pageIndex > 0) ->
                    ((pageIndex + 1).toFloat() / totalPages.toFloat()).coerceIn(0.02f, 1f)
                else -> null
            }
    val unavailableOriginalMessage: String get() =
        when {
            isLegacyCloudSource -> "This book's previous cloud source is no longer available. Your saved text and notes remain."
            sourceProvider == "google_drive_archive" ->
                "This earlier edition is no longer downloadable. Your saved text and notes remain."
            else -> "The original file isn't on this device. Your saved text and notes remain."
        }
    val isPdf: Boolean get() = mediaType == "application/pdf"

    fun finishedInYear(year: Int): Boolean =
        statusEnum == ReadingStatus.FINISHED &&
            runCatching {
                Instant.parse(finishedAt).atZone(ZoneId.systemDefault()).year == year
            }.getOrDefault(false)
}

data class DocumentDetailsUpdate(
    val title: String? = null,
    val author: String? = null,
    val seriesName: String? = null,
    val seriesIndex: Double? = null,
    val clearSeriesIndex: Boolean = false,
    val description: String? = null,
    val readingStatus: String? = null,
    val rating: Int? = null,
    val clearRating: Boolean = false,
)

data class LibraryAnnotation(
    val annotation: ReaderAnnotation,
    val documentTitle: String,
    val author: String? = null,
    val mediaType: String = "",
)

enum class CacheBudgetOption(
    val label: String,
    val maxBytes: Long,
) {
    MB_512("512 MB", 512L * 1024L * 1024L),
    GB_1("1 GB", 1024L * 1024L * 1024L),
    GB_2("2 GB", 2L * 1024L * 1024L * 1024L),
    UNLIMITED("Unlimited", Long.MAX_VALUE),
}

data class CloudSettingsSummary(
    val cacheBudget: CacheBudgetOption = CacheBudgetOption.GB_1,
    val autoEvictAfterUpload: Boolean = false,
    val remotePdfStreamingEnabled: Boolean = true,
    val googleDriveConfigured: Boolean = false,
    val googleAccountEmail: String? = null,
    val googleDriveConnected: Boolean = false,
    val googleDriveNeedsAuthorization: Boolean = false,
)

data class DriveImportProgress(
    val jobId: String,
    val fileId: String,
    val title: String,
    val phase: String,
    val completed: Long = 0,
    val total: Long = 0,
)

data class RemoteCatalogEntry(
    val provider: String,
    val locator: String,
    val name: String,
    val sizeBytes: Long,
    val etag: String? = null,
    val modifiedAt: String? = null,
    val mimeType: String? = null,
    val checksum: String? = null,
    val revision: String? = null,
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
    val otherBooksOnly: Boolean = true,
    val onboardingCompleted: Boolean = false,
    val activeDomainId: String = "general",
    val aiOptInEnabled: Boolean = false,
    val hapticsEnabled: Boolean = true,
    val semanticRetrievalMode: String = "FP32_EXACT",
    val justifyText: Boolean = true,
    val pdfNightInvert: Boolean = true,
    val onlineCatalogLookup: Boolean = true,
    val epubScrollMode: String = "horizontal",
    val fontFace: String = "merriweather",
    val fontWeight: Int = 400,
    val textAlign: String = "original",
    val twoPageLandscape: Boolean = true,
    val pageMargins: String = "standard",
    val ttsEnginePreference: String = "auto",
    val ttsPhononVoiceId: String = "freya",
    val ttsKokoroVoiceId: String = "af_heart",
    val ttsNarrationProfile: String = "natural",
    val ttsSpeed: Float = 1.0f,
    val ttsAllowKokoroCpuAdvanced: Boolean = false,
    val developerOptionsEnabled: Boolean = false,
    val libraryViewMode: String = "shelves",
    val yearlyBookGoal: Int = 12,
) {
    /** Clamps every bounded field to the range shared by persistence and UI controls. */
    fun normalized(): ReadingSettings =
        copy(
            fontSize = fontSize.coerceIn(FONT_SIZE_RANGE),
            lineSpacing = lineSpacing.coerceIn(LINE_SPACING_RANGE),
            fontWeight = fontWeight.coerceIn(FONT_WEIGHT_RANGE),
            ttsSpeed = ttsSpeed.coerceIn(TTS_SPEED_RANGE),
            yearlyBookGoal = yearlyBookGoal.coerceIn(1, 365),
            libraryViewMode = libraryViewMode.takeIf { it in setOf("grid", "list") } ?: "shelves",
        )

    companion object {
        // Single source of truth for UI slider ranges and persisted value validation.
        val FONT_SIZE_RANGE = 14f..28f
        val LINE_SPACING_RANGE = 1.2f..2f
        val FONT_WEIGHT_RANGE = 300..600
        val TTS_SPEED_RANGE = 0.75f..2.0f
        val TTS_SPEED_PRESETS = listOf(0.8f, 1.0f, 1.25f, 1.5f, 2.0f)
        val READING_GOAL_PRESETS_MINUTES = listOf(15, 30, 45, 60)
    }
}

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

data class ScoreBreakdown(
    val lexical: Double = 0.0,
    val concept: Double = 0.0,
    val relation: Double = 0.0,
    val vector: Double = 0.0,
    val bibliographic: Double = 0.0,
)

enum class ConnectionGroup(
    val label: String,
) {
    ALL("All"),
    RELATIONSHIPS("Connected ideas"),
    SAME_CONCEPT("Same topic"),
    SIMILAR_MEANING("Similar meaning"),
    SAME_PHRASE("Same phrase"),
    LEXICAL("Word matches"),
    BIBLIOGRAPHIC("References"),
}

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
    val discoveryChannel: String = "LEXICAL",
    val epistemicStatus: String = "observed-lexical",
    val conflictKind: String? = null,
    val modalityNote: String? = null,
    val scoreBreakdown: ScoreBreakdown? = null,
    val connectionId: String = "",
    val statementId: String = "",
    val feedbackReason: String? = null,
    val rankIndex: Int = 0,
) {
    fun resolvedConnectionId(sourcePassageId: String): String =
        connectionId.ifBlank {
            dev.entangle.app.telemetry.TelemetryRedactor.connectionId(
                sourcePassageId = sourcePassageId,
                targetPassageId = id,
                channel = discoveryChannel,
                relationshipType = relationshipType,
            )
        }

    fun resolvedStatementId(
        resolvedConnId: String,
        rank: Int,
    ): String =
        statementId.ifBlank {
            dev.entangle.app.telemetry.TelemetryRedactor.statementId(
                connectionId = resolvedConnId,
                assertionIds = citations.map { "${it.passage.id}:${it.startOffset}-${it.endOffset}" },
                relationshipType = relationshipType.orEmpty(),
                rank = rank,
            )
        }
}

data class GroupedReferences(
    val sourcePassage: SourcePassage,
    val sourceConcepts: List<KnowledgeConcept> = emptyList(),
    val relatedRelationships: List<ContextualReference> = emptyList(),
    val sameConcept: List<ContextualReference> = emptyList(),
    val similarMeaning: List<ContextualReference> = emptyList(),
    val samePhrase: List<ContextualReference> = emptyList(),
    val lexicalMatches: List<ContextualReference> = emptyList(),
    val bibliographic: List<ContextualReference> = emptyList(),
) {
    fun itemsForGroup(group: ConnectionGroup): List<ContextualReference> =
        when (group) {
            ConnectionGroup.ALL ->
                (relatedRelationships + sameConcept + similarMeaning + samePhrase + lexicalMatches + bibliographic)
                    .distinctBy { "${it.id}:${it.discoveryChannel}" }
            ConnectionGroup.RELATIONSHIPS -> relatedRelationships
            ConnectionGroup.SAME_CONCEPT -> sameConcept
            ConnectionGroup.SIMILAR_MEANING -> similarMeaning
            ConnectionGroup.SAME_PHRASE -> samePhrase
            ConnectionGroup.LEXICAL -> lexicalMatches
            ConnectionGroup.BIBLIOGRAPHIC -> bibliographic
        }

    fun countForGroup(group: ConnectionGroup): Int =
        when (group) {
            ConnectionGroup.ALL ->
                relatedRelationships.size +
                    sameConcept.size +
                    similarMeaning.size +
                    samePhrase.size +
                    lexicalMatches.size +
                    bibliographic.size
            ConnectionGroup.RELATIONSHIPS -> relatedRelationships.size
            ConnectionGroup.SAME_CONCEPT -> sameConcept.size
            ConnectionGroup.SIMILAR_MEANING -> similarMeaning.size
            ConnectionGroup.SAME_PHRASE -> samePhrase.size
            ConnectionGroup.LEXICAL -> lexicalMatches.size
            ConnectionGroup.BIBLIOGRAPHIC -> bibliographic.size
        }
}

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
    val otherBooksOnly: Boolean = true,
    val reviewRetryable: Boolean = false,
    val feedbackSaving: Set<String> = emptySet(),
    val feedbackNotice: String? = null,
    val reading: SourcePassage? = null,
    val previous: ReferencePanelState? = null,
    val sourceConcepts: List<KnowledgeConcept> = emptyList(),
    val grouped: GroupedReferences? = null,
    val selectedGroup: ConnectionGroup = ConnectionGroup.ALL,
    val trailNotice: String? = null,
    val returnReader: BottomReaderState? = null,
    val retrievalRequestId: String = "",
    val retrievalMode: String = "FP32_EXACT",
    val dismissedReferenceIds: Set<String> = emptySet(),
) {
    val canGoBack: Boolean get() = reading != null || selectedReferenceId != null || previous != null || returnReader != null

    fun back(): ReferencePanelState? =
        when {
            reading != null -> copy(reading = null)
            selectedReferenceId != null -> copy(selectedReferenceId = null)
            else -> previous
        }

    fun trailDepth(): Int = 1 + (previous?.trailDepth() ?: 0)

    fun breadcrumbTitles(): List<String> = (previous?.breadcrumbTitles() ?: emptyList()) + concept

    fun withUpdatedReference(
        targetId: String,
        transform: (ContextualReference) -> ContextualReference,
    ): ReferencePanelState =
        copy(
            references = references.map { if (it.id == targetId) transform(it) else it },
            grouped =
                grouped?.let { g ->
                    fun mapList(list: List<ContextualReference>) = list.map { if (it.id == targetId) transform(it) else it }
                    g.copy(
                        relatedRelationships = mapList(g.relatedRelationships),
                        sameConcept = mapList(g.sameConcept),
                        similarMeaning = mapList(g.similarMeaning),
                        samePhrase = mapList(g.samePhrase),
                        lexicalMatches = mapList(g.lexicalMatches),
                        bibliographic = mapList(g.bibliographic),
                    )
                },
        )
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
    @param:StringRes val noticeRes: Int? = null,
    val lookupId: String = "",
    val detectedDomain: String = "general",
    val bookSubject: String = "Uncategorized",
    val dictionaryProvider: String = "wordnet31_offline",
    val onlineSource: Boolean = false,
    val selectedSenseRank: Int? = null,
    val senseFeedback: Map<Int, String> = emptyMap(),
)

interface ReferenceRepository {
    suspend fun referencesFor(
        conceptId: String,
        sourceDocumentId: String?,
    ): List<ContextualReference>
}

data class RetrievalTelemetryProfile(
    val totalMs: Double,
    val binaryScanMs: Double,
    val int8RerankMs: Double,
    val denseSemanticMs: Double,
    val candidatePoolSize: Int,
    val binaryCandidateCount: Int,
    val semanticCandidateCount: Int,
    val semanticMode: String,
    val usedHybridIndex: Boolean,
    val cacheHit: Boolean,
    val channelDurationsMs: Map<String, Double>,
)

data class GroupedRetrievalOutcome(
    val grouped: GroupedReferences,
    val profile: RetrievalTelemetryProfile? = null,
)

interface PassageConnectionRepository {
    suspend fun passageRelations(
        id: String,
        otherBooksOnly: Boolean,
    ): List<ContextualReference>

    suspend fun groupedPassageRelations(
        id: String,
        otherBooksOnly: Boolean,
        limitPerGroup: Int = 8,
    ): GroupedReferences? = null

    suspend fun groupedPassageRelationsProfiled(
        id: String,
        otherBooksOnly: Boolean,
        limitPerGroup: Int = 8,
    ): GroupedRetrievalOutcome? = groupedPassageRelations(id, otherBooksOnly, limitPerGroup)?.let { GroupedRetrievalOutcome(it, null) }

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
    Occurrences("Occurrences", "Exact Words"),
    PassageMeaning("PassageMeaning", "Similar Meaning"),
    ConceptualClarity("ConceptualClarity", "Big Ideas"),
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
    val conditionText: String = "",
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

data class RetrievalWeights(
    val profileKey: String = "default",
    val lexicalWeight: Double = 0.25,
    val conceptWeight: Double = 0.25,
    val relationWeight: Double = 0.30,
    val vectorWeight: Double = 0.20,
)

data class DocumentIdentifier(
    val id: String,
    val documentId: String,
    val idType: String,
    val idValue: String,
    val normalizedValue: String,
    val source: String,
)

data class BibliographicReference(
    val id: String,
    val sourceDocumentId: String,
    val sourceDocumentTitle: String,
    val sourcePassageId: String?,
    val rawCitation: String,
    val citedTitle: String?,
    val citedAuthors: String?,
    val citedYear: String?,
    val citedDoi: String?,
    val citedPmid: String?,
    val citedIsbn: String?,
    val citedArxiv: String?,
    val targetDocumentId: String?,
    val targetDocumentTitle: String?,
    val matchMethod: String?,
    val matchConfidence: Double,
)

data class BookFolder(
    val uri: String,
    val label: String,
)

enum class BottomReaderDetent {
    PEEK,
    HALF,
    EXPANDED,
}

data class BottomReaderState(
    val document: LibraryDocument? = null,
    val passages: List<SourcePassage> = emptyList(),
    val currentIndex: Int = 0,
    val detent: BottomReaderDetent = BottomReaderDetent.HALF,
    val loading: Boolean = false,
    val error: String? = null,
    val returnPanel: ReferencePanelState? = null,
    val openedPassage: SourcePassage? = null,
    val pdfPageIndex: Int = 0,
    val indexedPdfPageCount: Int = 0,
    val sessionId: String = "",
) {
    val currentPassage: SourcePassage? get() =
        if (document?.isPdf == true) {
            passages.getOrNull(currentIndex)
        } else {
            passages.firstOrNull { it.ordinal == currentIndex }
        }
}

data class TtsState(
    val active: Boolean = false,
    val playing: Boolean = false,
    val preparing: Boolean = false,
    val documentId: String? = null,
    val documentTitle: String = "",
    val passageId: String? = null,
    val passageOrdinal: Int = 0,
    val totalPassages: Int = 0,
    val speed: Float = 1.0f,
    val activeEngineId: String = "system",
    val activeEngineLabel: String = "System TTS",
    val activeVoiceId: String? = null,
    val activeVoiceLabel: String = "",
    val narrationProfileId: String = "natural",
    val activeWordStartChar: Int? = null,
    val activeWordEndChar: Int? = null,
    val fallbackNotice: String? = null,
    val thermalNotice: String? = null,
    val error: String? = null,
)

data class UserProfile(
    val displayName: String = "",
    val profileId: String = "",
    val installId: String = "",
    val dailyGoalMinutes: Int = 30,
    val createdAtIso: String? = null,
)

data class BookReadingStat(
    val documentId: String,
    val title: String,
    val readingMs: Long = 0L,
    val pagesVisited: Int = 0,
    val connectionsExplored: Int = 0,
    val lookupsCount: Int = 0,
    val lastReadAtIso: String? = null,
)

data class ReadingStatsSummary(
    val totalReadingMs: Long = 0L,
    val todayReadingMs: Long = 0L,
    val thisWeekReadingMs: Long = 0L,
    val dailyGoalMinutes: Int = 30,
    val currentStreakDays: Int = 0,
    val longestStreakDays: Int = 0,
    val sessionsCount: Int = 0,
    val pagesTurned: Int = 0,
    val booksOpenedCount: Int = 0,
    val connectionsExplored: Int = 0,
    val feedbackSubmitted: Int = 0,
    val dictionaryLookups: Int = 0,
    val topBooks: List<BookReadingStat> = emptyList(),
    val last7DaysMs: List<Pair<String, Long>> = emptyList(),
)

data class AppUpdateRelease(
    val tagName: String,
    val versionName: String,
    val title: String,
    val notes: String,
    val publishedAtIso: String,
    val prerelease: Boolean,
    val apkName: String,
    val apkUrl: String,
    val apkSizeBytes: Long,
    val sha256Url: String? = null,
    val htmlUrl: String = "",
)

data class AppUpdateState(
    val currentVersionName: String = "",
    val currentVersionCode: Int = 0,
    val includePreReleases: Boolean = true,
    val checking: Boolean = false,
    val downloading: Boolean = false,
    val downloadProgress: Float? = null,
    val downloadedBytes: Long = 0L,
    val totalBytes: Long = 0L,
    val readyApkPath: String? = null,
    val readyApkVersion: String? = null,
    val verifiedSha256: String? = null,
    val needsInstallPermission: Boolean = false,
    val availableRelease: AppUpdateRelease? = null,
    val statusNotice: NoticeText? = null,
    val error: NoticeText? = null,
    val lastCheckedAtMs: Long? = null,
    val bannerDismissedForTag: String? = null,
)
