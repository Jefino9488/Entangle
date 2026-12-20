package dev.entangle.app.tts

import android.content.Context
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.withContext
import java.util.Locale

internal interface DirectSpeechEngine : SpeechEngine {
    interface DirectListener {
        fun onRange(
            passageId: String,
            originalStartChar: Int,
            originalEndChar: Int,
        )

        fun onDone(utteranceId: String)

        fun onError(message: String)
    }

    var directListener: DirectListener?

    fun speakDirect(
        request: SynthesisRequest,
        utteranceId: String,
    )
}

internal class SystemSpeechEngine(
    context: Context,
) : DirectSpeechEngine {
    private val appContext = context.applicationContext
    private var tts: TextToSpeech? = null
    private var activeMapper: TextAlignmentMapper? = null
    private var activePassageId: String = ""

    @Volatile
    private var initialized = false

    @Volatile
    override var directListener: DirectSpeechEngine.DirectListener? = null

    override val kind: SpeechEngineKind = SpeechEngineKind.SYSTEM
    override val isReady: Boolean get() = tts != null && initialized

    override suspend fun initialize(config: SpeechEngineConfig) {
        if (isReady) return
        withContext(Dispatchers.Main) {
            if (isReady) return@withContext
            val ready = CompletableDeferred<Boolean>()
            var engineRef: TextToSpeech? = null
            engineRef =
                TextToSpeech(appContext) { status ->
                    if (status == TextToSpeech.SUCCESS) {
                        engineRef?.language = Locale.US
                        engineRef?.setOnUtteranceProgressListener(
                            object : UtteranceProgressListener() {
                                override fun onStart(utteranceId: String?) = Unit

                                override fun onRangeStart(
                                    utteranceId: String?,
                                    start: Int,
                                    end: Int,
                                    frame: Int,
                                ) {
                                    val mapper = activeMapper ?: return
                                    val range = mapper.mapSpokenRange(start, end)
                                    directListener?.onRange(activePassageId, range.first, range.last + 1)
                                }

                                override fun onDone(utteranceId: String?) {
                                    directListener?.onDone(utteranceId.orEmpty())
                                }

                                override fun onError(
                                    utteranceId: String?,
                                    errorCode: Int,
                                ) {
                                    directListener?.onError("System text-to-speech playback failed ($errorCode).")
                                }

                                @Suppress("OVERRIDE_DEPRECATION")
                                @Deprecated("Deprecated in Java")
                                override fun onError(utteranceId: String?) {
                                    directListener?.onError("System text-to-speech playback failed.")
                                }
                            },
                        )
                        initialized = true
                        ready.complete(true)
                    } else {
                        initialized = false
                        ready.complete(false)
                    }
                }
            tts = engineRef
            val ok = ready.await()
            if (!ok) {
                tts?.shutdown()
                tts = null
                error("System text-to-speech is unavailable on this device.")
            }
        }
    }

    override suspend fun listVoices(): List<SpeechVoice> {
        val engine = tts ?: return listOf(defaultSystemVoice())
        val voices =
            runCatching {
                engine.voices
                    ?.filter { it.locale?.language == "en" }
                    ?.sortedBy { it.name }
                    ?.map { voice ->
                        SpeechVoice(
                            id = voice.name,
                            displayName = voice.name.substringAfterLast('-').ifBlank { voice.name },
                            locale = voice.locale.toLanguageTag(),
                            engineKind = SpeechEngineKind.SYSTEM,
                        )
                    }.orEmpty()
            }.getOrDefault(emptyList())
        return voices.ifEmpty { listOf(defaultSystemVoice()) }
    }

    override fun speakDirect(
        request: SynthesisRequest,
        utteranceId: String,
    ) {
        val engine = tts ?: error("System text-to-speech is not initialized.")
        activeMapper = request.alignmentMapper
        activePassageId = request.passageId
        engine.setSpeechRate(request.speakingRate.coerceIn(0.5f, 2.5f))
        request.voiceId?.let { id ->
            runCatching {
                engine.voices?.firstOrNull { it.name == id }?.let { engine.voice = it }
            }
        } ?: run {
            normalizeVoiceLocale(request.locale)?.let { tag ->
                runCatching { engine.language = Locale.forLanguageTag(tag) }
            }
        }
        val rc = engine.speak(request.spokenText, TextToSpeech.QUEUE_FLUSH, null, utteranceId)
        if (rc != TextToSpeech.SUCCESS) {
            directListener?.onError("System text-to-speech could not queue passage.")
        }
    }

    override fun synthesizeStream(request: SynthesisRequest): Flow<SynthesizedAudioChunk> = emptyFlow()

    override fun cancel() {
        tts?.stop()
    }

    override fun unload() {
        initialized = false
        activeMapper = null
        tts?.stop()
        tts?.shutdown()
        tts = null
    }

    private fun defaultSystemVoice(): SpeechVoice =
        SpeechVoice(
            id = "system-default",
            displayName = "System Default",
            locale = "en-US",
            engineKind = SpeechEngineKind.SYSTEM,
        )
}
