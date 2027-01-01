package dev.entangle.app.ui

import androidx.compose.ui.graphics.Color
import org.junit.Assert.assertEquals
import org.junit.Test

class EntangleFormattingTest {
    @Test
    fun cleansFilenameDerivedTitlesWithoutTouchingCleanProseTitles() {
        assertEquals(
            "Human Anatomy Upper Limb Thorax",
            EntangleFormatting.readableBookTitle("human-anatomy-upper-limb-thorax.pdf"),
        )
        assertEquals(
            "DM Vasudevan Textbook of Biochemistry",
            EntangleFormatting.readableBookTitle("DM_Vasudevan_Textbook_of_Biochemistry.pdf"),
        )
        assertEquals(
            "Essentials of Medical Pharmacology",
            EntangleFormatting.readableBookTitle("dokumen.pub_essentials-of-medical-pharmacology"),
        )
        assertEquals(
            "Gray's Anatomy, 42nd Edition",
            EntangleFormatting.readableBookTitle("Gray's   Anatomy, 42nd Edition"),
        )
    }

    @Test
    fun titleRulesCanBeExtendedWithoutEditingTheFormatter() {
        val rules =
            BookTitleRules(
                noisePrefixes = listOf("scan"),
                preserveAcronyms = setOf("xyz"),
            )

        assertEquals(
            "XYZ Handbook",
            EntangleFormatting.readableBookTitle("scan_xyz_handbook.epub", rules),
        )
    }

    @Test
    fun entangleThemeUsesWarmPaperAndDarkTonalPalette() {
        val light = entangleLightColorScheme()
        assertEquals(Color(0xFF203222), light.primary)
        assertEquals(Color(0xFFFBF9F6), light.background)
        assertEquals(Color(0xFFF5F3F0), light.surfaceContainerLow)
        assertEquals(Color(0xFFDAE2D6), light.secondaryContainer)

        val dark = entangleDarkColorScheme()
        assertEquals(Color(0xFFB6CCB5), dark.primary)
        assertEquals(Color(0xFF131412), dark.background)
        assertEquals(Color(0xFF1B1C1A), dark.surfaceContainerLow)
    }
}
