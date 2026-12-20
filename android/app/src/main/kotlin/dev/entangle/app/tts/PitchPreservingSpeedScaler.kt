package dev.entangle.app.tts

import androidx.annotation.OptIn
import androidx.media3.common.C
import androidx.media3.common.audio.AudioProcessor
import androidx.media3.common.audio.SonicAudioProcessor
import androidx.media3.common.util.UnstableApi
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.abs

/**
 * Time-scales mono float PCM audio using Media3's pitch-preserving [SonicAudioProcessor]
 * (`pitch = 1.0f`) so neural voices keep their natural vocal timbre across playback speeds.
 */
@OptIn(UnstableApi::class)
internal class PitchPreservingSpeedScaler(
    private val sampleRateHz: Int,
    rawSpeed: Float,
) {
    val speed: Float = rawSpeed.coerceIn(MIN_SPEED, MAX_SPEED)
    val bypass: Boolean = abs(speed - 1.0f) < 0.01f

    private var processor: SonicAudioProcessor? = null
    private var inBuf: ByteBuffer? = null

    init {
        if (!bypass) {
            processor =
                SonicAudioProcessor().apply {
                    setSpeed(speed)
                    setPitch(1.0f)
                    configure(AudioProcessor.AudioFormat(sampleRateHz, 1, C.ENCODING_PCM_FLOAT))
                    flush(AudioProcessor.StreamMetadata.DEFAULT)
                }
        }
    }

    fun process(
        samples: FloatArray,
        flush: Boolean,
    ): FloatArray {
        if (bypass) return samples
        val sonic = processor ?: return samples
        if (samples.isEmpty() && !flush) return samples

        if (samples.isNotEmpty()) {
            val needBytes = samples.size * Float.SIZE_BYTES
            val buf =
                inBuf?.takeIf { it.capacity() >= needBytes }
                    ?: ByteBuffer.allocateDirect(needBytes).order(ByteOrder.LITTLE_ENDIAN).also { inBuf = it }
            buf.clear()
            buf.asFloatBuffer().put(samples)
            buf.position(0)
            buf.limit(needBytes)
            sonic.queueInput(buf)
        }
        if (flush) {
            sonic.queueEndOfStream()
        }

        val chunks = mutableListOf<FloatArray>()
        var totalFloats = 0
        while (true) {
            val out = sonic.getOutput()
            val remaining = out.remaining()
            if (remaining < Float.SIZE_BYTES) {
                if (!flush || sonic.isEnded) break
                break
            }
            val count = remaining / Float.SIZE_BYTES
            val arr = FloatArray(count)
            out.order(ByteOrder.LITTLE_ENDIAN).asFloatBuffer().get(arr)
            out.position(out.position() + count * Float.SIZE_BYTES)
            chunks += arr
            totalFloats += count
        }

        if (chunks.isEmpty()) return FloatArray(0)
        if (chunks.size == 1) return chunks[0]
        val merged = FloatArray(totalFloats)
        var offset = 0
        for (c in chunks) {
            c.copyInto(merged, destinationOffset = offset)
            offset += c.size
        }
        return merged
    }

    fun scaleTimings(timings: List<SpokenWordTiming>): List<SpokenWordTiming> {
        if (bypass || timings.isEmpty()) return timings
        return timings.map { wt ->
            wt.copy(
                startSec = wt.startSec / speed,
                endSec = wt.endSec / speed,
            )
        }
    }

    fun reset() {
        processor?.reset()
        processor = null
        inBuf = null
    }

    companion object {
        private const val MIN_SPEED = 0.5f
        private const val MAX_SPEED = 2.5f
    }
}
