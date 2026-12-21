package dev.entangle.app.tts

import dev.entangle.app.domain.ReadingSettings
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class TtsVoiceCatalogTest {
    private val catalog = PHONON_VOICES + KOKORO_VOICES

    @Test
    fun voiceIdsAreUniqueAcrossEngines() {
        assertEquals(catalog.size, catalog.map { it.id }.toSet().size)
    }

    @Test
    fun everyModelVariantHasAProductName() {
        TtsModelVariant.entries.forEach { variant ->
            assertTrue("${variant.id} has a blank product name", variant.productName.isNotBlank())
        }
    }

    @Test
    fun catalogLocalesAreNormalized() {
        catalog.forEach { voice ->
            assertEquals("${voice.id} locale", voice.locale, normalizeVoiceLocale(voice.locale))
        }
    }

    @Test
    fun modelVariantDefaultsExistInCatalog() {
        TtsModelVariant.entries
            .filter { it.engineKind != SpeechEngineKind.SYSTEM }
            .forEach { variant ->
                assertTrue(
                    "${variant.id} defaults to missing voice ${variant.defaultVoiceId}",
                    catalog.any { it.id == variant.defaultVoiceId && it.engineKind == variant.engineKind },
                )
            }
    }

    @Test
    fun readingSettingDefaultsExistInCatalog() {
        val settings = ReadingSettings()
        assertTrue(
            "ttsPhononVoiceId=${settings.ttsPhononVoiceId}",
            catalog.any { it.id == settings.ttsPhononVoiceId && it.engineKind == SpeechEngineKind.PHONON_31M },
        )
        assertTrue(
            "ttsKokoroVoiceId=${settings.ttsKokoroVoiceId}",
            catalog.any { it.id == settings.ttsKokoroVoiceId && it.engineKind == SpeechEngineKind.KOKORO_82M },
        )
    }
}
