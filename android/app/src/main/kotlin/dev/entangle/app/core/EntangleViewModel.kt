package dev.entangle.app.core

import android.app.Activity
import android.app.Application
import android.app.PendingIntent
import android.content.Intent
import android.graphics.Bitmap
import android.net.Uri
import android.os.Build
import android.os.SystemClock
import androidx.compose.ui.geometry.Offset
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.viewModelScope
import androidx.work.WorkInfo
import androidx.work.WorkManager
import dev.entangle.app.BuildConfig
import dev.entangle.app.R
import dev.entangle.app.data.AppUpdateManager
import dev.entangle.app.data.BookCatalogCache
import dev.entangle.app.data.BookCatalogClient
import dev.entangle.app.data.BookCatalogEntry
import dev.entangle.app.data.CatalogLookupResult
import dev.entangle.app.data.CbzMangaArchive
import dev.entangle.app.data.DiscoverCatalogHint
import dev.entangle.app.data.DocumentPreview
import dev.entangle.app.data.DriveImportWorker
import dev.entangle.app.data.EntangleTtsController
import dev.entangle.app.data.FolderScanner
import dev.entangle.app.data.IngestionWorker
import dev.entangle.app.data.LibraryRecoveryFile
import dev.entangle.app.data.LocalLibraryRepository
import dev.entangle.app.data.LocalModelInfo
import dev.entangle.app.data.OpenRouterConnector
import dev.entangle.app.data.OpenRouterPreferences
import dev.entangle.app.data.PdfPassageBounds
import dev.entangle.app.data.PdfRendererGate
import dev.entangle.app.data.ReaderMemoryBudget
import dev.entangle.app.data.ReaderPageCache
import dev.entangle.app.data.ReadingPreferences
import dev.entangle.app.data.ReviewRequestException
import dev.entangle.app.data.SemanticIndexWorker
import dev.entangle.app.data.UserProfileStatsStore
import dev.entangle.app.data.WordDictionary
import dev.entangle.app.data.loadPdfPassageBounds
import dev.entangle.app.data.loadPdfWord
import dev.entangle.app.diagnostics.AppDiagnostics
import dev.entangle.app.domain.AppUpdateState
import dev.entangle.app.domain.AssistantAnswer
import dev.entangle.app.domain.BibliographicReference
import dev.entangle.app.domain.BookFolder
import dev.entangle.app.domain.BottomReaderDetent
import dev.entangle.app.domain.BottomReaderState
import dev.entangle.app.domain.CacheBudgetOption
import dev.entangle.app.domain.CloudSettingsSummary
import dev.entangle.app.domain.ConceptIdentity
import dev.entangle.app.domain.ConnectionFeedback
import dev.entangle.app.domain.ConnectionGroup
import dev.entangle.app.domain.ContextualReference
import dev.entangle.app.domain.DocumentDetailsUpdate
import dev.entangle.app.domain.DocumentIdentifier
import dev.entangle.app.domain.DocumentSection
import dev.entangle.app.domain.DriveImportProgress
import dev.entangle.app.domain.KnowledgeConcept
import dev.entangle.app.domain.KnowledgeRelation
import dev.entangle.app.domain.LibraryAnnotation
import dev.entangle.app.domain.LibraryCategory
import dev.entangle.app.domain.LibraryDocument
import dev.entangle.app.domain.NoticeText
import dev.entangle.app.domain.OpenRouterModel
import dev.entangle.app.domain.OpenRouterSettings
import dev.entangle.app.domain.PassageConnectionRepository
import dev.entangle.app.domain.PassageLink
import dev.entangle.app.domain.ReaderAnnotation
import dev.entangle.app.domain.ReaderRelationship
import dev.entangle.app.domain.ReadingSettings
import dev.entangle.app.domain.ReadingStatsSummary
import dev.entangle.app.domain.ReadingStatus
import dev.entangle.app.domain.ReferencePanelState
import dev.entangle.app.domain.ResearchTrail
import dev.entangle.app.domain.RetrievalWeights
import dev.entangle.app.domain.SourcePassage
import dev.entangle.app.domain.TtsState
import dev.entangle.app.domain.UserProfile
import dev.entangle.app.domain.WordLookupState
import dev.entangle.app.features.reader.clearBottomReaderPageCache
import dev.entangle.app.telemetry.EntangleTelemetry
import dev.entangle.app.telemetry.TelemetryStatusSnapshot
import dev.entangle.app.tts.NarrationProfile
import dev.entangle.app.tts.SpeechEngineKind
import dev.entangle.app.tts.TtsModelManager
import dev.entangle.app.tts.TtsModelManagerState
import dev.entangle.app.tts.TtsModelVariant
import dev.entangle.app.tts.TtsSettingsPolicy
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.yield
import uniffi.entangle_android.SemanticProgressRecord
import uniffi.entangle_android.cancelLocalGeneration
import java.io.File
import java.util.UUID

// Domain state contains actual library records only; no fixture documents or concepts.
data class AppState(
    val documents: List<LibraryDocument> = emptyList(),
    val selectedDocument: LibraryDocument? = null,
    val preview: DocumentPreview? = null,
    val windowNeighbors: Map<Int, Bitmap> = emptyMap(),
    val pdfFallbackDocumentId: String? = null,
    val pdfFallbackPageCount: Int = 1,
    val loading: Boolean = true,
    val importing: Boolean = false,
    val previewLoading: Boolean = false,
    val engineSummary: String = "Checking local engine…",
    val error: String? = null,
    val passages: List<SourcePassage> = emptyList(),
    val sections: List<DocumentSection> = emptyList(),
    val annotations: List<ReaderAnnotation> = emptyList(),
    val readerSearchResults: List<SourcePassage> = emptyList(),
    val readerSearchLoading: Boolean = false,
    val selectedConcepts: List<KnowledgeConcept> = emptyList(),
    val selectedPassage: SourcePassage? = null,
    val referencePanel: ReferencePanelState? = null,
    val wordLookup: WordLookupState? = null,
    val concepts: List<KnowledgeConcept> = emptyList(),
    val graphConcept: KnowledgeConcept? = null,
    val knowledgeRevision: Int = 0,
    val librarySearchResults: List<SourcePassage> = emptyList(),
    val assistantAnswer: AssistantAnswer? = null,
    val assistantLoading: Boolean = false,
    val assistantMessages: List<ChatMessage> = emptyList(),
    val assistantThinking: Boolean = false,
    val assistantActivity: String? = null,
    val model: LocalModelInfo? = null,
    val modelImporting: Boolean = false,
    val categories: List<LibraryCategory> = emptyList(),
    val readingSettings: ReadingSettings = ReadingSettings(),
    val passageLinks: List<PassageLink> = emptyList(),
    val pdfPassageBounds: List<PdfPassageBounds> = emptyList(),
    val openRouter: OpenRouterSettings = OpenRouterSettings(),
    val openRouterModels: List<OpenRouterModel> = emptyList(),
    val openRouterLoading: Boolean = false,
    val openRouterKeySaving: Boolean = false,
    val openRouterNotice: String? = null,
    val domainProfiles: List<dev.entangle.app.domain.DomainProfile> = emptyList(),
    val knowledgeScopes: List<dev.entangle.app.domain.KnowledgeScope> = emptyList(),
    val activeScopeId: String? = null,
    val searchLens: dev.entangle.app.domain.SearchLens = dev.entangle.app.domain.SearchLens.ConceptualClarity,
    val multiLensResult: dev.entangle.app.domain.MultiLensSearchResult? = null,
    val multiLensLoading: Boolean = false,
    val pendingReviews: List<dev.entangle.app.domain.SemanticAssertion> = emptyList(),
    val retrievalWeights: RetrievalWeights = RetrievalWeights(),
    val semanticProgress: SemanticProgressRecord? = null,
    val semanticWork: WorkInfo.State? = null,
    val semanticModelBusy: Boolean = false,
    val semanticActionError: String? = null,
    val terminologyEntryCount: Int = 0,
    val terminologyNotice: String? = null,
    val researchTrails: List<ResearchTrail> = emptyList(),
    val bookFolders: List<BookFolder> = emptyList(),
    val folderScanning: Boolean = false,
    val importStatus: String? = null,
    val cacheBytes: Long = 0L,
    val localPdfCacheBytes: Long = 0L,
    val installedPackageBytes: Long = 0L,
    val libraryIndexBytes: Long = 0L,
    val optionalModelBytes: Long = 0L,
    val offlinePins: Set<String> = emptySet(),
    val pdfDownloadingOriginal: Boolean = false,
    val pdfReaderError: String? = null,
    val cloudSettings: CloudSettingsSummary = CloudSettingsSummary(),
    val cloudBusy: Boolean = false,
    val driveImportsQueued: Int = 0,
    val driveImportsRunning: Int = 0,
    val driveImportIssue: String? = null,
    val activeDriveImport: DriveImportProgress? = null,
    val stoppedDriveImports: List<DriveImportProgress> = emptyList(),
    val onboardingInProgress: Boolean = false,
    val cloudNotice: String? = null,
    val bottomReader: BottomReaderState? = null,
    val tts: TtsState = TtsState(),
    val ttsModels: TtsModelManagerState = TtsModelManagerState(),
    val telemetryStatus: TelemetryStatusSnapshot? = null,
    val userProfile: UserProfile = UserProfile(),
    val readingStats: ReadingStatsSummary = ReadingStatsSummary(),
    val catalogMetadata: Map<String, BookCatalogEntry> = emptyMap(),
    val libraryAnnotations: List<LibraryAnnotation> = emptyList(),
    val ttsSleepTimerEndsAtMs: Long? = null,
    val ttsSleepTimerMinutes: Int = 0,
    val organizingLibrary: Boolean = false,
    val organizeStatus: NoticeText? = null,
    val appUpdate: AppUpdateState =
        AppUpdateState(
            currentVersionName = BuildConfig.VERSION_NAME,
            currentVersionCode = BuildConfig.VERSION_CODE,
        ),
)

class EntangleViewModel(
    application: Application,
    private val savedState: SavedStateHandle,
) : AndroidViewModel(application) {
    private val repository = LocalLibraryRepository(application)
    private val passageConnections: PassageConnectionRepository = repository
    private val preferences = ReadingPreferences(application)
    private val catalogCache = BookCatalogCache(application)
    private val profileStatsStore = UserProfileStatsStore.create(application)
    private val ttsModelManager = TtsModelManager(application)
    private val ttsController = EntangleTtsController(application, ttsModelManager)
    private val ttsStartController =
        TtsStartController(
            scope = viewModelScope,
            source = { documentId -> repository.passages(documentId) },
            sink =
                object : TtsPlaybackSink {
                    override fun start(
                        passages: List<SourcePassage>,
                        index: Int,
                        charOffset: Int,
                        documentTitle: String,
                    ) = ttsController.start(passages, index, charOffset, documentTitle)

                    override fun speakSnippet(
                        text: String,
                        passageId: String,
                        documentId: String,
                        documentTitle: String,
                    ) = ttsController.speakSnippet(text, passageId, documentId, documentTitle)

                    override fun seekToPassage(
                        passageId: String,
                        charOffset: Int,
                    ): Boolean = ttsController.seekToPassage(passageId, charOffset)
                },
            state = { mutableState.value },
            onActivePassages = { activeTtsPassages = it },
        )
    private var activeTtsPassages: List<SourcePassage> = emptyList()
    private val dictionary = WordDictionary(application.assets)
    private val openRouterPreferences = OpenRouterPreferences(application)
    private val openRouterConnector = OpenRouterConnector(application, openRouterPreferences)
    private val appUpdateManager = AppUpdateManager(application)
    private val mutableState =
        MutableStateFlow(
            AppState(
                readingSettings = preferences.read(),
                catalogMetadata = catalogCache.all(),
                openRouter = openRouterPreferences.settings(),
                openRouterModels = openRouterPreferences.models(),
                bookFolders = preferences.readFolders(),
                appUpdate =
                    AppUpdateState(
                        currentVersionName = BuildConfig.VERSION_NAME,
                        currentVersionCode = BuildConfig.VERSION_CODE,
                        includePreReleases = appUpdateManager.includePreReleases(),
                        lastCheckedAtMs = appUpdateManager.lastCheckedAtMs(),
                    ),
            ),
        )
    val state = mutableState.asStateFlow()
    private val boundsJob = JobOwner(viewModelScope)
    private val referenceJob = JobOwner(viewModelScope)
    private val referencePanelController =
        ReferencePanelController(
            job = referenceJob,
            panel = { mutableState.value.referencePanel },
            applyPanel = { panel -> mutableState.update { it.copy(referencePanel = panel) } },
            bottomReader = { mutableState.value.bottomReader },
            restoreBottomReader = { reader -> mutableState.update { it.copy(bottomReader = reader) } },
        )
    private val wordLookupSession =
        WordLookupSession(
            scope = viewModelScope,
            location = { mutableState.value.selectedDocument?.let { it.id to it.pageIndex } },
            now = { SystemClock.elapsedRealtime() },
            onState = { lookup -> mutableState.update { it.copy(wordLookup = lookup) } },
            onFailure = { request, error, elapsedMs ->
                EntangleTelemetry.clientOrNull()?.onDictionaryLookupFailed(
                    lookupId = request.lookupId,
                    term = request.term,
                    detectedDomain = request.domain,
                    bookSubject = request.bookSubject,
                    provider = "wordnet31_offline",
                    failureCategory = classifyExceptionFailure(error),
                    durationMs = elapsedMs.toDouble(),
                    onlineSource = false,
                )
                WordLookupState(
                    term = request.term,
                    loading = false,
                    noticeRes = R.string.lookup_failed,
                    lookupId = request.lookupId,
                    detectedDomain = request.domain,
                    bookSubject = request.bookSubject,
                )
            },
        )
    private val organizeCoordinator =
        OrganizeCoordinator(
            scope = viewModelScope,
            organizer =
                object : LibraryOrganizer {
                    override suspend fun resolveCatalog(
                        document: LibraryDocument,
                        hint: DiscoverCatalogHint?,
                        onlineLookupEnabled: Boolean,
                    ): CatalogLookupResult? {
                        val localFile = document.localPath.takeIf { it.isNotBlank() }?.let(::File)
                        val indexedText =
                            if (document.mediaType == "application/pdf" && document.indexedPassages > 0) {
                                repository
                                    .passageRange(document.id, firstOrdinal = 0, count = 12)
                                    .joinToString("\n") { it.text }
                            } else {
                                null
                            }
                        return BookCatalogClient.resolveBookCatalog(
                            title = document.title,
                            localFile = localFile,
                            mediaType = document.mediaType,
                            discoverHint = hint,
                            onlineLookupEnabled = onlineLookupEnabled,
                            extractPdfMetadata = { repository.pdfMetadata(document.id) },
                            indexedText = indexedText,
                        )
                    }

                    override fun cachedEntry(documentId: String): BookCatalogEntry? = catalogCache.get(documentId)

                    override fun cacheEntry(
                        documentId: String,
                        entry: BookCatalogEntry,
                    ) = catalogCache.put(documentId, entry)

                    override suspend fun persistCatalogAuthor(
                        documentId: String,
                        author: String,
                    ): Boolean = repository.setCatalogAuthor(documentId, author)

                    override suspend fun resolveOrCreateCategory(name: String): String = repository.resolveOrCreateCategory(name).id

                    override suspend fun assignCategory(
                        documentId: String,
                        categoryId: String?,
                    ): Boolean = repository.setCatalogCategory(documentId, categoryId)
                },
            now = { System.currentTimeMillis() },
            onOrganizing = { organizing -> mutableState.update { it.copy(organizingLibrary = organizing) } },
            onStatus = { status -> mutableState.update { it.copy(organizeStatus = status) } },
            onLibraryChanged = { refreshLibrary() },
            onCatalogMetadataChanged = { mutableState.update { it.copy(catalogMetadata = catalogCache.all()) } },
        )
    private val conceptJob = JobOwner(viewModelScope)
    private val ttsSleepJob = JobOwner(viewModelScope)
    private val semanticIndexController =
        SemanticIndexController(
            scope = viewModelScope,
            importModelAction = repository::importSemanticModel,
            removeModelAction = repository::removeSemanticModel,
            startIndexAction = repository::startSemanticIndex,
            pauseIndexAction = repository::pauseSemanticIndex,
            isBusy = { mutableState.value.semanticModelBusy },
            setBusy = { busy -> mutableState.update { it.copy(semanticModelBusy = busy) } },
            setError = { message -> mutableState.update { it.copy(semanticActionError = message) } },
            refreshProgress = { refreshSemanticProgress() },
            failureFallback = { notice(R.string.semantic_action_failed) },
        )
    private val libraryToolbox =
        RustLibraryToolbox(
            object : LibraryEvidenceSource {
                override suspend fun search(
                    query: String,
                    documentId: String?,
                ) = repository.search(query, documentId)

                override suspend fun readWindow(passageId: String) = repository.readingWindow(passageId)

                override suspend fun connections(
                    passageId: String,
                    otherBooksOnly: Boolean,
                ) = repository.groupedPassageRelations(passageId, otherBooksOnly, 8)
            },
        )
    private val searchController =
        LibrarySearchController(
            scope = viewModelScope,
            source =
                object : PassageSearchSource {
                    override suspend fun search(query: String) = repository.search(query)

                    override suspend fun searchWithin(
                        query: String,
                        documentId: String,
                    ) = repository.search(query, documentId)

                    override suspend fun searchWithLens(
                        query: String,
                        lens: dev.entangle.app.domain.SearchLens,
                        scopeId: String?,
                    ) = repository.searchWithLens(query, lens, scopeId)
                },
            onDocumentLoading = { loading -> mutableState.update { it.copy(readerSearchLoading = loading) } },
            onDocumentResults = { results -> mutableState.update { it.copy(readerSearchResults = results) } },
            onLibraryResults = { results -> mutableState.update { it.copy(librarySearchResults = results) } },
            onLensSelected = { lens -> mutableState.update { it.copy(searchLens = lens) } },
            onLensLoading = { loading -> mutableState.update { it.copy(multiLensLoading = loading) } },
            onLensResults = { result -> mutableState.update { it.copy(multiLensResult = result) } },
            onError = { error -> handleErrors { throw error } },
        )
    private val assistantJob = JobOwner(viewModelScope)
    private val assistantAnswerController =
        AssistantAnswerController(
            job = assistantJob,
            source = { question, useModel, documentIds -> repository.answer(question, useModel, documentIds) },
            state = { mutableState.value },
            update = { transform -> mutableState.update(transform) },
            onError = { error -> handleErrors { throw error } },
        )
    private val linksJob = JobOwner(viewModelScope)
    private var cachedBoundsKey: Pair<String, Int>? = null
    private val slidingPageCache =
        ReaderPageCache<Pair<String, Int>, DocumentPreview>(
            maxBytes = ReaderMemoryBudget.readerSlidingCacheBytes().toLong(),
        ) { preview -> preview.bitmap?.allocationByteCount?.toLong() ?: 0L }

    private val pagePreviewController =
        PagePreviewController(
            scope = viewModelScope,
            source =
                object : PagePreviewSource {
                    override suspend fun load(
                        document: LibraryDocument,
                        pageIndex: Int,
                        targetWidth: Int,
                        allowDownload: Boolean,
                        onDownloading: () -> Unit,
                    ) = repository.loadCloudPreviewWithFallback(document, pageIndex, targetWidth, allowDownload, onDownloading)

                    override fun localPdfCacheBytes(): Long = repository.localPdfCacheBytes()
                },
            cache = slidingPageCache,
            state = { mutableState.value },
            update = { transform -> mutableState.update(transform) },
            now = { SystemClock.elapsedRealtime() },
            onPageLoaded = { document, elapsedMs, rendered ->
                EntangleTelemetry.clientOrNull()?.onReaderPageLoaded(
                    readerRole = "primary",
                    documentId = document.id,
                    sourceType = LibraryMetadataPolicy.sourceType(document),
                    pageIndex = document.pageIndex,
                    durationMs = elapsedMs,
                    renderedPdf = rendered,
                )
            },
            onPageFailed = { document, error, elapsedMs ->
                EntangleTelemetry.clientOrNull()?.onReaderPageFailed(
                    readerRole = "primary",
                    documentId = document.id,
                    sourceType = LibraryMetadataPolicy.sourceType(document),
                    pageIndex = document.pageIndex,
                    failureCategory = classifyExceptionFailure(error),
                    durationMs = elapsedMs,
                    throwable = error,
                )
            },
            onPdfBoundsReady = ::schedulePdfBoundsIfReady,
            fallbackError = { notice(R.string.reader_open_pdf_failed) },
            pageDirection = { primaryPageDirection },
        )
    private val openRouterJob = JobOwner(viewModelScope)
    private val appUpdateChecker =
        AppUpdateChecker(
            scope = viewModelScope,
            gateway =
                object : AppUpdateCheckGateway {
                    override fun includePreReleases(): Boolean = appUpdateManager.includePreReleases()

                    override fun lastCheckedAtMs(): Long? = appUpdateManager.lastCheckedAtMs()

                    override fun canInstallPackages(): Boolean = appUpdateManager.canInstallPackages()

                    override suspend fun checkForUpdates(
                        includePreReleases: Boolean,
                        currentVersionName: String,
                        currentIsDebug: Boolean,
                    ) = appUpdateManager.checkForUpdates(includePreReleases, currentVersionName, currentIsDebug)

                    override fun existingVerifiedApk(release: dev.entangle.app.domain.AppUpdateRelease) =
                        appUpdateManager.existingVerifiedApk(release)

                    override suspend fun downloadAndVerify(
                        release: dev.entangle.app.domain.AppUpdateRelease,
                        onProgress: (downloaded: Long, total: Long) -> Unit,
                    ) = appUpdateManager.downloadAndVerify(release, onProgress)

                    override fun launchInstaller(apkFile: File): Result<Unit> =
                        runCatching {
                            getApplication<Application>().startActivity(appUpdateManager.buildInstallIntent(apkFile))
                        }

                    override fun openInstallSettings(): Result<Unit> =
                        runCatching {
                            getApplication<Application>().startActivity(appUpdateManager.buildUnknownSourcesSettingsIntent())
                        }
                },
            currentVersionName = BuildConfig.VERSION_NAME,
            currentIsDebug = BuildConfig.DEBUG,
            state = { mutableState.value.appUpdate },
            update = { transform ->
                mutableState.update { it.copy(appUpdate = transform(it.appUpdate)) }
            },
        )
    private val bottomReaderLoader =
        BottomReaderContentLoader(
            scope = viewModelScope,
            source =
                object : BottomReaderContentSource {
                    override suspend fun findDocument(documentId: String) = repository.findDocument(documentId)

                    override suspend fun indexedPdfPageCount(documentId: String) = repository.indexedPdfPageCount(documentId)

                    override suspend fun passages(
                        documentId: String,
                        pageNumber: Int,
                    ) = repository.passages(documentId, pageNumber)

                    override suspend fun passageRange(
                        documentId: String,
                        start: Int,
                        count: Int,
                    ) = repository.passageRange(documentId, start, count)
                },
            now = { SystemClock.elapsedRealtime() },
            classifyError = ::classifyExceptionFailure,
            onLoaded = { load ->
                emitBottomReaderOutcome(
                    load.anchor,
                    load.document,
                    load.success,
                    load.durationMs,
                    load.pageNumber,
                    load.failureCategory,
                )
                updateBottomReader(load.sessionId) {
                    it.copy(
                        document = load.document ?: it.document,
                        passages = if (load.success) load.passages else it.passages,
                        currentIndex = load.currentIndex,
                        loading = false,
                        error = load.errorRes?.let(::notice),
                        indexedPdfPageCount = load.indexedPdfPageCount,
                    )
                }
            },
        )
    private var primaryPageDirection = 1
    private val positionWriter =
        ReadingPositionWriter(scope = viewModelScope) { documentId, pageIndex, scrollOffset ->
            handleErrors { repository.savePosition(documentId, pageIndex, scrollOffset) }
        }
    private val connectionFeedbackStore = ConnectionFeedbackStore()
    private val connectionFeedbackController =
        ConnectionFeedbackController(
            scope = viewModelScope,
            store = connectionFeedbackStore,
            panels = referencePanelController,
            persist = { source, target, feedback -> passageConnections.setConnectionFeedback(source, target, feedback) },
            categoryOf = ::categoryLabelForDocument,
            failureNotice = { notice(R.string.feedback_save_failed) },
            onCompleted = { completion ->
                val payload = completion.payload
                EntangleTelemetry.clientOrNull()?.onConnectionFeedbackAction(
                    retrievalRequestId = payload.retrievalRequestId,
                    connectionId = payload.connectionId,
                    statementId = payload.statementId,
                    vote = payload.vote,
                    feedbackReason = payload.feedbackReason,
                    channel = payload.channel,
                    rank = payload.rank,
                    retrievalMode = payload.retrievalMode,
                    sourceDocumentId = payload.sourceDocumentId,
                    targetDocumentId = payload.targetDocumentId,
                    sourceCategory = payload.sourceCategory,
                    targetCategory = payload.targetCategory,
                )
                if (completion.feedback != null) {
                    profileStatsStore.recordFeedbackSubmitted()
                    refreshProfileAndStats()
                }
                AppDiagnostics.recordConnectionFeedback(
                    completion.interactionId,
                    completion.sourcePassage,
                    completion.reference,
                    completion.feedback,
                )
                refreshTelemetryStatus()
            },
        )
    private var activeInteractionId: String? = null
    private val bottomReaderSession =
        BottomReaderSession(
            now = { SystemClock.elapsedRealtime() },
            onClosed = { passage, dwellMs -> AppDiagnostics.recordBottomReaderClosed(passage, dwellMs) },
        )
    private val readingClock =
        ReadingSessionClock(
            scope = viewModelScope,
            now = { SystemClock.elapsedRealtime() },
            currentDocument = ::currentReadingBook,
            onElapsed = { documentId, documentTitle, elapsedMs ->
                profileStatsStore.recordReadingDuration(documentId, documentTitle, elapsedMs)
                refreshProfileAndStats()
            },
        )

    private var semanticWorkInfos = emptyList<WorkInfo>()

    init {
        AppDiagnostics.init(application)
        EntangleTelemetry.setActiveRetrievalMode(mutableState.value.readingSettings.semanticRetrievalMode)
        refreshProfileAndStats()
        viewModelScope.launch {
            runCatching { repository.setSemanticRetrievalMode(mutableState.value.readingSettings.semanticRetrievalMode) }
            refreshTelemetryStatus()
        }
        viewModelScope.launch {
            handleErrors {
                val firstBatch = repository.backfillPassageAssertions()
                var processed = firstBatch
                while (processed == 32) {
                    yield()
                    processed = repository.backfillPassageAssertions()
                }
                if (firstBatch > 0) {
                    mutableState.update { it.copy(knowledgeRevision = it.knowledgeRevision + 1) }
                }
            }
        }
        viewModelScope.launch {
            handleErrors {
                val status = repository.status()
                var documents = repository.documents()
                val cachedCatalog = catalogCache.all()
                var authorsBackfilled = false
                documents.forEach { document ->
                    val legacyAuthor = cachedCatalog[document.id]?.author?.trim().orEmpty()
                    if (document.author.isNullOrBlank() &&
                        legacyAuthor.isNotEmpty() &&
                        repository.setCatalogAuthor(document.id, legacyAuthor)
                    ) {
                        authorsBackfilled = true
                    }
                    catalogCache.clearLegacyAuthor(document.id)
                }
                if (authorsBackfilled) documents = repository.documents()
                val model = repository.modelInfo()
                val categories = repository.categories()
                val profiles = repository.domainProfiles()
                val scopes = repository.knowledgeScopes()
                val reviews = repository.pendingReviewAssertions()
                val weights = repository.retrievalWeights()
                val termCount = repository.terminologyEntryCount()
                val trails = repository.researchTrails()
                val libraryAnnotations = repository.allAnnotations()
                val cacheBytes = repository.temporaryCacheBytes()
                val localPdfCacheBytes = repository.localPdfCacheBytes()
                repository.migrateCloudPreferences()
                val cloudSummary = repository.cloudSettingsSummary()
                mutableState.update {
                    it.copy(
                        documents = documents,
                        categories = categories,
                        domainProfiles = profiles,
                        knowledgeScopes = scopes,
                        pendingReviews = reviews,
                        retrievalWeights = weights,
                        terminologyEntryCount = termCount,
                        researchTrails = trails,
                        libraryAnnotations = libraryAnnotations,
                        cacheBytes = cacheBytes,
                        localPdfCacheBytes = localPdfCacheBytes,
                        installedPackageBytes = repository.coreAppBytes(),
                        libraryIndexBytes = repository.libraryIndexBytes(),
                        optionalModelBytes = repository.optionalModelBytes(),
                        offlinePins = repository.pinnedDocuments(),
                        cloudSettings = cloudSummary,
                        cloudBusy = savedState.get<String>("driveAuthorization") != null,
                        onboardingInProgress = savedState.get<Boolean>("onboardingInProgress") ?: documents.isEmpty(),
                        bookFolders = preferences.readFolders(),
                        catalogMetadata = catalogCache.all(),
                        model = model,
                        loading = false,
                        engineSummary =
                            "Rust ${status.engineVersion} · SQLite schema ${status.schemaVersion} · " +
                                "FTS5 ${if (status.fts5Enabled) "ready" else "unavailable"}",
                    )
                }
                val initialUncategorized =
                    documents.filter { it.categoryId == null && it.cachedLocally && catalogCache.get(it.id) == null }
                if (initialUncategorized.isNotEmpty()) {
                    organizeDocumentsAsync(initialUncategorized.map { it to null }, showBanner = false)
                }
                documents
                    .filter {
                        it.cachedLocally &&
                            it.sourceProvider != "google_drive_pending" &&
                            it.ingestionState in setOf("pending", "extracting", "indexing")
                    }.forEach {
                        IngestionWorker.enqueue(application, it.id)
                    }
                repository.scheduleSemanticIndexIfNeeded(followUp = false)
                refreshProfileAndStats()
                documents.find { it.id == savedState.get<String>("documentId") }?.let { openDocumentInternal(it, false) }
                restoreBottomReader()
            }
            mutableState.update { it.copy(loading = false) }
        }
        viewModelScope.launch {
            state
                .map { setOfNotNull(it.selectedDocument?.id, it.bottomReader?.document?.id) }
                .distinctUntilChanged()
                .collect(repository::protectReaderOriginals)
        }
        ttsController.updateSettings(preferences.read())
        viewModelScope.launch {
            ttsModelManager.state.collect { modelState ->
                mutableState.update { it.copy(ttsModels = modelState) }
            }
        }
        viewModelScope.launch {
            ttsController.state.collect { ttsState ->
                mutableState.update { it.copy(tts = ttsState) }
                val selected = mutableState.value.selectedDocument
                if (ttsState.playing && selected != null && selected.id == ttsState.documentId) {
                    val targetPage =
                        if (selected.mediaType == "application/pdf") {
                            val match =
                                activeTtsPassages.find { it.id == ttsState.passageId }
                                    ?: mutableState.value.passages.find { it.id == ttsState.passageId }
                            (match?.pageNumber?.minus(1)) ?: selected.pageIndex
                        } else {
                            ttsState.passageOrdinal
                        }
                    if (targetPage >= 0 && targetPage != selected.pageIndex) {
                        changePage(targetPage)
                    }
                }
            }
        }
        viewModelScope.launch {
            handleErrors { repository.ensureBundledSemanticModel() }
        }
        viewModelScope.launch {
            WorkManager.getInstance(application).getWorkInfosByTagFlow(IngestionWorker.TAG).collect {
                handleErrors { refreshLibrary() }
            }
        }
        viewModelScope.launch {
            var priorPhases = emptyMap<UUID, WorkInfo.State>()
            WorkManager.getInstance(application).getWorkInfosByTagFlow(DriveImportWorker.TAG).collect { jobs ->
                val phases = jobs.associate { it.id to it.state }
                val queued = jobs.count { !it.state.isFinished && it.state != WorkInfo.State.RUNNING }
                val running = jobs.count { it.state == WorkInfo.State.RUNNING }
                val active =
                    jobs.firstNotNullOfOrNull { job ->
                        DriveImportWorker.progress(job).takeIf { job.state == WorkInfo.State.RUNNING }
                    }
                val account = repository.cloudPreferences.accountEmail
                val stopped = jobs.mapNotNull { DriveImportWorker.stopped(application, it, account) }.distinctBy { it.fileId }
                val latestIssue =
                    jobs.firstNotNullOfOrNull { job ->
                        job.outputData.getString("error")?.takeIf { job.id in priorPhases && priorPhases[job.id] != job.state }
                    }
                mutableState.update {
                    it.copy(
                        driveImportsQueued = queued,
                        driveImportsRunning = running,
                        driveImportIssue = latestIssue ?: it.driveImportIssue,
                        activeDriveImport = active,
                        stoppedDriveImports = stopped,
                        cloudSettings = repository.cloudSettingsSummary(),
                    )
                }
                if (phases != priorPhases) {
                    priorPhases = phases
                    handleErrors { refreshLibrary() }
                }
            }
        }
        viewModelScope.launch {
            WorkManager.getInstance(application).getWorkInfosByTagFlow(SemanticIndexWorker.TAG).collect {
                semanticWorkInfos = it
                handleErrors { refreshSemanticProgress() }
            }
        }
    }

    private suspend fun refreshLibrary() {
        val previousDocs = mutableState.value.documents
        val documents = repository.documents()
        val categories = repository.categories()
        val libraryAnnotations = repository.allAnnotations()
        val current = mutableState.value.selectedDocument
        val decision = LibraryRefreshPolicy.decide(previousDocs, documents, current)
        mutableState.update { state ->
            state.copy(
                documents = documents,
                categories = categories,
                libraryAnnotations = libraryAnnotations,
                libraryIndexBytes = repository.libraryIndexBytes(),
                offlinePins = repository.pinnedDocuments(),
                catalogMetadata = catalogCache.all(),
                localPdfCacheBytes = if (decision.cacheChanged) repository.localPdfCacheBytes() else state.localPdfCacheBytes,
                cloudSettings = repository.cloudSettingsSummary(),
                selectedDocument =
                    if (decision.selectedMetadataChanged) {
                        decision.selected?.copy(pageIndex = current?.pageIndex ?: 0, scrollOffset = current?.scrollOffset ?: 0)
                    } else {
                        current
                    },
            )
        }
        if (decision.indexingChanged) refreshSemanticProgress()
        if (decision.readerDataChanged) {
            decision.selected?.let { loadReaderData(it.id) }
        } else if (decision.passageLinksChanged) {
            refreshPassageLinksOnly()
        }
    }

    fun importDocument(
        uri: Uri,
        categoryId: String? = null,
        onImported: (LibraryDocument) -> Unit = {},
    ) {
        importDocuments(listOf(uri), categoryId) { imported ->
            imported.firstOrNull()?.let(onImported)
        }
    }

    fun importDocuments(
        uris: List<Uri>,
        categoryId: String? = null,
        onImported: (List<LibraryDocument>) -> Unit = {},
    ) {
        if (uris.isEmpty() || mutableState.value.importing || mutableState.value.loading) return
        mutableState.update {
            it.copy(
                importing = true,
                error = null,
                importStatus =
                    if (uris.size == 1) notice(R.string.import_adding_book) else notice(R.string.import_adding_books, uris.size),
            )
        }
        viewModelScope.launch {
            try {
                handleErrors {
                    val imported = mutableListOf<LibraryDocument>()
                    for ((index, uri) in uris.withIndex()) {
                        mutableState.update {
                            it.copy(
                                importStatus =
                                    if (uris.size == 1) {
                                        notice(R.string.import_adding_book)
                                    } else {
                                        notice(R.string.import_progress, index + 1, uris.size)
                                    },
                            )
                        }
                        val document = repository.importDocument(uri)
                        preferences.markSourceImported(uri.toString())
                        if (categoryId != null) repository.assignCategory(document.id, categoryId)
                        if (document.ingestionState != "ready") {
                            IngestionWorker.enqueue(getApplication(), document.id)
                        }
                        imported.add(document)
                    }
                    refreshLibrary()
                    if (categoryId == null && imported.isNotEmpty()) {
                        organizeDocumentsAsync(imported.map { it to null }, showBanner = false)
                    }
                    onImported(imported)
                }
            } finally {
                mutableState.update { it.copy(importing = false, importStatus = null) }
            }
        }
    }

    fun importLocalDocument(
        title: String,
        sourceFile: java.io.File,
        mediaType: String,
        skipIndexing: Boolean = true,
        categoryId: String? = null,
        discoverHint: DiscoverCatalogHint? = null,
        onImported: (LibraryDocument) -> Unit = {},
    ) {
        if (mutableState.value.importing || mutableState.value.loading) return
        mutableState.update { it.copy(importing = true, error = null, importStatus = notice(R.string.import_adding, title)) }
        viewModelScope.launch {
            try {
                handleErrors {
                    val document =
                        repository.importLocalFile(
                            title = title,
                            sourceFile = sourceFile,
                            mediaType = mediaType,
                            skipIndexing = skipIndexing,
                        )
                    if (categoryId != null) repository.assignCategory(document.id, categoryId)
                    if (document.ingestionState != "ready") {
                        IngestionWorker.enqueue(getApplication(), document.id)
                    }
                    refreshLibrary()
                    if (categoryId == null) {
                        organizeDocumentsAsync(listOf(document to discoverHint), showBanner = false)
                    }
                    onImported(document)
                }
            } finally {
                mutableState.update { it.copy(importing = false, importStatus = null) }
            }
        }
    }

    fun enableDocumentIndexing(document: LibraryDocument) {
        viewModelScope.launch {
            handleErrors {
                repository.enableIndexing(document.id)
                IngestionWorker.enqueue(getApplication(), document.id)
                refreshLibrary()
            }
        }
    }

    fun addBookFolder(treeUri: Uri) {
        val app = getApplication<Application>()
        runCatching {
            app.contentResolver.takePersistableUriPermission(
                treeUri,
                Intent.FLAG_GRANT_READ_URI_PERMISSION,
            )
        }
        val label = FolderScanner.folderLabel(treeUri)
        preferences.addFolder(treeUri.toString(), label)
        mutableState.update { it.copy(bookFolders = preferences.readFolders()) }
        rescanFolders()
    }

    fun removeBookFolder(uri: String) {
        preferences.removeFolder(uri)
        mutableState.update { it.copy(bookFolders = preferences.readFolders()) }
    }

    fun rescanFolders() {
        val folders = preferences.readFolders()
        if (folders.isEmpty() || mutableState.value.folderScanning || mutableState.value.importing) return
        mutableState.update { it.copy(folderScanning = true, importStatus = notice(R.string.import_scanning_folders), error = null) }
        viewModelScope.launch {
            try {
                handleErrors {
                    val existingTitles =
                        mutableState.value.documents
                            .map { it.title.lowercase() }
                            .toMutableSet()
                    val knownKeys = preferences.importedSourceKeys().toMutableSet()
                    var added = 0
                    val importedDocs = mutableListOf<LibraryDocument>()
                    for (folder in folders) {
                        val treeUri = Uri.parse(folder.uri)
                        val found = FolderScanner.scanTree(getApplication(), treeUri)
                        for (file in found) {
                            val uriKey = file.uri.toString()
                            if (!FolderImportPolicy.isNew(uriKey, file.dedupKey, file.displayName, knownKeys, existingTitles)) {
                                continue
                            }
                            runCatching {
                                val doc = repository.importDocumentWithName(file.uri, file.displayName)
                                preferences.markSourceImported(uriKey)
                                preferences.markSourceImported(file.dedupKey)
                                knownKeys.addAll(FolderImportPolicy.keysAfterImport(uriKey, file.dedupKey))
                                existingTitles.add(file.displayName.lowercase())
                                if (doc.ingestionState != "ready") {
                                    IngestionWorker.enqueue(getApplication(), doc.id)
                                }
                                importedDocs += doc
                                added += 1
                                mutableState.update { it.copy(importStatus = notice(R.string.import_folder_books_imported, added)) }
                            }
                        }
                    }
                    if (added > 0) {
                        refreshLibrary()
                        organizeDocumentsAsync(importedDocs.map { it to null }, showBanner = false)
                    }
                }
            } finally {
                mutableState.update { it.copy(folderScanning = false, importStatus = null) }
            }
        }
    }

    fun clearAppCache() {
        viewModelScope.launch {
            handleErrors {
                val remaining = repository.clearTemporaryCache()
                mutableState.update { it.copy(cacheBytes = remaining) }
            }
        }
    }

    fun updateReadingSettings(settings: ReadingSettings) {
        val previousMode = mutableState.value.readingSettings.semanticRetrievalMode
        preferences.save(settings)
        mutableState.update { it.copy(readingSettings = settings) }
        ttsController.updateSettings(settings)
        if (settings.semanticRetrievalMode != previousMode) {
            setSemanticRetrievalMode(settings.semanticRetrievalMode)
        }
    }

    fun refreshTelemetryStatus() {
        mutableState.update { it.copy(telemetryStatus = EntangleTelemetry.statusSnapshot()) }
    }

    fun setTelemetryEnabled(enabled: Boolean) {
        EntangleTelemetry.setTelemetryEnabled(enabled)
        refreshTelemetryStatus()
    }

    fun setTesterAlias(alias: String) {
        EntangleTelemetry.setTesterAlias(alias)
        refreshTelemetryStatus()
    }

    fun saveUserProfile(
        displayName: String,
        dailyGoalMinutes: Int = mutableState.value.userProfile.dailyGoalMinutes,
    ) {
        val installId = EntangleTelemetry.installId()
        val previousProfileId = mutableState.value.userProfile.profileId
        val saved = profileStatsStore.saveProfile(displayName, dailyGoalMinutes, installId)
        val currentAlias = EntangleTelemetry.testerAlias()
        if (BuildConfig.DEBUG &&
            (
                saved.displayName.isNotBlank() ||
                    currentAlias == BuildConfig.TELEMETRY_TESTER_ALIAS ||
                    currentAlias == previousProfileId
            )
        ) {
            EntangleTelemetry.setTesterAlias(saved.profileId)
        }
        refreshProfileAndStats()
        refreshTelemetryStatus()
    }

    fun resetReadingStats() {
        profileStatsStore.resetStats()
        refreshProfileAndStats()
    }

    fun setAppForeground(foreground: Boolean) {
        if (readingClock.setForeground(foreground) && foreground) onAppUpdateResume()
    }

    fun setReaderSessionActive(active: Boolean) {
        readingClock.setSessionActive(active)
    }

    private fun currentReadingBook(): Pair<String?, String?> {
        val state = mutableState.value
        val doc = state.bottomReader?.document ?: state.selectedDocument
        return doc?.id to doc?.title
    }

    private fun refreshProfileAndStats() {
        val installId = EntangleTelemetry.installId()
        val profile = profileStatsStore.profile(installId)
        val liveTitles = mutableState.value.documents.associate { it.id to it.title }
        val stats = profileStatsStore.summary(liveTitles)
        mutableState.update { it.copy(userProfile = profile, readingStats = stats) }
    }

    fun setSemanticRetrievalMode(mode: String) {
        val normalized = mode.trim().uppercase().ifBlank { "FP32_EXACT" }
        val current = mutableState.value.readingSettings
        if (current.semanticRetrievalMode != normalized) {
            val updated = current.copy(semanticRetrievalMode = normalized)
            preferences.save(updated)
            mutableState.update { it.copy(readingSettings = updated) }
        }
        EntangleTelemetry.setActiveRetrievalMode(normalized)
        refreshTelemetryStatus()
        viewModelScope.launch {
            runCatching { repository.setSemanticRetrievalMode(normalized) }
        }
    }

    fun flushTelemetryNow() {
        EntangleTelemetry.flushAsync()
        refreshTelemetryStatus()
    }

    fun clearTelemetryData() {
        EntangleTelemetry.clearLocalData()
        refreshTelemetryStatus()
    }

    fun exportFeedbackEvaluationJson(): String = EntangleTelemetry.exportFeedbackEvaluationJson()

    fun exportSingleConnectionDiagnosticJson(
        reference: ContextualReference,
        userConsentedLocalOnly: Boolean,
    ): String? {
        val panel = mutableState.value.referencePanel ?: return null
        val source = panel.sourcePassage ?: return null
        val client = EntangleTelemetry.clientOrNull() ?: return null
        val rank =
            if (reference.rankIndex > 0) {
                reference.rankIndex
            } else {
                (panel.references.indexOfFirst { it.id == reference.id }.takeIf { it >= 0 } ?: 0) + 1
            }
        val connId = reference.resolvedConnectionId(source.id)
        val stmtId = reference.resolvedStatementId(connId, rank)
        return client.exportSingleConnectionDiagnosticJson(
            retrievalRequestId = panel.retrievalRequestId.ifBlank { activeInteractionId.orEmpty() },
            connectionId = connId,
            statementId = stmtId,
            channel = reference.discoveryChannel,
            rank = rank,
            retrievalMode = panel.retrievalMode,
            sourceDocumentId = source.documentId,
            targetDocumentId = reference.location.documentId,
            sourcePassageId = source.id,
            targetPassageId = reference.id,
            relationshipType = reference.relationshipType ?: "UNKNOWN",
            verificationStatus = reference.verificationStatus,
            score = reference.score,
            sourceExcerpt = source.text,
            targetExcerpt = reference.excerpt,
            explanation = reference.explanation,
            userConsentedLocalOnly = userConsentedLocalOnly,
        )
    }

    private fun categoryLabelForDocument(documentId: String): String {
        val docs = mutableState.value.documents
        val doc = docs.find { it.id == documentId } ?: return "Uncategorized"
        val categories = mutableState.value.categories
        return categories.find { it.id == doc.categoryId }?.name ?: "Uncategorized"
    }

    fun createCategory(name: String) {
        if (mutableState.value.categories.any { it.name.equals(name.trim(), ignoreCase = true) }) {
            mutableState.update { it.copy(error = notice(R.string.error_category_exists)) }
            return
        }
        viewModelScope.launch {
            handleErrors {
                repository.createCategory(name.trim())
                refreshLibrary()
            }
        }
    }

    fun removeCategory(id: String) {
        viewModelScope.launch {
            handleErrors {
                repository.removeCategory(id)
                refreshLibrary()
            }
        }
    }

    fun assignCategory(
        document: LibraryDocument,
        categoryId: String?,
    ) {
        viewModelScope.launch {
            handleErrors {
                repository.assignCategory(document.id, categoryId)
                refreshLibrary()
            }
        }
    }

    fun updateDocumentDetails(
        documentId: String,
        update: DocumentDetailsUpdate,
    ) {
        viewModelScope.launch {
            handleErrors {
                repository.updateDocumentDetails(documentId, update)
                refreshLibrary()
            }
        }
    }

    fun setDocumentProgressFraction(
        documentId: String,
        fraction: Float,
    ) {
        if (!fraction.isFinite()) return
        val normalized = fraction.coerceIn(0f, 1f).toDouble()
        if (mutableState.value.selectedDocument
                ?.takeIf { it.id == documentId }
                ?.savedProgressFraction == normalized
        ) {
            return
        }
        mutableState.update { state ->
            state.copy(
                selectedDocument =
                    state.selectedDocument?.takeIf { it.id == documentId }?.copy(savedProgressFraction = normalized),
                documents =
                    state.documents.map {
                        if (it.id == documentId) it.copy(savedProgressFraction = normalized) else it
                    },
            )
        }
        if (isStreamDocumentId(documentId)) return
        viewModelScope.launch {
            runCatching {
                repository.setDocumentProgressFraction(documentId, normalized)
            }
        }
    }

    fun autoOrganizeLibrary(forceRetry: Boolean = true) {
        val docs =
            mutableState.value.documents.filter { doc ->
                doc.categoryId == null || forceRetry
            }
        if (docs.isEmpty()) return
        organizeDocumentsAsync(docs.map { it to null }, showBanner = true)
    }

    private fun organizeDocumentsAsync(
        targets: List<Pair<LibraryDocument, DiscoverCatalogHint?>>,
        showBanner: Boolean,
    ) {
        organizeCoordinator.organize(
            targets = targets,
            showBanner = showBanner,
            onlineLookupEnabled = mutableState.value.readingSettings.onlineCatalogLookup,
        )
    }

    private fun loadPassageLinks() {
        val document = mutableState.value.selectedDocument ?: return
        val targetKey = document.id to document.pageIndex
        val sameTarget = cachedBoundsKey == targetKey
        linksJob.cancel()
        if (!sameTarget) {
            boundsJob.cancel()
            cachedBoundsKey = null
            mutableState.update {
                it.copy(
                    passageLinks = emptyList(),
                    pdfPassageBounds = emptyList(),
                    passages = if (document.mediaType == "application/pdf") emptyList() else it.passages,
                )
            }
        }
        linksJob.launch {
            handleErrors {
                val links =
                    if (document.mediaType == "application/pdf") {
                        repository.passageLinks(document.id, document.pageIndex + 1)
                    } else {
                        mutableState.value.passages
                            .find { it.documentId == document.id && it.ordinal == document.pageIndex }
                            ?.let { repository.passageLinksForPassage(it.id) }
                            .orEmpty()
                    }
                val pagePassages =
                    if (document.mediaType == "application/pdf") {
                        repository.passages(document.id, document.pageIndex + 1)
                    } else {
                        emptyList()
                    }
                val fallbackCount =
                    if (document.mediaType == "application/pdf" &&
                        mutableState.value.pdfFallbackDocumentId != document.id
                    ) {
                        maxOf(repository.indexedPdfPageCount(document.id), document.pageIndex + 1)
                    } else {
                        null
                    }
                val current = mutableState.value.selectedDocument
                if (current?.id == document.id && current.pageIndex == document.pageIndex) {
                    mutableState.update { state ->
                        state.copy(
                            passageLinks = links,
                            passages = if (document.mediaType == "application/pdf") pagePassages else state.passages,
                            pdfFallbackDocumentId = if (fallbackCount != null) document.id else state.pdfFallbackDocumentId,
                            pdfFallbackPageCount = fallbackCount ?: state.pdfFallbackPageCount,
                        )
                    }
                    schedulePdfBoundsIfReady(current)
                }
            }
        }
    }

    private fun refreshPassageLinksOnly() {
        val document = mutableState.value.selectedDocument ?: return
        viewModelScope.launch {
            handleErrors {
                val links =
                    if (document.mediaType == "application/pdf") {
                        repository.passageLinks(document.id, document.pageIndex + 1)
                    } else {
                        mutableState.value.passages
                            .find { it.documentId == document.id && it.ordinal == document.pageIndex }
                            ?.let { repository.passageLinksForPassage(it.id) }
                            .orEmpty()
                    }
                val current = mutableState.value.selectedDocument
                if (current?.id == document.id && current.pageIndex == document.pageIndex) {
                    mutableState.update { it.copy(passageLinks = links) }
                }
            }
        }
    }

    private fun schedulePdfBoundsIfReady(document: LibraryDocument) {
        val state = mutableState.value
        val request =
            PdfBoundsRequest(
                document = document,
                selected = state.selectedDocument,
                passages = state.passages,
                preview = state.preview,
                cachedKey = cachedBoundsKey,
                existingBounds = state.pdfPassageBounds,
                sdkInt = Build.VERSION.SDK_INT,
            )
        if (!PdfBoundsPolicy.shouldCompute(request)) return
        val pagePassages = request.pagePassages
        val targetKey = request.targetKey
        boundsJob.cancel()
        boundsJob.launch {
            val bounds = computePdfBoundsSafely(document, pagePassages)
            val after = mutableState.value.selectedDocument
            if (after?.id == document.id && after.pageIndex == document.pageIndex) {
                if (bounds.isNotEmpty()) cachedBoundsKey = targetKey
                android.util.Log.d(
                    "EntanglePdf",
                    "bounds doc=${document.id.take(8)} page=${document.pageIndex + 1} " +
                        "passages=${pagePassages.size} mapped=${bounds.count { it.bounds.isNotEmpty() }} " +
                        "links=${mutableState.value.passageLinks.size}",
                )
                mutableState.update { it.copy(pdfPassageBounds = bounds) }
            }
        }
    }

    private suspend fun computePdfBoundsSafely(
        document: LibraryDocument,
        pagePassages: List<SourcePassage>,
    ): List<PdfPassageBounds> =
        try {
            PdfRendererGate.withReaderPriority {
                loadPdfPassageBounds(document, pagePassages) { doc ->
                    repository.openPdfDescriptor(doc)
                }
            }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (error: Exception) {
            android.util.Log.w("EntanglePdf", "bounds failed page=${document.pageIndex + 1}: ${error.message}")
            emptyList()
        }

    fun updateOpenRouter(settings: OpenRouterSettings) {
        val selected = mutableState.value.openRouterModels.find { it.id == settings.modelId }
        val updated =
            settings.copy(
                hasKey = openRouterPreferences.settings().hasKey,
                modelId = if (settings.freeOnly && selected?.free == false) "" else settings.modelId,
            )
        val resolved = updated.copy(enabled = updated.enabled && updated.hasKey && updated.modelId.isNotBlank())
        openRouterPreferences.save(resolved)
        mutableState.update { it.copy(openRouter = resolved) }
    }

    fun saveOpenRouterKey(key: String) {
        if (mutableState.value.openRouterKeySaving) return
        mutableState.update { it.copy(openRouterKeySaving = true, openRouterNotice = null) }
        viewModelScope.launch {
            try {
                kotlinx.coroutines.withContext(Dispatchers.IO) { openRouterPreferences.saveKey(key) }
                mutableState.update {
                    it.copy(
                        openRouter = openRouterPreferences.settings(),
                        openRouterNotice = notice(R.string.openrouter_key_saved),
                    )
                }
                loadOpenRouterModels()
            } catch (error: Exception) {
                mutableState.update { it.copy(openRouterNotice = error.message ?: notice(R.string.openrouter_key_save_failed)) }
            } finally {
                mutableState.update { it.copy(openRouterKeySaving = false) }
            }
        }
    }

    fun removeOpenRouterKey() {
        stopPassageReview()
        openRouterPreferences.removeKey()
        mutableState.update {
            it.copy(
                openRouter = openRouterPreferences.settings(),
                openRouterNotice = notice(R.string.openrouter_key_removed),
            )
        }
        viewModelScope.launch { openRouterConnector.clearCachedReviews() }
    }

    fun loadOpenRouterModels() {
        openRouterJob.cancel()
        mutableState.update { it.copy(openRouterLoading = true, openRouterNotice = null) }
        openRouterJob.launch {
            try {
                val models = openRouterConnector.models()
                mutableState.update {
                    it.copy(
                        openRouterModels = models,
                        openRouterNotice = notice(R.string.openrouter_models_updated),
                    )
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                mutableState.update {
                    it.copy(
                        openRouterNotice =
                            error.message ?: notice(R.string.openrouter_models_load_failed),
                    )
                }
            } finally {
                mutableState.update { it.copy(openRouterLoading = false) }
            }
        }
    }

    fun testOpenRouterConnection() {
        if (mutableState.value.openRouterLoading) return
        mutableState.update { it.copy(openRouterLoading = true, openRouterNotice = null) }
        openRouterJob.launch {
            try {
                openRouterConnector.testConnection()
                mutableState.update { it.copy(openRouterNotice = notice(R.string.openrouter_ready)) }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                mutableState.update { it.copy(openRouterNotice = error.message ?: notice(R.string.openrouter_connection_failed)) }
            } finally {
                mutableState.update { it.copy(openRouterLoading = false) }
            }
        }
    }

    fun findPassageRelations(passage: SourcePassage) {
        dismissWordLookup()
        val state = mutableState.value
        val panel = state.referencePanel
        val returnReader = state.bottomReader.takeIf { panel == null }
        if (panel == null && returnReader == null) selectPassage(passage)
        val previous =
            if (panel?.reviewLoading == true) {
                panel.copy(reviewLoading = false, reviewRetryable = true, reviewNotice = notice(R.string.review_paused))
            } else {
                panel
            }
        loadPassageRelations(passage, state.readingSettings.otherBooksOnly, previous, returnReader)
    }

    fun toggleOtherBooks() {
        val panel = mutableState.value.referencePanel ?: return
        val passage = panel.sourcePassage ?: return
        val otherBooksOnly = !panel.otherBooksOnly
        updateReadingSettings(mutableState.value.readingSettings.copy(otherBooksOnly = otherBooksOnly))
        loadPassageRelations(passage, otherBooksOnly, panel.previous, panel.returnReader)
    }

    private fun loadPassageRelations(
        passage: SourcePassage,
        otherBooksOnly: Boolean,
        previous: ReferencePanelState?,
        returnReader: BottomReaderState?,
    ) {
        referenceJob.cancel()
        val domainName =
            mutableState.value.domainProfiles
                .find { it.id == mutableState.value.readingSettings.activeDomainId }
                ?.name
        val retrievalRequestId = EntangleTelemetry.newRetrievalRequestId()
        val interactionId = AppDiagnostics.recordPassageDoubleTapped(passage, domainName, otherBooksOnly) ?: retrievalRequestId
        profileStatsStore.recordConnectionExplored(passage.documentId, passage.documentTitle)
        refreshProfileAndStats()
        activeInteractionId = retrievalRequestId
        val activeMode = mutableState.value.readingSettings.semanticRetrievalMode
        val sourceCategory = categoryLabelForDocument(passage.documentId)
        val started = android.os.SystemClock.elapsedRealtime()
        EntangleTelemetry.clientOrNull()?.onRetrievalStarted(
            retrievalRequestId = retrievalRequestId,
            sourceDocumentId = passage.documentId,
            sourcePassageId = passage.id,
            sourceCategory = sourceCategory,
            retrievalMode = activeMode,
            candidatePoolSize = 500,
            otherBooksOnly = otherBooksOnly,
        )
        mutableState.update {
            it.copy(
                referencePanel =
                    ReferencePanelState(
                        concept = "Passage connections",
                        references = emptyList(),
                        selectedReferenceId = null,
                        isLoading = true,
                        sourcePassage = passage,
                        previous = previous,
                        returnReader = returnReader,
                        otherBooksOnly = otherBooksOnly,
                        feedbackSaving = connectionFeedbackStore.feedbackSavingFor(passage.id),
                        retrievalRequestId = retrievalRequestId,
                        retrievalMode = activeMode,
                    ),
            )
        }
        referenceJob.launch {
            try {
                val reviewCandidates =
                    connectionFeedbackStore.withLock {
                        val outcome = passageConnections.groupedPassageRelationsProfiled(passage.id, otherBooksOnly, 8)
                        val rawGrouped = outcome?.grouped
                        val rawFallback =
                            if (rawGrouped == null) {
                                passageConnections.passageRelations(passage.id, otherBooksOnly)
                            } else {
                                rawGrouped.itemsForGroup(ConnectionGroup.ALL).ifEmpty {
                                    passageConnections.passageRelations(passage.id, otherBooksOnly)
                                }
                            }
                        val rankById = LinkedHashMap<String, Int>(rawFallback.size)
                        rawFallback.forEachIndexed { idx, ref -> rankById[ref.id] = idx + 1 }

                        fun annotateRef(
                            ref: ContextualReference,
                            fallbackRank: Int,
                        ): ContextualReference {
                            val r = rankById[ref.id] ?: fallbackRank
                            val connId = ref.resolvedConnectionId(passage.id)
                            val stmtId = ref.resolvedStatementId(connId, r)
                            val existingFb = EntangleTelemetry.clientOrNull()?.feedbackStore?.getRecord(connId)
                            return ref.copy(
                                connectionId = connId,
                                statementId = stmtId,
                                rankIndex = r,
                                feedbackReason = existingFb?.feedbackReason ?: ref.feedbackReason,
                            )
                        }
                        val fallbackReferences =
                            rawFallback.mapIndexed { idx, ref -> annotateRef(ref, idx + 1) }
                        val grouped =
                            rawGrouped?.copy(
                                relatedRelationships = rawGrouped.relatedRelationships.mapIndexed { idx, r -> annotateRef(r, idx + 1) },
                                sameConcept = rawGrouped.sameConcept.mapIndexed { idx, r -> annotateRef(r, idx + 1) },
                                similarMeaning = rawGrouped.similarMeaning.mapIndexed { idx, r -> annotateRef(r, idx + 1) },
                                samePhrase = rawGrouped.samePhrase.mapIndexed { idx, r -> annotateRef(r, idx + 1) },
                                lexicalMatches = rawGrouped.lexicalMatches.mapIndexed { idx, r -> annotateRef(r, idx + 1) },
                                bibliographic = rawGrouped.bibliographic.mapIndexed { idx, r -> annotateRef(r, idx + 1) },
                            )
                        val sourceConcepts =
                            grouped?.sourceConcepts?.ifEmpty {
                                if (previous != null) repository.conceptsForPassage(passage.id) else emptyList()
                            } ?: if (previous != null) repository.conceptsForPassage(passage.id) else emptyList()
                        val elapsed = android.os.SystemClock.elapsedRealtime() - started
                        val profile = outcome?.profile
                        val resolvedMode = profile?.semanticMode ?: activeMode
                        val channelCounts =
                            linkedMapOf(
                                "TYPED_ASSERTION" to (grouped?.relatedRelationships?.size ?: 0),
                                "CONCEPT_MATCH" to (grouped?.sameConcept?.size ?: 0),
                                "SEMANTIC_SIMILARITY" to (grouped?.similarMeaning?.size ?: 0),
                                "SHARED_PHRASE" to (grouped?.samePhrase?.size ?: 0),
                                "LEXICAL_BM25" to (grouped?.lexicalMatches?.size ?: 0),
                                "BIBLIOGRAPHIC" to (grouped?.bibliographic?.size ?: 0),
                            )
                        val client = EntangleTelemetry.clientOrNull()
                        channelCounts.forEach { (ch, count) ->
                            client?.onRetrievalChannelCompleted(
                                retrievalRequestId = retrievalRequestId,
                                channel = ch,
                                resultCount = count,
                                durationMs = profile?.channelDurationsMs?.get(ch) ?: 0.0,
                                retrievalMode = resolvedMode,
                                candidateCount = if (ch == "SEMANTIC_SIMILARITY") (profile?.semanticCandidateCount ?: count) else count,
                            )
                        }
                        client?.onRetrievalCompleted(
                            retrievalRequestId = retrievalRequestId,
                            sourceDocumentId = passage.documentId,
                            sourcePassageId = passage.id,
                            sourceCategory = sourceCategory,
                            retrievalMode = resolvedMode,
                            candidatePoolSize = profile?.candidatePoolSize ?: 500,
                            binaryCandidateCount = profile?.binaryCandidateCount ?: 0,
                            semanticCandidateCount = profile?.semanticCandidateCount ?: (grouped?.similarMeaning?.size ?: 0),
                            totalResults = fallbackReferences.size,
                            uniqueTargetBooks = fallbackReferences.map { it.location.documentId }.distinct().size,
                            channelCounts = channelCounts,
                            binaryScanMs = profile?.binaryScanMs ?: 0.0,
                            int8RerankMs = profile?.int8RerankMs ?: 0.0,
                            groupedRetrievalMs = profile?.totalMs ?: elapsed.toDouble(),
                            totalDurationMs = elapsed.toDouble(),
                            usedHybridIndex = profile?.usedHybridIndex ?: false,
                            cacheHit = profile?.cacheHit ?: false,
                        )
                        refreshTelemetryStatus()
                        val configuration = mutableState.value.openRouter
                        val candidates =
                            if (configuration.enabled && configuration.hasKey && configuration.modelId.isNotBlank()) {
                                fallbackReferences.filter {
                                    it.citations.isEmpty() && it.feedback != ConnectionFeedback.UNHELPFUL
                                }
                            } else {
                                emptyList()
                            }
                        updateReferencePanel {
                            it.copy(
                                concept =
                                    if (passage.documentTitle.isNotBlank()) {
                                        passage.documentTitle + (passage.pageNumber?.let { p -> " · p.$p" } ?: "")
                                    } else {
                                        "Passage connections"
                                    },
                                references = fallbackReferences,
                                grouped = grouped,
                                sourceConcepts = sourceConcepts,
                                isLoading = false,
                                reviewLoading = candidates.isNotEmpty(),
                                retrievalMillis = elapsed,
                                cacheHit = profile?.cacheHit ?: false,
                                retrievalMode = resolvedMode,
                            )
                        }
                        AppDiagnostics.recordConnectionsShown(
                            interactionId,
                            passage,
                            fallbackReferences,
                            grouped,
                            elapsed,
                        )
                        candidates
                    }
                if (reviewCandidates.isNotEmpty()) reviewReferences(passage, reviewCandidates)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (err: Exception) {
                val elapsed = (android.os.SystemClock.elapsedRealtime() - started).toDouble()
                EntangleTelemetry.clientOrNull()?.onRetrievalFailed(
                    retrievalRequestId = retrievalRequestId,
                    sourceDocumentId = passage.documentId,
                    retrievalMode = activeMode,
                    failureCategory = classifyExceptionFailure(err),
                    durationMs = elapsed,
                    throwable = err,
                )
                updateReferencePanel { it.copy(isLoading = false, error = notice(R.string.connections_load_failed)) }
            }
        }
    }

    fun recordConnectionResultsRendered(
        panel: ReferencePanelState,
        visibleReferences: List<ContextualReference>,
    ) {
        val reqId = panel.retrievalRequestId.ifBlank { return }
        val sourceDocId = panel.sourcePassage?.documentId ?: return
        val counts = visibleReferences.groupingBy { it.discoveryChannel }.eachCount()
        EntangleTelemetry.clientOrNull()?.onConnectionResultsRendered(
            retrievalRequestId = reqId,
            totalReturnedResults = visibleReferences.size,
            resultsPerChannel = counts,
            retrievalDurationMs = (panel.retrievalMillis ?: 0L).toDouble(),
            retrievalMode = panel.retrievalMode,
            sourceCategory = categoryLabelForDocument(sourceDocId),
        )
    }

    fun recordConnectionResultImpressed(
        reference: ContextualReference,
        rank: Int,
        visibilityRatio: Float,
        dwellDurationMs: Long,
    ) {
        val panel = mutableState.value.referencePanel ?: return
        val sourcePassage = panel.sourcePassage ?: return
        val reqId = panel.retrievalRequestId.ifBlank { activeInteractionId ?: return }
        val connId = reference.resolvedConnectionId(sourcePassage.id)
        val stmtId = reference.resolvedStatementId(connId, rank)
        EntangleTelemetry.clientOrNull()?.onConnectionResultImpressed(
            retrievalRequestId = reqId,
            connectionId = connId,
            statementId = stmtId,
            channel = reference.discoveryChannel,
            rank = rank,
            sourceDocumentId = sourcePassage.documentId,
            targetDocumentId = reference.location.documentId,
            sourceCategory = categoryLabelForDocument(sourcePassage.documentId),
            targetCategory = categoryLabelForDocument(reference.location.documentId),
            retrievalMode = panel.retrievalMode,
            visibilityRatio = visibilityRatio,
            dwellDurationMs = dwellDurationMs,
        )
    }

    fun recordConnectionStatementOpened(
        reference: ContextualReference,
        rank: Int,
        statementIndex: Int,
    ) {
        val panel = mutableState.value.referencePanel ?: return
        val sourcePassage = panel.sourcePassage ?: return
        val reqId = panel.retrievalRequestId.ifBlank { activeInteractionId ?: return }
        val connId = reference.resolvedConnectionId(sourcePassage.id)
        val stmtId = reference.resolvedStatementId(connId, rank)
        EntangleTelemetry.clientOrNull()?.onConnectionStatementOpened(
            retrievalRequestId = reqId,
            connectionId = connId,
            statementId = stmtId,
            channel = reference.discoveryChannel,
            rank = rank,
            sourceDocumentId = sourcePassage.documentId,
            targetDocumentId = reference.location.documentId,
            retrievalMode = panel.retrievalMode,
            statementIndex = statementIndex,
        )
    }

    fun dismissConnectionResult(targetId: String) {
        val panel = mutableState.value.referencePanel ?: return
        val sourcePassage = panel.sourcePassage ?: return
        val ref = panel.references.find { it.id == targetId } ?: return
        val reqId = panel.retrievalRequestId.ifBlank { activeInteractionId.orEmpty() }
        val rank =
            if (ref.rankIndex > 0) {
                ref.rankIndex
            } else {
                (panel.references.indexOfFirst { it.id == targetId }.takeIf { it >= 0 } ?: 0) + 1
            }
        val connId = ref.resolvedConnectionId(sourcePassage.id)
        val stmtId = ref.resolvedStatementId(connId, rank)
        EntangleTelemetry.clientOrNull()?.onConnectionResultDismissed(
            retrievalRequestId = reqId,
            connectionId = connId,
            statementId = stmtId,
            channel = ref.discoveryChannel,
            rank = rank,
            sourceDocumentId = sourcePassage.documentId,
            targetDocumentId = ref.location.documentId,
            retrievalMode = panel.retrievalMode,
        )
        mutableState.update { state ->
            state.copy(
                referencePanel =
                    state.referencePanel?.let { p ->
                        p.copy(
                            dismissedReferenceIds = p.dismissedReferenceIds + targetId,
                            selectedReferenceId = if (p.selectedReferenceId == targetId) null else p.selectedReferenceId,
                        )
                    },
            )
        }
    }

    fun setConnectionFeedbackReason(
        target: String,
        vote: ConnectionFeedback,
        reason: String,
    ) {
        val panel = mutableState.value.referencePanel ?: return
        val sourcePassage = panel.sourcePassage ?: return
        val selection = ReferenceSelection.from(panel, target) ?: return
        val targetRef = selection.reference
        val payload =
            ConnectionFeedbackPayload
                .from(
                    panel = panel,
                    selection = selection,
                    sourcePassage = sourcePassage,
                    feedback = vote,
                    interactionId = panel.retrievalRequestId.ifBlank { activeInteractionId.orEmpty() },
                    categoryOf = ::categoryLabelForDocument,
                ).copy(feedbackReason = reason)
        EntangleTelemetry.clientOrNull()?.onConnectionFeedbackAction(
            retrievalRequestId = payload.retrievalRequestId,
            connectionId = payload.connectionId,
            statementId = payload.statementId,
            vote = payload.vote,
            feedbackReason = payload.feedbackReason,
            channel = payload.channel,
            rank = payload.rank,
            retrievalMode = payload.retrievalMode,
            sourceDocumentId = payload.sourceDocumentId,
            targetDocumentId = payload.targetDocumentId,
            sourceCategory = payload.sourceCategory,
            targetCategory = payload.targetCategory,
        )
        mutableState.update { state ->
            state.copy(
                referencePanel =
                    state.referencePanel?.withUpdatedReference(target) {
                        it.copy(feedback = vote, feedbackReason = reason)
                    },
            )
        }
        refreshTelemetryStatus()
    }

    fun setConnectionFeedback(
        target: String,
        feedback: ConnectionFeedback?,
    ) {
        connectionFeedbackController.submit(target, feedback, activeInteractionId)
    }

    fun stopPassageReview() {
        if (mutableState.value.referencePanel?.reviewLoading != true) return
        referenceJob.cancel()
        mutableState.update { state ->
            state.copy(
                referencePanel =
                    state.referencePanel?.copy(
                        reviewLoading = false,
                        reviewNotice = notice(R.string.review_stopped),
                        reviewRetryable = true,
                    ),
            )
        }
    }

    fun retryPassageReview() {
        val panel = mutableState.value.referencePanel ?: return
        val source = panel.sourcePassage ?: return
        val candidates = panel.references.filter { it.citations.isEmpty() && it.feedback != ConnectionFeedback.UNHELPFUL }
        if (!panel.reviewRetryable || panel.reviewLoading || candidates.isEmpty()) return
        referenceJob.cancel()
        mutableState.update {
            it.copy(referencePanel = panel.copy(reviewLoading = true, reviewNotice = null, reviewRetryable = false))
        }
        referenceJob.launch { reviewReferences(source, candidates) }
    }

    private suspend fun reviewReferences(
        passage: SourcePassage,
        references: List<ContextualReference>,
    ) {
        try {
            val review = openRouterConnector.review(passage, passageConnections.passageContext(passage.id), references)
            val reviewedById = review.references.associateBy { it.id }
            updateReferencePanel {
                var next = it
                for ((id, reviewed) in reviewedById) {
                    next = next.withUpdatedReference(id) { local -> reviewed.copy(feedback = local.feedback) }
                }
                next.copy(
                    reviewLoading = false,
                    cacheHit = review.cached,
                    reviewNotice = if (reviewedById.isEmpty()) "AI found no supported explanation." else null,
                    reviewRetryable = false,
                )
            }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (error: Exception) {
            updateReferencePanel {
                it.copy(
                    reviewLoading = false,
                    reviewNotice = (error as? ReviewRequestException)?.message ?: "AI review unavailable.",
                    reviewRetryable = true,
                )
            }
        }
    }

    private suspend fun updateReferencePanel(update: (ReferencePanelState) -> ReferencePanelState) {
        currentCoroutineContext().ensureActive()
        referencePanelController.update(update)
    }

    fun lookupPdfWord(point: Offset) {
        val document = mutableState.value.selectedDocument ?: return
        if (mutableState.value.preview?.pageIndex != document.pageIndex) return
        startWordLookup(null, document) { lookupId, domain, subject ->
            if (Build.VERSION.SDK_INT < 35) {
                WordLookupState(
                    loading = false,
                    noticeRes = R.string.lookup_open_text_view,
                    lookupId = lookupId,
                    detectedDomain = domain,
                    bookSubject = subject,
                )
            } else {
                val term =
                    PdfRendererGate.withReaderPriority {
                        loadPdfWord(
                            document,
                            point.x,
                            point.y,
                        ) { doc -> repository.openPdfDescriptor(doc) }
                    }
                if (term == null) {
                    EntangleTelemetry.clientOrNull()?.onDictionaryLookupFailed(
                        lookupId = lookupId,
                        term = "",
                        detectedDomain = domain,
                        bookSubject = subject,
                        provider = "pdf_word_selector",
                        failureCategory = "no_selectable_word",
                        durationMs = 0.0,
                        onlineSource = false,
                    )
                    WordLookupState(
                        loading = false,
                        noticeRes = R.string.lookup_hold_word,
                        lookupId = lookupId,
                        detectedDomain = domain,
                        bookSubject = subject,
                    )
                } else {
                    defineWord(term, document, lookupId, domain, subject)
                }
            }
        }
    }

    fun lookupTextWord(term: String) {
        val document = mutableState.value.selectedDocument ?: return
        startWordLookup(term, document) { lookupId, domain, subject ->
            defineWord(term, document, lookupId, domain, subject)
        }
    }

    private fun startWordLookup(
        term: String?,
        document: LibraryDocument,
        load: suspend (lookupId: String, detectedDomain: String, bookSubject: String) -> WordLookupState,
    ) {
        dismissReferences()
        val lookupId = "dict_${UUID.randomUUID().toString().replace("-", "").take(16)}"
        val bookSubject = categoryLabelForDocument(document.id)
        val activeDomain =
            mutableState.value.domainProfiles
                .find { it.id == mutableState.value.readingSettings.activeDomainId }
                ?.id ?: "general"
        val online = EntangleTelemetry.currentNetworkStatus() != "offline"
        EntangleTelemetry.clientOrNull()?.onDictionaryLookupStarted(
            lookupId = lookupId,
            term = term.orEmpty(),
            detectedDomain = activeDomain,
            bookSubject = bookSubject,
            onlineSource = online,
        )
        wordLookupSession.launch(
            request =
                WordLookupRequest(
                    lookupId = lookupId,
                    term = term.orEmpty(),
                    domain = activeDomain,
                    bookSubject = bookSubject,
                    documentId = document.id,
                    pageIndex = document.pageIndex,
                ),
            initial =
                WordLookupState(
                    term = term.orEmpty(),
                    lookupId = lookupId,
                    detectedDomain = activeDomain,
                    bookSubject = bookSubject,
                    onlineSource = online,
                ),
        ) {
            load(lookupId, activeDomain, bookSubject)
        }
    }

    private suspend fun defineWord(
        term: String,
        document: LibraryDocument,
        lookupId: String = "dict_${UUID.randomUUID().toString().replace("-", "").take(16)}",
        defaultDomain: String = "general",
        bookSubject: String = categoryLabelForDocument(document.id),
    ): WordLookupState {
        val startedMs = SystemClock.elapsedRealtime()
        val outcome = dictionary.lookupDetailed(term)
        val entries = outcome.definitions
        val headword = outcome.headword
        val domain = if (outcome.detectedDomain != "general") outcome.detectedDomain else defaultDomain
        val citations =
            WordLookupPolicy.citations(
                passages = repository.search(headword),
                term = term,
                headword = headword,
                currentDocumentId = document.id,
            )
        val elapsedMs = (SystemClock.elapsedRealtime() - startedMs).toDouble()
        val client = EntangleTelemetry.clientOrNull()
        if (entries.isEmpty()) {
            client?.onDictionaryLookupFailed(
                lookupId = lookupId,
                term = term,
                detectedDomain = domain,
                bookSubject = bookSubject,
                provider = outcome.provider,
                failureCategory = "no_definition",
                durationMs = elapsedMs,
                onlineSource = outcome.onlineSource,
            )
        } else {
            client?.onDictionarySensesDisplayed(
                lookupId = lookupId,
                term = term,
                detectedDomain = domain,
                bookSubject = bookSubject,
                candidateMeaningCount = entries.size,
                provider = outcome.provider,
                durationMs = elapsedMs,
                onlineSource = outcome.onlineSource,
                fromCache = outcome.fromCache,
            )
        }
        AppDiagnostics.recordWordLookup(document, term, citations.size)
        if (entries.isNotEmpty()) {
            profileStatsStore.recordDictionaryLookup(document.id, document.title)
            refreshProfileAndStats()
        }
        return WordLookupState(
            term = term,
            headword = headword,
            definitions = entries,
            citations = citations,
            loading = false,
            lookupId = lookupId,
            detectedDomain = domain,
            bookSubject = bookSubject,
            dictionaryProvider = outcome.provider,
            onlineSource = outcome.onlineSource,
            selectedSenseRank = if (entries.isNotEmpty()) 1 else null,
        )
    }

    fun selectWordDefinitionSense(rank: Int) {
        val current = mutableState.value.wordLookup ?: return
        val def = current.definitions.getOrNull(rank - 1) ?: return
        EntangleTelemetry.clientOrNull()?.onDictionarySenseSelected(
            lookupId = current.lookupId,
            term = current.term.ifBlank { current.headword },
            detectedDomain = current.detectedDomain,
            bookSubject = current.bookSubject,
            candidateMeaningCount = current.definitions.size,
            selectedRank = rank,
            provider = current.dictionaryProvider,
            onlineSource = current.onlineSource,
            partOfSpeech = def.partOfSpeech,
        )
        mutableState.update { state ->
            state.copy(wordLookup = state.wordLookup?.copy(selectedSenseRank = rank))
        }
    }

    fun setWordDefinitionFeedback(
        rank: Int,
        vote: String,
    ) {
        val current = mutableState.value.wordLookup ?: return
        if (rank !in 1..current.definitions.size) return
        EntangleTelemetry.clientOrNull()?.onDictionaryMeaningFeedback(
            lookupId = current.lookupId,
            term = current.term.ifBlank { current.headword },
            detectedDomain = current.detectedDomain,
            bookSubject = current.bookSubject,
            rank = rank,
            vote = vote,
            provider = current.dictionaryProvider,
            onlineSource = current.onlineSource,
        )
        mutableState.update { state ->
            state.copy(
                wordLookup =
                    state.wordLookup?.let { w ->
                        w.copy(senseFeedback = w.senseFeedback + (rank to vote))
                    },
            )
        }
    }

    fun dismissWordLookup() {
        wordLookupSession.cancel()
        mutableState.update { it.copy(wordLookup = null) }
    }

    fun setIngestionPaused(
        document: LibraryDocument,
        paused: Boolean,
    ) {
        viewModelScope.launch {
            handleErrors {
                repository.setPaused(document.id, paused)
                if (!paused) IngestionWorker.enqueue(getApplication(), document.id, replace = true)
                refreshLibrary()
            }
        }
    }

    fun retryIngestion(document: LibraryDocument) {
        referenceJob.cancel()
        mutableState.update { it.copy(referencePanel = null) }
        viewModelScope.launch {
            handleErrors {
                repository.retryDocument(document.id)
                openRouterConnector.clearCachedReviews()
                IngestionWorker.enqueue(getApplication(), document.id, replace = true)
                refreshLibrary()
            }
        }
    }

    fun removeDocument(document: LibraryDocument) {
        referenceJob.cancel()
        mutableState.update { it.copy(referencePanel = null) }
        viewModelScope.launch {
            handleErrors {
                repository.setPaused(document.id, true)
                WorkManager.getInstance(getApplication()).cancelUniqueWork("ingest-${document.id}")
                repository.removeDocument(document)
                catalogCache.remove(document.id)
                openRouterConnector.clearCachedReviews()
                if (mutableState.value.selectedDocument?.id == document.id) {
                    savedState["documentId"] = null
                    mutableState.update {
                        it.copy(
                            selectedDocument = null,
                            preview = null,
                            passages = emptyList(),
                            sections = emptyList(),
                            annotations = emptyList(),
                            selectedConcepts = emptyList(),
                            referencePanel = null,
                        )
                    }
                }
                refreshLibrary()
            }
        }
    }

    internal companion object {
        const val STREAM_DOC_PREFIX = "stream:"

        fun isStreamDocumentId(id: String?): Boolean = id?.startsWith(STREAM_DOC_PREFIX) == true
    }

    private var pendingStreamHint: Pair<String, DiscoverCatalogHint?>? = null

    fun openDocument(document: LibraryDocument) = openDocumentInternal(document, true)

    fun openStreamBook(
        title: String,
        file: java.io.File,
        mediaType: String,
        discoverHint: DiscoverCatalogHint? = null,
    ) {
        val doc =
            LibraryDocument(
                id = "$STREAM_DOC_PREFIX${UUID.randomUUID()}",
                title = title,
                localPath = file.absolutePath,
                mediaType = mediaType,
                ingestionState = "ready",
                fileSizeBytes = file.length(),
                cachedLocally = true,
            )
        pendingStreamHint = doc.id to discoverHint
        openDocumentInternal(doc, recordRead = false)
    }

    fun saveCurrentStreamToLibrary(skipIndexing: Boolean = true) {
        val doc = mutableState.value.selectedDocument ?: return
        if (!isStreamDocumentId(doc.id) || mutableState.value.importing || mutableState.value.loading) return
        val sourceFile = java.io.File(doc.localPath)
        if (!sourceFile.isFile) {
            mutableState.update { it.copy(error = "This streamed file is no longer in cache.") }
            return
        }
        val hint = pendingStreamHint?.takeIf { it.first == doc.id }?.second
        mutableState.update { it.copy(importing = true, error = null, importStatus = notice(R.string.import_adding, doc.title)) }
        viewModelScope.launch {
            try {
                handleErrors {
                    val saved =
                        repository.importLocalFile(
                            title = doc.title,
                            sourceFile = sourceFile,
                            mediaType = doc.mediaType,
                            skipIndexing = skipIndexing,
                        )
                    if (doc.pageIndex > 0 || doc.scrollOffset > 0) {
                        repository.savePosition(saved.id, doc.pageIndex, doc.scrollOffset)
                    }
                    if (saved.ingestionState != "ready") {
                        IngestionWorker.enqueue(getApplication(), saved.id)
                    }
                    refreshLibrary()
                    organizeDocumentsAsync(listOf(saved to hint), showBanner = false)
                    pendingStreamHint = null
                    runCatching { sourceFile.delete() }
                    openDocumentInternal(
                        saved.copy(pageIndex = doc.pageIndex, scrollOffset = doc.scrollOffset),
                        recordRead = true,
                    )
                }
            } finally {
                mutableState.update { it.copy(importing = false, importStatus = null) }
            }
        }
    }

    private fun openDocumentInternal(
        document: LibraryDocument,
        recordRead: Boolean,
    ) {
        val isStream = isStreamDocumentId(document.id)
        val openStartedMs = SystemClock.elapsedRealtime()
        readingClock.flush()
        val previousDoc = mutableState.value.selectedDocument
        referenceJob.cancel()
        dismissWordLookup()
        searchController.cancel()
        conceptJob.cancel()
        linksJob.cancel()
        boundsJob.cancel()
        pagePreviewController.cancelPrefetch()
        cachedBoundsKey = null
        primaryPageDirection = 1
        slidingPageCache.removeWhere { it.first != document.id }
        if (!isStream) savedState["documentId"] = document.id
        mutableState.update {
            it.copy(
                selectedDocument = document,
                preview = null,
                windowNeighbors = emptyMap(),
                passages = emptyList(),
                sections = emptyList(),
                annotations = emptyList(),
                readerSearchResults = emptyList(),
                selectedConcepts = emptyList(),
                selectedPassage = null,
                referencePanel = null,
                passageLinks = emptyList(),
                pdfPassageBounds = emptyList(),
            )
        }
        loadPreview(document)
        val telemetry = EntangleTelemetry.clientOrNull()
        val sourceType = LibraryMetadataPolicy.sourceType(document)
        if (!isStream && previousDoc != null && previousDoc.id != document.id) {
            telemetry?.onReaderSwitched("primary", "primary", document.id, sourceType)
        }
        if (!isStream && (document.pageIndex > 0 || document.scrollOffset > 0)) {
            telemetry?.onReaderPositionRestored("primary", document.id, sourceType, document.pageIndex, document.scrollOffset)
        }
        if (recordRead && !isStream) {
            AppDiagnostics.recordDocumentOpened(document)
            profileStatsStore.recordBookOpened(document.id, document.title)
            refreshProfileAndStats()
        }
        readingClock.sync()
        if (isStream) return
        viewModelScope.launch {
            handleErrors {
                if (recordRead) {
                    repository.markOpened(document.id)
                    if (document.statusEnum in setOf(ReadingStatus.UNREAD, ReadingStatus.WANT_TO_READ)) {
                        repository.updateDocumentDetails(
                            document.id,
                            DocumentDetailsUpdate(
                                readingStatus = ReadingStatus.READING.key,
                            ),
                        )
                    }
                }
                loadReaderData(document.id, reloadLinks = document.mediaType != "application/pdf")
                telemetry?.onPrimaryReaderOpened(
                    documentId = document.id,
                    sourceType = sourceType,
                    mediaType = document.mediaType,
                    category = categoryLabelForDocument(document.id),
                    pageCount = document.indexedPassages,
                    durationMs = (SystemClock.elapsedRealtime() - openStartedMs).toDouble(),
                )
                refreshLibrary()
            }
        }
        loadPassageLinks()
    }

    fun recordReaderSwitched(
        fromMode: String,
        toMode: String,
        document: LibraryDocument,
    ) {
        EntangleTelemetry.clientOrNull()?.onReaderSwitched(fromMode, toMode, document.id, LibraryMetadataPolicy.sourceType(document))
    }

    private suspend fun loadReaderData(
        id: String,
        reloadLinks: Boolean = true,
    ) {
        val document = mutableState.value.selectedDocument?.takeIf { it.id == id } ?: return
        val passages = if (document.mediaType == "application/pdf") null else repository.passages(id)
        val sections = repository.sections(id)
        val annotations = repository.annotations(id)
        if (mutableState.value.selectedDocument?.id == id) {
            mutableState.update { it.copy(passages = passages ?: it.passages, sections = sections, annotations = annotations) }
            if (reloadLinks) loadPassageLinks()
        }
    }

    fun changePage(pageIndex: Int) {
        val document = mutableState.value.selectedDocument ?: return
        val state = mutableState.value
        val count =
            ReaderPageCountPolicy.count(
                mediaType = document.mediaType,
                previewPageCount = state.preview?.pageCount,
                pdfFallbackPageCount = state.pdfFallbackPageCount,
                pdfFallbackDocumentId = state.pdfFallbackDocumentId,
                documentId = document.id,
                passageCount = state.passages.size,
                mangaEntryCount = { CbzMangaArchive.listEntries(document.localPath).size },
            )
        if (pageIndex !in 0 until count || pageIndex == document.pageIndex) return
        AppDiagnostics.recordPageChanged(document, pageIndex)
        profileStatsStore.recordPageTurned(document.id, document.title)
        refreshProfileAndStats()
        primaryPageDirection = if (pageIndex > document.pageIndex) 1 else -1
        dismissWordLookup()
        savePosition(pageIndex, 0)
        setDocumentProgressFraction(document.id, (pageIndex + 1).toFloat() / count.toFloat())
        loadPassageLinks()
        if (document.mediaType == "application/pdf") loadPreview(document.copy(pageIndex = pageIndex, scrollOffset = 0))
    }

    fun selectPassage(passage: SourcePassage) {
        if (mutableState.value.selectedPassage?.id == passage.id) return
        mutableState.update { it.copy(selectedPassage = passage, selectedConcepts = emptyList()) }
        conceptJob.cancel()
        conceptJob.launch {
            handleErrors {
                val concepts = repository.conceptsForPassage(passage.id)
                if (mutableState.value.selectedPassage?.id == passage.id) mutableState.update { it.copy(selectedConcepts = concepts) }
            }
        }
    }

    fun jumpToPassage(
        passage: SourcePassage,
        pdfPageIndex: Int? = null,
    ): Boolean {
        val document = mutableState.value.documents.find { it.id == passage.documentId }
        if (document == null) {
            mutableState.update { it.copy(error = notice(R.string.book_missing)) }
            return false
        }
        val page = if (document.mediaType == "application/pdf") pdfPageIndex ?: (passage.pageNumber ?: 1) - 1 else passage.ordinal
        val changingBook = mutableState.value.selectedDocument?.id != document.id
        if (changingBook) openDocumentInternal(document.copy(pageIndex = page, scrollOffset = 0), true)
        savePosition(page, 0)
        loadPassageLinks()
        if (pdfPageIndex == null || page + 1 == passage.pageNumber) selectPassage(passage)
        if (!changingBook && document.mediaType == "application/pdf") loadPreview(document.copy(pageIndex = page, scrollOffset = 0))
        return true
    }

    fun savePosition(
        pageIndex: Int,
        scrollOffset: Int,
    ) {
        val document = mutableState.value.selectedDocument ?: return
        val updated = document.copy(pageIndex = pageIndex, scrollOffset = scrollOffset)
        mutableState.update {
            it.copy(
                selectedDocument = updated,
                documents =
                    it.documents.map { item ->
                        if (item.id == document.id) item.copy(pageIndex = pageIndex, scrollOffset = scrollOffset) else item
                    },
            )
        }
        if (!isStreamDocumentId(document.id)) {
            positionWriter.save(document.id, pageIndex, scrollOffset)
        }
    }

    fun saveReaderScroll(
        documentId: String?,
        pageIndex: Int,
        scrollOffset: Int,
    ) {
        val current = mutableState.value.selectedDocument ?: return
        if (current.id != documentId || current.pageIndex != pageIndex) return
        savePosition(pageIndex, scrollOffset)
        if (!current.isPdf && current.indexedPassages > 0) {
            setDocumentProgressFraction(
                current.id,
                (pageIndex + 1).toFloat() / current.indexedPassages.toFloat(),
            )
        }
    }

    fun searchDocument(query: String) {
        searchController.searchDocument(query, mutableState.value.selectedDocument?.id)
    }

    fun searchLibrary(query: String) {
        searchController.searchLibrary(query)
    }

    fun findReferences(concept: KnowledgeConcept) {
        mutableState.update { it.copy(referencePanel = ReferencePanelState(concept.label, emptyList(), null, isLoading = true)) }
        referenceJob.cancel()
        referenceJob.launch {
            try {
                val references = repository.referencesFor(concept.id, mutableState.value.selectedDocument?.id)
                mutableState.update { it.copy(referencePanel = ReferencePanelState(concept.label, references, null)) }
            } catch (
                error: CancellationException,
            ) {
                throw error
            } catch (
                error: Exception,
            ) {
                mutableState.update { it.copy(referencePanel = it.referencePanel?.copy(isLoading = false, error = error.message)) }
            }
        }
    }

    fun selectReference(id: String) {
        val panel = referencePanelController.current()
        val selection = referencePanelController.select(id)
        if (selection != null && panel != null) {
            val connectionId = selection.connectionId
            val statementId = selection.statementId
            if (selection.sourcePassage != null && connectionId != null && statementId != null) {
                EntangleTelemetry.clientOrNull()?.onConnectionResultOpened(
                    retrievalRequestId = panel.retrievalRequestId.ifBlank { activeInteractionId.orEmpty() },
                    connectionId = connectionId,
                    statementId = statementId,
                    channel = selection.reference.discoveryChannel,
                    rank = selection.rank,
                    sourceDocumentId = selection.sourcePassage.documentId,
                    targetDocumentId = selection.reference.location.documentId,
                    retrievalMode = panel.retrievalMode,
                    openTarget = "details_preview",
                    readerOpenedSuccess = true,
                )
            }
            AppDiagnostics.recordConnectionSelected(
                activeInteractionId,
                panel.sourcePassage,
                selection.reference,
                panel.selectedGroup,
                selection.index,
            )
        }
    }

    fun selectReferenceGroup(group: ConnectionGroup) = referencePanelController.selectGroup(group)

    fun saveCurrentResearchTrail() {
        val panel = mutableState.value.referencePanel ?: return
        val chain =
            generateSequence(panel) { it.previous }
                .toList()
                .reversed()
        val steps = ResearchTrailBuilder.steps(chain)
        if (steps.isEmpty()) return
        val trailTitle = ResearchTrailBuilder.title(steps)
        val id = "trail:${UUID.randomUUID()}"
        viewModelScope.launch {
            handleErrors {
                repository.saveResearchTrail(id, trailTitle, steps)
                val trails = repository.researchTrails()
                mutableState.update { state ->
                    state.copy(
                        researchTrails = trails,
                        referencePanel = state.referencePanel?.copy(trailNotice = notice(R.string.trail_saved)),
                    )
                }
            }
        }
    }

    fun deleteResearchTrail(id: String) {
        viewModelScope.launch {
            handleErrors {
                repository.deleteResearchTrail(id)
                val trails = repository.researchTrails()
                mutableState.update { it.copy(researchTrails = trails) }
            }
        }
    }

    fun readInReferenceSheet(passage: SourcePassage) {
        openBottomReader(passage, mutableState.value.referencePanel)
    }

    fun openBottomReader(
        passage: SourcePassage,
        returnPanel: ReferencePanelState? = null,
    ) {
        referenceJob.cancel()
        wordLookupSession.cancel()
        pagePreviewController.cancelPrefetch()
        recordBottomReaderClosed()
        val sourcePassage = returnPanel?.sourcePassage
        val matchedRef = returnPanel?.references?.find { it.id == passage.id }
        bottomReaderSession.opened(
            BottomReaderAttribution.from(
                passage = passage,
                returnPanel = returnPanel,
                activeInteractionId = activeInteractionId,
                nowMs = SystemClock.elapsedRealtime(),
            ),
        )
        if (sourcePassage != null) {
            EntangleTelemetry.clientOrNull()?.onReaderSwitched("primary", "secondary_bottom", passage.documentId, "local")
        }
        AppDiagnostics.recordConnectedPassageOpened(
            activeInteractionId,
            returnPanel?.sourcePassage,
            matchedRef,
            passage,
            "bottom_reader",
        )
        showBottomReader(passage, returnPanel)
        readingClock.sync()
    }

    private suspend fun restoreBottomReader() {
        val snapshot =
            BottomReaderSnapshot.decode(BottomReaderSnapshot.KEYS.associateWith { savedState.get<Any>(it) })
                ?: return
        val passage =
            repository.readingWindow(snapshot.passageId).firstOrNull { it.id == snapshot.passageId } ?: return
        EntangleTelemetry.clientOrNull()?.onReaderPositionRestored(
            readerRole = "secondary_bottom",
            documentId = passage.documentId,
            sourceType = "local",
            pageIndex = snapshot.page ?: 0,
            scrollOffset = snapshot.index ?: 0,
        )
        showBottomReader(passage, snapshot = snapshot)
    }

    private fun showBottomReader(
        passage: SourcePassage,
        returnPanel: ReferencePanelState? = null,
        snapshot: BottomReaderSnapshot? = null,
    ) {
        val reader =
            BottomReaderFactory.create(
                passage = passage,
                returnPanel = returnPanel,
                snapshot = snapshot,
                newSessionId = { UUID.randomUUID().toString() },
            )
        mutableState.update { it.copy(referencePanel = null, wordLookup = null, bottomReader = reader) }
        saveBottomReader()
        loadBottomReaderContent(reader)
    }

    private fun loadBottomReaderContent(reader: BottomReaderState) {
        bottomReaderLoader.load(reader)
    }

    private fun emitBottomReaderOutcome(
        anchor: SourcePassage,
        document: LibraryDocument?,
        success: Boolean,
        durationMs: Double,
        pageNumber: Int? = anchor.pageNumber,
        failureCategory: String? = null,
    ) {
        val telemetry = EntangleTelemetry.clientOrNull() ?: return
        val sourceType = document?.let(LibraryMetadataPolicy::sourceType) ?: "local"
        val attribution = bottomReaderSession.attribution
        val reqId = attribution?.requestId.orEmpty()
        val connId = attribution?.connectionId
        val stmtId = attribution?.statementId
        val sourceDocId = attribution?.sourceDocumentId
        if (sourceDocId != null && connId != null && stmtId != null) {
            telemetry.onConnectionResultOpened(
                retrievalRequestId = reqId,
                connectionId = connId,
                statementId = stmtId,
                channel = attribution?.channel ?: "DIRECT",
                rank = attribution?.rank ?: 0,
                sourceDocumentId = sourceDocId,
                targetDocumentId = anchor.documentId,
                retrievalMode = mutableState.value.readingSettings.semanticRetrievalMode,
                openTarget = "bottom_reader",
                readerOpenedSuccess = success,
                durationMs = durationMs,
            )
            telemetry.onConnectedBookOpened(
                sourceDocumentId = sourceDocId,
                targetDocumentId = anchor.documentId,
                connectionId = connId,
                retrievalRequestId = reqId,
                sourceType = sourceType,
                pageNumber = pageNumber,
                success = success,
                durationMs = durationMs,
            )
        }
        if (success) {
            telemetry.onSecondaryReaderOpened(
                documentId = anchor.documentId,
                sourceType = sourceType,
                mediaType = document?.mediaType ?: "text/plain",
                connectionId = connId,
                retrievalRequestId = reqId.takeIf { it.isNotBlank() },
                pageNumber = pageNumber,
                durationMs = durationMs,
            )
        } else {
            telemetry.onReaderPageFailed(
                readerRole = "secondary_bottom",
                documentId = anchor.documentId,
                sourceType = sourceType,
                pageIndex = (pageNumber ?: 1) - 1,
                failureCategory = failureCategory ?: "load_failed",
                durationMs = durationMs,
            )
        }
    }

    private fun updateBottomReader(
        sessionId: String,
        change: (BottomReaderState) -> BottomReaderState,
    ) {
        mutableState.update { state ->
            val current = state.bottomReader?.takeIf { it.sessionId == sessionId } ?: return@update state
            state.copy(bottomReader = change(current))
        }
    }

    private fun saveBottomReader() {
        BottomReaderSnapshot.KEYS.forEach { savedState.remove<Any>(it) }
        BottomReaderSnapshot.of(mutableState.value.bottomReader)?.encode()?.forEach { (key, value) ->
            savedState[key] = value
        }
    }

    fun setBottomReaderDetent(detent: BottomReaderDetent) {
        mutableState.update { it.copy(bottomReader = it.bottomReader?.copy(detent = detent)) }
        saveBottomReader()
    }

    fun setBottomReaderCurrentIndex(index: Int) {
        val reader = mutableState.value.bottomReader ?: return
        val document = reader.document ?: return
        if (index < 0 || index == reader.currentIndex || index >= document.indexedPassages) return
        val request = reader.copy(currentIndex = index)
        updateBottomReader(reader.sessionId) { request }
        saveBottomReader()
        if (reader.currentIndex / 16 != index / 16) loadBottomReaderContent(request)
    }

    fun setBottomReaderPdfPage(page: Int) {
        val reader = mutableState.value.bottomReader ?: return
        if (reader.document?.isPdf != true || page < 0 || page == reader.pdfPageIndex) return
        val request = reader.copy(pdfPageIndex = page, passages = emptyList(), currentIndex = 0)
        updateBottomReader(reader.sessionId) { request }
        saveBottomReader()
        loadBottomReaderContent(request)
    }

    fun restorePanelFromBottomReader() {
        val current = mutableState.value.bottomReader ?: return
        setBottomReaderDetent(BottomReaderDetent.PEEK)
        current.returnPanel?.let { panel -> mutableState.update { it.copy(referencePanel = panel) } }
    }

    fun closeBottomReader() {
        readingClock.flush()
        recordBottomReaderClosed()
        bottomReaderLoader.cancel()
        mutableState.update { it.copy(bottomReader = null) }
        saveBottomReader()
        readingClock.sync()
    }

    private fun recordBottomReaderClosed() {
        bottomReaderSession.closed(mutableState.value.bottomReader)
    }

    fun startTtsFromPassage(passageId: String? = null) = ttsStartController.startFromPassage(passageId)

    fun startTtsFromOffset(
        passageId: String,
        charOffset: Int,
    ) = ttsStartController.startFromOffset(passageId, charOffset)

    fun seekTtsPassage(
        passageId: String,
        charOffset: Int = 0,
    ) = ttsStartController.seek(passageId, charOffset)

    fun speakSelectedText(text: String) = ttsStartController.speakSelectedText(text)

    fun previewTtsVoice(sampleText: String? = null) {
        val chosen = sampleText?.trim()?.takeIf { it.length >= 12 }
        if (chosen != null) {
            ttsController.previewVoice(chosen)
        } else {
            ttsController.previewVoice()
        }
    }

    fun setTtsEnginePreference(preference: String) {
        updateReadingSettings(TtsSettingsPolicy.withEnginePreference(mutableState.value.readingSettings, preference))
    }

    fun setTtsNarrationProfile(profile: NarrationProfile) {
        updateReadingSettings(TtsSettingsPolicy.withNarrationProfile(mutableState.value.readingSettings, profile))
    }

    fun setTtsSleepTimerMinutes(minutes: Int) {
        ttsSleepJob.cancel()
        if (minutes <= 0) {
            mutableState.update { it.copy(ttsSleepTimerEndsAtMs = null, ttsSleepTimerMinutes = 0) }
            return
        }
        val delayMs = minutes.toLong() * 60_000L
        val endsAt = System.currentTimeMillis() + delayMs
        mutableState.update { it.copy(ttsSleepTimerEndsAtMs = endsAt, ttsSleepTimerMinutes = minutes) }
        ttsSleepJob.launch {
            kotlinx.coroutines.delay(delayMs)
            ttsController.stop()
            mutableState.update { it.copy(ttsSleepTimerEndsAtMs = null, ttsSleepTimerMinutes = 0) }
        }
    }

    fun toggleTtsNarrationProfile() {
        updateReadingSettings(TtsSettingsPolicy.toggledNarrationProfile(mutableState.value.readingSettings))
    }

    fun setTtsVoice(
        engineKind: SpeechEngineKind,
        voiceId: String,
    ) {
        val current = mutableState.value.readingSettings
        val engineInstalled =
            mutableState.value.ttsModels.installedForKind(engineKind, current.ttsAllowKokoroCpuAdvanced) != null
        updateReadingSettings(TtsSettingsPolicy.withVoice(current, engineKind, voiceId, engineInstalled))
    }

    fun setTtsSpeed(speed: Float) {
        updateReadingSettings(TtsSettingsPolicy.withSpeed(mutableState.value.readingSettings, speed))
    }

    fun setAllowKokoroCpuAdvanced(enabled: Boolean) {
        updateReadingSettings(TtsSettingsPolicy.withKokoroCpuAdvanced(mutableState.value.readingSettings, enabled))
    }

    fun downloadTtsModel(variant: TtsModelVariant) {
        viewModelScope.launch {
            val res = ttsModelManager.downloadAndInstall(variant)
            if (res.isSuccess) {
                val cur = mutableState.value.readingSettings
                val prefKind =
                    when (cur.ttsEnginePreference) {
                        SpeechEngineKind.PHONON_31M.id -> SpeechEngineKind.PHONON_31M
                        SpeechEngineKind.KOKORO_82M.id -> SpeechEngineKind.KOKORO_82M
                        else -> null
                    }
                val prefMissing =
                    prefKind != null &&
                        ttsModelManager.state.value.installedForKind(prefKind, cur.ttsAllowKokoroCpuAdvanced) == null
                if (prefMissing || variant == TtsModelVariant.KOKORO_82M_GPU) {
                    updateReadingSettings(cur.copy(ttsEnginePreference = variant.engineKind.id))
                }
            }
            mutableState.update { it.copy(optionalModelBytes = repository.optionalModelBytes()) }
        }
    }

    fun cancelTtsDownload() = ttsModelManager.cancelDownload()

    fun verifyTtsModel(variant: TtsModelVariant) {
        viewModelScope.launch {
            ttsModelManager.verifyInstalled(variant)
        }
    }

    fun removeTtsModel(variant: TtsModelVariant) {
        if (mutableState.value.tts.active && mutableState.value.tts.activeEngineId == variant.engineKind.id) {
            ttsController.stop()
        }
        viewModelScope.launch {
            ttsModelManager.removeModel(variant)
            mutableState.update { it.copy(optionalModelBytes = repository.optionalModelBytes()) }
        }
    }

    fun toggleTtsPlayPause() = ttsController.togglePlayPause()

    fun nextTtsPassage() = ttsController.nextPassage()

    fun previousTtsPassage() = ttsController.previousPassage()

    fun cycleTtsSpeed() {
        val next = ttsController.cycleSpeed()
        val updated = mutableState.value.readingSettings.copy(ttsSpeed = next)
        preferences.save(updated)
        mutableState.update { it.copy(readingSettings = updated) }
    }

    fun stopTts() {
        ttsSleepJob.cancel()
        mutableState.update { it.copy(ttsSleepTimerEndsAtMs = null, ttsSleepTimerMinutes = 0) }
        ttsController.stop()
    }

    override fun onCleared() {
        readingClock.shutdown()
        super.onCleared()
        ttsController.shutdown()
        repository.protectReaderOriginals(emptySet())
        kotlinx.coroutines.CoroutineScope(Dispatchers.IO).launch { repository.closeReaderPdfSessions() }
    }

    suspend fun referenceReadingWindow(id: String): List<SourcePassage> = repository.readingWindow(id)

    fun backToReferences() = referencePanelController.back()

    fun dismissReferences() = referencePanelController.dismiss()

    fun saveAnnotation(annotation: ReaderAnnotation) {
        if (isStreamDocumentId(annotation.documentId)) {
            mutableState.update { it.copy(annotations = it.annotations + annotation) }
            return
        }
        viewModelScope.launch {
            handleErrors {
                repository.saveAnnotation(annotation)
                loadReaderData(annotation.documentId)
                val all = repository.allAnnotations()
                mutableState.update { it.copy(libraryAnnotations = all) }
            }
        }
    }

    fun deleteAnnotation(id: String) {
        val documentId = mutableState.value.selectedDocument?.id
        if (isStreamDocumentId(documentId)) {
            mutableState.update { it.copy(annotations = it.annotations.filterNot { ann -> ann.id == id }) }
            return
        }
        viewModelScope.launch {
            handleErrors {
                repository.deleteAnnotation(id)
                if (documentId != null) loadReaderData(documentId)
                val all = repository.allAnnotations()
                mutableState.update { it.copy(libraryAnnotations = all) }
            }
        }
    }

    suspend fun findKnowledgeConcepts(query: String) = repository.concepts(query)

    suspend fun knowledgeCatalog() = repository.knowledgeCatalog()

    suspend fun knowledgeNeighborhood(
        conceptId: String,
        depth: Int,
        relation: KnowledgeRelation?,
        provenance: String?,
        excludeCoOccurrence: Boolean = false,
    ) = repository.knowledgeNeighborhood(conceptId, depth, relation, provenance, excludeCoOccurrence)

    suspend fun knowledgePath(
        originId: String,
        targetId: String,
        relation: KnowledgeRelation?,
        excludeCoOccurrence: Boolean = false,
    ) = repository.knowledgePath(originId, targetId, relation, excludeCoOccurrence)

    suspend fun conceptIdentity(conceptId: String): ConceptIdentity = repository.conceptIdentity(conceptId)

    suspend fun linkConceptEquivalence(
        sourceConceptId: String,
        targetConceptId: String,
        relationKind: String = "EXACT",
        evidenceNote: String = "",
    ) {
        repository.linkConceptEquivalence(sourceConceptId, targetConceptId, relationKind, "reader", evidenceNote)
        mutableState.update { it.copy(knowledgeRevision = it.knowledgeRevision + 1) }
    }

    suspend fun documentIdentifiers(documentId: String): List<DocumentIdentifier> = repository.documentIdentifiers(documentId)

    suspend fun documentBibliographicReferences(documentId: String): List<BibliographicReference> =
        repository.documentBibliographicReferences(documentId)

    fun importTerminology(uri: Uri) {
        mutableState.update { it.copy(terminologyNotice = notice(R.string.terminology_importing)) }
        viewModelScope.launch {
            handleErrors {
                val imported = repository.importTerminologyUri(uri)
                val total = repository.terminologyEntryCount()
                mutableState.update {
                    it.copy(
                        terminologyEntryCount = total,
                        terminologyNotice = notice(R.string.terminology_imported, imported, total),
                        knowledgeRevision = it.knowledgeRevision + 1,
                    )
                }
            }
        }
    }

    fun updateRetrievalWeights(weights: RetrievalWeights) {
        viewModelScope.launch {
            handleErrors {
                repository.setRetrievalWeights(weights)
                val updated = repository.retrievalWeights(weights.profileKey)
                mutableState.update { it.copy(retrievalWeights = updated) }
            }
        }
    }

    private suspend fun refreshSemanticProgress() {
        val progress = repository.semanticProgress()
        val name = progress.model?.let { SemanticIndexWorker.workName(it.fingerprint) }
        val pending = semanticWorkInfos.filter { name in it.tags && !it.state.isFinished }.map { it.state }
        val work = listOf(WorkInfo.State.RUNNING, WorkInfo.State.ENQUEUED, WorkInfo.State.BLOCKED).firstOrNull { it in pending }
        mutableState.update { state ->
            val modelChanged = state.semanticProgress?.model?.fingerprint != progress.model?.fingerprint
            val vectorsChanged = state.semanticProgress?.embeddedPassages != progress.embeddedPassages
            state.copy(
                semanticProgress = progress,
                semanticWork = work,
                knowledgeRevision = state.knowledgeRevision + if (modelChanged || vectorsChanged) 1 else 0,
            )
        }
    }

    fun importSemanticModel(uri: Uri) = semanticIndexController.importModel(uri)

    fun removeSemanticModel() = semanticIndexController.removeModel()

    fun startSemanticIndex() = semanticIndexController.startIndex()

    fun pauseSemanticIndex() = semanticIndexController.pauseIndex()

    suspend fun knowledgeEvidence(
        relationshipId: String,
        provenance: String?,
        cursor: Long?,
    ) = repository.knowledgeEvidence(relationshipId, provenance, cursor)

    fun selectGraphConcept(concept: KnowledgeConcept?) = mutableState.update { it.copy(graphConcept = concept) }

    suspend fun saveReaderRelationship(relationship: ReaderRelationship) {
        repository.saveReaderRelationship(relationship)
        mutableState.update { it.copy(knowledgeRevision = it.knowledgeRevision + 1) }
    }

    fun removeReaderRelationship(assertionId: String) {
        viewModelScope.launch {
            handleErrors {
                repository.removeReaderRelationship(assertionId)
                mutableState.update { it.copy(knowledgeRevision = it.knowledgeRevision + 1) }
            }
        }
    }

    fun askQuestion(
        question: String,
        useModel: Boolean,
        documentIds: List<String> = emptyList(),
    ) {
        assistantAnswerController.ask(question, useModel, documentIds)
    }

    fun sendAssistantMessage(
        question: String,
        documentId: String? = mutableState.value.selectedDocument?.id,
        documentIds: List<String> = emptyList(),
    ) {
        val trimmed = question.trim()
        if (trimmed.isEmpty() || mutableState.value.assistantThinking) return
        mutableState.update {
            it.copy(assistantMessages = it.assistantMessages + ChatMessage("user", trimmed), assistantThinking = true, error = null)
        }
        assistantJob.launch {
            try {
                val documents = mutableState.value.documents
                val scope =
                    ToolScope(
                        documentIds = documentIds,
                        currentDocumentId = documentId,
                        currentBookTitle = documentId?.let { id -> documents.firstOrNull { it.id == id }?.title },
                        documentTitles = documentIds.mapNotNull { id -> documents.firstOrNull { it.id == id }?.title },
                    )
                val useModel =
                    mutableState.value.openRouter.enabled &&
                        mutableState.value.openRouter.hasKey &&
                        mutableState.value.readingSettings.aiOptInEnabled
                val loop =
                    AssistantToolLoop(
                        model = { messages, tools, allowTools -> openRouterConnector.chatWithTools(messages, tools, allowTools) },
                        toolbox = libraryToolbox,
                        parseArguments = JsonToolArguments::parse,
                        onToolActivity = { tool -> mutableState.update { it.copy(assistantActivity = tool) } },
                    )
                val outcome = if (useModel) loop.run(trimmed, scope) else loop.evidenceOnly(trimmed, scope)
                val answer =
                    outcome.answer.trim().takeIf { it.isNotEmpty() && !it.equals("null", ignoreCase = true) }
                        ?: notice(R.string.chat_no_answer)
                mutableState.update {
                    it.copy(
                        assistantMessages = it.assistantMessages + ChatMessage("assistant", answer, citations = outcome.citations),
                        assistantThinking = false,
                        assistantActivity = null,
                    )
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                mutableState.update {
                    it.copy(
                        assistantMessages =
                            it.assistantMessages +
                                ChatMessage("assistant", error.message?.takeIf(String::isNotBlank) ?: notice(R.string.chat_error_generic)),
                        assistantThinking = false,
                        error = error.message,
                    )
                }
            } finally {
                mutableState.update { it.copy(assistantThinking = false, assistantActivity = null) }
            }
        }
    }

    /** Opens a cited passage in the reader and runs [onOpened] when navigation can proceed. */
    fun openCitation(
        passageId: String,
        onOpened: () -> Unit,
    ) {
        viewModelScope.launch {
            handleErrors {
                val passage = repository.readingWindow(passageId).firstOrNull { it.id == passageId } ?: return@handleErrors
                if (jumpToPassage(passage)) onOpened()
            }
        }
    }

    fun clearAssistantChat() = mutableState.update { it.copy(assistantMessages = emptyList()) }

    fun cancelAnswer() {
        if (!assistantJob.isActive) return
        viewModelScope.launch(Dispatchers.IO) { cancelLocalGeneration() }
        assistantJob.cancel()
    }

    fun importModel(uri: Uri) {
        if (mutableState.value.modelImporting || mutableState.value.assistantLoading) return
        mutableState.update { it.copy(modelImporting = true) }
        viewModelScope.launch {
            try {
                handleErrors {
                    val model = repository.importModel(uri)
                    mutableState.update { it.copy(model = model) }
                }
            } finally {
                mutableState.update { it.copy(modelImporting = false) }
            }
        }
    }

    fun removeModel() {
        cancelAnswer()
        viewModelScope.launch {
            handleErrors {
                repository.removeModel()
                mutableState.update { it.copy(model = null) }
            }
        }
    }

    fun retryOriginalPdf() {
        mutableState.value.selectedDocument?.let(::loadPreview)
    }

    private fun loadPreview(document: LibraryDocument) {
        pagePreviewController.load(document)
    }

    fun releasePreview() {
        pagePreviewController.cancel()
        pagePreviewController.cancelPrefetch()
        boundsJob.cancel()
        cachedBoundsKey = null
        slidingPageCache.clear()
        mutableState.update { it.copy(preview = null, windowNeighbors = emptyMap(), previewLoading = false) }
    }

    fun releaseIdleGpuTts() {
        ttsController.onMemoryPressure(gpuOnly = true)
    }

    fun handleMemoryPressure() {
        clearBottomReaderPageCache()
        cancelAnswer()
        releasePreview()
        ttsController.onMemoryPressure()
    }

    fun resumePreview() {
        mutableState.value.selectedDocument?.let { if (mutableState.value.preview == null) loadPreview(it) }
    }

    fun dismissError() = mutableState.update { it.copy(error = null) }

    fun setIncludePreReleases(enabled: Boolean) {
        appUpdateManager.setIncludePreReleases(enabled)
        mutableState.update {
            it.copy(
                appUpdate =
                    it.appUpdate.copy(
                        includePreReleases = enabled,
                        availableRelease = null,
                        readyApkPath = null,
                        readyApkVersion = null,
                        verifiedSha256 = null,
                        needsInstallPermission = false,
                        statusNotice = null,
                        error = null,
                    ),
            )
        }
        checkForAppUpdates(manual = true)
    }

    fun dismissUpdateBanner() {
        mutableState.update { state ->
            val tag = state.appUpdate.availableRelease?.tagName ?: return@update state
            state.copy(appUpdate = state.appUpdate.copy(bannerDismissedForTag = tag))
        }
    }

    fun checkForAppUpdates(manual: Boolean = true) = appUpdateChecker.check(manual)

    fun downloadAndPrepareUpdate() = appUpdateChecker.download()

    fun cancelAppUpdateDownload() {
        appUpdateChecker.cancelDownload()
    }

    fun requestInstallReadyUpdate() {
        appUpdateChecker.requestInstallReadyUpdate()
    }

    private fun onAppUpdateResume() {
        if (appUpdateChecker.resumeInstallPermission()) return
        if (!isRunningUnderInstrumentation() && appUpdateManager.shouldAutoCheck()) {
            checkForAppUpdates(manual = false)
        }
    }

    private fun isRunningUnderInstrumentation(): Boolean =
        runCatching {
            val cls = Class.forName("androidx.test.platform.app.InstrumentationRegistry")
            cls.getMethod("getArguments").invoke(null) != null
        }.getOrDefault(false)

    fun startOnboarding() {
        savedState["onboardingInProgress"] = true
    }

    fun completeOnboarding() {
        val domainId = mutableState.value.readingSettings.activeDomainId
        val aiOptIn = mutableState.value.readingSettings.aiOptInEnabled
        viewModelScope.launch {
            handleErrors {
                repository.applyDomainProfile(domainId)
                val profiles = repository.domainProfiles()
                val categories = repository.categories()
                val scopes = repository.knowledgeScopes()
                val updatedSettings =
                    mutableState.value.readingSettings.copy(
                        onboardingCompleted = true,
                        activeDomainId = domainId,
                        aiOptInEnabled = aiOptIn,
                    )
                preferences.save(updatedSettings)
                savedState["onboardingInProgress"] = false
                mutableState.update {
                    it.copy(
                        onboardingInProgress = false,
                        readingSettings = updatedSettings,
                        domainProfiles = profiles,
                        categories = categories,
                        knowledgeScopes = scopes,
                    )
                }
            }
        }
    }

    fun applyDomainProfile(domainId: String) {
        viewModelScope.launch {
            handleErrors {
                repository.applyDomainProfile(domainId)
                val profiles = repository.domainProfiles()
                val categories = repository.categories()
                val scopes = repository.knowledgeScopes()
                val updatedSettings = mutableState.value.readingSettings.copy(activeDomainId = domainId)
                preferences.save(updatedSettings)
                mutableState.update {
                    it.copy(
                        readingSettings = updatedSettings,
                        domainProfiles = profiles,
                        categories = categories,
                        knowledgeScopes = scopes,
                    )
                }
            }
        }
    }

    fun setAiOptIn(enabled: Boolean) {
        val updated = mutableState.value.readingSettings.copy(aiOptInEnabled = enabled)
        preferences.save(updated)
        mutableState.update { it.copy(readingSettings = updated) }
    }

    fun setSearchLens(lens: dev.entangle.app.domain.SearchLens) {
        mutableState.update { it.copy(searchLens = lens) }
        val currentQuery = mutableState.value.multiLensResult?.query
        if (!currentQuery.isNullOrBlank()) {
            searchWithLens(currentQuery, lens)
        }
    }

    fun searchWithLens(
        query: String,
        lens: dev.entangle.app.domain.SearchLens = mutableState.value.searchLens,
    ) {
        searchController.searchWithLens(query, lens, mutableState.value.activeScopeId)
    }

    fun reviewAssertion(
        assertionId: String,
        decision: String,
        notes: String = "",
    ) {
        viewModelScope.launch {
            handleErrors {
                repository.reviewAssertion(assertionId, decision, notes)
                val reviews = repository.pendingReviewAssertions()
                mutableState.update {
                    it.copy(
                        pendingReviews = reviews,
                        knowledgeRevision = it.knowledgeRevision + 1,
                    )
                }
            }
        }
    }

    suspend fun loadRemoteAwarePreview(
        document: LibraryDocument,
        pageIndex: Int,
        targetWidth: Int = 1000,
    ): DocumentPreview =
        try {
            repository.loadCloudPreviewWithFallback(document, pageIndex, targetWidth)
        } finally {
            val settings = repository.cloudSettingsSummary()
            if (settings != mutableState.value.cloudSettings) mutableState.update { it.copy(cloudSettings = settings) }
        }

    suspend fun loadBookCoverBitmap(document: LibraryDocument): Bitmap? = repository.loadCoverThumbnail(document)

    fun updateCloudLifecycleOptions(
        cacheBudget: CacheBudgetOption,
        autoEvict: Boolean,
        remoteStreaming: Boolean,
    ) {
        viewModelScope.launch {
            handleErrors {
                val summary =
                    repository.updateCloudLifecycleOptions(
                        cacheBudget,
                        autoEvict,
                        remoteStreaming,
                    )
                refreshLibrary()
                mutableState.update {
                    it.copy(
                        cloudSettings = summary,
                        localPdfCacheBytes = repository.localPdfCacheBytes(),
                    )
                }
            }
        }
    }

    fun runLruCacheEvictionNow() {
        val activeId = mutableState.value.selectedDocument?.id
        runCloudAction("Checking local PDF cache…") {
            val evicted = repository.evictLruCache(activeId)
            refreshLibrary()
            if (evicted == 0) {
                "Local PDF cache is already within your budget."
            } else {
                "Offloaded $evicted older cloud-backed PDF${if (evicted == 1) "" else "s"} from device storage."
            }
        }
    }

    fun uploadDocumentToDrive(document: LibraryDocument) {
        val shouldEvict = mutableState.value.cloudSettings.autoEvictAfterUpload && document.isIndexed
        runCloudAction("Uploading ${document.title}…") {
            val updated = repository.uploadDocumentToDrive(document, shouldEvict)
            refreshLibrary()
            if (updated.cachedLocally) {
                "Uploaded ${updated.title} to Google Drive."
            } else {
                "Uploaded ${updated.title} to Google Drive and removed the local copy."
            }
        }
    }

    fun offloadLocalDocument(document: LibraryDocument) {
        runCloudAction("Offloading ${document.title}…") {
            val updated = repository.offloadLocalDocument(document)
            refreshLibrary()
            "Removed local PDF for ${updated.title}. Search, connections, and notes remain offline."
        }
    }

    fun hydrateRemoteDocument(document: LibraryDocument) = setBookPinned(document, true)

    fun startDriveAuthorization(
        pickBooks: Boolean = false,
        switchAccount: Boolean = false,
        launch: (PendingIntent) -> Unit,
    ) {
        if (mutableState.value.cloudBusy) return
        val mode =
            if (pickBooks) {
                "pick"
            } else if (switchAccount) {
                "switch"
            } else {
                "connect"
            }
        val authStartedMs = SystemClock.elapsedRealtime()
        EntangleTelemetry.clientOrNull()?.onDriveAuthAttempted(mode)
        mutableState.update { it.copy(cloudBusy = true, cloudNotice = notice(R.string.cloud_contacting_drive)) }
        viewModelScope.launch {
            try {
                val result = repository.startDriveAuthorization(pickBooks, switchAccount)
                val elapsedMs = (SystemClock.elapsedRealtime() - authStartedMs).toDouble()
                if (result.hasResolution()) {
                    val pending = result.pendingIntent ?: error("Google did not return an authorization prompt.")
                    savedState["driveAuthorization"] = mode
                    EntangleTelemetry.clientOrNull()?.onDriveAuthCompleted("resolution_required", elapsedMs)
                    launch(pending)
                } else {
                    val notice = repository.finishDriveAuthorization(result, pickBooks, switchAccount)
                    EntangleTelemetry.clientOrNull()?.onDriveAuthCompleted("granted", elapsedMs)
                    finishDriveAuthorization(notice)
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                val elapsedMs = (SystemClock.elapsedRealtime() - authStartedMs).toDouble()
                EntangleTelemetry.clientOrNull()?.onDriveAuthCompleted(
                    outcome = "failed",
                    durationMs = elapsedMs,
                    failureCategory = classifyExceptionFailure(error),
                )
                finishDriveAuthorization(error.message ?: "Could not connect to Google Drive.")
            }
        }
    }

    fun onDriveAuthorizationResult(
        resultCode: Int,
        data: Intent?,
    ) {
        val mode = savedState.get<String>("driveAuthorization") ?: return
        val authStartedMs = SystemClock.elapsedRealtime()
        if (resultCode != Activity.RESULT_OK && data == null) {
            EntangleTelemetry.clientOrNull()?.onDriveAuthCompleted("canceled", 0.0, "user_canceled")
            finishDriveAuthorization("Google Drive authorization was canceled.")
            return
        }
        viewModelScope.launch {
            try {
                val result = repository.readDriveAuthorization(data)
                val elapsedMs = (SystemClock.elapsedRealtime() - authStartedMs).toDouble()
                if (resultCode == Activity.RESULT_OK) {
                    val notice = repository.finishDriveAuthorization(result, mode == "pick", mode == "switch")
                    EntangleTelemetry.clientOrNull()?.onDriveAuthCompleted("granted", elapsedMs)
                    finishDriveAuthorization(notice)
                } else {
                    EntangleTelemetry.clientOrNull()?.onDriveAuthCompleted("canceled", elapsedMs, "result_not_ok")
                    finishDriveAuthorization("Google Drive authorization was canceled.")
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                val elapsedMs = (SystemClock.elapsedRealtime() - authStartedMs).toDouble()
                EntangleTelemetry.clientOrNull()?.onDriveAuthCompleted(
                    outcome = "denied_or_failed",
                    durationMs = elapsedMs,
                    failureCategory = classifyExceptionFailure(error),
                )
                finishDriveAuthorization(error.message ?: "Google Drive access was denied.")
            }
        }
    }

    private fun finishDriveAuthorization(notice: String) {
        savedState.remove<String>("driveAuthorization")
        mutableState.update {
            it.copy(cloudBusy = false, cloudNotice = notice, cloudSettings = repository.cloudSettingsSummary())
        }
    }

    fun newRecoveryCode(): String = LibraryRecoveryFile.recoveryCode()

    fun setBookPinned(
        document: LibraryDocument,
        pinned: Boolean,
    ) {
        runCloudAction(if (pinned) "Keeping ${document.title} offline…" else "Updating offline book…") {
            val updated = repository.pinRemoteDocument(document, pinned)
            refreshLibrary()
            if (mutableState.value.selectedDocument?.id == updated.id) loadPreview(updated)
            if (pinned) "Original kept offline." else "Offline pin removed."
        }
    }

    fun disconnectGoogleDrive() {
        runCloudAction("Disconnecting Google Drive…") {
            val revoked = repository.disconnectGoogleDrive()
            withContext(Dispatchers.IO) { repository.closeReaderPdfSessions() }
            if (revoked) "Disconnected Google Drive." else "Disconnected on this device. You can also revoke access in your Google account."
        }
    }

    fun stopDriveImport(
        progress: DriveImportProgress,
        pause: Boolean,
    ) {
        if (mutableState.value.activeDriveImport?.jobId != progress.jobId) return
        DriveImportWorker.setStop(getApplication(), progress.jobId, pause)
        val notice = if (pause) "Pausing ${progress.title}…" else "Stopping ${progress.title}…"
        mutableState.update { it.copy(cloudNotice = notice) }
    }

    fun requeueDriveImport(progress: DriveImportProgress) {
        runCloudAction("Queueing ${progress.title}…") {
            val account = repository.cloudPreferences.accountEmail ?: error("Reconnect Google Drive first.")
            val queued = DriveImportWorker.enqueue(getApplication(), listOf(progress.fileId), account)
            DriveImportWorker.clearStop(getApplication(), progress.jobId)
            mutableState.update { state ->
                state.copy(
                    stoppedDriveImports = state.stoppedDriveImports.filterNot { it.jobId == progress.jobId },
                    driveImportIssue = null,
                )
            }
            if (queued == 0) "${progress.title} is already queued." else "Queued ${progress.title}."
        }
    }

    fun syncDriveBooks() {
        runCloudAction("Checking for changes in Google Drive…") {
            val count = repository.syncDriveChanges()
            if (count == 0) "No updated Drive books to index." else "Queued $count updated Drive books."
        }
    }

    fun exportLocalEncryptedVault(
        uri: Uri,
        passphrase: String,
    ) {
        runCloudAction("Exporting recovery file…") {
            repository.exportEncryptedVaultToUri(uri, passphrase)
            "Recovery file saved. Keep it and the recovery code somewhere accessible after reinstalling."
        }
    }

    fun importLocalEncryptedVault(
        uri: Uri,
        passphrase: String,
    ) {
        runCloudAction("Verifying recovery file…") {
            val report = repository.importEncryptedVaultFromUri(uri, passphrase)
            refreshLibrary()
            "Imported ${report.documentsRestored} books, ${report.annotationsRestored} notes/highlights."
        }
    }

    private fun runCloudAction(
        initialNotice: String,
        action: suspend () -> String,
    ) {
        if (mutableState.value.cloudBusy) return
        mutableState.update { it.copy(cloudBusy = true, cloudNotice = initialNotice, error = null) }
        viewModelScope.launch {
            try {
                var succeeded = false
                handleErrors {
                    val result = action()
                    succeeded = true
                    mutableState.update {
                        it.copy(
                            cloudNotice = result,
                            cloudSettings = repository.cloudSettingsSummary(),
                            localPdfCacheBytes = repository.localPdfCacheBytes(),
                            libraryIndexBytes = repository.libraryIndexBytes(),
                            optionalModelBytes = repository.optionalModelBytes(),
                            offlinePins = repository.pinnedDocuments(),
                        )
                    }
                }
                if (!succeeded) {
                    mutableState.update { it.copy(cloudNotice = null, cloudSettings = repository.cloudSettingsSummary()) }
                }
            } finally {
                mutableState.update { it.copy(cloudBusy = false) }
            }
        }
    }

    private fun notice(
        @androidx.annotation.StringRes id: Int,
        vararg args: Any,
    ): String = getApplication<Application>().getString(id, *args)

    private suspend fun handleErrors(block: suspend () -> Unit) {
        try {
            block()
        } catch (
            error: CancellationException,
        ) {
            throw error
        } catch (
            error: Exception,
        ) {
            val msg = error.message ?: "Could not complete the local operation."
            AppDiagnostics.recordAppError("viewmodel", msg)
            EntangleTelemetry.clientOrNull()?.recordError(
                category = "viewmodel",
                throwable = error,
                attributes = mapOf("failure_category" to classifyExceptionFailure(error)),
            )
            mutableState.update { it.copy(error = msg) }
        }
    }

    private fun classifyExceptionFailure(error: Throwable): String = ErrorClassification.category(error)
}
