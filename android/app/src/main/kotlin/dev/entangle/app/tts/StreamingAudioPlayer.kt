package dev.entangle.app.tts

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.media.AudioAttributes
import android.media.AudioFocusRequest
import android.media.AudioFormat
import android.media.AudioManager
import android.media.AudioTrack
import android.os.SystemClock
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import java.util.concurrent.CopyOnWriteArrayList
import kotlin.math.max

internal interface StreamingAudioSink {
    var onWordTimingCallback: ((SpokenWordTiming?) -> Unit)?
    var onPassageActivatedCallback: ((passageId: String, passageOrdinal: Int) -> Unit)?
    var onFocusPauseRequestedCallback: (() -> Unit)?

    fun prepare(rateHz: Int): Boolean

    fun markPassageStart(
        passageId: String,
        passageOrdinal: Int,
    ) {}

    fun writeChunk(
        samples: FloatArray,
        sampleRateHz: Int,
        wordTimings: List<SpokenWordTiming>,
        streamAudioBaseSec: Float = 0f,
    ): Boolean

    fun writeSilence(durationMs: Long)

    fun bufferedAheadMs(): Long = 0L

    suspend fun awaitDrain(isCancelled: () -> Boolean)

    fun pause()

    fun resume()

    fun flushAndStop()
}

internal class StreamingAudioPlayer(
    context: Context,
    onWordTiming: (SpokenWordTiming?) -> Unit = {},
    onFocusPauseRequested: () -> Unit = {},
) : StreamingAudioSink {
    private data class WordWindow(
        val startFrame: Long,
        val endFrame: Long,
        val timing: SpokenWordTiming,
    )

    private data class PassageWindow(
        val startFrame: Long,
        val passageId: String,
        val passageOrdinal: Int,
    )

    @Volatile
    override var onWordTimingCallback: ((SpokenWordTiming?) -> Unit)? = onWordTiming

    @Volatile
    override var onPassageActivatedCallback: ((String, Int) -> Unit)? = null

    @Volatile
    override var onFocusPauseRequestedCallback: (() -> Unit)? = onFocusPauseRequested

    private val appContext = context.applicationContext
    private val audioManager = appContext.getSystemService(AudioManager::class.java)
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val trackLock = Any()

    private var track: AudioTrack? = null
    private var sampleRateHz: Int = NeuralSpeechEngine.DEFAULT_SAMPLE_RATE_HZ
    private var usingFloatEncoding = true
    private var writtenFrames: Long = 0L
    private var lastHeadRaw: Long = 0L
    private var totalPlayedFrames: Long = 0L

    @Volatile
    private var queuedUntilFrame: Long = 0L

    @Volatile
    private var playedFramesSnapshot: Long = 0L

    @Volatile
    private var paused = false
    private var ducked = false
    private var pausedByTransientFocusLoss = false
    private var noisyReceiverRegistered = false
    private var hasAudioFocus = false
    private var focusRequest: AudioFocusRequest? = null
    private var syncJob: Job? = null

    private val wordWindows = CopyOnWriteArrayList<WordWindow>()
    private val passageWindows = CopyOnWriteArrayList<PassageWindow>()
    private var lastEmittedWord: SpokenWordTiming? = null
    private var lastEmittedPassageId: String? = null

    private val noisyReceiver =
        object : BroadcastReceiver() {
            override fun onReceive(
                ctx: Context?,
                intent: Intent?,
            ) {
                if (intent?.action == AudioManager.ACTION_AUDIO_BECOMING_NOISY) {
                    onFocusPauseRequestedCallback?.invoke()
                }
            }
        }

    private val focusChangeListener =
        AudioManager.OnAudioFocusChangeListener { focusChange ->
            when (focusChange) {
                AudioManager.AUDIOFOCUS_LOSS -> {
                    hasAudioFocus = false
                    pausedByTransientFocusLoss = false
                    onFocusPauseRequestedCallback?.invoke()
                }
                AudioManager.AUDIOFOCUS_LOSS_TRANSIENT -> {
                    if (!paused) {
                        pausedByTransientFocusLoss = true
                        onFocusPauseRequestedCallback?.invoke()
                    }
                }
                AudioManager.AUDIOFOCUS_LOSS_TRANSIENT_CAN_DUCK -> {
                    ducked = true
                    synchronized(trackLock) {
                        track?.setVolume(0.25f)
                    }
                }
                AudioManager.AUDIOFOCUS_GAIN -> {
                    hasAudioFocus = true
                    if (ducked) {
                        ducked = false
                        synchronized(trackLock) {
                            track?.setVolume(1.0f)
                        }
                    }
                    if (pausedByTransientFocusLoss) {
                        pausedByTransientFocusLoss = false
                    }
                }
            }
        }

    override fun prepare(rateHz: Int): Boolean {
        val targetRate = if (rateHz > 0) rateHz else NeuralSpeechEngine.DEFAULT_SAMPLE_RATE_HZ
        if (!requestFocus()) return false
        registerNoisyReceiver()
        synchronized(trackLock) {
            if (track != null && sampleRateHz == targetRate) {
                if (!paused && track?.playState != AudioTrack.PLAYSTATE_PLAYING) {
                    track?.play()
                }
                if (!paused) ensureSyncTicker()
                return true
            }
            releaseTrackLocked()
            val created = buildTrack(targetRate) ?: return false
            track = created
            sampleRateHz = targetRate
            writtenFrames = 0L
            lastHeadRaw = 0L
            totalPlayedFrames = 0L
            queuedUntilFrame = 0L
            playedFramesSnapshot = 0L
            wordWindows.clear()
            passageWindows.clear()
            lastEmittedWord = null
            lastEmittedPassageId = null
            created.setVolume(if (ducked) 0.25f else 1.0f)
            if (!paused) {
                created.play()
            }
        }
        if (!paused) ensureSyncTicker()
        return true
    }

    override fun markPassageStart(
        passageId: String,
        passageOrdinal: Int,
    ) {
        passageWindows += PassageWindow(writtenFrames, passageId, passageOrdinal)
    }

    override fun writeChunk(
        samples: FloatArray,
        sampleRateHz: Int,
        wordTimings: List<SpokenWordTiming>,
        streamAudioBaseSec: Float,
    ): Boolean {
        if (samples.isEmpty() || paused) return true
        if (!prepare(sampleRateHz)) return false
        val activeTrack = synchronized(trackLock) { track } ?: return false
        val chunkStartFrame = writtenFrames
        queuedUntilFrame = chunkStartFrame + samples.size
        // Index word timings relative to written AudioTrack frames so highlights track speaker playback.
        for (timing in wordTimings) {
            val relStartSec = (timing.startSec - streamAudioBaseSec).coerceAtLeast(0f)
            val relEndSec = (timing.endSec - streamAudioBaseSec).coerceAtLeast(relStartSec + 0.04f)
            val sFrame = chunkStartFrame + (relStartSec * this.sampleRateHz).toLong()
            val eFrame = chunkStartFrame + (relEndSec * this.sampleRateHz).toLong()
            wordWindows += WordWindow(sFrame, eFrame, timing)
        }
        val written =
            if (usingFloatEncoding) {
                activeTrack.write(samples, 0, samples.size, AudioTrack.WRITE_BLOCKING)
            } else {
                val pcm16 =
                    ShortArray(samples.size) { i ->
                        (samples[i].coerceIn(-1f, 1f) * 32767f).toInt().toShort()
                    }
                activeTrack.write(pcm16, 0, pcm16.size, AudioTrack.WRITE_BLOCKING)
            }
        if (written > 0) {
            writtenFrames += written.toLong()
        }
        return written >= 0
    }

    override fun writeSilence(durationMs: Long) {
        if (durationMs <= 0L) return
        val count = ((durationMs * sampleRateHz) / 1000L).toInt().coerceAtLeast(1)
        val zeros = FloatArray(count)
        writeChunk(zeros, sampleRateHz, emptyList())
    }

    override fun bufferedAheadMs(): Long =
        ((queuedUntilFrame - playedFramesSnapshot).coerceAtLeast(0L) * 1000L) / sampleRateHz.coerceAtLeast(1)

    override suspend fun awaitDrain(isCancelled: () -> Boolean) {
        val target = writtenFrames
        val deadline = SystemClock.elapsedRealtime() + 120_000L
        while (!isCancelled() && SystemClock.elapsedRealtime() < deadline) {
            val played = currentPlayedFrames()
            if (played >= target - (sampleRateHz / 40)) {
                break
            }
            delay(25L)
        }
        emitTimingForFrame(writtenFrames)
    }

    override fun pause() {
        paused = true
        synchronized(trackLock) {
            runCatching { track?.pause() }
        }
        syncJob?.cancel()
        syncJob = null
    }

    override fun resume() {
        if (!requestFocus()) return
        registerNoisyReceiver()
        paused = false
        synchronized(trackLock) {
            runCatching { track?.play() }
        }
        ensureSyncTicker()
    }

    override fun flushAndStop() {
        paused = false
        pausedByTransientFocusLoss = false
        syncJob?.cancel()
        syncJob = null
        wordWindows.clear()
        passageWindows.clear()
        lastEmittedWord = null
        lastEmittedPassageId = null
        onWordTimingCallback?.invoke(null)
        synchronized(trackLock) {
            releaseTrackLocked()
        }
        unregisterNoisyReceiver()
        abandonFocus()
    }

    fun currentStreamWrittenSec(): Float = if (sampleRateHz > 0) writtenFrames.toFloat() / sampleRateHz.toFloat() else 0f

    private fun currentPlayedFrames(): Long {
        val activeTrack = synchronized(trackLock) { track } ?: return totalPlayedFrames
        val raw = activeTrack.playbackHeadPosition.toLong() and 0xFFFF_FFFFL
        if (raw >= lastHeadRaw) {
            totalPlayedFrames += (raw - lastHeadRaw)
        } else {
            // 32-bit counter wraparound or reset guard
            totalPlayedFrames = max(totalPlayedFrames, raw)
        }
        lastHeadRaw = raw
        return totalPlayedFrames
    }

    private fun ensureSyncTicker() {
        if (syncJob?.isActive == true) return
        syncJob =
            scope.launch {
                while (isActive && !paused) {
                    emitTimingForFrame(currentPlayedFrames())
                    delay(25L)
                }
            }
    }

    private fun emitTimingForFrame(frame: Long) {
        playedFramesSnapshot = frame
        val passageMatch = passageWindows.lastOrNull { frame >= it.startFrame }
        if (passageMatch != null && passageMatch.passageId != lastEmittedPassageId) {
            lastEmittedPassageId = passageMatch.passageId
            onPassageActivatedCallback?.invoke(passageMatch.passageId, passageMatch.passageOrdinal)
        }
        val match = wordWindows.lastOrNull { frame in it.startFrame..it.endFrame }
        if (match != null && match.timing != lastEmittedWord) {
            lastEmittedWord = match.timing
            onWordTimingCallback?.invoke(match.timing)
        }
        // Trim stale windows >2 seconds behind playback head to keep memory bounded on long books.
        val cutoff = frame - (sampleRateHz * 2L)
        if (wordWindows.size > 64) {
            wordWindows.removeIf { it.endFrame < cutoff }
        }
        if (passageWindows.size > 16) {
            val latestKeep = passageWindows.lastOrNull { frame >= it.startFrame }
            passageWindows.removeIf { it.startFrame < frame && it != latestKeep }
        }
    }

    private fun buildTrack(rateHz: Int): AudioTrack? {
        val attrs =
            AudioAttributes
                .Builder()
                .setUsage(AudioAttributes.USAGE_MEDIA)
                .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                .build()

        val floatMin = AudioTrack.getMinBufferSize(rateHz, AudioFormat.CHANNEL_OUT_MONO, AudioFormat.ENCODING_PCM_FLOAT)
        if (floatMin > 0) {
            val floatBuf = max(floatMin, rateHz * Float.SIZE_BYTES * 2)
            val floatTrack =
                runCatching {
                    AudioTrack
                        .Builder()
                        .setAudioAttributes(attrs)
                        .setAudioFormat(
                            AudioFormat
                                .Builder()
                                .setEncoding(AudioFormat.ENCODING_PCM_FLOAT)
                                .setSampleRate(rateHz)
                                .setChannelMask(AudioFormat.CHANNEL_OUT_MONO)
                                .build(),
                        ).setBufferSizeInBytes(floatBuf)
                        .setTransferMode(AudioTrack.MODE_STREAM)
                        .build()
                }.getOrNull()
            if (floatTrack != null && floatTrack.state == AudioTrack.STATE_INITIALIZED) {
                usingFloatEncoding = true
                return floatTrack
            }
            floatTrack?.release()
        }

        val pcm16Min = AudioTrack.getMinBufferSize(rateHz, AudioFormat.CHANNEL_OUT_MONO, AudioFormat.ENCODING_PCM_16BIT)
        if (pcm16Min <= 0) return null
        val pcm16Buf = max(pcm16Min, rateHz * Short.SIZE_BYTES * 2)
        val pcm16Track =
            runCatching {
                AudioTrack
                    .Builder()
                    .setAudioAttributes(attrs)
                    .setAudioFormat(
                        AudioFormat
                            .Builder()
                            .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                            .setSampleRate(rateHz)
                            .setChannelMask(AudioFormat.CHANNEL_OUT_MONO)
                            .build(),
                    ).setBufferSizeInBytes(pcm16Buf)
                    .setTransferMode(AudioTrack.MODE_STREAM)
                    .build()
            }.getOrNull()
        if (pcm16Track != null && pcm16Track.state == AudioTrack.STATE_INITIALIZED) {
            usingFloatEncoding = false
            return pcm16Track
        }
        pcm16Track?.release()
        return null
    }

    private fun releaseTrackLocked() {
        track?.let { active ->
            runCatching { active.pause() }
            runCatching { active.flush() }
            runCatching { active.stop() }
            runCatching { active.release() }
        }
        track = null
        writtenFrames = 0L
        lastHeadRaw = 0L
        totalPlayedFrames = 0L
        queuedUntilFrame = 0L
        playedFramesSnapshot = 0L
    }

    private fun requestFocus(): Boolean {
        if (hasAudioFocus) return true
        val am = audioManager ?: return true
        val req =
            focusRequest
                ?: AudioFocusRequest
                    .Builder(AudioManager.AUDIOFOCUS_GAIN)
                    .setAudioAttributes(
                        AudioAttributes
                            .Builder()
                            .setUsage(AudioAttributes.USAGE_MEDIA)
                            .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                            .build(),
                    ).setAcceptsDelayedFocusGain(false)
                    .setOnAudioFocusChangeListener(focusChangeListener)
                    .build()
                    .also { focusRequest = it }
        val granted = am.requestAudioFocus(req) == AudioManager.AUDIOFOCUS_REQUEST_GRANTED
        hasAudioFocus = granted
        return granted
    }

    private fun abandonFocus() {
        hasAudioFocus = false
        val am = audioManager ?: return
        focusRequest?.let { req ->
            runCatching { am.abandonAudioFocusRequest(req) }
        }
    }

    private fun registerNoisyReceiver() {
        if (noisyReceiverRegistered) return
        runCatching {
            appContext.registerReceiver(noisyReceiver, IntentFilter(AudioManager.ACTION_AUDIO_BECOMING_NOISY))
            noisyReceiverRegistered = true
        }
    }

    private fun unregisterNoisyReceiver() {
        if (!noisyReceiverRegistered) return
        runCatching { appContext.unregisterReceiver(noisyReceiver) }
        noisyReceiverRegistered = false
    }
}
