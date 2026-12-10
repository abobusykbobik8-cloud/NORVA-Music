package music.norva

import android.content.SharedPreferences
import androidx.annotation.OptIn
import androidx.media3.common.C
import androidx.media3.common.audio.AudioProcessor.AudioFormat
import androidx.media3.common.audio.BaseAudioProcessor
import androidx.media3.common.util.UnstableApi
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.*

@OptIn(UnstableApi::class)
class EqualizerProcessor : BaseAudioProcessor() {
    private val frequencies = listOf(60, 230, 910, 3600, 14000, 85)
    @Volatile private var gains = List(6) { 0.0 }
    private var applied = emptyList<Double>()
    private var filters = emptyList<Band>()
    private var headroom = 1.0

    fun configure(preferences: SharedPreferences) {
        val enabled = preferences.getBoolean("eqEnabled", false)
        val eq = List(5) { if (enabled) preferences.getInt("eq$it", 0).coerceIn(-10, 10).toDouble() else 0.0 }
        gains = eq + preferences.getInt("bass", 0).coerceIn(0, 100) * .10
    }

    override fun onConfigure(inputAudioFormat: AudioFormat): AudioFormat =
        if (inputAudioFormat.encoding == C.ENCODING_PCM_16BIT) inputAudioFormat else AudioFormat.NOT_SET

    override fun onFlush() {
        applied = emptyList()
        filters = emptyList()
    }

    override fun queueInput(inputBuffer: ByteBuffer) {
        if (!inputBuffer.hasRemaining()) return
        val requested = gains
        val channels = inputAudioFormat.channelCount
        if (requested != applied) {
            val rate = inputAudioFormat.sampleRate
            filters = frequencies.mapIndexedNotNull { i, frequency ->
                val gain = requested[i]
                if (gain == 0.0 || frequency >= rate * .48) null
                else Band(frequency, gain, rate, channels, if (i == 5) .55 else 1.0)
            }
            headroom = 10.0.pow(-requested.filter { it > 0 }.sum().coerceAtMost(18.0) / 20.0)
            applied = requested
        }
        val output = replaceOutputBuffer(inputBuffer.remaining()).order(ByteOrder.LITTLE_ENDIAN)
        if (filters.isEmpty()) {
            output.put(inputBuffer)
        } else {
            inputBuffer.order(ByteOrder.LITTLE_ENDIAN)
            while (inputBuffer.remaining() >= channels * 2) {
                for (channel in 0 until channels) {
                    var value = inputBuffer.short.toDouble() * headroom
                    for (filter in filters) value = filter.process(value, channel)
                    output.putShort(value.coerceIn(-32768.0, 32767.0).roundToInt().toShort())
                }
            }
            output.put(inputBuffer)
        }
        output.flip()
    }

    private class Band(frequency: Int, gain: Double, rate: Int, channels: Int, q: Double) {
        private val a = 10.0.pow(gain / 40.0)
        private val omega = 2 * PI * frequency / rate
        private val alpha = sin(omega) / (2 * q)
        private val a0 = 1 + alpha / a
        private val b0 = (1 + alpha * a) / a0
        private val b1 = -2 * cos(omega) / a0
        private val b2 = (1 - alpha * a) / a0
        private val a2 = (1 - alpha / a) / a0
        private val z1 = DoubleArray(channels)
        private val z2 = DoubleArray(channels)

        fun process(input: Double, channel: Int): Double {
            val output = b0 * input + z1[channel]
            z1[channel] = b1 * (input - output) + z2[channel]
            z2[channel] = b2 * input - a2 * output
            return output
        }
    }
}
