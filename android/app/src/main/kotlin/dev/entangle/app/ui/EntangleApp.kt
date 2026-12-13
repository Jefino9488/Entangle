package dev.entangle.app.ui

import android.net.Uri
import androidx.activity.compose.LocalActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.IntentSenderRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Home
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.NavigationRail
import androidx.compose.material3.NavigationRailItem
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Snackbar
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.material3.windowsizeclass.WindowWidthSizeClass
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.vectorResource
import androidx.core.view.WindowCompat
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.navigation.NavGraph.Companion.findStartDestination
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.currentBackStackEntryAsState
import androidx.navigation.compose.rememberNavController
import dev.entangle.app.R
import dev.entangle.app.core.EntangleViewModel
import dev.entangle.app.data.LocalLibraryRepository
import dev.entangle.app.domain.KnowledgeConcept
import dev.entangle.app.domain.LibraryDocument
import dev.entangle.app.domain.SourcePassage
import dev.entangle.app.features.discover.DiscoverScreen
import dev.entangle.app.features.discover.DiscoverViewModel
import dev.entangle.app.features.knowledge.AssistantScreen
import dev.entangle.app.features.knowledge.KnowledgeScreen
import dev.entangle.app.features.onboarding.OnboardingScreen
import dev.entangle.app.features.reader.ReaderWorkspace
import androidx.lifecycle.viewmodel.compose.viewModel as composeViewModel

private const val KNOWLEDGE = "Knowledge"
private const val ASSISTANT = "Assistant"
private const val READER = "Reader"
private const val RESEARCH_READER = "ResearchReader"

private enum class Destination(
    val label: String,
    val icon: @Composable () -> ImageVector,
) {
    Library("Home", { Icons.Default.Home }),
    Discover("Discover", { Icons.Default.Search }),
    History("History", { ImageVector.vectorResource(R.drawable.ic_history) }),
    Settings("Settings", { Icons.Default.Settings }),
}

@Composable
fun EntangleApp(
    viewModel: EntangleViewModel,
    widthClass: WindowWidthSizeClass,
) {
    val state by viewModel.state.collectAsStateWithLifecycle()
    var showRecovery by rememberSaveable { mutableStateOf(false) }
    val nav = rememberNavController()
    val entry by nav.currentBackStackEntryAsState()
    val route = entry?.destination?.route ?: Destination.Library.name
    val driveLauncher =
        rememberLauncherForActivityResult(ActivityResultContracts.StartIntentSenderForResult()) { result ->
            viewModel.onDriveAuthorizationResult(result.resultCode, result.data)
        }
    val connectDrive: (Boolean) -> Unit = { switch ->
        viewModel.startDriveAuthorization(switchAccount = switch) { pending ->
            driveLauncher.launch(IntentSenderRequest.Builder(pending.intentSender).build())
        }
    }
    val pickDrive: () -> Unit = {
        viewModel.startDriveAuthorization(pickBooks = true) { pending ->
            driveLauncher.launch(IntentSenderRequest.Builder(pending.intentSender).build())
        }
    }
    val importLauncher =
        rememberLauncherForActivityResult(ActivityResultContracts.OpenMultipleDocuments()) { uris ->
            if (uris.isNotEmpty()) viewModel.importDocuments(uris)
        }
    val folderLauncher =
        rememberLauncherForActivityResult(ActivityResultContracts.OpenDocumentTree()) { uri ->
            uri?.let { viewModel.addBookFolder(it) }
        }
    val navigate: (Destination) -> Unit = { destination ->
        nav.navigate(destination.name) {
            popUpTo(nav.graph.findStartDestination().id) { saveState = true }
            launchSingleTop = true
            restoreState = true
        }
    }
    val reading = route == RESEARCH_READER || route == READER
    val research = route == KNOWLEDGE || route == ASSISTANT
    DisposableEffect(reading) {
        viewModel.setReaderSessionActive(reading)
        onDispose { viewModel.setReaderSessionActive(false) }
    }
    val openKnowledge: (KnowledgeConcept?) -> Unit = { concept ->
        viewModel.selectGraphConcept(concept)
        nav.navigate(KNOWLEDGE) { launchSingleTop = true }
    }
    val readSource: (SourcePassage) -> Unit = { passage ->
        if (viewModel.jumpToPassage(passage)) nav.navigate(RESEARCH_READER)
    }
    val openReader: (LibraryDocument) -> Unit = { document ->
        viewModel.openDocument(document)
        nav.navigate(READER) { launchSingleTop = true }
    }
    val rail = widthClass != WindowWidthSizeClass.Compact
    val dark = state.readingSettings.theme == "night" || (state.readingSettings.theme == "system" && isSystemInDarkTheme())
    val activity = LocalActivity.current
    DisposableEffect(activity, dark) {
        activity?.window?.let { window ->
            WindowCompat.getInsetsController(window, window.decorView).apply {
                isAppearanceLightStatusBars = !dark
                isAppearanceLightNavigationBars = !dark
            }
        }
        onDispose { }
    }
    val colorScheme =
        if (dark) {
            darkColorScheme(primary = Color(0xFFBFCBA8), background = Color(0xFF191C19), surface = Color(0xFF191C19))
        } else {
            val paper = if (state.readingSettings.theme == "white") Color(0xFFFAFAF8) else Color(0xFFF8F4E9)
            lightColorScheme(
                primary = Color(0xFF455A43),
                onPrimary = Color.White,
                primaryContainer = Color(0xFFE2E9D9),
                onPrimaryContainer = Color(0xFF283626),
                secondary = Color(0xFF596651),
                secondaryContainer = Color(0xFFE2E9D9),
                onSecondaryContainer = Color(0xFF283626),
                outline = Color(0xFFA5AB9C),
                background = paper,
                surface = paper,
                surfaceContainerLow = Color(0xFFF0ECDF),
                surfaceContainer = Color(0xFFEEEBDD),
                surfaceContainerHighest = Color(0xFFE5E4D9),
                onSurface = Color(0xFF292B25),
                onSurfaceVariant = Color(0xFF62655B),
            )
        }
    MaterialTheme(colorScheme = colorScheme) {
        if (!state.loading && !state.readingSettings.onboardingCompleted && state.onboardingInProgress) {
            LaunchedEffect(Unit) { viewModel.startOnboarding() }
            OnboardingScreen(
                state = state,
                onConnectDrive = { connectDrive(false) },
                onSelectDriveBooks = pickDrive,
                onImportBooks = { importLauncher.launch(LocalLibraryRepository.supportedTypes.toTypedArray()) },
                onFinish = viewModel::completeOnboarding,
                onImportRecoveryFile = { showRecovery = true },
                onSaveProfile = viewModel::saveUserProfile,
            )
            if (showRecovery) {
                RecoveryFileSheet(state, viewModel, onDismiss = { showRecovery = false }, importOnly = true)
            }
            return@MaterialTheme
        }
        Scaffold(
            bottomBar = {
                if (!rail && !reading && !research) {
                    NavigationBar {
                        Destination.entries.forEach { item ->
                            NavigationBarItem(
                                selected = route == item.name,
                                onClick = { navigate(item) },
                                icon = { Icon(item.icon(), null) },
                                label = { Text(item.label) },
                                modifier = Modifier.testTag("nav-${item.name}"),
                            )
                        }
                    }
                }
            },
            snackbarHost = {
                state.error?.let { error ->
                    Snackbar(action = { TextButton(onClick = viewModel::dismissError) { Text("Dismiss") } }) { Text(error) }
                }
            },
        ) { padding ->
            Row(Modifier.fillMaxSize().padding(padding)) {
                if (rail && !reading && !research) {
                    NavigationRail {
                        Destination.entries.forEach { item ->
                            NavigationRailItem(
                                selected = route == item.name,
                                onClick = { navigate(item) },
                                icon = { Icon(item.icon(), null) },
                                label = { Text(item.label) },
                                modifier = Modifier.testTag("nav-${item.name}"),
                            )
                        }
                    }
                }
                NavHost(nav, Destination.Library.name, Modifier.weight(1f)) {
                    composable(Destination.Library.name) {
                        HomeScreen(
                            state,
                            viewModel,
                            onImport = { importLauncher.launch(LocalLibraryRepository.supportedTypes.toTypedArray()) },
                            onAddFolder = { folderLauncher.launch(null) },
                            onConnectDrive = connectDrive,
                            onPickDrive = pickDrive,
                            onOpen = openReader,
                        )
                    }
                    composable(Destination.History.name) {
                        HistoryScreen(state.documents, onOpen = openReader, onLibrary = { navigate(Destination.Library) })
                    }
                    listOf(READER, RESEARCH_READER).forEach { readerRoute ->
                        composable(readerRoute) {
                            val displayedDocumentId = state.selectedDocument?.id
                            ReaderWorkspace(
                                state = state,
                                widthClass = widthClass,
                                onPageChange = viewModel::changePage,
                                onPositionChange = { page, scroll ->
                                    viewModel.saveReaderScroll(displayedDocumentId, page, scroll)
                                },
                                onSelectPassage = viewModel::selectPassage,
                                onJumpToPassage = { viewModel.jumpToPassage(it) },
                                onFindReferences = viewModel::findReferences,
                                onSearch = viewModel::searchDocument,
                                onSaveAnnotation = viewModel::saveAnnotation,
                                onDeleteAnnotation = viewModel::deleteAnnotation,
                                onReferenceSelect = viewModel::selectReference,
                                onReadReference = viewModel::readInReferenceSheet,
                                loadReferenceWindow = viewModel::referenceReadingWindow,
                                onBottomReaderDetent = viewModel::setBottomReaderDetent,
                                onBottomReaderIndex = viewModel::setBottomReaderCurrentIndex,
                                onBottomReaderPdfPage = viewModel::setBottomReaderPdfPage,
                                onRetryOriginalPdf = viewModel::retryOriginalPdf,
                                onBottomReaderBack = viewModel::restorePanelFromBottomReader,
                                onBottomReaderClose = viewModel::closeBottomReader,
                                onStartTts = viewModel::startTtsFromPassage,
                                onToggleTts = viewModel::toggleTtsPlayPause,
                                onNextTts = viewModel::nextTtsPassage,
                                onPrevTts = viewModel::previousTtsPassage,
                                onCycleTtsSpeed = viewModel::cycleTtsSpeed,
                                onStopTts = viewModel::stopTts,
                                onReferenceBack = viewModel::backToReferences,
                                onReferenceDismiss = viewModel::dismissReferences,
                                onOpenLibrary = { nav.popBackStack() },
                                onOpenBook = viewModel::openDocument,
                                onPassageRelations = viewModel::findPassageRelations,
                                onPdfWord = viewModel::lookupPdfWord,
                                onTextWord = viewModel::lookupTextWord,
                                onDismissWord = viewModel::dismissWordLookup,
                                onToggleOtherBooks = viewModel::toggleOtherBooks,
                                onStopReview = viewModel::stopPassageReview,
                                onRetryReview = viewModel::retryPassageReview,
                                onConnectionFeedback = viewModel::setConnectionFeedback,
                                onConnectionFeedbackReason = viewModel::setConnectionFeedbackReason,
                                onDismissConnectionResult = viewModel::dismissConnectionResult,
                                onStatementOpened = viewModel::recordConnectionStatementOpened,
                                onConnectionResultsRendered = viewModel::recordConnectionResultsRendered,
                                onConnectionResultImpressed = viewModel::recordConnectionResultImpressed,
                                onSelectDictionarySense = viewModel::selectWordDefinitionSense,
                                onDictionarySenseFeedback = viewModel::setWordDefinitionFeedback,
                                onReaderSwitched = viewModel::recordReaderSwitched,
                                onSelectReferenceGroup = viewModel::selectReferenceGroup,
                                onSaveResearchTrail = viewModel::saveCurrentResearchTrail,
                                onOpenSettings = { navigate(Destination.Settings) },
                                onOpenKnowledge = openKnowledge,
                                onSaveRelationship = viewModel::saveReaderRelationship,
                                loadPdfPage = viewModel::loadRemoteAwarePreview,
                                onHydrateBook = viewModel::hydrateRemoteDocument,
                                exitLabel = if (readerRoute == RESEARCH_READER) "Back to research" else "Back",
                            )
                        }
                    }
                    composable(Destination.Discover.name) {
                        val discover = composeViewModel<DiscoverViewModel>()
                        val importFile: (Uri) -> Unit = { uri ->
                            viewModel.importDocument(uri) { document -> discover.showNotice("Added ${document.title} to your library.") }
                        }
                        val picker =
                            rememberLauncherForActivityResult(ActivityResultContracts.OpenMultipleDocuments()) { uris ->
                                if (uris.isNotEmpty()) {
                                    viewModel.importDocuments(uris) { docs ->
                                        discover.showNotice(
                                            "Added ${docs.size} ${if (docs.size == 1) "book" else "books"} to your library.",
                                        )
                                    }
                                }
                            }
                        DiscoverScreen(
                            model = discover,
                            importing = state.importing || state.loading,
                            onImport = importFile,
                            onImportLocal = { title, tempFile, mediaType, skipIndexing ->
                                viewModel.importLocalDocument(
                                    title = title,
                                    sourceFile = tempFile,
                                    mediaType = mediaType,
                                    skipIndexing = skipIndexing,
                                ) { doc ->
                                    tempFile.delete()
                                    discover.showNotice("Added ${doc.title} to your library.", doc.id)
                                }
                            },
                            onOpenImportedBook = { docId ->
                                viewModel.state.value.documents
                                    .find { it.id == docId }
                                    ?.let(openReader)
                            },
                            onPickFile = { picker.launch(LocalLibraryRepository.supportedTypes.toTypedArray()) },
                        )
                    }
                    composable(Destination.Settings.name) { SettingsScreen(state, viewModel, connectDrive, pickDrive) }
                    composable(KNOWLEDGE) { KnowledgeScreen(state, viewModel, { nav.popBackStack() }, readSource) }
                    composable(ASSISTANT) { AssistantScreen(state, viewModel, { nav.popBackStack() }, readSource) }
                }
            }
        }
    }
}
