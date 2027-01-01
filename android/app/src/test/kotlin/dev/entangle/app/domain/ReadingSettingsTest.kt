package dev.entangle.app.domain

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class ReadingSettingsTest {
    @Test
    fun defaultsStayWithinEveryPublishedRange() {
        val defaults = ReadingSettings()

        assertTrue(defaults.fontSize in ReadingSettings.FONT_SIZE_RANGE)
        assertTrue(defaults.lineSpacing in ReadingSettings.LINE_SPACING_RANGE)
        assertTrue(defaults.fontWeight in ReadingSettings.FONT_WEIGHT_RANGE)
        assertTrue(defaults.ttsSpeed in ReadingSettings.TTS_SPEED_RANGE)
        assertEquals(defaults, defaults.normalized())
    }

    @Test
    fun normalizedClampsOutOfRangeValues() {
        val normalized =
            ReadingSettings(
                fontSize = 100f,
                lineSpacing = 0f,
                fontWeight = 900,
                ttsSpeed = 9f,
            ).normalized()

        assertEquals(ReadingSettings.FONT_SIZE_RANGE.endInclusive, normalized.fontSize)
        assertEquals(ReadingSettings.LINE_SPACING_RANGE.start, normalized.lineSpacing)
        assertEquals(ReadingSettings.FONT_WEIGHT_RANGE.endInclusive, normalized.fontWeight)
        assertEquals(ReadingSettings.TTS_SPEED_RANGE.endInclusive, normalized.ttsSpeed)
    }

    @Test
    fun ttsSpeedPresetsAreSortedAndInRange() {
        val presets = ReadingSettings.TTS_SPEED_PRESETS
        assertEquals(presets.sorted(), presets)
        presets.forEach { assertTrue(it in ReadingSettings.TTS_SPEED_RANGE) }
    }

    @Test
    fun normalizedPreservesUnboundedSettings() {
        val settings = ReadingSettings(theme = "sepia", fontFace = "merriweather", ttsKokoroVoiceId = "af_heart")

        assertEquals(settings, settings.normalized())
    }
}
