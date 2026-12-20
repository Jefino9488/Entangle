package dev.entangle.app.tts

import dev.entangle.app.domain.ReadingSettings
import org.junit.Assert.assertEquals
import org.junit.Test

class TtsSettingsPolicyTest {
    @Test
    fun selectingAnInstalledVoiceActivatesItsEngine() {
        val updated =
            TtsSettingsPolicy.withVoice(
                ReadingSettings(),
                SpeechEngineKind.KOKORO_82M,
                "af_bella",
                engineInstalled = true,
            )

        assertEquals("af_bella", updated.ttsKokoroVoiceId)
        assertEquals(SpeechEngineKind.KOKORO_82M.id, updated.ttsEnginePreference)
    }

    @Test
    fun selectingAMissingVoiceKeepsTheCurrentEngine() {
        val unchanged = ReadingSettings(ttsEnginePreference = SpeechEngineKind.SYSTEM.id)
        val updated =
            TtsSettingsPolicy.withVoice(
                unchanged,
                SpeechEngineKind.PHONON_31M,
                "claire",
                engineInstalled = false,
            )

        assertEquals("claire", updated.ttsPhononVoiceId)
        assertEquals(SpeechEngineKind.SYSTEM.id, updated.ttsEnginePreference)
    }

    @Test
    fun systemVoicesDoNotChangeSettings() {
        val settings = ReadingSettings()
        assertEquals(
            settings,
            TtsSettingsPolicy.withVoice(settings, SpeechEngineKind.SYSTEM, "whatever", engineInstalled = true),
        )
    }

    @Test
    fun narrationProfileToggleAlternates() {
        val natural = ReadingSettings(ttsNarrationProfile = NarrationProfile.NATURAL_READING.id)
        val audiobook = TtsSettingsPolicy.toggledNarrationProfile(natural)

        assertEquals(NarrationProfile.AUDIOBOOK_READING.id, audiobook.ttsNarrationProfile)
        assertEquals(NarrationProfile.NATURAL_READING.id, TtsSettingsPolicy.toggledNarrationProfile(audiobook).ttsNarrationProfile)
    }

    @Test
    fun speedIsClampedToThePublishedRange() {
        assertEquals(
            ReadingSettings.TTS_SPEED_RANGE.start,
            TtsSettingsPolicy.withSpeed(ReadingSettings(), 0.1f).ttsSpeed,
        )
        assertEquals(
            ReadingSettings.TTS_SPEED_RANGE.endInclusive,
            TtsSettingsPolicy.withSpeed(ReadingSettings(), 5f).ttsSpeed,
        )
    }
}
