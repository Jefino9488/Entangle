package dev.entangle.app.ui

import android.net.Uri
import androidx.activity.compose.LocalActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.IntentSenderRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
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
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Snackbar
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.ripple
import androidx.compose.material3.windowsizeclass.WindowWidthSizeClass
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.vectorResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.IntOffset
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
import kotlin.math.abs
import kotlin.math.roundToInt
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
        Scaffold(
            bottomBar = {
                if (!rail && !reading && !research) {
                    EntangleExpressiveNavBar(
                        destinations = Destination.entries,
                        currentRoute = route,
                        hasSettingsUpdate = hasPendingUpdate,
                        onSelect = { item ->
                            if (route != item.name) {
                                haptics.tap()
                                navigate(item)
                            }
                        },
                    )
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

@Composable
private fun EntangleExpressiveNavBar(
    destinations: List<Destination>,
    currentRoute: String,
    hasSettingsUpdate: Boolean,
    onSelect: (Destination) -> Unit,
) {
    val selectedIndex = destinations.indexOfFirst { it.name == currentRoute }.coerceAtLeast(0)
    val indicatorPos by animateFloatAsState(
        targetValue = selectedIndex.toFloat(),
        animationSpec = MaterialTheme.motionScheme.fastSpatialSpec(),
        label = "navIndicatorSlide",
    )
    val travel = abs(indicatorPos - selectedIndex)
    val stretchX = (1f + travel * 0.22f).coerceAtMost(1.30f)
    val squashY = (1f - travel * 0.08f).coerceAtLeast(0.90f)
    val clampedPos = indicatorPos.coerceIn(-0.04f, (destinations.size - 1) + 0.04f)
    val pillColor = MaterialTheme.colorScheme.secondaryContainer
    val density = LocalDensity.current

    Box(
        Modifier
            .fillMaxWidth()
            .navigationBarsPadding()
            .padding(horizontal = 16.dp, vertical = 10.dp),
        contentAlignment = Alignment.Center,
    ) {
        Surface(
            shape = CircleShape,
            color = MaterialTheme.colorScheme.surfaceContainerHigh,
            tonalElevation = 3.dp,
            shadowElevation = 6.dp,
            border = BorderStroke(0.5.dp, MaterialTheme.colorScheme.outlineVariant),
            modifier = Modifier.fillMaxWidth().height(64.dp),
        ) {
            BoxWithConstraints(
                Modifier
                    .fillMaxSize()
                    .padding(6.dp)
                    .selectableGroup(),
            ) {
                val slotWidth = maxWidth / destinations.size.coerceAtLeast(1)
                val slotWidthPx = with(density) { slotWidth.toPx() }
                Box(
                    Modifier
                        .offset { IntOffset((clampedPos * slotWidthPx).roundToInt(), 0) }
                        .width(slotWidth)
                        .fillMaxHeight()
                        .graphicsLayer {
                            scaleX = stretchX
                            scaleY = squashY
                        }.background(pillColor, CircleShape),
                )
                Row(Modifier.fillMaxSize(), verticalAlignment = Alignment.CenterVertically) {
                    destinations.forEach { item ->
                        val selected = currentRoute == item.name
                        val interactionSource = remember(item.name) { MutableInteractionSource() }
                        val pressScale = rememberExpressivePressScale(interactionSource, pressedScale = 0.91f)
                        val iconPop by animateFloatAsState(
                            targetValue = if (selected) 1.12f else 1.0f,
                            animationSpec = MaterialTheme.motionScheme.fastSpatialSpec(),
                            label = "navIconPop",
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
                                    indication = ripple(color = MaterialTheme.colorScheme.primary.copy(alpha = 0.14f)),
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
                                        .graphicsLayer {
                                            scaleX = iconPop
                                            scaleY = iconPop
                                        }
                                if (item == Destination.Settings && hasSettingsUpdate) {
                                    BadgedBox(badge = { Badge(containerColor = MaterialTheme.colorScheme.primary) }) {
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
                                    color = if (selected) MaterialTheme.colorScheme.primary else contentColor,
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
