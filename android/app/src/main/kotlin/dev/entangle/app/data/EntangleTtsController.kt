package dev.entangle.app.data

import android.content.Context
import android.os.Build
import android.os.PowerManager
import dev.entangle.app.domain.ReadingSettings
import dev.entangle.app.domain.SourcePassage
import dev.entangle.app.domain.TtsState
import dev.entangle.app.tts.ContextualPronunciationResolver
import dev.entangle.app.tts.DirectSpeechEngine
import dev.entangle.app.tts.EnginePronunciationAdapter
import dev.entangle.app.tts.EntanglePlaybackService
import dev.entangle.app.tts.ExceptionStore
import dev.entangle.app.tts.MAX_EFFECTIVE_SPEECH_RATE
import dev.entangle.app.tts.MIN_EFFECTIVE_SPEECH_RATE
import dev.entangle.app.tts.NarrationProfile
import dev.entangle.app.tts.NaturalTextNormalizer
import dev.entangle.app.tts.NeuralSpeechEngine
import dev.entangle.app.tts.PlannedSpeechChunk
import dev.entangle.app.tts.ProsodyPlanner
import dev.entangle.app.tts.RuleBasedEnglishG2PProvider
import dev.entangle.app.tts.SpeechEngine
import dev.entangle.app.tts.SpeechEngineCapabilities
import dev.entangle.app.tts.SpeechEngineConfig
import dev.entangle.app.tts.SpeechEngineKind
import dev.entangle.app.tts.StreamingAudioPlayer
import dev.entangle.app.tts.StreamingAudioSink
import dev.entangle.app.tts.SynthesisRequest
import dev.entangle.app.tts.SynthesizedAudioChunk
import dev.entangle.app.tts.SystemSpeechEngine
import dev.entangle.app.tts.TtsMediaControlHandler
import dev.entangle.app.tts.TtsMediaSnapshot
import dev.entangle.app.tts.TtsModelManager
import dev.entangle.app.tts.TtsModelManagerState
import dev.entangle.app.tts.TtsModelVariant
import dev.entangle.app.tts.TtsPlaybackBridge
import dev.entangle.app.tts.resolveVoiceLocale
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlin.math.abs

internal class EntangleTtsController internal constructor(
    private val modelStateProvider: () -> TtsModelManagerState,
    private val neuralEngine: SpeechEngine,
    private val systemEngine: DirectSpeechEngine,
    private val audioSink: StreamingAudioSink,
    private val prosodyPlanner: ProsodyPlanner,
    private val thermalStatusProvider: () -> Int,
    private val mediaSnapshotPublisher: (TtsMediaSnapshot) -> Unit,
    private val scope: CoroutineScope = CoroutineScope(SupervisorJob() + Dispatchers.Default),
    private val idleUnloadDelayMs: Long = DEFAULT_IDLE_UNLOAD_MS,
) : TtsMediaControlHandler {
    constructor(
        context: Context,
        modelManager: TtsModelManager = TtsModelManager(context),
    ) : this(
        modelStateProvider = { modelManager.state.value },
        neuralEngine = NeuralSpeechEngine(context),
        systemEngine = SystemSpeechEngine(context),
        audioSink = StreamingAudioPlayer(context),
        prosodyPlanner =
            ProsodyPlanner(
                normalizer = NaturalTextNormalizer(),
                pronunciationAdapter =
                    EnginePronunciationAdapter(
                        ContextualPronunciationResolver(
                            exceptionStore = ExceptionStore.fromAssets(context),
                            g2pProvider = RuleBasedEnglishG2PProvider(),
                        ),
                    ),
            ),
        thermalStatusProvider = defaultThermalStatusProvider(context),
        mediaSnapshotPublisher = { snap -> EntanglePlaybackService.syncPlayback(context.applicationContext, snap) },
    )

    private data class EnginePlan(
        val engineKind: SpeechEngineKind,
        val variant: TtsModelVariant?,
        val modelPath: String?,
        val voiceId: String?,
        val voiceLocale: String,
        val voiceLabel: String,
        val displayLabel: String,
        val fallbackNotice: String? = null,
    )

    private sealed interface DeliveryItem {
        data class PassageStart(
            val index: Int,
            val passage: SourcePassage,
        ) : DeliveryItem

        data class AudioChunkItem(
            val passageIndex: Int,
            val passage: SourcePassage,
            val chunk: PlannedSpeechChunk,
            val synthesized: SynthesizedAudioChunk,
            val streamAudioBaseSec: Float,
        ) : DeliveryItem
    }

    private val mutableState = MutableStateFlow(TtsState())
    val state = mutableState.asStateFlow()

    private val pausedFlow = MutableStateFlow(false)

    private var currentSettings: ReadingSettings = ReadingSettings()
    private var currentPassages: List<SourcePassage> = emptyList()
    private var currentIndex: Int = 0
    private var currentDocumentTitle: String = ""
    private var resumeCharOffset: Int = 0
    private var activePlan: EnginePlan? = null
    private var playbackJob: Job? = null
    private var idleUnloadJob: Job? = null
    private var sessionToken: Long = 0L

    init {
        TtsPlaybackBridge.handler = this
        audioSink.onWordTimingCallback = { timing ->
            if (timing != null) {
                resumeCharOffset = timing.originalStartChar.coerceAtLeast(0)
                val crossedPassageIdx =
                    if (mutableState.value.passageId != timing.passageId) {
                        currentPassages.indexOfFirst { it.id == timing.passageId }.takeIf { it >= 0 }
                    } else {
                        null
                    }
                if (crossedPassageIdx != null) {
                    currentIndex = crossedPassageIdx
                }
                val crossedOrdinal = crossedPassageIdx?.let { currentPassages[it].ordinal }
                mutableState.update { cur ->
                    if (!cur.active) {
                        cur
                    } else {
                        cur.copy(
                            passageId = timing.passageId,
                            passageOrdinal = crossedOrdinal ?: cur.passageOrdinal,
                            activeWordStartChar = timing.originalStartChar,
                            activeWordEndChar = timing.originalEndChar,
                        )
                    }
                }
                if (crossedPassageIdx != null) {
                    publishMediaSnapshot()
                }
            }
        }
        audioSink.onPassageActivatedCallback = { pId, ordinal ->
            val alreadyInPassage = mutableState.value.passageId == pId
            val matchIdx = currentPassages.indexOfFirst { it.id == pId }
            if (matchIdx >= 0) currentIndex = matchIdx
            if (!alreadyInPassage) {
                resumeCharOffset = 0
            }
            mutableState.update { cur ->
                if (!cur.active) {
                    cur
                } else {
                    cur.copy(
                        passageId = pId,
                        passageOrdinal = ordinal,
                        activeWordStartChar = if (alreadyInPassage) cur.activeWordStartChar else null,
                        activeWordEndChar = if (alreadyInPassage) cur.activeWordEndChar else null,
                    )
                }
            }
            publishMediaSnapshot()
        }
        audioSink.onFocusPauseRequestedCallback = {
            if (mutableState.value.active && mutableState.value.playing) {
                pausePlayback()
            }
        }
    }

    fun updateSettings(newSettings: ReadingSettings) {
        val prev = currentSettings
        currentSettings = newSettings
        val ttsChanged =
            prev.ttsEnginePreference != newSettings.ttsEnginePreference ||
                prev.ttsPhononVoiceId != newSettings.ttsPhononVoiceId ||
                prev.ttsKokoroVoiceId != newSettings.ttsKokoroVoiceId ||
                prev.ttsNarrationProfile != newSettings.ttsNarrationProfile ||
                abs(prev.ttsSpeed - newSettings.ttsSpeed) > 0.01f ||
                prev.ttsAllowKokoroCpuAdvanced != newSettings.ttsAllowKokoroCpuAdvanced
        if (!ttsChanged) return

        val snap = mutableState.value
        val switchedOffCurrentNeural =
            !snap.playing &&
                neuralEngine.isReady &&
                (
                    prev.ttsEnginePreference != newSettings.ttsEnginePreference ||
                        prev.ttsAllowKokoroCpuAdvanced != newSettings.ttsAllowKokoroCpuAdvanced
                ) &&
                run {
                    val resolvedKind = resolveEnginePlan().engineKind
                    resolvedKind == SpeechEngineKind.SYSTEM || resolvedKind != neuralEngine.kind
                }
        if (snap.active && snap.playing && currentPassages.isNotEmpty()) {
            val offset = snap.activeWordStartChar ?: resumeCharOffset
            start(currentPassages, currentIndex, offset, currentDocumentTitle)
        } else {
            if (snap.active) {
                sessionToken++
                playbackJob?.cancel()
                playbackJob = null
                pausedFlow.value = false
                activePlan = null
                audioSink.flushAndStop()
                neuralEngine.cancel()
                systemEngine.cancel()
            }
            if (switchedOffCurrentNeural) {
                releaseIdleNeuralResources(cancelPausedJob = false)
            }
            val updatedPlan = resolveEnginePlan()
            mutableState.update {
                it.copy(
                    speed = newSettings.ttsSpeed,
                    narrationProfileId = newSettings.ttsNarrationProfile,
                    activeEngineId = if (it.active) updatedPlan.engineKind.id else it.activeEngineId,
                    activeEngineLabel = if (it.active) updatedPlan.displayLabel else it.activeEngineLabel,
                    activeVoiceId = if (it.active) updatedPlan.voiceId else it.activeVoiceId,
                    activeVoiceLabel = if (it.active) updatedPlan.voiceLabel else it.activeVoiceLabel,
                    fallbackNotice = if (it.active) updatedPlan.fallbackNotice else it.fallbackNotice,
                )
            }
            if (snap.active) {
                publishMediaSnapshot()
            }
        }
    }

    fun start(
        passages: List<SourcePassage>,
        startIndex: Int = 0,
        startCharOffset: Int = 0,
        documentTitle: String = "",
    ) {
        if (passages.isEmpty()) return
        idleUnloadJob?.cancel()
        val previousJob = playbackJob
        previousJob?.cancel()
        playbackJob = null
        val token = ++sessionToken

        audioSink.flushAndStop()
        neuralEngine.cancel()
        systemEngine.cancel()

        currentPassages = passages
        currentIndex = startIndex.coerceIn(0, passages.lastIndex)
        currentDocumentTitle = documentTitle
        resumeCharOffset = startCharOffset.coerceAtLeast(0)
        pausedFlow.value = false

        val plan = resolveEnginePlan()
        activePlan = plan
        val first = passages[currentIndex]

        mutableState.value =
            TtsState(
                active = true,
                playing = true,
                preparing = plan.variant != null,
                documentId = first.documentId,
                documentTitle = documentTitle,
                passageId = first.id,
                passageOrdinal = first.ordinal,
                totalPassages = passages.size,
                speed = currentSettings.ttsSpeed,
                activeEngineId = plan.engineKind.id,
                activeEngineLabel = plan.displayLabel,
                activeVoiceId = plan.voiceId,
                activeVoiceLabel = plan.voiceLabel,
                narrationProfileId = currentSettings.ttsNarrationProfile,
                activeWordStartChar = null,
                activeWordEndChar = null,
                fallbackNotice = plan.fallbackNotice,
                thermalNotice = null,
                error = null,
            )
        publishMediaSnapshot()

        val initialOffset = resumeCharOffset
        val snapshotSettings = currentSettings
        playbackJob =
            scope.launch {
                previousJob?.join()
                if (token != sessionToken) return@launch
                runSession(
                    token = token,
                    initialPlan = plan,
                    passages = passages,
                    startIdx = currentIndex,
                    startCharOffset = initialOffset,
                    settings = snapshotSettings,
                )
            }
    }

    fun speakSnippet(
        text: String,
        passageId: String = "selection",
        documentId: String? = null,
        documentTitle: String = "",
    ) {
        val clean = text.trim()
        if (clean.isEmpty()) return
        val passage =
            SourcePassage(
                id = passageId,
                documentId = documentId.orEmpty(),
                documentTitle = documentTitle,
                editionId = "",
                section = null,
                pageNumber = null,
                ordinal = 0,
                text = clean,
                startOffset = null,
                endOffset = null,
                extractionMethod = "selection",
                processingVersion = "1",
            )
        start(listOf(passage), startIndex = 0, startCharOffset = 0, documentTitle = documentTitle)
    }

    fun seekToPassage(
        passageId: String,
        charOffset: Int = 0,
    ): Boolean {
        val targetIdx = currentPassages.indexOfFirst { it.id == passageId }
        if (targetIdx < 0) return false
        start(currentPassages, targetIdx, charOffset, currentDocumentTitle)
        return true
    }

    fun previewVoice(sampleText: String = DEFAULT_PREVIEW_SAMPLE) {
        val passage =
            SourcePassage(
                id = "voice-preview",
                documentId = "voice-preview",
                documentTitle = "Voice preview",
                editionId = "",
                section = "Voice Preview",
                pageNumber = null,
                ordinal = 0,
                text = sampleText,
                startOffset = null,
                endOffset = null,
                extractionMethod = "preview",
                processingVersion = "1",
            )
        start(listOf(passage), startIndex = 0, startCharOffset = 0, documentTitle = "Voice preview")
    }

    fun togglePlayPause() {
        val current = mutableState.value
        if (!current.active || currentPassages.isEmpty()) return
        if (current.playing) {
            pausePlayback()
        } else {
            resumePlayback()
        }
    }

    fun nextPassage() {
        if (currentPassages.isEmpty()) return
        val nextIdx = (currentIndex + 1).coerceAtMost(currentPassages.lastIndex)
        if (nextIdx != currentIndex || !mutableState.value.playing) {
            start(currentPassages, nextIdx, 0, currentDocumentTitle)
        }
    }

    fun previousPassage() {
        if (currentPassages.isEmpty()) return
        val prevIdx = (currentIndex - 1).coerceAtLeast(0)
        start(currentPassages, prevIdx, 0, currentDocumentTitle)
    }

    fun cycleSpeed(): Float {
        val speeds = ReadingSettings.TTS_SPEED_PRESETS
        val cur = currentSettings.ttsSpeed
        val next = speeds.firstOrNull { it > cur + 0.05f } ?: speeds.first()
        updateSettings(currentSettings.copy(ttsSpeed = next))
        return next
    }

    fun stop() {
        sessionToken++
        playbackJob?.cancel()
        playbackJob = null
        pausedFlow.value = false
        resumeCharOffset = 0
        activePlan = null
        audioSink.flushAndStop()
        neuralEngine.cancel()
        systemEngine.cancel()
        mutableState.update {
            TtsState(
                speed = currentSettings.ttsSpeed,
                narrationProfileId = currentSettings.ttsNarrationProfile,
            )
        }
        mediaSnapshotPublisher(TtsMediaSnapshot(active = false))
        scheduleIdleModelUnload()
    }

    fun onMemoryPressure(gpuOnly: Boolean = false) {
        if (mutableState.value.playing) return
        if (gpuOnly && !isGpuActiveOrLoaded()) return
        releaseIdleNeuralResources(cancelPausedJob = pausedFlow.value || playbackJob?.isActive == true)
    }

    fun shutdown() {
        stop()
        idleUnloadJob?.cancel()
        if (TtsPlaybackBridge.handler === this) {
            TtsPlaybackBridge.handler = null
        }
        systemEngine.unload()
        if (neuralEngine is NeuralSpeechEngine) {
            neuralEngine.shutdown()
        } else {
            neuralEngine.unload()
        }
        scope.cancel()
    }

    override fun onMediaTogglePlayPause(play: Boolean) {
        val playing = mutableState.value.playing
        if (play && !playing) {
            resumePlayback()
        } else if (!play && playing) {
            pausePlayback()
        }
    }

    override fun onMediaNextPassage() = nextPassage()

    override fun onMediaPreviousPassage() = previousPassage()

    override fun onMediaSetSpeed(speed: Float) {
        updateSettings(currentSettings.copy(ttsSpeed = speed.coerceIn(ReadingSettings.TTS_SPEED_RANGE)))
    }

    override fun onMediaStop() = stop()

    private fun pausePlayback() {
        pausedFlow.value = true
        if (activePlan?.engineKind == SpeechEngineKind.SYSTEM) {
            playbackJob?.cancel()
            playbackJob = null
            systemEngine.cancel()
        } else {
            audioSink.pause()
        }
        mutableState.update { it.copy(playing = false, preparing = false) }
        publishMediaSnapshot()
        scheduleIdleModelUnload()
    }

    private fun resumePlayback() {
        val current = mutableState.value
        if (!current.active || currentPassages.isEmpty()) return
        val thermal = thermalStatusProvider()
        if (thermal >= THERMAL_STATUS_CRITICAL) {
            mutableState.update {
                it.copy(
                    playing = false,
                    thermalNotice = "Device overheating — narration paused to cool down.",
                )
            }
            return
        }
        idleUnloadJob?.cancel()
        val canResumeActiveNeural =
            activePlan?.engineKind != SpeechEngineKind.SYSTEM &&
                playbackJob?.isActive == true &&
                neuralEngine.isReady
        if (canResumeActiveNeural) {
            pausedFlow.value = false
            audioSink.resume()
            mutableState.update { it.copy(playing = true, thermalNotice = null) }
            publishMediaSnapshot()
        } else {
            start(currentPassages, currentIndex, resumeCharOffset, currentDocumentTitle)
        }
    }

    private suspend fun runSession(
        token: Long,
        initialPlan: EnginePlan,
        passages: List<SourcePassage>,
        startIdx: Int,
        startCharOffset: Int,
        settings: ReadingSettings,
    ) {
        val profile = NarrationProfile.fromId(settings.ttsNarrationProfile)
        val thermal = thermalStatusProvider()
        var chosenPlan = initialPlan
        var thermalNotice: String? = null

        if (thermal >= THERMAL_STATUS_CRITICAL) {
            mutableState.update {
                if (token !=
                    sessionToken
                ) {
                    it
                } else {
                    it.copy(playing = false, thermalNotice = "Device overheating — narration paused to cool down.")
                }
            }
            publishMediaSnapshot()
            scheduleIdleModelUnload()
            return
        }
        if (thermal >= THERMAL_STATUS_SEVERE &&
            chosenPlan.variant == TtsModelVariant.KOKORO_82M_GPU
        ) {
            val phonon = modelStateProvider().installedModels[TtsModelVariant.PHONON_31M_CPU]
            if (phonon != null) {
                chosenPlan =
                    buildPlanForVariant(
                        phonon.variant,
                        phonon.filePath,
                        settings,
                        fallbackNotice = "Stepped down to Phonon-31M while device is warm.",
                    )
            }
            thermalNotice = "Device is warm — moderating narration pace."
        }

        if (chosenPlan.engineKind == SpeechEngineKind.SYSTEM || chosenPlan.variant == null || chosenPlan.modelPath == null) {
            runSystemSession(token, chosenPlan, passages, startIdx, startCharOffset, settings, profile, thermalNotice)
            return
        }

        val activeVariant = chosenPlan.variant
        val effectiveRate =
            (settings.ttsSpeed * profile.rateMultiplier)
                .coerceIn(MIN_EFFECTIVE_SPEECH_RATE, MAX_EFFECTIVE_SPEECH_RATE)
        try {
            neuralEngine.initialize(
                SpeechEngineConfig(
                    variant = activeVariant,
                    modelPath = chosenPlan.modelPath,
                    defaultVoiceId = chosenPlan.voiceId,
                    speakingRate = effectiveRate,
                    useGpu = activeVariant.requiresGpu,
                ),
            )
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (t: Throwable) {
            neuralEngine.unload()
            val fallbackPlan = resolveFallbackAfterNeuralFailure(activeVariant, t.message ?: "init failed", settings)
            activePlan = fallbackPlan
            mutableState.update {
                if (token != sessionToken) {
                    it
                } else {
                    it.copy(
                        preparing = false,
                        activeEngineId = fallbackPlan.engineKind.id,
                        activeEngineLabel = fallbackPlan.displayLabel,
                        activeVoiceId = fallbackPlan.voiceId,
                        activeVoiceLabel = fallbackPlan.voiceLabel,
                        fallbackNotice = fallbackPlan.fallbackNotice,
                    )
                }
            }
            publishMediaSnapshot()
            runSession(token, fallbackPlan, passages, currentIndex, startCharOffset, settings)
            return
        }

        if (token != sessionToken) return
        activePlan = chosenPlan
        mutableState.update {
            if (token != sessionToken) {
                it
            } else {
                it.copy(
                    preparing = false,
                    activeEngineId = chosenPlan.engineKind.id,
                    activeEngineLabel = chosenPlan.displayLabel,
                    activeVoiceId = chosenPlan.voiceId,
                    activeVoiceLabel = chosenPlan.voiceLabel,
                    fallbackNotice = chosenPlan.fallbackNotice,
                    thermalNotice = thermalNotice,
                )
            }
        }
        publishMediaSnapshot()

        val failureResult =
            streamNeuralPassages(
                token = token,
                plan = chosenPlan,
                variant = activeVariant,
                passages = passages,
                startIdx = startIdx,
                startCharOffset = startCharOffset,
                settings = settings,
                profile = profile,
            )

        if (token != sessionToken) return
        if (failureResult != null) {
            neuralEngine.unload()
            audioSink.flushAndStop()
            val resumeIdx = currentIndex.coerceIn(0, passages.lastIndex)
            val fallbackPlan =
                resolveFallbackAfterNeuralFailure(
                    failedVariant = activeVariant,
                    reason = failureResult.message ?: "synthesis failed",
                    settings = settings,
                )
            activePlan = fallbackPlan
            runSession(token, fallbackPlan, passages, resumeIdx, resumeCharOffset, settings)
            return
        }

        while (token == sessionToken && scope.isActive) {
            pausedFlow.first { !it }
            if (token != sessionToken) return
            audioSink.awaitDrain { token != sessionToken || pausedFlow.value || !scope.isActive }
            if (!pausedFlow.value) break
        }
        if (token != sessionToken) return
        completePlaybackSession(settings)
    }

    private suspend fun streamNeuralPassages(
        token: Long,
        plan: EnginePlan,
        variant: TtsModelVariant,
        passages: List<SourcePassage>,
        startIdx: Int,
        startCharOffset: Int,
        settings: ReadingSettings,
        profile: NarrationProfile,
    ): Throwable? =
        coroutineScope {
            // Bound buffered PCM ahead to at most 1 synthesized chunk to keep RAM flat on long sessions.
            val channel = Channel<DeliveryItem>(capacity = 1)
            var streamFailure: Throwable? = null

            val producer =
                launch {
                    try {
                        var synthesizedGpuChunks = 0
                        var prevChunkMidSentence = false
                        var bridgedNextStartOffset = 0
                        for (idx in startIdx until passages.size) {
                            if (token != sessionToken) break
                            pausedFlow.first { !it }
                            if (token != sessionToken) break

                            val thermal = thermalStatusProvider()
                            if (thermal >= THERMAL_STATUS_CRITICAL) {
                                mutableState.update {
                                    it.copy(
                                        playing = false,
                                        thermalNotice = "Device overheating — narration paused to cool down.",
                                    )
                                }
                                pausedFlow.value = true
                                audioSink.pause()
                                publishMediaSnapshot()
                                if (variant.requiresGpu) {
                                    scheduleIdleModelUnload()
                                }
                                pausedFlow.first { !it }
                            } else if (thermal >= THERMAL_STATUS_SEVERE) {
                                mutableState.update {
                                    it.copy(thermalNotice = "Device is warm — moderating narration pace.")
                                }
                            } else if (mutableState.value.thermalNotice != null) {
                                mutableState.update { it.copy(thermalNotice = null) }
                            }

                            val passage = passages[idx]
                            val nextPassage = passages.getOrNull(idx + 1)
                            val prevSection = passages.getOrNull(idx - 1)?.section
                            val offset = if (idx == startIdx) maxOf(startCharOffset, bridgedNextStartOffset) else bridgedNextStartOffset
                            bridgedNextStartOffset = 0
                            val batch =
                                prosodyPlanner.planPassageWithBridge(
                                    passage = passage,
                                    nextPassage = nextPassage,
                                    previousPassageSection = prevSection,
                                    engineKind = variant.engineKind,
                                    profile = profile,
                                    userSpeed = settings.ttsSpeed,
                                    startCharOffset = offset,
                                    capabilities =
                                        if (neuralEngine.kind == variant.engineKind) {
                                            neuralEngine.capabilities
                                        } else {
                                            SpeechEngineCapabilities.forKind(variant.engineKind)
                                        },
                                )
                            bridgedNextStartOffset = batch.nextPassageConsumedRawEnd
                            val chunks = batch.chunks
                            if (chunks.isEmpty()) continue
                            channel.send(DeliveryItem.PassageStart(idx, passage))
                            for (chunk in chunks) {
                                pausedFlow.first { !it }
                                if (token != sessionToken) break
                                if (variant.requiresGpu && synthesizedGpuChunks > 0 && audioSink.bufferedAheadMs() >= 900L) {
                                    // Yield brief Mali GPU breather only when AudioTrack has comfortable headroom ahead.
                                    val gpuDelayMs =
                                        if (thermalStatusProvider() >= THERMAL_STATUS_SEVERE) {
                                            THERMAL_GPU_COOLDOWN_MS
                                        } else {
                                            GPU_FRAME_BREATHER_MS
                                        }
                                    delay(gpuDelayMs)
                                    pausedFlow.first { !it }
                                    if (token != sessionToken) break
                                }
                                val request =
                                    SynthesisRequest(
                                        passageId = passage.id,
                                        rawText = passage.text,
                                        spokenText = chunk.spokenText,
                                        alignmentMapper = chunk.mapper,
                                        voiceId = plan.voiceId,
                                        locale = plan.voiceLocale,
                                        speakingRate = chunk.effectiveRate,
                                        profile = profile,
                                        leadSilenceMs = chunk.leadSilenceMs,
                                        trailSilenceMs = chunk.trailSilenceMs,
                                        isMidSentenceContinuation = prevChunkMidSentence,
                                        bridgeSplit = chunk.bridgeSplit,
                                    )
                                prevChunkMidSentence = ProsodyPlanner.endsWithoutTerminalOrClausePause(chunk.spokenText)
                                var accumulatedRawSec = 0f
                                val leadSec = if (chunk.leadSilenceMs > 0L) chunk.leadSilenceMs / 1000f else 0f
                                neuralEngine.synthesizeStream(request).collect { synthChunk ->
                                    if (token != sessionToken) return@collect
                                    if (variant.requiresGpu) synthesizedGpuChunks++
                                    val streamBaseSec =
                                        inferStreamAudioBaseSec(
                                            chunkIndex = synthChunk.chunkIndex,
                                            timings = synthChunk.wordTimings,
                                            accumulatedRawSec = accumulatedRawSec,
                                            leadSec = leadSec,
                                        )
                                    val rate =
                                        if (synthChunk.sampleRateHz >
                                            0
                                        ) {
                                            synthChunk.sampleRateHz
                                        } else {
                                            NeuralSpeechEngine.DEFAULT_SAMPLE_RATE_HZ
                                        }
                                    val chunkSec = synthChunk.samples.size.toFloat() / rate.toFloat()
                                    accumulatedRawSec += chunkSec
                                    channel.send(
                                        DeliveryItem.AudioChunkItem(
                                            passageIndex = idx,
                                            passage = passage,
                                            chunk = chunk,
                                            synthesized = synthChunk,
                                            streamAudioBaseSec = streamBaseSec,
                                        ),
                                    )
                                }
                            }
                        }
                    } catch (cancelled: CancellationException) {
                        throw cancelled
                    } catch (t: Throwable) {
                        streamFailure = t
                    } finally {
                        channel.close()
                    }
                }

            var lastMarkedPassageId: String? = null
            for (item in channel) {
                if (token != sessionToken) break
                pausedFlow.first { !it }
                if (token != sessionToken) break
                when (item) {
                    is DeliveryItem.PassageStart -> {
                        if (item.index == startIdx) {
                            currentIndex = item.index
                            mutableState.update { cur ->
                                if (token != sessionToken) {
                                    cur
                                } else {
                                    cur.copy(
                                        passageId = item.passage.id,
                                        passageOrdinal = item.passage.ordinal,
                                        activeWordStartChar = null,
                                        activeWordEndChar = null,
                                    )
                                }
                            }
                            publishMediaSnapshot()
                        }
                    }
                    is DeliveryItem.AudioChunkItem -> {
                        val effectivePassageId =
                            item.synthesized.wordTimings
                                .lastOrNull()
                                ?.passageId ?: item.passage.id
                        if (item.passage.id != lastMarkedPassageId) {
                            lastMarkedPassageId = item.passage.id
                            audioSink.markPassageStart(item.passage.id, item.passage.ordinal)
                        }
                        if (effectivePassageId != lastMarkedPassageId) {
                            lastMarkedPassageId = effectivePassageId
                        }
                        val synth = item.synthesized
                        val ok =
                            audioSink.writeChunk(
                                samples = synth.samples,
                                sampleRateHz = synth.sampleRateHz,
                                wordTimings = synth.wordTimings,
                                streamAudioBaseSec = item.streamAudioBaseSec,
                            )
                        if (!ok) {
                            streamFailure = IllegalStateException("Audio output stream failed during playback.")
                            producer.cancel()
                            break
                        }
                    }
                }
            }
            producer.join()
            streamFailure
        }

    private suspend fun runSystemSession(
        token: Long,
        plan: EnginePlan,
        passages: List<SourcePassage>,
        startIdx: Int,
        startCharOffset: Int,
        settings: ReadingSettings,
        profile: NarrationProfile,
        thermalNotice: String?,
    ) {
        try {
            systemEngine.initialize(
                SpeechEngineConfig(
                    variant = null,
                    speakingRate =
                        (settings.ttsSpeed * profile.rateMultiplier)
                            .coerceIn(MIN_EFFECTIVE_SPEECH_RATE, MAX_EFFECTIVE_SPEECH_RATE),
                ),
            )
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (t: Throwable) {
            mutableState.update {
                if (token != sessionToken) {
                    it
                } else {
                    it.copy(
                        playing = false,
                        error = t.message ?: "Text-to-speech unavailable on this device.",
                    )
                }
            }
            publishMediaSnapshot()
            return
        }

        if (token != sessionToken) return
        activePlan = plan
        mutableState.update {
            if (token != sessionToken) {
                it
            } else {
                it.copy(
                    activeEngineId = SpeechEngineKind.SYSTEM.id,
                    activeEngineLabel = SpeechEngineKind.SYSTEM.displayName,
                    activeVoiceId = plan.voiceId,
                    fallbackNotice = plan.fallbackNotice,
                    thermalNotice = thermalNotice,
                )
            }
        }
        publishMediaSnapshot()

        for (idx in startIdx until passages.size) {
            if (token != sessionToken) return
            val passage = passages[idx]
            currentIndex = idx
            val offset = if (idx == startIdx) startCharOffset else 0
            if (idx != startIdx) resumeCharOffset = 0
            mutableState.update {
                it.copy(
                    passageId = passage.id,
                    passageOrdinal = passage.ordinal,
                    activeWordStartChar = null,
                    activeWordEndChar = null,
                )
            }
            publishMediaSnapshot()

            val prevSection = passages.getOrNull(idx - 1)?.section
            val chunks =
                prosodyPlanner.planPassage(
                    passage = passage,
                    previousPassageSection = prevSection,
                    engineKind = SpeechEngineKind.SYSTEM,
                    profile = profile,
                    userSpeed = settings.ttsSpeed,
                    startCharOffset = offset,
                    capabilities = systemEngine.capabilities,
                )
            for (chunk in chunks) {
                if (token != sessionToken) return
                val done = CompletableDeferred<String?>()
                val utteranceId = "entangle-sys-$token-$idx-${chunk.chunkIndex}"
                systemEngine.directListener =
                    object : DirectSpeechEngine.DirectListener {
                        override fun onRange(
                            passageId: String,
                            originalStartChar: Int,
                            originalEndChar: Int,
                        ) {
                            if (token != sessionToken) return
                            resumeCharOffset = originalStartChar.coerceAtLeast(0)
                            mutableState.update { cur ->
                                if (!cur.active) {
                                    cur
                                } else {
                                    cur.copy(
                                        passageId = passageId,
                                        activeWordStartChar = originalStartChar,
                                        activeWordEndChar = originalEndChar,
                                    )
                                }
                            }
                        }

                        override fun onDone(utteranceId: String) {
                            done.complete(null)
                        }

                        override fun onError(message: String) {
                            done.complete(message)
                        }
                    }
                systemEngine.speakDirect(
                    request =
                        SynthesisRequest(
                            passageId = passage.id,
                            rawText = passage.text,
                            spokenText = chunk.spokenText,
                            alignmentMapper = chunk.mapper,
                            voiceId = plan.voiceId,
                            locale = plan.voiceLocale,
                            speakingRate = chunk.effectiveRate,
                            profile = profile,
                        ),
                    utteranceId = utteranceId,
                )
                val err = done.await()
                if (err != null) {
                    mutableState.update {
                        if (token != sessionToken) it else it.copy(playing = false, error = err)
                    }
                    publishMediaSnapshot()
                    return
                }
                if (chunk.trailSilenceMs > 0L) {
                    delay(chunk.trailSilenceMs)
                }
            }
        }

        if (token != sessionToken) return
        completePlaybackSession(settings)
    }

    private fun completePlaybackSession(settings: ReadingSettings) {
        pausedFlow.value = false
        resumeCharOffset = 0
        mutableState.update {
            TtsState(
                active = false,
                playing = false,
                speed = settings.ttsSpeed,
                narrationProfileId = settings.ttsNarrationProfile,
            )
        }
        mediaSnapshotPublisher(TtsMediaSnapshot(active = false))
        scheduleIdleModelUnload()
    }

    private fun resolveEnginePlan(): EnginePlan {
        val state = modelStateProvider()
        val installed = state.installedModels
        val gpuSupported = state.gpuProbe?.supported != false
        val phonon = installed[TtsModelVariant.PHONON_31M_CPU]
        val kokoroGpu = installed[TtsModelVariant.KOKORO_82M_GPU]?.takeIf { gpuSupported }
        val kokoroCpu = installed[TtsModelVariant.KOKORO_82M_CPU]?.takeIf { currentSettings.ttsAllowKokoroCpuAdvanced }

        return when (currentSettings.ttsEnginePreference) {
            SpeechEngineKind.SYSTEM.id -> systemPlan()
            SpeechEngineKind.PHONON_31M.id ->
                if (phonon != null) {
                    buildPlanForVariant(phonon.variant, phonon.filePath, currentSettings)
                } else {
                    systemPlan("Phonon voice pack isn't downloaded — using System voice.")
                }
            SpeechEngineKind.KOKORO_82M.id ->
                when {
                    kokoroGpu != null -> buildPlanForVariant(kokoroGpu.variant, kokoroGpu.filePath, currentSettings)
                    // Never silently activate Kokoro CPU when GPU fails; require explicit Advanced opt-in.
                    kokoroCpu != null -> buildPlanForVariant(kokoroCpu.variant, kokoroCpu.filePath, currentSettings)
                    phonon != null ->
                        buildPlanForVariant(
                            phonon.variant,
                            phonon.filePath,
                            currentSettings,
                            if (installed[TtsModelVariant.KOKORO_82M_GPU] == null) {
                                "Kokoro voice pack isn't downloaded — using Phonon."
                            } else {
                                "Using Phonon while Kokoro hardware acceleration is unavailable."
                            },
                        )
                    else -> systemPlan("Kokoro isn't downloaded — using System voice.")
                }
            else ->
                when {
                    kokoroGpu != null -> buildPlanForVariant(kokoroGpu.variant, kokoroGpu.filePath, currentSettings)
                    phonon != null -> buildPlanForVariant(phonon.variant, phonon.filePath, currentSettings)
                    kokoroCpu != null -> buildPlanForVariant(kokoroCpu.variant, kokoroCpu.filePath, currentSettings)
                    else -> systemPlan()
                }
        }
    }

    private fun resolveFallbackAfterNeuralFailure(
        failedVariant: TtsModelVariant,
        reason: String,
        settings: ReadingSettings,
    ): EnginePlan {
        val installed = modelStateProvider().installedModels
        val phonon = installed[TtsModelVariant.PHONON_31M_CPU]
        if (failedVariant == TtsModelVariant.KOKORO_82M_GPU && phonon != null) {
            return buildPlanForVariant(
                variant = phonon.variant,
                modelPath = phonon.filePath,
                settings = settings,
                fallbackNotice = "Switched to Phonon while Kokoro hardware acceleration is unavailable.",
            )
        }
        return systemPlan("${failedVariant.productName} unavailable — using System voice.")
    }

    private fun buildPlanForVariant(
        variant: TtsModelVariant,
        modelPath: String,
        settings: ReadingSettings,
        fallbackNotice: String? = null,
    ): EnginePlan {
        val installed = modelStateProvider().installedModels[variant]
        val desiredVoice =
            when (variant.engineKind) {
                SpeechEngineKind.KOKORO_82M -> settings.ttsKokoroVoiceId
                SpeechEngineKind.PHONON_31M -> settings.ttsPhononVoiceId
                SpeechEngineKind.SYSTEM -> variant.defaultVoiceId
            }.ifBlank { variant.defaultVoiceId }
        val resolvedVoice =
            if (installed != null && installed.availableVoices.isNotEmpty() && installed.availableVoices.none { it.id == desiredVoice }) {
                installed.availableVoices.firstOrNull { it.id == variant.defaultVoiceId }?.id ?: installed.availableVoices.first().id
            } else {
                desiredVoice
            }
        val voiceLocale =
            resolveVoiceLocale(
                voiceId = resolvedVoice,
                availableVoices = installed?.availableVoices.orEmpty(),
            )
        val voiceLabel =
            installed?.availableVoices?.firstOrNull { it.id == resolvedVoice }?.displayName
                ?: NeuralSpeechEngine.formatVoiceName(
                    resolvedVoice,
                    "",
                    voiceLocale,
                )
        return EnginePlan(
            engineKind = variant.engineKind,
            variant = variant,
            modelPath = modelPath,
            voiceId = resolvedVoice,
            voiceLocale = voiceLocale,
            voiceLabel = voiceLabel,
            displayLabel = variant.engineKind.displayName,
            fallbackNotice = fallbackNotice,
        )
    }

    private fun systemPlan(notice: String? = null): EnginePlan =
        EnginePlan(
            engineKind = SpeechEngineKind.SYSTEM,
            variant = null,
            modelPath = null,
            voiceId = null,
            voiceLocale = "en-US",
            voiceLabel = "System Default",
            displayLabel = SpeechEngineKind.SYSTEM.displayName,
            fallbackNotice = notice,
        )

    private fun publishMediaSnapshot() {
        val snap = mutableState.value
        val label =
            listOfNotNull(
                snap.activeVoiceLabel.takeIf { it.isNotBlank() },
                snap.totalPassages.takeIf { it > 0 }?.let { "Passage ${snap.passageOrdinal + 1} of $it" }
                    ?: "Passage ${snap.passageOrdinal + 1}",
            ).joinToString(" · ")
        mediaSnapshotPublisher(
            TtsMediaSnapshot(
                active = snap.active,
                playing = snap.playing,
                bookTitle = snap.documentTitle.ifBlank { "Entangle" },
                passageLabel = label,
                passageOrdinal = snap.passageOrdinal,
                totalPassages = snap.totalPassages,
                speed = snap.speed,
                engineLabel = snap.activeEngineLabel,
            ),
        )
    }

    private fun isGpuActiveOrLoaded(): Boolean = neuralEngine.usesGpu || activePlan?.variant?.requiresGpu == true

    private fun releaseIdleNeuralResources(cancelPausedJob: Boolean) {
        if (mutableState.value.playing) return
        idleUnloadJob?.cancel()
        if (cancelPausedJob && playbackJob != null) {
            val pausedWordOffset = mutableState.value.activeWordStartChar
            if (pausedWordOffset != null) {
                resumeCharOffset = pausedWordOffset.coerceAtLeast(0)
            }
            sessionToken++
            playbackJob?.cancel()
            playbackJob = null
            audioSink.flushAndStop()
        }
        neuralEngine.cancel()
        neuralEngine.unload()
    }

    private fun scheduleIdleModelUnload() {
        idleUnloadJob?.cancel()
        if (idleUnloadDelayMs <= 0L) return
        val delayMs =
            if (idleUnloadDelayMs != DEFAULT_IDLE_UNLOAD_MS) {
                idleUnloadDelayMs
            } else if (isGpuActiveOrLoaded()) {
                DEFAULT_GPU_IDLE_UNLOAD_MS
            } else {
                DEFAULT_IDLE_UNLOAD_MS
            }
        idleUnloadJob =
            scope.launch {
                delay(delayMs)
                if (!mutableState.value.playing) {
                    releaseIdleNeuralResources(cancelPausedJob = pausedFlow.value || playbackJob?.isActive == true)
                }
            }
    }

    companion object {
        private const val DEFAULT_IDLE_UNLOAD_MS = 60_000L
        private const val DEFAULT_GPU_IDLE_UNLOAD_MS = 15_000L
        private const val GPU_FRAME_BREATHER_MS = 32L
        private const val THERMAL_GPU_COOLDOWN_MS = 180L
        private const val THERMAL_STATUS_SEVERE = 3
        private const val THERMAL_STATUS_CRITICAL = 4
        private const val DEFAULT_PREVIEW_SAMPLE =
            "The patient received 5 mg of water solution, H₂O, in 2026 under Dr. Ellis's care."

        internal fun inferStreamAudioBaseSec(
            chunkIndex: Int,
            timings: List<dev.entangle.app.tts.SpokenWordTiming>,
            accumulatedRawSec: Float,
            leadSec: Float,
        ): Float {
            if (chunkIndex <= 0 || timings.isEmpty() || accumulatedRawSec <= 0.05f) {
                return 0f
            }
            val earliest = timings.minOf { it.startSec }
            // MediaPipe stream timestamps may be cumulative from stream start (>= ~80% of prior audio)
            // or chunk-local (starting near 0). Only subtract prior audio duration when clearly cumulative.
            return if (earliest >= (accumulatedRawSec - leadSec) * 0.8f) {
                (accumulatedRawSec - leadSec).coerceAtLeast(0f)
            } else {
                0f
            }
        }

        private fun defaultThermalStatusProvider(context: Context): () -> Int {
            val pm = context.applicationContext.getSystemService(PowerManager::class.java)
            return {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q && pm != null) {
                    runCatching { pm.currentThermalStatus }.getOrDefault(0)
                } else {
                    0
                }
            }
        }
    }
}
