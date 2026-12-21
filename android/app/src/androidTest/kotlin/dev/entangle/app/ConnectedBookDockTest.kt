package dev.entangle.app

import android.graphics.Bitmap
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.windowsizeclass.WindowWidthSizeClass
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollToNode
import dev.entangle.app.core.AppState
import dev.entangle.app.data.DocumentPreview
import dev.entangle.app.domain.BottomReaderState
import dev.entangle.app.domain.LibraryDocument
import dev.entangle.app.domain.ReadingSettings
import dev.entangle.app.domain.ReferencePanelState
import dev.entangle.app.features.reader.ReaderWorkspace
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import java.io.IOException

class ConnectedBookDockTest {
    @get:Rule val compose = createComposeRule()

    @Test fun localPrimaryAndLocalSecondary() = verifyDock(false, false, WindowWidthSizeClass.Compact)

    @Test fun localPrimaryAndDriveSecondary() = verifyDock(false, true, WindowWidthSizeClass.Compact)

    @Test fun drivePrimaryAndLocalSecondary() = verifyDock(true, false, WindowWidthSizeClass.Expanded)

    @Test fun drivePrimaryAndDriveSecondary() = verifyDock(true, true, WindowWidthSizeClass.Expanded)

    @Test fun unavailableDriveOriginalLeavesTheCitedTextReadable() = verifyDock(false, true, WindowWidthSizeClass.Compact, offline = true)

    private fun verifyDock(
        primaryOnDrive: Boolean,
        secondaryOnDrive: Boolean,
        width: WindowWidthSizeClass,
        offline: Boolean = false,
    ) {
        NativeSourceFixture().use { fixture ->
            val primary = fixture.document(fixture.primaryId).withDriveSource(primaryOnDrive).copy(pageIndex = 0, scrollOffset = 20)
            val secondary = fixture.document(fixture.secondaryId).withDriveSource(secondaryOnDrive).copy(mediaType = "application/pdf")
            val references =
                fixture.references().filter { it.location.documentId == secondary.id }.map {
                    it.copy(location = it.location.copy(pageNumber = 3))
                }
            val citation = references.first()
            val state =
                mutableStateOf(
                    AppState(
                        loading = false,
                        selectedDocument = primary,
                        documents = listOf(primary, secondary),
                        preview = fixture.preview(),
                        readingSettings = ReadingSettings(originalPdf = true),
                        referencePanel = ReferencePanelState("Connections", references, null),
                    ),
                )
            compose.setContent {
                MaterialTheme {
                    ReaderWorkspace(
                        state = state.value,
                        widthClass = width,
                        onPageChange = {},
                        onPositionChange = { _, _ -> },
                        onSelectPassage = {},
                        onJumpToPassage = {},
                        onFindReferences = {},
                        onSearch = {},
                        onSaveAnnotation = {},
                        onDeleteAnnotation = {},
                        onReferenceSelect = { id ->
                            state.value = state.value.copy(referencePanel = state.value.referencePanel?.copy(selectedReferenceId = id))
                        },
                        onReferenceBack = {},
                        onReferenceDismiss = { state.value = state.value.copy(referencePanel = null) },
                        onOpenLibrary = {},
                        onOpenBook = {},
                        onReadReference = { passage ->
                            state.value =
                                state.value.copy(
                                    referencePanel = null,
                                    bottomReader =
                                        BottomReaderState(
                                            document = secondary,
                                            passages = listOf(passage),
                                            openedPassage = passage,
                                            pdfPageIndex = requireNotNull(passage.pageNumber) - 1,
                                            indexedPdfPageCount = 8,
                                        ),
                                )
                        },
                        onBottomReaderDetent = { detent ->
                            state.value = state.value.copy(bottomReader = state.value.bottomReader?.copy(detent = detent))
                        },
                        onBottomReaderPdfPage = { page ->
                            state.value = state.value.copy(bottomReader = state.value.bottomReader?.copy(pdfPageIndex = page))
                        },
                        loadPdfPage = { book, page, _ ->
                            assertEquals(secondary.sourceProvider, book.sourceProvider)
                            if (offline) throw IOException("Connect to the internet to open the Drive original.")
                            DocumentPreview(
                                bitmap = Bitmap.createBitmap(70, 150, Bitmap.Config.ARGB_8888),
                                pageIndex = page,
                                pageCount = 8,
                            )
                        },
                    )
                }
            }
            compose.onNodeWithTag("referenceList").performScrollToNode(hasTestTag("open-${citation.id}"))
            compose.onNodeWithTag("open-${citation.id}").performClick()
            val readTag = "readRelated-${citation.id}"
            compose.onNodeWithTag("referencePreview").performScrollToNode(hasTestTag(readTag))
            compose.onNodeWithTag(readTag).performClick()

            val sourcePage = requireNotNull(citation.location.pageNumber)
            compose.onNodeWithTag("referenceReader").assertExists()
            if (offline) {
                compose.onNodeWithTag("sheetPassage-${citation.id}").assertExists()
            } else {
                compose.onNodeWithContentDescription("Original PDF page $sourcePage").assertExists()
                compose.onNodeWithTag("sheetNextPassage").performClick()
                compose.onNodeWithContentDescription("Original PDF page ${sourcePage + 1}").assertExists()
            }
            compose.onNodeWithTag("toggleBottomReader").performClick()
            compose.onNodeWithTag("referenceReader").assertExists()
            compose.runOnIdle {
                assertEquals(primary, state.value.selectedDocument)
                assertEquals(if (offline) sourcePage - 1 else sourcePage, state.value.bottomReader?.pdfPageIndex)
            }
        }
    }

    private fun LibraryDocument.withDriveSource(drive: Boolean): LibraryDocument =
        if (drive) copy(sourceProvider = "google_drive", sourceLocator = id, cachedLocally = false) else this
}
