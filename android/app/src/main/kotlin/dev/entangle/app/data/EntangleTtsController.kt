package dev.entangle.app.data

import android.content.Context
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import dev.entangle.app.domain.SourcePassage
import dev.entangle.app.domain.TtsState
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import java.util.Locale

internal class EntangleTtsController(
    context: Context,
) {
    private val appContext = context.applicationContext
    private var tts: TextToSpeech? = null
    private var initialized = false
    private var passages: List<SourcePassage> = emptyList()
    private var currentIndex = 0
    private var pendingPlay = false

    private val mutableState = MutableStateFlow(TtsState())
    val state = mutableState.asStateFlow()

    private fun ensureEngine(onReady: () -> Unit) {
        if (tts != null && initialized) {
            onReady()
            return
        }
        if (tts != null) {
            pendingPlay = true
            return
        }
        pendingPlay = true
        tts =
            TextToSpeech(appContext) { status ->
                if (status == TextToSpeech.SUCCESS) {
                    initialized = true
                    tts?.language = Locale.getDefault()
                    tts?.setOnUtteranceProgressListener(
                        object : UtteranceProgressListener() {
                            override fun onStart(utteranceId: String?) = Unit

                            override fun onDone(utteranceId: String?) {
                                val next = currentIndex + 1
                                if (mutableState.value.playing && next < passages.size) {
                                    currentIndex = next
                                    speakCurrent()
                                } else {
                                    mutableState.update { it.copy(playing = false) }
                                }
                            }

                            override fun onError(
                                utteranceId: String?,
                                errorCode: Int,
                            ) {
                                mutableState.update { it.copy(playing = false, error = "Text-to-speech playback failed.") }
                            }

                            @Suppress("OVERRIDE_DEPRECATION")
                            @Deprecated("Deprecated in Java")
                            override fun onError(utteranceId: String?) {
                                mutableState.update { it.copy(playing = false, error = "Text-to-speech playback failed.") }
                            }
                        },
                    )
                    if (pendingPlay) {
                        pendingPlay = false
                        onReady()
                    }
                } else {
                    mutableState.update { it.copy(playing = false, error = "Text-to-speech is unavailable on this device.") }
                }
            }
    }

    fun start(
        documentPassages: List<SourcePassage>,
        startIndex: Int,
    ) {
        if (documentPassages.isEmpty()) return
        passages = documentPassages
        currentIndex = startIndex.coerceIn(0, documentPassages.lastIndex)
        val first = passages[currentIndex]
        mutableState.update {
            it.copy(
                active = true,
                playing = true,
                documentId = first.documentId,
                passageId = first.id,
                passageOrdinal = first.ordinal,
                totalPassages = passages.size,
                error = null,
            )
        }
        ensureEngine { speakCurrent() }
    }

    private fun speakCurrent() {
        val passage = passages.getOrNull(currentIndex) ?: return
        val engine = tts ?: return
        engine.setSpeechRate(mutableState.value.speed)
        mutableState.update {
            it.copy(
                active = true,
                playing = true,
                documentId = passage.documentId,
                passageId = passage.id,
                passageOrdinal = passage.ordinal,
                totalPassages = passages.size,
                error = null,
            )
        }
        engine.speak(passage.text, TextToSpeech.QUEUE_FLUSH, null, passage.id)
    }

    fun togglePlayPause() {
        if (!mutableState.value.active) return
        if (mutableState.value.playing) {
            tts?.stop()
            mutableState.update { it.copy(playing = false) }
        } else {
            ensureEngine { speakCurrent() }
        }
    }

    fun nextPassage() {
        if (currentIndex + 1 >= passages.size) return
        currentIndex += 1
        if (mutableState.value.playing) {
            ensureEngine { speakCurrent() }
        } else {
            val passage = passages[currentIndex]
            mutableState.update { it.copy(passageId = passage.id, passageOrdinal = passage.ordinal) }
        }
    }

    fun previousPassage() {
        if (currentIndex <= 0) return
        currentIndex -= 1
        if (mutableState.value.playing) {
            ensureEngine { speakCurrent() }
        } else {
            val passage = passages[currentIndex]
            mutableState.update { it.copy(passageId = passage.id, passageOrdinal = passage.ordinal) }
        }
    }

    fun cycleSpeed() {
        val speeds = listOf(0.8f, 1.0f, 1.25f, 1.5f, 2.0f)
        val cur = mutableState.value.speed
        val next = speeds.firstOrNull { it > cur + 0.05f } ?: speeds.first()
        mutableState.update { it.copy(speed = next) }
        if (mutableState.value.playing) {
            speakCurrent()
        }
    }

    fun stop() {
        pendingPlay = false
        tts?.stop()
        mutableState.update { TtsState(speed = it.speed) }
    }

    fun shutdown() {
        pendingPlay = false
        tts?.stop()
        tts?.shutdown()
        tts = null
        initialized = false
    }
}
