package dev.entangle.app.tts

import dev.entangle.app.data.EntangleTtsController
import dev.entangle.app.domain.ReadingSettings
import dev.entangle.app.domain.SourcePassage
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

class EntangleTtsControllerTest {
    private class FakeNeuralEngine(
        var failOnVariant: TtsModelVariant? = null,
    ) : SpeechEngine {
        val initializedVariants = mutableListOf<TtsModelVariant>()
        val spokenTexts = mutableListOf<String>()
        val spokenRequests = mutableListOf<SynthesisRequest>()
        var unloadCount = 0

        override var kind: SpeechEngineKind = SpeechEngineKind.PHONON_31M
        override var isReady: Boolean = false
        override var usesGpu: Boolean = false

        override suspend fun initialize(config: SpeechEngineConfig) {
            val variant = requireNotNull(config.variant)
            initializedVariants += variant
            if (failOnVariant == variant) {
                throw NeuralEngineUnavailableException("Simulated failure on ${variant.id}")
            }
            kind = variant.engineKind
            usesGpu = config.useGpu
            isReady = true
        }

        override suspend fun listVoices(): List<SpeechVoice> = emptyList()

        override fun synthesizeStream(request: SynthesisRequest): Flow<SynthesizedAudioChunk> =
            flow {
                spokenTexts += request.spokenText
                spokenRequests += request
                val word = request.spokenText.substringBefore(' ').ifBlank { request.spokenText }
                val timing =
                    request.alignmentMapper.mapWordTimestamp(
                        word = word,
                        passageId = request.passageId,
                        spokenStartChar = 0,
                        spokenEndChar = word.length,
                        startSec = 0.05f,
                        endSec = 0.25f,
                    )
                emit(
                    SynthesizedAudioChunk(
                        samples = FloatArray(1200) { 0.1f },
                        sampleRateHz = 24_000,
                        chunkIndex = 0,
                        isFinal = true,
                        wordTimings = listOf(timing),
                    ),
                )
            }

        override fun cancel() = Unit

        override fun unload() {
            if (isReady) {
                isReady = false
                usesGpu = false
                unloadCount++
            }
        }
    }

    private class FakeDirectSystemEngine : DirectSpeechEngine {
        val spokenRequests = mutableListOf<SynthesisRequest>()
        override val kind: SpeechEngineKind = SpeechEngineKind.SYSTEM
        override var isReady: Boolean = false
        override var directListener: DirectSpeechEngine.DirectListener? = null

        override suspend fun initialize(config: SpeechEngineConfig) {
            isReady = true
        }

        override suspend fun listVoices(): List<SpeechVoice> = emptyList()

        override fun speakDirect(
            request: SynthesisRequest,
            utteranceId: String,
        ) {
            spokenRequests += request
            directListener?.onDone(utteranceId)
        }

        override fun synthesizeStream(request: SynthesisRequest): Flow<SynthesizedAudioChunk> = emptyFlow()

        override fun cancel() = Unit

        override fun unload() {
            isReady = false
        }
    }

    private class FakeAudioSink : StreamingAudioSink {
        val writtenChunks = mutableListOf<FloatArray>()
        val activatedPassages = mutableListOf<Pair<String, Int>>()
        var drainGate: CompletableDeferred<Unit>? = null
        var flushed = 0
        var paused = false
        override var onWordTimingCallback: ((SpokenWordTiming?) -> Unit)? = null
        override var onPassageActivatedCallback: ((String, Int) -> Unit)? = null
        override var onFocusPauseRequestedCallback: (() -> Unit)? = null

        override fun prepare(rateHz: Int): Boolean = true

        override fun markPassageStart(
            passageId: String,
            passageOrdinal: Int,
        ) {
            activatedPassages += passageId to passageOrdinal
        }

        override fun writeChunk(
            samples: FloatArray,
            sampleRateHz: Int,
            wordTimings: List<SpokenWordTiming>,
            streamAudioBaseSec: Float,
        ): Boolean {
            writtenChunks += samples
            wordTimings.firstOrNull()?.let { onWordTimingCallback?.invoke(it) }
            return true
        }

        override fun writeSilence(durationMs: Long) = Unit

        override suspend fun awaitDrain(isCancelled: () -> Boolean) {
            drainGate?.await()
        }

        override fun pause() {
            paused = true
        }

        override fun resume() {
            paused = false
        }

        override fun flushAndStop() {
            flushed++
            onWordTimingCallback?.invoke(null)
        }
    }

    private fun samplePassages() =
        listOf(
            SourcePassage("p1", "doc1", "Book", "e1", "Ch 1", 1, 0, "First passage text.", null, null, "epub", "1"),
            SourcePassage("p2", "doc1", "Book", "e1", "Ch 1", 2, 1, "Second passage text.", null, null, "epub", "1"),
        )

    private fun installed(variant: TtsModelVariant) =
        InstalledTtsModel(
            variant = variant,
            filePath = "/tmp/${variant.fileName}",
            fileSizeBytes = variant.sizeBytes,
            sha256Hex = variant.sha256Hex,
            licenseName = "Apache-2.0",
            installedAtEpochMs = 1L,
            gpuVerified = true,
        )

    @Test
    fun kokoroGpuFailureFallsBackToPhononOrSystemAndNeverSilentlyActivatesKokoroCpu() =
        runBlocking {
            val neural = FakeNeuralEngine(failOnVariant = TtsModelVariant.KOKORO_82M_GPU)
            val system = FakeDirectSystemEngine()
            val sink = FakeAudioSink()
            val modelState =
                TtsModelManagerState(
                    installedModels =
                        mapOf(
                            TtsModelVariant.KOKORO_82M_GPU to installed(TtsModelVariant.KOKORO_82M_GPU),
                            TtsModelVariant.KOKORO_82M_CPU to installed(TtsModelVariant.KOKORO_82M_CPU),
                            TtsModelVariant.PHONON_31M_CPU to installed(TtsModelVariant.PHONON_31M_CPU),
                        ),
                )
            val controller =
                EntangleTtsController(
                    modelStateProvider = { modelState },
                    neuralEngine = neural,
                    systemEngine = system,
                    audioSink = sink,
                    prosodyPlanner = ProsodyPlanner(),
                    thermalStatusProvider = { 0 },
                    mediaSnapshotPublisher = {},
                    scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined),
                    idleUnloadDelayMs = 40L,
                )

            controller.updateSettings(
                ReadingSettings(ttsEnginePreference = SpeechEngineKind.KOKORO_82M.id, ttsAllowKokoroCpuAdvanced = false),
            )
            controller.start(samplePassages(), 0, documentTitle = "Test Book")
            delay(80L)

            assertTrue(neural.initializedVariants.contains(TtsModelVariant.KOKORO_82M_GPU))
            assertTrue(neural.initializedVariants.contains(TtsModelVariant.PHONON_31M_CPU))
            assertFalse(neural.initializedVariants.contains(TtsModelVariant.KOKORO_82M_CPU))
            assertEquals(2, sink.writtenChunks.size)
            // Idle unload should free neural weights after completion + delay.
            delay(80L)
            assertTrue(neural.unloadCount >= 1)
            controller.shutdown()
        }

    @Test
    fun kokoroGpuFailureWithoutPhononFallsBackToSystemTtsInsteadOfCpuKokoro() =
        runBlocking {
            val neural = FakeNeuralEngine(failOnVariant = TtsModelVariant.KOKORO_82M_GPU)
            val system = FakeDirectSystemEngine()
            val sink = FakeAudioSink()
            val modelState =
                TtsModelManagerState(
                    installedModels =
                        mapOf(
                            TtsModelVariant.KOKORO_82M_GPU to installed(TtsModelVariant.KOKORO_82M_GPU),
                            TtsModelVariant.KOKORO_82M_CPU to installed(TtsModelVariant.KOKORO_82M_CPU),
                        ),
                )
            val controller =
                EntangleTtsController(
                    modelStateProvider = { modelState },
                    neuralEngine = neural,
                    systemEngine = system,
                    audioSink = sink,
                    prosodyPlanner = ProsodyPlanner(),
                    thermalStatusProvider = { 0 },
                    mediaSnapshotPublisher = {},
                    scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined),
                    idleUnloadDelayMs = 20L,
                )

            controller.updateSettings(
                ReadingSettings(ttsEnginePreference = SpeechEngineKind.KOKORO_82M.id, ttsAllowKokoroCpuAdvanced = false),
            )
            controller.start(samplePassages(), 0, documentTitle = "Test Book")
            repeat(30) {
                if (system.spokenRequests.size >= 2) return@repeat
                delay(25L)
            }

            assertFalse(neural.initializedVariants.contains(TtsModelVariant.KOKORO_82M_CPU))
            assertEquals(2, system.spokenRequests.size)
            controller.shutdown()
        }

    @Test
    fun thermalCriticalStatusPausesPlaybackAndMemoryPressureUnloadsIdleModel() =
        runBlocking {
            var thermal = 0
            val neural = FakeNeuralEngine()
            val system = FakeDirectSystemEngine()
            val sink = FakeAudioSink()
            val modelState =
                TtsModelManagerState(
                    installedModels = mapOf(TtsModelVariant.PHONON_31M_CPU to installed(TtsModelVariant.PHONON_31M_CPU)),
                )
            val controller =
                EntangleTtsController(
                    modelStateProvider = { modelState },
                    neuralEngine = neural,
                    systemEngine = system,
                    audioSink = sink,
                    prosodyPlanner = ProsodyPlanner(),
                    thermalStatusProvider = { thermal },
                    mediaSnapshotPublisher = {},
                    scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined),
                    idleUnloadDelayMs = 10_000L,
                )

            controller.updateSettings(ReadingSettings(ttsEnginePreference = SpeechEngineKind.PHONON_31M.id))
            neural.initialize(SpeechEngineConfig(TtsModelVariant.PHONON_31M_CPU, "/tmp/p", useGpu = false))
            assertTrue(neural.isReady)
            controller.onMemoryPressure()
            assertFalse(neural.isReady)

            thermal = 4 // THERMAL_STATUS_CRITICAL
            controller.start(samplePassages(), 0)
            delay(50L)
            assertFalse(controller.state.value.playing)
            assertNotNull(controller.state.value.thermalNotice)
            controller.shutdown()
        }

    @Test
    fun streamAudioBaseSecInfersChunkLocalVsCumulativeTimestamps() {
        val sampleTiming = SpokenWordTiming("word", "p1", 0, 4, 2.40f, 2.75f)
        assertEquals(
            2.30f,
            EntangleTtsController.inferStreamAudioBaseSec(
                chunkIndex = 1,
                timings = listOf(sampleTiming),
                accumulatedRawSec = 2.50f,
                leadSec = 0.20f,
            ),
            0.01f,
        )
        val localTiming = SpokenWordTiming("word", "p1", 0, 4, 0.05f, 0.35f)
        assertEquals(
            0f,
            EntangleTtsController.inferStreamAudioBaseSec(
                chunkIndex = 1,
                timings = listOf(localTiming),
                accumulatedRawSec = 2.50f,
                leadSec = 0.20f,
            ),
            0.01f,
        )
    }

    @Test
    fun speakerActivationCallbackTracksPassageTransitionsAndActiveVoiceLabel() =
        runBlocking {
            val neural = FakeNeuralEngine()
            val system = FakeDirectSystemEngine()
            val sink = FakeAudioSink().apply { drainGate = CompletableDeferred() }
            val modelState =
                TtsModelManagerState(
                    installedModels = mapOf(TtsModelVariant.PHONON_31M_CPU to installed(TtsModelVariant.PHONON_31M_CPU)),
                )
            val controller =
                EntangleTtsController(
                    modelStateProvider = { modelState },
                    neuralEngine = neural,
                    systemEngine = system,
                    audioSink = sink,
                    prosodyPlanner = ProsodyPlanner(),
                    thermalStatusProvider = { 0 },
                    mediaSnapshotPublisher = {},
                    scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined),
                    idleUnloadDelayMs = 5_000L,
                )

            val seenStates = mutableListOf<dev.entangle.app.domain.TtsState>()
            val collector = launch { controller.state.collect { seenStates += it } }
            try {
                controller.updateSettings(ReadingSettings(ttsEnginePreference = SpeechEngineKind.PHONON_31M.id))
                controller.start(samplePassages(), 0, documentTitle = "Atomic Habits")
                delay(40L)

                assertTrue(sink.activatedPassages.contains("p1" to 0))
                assertTrue(sink.activatedPassages.contains("p2" to 1))
                assertTrue(seenStates.any { it.activeVoiceLabel.contains("Freya") })

                sink.onPassageActivatedCallback?.invoke("p2", 1)
                assertEquals("p2", controller.state.value.passageId)
                assertEquals(1, controller.state.value.passageOrdinal)

                sink.drainGate?.complete(Unit)
                controller.nextPassage()
                delay(40L)
                assertEquals(null, controller.state.value.error)
            } finally {
                sink.drainGate?.complete(Unit)
                collector.cancel()
                controller.shutdown()
            }
        }

    @Test
    fun pauseImmediatelyStopsAudioSinkSyncsSnapshotAndResumesCleanly() =
        runBlocking {
            val neural = FakeNeuralEngine()
            val system = FakeDirectSystemEngine()
            val sink = FakeAudioSink().apply { drainGate = CompletableDeferred() }
            val snapshots = mutableListOf<TtsMediaSnapshot>()
            val modelState =
                TtsModelManagerState(
                    installedModels = mapOf(TtsModelVariant.PHONON_31M_CPU to installed(TtsModelVariant.PHONON_31M_CPU)),
                )
            val controller =
                EntangleTtsController(
                    modelStateProvider = { modelState },
                    neuralEngine = neural,
                    systemEngine = system,
                    audioSink = sink,
                    prosodyPlanner = ProsodyPlanner(),
                    thermalStatusProvider = { 0 },
                    mediaSnapshotPublisher = { snapshots += it },
                    scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined),
                    idleUnloadDelayMs = 5_000L,
                )

            try {
                controller.updateSettings(ReadingSettings(ttsEnginePreference = SpeechEngineKind.PHONON_31M.id))
                controller.start(samplePassages(), 0, documentTitle = "Atomic Habits")
                delay(40L)

                assertTrue(controller.state.value.playing)
                controller.togglePlayPause()
                assertFalse(controller.state.value.playing)
                assertTrue(sink.paused)
                assertTrue(snapshots.any { it.active && !it.playing })

                controller.togglePlayPause()
                assertTrue(controller.state.value.playing)
                assertFalse(sink.paused)
                assertTrue(snapshots.last().playing)
            } finally {
                sink.drainGate?.complete(Unit)
                controller.shutdown()
            }
        }

    @Test
    fun pauseIdleUnloadReleasesGpuAndResumesFromSavedWordOffset() =
        runBlocking {
            val neural = FakeNeuralEngine()
            val system = FakeDirectSystemEngine()
            val sink = FakeAudioSink().apply { drainGate = CompletableDeferred() }
            val modelState =
                TtsModelManagerState(
                    installedModels = mapOf(TtsModelVariant.KOKORO_82M_GPU to installed(TtsModelVariant.KOKORO_82M_GPU)),
                )
            val controller =
                EntangleTtsController(
                    modelStateProvider = { modelState },
                    neuralEngine = neural,
                    systemEngine = system,
                    audioSink = sink,
                    prosodyPlanner = ProsodyPlanner(),
                    thermalStatusProvider = { 0 },
                    mediaSnapshotPublisher = {},
                    scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined),
                    idleUnloadDelayMs = 60L,
                )

            val multiSentence =
                listOf(
                    SourcePassage(
                        id = "p1",
                        documentId = "d1",
                        documentTitle = "Doc",
                        editionId = "e1",
                        section = "Sec",
                        pageNumber = 1,
                        ordinal = 0,
                        text = "First sentence ends here. Second sentence resumes cleanly.",
                        startOffset = 0,
                        endOffset = 58,
                        extractionMethod = "test",
                        processingVersion = "1",
                    ),
                )

            try {
                controller.updateSettings(ReadingSettings(ttsEnginePreference = SpeechEngineKind.KOKORO_82M.id))
                controller.start(multiSentence, 0, documentTitle = "Doc")
                delay(40L)
                // Simulate word cursor reaching "Second" before pause.
                val secondIdx = multiSentence[0].text.indexOf("Second")
                sink.onWordTimingCallback?.invoke(
                    SpokenWordTiming("Second", "p1", secondIdx, secondIdx + 6, 1.5f, 1.9f),
                )
                assertTrue(neural.isReady)
                assertTrue(neural.usesGpu)

                controller.togglePlayPause()
                assertFalse(controller.state.value.playing)
                assertTrue(controller.state.value.active)
                val flushesBeforeIdle = sink.flushed

                delay(120L)
                assertFalse(neural.isReady)
                assertEquals(1, neural.unloadCount)
                assertTrue(sink.flushed > flushesBeforeIdle)
                assertTrue(controller.state.value.active)
                assertEquals(secondIdx, controller.state.value.activeWordStartChar)

                neural.spokenTexts.clear()
                controller.togglePlayPause()
                delay(40L)
                assertTrue(controller.state.value.playing)
                assertTrue(neural.isReady)
                assertEquals(2, neural.initializedVariants.size)
            } finally {
                sink.drainGate?.complete(Unit)
                controller.shutdown()
            }
        }

    @Test
    fun gpuMemoryTrimUnloadsOnlyIdleOrPausedGpuAndLeavesActivePlaybackAndCpuIntact() =
        runBlocking {
            val neural = FakeNeuralEngine()
            val system = FakeDirectSystemEngine()
            val sink = FakeAudioSink().apply { drainGate = CompletableDeferred() }
            val modelState =
                TtsModelManagerState(
                    installedModels =
                        mapOf(
                            TtsModelVariant.PHONON_31M_CPU to installed(TtsModelVariant.PHONON_31M_CPU),
                            TtsModelVariant.KOKORO_82M_GPU to installed(TtsModelVariant.KOKORO_82M_GPU),
                        ),
                )
            val controller =
                EntangleTtsController(
                    modelStateProvider = { modelState },
                    neuralEngine = neural,
                    systemEngine = system,
                    audioSink = sink,
                    prosodyPlanner = ProsodyPlanner(),
                    thermalStatusProvider = { 0 },
                    mediaSnapshotPublisher = {},
                    scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined),
                    idleUnloadDelayMs = 10_000L,
                )

            try {
                // Active GPU playback continues undisturbed when background GPU trim arrives.
                controller.updateSettings(ReadingSettings(ttsEnginePreference = SpeechEngineKind.KOKORO_82M.id))
                controller.start(samplePassages(), 0, documentTitle = "Doc")
                delay(40L)
                assertTrue(controller.state.value.playing)
                controller.onMemoryPressure(gpuOnly = true)
                assertTrue(neural.isReady)

                // Pausing allows immediate gpuOnly release while leaving saved active state intact.
                controller.togglePlayPause()
                controller.onMemoryPressure(gpuOnly = true)
                assertFalse(neural.isReady)
                assertTrue(controller.state.value.active)
                assertFalse(controller.state.value.playing)

                // Switching engine preference to System while paused or CPU Phonon ignores gpuOnly trim.
                controller.updateSettings(ReadingSettings(ttsEnginePreference = SpeechEngineKind.PHONON_31M.id))
                controller.start(samplePassages(), 0, documentTitle = "Doc")
                delay(40L)
                controller.togglePlayPause()
                assertTrue(neural.isReady)
                assertFalse(neural.usesGpu)
                controller.onMemoryPressure(gpuOnly = true)
                assertTrue(neural.isReady)

                // Switching away from Phonon to System while paused immediately unloads Phonon.
                controller.updateSettings(ReadingSettings(ttsEnginePreference = SpeechEngineKind.SYSTEM.id))
                assertFalse(neural.isReady)
            } finally {
                sink.drainGate?.complete(Unit)
                controller.shutdown()
            }
        }

    @Test
    fun controllerBridgesMidSentencePassagesAndTransitionsOrdinalOnSpokenWord() =
        runBlocking {
            val neural = FakeNeuralEngine()
            val system = FakeDirectSystemEngine()
            val sink = FakeAudioSink().apply { drainGate = CompletableDeferred() }
            val modelState =
                TtsModelManagerState(
                    installedModels = mapOf(TtsModelVariant.KOKORO_82M_GPU to installed(TtsModelVariant.KOKORO_82M_GPU)),
                )
            val controller =
                EntangleTtsController(
                    modelStateProvider = { modelState },
                    neuralEngine = neural,
                    systemEngine = system,
                    audioSink = sink,
                    prosodyPlanner = ProsodyPlanner(),
                    thermalStatusProvider = { 0 },
                    mediaSnapshotPublisher = {},
                    scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined),
                    idleUnloadDelayMs = 10_000L,
                )
            val passages =
                listOf(
                    SourcePassage(
                        id = "p1",
                        documentId = "doc",
                        documentTitle = "Doc",
                        editionId = "e1",
                        section = "Sec 1",
                        pageNumber = 1,
                        ordinal = 0,
                        text = "I discovered that I had",
                        startOffset = 0,
                        endOffset = 23,
                        extractionMethod = "test",
                        processingVersion = "1",
                    ),
                    SourcePassage(
                        id = "p2",
                        documentId = "doc",
                        documentTitle = "Doc",
                        editionId = "e1",
                        section = "Sec 1",
                        pageNumber = 1,
                        ordinal = 1,
                        text = "lost my ability to smell. As a test, she smiled.",
                        startOffset = 24,
                        endOffset = 72,
                        extractionMethod = "test",
                        processingVersion = "1",
                    ),
                )

            try {
                controller.updateSettings(ReadingSettings(ttsEnginePreference = SpeechEngineKind.KOKORO_82M.id))
                controller.start(passages, 0, documentTitle = "Doc")
                delay(40L)

                assertEquals(
                    listOf(
                        "I discovered that I had lost my ability to smell.",
                        "As a test, she smiled.",
                    ),
                    neural.spokenTexts,
                )

                // Word timing from bridged p2 tail switches passageId & passageOrdinal cleanly.
                sink.onWordTimingCallback?.invoke(
                    SpokenWordTiming("lost", "p2", 0, 4, 1.0f, 1.3f),
                )
                assertEquals("p2", controller.state.value.passageId)
                assertEquals(1, controller.state.value.passageOrdinal)
                assertEquals(0, controller.state.value.activeWordStartChar)
            } finally {
                sink.drainGate?.complete(Unit)
                controller.shutdown()
            }
        }

    @Test
    fun kokoroLocalePropagatesForUsAndUkVoicesAndUpdatesCleanlyAcrossVoiceSwitches() =
        runBlocking {
            val neural = FakeNeuralEngine()
            val system = FakeDirectSystemEngine()
            val sink = FakeAudioSink()
            val modelState =
                TtsModelManagerState(
                    installedModels =
                        mapOf(
                            TtsModelVariant.KOKORO_82M_GPU to
                                installed(TtsModelVariant.KOKORO_82M_GPU).copy(
                                    availableVoices =
                                        listOf(
                                            SpeechVoice("am_adam", "Adam (US)", "en-us", SpeechEngineKind.KOKORO_82M),
                                            SpeechVoice("am_michael", "Michael (US)", "en-US", SpeechEngineKind.KOKORO_82M),
                                            SpeechVoice("bf_emma", "Emma (UK)", "en-gb", SpeechEngineKind.KOKORO_82M),
                                            SpeechVoice("bm_fable", "Fable (UK)", "en-GB", SpeechEngineKind.KOKORO_82M),
                                        ),
                                ),
                        ),
                )
            val controller =
                EntangleTtsController(
                    modelStateProvider = { modelState },
                    neuralEngine = neural,
                    systemEngine = system,
                    audioSink = sink,
                    prosodyPlanner = ProsodyPlanner(),
                    thermalStatusProvider = { 0 },
                    mediaSnapshotPublisher = {},
                    scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined),
                    idleUnloadDelayMs = 10_000L,
                )
            val passage = listOf(samplePassages().first())

            suspend fun synthesizeAndCapture(voiceId: String): Pair<String?, String?> {
                neural.spokenRequests.clear()
                controller.updateSettings(
                    ReadingSettings(
                        ttsEnginePreference = SpeechEngineKind.KOKORO_82M.id,
                        ttsKokoroVoiceId = voiceId,
                    ),
                )
                controller.start(passage, 0, documentTitle = "Test Book")
                repeat(40) {
                    if (neural.spokenRequests.isNotEmpty() && !controller.state.value.active) return@repeat
                    delay(20L)
                }
                val req = neural.spokenRequests.last()
                return req.voiceId to req.locale
            }

            try {
                // Verify each required voice propagates its canonical locale cleanly.
                assertEquals("am_adam" to "en-US", synthesizeAndCapture("am_adam"))
                assertEquals("bf_emma" to "en-GB", synthesizeAndCapture("bf_emma"))
                assertEquals("am_michael" to "en-US", synthesizeAndCapture("am_michael"))
                assertEquals("bm_fable" to "en-GB", synthesizeAndCapture("bm_fable"))
                assertEquals("am_adam" to "en-US", synthesizeAndCapture("am_adam"))

                // Also verify live voice switch while playing does not retain prior voice's locale.
                sink.drainGate = CompletableDeferred()
                neural.spokenRequests.clear()
                controller.updateSettings(
                    ReadingSettings(
                        ttsEnginePreference = SpeechEngineKind.KOKORO_82M.id,
                        ttsKokoroVoiceId = "bf_emma",
                    ),
                )
                controller.start(samplePassages(), 0, documentTitle = "Test Book")
                repeat(30) {
                    if (neural.spokenRequests.isNotEmpty()) return@repeat
                    delay(20L)
                }
                assertEquals("bf_emma" to "en-GB", neural.spokenRequests.last().let { it.voiceId to it.locale })

                // Pause playback, switch voice from bf_emma (en-GB) to am_adam (en-US), then resume.
                controller.togglePlayPause()
                assertFalse(controller.state.value.playing)
                neural.spokenRequests.clear()
                controller.updateSettings(
                    ReadingSettings(
                        ttsEnginePreference = SpeechEngineKind.KOKORO_82M.id,
                        ttsKokoroVoiceId = "am_adam",
                    ),
                )
                assertEquals("am_adam", controller.state.value.activeVoiceId)
                controller.togglePlayPause()
                repeat(30) {
                    if (neural.spokenRequests.isNotEmpty()) return@repeat
                    delay(20L)
                }
                assertEquals("am_adam" to "en-US", neural.spokenRequests.last().let { it.voiceId to it.locale })
            } finally {
                sink.drainGate?.complete(Unit)
                controller.shutdown()
            }
        }

    @Test
    fun neuralEngineBuildSynthesisOptionsDerivesLocaleFromCatalogAndVoicePrefixWithoutStaleState() {
        val catalog =
            listOf(
                SpeechVoice("am_adam", "Adam (US)", "en-us", SpeechEngineKind.KOKORO_82M),
                SpeechVoice("am_michael", "Michael (US)", "en-US", SpeechEngineKind.KOKORO_82M),
                SpeechVoice("bf_emma", "Emma (UK)", "en-gb", SpeechEngineKind.KOKORO_82M),
                SpeechVoice("bm_fable", "Fable (UK)", "en-GB", SpeechEngineKind.KOKORO_82M),
            )
        val mapper = TextAlignmentMapper.identity("Hello world.")

        fun opts(
            voiceId: String,
            staleLocale: String? = null,
            voices: List<SpeechVoice> = catalog,
        ) = NeuralSpeechEngine.buildSynthesisOptions(
            SynthesisRequest(
                passageId = "p1",
                rawText = "Hello world.",
                spokenText = "Hello world.",
                alignmentMapper = mapper,
                voiceId = voiceId,
                locale = staleLocale,
            ),
            availableVoices = voices,
        )

        assertEquals("en-US", opts("am_adam").locale)
        assertEquals("en-US", opts("am_michael").locale)
        assertEquals("en-GB", opts("bf_emma").locale)
        assertEquals("en-GB", opts("bm_fable").locale)
        // Stale US locale passed on UK voice (and vice-versa) must not leak into SynthesisOptions.
        assertEquals("en-GB", opts("bf_emma", staleLocale = "en-US").locale)
        assertEquals("en-US", opts("am_adam", staleLocale = "en-GB").locale)
        // Even with empty catalog fallback, prefix resolution handles UK/US cleanly.
        assertEquals("en-GB", opts("bm_fable", voices = emptyList()).locale)
        assertEquals("en-US", opts("am_adam", voices = emptyList()).locale)
    }
}
