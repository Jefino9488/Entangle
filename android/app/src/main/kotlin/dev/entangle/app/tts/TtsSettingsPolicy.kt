package dev.entangle.app.tts

import dev.entangle.app.domain.ReadingSettings

/**
 * Pure transitions for TTS-related reading settings.
 *
 * Extracted from `EntangleViewModel` so engine selection rules can be tested without Android
 * state: choosing a voice only switches the active engine when that engine is actually installed.
 */
internal object TtsSettingsPolicy {
    fun withEnginePreference(
        settings: ReadingSettings,
        preference: String,
    ): ReadingSettings = settings.copy(ttsEnginePreference = preference)

    fun withNarrationProfile(
        settings: ReadingSettings,
        profile: NarrationProfile,
    ): ReadingSettings = settings.copy(ttsNarrationProfile = profile.id)

    fun toggledNarrationProfile(settings: ReadingSettings): ReadingSettings {
        val current = NarrationProfile.fromId(settings.ttsNarrationProfile)
        val next =
            if (current == NarrationProfile.NATURAL_READING) {
                NarrationProfile.AUDIOBOOK_READING
            } else {
                NarrationProfile.NATURAL_READING
            }
        return withNarrationProfile(settings, next)
    }

    fun withVoice(
        settings: ReadingSettings,
        engineKind: SpeechEngineKind,
        voiceId: String,
        engineInstalled: Boolean,
    ): ReadingSettings =
        when (engineKind) {
            SpeechEngineKind.PHONON_31M ->
                settings.copy(
                    ttsPhononVoiceId = voiceId,
                    ttsEnginePreference =
                        if (engineInstalled) SpeechEngineKind.PHONON_31M.id else settings.ttsEnginePreference,
                )
            SpeechEngineKind.KOKORO_82M ->
                settings.copy(
                    ttsKokoroVoiceId = voiceId,
                    ttsEnginePreference =
                        if (engineInstalled) SpeechEngineKind.KOKORO_82M.id else settings.ttsEnginePreference,
                )
            SpeechEngineKind.SYSTEM -> settings
        }

    fun withSpeed(
        settings: ReadingSettings,
        speed: Float,
    ): ReadingSettings = settings.copy(ttsSpeed = speed.coerceIn(ReadingSettings.TTS_SPEED_RANGE))

    fun withKokoroCpuAdvanced(
        settings: ReadingSettings,
        enabled: Boolean,
    ): ReadingSettings = settings.copy(ttsAllowKokoroCpuAdvanced = enabled)
}
