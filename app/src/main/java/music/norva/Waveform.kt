package music.norva

import androidx.annotation.OptIn
import androidx.media3.common.C
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.audio.TeeAudioProcessor
import java.nio.ByteBuffer
import kotlin.math.abs
import kotlin.math.sqrt

@OptIn(UnstableApi::class)
object Waveform : TeeAudioProcessor.AudioBufferSink {
    const val BARS = 34
    @Volatile var visible = false
    @Volatile var levels = FloatArray(BARS)
        private set
    private var frameBytes = 0

    override fun flush(sampleRateHz: Int, channelCount: Int, encoding: Int) {
        frameBytes = if (encoding == C.ENCODING_PCM_16BIT) channelCount * 2 else 0
        levels = FloatArray(BARS)
    }

    override fun handleBuffer(buffer: ByteBuffer) {
        if (!visible || frameBytes == 0) return
        val frames = buffer.remaining() / frameBytes
        if (frames == 0) return
        val start = buffer.position()
        val previous = levels
        levels = FloatArray(BARS) { bar ->
            val from = frames * bar / BARS
            val until = maxOf(from + 1, frames * (bar + 1) / BARS)
            val stride = maxOf(1, (until - from) / 8)
            var peak = 0f
            for (frame in from until until step stride) {
                val index = start + frame * frameBytes
                val sample = (buffer.get(index + 1).toInt() shl 8) or (buffer.get(index).toInt() and 0xff)
                peak = maxOf(peak, abs(sample) / 32768f)
            }
            maxOf(previous[bar] * .64f, sqrt(peak))
        }
    }
}
