package dev.entangle.app.tts

import android.content.Context
import com.google.mediapipe.tasks.audio.texttospeech.SynthesisOptions
import com.google.mediapipe.tasks.audio.texttospeech.TextToSpeech
import com.google.mediapipe.tasks.audio.texttospeech.TextToSpeechOptions
import com.google.mediapipe.tasks.core.BaseOptions
import com.google.mediapipe.tasks.core.Delegate
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.channelFlow
import kotlinx.coroutines.withContext
import java.io.File
import java.util.Locale
import java.util.concurrent.Executors
import kotlin.math.abs

internal data class ProcessedNeuralChunk(
    val samples: FloatArray,
    val wordTimings: List<SpokenWordTiming>,
)

internal class NeuralSpeechEngine(
    context: Context,
) : SpeechEngine {
    private val appContext = context.applicationContext
    private val nativeExecutor =
        Executors.newSingleThreadExecutor { runnable ->
            Thread(runnable, "entangle-mediapipe-tts").apply { isDaemon = true }
        }
    private val nativeDispatcher = nativeExecutor.asCoroutineDispatcher()

    @Volatile
    private var engine: TextToSpeech? = null

    @Volatile
    private var activeConfig: SpeechEngineConfig? = null
    private var cachedVoices: List<SpeechVoice> = emptyList()

    override val kind: SpeechEngineKind
        get() = activeConfig?.variant?.engineKind ?: SpeechEngineKind.PHONON_31M

    override val isReady: Boolean
        get() = engine != null

    override val usesGpu: Boolean
        get() = engine != null && activeConfig?.useGpu == true

    override suspend fun initialize(config: SpeechEngineConfig) {
        val variant = config.variant ?: throw NeuralEngineUnavailableException("No neural TTS model selected.")
        val modelPath = config.modelPath ?: throw NeuralEngineUnavailableException("Model file path is missing.")
        val existing = activeConfig
        if (engine != null &&
            existing?.modelPath == modelPath &&
            existing.variant == variant &&
            existing.useGpu == config.useGpu
        ) {
            return
        }

        withContext(nativeDispatcher) {
            val recheck = activeConfig
            if (engine != null &&
                recheck?.modelPath == modelPath &&
                recheck.variant == variant &&
                recheck.useGpu == config.useGpu
            ) {
                return@withContext
            }
            closeNativeEngine()
            val file = File(modelPath)
            if (!file.isFile || file.length() <= 0L) {
                throw NeuralEngineUnavailableException("Installed model file is missing: ${file.name}")
            }
            val cacheDir = File(appContext.cacheDir, "mediapipe_tts_cache").apply { mkdirs() }
            val delegate =
                if (variant.requiresGpu && config.useGpu) {
                    Delegate.GPU
                } else {
                    Delegate.CPU
                }
            try {
                // Always keep MediaPipe synthesis at 1.0x so vocal pitch & formants never distort;
                // speed scaling is performed downstream by pitch-preserving SonicAudioProcessor.
                val options =
                    TextToSpeechOptions(
                        baseOptions =
                            BaseOptions
                                .builder()
                                .setModelAssetPath(file.absolutePath)
                                .setDelegate(delegate)
                                .build(),
                        defaultVoiceId = config.defaultVoiceId ?: variant.defaultVoiceId,
                        speakingRate = NATIVE_MODEL_RATE,
                        cacheDir = cacheDir.absolutePath,
                    )
                val created = TextToSpeech.create(options)
                val voices =
                    runCatching {
                        created.listVoices().map { info ->
                            val normalizedLocale = normalizeVoiceLocale(info.locale) ?: resolveVoiceLocale(info.voiceId)
                            SpeechVoice(
                                id = info.voiceId,
                                displayName = formatVoiceName(info.voiceId, info.displayName, normalizedLocale),
                                locale = normalizedLocale,
                                engineKind = variant.engineKind,
                            )
                        }
                    }.getOrDefault(emptyList())
                engine = created
                activeConfig = config.copy(speakingRate = NATIVE_MODEL_RATE)
                cachedVoices = voices
            } catch (t: Throwable) {
                closeNativeEngine()
                throw NeuralEngineUnavailableException(
                    "Unable to initialize ${variant.title}: ${t.message ?: t.javaClass.simpleName}",
                    t,
                )
            }
        }
    }

    override suspend fun listVoices(): List<SpeechVoice> =
        withContext(nativeDispatcher) {
            if (cachedVoices.isNotEmpty()) return@withContext cachedVoices
            val current = engine ?: return@withContext emptyList()
            val kind = activeConfig?.variant?.engineKind ?: SpeechEngineKind.PHONON_31M
            current
                .listVoices()
                .map { info ->
                    val normalizedLocale = normalizeVoiceLocale(info.locale) ?: resolveVoiceLocale(info.voiceId)
                    SpeechVoice(
                        id = info.voiceId,
                        displayName = formatVoiceName(info.voiceId, info.displayName, normalizedLocale),
                        locale = normalizedLocale,
                        engineKind = kind,
                    )
                }.also { cachedVoices = it }
        }

    override fun synthesizeStream(request: SynthesisRequest): Flow<SynthesizedAudioChunk> =
        channelFlow {
            withContext(nativeDispatcher) {
                val current = engine ?: throw NeuralEngineUnavailableException("Neural speech engine is not loaded.")
                val engineKind = activeConfig?.variant?.engineKind ?: SpeechEngineKind.PHONON_31M
                val synthOptions = buildSynthesisOptions(request, cachedVoices)
                var scaler: PitchPreservingSpeedScaler? = null
                var scalerFlushed = false
                var pendingOverlapTail: FloatArray? = null
                try {
                    var untrimmedElapsedSec = 0f
                    val pendingTimings = mutableListOf<SpokenWordTiming>()
                    current.synthesizeStream(request.spokenText, synthOptions).collect { chunk ->
                        val sr = if (chunk.sampleRateHz > 0) chunk.sampleRateHz else DEFAULT_SAMPLE_RATE_HZ
                        val midClauseOut =
                            engineKind == SpeechEngineKind.KOKORO_82M &&
                                !chunk.isFinal &&
                                isMidClauseTail(chunk.wordTimestamps.lastOrNull()?.word)
                        val processed =
                            processSynthesizedChunk(
                                rawSamples = chunk.samples,
                                sampleRateHz = sr,
                                chunkIndex = chunk.chunkIndex,
                                isFinal = chunk.isFinal,
                                rawWordTimestamps = chunk.wordTimestamps,
                                untrimmedElapsedSec = untrimmedElapsedSec,
                                engineKind = engineKind,
                                request = request,
                                incomingMidClauseSeam = pendingOverlapTail != null,
                                outgoingMidClauseSeam = midClauseOut,
                            )
                        untrimmedElapsedSec += chunk.samples.size.toFloat() / sr.toFloat()

                        val crossfadedSamples =
                            applyMidClauseCrossfade(
                                incomingTail = pendingOverlapTail,
                                chunkSamples = processed.samples,
                                holdOutgoingTail = midClauseOut,
                                crossfadeSamples = ((KOKORO_CROSSFADE_MS * sr) / 1000L).toInt(),
                            ) { nextTail ->
                                pendingOverlapTail = nextTail
                            }

                        val activeScaler =
                            scaler ?: PitchPreservingSpeedScaler(sr, request.speakingRate).also { scaler = it }
                        val canFlushHere = chunk.isFinal && pendingOverlapTail == null
                        val scaledSamples = activeScaler.process(crossfadedSamples, flush = canFlushHere)
                        if (canFlushHere) scalerFlushed = true
                        val scaledTimings = activeScaler.scaleTimings(processed.wordTimings)
                        if (scaledSamples.isEmpty() && !chunk.isFinal) {
                            pendingTimings += scaledTimings
                            return@collect
                        }
                        val emitTimings =
                            if (pendingTimings.isEmpty()) {
                                scaledTimings
                            } else {
                                ArrayList<SpokenWordTiming>(pendingTimings.size + scaledTimings.size).apply {
                                    addAll(pendingTimings)
                                    addAll(scaledTimings)
                                    pendingTimings.clear()
                                }
                            }
                        send(
                            SynthesizedAudioChunk(
                                samples = scaledSamples,
                                sampleRateHz = chunk.sampleRateHz,
                                chunkIndex = chunk.chunkIndex,
                                isFinal = chunk.isFinal && pendingOverlapTail == null,
                                wordTimings = emitTimings,
                            ),
                        )
                    }
                    val leftover = pendingOverlapTail
                    val activeScaler = scaler
                    if (!scalerFlushed && (leftover != null || activeScaler != null || pendingTimings.isNotEmpty())) {
                        pendingOverlapTail = null
                        val flushInput = leftover ?: FloatArray(0)
                        val finalTail = activeScaler?.process(flushInput, flush = true) ?: flushInput
                        val remainingTimings =
                            if (pendingTimings.isEmpty()) {
                                emptyList()
                            } else {
                                pendingTimings.toList().also { pendingTimings.clear() }
                            }
                        if (finalTail.isNotEmpty() || remainingTimings.isNotEmpty()) {
                            send(
                                SynthesizedAudioChunk(
                                    samples = finalTail,
                                    sampleRateHz = DEFAULT_SAMPLE_RATE_HZ,
                                    chunkIndex = Int.MAX_VALUE,
                                    isFinal = true,
                                    wordTimings = remainingTimings,
                                ),
                            )
                        }
                    }
                } catch (cancelled: CancellationException) {
                    runCatching { current.cancel() }
                    throw cancelled
                } catch (t: Throwable) {
                    throw NeuralEngineUnavailableException(
                        "Neural synthesis failed: ${t.message ?: t.javaClass.simpleName}",
                        t,
                    )
                } finally {
                    scaler?.reset()
                }
            }
        }

    override fun cancel() {
        runCatching { engine?.cancel() }
    }

    override fun unload() {
        val pending = engine
        engine = null
        activeConfig = null
        cachedVoices = emptyList()
        if (pending == null || nativeExecutor.isShutdown) return
        runCatching { pending.cancel() }
        runCatching {
            nativeExecutor.execute {
                runCatching { pending.close() }
            }
        }
    }

    suspend fun unloadBlocking() {
        if (nativeExecutor.isShutdown) return
        runCatching {
            withContext(nativeDispatcher) {
                closeNativeEngine()
            }
        }
    }

    fun shutdown() {
        val pending = engine
        engine = null
        activeConfig = null
        cachedVoices = emptyList()
        runCatching { pending?.cancel() }
        if (!nativeExecutor.isShutdown) {
            runCatching {
                nativeExecutor.execute {
                    runCatching { pending?.close() }
                    closeNativeEngine()
                }
            }
            nativeExecutor.shutdown()
        }
    }

    private fun closeNativeEngine() {
        val pending = engine
        engine = null
        activeConfig = null
        cachedVoices = emptyList()
        runCatching { pending?.cancel() }
        runCatching { pending?.close() }
    }

    companion object {
        const val DEFAULT_SAMPLE_RATE_HZ = 24_000
        private const val NATIVE_MODEL_RATE = 1.0f
        private const val KOKORO_SILENCE_AMP_THRESHOLD = 0.0018f
        private const val KOKORO_SPEECH_WINDOW_RMS_THRESHOLD = 0.0030f
        private const val KOKORO_SPEECH_WINDOW_PEAK_THRESHOLD = 0.0090f
        private const val KOKORO_SPEECH_WINDOW_MS = 6L
        private const val KOKORO_SPEECH_STEP_MS = 2L
        private const val KOKORO_CONSONANT_TAIL_GUARD_MS = 8L
        private const val KOKORO_MIN_TRIM_TRIGGER_MS = 20L
        private const val KOKORO_CROSSFADE_MS = 10L
        private const val KOKORO_CLOSING_CHARS = "\"'\u201D\u2019)]"
        private val NON_TERMINAL_DOT_WORDS =
            setOf("dr.", "mr.", "mrs.", "ms.", "prof.", "st.", "jr.", "sr.", "rev.", "vs.", "e.g.", "i.e.")

        internal fun buildSynthesisOptions(
            request: SynthesisRequest,
            availableVoices: List<SpeechVoice>,
        ): SynthesisOptions {
            val resolvedLocale =
                resolveVoiceLocale(
                    voiceId = request.voiceId,
                    availableVoices = availableVoices,
                    requestedLocale = request.locale,
                )
            return SynthesisOptions(
                voiceId = request.voiceId,
                locale = resolvedLocale,
            )
        }

        private fun mapWord(
            wt: com.google.mediapipe.tasks.audio.texttospeech.WordTimestamp,
            startSec: Float,
            endSec: Float,
            request: SynthesisRequest,
        ): SpokenWordTiming {
            val split = request.bridgeSplit
            return if (split != null && wt.startChar > split.firstSpokenLength) {
                val sepOffset = split.firstSpokenLength + 1
                split.nextMapper.mapWordTimestamp(
                    word = wt.word,
                    passageId = split.nextPassageId,
                    spokenStartChar = (wt.startChar - sepOffset).coerceAtLeast(0),
                    spokenEndChar = (wt.endChar - sepOffset).coerceAtLeast(0),
                    startSec = startSec,
                    endSec = endSec,
                )
            } else {
                request.alignmentMapper.mapWordTimestamp(
                    word = wt.word,
                    passageId = request.passageId,
                    spokenStartChar = wt.startChar,
                    spokenEndChar = wt.endChar,
                    startSec = startSec,
                    endSec = endSec,
                )
            }
        }

        internal fun processSynthesizedChunk(
            rawSamples: FloatArray,
            sampleRateHz: Int,
            chunkIndex: Int,
            isFinal: Boolean,
            rawWordTimestamps: List<com.google.mediapipe.tasks.audio.texttospeech.WordTimestamp>,
            untrimmedElapsedSec: Float,
            engineKind: SpeechEngineKind,
            request: SynthesisRequest,
            incomingMidClauseSeam: Boolean = false,
            outgoingMidClauseSeam: Boolean = false,
        ): ProcessedNeuralChunk {
            val sr = if (sampleRateHz > 0) sampleRateHz else DEFAULT_SAMPLE_RATE_HZ
            val leadShiftSec = if (chunkIndex == 0 && request.leadSilenceMs > 0L) request.leadSilenceMs / 1000f else 0f

            if (engineKind != SpeechEngineKind.KOKORO_82M || rawWordTimestamps.isEmpty() || rawSamples.isEmpty()) {
                val mapped =
                    rawWordTimestamps.map { wt ->
                        mapWord(wt, wt.startSec + leadShiftSec, wt.endSec + leadShiftSec, request)
                    }
                val paced =
                    paceSlice(
                        samples = rawSamples,
                        startIdx = 0,
                        endIdx = rawSamples.size,
                        sampleRateHz = sr,
                        isFirst = chunkIndex == 0,
                        isFinal = isFinal,
                        engineKind = engineKind,
                        leadSilenceMs = request.leadSilenceMs,
                        trailSilenceMs = request.trailSilenceMs,
                    )
                return ProcessedNeuralChunk(paced, mapped)
            }

            // Normalize cumulative MediaPipe timestamps into chunk-local seconds using exact untrimmed stream duration.
            val subtractSec =
                if (chunkIndex == 0 || rawWordTimestamps.first().startSec < untrimmedElapsedSec - 0.15f) {
                    0f
                } else {
                    untrimmedElapsedSec
                }

            val speechBounds = findSustainedSpeechBounds(rawSamples, sr)

            var trimStart = 0
            var trimEnd = rawSamples.size
            if (speechBounds != null) {
                val (firstLoud, lastLoud) = speechBounds
                // Trim by sustained acoustic energy so isolated room-tone ticks cannot preserve dead silence.
                val keepLeadMs =
                    when {
                        incomingMidClauseSeam -> KOKORO_CROSSFADE_MS
                        chunkIndex == 0 && !request.isMidSentenceContinuation -> 28L
                        else -> 10L
                    }
                val minTrimTriggerSamples = ((KOKORO_MIN_TRIM_TRIGGER_MS * sr) / 1000L).toInt()
                val candidateStart = (firstLoud - ((keepLeadMs * sr) / 1000L).toInt()).coerceAtLeast(0)
                if (candidateStart >= minTrimTriggerSamples) {
                    trimStart = candidateStart
                }

                val keepTrailMs =
                    if (outgoingMidClauseSeam) {
                        KOKORO_CROSSFADE_MS
                    } else {
                        kokoroTargetTrailMs(
                            lastWord = rawWordTimestamps.last().word,
                            requestedTrailSilenceMs = if (isFinal) request.trailSilenceMs else 0L,
                            profile = request.profile,
                        )
                    }
                val candidateEnd = ((lastLoud + 1) + ((keepTrailMs * sr) / 1000L).toInt()).coerceIn(trimStart, rawSamples.size)
                if (rawSamples.size - candidateEnd >= minTrimTriggerSamples) {
                    trimEnd = candidateEnd
                }
            }

            val leadTrimSec = trimStart.toFloat() / sr.toFloat()
            val mappedTimings =
                rawWordTimestamps.map { wt ->
                    val localStart = (wt.startSec - subtractSec).coerceAtLeast(0f)
                    val localEnd = (wt.endSec - subtractSec).coerceAtLeast(localStart)
                    val shiftedStart = (localStart - leadTrimSec + leadShiftSec).coerceAtLeast(0f)
                    val shiftedEnd = (localEnd - leadTrimSec + leadShiftSec).coerceAtLeast(shiftedStart)
                    mapWord(wt, shiftedStart, shiftedEnd, request)
                }

            val midClauseBoundary = isMidClauseTail(rawWordTimestamps.last().word) && request.trailSilenceMs == 0L
            val paced =
                paceSlice(
                    samples = rawSamples,
                    startIdx = trimStart,
                    endIdx = trimEnd,
                    sampleRateHz = sr,
                    isFirst = chunkIndex == 0,
                    isFinal = isFinal,
                    engineKind = engineKind,
                    leadSilenceMs = request.leadSilenceMs,
                    trailSilenceMs = request.trailSilenceMs,
                    skipHeadFade = incomingMidClauseSeam,
                    skipTailFade = outgoingMidClauseSeam,
                    conciseTailFade = midClauseBoundary,
                )
            return ProcessedNeuralChunk(paced, mappedTimings)
        }

        private fun findSustainedSpeechBounds(
            samples: FloatArray,
            sampleRateHz: Int,
        ): Pair<Int, Int>? {
            if (samples.isEmpty()) return null
            val winSamples = (((KOKORO_SPEECH_WINDOW_MS * sampleRateHz) / 1000L).toInt()).coerceIn(1, samples.size)
            val stepSamples = (((KOKORO_SPEECH_STEP_MS * sampleRateHz) / 1000L).toInt()).coerceAtLeast(1)
            val guardSamples = ((KOKORO_CONSONANT_TAIL_GUARD_MS * sampleRateHz) / 1000L).toInt()

            fun isActiveWindow(startIdx: Int): Boolean {
                val endIdx = (startIdx + winSamples).coerceAtMost(samples.size)
                var sumSq = 0.0
                var peak = 0f
                for (i in startIdx until endIdx) {
                    val v = abs(samples[i])
                    if (v > peak) peak = v
                    sumSq += v.toDouble() * v.toDouble()
                }
                if (peak > KOKORO_SPEECH_WINDOW_PEAK_THRESHOLD) return true
                val rms = kotlin.math.sqrt(sumSq / (endIdx - startIdx).coerceAtLeast(1))
                return rms > KOKORO_SPEECH_WINDOW_RMS_THRESHOLD
            }

            var firstWindowStart = -1
            var pos = 0
            while (pos + winSamples <= samples.size) {
                if (isActiveWindow(pos)) {
                    firstWindowStart = pos
                    break
                }
                pos += stepSamples
            }
            if (firstWindowStart < 0 && pos < samples.size && isActiveWindow(samples.size - winSamples)) {
                firstWindowStart = samples.size - winSamples
            }
            if (firstWindowStart < 0) {
                val f = samples.indexOfFirst { abs(it) > KOKORO_SILENCE_AMP_THRESHOLD }
                val l = samples.indexOfLast { abs(it) > KOKORO_SILENCE_AMP_THRESHOLD }
                return if (f >= 0 && l >= f) f to l else null
            }

            var lastWindowEnd = firstWindowStart + winSamples
            var rPos = samples.size - winSamples
            while (rPos >= firstWindowStart) {
                if (isActiveWindow(rPos)) {
                    lastWindowEnd = rPos + winSamples
                    break
                }
                rPos -= stepSamples
            }

            var firstActive = firstWindowStart
            while (firstActive < (firstWindowStart + winSamples).coerceAtMost(samples.size) &&
                abs(samples[firstActive]) <= KOKORO_SILENCE_AMP_THRESHOLD
            ) {
                firstActive++
            }
            val leadGuardLimit = (firstActive - guardSamples).coerceAtLeast(0)
            while (firstActive > leadGuardLimit && abs(samples[firstActive - 1]) > KOKORO_SILENCE_AMP_THRESHOLD) {
                firstActive--
            }

            var lastActive = (lastWindowEnd - 1).coerceIn(firstActive, samples.lastIndex)
            while (lastActive > firstActive && abs(samples[lastActive]) <= KOKORO_SILENCE_AMP_THRESHOLD) {
                lastActive--
            }
            val trailGuardLimit = (lastActive + guardSamples).coerceAtMost(samples.lastIndex)
            while (lastActive < trailGuardLimit && abs(samples[lastActive + 1]) > KOKORO_SILENCE_AMP_THRESHOLD) {
                lastActive++
            }

            return firstActive to lastActive
        }

        private fun isMidClauseTail(lastWord: String?): Boolean {
            if (lastWord.isNullOrBlank()) return false
            val trimmed = lastWord.trimEnd()
            var coreEnd = trimmed.lastIndex
            while (coreEnd >= 0 && trimmed[coreEnd] in KOKORO_CLOSING_CHARS) coreEnd--
            if (coreEnd < 0) return false
            val tailChar = trimmed[coreEnd]
            return tailChar !in charArrayOf('.', '!', '?', ',', ';', ':', '\u2014', '\u2013')
        }

        private fun applyMidClauseCrossfade(
            incomingTail: FloatArray?,
            chunkSamples: FloatArray,
            holdOutgoingTail: Boolean,
            crossfadeSamples: Int,
            setOutgoingTail: (FloatArray?) -> Unit,
        ): FloatArray {
            var working = chunkSamples
            if (incomingTail != null && incomingTail.isNotEmpty()) {
                val cf = minOf(crossfadeSamples, incomingTail.size, working.size)
                if (cf > 4) {
                    val blended = working.copyOf()
                    for (i in 0 until cf) {
                        val t = i.toFloat() / cf.toFloat()
                        val wOut = 0.5f * (1f + kotlin.math.cos(Math.PI.toFloat() * t))
                        val wIn = 1f - wOut
                        blended[i] = incomingTail[i] * wOut + blended[i] * wIn
                    }
                    working = blended
                } else {
                    working = incomingTail + working
                }
            }
            if (holdOutgoingTail && working.size > crossfadeSamples + 64) {
                setOutgoingTail(working.copyOfRange(working.size - crossfadeSamples, working.size))
                return working.copyOfRange(0, working.size - crossfadeSamples)
            }
            setOutgoingTail(null)
            return working
        }

        private fun kokoroTargetTrailMs(
            lastWord: String,
            requestedTrailSilenceMs: Long,
            profile: NarrationProfile,
        ): Long {
            val trimmed = lastWord.trimEnd()
            val lowerWord = trimmed.lowercase(Locale.US)
            var coreEnd = trimmed.lastIndex
            while (coreEnd >= 0 && trimmed[coreEnd] in KOKORO_CLOSING_CHARS) coreEnd--
            val tailChar = if (coreEnd >= 0) trimmed[coreEnd] else ' '
            val isAbbrev = tailChar == '.' && lowerWord in NON_TERMINAL_DOT_WORDS
            // When ProsodyPlanner already adds block/heading trailSilenceMs, keep natural acoustic tail concise.
            if (requestedTrailSilenceMs > 0L) {
                return when {
                    isAbbrev -> 16L
                    tailChar in charArrayOf('.', '!', '?') -> 70L
                    tailChar in charArrayOf(',', ';', ':', '\u2014', '\u2013') -> 50L
                    else -> 16L
                }
            }
            val audiobook = profile == NarrationProfile.AUDIOBOOK_READING
            return when {
                isAbbrev -> 16L
                tailChar == '.' || tailChar == '!' || tailChar == '?' -> if (audiobook) 400L else 310L
                tailChar == ',' || tailChar == ';' || tailChar == ':' || tailChar == '\u2014' || tailChar == '\u2013' ->
                    if (audiobook) 195L else 145L
                else -> 8L
            }
        }

        private fun paceSlice(
            samples: FloatArray,
            startIdx: Int,
            endIdx: Int,
            sampleRateHz: Int,
            isFirst: Boolean,
            isFinal: Boolean,
            engineKind: SpeechEngineKind,
            leadSilenceMs: Long,
            trailSilenceMs: Long,
            skipHeadFade: Boolean = false,
            skipTailFade: Boolean = false,
            conciseTailFade: Boolean = false,
        ): FloatArray {
            val slicedLen = (endIdx - startIdx).coerceAtLeast(0)
            val rate = if (sampleRateHz > 0) sampleRateHz else DEFAULT_SAMPLE_RATE_HZ
            val leadCount = if (isFirst && leadSilenceMs > 0L) ((leadSilenceMs * rate) / 1000L).toInt() else 0
            val tailWaitMs =
                if (!isFinal) {
                    0L
                } else if (engineKind == SpeechEngineKind.KOKORO_82M) {
                    // Only pad non-zero block pauses; keep mid-sentence passage tails seamless (just the tail fade).
                    if (trailSilenceMs > 0L) maxOf(trailSilenceMs, 40L) else 0L
                } else {
                    trailSilenceMs
                }
            val trailCount = if (tailWaitMs > 0L) ((tailWaitMs * rate) / 1000L).toInt() else 0
            val trimmedHead = !skipHeadFade && startIdx > 0 && slicedLen > 16
            val trimmedTail = !skipTailFade && endIdx < samples.size && slicedLen > 16
            val applyFinalFade = !skipTailFade && isFinal && engineKind == SpeechEngineKind.KOKORO_82M && slicedLen > 64

            if (startIdx == 0 && endIdx == samples.size && !applyFinalFade && leadCount == 0 && trailCount == 0) {
                return samples
            }

            val out = FloatArray(leadCount + slicedLen + trailCount)
            if (slicedLen > 0) {
                samples.copyInto(out, destinationOffset = leadCount, startIndex = startIdx, endIndex = endIdx)
            }
            if (trimmedHead) {
                val fadeInSamples = minOf((rate * 5) / 1000, slicedLen)
                for (i in 0 until fadeInSamples) {
                    out[leadCount + i] *= i.toFloat() / fadeInSamples.toFloat()
                }
            }
            val tailFadeMs =
                when {
                    applyFinalFade && conciseTailFade -> 6
                    applyFinalFade -> 15
                    trimmedTail && conciseTailFade -> 6
                    trimmedTail -> 12
                    else -> 0
                }
            if (tailFadeMs > 0 && slicedLen > 0) {
                val fadeSamples = minOf((rate * tailFadeMs) / 1000, slicedLen)
                val fadeStart = leadCount + slicedLen - fadeSamples
                for (i in 0 until fadeSamples) {
                    val gain = 1.0f - (i + 1).toFloat() / fadeSamples.toFloat()
                    out[fadeStart + i] *= gain
                }
            }
            return out
        }

        private val PHONON_LABELS =
            mapOf(
                "freya" to "Freya (Default)",
                "claire" to "Claire",
                "lukas" to "Lukas",
                "sofia" to "Sofia",
                "lucas" to "Lucas",
            )

        fun formatVoiceName(
            voiceId: String,
            rawDisplayName: String,
            locale: String,
        ): String {
            PHONON_LABELS[voiceId.lowercase(Locale.US)]?.let { return it }
            if (rawDisplayName.isNotBlank() && rawDisplayName != voiceId) {
                return rawDisplayName
            }
            val stem =
                voiceId
                    .substringAfter('_', voiceId)
                    .replaceFirstChar { it.titlecase(Locale.US) }
            val tag =
                when {
                    locale.equals("en-GB", ignoreCase = true) -> "UK"
                    locale.equals("en-US", ignoreCase = true) -> "US"
                    else -> locale
                }
            return "$stem ($tag)"
        }
    }
}
