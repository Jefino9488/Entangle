package dev.entangle.app.tts

/**
 * Capability-aware adapter translating linguistic pronunciation decisions into the input form
 * supported by a given [SpeechEngineCapabilities] instance while preserving character alignment.
 */
internal class EnginePronunciationAdapter(
    private val resolver: ContextualPronunciationResolver = ContextualPronunciationResolver(),
) {
    fun adapt(
        normalized: AlignedSpeechText,
        capabilities: SpeechEngineCapabilities,
        posTokens: List<NativeSpeechPosToken> = emptyList(),
    ): AlignedSpeechText {
        val text = normalized.spokenText
        if (text.isEmpty()) return normalized

        val resolved = resolver.resolve(text, capabilities, posTokens)
        if (resolved.isEmpty()) return normalized

        val builder = AlignedEditBuilder(text)
        var modified = false
        for (edit in resolved) {
            val replacement = formatForEngine(edit, capabilities) ?: continue
            if (replacement != edit.originalToken) {
                builder.replace(edit.startChar, edit.endChar, replacement)
                modified = true
            }
        }
        if (!modified) return normalized

        val secondPass = builder.build()
        return TextAlignmentMapper.composeAlignments(normalized, secondPass)
    }

    private fun formatForEngine(
        edit: ResolvedPronunciationEdit,
        capabilities: SpeechEngineCapabilities,
    ): String? {
        if (capabilities.acceptsExternalPhonemes && !edit.ipaPhonemes.isNullOrBlank()) {
            return when (capabilities.phonemeFormat) {
                PhonemeFormat.SSML_IPA ->
                    "<phoneme alphabet=\"ipa\" ph=\"${edit.ipaPhonemes}\">${edit.originalToken}</phoneme>"
                PhonemeFormat.INLINE_IPA ->
                    "/${edit.ipaPhonemes}/"
                PhonemeFormat.NONE ->
                    edit.textOverride
            }
        }
        // Plain-text neural engines (Phonon-31M, Kokoro-82M) and System TTS receive clean text overrides only.
        return edit.textOverride
    }
}
