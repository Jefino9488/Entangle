package dev.entangle.app.tts

import kotlinx.coroutines.flow.Flow
import java.util.Locale
import kotlin.math.roundToInt

fun formatSpeedLabel(speed: Float): String {
    val hundredths = (speed * 100f).roundToInt()
    val formatted =
        when {
            hundredths % 100 == 0 -> "${hundredths / 100}.0"
            hundredths % 10 == 0 -> String.format(Locale.US, "%.1f", hundredths / 100f)
            else -> String.format(Locale.US, "%.2f", hundredths / 100f)
        }
    return "${formatted}x"
}

enum class SpeechEngineKind(
    val id: String,
    val displayName: String,
) {
    SYSTEM("system", "System TTS"),
    PHONON_31M("phonon_31m", "Phonon-31M"),
    KOKORO_82M("kokoro_82m", "Kokoro-82M"),
}

enum class NarrationProfile(
    val id: String,
    val label: String,
    val rateMultiplier: Float,
) {
    NATURAL_READING("natural", "Natural Reading", 1.0f),
    AUDIOBOOK_READING("audiobook", "Audiobook Reading", 0.94f),
    ;

    companion object {
        fun fromId(id: String?): NarrationProfile = entries.firstOrNull { it.id == id } ?: NATURAL_READING
    }
}

enum class TtsModelVariant(
    val id: String,
    val engineKind: SpeechEngineKind,
    /** Product name; deliberately not translated. UI descriptors come from string resources. */
    val productName: String,
    val fileName: String,
    val downloadUrl: String,
    val sizeBytes: Long,
    val sha256Hex: String,
    val licenseName: String,
    val requiresGpu: Boolean,
    val defaultVoiceId: String,
) {
    PHONON_31M_CPU(
        id = "phonon_31m_en",
        engineKind = SpeechEngineKind.PHONON_31M,
        productName = "Phonon-31M",
        fileName = "phonon_int8.litertlm",
        downloadUrl =
            "https://huggingface.co/litert-community/phonon-31m-en/resolve/" +
                "63a6170895a34600560f80dce4c70f7c90e32956/phonon_int8.litertlm",
        sizeBytes = 87_205_888L,
        sha256Hex = "b33a9a0d65acec36762db38a2bff6d899f4aab34b196bb56d89fab5665eabebe",
        licenseName = "Apache-2.0",
        requiresGpu = false,
        defaultVoiceId = "freya",
    ),
    KOKORO_82M_GPU(
        id = "kokoro_82m_gpu",
        engineKind = SpeechEngineKind.KOKORO_82M,
        productName = "Kokoro-82M",
        fileName = "kokoro_int8_gpu_fp16.litertlm",
        downloadUrl =
            "https://huggingface.co/litert-community/Kokoro-82M/resolve/" +
                "bf1c2405642aa310bd210205c22d3ae1abc253fb/kokoro_int8_gpu_fp16.litertlm",
        sizeBytes = 294_750_530L,
        sha256Hex = "1ef178b127ec48c737daf17eabb4cea5f6b3ffbc510aced270fe5c267bbeac52",
        licenseName = "Apache-2.0",
        requiresGpu = true,
        defaultVoiceId = "af_heart",
    ),
    KOKORO_82M_CPU(
        id = "kokoro_82m_cpu",
        engineKind = SpeechEngineKind.KOKORO_82M,
        productName = "Kokoro-82M",
        fileName = "kokoro_int8_fp16.litertlm",
        downloadUrl =
            "https://huggingface.co/litert-community/Kokoro-82M/resolve/" +
                "bf1c2405642aa310bd210205c22d3ae1abc253fb/kokoro_int8_fp16.litertlm",
        sizeBytes = 294_783_298L,
        sha256Hex = "e7b931ee5d4b7104012a838c9eee240d19ea69cb3ca269041a3274f83dbb7fa1",
        licenseName = "Apache-2.0",
        requiresGpu = false,
        defaultVoiceId = "af_heart",
    ),
}

/** Playback-rate window after the narration profile multiplier is applied. */
const val MIN_EFFECTIVE_SPEECH_RATE: Float = 0.65f
const val MAX_EFFECTIVE_SPEECH_RATE: Float = 2.2f

data class SpeechVoice(
    val id: String,
    val displayName: String,
    val locale: String,
    val engineKind: SpeechEngineKind,
)

/**
 * Built-in fallback catalogue. Engine-discovered voices take precedence at runtime; this list is
 * what the UI shows before a model is loaded, and the single source for voice ids used by locale
 * inference and display names.
 */
internal val PHONON_VOICES: List<SpeechVoice> =
    listOf(
        SpeechVoice("freya", "Freya (Default)", "en-US", SpeechEngineKind.PHONON_31M),
        SpeechVoice("claire", "Claire", "en-US", SpeechEngineKind.PHONON_31M),
        SpeechVoice("lukas", "Lukas", "en-US", SpeechEngineKind.PHONON_31M),
        SpeechVoice("sofia", "Sofia", "en-US", SpeechEngineKind.PHONON_31M),
        SpeechVoice("lucas", "Lucas", "en-US", SpeechEngineKind.PHONON_31M),
    )

internal val KOKORO_VOICES: List<SpeechVoice> =
    listOf(
        SpeechVoice("af_heart", "Heart (US)", "en-US", SpeechEngineKind.KOKORO_82M),
        SpeechVoice("af_bella", "Bella (US)", "en-US", SpeechEngineKind.KOKORO_82M),
        SpeechVoice("af_nova", "Nova (US)", "en-US", SpeechEngineKind.KOKORO_82M),
        SpeechVoice("af_sky", "Sky (US)", "en-US", SpeechEngineKind.KOKORO_82M),
        SpeechVoice("am_adam", "Adam (US)", "en-US", SpeechEngineKind.KOKORO_82M),
        SpeechVoice("am_michael", "Michael (US)", "en-US", SpeechEngineKind.KOKORO_82M),
        SpeechVoice("am_fenrir", "Fenrir (US)", "en-US", SpeechEngineKind.KOKORO_82M),
        SpeechVoice("am_onyx", "Onyx (US)", "en-US", SpeechEngineKind.KOKORO_82M),
        SpeechVoice("bf_emma", "Emma (UK)", "en-GB", SpeechEngineKind.KOKORO_82M),
        SpeechVoice("bf_alice", "Alice (UK)", "en-GB", SpeechEngineKind.KOKORO_82M),
        SpeechVoice("bm_george", "George (UK)", "en-GB", SpeechEngineKind.KOKORO_82M),
        SpeechVoice("bm_lewis", "Lewis (UK)", "en-GB", SpeechEngineKind.KOKORO_82M),
    )

fun normalizeVoiceLocale(rawLocale: String?): String? {
    val trimmed = rawLocale?.trim()?.takeIf { it.isNotEmpty() } ?: return null
    val parsed = Locale.forLanguageTag(trimmed.replace('_', '-'))
    val language = parsed.language
    if (language.isNullOrBlank() || language == "und") return trimmed
    return if (parsed.country.isNotBlank()) {
        "${language.lowercase(Locale.US)}-${parsed.country.uppercase(Locale.US)}"
    } else {
        language.lowercase(Locale.US)
    }
}

fun inferLocaleForVoiceId(voiceId: String?): String? {
    val normalized = voiceId?.trim()?.lowercase(Locale.US)?.takeIf { it.isNotEmpty() } ?: return null
    if (normalized in PHONON_VOICE_IDS) return "en-US"
    val prefix = normalized.substringBefore('_', missingDelimiterValue = "")
    if (prefix.length < 2) return null
    return when (prefix[0]) {
        'a' -> "en-US"
        'b' -> "en-GB"
        'e' -> "es"
        'f' -> "fr"
        'h' -> "hi"
        'i' -> "it"
        'j' -> "ja"
        'p' -> "pt-BR"
        'z' -> "cmn"
        else -> null
    }
}

fun resolveVoiceLocale(
    voiceId: String?,
    availableVoices: List<SpeechVoice> = emptyList(),
    requestedLocale: String? = null,
    fallbackLocale: String = "en-US",
): String {
    if (!voiceId.isNullOrBlank()) {
        val catalogLocale =
            availableVoices
                .firstOrNull { it.id.equals(voiceId, ignoreCase = true) }
                ?.locale
                ?.let(::normalizeVoiceLocale)
        if (catalogLocale != null) return catalogLocale

        inferLocaleForVoiceId(voiceId)?.let { return it }
    }
    return normalizeVoiceLocale(requestedLocale)
        ?: normalizeVoiceLocale(fallbackLocale)
        ?: "en-US"
}

private val PHONON_VOICE_IDS = PHONON_VOICES.mapTo(mutableSetOf()) { it.id }

data class SpokenWordTiming(
    val word: String,
    val passageId: String,
    val originalStartChar: Int,
    val originalEndChar: Int,
    val startSec: Float,
    val endSec: Float,
)

data class SpeechEngineConfig(
    val variant: TtsModelVariant? = null,
    val modelPath: String? = null,
    val defaultVoiceId: String? = null,
    val speakingRate: Float = 1.0f,
    val useGpu: Boolean = false,
)

data class BridgeSplitAlignment(
    val firstSpokenLength: Int,
    val nextPassageId: String,
    val nextMapper: TextAlignmentMapper,
)

data class SynthesisRequest(
    val passageId: String,
    val rawText: String,
    val spokenText: String,
    val alignmentMapper: TextAlignmentMapper,
    val voiceId: String?,
    val locale: String? = null,
    val speakingRate: Float = 1.0f,
    val profile: NarrationProfile = NarrationProfile.NATURAL_READING,
    val leadSilenceMs: Long = 0L,
    val trailSilenceMs: Long = 0L,
    val isMidSentenceContinuation: Boolean = false,
    val bridgeSplit: BridgeSplitAlignment? = null,
)

class SynthesizedAudioChunk(
    val samples: FloatArray,
    val sampleRateHz: Int,
    val chunkIndex: Int,
    val isFinal: Boolean,
    val wordTimings: List<SpokenWordTiming>,
)

internal class NeuralEngineUnavailableException(
    message: String,
    cause: Throwable? = null,
) : Exception(message, cause)

enum class PhonemeFormat {
    NONE,
    SSML_IPA,
    INLINE_IPA,
}

data class SpeechEngineCapabilities(
    val engineKind: SpeechEngineKind,
    val acceptsExternalPhonemes: Boolean,
    val phonemeFormat: PhonemeFormat = PhonemeFormat.NONE,
    val hasInternalG2p: Boolean = true,
    val supportsStreamingWordTimings: Boolean = true,
) {
    companion object {
        fun forKind(kind: SpeechEngineKind): SpeechEngineCapabilities =
            when (kind) {
                SpeechEngineKind.PHONON_31M ->
                    SpeechEngineCapabilities(
                        engineKind = kind,
                        acceptsExternalPhonemes = false,
                        phonemeFormat = PhonemeFormat.NONE,
                        hasInternalG2p = true,
                        supportsStreamingWordTimings = true,
                    )
                SpeechEngineKind.KOKORO_82M ->
                    SpeechEngineCapabilities(
                        engineKind = kind,
                        acceptsExternalPhonemes = false,
                        phonemeFormat = PhonemeFormat.NONE,
                        hasInternalG2p = true,
                        supportsStreamingWordTimings = true,
                    )
                SpeechEngineKind.SYSTEM ->
                    SpeechEngineCapabilities(
                        engineKind = kind,
                        acceptsExternalPhonemes = false,
                        phonemeFormat = PhonemeFormat.NONE,
                        hasInternalG2p = true,
                        supportsStreamingWordTimings = true,
                    )
            }
    }
}

internal interface SpeechEngine {
    val kind: SpeechEngineKind
    val capabilities: SpeechEngineCapabilities
        get() = SpeechEngineCapabilities.forKind(kind)
    val isReady: Boolean
    val usesGpu: Boolean
        get() = false

    suspend fun initialize(config: SpeechEngineConfig)

    suspend fun listVoices(): List<SpeechVoice>

    fun synthesizeStream(request: SynthesisRequest): Flow<SynthesizedAudioChunk>

    fun cancel()

    fun unload()
}
