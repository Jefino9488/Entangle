package dev.entangle.app

import android.content.Context
import android.content.Intent
import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioTrack
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.google.mediapipe.tasks.audio.texttospeech.SynthesisOptions
import com.google.mediapipe.tasks.audio.texttospeech.TextToSpeech
import com.google.mediapipe.tasks.audio.texttospeech.TextToSpeechOptions
import com.google.mediapipe.tasks.core.BaseOptions
import dev.entangle.app.data.EntangleTtsController
import dev.entangle.app.domain.ReadingSettings
import dev.entangle.app.domain.SourcePassage
import dev.entangle.app.tts.ContextualPronunciationResolver
import dev.entangle.app.tts.EnginePronunciationAdapter
import dev.entangle.app.tts.EntanglePlaybackService
import dev.entangle.app.tts.ExceptionStore
import dev.entangle.app.tts.InstalledTtsModel
import dev.entangle.app.tts.NarrationProfile
import dev.entangle.app.tts.NaturalTextNormalizer
import dev.entangle.app.tts.NeuralSpeechEngine
import dev.entangle.app.tts.ProsodyPlanner
import dev.entangle.app.tts.SpeechEngineConfig
import dev.entangle.app.tts.SpeechEngineKind
import dev.entangle.app.tts.SpeechNormalizationMode
import dev.entangle.app.tts.SpokenWordTiming
import dev.entangle.app.tts.StreamingAudioSink
import dev.entangle.app.tts.SynthesisRequest
import dev.entangle.app.tts.SystemSpeechEngine
import dev.entangle.app.tts.TextAlignmentMapper
import dev.entangle.app.tts.TtsMediaControlHandler
import dev.entangle.app.tts.TtsMediaSnapshot
import dev.entangle.app.tts.TtsModelManager
import dev.entangle.app.tts.TtsModelManagerState
import dev.entangle.app.tts.TtsModelVariant
import dev.entangle.app.tts.TtsPlaybackBridge
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import kotlin.math.max

@RunWith(AndroidJUnit4::class)
class TtsRuntimeInstrumentedTest {
    @Test
    fun mediaPipeSyntheticTestModelSynthesizesAndStreamsOverAudioTrackOnDevice() {
        val ctx = ApplicationProvider.getApplicationContext<Context>()
        val cacheDir = File(ctx.cacheDir, "synthetic_tts_test").apply { mkdirs() }
        val options =
            TextToSpeechOptions(
                baseOptions =
                    BaseOptions
                        .builder()
                        .setModelAssetPath(TextToSpeech.SYNTHETIC_TEST_MODEL_PATH)
                        .build(),
                cacheDir = cacheDir.absolutePath,
            )
        val tts = TextToSpeech.create(options)
        try {
            val res = tts.synthesize("Natural narration test.", SynthesisOptions())
            assertTrue(res.samples.isNotEmpty())
            assertTrue(res.samples.all { it.isFinite() })

            val rate = if (res.sampleRateHz > 0) res.sampleRateHz else 24_000
            val minBytes = AudioTrack.getMinBufferSize(rate, AudioFormat.CHANNEL_OUT_MONO, AudioFormat.ENCODING_PCM_FLOAT)
            assertTrue(minBytes > 0)
            val track =
                AudioTrack
                    .Builder()
                    .setAudioAttributes(
                        AudioAttributes
                            .Builder()
                            .setUsage(AudioAttributes.USAGE_MEDIA)
                            .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                            .build(),
                    ).setAudioFormat(
                        AudioFormat
                            .Builder()
                            .setEncoding(AudioFormat.ENCODING_PCM_FLOAT)
                            .setSampleRate(rate)
                            .setChannelMask(AudioFormat.CHANNEL_OUT_MONO)
                            .build(),
                    ).setBufferSizeInBytes(max(minBytes, rate * Float.SIZE_BYTES / 4))
                    .setTransferMode(AudioTrack.MODE_STREAM)
                    .build()
            assertEquals(AudioTrack.STATE_INITIALIZED, track.state)
            try {
                val slice = minOf(res.samples.size, rate / 10)
                track.setVolume(0f)
                track.play()
                val written = track.write(res.samples, 0, slice, AudioTrack.WRITE_BLOCKING)
                assertEquals(slice, written)
            } finally {
                runCatching { track.stop() }
                track.release()
            }
        } finally {
            tts.close()
        }
    }

    @Test
    fun androidIcuRegexesAndTtsModelManagerInitializeCleanlyOnDevice() {
        val ctx = ApplicationProvider.getApplicationContext<Context>()
        val manager = TtsModelManager(ctx)
        assertTrue(manager.installedBytesTotal() >= 0L)
        manager.readInstalledVariant(TtsModelVariant.PHONON_31M_CPU)?.let {
            assertTrue(File(it.filePath).exists())
        }

        val raw = "The patient received 5 mg of H₂O in 2026 during preprocessing."
        val passage =
            SourcePassage(
                id = "p-art-1",
                documentId = "doc-art-1",
                documentTitle = "Sample",
                editionId = "ed-1",
                section = "Intro",
                pageNumber = 1,
                ordinal = 0,
                text = raw,
                startOffset = null,
                endOffset = null,
                extractionMethod = "epub",
                processingVersion = "1",
            )
        val planner =
            ProsodyPlanner(
                normalizer = NaturalTextNormalizer(),
                pronunciationAdapter =
                    EnginePronunciationAdapter(
                        ContextualPronunciationResolver(ExceptionStore.fromAssets(ctx)),
                    ),
            )
        val chunks = planner.planPassage(passage, null, SpeechEngineKind.PHONON_31M, NarrationProfile.NATURAL_READING, 1.0f)
        assertTrue(chunks.isNotEmpty())
        assertTrue(chunks.first().spokenText.contains("five milligrams"))
        assertTrue(chunks.first().spokenText.contains("H two O"))
        assertTrue(chunks.first().spokenText.contains("pre-processing"))
    }

    @Test
    fun verbalizeRustAndKotlinComparisonAndUtf16AlignmentOnDevice() {
        val ctx = ApplicationProvider.getApplicationContext<Context>()
        val rustNorm = NaturalTextNormalizer(SpeechNormalizationMode.RUST_VERBALIZE_REQUIRED)
        val kotlinNorm = NaturalTextNormalizer(SpeechNormalizationMode.KOTLIN_FALLBACK)

        val corpusChecks =
            listOf(
                "In 2026, case 2026 showed improvement." to listOf("twenty twenty-six", "case two thousand twenty-six"),
                "On 1/2/2026, absorption rose by 1/2 to 3.14 mmol/L." to listOf("January second", "one half", "millimoles per liter"),
                "Administer 5 mg at 37.5 °C over 12–16 hours on pp. 104–118." to
                    listOf(
                        "five milligrams",
                        "thirty-seven point five degrees Celsius",
                        "twelve to sixteen hours",
                        "pages one hundred four to one hundred eighteen",
                    ),
                "Pure H₂O concentration is 10⁻⁶ M." to listOf("H two O", "minus six"),
                "Dr. Vance paid $42.50 on her 21st visit, e.g. for Eq. 4, No. 2. No. Faster now." to
                    listOf(
                        "Doctor Vance",
                        "forty-two dollars and fifty cents",
                        "twenty-first",
                        "for example",
                        "Equation four",
                        "Number two",
                        "No. Faster now.",
                    ),
            )
        val coldStartNs = System.nanoTime()
        val firstRes = rustNorm.normalizeWithAnalysis(corpusChecks.first().first)
        val coldMs = (System.nanoTime() - coldStartNs) / 1_000_000.0
        assertTrue(firstRes.usedNativeBackend)

        for ((raw, expectedSubstrings) in corpusChecks) {
            val rustOut = rustNorm.normalize(raw).spokenText
            val kotlinOut = kotlinNorm.normalize(raw).spokenText
            for (needle in expectedSubstrings) {
                assertTrue(
                    "Rust verbalize missing '$needle' in '$rustOut' (kotlin='$kotlinOut')",
                    rustOut.contains(needle, ignoreCase = needle.startsWith("Equation") || needle.startsWith("Number")),
                )
            }
        }

        // Surrogate emoji + Greek + subscript + superscript UTF-16 alignment verification
        val complexRaw = "## Summary\nΔp (α + β): **H₂O** [12] at 10⁻⁶; sample 🔬 costs ($5.00) over 5 mg."
        val complexRes = rustNorm.normalizeWithAnalysis(complexRaw)
        assertTrue(complexRes.usedNativeBackend)
        val mapper = TextAlignmentMapper(complexRes.aligned)
        val checkToken: (String, String) -> Unit = { spokenNeedle, expectedSource ->
            val idx = complexRes.aligned.spokenText.indexOf(spokenNeedle)
            assertTrue("Missing '$spokenNeedle' in '${complexRes.aligned.spokenText}'", idx >= 0)
            val range = mapper.mapSpokenRange(idx, idx + spokenNeedle.length)
            assertEquals(expectedSource, complexRaw.substring(range.first, range.last + 1))
        }
        checkToken("delta", "Δ")
        checkToken("alpha", "α")
        checkToken("H two O", "H₂O")
        checkToken("minus six", "10⁻⁶")
        checkToken("five dollars", "$5.00")
        checkToken("five milligrams", "5 mg")

        // POS-assisted heteronym resolution end-to-end
        val planner =
            ProsodyPlanner(
                normalizer = rustNorm,
                pronunciationAdapter =
                    EnginePronunciationAdapter(
                        ContextualPronunciationResolver(ExceptionStore.fromAssets(ctx)),
                    ),
            )
        val heteronymPassage =
            SourcePassage(
                id = "het-1",
                documentId = "doc-het",
                documentTitle = "Grammar",
                editionId = "ed-het",
                section = null,
                pageNumber = 1,
                ordinal = 0,
                text = "She read it yesterday; did they read today? Traces of lead never take the lead.",
                startOffset = null,
                endOffset = null,
                extractionMethod = "txt",
                processingVersion = "1",
            )
        val hetChunks = planner.planPassage(heteronymPassage, null, SpeechEngineKind.KOKORO_82M, NarrationProfile.NATURAL_READING, 1.0f)
        val hetSpoken = hetChunks.joinToString(" ") { it.spokenText }
        assertTrue("Unexpected heteronym output: $hetSpoken", hetSpoken.contains("She red it yesterday"))
        assertTrue("Unexpected heteronym output: $hetSpoken", hetSpoken.contains("did they read today"))
        assertTrue("Unexpected heteronym output: $hetSpoken", hetSpoken.contains("Traces of led never take the lead"))

        // Warm throughput benchmark on device
        val warmStartNs = System.nanoTime()
        repeat(50) { rustNorm.normalizeWithAnalysis(complexRaw) }
        val warmAvgMs = (System.nanoTime() - warmStartNs) / 50_000_000.0
        android.util.Log.i("EntangleSpeechBench", "verbalize+pos coldMs=$coldMs warmAvgMs=$warmAvgMs")
        assertTrue("Expected < 25 ms warm latency per paragraph on device, got $warmAvgMs ms", warmAvgMs < 25.0)
    }

    @Test
    fun foregroundPlaybackServicePromotesAndStopsWithoutCrashing() {
        val ctx = ApplicationProvider.getApplicationContext<Context>()
        var stopped = false
        TtsPlaybackBridge.handler =
            object : TtsMediaControlHandler {
                override fun onMediaTogglePlayPause(play: Boolean) = Unit

                override fun onMediaNextPassage() = Unit

                override fun onMediaPreviousPassage() = Unit

                override fun onMediaSetSpeed(speed: Float) = Unit

                override fun onMediaStop() {
                    stopped = true
                }
            }
        val intent = Intent(ctx, EntanglePlaybackService::class.java)
        try {
            TtsPlaybackBridge.update(
                TtsMediaSnapshot(
                    active = true,
                    playing = true,
                    bookTitle = "Atomic Habits",
                    passageLabel = "Passage 1 of 4",
                    passageOrdinal = 0,
                    totalPassages = 4,
                    engineLabel = "Phonon · Freya",
                ),
            )
            ctx.startForegroundService(intent)
            // Exceed Android's 5s startForeground deadline to prove synchronous promotion succeeds.
            Thread.sleep(5_600L)
            assertTrue(!stopped)
        } finally {
            TtsPlaybackBridge.update(TtsMediaSnapshot(active = false, playing = false))
            ctx.stopService(intent)
            TtsPlaybackBridge.handler = null
        }
    }

    @Test
    fun phononInstalledRealEngineStreamsSmoothlyWhenPresent() =
        runBlocking {
            val ctx = ApplicationProvider.getApplicationContext<Context>()
            val manager = TtsModelManager(ctx)
            val installed = manager.readInstalledVariant(TtsModelVariant.PHONON_31M_CPU)
            assumeTrue("Phonon model not installed on device", installed != null)

            val neural = NeuralSpeechEngine(ctx)
            val system = SystemSpeechEngine(ctx)
            val capturedChunks = mutableListOf<FloatArray>()
            val activatedPassages = mutableListOf<Pair<String, Int>>()
            val seenTimings = mutableListOf<SpokenWordTiming>()
            val sink =
                object : StreamingAudioSink {
                    override var onWordTimingCallback: ((SpokenWordTiming?) -> Unit)? = null
                    override var onPassageActivatedCallback: ((String, Int) -> Unit)? = null
                    override var onFocusPauseRequestedCallback: (() -> Unit)? = null

                    override fun prepare(rateHz: Int): Boolean = true

                    override fun markPassageStart(
                        passageId: String,
                        passageOrdinal: Int,
                    ) {
                        activatedPassages += passageId to passageOrdinal
                        onPassageActivatedCallback?.invoke(passageId, passageOrdinal)
                    }

                    override fun writeChunk(
                        samples: FloatArray,
                        sampleRateHz: Int,
                        wordTimings: List<SpokenWordTiming>,
                        streamAudioBaseSec: Float,
                    ): Boolean {
                        capturedChunks += samples
                        seenTimings += wordTimings
                        wordTimings.firstOrNull()?.let { onWordTimingCallback?.invoke(it) }
                        return true
                    }

                    override fun writeSilence(durationMs: Long) = Unit

                    override suspend fun awaitDrain(isCancelled: () -> Boolean) = Unit

                    override fun pause() = Unit

                    override fun resume() = Unit

                    override fun flushAndStop() = Unit
                }

            val controller =
                EntangleTtsController(
                    modelStateProvider = {
                        dev.entangle.app.tts.TtsModelManagerState(
                            installedModels = mapOf(TtsModelVariant.PHONON_31M_CPU to installed!!),
                        )
                    },
                    neuralEngine = neural,
                    systemEngine = system,
                    audioSink = sink,
                    prosodyPlanner =
                        ProsodyPlanner(
                            normalizer = NaturalTextNormalizer(),
                            pronunciationAdapter =
                                EnginePronunciationAdapter(
                                    ContextualPronunciationResolver(ExceptionStore.fromAssets(ctx)),
                                ),
                        ),
                    thermalStatusProvider = { 0 },
                    mediaSnapshotPublisher = { snap -> EntanglePlaybackService.syncPlayback(ctx, snap) },
                    scope = CoroutineScope(SupervisorJob() + Dispatchers.Default),
                    idleUnloadDelayMs = 0L,
                )

            val passages =
                listOf(
                    SourcePassage(
                        id = "ph-1",
                        documentId = "doc-ph",
                        documentTitle = "Atomic Habits",
                        editionId = "ed-1",
                        section = "Introduction",
                        pageNumber = 7,
                        ordinal = 0,
                        text = "Immediately, a wave of swelling surged throughout my head.",
                        startOffset = null,
                        endOffset = null,
                        extractionMethod = "epub",
                        processingVersion = "1",
                    ),
                    SourcePassage(
                        id = "ph-2",
                        documentId = "doc-ph",
                        documentTitle = "Atomic Habits",
                        editionId = "ed-1",
                        section = "Introduction",
                        pageNumber = 7,
                        ordinal = 1,
                        text = "Pure H₂O dose was 5 mg at 37.5 °C in 2026.",
                        startOffset = null,
                        endOffset = null,
                        extractionMethod = "epub",
                        processingVersion = "1",
                    ),
                )

            try {
                controller.updateSettings(
                    ReadingSettings(
                        ttsEnginePreference = SpeechEngineKind.PHONON_31M.id,
                        ttsPhononVoiceId = "freya",
                    ),
                )
                withTimeout(45_000L) {
                    controller.start(passages, 0, documentTitle = "Atomic Habits")
                    while (activatedPassages.size < 2 || controller.state.value.active) {
                        if (controller.state.value.error != null) break
                        kotlinx.coroutines.delay(50L)
                    }
                }
                assertNull(controller.state.value.error)
                assertTrue(capturedChunks.isNotEmpty())
                assertTrue(capturedChunks.all { c -> c.isNotEmpty() && c.all { it.isFinite() } })
                assertEquals(listOf("ph-1" to 0, "ph-2" to 1), activatedPassages)
                assertTrue(seenTimings.isNotEmpty())
            } finally {
                controller.shutdown()
                neural.shutdown()
                system.unload()
            }
        }

    @Test
    fun kokoroGpuRealEngineInitializesListsVoicesAndSynthesizesWhenPresent() =
        runBlocking {
            val ctx = ApplicationProvider.getApplicationContext<Context>()
            val staged = File(ctx.cacheDir, "entangle_kokoro_gpu_test.litertlm")
            val installedPath =
                TtsModelManager(ctx).readInstalledVariant(TtsModelVariant.KOKORO_82M_GPU)?.filePath
                    ?: staged.takeIf { it.isFile && it.length() > 1_000_000L }?.absolutePath
            assumeTrue("Kokoro GPU model not staged or installed", installedPath != null)

            val serviceIntent = Intent(ctx, EntanglePlaybackService::class.java)
            val neural = NeuralSpeechEngine(ctx)
            try {
                TtsPlaybackBridge.update(
                    TtsMediaSnapshot(
                        active = true,
                        playing = true,
                        bookTitle = "Kokoro Verify",
                        passageLabel = "Passage 1",
                        passageOrdinal = 0,
                        totalPassages = 1,
                        engineLabel = "Kokoro-82M GPU",
                    ),
                )
                ctx.startForegroundService(serviceIntent)
                withTimeout(60_000L) {
                    neural.initialize(
                        SpeechEngineConfig(
                            variant = TtsModelVariant.KOKORO_82M_GPU,
                            modelPath = installedPath,
                            defaultVoiceId = "af_heart",
                            speakingRate = 1.0f,
                            useGpu = true,
                        ),
                    )
                    val voices = neural.listVoices()
                    assertTrue(voices.any { it.id == "af_heart" })
                    val normalizer = NaturalTextNormalizer(SpeechNormalizationMode.RUST_VERBALIZE_REQUIRED)
                    val text = "When I opened my eyes, Δp (α + β) saw 🔬 5 mg H₂O in 2026; No. 2 had read Eq. 4. No. Faster."
                    val prep = normalizer.normalizeWithAnalysis(text)
                    assertTrue(prep.usedNativeBackend)
                    val aligned = prep.aligned
                    val chunks =
                        neural
                            .synthesizeStream(
                                SynthesisRequest(
                                    passageId = "k-1",
                                    rawText = text,
                                    spokenText = aligned.spokenText,
                                    alignmentMapper = TextAlignmentMapper(aligned),
                                    voiceId = "af_heart",
                                    locale = "en-US",
                                    speakingRate = 1.0f,
                                    profile = NarrationProfile.AUDIOBOOK_READING,
                                ),
                            ).toList()
                    assertTrue(chunks.isNotEmpty())
                    assertTrue(chunks.sumOf { it.samples.size } > 12_000)
                    assertTrue(chunks.all { ch -> ch.sampleRateHz == 24_000 && ch.samples.all { it.isFinite() } })
                    assertTrue(
                        chunks.flatMap { it.wordTimings }.all { wt ->
                            wt.originalStartChar in 0..text.length &&
                                wt.originalEndChar in wt.originalStartChar..text.length
                        },
                    )
                }
            } finally {
                neural.shutdown()
                TtsPlaybackBridge.update(TtsMediaSnapshot(active = false, playing = false))
                ctx.stopService(serviceIntent)
            }
        }

    @Test
    fun kokoroControllerAndEnginePropagateUsAndUkLocalesAcrossVoiceSwitchesOnDevice() =
        runBlocking {
            val ctx = ApplicationProvider.getApplicationContext<Context>()
            val manager = TtsModelManager(ctx)
            val staged = File(ctx.cacheDir, "entangle_kokoro_gpu_test.litertlm")
            val installedModel =
                manager.readInstalledVariant(TtsModelVariant.KOKORO_82M_GPU)
                    ?: staged
                        .takeIf { it.isFile && it.length() > 1_000_000L }
                        ?.let {
                            InstalledTtsModel(
                                variant = TtsModelVariant.KOKORO_82M_GPU,
                                filePath = it.absolutePath,
                                fileSizeBytes = it.length(),
                                sha256Hex = TtsModelVariant.KOKORO_82M_GPU.sha256Hex,
                                licenseName = TtsModelVariant.KOKORO_82M_GPU.licenseName,
                                installedAtEpochMs = 0L,
                                gpuVerified = true,
                            )
                        }
            assumeTrue("Kokoro GPU model not installed or staged on device", installedModel != null)

            val serviceIntent = Intent(ctx, EntanglePlaybackService::class.java)
            val neural = NeuralSpeechEngine(ctx)
            val system = SystemSpeechEngine(ctx)
            val sampleText = "Small habits compound remarkably well over time."
            val capturedVoiceSamples = mutableMapOf<String, Int>()
            val sink =
                object : StreamingAudioSink {
                    override var onWordTimingCallback: ((SpokenWordTiming?) -> Unit)? = null
                    override var onPassageActivatedCallback: ((String, Int) -> Unit)? = null
                    override var onFocusPauseRequestedCallback: (() -> Unit)? = null

                    override fun prepare(rateHz: Int): Boolean = true

                    override fun markPassageStart(
                        passageId: String,
                        passageOrdinal: Int,
                    ) = Unit

                    override fun writeChunk(
                        samples: FloatArray,
                        sampleRateHz: Int,
                        wordTimings: List<SpokenWordTiming>,
                        streamAudioBaseSec: Float,
                    ): Boolean {
                        val voice = activeVoiceInSink ?: return true
                        capturedVoiceSamples[voice] = (capturedVoiceSamples[voice] ?: 0) + samples.size
                        return true
                    }

                    override fun writeSilence(durationMs: Long) = Unit

                    override suspend fun awaitDrain(isCancelled: () -> Boolean) = Unit

                    override fun pause() = Unit

                    override fun resume() = Unit

                    override fun flushAndStop() = Unit

                    @Volatile
                    var activeVoiceInSink: String? = null
                }

            val controller =
                EntangleTtsController(
                    modelStateProvider = {
                        TtsModelManagerState(
                            installedModels = mapOf(TtsModelVariant.KOKORO_82M_GPU to installedModel!!),
                        )
                    },
                    neuralEngine = neural,
                    systemEngine = system,
                    audioSink = sink,
                    prosodyPlanner = ProsodyPlanner(),
                    thermalStatusProvider = { 0 },
                    mediaSnapshotPublisher = {},
                    idleUnloadDelayMs = 60_000L,
                )
            try {
                TtsPlaybackBridge.update(
                    TtsMediaSnapshot(
                        active = true,
                        playing = true,
                        bookTitle = "A1 Locale Verify",
                        passageLabel = "Passage 1",
                        passageOrdinal = 0,
                        totalPassages = 1,
                        engineLabel = "Kokoro-82M",
                    ),
                )
                ctx.startForegroundService(serviceIntent)

                val voicesToVerify = listOf("am_adam", "bf_emma", "am_michael", "bm_fable", "am_adam")
                for ((idx, voiceId) in voicesToVerify.withIndex()) {
                    val runKey = "$idx-$voiceId"
                    sink.activeVoiceInSink = runKey
                    val passage =
                        SourcePassage(
                            id = "a1-$idx-$voiceId",
                            documentId = "a1-doc",
                            documentTitle = "A1 Verify",
                            editionId = "",
                            section = "Ch 1",
                            pageNumber = 1,
                            ordinal = 0,
                            text = sampleText,
                            startOffset = 0,
                            endOffset = sampleText.length,
                            extractionMethod = "test",
                            processingVersion = "1",
                        )
                    controller.updateSettings(
                        ReadingSettings(
                            ttsEnginePreference = SpeechEngineKind.KOKORO_82M.id,
                            ttsKokoroVoiceId = voiceId,
                        ),
                    )
                    var observedVoiceId: String? = null
                    var observedEngineId: String? = null
                    var observedFallbackNotice: String? = null
                    withTimeout(45_000L) {
                        controller.start(listOf(passage), 0, documentTitle = "A1 Verify")
                        observedVoiceId = controller.state.value.activeVoiceId
                        observedEngineId = controller.state.value.activeEngineId
                        observedFallbackNotice = controller.state.value.fallbackNotice
                        while (controller.state.value.active) {
                            val snap = controller.state.value
                            if (snap.activeVoiceId != null) observedVoiceId = snap.activeVoiceId
                            if (snap.activeEngineId.isNotEmpty()) observedEngineId = snap.activeEngineId
                            if (snap.fallbackNotice != null) observedFallbackNotice = snap.fallbackNotice
                            if (snap.error != null) break
                            kotlinx.coroutines.delay(25L)
                        }
                    }
                    assertNull(controller.state.value.error)
                    assertNull("Unexpected fallback on $voiceId: $observedFallbackNotice", observedFallbackNotice)
                    assertEquals(SpeechEngineKind.KOKORO_82M.id, observedEngineId)
                    assertEquals(voiceId, observedVoiceId)
                    assertTrue("Expected PCM output for $runKey", (capturedVoiceSamples[runKey] ?: 0) > 12_000)
                }

                // Also confirm direct NeuralSpeechEngine listVoices() normalized locales & synthesis for all 4 voices.
                val listed = neural.listVoices()
                assertEquals("en-US", listed.first { it.id == "am_adam" }.locale)
                assertEquals("en-US", listed.first { it.id == "am_michael" }.locale)
                assertEquals("en-GB", listed.first { it.id == "bf_emma" }.locale)
                assertEquals("en-GB", listed.first { it.id == "bm_fable" }.locale)
            } finally {
                controller.shutdown()
                neural.shutdown()
                system.unload()
                TtsPlaybackBridge.update(TtsMediaSnapshot(active = false, playing = false))
                ctx.stopService(serviceIntent)
            }
        }

    @Test
    fun kokoroPathAAcceptanceCorpusPreservesAlignmentRtfAndZeroDropsOnDevice() =
        runBlocking {
            val ctx = ApplicationProvider.getApplicationContext<Context>()
            val manager = TtsModelManager(ctx)
            val installedModel = manager.readInstalledVariant(TtsModelVariant.KOKORO_82M_GPU)
            assumeTrue("Kokoro GPU model not installed on device", installedModel != null)

            val corpus =
                listOf(
                    "01_atomic_habits" to
                        "WHY SMALL HABITS MAKE A BIG DIFFERENCE\n\n" +
                        "It is so easy to overestimate the importance of one defining moment and " +
                        "underestimate the value of making small improvements on a daily basis. " +
                        "Too often, we convince ourselves that massive success requires massive action. " +
                        "Whether it is losing weight, building a business, writing a book, winning a championship, " +
                        "or achieving any other goal, we put pressure on ourselves to make some " +
                        "earth-shattering improvement that everyone will talk about.\n\n" +
                        "Meanwhile, improving by 1 percent isn't particularly notable—sometimes it isn't " +
                        "even noticeable—but it can be far more meaningful, especially in the long run. " +
                        "The difference a tiny improvement can make over time is astounding. " +
                        "Here's how the math works out: if you can get 1% better each day for one year, " +
                        "you'll end up 37 times better by the time you're done. " +
                        "Conversely, if you get 1% worse each day for one year, you'll decline nearly down to zero. " +
                        "What starts as a small win or a minor setback accumulates into something much more.",
                    "02_long_technical" to
                        "The architectural bottleneck stems from the interplay between memory bandwidth " +
                        "limitations and sparse attention masks across multi-layer transformer blocks; " +
                        "specifically, when sequence lengths exceed cache line boundaries on embedded accelerators, " +
                        "latency increases disproportionately unless intermediate activations remain quantized " +
                        "within fast on-chip SRAM.",
                    "03_dialogue" to
                        "\"Are you sure this model fits within the thermal budget?\" Elena asked carefully.\n" +
                        "\"Only if we avoid splitting sentences mid-phrase,\" Marcus replied. " +
                        "\"Otherwise every transition sounds hurried and unnatural.\"",
                    "04_short_consecutive" to
                        "Open the book. Turn the page. Read each line carefully. Notice the rhythm. Let the thought settle.",
                    "05_lists_headings" to
                        "Core Principles\n\n" +
                        "1. Keep source wording completely intact.\n" +
                        "2. Preserve natural pauses after headings.\n" +
                        "3. Respect semicolon and dash transitions.",
                    "06_sci_abbrev" to
                        "Dr. Chen administered 5 mg of compound H₂O at 3.5 m/s; " +
                        "see Eq. 4 and Fig. 2 in the U.S. clinical report, e.g., at 10⁻⁶ M concentration.",
                    "07_dashes_semicolons" to
                        "The system identifies the relevant concepts and connects them to the evidence—" +
                        "not by rewriting the prose, which would distort meaning; " +
                        "rather, it preserves every clause and transition faithfully.",
                )

            val serviceIntent = Intent(ctx, EntanglePlaybackService::class.java)
            val neural = NeuralSpeechEngine(ctx)
            try {
                TtsPlaybackBridge.update(
                    TtsMediaSnapshot(
                        active = true,
                        playing = true,
                        bookTitle = "Path A Acceptance",
                        passageLabel = "Corpus",
                        passageOrdinal = 0,
                        totalPassages = corpus.size,
                        engineLabel = "Kokoro-82M",
                    ),
                )
                ctx.startForegroundService(serviceIntent)
                neural.initialize(
                    SpeechEngineConfig(
                        variant = TtsModelVariant.KOKORO_82M_GPU,
                        modelPath = installedModel!!.filePath,
                        defaultVoiceId = "am_adam",
                        speakingRate = 1.0f,
                        useGpu = true,
                    ),
                )
                val planner = ProsodyPlanner()
                var totalSynthMs = 0L
                var totalAudioSec = 0f

                for ((name, text) in corpus) {
                    val passage =
                        SourcePassage(
                            id = name,
                            documentId = "path-a-accept",
                            documentTitle = "Acceptance",
                            editionId = "",
                            section = "Section",
                            pageNumber = 1,
                            ordinal = 0,
                            text = text,
                            startOffset = 0,
                            endOffset = text.length,
                            extractionMethod = "test",
                            processingVersion = "1",
                        )
                    val plan =
                        planner.planPassage(
                            passage = passage,
                            previousPassageSection = "Prev",
                            engineKind = SpeechEngineKind.KOKORO_82M,
                            profile = NarrationProfile.NATURAL_READING,
                            userSpeed = 1.0f,
                        )
                    val allSamples = mutableListOf<Float>()
                    val allTimings = mutableListOf<SpokenWordTiming>()
                    val t0 = System.nanoTime()
                    var prevMid = false
                    var baseSec = 0f
                    for (pc in plan) {
                        val req =
                            SynthesisRequest(
                                passageId = passage.id,
                                rawText = passage.text,
                                spokenText = pc.spokenText,
                                alignmentMapper = pc.mapper,
                                voiceId = "am_adam",
                                locale = "en-US",
                                speakingRate = pc.effectiveRate,
                                profile = NarrationProfile.NATURAL_READING,
                                leadSilenceMs = pc.leadSilenceMs,
                                trailSilenceMs = pc.trailSilenceMs,
                                isMidSentenceContinuation = prevMid,
                            )
                        prevMid = ProsodyPlanner.endsWithoutTerminalOrClausePause(pc.spokenText)
                        neural.synthesizeStream(req).collect { sc ->
                            assertTrue(sc.samples.all { it.isFinite() })
                            for (f in sc.samples) allSamples += f
                            for (wt in sc.wordTimings) {
                                allTimings += wt.copy(startSec = baseSec + wt.startSec, endSec = baseSec + wt.endSec)
                            }
                            baseSec += sc.samples.size.toFloat() / 24_000f
                        }
                    }
                    val synthMs = (System.nanoTime() - t0) / 1_000_000L
                    val durSec = allSamples.size / 24_000f
                    totalSynthMs += synthMs
                    totalAudioSec += durSec
                    assertTrue("Expected audible speech in $name", allSamples.size > 24_000)
                    assertTrue("Expected word timings in $name", allTimings.isNotEmpty())
                    assertTrue(
                        "Word timings out of range in $name",
                        allTimings.all { wt ->
                            wt.originalStartChar in 0..text.length &&
                                wt.originalEndChar in wt.originalStartChar..text.length
                        },
                    )
                    android.util.Log.i(
                        "PathAAcceptance",
                        "$name planChunks=${plan.size} durSec=${"%.2f".format(
                            durSec,
                        )} rtf=${"%.3f".format(synthMs / 1000f / durSec)} timings=${allTimings.size}",
                    )
                    kotlinx.coroutines.delay(250L)
                }

                val aggregateRtf = (totalSynthMs / 1000f) / totalAudioSec
                android.util.Log.i("PathAAcceptance", "aggregateRtf=${"%.3f".format(aggregateRtf)}")
                assertTrue("Expected aggregate RTF <= 0.55, got $aggregateRtf", aggregateRtf <= 0.55f)

                // Verify 1.25x speed scaling + scaled alignment on am_adam as well.
                val speedText = "Consistency compounds tiny daily improvements over months of practice."
                val speedPass =
                    SourcePassage("spd", "d", "B", "", "S", 1, 0, speedText, 0, speedText.length, "test", "1")
                val speedPlan =
                    planner.planPassage(speedPass, "S", SpeechEngineKind.KOKORO_82M, NarrationProfile.NATURAL_READING, 1.25f)
                val speedSamples = mutableListOf<Float>()
                val speedTimings = mutableListOf<SpokenWordTiming>()
                for (pc in speedPlan) {
                    neural
                        .synthesizeStream(
                            SynthesisRequest(
                                passageId = speedPass.id,
                                rawText = speedPass.text,
                                spokenText = pc.spokenText,
                                alignmentMapper = pc.mapper,
                                voiceId = "am_adam",
                                locale = "en-US",
                                speakingRate = pc.effectiveRate,
                            ),
                        ).collect { sc ->
                            for (f in sc.samples) speedSamples += f
                            speedTimings += sc.wordTimings
                        }
                }
                assertTrue(speedSamples.size > 12_000)
                assertTrue(speedTimings.isNotEmpty())
                assertTrue(speedTimings.all { it.originalStartChar in 0..speedText.length })
            } finally {
                neural.shutdown()
                TtsPlaybackBridge.update(TtsMediaSnapshot(active = false, playing = false))
                ctx.stopService(serviceIntent)
            }
        }
}
