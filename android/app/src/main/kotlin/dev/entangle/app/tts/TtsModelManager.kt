package dev.entangle.app.tts

import android.content.Context
import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioTrack
import android.os.Build
import android.os.StatFs
import androidx.core.content.edit
import com.google.mediapipe.tasks.audio.texttospeech.SynthesisOptions
import com.google.mediapipe.tasks.audio.texttospeech.TextToSpeech
import com.google.mediapipe.tasks.audio.texttospeech.TextToSpeechOptions
import com.google.mediapipe.tasks.core.BaseOptions
import com.google.mediapipe.tasks.core.Delegate
import dev.entangle.app.R
import dev.entangle.app.domain.NoticeText
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.withContext
import java.io.File
import java.io.FileOutputStream
import java.io.InputStream
import java.net.HttpURLConnection
import java.net.URL
import java.security.MessageDigest
import kotlin.math.max
import kotlin.math.sqrt

data class InstalledTtsModel(
    val variant: TtsModelVariant,
    val filePath: String,
    val fileSizeBytes: Long,
    val sha256Hex: String,
    val licenseName: String,
    val installedAtEpochMs: Long,
    val gpuVerified: Boolean,
    val availableVoices: List<SpeechVoice> = emptyList(),
)

data class TtsDownloadProgress(
    val variant: TtsModelVariant,
    val downloadedBytes: Long,
    val totalBytes: Long,
    val phase: String,
) {
    val fraction: Float
        get() = if (totalBytes <= 0L) 0f else (downloadedBytes.toFloat() / totalBytes.toFloat()).coerceIn(0f, 1f)
}

data class GpuProbeRecord(
    val supported: Boolean,
    val reason: String,
    val checkedAtEpochMs: Long,
)

data class TtsModelManagerState(
    val installedModels: Map<TtsModelVariant, InstalledTtsModel> = emptyMap(),
    val activeDownload: TtsDownloadProgress? = null,
    val gpuProbe: GpuProbeRecord? = null,
    val busyVariant: TtsModelVariant? = null,
    val lastError: String? = null,
    val statusNotice: NoticeText? = null,
) {
    fun isInstalled(variant: TtsModelVariant): Boolean = installedModels.containsKey(variant)

    fun installedForKind(
        kind: SpeechEngineKind,
        allowKokoroCpuAdvanced: Boolean,
    ): InstalledTtsModel? =
        when (kind) {
            SpeechEngineKind.PHONON_31M -> installedModels[TtsModelVariant.PHONON_31M_CPU]
            SpeechEngineKind.KOKORO_82M ->
                installedModels[TtsModelVariant.KOKORO_82M_GPU]
                    ?: installedModels[TtsModelVariant.KOKORO_82M_CPU]?.takeIf { allowKokoroCpuAdvanced }
            SpeechEngineKind.SYSTEM -> null
        }
}

internal interface TtsModelTransport {
    data class OpenResponse(
        val statusCode: Int,
        val contentLength: Long,
        val acceptsPartialContent: Boolean,
        val stream: InputStream,
        val closeAction: () -> Unit,
    )

    fun openDownload(
        url: String,
        rangeStartByte: Long,
    ): OpenResponse
}

internal class HttpTtsModelTransport : TtsModelTransport {
    override fun openDownload(
        url: String,
        rangeStartByte: Long,
    ): TtsModelTransport.OpenResponse {
        val conn =
            (URL(url).openConnection() as HttpURLConnection).apply {
                connectTimeout = 20_000
                readTimeout = 30_000
                instanceFollowRedirects = true
                if (rangeStartByte > 0L) {
                    setRequestProperty("Range", "bytes=$rangeStartByte-")
                }
            }
        conn.connect()
        val code = conn.responseCode
        val partial = code == HttpURLConnection.HTTP_PARTIAL
        val length = conn.contentLengthLong
        return TtsModelTransport.OpenResponse(
            statusCode = code,
            contentLength = length,
            acceptsPartialContent = partial,
            stream = conn.inputStream,
            closeAction = { runCatching { conn.disconnect() } },
        )
    }
}

internal data class ProbeOutcome(
    val ok: Boolean,
    val voices: List<SpeechVoice> = emptyList(),
    val failureReason: String = "",
)

internal interface TtsRuntimeProbe {
    fun runCompatibilityProbe(
        modelFile: File,
        variant: TtsModelVariant,
        cacheDir: File,
    ): ProbeOutcome
}

internal class MediaPipeTtsRuntimeProbe : TtsRuntimeProbe {
    override fun runCompatibilityProbe(
        modelFile: File,
        variant: TtsModelVariant,
        cacheDir: File,
    ): ProbeOutcome {
        val delegate = if (variant.requiresGpu) Delegate.GPU else Delegate.CPU
        var tts: TextToSpeech? = null
        return try {
            val options =
                TextToSpeechOptions(
                    baseOptions =
                        BaseOptions
                            .builder()
                            .setModelAssetPath(modelFile.absolutePath)
                            .setDelegate(delegate)
                            .build(),
                    defaultVoiceId = variant.defaultVoiceId,
                    speakingRate = 1.0f,
                    cacheDir = cacheDir.absolutePath,
                )
            // Step 1: Delegate & engine initialization.
            tts = TextToSpeech.create(options)
            val voices =
                runCatching {
                    tts.listVoices().map { v ->
                        val normalizedLocale = normalizeVoiceLocale(v.locale) ?: resolveVoiceLocale(v.voiceId)
                        SpeechVoice(
                            id = v.voiceId,
                            displayName = NeuralSpeechEngine.formatVoiceName(v.voiceId, v.displayName, normalizedLocale),
                            locale = normalizedLocale,
                            engineKind = variant.engineKind,
                        )
                    }
                }.getOrDefault(emptyList())
            // Step 2: Short synthesis.
            val probeLocale =
                resolveVoiceLocale(
                    voiceId = variant.defaultVoiceId,
                    availableVoices = voices,
                )
            val result =
                tts.synthesize(
                    "Probe check.",
                    SynthesisOptions(voiceId = variant.defaultVoiceId, locale = probeLocale),
                )
            // Step 3: Valid finite, non-silent PCM output.
            val samples = result.samples
            if (samples.isEmpty()) {
                return ProbeOutcome(false, emptyList(), "Compatibility probe returned zero audio samples.")
            }
            var sumSq = 0.0
            for (s in samples) {
                if (!s.isFinite()) {
                    return ProbeOutcome(false, emptyList(), "Compatibility probe produced non-finite PCM samples.")
                }
                sumSq += s.toDouble() * s.toDouble()
            }
            val rms = sqrt(sumSq / samples.size.toDouble())
            if (rms <= 0.002) {
                return ProbeOutcome(false, emptyList(), "Compatibility probe produced silent audio (rms=$rms).")
            }
            // Step 4: Verify AudioTrack MODE_STREAM initialization & muted write without native crash.
            val rateHz = if (result.sampleRateHz > 0) result.sampleRateHz else NeuralSpeechEngine.DEFAULT_SAMPLE_RATE_HZ
            val playbackOk = verifyStreamAudioTrackPlayback(samples, rateHz)
            if (!playbackOk) {
                return ProbeOutcome(false, emptyList(), "AudioTrack MODE_STREAM failed to initialize during probe.")
            }
            // Step 5: Clean teardown occurs in finally.
            ProbeOutcome(ok = true, voices = voices)
        } catch (t: Throwable) {
            ProbeOutcome(
                ok = false,
                voices = emptyList(),
                failureReason = t.message ?: t.javaClass.simpleName,
            )
        } finally {
            runCatching { tts?.cancel() }
            runCatching { tts?.close() }
        }
    }

    private fun verifyStreamAudioTrackPlayback(
        samples: FloatArray,
        sampleRateHz: Int,
    ): Boolean {
        val minBytes = AudioTrack.getMinBufferSize(sampleRateHz, AudioFormat.CHANNEL_OUT_MONO, AudioFormat.ENCODING_PCM_FLOAT)
        val useFloat = minBytes > 0
        val encoding = if (useFloat) AudioFormat.ENCODING_PCM_FLOAT else AudioFormat.ENCODING_PCM_16BIT
        val resolvedMin =
            if (useFloat) {
                minBytes
            } else {
                AudioTrack.getMinBufferSize(sampleRateHz, AudioFormat.CHANNEL_OUT_MONO, encoding)
            }
        if (resolvedMin <= 0) return false
        val frameBytes = if (useFloat) Float.SIZE_BYTES else Short.SIZE_BYTES
        val track =
            runCatching {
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
                            .setEncoding(encoding)
                            .setSampleRate(sampleRateHz)
                            .setChannelMask(AudioFormat.CHANNEL_OUT_MONO)
                            .build(),
                    ).setBufferSizeInBytes(max(resolvedMin, sampleRateHz * frameBytes / 4))
                    .setTransferMode(AudioTrack.MODE_STREAM)
                    .build()
            }.getOrNull() ?: return false
        if (track.state != AudioTrack.STATE_INITIALIZED) {
            track.release()
            return false
        }
        return try {
            // Write a short muted slice to verify AudioTrack output pipeline end-to-end quietly.
            val sliceCount = minOf(samples.size, sampleRateHz / 10)
            track.setVolume(0f)
            track.play()
            val written =
                if (useFloat) {
                    track.write(samples, 0, sliceCount, AudioTrack.WRITE_BLOCKING)
                } else {
                    val s16 = ShortArray(sliceCount) { i -> (samples[i].coerceIn(-1f, 1f) * 32767f).toInt().toShort() }
                    track.write(s16, 0, s16.size, AudioTrack.WRITE_BLOCKING)
                }
            written == sliceCount
        } finally {
            runCatching { track.pause() }
            runCatching { track.flush() }
            runCatching { track.stop() }
            track.release()
        }
    }
}

internal interface GpuProbeStore {
    fun read(key: String): GpuProbeRecord?

    fun write(
        key: String,
        record: GpuProbeRecord,
    )
}

internal class SharedPreferencesGpuProbeStore(
    context: Context,
) : GpuProbeStore {
    private val prefs = context.applicationContext.getSharedPreferences("tts_gpu_probe_cache", Context.MODE_PRIVATE)

    override fun read(key: String): GpuProbeRecord? {
        if (!prefs.contains("${key}_ok")) return null
        return GpuProbeRecord(
            supported = prefs.getBoolean("${key}_ok", false),
            reason = prefs.getString("${key}_reason", "") ?: "",
            checkedAtEpochMs = prefs.getLong("${key}_ts", 0L),
        )
    }

    override fun write(
        key: String,
        record: GpuProbeRecord,
    ) {
        prefs.edit {
            putBoolean("${key}_ok", record.supported)
            putString("${key}_reason", record.reason)
            putLong("${key}_ts", record.checkedAtEpochMs)
        }
    }
}

internal data class TtsVariantSpec(
    val sizeBytes: Long,
    val sha256Hex: String,
)

internal class TtsModelManager internal constructor(
    private val transport: TtsModelTransport,
    private val probe: TtsRuntimeProbe,
    private val rootDir: File,
    private val cacheDir: File,
    private val gpuProbeStore: GpuProbeStore,
    private val freeBytesProvider: (File) -> Long = { target ->
        runCatching { StatFs(target.absolutePath).availableBytes }.getOrDefault(Long.MAX_VALUE)
    },
    private val fingerprintProvider: () -> String = { Build.FINGERPRINT ?: "unknown" },
    private val specProvider: (TtsModelVariant) -> TtsVariantSpec = { v -> TtsVariantSpec(v.sizeBytes, v.sha256Hex) },
) {
    constructor(context: Context) : this(
        transport = HttpTtsModelTransport(),
        probe = MediaPipeTtsRuntimeProbe(),
        rootDir = File(context.noBackupFilesDir, "tts_models"),
        cacheDir = File(context.cacheDir, "mediapipe_tts_cache"),
        gpuProbeStore = SharedPreferencesGpuProbeStore(context),
    )

    private val mutableState = MutableStateFlow(TtsModelManagerState())
    val state = mutableState.asStateFlow()

    @Volatile
    private var activeDownloadJob: Job? = null

    init {
        refreshInstalled()
    }

    fun refreshInstalled() {
        val installed = linkedMapOf<TtsModelVariant, InstalledTtsModel>()
        for (variant in TtsModelVariant.entries) {
            readInstalledVariant(variant)?.let { installed[variant] = it }
        }
        mutableState.update {
            it.copy(
                installedModels = installed,
                gpuProbe = readCachedGpuProbe(),
            )
        }
    }

    fun readInstalledVariant(variant: TtsModelVariant): InstalledTtsModel? {
        val dir = variantDir(variant)
        val modelFile = File(dir, variant.fileName)
        val manifestFile = File(dir, MANIFEST_NAME)
        if (!modelFile.isFile || modelFile.length() <= 0L || !manifestFile.isFile) return null
        val spec = specProvider(variant)
        return runCatching {
            val raw = manifestFile.readText(Charsets.UTF_8)
            val recordedSha = extractJsonString(raw, "sha256").orEmpty()
            if (!recordedSha.equals(spec.sha256Hex, ignoreCase = true)) return null
            if (modelFile.length() != spec.sizeBytes) return null
            val voices = parseVoicesFromManifest(raw, variant.engineKind)
            InstalledTtsModel(
                variant = variant,
                filePath = modelFile.absolutePath,
                fileSizeBytes = modelFile.length(),
                sha256Hex = recordedSha,
                licenseName = extractJsonString(raw, "license") ?: variant.licenseName,
                installedAtEpochMs = extractJsonLong(raw, "installedAtEpochMs") ?: modelFile.lastModified(),
                gpuVerified = extractJsonBoolean(raw, "gpuVerified") ?: !variant.requiresGpu,
                availableVoices = voices,
            )
        }.getOrNull()
    }

    fun readCachedGpuProbe(): GpuProbeRecord? =
        gpuProbeStore
            .read(gpuProbeCacheKey(TtsModelVariant.KOKORO_82M_GPU))
            ?.takeUnless { !it.supported && it.reason.contains(".litertlm.part") }

    suspend fun downloadAndInstall(variant: TtsModelVariant): Result<InstalledTtsModel> =
        withContext(Dispatchers.IO) {
            val spec = specProvider(variant)
            activeDownloadJob = currentCoroutineContext()[Job]
            val stagingDir = File(rootDir, "staging/${variant.id}").apply { mkdirs() }
            val partialFile = File(stagingDir, "${variant.fileName}.part")
            mutableState.update {
                it.copy(
                    busyVariant = variant,
                    lastError = null,
                    statusNotice = NoticeText(R.string.tts_preparing, listOf(variant.productName)),
                    activeDownload =
                        TtsDownloadProgress(
                            variant,
                            partialFile.length().coerceAtLeast(0L),
                            spec.sizeBytes,
                            "Checking storage",
                        ),
                )
            }
            try {
                rootDir.mkdirs()
                cacheDir.mkdirs()
                val existingBytes = if (partialFile.isFile) partialFile.length() else 0L
                val neededBytes = max(0L, spec.sizeBytes - existingBytes) + FREE_SPACE_MARGIN_BYTES
                val availableBytes = freeBytesProvider(rootDir)
                check(availableBytes >= neededBytes) {
                    val neededMb = neededBytes / (1024 * 1024)
                    val availMb = availableBytes / (1024 * 1024)
                    "Not enough free storage for ${variant.productName} (needs ~$neededMb MB, $availMb MB available)."
                }

                // 1. Resumable HTTP download
                downloadWithResume(variant, spec, partialFile)

                // 2. SHA-256 verification
                mutableState.update {
                    it.copy(
                        activeDownload = TtsDownloadProgress(variant, spec.sizeBytes, spec.sizeBytes, "Verifying SHA-256"),
                        statusNotice = NoticeText(R.string.tts_verifying_checksum),
                    )
                }
                val actualSha = computeSha256(partialFile)
                if (!actualSha.equals(spec.sha256Hex, ignoreCase = true)) {
                    partialFile.delete()
                    error("SHA-256 mismatch for ${variant.fileName}. Partial file removed.")
                }

                // 3. Stage as final .litertlm filename before running LiteRT runtime compatibility probe
                // (LiteRT-LM Inspect/kokoro_factory checks extension; a .part suffix fails with kokoro_acoustic.tflite not found).
                val destDir = variantDir(variant)
                val swapDir =
                    File(rootDir, "swap_${variant.id}").apply {
                        deleteRecursively()
                        mkdirs()
                    }
                val stagedModel = File(swapDir, variant.fileName)
                if (!partialFile.renameTo(stagedModel)) {
                    partialFile.copyTo(stagedModel, overwrite = true)
                    partialFile.delete()
                }
                mutableState.update {
                    it.copy(
                        activeDownload = TtsDownloadProgress(variant, spec.sizeBytes, spec.sizeBytes, "Running compatibility test"),
                        statusNotice = NoticeText(R.string.tts_testing_runtime),
                    )
                }
                val outcome = probe.runCompatibilityProbe(stagedModel, variant, cacheDir)
                if (variant.requiresGpu) {
                    saveGpuProbeCache(variant, outcome.ok, outcome.failureReason)
                }
                check(outcome.ok) {
                    swapDir.deleteRecursively()
                    if (variant.requiresGpu) {
                        "Hardware acceleration isn't supported for Kokoro on this device. Use the Phonon voice pack or enable CPU mode."
                    } else {
                        "Voice pack verification failed on this device."
                    }
                }

                // 4. Atomic installation into final directory
                val now = System.currentTimeMillis()
                val manifestJson = buildManifestJson(variant, spec, actualSha, now, outcome.voices)
                File(swapDir, MANIFEST_NAME).writeText(manifestJson, Charsets.UTF_8)

                destDir.deleteRecursively()
                if (!swapDir.renameTo(destDir)) {
                    destDir.mkdirs()
                    stagedModel.copyTo(File(destDir, variant.fileName), overwrite = true)
                    File(swapDir, MANIFEST_NAME).copyTo(File(destDir, MANIFEST_NAME), overwrite = true)
                    swapDir.deleteRecursively()
                }
                stagingDir.deleteRecursively()

                val installed = requireNotNull(readInstalledVariant(variant)) { "Installed model manifest check failed." }
                refreshInstalled()
                mutableState.update {
                    it.copy(
                        activeDownload = null,
                        busyVariant = null,
                        lastError = null,
                        statusNotice = NoticeText(R.string.tts_installed_verified, listOf(variant.productName)),
                    )
                }
                Result.success(installed)
            } catch (cancelled: CancellationException) {
                mutableState.update {
                    it.copy(
                        activeDownload = null,
                        busyVariant = null,
                        statusNotice = NoticeText(R.string.tts_download_paused),
                    )
                }
                throw cancelled
            } catch (t: Throwable) {
                val message = t.message ?: "Could not install ${variant.productName}."
                refreshInstalled()
                mutableState.update {
                    it.copy(
                        activeDownload = null,
                        busyVariant = null,
                        lastError = message,
                        statusNotice = null,
                    )
                }
                Result.failure(t)
            } finally {
                activeDownloadJob = null
            }
        }

    fun cancelDownload() {
        activeDownloadJob?.cancel()
    }

    suspend fun verifyInstalled(variant: TtsModelVariant): Result<InstalledTtsModel> =
        withContext(Dispatchers.IO) {
            mutableState.update {
                it.copy(
                    busyVariant = variant,
                    lastError = null,
                    statusNotice = NoticeText(R.string.tts_testing_variant, listOf(variant.productName)),
                )
            }
            try {
                val existing = readInstalledVariant(variant) ?: error("${variant.productName} is not installed.")
                val spec = specProvider(variant)
                val file = File(existing.filePath)
                val sha = computeSha256(file)
                check(sha.equals(spec.sha256Hex, ignoreCase = true)) {
                    "Installed file checksum mismatch."
                }
                val outcome = probe.runCompatibilityProbe(file, variant, cacheDir)
                if (variant.requiresGpu) {
                    saveGpuProbeCache(variant, outcome.ok, outcome.failureReason)
                }
                check(outcome.ok) { "Runtime check failed: ${outcome.failureReason}" }
                File(variantDir(variant), MANIFEST_NAME).writeText(
                    buildManifestJson(variant, spec, sha, existing.installedAtEpochMs, outcome.voices),
                    Charsets.UTF_8,
                )
                refreshInstalled()
                val updated = requireNotNull(readInstalledVariant(variant))
                mutableState.update {
                    it.copy(
                        busyVariant = null,
                        statusNotice = NoticeText(R.string.tts_passed_verification, listOf(variant.productName)),
                    )
                }
                Result.success(updated)
            } catch (t: Throwable) {
                refreshInstalled()
                mutableState.update {
                    it.copy(busyVariant = null, lastError = t.message ?: "Verification failed.")
                }
                Result.failure(t)
            }
        }

    suspend fun removeModel(variant: TtsModelVariant) {
        withContext(Dispatchers.IO) {
            variantDir(variant).deleteRecursively()
            File(rootDir, "staging/${variant.id}").deleteRecursively()
            refreshInstalled()
            mutableState.update {
                it.copy(lastError = null, statusNotice = NoticeText(R.string.tts_removed_variant, listOf(variant.productName)))
            }
        }
    }

    fun installedBytesTotal(): Long = rootDir.walkTopDown().filter { it.isFile }.sumOf { it.length() }

    private suspend fun downloadWithResume(
        variant: TtsModelVariant,
        spec: TtsVariantSpec,
        partialFile: File,
    ) {
        val existingOffset = if (partialFile.isFile && partialFile.length() < spec.sizeBytes) partialFile.length() else 0L
        if (partialFile.isFile && partialFile.length() > spec.sizeBytes) {
            partialFile.delete()
        }
        val response = transport.openDownload(variant.downloadUrl, existingOffset)
        try {
            if (response.statusCode !in 200..299) {
                error("Download failed with HTTP ${response.statusCode}.")
            }
            val append = existingOffset > 0L && response.acceptsPartialContent
            var downloaded = if (append) existingOffset else 0L
            FileOutputStream(partialFile, append).use { out ->
                val buf = ByteArray(64 * 1024)
                var lastUiUpdate = 0L
                while (true) {
                    currentCoroutineContext().ensureActive()
                    val read = response.stream.read(buf)
                    if (read < 0) break
                    if (read == 0) continue
                    out.write(buf, 0, read)
                    downloaded += read
                    if (downloaded - lastUiUpdate >= 262_144L || downloaded >= spec.sizeBytes) {
                        lastUiUpdate = downloaded
                        mutableState.update {
                            it.copy(
                                activeDownload =
                                    TtsDownloadProgress(
                                        variant = variant,
                                        downloadedBytes = downloaded,
                                        totalBytes = spec.sizeBytes,
                                        phase = "Downloading",
                                    ),
                            )
                        }
                    }
                }
            }
            check(partialFile.length() == spec.sizeBytes) {
                "Download incomplete (${partialFile.length()} of ${spec.sizeBytes} bytes)."
            }
        } finally {
            runCatching { response.stream.close() }
            response.closeAction()
        }
    }

    private fun saveGpuProbeCache(
        variant: TtsModelVariant,
        supported: Boolean,
        reason: String,
    ) {
        gpuProbeStore.write(
            gpuProbeCacheKey(variant),
            GpuProbeRecord(
                supported = supported,
                reason = reason,
                checkedAtEpochMs = System.currentTimeMillis(),
            ),
        )
    }

    private fun gpuProbeCacheKey(variant: TtsModelVariant): String =
        "${fingerprintProvider()}|${variant.sha256Hex}|$MEDIAPIPE_RUNTIME_VERSION|probe_v2"

    private fun variantDir(variant: TtsModelVariant): File = File(rootDir, variant.id)

    private fun buildManifestJson(
        variant: TtsModelVariant,
        spec: TtsVariantSpec,
        sha256: String,
        installedAtMs: Long,
        voices: List<SpeechVoice>,
    ): String {
        val voiceJson =
            voices.joinToString(",\n    ") { v ->
                "{\"id\":\"${escapeJson(v.id)}\",\"displayName\":\"${escapeJson(v.displayName)}\",\"locale\":\"${escapeJson(v.locale)}\"}"
            }
        return buildString {
            append("{\n")
            append("  \"formatVersion\": 1,\n")
            append("  \"variantId\": \"${escapeJson(variant.id)}\",\n")
            append("  \"fileName\": \"${escapeJson(variant.fileName)}\",\n")
            append("  \"sizeBytes\": ${spec.sizeBytes},\n")
            append("  \"sha256\": \"${escapeJson(sha256)}\",\n")
            append("  \"license\": \"${escapeJson(variant.licenseName)}\",\n")
            append("  \"installedAtEpochMs\": $installedAtMs,\n")
            append("  \"gpuVerified\": true,\n")
            append("  \"voices\": [")
            if (voices.isNotEmpty()) {
                append("\n    ").append(voiceJson).append("\n  ")
            }
            append("]\n")
            append("}\n")
        }
    }

    private fun parseVoicesFromManifest(
        raw: String,
        engineKind: SpeechEngineKind,
    ): List<SpeechVoice> {
        val match = VOICES_ARRAY_REGEX.find(raw) ?: return emptyList()
        val body = match.groupValues[1]
        return VOICE_OBJECT_REGEX
            .findAll(body)
            .map { m ->
                val obj = m.value
                val id = extractJsonString(obj, "id").orEmpty()
                val displayName = extractJsonString(obj, "displayName").orEmpty()
                val locale = resolveVoiceLocale(id, requestedLocale = extractJsonString(obj, "locale"))
                SpeechVoice(id = id, displayName = displayName, locale = locale, engineKind = engineKind)
            }.filter { it.id.isNotEmpty() }
            .toList()
    }

    private fun extractJsonString(
        raw: String,
        key: String,
    ): String? {
        val regex = Regex(""""${Regex.escape(key)}"\s*:\s*"((?:\\.|[^"\\])*)"""")
        return regex
            .find(raw)
            ?.groupValues
            ?.getOrNull(1)
            ?.replace("\\\"", "\"")
            ?.replace("\\\\", "\\")
    }

    private fun extractJsonLong(
        raw: String,
        key: String,
    ): Long? =
        Regex(""""${Regex.escape(key)}"\s*:\s*(\d+)""")
            .find(raw)
            ?.groupValues
            ?.getOrNull(1)
            ?.toLongOrNull()

    private fun extractJsonBoolean(
        raw: String,
        key: String,
    ): Boolean? =
        Regex(""""${Regex.escape(key)}"\s*:\s*(true|false)""")
            .find(raw)
            ?.groupValues
            ?.getOrNull(1)
            ?.toBooleanStrictOrNull()

    private fun escapeJson(value: String): String = value.replace("\\", "\\\\").replace("\"", "\\\"")

    private fun computeSha256(file: File): String {
        val digest = MessageDigest.getInstance("SHA-256")
        file.inputStream().use { input ->
            val buf = ByteArray(64 * 1024)
            while (true) {
                val read = input.read(buf)
                if (read <= 0) break
                digest.update(buf, 0, read)
            }
        }
        return digest.digest().joinToString("") { "%02x".format(it) }
    }

    companion object {
        private const val MANIFEST_NAME = "manifest.json"
        private const val MEDIAPIPE_RUNTIME_VERSION = "1.5.0"
        private const val FREE_SPACE_MARGIN_BYTES = 64L * 1024L * 1024L
        private val VOICES_ARRAY_REGEX = Regex(""""voices"\s*:\s*\[(.*?)\]""", RegexOption.DOT_MATCHES_ALL)
        private val VOICE_OBJECT_REGEX = Regex("""\{[^\{\}]*\}""")
    }
}
