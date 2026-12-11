package music.norva

import androidx.annotation.OptIn
import androidx.media3.common.C
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.audio.TeeAudioProcessor
import java.nio.ByteBuffer
import kotlin.math.*

data class Spectrum(val bins: FloatArray, val bass: Float, val mid: Float, val treble: Float)

@OptIn(UnstableApi::class)
object Waveform : TeeAudioProcessor.AudioBufferSink {
    const val BARS = 32
    private const val N = 2048
    val silence = Spectrum(FloatArray(BARS), 0f, 0f, 0f)
    @Volatile var visible = false
    @Volatile var learning = false
    @Volatile var spectrum = silence
        private set
    val levels get() = spectrum.bins

    private val real = DoubleArray(N)
    private val imaginary = DoubleArray(N)
    private val window = DoubleArray(N) { .5 - .5 * cos(2 * PI * it / (N - 1)) }
    private var frameBytes = 0
    private var rate = 48000
    private var count = 0
    private var gap = 0

    override fun flush(sampleRateHz: Int, channelCount: Int, encoding: Int) {
        frameBytes = if (encoding == C.ENCODING_PCM_16BIT) channelCount * 2 else 0
        rate = sampleRateHz.coerceAtLeast(1)
        count = 0
        gap = 0
        spectrum = silence
    }

    override fun handleBuffer(buffer: ByteBuffer) {
        if ((!visible && !learning) || frameBytes == 0) return
        val frames = buffer.remaining() / frameBytes
        var frame = 0
        while (frame < frames) {
            if (gap > 0) {
                val skip = min(gap, frames - frame)
                gap -= skip
                frame += skip
                continue
            }
            val index = buffer.position() + frame * frameBytes
            // Analyze the first channel to avoid cancellation in stereo recordings.
            val sample = (buffer.get(index + 1).toInt() shl 8) or (buffer.get(index).toInt() and 255)
            real[count] = sample / 32768.0 * window[count]
            frame++
            count++
            if (count == N) {
                analyze()
                count = 0
                gap = if (visible) 0 else rate - N
            }
        }
    }

    private fun analyze() {
        imaginary.fill(0.0)
        var j = 0
        for (i in 1 until N) {
            var bit = N shr 1
            while ((j and bit) != 0) {
                j = j xor bit
                bit = bit shr 1
            }
            j = j xor bit
            if (i < j) {
                val value = real[i]
                real[i] = real[j]
                real[j] = value
            }
        }
        var width = 2
        while (width <= N) {
            val angle = -2 * PI / width
            val stepR = cos(angle)
            val stepI = sin(angle)
            for (start in 0 until N step width) {
                var wr = 1.0
                var wi = 0.0
                for (offset in 0 until width / 2) {
                    val left = start + offset
                    val right = left + width / 2
                    val rr = real[right] * wr - imaginary[right] * wi
                    val ri = real[right] * wi + imaginary[right] * wr
                    real[right] = real[left] - rr
                    imaginary[right] = imaginary[left] - ri
                    real[left] += rr
                    imaginary[left] += ri
                    val nextR = wr * stepR - wi * stepI
                    wi = wr * stepI + wi * stepR
                    wr = nextR
                }
            }
            width *= 2
        }
        val bins = FloatArray(BARS)
        val power = DoubleArray(3)
        for (i in 1 until N / 2) {
            val hz = i.toDouble() * rate / N
            if (hz < 25 || hz > 16000) continue
            val energy = (real[i] * real[i] + imaginary[i] * imaginary[i]) / (N * N)
            val band = when { hz < 180 -> 0; hz < 2200 -> 1; else -> 2 }
            power[band] += energy
            val bin = (ln(hz / 25) / ln(16000.0 / 25) * BARS).toInt().coerceIn(0, BARS - 1)
            bins[bin] = max(bins[bin], (sqrt(energy) * 10).toFloat().coerceAtMost(1f))
        }
        val previous = spectrum
        for (i in bins.indices) bins[i] = max(bins[i], previous.bins[i] * .64f)
        fun energy(index: Int, old: Float) = max(old * .69f, (sqrt(power[index]) * 6).toFloat().coerceAtMost(1f))
        spectrum = Spectrum(bins, energy(0, previous.bass), energy(1, previous.mid), energy(2, previous.treble))
    }
}
