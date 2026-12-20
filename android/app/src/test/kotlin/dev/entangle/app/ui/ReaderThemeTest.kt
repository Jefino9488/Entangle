package dev.entangle.app.ui

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ReaderThemeTest {
    @Test
    fun idsAreUniqueAndUnknownIdsFallBackToPaper() {
        assertEquals(
            ReaderTheme.entries.size,
            ReaderTheme.entries
                .map { it.id }
                .toSet()
                .size,
        )
        assertEquals(ReaderTheme.PAPER, ReaderTheme.fromId(null))
        assertEquals(ReaderTheme.PAPER, ReaderTheme.fromId("not-a-theme"))
        assertEquals(ReaderTheme.AMOLED, ReaderTheme.fromId("amoled"))
    }

    @Test
    fun darkCapabilityReplacesStringComparisons() {
        assertTrue(ReaderTheme.NIGHT.isDark(systemInDarkTheme = false))
        assertTrue(ReaderTheme.AMOLED.isDark(systemInDarkTheme = false))
        assertFalse(ReaderTheme.PAPER.isDark(systemInDarkTheme = true))
        assertFalse(ReaderTheme.WHITE.isDark(systemInDarkTheme = true))
        assertTrue(ReaderTheme.SYSTEM.isDark(systemInDarkTheme = true))
        assertFalse(ReaderTheme.SYSTEM.isDark(systemInDarkTheme = false))
    }

    @Test
    fun onlyPaperAndSepiaAreWarm() {
        assertEquals(
            setOf(ReaderTheme.PAPER, ReaderTheme.SEPIA),
            ReaderTheme.entries.filter { it.warmPaper }.toSet(),
        )
    }
}
