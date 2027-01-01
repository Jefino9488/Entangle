package dev.entangle.app

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import dev.entangle.app.domain.DocumentSection
import dev.entangle.app.domain.NoticeText
import dev.entangle.app.domain.ReaderAnnotation
import dev.entangle.app.domain.ReadingSettings
import dev.entangle.app.features.reader.ReaderAppearanceCardSheet
import dev.entangle.app.features.reader.ReaderNavigationSheet
import dev.entangle.app.features.reader.ReaderOverviewBottomBar
import dev.entangle.app.features.reader.ReaderOverviewTopBar
import dev.entangle.app.ui.resolve
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test

class HomeAndReaderUiTest {
    @get:Rule val compose = createComposeRule()

    @Test
    fun appearanceCardDisplaysModernEpubControlsAndUpdatesSettings() {
        val currentSettings = mutableStateOf(ReadingSettings())
        var openedGeneral = false
        compose.setContent {
            MaterialTheme {
                ReaderAppearanceCardSheet(
                    settings = currentSettings.value,
                    isPdf = false,
                    isEpubFormatted = true,
                    isDarkTheme = false,
                    showOriginalPdf = false,
                    canTogglePdfMode = false,
                    onUpdateSettings = { currentSettings.value = it },
                    onToggleOriginalPdf = {},
                    onOpenGeneralSettings = { openedGeneral = true },
                    onDismiss = {},
                )
            }
        }
        compose.onNodeWithText("COLOR MODE").assertIsDisplayed()
        compose.onNodeWithText("PAGE FLIPPING").assertIsDisplayed()
        compose.onNodeWithTag("readerTheme-sepia").performClick()
        assertEquals("sepia", currentSettings.value.theme)
        compose.onNodeWithText("Literata").performClick()
        assertEquals("literata", currentSettings.value.fontFace)
        compose.onNodeWithText("General settings").performScrollTo().performClick()
        assertTrue(openedGeneral)
    }

    @Test
    fun organizeProgressFormatsNumericCountsWithoutCrashing() {
        val notice =
            NoticeText(
                R.string.organize_checking,
                listOf(2, 5, "Clean Architecture"),
            )
        compose.setContent {
            MaterialTheme {
                Text(notice.resolve())
            }
        }

        compose.onNodeWithText("Checking 2 of 5: Clean Architecture…").assertIsDisplayed()
    }

    @Test
    fun navigationSheetSwitchesBetweenContentsBookmarksAndQuotesTabs() {
        val sections =
            listOf(
                DocumentSection("Chapter 1: Beginnings", ordinal = 0, pageNumber = 6),
                DocumentSection("Chapter 2: Continuation", ordinal = 1, pageNumber = 24),
            )
        val annotations =
            listOf(
                ReaderAnnotation("bm-1", "doc-1", null, 5, "bookmark", "", "", "#FFF2AB", "2026-12-19"),
                ReaderAnnotation("q-1", "doc-1", null, 11, "note", "A clean memorable sentence.", "My reflection", "#C7EDCF", "2026-12-19"),
            )
        var jumpedAnn: ReaderAnnotation? = null
        compose.setContent {
            MaterialTheme {
                ReaderNavigationSheet(
                    title = "Atomic Habits",
                    sections = sections,
                    currentPageIndex = 5,
                    annotations = annotations,
                    initialTab = 0,
                    onSelectSection = {},
                    onJumpAnnotation = { jumpedAnn = it },
                    onDeleteAnnotation = {},
                    onDismiss = {},
                )
            }
        }
        compose.onNodeWithText("Chapter 1: Beginnings").assertIsDisplayed()
        compose.onNodeWithText("6").assertIsDisplayed()
        compose.onNodeWithText("BOOKMARKS").performClick()
        compose.onNodeWithTag("annotation-bm-1").assertIsDisplayed()
        compose.onNodeWithText("QUOTES").performClick()
        compose.onNodeWithTag("annotation-q-1").performClick()
        assertEquals("q-1", jumpedAnn?.id)
    }

    @Test
    fun readerOverviewChromePreservesCoreNavigationTagsAndChapterSummary() {
        compose.setContent {
            MaterialTheme {
                Column(
                    modifier = Modifier.fillMaxSize(),
                    verticalArrangement = Arrangement.SpaceBetween,
                ) {
                    ReaderOverviewTopBar(
                        title = "American Hagwon",
                        bookmarked = true,
                        showAppearanceButton = true,
                        onBack = {},
                        onOpenBookSwitch = {},
                        onSearch = {},
                        onToggleBookmark = {},
                        onOpenAppearance = {},
                        menuExpanded = false,
                        onOpenMenu = {},
                        onDismissMenu = {},
                        menuContent = {},
                    )
                    ReaderOverviewBottomBar(
                        currentPage = 2,
                        totalPages = 226,
                        chapterSummary = "Chapter 1 · 24 pages left in chapter",
                        chapterFractions = listOf(0.2f, 0.6f),
                        enabled = true,
                        onOpenContents = {},
                        onStepPage = {},
                        onOpenPagePicker = {},
                        onScrubStart = {},
                        onScrubFinish = {},
                    )
                }
            }
        }
        compose.onNodeWithTag("readerBookSearch").assertIsDisplayed()
        compose.onNodeWithTag("readerSearch").assertIsDisplayed()
        compose.onNodeWithTag("bookmarkPage").assertIsDisplayed()
        compose.onNodeWithTag("readerAppearance").assertIsDisplayed()
        compose.onNodeWithTag("readerContents").assertIsDisplayed()
        compose.onNodeWithTag("readerPagePicker").assertIsDisplayed()
        compose.onNodeWithText("Chapter 1 · 24 pages left in chapter").assertIsDisplayed()
    }
}
