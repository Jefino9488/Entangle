package dev.entangle.app.tts

import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayInputStream
import java.io.File
import java.nio.file.Files
import java.security.MessageDigest

class TtsModelManagerTest {
    private class InMemoryGpuProbeStore : GpuProbeStore {
        private val map = linkedMapOf<String, GpuProbeRecord>()

        override fun read(key: String): GpuProbeRecord? = map[key]

        override fun write(
            key: String,
            record: GpuProbeRecord,
        ) {
            map[key] = record
        }
    }

    private fun sha256Hex(bytes: ByteArray): String =
        MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }

    @Test
    fun resumableDownloadSha256CheckAndAtomicInstallSucceed() =
        runBlocking {
            val tmp = Files.createTempDirectory("tts_mgr_ok").toFile()
            try {
                val payload = ByteArray(128) { (it * 7 + 3).toByte() }
                val spec = TtsVariantSpec(payload.size.toLong(), sha256Hex(payload))
                val partialDir = File(tmp, "models/staging/${TtsModelVariant.PHONON_31M_CPU.id}").apply { mkdirs() }
                // Seed first 48 bytes as an interrupted prior download.
                File(partialDir, "${TtsModelVariant.PHONON_31M_CPU.fileName}.part").writeBytes(payload.copyOfRange(0, 48))

                var requestedOffset = -1L
                val transport =
                    object : TtsModelTransport {
                        override fun openDownload(
                            url: String,
                            rangeStartByte: Long,
                        ): TtsModelTransport.OpenResponse {
                            requestedOffset = rangeStartByte
                            val tail = payload.copyOfRange(rangeStartByte.toInt(), payload.size)
                            return TtsModelTransport.OpenResponse(
                                statusCode = 206,
                                contentLength = tail.size.toLong(),
                                acceptsPartialContent = true,
                                stream = ByteArrayInputStream(tail),
                                closeAction = {},
                            )
                        }
                    }
                val probe =
                    object : TtsRuntimeProbe {
                        override fun runCompatibilityProbe(
                            modelFile: File,
                            variant: TtsModelVariant,
                            cacheDir: File,
                        ): ProbeOutcome {
                            assertEquals(variant.fileName, modelFile.name)
                            return ProbeOutcome(
                                ok = true,
                                voices = listOf(SpeechVoice("freya", "Freya (Default)", "en-US", SpeechEngineKind.PHONON_31M)),
                            )
                        }
                    }
                val mgr =
                    TtsModelManager(
                        transport = transport,
                        probe = probe,
                        rootDir = File(tmp, "models"),
                        cacheDir = File(tmp, "cache"),
                        gpuProbeStore = InMemoryGpuProbeStore(),
                        freeBytesProvider = { 500L * 1024L * 1024L },
                        fingerprintProvider = { "device-fp-1" },
                        specProvider = { spec },
                    )

                val result = mgr.downloadAndInstall(TtsModelVariant.PHONON_31M_CPU)
                assertEquals(48L, requestedOffset)
                assertTrue(result.isSuccess)
                val installed = mgr.state.value.installedModels[TtsModelVariant.PHONON_31M_CPU]
                assertNotNull(installed)
                assertEquals("freya", installed?.availableVoices?.firstOrNull()?.id)
                assertNotNull(mgr.readInstalledVariant(TtsModelVariant.PHONON_31M_CPU))

                // Verify re-check & clean removal.
                assertTrue(mgr.verifyInstalled(TtsModelVariant.PHONON_31M_CPU).isSuccess)
                mgr.removeModel(TtsModelVariant.PHONON_31M_CPU)
                assertNull(mgr.readInstalledVariant(TtsModelVariant.PHONON_31M_CPU))
            } finally {
                tmp.deleteRecursively()
            }
        }

    @Test
    fun sha256MismatchRejectsAndDeletesCorruptPartialFile() =
        runBlocking {
            val tmp = Files.createTempDirectory("tts_mgr_badsha").toFile()
            try {
                val payload = ByteArray(96) { 0x2A }
                val spec = TtsVariantSpec(payload.size.toLong(), "0".repeat(64))
                val mgr =
                    TtsModelManager(
                        transport =
                            object : TtsModelTransport {
                                override fun openDownload(
                                    url: String,
                                    rangeStartByte: Long,
                                ): TtsModelTransport.OpenResponse =
                                    TtsModelTransport.OpenResponse(200, payload.size.toLong(), false, ByteArrayInputStream(payload), {})
                            },
                        probe =
                            object : TtsRuntimeProbe {
                                override fun runCompatibilityProbe(
                                    modelFile: File,
                                    variant: TtsModelVariant,
                                    cacheDir: File,
                                ): ProbeOutcome = ProbeOutcome(true)
                            },
                        rootDir = File(tmp, "models"),
                        cacheDir = File(tmp, "cache"),
                        gpuProbeStore = InMemoryGpuProbeStore(),
                        freeBytesProvider = { 500L * 1024L * 1024L },
                        specProvider = { spec },
                    )

                val result = mgr.downloadAndInstall(TtsModelVariant.PHONON_31M_CPU)
                assertTrue(result.isFailure)
                assertNull(mgr.state.value.installedModels[TtsModelVariant.PHONON_31M_CPU])
                assertFalse(
                    File(
                        tmp,
                        "models/staging/${TtsModelVariant.PHONON_31M_CPU.id}/${TtsModelVariant.PHONON_31M_CPU.fileName}.part",
                    ).exists(),
                )
            } finally {
                tmp.deleteRecursively()
            }
        }

    @Test
    fun gpuProbeFailureCachesNegativeResultAndNeverEnablesKokoroCpuSilently() =
        runBlocking {
            val tmp = Files.createTempDirectory("tts_mgr_gpu").toFile()
            try {
                val payload = ByteArray(64) { 0x55 }
                val spec = TtsVariantSpec(payload.size.toLong(), sha256Hex(payload))
                val gpuStore = InMemoryGpuProbeStore()
                val mgr =
                    TtsModelManager(
                        transport =
                            object : TtsModelTransport {
                                override fun openDownload(
                                    url: String,
                                    rangeStartByte: Long,
                                ): TtsModelTransport.OpenResponse =
                                    TtsModelTransport.OpenResponse(200, payload.size.toLong(), false, ByteArrayInputStream(payload), {})
                            },
                        probe =
                            object : TtsRuntimeProbe {
                                override fun runCompatibilityProbe(
                                    modelFile: File,
                                    variant: TtsModelVariant,
                                    cacheDir: File,
                                ): ProbeOutcome = ProbeOutcome(false, emptyList(), "OpenCL synth produced zeros")
                            },
                        rootDir = File(tmp, "models"),
                        cacheDir = File(tmp, "cache"),
                        gpuProbeStore = gpuStore,
                        freeBytesProvider = { 500L * 1024L * 1024L },
                        fingerprintProvider = { "device-fp-2" },
                        specProvider = { spec },
                    )

                val res = mgr.downloadAndInstall(TtsModelVariant.KOKORO_82M_GPU)
                assertTrue(res.isFailure)
                val cached = mgr.readCachedGpuProbe()
                assertNotNull(cached)
                assertFalse(cached!!.supported)
                assertTrue(cached.reason.contains("OpenCL"))

                // Even if Kokoro CPU exists in state, installedForKind refuses it without explicit opt-in.
                val cpuModel =
                    InstalledTtsModel(
                        variant = TtsModelVariant.KOKORO_82M_CPU,
                        filePath = "/tmp/kokoro_cpu.litertlm",
                        fileSizeBytes = 64L,
                        sha256Hex = spec.sha256Hex,
                        licenseName = "Apache-2.0",
                        installedAtEpochMs = 1L,
                        gpuVerified = false,
                    )
                val state = TtsModelManagerState(installedModels = mapOf(TtsModelVariant.KOKORO_82M_CPU to cpuModel))
                assertNull(state.installedForKind(SpeechEngineKind.KOKORO_82M, allowKokoroCpuAdvanced = false))
                assertNotNull(state.installedForKind(SpeechEngineKind.KOKORO_82M, allowKokoroCpuAdvanced = true))
            } finally {
                tmp.deleteRecursively()
            }
        }
}
