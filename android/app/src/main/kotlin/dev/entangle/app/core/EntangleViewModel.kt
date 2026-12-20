package dev.entangle.app.core

import android.app.Activity
import android.app.Application
import android.app.PendingIntent
import android.content.Intent
import android.graphics.Bitmap
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.SystemClock
import androidx.compose.ui.geometry.Offset
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.viewModelScope
import androidx.work.WorkInfo
import androidx.work.WorkManager
import dev.entangle.app.BuildConfig
import dev.entangle.app.data.AppUpdateManager
import dev.entangle.app.data.BookCatalogCache
import dev.entangle.app.data.BookCatalogClient
import dev.entangle.app.data.BookCatalogEntry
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
import dev.entangle.app.data.ReadingPreferences
import dev.entangle.app.data.ReviewRequestException
import dev.entangle.app.data.SemanticIndexWorker
import dev.entangle.app.data.UserProfileStatsStore
import dev.entangle.app.data.WordDictionary
import dev.entangle.app.data.loadPdfPassageBounds
import dev.entangle.app.data.loadPdfWord
import dev.entangle.app.data.lookupWordPattern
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
import dev.entangle.app.domain.DocumentIdentifier
import dev.entangle.app.domain.DocumentSection
import dev.entangle.app.domain.DriveImportProgress
import dev.entangle.app.domain.KnowledgeConcept
import dev.entangle.app.domain.KnowledgeRelation
import dev.entangle.app.domain.LibraryCategory
import dev.entangle.app.domain.LibraryDocument
import dev.entangle.app.domain.OpenRouterModel
import dev.entangle.app.domain.OpenRouterSettings
import dev.entangle.app.domain.PassageConnectionRepository
import dev.entangle.app.domain.PassageLink
import dev.entangle.app.domain.ReaderAnnotation
import dev.entangle.app.domain.ReaderRelationship
import dev.entangle.app.domain.ReadingSettings
import dev.entangle.app.domain.ReadingStatsSummary
import dev.entangle.app.domain.ReferencePanelState
import dev.entangle.app.domain.ResearchTrail
import dev.entangle.app.domain.ResearchTrailStep
import dev.entangle.app.domain.RetrievalWeights
import dev.entangle.app.domain.SourcePassage
import dev.entangle.app.domain.TtsState
import dev.entangle.app.domain.UserProfile
import dev.entangle.app.domain.WordLookupState
import dev.entangle.app.features.reader.clearBottomReaderPageCache
import dev.entangle.app.telemetry.EntangleTelemetry
import dev.entangle.app.telemetry.TelemetryRedactor
import dev.entangle.app.telemetry.TelemetryStatusSnapshot
import dev.entangle.app.tts.NarrationProfile
import dev.entangle.app.tts.SpeechEngineKind
import dev.entangle.app.tts.TtsModelManager
import dev.entangle.app.tts.TtsModelManagerState
import dev.entangle.app.tts.TtsModelVariant
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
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
    val organizingLibrary: Boolean = false,
    val organizeStatus: String? = null,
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
    private var previewJob: Job? = null
    private var windowPrefetchJob: Job? = null
    private var boundsJob: Job? = null
    private var referenceJob: Job? = null
    private var wordJob: Job? = null
    private var conceptJob: Job? = null
    private var searchJob: Job? = null
    private var organizeJob: Job? = null
    private var assistantJob: Job? = null
    private var linksJob: Job? = null
    private var cachedBoundsKey: Pair<String, Int>? = null
    private val slidingPageCache = linkedMapOf<Pair<String, Int>, DocumentPreview>()
    private var openRouterJob: Job? = null
    private var appUpdateCheckJob: Job? = null
    private var appUpdateDownloadJob: Job? = null
    private var bottomReaderJob: Job? = null
    private var primaryPageDirection = 1
    private val positionMutex = Mutex()
    private val connectionMutex = Mutex()
    private val feedbackWrites = mutableSetOf<Set<String>>()
    private var activeInteractionId: String? = null
    private var bottomReaderOpenedAtMs: Long = 0L
    private var activeBottomReaderRequestId: String? = null
    private var activeBottomReaderConnectionId: String? = null
    private var activeBottomReaderStatementId: String? = null
    private var activeBottomReaderChannel: String? = null
    private var activeBottomReaderRank: Int = 0
    private var activeBottomReaderSourceDocId: String? = null
    private var activeBottomReaderStartedMs: Long = 0L
    private var appInForeground: Boolean = false
    private var readerSessionActive: Boolean = false
    private var activeReadingStartElapsedMs: Long = 0L
    private var activeReadingDocId: String? = null
    private var activeReadingDocTitle: String? = null
    private var readingHeartbeatJob: Job? = null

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
                val documents = repository.documents()
                val model = repository.modelInfo()
                val categories = repository.categories()
                val profiles = repository.domainProfiles()
                val scopes = repository.knowledgeScopes()
                val reviews = repository.pendingReviewAssertions()
                val weights = repository.retrievalWeights()
                val termCount = repository.terminologyEntryCount()
                val trails = repository.researchTrails()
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
        val indexingChanged =
            documents.map { it.id to it.indexedPassages } != previousDocs.map { it.id to it.indexedPassages }
        val readyCountChanged =
            documents.count { it.ingestionState == "ready" } != previousDocs.count { it.ingestionState == "ready" }
        val cacheChanged =
            readyCountChanged ||
                documents.size != previousDocs.size ||
                documents.map { it.id to it.cachedLocally } != previousDocs.map { it.id to it.cachedLocally }
        val current = mutableState.value.selectedDocument
        val updated = documents.find { it.id == current?.id }
        val selectedMetadataChanged =
            updated == null ||
                current == null ||
                updated.indexedPassages != current.indexedPassages ||
                updated.ingestionState != current.ingestionState ||
                updated.cachedLocally != current.cachedLocally ||
                updated.sourceProvider != current.sourceProvider ||
                updated.sourceLocator != current.sourceLocator ||
                updated.remoteEtag != current.remoteEtag ||
                updated.lastReadAt != current.lastReadAt ||
                updated.title != current.title ||
                updated.error != current.error
        mutableState.update { state ->
            state.copy(
                documents = documents,
                categories = categories,
                libraryIndexBytes = repository.libraryIndexBytes(),
                offlinePins = repository.pinnedDocuments(),
                catalogMetadata = catalogCache.all(),
                localPdfCacheBytes = if (cacheChanged) repository.localPdfCacheBytes() else state.localPdfCacheBytes,
                cloudSettings = repository.cloudSettingsSummary(),
                selectedDocument =
                    if (selectedMetadataChanged) {
                        updated?.copy(pageIndex = current?.pageIndex ?: 0, scrollOffset = current?.scrollOffset ?: 0)
                    } else {
                        current
                    },
            )
        }
        if (indexingChanged) refreshSemanticProgress()
        if (updated != null && (updated.indexedPassages != current?.indexedPassages || updated.ingestionState != current?.ingestionState)) {
            loadReaderData(updated.id)
        } else if (updated != null && readyCountChanged) {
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
                importStatus = if (uris.size == 1) "Adding your book…" else "Adding ${uris.size} books…",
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
                                    if (uris.size == 1) "Adding your book…" else "Importing ${index + 1} of ${uris.size} books…",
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
        mutableState.update { it.copy(importing = true, error = null, importStatus = "Adding $title…") }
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
        mutableState.update { it.copy(folderScanning = true, importStatus = "Scanning folders…", error = null) }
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
                            if (uriKey in knownKeys || file.dedupKey in knownKeys || file.displayName.lowercase() in existingTitles) {
                                continue
                            }
                            runCatching {
                                val doc = repository.importDocumentWithName(file.uri, file.displayName)
                                preferences.markSourceImported(uriKey)
                                preferences.markSourceImported(file.dedupKey)
                                knownKeys.add(uriKey)
                                knownKeys.add(file.dedupKey)
                                existingTitles.add(file.displayName.lowercase())
                                if (doc.ingestionState != "ready") {
                                    IngestionWorker.enqueue(getApplication(), doc.id)
                                }
                                importedDocs += doc
                                added += 1
                                mutableState.update { it.copy(importStatus = "Imported $added books from folders…") }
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
        if (appInForeground == foreground) return
        if (!foreground) {
            flushReadingTime()
            appInForeground = false
            syncReadingClockState()
        } else {
            appInForeground = true
            syncReadingClockState()
            onAppUpdateResume()
        }
    }

    fun setReaderSessionActive(active: Boolean) {
        if (readerSessionActive == active) return
        flushReadingTime()
        readerSessionActive = active
        syncReadingClockState()
    }

    private fun currentReadingBook(): Pair<String?, String?> {
        val state = mutableState.value
        val doc = state.bottomReader?.document ?: state.selectedDocument
        return doc?.id to doc?.title
    }

    private fun syncReadingClockState() {
        val (docId, docTitle) = currentReadingBook()
        if (appInForeground && readerSessionActive && docId != null) {
            activeReadingDocId = docId
            activeReadingDocTitle = docTitle
            if (activeReadingStartElapsedMs == 0L) {
                activeReadingStartElapsedMs = SystemClock.elapsedRealtime()
            }
            if (readingHeartbeatJob?.isActive != true) {
                readingHeartbeatJob =
                    viewModelScope.launch {
                        while (isActive && appInForeground && readerSessionActive) {
                            delay(15_000L)
                            flushReadingTime()
                        }
                    }
            }
        } else {
            readingHeartbeatJob?.cancel()
            readingHeartbeatJob = null
            activeReadingStartElapsedMs = 0L
            activeReadingDocId = docId
            activeReadingDocTitle = docTitle
        }
    }

    private fun flushReadingTime() {
        val started = activeReadingStartElapsedMs
        if (started <= 0L) return
        val now = SystemClock.elapsedRealtime()
        val delta = (now - started).coerceAtLeast(0L)
        activeReadingStartElapsedMs = if (appInForeground && readerSessionActive && activeReadingDocId != null) now else 0L
        if (delta >= 1_000L) {
            profileStatsStore.recordReadingDuration(activeReadingDocId, activeReadingDocTitle, delta)
            refreshProfileAndStats()
        }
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

    private fun sourceTypeForDocument(document: LibraryDocument): String =
        if (document.sourceProvider == "google_drive" || document.isAvailableRemotely) "google_drive" else "local"

    fun createCategory(name: String) {
        if (mutableState.value.categories.any { it.name.equals(name.trim(), ignoreCase = true) }) {
            mutableState.update { it.copy(error = "A category with this name already exists.") }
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
        if (targets.isEmpty()) return
        val onlineEnabled = mutableState.value.readingSettings.onlineCatalogLookup
        if (showBanner) organizeJob?.cancel()
        val job =
            viewModelScope.launch {
                if (showBanner) {
                    mutableState.update {
                        it.copy(organizingLibrary = true, organizeStatus = "Matching books with catalog…")
                    }
                }
                try {
                    var changed = false
                    targets.forEachIndexed { index, (doc, hint) ->
                        currentCoroutineContext().ensureActive()
                        if (showBanner) {
                            mutableState.update {
                                it.copy(organizeStatus = "Checking ${index + 1} of ${targets.size}: ${doc.title}…")
                            }
                        }
                        val localFile = doc.localPath.takeIf { it.isNotBlank() }?.let(::File)
                        val result =
                            runCatching {
                                BookCatalogClient.resolveBookCatalog(
                                    title = doc.title,
                                    localFile = localFile,
                                    mediaType = doc.mediaType,
                                    discoverHint = hint,
                                    onlineLookupEnabled = onlineEnabled,
                                )
                            }.getOrNull()
                        val entry =
                            BookCatalogEntry(
                                author = result?.author ?: catalogCache.get(doc.id)?.author,
                                primaryCategory = result?.primaryCategory,
                                subjects = result?.subjects.orEmpty(),
                                isbn = result?.isbn ?: catalogCache.get(doc.id)?.isbn,
                                source = result?.source ?: "checked",
                                updatedAtMs = System.currentTimeMillis(),
                            )
                        catalogCache.put(doc.id, entry)
                        val categoryName = result?.primaryCategory
                        if (!categoryName.isNullOrBlank()) {
                            runCatching {
                                val category = repository.resolveOrCreateCategory(categoryName)
                                if (repository.setCatalogCategory(doc.id, category.id)) {
                                    changed = true
                                }
                            }
                        }
                    }
                    if (changed) {
                        refreshLibrary()
                    } else {
                        mutableState.update { it.copy(catalogMetadata = catalogCache.all()) }
                    }
                } finally {
                    if (showBanner) {
                        mutableState.update { it.copy(organizingLibrary = false, organizeStatus = null) }
                    }
                }
            }
        if (showBanner) organizeJob = job
    }

    private fun loadPassageLinks() {
        val document = mutableState.value.selectedDocument ?: return
        val targetKey = document.id to document.pageIndex
        val sameTarget = cachedBoundsKey == targetKey
        linksJob?.cancel()
        if (!sameTarget) {
            boundsJob?.cancel()
            cachedBoundsKey = null
            mutableState.update {
                it.copy(
                    passageLinks = emptyList(),
                    pdfPassageBounds = emptyList(),
                    passages = if (document.mediaType == "application/pdf") emptyList() else it.passages,
                )
            }
        }
        linksJob =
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
        if (document.mediaType != "application/pdf" || Build.VERSION.SDK_INT < 35) return
        val state = mutableState.value
        val current = state.selectedDocument ?: return
        if (current.id != document.id || current.pageIndex != document.pageIndex) return
        val pagePassages = state.passages.filter { it.documentId == document.id && it.pageNumber == document.pageIndex + 1 }
        if (pagePassages.isEmpty()) return
        val targetKey = document.id to document.pageIndex
        if (cachedBoundsKey == targetKey && state.pdfPassageBounds.isNotEmpty()) return
        val previewReady =
            document.cachedLocally ||
                (state.preview?.let { it.pageIndex == document.pageIndex && it.bitmap != null } == true)
        if (!previewReady) return
        boundsJob?.cancel()
        boundsJob =
            viewModelScope.launch {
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
                        openRouterNotice = "Key saved on this device.",
                    )
                }
                loadOpenRouterModels()
            } catch (error: Exception) {
                mutableState.update { it.copy(openRouterNotice = error.message ?: "Could not save the API key.") }
            } finally {
                mutableState.update { it.copy(openRouterKeySaving = false) }
            }
        }
    }

    fun removeOpenRouterKey() {
        stopPassageReview()
        openRouterPreferences.removeKey()
        mutableState.update { it.copy(openRouter = openRouterPreferences.settings(), openRouterNotice = "API key removed.") }
        viewModelScope.launch { openRouterConnector.clearCachedReviews() }
    }

    fun loadOpenRouterModels() {
        openRouterJob?.cancel()
        mutableState.update { it.copy(openRouterLoading = true, openRouterNotice = null) }
        openRouterJob =
            viewModelScope.launch {
                try {
                    val models = openRouterConnector.models()
                    mutableState.update { it.copy(openRouterModels = models, openRouterNotice = "Model list updated.") }
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (error: Exception) {
                    mutableState.update {
                        it.copy(
                            openRouterNotice =
                                error.message ?: "Could not load OpenRouter models.",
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
        openRouterJob =
            viewModelScope.launch {
                try {
                    openRouterConnector.testConnection()
                    mutableState.update { it.copy(openRouterNotice = "OpenRouter connection is ready.") }
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (error: Exception) {
                    mutableState.update { it.copy(openRouterNotice = error.message ?: "Connection test failed.") }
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
                panel.copy(reviewLoading = false, reviewRetryable = true, reviewNotice = "AI review paused.")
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
        referenceJob?.cancel()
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
                        feedbackSaving = feedbackWrites.filter { passage.id in it }.map { (it - passage.id).single() }.toSet(),
                        retrievalRequestId = retrievalRequestId,
                        retrievalMode = activeMode,
                    ),
            )
        }
        referenceJob =
            viewModelScope.launch {
                try {
                    val reviewCandidates =
                        connectionMutex.withLock {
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
                        failureCategory = classifyExceptionCategory(err),
                        durationMs = elapsed,
                        throwable = err,
                    )
                    updateReferencePanel { it.copy(isLoading = false, error = "Could not retrieve passage connections.") }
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
        val targetRef = panel.references.find { it.id == target } ?: return
        val rank =
            if (targetRef.rankIndex > 0) {
                targetRef.rankIndex
            } else {
                (panel.references.indexOfFirst { it.id == target }.takeIf { it >= 0 } ?: 0) + 1
            }
        val connId = targetRef.resolvedConnectionId(sourcePassage.id)
        val stmtId = targetRef.resolvedStatementId(connId, rank)
        val voteStr = if (vote == ConnectionFeedback.HELPFUL) "up" else "down"
        val reqId = panel.retrievalRequestId.ifBlank { activeInteractionId.orEmpty() }
        EntangleTelemetry.clientOrNull()?.onConnectionFeedbackAction(
            retrievalRequestId = reqId,
            connectionId = connId,
            statementId = stmtId,
            vote = voteStr,
            feedbackReason = reason,
            channel = targetRef.discoveryChannel,
            rank = rank,
            retrievalMode = panel.retrievalMode,
            sourceDocumentId = sourcePassage.documentId,
            targetDocumentId = targetRef.location.documentId,
            sourceCategory = categoryLabelForDocument(sourcePassage.documentId),
            targetCategory = categoryLabelForDocument(targetRef.location.documentId),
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
        val panel = mutableState.value.referencePanel ?: return
        val sourcePassageObj = panel.sourcePassage
        val targetRef = panel.references.find { it.id == target }
        val source = sourcePassageObj?.id ?: return
        if (source == target || targetRef == null) return
        val interactionIdSnapshot = panel.retrievalRequestId.ifBlank { activeInteractionId.orEmpty() }
        val rank =
            if (targetRef.rankIndex > 0) {
                targetRef.rankIndex
            } else {
                (panel.references.indexOfFirst { it.id == target }.takeIf { it >= 0 } ?: 0) + 1
            }
        val pair = setOf(source, target)
        if (!feedbackWrites.add(pair)) return
        mutableState.update {
            it.copy(referencePanel = panel.copy(feedbackSaving = panel.feedbackSaving + target, feedbackNotice = null))
        }
        viewModelScope.launch {
            try {
                connectionMutex.withLock {
                    passageConnections.setConnectionFeedback(source, target, feedback)
                    val voteStr =
                        when (feedback) {
                            ConnectionFeedback.HELPFUL -> "up"
                            ConnectionFeedback.UNHELPFUL -> "down"
                            null -> null
                        }
                    val connId = targetRef.resolvedConnectionId(source)
                    val stmtId = targetRef.resolvedStatementId(connId, rank)
                    EntangleTelemetry.clientOrNull()?.onConnectionFeedbackAction(
                        retrievalRequestId = interactionIdSnapshot,
                        connectionId = connId,
                        statementId = stmtId,
                        vote = voteStr,
                        feedbackReason = if (feedback == targetRef.feedback) targetRef.feedbackReason else null,
                        channel = targetRef.discoveryChannel,
                        rank = rank,
                        retrievalMode = panel.retrievalMode,
                        sourceDocumentId = sourcePassageObj.documentId,
                        targetDocumentId = targetRef.location.documentId,
                        sourceCategory = categoryLabelForDocument(sourcePassageObj.documentId),
                        targetCategory = categoryLabelForDocument(targetRef.location.documentId),
                    )
                    if (feedback != null) {
                        profileStatsStore.recordFeedbackSubmitted()
                        refreshProfileAndStats()
                    }
                    AppDiagnostics.recordConnectionFeedback(
                        interactionIdSnapshot,
                        sourcePassageObj,
                        targetRef.copy(feedbackReason = null),
                        feedback,
                    )
                    updateFeedbackPanel(pair) { current, related ->
                        current.withUpdatedReference(related) {
                            it.copy(
                                feedback = feedback,
                                feedbackReason = if (feedback == it.feedback) it.feedbackReason else null,
                            )
                        }
                    }
                    refreshTelemetryStatus()
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                updateFeedbackPanel(pair) { current, _ -> current.copy(feedbackNotice = "Could not save connection feedback.") }
            } finally {
                feedbackWrites.remove(pair)
                updateFeedbackPanel(pair) { current, related -> current.copy(feedbackSaving = current.feedbackSaving - related) }
            }
        }
    }

    private fun updateFeedbackPanel(
        pair: Set<String>,
        update: (ReferencePanelState, String) -> ReferencePanelState,
    ) {
        fun updateTrail(panel: ReferencePanelState): ReferencePanelState {
            val previous = panel.previous?.let(::updateTrail)
            val current = if (previous === panel.previous) panel else panel.copy(previous = previous)
            val source = current.sourcePassage?.id ?: return current
            return if (source in pair) update(current, (pair - source).single()) else current
        }
        mutableState.update { it.copy(referencePanel = it.referencePanel?.let(::updateTrail)) }
    }

    fun stopPassageReview() {
        if (mutableState.value.referencePanel?.reviewLoading != true) return
        referenceJob?.cancel()
        mutableState.update { state ->
            state.copy(
                referencePanel =
                    state.referencePanel?.copy(
                        reviewLoading = false,
                        reviewNotice = "AI review stopped.",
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
        referenceJob?.cancel()
        mutableState.update {
            it.copy(referencePanel = panel.copy(reviewLoading = true, reviewNotice = null, reviewRetryable = false))
        }
        referenceJob = viewModelScope.launch { reviewReferences(source, candidates) }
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
        mutableState.update { state -> state.copy(referencePanel = state.referencePanel?.let(update)) }
    }

    fun lookupPdfWord(point: Offset) {
        val document = mutableState.value.selectedDocument ?: return
        if (mutableState.value.preview?.pageIndex != document.pageIndex) return
        startWordLookup(null, document) { lookupId, domain, subject ->
            if (Build.VERSION.SDK_INT < 35) {
                WordLookupState(
                    loading = false,
                    notice = "Open Text view to look up words on this Android version.",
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
                        notice = "Hold directly on a printed word. Scanned pages need selectable text.",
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
        wordJob?.cancel()
        val lookupId = "dict_${UUID.randomUUID().toString().replace("-", "").take(16)}"
        val bookSubject = categoryLabelForDocument(document.id)
        val activeDomain =
            mutableState.value.domainProfiles
                .find { it.id == mutableState.value.readingSettings.activeDomainId }
                ?.id ?: "general"
        val startedMs = SystemClock.elapsedRealtime()
        val online = EntangleTelemetry.currentNetworkStatus() != "offline"
        EntangleTelemetry.clientOrNull()?.onDictionaryLookupStarted(
            lookupId = lookupId,
            term = term.orEmpty(),
            detectedDomain = activeDomain,
            bookSubject = bookSubject,
            onlineSource = online,
        )
        mutableState.update {
            it.copy(
                wordLookup =
                    WordLookupState(
                        term = term.orEmpty(),
                        lookupId = lookupId,
                        detectedDomain = activeDomain,
                        bookSubject = bookSubject,
                        onlineSource = online,
                    ),
            )
        }
        wordJob =
            viewModelScope.launch {
                val result =
                    try {
                        load(lookupId, activeDomain, bookSubject)
                    } catch (cancelled: CancellationException) {
                        throw cancelled
                    } catch (err: Exception) {
                        val elapsed = (SystemClock.elapsedRealtime() - startedMs).toDouble()
                        EntangleTelemetry.clientOrNull()?.onDictionaryLookupFailed(
                            lookupId = lookupId,
                            term = term.orEmpty(),
                            detectedDomain = activeDomain,
                            bookSubject = bookSubject,
                            provider = "wordnet31_offline",
                            failureCategory = classifyExceptionCategory(err),
                            durationMs = elapsed,
                            onlineSource = false,
                        )
                        WordLookupState(
                            term = term.orEmpty(),
                            loading = false,
                            notice = "Could not look up this word.",
                            lookupId = lookupId,
                            detectedDomain = activeDomain,
                            bookSubject = bookSubject,
                        )
                    }
                currentCoroutineContext().ensureActive()
                val current = mutableState.value.selectedDocument
                if (current?.id == document.id && current.pageIndex == document.pageIndex) {
                    mutableState.update { it.copy(wordLookup = result) }
                }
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
        val spellings = setOf(term.lowercase(), headword.lowercase())
        val citations =
            repository
                .search(headword)
                .filter { passage -> lookupWordPattern.findAll(passage.text).any { it.value.lowercase() in spellings } }
                .sortedBy { it.documentId == document.id }
                .distinctBy { it.documentId }
                .take(4)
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
        wordJob?.cancel()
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
        referenceJob?.cancel()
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
        referenceJob?.cancel()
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

    fun openDocument(document: LibraryDocument) = openDocumentInternal(document, true)

    private fun openDocumentInternal(
        document: LibraryDocument,
        recordRead: Boolean,
    ) {
        val openStartedMs = SystemClock.elapsedRealtime()
        flushReadingTime()
        val previousDoc = mutableState.value.selectedDocument
        referenceJob?.cancel()
        dismissWordLookup()
        searchJob?.cancel()
        conceptJob?.cancel()
        linksJob?.cancel()
        boundsJob?.cancel()
        windowPrefetchJob?.cancel()
        cachedBoundsKey = null
        primaryPageDirection = 1
        slidingPageCache.keys.removeAll { it.first != document.id }
        savedState["documentId"] = document.id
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
        val sourceType = sourceTypeForDocument(document)
        if (previousDoc != null && previousDoc.id != document.id) {
            telemetry?.onReaderSwitched("primary", "primary", document.id, sourceType)
        }
        if (document.pageIndex > 0 || document.scrollOffset > 0) {
            telemetry?.onReaderPositionRestored("primary", document.id, sourceType, document.pageIndex, document.scrollOffset)
        }
        if (recordRead) {
            AppDiagnostics.recordDocumentOpened(document)
            profileStatsStore.recordBookOpened(document.id, document.title)
            refreshProfileAndStats()
        }
        syncReadingClockState()
        viewModelScope.launch {
            handleErrors {
                if (recordRead) repository.markOpened(document.id)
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
        EntangleTelemetry.clientOrNull()?.onReaderSwitched(fromMode, toMode, document.id, sourceTypeForDocument(document))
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
        val count =
            when (document.mediaType) {
                "application/pdf" ->
                    maxOf(
                        mutableState.value.preview?.pageCount ?: 1,
                        if (mutableState.value.pdfFallbackDocumentId == document.id) mutableState.value.pdfFallbackPageCount else 1,
                    )
                "application/vnd.comicbook+zip", "application/x-cbz" ->
                    CbzMangaArchive.listEntries(document.localPath).size.coerceAtLeast(1)
                else ->
                    mutableState.value.passages.size
                        .coerceAtLeast(1)
            }
        if (pageIndex !in 0 until count || pageIndex == document.pageIndex) return
        AppDiagnostics.recordPageChanged(document, pageIndex)
        profileStatsStore.recordPageTurned(document.id, document.title)
        refreshProfileAndStats()
        primaryPageDirection = if (pageIndex > document.pageIndex) 1 else -1
        dismissWordLookup()
        savePosition(pageIndex, 0)
        loadPassageLinks()
        if (document.mediaType == "application/pdf") loadPreview(document.copy(pageIndex = pageIndex, scrollOffset = 0))
    }

    fun selectPassage(passage: SourcePassage) {
        if (mutableState.value.selectedPassage?.id == passage.id) return
        mutableState.update { it.copy(selectedPassage = passage, selectedConcepts = emptyList()) }
        conceptJob?.cancel()
        conceptJob =
            viewModelScope.launch {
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
            mutableState.update { it.copy(error = "This book is no longer in the library.") }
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
        viewModelScope.launch {
            positionMutex.withLock { handleErrors { repository.savePosition(document.id, pageIndex, scrollOffset) } }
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
    }

    fun searchDocument(query: String) {
        val id = mutableState.value.selectedDocument?.id ?: return
        searchJob?.cancel()
        mutableState.update { it.copy(readerSearchLoading = query.isNotBlank()) }
        searchJob =
            viewModelScope.launch {
                handleErrors {
                    val results = if (query.isBlank()) emptyList() else repository.search(query, id)
                    mutableState.update { it.copy(readerSearchResults = results) }
                }
                mutableState.update { it.copy(readerSearchLoading = false) }
            }
    }

    fun searchLibrary(query: String) {
        searchJob?.cancel()
        searchJob =
            viewModelScope.launch {
                handleErrors {
                    val results = if (query.isBlank()) emptyList() else repository.search(query)
                    mutableState.update { it.copy(librarySearchResults = results) }
                }
            }
    }

    fun findReferences(concept: KnowledgeConcept) {
        mutableState.update { it.copy(referencePanel = ReferencePanelState(concept.label, emptyList(), null, isLoading = true)) }
        referenceJob?.cancel()
        referenceJob =
            viewModelScope.launch {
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
        val panel = mutableState.value.referencePanel
        if (panel != null) {
            val idx = panel.references.indexOfFirst { it.id == id }
            panel.references.getOrNull(idx)?.let { ref ->
                val rank = if (ref.rankIndex > 0) ref.rankIndex else idx + 1
                val sourcePassage = panel.sourcePassage
                if (sourcePassage != null) {
                    val connId = ref.resolvedConnectionId(sourcePassage.id)
                    val stmtId = ref.resolvedStatementId(connId, rank)
                    EntangleTelemetry.clientOrNull()?.onConnectionResultOpened(
                        retrievalRequestId = panel.retrievalRequestId.ifBlank { activeInteractionId.orEmpty() },
                        connectionId = connId,
                        statementId = stmtId,
                        channel = ref.discoveryChannel,
                        rank = rank,
                        sourceDocumentId = sourcePassage.documentId,
                        targetDocumentId = ref.location.documentId,
                        retrievalMode = panel.retrievalMode,
                        openTarget = "details_preview",
                        readerOpenedSuccess = true,
                    )
                }
                AppDiagnostics.recordConnectionSelected(
                    activeInteractionId,
                    panel.sourcePassage,
                    ref,
                    panel.selectedGroup,
                    idx,
                )
            }
        }
        mutableState.update { it.copy(referencePanel = it.referencePanel?.copy(selectedReferenceId = id)) }
    }

    fun selectReferenceGroup(group: ConnectionGroup) =
        mutableState.update { it.copy(referencePanel = it.referencePanel?.copy(selectedGroup = group)) }

    fun saveCurrentResearchTrail() {
        val panel = mutableState.value.referencePanel ?: return
        val chain =
            generateSequence(panel) { it.previous }
                .toList()
                .reversed()
        val steps =
            chain.mapIndexedNotNull { index, node ->
                val passage = node.sourcePassage ?: return@mapIndexedNotNull null
                val excerpt = passage.text.trim().take(120)
                ResearchTrailStep(
                    stepOrder = index,
                    stepKind = "passage",
                    entityId = passage.id,
                    title =
                        buildString {
                            append(passage.documentTitle)
                            passage.pageNumber?.let { page -> append(" · p.$page") }
                        },
                    subtitle = node.concept,
                    note = excerpt,
                )
            }
        if (steps.isEmpty()) return
        val firstTitle = steps.first().title
        val lastTitle = steps.last().title
        val trailTitle = if (steps.size == 1) firstTitle else "$firstTitle → $lastTitle (${steps.size} steps)"
        val id = "trail:${UUID.randomUUID()}"
        viewModelScope.launch {
            handleErrors {
                repository.saveResearchTrail(id, trailTitle, steps)
                val trails = repository.researchTrails()
                mutableState.update { state ->
                    state.copy(
                        researchTrails = trails,
                        referencePanel = state.referencePanel?.copy(trailNotice = "Saved research trail."),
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
        referenceJob?.cancel()
        wordJob?.cancel()
        windowPrefetchJob?.cancel()
        recordBottomReaderClosed()
        bottomReaderOpenedAtMs = SystemClock.elapsedRealtime()
        val matchedRef = returnPanel?.references?.find { it.id == passage.id }
        val sourcePassage = returnPanel?.sourcePassage
        val reqId = returnPanel?.retrievalRequestId?.ifBlank { activeInteractionId.orEmpty() } ?: activeInteractionId.orEmpty()
        val rank =
            matchedRef?.let { ref ->
                if (ref.rankIndex >
                    0
                ) {
                    ref.rankIndex
                } else {
                    (returnPanel.references.indexOfFirst { it.id == ref.id }.takeIf { it >= 0 } ?: 0) + 1
                }
            } ?: 0
        val connId =
            when {
                sourcePassage != null && matchedRef != null -> matchedRef.resolvedConnectionId(sourcePassage.id)
                matchedRef != null ->
                    matchedRef.connectionId.ifBlank {
                        TelemetryRedactor.connectionId(sourcePassage?.id.orEmpty(), passage.id, matchedRef.discoveryChannel)
                    }
                else -> TelemetryRedactor.connectionId(sourcePassage?.id.orEmpty(), passage.id, "DIRECT")
            }
        val stmtId = matchedRef?.resolvedStatementId(connId, rank) ?: TelemetryRedactor.statementId(connId, emptyList(), "DIRECT", rank)
        activeBottomReaderRequestId = reqId
        activeBottomReaderConnectionId = connId
        activeBottomReaderStatementId = stmtId
        activeBottomReaderChannel = matchedRef?.discoveryChannel ?: "DIRECT"
        activeBottomReaderRank = rank
        activeBottomReaderSourceDocId = sourcePassage?.documentId
        activeBottomReaderStartedMs = SystemClock.elapsedRealtime()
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
        syncReadingClockState()
    }

    private suspend fun restoreBottomReader() {
        val snapshot = savedState.get<Bundle>("bottomReader") ?: return
        val anchorId = snapshot.getString("passage") ?: return
        val passage = repository.readingWindow(anchorId).firstOrNull { it.id == anchorId } ?: return
        EntangleTelemetry.clientOrNull()?.onReaderPositionRestored(
            readerRole = "secondary_bottom",
            documentId = passage.documentId,
            sourceType = "local",
            pageIndex = snapshot.getInt("page"),
            scrollOffset = snapshot.getInt("index"),
        )
        showBottomReader(passage, snapshot = snapshot)
    }

    private fun showBottomReader(
        passage: SourcePassage,
        returnPanel: ReferencePanelState? = null,
        snapshot: Bundle? = null,
    ) {
        val reader =
            BottomReaderState(
                document = null,
                passages = listOf(passage),
                currentIndex = snapshot?.getInt("index") ?: passage.ordinal,
                detent = BottomReaderDetent.entries.firstOrNull { it.name == snapshot?.getString("detent") } ?: BottomReaderDetent.HALF,
                loading = true,
                returnPanel = returnPanel,
                openedPassage = passage,
                pdfPageIndex = snapshot?.getInt("page") ?: ((passage.pageNumber ?: 1) - 1).coerceAtLeast(0),
                sessionId = snapshot?.getString("session") ?: UUID.randomUUID().toString(),
            )
        mutableState.update { it.copy(referencePanel = null, wordLookup = null, bottomReader = reader) }
        saveBottomReader()
        loadBottomReaderContent(reader)
    }

    private fun loadBottomReaderContent(reader: BottomReaderState) {
        val anchor = reader.openedPassage ?: return
        bottomReaderJob?.cancel()
        bottomReaderJob =
            viewModelScope.launch {
                val loadStartMs = SystemClock.elapsedRealtime()
                try {
                    val document = reader.document ?: repository.findDocument(anchor.documentId)
                    if (document == null) {
                        val elapsed = (SystemClock.elapsedRealtime() - loadStartMs).toDouble()
                        emitBottomReaderOutcome(anchor, null, success = false, durationMs = elapsed, failureCategory = "document_missing")
                        updateBottomReader(reader.sessionId) {
                            it.copy(loading = false, error = "This book is no longer in the library.")
                        }
                        return@launch
                    }
                    val pageCount = if (document.isPdf) repository.indexedPdfPageCount(document.id) else 0
                    val passages =
                        if (document.isPdf) {
                            repository.passages(document.id, reader.pdfPageIndex + 1)
                        } else {
                            val start = ((reader.currentIndex / 16) - 1).coerceAtLeast(0) * 16
                            repository.passageRange(document.id, start, 48)
                        }.filter { it.editionId == anchor.editionId }
                    val first = if (document.isPdf) passages.indexOfFirst { it.id == anchor.id }.coerceAtLeast(0) else reader.currentIndex
                    val elapsed = (SystemClock.elapsedRealtime() - loadStartMs).toDouble()
                    emitBottomReaderOutcome(
                        anchor,
                        document,
                        success = true,
                        durationMs = elapsed,
                        pageNumber = passagePageNumber(anchor, reader.pdfPageIndex),
                    )
                    updateBottomReader(reader.sessionId) {
                        it.copy(
                            document = document,
                            passages = if (passages.isEmpty() && anchor.pageNumber == reader.pdfPageIndex + 1) listOf(anchor) else passages,
                            currentIndex = if (document.isPdf) first else it.currentIndex,
                            loading = false,
                            error = null,
                            indexedPdfPageCount = pageCount,
                        )
                    }
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (err: Exception) {
                    val elapsed = (SystemClock.elapsedRealtime() - loadStartMs).toDouble()
                    emitBottomReaderOutcome(
                        anchor,
                        reader.document,
                        success = false,
                        durationMs = elapsed,
                        failureCategory = classifyExceptionCategory(err),
                    )
                    updateBottomReader(reader.sessionId) { it.copy(loading = false, error = "Could not load this book's indexed text.") }
                }
            }
    }

    private fun passagePageNumber(
        anchor: SourcePassage,
        pdfPageIndex: Int,
    ): Int = anchor.pageNumber ?: (pdfPageIndex + 1)

    private fun emitBottomReaderOutcome(
        anchor: SourcePassage,
        document: LibraryDocument?,
        success: Boolean,
        durationMs: Double,
        pageNumber: Int? = anchor.pageNumber,
        failureCategory: String? = null,
    ) {
        val telemetry = EntangleTelemetry.clientOrNull() ?: return
        val sourceType = document?.let(::sourceTypeForDocument) ?: "local"
        val reqId = activeBottomReaderRequestId.orEmpty()
        val connId = activeBottomReaderConnectionId
        val stmtId = activeBottomReaderStatementId
        val sourceDocId = activeBottomReaderSourceDocId
        if (sourceDocId != null && connId != null && stmtId != null) {
            telemetry.onConnectionResultOpened(
                retrievalRequestId = reqId,
                connectionId = connId,
                statementId = stmtId,
                channel = activeBottomReaderChannel ?: "DIRECT",
                rank = activeBottomReaderRank,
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
        val reader = mutableState.value.bottomReader
        val passage = reader?.openedPassage
        if (reader == null || passage == null) {
            savedState.remove<Bundle>("bottomReader")
            return
        }
        savedState["bottomReader"] =
            Bundle().apply {
                putString("passage", passage.id)
                putString("session", reader.sessionId)
                putString("detent", reader.detent.name)
                putInt("page", reader.pdfPageIndex)
                putInt("index", reader.currentIndex)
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
        flushReadingTime()
        recordBottomReaderClosed()
        bottomReaderJob?.cancel()
        mutableState.update { it.copy(bottomReader = null) }
        saveBottomReader()
        syncReadingClockState()
    }

    private fun recordBottomReaderClosed() {
        if (bottomReaderOpenedAtMs <= 0L) return
        val reader = mutableState.value.bottomReader
        AppDiagnostics.recordBottomReaderClosed(
            reader?.currentPassage ?: reader?.openedPassage,
            (SystemClock.elapsedRealtime() - bottomReaderOpenedAtMs).coerceAtLeast(0L),
        )
        bottomReaderOpenedAtMs = 0L
    }

    fun startTtsFromPassage(passageId: String? = null) {
        startTtsInternal(passageId, charOffset = 0)
    }

    fun startTtsFromOffset(
        passageId: String,
        charOffset: Int,
    ) {
        startTtsInternal(passageId, charOffset)
    }

    fun seekTtsPassage(
        passageId: String,
        charOffset: Int = 0,
    ) {
        if (!ttsController.seekToPassage(passageId, charOffset)) {
            startTtsInternal(passageId, charOffset)
        }
    }

    private fun startTtsInternal(
        passageId: String?,
        charOffset: Int,
    ) {
        val selected = mutableState.value.selectedDocument
        if (selected != null && selected.mediaType == "application/pdf") {
            viewModelScope.launch {
                val allPassages = repository.passages(selected.id)
                if (allPassages.isEmpty()) return@launch
                activeTtsPassages = allPassages
                val idx =
                    passageId
                        ?.let { id -> allPassages.indexOfFirst { it.id == id }.takeIf { it >= 0 } }
                        ?: allPassages.indexOfFirst { it.pageNumber == selected.pageIndex + 1 }.takeIf { it >= 0 }
                        ?: allPassages.indexOfFirst { (it.pageNumber ?: 1) >= selected.pageIndex + 1 }.takeIf { it >= 0 }
                        ?: allPassages.lastIndex.coerceAtLeast(0)
                ttsController.start(allPassages, idx, charOffset, selected.title)
            }
            return
        }
        val passages = mutableState.value.passages
        if (passages.isEmpty()) return
        activeTtsPassages = passages
        val idx =
            passageId
                ?.let { id -> passages.indexOfFirst { it.id == id }.takeIf { it >= 0 } }
                ?: selected?.let { doc ->
                    passages
                        .indexOfFirst {
                            if (doc.mediaType == "application/pdf") it.pageNumber == doc.pageIndex + 1 else it.ordinal == doc.pageIndex
                        }.takeIf { it >= 0 }
                }
                ?: 0
        ttsController.start(passages, idx, charOffset, selected?.title.orEmpty())
    }

    fun speakSelectedText(text: String) {
        val doc = mutableState.value.selectedDocument ?: return
        val trimmed = text.trim()
        if (trimmed.isEmpty()) return
        ttsController.speakSnippet(
            text = trimmed,
            passageId = "sel:${UUID.randomUUID()}",
            documentId = doc.id,
            documentTitle = doc.title,
        )
    }

    fun previewTtsVoice(sampleText: String? = null) {
        val chosen = sampleText?.trim()?.takeIf { it.length >= 12 }
        if (chosen != null) {
            ttsController.previewVoice(chosen)
        } else {
            ttsController.previewVoice()
        }
    }

    fun setTtsEnginePreference(preference: String) {
        updateReadingSettings(mutableState.value.readingSettings.copy(ttsEnginePreference = preference))
    }

    fun setTtsNarrationProfile(profile: NarrationProfile) {
        updateReadingSettings(mutableState.value.readingSettings.copy(ttsNarrationProfile = profile.id))
    }

    fun toggleTtsNarrationProfile() {
        val current = NarrationProfile.fromId(mutableState.value.readingSettings.ttsNarrationProfile)
        val next =
            if (current == NarrationProfile.NATURAL_READING) {
                NarrationProfile.AUDIOBOOK_READING
            } else {
                NarrationProfile.NATURAL_READING
            }
        setTtsNarrationProfile(next)
    }

    fun setTtsVoice(
        engineKind: SpeechEngineKind,
        voiceId: String,
    ) {
        val current = mutableState.value.readingSettings
        val modelState = mutableState.value.ttsModels
        val engineInstalled = modelState.installedForKind(engineKind, current.ttsAllowKokoroCpuAdvanced) != null
        val updated =
            when (engineKind) {
                SpeechEngineKind.PHONON_31M ->
                    current.copy(
                        ttsPhononVoiceId = voiceId,
                        ttsEnginePreference =
                            if (engineInstalled) {
                                SpeechEngineKind.PHONON_31M.id
                            } else {
                                current.ttsEnginePreference
                            },
                    )
                SpeechEngineKind.KOKORO_82M ->
                    current.copy(
                        ttsKokoroVoiceId = voiceId,
                        ttsEnginePreference =
                            if (engineInstalled) {
                                SpeechEngineKind.KOKORO_82M.id
                            } else {
                                current.ttsEnginePreference
                            },
                    )
                SpeechEngineKind.SYSTEM -> current
            }
        updateReadingSettings(updated)
    }

    fun setTtsSpeed(speed: Float) {
        updateReadingSettings(mutableState.value.readingSettings.copy(ttsSpeed = speed.coerceIn(ReadingSettings.TTS_SPEED_RANGE)))
    }

    fun setAllowKokoroCpuAdvanced(enabled: Boolean) {
        updateReadingSettings(mutableState.value.readingSettings.copy(ttsAllowKokoroCpuAdvanced = enabled))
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

    fun stopTts() = ttsController.stop()

    override fun onCleared() {
        flushReadingTime()
        readingHeartbeatJob?.cancel()
        super.onCleared()
        ttsController.shutdown()
        repository.protectReaderOriginals(emptySet())
        kotlinx.coroutines.CoroutineScope(Dispatchers.IO).launch { repository.closeReaderPdfSessions() }
    }

    suspend fun referenceReadingWindow(id: String): List<SourcePassage> = repository.readingWindow(id)

    fun backToReferences() {
        val panel = mutableState.value.referencePanel ?: return
        if (panel.reading == null && panel.selectedReferenceId == null) referenceJob?.cancel()
        val previous = panel.back()
        mutableState.update { state ->
            if (previous == null && panel.returnReader != null) {
                state.copy(referencePanel = null, bottomReader = state.bottomReader ?: panel.returnReader)
            } else {
                state.copy(referencePanel = previous)
            }
        }
    }

    fun dismissReferences() {
        referenceJob?.cancel()
        mutableState.update { it.copy(referencePanel = null) }
    }

    fun saveAnnotation(annotation: ReaderAnnotation) {
        viewModelScope.launch {
            handleErrors {
                repository.saveAnnotation(annotation)
                loadReaderData(annotation.documentId)
            }
        }
    }

    fun deleteAnnotation(id: String) {
        val document = mutableState.value.selectedDocument ?: return
        viewModelScope.launch {
            handleErrors {
                repository.deleteAnnotation(id)
                loadReaderData(document.id)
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
        mutableState.update { it.copy(terminologyNotice = "Importing terminology glossary…") }
        viewModelScope.launch {
            handleErrors {
                val imported = repository.importTerminologyUri(uri)
                val total = repository.terminologyEntryCount()
                mutableState.update {
                    it.copy(
                        terminologyEntryCount = total,
                        terminologyNotice = "Imported $imported terminology entries ($total total).",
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

    fun importSemanticModel(uri: Uri) = semanticAction { repository.importSemanticModel(uri) }

    fun removeSemanticModel() = semanticAction { repository.removeSemanticModel() }

    fun startSemanticIndex() = semanticAction { repository.startSemanticIndex() }

    fun pauseSemanticIndex() = semanticAction { repository.pauseSemanticIndex() }

    private fun semanticAction(action: suspend () -> Unit) {
        if (mutableState.value.semanticModelBusy) return
        mutableState.update { it.copy(semanticModelBusy = true, semanticActionError = null) }
        viewModelScope.launch {
            try {
                action()
                refreshSemanticProgress()
            } catch (error: CancellationException) {
                throw error
            } catch (error: Exception) {
                mutableState.update { it.copy(semanticActionError = error.message ?: "Could not update semantic indexing") }
            } finally {
                mutableState.update { it.copy(semanticModelBusy = false) }
            }
        }
    }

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
        if (question.isBlank() || mutableState.value.assistantLoading) return
        mutableState.update { it.copy(assistantLoading = true, assistantAnswer = null, error = null) }
        assistantJob =
            viewModelScope.launch {
                try {
                    handleErrors {
                        val answer = repository.answer(question, useModel, documentIds)
                        mutableState.update { it.copy(assistantAnswer = answer) }
                    }
                } finally {
                    mutableState.update { it.copy(assistantLoading = false) }
                }
            }
    }

    fun cancelAnswer() {
        val job = assistantJob ?: return
        if (!job.isActive) return
        viewModelScope.launch(Dispatchers.IO) { cancelLocalGeneration() }
        job.cancel()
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

    private fun neighborsFor(
        documentId: String,
        pageIndex: Int,
    ): Map<Int, Bitmap> =
        buildMap {
            for (adjacent in listOf(pageIndex - 1, pageIndex + 1)) {
                slidingPageCache[documentId to adjacent]?.bitmap?.let { put(adjacent, it) }
            }
        }

    private fun trimSlidingCache(
        documentId: String,
        centerPage: Int,
    ) {
        val keepRange = (centerPage - 2)..(centerPage + 4)
        slidingPageCache.keys.removeAll { (docId, page) -> docId != documentId || page !in keepRange }
    }

    fun retryOriginalPdf() {
        mutableState.value.selectedDocument?.let(::loadPreview)
    }

    private fun loadPreview(document: LibraryDocument) {
        previewJob?.cancel()
        windowPrefetchJob?.cancel()
        if (document.mediaType != "application/pdf" && document.mediaType !in setOf("text/plain", "text/markdown")) {
            mutableState.update { it.copy(preview = null, windowNeighbors = emptyMap(), previewLoading = false) }
            return
        }
        if (document.mediaType == "application/pdf") {
            val cached = slidingPageCache[document.id to document.pageIndex]
            if (cached?.bitmap != null) {
                trimSlidingCache(document.id, document.pageIndex)
                mutableState.update {
                    it.copy(
                        preview = cached,
                        windowNeighbors = neighborsFor(document.id, document.pageIndex),
                        previewLoading = false,
                        error = null,
                        pdfReaderError = null,
                    )
                }
                schedulePdfBoundsIfReady(document)
                startSlidingWindowPrefetch(document, cached.pageCount)
                return
            }
        }
        mutableState.update {
            it.copy(
                windowNeighbors = neighborsFor(document.id, document.pageIndex),
                previewLoading = true,
                pdfReaderError = null,
                pdfDownloadingOriginal = false,
                error = null,
            )
        }
        previewJob =
            viewModelScope.launch {
                val pageLoadStartMs = SystemClock.elapsedRealtime()
                val sourceType = sourceTypeForDocument(document)
                try {
                    val preview =
                        repository.loadCloudPreviewWithFallback(document, document.pageIndex, targetWidth = 1500) {
                            mutableState.update { state ->
                                if (state.selectedDocument?.let { it.id == document.id && it.pageIndex == document.pageIndex } == true) {
                                    state.copy(pdfDownloadingOriginal = true)
                                } else {
                                    state
                                }
                            }
                        }
                    val current = mutableState.value.selectedDocument
                    if (current?.id == document.id && current.pageIndex == document.pageIndex) {
                        val elapsedMs = (SystemClock.elapsedRealtime() - pageLoadStartMs).toDouble()
                        if (document.mediaType == "application/pdf" && preview.bitmap != null) {
                            slidingPageCache[document.id to document.pageIndex] = preview
                            trimSlidingCache(document.id, document.pageIndex)
                        }
                        EntangleTelemetry.clientOrNull()?.onReaderPageLoaded(
                            readerRole = "primary",
                            documentId = document.id,
                            sourceType = sourceType,
                            pageIndex = document.pageIndex,
                            durationMs = elapsedMs,
                            renderedPdf = preview.bitmap != null,
                        )
                        mutableState.update {
                            it.copy(
                                preview = preview,
                                windowNeighbors = neighborsFor(document.id, document.pageIndex),
                                localPdfCacheBytes = repository.localPdfCacheBytes(),
                            )
                        }
                        schedulePdfBoundsIfReady(current)
                        startSlidingWindowPrefetch(current, preview.pageCount)
                    }
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (error: Exception) {
                    val current = mutableState.value.selectedDocument
                    if (current?.id == document.id && current.pageIndex == document.pageIndex) {
                        val elapsedMs = (SystemClock.elapsedRealtime() - pageLoadStartMs).toDouble()
                        EntangleTelemetry.clientOrNull()?.onReaderPageFailed(
                            readerRole = "primary",
                            documentId = document.id,
                            sourceType = sourceType,
                            pageIndex = document.pageIndex,
                            failureCategory = classifyExceptionCategory(error),
                            durationMs = elapsedMs,
                            throwable = error,
                        )
                        val message = error.localizedMessage ?: "Could not open the original PDF."
                        mutableState.update {
                            if (document.mediaType == "application/pdf") {
                                it.copy(preview = null, pdfReaderError = message)
                            } else {
                                it.copy(preview = null, error = message)
                            }
                        }
                    }
                } finally {
                    val current = mutableState.value.selectedDocument
                    if (current?.id == document.id && current.pageIndex == document.pageIndex) {
                        mutableState.update { it.copy(previewLoading = false, pdfDownloadingOriginal = false) }
                    }
                }
            }
    }

    private fun startSlidingWindowPrefetch(
        document: LibraryDocument,
        pageCount: Int,
    ) {
        if (document.mediaType != "application/pdf" || pageCount <= 1) return
        val canReadRemote = document.isAvailableRemotely && mutableState.value.cloudSettings.remotePdfStreamingEnabled
        if (!document.cachedLocally && !canReadRemote) return
        val center = document.pageIndex
        val direction = primaryPageDirection
        val candidates =
            if (document.cachedLocally) {
                listOf(center + direction, center + 2 * direction, center - direction)
            } else {
                listOf(center + direction)
            }
        val targets =
            candidates
                .filter { it in 0 until pageCount }
                .filterNot { slidingPageCache[document.id to it]?.bitmap != null }
        if (targets.isEmpty()) return
        windowPrefetchJob?.cancel()
        windowPrefetchJob =
            viewModelScope.launch {
                delay(250)
                for (targetPage in targets) {
                    val active = mutableState.value.selectedDocument
                    if (active?.id != document.id || active.pageIndex != center) break
                    if (slidingPageCache[document.id to targetPage]?.bitmap != null) continue
                    val prefetched =
                        try {
                            repository.loadCloudPreviewWithFallback(
                                document = active.copy(pageIndex = targetPage),
                                pageIndex = targetPage,
                                targetWidth = 1500,
                                allowDownload = false,
                            )
                        } catch (cancelled: CancellationException) {
                            throw cancelled
                        } catch (_: Exception) {
                            break
                        }
                    val stillHere = mutableState.value.selectedDocument
                    if (stillHere?.id != document.id || stillHere.pageIndex != center) break
                    if (prefetched.bitmap != null) {
                        slidingPageCache[document.id to targetPage] = prefetched
                        trimSlidingCache(document.id, center)
                        mutableState.update {
                            it.copy(windowNeighbors = neighborsFor(document.id, center))
                        }
                    }
                }
            }
    }

    fun releasePreview() {
        previewJob?.cancel()
        windowPrefetchJob?.cancel()
        boundsJob?.cancel()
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

    fun checkForAppUpdates(manual: Boolean = true) {
        if (mutableState.value.appUpdate.checking || mutableState.value.appUpdate.downloading) return
        appUpdateCheckJob?.cancel()
        appUpdateCheckJob =
            viewModelScope.launch {
                mutableState.update {
                    it.copy(
                        appUpdate =
                            it.appUpdate.copy(
                                checking = true,
                                error = if (manual) null else it.appUpdate.error,
                                statusNotice = if (manual) "Checking for updates…" else it.appUpdate.statusNotice,
                            ),
                    )
                }
                try {
                    val includePre = appUpdateManager.includePreReleases()
                    val release =
                        appUpdateManager.checkForUpdates(
                            includePreReleases = includePre,
                            currentVersionName = BuildConfig.VERSION_NAME,
                            currentIsDebug = BuildConfig.DEBUG,
                        )
                    val readyExisting = release?.let { appUpdateManager.existingVerifiedApk(it) }
                    mutableState.update {
                        it.copy(
                            appUpdate =
                                it.appUpdate.copy(
                                    checking = false,
                                    includePreReleases = includePre,
                                    availableRelease = release,
                                    readyApkPath = readyExisting?.file?.absolutePath,
                                    readyApkVersion = if (readyExisting != null) release.versionName else null,
                                    verifiedSha256 = readyExisting?.sha256Hex,
                                    needsInstallPermission =
                                        readyExisting != null && !appUpdateManager.canInstallPackages(),
                                    lastCheckedAtMs = appUpdateManager.lastCheckedAtMs(),
                                    error = null,
                                    statusNotice =
                                        when {
                                            readyExisting != null ->
                                                "Update v${release?.versionName} is verified and ready to install."
                                            release != null ->
                                                "Update v${release.versionName} is available."
                                            manual ->
                                                "You are on the latest version (v${BuildConfig.VERSION_NAME})."
                                            else -> null
                                        },
                                ),
                        )
                    }
                } catch (
                    cancelled: CancellationException,
                ) {
                    throw cancelled
                } catch (
                    error: Exception,
                ) {
                    mutableState.update {
                        it.copy(
                            appUpdate =
                                it.appUpdate.copy(
                                    checking = false,
                                    statusNotice = if (manual) null else it.appUpdate.statusNotice,
                                    error =
                                        if (manual) {
                                            error.message ?: "Could not check for updates."
                                        } else {
                                            it.appUpdate.error
                                        },
                                ),
                        )
                    }
                }
            }
    }

    fun downloadAndPrepareUpdate() {
        val release = mutableState.value.appUpdate.availableRelease ?: return
        if (mutableState.value.appUpdate.downloading) return
        appUpdateDownloadJob?.cancel()
        appUpdateDownloadJob =
            viewModelScope.launch {
                mutableState.update {
                    it.copy(
                        appUpdate =
                            it.appUpdate.copy(
                                downloading = true,
                                downloadProgress = 0f,
                                downloadedBytes = 0L,
                                totalBytes = release.apkSizeBytes,
                                error = null,
                                statusNotice = "Downloading v${release.versionName}…",
                            ),
                    )
                }
                try {
                    val verified =
                        appUpdateManager.downloadAndVerify(release) { downloaded, total ->
                            val frac =
                                if (total > 0L) {
                                    (downloaded.toFloat() / total.toFloat()).coerceIn(0f, 1f)
                                } else {
                                    null
                                }
                            mutableState.update {
                                it.copy(
                                    appUpdate =
                                        it.appUpdate.copy(
                                            downloadProgress = frac,
                                            downloadedBytes = downloaded,
                                            totalBytes = total,
                                        ),
                                )
                            }
                        }
                    val permitted = appUpdateManager.canInstallPackages()
                    mutableState.update {
                        it.copy(
                            appUpdate =
                                it.appUpdate.copy(
                                    downloading = false,
                                    downloadProgress = 1f,
                                    readyApkPath = verified.file.absolutePath,
                                    readyApkVersion = release.versionName,
                                    verifiedSha256 = verified.sha256Hex,
                                    needsInstallPermission = !permitted,
                                    error = null,
                                    statusNotice =
                                        if (permitted) {
                                            "Verified update package. Opening installer…"
                                        } else {
                                            "Verified download. Allow app installs from Entangle to finish updating."
                                        },
                                ),
                        )
                    }
                    launchInstallIntentForVerified(verified.file)
                } catch (
                    cancelled: CancellationException,
                ) {
                    mutableState.update {
                        it.copy(
                            appUpdate =
                                it.appUpdate.copy(
                                    downloading = false,
                                    downloadProgress = null,
                                    statusNotice = "Update download canceled.",
                                ),
                        )
                    }
                    throw cancelled
                } catch (
                    error: Exception,
                ) {
                    mutableState.update {
                        it.copy(
                            appUpdate =
                                it.appUpdate.copy(
                                    downloading = false,
                                    downloadProgress = null,
                                    statusNotice = null,
                                    error = error.message ?: "Could not download update.",
                                ),
                        )
                    }
                }
            }
    }

    fun cancelAppUpdateDownload() {
        appUpdateDownloadJob?.cancel()
        appUpdateDownloadJob = null
        mutableState.update {
            it.copy(
                appUpdate =
                    it.appUpdate.copy(
                        downloading = false,
                        downloadProgress = null,
                        statusNotice = "Update download canceled.",
                    ),
            )
        }
    }

    fun requestInstallReadyUpdate() {
        val path = mutableState.value.appUpdate.readyApkPath ?: return
        val file = File(path)
        if (!file.isFile) {
            mutableState.update {
                it.copy(
                    appUpdate =
                        it.appUpdate.copy(
                            readyApkPath = null,
                            readyApkVersion = null,
                            verifiedSha256 = null,
                            needsInstallPermission = false,
                            error = "Cached update APK was removed. Please download again.",
                        ),
                )
            }
            return
        }
        launchInstallIntentForVerified(file)
    }

    private fun onAppUpdateResume() {
        val current = mutableState.value.appUpdate
        if (current.needsInstallPermission && current.readyApkPath != null && appUpdateManager.canInstallPackages()) {
            val file = File(current.readyApkPath)
            if (file.isFile) {
                mutableState.update {
                    it.copy(
                        appUpdate =
                            it.appUpdate.copy(
                                needsInstallPermission = false,
                                statusNotice = "Install permission granted. Opening installer…",
                            ),
                    )
                }
                launchInstallIntentForVerified(file)
                return
            }
        }
        if (!isRunningUnderInstrumentation() && appUpdateManager.shouldAutoCheck()) {
            checkForAppUpdates(manual = false)
        }
    }

    private fun launchInstallIntentForVerified(apkFile: File) {
        val context = getApplication<Application>()
        if (!appUpdateManager.canInstallPackages()) {
            mutableState.update {
                it.copy(
                    appUpdate =
                        it.appUpdate.copy(
                            needsInstallPermission = true,
                            statusNotice = "Enable 'Allow from this source' in Settings, then return to Entangle.",
                        ),
                )
            }
            runCatching { context.startActivity(appUpdateManager.buildUnknownSourcesSettingsIntent()) }
                .onFailure { err ->
                    mutableState.update {
                        it.copy(
                            appUpdate =
                                it.appUpdate.copy(
                                    error = err.message ?: "Open Android Settings to allow installs from Entangle.",
                                ),
                        )
                    }
                }
            return
        }
        mutableState.update {
            it.copy(appUpdate = it.appUpdate.copy(needsInstallPermission = false, error = null))
        }
        runCatching { context.startActivity(appUpdateManager.buildInstallIntent(apkFile)) }
            .onFailure { err ->
                mutableState.update {
                    it.copy(
                        appUpdate =
                            it.appUpdate.copy(
                                error = err.message ?: "Could not launch the Android package installer.",
                            ),
                    )
                }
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

    fun createCustomDomainProfile(
        name: String,
        description: String,
        categoriesCsv: String,
        vocabCsv: String,
    ) {
        val trimmedName = name.trim()
        if (trimmedName.isBlank()) return
        val id = "custom:${trimmedName.lowercase().replace(Regex("[^a-z0-9]+"), "-")}"
        val categories =
            categoriesCsv
                .split(',')
                .map { it.trim() }
                .filter { it.isNotBlank() }
                .map { cat ->
                    dev.entangle.app.domain.DomainCategoryTemplate(
                        name = cat,
                        keywords = cat.lowercase().split(Regex("\\s+")).filter { it.length >= 3 },
                    )
                }
        val vocab =
            vocabCsv
                .split(',')
                .map { it.trim().lowercase().replace(' ', '_') }
                .filter { it.isNotBlank() }
        viewModelScope.launch {
            handleErrors {
                repository.createDomainProfile(id, trimmedName, description.trim(), categories, vocab)
                repository.applyDomainProfile(id)
                val profiles = repository.domainProfiles()
                val cats = repository.categories()
                val scopes = repository.knowledgeScopes()
                val updated = mutableState.value.readingSettings.copy(activeDomainId = id)
                preferences.save(updated)
                mutableState.update {
                    it.copy(
                        readingSettings = updated,
                        domainProfiles = profiles,
                        categories = cats,
                        knowledgeScopes = scopes,
                    )
                }
            }
        }
    }

    fun setSearchLens(lens: dev.entangle.app.domain.SearchLens) {
        mutableState.update { it.copy(searchLens = lens) }
        val currentQuery = mutableState.value.multiLensResult?.query
        if (!currentQuery.isNullOrBlank()) {
            searchWithLens(currentQuery, lens)
        }
    }

    fun setActiveScope(scopeId: String?) {
        mutableState.update { it.copy(activeScopeId = scopeId) }
    }

    fun searchWithLens(
        query: String,
        lens: dev.entangle.app.domain.SearchLens = mutableState.value.searchLens,
    ) {
        val trimmed = query.trim()
        if (trimmed.isBlank()) {
            mutableState.update { it.copy(multiLensResult = null, multiLensLoading = false) }
            return
        }
        searchJob?.cancel()
        mutableState.update { it.copy(multiLensLoading = true, searchLens = lens) }
        searchJob =
            viewModelScope.launch {
                handleErrors {
                    val res = repository.searchWithLens(trimmed, lens, mutableState.value.activeScopeId)
                    mutableState.update { it.copy(multiLensResult = res) }
                }
                mutableState.update { it.copy(multiLensLoading = false) }
            }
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

    fun dismissCloudNotice() = mutableState.update { it.copy(cloudNotice = null) }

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
        mutableState.update { it.copy(cloudBusy = true, cloudNotice = "Contacting Google Drive…") }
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
                    failureCategory = classifyExceptionCategory(error),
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
                    failureCategory = classifyExceptionCategory(error),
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
                attributes = mapOf("failure_category" to classifyExceptionCategory(error)),
            )
            mutableState.update { it.copy(error = msg) }
        }
    }

    private fun classifyExceptionCategory(error: Throwable): String {
        val msg = error.message?.lowercase().orEmpty()
        return when {
            error is java.net.SocketTimeoutException || msg.contains("timeout") -> "timeout"
            error is java.io.IOException || msg.contains("network") || msg.contains("connect") -> "io_or_network"
            error is SecurityException || msg.contains("auth") || msg.contains("token") -> "auth_or_permission"
            msg.contains("sqlite") || msg.contains("database") -> "database"
            msg.contains("pdf") -> "pdf_render"
            else ->
                error.javaClass.simpleName
                    .lowercase()
                    .ifBlank { "unknown" }
        }
    }
}
