package dev.entangle.app.ui

import android.Manifest
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import androidx.activity.compose.BackHandler
import androidx.activity.compose.LocalActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.IntentSenderRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.annotation.StringRes
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.displayCutout
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.isImeVisible
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.systemBars
import androidx.compose.foundation.layout.union
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Home
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material.icons.outlined.Home
import androidx.compose.material.icons.outlined.Search
import androidx.compose.material.icons.outlined.Settings
import androidx.compose.material3.Badge
import androidx.compose.material3.BadgedBox
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.NavigationRail
import androidx.compose.material3.NavigationRailItem
import androidx.compose.material3.Snackbar
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.windowsizeclass.WindowWidthSizeClass
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.listSaver
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.util.VelocityTracker
import androidx.compose.ui.layout.layout
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.res.vectorResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.zIndex
import androidx.core.content.ContextCompat
import androidx.core.view.WindowCompat
import androidx.lifecycle.compose.collectAsStateWithLifecycle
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
import dev.entangle.app.features.knowledge.AssistantChatScreen
import dev.entangle.app.features.knowledge.AssistantScreen
import dev.entangle.app.features.knowledge.KnowledgeScreen
import dev.entangle.app.features.onboarding.OnboardingScreen
import dev.entangle.app.features.reader.ReaderWorkspace
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlin.math.abs
import kotlin.math.roundToInt
import kotlin.math.sqrt
import androidx.lifecycle.viewmodel.compose.viewModel as composeViewModel

private const val MAIN_TABS = "MainTabs"
private const val KNOWLEDGE = "Knowledge"
private const val ASSISTANT = "Assistant"
private const val READER = "Reader"
private const val RESEARCH_READER = "ResearchReader"
private const val HISTORY = "History"
private val IMMERSIVE_ROUTES = setOf(READER, RESEARCH_READER, KNOWLEDGE, ASSISTANT)

private enum class Destination(
    @param:StringRes val labelRes: Int,
    val selectedIcon: @Composable () -> ImageVector,
    val unselectedIcon: @Composable () -> ImageVector,
) {
    Library(R.string.nav_library, { Icons.Filled.Home }, { Icons.Outlined.Home }),
    Discover(R.string.nav_discover, { Icons.Filled.Search }, { Icons.Outlined.Search }),
    Ask(
        R.string.nav_ask,
        { ImageVector.vectorResource(R.drawable.ic_ask) },
        { ImageVector.vectorResource(R.drawable.ic_ask) },
    ),
    Settings(R.string.nav_settings, { Icons.Filled.Settings }, { Icons.Outlined.Settings }),
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun EntangleApp(
    viewModel: EntangleViewModel,
    widthClass: WindowWidthSizeClass,
) {
    val state by viewModel.state.collectAsStateWithLifecycle()
    var showRecovery by rememberSaveable { mutableStateOf(false) }
    var showReaderTtsSheet by rememberSaveable { mutableStateOf(false) }
    var readerTtsSamples by rememberSaveable { mutableStateOf<List<String>>(emptyList()) }
    var requestedNotificationPermission by rememberSaveable { mutableStateOf(false) }
    val appContext = LocalContext.current
    val notificationPermissionLauncher =
        rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) {}
    LaunchedEffect(state.tts.active, state.tts.playing) {
        if (state.tts.active &&
            state.tts.playing &&
            !requestedNotificationPermission &&
            Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
            ContextCompat.checkSelfPermission(appContext, Manifest.permission.POST_NOTIFICATIONS) !=
            PackageManager.PERMISSION_GRANTED
        ) {
            requestedNotificationPermission = true
            notificationPermissionLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
        }
    }
    val nav = rememberNavController()
    val entry by nav.currentBackStackEntryAsState()
    val route = entry?.destination?.route ?: MAIN_TABS
    var selectedTab by rememberSaveable { mutableStateOf(Destination.Library) }
    var novelStreaming by remember { mutableStateOf(false) }
    LaunchedEffect(selectedTab) {
        if (selectedTab != Destination.Discover) novelStreaming = false
    }
    val visitedTabsSaver =
        listSaver<Set<Destination>, String>(
            save = { tabs -> tabs.map(Destination::name) },
            restore = { names ->
                names.mapNotNullTo(linkedSetOf()) { name -> Destination.entries.firstOrNull { it.name == name } }
            },
        )
    var visitedTabs by rememberSaveable(stateSaver = visitedTabsSaver) { mutableStateOf(setOf(Destination.Library)) }
    LaunchedEffect(selectedTab) {
        if (selectedTab !in visitedTabs) {
            visitedTabs = visitedTabs + selectedTab
        }
    }
    val activeRoute = if (route == MAIN_TABS) selectedTab.name else route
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
        visitedTabs = visitedTabs + destination
        selectedTab = destination
        if (nav.currentBackStackEntry?.destination?.route != MAIN_TABS) {
            nav.popBackStack(MAIN_TABS, inclusive = false)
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
    val readerTheme = state.readingSettings.readerTheme
    val dark = readerTheme.isDark(isSystemInDarkTheme())
    val activity = LocalActivity.current
    val haptics = rememberEntangleHaptics(state.readingSettings.hapticsEnabled)
    DisposableEffect(activity, dark) {
        activity?.window?.let { window ->
            WindowCompat.getInsetsController(window, window.decorView).apply {
                isAppearanceLightStatusBars = !dark
                isAppearanceLightNavigationBars = !dark
            }
        }
        onDispose { }
    }
    EntangleTheme(
        dark = dark,
        crispWhitePaper = readerTheme.crispWhite,
        sepia = readerTheme.sepia,
        amoled = readerTheme.amoled,
    ) {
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
            return@EntangleTheme
        }
        val hasPendingUpdate = state.appUpdate.availableRelease != null
        val showFloatingNav = !rail && !reading && !research && !novelStreaming && !WindowInsets.isImeVisible
        val navBarInset = WindowInsets.navigationBars.asPaddingValues().calculateBottomPadding()
        val floatingNavClearance = if (showFloatingNav) navBarInset + 74.dp else 0.dp
        val systemBarCutoutInsets = WindowInsets.systemBars.union(WindowInsets.displayCutout)
        val hostInsets =
            if (showFloatingNav) {
                systemBarCutoutInsets.only(WindowInsetsSides.Top + WindowInsetsSides.Horizontal)
            } else {
                systemBarCutoutInsets
            }
        CompositionLocalProvider(LocalEntangleBottomBarPadding provides floatingNavClearance) {
            Surface(
                color = MaterialTheme.colorScheme.background,
                modifier = Modifier.fillMaxSize(),
            ) {
                Box(Modifier.fillMaxSize()) {
                    Row(Modifier.fillMaxSize().windowInsetsPadding(hostInsets)) {
                        if (rail && !reading && !research && !novelStreaming) {
                            NavigationRail {
                                Destination.entries.forEach { item ->
                                    val selected = activeRoute == item.name
                                    NavigationRailItem(
                                        selected = selected,
                                        onClick = {
                                            if (!selected) {
                                                haptics.tap()
                                                navigate(item)
                                            }
                                        },
                                        icon = {
                                            val vector = if (selected) item.selectedIcon() else item.unselectedIcon()
                                            if (item == Destination.Settings && hasPendingUpdate) {
                                                BadgedBox(badge = { Badge() }) { Icon(vector, null) }
                                            } else {
                                                Icon(vector, null)
                                            }
                                        },
                                        label = { Text(stringResource(item.labelRes)) },
                                        modifier = Modifier.testTag("nav-${item.name}"),
                                    )
                                }
                            }
                        }
                        NavHost(
                            navController = nav,
                            startDestination = MAIN_TABS,
                            modifier = Modifier.weight(1f),
                            enterTransition = {
                                if (targetState.destination.route in IMMERSIVE_ROUTES) {
                                    slideInHorizontally(EntangleMotion.NAVIGATION_ENTER_OFFSET) { it / 6 } +
                                        fadeIn(EntangleMotion.NAVIGATION_ENTER_FADE)
                                } else {
                                    fadeIn(EntangleMotion.QUICK_FADE)
                                }
                            },
                            exitTransition = {
                                if (targetState.destination.route in IMMERSIVE_ROUTES) {
                                    fadeOut(EntangleMotion.NAVIGATION_EXIT_FADE)
                                } else {
                                    fadeOut(EntangleMotion.QUICK_FADE)
                                }
                            },
                            popEnterTransition = { fadeIn(EntangleMotion.NAVIGATION_POP_ENTER_FADE) },
                            popExitTransition = {
                                if (initialState.destination.route in IMMERSIVE_ROUTES) {
                                    slideOutHorizontally(EntangleMotion.NAVIGATION_POP_EXIT_OFFSET) { it / 6 } +
                                        fadeOut(EntangleMotion.NAVIGATION_POP_EXIT_FADE)
                                } else {
                                    fadeOut(EntangleMotion.QUICK_FADE)
                                }
                            },
                        ) {
                            composable(MAIN_TABS) {
                                LaunchedEffect(Unit) {
                                    delay(300L)
                                    visitedTabs = Destination.entries.toSet()
                                }
                                BackHandler(enabled = selectedTab != Destination.Library) {
                                    selectedTab = Destination.Library
                                }
                                Box(Modifier.fillMaxSize().background(MaterialTheme.colorScheme.background)) {
                                    if (Destination.Library in visitedTabs) {
                                        KeepAliveTabPane(active = selectedTab == Destination.Library) {
                                            HomeScreen(
                                                state = state,
                                                viewModel = viewModel,
                                                onImport = { importLauncher.launch(LocalLibraryRepository.supportedTypes.toTypedArray()) },
                                                onAddFolder = { folderLauncher.launch(null) },
                                                onConnectDrive = connectDrive,
                                                onPickDrive = pickDrive,
                                                onOpen = openReader,
                                                isActive = selectedTab == Destination.Library,
                                            )
                                        }
                                    }
                                    if (Destination.Discover in visitedTabs) {
                                        KeepAliveTabPane(active = selectedTab == Destination.Discover) {
                                            val discover = composeViewModel<DiscoverViewModel>()
                                            val importFile: (Uri) -> Unit = { uri ->
                                                viewModel.importDocument(uri) { document ->
                                                    discover.showNotice("Added ${document.title} to your library.")
                                                }
                                            }
                                            val picker =
                                                rememberLauncherForActivityResult(
                                                    ActivityResultContracts.OpenMultipleDocuments(),
                                                ) { uris ->
                                                    if (uris.isNotEmpty()) {
                                                        viewModel.importDocuments(uris) { docs ->
                                                            discover.showNotice(
                                                                "Added ${docs.size} ${if (docs.size == 1) "book" else "books"} " +
                                                                    "to your library.",
                                                            )
                                                        }
                                                    }
                                                }
                                            DiscoverScreen(
                                                model = discover,
                                                importing = state.importing || state.loading,
                                                onImport = importFile,
                                                onImportLocal = { title, tempFile, mediaType, skipIndexing ->
                                                    val discoverHint = discover.consumePendingCatalogHint(title)
                                                    viewModel.importLocalDocument(
                                                        title = title,
                                                        sourceFile = tempFile,
                                                        mediaType = mediaType,
                                                        skipIndexing = skipIndexing,
                                                        discoverHint = discoverHint,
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
                                                onOpenStreamBook = { streamBook ->
                                                    val discoverHint = discover.consumePendingCatalogHint(streamBook.title)
                                                    viewModel.openStreamBook(
                                                        title = streamBook.title,
                                                        file = streamBook.file,
                                                        mediaType = streamBook.mediaType,
                                                        discoverHint = discoverHint,
                                                    )
                                                    nav.navigate(READER) { launchSingleTop = true }
                                                },
                                                onPickFile = {
                                                    picker.launch(LocalLibraryRepository.supportedTypes.toTypedArray())
                                                },
                                                isActive = selectedTab == Destination.Discover,
                                                readingSettings = state.readingSettings,
                                                onStreamingChanged = { novelStreaming = it },
                                            )
                                        }
                                    }
                                    if (Destination.Ask in visitedTabs) {
                                        KeepAliveTabPane(active = selectedTab == Destination.Ask) {
                                            AssistantChatScreen(
                                                state = state,
                                                viewModel = viewModel,
                                                onBack = { navigate(Destination.Library) },
                                                onOpenHistory = { nav.navigate(HISTORY) { launchSingleTop = true } },
                                                onOpenSettings = { navigate(Destination.Settings) },
                                                onOpenReader = { nav.navigate(RESEARCH_READER) { launchSingleTop = true } },
                                            )
                                        }
                                    }
                                    if (Destination.Settings in visitedTabs) {
                                        KeepAliveTabPane(active = selectedTab == Destination.Settings) {
                                            SettingsScreen(state, viewModel, connectDrive, pickDrive, onOpenHistory = {
                                                nav.navigate(HISTORY) {
                                                    launchSingleTop =
                                                        true
                                                }
                                            })
                                        }
                                    }
                                }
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
                                        onProgressChange = { progress ->
                                            displayedDocumentId?.let {
                                                viewModel.setDocumentProgressFraction(it, progress)
                                            }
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
                                        onStartTtsFromOffset = viewModel::startTtsFromOffset,
                                        onSeekTtsPassage = viewModel::seekTtsPassage,
                                        onSpeakText = viewModel::speakSelectedText,
                                        onToggleTts = viewModel::toggleTtsPlayPause,
                                        onNextTts = viewModel::nextTtsPassage,
                                        onPrevTts = viewModel::previousTtsPassage,
                                        onCycleTtsSpeed = viewModel::cycleTtsSpeed,
                                        onStopTts = viewModel::stopTts,
                                        onToggleTtsProfile = viewModel::toggleTtsNarrationProfile,
                                        onOpenTtsSettings = { samples ->
                                            readerTtsSamples = samples
                                            showReaderTtsSheet = true
                                        },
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
                                        onUpdateReadingSettings = viewModel::updateReadingSettings,
                                        onSaveStreamToLibrary = { viewModel.saveCurrentStreamToLibrary(skipIndexing = true) },
                                        exitLabel = if (readerRoute == RESEARCH_READER) "Back to research" else "Back",
                                    )
                                }
                            }
                            composable(HISTORY) {
                                androidx.compose.foundation.layout.Box(Modifier.fillMaxSize()) {
                                    HistoryScreen(state.documents, onOpen = openReader, onLibrary = { nav.popBackStack() })
                                }
                            }
                            composable(KNOWLEDGE) { KnowledgeScreen(state, viewModel, { nav.popBackStack() }, readSource) }
                            composable(ASSISTANT) { AssistantScreen(state, viewModel, { nav.popBackStack() }, readSource) }
                        }
                    }
                    if (showReaderTtsSheet) {
                        EntangleTtsSettingsSheetHost(
                            state = state,
                            viewModel = viewModel,
                            previewSamples = readerTtsSamples,
                            onDismiss = { showReaderTtsSheet = false },
                        )
                    }
                    if (showFloatingNav) {
                        NavBottomFadeScrim(
                            height = navBarInset + 98.dp,
                            modifier = Modifier.align(Alignment.BottomCenter),
                        )
                        EntangleExpressiveNavBar(
                            destinations = Destination.entries,
                            currentRoute = activeRoute,
                            hasSettingsUpdate = hasPendingUpdate,
                            haptics = haptics,
                            onSelect = { item ->
                                if (activeRoute != item.name) {
                                    haptics.tap()
                                    navigate(item)
                                }
                            },
                            modifier = Modifier.align(Alignment.BottomCenter),
                        )
                    }
                    state.error?.let { error ->
                        Snackbar(
                            action = { TextButton(onClick = viewModel::dismissError) { Text(stringResource(R.string.action_dismiss)) } },
                            modifier =
                                Modifier
                                    .align(Alignment.BottomCenter)
                                    .padding(horizontal = 16.dp)
                                    .padding(bottom = if (showFloatingNav) floatingNavClearance + 10.dp else navBarInset + 16.dp),
                        ) { Text(error) }
                    }
                }
            }
        }
    }
}

private fun softClampCenter(
    value: Float,
    min: Float,
    max: Float,
    cushion: Float = 0.04f,
): Float =
    when {
        value < min -> {
            val excess = min - value
            min - cushion * (excess / (excess + cushion))
        }
        value > max -> {
            val excess = value - max
            max + cushion * (excess / (excess + cushion))
        }
        else -> value
    }

@Composable
private fun KeepAliveTabPane(
    active: Boolean,
    content: @Composable () -> Unit,
) {
    val activeState = rememberUpdatedState(active)
    val alphaState =
        animateFloatAsState(
            targetValue = if (active) 1f else 0f,
            animationSpec = if (active) EntangleMotion.TAB_FADE_IN else EntangleMotion.TAB_FADE_OUT,
            label = "tabCrossfade",
        )
    val shouldPlace by remember {
        derivedStateOf { activeState.value || alphaState.value > 0.001f }
    }
    val bgColor = MaterialTheme.colorScheme.background
    Box(
        Modifier
            .fillMaxSize()
            .zIndex(if (active) 1f else 0f)
            .graphicsLayer {
                this.alpha = alphaState.value
            }.then(
                if (!shouldPlace) {
                    Modifier
                        .clearAndSetSemantics {}
                        .layout { measurable, constraints ->
                            val placeable = measurable.measure(constraints)
                            layout(placeable.width, placeable.height) {}
                        }
                } else {
                    Modifier
                },
            ).background(bgColor),
    ) {
        content()
    }
}

@Composable
private fun NavBottomFadeScrim(
    height: Dp,
    modifier: Modifier = Modifier,
) {
    val bgColor = MaterialTheme.colorScheme.background
    val fadeBrush =
        remember(bgColor) {
            Brush.verticalGradient(
                0.0f to Color.Transparent,
                0.35f to bgColor.copy(alpha = 0.42f),
                0.72f to bgColor.copy(alpha = 0.84f),
                1.0f to bgColor.copy(alpha = 0.96f),
            )
        }
    Box(
        modifier
            .fillMaxWidth()
            .height(height)
            .background(fadeBrush),
    )
}

@Composable
private fun EntangleExpressiveNavBar(
    destinations: List<Destination>,
    currentRoute: String,
    hasSettingsUpdate: Boolean,
    haptics: EntangleHaptics,
    onSelect: (Destination) -> Unit,
    modifier: Modifier = Modifier,
) {
    val routeIndex = destinations.indexOfFirst { it.name == currentRoute }.coerceAtLeast(0)
    var optimisticIndex by remember { mutableIntStateOf(routeIndex) }
    LaunchedEffect(routeIndex) {
        optimisticIndex = routeIndex
    }
    val pillPos = remember { Animatable(routeIndex.toFloat()) }
    var isDragging by remember { mutableStateOf(false) }
    var releaseVelocitySlots by remember { mutableFloatStateOf(0f) }
    var trackWidthPx by remember { mutableFloatStateOf(0f) }
    var pressedTabIndex by remember { mutableIntStateOf(-1) }

    val layoutDirection = LocalLayoutDirection.current
    val scope = rememberCoroutineScope()
    val latestRoute by rememberUpdatedState(currentRoute)
    val latestOnSelect by rememberUpdatedState(onSelect)
    val latestHaptics by rememberUpdatedState(haptics)
    val indicatorSpec = MaterialTheme.motionScheme.defaultSpatialSpec<Float>()

    fun launchIndicatorSlide(
        targetIndex: Int,
        initialVelocity: Float = 0f,
    ) {
        val target = targetIndex.toFloat()
        if (abs(initialVelocity) < 0.05f && pillPos.isRunning && abs(pillPos.targetValue - target) < 0.001f) {
            return
        }
        if (abs(pillPos.value - target) < 0.001f && abs(initialVelocity) < 0.05f) {
            return
        }
        scope.launch {
            pillPos.animateTo(
                targetValue = target,
                animationSpec = indicatorSpec,
                initialVelocity = initialVelocity,
            )
        }
    }

    LaunchedEffect(optimisticIndex, isDragging) {
        if (isDragging) return@LaunchedEffect
        val vel = releaseVelocitySlots
        releaseVelocitySlots = 0f
        launchIndicatorSlide(optimisticIndex, initialVelocity = vel)
    }

    val isSelectedPressed = pressedTabIndex == optimisticIndex
    val capsulePressXState =
        animateFloatAsState(
            targetValue = if (isSelectedPressed) 0.96f else 1f,
            animationSpec = MaterialTheme.motionScheme.fastSpatialSpec(),
            label = "navCapsulePressX",
        )
    val capsulePressYState =
        animateFloatAsState(
            targetValue = if (isSelectedPressed) 0.94f else 1f,
            animationSpec = MaterialTheme.motionScheme.fastSpatialSpec(),
            label = "navCapsulePressY",
        )

    val bgColor = MaterialTheme.colorScheme.background
    val isDark = bgColor.luminance() < 0.5f
    val dockColor =
        if (isDark) {
            MaterialTheme.colorScheme.surfaceContainerHigh.copy(alpha = 0.93f)
        } else {
            MaterialTheme.colorScheme.surfaceContainerLowest.copy(alpha = 0.95f)
        }
    val dockBorderColor = MaterialTheme.colorScheme.outlineVariant.copy(alpha = if (isDark) 0.45f else 0.50f)
    val pillColor = MaterialTheme.colorScheme.secondaryContainer

    Box(
        modifier
            .fillMaxWidth()
            .navigationBarsPadding()
            .padding(horizontal = 20.dp)
            .padding(bottom = 10.dp),
        contentAlignment = Alignment.Center,
    ) {
        Surface(
            shape = CircleShape,
            color = dockColor,
            tonalElevation = 1.dp,
            shadowElevation = 8.dp,
            border = BorderStroke(0.75.dp, dockBorderColor),
            modifier =
                Modifier
                    .widthIn(max = 400.dp)
                    .fillMaxWidth()
                    .height(62.dp),
        ) {
            Box(
                Modifier
                    .fillMaxSize()
                    .padding(horizontal = 6.dp, vertical = 5.dp)
                    .onSizeChanged { trackWidthPx = it.width.toFloat() }
                    .drawBehind {
                        val slotW = size.width / destinations.size.coerceAtLeast(1)
                        val clampedCenterSlot =
                            softClampCenter(
                                value = pillPos.value,
                                min = 0f,
                                max = destinations.lastIndex.toFloat(),
                                cushion = 0.035f,
                            )
                        val velocityNorm = abs(pillPos.velocity)
                        val velocityStretch = (1f + velocityNorm * 0.014f).coerceAtMost(1.14f)
                        val gelSquashY = (1f / sqrt(velocityStretch)).coerceIn(0.92f, 1.0f)
                        val scaledW =
                            (slotW * velocityStretch * capsulePressXState.value)
                                .coerceAtLeast(size.height * 0.85f)
                        val scaledH = size.height * gelSquashY * capsulePressYState.value
                        val centerSlot = clampedCenterSlot + 0.5f
                        val centerX =
                            if (layoutDirection == LayoutDirection.Rtl) {
                                size.width - centerSlot * slotW
                            } else {
                                centerSlot * slotW
                            }
                        val centerY = size.height * 0.5f
                        drawRoundRect(
                            color = pillColor,
                            topLeft = Offset(centerX - scaledW * 0.5f, centerY - scaledH * 0.5f),
                            size = Size(scaledW, scaledH),
                            cornerRadius = CornerRadius(scaledH * 0.5f, scaledH * 0.5f),
                        )
                    }.pointerInput(destinations.size) {
                        var velocityTracker = VelocityTracker()
                        var activeDragSlot = 0f
                        detectHorizontalDragGestures(
                            onDragStart = { offset ->
                                if (trackWidthPx <= 0f) return@detectHorizontalDragGestures
                                velocityTracker = VelocityTracker()
                                isDragging = true
                                val slotW = trackWidthPx / destinations.size.coerceAtLeast(1)
                                val mappedX = if (layoutDirection == LayoutDirection.Rtl) trackWidthPx - offset.x else offset.x
                                activeDragSlot = (mappedX / slotW - 0.5f).coerceIn(0f, destinations.lastIndex.toFloat())
                                val targetIdx = activeDragSlot.roundToInt().coerceIn(0, destinations.lastIndex)
                                optimisticIndex = targetIdx
                                val target = destinations[targetIdx]
                                if (target.name != latestRoute) {
                                    latestHaptics.tap()
                                    latestOnSelect(target)
                                }
                                val blended = pillPos.value + (activeDragSlot - pillPos.value) * 0.6f
                                scope.launch { pillPos.snapTo(blended) }
                            },
                            onHorizontalDrag = { change, _ ->
                                if (trackWidthPx <= 0f) return@detectHorizontalDragGestures
                                change.consume()
                                velocityTracker.addPosition(change.uptimeMillis, change.position)
                                val slotW = trackWidthPx / destinations.size.coerceAtLeast(1)
                                val mappedX =
                                    if (layoutDirection == LayoutDirection.Rtl) trackWidthPx - change.position.x else change.position.x
                                val boundedCenter =
                                    softClampCenter(
                                        value = mappedX / slotW - 0.5f,
                                        min = 0f,
                                        max = destinations.lastIndex.toFloat(),
                                        cushion = 0.07f,
                                    )
                                activeDragSlot = boundedCenter
                                val blend = if (abs(boundedCenter - pillPos.value) > 0.12f) 0.72f else 1f
                                scope.launch { pillPos.snapTo(pillPos.value + (boundedCenter - pillPos.value) * blend) }
                                val nearest = boundedCenter.roundToInt().coerceIn(0, destinations.lastIndex)
                                optimisticIndex = nearest
                                val dest = destinations[nearest]
                                if (dest.name != latestRoute) {
                                    latestHaptics.tap()
                                    latestOnSelect(dest)
                                }
                            },
                            onDragEnd = {
                                if (!isDragging) return@detectHorizontalDragGestures
                                val slotW = (trackWidthPx / destinations.size.coerceAtLeast(1)).coerceAtLeast(1f)
                                val rawVx = velocityTracker.calculateVelocity().x
                                val signedVx = if (layoutDirection == LayoutDirection.Rtl) -rawVx else rawVx
                                val vxSlots = (signedVx / slotW).coerceIn(-8f, 8f)
                                val projectedSlot =
                                    (activeDragSlot + vxSlots * 0.04f).roundToInt().coerceIn(0, destinations.lastIndex)
                                optimisticIndex = projectedSlot
                                val dest = destinations[projectedSlot]
                                if (dest.name != latestRoute) {
                                    latestHaptics.tap()
                                    latestOnSelect(dest)
                                }
                                releaseVelocitySlots = vxSlots
                                isDragging = false
                            },
                            onDragCancel = {
                                releaseVelocitySlots = 0f
                                isDragging = false
                            },
                        )
                    }.selectableGroup(),
            ) {
                Row(Modifier.fillMaxSize(), verticalAlignment = Alignment.CenterVertically) {
                    destinations.forEachIndexed { index, item ->
                        val selected = optimisticIndex == index
                        val interactionSource = remember(item.name) { MutableInteractionSource() }
                        val pressed by interactionSource.collectIsPressedAsState()
                        LaunchedEffect(pressed) {
                            if (pressed) {
                                pressedTabIndex = index
                            } else if (pressedTabIndex == index) {
                                pressedTabIndex = -1
                            }
                        }
                        val pressScale = rememberExpressivePressScale(interactionSource, pressedScale = 0.93f)
                        val iconPop = remember(item.name) { Animatable(1f) }
                        var wasSelected by remember(item.name) { mutableStateOf(selected) }
                        LaunchedEffect(selected) {
                            if (selected && !wasSelected) {
                                wasSelected = true
                                iconPop.animateTo(1.08f, EntangleMotion.iconPopOvershoot())
                                iconPop.animateTo(1f, EntangleMotion.iconPopSettle())
                            } else if (!selected) {
                                wasSelected = false
                                iconPop.animateTo(1f, EntangleMotion.iconPopReset())
                            }
                        }
                        val iconLiftProgress =
                            animateFloatAsState(
                                targetValue = if (selected) 1f else 0f,
                                animationSpec = MaterialTheme.motionScheme.fastSpatialSpec(),
                                label = "navIconLift",
                            )
                        val contentColor by animateColorAsState(
                            targetValue =
                                if (selected) {
                                    MaterialTheme.colorScheme.onSecondaryContainer
                                } else {
                                    MaterialTheme.colorScheme.onSurfaceVariant
                                },
                            animationSpec = MaterialTheme.motionScheme.defaultEffectsSpec(),
                            label = "navItemTint",
                        )
                        Box(
                            Modifier
                                .weight(1f)
                                .fillMaxHeight()
                                .graphicsLayer {
                                    scaleX = pressScale
                                    scaleY = pressScale
                                }.clip(CircleShape)
                                .selectable(
                                    selected = selected,
                                    interactionSource = interactionSource,
                                    indication = null,
                                    role = Role.Tab,
                                    onClick = {
                                        if (optimisticIndex != index) {
                                            optimisticIndex = index
                                            launchIndicatorSlide(index)
                                            onSelect(item)
                                        }
                                    },
                                ).testTag("nav-${item.name}"),
                            contentAlignment = Alignment.Center,
                        ) {
                            Column(
                                horizontalAlignment = Alignment.CenterHorizontally,
                                verticalArrangement = Arrangement.spacedBy(2.dp),
                            ) {
                                val iconVector = if (selected) item.selectedIcon() else item.unselectedIcon()
                                val iconModifier =
                                    Modifier
                                        .size(21.dp)
                                        .graphicsLayer {
                                            translationY = (-1).dp.toPx() * iconLiftProgress.value
                                            scaleX = iconPop.value
                                            scaleY = iconPop.value
                                        }
                                if (item == Destination.Settings && hasSettingsUpdate) {
                                    BadgedBox(
                                        badge = {
                                            Badge(
                                                containerColor = MaterialTheme.colorScheme.primary,
                                                modifier = Modifier.offset(x = 3.dp, y = (-2).dp),
                                            )
                                        },
                                    ) {
                                        Icon(iconVector, contentDescription = null, tint = contentColor, modifier = iconModifier)
                                    }
                                } else {
                                    Icon(iconVector, contentDescription = null, tint = contentColor, modifier = iconModifier)
                                }
                                Text(
                                    text = stringResource(item.labelRes),
                                    style =
                                        MaterialTheme.typography.labelSmall.copy(
                                            fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Medium,
                                        ),
                                    color = contentColor,
                                    maxLines = 1,
                                    softWrap = false,
                                    overflow = TextOverflow.Ellipsis,
                                )
                            }
                        }
                    }
                }
            }
        }
    }
}
