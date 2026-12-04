package dev.entangle.app.core

import android.app.Application
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.net.Uri
import android.os.Build
import androidx.compose.ui.geometry.Offset
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.viewModelScope
import androidx.work.WorkInfo
import androidx.work.WorkManager
import dev.entangle.app.data.CbzMangaArchive
import dev.entangle.app.data.DocumentPreview
import dev.entangle.app.data.EntangleTtsController
import dev.entangle.app.data.FolderScanner
import dev.entangle.app.data.IngestionWorker
import dev.entangle.app.data.LocalLibraryRepository
import dev.entangle.app.data.LocalModelInfo
import dev.entangle.app.data.OpenRouterConnector
import dev.entangle.app.data.OpenRouterPreferences
import dev.entangle.app.data.PdfPassageBounds
import dev.entangle.app.data.PdfRendererGate
import dev.entangle.app.data.ReadingPreferences
import dev.entangle.app.data.ReviewRequestException
import dev.entangle.app.data.SemanticIndexWorker
import dev.entangle.app.data.WordDictionary
import dev.entangle.app.data.loadPdfPassageBounds
import dev.entangle.app.data.loadPdfWord
import dev.entangle.app.data.lookupWordPattern
import dev.entangle.app.diagnostics.AppDiagnostics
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
import dev.entangle.app.domain.ReferencePanelState
import dev.entangle.app.domain.RemoteCatalogEntry
import dev.entangle.app.domain.ResearchTrail
import dev.entangle.app.domain.ResearchTrailStep
import dev.entangle.app.domain.RetrievalWeights
import dev.entangle.app.domain.SourcePassage
import dev.entangle.app.domain.TtsState
import dev.entangle.app.domain.WordLookupState
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.yield
import uniffi.entangle_android.SemanticProgressRecord
import uniffi.entangle_android.cancelLocalGeneration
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
    val cloudSettings: CloudSettingsSummary = CloudSettingsSummary(),
    val cloudBusy: Boolean = false,
    val cloudNotice: String? = null,
    val remoteCatalog: List<RemoteCatalogEntry> = emptyList(),
    val bottomReader: BottomReaderState? = null,
    val tts: TtsState = TtsState(),
)

class EntangleViewModel(
    application: Application,
    private val savedState: SavedStateHandle,
) : AndroidViewModel(application) {
    private val repository = LocalLibraryRepository(application)
    private val passageConnections: PassageConnectionRepository = repository
    private val preferences = ReadingPreferences(application)
    private val ttsController = EntangleTtsController(application)
    private val dictionary = WordDictionary(application.assets)
    private val openRouterPreferences = OpenRouterPreferences(application)
    private val openRouterConnector = OpenRouterConnector(application, openRouterPreferences)
    private val mutableState =
        MutableStateFlow(
            AppState(
                readingSettings = preferences.read(),
                openRouter = openRouterPreferences.settings(),
                openRouterModels = openRouterPreferences.models(),
                bookFolders = preferences.readFolders(),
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
    private var assistantJob: Job? = null
    private var linksJob: Job? = null
    private var cachedBoundsKey: Pair<String, Int>? = null
    private val slidingPageCache = linkedMapOf<Pair<String, Int>, DocumentPreview>()
    private var openRouterJob: Job? = null
    private var bottomReaderJob: Job? = null
    private val positionMutex = Mutex()
    private val connectionMutex = Mutex()
    private val feedbackWrites = mutableSetOf<Set<String>>()
    private var activeInteractionId: String? = null
    private var bottomReaderOpenedAtMs: Long = 0L

    private var semanticWorkInfos = emptyList<WorkInfo>()

    init {
        AppDiagnostics.init(application)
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
                        cloudSettings = cloudSummary,
                        bookFolders = preferences.readFolders(),
                        model = model,
                        loading = false,
                        engineSummary =
                            "Rust ${status.engineVersion} · SQLite schema ${status.schemaVersion} · " +
                                "FTS5 ${if (status.fts5Enabled) "ready" else "unavailable"}",
                    )
                }
                documents.filter { it.ingestionState in setOf("pending", "extracting", "indexing") }.forEach {
                    IngestionWorker.enqueue(application, it.id)
                }
                repository.scheduleSemanticIndexIfNeeded(followUp = false)
                documents.find { it.id == savedState.get<String>("documentId") }?.let { openDocumentInternal(it, false) }
            }
            mutableState.update { it.copy(loading = false) }
        }
        viewModelScope.launch {
            ttsController.state.collect { ttsState ->
                mutableState.update { it.copy(tts = ttsState) }
                val selected = mutableState.value.selectedDocument
                if (ttsState.playing && selected != null && selected.id == ttsState.documentId) {
                    val targetPage =
                        if (selected.mediaType == "application/pdf") {
                            (
                                mutableState.value.passages
                                    .find { it.id == ttsState.passageId }
                                    ?.pageNumber ?: (selected.pageIndex + 1)
                            ) - 1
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
            WorkManager.getInstance(application).getWorkInfosByTagFlow(IngestionWorker.TAG).collect {
                handleErrors { refreshLibrary() }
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
                updated.title != current.title ||
                updated.error != current.error
        mutableState.update { state ->
            state.copy(
                documents = documents,
                categories = categories,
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
                                added += 1
                                mutableState.update { it.copy(importStatus = "Imported $added books from folders…") }
                            }
                        }
                    }
                    if (added > 0) refreshLibrary()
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
        preferences.save(settings)
        mutableState.update { it.copy(readingSettings = settings) }
    }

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
                            !document.cachedLocally &&
                            mutableState.value.pdfFallbackDocumentId != document.id
                        ) {
                            val sectionMax = mutableState.value.sections.maxOfOrNull { it.pageNumber ?: 0 } ?: 0
                            val passageMax = repository.passages(document.id).maxOfOrNull { it.pageNumber ?: 0 } ?: 0
                            maxOf(sectionMax, passageMax, document.pageIndex + 1).coerceAtLeast(1)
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
        val interactionId = AppDiagnostics.recordPassageDoubleTapped(passage, domainName, otherBooksOnly)
        activeInteractionId = interactionId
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
                    ),
            )
        }
        referenceJob =
            viewModelScope.launch {
                try {
                    val started = android.os.SystemClock.elapsedRealtime()
                    val reviewCandidates =
                        connectionMutex.withLock {
                            val grouped = passageConnections.groupedPassageRelations(passage.id, otherBooksOnly, 8)
                            val fallbackReferences =
                                if (grouped == null) {
                                    passageConnections.passageRelations(passage.id, otherBooksOnly)
                                } else {
                                    grouped.itemsForGroup(ConnectionGroup.ALL).ifEmpty {
                                        passageConnections.passageRelations(passage.id, otherBooksOnly)
                                    }
                                }
                            val sourceConcepts =
                                grouped?.sourceConcepts?.ifEmpty {
                                    if (previous != null) repository.conceptsForPassage(passage.id) else emptyList()
                                } ?: if (previous != null) repository.conceptsForPassage(passage.id) else emptyList()
                            val elapsed = android.os.SystemClock.elapsedRealtime() - started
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
                } catch (_: Exception) {
                    updateReferencePanel { it.copy(isLoading = false, error = "Could not retrieve passage connections.") }
                }
            }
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
        val interactionIdSnapshot = activeInteractionId
        val pair = setOf(source, target)
        if (!feedbackWrites.add(pair)) return
        mutableState.update {
            it.copy(referencePanel = panel.copy(feedbackSaving = panel.feedbackSaving + target, feedbackNotice = null))
        }
        viewModelScope.launch {
            try {
                connectionMutex.withLock {
                    passageConnections.setConnectionFeedback(source, target, feedback)
                    AppDiagnostics.recordConnectionFeedback(
                        interactionIdSnapshot,
                        sourcePassageObj,
                        targetRef,
                        feedback,
                    )
                    updateFeedbackPanel(pair) { current, related ->
                        current.withUpdatedReference(related) { it.copy(feedback = feedback) }
                    }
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
        startWordLookup(null, document) {
            if (Build.VERSION.SDK_INT < 35) {
                WordLookupState(loading = false, notice = "Open Text view to look up words on this Android version.")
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
                    WordLookupState(loading = false, notice = "Hold directly on a printed word. Scanned pages need selectable text.")
                } else {
                    defineWord(term, document)
                }
            }
        }
    }

    fun lookupTextWord(term: String) {
        val document = mutableState.value.selectedDocument ?: return
        startWordLookup(term, document) { defineWord(term, document) }
    }

    private fun startWordLookup(
        term: String?,
        document: LibraryDocument,
        load: suspend () -> WordLookupState,
    ) {
        dismissReferences()
        wordJob?.cancel()
        mutableState.update { it.copy(wordLookup = WordLookupState(term.orEmpty())) }
        wordJob =
            viewModelScope.launch {
                val result =
                    try {
                        load()
                    } catch (cancelled: CancellationException) {
                        throw cancelled
                    } catch (_: Exception) {
                        WordLookupState(term.orEmpty(), loading = false, notice = "Could not look up this word.")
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
    ): WordLookupState {
        val (headword, entries) = dictionary.lookup(term)
        val spellings = setOf(term.lowercase(), headword.lowercase())
        val citations =
            repository
                .search(headword)
                .filter { passage -> lookupWordPattern.findAll(passage.text).any { it.value.lowercase() in spellings } }
                .sortedBy { it.documentId == document.id }
                .distinctBy { it.documentId }
                .take(4)
        AppDiagnostics.recordWordLookup(document, term, citations.size)
        return WordLookupState(term, headword, entries, citations, loading = false)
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
        referenceJob?.cancel()
        dismissWordLookup()
        searchJob?.cancel()
        conceptJob?.cancel()
        linksJob?.cancel()
        boundsJob?.cancel()
        windowPrefetchJob?.cancel()
        cachedBoundsKey = null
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
        if (recordRead) AppDiagnostics.recordDocumentOpened(document)
        viewModelScope.launch {
            handleErrors {
                if (recordRead) repository.markOpened(document.id)
                loadReaderData(document.id, reloadLinks = document.mediaType != "application/pdf")
                refreshLibrary()
            }
        }
        loadPassageLinks()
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

    fun jumpToPassage(passage: SourcePassage): Boolean {
        val document = mutableState.value.documents.find { it.id == passage.documentId }
        if (document == null) {
            mutableState.update { it.copy(error = "This book is no longer in the library.") }
            return false
        }
        if (mutableState.value.selectedDocument?.id != document.id) openDocument(document)
        val page = if (document.mediaType == "application/pdf") (passage.pageNumber ?: 1) - 1 else passage.ordinal
        savePosition(page, 0)
        loadPassageLinks()
        selectPassage(passage)
        if (document.mediaType == "application/pdf") loadPreview(document.copy(pageIndex = page, scrollOffset = 0))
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
                documents = it.documents.map { item -> if (item.id == updated.id) updated else item },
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
        bottomReaderJob?.cancel()
        referenceJob?.cancel()
        wordJob?.cancel()
        bottomReaderOpenedAtMs = android.os.SystemClock.elapsedRealtime()
        val matchedRef = returnPanel?.references?.find { it.id == passage.id }
        AppDiagnostics.recordConnectedPassageOpened(
            activeInteractionId,
            returnPanel?.sourcePassage,
            matchedRef,
            passage,
            "bottom_reader",
        )
        val doc = mutableState.value.documents.find { it.id == passage.documentId }
        mutableState.update {
            it.copy(
                referencePanel = null,
                wordLookup = null,
                bottomReader =
                    BottomReaderState(
                        document = doc,
                        passages = listOf(passage),
                        currentIndex = 0,
                        detent = BottomReaderDetent.HALF,
                        loading = true,
                        returnPanel = returnPanel,
                    ),
            )
        }
        bottomReaderJob =
            viewModelScope.launch {
                try {
                    val allPassages = repository.passages(passage.documentId)
                    val ordered = allPassages.ifEmpty { listOf(passage) }
                    val index = ordered.indexOfFirst { it.id == passage.id }.coerceAtLeast(0)
                    mutableState.update { state ->
                        val current = state.bottomReader ?: return@update state
                        state.copy(
                            bottomReader =
                                current.copy(
                                    passages = ordered,
                                    currentIndex = index,
                                    loading = false,
                                ),
                        )
                    }
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (_: Exception) {
                    mutableState.update { state ->
                        state.copy(
                            bottomReader =
                                state.bottomReader?.copy(
                                    loading = false,
                                    error = "Could not load full book passages.",
                                ),
                        )
                    }
                }
            }
    }

    fun setBottomReaderDetent(detent: BottomReaderDetent) =
        mutableState.update { it.copy(bottomReader = it.bottomReader?.copy(detent = detent)) }

    fun setBottomReaderCurrentIndex(index: Int) =
        mutableState.update { state ->
            val current = state.bottomReader ?: return@update state
            if (current.passages.isEmpty()) return@update state
            state.copy(bottomReader = current.copy(currentIndex = index.coerceIn(0, current.passages.lastIndex)))
        }

    fun restorePanelFromBottomReader() {
        val current = mutableState.value.bottomReader ?: return
        val previous = current.returnPanel
        if (previous != null) {
            bottomReaderJob?.cancel()
            mutableState.update { it.copy(bottomReader = null, referencePanel = previous) }
        } else {
            setBottomReaderDetent(BottomReaderDetent.PEEK)
        }
    }

    fun jumpBottomReaderToFullscreen() {
        val target = mutableState.value.bottomReader?.currentPassage ?: return
        if (bottomReaderOpenedAtMs > 0L) {
            AppDiagnostics.recordBottomReaderClosed(
                target,
                (android.os.SystemClock.elapsedRealtime() - bottomReaderOpenedAtMs).coerceAtLeast(0L),
            )
            bottomReaderOpenedAtMs = 0L
        }
        AppDiagnostics.recordConnectedPassageOpened(
            activeInteractionId,
            mutableState.value.bottomReader
                ?.returnPanel
                ?.sourcePassage,
            null,
            target,
            "full_reader",
        )
        bottomReaderJob?.cancel()
        mutableState.update { it.copy(bottomReader = null) }
        jumpToPassage(target)
    }

    fun closeBottomReader() {
        if (bottomReaderOpenedAtMs > 0L) {
            AppDiagnostics.recordBottomReaderClosed(
                mutableState.value.bottomReader?.currentPassage,
                (android.os.SystemClock.elapsedRealtime() - bottomReaderOpenedAtMs).coerceAtLeast(0L),
            )
            bottomReaderOpenedAtMs = 0L
        }
        bottomReaderJob?.cancel()
        mutableState.update { it.copy(bottomReader = null) }
    }

    fun startTtsFromPassage(passageId: String? = null) {
        val passages = mutableState.value.passages
        if (passages.isEmpty()) return
        val idx =
            passageId
                ?.let { id -> passages.indexOfFirst { it.id == id }.takeIf { it >= 0 } }
                ?: mutableState.value.selectedDocument?.let { doc ->
                    passages
                        .indexOfFirst {
                            if (doc.mediaType == "application/pdf") it.pageNumber == doc.pageIndex + 1 else it.ordinal == doc.pageIndex
                        }.takeIf { it >= 0 }
                }
                ?: 0
        ttsController.start(passages, idx)
    }

    fun toggleTtsPlayPause() = ttsController.togglePlayPause()

    fun nextTtsPassage() = ttsController.nextPassage()

    fun previousTtsPassage() = ttsController.previousPassage()

    fun cycleTtsSpeed() = ttsController.cycleSpeed()

    fun stopTts() = ttsController.stop()

    override fun onCleared() {
        super.onCleared()
        ttsController.shutdown()
    }

    suspend fun referenceReadingWindow(id: String): List<SourcePassage> = repository.readingWindow(id)

    fun backToReferences() {
        val panel = mutableState.value.referencePanel ?: return
        if (panel.reading == null && panel.selectedReferenceId == null) referenceJob?.cancel()
        val previous = panel.back()
        mutableState.update { state ->
            if (previous == null && panel.returnReader != null) {
                state.copy(referencePanel = null, bottomReader = panel.returnReader)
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
                    )
                }
                schedulePdfBoundsIfReady(document)
                startSlidingWindowPrefetch(document, cached.pageCount)
                return
            }
        }
        mutableState.update {
            it.copy(
                preview = if (document.cachedLocally) it.preview else null,
                windowNeighbors = neighborsFor(document.id, document.pageIndex),
                previewLoading = true,
                error = null,
            )
        }
        previewJob =
            viewModelScope.launch {
                try {
                    val preview = repository.loadCloudPreviewWithFallback(document, document.pageIndex, targetWidth = 1500)
                    val current = mutableState.value.selectedDocument
                    if (current?.id == document.id && current.pageIndex == document.pageIndex) {
                        if (document.mediaType == "application/pdf" && preview.bitmap != null) {
                            slidingPageCache[document.id to document.pageIndex] = preview
                            trimSlidingCache(document.id, document.pageIndex)
                        }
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
                        val hasOfflinePassages = mutableState.value.passages.isNotEmpty() || document.indexedPassages > 0
                        if (!document.cachedLocally && document.isAvailableRemotely && hasOfflinePassages) {
                            mutableState.update { it.copy(preview = null) }
                        } else {
                            mutableState.update { it.copy(preview = null, error = error.localizedMessage ?: "Could not render document.") }
                        }
                    }
                } finally {
                    val current = mutableState.value.selectedDocument
                    if (current?.id == document.id && current.pageIndex == document.pageIndex) {
                        mutableState.update { it.copy(previewLoading = false) }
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
        val targets =
            listOf(center + 1, center + 2, center - 1, center + 3)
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

    fun handleMemoryPressure() {
        cancelAnswer()
        releasePreview()
    }

    fun resumePreview() {
        mutableState.value.selectedDocument?.let { if (mutableState.value.preview == null) loadPreview(it) }
    }

    fun dismissError() = mutableState.update { it.copy(error = null) }

    fun completeOnboarding(
        domainId: String,
        aiOptIn: Boolean,
    ) {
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
    ): DocumentPreview = repository.loadCloudPreviewWithFallback(document, pageIndex, targetWidth)

    suspend fun loadBookCoverBitmap(document: LibraryDocument): Bitmap? = repository.loadCoverThumbnail(document)

    fun dismissCloudNotice() = mutableState.update { it.copy(cloudNotice = null) }

    fun updateCloudLifecycleOptions(
        cacheBudget: CacheBudgetOption,
        autoUpload: Boolean,
        autoEvict: Boolean,
        remoteStreaming: Boolean,
        preferredSource: String,
    ) {
        viewModelScope.launch {
            handleErrors {
                val summary =
                    repository.updateCloudLifecycleOptions(
                        cacheBudget,
                        autoUpload,
                        autoEvict,
                        remoteStreaming,
                        preferredSource,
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

    fun uploadDocumentToCloud(
        document: LibraryDocument,
        providerId: String? = null,
        evictAfterUpload: Boolean? = null,
    ) {
        val summary = mutableState.value.cloudSettings
        val resolvedProvider =
            providerId ?: when {
                summary.preferredSourceProvider == "google_drive" && summary.googleDriveConnected -> "google_drive"
                summary.preferredSourceProvider == "s3" && summary.s3Enabled -> "s3"
                summary.preferredSourceProvider == "webdav" && summary.webDavEnabled -> "webdav"
                summary.googleDriveConnected -> "google_drive"
                summary.s3Enabled -> "s3"
                summary.webDavEnabled -> "webdav"
                else -> summary.preferredSourceProvider
            }
        val shouldEvict = evictAfterUpload ?: (summary.autoEvictAfterUpload && document.isIndexed)
        runCloudAction("Uploading ${document.title}…") {
            val updated = repository.uploadDocumentToCloud(document, resolvedProvider, shouldEvict)
            refreshLibrary()
            if (updated.cachedLocally) {
                "Uploaded ${updated.title} to ${providerLabel(resolvedProvider)}."
            } else {
                "Uploaded ${updated.title} to ${providerLabel(resolvedProvider)} and offloaded local copy."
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

    fun hydrateRemoteDocument(document: LibraryDocument) {
        runCloudAction("Downloading ${document.title}…") {
            val updated = repository.hydrateRemoteDocument(document)
            refreshLibrary()
            if (mutableState.value.selectedDocument?.id == updated.id) {
                loadPreview(updated)
            }
            "Downloaded ${updated.title} to local cache."
        }
    }

    fun saveGoogleClientId(
        clientId: String,
        clientSecret: String = "",
    ) {
        val summary = repository.saveGoogleClientId(clientId, clientSecret)
        mutableState.update { it.copy(cloudSettings = summary, cloudNotice = "Saved Google OAuth credentials.") }
    }

    fun signInGoogleDrive(
        activityContext: Context,
        clientId: String = "",
        clientSecret: String = "",
    ) {
        runCloudAction("Waiting for Google sign-in…") {
            val email = repository.signInGoogleDrive(activityContext, clientId, clientSecret)
            mutableState.update { it.copy(cloudSettings = repository.cloudSettingsSummary()) }
            "Connected Google Drive ($email)."
        }
    }

    fun disconnectGoogleDrive() {
        val summary = repository.disconnectGoogleDrive()
        mutableState.update {
            it.copy(
                cloudSettings = summary,
                remoteCatalog = emptyList(),
                cloudNotice = "Disconnected Google Drive.",
            )
        }
    }

    fun saveS3Config(
        enabled: Boolean,
        endpointUrl: String,
        region: String,
        bucket: String,
        prefix: String,
        accessKeyId: String,
        secretAccessKey: String,
        pathStyle: Boolean,
    ) {
        val summary =
            repository.saveS3Config(
                enabled,
                endpointUrl,
                region,
                bucket,
                prefix,
                accessKeyId,
                secretAccessKey,
                pathStyle,
            )
        mutableState.update { it.copy(cloudSettings = summary, cloudNotice = "Saved S3-compatible settings.") }
    }

    fun saveWebDavConfig(
        enabled: Boolean,
        baseUrl: String,
        username: String,
        password: String,
        remoteFolder: String,
    ) {
        val summary = repository.saveWebDavConfig(enabled, baseUrl, username, password, remoteFolder)
        mutableState.update { it.copy(cloudSettings = summary, cloudNotice = "Saved WebDAV settings.") }
    }

    fun loadRemoteCatalog(providerId: String) {
        runCloudAction("Listing remote books…") {
            val items = repository.listCloudBooks(providerId)
            mutableState.update { it.copy(remoteCatalog = items) }
            if (items.isEmpty()) {
                "No supported books found in ${providerLabel(
                    providerId,
                )}."
            } else {
                "Found ${items.size} books in ${providerLabel(providerId)}."
            }
        }
    }

    fun importRemoteCatalogBook(entry: RemoteCatalogEntry) {
        runCloudAction("Downloading ${entry.name}…") {
            val doc = repository.importRemoteBook(entry)
            if (doc.ingestionState != "ready") {
                IngestionWorker.enqueue(getApplication(), doc.id)
            }
            refreshLibrary()
            "Imported ${doc.title} from ${providerLabel(entry.provider)}."
        }
    }

    fun backupVaultToCloud(
        targetProvider: String,
        passphrase: String,
        includeArtifacts: Boolean = true,
    ) {
        runCloudAction("Encrypting & uploading Knowledge Vault…") {
            val msg = repository.backupVaultToCloud(targetProvider, passphrase, includeArtifacts)
            mutableState.update { it.copy(cloudSettings = repository.cloudSettingsSummary()) }
            msg
        }
    }

    fun restoreVaultFromCloud(
        targetProvider: String,
        passphrase: String,
    ) {
        runCloudAction("Decrypting & restoring Knowledge Vault…") {
            val report = repository.restoreVaultFromCloud(targetProvider, passphrase)
            refreshLibrary()
            mutableState.value.documents
                .filter { it.ingestionState in setOf("pending", "extracting", "indexing") }
                .forEach { IngestionWorker.enqueue(getApplication(), it.id) }
            "Restored ${report.documentsRestored} books, ${report.annotationsRestored} notes/highlights, ${report.feedbackRestored} ratings."
        }
    }

    fun exportLocalEncryptedVault(
        uri: Uri,
        passphrase: String,
    ) {
        runCloudAction("Exporting encrypted Vault…") {
            repository.exportEncryptedVaultToUri(uri, passphrase)
            "Exported encrypted Knowledge Vault."
        }
    }

    fun importLocalEncryptedVault(
        uri: Uri,
        passphrase: String,
    ) {
        runCloudAction("Importing encrypted Vault…") {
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
                        )
                    }
                }
                if (!succeeded) {
                    mutableState.update { it.copy(cloudNotice = null) }
                }
            } finally {
                mutableState.update { it.copy(cloudBusy = false) }
            }
        }
    }

    private fun providerLabel(providerId: String): String =
        when (providerId) {
            "google_drive" -> "Google Drive"
            "s3" -> "S3 Storage"
            "webdav" -> "WebDAV"
            else -> "Cloud"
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
            mutableState.update { it.copy(error = msg) }
        }
    }
}
