package dev.entangle.app.tts

import uniffi.entangle_android.prepareSpeechAnalysis

internal data class NativeSpeechSpan(
    val originalStartUtf16: Int,
    val originalEndUtf16: Int,
    val spoken: String,
    val className: String,
)

internal data class NativeSpeechPosToken(
    val text: String,
    val pos: String,
    val startUtf16: Int,
    val endUtf16: Int,
)

internal data class NativeSpeechAnalysis(
    val spokenSpans: List<NativeSpeechSpan>,
    val posTokens: List<NativeSpeechPosToken>,
)

internal enum class SpeechNormalizationMode {
    AUTO_NATIVE_PREFERRED,
    RUST_VERBALIZE_REQUIRED,
    KOTLIN_FALLBACK,
}

internal fun interface NativeSpeechBackend {
    fun analyze(text: String): NativeSpeechAnalysis?
}

internal class UniFfiNativeSpeechBackend : NativeSpeechBackend {
    override fun analyze(text: String): NativeSpeechAnalysis? =
        runCatching {
            val raw = prepareSpeechAnalysis(text)
            NativeSpeechAnalysis(
                spokenSpans =
                    raw.spokenSpans.map { sp ->
                        NativeSpeechSpan(
                            originalStartUtf16 = sp.originalStartUtf16.toInt(),
                            originalEndUtf16 = sp.originalEndUtf16.toInt(),
                            spoken = sp.spoken,
                            className = sp.className,
                        )
                    },
                posTokens =
                    raw.posTokens.map { tok ->
                        NativeSpeechPosToken(
                            text = tok.text,
                            pos = tok.pos,
                            startUtf16 = tok.startUtf16.toInt(),
                            endUtf16 = tok.endUtf16.toInt(),
                        )
                    },
            )
        }.getOrNull()
}
