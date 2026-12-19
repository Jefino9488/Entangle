package dev.entangle.app.features.reader

import dev.entangle.app.domain.ReadingSettings
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class EpubStyleTest {
    @Test
    fun resolveEpubStyleMapsFontsWeightsAlignAndMarginsCleanly() {
        val settings =
            ReadingSettings(
                fontFace = "literata",
                fontWeight = 550,
                fontSize = 21f,
                lineSpacing = 1.8f,
                textAlign = "left",
                pageMargins = "wide",
                twoPageLandscape = false,
            )
        val style = resolveEpubStyle(settings)
        assertTrue(style.fontFamily.contains("Literata"))
        assertEquals(550, style.fontWeight)
        assertEquals(21, style.fontSizePx)
        assertEquals(1.8f, style.lineSpacing, 0.001f)
        assertEquals("left", style.textAlignCss)
        assertEquals("none", style.hyphensCss)
        assertEquals(30, style.horizontalPadPx)
        assertEquals(false, style.twoPageLandscape)
    }
}
