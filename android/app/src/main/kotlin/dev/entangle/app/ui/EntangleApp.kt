package dev.entangle.app.ui

import android.net.Uri
import androidx.activity.compose.LocalActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.IntentSenderRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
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
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.displayCutout
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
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
import androidx.compose.material3.ripple
import androidx.compose.material3.windowsizeclass.WindowWidthSizeClass
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.util.VelocityTracker
import androidx.compose.ui.layout.layout
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.vectorResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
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
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sqrt
import androidx.lifecycle.viewmodel.compose.viewModel as composeViewModel

private const val KNOWLEDGE = "Knowledge"
private const val ASSISTANT = "Assistant"
private const val READER = "Reader"
private const val RESEARCH_READER = "ResearchReader"

private enum class Destination(
    val label: String,
    val selectedIcon: @Composable () -> ImageVector,
    val unselectedIcon: @Composable () -> ImageVector,
) {
    Library("Home", { Icons.Filled.Home }, { Icons.Outlined.Home }),
    Discover("Discover", { Icons.Filled.Search }, { Icons.Outlined.Search }),
    History(
        "History",
        { ImageVector.vectorResource(R.drawable.ic_history) },
        { ImageVector.vectorResource(R.drawable.ic_history) },
    ),
    Settings("Settings", { Icons.Filled.Settings }, { Icons.Outlined.Settings }),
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
    EntangleTheme(dark = dark, crispWhitePaper = state.readingSettings.theme == "white") {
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
        val showFloatingNav = !rail && !reading && !research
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
                        if (rail && !reading && !research) {
                            NavigationRail {
                                Destination.entries.forEach { item ->
                                    val selected = route == item.name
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
                                        label = { Text(item.label) },
                                        modifier = Modifier.testTag("nav-${item.name}"),
                                    )
                                }
                            }
                        }
                        NavHost(
                            navController = nav,
                            startDestination = Destination.Library.name,
                            modifier = Modifier.weight(1f),
                            enterTransition = {
                                val dest = targetState.destination.route
                                if (dest == READER || dest == RESEARCH_READER || dest == KNOWLEDGE || dest == ASSISTANT) {
                                    slideInHorizontally(tween(220)) { it / 6 } + fadeIn(tween(180))
                                } else {
                                    fadeIn(tween(150))
                                }
                            },
                            exitTransition = {
                                val dest = targetState.destination.route
                                if (dest == READER || dest == RESEARCH_READER || dest == KNOWLEDGE || dest == ASSISTANT) {
                                    fadeOut(tween(150))
                                } else {
                                    fadeOut(tween(110))
                                }
                            },
                            popEnterTransition = { fadeIn(tween(160)) },
                            popExitTransition = {
                                val src = initialState.destination.route
                                if (src == READER || src == RESEARCH_READER || src == KNOWLEDGE || src == ASSISTANT) {
                                    slideOutHorizontally(tween(200)) { it / 6 } + fadeOut(tween(150))
                                } else {
                                    fadeOut(tween(110))
                                }
                            },
                        ) {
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
                                    viewModel.importDocument(
                                        uri,
                                    ) { document -> discover.showNotice("Added ${document.title} to your library.") }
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
                    if (showFloatingNav) {
                        EntangleExpressiveNavBar(
                            destinations = Destination.entries,
                            currentRoute = route,
                            hasSettingsUpdate = hasPendingUpdate,
                            haptics = haptics,
                            onSelect = { item ->
                                if (route != item.name) {
                                    haptics.tap()
                                    navigate(item)
                                }
                            },
                            modifier = Modifier.align(Alignment.BottomCenter),
                        )
                    }
                    state.error?.let { error ->
                        Snackbar(
                            action = { TextButton(onClick = viewModel::dismissError) { Text("Dismiss") } },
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

private fun softClampEdge(
    value: Float,
    min: Float,
    max: Float,
    cushion: Float = 0.055f,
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
private fun EntangleExpressiveNavBar(
    destinations: List<Destination>,
    currentRoute: String,
    hasSettingsUpdate: Boolean,
    haptics: EntangleHaptics,
    onSelect: (Destination) -> Unit,
    modifier: Modifier = Modifier,
) {
    val selectedIndex = destinations.indexOfFirst { it.name == currentRoute }.coerceAtLeast(0)
    val leftEdge = remember { Animatable(selectedIndex.toFloat()) }
    val rightEdge = remember { Animatable(selectedIndex + 1f) }
    var isDragging by remember { mutableStateOf(false) }
    var releaseVelocitySlots by remember { mutableFloatStateOf(0f) }
    var trackWidthPx by remember { mutableFloatStateOf(0f) }
    var pressedTabIndex by remember { mutableIntStateOf(-1) }

    val layoutDirection = LocalLayoutDirection.current
    val scope = rememberCoroutineScope()
    val latestRoute by rememberUpdatedState(currentRoute)
    val latestOnSelect by rememberUpdatedState(onSelect)
    val latestHaptics by rememberUpdatedState(haptics)

    LaunchedEffect(selectedIndex, isDragging) {
        if (isDragging) return@LaunchedEffect
        val targetLeft = selectedIndex.toFloat()
        val targetRight = selectedIndex + 1f
        val currentCenter = (leftEdge.value + rightEdge.value - 1f) * 0.5f
        val velocity = releaseVelocitySlots
        releaseVelocitySlots = 0f
        if (abs(currentCenter - targetLeft) < 0.001f &&
            abs((rightEdge.value - leftEdge.value) - 1f) < 0.001f &&
            abs(velocity) < 0.05f
        ) {
            return@LaunchedEffect
        }
        val movingRight = targetLeft >= currentCenter
        val leadSpec = spring<Float>(dampingRatio = 0.72f, stiffness = 920f)
        val trailSpec = spring<Float>(dampingRatio = 0.78f, stiffness = 520f)
        coroutineScope {
            launch {
                leftEdge.animateTo(
                    targetValue = targetLeft,
                    animationSpec = if (movingRight) trailSpec else leadSpec,
                    initialVelocity = velocity,
                )
            }
            launch {
                rightEdge.animateTo(
                    targetValue = targetRight,
                    animationSpec = if (movingRight) leadSpec else trailSpec,
                    initialVelocity = velocity,
                )
            }
        }
    }

    val isSelectedPressed = pressedTabIndex == selectedIndex
    val anyTabPressed = pressedTabIndex >= 0 || isDragging
    val dockScale by animateFloatAsState(
        targetValue = if (anyTabPressed) 0.985f else 1f,
        animationSpec = MaterialTheme.motionScheme.fastSpatialSpec(),
        label = "navDockScale",
    )
    val capsulePressX by animateFloatAsState(
        targetValue = if (isSelectedPressed) 0.95f else 1f,
        animationSpec = MaterialTheme.motionScheme.fastSpatialSpec(),
        label = "navCapsulePressX",
    )
    val capsulePressY by animateFloatAsState(
        targetValue = if (isSelectedPressed) 0.93f else 1f,
        animationSpec = MaterialTheme.motionScheme.fastSpatialSpec(),
        label = "navCapsulePressY",
    )

    val isDark = MaterialTheme.colorScheme.background.luminance() < 0.5f
    val dockColor =
        if (isDark) {
            MaterialTheme.colorScheme.surfaceContainerHigh.copy(alpha = 0.95f)
        } else {
            MaterialTheme.colorScheme.surfaceContainerLowest.copy(alpha = 0.97f)
        }
    val dockBorderColor = MaterialTheme.colorScheme.outlineVariant.copy(alpha = if (isDark) 0.48f else 0.52f)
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
            tonalElevation = 2.dp,
            shadowElevation = 10.dp,
            border = BorderStroke(0.5.dp, dockBorderColor),
            modifier =
                Modifier
                    .widthIn(max = 400.dp)
                    .fillMaxWidth()
                    .height(62.dp)
                    .graphicsLayer {
                        scaleX = dockScale
                        scaleY = dockScale
                    },
        ) {
            Box(
                Modifier
                    .fillMaxSize()
                    .padding(horizontal = 6.dp, vertical = 5.dp)
                    .onSizeChanged { trackWidthPx = it.width.toFloat() }
                    .pointerInput(destinations.size) {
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
                                val target = destinations[activeDragSlot.roundToInt().coerceIn(0, destinations.lastIndex)]
                                if (target.name != latestRoute) {
                                    latestHaptics.tap()
                                    latestOnSelect(target)
                                }
                                val nextLeft = leftEdge.value + (activeDragSlot - leftEdge.value) * 0.5f
                                val nextRight = rightEdge.value + ((activeDragSlot + 1f) - rightEdge.value) * 0.5f
                                scope.launch {
                                    leftEdge.snapTo(nextLeft)
                                    rightEdge.snapTo(nextRight)
                                }
                            },
                            onHorizontalDrag = { change, dragAmount ->
                                if (trackWidthPx <= 0f) return@detectHorizontalDragGestures
                                change.consume()
                                velocityTracker.addPosition(change.uptimeMillis, change.position)
                                val slotW = trackWidthPx / destinations.size.coerceAtLeast(1)
                                val mappedX =
                                    if (layoutDirection == LayoutDirection.Rtl) trackWidthPx - change.position.x else change.position.x
                                val signedDrag = if (layoutDirection == LayoutDirection.Rtl) -dragAmount else dragAmount
                                val boundedCenter =
                                    softClampEdge(
                                        value = mappedX / slotW - 0.5f,
                                        min = 0f,
                                        max = destinations.lastIndex.toFloat(),
                                        cushion = 0.14f,
                                    )
                                activeDragSlot = boundedCenter
                                val lean = (signedDrag / slotW * 0.45f).coerceIn(-0.18f, 0.18f)
                                val targetLeftDrag = boundedCenter - max(0f, -lean) - max(0f, lean) * 0.35f
                                val targetRightDrag = boundedCenter + 1f + max(0f, lean) + max(0f, -lean) * 0.35f
                                val blend = if (abs(targetLeftDrag - leftEdge.value) > 0.12f) 0.55f else 1f
                                scope.launch {
                                    leftEdge.snapTo(leftEdge.value + (targetLeftDrag - leftEdge.value) * blend)
                                    rightEdge.snapTo(rightEdge.value + (targetRightDrag - rightEdge.value) * blend)
                                }
                                val nearest = boundedCenter.roundToInt().coerceIn(0, destinations.lastIndex)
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
                                val vxSlots = (signedVx / slotW).coerceIn(-10f, 10f)
                                val projectedSlot =
                                    (activeDragSlot + vxSlots * 0.045f).roundToInt().coerceIn(0, destinations.lastIndex)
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
                Box(
                    Modifier
                        .fillMaxHeight()
                        .layout { measurable, constraints ->
                            val totalWidth = constraints.maxWidth.toFloat()
                            val slotW = totalWidth / destinations.size.coerceAtLeast(1)
                            val clampedLeft = softClampEdge(leftEdge.value, 0f, destinations.size.toFloat())
                            val clampedRight = softClampEdge(rightEdge.value, 0f, destinations.size.toFloat())
                            val leftPx = (min(clampedLeft, clampedRight) * slotW).roundToInt()
                            val rightPx = (max(clampedLeft, clampedRight) * slotW).roundToInt()
                            val pillW = (rightPx - leftPx).coerceAtLeast(1)
                            val placeable = measurable.measure(constraints.copy(minWidth = pillW, maxWidth = pillW))
                            layout(constraints.maxWidth, placeable.height) {
                                placeable.placeRelativeWithLayer(leftPx, 0) {
                                    val span = (rightEdge.value - leftEdge.value).coerceAtLeast(0.75f)
                                    val gelSquashY = (1f / sqrt(span * 0.30f + 0.70f)).coerceIn(0.89f, 1.03f)
                                    scaleX = capsulePressX
                                    scaleY = gelSquashY * capsulePressY
                                }
                            }
                        }.background(pillColor, CircleShape),
                )
                Row(Modifier.fillMaxSize(), verticalAlignment = Alignment.CenterVertically) {
                    destinations.forEachIndexed { index, item ->
                        val selected = currentRoute == item.name
                        val interactionSource = remember(item.name) { MutableInteractionSource() }
                        val pressed by interactionSource.collectIsPressedAsState()
                        LaunchedEffect(pressed) {
                            if (pressed) {
                                pressedTabIndex = index
                            } else if (pressedTabIndex == index) {
                                pressedTabIndex = -1
                            }
                        }
                        val pressScale = rememberExpressivePressScale(interactionSource, pressedScale = 0.90f)
                        val iconPop = remember(item.name) { Animatable(1f) }
                        var wasSelected by remember(item.name) { mutableStateOf(selected) }
                        LaunchedEffect(selected) {
                            if (selected && !wasSelected) {
                                wasSelected = true
                                iconPop.animateTo(1.18f, spring(dampingRatio = 0.56f, stiffness = 1350f))
                                iconPop.animateTo(1f, spring(dampingRatio = 0.68f, stiffness = 680f))
                            } else if (!selected) {
                                wasSelected = false
                                iconPop.animateTo(1f, spring(dampingRatio = 0.85f, stiffness = 800f))
                            }
                        }
                        val iconLift by animateDpAsState(
                            targetValue = if (selected) (-1).dp else 0.dp,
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
                            animationSpec = MaterialTheme.motionScheme.fastEffectsSpec(),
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
                                    indication = ripple(color = MaterialTheme.colorScheme.primary.copy(alpha = 0.12f)),
                                    role = Role.Tab,
                                    onClick = { onSelect(item) },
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
                                        .offset(y = iconLift)
                                        .graphicsLayer {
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
                                    text = item.label,
                                    style =
                                        MaterialTheme.typography.labelSmall.copy(
                                            fontWeight = if (selected) FontWeight.Bold else FontWeight.Medium,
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
